#!/usr/bin/env python3
"""Патч стоковой libSdCommon.so (AX1800M, MIPS32r2 LE, сборка ax_202610081657): повторный AOA start от ГУ
не разбирает уже поднятый аксессуар (h1838, Chevrolet Monza, aaonly5).

Что было. ГУ через 40–50 мс после первого ACCESSORY_START повторяет запросы AOA (0x33/0x34/0x35) уже
аксессуару; ядро шлёт второй uevent ACCESSORY=START. AoaServicePrivate::ueventMsgProc (0x5e70, this=$s0) в ветке
START (0x5fdc) состояние не проверяет: ставит this+0x18 = 1 («переключаемся»), зовёт
system("/etc/start_accessory.sh") (падает: гаджет уже собран, File exists / busy) и взводит таймер 2,9 с.
USB не переподключается, USB_STATE=CONNECTED не приходит, таймер срабатывает (aoaSwitchTimerProc 0x5aac,
«switch aoa timeout!») → aoaNotify(false) → build_normal_android: аксессуар разобран через 3,03 с, и так по кругу.
Телефон за это время получает от ГУ только первые 0,3–0,5 с обмена.

Правка: START при this+0x18 == 2 (аксессуар поднят) → сразу на эпилог 0x609c. Место — отладочная печать
«AOA start» и перевод строки (два вызова, 0x5fe8–0x600c); $s2 = stdout (0x5fe4) остаётся для печати ниже.
Состояние 2 сбрасывают build_normal_android (0x6918) и run (0x60b4) — следующий START после возврата в
normal android обрабатывается как в стоке. $v0/$v1 свободны: сток в этом месте сразу делает вызов.

Использование: python3 patch_ax_libsdcommon.py <stock libSdCommon.so> <out libSdCommon.so>
"""
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from patch_ax_libsdutils import patch, patch_bytes  # noqa: E402,F401  (общая сверка слов и capstone)

# (vaddr, old_word, new_word, "инструкция ; комментарий") — little-endian MIPS32r2
PATCHES = [
    (0x5fe8, 0x8f84802c, 0x8e030018, 'lw $v1, 0x18($s0) ; состояние AoaServicePrivate'),
    (0x5fec, 0x8f998258, 0x24020002, 'addiu $v0, $zero, 2 ; 2 = аксессуар поднят'),
    (0x5ff0, 0x8e450000, 0x1062002a, 'beq $v1, $v0, 0x609c ; повторный START -> эпилог'),
    (0x5ff4, 0x0320f809, 0x00000000, 'nop ; delay slot; было jalr (печать «AOA start»)'),
    (0x5ff8, 0x248446c0, 0x00000000, 'nop'),
    (0x5ffc, 0x8fbc0010, 0x00000000, 'nop'),
    (0x6000, 0x8e450000, 0x00000000, 'nop'),
    (0x6004, 0x8f998360, 0x00000000, 'nop'),
    (0x6008, 0x0320f809, 0x00000000, 'nop ; было jalr (перевод строки)'),
    (0x600c, 0x2404000a, 0x00000000, 'nop'),
]

if __name__ == "__main__":
    patch(sys.argv[1], sys.argv[2], PATCHES, "libSdCommon")
