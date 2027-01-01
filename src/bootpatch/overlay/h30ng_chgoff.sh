#!/system/bin/sh
# Switched off and charging: everything the sticks and modules use goes off, as Skydroid's driver does in this mode (our device
# tree gives these pins separate states that are on from the start). Otherwise the stick controller keeps sending stick
# positions to the module on the trainer jack and the receiver never goes to failsafe. A normal start is a full restart: on again.
[ "$(getprop ro.bootmode)" = charger ] || exit 0
r=
for g in 72 56 55 12 61 40; do                 # stick controller first; USB-A 5 V, fan, speaker, Ethernet, internal radio
  d=/sys/class/gpio/gpio$g
  [ -d $d ] || echo $g > /sys/class/gpio/export 2>/dev/null
  echo low > $d/direction 2>/dev/null; r="$r $g=$(cat $d/value 2>/dev/null)"
done
echo "h30ng_chgoff: off in charging mode:$r" > /dev/kmsg
