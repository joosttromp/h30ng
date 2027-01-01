#!/usr/bin/env python3
"""Recovery for Skydroid radio modules (CX6602N, Leadcore LC1860) that no longer start: R30 air units.

The processor has a download mode in ROM (USB 1ab7:2100). This tool loads the module's OWN bootloader into its memory, changed so that it
goes to fastboot, and then writes back damaged firmware parts from YOUR OWN backup or Skydroid's update package. It contains no firmware.

  info   FILE                         check a bootloader file, change nothing
  boot   --from FILE                  wait for download mode, start fastboot (writes nothing to the storage)
  repair --from FILE [--parts LIST]   write parts over fastboot (asks first)
  verify --from FILE [--parts LIST]   compare the running module with FILE over ADB (reads only)

FILE for info/boot : backup of /dev/block/mmcblk0boot0, u-boot.bin, or Skydroid's update package (.zip)
FILE for repair/verify: full backup of /dev/block/mmcblk0 (.img or .img.gz), or Skydroid's update package (.zip)
Linux, Python 3.8+, no extra modules. repair needs `fastboot`, verify needs `adb`. Read README.md first."""
import argparse, ctypes, fcntl, glob, gzip, hashlib, os, struct, subprocess, sys, tempfile, time, zipfile

ROM, FASTBOOT = ('1ab7', '2100'), ('18d1', '4ee0')
SPL_BASE, UBOOT_BASE, SECTOR = 0xE0040000, 0x00A00000, 512
# Parts this tool may write: name -> (number, first sector, sectors, file in the update package). Calibration (amt), key (cipher), settings
# (userdata) and the bootloader itself are left out on purpose: they belong to one module or are needed for the way back.
PARTS = {'modemarm': (9, 0x0D000, 0xD800, 'modemarm.bin'), 'modemdsp': (10, 0x1A800, 0xC800, 'modemdsp0.bin'),
         'kernel': (11, 0x27000, 0x3000, 'kernel'), 'ramdisk': (12, 0x2B000, 0x800, 'boot.img'),
         'ramdisk_recovery': (15, 0x2C800, 0x1800, None), 'kernel_recovery': (16, 0x2E000, 0x3000, None)}
DEFAULT = 'kernel,ramdisk,modemarm,modemdsp'
FULL_SIZE = 3791650816                                   # bytes of /dev/block/mmcblk0


def stop(text):
    sys.exit('STOP: ' + text)


def words(*w):
    return struct.pack('<%dI' % len(w), *w)


def only(data, pattern, what):
    """Offset of a pattern that must be there exactly once."""
    i = data.find(pattern)
    if i < 0 or data.find(pattern, i + 1) >= 0:
        stop('unknown bootloader version (%s). Nothing was sent or written.' % what)
    return i


# ---- bootloader -------------------------------------------------------------------------------------------------------------------------
def read_bootloader(path):
    if zipfile.is_zipfile(path):
        with zipfile.ZipFile(path) as z:
            if 'u-boot.bin' not in z.namelist():
                stop('no u-boot.bin in this package')
            b = z.read('u-boot.bin')
    else:
        if os.path.getsize(path) > 4 << 20:
            stop('this is not a bootloader. Use the backup of mmcblk0boot0 (2 MB), u-boot.bin or the update package')
        with open(path, 'rb') as f:
            b = f.read()
    if len(b) < 0x40040:
        stop('file too short')
    return b


