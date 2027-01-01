#!/usr/bin/env python3
"""H30NG boot patch builder. For every known clean factory boot image (images.json) it builds the patched image offline and
writes what the app needs, WITHOUT any factory image in it (payload.bin does hold a copy of the image's /init, 2.3 MB: owner's decision 2026-12-22,
so that Magisk can be installed over our patch):
  <id>/restore.gz  patched image  -> factory image   (copy/insert list; the other direction is done by h30patch on the controller)
  <id>/payload.bin first install through Android's updater into the other slot: boot as differences against the running slot's
                   factory image, system + vendor copied from the running slot; signed with the AOSP test key
  kit/own.gz, kit/magisk.gz   what h30patch (patcher/, also inside the app) puts behind the ramdisk of any other image that fits
  index.json       all known images (clean ones with the three files, others only by hash with a reason)
usage: build.py [--out DIR]     (needs gcc, xz, openssl, bsdiff4, the original images in factory/ and Magisk 26.1)
"""
import argparse, base64, gzip, hashlib, io, json, os, re, shutil, struct, subprocess, sys, zlib
HERE = os.path.dirname(os.path.abspath(__file__)); HOME = os.path.expanduser("~")
sys.path.insert(0, HERE); sys.path.insert(0, f"{HERE}/../bootimg")
import bsdiff4, mkpayload as mp
KEY = os.environ.get("H30_KEY", f"{HOME}/h30/tools/android-build/aosp-testkey/testkey.key.pem")      # public test key of Android
MAGISK = os.environ.get("H30_MAGISK", f"{HOME}/h30/tools/magisk-26.1/lib/arm64-v8a")      # from the Magisk 26.1 APK
VERSION = open(f"{HERE}/VERSION").read().strip(); PG = 4096
sha = lambda b: hashlib.sha256(b).hexdigest()
def run(*c, **k): return subprocess.run(c, check=True, capture_output=True, **k).stdout
pad = lambda b: b + b"\0" * (-len(b) % PG)

def cpio(entries):
    o = bytearray(); ino = 721000
    for name, mode, data in entries + [("TRAILER!!!", 0, b"")]:
        n = name.encode() + b"\0"; ino += 1
        o += b"070701" + b"".join(b"%08X" % v for v in (ino, mode, 0, 0, 1, 0, len(data), 0, 0, 0, 0, len(n), 0)) + n
        o += b"\0" * (-len(o) % 4); o += data; o += b"\0" * (-len(o) % 4)
    return bytes(o + b"\0" * (-len(o) % 512))

def archives():
    """what goes behind the factory ramdisk: (own: with our copy of Magisk's init core, for clean images; magisk: only our services,
    for images where Magisk is already installed and starts them)"""
    rd = lambda p: open(p, "rb").read()
    xz = run("xz", "-9", "--check=crc32", "-c", input=rd(f"{MAGISK}/libmagisk64.so"))
    cfg = ("KEEPVERITY=false\nKEEPFORCEENCRYPT=false\nPATCHVBMETAFLAG=false\nRECOVERYMODE=false\n"
           f"RANDOMSEED=0x{sha(b'h30ng-' + VERSION.encode())[:16]}\n").encode()
    F, D = 0o100000, 0o040000
    core = [("init", F | 0o750, rd(f"{MAGISK}/libmagiskinit.so")),
            (".backup", D, b""), (".backup/.magisk", F, cfg)]
    dirs = [("overlay.d", D | 0o750, b""), ("overlay.d/sbin", D | 0o750, b"")]
    ours = [("overlay.d/h30ng.rc", F | 0o644, rd(f"{HERE}/overlay/h30ng.rc")), ("overlay.d/sbin/h30ng_sshd", F | 0o755, rd(f"{HERE}/ssh/out/h30ng_sshd"))]
    for f in ("h30ng_boot.sh", "h30ng_late.sh", "h30ng_pd9v.sh", "h30ng_mac.sh", "h30ng_anim.sh", "h30ng_sound.sh", "h30ng_dns.sh", "h30ng_adb.sh", "h30ng_chgadb.sh", "h30ng_chgoff.sh", "h30ng_ssh.sh", "h30ng_debian.sh", "debian"):
        ours.append((f"overlay.d/sbin/{f}", F | 0o755, rd(f"{HERE}/overlay/{f}").replace(b"@VERSION@", VERSION.encode())))
    def gz(e):
        b = io.BytesIO()
        with gzip.GzipFile(fileobj=b, mode="wb", compresslevel=9, mtime=0) as g: g.write(cpio(e))
        return b.getvalue()
    return gz(core + dirs + [("overlay.d/sbin/magisk64.xz", F | 0o644, xz), ("overlay.d/sbin/stub.xz", F | 0o644, run("xz", "-9", "--check=crc32", "-c", input=rd(f"{HERE}/overlay/magisk_cert.bin")))] + ours), gz(dirs + ours)

