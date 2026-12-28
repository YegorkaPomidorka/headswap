#!/usr/bin/env python3
"""Сборка hs-ax-aaonly5.swu для бокса на AX1800M из стокового ax_202610081657.swu.

Берёт 5 файлов стока, патчит libSdAuto.so, libSdUtils.so, libSdCommon.so и sdDongle (patch_ax_*.py),
libSdSampleRate.so — как есть.
GNU tar пишется заголовками стока: копия стокового 512-байтного заголовка, меняются только размер и
контрольная сумма (магия «ustar  », mode 0777, uid/gid 0, пустые uname/gname, mtime стока, тот же порядок,
в конце 2 нулевых блока без добивки до 10 КБ). Отсюда md5 пакета воспроизводим.

Использование: python build_ax.py <ax_202610081657.swu> <out hs-ax-aaonly5.swu>
"""
import hashlib
import importlib.util
import os
import sys

STOCK_MD5 = "fa902131b3c7a11fdd00012b8baceb5a"
HERE = os.path.dirname(os.path.abspath(__file__))


def members(tar):
    """[(header512, name, data)] стокового tar."""
    out, off = [], 0
    while off + 512 <= len(tar) and tar[off:off + 512] != b"\0" * 512:
        h = tar[off:off + 512]
        size = int(h[124:136].strip(b"\0 "), 8)
        out.append((h, h[:100].rstrip(b"\0").decode(), tar[off + 512:off + 512 + size]))
        off += 512 + (size + 511) // 512 * 512
    return out


def header(stock_h, size):
    h = bytearray(stock_h)
    h[124:136] = b"%011o\0" % size
    h[148:156] = b" " * 8
    h[148:156] = b"%06o\0 " % sum(h)
    return bytes(h)


def run_patch(script, data):
    spec = importlib.util.spec_from_file_location(script, os.path.join(HERE, script + ".py"))
    mod = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(mod)
    return mod.patch_bytes(data, mod.PATCHES, script)


def main():
    sys.stdout.reconfigure(encoding="utf-8")
    stock_path, out_path = sys.argv[1], sys.argv[2]
    tar = open(stock_path, "rb").read()
    if hashlib.md5(tar).hexdigest() != STOCK_MD5:
        sys.exit(f"СТОП: md5 {stock_path} не {STOCK_MD5} — не тот сток AX")
    patchers = {"libSdAuto.so": "patch_ax_libsdauto", "libSdUtils.so": "patch_ax_libsdutils",
                "sdDongle": "patch_ax_sddongle", "libSdCommon.so": "patch_ax_libsdcommon"}
    out = bytearray()
    for h, name, data in members(tar):
        if name in patchers:
            data = run_patch(patchers[name], data)
        out += header(h, len(data)) + data + b"\0" * (-len(data) % 512)
    out += b"\0" * 1024
    # самопроверка: стоковый разбор нашего архива даёт те же имена и заголовки (кроме chksum)
    assert [n for _, n, _ in members(out)] == [n for _, n, _ in members(tar)]
    for (a, _, _), (b, _, _) in zip(members(out), members(tar)):
        assert a[:148] == b[:148] and a[156:] == b[156:], "заголовок отличается от стока"
    open(out_path, "wb").write(out)
    print(f"{out_path}: {len(out)} Б, md5 {hashlib.md5(out).hexdigest()}")


if __name__ == "__main__":
    main()
