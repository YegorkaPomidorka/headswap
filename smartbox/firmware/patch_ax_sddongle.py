#!/usr/bin/env python3
"""Патч стокового sdDongle (AX1800M, MIPS32r2 LE, ET_EXEC с 0x400000, сборка ax_202610081657): пересборка USB
при подключении телефона и в состоянии «FA running».

Почему. AA-режим живёт в FakeAutoStateMachine (ctor 0x418450): 1 «FA idle» (обработчик 0x4179c0),
2 «FA running» (0x417818), 3 «FA exit» (0x41794c). ГУ сделало AOA → AoaService.aoaNotify(true) → событие 4 →
start_source_auto (насос USB→телефон) → running. Телефон принят по TCP (libSdAuto 0x66e0, код 3) → событие 2.
В idle оно идёт в stopAutoExtProcesss → switch_board_mode(1,2), в running сток его молча игнорирует.
Насос USB→телефон, пока телефона нет (fd телефона −1, libSdAuto 0x7360), читает USB и выбрасывает прочитанное:
первый запрос ГУ (HU_PROTOCOL_VERSION) теряется, и если ГУ сделало AOA раньше, чем пришёл телефон, сессии нет.
Правка: в running событие 2 тоже зовёт switch_board_mode(1,2) — peripheral-ветка libSdUtils (5b, aaonly2)
дёргает PHY host→device, ГУ перечисляет бокс заново и начинает сессию, когда телефон уже на связи.

Обработчик running переписан целиком (22 слова, 0x417818–0x41786c, размер не меняется):
  событие 3 или 5 → _ftext(&impl->pid) — стоковый выход (switch_board_mode(1,3) + kill + exit(0)), как было;
  событие 2 → switch_board_mode(1,2), вернуть 2 (остаться в running);
  остальное → вернуть 2.
Место найдено так: $gp ставится константой (lui/addiu 0x56cf60 — ET_EXEC, адрес фиксирован) вместо PIC-пролога
из 3 слов; проверка a1 на NULL убрана (StateMachine::run, libSdCommon 0xa37c, всегда передаёт адрес своей копии
события); $ra на время вызова лежит в 8($sp) — домашняя область аргументов вызывающего (o32), StateMachine::run её
не использует, switch_board_mode и mips_switch_usb_mode пишут только в свои кадры. Возврат строго 2: иное число
StateMachine::run ищет в карте состояний и при промахе («State Machine is wrong!») выходит из цикла.

Не патчим (не исполняются в AA-режиме): «echo host > sw_switch_hsotg» в FakeCarplay::init 0x41c98c и
CarplayReverseSessionNotifyStatus 0x41bbec — FakeCarplay создаётся только при типе связи 0 (CarlinkManager
0x4176e4), для AA тип 1 и создаётся только FakeAuto; смена режима — destory_dev.sh + reboot (libSdCommon 0xe120).

aaonly3 (порт patch_sddongle.py, ARM 0x19b74): таймер FakeAutoImpl::watchBtTimerProc @0x417d98 взводит h+0x40
(и ставит sys.auto.ext.showui=1, sync — это остаётся). Поток @0x417de8 (без символа) по флагу удаляет AoaService
h+0x14 и делает fork → new_auto_ext_handle_wrapper @0x4193b4 (libSdAutoExt.so). 0x417e28 bnez → nop: флаг не
замечается, AoaService(0) из ctor @0x4187bc живёт (удаляется ещё только в деструкторе @0x417fac) и сам по uevent
зовёт /etc/start_accessory.sh (libSdCommon ueventMsgProc 0x604c, от аргумента ctor не зависит). Событие 2 в idle
тогда идёт в stopAutoExtProcesss по ветке «AoaService есть» → switch_board_mode(1,2), как в running.

Использование: python3 patch_ax_sddongle.py <stock sdDongle> <out sdDongle>
"""
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from patch_ax_libsdutils import patch, patch_bytes  # noqa: E402,F401  (общая сверка слов и capstone)

