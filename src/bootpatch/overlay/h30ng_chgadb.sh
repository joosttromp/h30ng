#!/system/bin/sh
# USB debugging (adb) while the controller is switched off and charging. /data is not available then, so the app keeps the choice
# and the approved computers in the last 64 KB of the logo partition (unused, zeros from the factory):
#   H30NGCFG1 / adb=on|off / open=on (every computer, where this Android version can) / --keys / <adb_keys lines> / --end
# on: only approved computers, unless open=on. off: no adb at all. Nothing stored: the factory behaviour of this Android version.
[ "$(getprop ro.bootmode)" = charger ] || exit 0
log() { echo "h30ng_chgadb: $*" > /dev/kmsg; }
C=/dev/h30ng_chgadb; umask 077
L=$(ls /dev/block/platform/soc/*/by-name/logo | head -n 1)      # /dev/block/bootdevice does not exist in this mode
dd if=$L bs=65536 skip=479 count=1 2>/dev/null | tr -d '\0' > $C
[ "$(head -n 1 $C)" = H30NGCFG1 ] && grep -q '^--end$' $C || { log "no setting, left as it is"; rm $C; exit 0; }
i=0; while [ "$(getprop init.svc.adbd)" != running ] && [ $i -lt 20 ]; do sleep 1; i=$((i + 1)); done
if grep -q '^adb=on$' $C; then
  grep -q " /data " /proc/mounts || mount -t tmpfs -o mode=0755 tmpfs /data
  mkdir -p /data/misc/adb; chmod 0755 /data/misc /data/misc/adb
  sed -n '/^--keys$/,/^--end$/p' $C | grep -v '^--' > /data/misc/adb/adb_keys; chmod 0644 /data/misc/adb/adb_keys
  W=1; grep -q '^open=on$' $C && W=0
  ${0%/*}/resetprop ro.adb.secure $W
  if [ "$(getprop init.svc.adbd)" = running ]; then stop adbd; sleep 1; start adbd; else setprop sys.usb.config adb; fi
  log "on, $(grep -c . /data/misc/adb/adb_keys) approved computers$([ $W = 0 ] && echo ", every computer accepted")"
else
  setprop sys.usb.config none; sleep 1; stop adbd; log "off"
fi
rm $C
