"""Simulated AT32F407 that runs out/air.bin in real time: clocks, flash, serial ports with DMA, network chip. Network = a TAP device, so normal programs can talk to it.
Serial ports and DMA keep real time at the set speed. Must run in its own network namespace (see test_air.sh)."""
import os,struct,time,fcntl,threading,collections
from unicorn import *; from unicorn.arm_const import *
HERE=os.path.dirname(os.path.abspath(__file__)); BASE=0x08010000; SKY=0x0803f800; MAIN=0x0803f000
NAMES={0x40013800:'serial1',0x40004c00:'fc',0x40005000:'radio',0x40016000:'sticks',0x40016400:'serial0'}
REQ={0x19:('serial1',0),0x1a:('serial1',1),0x1f:('fc',0),0x20:('fc',1),0x21:('radio',0),0x22:('radio',1),0x23:('sticks',0),0x24:('sticks',1),0x25:('serial0',0),0x26:('serial0',1)}
def tap(name='air0'):
    f=os.open('/dev/net/tun',os.O_RDWR|os.O_NONBLOCK); fcntl.ioctl(f,0x400454ca,struct.pack('16sH22x',name.encode(),0x1002)); os.system(f'ip link set lo up; ip link set {name} up; ip addr add 192.168.144.100/24 dev {name}'); return f
class Port:
    def __init__(s): s.rx=collections.deque(); s.tx=[]; s.free=0; s.last=0; s.regs={0:0xc0}; s.on_tx=None
    def baud(s): return 100e6/max(1,s.regs.get(8,0))
    def byte(s): return (12 if s.regs.get(0x0c,0)&0x1000 else 10)/s.baud()
