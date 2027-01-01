#!/usr/bin/env python3
"""magisk_cert.bin: only the certificate of the official Magisk app, in the form Magisk's core reads it (read_certificate() in core/cert.cpp).
The core compares the installed Magisk app with it; without it, it takes the genuine app for a fake and uninstalls it at every start. Magisk itself
uses its placeholder app (stub.apk) for this; that would also be installed on every controller, so H30NG only brings the certificate.
usage: mkcert.py stub.apk|magisk.apk OUT"""
import struct, sys
b = open(sys.argv[1], "rb").read(); e = b.rindex(b"PK\5\6"); cd = struct.unpack_from("<I", b, e + 16)[0]
assert b[cd - 16:cd] == b"APK Sig Block 42"; n = struct.unpack_from("<Q", b, cd - 24)[0]; p = cd - n; cert = None
while p < cd - 24:
    l, i = struct.unpack_from("<QI", b, p)
    if i == 0x7109871a:
        q = p + 12 + 12; q += 4 + struct.unpack_from("<I", b, q)[0] + 4; c = struct.unpack_from("<I", b, q)[0]; cert = b[q + 4:q + 4 + c]
    p += 8 + l
u = lambda x: struct.pack("<I", len(x)) + x
signed = u(u(b"")[:0]) + u(u(cert)) + u(b""); signer = u(signed) + u(b"") + u(b"")
v2 = struct.pack("<I", 0x7109871a) + u(u(signer)); pairs = struct.pack("<Q", len(v2)) + v2; size = struct.pack("<Q", len(pairs) + 24)
blk = size + pairs + size + b"APK Sig Block 42"
out = blk + b"PK\5\6" + bytes(8) + struct.pack("<IIH", 0, len(blk), 0); open(sys.argv[2], "wb").write(out)
import hashlib; print(len(out), "certificate sha256", hashlib.sha256(cert).hexdigest())
