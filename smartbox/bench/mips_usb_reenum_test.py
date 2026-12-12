#!/usr/bin/env python3
"""Стенд без бокса: пересборка USB в hs-ax-aaonly2 (AX1800M) — libSdUtils 5b и обработчик «FA running» в sdDongle.

Проверки (пакет):
  libSdUtils switch_board_mode(1,2) и (1,3): system(«echo host > …sw_switch_hsotg»), usleep(0xf0000),
    system(«echo device > …») — ровно в этом порядке; нет узла sw_switch_hsotg (access = −1) → ни одного system.
  sdDongle обработчик running @0x417818 на событиях 0..5: 2 → switch_board_mode(1,2) с $gp = 0x56cf60, возврат 2,
    $sp и слот $gp вызывающего целы; 3 и 5 → _ftext(&impl->pid); 0, 1, 4 → возврат 2 без вызовов.
  libSdAuto (как есть с aaonly1): USB→телефон при fd телефона −1 читает USB и ничего не пишет — данные ГУ,
    пришедшие до телефона, выбрасываются (причина, ради которой нужна пересборка).
Контроль (сток): mode 2 → только «echo device», mode 3 → только «echo host»; running на событии 2 ничего не зовёт.

Использование: python mips_usb_reenum_test.py <каталог стока AX> <каталог распакованного пакета>
"""
import os
import struct
import sys

from elftools.elf.elffile import ELFFile
from unicorn import Uc, UC_ARCH_MIPS, UC_MODE_MIPS32, UC_MODE_LITTLE_ENDIAN, UC_HOOK_CODE
from unicorn.mips_const import (UC_MIPS_REG_A0, UC_MIPS_REG_A1, UC_MIPS_REG_V0, UC_MIPS_REG_SP, UC_MIPS_REG_RA,
                                UC_MIPS_REG_T9, UC_MIPS_REG_GP)

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from mips_pump_test import Box, common_hooks, BASE, RUN_FLAG  # noqa: E402

SWITCH_BOARD_MODE = 0x7b90
PHY = "/sys/devices/platform/apb/10000000.otg_new_phy/sw_switch_hsotg"
HOST, DEVICE = f"echo host > {PHY}", f"echo device > {PHY}"


def utils_switch(path, mode, node=True):
    box = Box(path)
    common_hooks(box)
    log = []
    box.hooks.update(
        access=lambda p, *a: log.append(("access", box.cstr(p))) or (0 if node else -1),
        strcpy=lambda d, s, *a: box.uc.mem_write(d, box.cstr(s).encode() + b"\0") or d,
        sprintf=lambda *a: 0,
        system=lambda p, *a: log.append(("system", box.cstr(p))) or 0,
        usleep=lambda us, *a: log.append(("usleep", us)) or 0,
    )
    box.uc.reg_write(UC_MIPS_REG_A1, mode)
    ret = box.call(SWITCH_BOARD_MODE, 1)
    return [e for e in log if e[0] != "access"], ret


# sdDongle: ET_EXEC, сегменты по своим адресам; заглушки и стек — в свободных областях ниже 0x400000
D_STUB, D_FTEXT, D_RUNNING, D_GOT_SBM, D_GP = 0x300000, 0x416d90, 0x417818, 0x566dd0, 0x56cf60
D_HEAP, D_STACK, D_RET = 0x310000, 0x380000, 0x320000


def running_handler(path, event):
    elf = ELFFile(open(path, "rb"))
    uc = Uc(UC_ARCH_MIPS, UC_MODE_MIPS32 | UC_MODE_LITTLE_ENDIAN)
    for s in elf.iter_segments():
        if s["p_type"] == "PT_LOAD":
            lo = s["p_vaddr"] & ~0xfff
            uc.mem_map(lo, (s["p_vaddr"] + s["p_memsz"] - lo + 0xfff) & ~0xfff)
            uc.mem_write(s["p_vaddr"], s.data())
    for a in (D_STUB, D_HEAP, D_RET):
        uc.mem_map(a, 0x1000)
    uc.mem_map(D_STACK - 0x10000, 0x10000)
    w32 = lambda a, v: uc.mem_write(a, struct.pack("<I", v & 0xffffffff))
    r32 = lambda a: struct.unpack("<I", uc.mem_read(a, 4))[0]
    uc.mem_write(D_STUB, struct.pack("<II", 0x03e00008, 0))  # jr $ra; nop
    w32(D_GOT_SBM, D_STUB)                                    # GOT switch_board_mode -> заглушка
    calls = []

    def on_stub(uc, a, s, u):
        calls.append(("switch_board_mode", uc.reg_read(UC_MIPS_REG_A0), uc.reg_read(UC_MIPS_REG_A1),
                      uc.reg_read(UC_MIPS_REG_GP)))
        uc.reg_write(UC_MIPS_REG_V0, 0xffffffff)  # настоящая switch_board_mode всегда возвращает −1

    def on_ftext(uc, a, s, u):
        calls.append(("_ftext", uc.reg_read(UC_MIPS_REG_A0)))
        uc.emu_stop()

    uc.hook_add(UC_HOOK_CODE, on_stub, begin=D_STUB, end=D_STUB)
    uc.hook_add(UC_HOOK_CODE, on_ftext, begin=D_FTEXT, end=D_FTEXT)
    uc.hook_add(UC_HOOK_CODE, lambda uc, a, s, u: uc.emu_stop(), begin=D_RET, end=D_RET)
    state, impl, ev = D_HEAP, D_HEAP + 0x100, D_HEAP + 0x200
    w32(state + 4, impl)
    w32(ev, event)
    sp = D_STACK - 0x100
    w32(sp + 0x10, 0x5eed)  # слот $gp вызывающего (StateMachine::run)
    uc.reg_write(UC_MIPS_REG_SP, sp)
    uc.reg_write(UC_MIPS_REG_T9, D_RUNNING)
    uc.reg_write(UC_MIPS_REG_RA, D_RET)
    uc.reg_write(UC_MIPS_REG_A0, state)
    uc.reg_write(UC_MIPS_REG_A1, ev)
    uc.emu_start(D_RUNNING, D_RET, count=10_000)
    pc_ret = uc.reg_read(UC_MIPS_REG_RA) == D_RET
    return calls, uc.reg_read(UC_MIPS_REG_V0), uc.reg_read(UC_MIPS_REG_SP) == sp and r32(sp + 0x10) == 0x5eed, \
        pc_ret, impl + 0x44


