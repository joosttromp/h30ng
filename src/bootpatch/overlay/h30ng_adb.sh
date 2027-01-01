#!/system/bin/sh
# USB debugging in Android: accept every computer, or only approved ones. boot.conf adb_open=on|off; no line = as this Android version
# does it from the factory. Only where adbd reads ro.adb.secure (userdebug); the other versions always ask.
O=$(sed -n 's/^adb_open=//p' /data/system/h30ng/boot.conf 2>/dev/null | tail -n 1)
case "$O" in on) W=0 ;; off) W=1 ;; *) exit 0 ;; esac
[ "$(getprop ro.adb.secure)" = $W ] && exit 0
${0%/*}/resetprop ro.adb.secure $W
[ "$(getprop init.svc.adbd)" = running ] && { stop adbd; sleep 1; start adbd; }
echo "h30ng_adb: every computer $O" > /dev/kmsg
