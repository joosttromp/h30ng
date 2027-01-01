#!/usr/bin/env python3
"""Run the whole H30NG MCU image in unicorn (Cortex-M3, Thumb) with a minimal peripheral model.

usage: emu_run.py <image.elf> <image.bin>
Checks: boot to the main loop (VTOR, clock, PB15 idle high, watchdog started, map loaded from the stock page),
all SoC link commands with replies decoded from the PB15 bit-bang timing (a1, b1, a2, e3, a9, b4, b8, garbage
resync, bad frames ignored), flash writes only to the allowed pages, then a5 "BOOT" -> "OK", bootloader flag
page = 03 01 ff ff cd ab ff ff, long watchdog period, system reset.
The USART2 IRQ is entered like an exception (registers saved/restored, return to a sentinel).
"""
import os, struct, subprocess, sys
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from crsf_frames import Parser, unpack_channels, crc8_d5
from unicorn import Uc, UC_ARCH_ARM, UC_MODE_THUMB, UC_MODE_MCLASS, UC_HOOK_MEM_WRITE, UC_HOOK_MEM_READ
from unicorn import arm_const as A

ELF, BIN = sys.argv[1], sys.argv[2]
APP, FLAG, MAPPAGE, UID = 0x08002000, 0x08001C00, 0x0800E800, 0x1FFFF7AC
CFGA, CFGB = 0x0800CC00, 0x0800D000
TIM1 = 0x40012C00
# in the stock page: an odd map; it must NOT be taken over (fw 0.14)
STOCK_MAP = bytes.fromhex("025a96d201035a96d201045a96d201015a96d201096496c8010a6496c801116496c801126496c801"
                          "146496c801086496c8010d6496c801016496c801026496c801106496c801056496c801066496c801")
FACTORY = bytes.fromhex("036496c801046496c801026496c801016496c801096496c8010a6496c801116496c801126496c801"
                        "146496c801086496c8010d6496c8010e6496c801056496c801066496c8010f6496c801106496c801")
UNIT_UID = bytes.fromhex("112233440538363738383935")       # b4 payload, made-up chip ID
src = open(__import__("os").path.join(__import__("os").path.dirname(ELF), "..", "src", "main.c")).read()
import re
VER = bytes([int(re.search(r"#define FW_MAJOR (\d+)", src).group(1)), int(re.search(r"#define FW_MINOR (\d+)", src).group(1))])
A0 = VER + b"H30B\x00H30NG"
RCU, FMC, GPIOB, U2, T15, WDG = 0x40021000, 0x40022000, 0x48000400, 0x40004400, 0x40014000, 0x40003000
ADC, GPIOA, GPIOC, GPIOF = 0x40012400, 0x48000000, 0x48000800, 0x48001400
U1 = 0x40013800
T3 = 0x40000400
CALPAGE = 0x0800EC00
ADC_CH = [6, 7, 0, 1, 4, 5, 8, 9, 2, 3]
CAL_HI = [3800, 3700, 3900, 3850, 3600, 3650, 3500, 3550, 3400, 3450]
CAL_MID = [2000, 2100, 1950, 2050, 2000, 2000, 1900, 2100, 2000, 2050]
CAL_LO = [250, 300, 200, 220, 400, 420, 500, 480, 600, 550]
adc_val = {ch: 2048 for ch in range(16)}
pins = {GPIOB: 0xFFFF, GPIOC: 0xFFFF, GPIOF: 0xFFFF}   # pull-ups: released / switch pins high
SENTINEL = 0x08001F00
HDR = b"fengyingdianzi:"
BIT = 48e6 / 57600

syms = {}
for line in subprocess.run(["arm-none-eabi-nm", ELF], capture_output=True, text=True, check=True).stdout.splitlines():
    p = line.split()
    if len(p) == 3:
        syms[p[2]] = int(p[0], 16)

img = open(BIN, "rb").read()
uc = Uc(UC_ARCH_ARM, UC_MODE_THUMB | UC_MODE_MCLASS)
uc.ctl_set_cpu_model(A.UC_CPU_ARM_CORTEX_M3)
uc.mem_map(0x08000000, 0x10000)
uc.mem_write(FLAG, bytes([0x03, 0x01, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF]))
uc.mem_write(SENTINEL, b"\xfe\xe7")          # b .
uc.mem_write(APP, img)
uc.mem_write(MAPPAGE, b"\xff" * 0x400)
uc.mem_write(MAPPAGE, b"".join(struct.pack("<H", b) for b in STOCK_MAP))   # stock format: byte per halfword
uc.mem_write(MAPPAGE + 0x100, struct.pack("<HH", 0xABCD, 0x0101))
uc.mem_write(CALPAGE, b"".join(struct.pack("<H", v) for v in CAL_HI + CAL_MID + CAL_LO))
uc.mem_write(CALPAGE + 60, b"\xff" * (0x400 - 60))
uc.mem_write(CALPAGE + 0x100, struct.pack("<HH", 0xABCD, 0x0202))
uc.mem_write(0x0800E000, b"\xff" * 0x400)                      # no stock b9 page -> all latching
uc.mem_write(CFGA, b"\xff" * 0x800)                           # no H30NG settings yet
uc.mem_map(0x1FFFF000, 0x1000)
uc.mem_write(UID, b"".join(struct.pack("<I", int.from_bytes(UNIT_UID[i:i + 4], "big")) for i in range(0, 12, 4)))
uc.mem_map(0x20000000, 0x2000)
uc.mem_map(0x40000000, 0x30000)
uc.mem_map(0x48000000, 0x2000)
uc.mem_map(0xE0000000, 0x100000)

st = dict(t3=0, cnt=0, edges=[], rxq=[], reset=False, flash_writes=[], erases=[], leds={}, crsf=bytearray(), pb7_after=[], u1rx=[], tx_cfg=[], duty=[], wdg=[], pb15=None, vtor=None)


def r32(a):
    return struct.unpack("<I", uc.mem_read(a, 4))[0]


def w32(a, v):
    uc.mem_write(a, struct.pack("<I", v & 0xFFFFFFFF))


