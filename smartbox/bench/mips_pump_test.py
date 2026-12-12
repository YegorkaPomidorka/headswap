#!/usr/bin/env python3
"""Стенд без бокса: насосы libSdAuto.so (AX1800M, MIPS32r2 LE) в unicorn, импорты — питоновские хуки.

Грузит PT_LOAD сегменты, перекладывает GOT (локальные += base, глобальные: свои символы → base+st_value,
импорты → заглушки «jr $ra; nop», на входе в которые срабатывает хук). .rel.dyn не применяется: насосы
и сторож берут всё через GOT. shortcut: если стенд начнёт гонять код с указателями в .data — применить REL32.

Проверки (патч):
  телефон→USB (@0x5b10): склеенный поток из 4 сообщений CarLife → writen в USB по 8, тело ≤16384, 8, …;
    тело 20000 режется 16384+3616; пустое тело — только заголовок; конец потока → -1.
  USB→телефон (dongle_usb_data_proc @0x71b0): каждое read уходит в writen целиком, счётчик чтений растёт,
    ошибка чтения → close + open(/dev/usb_accessory), цикл продолжается, выход только по флагу работы.
  сторож (watchUsbAutoTimerProc @0x70b8): 20 тиков без чтений → exit не зовётся.
Контроль (сток): те же входы дают стоковое поведение (рефрейм по 4-байтному AA-заголовку, выход по ошибке
USB без переоткрытия, exit(0) на 16-м тике) — значит стенд что-то проверяет.

Использование: python mips_pump_test.py <stock libSdAuto.so> <patched libSdAuto.so>
"""
import struct
import sys

from elftools.elf.elffile import ELFFile
from unicorn import Uc, UC_ARCH_MIPS, UC_MODE_MIPS32, UC_MODE_LITTLE_ENDIAN, UC_HOOK_CODE
from unicorn.mips_const import (UC_MIPS_REG_A0, UC_MIPS_REG_A1, UC_MIPS_REG_A2, UC_MIPS_REG_A3,
                                UC_MIPS_REG_V0, UC_MIPS_REG_SP, UC_MIPS_REG_RA, UC_MIPS_REG_T9)

BASE, STUBS, HEAP, STACK, RET = 0x400000, 0x100000, 0x800000, 0xa00000, 0x200000
PHONE_FD, USB_FD, NEW_USB_FD = 5, 9, 11
PUMP_PHONE, USB_PROC, WATCH_USB = 0x5b10, 0x71b0, 0x70b8
# bss (смещения от GOTlocal-страниц, см. дизасм): счётчики чтения USB и флаг работы
USB_CNT, USB_IDLE, USB_CNT2, RUN_FLAG = 0x213a4, 0x213a8, 0x213ac, 0x31438


class Exit(Exception):
    pass


