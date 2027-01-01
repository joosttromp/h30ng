#!/system/bin/sh
# H30NG USB-PD, v15: the share of the charger's rated current is a setting.
# v15 (2026-12-22): 70-100 % (default 85) from the app: boot.conf "pd_percent=NN"; switched off and charging it comes from the line
# "pd=NN" in the last 64 KB of the logo partition (see h30ng_chgadb.sh). A change works at once: up in steps, down directly, and it
# forgets what was learned about chargers that cut out, so the new value really gets tried. A learned cap still wins over the setting.
# + soft start from the moment of plugging in: a 9 V 3 A charger dropped VBUS every ~3.5 s, 0.2 s after the first PD contact at 5 V
# (kernel log, 2026-12-22): the charger driver sets the SGM41511 to 2.4 A up to three times in the first 2 s, on top of 1.2 + 1 A.
# Now all three inputs are held at their minimum until PD has settled (or 8 s without PD), then go up in steps; at 5 V with PD the
# setting counts too (share of the 5 V current offered).
# Only a learned cap keeps a charger at 5 V, never the setting itself. State for the app: /dev/h30ng_pd (name=value lines).
# v14.2: Quick Charge (HVDCP) detection off.
# v14.2 (2026-11-26): an 18 W USB-A QC charger looped every ~12 s: after the PD engine gave up (3 hard resets on the
# legacy cable) the Qualcomm driver re-ran charger detection with QC enabled (DCP <-> HVDCP2), i.e. D+/D- handshakes
# the QC charger answered by resetting VBUS. Nothing on the H30 uses QC voltages (and a stray 12 V request is unwanted),
# so QC is forced off via the pmic-votable debugfs (HVDCP_ENABLE=0, HVDCP_DISABLE_INDIRECT=1). Test: 4.67 V 2.88 A
# 13.6 W, holds, "Charging". Plain 5 V (DCP), USB-C current and PD are unaffected.
# v14.1: + honest charging label (Android only); value files 0644 (health HAL runs as system).
# Android's label (SystemUI) = max over online supplies of current_max x voltage_max; on the H30 only the PM660 shows
# up (0.5-1 A), bricks show nothing, so PD 9 V at 27 W read "Charging slowly". v14 bind-mounts usb/current_max and
# usb/voltage_max to files the script fills with an estimate of the real input (calibrated against an external meter,
# 2026-11-26): PD 9 V = ramp target x VBUS; 9 V without PD (brick) = 3 A x VBUS; 5 V = 3 A (Rp 3 A or PD 5 V), 1.5 A
# (Rp 1.5 A / CDP), 2.4 A (DCP/HVDCP/legacy), 0.5 A (SDP) x VBUS. usb/online is bind-mounted to sgm41510/online
# (kernel value, VBUS good), so "charger connected" never depends on this script. Not in charger mode.
# Pair with the SystemUI overlay h30ng_chglabel (< 10 W slowly, 10-20 W, > 20 W rapidly).
# v13.1: drift message once per 9 V session; idle message shows the old value.
# v13: target 85 % of the PDO current (80 % = ~26 W, 90 % = ~28.5 W on a 27 W PDO).
# v12: power budget at 9 V with soft start and per-charger memory, plus a 5 V idle cap.
# v12 (2026-11-25): at 6 % with the screen at 100 % a 20 W charger cut VBUS every ~0.8 s right at plug-in (before PD):
# the PM660 takes up to 3 A at 5 V (3 A Type-C advertisement) and the SGM41511 sets itself to 2.4 A on plug-in, so the
# unit asked > 3 A. With the PM660 capped at 1 A (CTM_VOTER) it held. So when not at 9 V the PM660 now stays capped at
# IDLEMA (1 A) instead of uncapped, and the SGM41511 is put back to 0x10 (1.7 A) when it raised itself.
# v11:
# v11 (2026-11-25): target 80 % of the PDO current (at 90 % = 2.7 A an external meter showed 28.5 W, above a 27 W
# PDO: the chips overshoot their limits a bit). A loss only counts as a charger cut-out when the same charger
# (same PDO list) attaches again within 10 s; a hand unplug no longer teaches a cap.
# v10:
# v10 (2026-11-25): a 45 W charger (9 V 3 A) cut out on the one-step load jump 0.6 -> 2.7 A; the 20 W one did not.
# Now the budget ramps up in 200 mA steps per second; if the 9 V contract is lost during or shortly after the ramp,
# that charger (identified by its PDO list) gets a cap 400 mA below the failing level for the next attempts (memory in
# /dev, per boot). Below 1.7 A total (9 V would not beat 5 V 3 A) the charger stays at 5 V. stock(): PM660 cap cleared and verified.
# v9:
# Cause of the low-battery loop (exp5, 2026-11-25): only the PM660 follows the PD contract; the two SGM chargers
# (SGM41510 main 1.2 A, SGM41511 parallel 1.7 A input limit) do not. At low charge the three together pull more than a
# 20 W charger's 9 V / 2.22 A, during the 5->9 V switch and after it -> the charger's OCP cuts VBUS -> replug loop.
# At 96 % (low draw) it worked. v9: inputs throttled just before the 9 V request (PM660 0.5 A, main 0.1 A, parallel
# HiZ); at 9 V the three inputs share 90 % of the PDO current; stock limits back when 9 V is gone (unplug / 5 V).
# Only the FIXED 9.000 V PDO is ever requested. PD 9 V from MINCAP % (below: PD 5 V, up to 3 A).
# Runs in Android and charger mode. Log: dmesg | grep h30ng_pd9v
U=/sys/class/usbpd/usbpd0; P=/sys/class/power_supply/usb; B=/sys/class/power_supply/bq27541-0
D=/sys/module/policy_engine/parameters/disable_usb_pd
M=/sys/class/power_supply/sgm41510/registers; Q=/sys/class/power_supply/sgm41511/registers
MINCAP=2; MINUV=3400000; PMMA=500; IDLEMA=1000
log() { echo "h30ng_pd9v: $*" > /dev/kmsg; }
r0() { sed -n 's/^0x00=//p' $1 2>/dev/null | head -1; }
throttle() { echo $((PMMA * 1000)) > $P/ctm_current_max; echo "0 40" > $M; echo "0 90" > $Q; }
V=/sys/kernel/debug/pmic-votable/USB_ICL/status; MEM=/dev/h30ng_pdcap
stock() { echo $((IDLEMA * 1000)) > $P/ctm_current_max; echo "0 56" > $M; echo "0 10" > $Q; QI=0x10; soft=0; sleep 1; [ "$(r0 $Q)" = 0x10 ] || echo "0 10" > $Q; }
# lvl <total mA>: PM660 PMMA, rest split over parallel (100 mA steps, <=1.7 A) and main (50 mA steps, <=1.2 A)
lvl() {
  b=$(( $1 - PMMA )); p=$(( b / 2 / 100 * 100 )); [ $p -gt 1700 ] && p=1700; [ $p -lt 100 ] && p=100
  m=$(( (b - p) / 50 * 50 )); [ $m -gt 1200 ] && m=1200; [ $m -lt 100 ] && m=100
  MV=$(printf '0x%02x' $(( 0x40 | ((m - 100) / 50) ))); QV=$(printf '0x%02x' $(( (p - 100) / 100 )))
  BUD="pm660 ${PMMA} + main $m + parallel $p mA"
}
apply() { echo $((PMMA * 1000)) > $P/ctm_current_max; echo "0 $MV" > $M; echo "0 $QV" > $Q; sleep 1; [ "$(r0 $Q)" = $QV ] || echo "0 $QV" > $Q; }
CF=/data/system/h30ng/boot.conf; ST=/dev/h30ng_pd; LP=""
if [ "$(getprop ro.bootmode)" = charger ]; then
  LP=$(dd if=$(ls /dev/block/platform/soc/*/by-name/logo | head -n 1) bs=65536 skip=479 count=1 2>/dev/null | tr -d '\0' | sed -n '/^--keys$/q;s/^pd=\([0-9][0-9]*\)$/\1/p' | head -n 1)
fi
getpct() {
  if [ "$(getprop ro.bootmode)" = charger ]; then pct=$LP; else pct=$(sed -n 's/^pd_percent=\([0-9][0-9]*\)$/\1/p' $CF 2>/dev/null | tail -n 1); fi
  [ -n "$pct" ] && [ "$pct" -ge 70 ] && [ "$pct" -le 100 ] || pct=85
}
# state <now: no9v (only 5 V offered, offer = its current)|5v|ramp|9v|lost|none>
state() { printf 'state=%s\noffer=%s\ntarget=%s\npercent=%s\nlearned=%s\n' $1 "$ma" "$tgt" "$pct" "$cc" > $ST.new; chmod 0644 $ST.new; mv $ST.new $ST; }
settgt() {
  tgt=$(( ma * pct / 100 )); cc=$(sed -n "s/^$sig //p" $MEM 2>/dev/null | tail -1)
  if [ -n "$cc" ] && [ $cc -lt $tgt ]; then tgt=$cc; else cc=""; fi
}
# raise the budget from $lv to $tgt, 200 mA per second; false when the charger is lost
ramp() {
  while [ $lv -lt $tgt ]; do
    lv=$((lv + 200)); [ $lv -gt $tgt ] && lv=$tgt; lvl $lv; apply
    [ "$(cat $U/src_cap_id)" = "$id" ] && [ "$(cat $U/contract)" = explicit ] || return 1
    good=$lv
  done
}
# 9 V or the charger is gone: stay low, it often comes back within 2 s
lost() { throttle; soft=1; was=0; }
plugged() { [ "$(cat /sys/class/power_supply/sgm41510/online 2>/dev/null)" = 1 ]; }
# just plugged in: hold the inputs low while the driver keeps raising them
soft() {
  throttle; k=0; e=0; n=0; soft=1
  x=$(date +%s); [ $((x - tsoft)) -lt 30 ] && n5=$((n5 + 1)) || n5=0; tsoft=$x      # plugged in again and again: see up5
  while [ $k -lt 40 ] && [ $e -lt 8 ]; do
    sleep 0.15; k=$((k + 1)); plugged || { log "charger gone $k checks after plugging in"; soft=0; return; }
    [ "$(r0 $Q)" = 0x90 ] || { echo "0 90" > $Q; n=$((n + 1)); }
    [ "$(r0 $M)" = 0x40 ] || { echo "0 40" > $M; n=$((n + 1)); }
    [ "$(cat $U/contract 2>/dev/null)" = explicit ] && e=$((e + 1)) || e=0
  done
  log "plugged in: held low ($n times raised by the driver), $([ $e -gt 0 ] && echo PD || echo "no PD")"
}
# end of the soft start at 5 V: with PD the set share of the offered 5 V current, else the usual limits; in steps
up5() {
  soft=0; QI=0x10
  if [ "$(cat $U/contract 2>/dev/null)" = explicit ]; then
    d=$(printf '%d' 0x$(cat $U/pdo1 2>/dev/null)); b5=$(( (d & 1023) * 10 * pct / 100 )); [ $b5 -gt 0 ] || b5=1500; [ $b5 -gt 3000 ] && b5=3000
    # one drop right after plugging in is normal for some chargers; from the second on ask a quarter less each time
    x=$n5; while [ $x -ge 2 ] && [ $b5 -gt 700 ]; do b5=$((b5 * 3 / 4)); x=$((x - 1)); done
    [ $idx -eq 0 ] && { tgt=$b5; [ $n5 -ge 2 ] && cc=$b5; state no9v; }
    lv=$((PMMA + 100)); while [ $lv -lt $b5 ]; do lv=$((lv + 200)); [ $lv -gt $b5 ] && lv=$b5; lvl $lv; apply; plugged && [ "$(cat $U/src_cap_id)" = "$id" ] || { lost; return; }; done     # gone, or back already: soft start again
    QI=$QV; log "5 V: up to $lv mA: $BUD"
  else
    for x in "40 00" "4a 04" "56 08" "56 0c"; do echo "0 ${x% *}" > $M; echo "0 ${x#* }" > $Q; sleep 0.5; plugged || { lost; return; }; done; stock
  fi
}
noqc() {
  w=/sys/kernel/debug/pmic-votable
  if [ -d $w/HVDCP_ENABLE ] && [ -d $w/HVDCP_DISABLE_INDIRECT ]; then
    echo 0 > $w/HVDCP_ENABLE/force_val; echo 1 > $w/HVDCP_ENABLE/force_active
    echo 1 > $w/HVDCP_DISABLE_INDIRECT/force_val; echo 1 > $w/HVDCP_DISABLE_INDIRECT/force_active
    log "Quick Charge detection off ($(sed -n 's/.*effective=\([A-Z_]*\).*v=\([0-9]*\)/\1:\2/p' $w/HVDCP_ENABLE/status))"
  else log "Quick Charge: pmic-votable debugfs missing, left as is"; fi
}
LB=/dev/h30ng_lbl; LBL=0; lcur=""; lvb=""
lblsetup() {
  [ "$(getprop ro.bootmode)" = charger ] && return
  mkdir -p $LB; echo 0 > $LB/cur; echo 5000000 > $LB/volt
  chmod 0755 $LB; chmod 0644 $LB/cur $LB/volt; chcon u:object_r:sysfs_usb_supply:s0 $LB/cur $LB/volt
  mount -o bind /sys/class/power_supply/sgm41510/online $P/online && mount -o bind $LB/cur $P/current_max && \
    mount -o bind $LB/volt $P/voltage_max && LBL=1
  log "charging label: $([ $LBL = 1 ] && echo active || echo FAILED)"
}
lblupd() {
  [ $LBL = 1 ] || return
  vb=$(cat $P/voltage_now 2>/dev/null); tm=$(cat $P/typec_mode 2>/dev/null); a=0
  if [ "$(cat /sys/class/power_supply/sgm41510/online 2>/dev/null)" != 1 ]; then a=0
  elif [ $at9 = 1 ]; then a=$((tgt9 * 1000))
  elif [ "${vb:-0}" -gt 8000000 ]; then a=3000000
  else case "$tm" in
    *high*) a=3000000;; *medium*) a=1500000;;
    *) case "$(cat $P/real_type 2>/dev/null)" in USB) a=500000;; USB_CDP) a=1500000;; *) a=2400000;; esac;;
  esac; fi
  [ "${vb:-0}" -lt 4000000 ] && vb=5000000
  v=$(( vb / 100000 * 100000 ))
  if [ "$a" != "$lcur" ] || [ "$v" != "$lvb" ]; then
    echo $a > $LB/cur; echo $v > $LB/volt; lcur=$a; lvb=$v
    echo change > $P/uevent 2>/dev/null
  fi
}
while [ ! -e $U/src_cap_id ]; do sleep 2; done
plugged && throttle || stock; noqc; lblsetup; getpct; pct0=$pct; ma=""; tgt=""; cc=""; state none
log "started (v15 no-QC + label + ${pct} %, soft-start budget + 5 V idle cap ${IDLEMA} mA, mode=$(getprop ro.bootmode), 9 V from ${MINCAP}% / ${MINUV}uV), disable_usb_pd=$(cat $D)"
done_id=""; at9=0; idx=0; was=0; soft=0; gone=0; n5=0; tsoft=0
while true; do
  getpct
  if [ $pct != $pct0 ]; then
    log "setting $pct0 -> $pct %"; pct0=$pct; rm -f $MEM; psig=""; n5=0
    if [ $at9 = 1 ]; then
      lv=$tgt9; good=$lv; settgt; id=$done_id
      if [ $tgt -lt $lv ]; then lvl $tgt; apply; else ramp; fi
      lvl $tgt; tgt9=$tgt; t9=$(date +%s); state 9v; log "now $tgt of $ma mA: $BUD"
    else done_id=""; plugged && soft=1; fi
  fi
  cap=$(cat $B/capacity 2>/dev/null); uv=$(cat $B/voltage_now 2>/dev/null)
  ok=0; [ "${cap:-0}" -ge $MINCAP ] && [ "${uv:-0}" -ge $MINUV ] && ok=1
  [ $ok = 1 ] && [ "$(cat $D)" != N ] && { echo 0 > $D; log "battery ${cap}% ${uv}uV: PD allowed"; }
  # leaving 9 V (unplug, hard reset, new caps): stock limits back
  if [ $at9 = 1 ]; then
    r=$(printf '%d' 0x$(cat $U/rdo 2>/dev/null)); pos=$(( (r >> 28) & 7 ))
    if [ "$(cat $U/contract 2>/dev/null)" != explicit ] || [ $pos -ne $idx ]; then
      lost; at9=0; state lost; dt=$(( $(date +%s) - t9 ))
      if [ $dt -lt 60 ]; then psig=$sig9; pval=$(( tgt9 - 400 )); pt=$(date +%s); log "9 V lost ${dt}s after the ramp (typec='$(cat $P/typec_mode)'): inputs low; cap $pval mA if it reattaches within 10 s"
      else log "9 V contract gone after ${dt}s (typec='$(cat $P/typec_mode)'): stock input limits"; fi
    elif [ "$(r0 $M)" != $MV ] || [ "$(r0 $Q)" != $QV ]; then
      [ "$dl" = 1 ] || log "input limits drifted (main $(r0 $M) parallel $(r0 $Q)): re-applied (logged once per 9 V session)"; dl=1; apply
    fi
  fi
  if plugged; then gone=0; [ $was = 0 ] && [ $at9 = 0 ] && soft; was=1
  else was=0; gone=$((gone + 1)); [ $gone = 5 ] && [ $at9 = 0 ] && stock; fi      # really unplugged: usual limits, also if this service is stopped now
  if [ $at9 = 0 ] && [ $soft = 0 ]; then
    q0=$(r0 $Q); [ "$q0" = $QI ] || { echo "0 ${QI#0x}" > $Q; [ $was = 1 ] && log "parallel input $q0 -> $(r0 $Q) (idle)"; }
    grep -q "CTM_VOTER:.*en=1 v=$((IDLEMA * 1000))\$" $V || [ $QI != 0x10 ] || echo $((IDLEMA * 1000)) > $P/ctm_current_max
  fi
  id=$(cat $U/src_cap_id 2>/dev/null)
  if [ $ok = 1 ] && [ "$id" != "$done_id" ] && [ "$(cat $U/contract 2>/dev/null)" = explicit ] && [ "$(cat $U/pdo1)" != 00000000 ]; then
    idx=0; ma=0
    for n in 1 2 3 4 5 6 7; do
      v=$(cat $U/pdo$n); [ "$v" = 00000000 ] && continue
      d=$(printf '%d' 0x$v)
      [ $(( (d >> 30) & 3 )) -eq 0 ] && [ $(( ((d >> 10) & 1023) * 50 )) -eq 9000 ] && { idx=$n; ma=$(( (d & 1023) * 10 )); break; }
    done
    if [ $idx -eq 0 ]; then
      log "src_cap_id=$id: no fixed 9 V PDO, staying at 5 V; offers: $(cat $U/pdo1 $U/pdo2 $U/pdo3 $U/pdo4 $U/pdo5 $U/pdo6 $U/pdo7 2>/dev/null | grep -v '^00000000$' | tr '\n' ' ')"
      d=$(printf '%d' 0x$(cat $U/pdo1)); ma=$(( (d & 1023) * 10 )); tgt=$(( ma * pct / 100 )); cc=""; state no9v
    else
      sig=$(cat $U/pdo1 $U/pdo2 $U/pdo3 $U/pdo4 $U/pdo5 $U/pdo6 $U/pdo7 2>/dev/null | tr -d '\n')
      if [ -n "$psig" ] && [ "$sig" = "$psig" ] && [ $(( $(date +%s) - pt )) -le 10 ]; then
        echo "$sig $pval" >> $MEM; log "same charger back within $(( $(date +%s) - pt ))s: cut-out, cap now $pval mA"; fi
      psig=""
      settgt
      if [ -n "$cc" ] && [ $cc -lt 1700 ]; then state 5v; log "src_cap_id=$id: charger failed 9 V before (learned cap ${cc} mA), staying at 5 V"
      else
      t=0; pos=0; state ramp
      while [ $t -lt 10 ] && [ $pos -ne $idx ] && [ "$(cat $U/src_cap_id)" = "$id" ]; do
        sleep 3; t=$((t + 1)); throttle; sleep 1
        echo "$id $idx" > $U/select_pdo 2>/dev/null
        sleep 1; r=$(printf '%d' 0x$(cat $U/rdo)); pos=$(( (r >> 28) & 7 ))
      done
      if [ $pos -eq $idx ]; then
        sleep 2; vb=$(cat $P/voltage_now); lv=$((PMMA + 100)); good=$lv
        if ramp; then for x in 1 2 3 4 5; do plugged && sleep 1; done; else throttle; fi
        if [ "$(cat $U/src_cap_id)" = "$id" ] && [ "$(cat $U/contract)" = explicit ]; then
          lvl $tgt; at9=1; dl=0; t9=$(date +%s); sig9=$sig; tgt9=$tgt; state 9v
          log "src_cap_id=$id: 9 V (pdo$idx of ${ma} mA, vbus ${vb}uV, tries=$t), ramped to $tgt mA${cc:+ (learned cap $cc)}: $BUD, battery ${cap}% ${uv}uV"
        else
          psig=$sig; pval=$(( good - 400 )); pt=$(date +%s); lost; state lost
          log "src_cap_id=$id: 9 V lost while ramping (ok up to ~$good mA of $tgt): inputs low; cap $pval mA if it reattaches within 10 s"
        fi
      else stock; state 5v; log "src_cap_id=$id: 9 V not reached after $t tries (obj_pos=$pos): stock limits"; fi
      fi
    fi
    done_id=$id
  fi
  [ $soft = 1 ] && [ $at9 = 0 ] && plugged && up5
  lblupd
  sleep 1; [ $was = 1 ] && sleep 1
done
