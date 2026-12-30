#!/usr/bin/env python3
"""Локальная прошивка бокса smartBox HW501 (192.168.1.101) по протоколу UpdateServer.

Повторяет протокол веб-панели index_cptowlcp.html:
1. GET  /getboxinfos -> проверяем hwtype == 501.
2. POST /uploadappdatas -> JSON-чанки по 32 КиБ в base64.
3. POST /requestupdate -> запуск проверки md5 и записи dd в /dev/by-name/app.
4. POST /getupdatestatus -> опрос процента до 100%.

Использование:
  python3 flash_hw501.py <file.tar> [--version 131] [--host http://192.168.1.101] [--dry-run]
"""
import argparse
import base64
import json
import subprocess
import sys
import time
import urllib.parse
import urllib.request

CHUNK_SIZE = 32768


def http_json(url: str, payload=None, timeout: int = 15, via_adb: bool = False):
    data = None if payload is None else (payload.encode("utf-8") if isinstance(payload, str) else json.dumps(payload, separators=(",", ":")).encode("utf-8"))
    if not via_adb:
        headers = {"Content-Type": "application/json"} if data is not None else {}
        req = urllib.request.Request(url, data=data, headers=headers, method="POST" if data is not None else "GET")
        with urllib.request.urlopen(req, timeout=timeout) as r:
            return json.loads(r.read().decode("utf-8"))

    u = urllib.parse.urlparse(url)
    host = u.hostname
    port = u.port or 80
    path = u.path or "/"
    method = "POST" if data is not None else "GET"
    body = data or b""
    hdr = (
        f"{method} {path} HTTP/1.1\r\n"
        f"Host: {host}\r\n"
        f"Connection: close\r\n"
        + (f"Content-Type: application/json\r\nContent-Length: {len(body)}\r\n" if data is not None else "")
        + "\r\n"
    ).encode("ascii")
    raw_req = hdr + body
    proc = subprocess.run(
        ["adb", "shell", f"(cat; sleep 0.4) | nc -w {timeout} {host} {port}"],
        input=raw_req,
        stdout=subprocess.PIPE,
        stderr=subprocess.PIPE,
        timeout=timeout + 5,
    )
    out = proc.stdout
    for sep in (b"\r\n\r\n", b"\n\n"):
        idx = out.find(sep)
        if idx >= 0:
            return json.loads(out[idx + len(sep) :].decode("utf-8"))
    raise RuntimeError(f"bad HTTP response via adb ({len(out)} B): {out[:200]!r} err={proc.stderr!r}")


def main():
    p = argparse.ArgumentParser()
    p.add_argument("tar_path", help="Путь к .tar с app.img и appmd5sum.txt")
    p.add_argument("--version", type=int, default=131, help="Номер версии для протокола UpdateServer")
    p.add_argument("--host", default="http://192.168.1.101")
    p.add_argument("--adb", action="store_true", help="Слать HTTP через телефон по ADB (nc)")
    p.add_argument("--dry-run", action="store_true", help="Только проверить /getboxinfos и размеры чанков")
    args = p.parse_args()

    blob = open(args.tar_path, "rb").read()
    if not blob:
        sys.exit("СТОП: пустой файл прошивки")
    count = (len(blob) + CHUNK_SIZE - 1) // CHUNK_SIZE
    print(f"Файл: {args.tar_path} ({len(blob)} Б, {count} чанков по {CHUNK_SIZE} Б)", flush=True)

    info = http_json(f"{args.host}/getboxinfos", via_adb=args.adb)
    print(f"Бокс: {info}", flush=True)
    if info.get("hwtype") != 501:
        sys.exit(f"СТОП: hwtype={info.get('hwtype')}, ожидался 501")

    if args.dry_run:
        print("Dry-run OK, на бокс ничего не отправлено.")
        return

    for pos in range(count):
        chunk = blob[pos * CHUNK_SIZE : (pos + 1) * CHUNK_SIZE]
        body = {
            "result": 1,
            "version": args.version,
            "pos": pos,
            "itemsize": CHUNK_SIZE,
            "count": count,
            "filesize": len(blob),
            "datasize": len(chunk),
            "data": base64.b64encode(chunk).decode("ascii"),
        }
        resp = http_json(f"{args.host}/uploadappdatas", body, timeout=20, via_adb=args.adb)
        if resp.get("result") != 1 or resp.get("pos") != pos:
            sys.exit(f"СТОП: ошибка загрузки чанка {pos}/{count}: {resp}")
        if pos == 0 or (pos + 1) % 20 == 0 or pos + 1 == count:
            print(f"Загрузка: {pos + 1}/{count} ({int((pos + 1) * 100 / count)}%)", flush=True)

    req_resp = http_json(f"{args.host}/requestupdate", "", timeout=20, via_adb=args.adb)
    print(f"requestupdate: {req_resp}", flush=True)

    for _ in range(180):
        try:
            st = http_json(f"{args.host}/getupdatestatus", "", timeout=10, via_adb=args.adb)
        except Exception as e:
            print(f"Ожидание ответа: {e}", flush=True)
            time.sleep(1.0)
            continue
        pct = st.get("percent", 0)
        print(f"Прошивка: {pct}% ({st})", flush=True)
        if not isinstance(pct, int) or pct < 0 or pct > 100:
            sys.exit(f"СТОП: некорректный percent={pct} от /getupdatestatus")
        if pct == 100:
            print("Готово! Переподключи питание бокса.", flush=True)
            return
        time.sleep(0.5)
    sys.exit("Таймаут ожидания 100% от /getupdatestatus")


if __name__ == "__main__":
    main()