class Box:
    def __init__(self, path):
        self.elf = ELFFile(open(path, "rb"))
        self.uc = Uc(UC_ARCH_MIPS, UC_MODE_MIPS32 | UC_MODE_LITTLE_ENDIAN)
        top = max(s["p_vaddr"] + s["p_memsz"] for s in self.elf.iter_segments() if s["p_type"] == "PT_LOAD")
        self.uc.mem_map(BASE, (top + 0xfff) & ~0xfff)
        for s in self.elf.iter_segments():
            if s["p_type"] == "PT_LOAD":
                self.uc.mem_write(BASE + s["p_vaddr"], s.data())
        for a, sz in ((STUBS, 0x10000), (HEAP, 0x100000), (STACK - 0x80000, 0x80000), (RET, 0x1000)):
            self.uc.mem_map(a, sz)
        self.hooks, self.calls = {}, []
        self._relocate_got()
        self.uc.hook_add(UC_HOOK_CODE, self._on_stub, begin=STUBS, end=STUBS + 0xffff)
        self.uc.hook_add(UC_HOOK_CODE, lambda uc, a, s, u: uc.emu_stop(), begin=RET, end=RET + 3)

    def _relocate_got(self):
        dyn = {t.entry.d_tag: t.entry.d_val for t in self.elf.get_section_by_name(".dynamic").iter_tags()}
        got, localno, gotsym = dyn["DT_PLTGOT"], dyn["DT_MIPS_LOCAL_GOTNO"], dyn["DT_MIPS_GOTSYM"]
        syms = list(self.elf.get_section_by_name(".dynsym").iter_symbols())
        self.gp = BASE + got + 0x7ff0
        for i in range(2, localno):
            a = BASE + got + 4 * i
            self.w32(a, self.r32(a) + BASE)
        self.stub_name = {}
        for k, s in enumerate(syms[gotsym:]):
            a = BASE + got + 4 * (localno + k)
            if s["st_shndx"] != "SHN_UNDEF":
                self.w32(a, BASE + s["st_value"])
            else:
                stub = STUBS + 8 * k
                self.uc.mem_write(stub, struct.pack("<II", 0x03e00008, 0))  # jr $ra; nop
                self.stub_name[stub] = s.name
                self.w32(a, stub)

    def _on_stub(self, uc, addr, size, user):
        name = self.stub_name.get(addr)
        if name is None:
            return
        args = [uc.reg_read(r) for r in (UC_MIPS_REG_A0, UC_MIPS_REG_A1, UC_MIPS_REG_A2, UC_MIPS_REG_A3)]
        fn = self.hooks.get(name)
        if fn is None:
            raise RuntimeError(f"нет хука для {name}")
        try:
            v = fn(*args)
        except Exit:
            self.calls.append(("exit",))
            uc.emu_stop()
            return
        uc.reg_write(UC_MIPS_REG_V0, (v or 0) & 0xffffffff)

    def r32(self, a):
        return struct.unpack("<I", self.uc.mem_read(a, 4))[0]

    def w32(self, a, v):
        self.uc.mem_write(a, struct.pack("<I", v & 0xffffffff))

    def s32(self, a):
        v = self.r32(a)
        return v - (1 << 32) if v & 0x80000000 else v

    def call(self, fn, a0):
        uc = self.uc
        uc.reg_write(UC_MIPS_REG_SP, STACK - 0x100)
        uc.reg_write(UC_MIPS_REG_T9, BASE + fn)
        uc.reg_write(UC_MIPS_REG_RA, RET)
        uc.reg_write(UC_MIPS_REG_A0, a0)
        uc.emu_start(BASE + fn, RET, count=5_000_000)
        v = uc.reg_read(UC_MIPS_REG_V0)
        return v - (1 << 32) if v & 0x80000000 else v

    def handle(self):
        """Структура dongle: +0xc fd телефона, +0x1c fd USB, +0x28 буфер (64 КБ), +0x2c размер, +0x38 таймер."""
        h = HEAP
        self.uc.mem_write(h, b"\0" * 0x100)
        self.w32(h + 0xc, PHONE_FD)
        self.w32(h + 0x1c, USB_FD)
        self.w32(h + 0x28, HEAP + 0x1000)
        self.w32(h + 0x2c, 0x10000)
        self.w32(h + 0x38, 0x1234)
        return h

    def cstr(self, a):
        b = bytes(self.uc.mem_read(a, 256))
        return b[:b.index(b"\0")].decode("latin1")


def common_hooks(box):
    nop = lambda *a: 0
    for n in ("printf", "putchar", "puts", "memset", "stop_timer", "start_timer", "usleep"):
        box.hooks[n] = nop
    box.hooks["exit"] = lambda *a: (_ for _ in ()).throw(Exit())
    box.hooks["memcpy"] = lambda d, s, n, _: box.uc.mem_write(d, bytes(box.uc.mem_read(s, n))) or d


def carlife(chan, body):
    return struct.pack(">II", chan, len(body)) + body


def pump_phone_to_usb(path, usb_fd=USB_FD):
    box = Box(path)
    common_hooks(box)
    bodies = [bytes([i]) * n for i, n in enumerate((12, 0, 20000, 100), 1)]
    stream = bytearray(b"".join(carlife(i, b) for i, b in enumerate(bodies, 1)))
    writes = []

    def readn(fd, buf, n, _):
        assert fd == PHONE_FD, fd
        chunk = bytes(stream[:n]); del stream[:n]
        box.uc.mem_write(buf, chunk)
        return len(chunk)

    def writen(fd, buf, n, _):
        writes.append((fd, bytes(box.uc.mem_read(buf, n))))
        return n

    box.hooks.update(readn=readn, writen=writen)
    h = box.handle()
    box.w32(h + 0x1c, usb_fd)
    rets = []
    for _ in range(10):
        r = box.call(PUMP_PHONE, h)
        rets.append(r)
        if r < 0:
            break
    return rets, writes, bodies


