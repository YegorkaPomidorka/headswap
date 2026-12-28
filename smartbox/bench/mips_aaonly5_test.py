#!/usr/bin/env python3
"""Стенд без бокса: правка hs-ax-aaonly5 (AX1800M) — повторный ACCESSORY=START в libSdCommon (h1838).

AoaServicePrivate::ueventMsgProc исполняется с 0x5ea0 (сразу после parse_event, событие в $v0 = 1 START).
Пакет: состояние 2 (аксессуар поднят) → ни одного вызова, состояние остаётся 2; состояние −1 → как сток.
Сток: в обоих состояниях system("/etc/start_accessory.sh"), состояние 1, start_timer(…, 2900).

Использование: python mips_aaonly5_test.py <сток libSdCommon.so> <патченая libSdCommon.so>
"""
import os
import sys

from unicorn.mips_const import (UC_MIPS_REG_V0, UC_MIPS_REG_SP, UC_MIPS_REG_GP, UC_MIPS_REG_S0)

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from mips_pump_test import Box, BASE, HEAP, STACK, RET  # noqa: E402

AFTER_PARSE, START = 0x5ea0, 1


class Rec(dict):
    """Любой импорт — заглушка, записывающая вызов."""
    def __init__(self, box):
        super().__init__()
        self.box = box

    def get(self, name, default=None):
        return lambda *a: self.box.calls.append((name, a)) or 0


def start_event(path, state):
    box = Box(path)
    box.hooks = Rec(box)
    uc, this, sp = box.uc, HEAP, STACK - 0x200
    box.w32(this + 0x18, state)
    box.w32(this + 0x20, 0x7777)  # таймер переключения
    box.w32(sp + 0x10, box.gp)
    box.w32(sp + 0x24, RET)
    for r, v in ((UC_MIPS_REG_SP, sp), (UC_MIPS_REG_GP, box.gp), (UC_MIPS_REG_S0, this), (UC_MIPS_REG_V0, START)):
        uc.reg_write(r, v)
    uc.emu_start(BASE + AFTER_PARSE, RET, count=10_000)
    assert uc.reg_read(UC_MIPS_REG_SP) == sp + 0x28, "кадр не снят"
    names = [n for n, _ in box.calls]
    timers = [a[2] for n, a in box.calls if n == "start_timer"]
    return names, timers, box.s32(this + 0x18)


def main():
    sys.stdout.reconfigure(encoding="utf-8")
    stock, ours = sys.argv[1], sys.argv[2]
    for state in (2, -1):
        names, timers, st = start_event(stock, state)
        assert "system" in names and timers == [2900] and st == 1, (state, names, timers, st)
    names, timers, st = start_event(ours, 2)
    assert names == [] and st == 2, (names, st)
    names, timers, st = start_event(ours, -1)
    assert "system" in names and timers == [2900] and st == 1, (names, timers, st)
    print("ok: повторный START при поднятом аксессуаре игнорируется, первый — как в стоке")


if __name__ == "__main__":
    main()
