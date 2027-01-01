"""Tests the complete image in the simulated chip. Start with test_air.sh."""
import sys,os,time,struct,socket,random,threading; sys.path.insert(0,os.path.dirname(os.path.abspath(__file__)))
from chip import *
IP='192.168.144.101'; R=random.Random(1); bad=0
def check(ok,t):
    global bad; bad+=not ok; print('ok  ' if ok else 'BAD ',t,flush=True)
def crc16(p):
    c=0
    for b in p:
        c^=b<<8
        for _ in range(8): c=(c<<1^0x1021 if c&0x8000 else c<<1)&0xffff
    return c
def crc8(p):
    c=0
    for b in p:
        c^=b
        for _ in range(8): c=(c<<1^0xd5 if c&0x80 else c<<1)&0xff
    return c
def frame(v): p=sum(x<<11*i for i,x in enumerate(v)).to_bytes(22,'little'); return b'\xfc\xb1\x16'+p+crc16(p).to_bytes(2,'big')
def chans(p): x=int.from_bytes(p,'little'); return [x>>11*i&0x7ff for i in range(16)]
cs=socket.socket(socket.AF_INET,socket.SOCK_DGRAM)
def cmd(c,d,t=1.0,tries=3):
    f=b'fengyingdianzi:'+bytes([c,len(d)])+d; x=0
    for b in f: x^=b
    for _ in range(tries):
        cs.settimeout(t); cs.sendto(f+bytes([x]),(IP,1901))
        try:
            r=cs.recv(400); y=0
            for b in r: y^=b
            assert y==0 and r[:15]==b'fengyingdianzi:' and r[16]==len(r)-18
            if r[15]==c: return r[17:-1]
        except socket.timeout: pass
fd=tap(); img=open(HERE+'/../out/air.bin','rb').read(); flash=bytearray(b'\xff'*0x40000)
flash[0x3f800:0x3f830]=struct.pack('<12I',3,0,0,0,4,0,0,0,0x6590a8c0,0x0190a8c0,0xffffff,0); flash[0x3f000:0x3f00c]=struct.pack('<3I',0x54554f48,1,~1&0xffffffff)
c=Chip(img,flash,fd).start(); P=c.ports
def wait(f,t=5):
    e=time.time()+t
    while time.time()<e:
        if f(): return True
        time.sleep(.01)
    return False
last=[R.randrange(182,1822) for _ in range(16)]; sticks_on=True; sent=[]
def sticks():
    while not c.stop:
        if sticks_on: last[R.randrange(16)]=R.randrange(182,1822); sent.append(list(last)); c.put('sticks',frame(last))
        time.sleep(.01)
threading.Thread(target=sticks,daemon=True).start()
check(cmd(0xf1,b'VERSION',1,10) is not None,'answers on the network after the start, version %s'%cmd(0xf1,b'VERSION'))
check(cmd(0xa1,b'IP:0')==b'0,192,168,144,101','own address read'); check(cmd(0xb1,b'UART')==b'\x03\x04','speeds taken over from Skydroid\'s page'); check(cmd(0xc1,b'H30OUT?')==b'CRSFNC,3','output taken over from the test firmware')
check(os.system('ping -c 50 -i 0.01 -W 1 -q %s >/dev/null'%IP)==0,'ping 50 of 50')
links=[]
def look(mode,t=1.0):
    port='serial1' if mode=='CRSF1' else 'fc'; P[port].tx.clear(); other='fc' if mode=='CRSF1' else 'serial1'; P[other].tx.clear(); time.sleep(t); tx=list(P[port].tx); want=[x for x in sent[-400:]]; ok=len(tx)>50*t
    links.extend(d for *_,d in tx if len(d)==14); tx=[x for x in tx if len(x[3])!=14]
    for _,baud,fmt,d in tx:
        if mode=='SBUS': ok&=baud==100000 and fmt==0x1400 and len(d)==25 and d[0]==15 and d[24]==0 and d[23]==0 and chans(d[1:23]) in want
        else: ok&=baud==420168 and fmt==0 and len(d)==26 and d[:3]==b'\xc8\x18\x16' and crc8(d[2:25])==d[25] and [x+10 for x in chans(d[3:25])] in want
    return ok and not P[other].tx,len(tx)