def usb_to_phone(path):
    box = Box(path)
    common_hooks(box)
    script = [b"A" * 100, b"B" * 5000, None, b"C" * 300, b"D" * 0x8000]  # None = ошибка чтения
    writes, events = [], []
    box.w32(BASE + RUN_FLAG, 1)  # lbu флаг работы: ненулевой младший байт

    def rd(fd, buf, n, _):
        events.append(("read", fd, n))
        if not script:
            box.uc.mem_write(BASE + RUN_FLAG, b"\0")  # стоп: dongle_stop снимает флаг
            return -1
        item = script.pop(0)
        if item is None:
            return -1
        item = item[:n]
        box.uc.mem_write(buf, item)
        return len(item)

    def writen(fd, buf, n, _):
        writes.append((fd, bytes(box.uc.mem_read(buf, n))))
        return n

    def close(fd, *a):
        events.append(("close", fd))
        return 0

    def open_(p, flags, *a):
        events.append(("open", box.cstr(p), flags))
        return NEW_USB_FD

    box.hooks.update(read=rd, readn=rd, writen=writen, close=close, open=open_)
    h = box.handle()
    ret = box.call(USB_PROC, h)
    return ret, writes, events, box.s32(BASE + USB_CNT), box.s32(h + 0x1c), box.calls


def watchdog(path, ticks=20):
    box = Box(path)
    common_hooks(box)
    box.w32(BASE + USB_CNT2, 21)  # сторож считает простой только при счётчике >= 21
    h = box.handle()
    for t in range(1, ticks + 1):
        box.call(WATCH_USB, h)
        if box.calls:
            return t, box.s32(BASE + USB_IDLE)
    return None, box.s32(BASE + USB_IDLE)


def main():
    stock, patched = sys.argv[1], sys.argv[2]
    sys.stdout.reconfigure(encoding="utf-8")
    ok = True

    def check(cond, msg):
        nonlocal ok
        ok &= bool(cond)
        print(("  ок   " if cond else "  FAIL ") + msg)

    print("== патч: телефон→USB")
    rets, writes, bodies = pump_phone_to_usb(patched)
    sizes = [len(d) for _, d in writes]
    print("   возвраты", rets, "записи", sizes)
    want = []
    for b in bodies:
        want += [8] + [min(16384, len(b) - o) for o in range(0, len(b), 16384)]
    check(sizes == want, f"записи по сообщениям: {want}")
    check(all(fd == USB_FD for fd, _ in writes), "всё пишется в fd USB")
    check(b"".join(d for _, d in writes) == b"".join(carlife(i, b) for i, b in enumerate(bodies, 1)),
          "байты потока сохранены")
    check(rets == [0, 0, 0, 0, -1], "0 на сообщение, -1 на конце потока")

    rets, writes, _ = pump_phone_to_usb(patched, usb_fd=-1)
    check(rets == [0, 0, 0, 0, -1] and not writes, "fd USB=-1: поток вычитывается, в USB ничего не пишется")

    print("== сток: телефон→USB (контроль)")
    rets_s, writes_s, _ = pump_phone_to_usb(stock)
    sizes_s = [len(d) for _, d in writes_s]
    print("   возвраты", rets_s, "записи", sizes_s)
    check(sizes_s != want, "сток режет иначе (по 4-байтному AA-заголовку)")

    print("== патч: USB→телефон")
    ret, writes, events, cnt, fd, calls = usb_to_phone(patched)
    print("   ret", ret, "записи", [len(d) for _, d in writes], "события", events, "счётчик", cnt, "fd", fd)
    check([len(d) for _, d in writes] == [100, 5000, 300, 0x8000], "каждое read целиком в writen")
    check(all(f == PHONE_FD for f, _ in writes), "пишется в fd телефона")
    check(writes and writes[0][1] == b"A" * 100, "байты не тронуты")
    check(all(e[2] == 0x8000 for e in events if e[0] == "read"), "read просит 32 КБ")
    check(("close", USB_FD) in events and ("open", "/dev/usb_accessory", 2) in events,
          "ошибка чтения → close(старый) + open(/dev/usb_accessory, O_RDWR)")
    check(any(e[0] == "read" and e[1] == NEW_USB_FD for e in events), "дальше читает новый fd")
    check(cnt == 4, f"счётчик чтений = 4 (ушло {cnt})")
    check(not calls and ret == 0, "выход только по флагу работы, без exit")

    print("== сток: USB→телефон (контроль)")
    ret, writes, events, cnt, fd, calls = usb_to_phone(stock)
    print("   ret", ret, "записи", [len(d) for _, d in writes], "события", events, "счётчик", cnt)
    check(not any(e[0] == "open" for e in events), "сток не переоткрывает USB")
    check([len(d) for _, d in writes] != [100, 5000, 300, 0x8000], "сток рефреймит")

    print("== патч: сторож")
    t, idle = watchdog(patched)
    check(t is None, f"20 тиков без чтений — exit не зван (простой {idle})")
    print("== сток: сторож (контроль)")
    t, idle = watchdog(stock)
    check(t == 16, f"сток зовёт exit на тике {t}")

    print("ИТОГ:", "всё прошло" if ok else "есть FAIL")
    sys.exit(0 if ok else 1)


if __name__ == "__main__":
    main()
