"""Simulated Skydroid radio (HTTP :8066) and air unit controller (UDP :1901 on 127.0.0.1). Control: GET /ctl?x=y"""
import http.server,threading,socket,urllib.parse,re,sys,time
PK=sys.argv[1]
S=dict(key='1111111111111111',air='1111111111111111',cfun=1,set=0,band='0D,,05',drps=['24540','3','27'],ss='27',ssb='3,0',lose_ok=0,udp_mute=0,log=[],refuse='',tdd='0',hop='1',dlf='0,0',spec9='1',auto=0,autopid=0)
def linked(): return S['cfun'] and S['key']==S['air']
def at(c):
    if 'DAPI=' not in c and '?' not in c and 'DIPAN' not in c: S['log'].append(c)
    if S['refuse'] and c.startswith(S['refuse']): return '\r\n+CME ERROR: 100\r\n'
    ok='\r\nOK\r\n'
    if c=='AT^DIPAN': return '\r\n^DIPAN: '+('1,0,"192.168.144.10"' if linked() else '0')+'\r\n'+ok
    q={'AT^DAPI?':'^DAPI: "%s"'%S['key'],'AT^DAOCNDI?':'^DAOCNDI: '+S['band'],'AT^DRPS?':'^DRPS: %s,%s,"%s"'%tuple(S['drps']),'AT^DSSMTP?':'^DSSMTP: "%s"'%S['ss'],'AT^DFHC?':'^DFHC: '+S['hop'],'AT^DSTC?':'^DSTC: '+S['tdd'],'AT^DLF?':'^DLF: '+S['dlf'],
       'AT^DGMR?':'^DGMR:"CX6602N-RC_TEST"','AT^DPDBC?':'^DPDBC: 1,"UAV_COMM"\r\n^DPDBC: 2,"LMI40"','AT^DSONSSB?':'^DSONSSB:'+S['ssb']}
    if c in q: return '\r\n'+q[c]+'\r\n'+ok
    if c.startswith('AT+CFUN='): S['cfun']=int(c[-1]); return ok
    m=re.fullmatch(r'AT\^DAPI="(\w+)"',c)
    if m: S['key']=m[1]; return ok
    m=re.fullmatch(r'AT\^DAOCNDI=(\w\w)',c)
    if m: S['band']=m[1]+',,00'; return ok
    m=re.fullmatch(r'AT\^DRPS=,(\d),"(\d+)"',c)
    if m: S['drps'][1:]=[m[1],m[2]]; S['ssb']='3,3'; return ok
    m=re.fullmatch(r'AT\^DSSMTP="(\d+)"',c)
    if m: S['ss']=m[1]; return ok
    m=re.fullmatch(r'AT\^DSONSSB=(\d,\d)',c)
    if m: S['ssb']=m[1]; return ok
    m=re.fullmatch(r'AT\^DRPS=,(\d),',c)
    if m: S['drps'][1]=m[1]; return ok
    m=re.fullmatch(r'AT\^DRPC=,,"(\d+)"',c)
    if m: S['drps'][2]=m[1]; return ok
    m=re.fullmatch(r'AT\^DSTC=(\d)',c)
    if m: S['tdd']=m[1]; return ok
    m=re.fullmatch(r'AT\^DFHC=(\d)',c)
    if m: S['hop']=m[1]; return ok
    m=re.fullmatch(r'AT\^DLF=(0|1,\d+)',c)
    if m: S['dlf']='0,0' if m[1]=='0' else m[1]; return ok
    if c=='AT^DCIAC?': return '\r\n^DCIAC: %s\r\n\r\nOK\r\n'%S.get('aes','0')
    m=re.fullmatch(r'AT\^DCIAC=(\d)',c)
    if m: S['aes']=m[1]; return ok
    if c=='AT^DSONSSF=9,0': S['spec9']='0'; return ok
    if c=='AT^POWERCTL=1':
        if S['auto']: threading.Timer(3,lambda:(S.update(autopid=321),S['drps'].__setitem__(2,'27'))).start()
        return ok
    return '\r\nERROR\r\n'
class H(http.server.BaseHTTPRequestHandler):
    def log_message(s,*a): pass
    def out(s,t): s.send_response(200); s.end_headers(); s.wfile.write(t.encode())
    def do_GET(s):
        for k,v in urllib.parse.parse_qsl(urllib.parse.urlparse(s.path).query,True): S[k]=int(v) if v.isdigit() and len(v)<4 else v
        if S['set']: S['air']=PK; S['set']=0
        s.out('\n'.join(f'{k}={v}' for k,v in S.items()))
    def do_POST(s):
        b=s.rfile.read(int(s.headers['Content-Length'])).decode(); v=b.split('=',1)[1]
        if 'formAtcmd' in s.path: s.out(at(urllib.parse.unquote_plus(v)))
        elif 'Shell' in s.path:
            q=urllib.parse.unquote_plus(v); S['log'].append(q)
            if 'pidof' in q: s.out(str(S['autopid']) if S['autopid'] else '')
            else:
                if 'ctl.stop lmc-oms-install' in q: S['autopid']=0
                s.out('')
        else: s.out('\r\n^DAPR: "0.0.0.0.0.0.0.0.0.0.0.0.192.168.144.10",1,"-56",24765,"-80","-100","+17",50,"+27",1,2,4,0\r\n^DAPR: "0.0.0.0.0.0.0.0.0.0.0.0.192.168.144.10",2,"-68",24765,"-95","-100","+9",50,"+27",1,2\r\n' if linked() else '^DAPR is NULL')
def udp():
    u=socket.socket(socket.AF_INET,socket.SOCK_DGRAM); u.bind(('127.0.0.1',1901))
    while 1:
        d,a=u.recvfrom(999); x=0
        for i in d: x^=i
        if linked() and not x and d[15:16] in (b'\xf1',b'\xb1',b'\xb2'):
            if d[15]==0xb2: S['serial']='%d%d'%(d[17],d[18])
            z={0xf1:b'1.19',0xb1:bytes(map(int,S.get('serial','34'))),0xb2:b'OK'}[d[15]]; r=b'fengyingdianzi:'+d[15:16]+bytes([len(z)])+z; y=0; [y:=y^i for i in r]; u.sendto(r+bytes([y]),a); continue
        if not linked() or S['udp_mute'] or x or not d.startswith(b'fengyingdianzi:\xc2\x10') or len(d)!=34: continue
        S['air']=d[17:33].decode()
        if not S['lose_ok']: r=b'fengyingdianzi:\xc2\x02OK'; y=0; [y:=y^i for i in r]; u.sendto(r+bytes([y]),a)
threading.Thread(target=udp,daemon=True).start(); http.server.ThreadingHTTPServer(('127.0.0.1',8066),H).serve_forever()
