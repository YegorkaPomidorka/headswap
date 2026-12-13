#!/usr/bin/env python3
"""Стенд без бокса: правки hs-ax-aaonly3 (AX1800M) — тайм-аут mWlAutoWatchTimer и поток FakeAutoImpl в sdDongle.

Проверки (пакет):
  libSdAuto 0x7dd8–0x7e30 (взвод сторожа Wi-Fi): set_timer_timeout_callback(h+0x34, watchWlAutoTimerProc @0x6ffc),
    start_timer(h+0x34, 0, 60000). Сторож 0x6ffc: fd телефона −1 → exit, живой fd → нет (выход оставлен).
  sdDongle поток @0x417de8 при взведённом флаге h+0x40: ни ~AoaService, ни delete, ни fork; h+0x14 цел; поток
    выходит, когда снят флаг работы h+0x18.
Контроль (сток): start_timer(…, 20000); поток по флагу зовёт ~AoaService(h+0x14), delete, fork, h+0x14 = 0.

Использование: python mips_aaonly3_test.py <каталог стока AX> <каталог распакованного пакета>
"""
import os
import struct
import sys

from elftools.elf.elffile import ELFFile
from unicorn import Uc, UC_ARCH_MIPS, UC_MODE_MIPS32, UC_MODE_LITTLE_ENDIAN, UC_HOOK_CODE
from unicorn.mips_const import (UC_MIPS_REG_A0, UC_MIPS_REG_A1, UC_MIPS_REG_A2, UC_MIPS_REG_V0, UC_MIPS_REG_SP,
                                UC_MIPS_REG_RA, UC_MIPS_REG_T9, UC_MIPS_REG_GP, UC_MIPS_REG_S0, UC_MIPS_REG_S2,
                                UC_MIPS_REG_S5)

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from mips_pump_test import Box, Exit, common_hooks, BASE, HEAP, STACK  # noqa: E402

WL_TIMER_FROM, WL_TIMER_TO, WATCH_WL = 0x7dd8, 0x7e30, 0x6ffc


def wl_timer(path):
    """Участок взвода mWlAutoWatchTimer; вернёт вызовы таймеров."""
    box = Box(path)
    common_hooks(box)
    log = []
    box.hooks.update(set_timer_timeout_callback=lambda t, cb, arg, _: log.append(("callback", t, cb - BASE, arg)),
                     start_timer=lambda t, a1, ms, _: log.append(("start_timer", t, a1, ms)))
    uc, h, sp = box.uc, HEAP, STACK - 0x200
    box.w32(h + 0x34, 0x7777)  # mWlAutoWatchTimer
    box.w32(sp + 0x20, box.gp)  # стоковый слот $gp кадра
    for r, v in ((UC_MIPS_REG_SP, sp), (UC_MIPS_REG_GP, box.gp), (UC_MIPS_REG_S0, h), (UC_MIPS_REG_S5, BASE),
                 (UC_MIPS_REG_S2, BASE)):
        uc.reg_write(r, v)
    uc.emu_start(BASE + WL_TIMER_FROM, BASE + WL_TIMER_TO, count=10_000)
    return log, h


def watch_wl(path, phone_fd):
    box = Box(path)
    common_hooks(box)
    box.w32(HEAP + 0xc, phone_fd)
    box.call(WATCH_WL, HEAP)
    return box.calls  # [("exit",)] если сторож вышел


# sdDongle: ET_EXEC; заглушки, куча и стек — ниже 0x400000
D_GP, D_THREAD, D_CHILD = 0x56cf60, 0x417de8, 0x4193b4
D_STUB, D_HEAP, D_STACK, D_RET = 0x300000, 0x310000, 0x380000, 0x320000
GOT = {"sleep": -0x616c, "~AoaService": -0x63a4, "delete": -0x6320, "fork": -0x60dc,
       "__errno_location": -0x62b8, "strerror": -0x6494, "printf": -0x6488}
AOA = 0x31a000  # «объект» AoaService в h+0x14


