#!/usr/bin/env python3
"""Run h30ng_pd9v.sh against a pretend charger. usage: sim_pd.py OFFER_MA TRIP_MA SECONDS [SEC:PERCENT ...]   (trip 0 = never; env TRIP5 = limit at 5 V, NOPD=1)"""
import os, re, struct, subprocess, sys, tempfile, threading, time
offer, trip, secs = map(int, sys.argv[1:4]); changes = [tuple(map(int, x.split(':'))) for x in sys.argv[4:]]
R = tempfile.mkdtemp(); H = os.path.dirname(os.path.abspath(__file__))
def w(p, v):
    os.makedirs(os.path.dirname(R + p), exist_ok=True); open(R + p + '~', 'w').write(str(v) + '\n'); os.rename(R + p + '~', R + p)
def rd(p):
    try: return open(R + p).read().strip()
    except OSError: return ''
U, P, B = '/sys/class/usbpd/usbpd0/', '/sys/class/power_supply/usb/', '/sys/class/power_supply/bq27541-0/'
X = '/sys/class/power_supply/'
w(B + 'capacity', 50); w(B + 'voltage_now', 3900000); w('/sys/module/policy_engine/parameters/disable_usb_pd', 'N')
w(P + 'typec_mode', 'Source attached (high current)'); w('/sys/kernel/debug/pmic-votable/USB_ICL/status', 'CTM_VOTER: en=1 v=1000000'); w(P + 'voltage_now', 5000000)
w('/dev/kmsg', ''); w(U + 'src_cap_id', 0); w(U + 'contract', 'none'); w('/data/system/h30ng/boot.conf', 'radio=off')
for c in ('sgm41510', 'sgm41511'): w(X + c + '/registers', '0x00=0x10'); w(X + c + '/online', 1)
s = open(H + '/h30ng_pd9v.sh').read()
s = re.sub(r'(?<![\w$])/(sys|dev|data)/', lambda m: R + '/' + m.group(1) + '/', s).replace('> %s/dev/kmsg' % R, '>> %s/log' % R)
# registers written as "0 xx" read back as 0x00=0xxx
s = s.replace('r0() {', 'getprop() { echo normal; }; mount() { false; }; chcon() { :; }\nr0() {').replace("sed -n 's/^0x00=//p' $1", "sed -n 's/^0x00=//p;s/^0 \\(0x\\)*\\(..\\)$/0x\\2/p' $1")
open(R + '/s.sh', 'w').write(s)
capid = 0; at = [0.0]; T0 = time.time(); stop = False
def attach():
    global capid
    capid += 1
    for n in range(1, 8): w(U + 'pdo%d' % n, '%08x' % {1: (100 << 10) | (200 if not offer else 300), 2: (180 << 10) | offer // 10 if offer else 0}.get(n, 0))
    w(U + 'rdo', '10000000'); w(U + 'select_pdo', ''); w(P + 'voltage_now', 5000000); w(X + 'sgm41510/online', 1); threading.Thread(target=driver, args=(capid,), daemon=True).start()
def driver(me):          # as measured: raised at 0, 1.8 and 2.1 s after plugging in; PD contact at 2.0 s
    for wait in (0, 1.8, .3):
        time.sleep(wait)
        if capid != me: return
        w(X + 'sgm41511/registers', '0x00=0x17')
        if wait == 1.8 and not os.environ.get('NOPD'): time.sleep(.2); w(U + 'contract', 'explicit'); w(U + 'src_cap_id', me)
def load():
    def reg(c, step):
        v = rd(X + c + '/registers').split()[-1].split('=')[-1]; v = int(v, 16)
        return 0 if v & 0x80 else (v & (0x3f if step == 50 else 0x1f)) * step + 100
    return int(rd(P + 'ctm_current_max') or 1000000) // 1000 + reg('sgm41510', 50) + reg('sgm41511', 100)
def charger():
    down = 0; peak = 0
    while not stop:
        time.sleep(.05); now = time.time() - T0
        for c in list(changes):
            if now > c[0]: changes.remove(c); w('/data/system/h30ng/boot.conf', 'radio=off\npd_percent=%d' % c[1]); print('%5.1f  bar set to %d %%' % (now, c[1]))
        if down:
            if time.time() > down: down = 0; attach(); print('%5.1f  charger back' % now)
            continue
        sel = rd(U + 'select_pdo').split()
        if len(sel) == 2 and rd(U + 'rdo')[0] != sel[1]: w(U + 'rdo', sel[1] + '0000000'); w(P + 'voltage_now', 9000000)
        t5 = int(os.environ.get('TRIP5', 0))
        if t5 and rd(U + 'contract') == 'explicit' and rd(U + 'rdo')[0] == '1' and load() > t5:
            time.sleep(.2)
            if load() > t5: print('%5.1f  CUT OUT at 5 V, %d mA' % (now, load())); w(U + 'contract', 'none'); w(X + 'sgm41510/online', 0); down = time.time() + 1.5; continue
        if rd(U + 'rdo')[0] == '2':
            try: l = load()
            except (ValueError, IndexError): continue
            if trip and l > trip:
                print('%5.1f  CUT OUT at %d mA' % (now, l)); w(U + 'contract', 'none'); w(X + 'sgm41510/online', 0); w(U + 'rdo', '00000000'); w(U + 'src_cap_id', capid + 1); capid_up(); down = time.time() + 2
def capid_up():
    global capid; capid += 1
attach(); threading.Thread(target=charger, daemon=True).start()
p = subprocess.Popen(['bash', R + '/s.sh'], stderr=subprocess.DEVNULL, start_new_session=True)
seen = 0; end = time.time() + secs
while time.time() < end:
    time.sleep(.2)
    L = open(R + '/log').read().splitlines() if os.path.exists(R + '/log') else []
    for l in L[seen:]: print('%5.1f  %s' % (time.time() - T0, l.replace('h30ng_pd9v: ', '')[:170]))
    seen = len(L)
stop = True; import signal; os.killpg(p.pid, signal.SIGKILL); print('end: load %d mA, state %s' % (load(), rd('/dev/h30ng_pd').replace('\n', ' ')))