def on_read(u, acc, addr, size, val, _):
    if addr == RCU + 0x00:                         # PLLSTB follows PLLEN
        v = r32(addr)
        w32(addr, (v | (1 << 25)) if v & (1 << 24) else (v & ~(1 << 25)))
    elif addr == RCU + 0x04:                       # SCSS follows SCS
        v = r32(addr)
        w32(addr, (v & ~0xC) | ((v & 3) << 2))
    elif addr == T15 + 0x24:
        st["cnt"] += 7
        w32(addr, st["cnt"] & 0xFFFF)
    elif addr == RCU + 0x34:                       # IRC28MSTB follows IRC28MEN
        v = r32(addr)
        w32(addr, (v | 2) if v & 1 else (v & ~2))
    elif addr == U1 + 0x1C:
        w32(addr, (1 << 7) | (1 << 6) | ((1 << 5) if st["u1rx"] else 0))   # TBE | TC (| RBNE)
    elif addr == U1 + 0x24:
        w32(addr, st["u1rx"].pop(0) if st["u1rx"] else 0)
    elif addr == ADC + 0x00:
        w32(addr, 2)                               # EOC always set
    elif addr == ADC + 0x08:                       # calibration bits finish at once
        w32(addr, r32(addr) & ~0xC)
    elif addr == ADC + 0x4C:
        w32(addr, adc_val[r32(ADC + 0x34) & 0x1F])
    elif addr in (GPIOB + 0x10, GPIOC + 0x10, GPIOF + 0x10):
        w32(addr, pins[addr - 0x10])
    elif addr == FMC + 0x10:                       # START clears itself when the operation is done
        w32(addr, r32(addr) & ~(1 << 6))
    elif addr in (FMC + 0x0C, WDG + 0x0C):
        w32(addr, 0)
    elif addr == U2 + 0x1C:
        w32(addr, (1 << 5) if st["rxq"] else 0)
    elif addr == U2 + 0x24:
        w32(addr, st["rxq"].pop(0) if st["rxq"] else 0)


def on_write(u, acc, addr, size, val, _):
    val &= 0xFFFFFFFF
    if addr in (GPIOA + 0x18, GPIOB + 0x18):
        for pin in range(16):
            if val & (1 << pin): st["leds"][(addr & ~0xFF, pin)] = 1
            if val & (1 << (pin + 16)): st["leds"][(addr & ~0xFF, pin)] = 0
    if addr == GPIOB + 0x18 and val & (1 << 15):
        st["edges"].append((st["cnt"], 1)); st["pb15"] = 1
    elif (addr == GPIOB + 0x28 and val & (1 << 15)) or (addr == GPIOB + 0x18 and val & (1 << 31)):
        st["edges"].append((st["cnt"], 0)); st["pb15"] = 0
    elif addr == TIM1 + 0x40:
        st["duty"].append(val)
    elif addr == U1 + 0x28:
        st["crsf"].append(val & 0xFF)
        st["tx_cfg"].append((r32(GPIOB) >> 14 & 3, r32(U1) & 0xF, r32(U1 + 4) >> 15 & 1))
    elif addr == 0xE000ED08:
        st["vtor"] = val
    elif addr == 0xE000ED0C and val == 0x05FA0004:
        st["reset"] = True
        u.emu_stop()
    elif addr == FMC + 0x10 and val & (1 << 6) and val & (1 << 1):   # page erase start
        page = r32(FMC + 0x14) & ~0x3FF
        assert page in (FLAG, CFGA, CFGB), "erase of 0x%08x" % page
        st["erases"].append(page)
        uc.mem_write(page, b"\xff" * 0x400)
    elif addr in (WDG + 0x00, WDG + 0x04, WDG + 0x08):
        st["wdg"].append((addr - WDG, val))
    elif 0x08000000 <= addr < 0x08010000:
        assert r32(FMC + 0x10) & 1, "flash write without PG at 0x%08x" % addr
        st["flash_writes"].append((addr, size, val))


uc.hook_add(UC_HOOK_MEM_READ, on_read, begin=0x40000000, end=0x4FFFFFFF)
uc.hook_add(UC_HOOK_MEM_WRITE, on_write, begin=0x40000000, end=0x4FFFFFFF)
uc.hook_add(UC_HOOK_MEM_WRITE, on_write, begin=0xE000ED00, end=0xE000ED10)
uc.hook_add(UC_HOOK_MEM_WRITE, on_write, begin=0x08000000, end=0x0800FFFF)

REGS = [getattr(A, "UC_ARM_REG_R%d" % i) for i in range(13)] + [A.UC_ARM_REG_SP, A.UC_ARM_REG_LR, A.UC_ARM_REG_PC,
                                                                A.UC_ARM_REG_XPSR]


def run(n):
    pc = uc.reg_read(A.UC_ARM_REG_PC)
    uc.emu_start(pc | 1, 0xFFFFFFFF, count=n)
    if st.get("booted"):                           # SysTick every chunk (= 1 ms), then the USART1 TX interrupts
        irq(syms["systick_irq"])
        st["t3"] += 1000                           # TIM3 at 1 MHz: frame_irq at every update
        while st["t3"] >= r32(T3 + 0x2C) + 1:
            st["t3"] -= r32(T3 + 0x2C) + 1
            irq(syms["frame_irq"]); st["n3"] = st.get("n3", 0) + 1
            for _ in range(64):
                if not r32(U1) & ((1 << 7) | (1 << 6)):
                    break
                irq(syms["usart1_irq"])
            else:
                raise SystemExit("USART1 interrupt never finishes")
            if st["crsf"] and not r32(U1) & 0xC0:
                st["pb7_after"].append(((r32(GPIOB) >> 14) & 3, r32(U1) & 0x2F, r32(U1 + 4) >> 15 & 1))


def irq(handler):
    saved = [uc.reg_read(r) for r in REGS]
    uc.reg_write(A.UC_ARM_REG_LR, SENTINEL | 1)
    uc.reg_write(A.UC_ARM_REG_SP, saved[13] - 64)
    uc.emu_start(handler | 1, SENTINEL, count=2000)
    assert uc.reg_read(A.UC_ARM_REG_PC) == SENTINEL, "IRQ handler did not return"
    for r, v in zip(REGS, saved):
        uc.reg_write(r, v)


def send(data):
    st["edges"].clear()
    for b in data:
        st["rxq"].append(b)
        irq(syms["usart2_irq"])
        run(300)


def frame(cmd, pl):
    f = HDR + bytes([cmd, len(pl)]) + pl
    x = 0
    for b in f:
        x ^= b
    return f + bytes([x])