def fake_auto_thread(path, sleeps_before_stop=3):
    elf = ELFFile(open(path, "rb"))
    uc = Uc(UC_ARCH_MIPS, UC_MODE_MIPS32 | UC_MODE_LITTLE_ENDIAN)
    for s in elf.iter_segments():
        if s["p_type"] == "PT_LOAD":
            lo = s["p_vaddr"] & ~0xfff
            uc.mem_map(lo, (s["p_vaddr"] + s["p_memsz"] - lo + 0xfff) & ~0xfff)
            uc.mem_write(s["p_vaddr"], s.data())
    for a in (D_STUB, D_HEAP, D_RET, AOA):
        uc.mem_map(a, 0x1000)
    uc.mem_map(D_STACK - 0x10000, 0x10000)
    w32 = lambda a, v: uc.mem_write(a, struct.pack("<I", v & 0xffffffff))
    r32 = lambda a: struct.unpack("<I", uc.mem_read(a, 4))[0]
    names = {}
    for k, (name, off) in enumerate(GOT.items()):
        stub = D_STUB + 8 * k
        uc.mem_write(stub, struct.pack("<II", 0x03e00008, 0))  # jr $ra; nop
        w32(D_GP + off, stub)
        names[stub] = name
    h = D_HEAP
    uc.mem_write(h, b"\0" * 0x100)
    uc.mem_write(h + 0x18, b"\1")  # флаг работы потока
    uc.mem_write(h + 0x40, b"\1")  # флаг watchBtTimerProc взведён
    w32(h + 0x14, AOA)
    calls = []

    def on_stub(uc, a, s, u):
        name = names.get(a)
        if name is None:
            return
        a0 = uc.reg_read(UC_MIPS_REG_A0)
        calls.append((name, a0))
        v = 0
        if name == "sleep" and sum(c[0] == "sleep" for c in calls) >= sleeps_before_stop:
            uc.mem_write(h + 0x18, b"\0")  # снять флаг работы — поток выйдет
        elif name == "fork":
            v = 1234  # родитель
        elif name == "__errno_location":
            v = D_HEAP + 0x800
        uc.reg_write(UC_MIPS_REG_V0, v)

    def on_child(uc, a, s, u):
        calls.append(("child",))
        uc.emu_stop()

    uc.hook_add(UC_HOOK_CODE, on_stub, begin=D_STUB, end=D_STUB + 0xfff)
    uc.hook_add(UC_HOOK_CODE, on_child, begin=D_CHILD, end=D_CHILD)
    uc.hook_add(UC_HOOK_CODE, lambda uc, a, s, u: uc.emu_stop(), begin=D_RET, end=D_RET)
    uc.reg_write(UC_MIPS_REG_SP, D_STACK - 0x100)
    uc.reg_write(UC_MIPS_REG_T9, D_THREAD)
    uc.reg_write(UC_MIPS_REG_RA, D_RET)
    uc.reg_write(UC_MIPS_REG_A0, h)
    uc.emu_start(D_THREAD, D_RET, count=100_000)
    returned = uc.reg_read(UC_MIPS_REG_SP) == D_STACK - 0x100 and uc.reg_read(UC_MIPS_REG_RA) == D_RET
    return calls, r32(h + 0x14), r32(h + 0x44), uc.mem_read(h + 0x40, 1)[0], returned


def main():
    stock, pkg = sys.argv[1], sys.argv[2]
    sys.stdout.reconfigure(encoding="utf-8")
    ok = True

    def check(cond, msg):
        nonlocal ok
        ok &= bool(cond)
        print(("  ок   " if cond else "  FAIL ") + msg)

    print("== libSdAuto: взвод mWlAutoWatchTimer")
    for name, d, ms in (("пакет", pkg, 60000), ("сток", stock, 20000)):
        log, h = wl_timer(os.path.join(d, "libSdAuto.so"))
        print(f"   {name}:", log)
        check(log == [("callback", 0x7777, WATCH_WL, h), ("start_timer", 0x7777, 0, ms)],
              f"{name}: callback watchWlAutoTimerProc @0x6ffc, start_timer(h+0x34, 0, {ms})")
    check(watch_wl(os.path.join(pkg, "libSdAuto.so"), -1) == [("exit",)]
          and watch_wl(os.path.join(pkg, "libSdAuto.so"), 5) == [],
          "пакет: сторож Wi-Fi выходит только при fd телефона −1 (выход не тронут)")

    print("== sdDongle: поток FakeAutoImpl, флаг h+0x40 взведён")
    calls, aoa, pid, flag, ret = fake_auto_thread(os.path.join(pkg, "sdDongle"))
    print("   пакет:", calls, f"h+0x14={aoa:#x} h+0x44={pid} h+0x40={flag}")
    check([c[0] for c in calls] == ["sleep"] * 3 and aoa == AOA and pid == 0 and ret,
          "пакет: только sleep(1) по циклу, AoaService (h+0x14) цел, fork нет, поток вернулся по флагу работы")
    calls, aoa, pid, flag, ret = fake_auto_thread(os.path.join(stock, "sdDongle"))
    print("   сток:", calls, f"h+0x14={aoa:#x} h+0x44={pid} h+0x40={flag}")
    check([c for c in calls if c[0] != "sleep"][:2] == [("~AoaService", AOA), ("delete", AOA)]
          and "fork" in [c[0] for c in calls]
          and aoa == 0 and pid == 1234 and flag == 0,
          "сток: ~AoaService + delete, fork, pid в h+0x44, флаг сброшен")

    print("ИТОГ:", "всё прошло" if ok else "есть FAIL")
    sys.exit(0 if ok else 1)


if __name__ == "__main__":
    main()