class Chip:
    def __init__(s,image,flash=None,fd=None):
        s.flash=bytearray(flash or b'\xff'*0x40000); s.flash[0x10000:0x10000+len(image)]=image; s.fd=fd; s.ports={n:Port() for n in NAMES.values()}; s.resets=0; s.errors=[]; s.stop=False; s.link=True; s.fed=time.time(); s.longest=0; s.passes=0; s.drop=0; s.phy=False; s.low=0; s.button=0x40; s.large='small' not in __import__('sys').argv; s.cut=False
        s.lock=threading.Lock(); s.boot()
    def boot(s):
        u=s.u=Uc(UC_ARCH_ARM,UC_MODE_THUMB|UC_MODE_MCLASS); u.ctl_set_cpu_model(UC_CPU_ARM_CORTEX_M4); s.reg={}; s.dma={}; s.src={}; s.erasing=0; s.t0=time.time(); s.fed=None; s.rxi=s.txi=0
        for p in s.ports.values(): p.regs={0:0xc0}; p.free=0
        u.mem_map(0x08000000,0x40000); u.mem_write(0x08000000,bytes(s.flash)); u.mem_map(0x20000000,0x38000); u.mem_write(0x20000000,os.urandom(0x38000)); u.mem_map(0x1ffff000,0x1000); u.mem_write(0x1ffff7e8,bytes(range(1,13))); u.mem_write(0x1ffff810,b'\xfe' if s.large else b'\xff')
        u.mmio_map(0x40000000,0x30000,s.rd,None,s.wr,None); u.mmio_map(0xe0000000,0x10000,lambda u,a,n,d:s.reg.get(0xe0000000+a,0),None,s.sys,None)
        u.hook_add(UC_HOOK_MEM_WRITE,s.flash_write,begin=0x08000000,end=0x0803ffff); u.hook_add(UC_HOOK_MEM_INVALID,s.invalid)
        sp,pc=struct.unpack_from('<2I',s.flash,0x10000); u.reg_write(UC_ARM_REG_SP,sp); s.pc=pc|1; s.reset=False
    def invalid(s,u,t,a,n,v,d): s.errors.append('bad address %08x at %08x'%(a,u.reg_read(UC_ARM_REG_PC))); return False
    def sys(s,u,a,n,v,d):
        s.reg[0xe0000000+a]=v
        if a==0xed0c and v==0x05fa0004: s.reset=True; u.emu_stop()
    def flash_write(s,u,t,a,n,v,d):
        v&=(1<<8*n)-1; old=int.from_bytes(u.mem_read(a,n),'little')
        if not s.reg.get(0x40022010,0x80)&1 or s.reg.get('locked',True) or n!=4 or old!=0xffffffff or a<0x0803e800: s.errors.append('flash write %08x without permission or not empty'%a)
        s.flash[a-0x08000000:a-0x08000000+n]=v.to_bytes(n,'little')
    # DMA channels: key = (controller, channel)
    def chan(s,a):
        c=0x40020000 if a<0x40020400 else 0x40020400; o=a-c-8; return (c,o//20+1),o%20
    def who(s,k):
        c,n=k; r=s.reg.get(c+(0xa0 if n<5 else 0xa4),0)>>8*((n-1)%4)&255
        if not s.reg.get(c+0xa4,0)>>24&1: return None,0
        return REQ.get(r,(None,0))
    def feed(s,k,c):                                          # receive: bytes that have come in by now
        name,tx=s.who(k); p=s.ports.get(name); now=time.time()
        if not p or tx or not c.get(0,0)&1 or not p.regs.get(0x14,0)&0x40 or not p.regs.get(0x0c,0)&4: return
        size=c['size']; per=p.byte(); got=bytearray(); at=size-c[4]; last=p.last; rx=p.rx
        def flush():
            if got: s.u.mem_write(c[12]+at,bytes(got))
        while rx and len(got)<4096:
            x=rx[0]; w=x[0]; t=last+per
            if w>t: t=w
            if t>now: break
            rx.popleft(); last=t; got.append(x[1]); c[4]-=1
            if not c[4]: flush(); got.clear(); at=0; c[4]=size
        p.last=last; flush()
    def rd(s,u,a,n,d):
        a+=0x40000000
        if a==0x40001024: return int((time.time()-s.t0)*10000)&0xffff
        if a==0x40021000: v=s.reg.get(a,0x83); return v|(2 if v&1 else 0)|(1<<17 if v>>16&1 else 0)|(1<<25 if v>>24&1 else 0)
        if a==0x40021004: v=s.reg.get(a,0)&~0xc; return v|(v&3)<<2
        if a==0x4002200c: return 1 if time.time()<s.erasing else 0x20
        if a==0x40022010: return s.reg.get(a,0)&~0x80|(0x80 if s.reg.get('locked',True) else 0)
        if a==0x40028010: return s.reg.get(a,0)&~1
        if a==0x40028014 and not s.phy: return 0xffff
        if a==0x40028014:
            r=s.reg.get(0x40028010,0); return {1:0x786d if s.link else 0x7849,4:0x1e1,5:0x45e1}.get(r>>6&31,0)
        if a==0x40029000: return s.reg.get(a,0)&~1
        if a==0x40010808: return s.button
        if 0x40020000<=a<0x40020800 and 8<=(a&0x3ff)<8+140:
            k,o=s.chan(a); c=s.dma.setdefault(k,{})
            if o==4 and c.get(0,0)&1:
                if c[0]&0x10: return max(0,c[4]-int((time.time()-c['t'])/c['per']))
                s.feed(k,c)
            return c.get(o,0)
        b=a&~0x3ff
        if b in NAMES:
            p=s.ports[NAMES[b]]; o=a-b
            return 0x80|(0x40 if time.time()>=p.free else 0) if o==0 else p.regs.get(o,0)
        return s.reg.get(a,0)
    def wr(s,u,a,n,v,d):
        a+=0x40000000
        if 0x40020000<=a<0x40020800 and 8<=(a&0x3ff)<8+140:
            k,o=s.chan(a); c=s.dma.setdefault(k,{}); c[o]=v
            if o==0 and v&1:
                c['size']=c.get(4,0); name,tx=s.who(k); p=s.ports.get(name)
                if not p or c.get(8)!={b:x for x,b in NAMES.items()}[name]+4 or bool(v&0x10)!=bool(tx): s.errors.append('DMA channel %s wrong: %s'%(k,c)); return
                if tx:
                    c['t']=time.time(); c['per']=p.byte(); p.free=c['t']+p.byte()*(c[4]+1); data=bytes(u.mem_read(c[12],c[4]))
                    if not p.regs.get(0x0c,0)&8 or not p.regs.get(0x14,0)&0x80: s.errors.append('send while the port is off: '+name)
                    p.tx.append((c['t'],round(p.baud()),p.regs[0x0c]&0x1400,data)); p.on_tx and p.on_tx(data)
            return
        b=a&~0x3ff
        if b in NAMES: s.ports[NAMES[b]].regs[a-b]=v; return
        s.reg[a]=v
        if a==0x40011014 and v&0x100: s.low=time.time(); s.phy=False
        if a==0x40011010 and v&0x100: s.phy=bool(s.low) and time.time()-s.low>.0015 and s.reg.get(0x40011004,0)&15 in (1,2,3)      # reset line of the network chip, PC8
        if a==0x40003000 and v==0xaaaa:
            t=time.time(); s.passes+=1
            if s.fed: s.longest=max(s.longest,t-s.fed)
            s.fed=t
        elif a==0x40022004:
            if v==0xcdef89ab and s.reg.get('k')==0x45670123: s.reg['locked']=False
            s.reg['k']=v
        elif a==0x40022010:
            if v&0x80: s.reg['locked']=True
            if v&0x42==0x42:
                p=s.reg[0x40022014]&~0x7ff
                if s.reg.get('locked',True) or p<0x0803e800: s.errors.append('erase %08x refused'%p); return
                s.flash[p-0x08000000:p-0x08000000+2048]=b'\xff'*2048; u.mem_write(p,b'\xff'*2048); s.erasing=time.time()+.05
        elif a==0x40029004: s.send()
        elif a==0x4002900c: s.rxi=v
        elif a==0x40029010: s.txi=v
    def d32(s,a): return struct.unpack('<4I',s.u.mem_read(a,16))
    def send(s):
        for _ in range(16):
            if not s.txi: return
            st,l,b,nx=s.d32(s.txi)
            if not st>>31: return
            if s.link and s.phy and s.reg.get(0x40028000,0)&8 and s.fd is not None:
                f=bytes(s.u.mem_read(b,l&0x1fff)); f+=b'\0'*(60-len(f))
                try: os.write(s.fd,f)
                except OSError as e: s.errors.append('tap '+str(e))
            s.u.mem_write(s.txi,struct.pack('<I',st&0x7fffffff)); s.txi=nx
    def receive(s):
        for _ in range(8):
            try: f=os.read(s.fd,2000)
            except BlockingIOError: return
            if not s.link or not s.phy or not s.reg.get(0x40028000,0)&4 or not s.rxi: continue
            st,l,b,nx=s.d32(s.rxi)
            if not st>>31: s.drop+=1; s.reg[0x40029014]=s.reg.get(0x40029014,0)|0x80; continue
            s.u.mem_write(b,f+b'crc0'); s.u.mem_write(s.rxi,struct.pack('<I',(len(f)+4)<<16|0x300)); s.rxi=nx
    def run(s):
        while not s.stop:
            try: s.u.emu_start(s.pc,0xfffffffe,0,3000)
            except UcError as e: s.errors.append('%s at %08x'%(e,s.u.reg_read(UC_ARM_REG_PC))); return
            s.pc=s.u.reg_read(UC_ARM_REG_PC)|1
            if s.cut: s.cut=False; s.reset=True
            if s.reset: s.resets+=1; s.boot(); continue
            if s.fd is not None: s.receive()
            if s.fed and time.time()-s.fed>1.2: s.errors.append('watchdog'); return
    def start(s): s.th=threading.Thread(target=s.run,daemon=True); s.th.start(); return s
    def put(s,name,data,when=0): s.ports[name].rx.extend((when or time.time(),b) for b in data)