def match(old, new, base):
    """copy/insert list for a small region (greedy, 16-byte seeds); base = offset of `old` in the whole image"""
    K = 16; idx = {}
    for i in range(0, len(old) - K + 1): idx.setdefault(old[i:i + K], i)
    ops, i, lit = [], 0, bytearray()
    while i < len(new):
        j = idx.get(new[i:i + K]) if i + K <= len(new) else None
        if j is None: lit.append(new[i]); i += 1; continue
        n = K
        while i + n < len(new) and j + n < len(old) and new[i + n] == old[j + n]: n += 1
        if lit: ops.append(("i", bytes(lit))); lit = bytearray()
        ops.append(("c", base + j, n)); i += n
    if lit: ops.append(("i", bytes(lit)))
    return ops

def far(old, new, base):
    """same for a big region with a few changes: seeds of 64 bytes at every 64th byte of `old`, long runs compared in blocks"""
    K = 64; idx = {}
    for i in range(0, len(old) - K + 1, K): idx.setdefault(old[i:i + K], i)
    ops, i, lit0 = [], 0, 0
    while i + K <= len(new):
        j = idx.get(new[i:i + K])
        if j is None: i += 1; continue
        while i > lit0 and j > 0 and new[i - 1] == old[j - 1]: i -= 1; j -= 1
        n = 0
        while new[i + n:i + n + 65536] == old[j + n:j + n + 65536] and i + n < len(new) and j + n + 65536 <= len(old): n += 65536
        n = min(n, len(new) - i)
        while i + n < len(new) and j + n < len(old) and new[i + n] == old[j + n]: n += 1
        if i > lit0: ops.append(("i", new[lit0:i]))
        ops.append(("c", base + j, n)); i += n; lit0 = i
    if lit0 < len(new): ops.append(("i", new[lit0:]))
    return ops

def delta(old, new, anchors):
    """anchors: [(new_start, new_end, old_start or None)]: regions that are plain copies; the rest is matched locally"""
    ops, at, oat = [], 0, 0
    for ns, ne, os_ in anchors + [(len(new), len(new), len(old))]:
        if ns > at: ops += (match if os_ - oat < 600000 else far)(old[oat:os_], new[at:ns], oat) if os_ > oat else [("i", new[at:ns])]
        if ne > ns: ops.append(("c", os_, ne - ns))
        at, oat = ne, os_ + (ne - ns)
    out = bytearray(b"H30D1\0") + struct.pack(">I", len(new))
    for o in ops:
        out += b"\x01" + struct.pack(">II", o[1], o[2]) if o[0] == "c" else b"\x02" + struct.pack(">I", len(o[1])) + o[1]
    out += b"\0"
    b = io.BytesIO()
    with gzip.GzipFile(fileobj=b, mode="wb", compresslevel=9, mtime=0) as g: g.write(out)
    assert apply(old, b.getvalue()) == new
    return b.getvalue()

def apply(old, d):
    d = gzip.decompress(d); assert d[:6] == b"H30D1\0"; n = struct.unpack(">I", d[6:10])[0]; i = 10; o = bytearray()
    while d[i]:
        if d[i] == 1: a, l = struct.unpack(">II", d[i + 1:i + 9]); o += old[a:a + l]; i += 9
        else: l = struct.unpack(">I", d[i + 1:i + 5])[0]; o += d[i + 5:i + 5 + l]; i += 5 + l
    assert len(o) == n; return bytes(o)

