#!/usr/bin/env python3
"""Патч стоковой libSdUtils.so (AX1800M, MIPS32r2 LE, сборка ax_202610081657) — порт patch_libsdutils.py (ARM).

Какая ветка работает на AX (дизасм, не по имени): sdDongle и libSdCommon (sd_switch_usb_mode) зовут
switch_board_mode(idx, mode) @0x7b90, а та без всякого выбора — через GOT в mips_switch_usb_mode
(mode 2 → a0=0 peripheral, mode 3 → a0=1 host). Выбор — константа сборки: на ARM та же функция зовёт
ak3918_switch_usb_mode (bl в PLT), строк платформы и свойств в развилке нет.

mips_switch_usb_mode @0x743c: развилка 0x7484 bnez $s2 (mode != 0 → host). Обе ветки делают
access(sw_switch_hsotg) и system(«echo device|host > /sys/devices/platform/apb/10000000.otg_new_phy/sw_switch_hsotg»).
configfs/UDC в этой ветке нет: роль переключает PHY OTG.

Правка 5a (порт): 0x7484 bnez → nop. mode=3 (host) тоже идёт в peripheral: «echo device > …sw_switch_hsotg»
вместо «echo host» — OTG не уходит в host, AOA-линк к ГУ не рвётся. Delay slot (lw $t9, puts) общий для обеих
веток, его не трогаем.

Правка 5b (порт, aaonly2): пересборка USB через PHY. На ARM 5b — «echo > UDC» перед bind; в mips-ветке UDC нет,
роль меняет только sw_switch_hsotg. Аналог: peripheral-ветка после access() делает
system(«echo host > …sw_switch_hsotg») → usleep(0xf0000 ≈ 1 с) → стоковые strcpy+system(«echo device > …»).
Подтяжка D+ пропадает на ~1 с, ГУ видит отключение и заново перечисляет бокс (гаджет остаётся в accessory-режиме,
uevent DISCONNECTED/CONNECTED при AoaService.state=2 libSdCommon игнорирует — второго aoaNotify нет). Слова
0x74bc–0x74e0: стоковые «lw a1,стр.; b 0x74f8; addiu a1,device» и начало мёртвой после 5a host-ветки.
$s1 = страница строк 0x20000 (0x7480, callee-saved): host = $s1+0x1190, device = $s1+0x112c. GOT: system −0x7da0,
usleep −0x7d40 (оба стоковые слоты libSdUtils). После каждого вызова lw $gp,0x10($sp), как в стоке.
Кто зовёт peripheral в AA-режиме: FakeAutoImpl::stopAutoExtProcesss (событие 2 = телефон принят по TCP, в
состоянии idle) → switch_board_mode(1,2); то же событие в running — правка sdDongle (patch_ax_sddongle.py);
build_normal_android после таймаута AOA; выход _ftext (mode 3 → 5a). На старте AA-режима peripheral не зовётся
(AoaService(0)), поэтому лишних дёрганий при загрузке нет.

Правка проверяет исходное слово; несовпадение → стоп (защита от чужой сборки).

Использование: python3 patch_ax_libsdutils.py <stock libSdUtils.so> <out libSdUtils.so>
"""
import io, sys, struct

from elftools.elf.elffile import ELFFile


def file_off(elf, vaddr):
    """vaddr -> смещение в файле по секции, куда попадает адрес (на MIPS Addr != Off возможно)."""
    for sec in elf.iter_sections():
        a, sz = sec["sh_addr"], sec["sh_size"]
        if a and a <= vaddr < a + sz and sec["sh_type"] != "SHT_NOBITS":
            assert sec.name == ".text", f"{vaddr:#x} в {sec.name}, не в .text"
            return vaddr - a + sec["sh_offset"]
    sys.exit(f"СТОП {vaddr:#x}: нет в файле")


def check_asm(vaddr, word, text):
    """Новое слово дизассемблируется ровно в текст до ';' (capstone, MIPS32 LE). Нет capstone — пропуск."""
    try:
        from capstone import Cs, CS_ARCH_MIPS, CS_MODE_MIPS32, CS_MODE_LITTLE_ENDIAN
    except ImportError:
        return
    ins = list(Cs(CS_ARCH_MIPS, CS_MODE_MIPS32 | CS_MODE_LITTLE_ENDIAN).disasm(struct.pack("<I", word), vaddr))
    got = f"{ins[0].mnemonic} {ins[0].op_str}".strip() if ins else "?"
    want = text.split(" ; ")[0].strip()
    if got != want:
        sys.exit(f"СТОП {vaddr:#x}: слово {word:#010x} = «{got}», в таблице «{want}»")


def patch(src, dst, patches, name):
    sys.stdout.reconfigure(encoding="utf-8")
    data = patch_bytes(open(src, "rb").read(), patches, name)
    open(dst, "wb").write(data)
    print(f"готово: {dst} ({len(data)} Б, {len(patches)} правок)")


def patch_bytes(src, patches, name):
    data = bytearray(src)
    elf = ELFFile(io.BytesIO(src))
    if elf["e_machine"] != "EM_MIPS" or not elf.little_endian:
        sys.exit(f"СТОП: не MIPS LE — это не AX1800M-сборка {name}")
    for vaddr, old, new, note in patches:
        o = file_off(elf, vaddr)
        cur = struct.unpack_from("<I", data, o)[0]
        if cur != old:
            sys.exit(f"СТОП {vaddr:#x}: ждали {old:#010x}, нашли {cur:#010x} — не та сборка {name}")
        check_asm(vaddr, new, note)
        struct.pack_into("<I", data, o, new)
        print(f"  {vaddr:#06x}: {old:#010x} -> {new:#010x}  {note}")
    return bytes(data)

# (vaddr, old_word, new_word, "инструкция ; комментарий") — little-endian MIPS32r2
PATCHES = [
    (0x7484, 0x16400010, 0x00000000, 'nop ; bnez $s2,0x74c8 (host) -> nop: mode!=0 тоже идёт в peripheral (echo device > sw_switch_hsotg)'),
    # 5b: пересборка USB — host, пауза ~1 с, затем стоковый «echo device»
    (0x74bc, 0x8f85802c, 0x8f998260, 'lw $t9, -0x7da0($gp) ; GOT system'),
    (0x74c0, 0x1000000d, 0x0320f809, 'jalr $t9 ; system("echo host > …sw_switch_hsotg")'),
    (0x74c4, 0x24a5112c, 0x26241190, 'addiu $a0, $s1, 0x1190 ; delay: "echo host > …" @0x21190'),
    (0x74c8, 0x8f84802c, 0x8fbc0010, 'lw $gp, 0x10($sp)'),
    (0x74cc, 0x0320f809, 0x8f9982c0, 'lw $t9, -0x7d40($gp) ; GOT usleep'),
    (0x74d0, 0x2484117c, 0x0320f809, 'jalr $t9 ; usleep(0xf0000) ~1 с: ГУ видит отключение'),
    (0x74d4, 0x8fbc0010, 0x3c04000f, 'lui $a0, 0xf ; delay: 983040 мкс'),
    (0x74d8, 0x00002825, 0x8fbc0010, 'lw $gp, 0x10($sp)'),
    (0x74dc, 0x8f99816c, 0x10000006, 'b 0x74f8 ; стоковые strcpy+system'),
    (0x74e0, 0x0320f809, 0x2625112c, 'addiu $a1, $s1, 0x112c ; delay: "echo device > …" @0x2112c'),
]

if __name__ == "__main__":
    patch(sys.argv[1], sys.argv[2], PATCHES, "libSdUtils")