for m in ('CRSFNC','SBUS','CRSF1','CRSFNC','CRSF1','SBUS'):
    a=cmd(0xc1,b'H30OUT='+m.encode()); time.sleep(.1); ok,n=look(m); check(a==m.encode()+b',3' and ok,'output %s: %d frames in 1 s, all right, nothing on the other port'%(m,n))
# failsafe
P['fc'].tx.clear(); sticks_on=False; t=time.time(); time.sleep(1); tx=list(P['fc'].tx); fl=next((a-t for a,_,_,d in tx if d[23]&4),9); fs=next((a-t for a,_,_,d in tx if d[23]&8),9)
check(.01<fl<.08 and .45<fs<.56,'SBUS link lost: frame lost after %.0f ms, failsafe after %.0f ms'%(fl*1000,fs*1000))
cmd(0xc1,b'H30OUT=CRSF1'); P['serial1'].tx.clear(); time.sleep(.5); check(not P['serial1'].tx,'CRSF link lost: silence'); sticks_on=True; time.sleep(1.5); P['serial1'].tx.clear(); sticks_on=False; t=time.time(); time.sleep(1.2); x=[a-t for a,*_ in P['serial1'].tx]; check(x and max(x)<.06,'CRSF: last frame of any kind %.0f ms after the last stick frame'%(1000*max(x))); sticks_on=True; time.sleep(.3); check(look('CRSF1')[0],'sticks back'); 
# telemetry of CRSF1 to UDP 14551, network data stays off the port
u1=socket.socket(socket.AF_INET,socket.SOCK_DGRAM); u1.bind(('',14551)); u1.settimeout(.5); u2=socket.socket(socket.AF_INET,socket.SOCK_DGRAM); u2.bind(('',14552)); u2.settimeout(.5); u0=socket.socket(socket.AF_INET,socket.SOCK_DGRAM); u0.bind(('',14550)); u0.settimeout(.5)
def drain(u):
    b=b''
    try:
        while 1: b+=u.recv(2000)
    except socket.timeout: return b
def through(port,u,n=3000): drain(u); d=R.randbytes(n); c.put(port,d); return drain(u)==d
u1.sendto(b'must not come out',(IP,14551)); check(through('serial1',u1) and look('CRSF1')[0],'CRSF1: telemetry complete to the H30, nothing strange on the port')
cmd(0xc1,b'H30OUT=CRSFNC'); time.sleep(.1); check(through('fc',u2) and look('CRSFNC')[0],'NC plug: telemetry complete to UDP 14552'); check(through('serial1',u1),'serial 1 free meanwhile: UDP 14551 complete')
# serial ports
check(through('serial0',u0),'serial 0 to UDP 14550, without being asked')
for n,port in ((0,'serial0'),(1,'serial1')):
    t=[socket.create_connection((IP,14550+n),3) for _ in range(3)]; time.sleep(.2); d=R.randbytes(20000); c.put(port,d); got=[b'']*3
    for i,s in enumerate(t):
        s.settimeout(3)
        try:
            while len(got[i])<len(d): got[i]+=s.recv(4000)
        except socket.timeout: pass
    check([g==d for g in got]==[True]*3,'%s: 3 TCP connections each get all 20000 bytes'%port)
    P[port].tx.clear(); d=R.randbytes(30000); t[0].sendall(d); wait(lambda:sum(len(x[3]) for x in P[port].tx)>=len(d),9); check(b''.join(x[3] for x in P[port].tx)==d,'%s: 30000 bytes from the network out in order (sender waits, nothing lost)'%port)
    P[port].tx.clear(); (u0,u1)[n].sendto(b'hello from udp',(IP,14550+n)); time.sleep(.2); check(b''.join(x[3] for x in P[port].tx)==b'hello from udp','%s: UDP out'%port)
    more=[socket.create_connection((IP,14550+n),3) for _ in range(6)]; time.sleep(.3); more[-1].settimeout(2); c.put(port,b'x'*50); check(more[-1].recv(100)[:1]==b'x','%s: more than 4 connections: the newest works'%port)
    for s in t+more: s.close()
