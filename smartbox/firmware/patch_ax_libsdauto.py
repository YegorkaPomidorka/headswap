#!/usr/bin/env python3
"""Патч стоковой libSdAuto.so (AX1800M, MIPS32r2 LE, сборка ax_202610081657) — порт patch_libsdauto.py (ARM).

Смысл тот же, что у ARM-патча (см. его docstring и README):
  1) USB(ГУ)→телефон dongle_usb_data_proc @0x71b0: read(до 32 КБ) → writen(n) вместо readn(4)+разбор;
     учёт чтений стоковый (0x7310: usb_read_count++, простой=0, перевзвод таймера 2 с);
     ошибка чтения USB → fd=-1, close, usleep 0,2 с, open /dev/usb_accessory, лог «/dev/usb_accessory:9984 fd=N»,
     обратно в цикл (код в мёртвом участке старого разбора 0x7280–0x72e8).
  2) телефон→USB, статическая функция @0x5b10 (зовётся bal из 0x5dd8 и 0x67fc, обе ждут >=0): одно сообщение
     CarLife за вызов — заголовок 8 Б отдельным writen в USB, тело кусками <=16384 отдельными writen. Сбой записи
     в USB не обрыв (результат writen не смотрим), fd USB=-1 — не пишем. Обрыв телефона (readn != ждали) → -1.
     Буфер h+0x28 = 64 КБ (dongle_init: h+0x2c=0x10000), кусок 16 КБ влезает.
     shortcut: длина тела не проверяется на потолок (как на ARM); добавить, если в бокс пойдёт не только Headswap.
  3) сокет телефона после accept: TCP_KEEPCNT(6) → TCP_NODELAY(1) (0x6400). level уже IPPROTO_TCP=6, значение
     *(sp+0x30)=3. На MIPS другие только SOL_SOCKET=0xffff и SO_KEEPALIVE=8 — их не трогаем.
  4) сторож watchUsbAutoTimerProc (статическая @0x70b8): 0x7128 bnez → b, простой чтения USB не ведёт к exit(0).
  5) aaonly3: start_timer(mWlAutoWatchTimer, 0, 20000) @0x7e1c → 60000 мс (на ARM литерал 0x7ae0); выход
     сторожа watchWlAutoTimerProc @0x6ffc оставлен, меняется только время.

MIPS PIC: каждый вызов — lw $t9,GOT($gp); jalr $t9; delay slot; после вызова lw $gp со стека (0x10 в насосе
телефон→USB, 0x18 в dongle_usb_data_proc), как в стоковом коде. GOT-слоты (смещения от $gp) — те, что сток уже
использует: readn -0x7f80, read -0x7f7c, close -0x7f74, putchar -0x7f54, printf -0x7f34, writen -0x7ef8,
usleep -0x7e8c, open -0x7e18. Слова собраны keystone (.set mips32r2) и проверены обратно capstone;
patch() ещё раз сверяет каждое новое слово с текстом инструкции, если capstone установлен.

Каждая правка проверяет исходное слово; несовпадение → стоп (защита от чужой сборки).
vaddr → смещение в файле по секциям (pyelftools).

Использование: python3 patch_ax_libsdauto.py <stock libSdAuto.so> <out libSdAuto.so>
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
    # --- насос телефон→USB @0x5b10 ---
    (0x5b48, 0x24060004, 0x24060008, 'addiu $a2, $zero, 8 ; readn(fd телефона, sp+0x18, 8): заголовок CarLife [chan u32][len u32 BE]'),
    (0x5b54, 0x24030004, 0x24030008, 'addiu $v1, $zero, 8 ; ждём ровно 8 (дальше стоковые beq 0x5b7c / печать ошибки)'),
    (0x5b74, 0x10000015, 0x10000023, 'b 0x5c04 ; ошибка заголовка -> ERR (putchar, -1); delay стоковый lw $gp'),
    (0x5b7c, 0x97b0001a, 0x8e24001c, 'lw $a0, 0x1c($s1) ; fd USB'),
    (0x5b80, 0x93a20019, 0x2403ffff, 'addiu $v1, $zero, -1'),
    (0x5b84, 0x8e26002c, 0x10830005, 'beq $a0, $v1, 0x5b9c ; fd=-1: заголовок не пишем'),
    (0x5b88, 0x7c1080a0, 0x8f998108, 'lw $t9, -0x7ef8($gp) ; delay: GOT writen'),
    (0x5b8c, 0x3210ffff, 0x02602825, 'move $a1, $s3 ; заголовок sp+0x18'),
    (0x5b90, 0x30420003, 0x0320f809, 'jalr $t9 ; writen(usb, hdr, 8): заголовок отдельной передачей'),
    (0x5b94, 0x38420001, 0x24060008, 'addiu $a2, $zero, 8 ; delay: 8'),
    (0x5b98, 0x26030004, 0x8fbc0010, 'lw $gp, 0x10($sp)'),
    (0x5b9c, 0x0062800a, 0x8fb0001c, 'lw $s0, 0x1c($sp) ; len (BE)'),
    (0x5ba0, 0x26120004, 0x7c1080a0, 'wsbh $s0, $s0'),
    (0x5ba4, 0x00d2102b, 0x00308402, 'rotr $s0, $s0, 0x10 ; s0 = осталось тела'),
    (0x5ba8, 0x1040000d, 0x1a000014, 'blez $s0, 0x5bfc ; LOOP: тело кончилось -> DONE'),
    (0x5bac, 0x8f99818c, 0x24124000, 'addiu $s2, $zero, 0x4000 ; delay: потолок куска 16384'),
    (0x5bb0, 0x8f84802c, 0x0212102a, 'slt $v0, $s0, $s2'),
    (0x5bb4, 0x02002825, 0x0202900b, 'movn $s2, $s0, $v0 ; s2 = min(s0, 0x4000)'),
    (0x5bb8, 0x2484f248, 0x8f998080, 'lw $t9, -0x7f80($gp) ; GOT readn'),
    (0x5bbc, 0x8f9980cc, 0x8e24000c, 'lw $a0, 0xc($s1) ; fd телефона'),
    (0x5bc0, 0x0320f809, 0x8e250028, 'lw $a1, 0x28($s1) ; буфер (64 КБ, h+0x2c=0x10000)'),
    (0x5bc4, 0x00000000, 0x0320f809, 'jalr $t9 ; readn(phone, buf, s2)'),
    (0x5bc8, 0x8fbc0010, 0x02403025, 'move $a2, $s2 ; delay'),
    (0x5bcc, 0x8f9980ac, 0x8fbc0010, 'lw $gp, 0x10($sp)'),
    (0x5bd0, 0x0320f809, 0x1452000c, 'bne $v0, $s2, 0x5c04 ; обрыв телефона -> ERR (-1, как сток)'),
    (0x5bd4, 0x2404000a, 0x8e24001c, 'lw $a0, 0x1c($s1) ; delay: fd USB'),
    (0x5bd8, 0x1000001b, 0x2403ffff, 'addiu $v1, $zero, -1'),
    (0x5bdc, 0x2402ffff, 0x10830005, 'beq $a0, $v1, 0x5bf4 ; fd=-1: кусок не пишем'),
    (0x5be0, 0x8e240028, 0x8f998108, 'lw $t9, -0x7ef8($gp) ; delay: GOT writen'),
    (0x5be4, 0x24060004, 0x8e250028, 'lw $a1, 0x28($s1)'),
    # 0x5be8 jalr $t9 — стоковое слово совпало: writen(usb, buf, s2), результат не смотрим
    (0x5bec, 0x02602825, 0x02403025, 'move $a2, $s2 ; delay'),
    # 0x5bf0 lw $gp, 0x10($sp) — стоковое слово совпало
    (0x5bf4, 0x8e250028, 0x1000ffec, 'b 0x5ba8 ; NEXT -> LOOP'),
    (0x5bf8, 0x8e24000c, 0x02128023, 'subu $s0, $s0, $s2 ; delay: s0 -= кусок'),
    (0x5bfc, 0x8f998080, 0x10000012, 'b 0x5c48 ; DONE -> стоковый эпилог'),
    (0x5c00, 0x02003025, 0x00001025, 'move $v0, $zero ; delay: вернуть 0 (вызывающие 0x5de0/0x6804 ждут >=0)'),
    (0x5c04, 0x0320f809, 0x8f9980ac, 'lw $t9, -0x7f54($gp) ; ERR: GOT putchar'),
    (0x5c08, 0x24a50004, 0x0320f809, 'jalr $t9'),
    (0x5c0c, 0x12020006, 0x2404000a, "addiu $a0, $zero, 0xa ; delay: '\\n'"),
    (0x5c10, 0x8fbc0010, 0x1000000d, 'b 0x5c48 ; -> эпилог'),
    (0x5c14, 0x8f84802c, 0x2402ffff, 'addiu $v0, $zero, -1 ; delay: вернуть -1 (стоковый выход)'),
    # --- сокет телефона ---
    (0x6400, 0x24060006, 0x24060001, 'addiu $a2, $zero, 1 ; optname TCP_NODELAY(1) вместо TCP_KEEPCNT(6); level уже IPPROTO_TCP(6), значение *(sp+0x30)=3'),
    # --- сторож watchUsbAutoTimerProc @0x70b8 ---
    (0x7128, 0x1440000c, 0x1000000c, 'b 0x715c ; вместо bnez: простой чтения USB не ведёт к exit(0)'),
    # --- dongle_usb_data_proc @0x71b0 (USB→телефон) ---
    (0x7250, 0x8f998080, 0x8f998084, 'lw $t9, -0x7f7c($gp) ; GOT read вместо readn (delay стокового beqz)'),
    (0x7258, 0x24060004, 0x34068000, 'ori $a2, $zero, 0x8000 ; читать до 32 КБ (буфер sp+0x20 ровно 0x8000)'),
    (0x7270, 0x10000020, 0x10000003, 'b 0x7280 ; ошибка чтения USB -> REOPEN, не выход'),
    (0x7278, 0x97b00022, 0x10000025, 'b 0x7310 ; учёт: usb_read_count++, простой=0, перевзвод таймера 2 с -> writen'),
    (0x727c, 0x93a20021, 0x2450fffc, 'addiu $s0, $v0, -4 ; delay: s0=n-4, стоковый writen пишет s0+4 = n'),
    (0x7280, 0x7c1080a0, 0x8e44001c, 'lw $a0, 0x1c($s2) ; REOPEN: старый fd'),
    (0x7284, 0x3210ffff, 0x2402ffff, 'addiu $v0, $zero, -1'),
    (0x7288, 0x30420003, 0xae42001c, 'sw $v0, 0x1c($s2) ; fd=-1: реверс не пишет в мёртвый fd'),
    (0x728c, 0x38420001, 0x8f99808c, 'lw $t9, -0x7f74($gp) ; GOT close'),
    (0x7290, 0x26030004, 0x0320f809, 'jalr $t9 ; close(старый)'),
    (0x7294, 0x0062800a, 0x00000000, 'nop'),
    (0x7298, 0x2e027ffd, 0x8fbc0018, 'lw $gp, 0x18($sp)'),
    (0x729c, 0x1440000d, 0x8f998174, 'lw $t9, -0x7e8c($gp) ; GOT usleep'),
    (0x72a0, 0x8f998080, 0x0320f809, 'jalr $t9 ; usleep(0x30000) ~0,2 с'),
    (0x72a4, 0x8f84802c, 0x3c040003, 'lui $a0, 3 ; delay'),
    (0x72a8, 0x8f9980cc, 0x8fbc0018, 'lw $gp, 0x18($sp)'),
    (0x72ac, 0x24027ffc, 0x8f84802c, 'lw $a0, -0x7fd4($gp) ; страница строк 0x10000'),
    (0x72b0, 0xafa20010, 0x8f9981e8, 'lw $t9, -0x7e18($gp) ; GOT open'),
    (0x72b4, 0x02003825, 0x2484f8e0, 'addiu $a0, $a0, -0x720 ; "/dev/usb_accessory" @0xf8e0'),
    (0x72b8, 0x24060166, 0x0320f809, 'jalr $t9 ; open(path, O_RDWR)'),
    (0x72bc, 0x2625fa00, 0x24050002, 'addiu $a1, $zero, 2 ; delay: O_RDWR'),
    (0x72c0, 0x0320f809, 0x8fbc0018, 'lw $gp, 0x18($sp)'),
    (0x72c4, 0x2484f704, 0xae42001c, 'sw $v0, 0x1c($s2) ; новый fd или -1'),
    (0x72c8, 0x8fbc0018, 0x00403825, 'move $a3, $v0'),
    (0x72cc, 0x1000002f, 0x8f84802c, 'lw $a0, -0x7fd4($gp)'),
    (0x72d0, 0x8f84802c, 0x8f9980cc, 'lw $t9, -0x7f34($gp) ; GOT printf'),
    (0x72d4, 0x8e44001c, 0x2485f8e0, 'addiu $a1, $a0, -0x720 ; "/dev/usb_accessory"'),
    (0x72d8, 0x02003025, 0x2484f3f0, 'addiu $a0, $a0, -0xc10 ; "%s:%d fd=%d\\n" @0xf3f0'),
    # 0x72dc jalr $t9 — стоковое слово совпало: printf, метка переоткрытия в логе
    (0x72e0, 0x02e02825, 0x24062700, 'addiu $a2, $zero, 0x2700 ; delay: 9984'),
    (0x72e4, 0x1c40000a, 0x1000ffd8, 'b 0x7248 ; обратно в цикл насоса (проверка флага работы)'),
    # 0x72e8 lw $gp, 0x18($sp) — стоковое слово совпало (delay)
    # --- aaonly3: тайм-аут mWlAutoWatchTimer (h+0x34) 20000 -> 60000 мс, порт ARM-литерала 0x7ae0. Сторож
    #     watchWlAutoTimerProc @0x6ffc делает exit(0), если телефон не подключился по TCP; рукопожатие BT 17 с
    #     + вход в Wi-Fi 5 с не успевали (Vezel 13.12). 0xea60 > 0x7fff: addiu расширил бы знак (-5536), только ori ---
    (0x7e1c, 0x24064e20, 0x3406ea60, 'ori $a2, $zero, 0xea60 ; start_timer(h+0x34, 0, 60000)'),
]

if __name__ == "__main__":
    patch(sys.argv[1], sys.argv[2], PATCHES, "libSdAuto")
