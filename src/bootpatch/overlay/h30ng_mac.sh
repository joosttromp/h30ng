#!/system/bin/sh
# Fixed MAC address for the Ethernet port. The chip has none of its own: the driver picks a random one at every power-up.
# /data/system/h30ng/boot.conf: eth_mac=xx:xx:xx:xx:xx:xx (written by the app). No line = leave the random one.
log() { echo "h30ng_mac: $*" > /dev/kmsg; }
M=$(sed -n 's/^eth_mac=//p' /data/system/h30ng/boot.conf 2>/dev/null | tail -n 1)
[ -n "$M" ] || exit 0
echo "$M" | grep -qE '^[0-9a-f][26ae](:[0-9a-f]{2}){5}$' || { log "not a usable address: $M"; exit 1; }   # local, unicast
A=/sys/class/net/eth0/address; i=0
while [ ! -e $A ] && [ $i -lt 60 ]; do sleep 0.5; i=$((i + 1)); done
[ -e $A ] || { log "no eth0"; exit 1; }
[ "$(cat $A)" = "$M" ] && exit 0
ip link set eth0 down; ip link set eth0 address "$M"; ip link set eth0 up
log "eth0 now $(cat $A)"