check(cmd(0xb2,b'\x09\x08')==b'OK' and cmd(0xb1,b'UART')==b'\x09\x08','speeds changed'); u0.sendto(b'fast',(IP,14550)); u1.sendto(b'fast',(IP,14551)); time.sleep(.2)
check(round(P['serial0'].baud()/921600,2)==1 and round(P['serial1'].baud()/460800,2)==1,'ports run at the new speeds: %d, %d'%(P['serial0'].baud(),P['serial1'].baud())); check(cmd(0xb2,b'\x0a\x04')==b'NO','unknown speed refused')
# radio module: answers commands, reports its signal
class Radio:
    def __init__(s): s.key='1234567812345678'; s.on=True; s.report=False; s.log=[]; s.buf=b''; s.dead=False; s.ip='192.168.144.10'; P['radio'].on_tx=s.rx; threading.Thread(target=s.tick,daemon=True).start()
    def say(s,t): c.put('radio',('\r\n'+t+'\r\n').encode(),time.time()+.03)
    def rx(s,d):
        s.buf+=d
        while b'\r\n' in s.buf:
            l,s.buf=s.buf.split(b'\r\n',1); l=l.decode(); s.log.append(l)
            if s.dead: continue
            if l=='AT^DAPI?': s.say('^DAPI: "%s"'%s.key)
            elif l=='AT^NETIFCFG?': s.say('^NETIFCFG: 2,"%s"'%s.ip)
            elif l.startswith('AT^NETIFCFG=2'): s.ip=l.split('"')[1]
            elif l.startswith('AT^DAPI='):
                if s.on: s.say('ERROR'); continue
                s.key=l.split('"')[1]
            elif l.startswith('AT+CFUN='): s.on=l[-1]=='1'
            elif l=='AT^DRPR=1': s.report=True
            s.say('OK')
    def tick(s):
        while not c.stop:
            if s.report and not s.dead: s.say('^DRPR: 1,24765,18,"-51",80,"-71","-29","+22",0,"+27",15266,572718,0,12,50,12,1,"+27","+13",12807'); s.say('^DRPR: 2,24765,18,"-68",97,"-88","-29","+20",0,"+27",15266,572718,0,12,50,12,1,"+28","+6",12807')
            time.sleep(1)
q=Radio(); time.sleep(8); links.clear(); look('CRSFNC'); l=links[-1]; check(20<=len(links)<=36 and l[:3]==b'\xc8\x0c\x14' and crc8(l[2:13])==l[13] and l[3]==71 and l[4]==88 and l[5]>=90 and l[6]==22 and l[7]==0,'link quality to the flight controller %d times a second: -%d and -%d dBm, %d %%, SNR %d'%(len(links),l[3],l[4],l[5],l[6]))
check(cmd(0xa1,b'IP:1')==b'192.168.144.10','address of the radio read'); check(cmd(0xa2,b'1,192.168.144.11')==b'OK' and q.ip=='192.168.144.11','and changed'); cmd(0xa2,b'1,192.168.144.10'); check(cmd(0xd1,b'1')==b'OK' and q.log[-1]=='AT^POWERCTL=1','restart of the radio')
check(cmd(0xc2,b'1111222233334444')==b'NO' and q.key=='1234567812345678','new key without pairing: refused')
def press(t): c.button=0; time.sleep(t); c.button=0x40
press(1); time.sleep(1); check(q.key=='1234567812345678','SET 1 s: nothing'); press(2.4); ok=wait(lambda:q.key=='8'*16 and q.on,8); check(ok and q.log[-6:]==['AT^DAPI?','AT+CFUN=0','AT^DAOCNDI=0D','AT^DDTC=2','AT^DAPI="8888888888888888"','AT+CFUN=1'],'SET 2 s: pairing, right order'); check(b'pairing=1' in cmd(0xc1,b'H30LINK?'),'reported'); check(look('CRSFNC')[0],'outputs go on meanwhile')
a=cmd(0xc2,b'1111222233334444'); b=cmd(0xc2,b'1111222233334444'); check(a==b==b'OK' and q.key=='8'*16,'new key accepted, answer comes before the radio is switched'); check(wait(lambda:q.key=='1111222233334444' and q.on,8),'radio has the new key'); time.sleep(1); check(b'pairing=0' in cmd(0xc1,b'H30LINK?'),'pairing finished')
# power cut in the middle of pairing, and a radio that starts slowly
press(2.4); wait(lambda:q.key=='8'*16 and q.on,8); q.dead=True; q.report=False; n=c.resets; c.cut=True; wait(lambda:c.resets>n); time.sleep(6); q.dead=False; check(wait(lambda:q.key=='1111222233334444' and q.on,20),'power cut while pairing: the key from before comes back by itself')
# locked while armed
def beat(armed): 
    p=struct.pack('<I5B',0,1,3,0x80|1 if armed else 1,4,3); h=bytes([9,0,0,7,1,1,0,0,0]); x=0xffff
    for v in h+p+bytes([50]): t=v^(x&255); t=(t^(t<<4))&255; x=(x>>8)^(t<<8)^(t<<3)^(t>>4)
    c.put('serial0',b'\xfd'+h+p+struct.pack('<H',x)); time.sleep(.2)