def decode(edges):
    """UART 8N1 from (time, level) edges; returns bytes, raises on framing errors"""
    def level(t):
        lv = 1
        for te, l in edges:
            if te <= t:
                lv = l
            else:
                break
        return lv
    out, i = bytearray(), 0
    while i < len(edges):
        t, l = edges[i]
        if l != 0 or (i and level(t - 1) == 0):
            i += 1
            continue
        b = 0
        for k in range(8):
            b |= level(t + (k + 1.5) * BIT) << k
        assert level(t + 0.5 * BIT) == 0 and level(t + 9.5 * BIT) == 1, "framing error at %d" % t
        out.append(b)
        end = t + 9.6 * BIT
        while i < len(edges) and edges[i][0] < end:
            i += 1
    return bytes(out)


def collect():
    """run until the reply line has been quiet for a while"""
    quiet = 0
    for _ in range(400):
        n = len(st["edges"])
        run(30000)
        quiet = quiet + 1 if len(st["edges"]) == n else 0
        if quiet >= 3:
            break
    return decode(st["edges"])


def py_scale(r, hi, mid, lo, db):
    def cdiv(a, b):                                # C division (truncates toward 0)
        q = abs(a) // abs(b)
        return q if (a >= 0) == (b > 0) else -q
    if r > mid + db:
        span = hi - mid - db
        return 1000 if span <= 0 else max(0, min(1000, 500 + cdiv((r - mid - db) * 500, span)))
    if r < mid - db:
        span = mid - db - lo
        return 0 if span <= 0 else max(0, min(1000, 500 + cdiv((r - mid + db) * 500, span)))
    return 500


def migrated(mp):
    """settings channels as the firmware builds them from a stock map (1 us, flag 0 = reversed, unassigned 1500)"""
    return [dict(input=mp[5 * c], rev=int(mp[5 * c + 4] == 0), min=10 * mp[5 * c + 1], max=10 * mp[5 * c + 3],
                 un=1500) for c in range(16)]