def make_program(b):
    """(security block, first stage with a small hook). The hook runs right before the jump to U-Boot and changes one instruction of U-Boot
    in memory: 'restart reason == 14?' becomes 'always', which is the normal way to fastboot. The storage isn't touched."""
    end = struct.unpack_from('<I', b)[0] + 0x200         # the length counts from 0x200
    magic, _, _, size, load = struct.unpack_from('>5I', b, 0x40000)
    if magic != 0x27051956 or load != UBOOT_BASE or not 0x8000 < end <= 0x40000 or len(b) < 0x40040 + size:
        stop('this is not a bootloader of this module')
    spl, uboot = bytearray(b[0x600:end]), b[0x40040:0x40040 + size]
    jump = only(spl, words(0xE92D4008, 0xE590300C, 0xE12FFF33), 'first stage') + 8        # push; ldr r3,[r0,#12]; blx r3
    reason = only(uboot, words(0xE355000E), 'second stage')                               # cmp r5,#14
    if uboot[reason + 7] != 0x05 or uboot[reason + 11] != 0x0A:                           # ldreq ...; beq ...
        stop('unknown bootloader version (second stage, branch)')
    text = b'goto fastboot mode!\n\0'                                                     # unused texts: room for the hook
    cave = (only(spl, text, 'texts') + 3) & ~3
    # ldr r1,=address; ldr r2,[r1]; ldr r0,=old; cmp r2,r0; ldreq r2,=new; streq r2,[r1]; clean cache line; dsb; isb; blx r3; b .
    hook = words(0xE59F1024, 0xE5912000, 0xE59F0020, 0xE1520000, 0x059F201C, 0x05812000, 0xEE071F3E, 0xF57FF04F, 0xF57FF06F, 0xE12FFF33,
                 0xEAFFFFFE, UBOOT_BASE + reason, 0xE355000E, 0xE1550005)
    a, z = SPL_BASE + cave, SPL_BASE + cave + len(hook)
    if any(a <= w < z for w in struct.unpack_from('<%dI' % (len(spl) // 4), spl)) or any(c == 0xFF for c in spl[cave:cave + len(hook)]):
        stop('unknown bootloader version (no room for the hook)')
    spl[cave:cave + len(hook)] = hook
    struct.pack_into('<I', spl, jump, 0xEA000000 | ((cave - jump - 8) // 4 & 0xFFFFFF))
    return bytes(b[4:0x600]), bytes(spl)


def version(b):
    i = b.find(b'U-Boot SPL ')
    return b[i:b.find(b'\n', i)].decode('ascii', 'replace') if i >= 0 else '?'


# ---- USB --------------------------------------------------------------------------------------------------------------------------------
class Bulk(ctypes.Structure):
    _fields_ = [('ep', ctypes.c_uint), ('len', ctypes.c_uint), ('timeout', ctypes.c_uint), ('data', ctypes.c_void_p)]


def sysfs(path):
    try:
        with open(path) as f:
            return f.read().strip()
    except OSError:
        return ''


def find(ids):
    """[(port, device file)] of the devices with these USB numbers."""
    r = []
    for d in glob.glob('/sys/bus/usb/devices/*'):
        bus, dev = sysfs(d + '/busnum'), sysfs(d + '/devnum')
        if (sysfs(d + '/idVendor'), sysfs(d + '/idProduct')) == ids and bus and dev:
            r.append((os.path.basename(d), '/dev/bus/usb/%03d/%03d' % (int(bus), int(dev))))
    return r


def bulk_out(fd, data):
    buf = ctypes.create_string_buffer(data, len(data))
    x = Bulk(0x08, len(data), 2000, ctypes.cast(buf, ctypes.c_void_p).value)
    n = fcntl.ioctl(fd, 0xC0000000 | ctypes.sizeof(Bulk) << 16 | ord('U') << 8 | 2, x)    # USBDEVFS_BULK
    if n != len(data):
        raise OSError('only %d of %d bytes sent' % (n, len(data)))


def send(dev, sec, spl):
    fd = os.open(dev, os.O_RDWR)
    try:
        fcntl.ioctl(fd, 0x8004550F, struct.pack('I', 0))                                  # USBDEVFS_CLAIMINTERFACE
        bulk_out(fd, b'\x55' + struct.pack('<I', len(spl))[:3] + sec)
        for i in range(0, len(spl), 1000):
            bulk_out(fd, spl[i:i + 1000])
    finally:
        os.close(fd)


def cmd_boot(a):
    sec, spl = make_program(read_bootloader(a.source))
    if find(FASTBOOT):
        stop('a device is already in fastboot')
    print('Waiting for the module in download mode (Ctrl+C to stop)...', flush=True)
    end, tries = time.time() + a.wait, 0
    while time.time() < end and tries < 5:
        f = find(ROM)
        if not f:
            time.sleep(0.02)
            continue
        if len(f) > 1:
            stop('more than one module in download mode')
        try:
            send(f[0][1], sec, spl)
        except PermissionError:
            try:
                if time.time() - os.stat(f[0][1]).st_ctime > 1.5:
                    stop('no access to the USB device. Install the udev rule from README.md')
            except OSError:
                pass
            time.sleep(0.05)
            continue
        except OSError as e:
            tries += 1
            print('try %d failed: %s' % (tries, e), flush=True)
            time.sleep(1)
            continue
        tries += 1
        print('bootloader sent, waiting for fastboot...', flush=True)
        t = time.time()
        while time.time() - t < 12:
            g = find(FASTBOOT)
            if g:
                print('OK: fastboot on USB port %s. Remove the wire from pin 54 now.' % g[0][0])
                return
            time.sleep(0.05)
        print('no fastboot within 12 seconds', flush=True)
    stop('no success. The storage of the module was not changed.')


# ---- firmware parts ---------------------------------------------------------------------------------------------------------------------
def load_parts(path, names):
    out = {}
    if zipfile.is_zipfile(path):
        with zipfile.ZipFile(path) as z:
            for n in names:
                f = PARTS[n][3]
                if not f or f not in z.namelist():
                    stop('%s is not in this package' % n)
                out[n] = z.read(f)
    else:
        with open(path, 'rb') as f:
            zipped = f.read(2) == b'\x1f\x8b'
        if not zipped and os.path.getsize(path) != FULL_SIZE:
            stop('this is not a full backup of mmcblk0 (%d bytes expected)' % FULL_SIZE)
        with (gzip.open if zipped else open)(path, 'rb') as f:
            for n in sorted(names, key=lambda n: PARTS[n][1]):
                f.seek(PARTS[n][1] * SECTOR)
                out[n] = f.read(PARTS[n][2] * SECTOR)
                if len(out[n]) != PARTS[n][2] * SECTOR:
                    stop('the backup is too short')
    return {n: trim(n, out[n]) for n in names}


def trim(name, data):
    """Skydroid's fastboot always writes ONE SECTOR MORE than the file. A file that fills its partition damages the next one, so the empty
    end is cut off and a file that is still too large is refused."""
    size = -(-len(data.rstrip(b'\0')) // SECTOR) * SECTOR
    if not size:
        stop('%s is empty in this file' % name)
    data = data[:size].ljust(size, b'\0')
    if size > (PARTS[name][2] - 1) * SECTOR:
        stop('%s fills its partition; writing it would damage the next partition' % name)
    if name.startswith('kernel') and data[0x24:0x28] != words(0x016F2818):
        stop('%s is not a Linux kernel' % name)
    return data


def names_of(a):
    n = [x.strip() for x in a.parts.split(',') if x.strip()]
    bad = [x for x in n if x not in PARTS]
    if bad or not n:
        stop('unknown part: %s. Possible: %s' % (', '.join(bad), ', '.join(PARTS)))
    return n


def fastboot(port, *args, timeout=120):
    r = subprocess.run(['fastboot', '-s', 'usb:' + port] + list(args), stdout=subprocess.PIPE, stderr=subprocess.STDOUT, timeout=timeout)
    return r.returncode, r.stdout.decode('utf-8', 'replace')


def cmd_repair(a):
    parts = load_parts(a.source, names_of(a))
    f = find(FASTBOOT)
    if len(f) != 1:
        stop('exactly one module must be in fastboot, found %d' % len(f))
    port = f[0][0]
    code, text = fastboot(port, 'getvar', 'product', timeout=10)
    if code or 'product: wt26047' not in text:
        stop('the device in fastboot is not this radio module')
    print('Module on USB port %s. These parts will be overwritten:' % port)
    for n, d in parts.items():
        print('  %-17s %9d bytes  sha256 %s' % (n, len(d), hashlib.sha256(d).hexdigest()[:16]))
    if input('Type yes to write: ').strip() != 'yes':
        stop('nothing written')
    with tempfile.TemporaryDirectory() as t:
        for n, d in parts.items():
            p = os.path.join(t, n + '.bin')
            with open(p, 'wb') as o:
                o.write(d)
            code, text = fastboot(port, 'flash', n, p)
            print(text.strip())
            if code:
                stop('writing %s failed. Leave the power on and run the same command again.' % n)
    if not a.stay:
        fastboot(port, 'reboot', timeout=15)
        print('Written and restarted. The module should be back on USB within half a minute; then run "verify".')


def cmd_verify(a):
    parts = load_parts(a.source, names_of(a))
    adb = ['adb'] + (['-s', a.serial] if a.serial else [])
    subprocess.run(adb + ['root'], stdout=subprocess.DEVNULL, timeout=20)
    time.sleep(4)
    bad = 0
    for n, d in parts.items():
        d = d.rstrip(b'\0')                              # behind the real end an update can leave old bytes in the last sector
        c = 'busybox head -c %d /dev/block/mmcblk0p%d | busybox sha256sum' % (len(d), PARTS[n][0])
        r = subprocess.run(adb + ['shell', c], stdout=subprocess.PIPE, timeout=120).stdout.decode('ascii', 'replace').split()
        same = bool(r) and r[0] == hashlib.sha256(d).hexdigest()
        bad += not same
        print('%-17s %s' % (n, 'same' if same else 'DIFFERENT' if r and len(r[0]) == 64 else 'could not be read'))
    sys.exit(1 if bad else 0)


def cmd_info(a):
    b = read_bootloader(a.source)
    sec, spl = make_program(b)
    print(version(b))
    print('supported: program %d bytes, sha256 %s' % (len(spl), hashlib.sha256(spl).hexdigest()[:16]))


def main():
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    s = p.add_subparsers(dest='cmd', required=True)
    q = s.add_parser('info'); q.add_argument('source'); q.set_defaults(run=cmd_info)
    q = s.add_parser('boot'); q.add_argument('--from', dest='source', required=True); q.add_argument('--wait', type=int, default=3600, help='seconds'); q.set_defaults(run=cmd_boot)
    for n, f in (('repair', cmd_repair), ('verify', cmd_verify)):
        q = s.add_parser(n); q.add_argument('--from', dest='source', required=True); q.add_argument('--parts', default=DEFAULT, help='default: ' + DEFAULT); q.set_defaults(run=f)
        q.add_argument('--stay', action='store_true', help="don't restart") if n == 'repair' else q.add_argument('--serial', help='ADB serial number')
    a = p.parse_args()
    try:
        a.run(a)
    except FileNotFoundError as e:
        stop('not found: %s' % (e.filename or e))
    except KeyboardInterrupt:
        stop('stopped by you')


if __name__ == '__main__':
    main()