def usb_drop_without_phone(path):
    box = Box(path)
    common_hooks(box)
    box.w32(BASE + RUN_FLAG, 1)
    reads, writes = [], []

    def rd(fd, buf, n, _):
        if len(reads) == 2:
            box.uc.mem_write(BASE + RUN_FLAG, b"\0")
            return -1
        reads.append(n)
        box.uc.mem_write(buf, b"\x00\x01\x00\x08HU_VERS")  # что-то от ГУ
        return 12

    box.hooks.update(read=rd, readn=rd, writen=lambda fd, b, n, _: writes.append((fd, n)) or n,
                     close=lambda *a: 0, open=lambda *a: 9)
    h = box.handle()
    box.w32(h + 0xc, -1)  # телефона ещё нет
    box.call(0x71b0, h)
    return reads, writes


def main():
    stock, pkg = sys.argv[1], sys.argv[2]
    sys.stdout.reconfigure(encoding="utf-8")
    ok = True

    def check(cond, msg):
        nonlocal ok
        ok &= bool(cond)
        print(("  ок   " if cond else "  FAIL ") + msg)

    want = [("system", HOST), ("usleep", 0xf0000), ("system", DEVICE)]
    print("== пакет: libSdUtils switch_board_mode")
    for mode in (2, 3):
        log, ret = utils_switch(os.path.join(pkg, "libSdUtils.so"), mode)
        print(f"   mode {mode}:", log)
        check(log == want, f"mode {mode}: echo host → usleep(0xf0000) → echo device")
    log, _ = utils_switch(os.path.join(pkg, "libSdUtils.so"), 2, node=False)
    check(log == [], "нет sw_switch_hsotg → в sysfs ничего не пишется")
    print("== сток: libSdUtils (контроль)")
    log2, _ = utils_switch(os.path.join(stock, "libSdUtils.so"), 2)
    log3, _ = utils_switch(os.path.join(stock, "libSdUtils.so"), 3)
    print("   mode 2:", log2, " mode 3:", log3)
    check(log2 == [("system", DEVICE)] and log3 == [("system", HOST)], "сток: 2 → device, 3 → host, без паузы")

    print("== пакет: sdDongle «FA running»")
    for e in range(6):
        calls, v0, frame_ok, ret_ok, pid = running_handler(os.path.join(pkg, "sdDongle"), e)
        print(f"   событие {e}:", calls, "v0", v0 if v0 < 0x80000000 else v0 - (1 << 32))
        if e == 2:
            check(calls == [("switch_board_mode", 1, 2, D_GP)] and v0 == 2 and frame_ok and ret_ok,
                  "2 (телефон принят) → switch_board_mode(1,2), $gp=0x56cf60, вернуть 2, кадр вызывающего цел")
        elif e in (3, 5):
            check(calls == [("_ftext", pid)], f"{e} → стоковый выход _ftext(&impl->pid)")
        else:
            check(calls == [] and v0 == 2 and frame_ok, f"{e} → вернуть 2, без вызовов")
    print("== сток: sdDongle «FA running» (контроль)")
    res = {e: running_handler(os.path.join(stock, "sdDongle"), e) for e in range(6)}
    check(res[2][0] == [] and res[2][1] == 2, "сток: событие 2 в running ничего не делает")
    check(res[3][0] == [("_ftext", res[3][4])] and res[5][0] == [("_ftext", res[5][4])], "сток: 3 и 5 → _ftext")

    print("== libSdAuto (aaonly1, без изменений): данные ГУ до телефона")
    reads, writes = usb_drop_without_phone(os.path.join(pkg, "libSdAuto.so"))
    print("   прочитано", reads, "записано", writes)
    check(len(reads) == 2 and writes == [], "fd телефона −1: USB вычитывается, в телефон ничего — данные пропадают")

    print("ИТОГ:", "всё прошло" if ok else "есть FAIL")
    sys.exit(0 if ok else 1)


if __name__ == "__main__":
    main()
