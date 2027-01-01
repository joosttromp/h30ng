#!/usr/bin/env python3
"""Plays the air unit's controller (UDP). usage: sim.py <port> <byteorder> [lose]    lose: drops some answers"""
import socket,sys,random
s=socket.socket(socket.AF_INET,socket.SOCK_DGRAM); s.bind(('127.0.0.1',int(sys.argv[1]))); H=b'fengyingdianzi:'; img={}; ver=b'1.9'; lose='lose' in sys.argv; random.seed(4)
def bcc(x):
    b=0
    for i in x: b^=i
    return bytes([b])
def crc(d):
    c=0
    for b in d:
        c^=b<<8
        for _ in range(8): c=((c<<1)^0x1021 if c&0x8000 else c<<1)&0xffff
    return c
while 1:
    d,a=s.recvfrom(999); assert d[:15]==H and bcc(d[:-1])==d[-1:] and d[16]==len(d)-18; k,p=d[15],d[17:-1]
    def rep(x):
        if lose and k==0xE2 and random.random()<.02: return
        f=H+bytes([k,len(x)])+x; s.sendto(f+bcc(f),a)
    if k==0xF1: rep(ver)
    elif k==0xE1: img={}; rep(b'OK')
    elif k==0xE2 and lose and random.random()<.01: rep(b'NO')
    elif k==0xE2: img[int.from_bytes(p[:4],sys.argv[2])]=p[4:]; rep(b'OK')
    elif k==0xE3:
        full=b''.join(img[i] for i in sorted(img)); ok=crc(full)==int.from_bytes(p,'big'); open('/tmp/sim_got.bin' if 0 else sys.argv[-1],'wb').write(full) if sys.argv[-1].endswith('.bin') else None
        ver=full[64:96].split(b'|')[-1].split(b'\0')[0] if ok else ver; rep(b'OK' if ok else b'NO')