def payload(im, old, new, out):
    """boot: one difference per 4 MB of the new image, against a slightly wider window of the running slot"""
    BL, W = 1024, 8; blobs = bytearray(); ops = []; nold = len(old) // PG
    for b in range(0, len(new) // PG, BL):
        n = min(BL, len(new) // PG - b); tgt = new[b * PG:(b + n) * PG]
        s = max(0, min(b - W, nold - 1)); e = min(nold, b + n + W)
        src = old[s * PG:e * PG]; d = bsdiff4.diff(src, tgt)
        x = run("xz", "-9", "--check=crc32", "-c", input=tgt)
        if len(d) < len(x): ops.append(mp.op(mp.SOURCE_BSDIFF, [(b, n)], src=[(s, e - s)], data_off=len(blobs), data=d, src_hash=hashlib.sha256(src).digest())); blobs += d
        else: ops.append(mp.op(mp.REPLACE_XZ, [(b, n)], data_off=len(blobs), data=x)); blobs += x
    parts = [mp.partition("boot", ops, (len(old), hashlib.sha256(old).digest()), (len(new), hashlib.sha256(new).digest()))]
    for name in ("system", "vendor"):
        size, h = im[name]["size"], bytes.fromhex(im[name]["sha256"]); nb = size // PG
        parts.append(mp.partition(name, [mp.op(mp.SOURCE_COPY, [(b, min(BL, nb - b))], src=[(b, min(BL, nb - b))]) for b in range(0, nb, BL)], (size, h), (size, h)))
    sl = len(mp.signatures(b"\0" * 256))
    man = mp.f_uint(3, PG) + mp.f_uint(4, len(blobs)) + mp.f_uint(5, sl) + mp.f_uint(12, 5) + b"".join(mp.f_bytes(13, p) for p in parts) + mp.f_uint(14, im["date_utc"])
    meta = b"CrAU" + struct.pack(">QQI", 2, len(man), sl) + man
    dig = lambda b: hashlib.sha256(b).digest()
    p = meta + mp.signatures(mp.sign(KEY, dig(meta))) + bytes(blobs) + mp.signatures(mp.sign(KEY, dig(meta + bytes(blobs))))
    open(f"{out}/payload.bin", "wb").write(p); b64 = lambda d: base64.b64encode(d).decode()
    return {"size": len(p), "sha256": sha(p), "headers": [f"FILE_HASH={b64(dig(p))}", f"FILE_SIZE={len(p)}", f"METADATA_HASH={b64(dig(meta))}", f"METADATA_SIZE={len(meta)}"]}

def image(im, W, out):
    part = f"{W}/part.img"; shutil.rmtree(W, ignore_errors=True); os.makedirs(W); os.makedirs(out)
    own = f"{HERE}/factory/{im['id']}.img"              # from your own controller: manufacturer software, never published
    if not os.path.exists(own): sys.exit(f"missing: {own} (original boot image, see docs/technical/BUILDING.md)")
    shutil.copy(own, part)
    raw = open(part, "rb").read(); hd = bytearray(raw[:PG]); k, _, r, _, s2 = struct.unpack_from("<5I", hd, 8); assert s2 == 0
    kp, rp = -(-k // PG) * PG, -(-r // PG) * PG; old = raw[:PG + kp + rp]
    assert sha(old) == im["sha256"], "not the image in images.json"
    open(f"{W}/old.img", "wb").write(old)
    out_ = run(f"{HERE}/patcher/h30patch", "patch", f"{W}/old.img", im["family"], f"{HERE}/out/kit/own.gz", f"{HERE}/out/kit/magisk.gz", f"{W}/new.img").decode()
    info = dict(l.split("=", 1) for l in out_.splitlines()); assert info["ok"] == "1" and info["layout"] == "clean"; ver = info["kernel"]
    new = open(f"{W}/new.img", "rb").read(); assert len(new) <= 64 << 20
    # the pieces, for the difference files below
    ker = old[PG:PG + k]; k2 = struct.unpack_from("<I", new, 8)[0]; ker2 = new[PG:PG + k2]
    z = zlib.decompressobj(31); z.decompress(ker); dt = z.unused_data; gz = ker[:len(ker) - len(dt)]
    z = zlib.decompressobj(31); z.decompress(ker2); dt2 = z.unused_data; gz2 = ker2[:len(ker2) - len(dt2)]
    bo = i = 0
    for _ in range(int(info["dt"])): bo += struct.unpack(">I", dt[bo + 4:bo + 8])[0]
    bn = struct.unpack(">I", dt[bo + 4:bo + 8])[0]; nb = dt2[bo:bo + struct.unpack(">I", dt2[bo + 4:bo + 8])[0]]; assert dt2[bo + len(nb):] == dt[bo + bn:]
    open(f"{HERE}/images/h30ng_{VERSION}_{im['id']}.img", "wb").write(new)
    # regions that only move
    c = 0
    while gz[c] == gz2[c]: c += 1
    e = 0
    while gz[-9 - e] == gz2[-9 - e]: e += 1                       # behind the change, up to the 8-byte trailer
    K, Kn = PG, PG; g, gn = len(gz), len(gz2); R, Rn = PG + kp, PG + len(pad(ker2))
    seg = [(Kn, c, K), (Kn + gn - 8 - e, e, K + g - 8 - e), (Kn + gn, bo, K + g), (Kn + gn + bo + len(nb), len(dt) - bo - bn, K + g + bo + bn), (Rn, r, R)]
    bw = delta(new, old, [(o, o + l, n) for n, l, o in seg])
    open(f"{out}/restore.gz", "wb").write(bw)
    p = payload(im, old, new, out)
    print(f"{im['id']}: image {len(new)}, restore {len(bw)}, payload {p['size']}")
    return {"id": im["id"], "family": im["family"], "build": im["build"], "kernel": ver, "clean": True, "size": len(old), "sha256": sha(old),
            "patched_size": len(new), "patched_sha256": sha(new), "restore_sha256": sha(bw), "payload": p}

def main():
    ap = argparse.ArgumentParser(); ap.add_argument("--out", default=f"{HERE}/out/assets"); ap.add_argument("--only"); o = ap.parse_args()
    if not os.environ.get("H30_PREBUILT"): run("gcc", "-O2", "-w", "-static", "-s", "-o", f"{HERE}/patcher/h30patch", f"{HERE}/patcher/h30patch.c")
    shutil.rmtree(o.out, ignore_errors=True); os.makedirs(o.out)
    shutil.rmtree(f"{HERE}/out/kit", ignore_errors=True); os.makedirs(f"{HERE}/out/kit"); kit = dict(zip(("own", "magisk"), archives()))
    for n, d in kit.items(): open(f"{HERE}/out/kit/{n}.gz", "wb").write(d)
    shutil.copytree(f"{HERE}/out/kit", f"{o.out}/kit")
    cfg = json.load(open(f"{HERE}/images.json")); idx = []
    from concurrent.futures import ProcessPoolExecutor
    todo = [im for im in cfg["images"] if not o.only or im["id"] == o.only]
    with ProcessPoolExecutor(min(len(todo), os.cpu_count() // 2 or 1)) as ex:
        res = {im["id"]: ex.submit(image, im, f"{HERE}/out/w/{im['id']}", f"{o.out}/{im['id']}") for im in todo if im.get("clean")}
    for im in todo:
        if im.get("clean"): idx.append(res[im["id"]].result())
        else: idx.append({k: im[k] for k in ("id", "family", "build", "size", "sha256", "clean", "reason")})
    import glob                                           # earlier versions: recognised (label + update), by hash only
    for f in sorted(glob.glob(f"{HERE}/releases/*/index.json")):
        o_ = json.load(open(f))
        if o_["version"] == VERSION: continue
        for m in o_["images"]:
            for n in idx:
                if n["id"] == m["id"] and m.get("clean"): n.setdefault("older", []).append({"version": o_["version"], "size": m["patched_size"], "sha256": m["patched_sha256"]})
    json.dump({"version": VERSION, "kit": {n: sha(d) for n, d in kit.items()}, "images": idx}, open(f"{o.out}/index.json", "w"), indent=1)
    shutil.rmtree(f"{HERE}/out/w")
if __name__ == "__main__": main()
