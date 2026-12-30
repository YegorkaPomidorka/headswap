#!/usr/bin/env python3
"""Патч CPAAProxyEx для бокса smartBox HW501 (Allwinner V821, RV32IMAC/AndeStar v5).

Делает мост /dev/usb_accessory <-> TCP прозрачным для CarLife (аналог hs-ax-aaonly5):
1. onRecvIODatas (0x3bf30, 0x3c1b8, 0x3c1e8): читает сырые байты через read(fd, buf, 0x4000)
   вместо разбора 4-байтного заголовка Android Auto; при EAGAIN/EINTR возвращается без сброса.
2. Таймер простоя (0x37d88): убирает сброс сессии через 6 с / 10 с тишины при живом USB.
3. switch_android (0x355a8): не запускает фейковый GalProxy (libAutoProxy.so).
4. Инициализация режима (0x39500, 0x39524): всегда AA-only (mode=2), без переключения в CarPlay.
5. ACCESSORY=START (0x642a8 -> 0x3c218): игнорирует повторный START, если /dev/usb_accessory открыт.

Каждый патч сверяет исходные байты: чужая сборка CPAAProxyEx сразу даёт стоп.
"""
import sys

VMA_BASE = 0x10000

# (vma, expected_orig_hex, new_hex, description)
PATCHES = [
    (
        0x3BF30,
        "8566aa89aa8593860677114613850a009740feffe78000435b584526",
        "aa89aa8511665685ef608ea46354a0006f008027635405006f00002a",
        "onRecvIODatas: read(fd, buf, 0x4000) вместо socketReader(4)",
    ),
    (
        0x3C1B8,
        "914526859730feffe780407bef601fb22328a452232ab45283d7290003c7",
        "2a8aef60bfb22328a452232ab45203258444ce855286ef8022366ff0ffd0",
        "onRecvIODatas: обновить tcpticks и записать сырые байты в writeAOADatas",
    ),
    (
        0x3C1E8,
        "8965797a93850502d2951008338ac50083270a00938549009387c7ff63e0",
        "ef309ee70841ad456314b5006ff0dfce91456314b5006ff03fce6ff0bfd4",
        "onRecvIODatas: EAGAIN/EINTR -> return, прочие ошибки -> resetAutoConnection",
    ),
    (
        0x37D88,
        "efa0dff5",
        "6ff01fab",
        "watchdog: не рвать активную сессию по 6 с / 10 с простоя",
    ),
    (
        0x355A8,
        "638ce602",
        "13000000",
        "switch_android: не поднимать фейковый GalProxy",
    ),
    (
        0x39500,
        "93073000",
        "93072000",
        "init: PROXY_SUPPORT_CONN_TYPE default = 2 (AA-only)",
    ),
    (
        0x39524,
        "9780feffe780c07b",
        "1305200013000000",
        "init: принудительно LastType = 2 (AA-only)",
    ),
    (
        0x642A8,
        "6ff09fe4",
        "6f701df7",
        "ACCESSORY=START: переход на проверку уже открытого aoa_fd",
    ),
    (
        0x3C218,
        "e780c0156304a4049306040017e6",
        "5c457d576394e7006f70126d8280",
        "ACCESSORY=START: если aoa_fd != -1 -> ret, иначе open_aoa (0x640f0)",
    ),
    (
        0x3A344,
        "6ff09fdf",
        "6f10506e",
        "RFCOMM connect: сразу после type=4 (WifiVersionRequest) отправить type=1 (WifiStartRequest)",
    ),
    (
        0x3C228,
        "130646d597e50c009385c5d517c50c00130505109740feffe78040cd",
        "2285954501468a86eff0cffa2285894501468a86eff00ffa6fd0dfef",
        "RFCOMM connect: отправить type=1 (WifiStartRequest) и type=3 (WifiInfoResponse), затем на 0x3a13c",
    ),
    (
        0x3BFDA,
        "9149",
        "8d49",
        "RFCOMM parser: принимать 4-байтные кадры без payload (T_INFO_REQUEST, buflen >= 4 вместо >= 5)",
    ),
    (
        0x3BA5E,
        "63170622",
        "13000000",
        "RFCOMM type=5: не проверять status==0 при пустом payload, всегда слать type=1 (WifiStartRequest)",
    ),
]


def patch_bytes(data: bytes, patches=PATCHES, label: str = "CPAAProxyEx") -> bytes:
    buf = bytearray(data)
    for vma, orig_hex, new_hex, desc in patches:
        off = vma - VMA_BASE
        orig = bytes.fromhex(orig_hex)
        new = bytes.fromhex(new_hex)
        assert len(orig) == len(new), f"{label} @ {hex(vma)}: длина orig != new"
        cur = bytes(buf[off : off + len(orig)])
        if cur != orig:
            raise ValueError(
                f"СТОП {label} @ {hex(vma)} ({desc}):\n"
                f"  ожидалось: {orig_hex}\n"
                f"  в файле:   {cur.hex()}"
            )
        buf[off : off + len(new)] = new
    return bytes(buf)


def main():
    if len(sys.argv) != 3:
        sys.exit("Использование: patch_hw501_cpaaproxy.py <in CPAAProxyEx> <out CPAAProxyEx>")
    src = open(sys.argv[1], "rb").read()
    dst = patch_bytes(src)
    open(sys.argv[2], "wb").write(dst)
    print(f"OK: {sys.argv[2]} ({len(PATCHES)} патчей)")


if __name__ == "__main__":
    main()