def py_channels(chs, btn_on=(0, 0, 0, 0, 0), sw=(500, 500), mpos=0):
    if isinstance(chs, (bytes, bytearray)):
        chs = migrated(chs)
    db = [100] * 4 + [60] * 2 + [200] * 4
    a = [py_scale(adc_val[ADC_CH[k]], CAL_HI[k], CAL_MID[k], CAL_LO[k], db[k]) for k in range(10)]
    val = [0] * 24
    val[1], val[2], val[3], val[4] = a[2], 1000 - a[3], a[1], 1000 - a[0]
    val[5], val[6], val[13], val[14], val[15], val[16] = 1000 - a[9], 1000 - a[8], 1000 - a[4], 1000 - a[5], 1000 - a[7], 1000 - a[6]
    val[9], val[10] = sw
    for i, idx in enumerate((17, 18, 20, 21, 8)):
        val[idx] = 0 if btn_on[i] else 1000
    out = []
    for h in chs:
        if h["input"] == 23:
            out.append(mpos or h["un"])
        elif h["input"] in (0, 7, 11, 12, 19, 22) or h["input"] > 23:
            out.append(h["un"])
        else:
            w = val[h["input"]] if h["rev"] else 1000 - val[h["input"]]
            out.append(h["min"] + ((h["max"] - h["min"]) * w + 500) // 1000)
    return out


def body_of(chs, latching=0x1F, multipos=0, beep=0, volume=2, output=0):
    b = bytearray()
    for h in chs:
        b += struct.pack("<BBHHH", h["input"], h["rev"], h["min"], h["max"], h["un"])
    b += bytes([latching, multipos, beep, volume])
    b += struct.pack("<10H", *CAL_HI) + struct.pack("<10H", *CAL_MID) + struct.pack("<10H", *CAL_LO)
    b += bytes([output]) + bytes(7)                 # format 2: output + reserved
    return bytes(b)


def b1():
    send(frame(0xb1, R))
    rep = collect()
    return list(struct.unpack(">16H", rep[17:49])) if len(rep) == 50 else rep.hex()


def settle(ms=40):
    for _ in range(ms):
        run(30000)


fails = 0


def check(name, ok, info=""):
    global fails
    print(("ok   " if ok else "FAIL ") + name + (("  " + info) if info else ""))
    fails += not ok


vec_sp, vec_reset = struct.unpack("<II", img[:8])
check("vector table: SP top of 8K RAM, Thumb reset inside image",
      vec_sp == 0x20002000 and vec_reset & 1 and APP <= vec_reset < APP + len(img), "%08x %08x" % (vec_sp, vec_reset))
check("model string H30B and header in image", b"H30B" in img and HDR in img)
check("image fits before the settings pages 0x0800CC00", APP + len(img) <= CFGA, "%d bytes" % len(img))

uc.reg_write(A.UC_ARM_REG_SP, vec_sp)
uc.reg_write(A.UC_ARM_REG_PC, vec_reset & ~1)
for _ in range(40):
    run(30000)
_ebss = syms["_ebss"]


def stack_check(when):
    ram = bytes(uc.mem_read(_ebss, 0x20002000 - _ebss))
    free = len(ram) - len(ram.lstrip(b"\xA5"))
    check("stack %s: at least 300 bytes never used" % when, free >= 300, "%d of %d bytes free" % (free, len(ram)))


sp_now = uc.reg_read(A.UC_ARM_REG_SP) - 128
uc.mem_write(_ebss, b"\xA5" * (sp_now - _ebss))         # stack paint
st["booted"] = True
vt = struct.unpack("<48I", img[:192])
check("vectors: USART1 IRQ 27, USART2 IRQ 28, SysTick",
      vt[16 + 27] & ~1 == syms["usart1_irq"] & ~1 and vt[16 + 28] & ~1 == syms["usart2_irq"] & ~1
      and vt[15] & ~1 == syms["systick_irq"] & ~1)
check("VTOR set to 0x08002000", st["vtor"] == APP)
check("PB15 idle high", st["pb15"] == 1)
check("clock: PLL x12 from IRC8M/2, PLL selected", (r32(RCU + 4) >> 18) & 0xF == 0xA and r32(RCU + 4) & 3 == 2)
check("USART2 57600, swap, RX + IRQ on", r32(U2 + 0x0C) == 833 and r32(U2 + 4) & (1 << 15) and r32(U2) == 0x25)
check("watchdog started and kicked", (0, 0xCCCC) in st["wdg"] and st["wdg"].count((0, 0xAAAA)) > 2)

R = b"\x52\x01"
send(frame(0xd0, R))
rep = collect()
check("d0 at first start: built-in defaults, not dirty, no own page, seq 0",
      rep == frame(0xd0, bytes([1, 2, 2, 0, 0, 0, 0, 0, 0, 200])), rep.hex())
send(frame(0xd1, R))
rep = collect()
check("d1 = mode 2 AETR 1000-2000 (stock map ignored) + stock calibration", rep == frame(0xd1, body_of(migrated(FACTORY))),
      rep.hex()[34:120])

send(frame(0xa1, R))
rep = collect()
check("a1 -> a0 [ver, 'H30B', 0, 'H30NG']", rep == frame(0xa0, A0), rep.hex())

send(b"\x00\xff" + b"fengy" + frame(0xa1, R))
rep = collect()
check("garbage + a1 -> a0", rep == frame(0xa0, A0), rep.hex())

got = b1()
check("b1 at rest = model (factory map, test calibration)", got == py_channels(FACTORY), str(got))
for ch, v in ((6, 3000), (7, 900), (0, 3700), (1, 400), (4, 3500), (5, 700), (8, 3300), (9, 800), (2, 1000), (3, 3200)):
    adc_val[ch] = v
settle()
got = b1()
check("b1 with every axis moved = model", got == py_channels(FACTORY), str(got))
check("knobs/small sticks follow too", got[10] != 1500 and got[12] != 1500, str(got))

pins[GPIOB] &= ~(1 << 11)                         # L1 pressed 100 ms, then released
settle(100)
pins[GPIOB] |= 1 << 11
settle(30)
got = b1()
check("L1 short press -> latched on (CH7 = max), LED PA15 on",
      got == py_channels(FACTORY, btn_on=(1, 0, 0, 0, 0)) and st["leds"].get((GPIOA, 15)) == 1, str(got))
pins[GPIOB] &= ~(1 << 11)
settle(100)
pins[GPIOB] |= 1 << 11
settle(30)
check("L1 again -> off, LED off", b1() == py_channels(FACTORY) and st["leds"].get((GPIOA, 15)) == 0)
pins[GPIOF] &= ~(1 << 7)                          # RTH: ~10 ms = at most one tick = bounce
settle(10)
pins[GPIOF] |= 1 << 7
settle(30)
check("RTH 1-tick bounce -> ignored", st["leds"].get((GPIOB, 6)) == 0)

pins[GPIOF] = (pins[GPIOF] | 1) & ~2              # SW1: PF0 high, PF1 low -> 0
pins[GPIOB] &= ~(1 << 13)                         # SW2: PB13 low -> 1000
settle(30)
check("SW1 / SW2 positions", b1() == py_channels(FACTORY, sw=(0, 1000)))
pins[GPIOF] |= 3                                  # SW1 middle -> 500
settle(30)
check("SW1 middle", b1() == py_channels(FACTORY, sw=(500, 1000)))

# CRSF: frames every 10 ms with the same channels as b1
check("USART1: 400000 baud (BRR 120); between frames: no swap, receiver only (PB7 = RX)", r32(U1 + 0x0C) == 120
      and not r32(U1 + 4) & (1 << 15) and r32(U1) & 0x2F == 0x25, "%x" % r32(U1))
st["crsf"].clear(); st["pb7_after"].clear(); st["tx_cfg"].clear()
settle(105)
frames = Parser().feed(bytes(st["crsf"]))
want = [((us - 900) * 8 // 5 + 32) for us in py_channels(FACTORY, sw=(500, 1000))]
check("CRSF, no module: ~26 frames in 105 ms (search rate), all sync EE / type 16 / CRC ok", 24 <= len(frames) <= 28
      and all(f[0] == 0xEE and f[1] == 0x16 and f[3] for f in frames), "%d frames" % len(frames))
check("CRSF channels = b1 channels", all(unpack_channels(f[2]) == want for f in frames),
      str(unpack_channels(frames[-1][2])) + " vs " + str(want))
check("while sending: PB7 AF, TX swapped onto PB7, transmitter only", st["tx_cfg"] and all(c == (2, 0x9, 1) for c in st["tx_cfg"]),
      str(set(st["tx_cfg"])))
check("after each frame: PB7 AF, no swap, receiver only (module may answer)", st["pb7_after"]
      and all(m == (2, 0x25, 0) for m in st["pb7_after"]), str(set(st["pb7_after"])))
adc_val[6] = 3800                                  # right stick Y full up
settle(30)
st["crsf"].clear()
settle(25)
f = Parser().feed(bytes(st["crsf"]))[-1]
check("CRSF follows the stick (CH2 = right Y up = max 2000)", unpack_channels(f[2])[1] == (2000 - 900) * 8 // 5 + 32,
      str(unpack_channels(f[2])[1]))

# ---- fw 0.9: two-way CRSF (module replies between our frames; Lua frame queues c0/c1; c2 link status) ----
def cf(addr, typ, pl):
    body = bytes([typ]) + bytes(pl)
    return bytes([addr, len(body) + 1]) + body + bytes([crc8_d5(body)])


def module_says(data):
    for b in data:
        st["u1rx"].append(b)
        irq(syms["usart1_irq"])


def cmd(c, pl=R):
    send(frame(c, pl))
    r = collect()
    return r[17:-1] if r[:15] == HDR and r[15] == c else None


ls = cf(0xEA, 0x14, bytes.fromhex("f20064ff000108f4640a"))
dev = cf(0xEA, 0x29, bytes([0xEA, 0xEE]) + b"mLRS TX\x00" + bytes(12) + bytes([30, 0]))
mb = cf(0xEA, 0x82, bytes([0xA2]) + bytes(22))
bat = cf(0xEA, 0x08, bytes(8))
bad = bytearray(cf(0xEA, 0x2B, bytes(10))); bad[-1] ^= 0x55
module_says(b"\x00\xff" + ls + bat + dev + bytes(bad) + mb)
settle(3)
r = cmd(0xc2)
check("c2: jack mode, link stats just received, 4 good + 1 bad frame, frame returned",
      r is not None and r[0] == 1 and r[1] == 0 and r[2] < 5 and r[3:5] == b"\x00\x04" and r[5:7] == b"\x00\x01"
      and r[12] == len(ls) and r[13:13 + len(ls)] == ls and r[13 + len(ls)] == 0, r.hex() if r else None)
r = cmd(0xc1)
check("c1: only the Lua frames (device info, mLRS 0x82), not sensors or link stats", r == bytes([0, 0]) + dev + mb,
      r.hex() if r else None)
check("c1 again: empty", cmd(0xc1) == b"\x00\x00")
st1 = cf(0xEA, 0x82, bytes([0x65]) + bytes(range(16)))
st2 = cf(0xEA, 0x82, bytes([0x65]) + bytes(range(1, 17)))
module_says(st1 + st2); settle(3)
r = cmd(0xc2)
check("mLRS statistics (0x82 0x65): not queued, c2 returns the latest", cmd(0xc1) == b"\x00\x00"
      and r is not None and r[13 + r[12]] == len(st2) and r[14 + r[12]:] == st2, r.hex() if r else None)
# a frame split over two receive windows (our frame in between) is put together (ELRS does this); a half one is dropped after 30 ms
module_says(dev[:10]); settle(12); module_says(dev[10:]); settle(3)
check("answer split by our own frame: complete", cmd(0xc1) == b"\x00\x00" + dev)
module_says(dev[:10]); settle(40); module_says(mb); settle(3)
check("half an answer: dropped after 30 ms, next frame ok", cmd(0xc1) == b"\x00\x00" + mb)

# ---- fw 0.15: EdgeTX timing ----
def rate(ms=300):
    st["crsf"].clear(); st["n3"] = 0; settle(ms); return len(Parser().feed(bytes(st["crsf"]))) * 1000 / ms
def diag():
    r = cmd(0xc4); return dict(zip(("out", "speed", "valid", "sent", "us", "want", "ofs", "n", "ok", "bad", "lost", "skip", "ppm"), struct.unpack(">xBBBIHHhHHHHHh", r)))
check("jack: TX and RX inverted, pull-down", r32(U1 + 4) >> 16 & 3 == 3 and r32(GPIOB + 0x0C) >> 14 & 3 == 2)
x = rate(); check("no timing asked, 400k: 250/s", abs(x - 250) < 5, "%.0f" % x)
tim = lambda us, ofs: cf(0xC8, 0x3A, bytes([0xEA, 0xEE, 0x10]) + struct.pack(">Ii", us * 10, ofs * 10))
def asked(us, ofs=0, ms=600):
    st["crsf"].clear()
    for _ in range(ms // 100): module_says(tim(us, ofs)); settle(100)
    return len(Parser().feed(bytes(st["crsf"]))) * 1000 / (ms // 100 * 100)
for us in (6666, 4000, 20000, 3003): x = asked(us); check("asked %d us: %.0f/s" % (us, 1e6 / us), abs(x - 1e6 / us) < 6, "%.0f" % x)
module_says(tim(6666, -500)); settle(3); d = diag()
check("c4: timing valid, 6666 us, offset -500", d["valid"] == 1 and d["want"] == 6666 and d["ofs"] == -500 and d["skip"] == 0, str(d))
settle(2100); x = rate(); check("module silent for 2 s: back to 250/s", abs(x - 250) < 5, "%.0f" % x)
keep = cmd(0xd1)
for sp, brr, want_rate in ((1, 52, 500), (2, 26, 500), (0, 120, 250)):
    b = bytearray(keep); b[193] = sp; r = cmd(0xd2, bytes(b)); settle(20); x = rate()
    check("speed %d: BRR %d, %d frames/s" % (sp, brr, want_rate), r == b"OK" and r32(U1 + 0x0C) == brr and abs(x - want_rate) < 10 and diag()["speed"] == sp, "%d %.0f" % (r32(U1 + 0x0C), x))
b = bytearray(keep); b[193] = 3; check("speed 3 refused", cmd(0xd2, bytes(b)) == b"NO")
cmd(0xd2, keep); cmd(0xd4); settle(15)

# ---- fw 0.11: telemetry store (c3) ----
def c3(since=None):
    r = cmd(0xc3, R if since is None else struct.pack("<I", since))
    out, i = [], 8
    while i < len(r):
        n = r[i + 3] + 2
        out.append((r[i], r[i + 1], bytes(r[i + 2:i + 2 + n]))); i += 2 + n
    return struct.unpack("<I", r[2:6])[0], r[6], out


att = [cf(0xEA, 0x1E, [k] * 6) for k in range(3)]
pt = [cf(0xEA, 0x80, [0xF2, 1, 6, 0x50, k, 0, 0, 0]) for k in range(3)]
seq0, more, all0 = c3()
module_says(att[0] + pt[0] + att[1] + pt[1] + dev + att[2] + pt[2]); settle(3)
seq1, more, got = c3(seq0)
check("c3: newest attitude only (counted 3x), all 3 passthrough frames in order, nothing else",
      [g[2] for g in got] == [pt[0], pt[1], att[2], pt[2]] and got[2][1] == 3 and not more and all(g[0] < 3 for g in got), str(got))
check("c1: telemetry and passthrough are not in the Lua queue", cmd(0xc1)[2:] == dev)
check("c3 with the last number: empty", c3(seq1) == (seq1, 0, []))
check("c3 without number: everything stored, link stats included", {g[2][2] for g in c3()[2]} >= {0x14, 0x08, 0x1E, 0x82, 0x80})
for k in range(8): module_says(cf(0xEA, 0x20 + k, [k] * 50)); settle(1)
s1, m1, g1 = c3(seq1); n = 1
while m1 and n < 9:
    s1, m1, g = c3(s1); g1 += g; n += 1
check("c3: more than one reply holds: continues, each type once", [g[2][2] for g in g1] == list(range(0x20, 0x28)) and n == 3, "%d replies" % n)

adc_val[6] = 250                                   # right stick Y full down while a 218 byte reply is being sent
st["crsf"].clear()
send(frame(0xd1, R))
moved = busy = None
for k in range(300):
    e = len(st["edges"]); run(30000)
    f = [x for x in Parser().feed(bytes(st["crsf"])) if x[1] == 0x16]
    if moved is None and f and unpack_channels(f[-1][2])[1] < 400: moved = k
    if len(st["edges"]) == e: busy = k; break
check("sticks stay live during a long reply", moved is not None and moved < busy - 5 and len(decode(st["edges"])) == 218,
      "new value on the jack after %s ms, reply takes %s ms" % (moved, busy))
adc_val[6] = 3800
settle(30)

ping = cf(0xEE, 0x28, [0x00, 0xEA])
st["crsf"].clear()
check("c0 ping -> OK", cmd(0xc0, ping) == b"OK")
settle(45)
fr = Parser().feed(bytes(st["crsf"]))
kinds = [x[1] for x in fr]
check("ping sent exactly once, in place of one RC frame", kinds.count(0x28) == 1 and kinds.count(0x16) >= 3
      and all(x[3] for x in fr) and bytes(st["crsf"]).count(ping) == 1, str(kinds))
q = [cf(0xEE, 0x2C, [0xEE, 0xEA, k, 0]) for k in (1, 2, 3)]
st["crsf"].clear()
oks = [cmd(0xc0, x) for x in q]
settle(80)
fr = Parser().feed(bytes(st["crsf"]))
kinds = [x[1] for x in fr]
lua = [x for x in fr if x[1] == 0x2C]
check("3 queued frames: all OK, each sent once in order, never two Lua frames in a row",
      oks == [b"OK"] * 3 and [x[2][2] for x in lua] == [1, 2, 3]
      and all(not (a != 0x16 and b != 0x16) for a, b in zip(kinds, kinds[1:])), str(kinds))
rc = Parser().feed(bytes(st["crsf"]))
check("RC frames keep flowing (>= 50 per second while Lua frames are sent)", kinds.count(0x16) >= 4, str(kinds.count(0x16)))
check("c0 refuses an RC channels frame", cmd(0xc0, cf(0xEE, 0x16, bytes(22))) == b"NO")
check("c0 refuses a frame to the radio address", cmd(0xc0, cf(0xEA, 0x28, [0, 0xEA])) == b"NO")
badp = bytearray(ping); badp[-1] ^= 1
check("c0 refuses a bad CRC", cmd(0xc0, bytes(badp)) == b"NO")
for k in range(10):
    module_says(cf(0xC8, 0x2B, [0xEA, 0xEE, k] + [0] * 6))
settle(3)
r = cmd(0xc1)
got = Parser().feed(r[2:]) if r else []
check("c1 after 10 frames: 8 kept (queue), 2 dropped and counted, sync C8 accepted",
      r is not None and r[0] == 0 and r[1] == 2 and [x[2][2] for x in got] == list(range(8)), r.hex() if r else None)
st["crsf"].clear()
send(frame(0xd1, R))                               # the longest reply (218 bytes) while CRSF keeps running
rep = collect()
check("d1 reply intact while CRSF runs", rep == frame(0xd1, body_of(migrated(FACTORY))))
fr = Parser().feed(bytes(st["crsf"]))
check("CRSF frames keep coming during the d1 reply, all valid", len(fr) >= 2 and all(x[3] for x in fr), "%d" % len(fr))

for c in (0xa2, 0xa9):
    send(frame(c, R))
    check("%02x (stock map/stick mode) -> no reply on H30NG firmware" % c, collect() == b"")

send(frame(0xb4, R))
rep = collect()
check("b4 -> unique ID as stock", rep == frame(0xb4, UNIT_UID), rep.hex())

send(frame(0xb8, R))
rep = collect()
check("b8 read -> 'C' 00 (CRSF)", rep == frame(0xb8, b"C\x00"), rep.hex())
send(frame(0xb8, b"P\x00"))
check("b8 write -> ignored", collect() == b"" and not st["erases"])

send(frame(0xc5, R))
check("unimplemented c5 -> no reply", collect() == b"")

# ---- step 5: settings record ----
SW = (500, 1000)                                   # switch positions left from the tests above
st["erases"].clear(); st["flash_writes"].clear()
send(frame(0xe3, FACTORY))
check("e3 -> no reply, no flash write", collect() == b"" and not st["erases"])
st["duty"].clear()
pins[GPIOF] &= ~2                                  # switch moves with beeps off -> no click
settle(30)
pins[GPIOF] |= 2
settle(30)
check("beeps off (migrated default): switch change -> no click", not any(st["duty"]), str(st["duty"]))

new = [dict(input=h["input"], rev=0, min=988, max=2012, un=1500) for h in migrated(FACTORY)]
new[7] = dict(input=23, rev=0, min=1000, max=2000, un=1500)       # CH8 = multi-position
new[9] = dict(input=0, rev=0, min=1000, max=2000, un=1234)        # CH10 unassigned -> 1234
new[1]["rev"] = 1
members = 0b00111                                  # L1, L2, R1
bad = bytearray(body_of(new, multipos=members)); bad[2:4] = struct.pack("<H", 884)
send(frame(0xd2, bytes(bad)))
check("d2 with min 884 -> NO, nothing changed", collect() == frame(0xd2, b"NO") and b1() == py_channels(FACTORY, sw=SW))
send(frame(0xd2, body_of(new, multipos=members)[:100]))
check("d2 short -> NO", collect() == frame(0xd2, b"NO"))
send(frame(0xd2, body_of(new, multipos=members)))
check("d2 valid -> OK", collect() == frame(0xd2, b"OK"))
settle(30)
got = b1()
check("live at once: 988-2012, CH2 reversed, CH8 multi-pos position 1 = 1165, CH10 = 1234",
      got == py_channels(new, sw=SW, btn_on=(1, 0, 0, 0, 0), mpos=1165), str(got))
check("no flash write for d2", not st["erases"])
send(frame(0xd0, R))
check("d0: dirty", collect()[17 + 3] == 1)
check("multi-pos: L1 LED on (selected), L2/R1 off", st["leds"].get((GPIOA, 15)) == 1 and st["leds"].get((GPIOB, 3)) == 0
      and st["leds"].get((GPIOB, 9)) == 0)
pins[GPIOC] &= ~(1 << 13)                          # press R1 -> position 3
settle(60)
pins[GPIOC] |= 1 << 13
settle(30)
got = b1()
check("R1 pressed -> CH8 = 1425 (3rd member), R1 LED on, L1 off", got[7] == 1425 and st["leds"].get((GPIOB, 9)) == 1
      and st["leds"].get((GPIOA, 15)) == 0, str(got[7]))
pins[GPIOB] &= ~(1 << 8)                           # R2 is not a member: toggles as before (CH9 = R2 ... in this map CH9 = R1)
settle(60)
pins[GPIOB] |= 1 << 8
settle(30)
check("R2 (not a member) still latches on its own, CH8 unchanged", st["leds"].get((GPIOB, 10)) == 1 and b1()[7] == 1425)

send(frame(0xd4, R))
check("d4 -> OK", collect() == frame(0xd4, b"OK"))
settle(30)
got = b1()
check("after d4: back to the saved (migrated) settings, members released to normal latching",
      got[0] == py_channels(FACTORY, sw=SW)[0] and got[9] != 1234, str(got))

# save: d2 + d3 -> page A, seq 1
send(frame(0xd2, body_of(new, multipos=members, beep=3, volume=2)))
collect()
st["erases"].clear(); st["flash_writes"].clear()
send(frame(0xd3, R))
check("d3 -> OK", collect() == frame(0xd3, b"OK"))
check("d3 erased only page A", st["erases"] == [CFGA], str([hex(x) for x in st["erases"]]))
check("flash writes only in page A", all(CFGA <= a < CFGA + 0x400 for a, sz, v in st["flash_writes"]))
import zlib
recA = bytes(uc.mem_read(CFGA, 216))
check("page A = HNGC, format 2, len 200, seq 1, body, CRC-32",
      recA[:12] == b"HNGC" + struct.pack("<HHI", 2, 200, 1) and recA[12:212] == body_of(new, multipos=members, beep=3)
      and struct.unpack("<I", recA[212:])[0] == zlib.crc32(recA[:212]))
send(frame(0xd0, R))
rep = collect()
check("d0 after save: own settings, clean, page A, seq 1", rep == frame(0xd0, bytes([1, 2, 0, 0, 1, 1, 0, 0, 0, 200])), rep.hex())

# key click: buttons beep now (beep=3), volume 2 -> duty 100, amp PA10 on
st["leds"].pop((GPIOA, 10), None)
st["duty"].clear()
pins[GPIOB] &= ~(1 << 4)                           # L2 (member) -> position 2 + click
settle(60)
check("click on a member press: TIM1 CH4 duty 100, amp PA10 on", st["duty"][:1] == [100]
      and st["leds"].get((GPIOA, 10)) == 1, str(st["duty"]))
pins[GPIOB] |= 1 << 4
settle(80)
check("click ends after 40 ms (duty 0)", r32(TIM1 + 0x40) == 0 and st["duty"][:2] == [100, 0], str(st["duty"]))
check("L2 -> CH8 = 1295", b1()[7] == 1295)

# second save -> page B, seq 2
new2 = [dict(h) for h in new]; new2[0]["min"] = 1000; new2[0]["max"] = 2000
send(frame(0xd2, body_of(new2, multipos=members, beep=3)))
collect()
st["erases"].clear()
send(frame(0xd3, R))
check("second d3 -> page B, seq 2", collect() == frame(0xd3, b"OK") and st["erases"] == [CFGB]
      and bytes(uc.mem_read(CFGB + 8, 4)) == struct.pack("<I", 2))

# power cycle: run the reset handler again (RAM cleared by startup, flash kept)
st["booted"] = False
stack_check("before power cycle")
uc.mem_write(0x20000000, b"\xA5" * 0x2000)
uc.reg_write(A.UC_ARM_REG_SP, vec_sp)
uc.reg_write(A.UC_ARM_REG_PC, vec_reset & ~1)
for _ in range(40):
    run(30000)
st["booted"] = True
send(frame(0xd0, R))
rep = collect()
check("after power cycle: own settings from page B, seq 2", rep == frame(0xd0, bytes([1, 2, 0, 0, 2, 2, 0, 0, 0, 200])), rep.hex())
send(frame(0xd1, R))
check("after power cycle: body = last saved", collect() == frame(0xd1, body_of(new2, multipos=members, beep=3)))
settle(30)
check("after power cycle: multi-pos back at position 1", b1()[7] == 1165)

# a torn write of the next save (page A erased, power lost) -> page B still used
uc.mem_write(CFGA, b"\xff" * 0x400)
uc.mem_write(CFGA, recA[:100])
st["booted"] = False
stack_check("before power cycle")
uc.mem_write(0x20000000, b"\xA5" * 0x2000)
uc.reg_write(A.UC_ARM_REG_SP, vec_sp)
uc.reg_write(A.UC_ARM_REG_PC, vec_reset & ~1)
for _ in range(40):
    run(30000)
st["booted"] = True
send(frame(0xd0, R))
rep = collect()
check("torn page A -> settings from page B (seq 2)", rep == frame(0xd0, bytes([1, 2, 0, 0, 2, 2, 0, 0, 0, 200])), rep.hex())

# ---- output setting: built-in Skydroid radio frame on PA9 (115200, 27 bytes) instead of CRSF on the jack ----
def xmodem(b):
    c = 0
    for x in b:
        c ^= x << 8
        for _ in range(8):
            c = ((c << 1) ^ 0x1021) & 0xFFFF if c & 0x8000 else (c << 1) & 0xFFFF
    return c


def unpack11(pl):
    v = int.from_bytes(pl, "little")
    return [(v >> (11 * i)) & 0x7FF for i in range(16)]


def sky_frames(raw):
    out, i = [], 0
    while i + 27 <= len(raw):
        if raw[i:i + 3] == b"\xfc\xb1\x16":
            out.append(raw[i:i + 27]); i += 27
        else:
            i += 1
    return out


send(frame(0xd1, R))
saved_body = collect()[17:17 + 200]
radio_body = saved_body[:192] + b"\x01" + bytes(7)
send(frame(0xd2, radio_body))
check("d2 output = Skydroid radio -> OK", collect() == frame(0xd2, b"OK"))
settle(15)
check("USART1: 115200 (BRR 417), no swap; PA9 AF1 output; PB7 released",
      r32(U1 + 0x0C) == 417 and not r32(U1 + 4) & (1 << 15) and (r32(GPIOA) >> 18) & 3 == 2
      and (r32(GPIOA + 0x24) >> 4) & 0xF == 1 and (r32(GPIOB) >> 14) & 3 == 0)
st["crsf"].clear()
settle(105)
raw = bytes(st["crsf"])
sf = sky_frames(raw)
ch_now = b1()
want = [min(2047, (us - 900) * 8 // 5 + 42) for us in ch_now]
check("radio: ~10 frames in 105 ms, all 27 bytes FC B1 16 + CRC-16/XMODEM (big-endian)",
      9 <= len(sf) <= 11 and len(raw) == 27 * len(sf) and all(xmodem(f[3:25]) == f[25] << 8 | f[26] for f in sf), "%d" % len(sf))
check("radio channels = b1 channels in the stock scale (1500 us = 1002)", all(unpack11(f[3:25]) == want for f in sf),
      str(unpack11(sf[-1][3:25]) if sf else None) + " vs " + str(want))
check("no CRSF frames while the radio output is on", not Parser().feed(raw))
check("c0 refused while the radio output is on", cmd(0xc0, ping) == b"NO")
stock_bin = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "..", "..", "..", "mcu_fw", "bins_20261114", "H30B-1.3.bin")
if os.path.exists(stock_bin) and sf:
    # the stock firmware's own builder (FUN_08004004 pack + FUN_08002ea0 CRC) on the same channel values
    su = Uc(UC_ARCH_ARM, UC_MODE_THUMB | UC_MODE_MCLASS)
    su.mem_map(0x08000000, 0x10000); su.mem_write(0x08002000, open(stock_bin, "rb").read())
    su.mem_map(0x20000000, 0x2000)
    su.mem_write(0x20000000, b"\xfc\xb1\x16"); su.mem_write(0x20000020, struct.pack("<I", 0x20000002))
    su.mem_write(0x200019E8, struct.pack("<16H", *want))
    def scall(fn, *args):
        for r, v in zip((A.UC_ARM_REG_R0, A.UC_ARM_REG_R1), args): su.reg_write(r, v)
        su.reg_write(A.UC_ARM_REG_SP, 0x20001F00); su.reg_write(A.UC_ARM_REG_LR, 0x08000101)
        su.emu_start(fn | 1, 0x08000100, count=5000)
        return su.reg_read(A.UC_ARM_REG_R0)
    scall(0x08004004)
    c = scall(0x08002EA0, 0x20000003, 0x16) & 0xFFFF
    stock_frame = bytes(su.mem_read(0x20000000, 25)) + bytes([c >> 8, c & 0xFF])
    check("radio frame identical to the stock firmware's builder (run in the emulator)", sf[-1] == stock_frame,
          sf[-1].hex() + " vs " + stock_frame.hex())
send(frame(0xd0, R))
check("d0: dirty while the radio output is live", collect()[17 + 3] == 1)
send(frame(0xd4, R))
check("d4 -> back to the saved settings", collect() == frame(0xd4, b"OK"))
settle(15)
check("back to jack CRSF: BRR 120, receiver on PB7 between frames, PA9 released",
      r32(U1 + 0x0C) == 120 and r32(U1) & 0x2F == 0x25 and (r32(GPIOA) >> 18) & 3 == 0)
st["crsf"].clear()
settle(55)
fr = Parser().feed(bytes(st["crsf"]))
check("CRSF frames again, no radio frames", len(fr) >= 4 and all(x[3] for x in fr) and not sky_frames(bytes(st["crsf"])))

# ---- calibration support: d5 raw ADC, d6 stock calibration page ----
st["erases"].clear(); st["flash_writes"].clear()
send(frame(0xd5, R))
rep = collect()
want = b"".join(struct.pack("<H", adc_val[ADC_CH[k]] & 0xFFF) for k in range(10))
check("d5 -> 10 raw ADC values in calibration order", rep == frame(0xd5, want), rep.hex()[34:])
send(frame(0xd6, R))
rep = collect()
want = bytes([1]) + struct.pack("<10H", *CAL_HI) + struct.pack("<10H", *CAL_MID) + struct.pack("<10H", *CAL_LO)
check("d6 -> stock calibration page (valid + hi/mid/lo)", rep == frame(0xd6, want), rep.hex()[34:80])
# ---- d7: physical controls, whatever the channels are set to ----
def d7():
    send(frame(0xd7, R)); f = collect(); return f[17:-1] if f[15:17] == bytes([0xd7, 24]) else b""
d7(); rest = d7()
raw = b"".join(struct.pack("<H", adc_val[ADC_CH[k]] & 0xFFF) for k in range(10))
check("d7 -> version, raw ADC, switches, no button", rest[:21] == bytes([1]) + raw and rest[23] == 0, rest.hex())
pins[GPIOB] &= ~(1 << 8); settle(30); pins[GPIOB] |= 1 << 8; settle(60)      # R2: short tap between two reads
check("d7 remembers a tap of R2 once", d7()[23] == 8 and d7()[23] == 0)
keep = pins[GPIOB]; pins[GPIOB] = (keep & ~(1 << 13)); settle(30); up = d7()[22]; pins[GPIOB] = keep | (3 << 13); settle(30); mid = d7()[22]; pins[GPIOB] = keep; settle(30)
check("d7: right switch position 2 and middle 1", (up, mid) == (2, 1), str((up, mid)))
adc_val[7] = 3500; settle(30)
check("d7: stick movement visible", struct.unpack_from("<H", d7(), 1 + 2 * ADC_CH.index(7))[0] == 3500); adc_val[7] = 2048; settle(30)
check("d5/d6/d7 write nothing", not st["erases"] and not st["flash_writes"])

bad = bytearray(frame(0xa5, b"BOOT")); bad[-1] ^= 1
send(bytes(bad))
rep = collect()
check("a5 with bad checksum -> ignored", rep == b"" and not st["reset"])

send(frame(0xa5, b"BOT!"))
rep = collect()
check("a5 with wrong payload -> ignored", rep == b"" and not st["reset"])

stack_check("after settings/radio/calibration")

st["wdg"].clear()
st["flash_writes"].clear()
send(frame(0xa5, b"BOOT"))
rep = collect()
check("a5 BOOT -> a5 'OK'", rep == frame(0xa5, b"OK"), rep.hex())
check("system reset requested", st["reset"])
check("flag page = 03 01 ff ff cd ab ff ff", bytes(uc.mem_read(FLAG, 8)) == bytes.fromhex("0301ffffcdabffff"),
      bytes(uc.mem_read(FLAG, 8)).hex())
check("only the two flag halfwords programmed", [(a, s) for a, s, v in st["flash_writes"]] == [(FLAG, 2), (FLAG + 4, 2)])
check("bootloader area untouched", bytes(uc.mem_read(0x08000000, 0x1C00)) == b"\x00" * 0x1C00)
check("watchdog set to longest period before reset", (4, 6) in st["wdg"] and (8, 0xFFF) in st["wdg"])

print("emu_run: %s (%d failures)" % ("FAIL" if fails else "ok", fails))
sys.exit(1 if fails else 0)