# (vaddr, old_word, new_word, "инструкция ; комментарий") — little-endian MIPS32r2
PATCHES = [
    (0x417818, 0x3c1c0015, 0x3c1c0057, 'lui $gp, 0x57 ; $gp = 0x56cf60 константой (ET_EXEC)'),
    (0x41781c, 0x279c5748, 0x279ccf60, 'addiu $gp, $gp, -0x30a0'),
    (0x417820, 0x0399e021, 0x8ca20000, 'lw $v0, ($a1) ; код события'),
    (0x417824, 0x10a00010, 0x24030003, 'addiu $v1, $zero, 3'),
    (0x417828, 0x00000000, 0x1043000c, 'beq $v0, $v1, 0x41785c ; 3 (обрыв телефона) -> стоковый выход'),
    (0x41782c, 0x8ca20000, 0x24030005, 'addiu $v1, $zero, 5'),
    (0x417830, 0x2c430003, 0x1043000a, 'beq $v0, $v1, 0x41785c ; 5 (насос USB встал) -> стоковый выход'),
    (0x417834, 0x1460000c, 0x24030002, 'addiu $v1, $zero, 2'),
    (0x417838, 0x2403fffd, 0x14430006, 'bne $v0, $v1, 0x417854 ; не 2 -> вернуть 2'),
    (0x41783c, 0x2442fffd, 0x8f999e70, 'lw $t9, -0x6190($gp) ; delay: GOT switch_board_mode'),
    (0x417840, 0x00431024, 0xafbf0008, 'sw $ra, 8($sp) ; ra в домашнюю область аргументов вызывающего'),
    (0x417844, 0x14400008, 0x24040001, 'addiu $a0, $zero, 1'),
    (0x417848, 0x8f998018, 0x0320f809, 'jalr $t9 ; switch_board_mode(1, 2): пересборка USB (libSdUtils 5b)'),
    (0x41784c, 0x8c840004, 0x24050002, 'addiu $a1, $zero, 2 ; delay: mode 2 = peripheral'),
    (0x417850, 0x27bdffe0, 0x8fbf0008, 'lw $ra, 8($sp)'),
    (0x417854, 0x27396d90, 0x03e00008, 'jr $ra'),
    (0x417858, 0xafbc0010, 0x24020002, 'addiu $v0, $zero, 2 ; delay: остаться в «FA running»'),
    (0x41785c, 0xafbf001c, 0x8f998018, 'lw $t9, -0x7fe8($gp) ; выход: страница 0x410000'),
    (0x417860, 0x0411fd4b, 0x8c840004, 'lw $a0, 4($a0) ; impl'),
    (0x417864, 0x24840044, 0x27396d90, 'addiu $t9, $t9, 0x6d90 ; t9 = _ftext (его пролог считает $gp от t9)'),
    (0x417868, 0x03e00008, 0x0411fd49, 'bal 0x416d90 ; _ftext: switch_board_mode(1,3), kill, exit(0) — не возвращается'),
    (0x41786c, 0x24020002, 0x24840044, 'addiu $a0, $a0, 0x44 ; delay: &impl->pid autoExt'),
    # aaonly3: поток FakeAutoImpl @0x417de8 не замечает флаг watchBtTimerProc (h+0x40) — нет delete AoaService
    # и fork в new_auto_ext_handle_wrapper (фейковый AA-клиент libSdAutoExt.so занимал /dev/usb_accessory).
    # Delay slot 0x417e2c (lw $t9, GOT sleep) стоковый: с nop поток идёт в sleep(1) и дальше по циклу.
    (0x417e28, 0x14400005, 0x00000000, 'nop ; bnez $v0, 0x417e40 (флаг h+0x40 -> delete AoaService, fork) -> nop'),
]

if __name__ == "__main__":
    patch(sys.argv[1], sys.argv[2], PATCHES, "sdDongle")
