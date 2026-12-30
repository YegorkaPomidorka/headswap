#!/usr/bin/env python3
"""Сборка hs-hw501-aaonly1.tar для бокса smartBox HW501 из стокового hw501_v131.tar.

Распаковывает app.img (Squashfs 4.0, xz, блок 256 КиБ), патчит только bin/CPAAProxyEx
через patch_hw501_cpaaproxy.py, собирает app.img обратно с теми же параметрами Squashfs
(UpdateServer, web/ и blueware не трогаем), пересчитывает appmd5sum.txt и пакует tar
с заголовками стока.

Требует unsquashfs и mksquashfs (squashfs-tools).
Использование: python3 build_hw501.py <hw501_v131.tar> <out hs-hw501-aaonly1.tar>
"""
import hashlib
import os
import subprocess
import sys
import tempfile

from patch_hw501_cpaaproxy import patch_bytes

STOCK_MD5 = "ef101896b519cbdcb74e5636bee1396a"
STOCK_APP_IMG_MAX = 4472832
STOCK_MKFS_TIME = "1793350495"  # 2026-10-30 08:54:55 UTC (как в стоковом app.img)


def members(tar: bytes):
    out, off = [], 0
    while off + 512 <= len(tar) and tar[off : off + 512] != b"\0" * 512:
        h = tar[off : off + 512]
        size = int(h[124:136].strip(b"\0 "), 8)
        name = h[:100].rstrip(b"\0").decode()
        out.append((h, name, tar[off + 512 : off + 512 + size]))
        off += 512 + (size + 511) // 512 * 512
    return out


def tar_header(stock_h: bytes, size: int) -> bytes:
    h = bytearray(stock_h)
    h[124:136] = b"%011o\0" % size
    h[148:156] = b" " * 8
    h[148:156] = b"%06o\0 " % sum(h)
    return bytes(h)


def build_tar(stock_path: str, out_path: str):
    stock_tar = open(stock_path, "rb").read()
    if hashlib.md5(stock_tar).hexdigest() != STOCK_MD5:
        sys.exit(f"СТОП: md5 {stock_path} не {STOCK_MD5} — не тот сток HW501 v131")

    items = members(stock_tar)
    by_name = {name: (h, data) for h, name, data in items}
    if "app.img" not in by_name or "appmd5sum.txt" not in by_name:
        sys.exit("СТОП: в архиве нет app.img или appmd5sum.txt")

    with tempfile.TemporaryDirectory() as td:
        in_img = os.path.join(td, "stock_app.img")
        root = os.path.join(td, "rootfs")
        out_img = os.path.join(td, "patched_app.img")
        open(in_img, "wb").write(by_name["app.img"][1])

        subprocess.run(["unsquashfs", "-no-progress", "-d", root, in_img], check=True)

        cpaa = os.path.join(root, "bin", "CPAAProxyEx")
        patched_bin = patch_bytes(open(cpaa, "rb").read())
        open(cpaa, "wb").write(patched_bin)

        subprocess.run(
            [
                "mksquashfs",
                root,
                out_img,
                "-comp", "xz",
                "-b", "262144",
                "-all-root",
                "-no-xattrs",
                "-no-progress",
                "-mkfs-time", STOCK_MKFS_TIME,
                "-all-time", STOCK_MKFS_TIME,
            ],
            check=True,
        )

        new_img = open(out_img, "rb").read()
        if len(new_img) > STOCK_APP_IMG_MAX:
            sys.exit(f"СТОП: новый app.img ({len(new_img)} Б) больше стокового ({STOCK_APP_IMG_MAX} Б)")
        new_md5 = hashlib.md5(new_img).hexdigest()
        new_md5_txt = (new_md5 + "\n").encode("ascii")

    out = bytearray()
    for h, name, data in items:
        if name == "app.img":
            data = new_img
        elif name == "appmd5sum.txt":
            data = new_md5_txt
        out += tar_header(h, len(data)) + data + b"\0" * (-len(data) % 512)
    out += b"\0" * 1024

    open(out_path, "wb").write(out)
    print(f"{out_path}: {len(out)} Б, md5 {hashlib.md5(out).hexdigest()} (app.img: {len(new_img)} Б, md5 {new_md5})")


def main():
    if len(sys.argv) != 3:
        sys.exit("Использование: build_hw501.py <hw501_v131.tar> <out hs-hw501-aaonly1.tar>")
    build_tar(sys.argv[1], sys.argv[2])


if __name__ == "__main__":
    main()