time.sleep(1); beat(True); k=q.key; n=c.resets; r=[cmd(*x) for x in ((0xc1,b'H30OUT=SBUS'),(0xb2,b'\x04\x04'),(0xd1,b'0'),(0xd1,b'1'),(0xe1,b'UPGRADE'),(0xa2,b'0,192.168.144.77'),(0xc2,b'1111222233334444'))]; press(2.5); time.sleep(2)
check(r==[b'NO']*7 and q.key==k and c.resets==n and cmd(0xc1,b'H30OUT?')==b'CRSFNC,3','armed: output, speeds, restart, update, address, key and SET all refused'); beat(False); check(cmd(0xc1,b'H30OUT=CRSFNC')==b'CRSFNC,3','disarmed: free again')
# a reader that stops reading
s=socket.create_connection((IP,14550),3); f=socket.create_connection((IP,14550),3); f.settimeout(3); time.sleep(.2); d=R.randbytes(120000); got=bytearray()
def reader():
    try:
        while len(got)<len(d): got.extend(f.recv(8000))
    except socket.timeout: pass
th=threading.Thread(target=reader); th.start()
for i in range(0,len(d),2000): c.put('serial0',d[i:i+2000]); time.sleep(.05)
th.join(); check(len(got)>.9*len(d) ,'one connection never reads: the other still got %d of %d'%(len(got),len(d))); check(look('CRSFNC')[0],'sticks undisturbed'); s.close(); f.close()
# rubbish on the network
g=socket.socket(socket.AF_INET,socket.SOCK_DGRAM)
for i in range(3000):
    m=R.randbytes(R.randrange(0,300)); m=m if i%3 else b'fengyingdianzi:'+m; g.sendto(m,(IP,1901)); 
    if i%50==0: time.sleep(.01)
time.sleep(.5); check(cmd(0xf1,b'VERSION') is not None and look('CRSFNC')[0],'3000 rubbish packets: nothing happened, sticks go on')
# cable out and back
c.link=False; time.sleep(1); ok=look('CRSFNC')[0]; c.link=True; time.sleep(1); check(ok and cmd(0xf1,b'VERSION',1,5) is not None,'network cable out: sticks go on, comes back')
# restart keeps settings
n=c.resets; cmd(0xd1,b'0',.2,1); check(wait(lambda:c.resets==n+1),'restart command'); time.sleep(1); check(cmd(0xb1,b'UART',1,5)==b'\x09\x08' and cmd(0xc1,b'H30OUT?')==b'CRSFNC,3' and look('CRSFNC')[0],'settings kept')
check(cmd(0xa2,b'0,192.168.144.300')==b'NO' and cmd(0xa2,b'0,192.168.144')==b'NO' and cmd(0xa2,b'0,192.168.144.102')==b'OK' and struct.unpack_from('<I',c.flash,0x3f820)[0]==0x6690a8c0,'address: nonsense refused, good one stored where the bootloader reads it'); check(cmd(0xa2,b'0,192.168.144.101')==b'OK','address back')
n=c.resets; cmd(0xe1,b'UPGRADE',.2,1); check(wait(lambda:c.resets==n+1) and struct.unpack_from('<12I',c.flash,0x3f800)==(3,0,0,0,4,0,0,0,0x6590a8c0,0x0190a8c0,0xffffff,2),'update command: flag set for the bootloader, rest of its page untouched, restarted')
c.stop=True; c.th.join(2); check(not c.errors,'no forbidden access, no watchdog: %s'%c.errors[:5]); print('longest pass %.1f ms, %d passes, %d frames lost for lack of buffers'%(c.longest*1000,c.passes,c.drop)); print('FAILED: %d'%bad if bad else 'test_air: ok',flush=True); os._exit(bool(bad))
