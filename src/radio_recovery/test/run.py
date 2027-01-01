#!/usr/bin/env python3
"""Checks without hardware. Usage: run.py BOOTLOADER_FILE   (a backup of mmcblk0boot0, u-boot.bin or the update package; nothing is sent)
With the module `unicorn` installed the changed bootloader code is also run in an emulator."""
import io, os, struct, subprocess, sys, tempfile
H = os.path.dirname(os.path.abspath(__file__)); sys.path.insert(0, os.path.dirname(H)); sys.dont_write_bytecode = True
import skydroid_radio_recovery as r
bad = 0
def ok(name, c):
    global bad
    print(('ok   ' if c else 'FAIL ') + name); bad += not c
def stops(f, *a):
    try: f(*a)
    except SystemExit as e: return str(e).startswith('STOP')
    return False
b = r.read_bootloader(sys.argv[1]); sec, spl = r.make_program(b); print(r.version(b))
ok('security block 1532 bytes', len(sec) == 1532)
ok('only the hook differs', sum(x != y for x, y in zip(spl, b[0x600:])) <= 60)
x = bytearray(b); i = x.find(struct.pack('<I', 0xE355000E), 0x40000); x[i] ^= 1
ok('unknown second stage refused', stops(r.make_program, bytes(x)))
ok('random data refused', stops(r.make_program, os.urandom(0x90000)))
# firmware parts
K = struct.pack('<I', 0x016F2818); kern = b'\1' * 0x24 + K + b'\2' * 5000
full = r.PARTS['kernel'][2] * 512
ok('empty end removed, whole sectors', len(r.trim('kernel', kern.ljust(full, b'\0'))) == -(-len(kern) // 512) * 512)
ok('part that fills its partition refused', stops(r.trim, 'kernel', kern.ljust(full, b'\1')))
ok('last sector must stay free', stops(r.trim, 'kernel', kern.ljust(full - 512, b'\1')) is False and stops(r.trim, 'kernel', kern.ljust(full - 511, b'\1')))
ok('empty part refused', stops(r.trim, 'ramdisk', b'\0' * 4096))
ok('no kernel refused', stops(r.trim, 'kernel', b'\1' * 4096))
P = sorted((v[1], v[1] + v[2]) for v in r.PARTS.values()); ok('partitions do not overlap', all(a[1] <= c[0] for a, c in zip(P, P[1:])))
ok('calibration, key, settings and bootloader not writable', not {'amt', 'cipher', 'userdata', 'uboot', 'lcboot', 'ddronflash'} & set(r.PARTS))
# repair against a stand-in for fastboot
with tempfile.TemporaryDirectory() as t:
    img = os.path.join(t, 'full.img')
    with open(img, 'wb') as f:
        f.truncate(r.FULL_SIZE)
        for n in r.PARTS: f.seek(r.PARTS[n][1] * 512); f.write(kern if n.startswith('kernel') else n.encode() * 900)
    fake = os.path.join(t, 'fastboot')
    with open(fake, 'w') as f: f.write('#!/bin/sh\necho "$@" >> %s/log\ncase "$*" in *getvar*) echo "product: ${PROD:-wt26047}";; *flash*) s=$(wc -c < "$5"); echo "$4 $s" >> %s/sizes;; esac\n' % (t, t))
    os.chmod(fake, 0o755); os.environ['PATH'] = t + ':' + os.environ['PATH']; r.find = lambda ids: [('1-1', '')]
    class A: source, parts, stay = img, r.DEFAULT, False
    sys.stdin = io.StringIO('no\n'); ok('without "yes" nothing is written', stops(r.cmd_repair, A) and not os.path.exists(t + '/sizes'))
    sys.stdin = io.StringIO('yes\n'); r.cmd_repair(A); s = [l.split() for l in open(t + '/sizes')]
    ok('four parts written, all smaller than the partition', [l[0] for l in s] == r.DEFAULT.split(',') and all(int(l[1]) <= (r.PARTS[l[0]][2] - 1) * 512 for l in s))
    os.environ['PROD'] = 'phone'; sys.stdin = io.StringIO('yes\n'); ok('other device in fastboot refused', stops(r.cmd_repair, A))
    A.parts = 'amt'; ok('calibration refused', stops(r.cmd_repair, A))
try:
    from unicorn import Uc, UC_ARCH_ARM, UC_MODE_ARM; from unicorn.arm_const import *
except ImportError: print('-    emulator check skipped (no unicorn)')
else:
    n = struct.unpack_from('>I', b, 0x4000C)[0]; ub = b[0x40040:0x40040 + n]; u = Uc(UC_ARCH_ARM, UC_MODE_ARM)
    u.mem_map(0xE0040000, 0x40000); u.mem_map(0xA00000, 0x100000); u.mem_write(0xE0040000, spl); u.mem_write(0xA00000, ub)
    u.mem_write(0xE007000C, struct.pack('<I', 0xA00000)); u.reg_write(UC_ARM_REG_SP, 0xE0078000); u.reg_write(UC_ARM_REG_R0, 0xE0070000)
    u.emu_start(0xE0040000 + spl.find(struct.pack('<II', 0xE92D4008, 0xE590300C)), 0xA00000, count=100); new = bytes(u.mem_read(0xA00000, n))
    d = [i for i in range(0, n - 3, 4) if ub[i:i + 4] != new[i:i + 4]]
    ok('emulator: jump reached, one instruction changed', u.reg_read(UC_ARM_REG_PC) == 0xA00000 and len(d) == 1 and new[d[0]:d[0] + 4] == struct.pack('<I', 0xE1550005))
print('ALL OK' if not bad else '%d FAILED' % bad); sys.exit(bool(bad))
