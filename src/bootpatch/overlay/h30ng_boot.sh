#!/system/bin/sh
# H30NG boot patch, once per boot at post-fs-data (root).
# Settings: /data/system/h30ng/boot.conf, written by the app, lines "<name>=on|off"; a missing line = the default here.
S=/data/system/h30ng; C=$S/boot.conf
T=${0%/*}
# On encrypted units init signals post-fs-data twice: first with a temporary /data in memory. Wait for the real one, so that
# the settings are read before radio and fan are switched on.
sh $T/h30ng_sound.sh early          # both times: must be ready before the sound service starts, a second later
grep -q " /data tmpfs " /proc/mounts && exit 0
log() { echo "h30ng_boot: $*" > /dev/kmsg; }
conf() { v=$(sed -n "s/^$1=//p" $C 2>/dev/null | tail -n 1); [ "$v" = on ] || [ "$v" = off ] || v=$2; echo $v; }
mkdir -p $S && chown system:system $S && chmod 0771 $S      # 0771: bootanimation (graphics user) must reach its zip

# 1. Power switch pins: export, set the "at boot" state, hand them to the app (system user).
# The device tree starts radio and fan off, the rest on; the settings are applied here.
pin() {   # name gpio default
  local d=/sys/class/gpio/gpio$2 v
  [ -d $d ] || echo $2 > /sys/class/gpio/export 2>/dev/null
  [ -d $d ] || { log "$1 gpio$2 not free"; return; }
  v=$(conf $1 $3)
  if [ $v = on ]; then echo high > $d/direction; else echo low > $d/direction; fi   # high/low = glitch-free
  chown system:system $d/value $d/direction; chmod 0664 $d/value $d/direction
  log "$1 gpio$2 $v"
}
pin radio 40 on
pin fan 55 on
pin mcu 72 on
pin usba 56 on
pin eth 61 on
pin speaker 12 on

# 2. Device access for the app: logo and boot partitions.
for p in logo boot_a boot_b; do
  L=$(readlink -f /dev/block/bootdevice/by-name/$p) && chown system:system $L && chmod 0660 $L
done

# 3. Boot animation from the app: h30ng_anim, started below (writes it to /oem).

# 4. Marker for the app: version + features of this patch, tied to this boot by boot_id.
echo "version=@VERSION@ slot=$(getprop ro.boot.slot_suffix) boot_id=$(cat /proc/sys/kernel/random/boot_id) features=pins,pd,label,logo,bootanim,bootpart,mac,ssh,debian,dmesg,chgadb,adbopen,oemanim,pdlevel,gamesound,debsetup" > $S/running_boot
chown system:system $S/running_boot; chmod 0644 $S/running_boot

# 5. Optional parts
start h30ng_mac
start h30ng_anim
start h30ng_adb
[ "$(conf ssh off)" = on ] && start h30ng_ssh
if [ "$(conf debian off)" = on ]; then echo start > $S/debian.req; start h30ng_debian; fi
log "done"
