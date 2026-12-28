#!/usr/bin/env python3
"""Патч стокового sdDongle (AK3918) → не запускать фейковый AA-клиент бокса.

Таймер FakeAutoImpl::watchBtTimerProc @0x19b1c (телефон не пришёл по BT) взводит флаг h[0x40]. Поток
@0x19b4c по флагу удаляет свой AoaService и делает fork: потомок грузит libSdAutoExt.so из rootfs
(«sd Reverse Auto», AutoSourceImpl/FAE) и по «fake aoa ready» открывает /dev/usb_accessory, чтобы показать
на ГУ экран бокса по AA. ГУ CarLife этот AA не понимает, а аксессуар занят: насос libSdAuto после
перезапуска sdDongle остаётся без USB, телефон подключён по TCP, ГУ молчит (лог Vezel 13.12).

Правка: поток флаг не замечает (одно слово) — fork нет, AoaService основного процесса живёт и сам
переводит гаджет в аксессуар по запросу ГУ.

  0x19b6c  ldrb r3,[r4,#0x40]
  0x19b70  cmp  r3,#0
  0x19b74  bne  0x19b84 (удалить AoaService, fork)  -> NOP

.text: Off=0x9100, Addr=0x19100 (PIE) → файловое смещение = адрес − 0x10000.
Правка проверяет исходное слово; несовпадение → стоп (защита от чужой сборки).

Использование: python3 patch_sddongle.py <stock sdDongle> <out sdDongle>
"""
import sys, struct

# (vaddr, old_word, new_word, комментарий) — little-endian ARM
PATCHES = [
    (0x19b74, 0x1a000002, 0xe1a00000, "bne fork -> NOP (фейковый AA-клиент не запускается)"),
]

TEXT_ADDR, TEXT_OFF, TEXT_SIZE = 0x19100, 0x9100, 0xd78d0


def off(vaddr):
    assert TEXT_ADDR <= vaddr < TEXT_ADDR + TEXT_SIZE, f"{vaddr:#x} вне .text"
    return vaddr - TEXT_ADDR + TEXT_OFF


def main():
    src, dst = sys.argv[1], sys.argv[2]
    data = bytearray(open(src, "rb").read())
    for vaddr, old, new, note in PATCHES:
        o = off(vaddr)
        cur = struct.unpack_from("<I", data, o)[0]
        if cur != old:
            sys.exit(f"СТОП {vaddr:#x}: ждали {old:#010x}, нашли {cur:#010x} — не та сборка sdDongle")
        struct.pack_into("<I", data, o, new)
        print(f"  {vaddr:#06x}: {old:#010x} -> {new:#010x}  {note}")
    open(dst, "wb").write(data)
    print(f"готово: {dst} ({len(data)} Б, {len(PATCHES)} правок)")


if __name__ == "__main__":
    main()
