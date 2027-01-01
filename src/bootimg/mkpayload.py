#!/usr/bin/env python3
"""Build a signed update_engine payload (major version 2) that installs the H30NG boot image into the *other* A/B slot:
  boot   : REPLACE_XZ with the full H30NG boot image (works from any boot image of this build; the app checks family/build)
  system : SOURCE_COPY from the running slot (no data in the payload), verified against the known hash afterwards
  vendor : SOURCE_COPY likewise
Signed with the AOSP test release key (the H30 builds' update-payload-key.pub.pem is that key).
No protobuf library: the few messages of update_metadata.proto are encoded by hand.

usage: mkpayload.py --new-boot NEW.img --system SIZE:SHA256 --vendor SIZE:SHA256
                    --minor N --key testkey.key.pem --family MIPI --build H30_MIPI_20240131 --out DIR
Output DIR/payload.bin + DIR/package.json (family, build, base hashes, update_engine header lines for applyPayload).
"""
import argparse, base64, hashlib, json, os, struct, subprocess, sys, tempfile

BS = 4096
REPLACE, SOURCE_COPY, SOURCE_BSDIFF, REPLACE_XZ = 0, 4, 5, 8

# ---- minimal protobuf encoder ----
def varint(n):
    out = bytearray()
    while True:
        b = n & 0x7f; n >>= 7
        if n: out.append(b | 0x80)
        else: out.append(b); return bytes(out)
def f_uint(num, v): return varint(num << 3 | 0) + varint(v)
def f_bytes(num, b): return varint(num << 3 | 2) + varint(len(b)) + b
def f_bool(num, v): return f_uint(num, 1 if v else 0)

def extent(start, n): return f_uint(1, start) + f_uint(2, n)
def part_info(size, sha): return f_uint(1, size) + f_bytes(2, sha)
def op(type_, dst, src=None, data_off=None, data=None, src_hash=None):
    m = f_uint(1, type_)
    if data is not None: m += f_uint(2, data_off) + f_uint(3, len(data))
    if src:
        for s in src: m += f_bytes(4, extent(*s))
        m += f_uint(5, sum(n for _, n in src) * BS)
    for d in dst: m += f_bytes(6, extent(*d))
    m += f_uint(7, sum(n for _, n in dst) * BS)
    if data is not None: m += f_bytes(8, hashlib.sha256(data).digest())
    if src_hash is not None: m += f_bytes(9, src_hash)
    return m
def partition(name, ops, old, new):
    m = f_bytes(1, name.encode())
    if old: m += f_bytes(6, part_info(*old))
    m += f_bytes(7, part_info(*new))
    for o in ops: m += f_bytes(8, o)
    return m
def signatures(sig): return f_bytes(1, f_uint(1, 1) + f_bytes(2, sig))     # Signatures{ Signature{version 1, data} }

def sign(key, digest):
    """RSA PKCS#1 v1.5 over a SHA-256 DigestInfo (what update_engine's payload_verifier checks)."""
    with tempfile.NamedTemporaryFile() as f:
        f.write(digest); f.flush()
        return subprocess.run(["openssl", "pkeyutl", "-sign", "-inkey", key, "-pkeyopt", "digest:sha256", "-in", f.name],
                              check=True, capture_output=True).stdout

def main():
    a = argparse.ArgumentParser()
    a.add_argument("--new-boot", required=True)
    a.add_argument("--system", required=True); a.add_argument("--vendor", required=True)
    a.add_argument("--minor", type=int, required=True); a.add_argument("--key", required=True)
    a.add_argument("--family", required=True); a.add_argument("--build", required=True); a.add_argument("--out", required=True)
    a.add_argument("--chunk-blocks", type=int, default=1024)
    a.add_argument("--max-timestamp", type=int, required=True,
                   help="ro.build.date.utc of the build (update_engine refuses payloads older than the running build)")
    o = a.parse_args()
    new = open(o.new_boot, "rb").read()
    if len(new) % BS: sys.exit("boot image must be a multiple of 4096 bytes")
    new_sha = hashlib.sha256(new).digest()

    blobs = bytearray()
    # xz with CRC32 (update_engine's xz-embedded decoder), whole image as one REPLACE_XZ operation
    patch = subprocess.run(["xz", "-9", "--check=crc32", "-c"], input=new, check=True, capture_output=True).stdout
    boot_ops = [op(REPLACE_XZ, [(0, len(new) // BS)], data_off=0, data=patch)]
    blobs += patch
    parts = [partition("boot", boot_ops, None, (len(new), new_sha))]
    for name, spec in (("system", o.system), ("vendor", o.vendor)):
        size, sha = spec.split(":"); size = int(size); sha = bytes.fromhex(sha)
        if size % BS: sys.exit(f"{name} size not block aligned")
        nb, ops, b = size // BS, [], 0
        while b < nb:
            n = min(o.chunk_blocks, nb - b); ops.append(op(SOURCE_COPY, [(b, n)], src=[(b, n)])); b += n
        parts.append(partition(name, ops, (size, sha), (size, sha)))

    sig_len = len(signatures(b"\0" * 256))           # RSA-2048
    def manifest():
        m = f_uint(3, BS) + f_uint(4, len(blobs)) + f_uint(5, sig_len) + f_uint(12, o.minor)
        for p in parts: m += f_bytes(13, p)
        return m + f_uint(14, o.max_timestamp)
    man = manifest()
    header = b"CrAU" + struct.pack(">QQI", 2, len(man), sig_len)
    meta = header + man
    meta_sig = signatures(sign(o.key, hashlib.sha256(meta).digest()))
    assert len(meta_sig) == sig_len
    # payload hash: metadata + data, excluding the metadata signature and the payload signature blob
    payload_sig = signatures(sign(o.key, hashlib.sha256(meta + bytes(blobs)).digest()))
    assert len(payload_sig) == sig_len
    payload = meta + meta_sig + bytes(blobs) + payload_sig

    os.makedirs(o.out, exist_ok=True)
    pf = os.path.join(o.out, "payload.bin"); open(pf, "wb").write(payload)
    b64 = lambda d: base64.b64encode(d).decode()
    pkg = {
        "family": o.family, "build": o.build, "minor_version": o.minor, "max_timestamp": o.max_timestamp,
        "new_boot_sha256": new_sha.hex(),
        "system": o.system, "vendor": o.vendor,
        "payload_sha256": hashlib.sha256(payload).hexdigest(), "payload_size": len(payload),
        "headers": [f"FILE_HASH={b64(hashlib.sha256(payload).digest())}", f"FILE_SIZE={len(payload)}",
                    f"METADATA_HASH={b64(hashlib.sha256(meta).digest())}", f"METADATA_SIZE={len(meta)}"],
    }
    json.dump(pkg, open(os.path.join(o.out, "package.json"), "w"), indent=1)
    print(f"payload {len(payload)} bytes (boot xz {len(patch)}), {len(parts)} partitions, minor {o.minor}")

if __name__ == "__main__":
    main()
