#!/system/bin/sh
# Name servers of the current network for Debian (1.1.1.1 as the last one); at boot there is no network yet, so also at every login.
for d in $(getprop | sed -nE 's/^\[(net|dhcp\.eth0)\.dns[0-9]\]: \[([0-9.]+)\]$/\2/p' | sort -u) 1.1.1.1; do echo "nameserver $d"; done > /data/h30ng/debian/etc/resolv.conf
