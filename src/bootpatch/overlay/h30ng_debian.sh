#!/system/bin/sh
# Debian in a folder on the data partition: /data/h30ng/debian (chroot). One request per run, from debian.req:
#   install <tgz>   start   stop   remove
# Any Debian root file system as .tar.gz will do, e.g. Debian's official container image; setup() adapts it to Android.
# Result for the app: debian.state ("state=<absent|installing|stopped|running|error> msg=<text>").
S=/data/system/h30ng; H=/data/h30ng; R=$H/debian
log() { echo "h30ng_debian: $*" > /dev/kmsg; }
state() { echo "state=$1 msg=$2" > $S/debian.state; chown system:system $S/debian.state; chmod 0644 $S/debian.state; log "$1 $2"; }
mounted() { grep -q " $R[/ ]" /proc/mounts; }
# private: what is mounted inside must not show up in Android's own folders
on() { mkdir -p $R/$2; grep -q " $R/$2 " /proc/mounts || { mount $1 $R/$2 && mount -o private none $R/$2; }; }
up() {
  # /data doesn't allow programs like sudo; Debian gets a view of its own that does. Not for Android's apps: $H is closed to them.
  chmod 0700 $H; grep -q " $R " /proc/mounts || { mount -o bind $R $R && mount -o remount,bind,suid,nodev,noatime $R; mount -o private none $R; }
  on "-t proc proc" proc; on "-t sysfs sysfs" sys; on "-o bind /dev" dev; on "-o bind /dev/pts" dev/pts
  # /dev is Android's own. A mount on a file keeps it from being deleted or replaced (rm, mv, sed -i ... as root)
  # (Debian's mount: Android's can't do this with device files)
  for f in null zero full random urandom tty ptmx; do grep -q " $R/dev/$f " /proc/mounts || in_debian mount --bind /dev/$f /dev/$f || log "/dev/$f not protected"; done
  # what Android's /dev lacks: shared memory (Python with several processes, databases) and the standard names of a program's files
  on "-t tmpfs -o mode=1777 tmpfs" dev/shm
  n=0; for f in stdin stdout stderr; do [ -e $R/dev/$f ] || [ -L $R/dev/$f ] || ln -s /proc/self/fd/$n $R/dev/$f; n=$((n + 1)); done
  on "-t tmpfs tmpfs" tmp
  # Android's own view of the shared storage: files made here belong to Android as usual, and its apps can change them.
  # At boot it appears a few seconds after /data.
  M=/mnt/runtime/write/emulated/0; i=0; while [ ! -d $M/Android ] && [ $i -lt 60 ]; do sleep 1; i=$((i + 1)); done
  [ -d $M/Android ] || M=/data/media/0
  on "-o bind $M" sdcard
  mkdir -p $R/android/system $R/android/vendor
  on "-o bind /system" android/system; on "-o bind /vendor" android/vendor
  Z=$(getprop persist.sys.timezone); [ -n "$Z" ] && [ -e $R/usr/share/zoneinfo/$Z ] && ln -sf /usr/share/zoneinfo/$Z $R/etc/localtime
  sh ${0%/*}/h30ng_dns.sh
  [ ! -x $R/usr/local/sbin/h30ng-groups ] || in_debian /usr/local/sbin/h30ng-groups
}
users() { ls -ld /proc/[0-9]*/root 2>/dev/null | sed -n "s|^.* /proc/\([0-9]*\)/root -> $R\$|\1|p"; }
down() {
  p=$(users); [ -n "$p" ] && { kill $p; sleep 1; p=$(users); [ -n "$p" ] && kill -9 $p; } 2>/dev/null
  i=0; while mounted && [ $i -lt 5 ]; do for m in $(sed -n "s|^[^ ]* \($R\) .*|\1|p; s|^[^ ]* \($R/[^ ]*\) .*|\1|p" /proc/mounts | sort -r); do umount $m 2>/dev/null; done; mounted && sleep 1; i=$((i + 1)); done
  ! mounted
}
in_debian() { chroot $R /usr/bin/env -i HOME=/root LANG=C.UTF-8 DEBIAN_FRONTEND=noninteractive PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin "$@"; }
# Once per installation (and again when this script asks for a newer version than the marker /etc/h30ng says).
V=2
setup() {
  [ "$(cat $R/etc/h30ng 2>/dev/null)" = $V ] && return 0
  mkdir -p $R/usr/local/sbin && cat > $R/usr/local/sbin/h30ng-groups <<'EOF'
#!/bin/sh
# H30NG: Android only lets members of its groups open network connections (aid_inet) and use /sdcard (aid_everybody).
# Makes every user of this Debian a member. Runs when Debian starts, after each package installation and after adduser;
# after a plain "useradd" run it by hand.
w=$(cut -d: -f1 /etc/passwd | sort | paste -sd, -)
for g in aid_inet aid_everybody; do
  [ "$(sed -n "s/^$g:[^:]*:[^:]*://p" /etc/group)" = "$w" ] || gpasswd -M "$w" $g > /dev/null
done
EOF
  chmod 0755 $R/usr/local/sbin/h30ng-groups
  in_debian /bin/sh -e -c '
    for g in 3003:aid_inet 3004:aid_net_raw 3005:aid_net_admin 9997:aid_everybody; do getent group ${g#*:} > /dev/null || groupadd -g ${g%%:*} ${g#*:}; done
    usermod -aG aid_net_raw,aid_net_admin root
    # apt works as user _apt, which keeps nothing but its primary group
    if getent passwd _apt > /dev/null; then usermod -g aid_inet -aG aid_net_raw _apt; fi
    /usr/local/sbin/h30ng-groups
    [ -e /usr/local/sbin/adduser.local ] || ln -s h30ng-groups /usr/local/sbin/adduser.local
    if [ -d /etc/apt/apt.conf.d ]; then
      echo "Acquire::ForceIPv4 \"true\";" > /etc/apt/apt.conf.d/02android-ipv4
      echo "DPkg::Post-Invoke { \"[ ! -x /usr/local/sbin/h30ng-groups ] || /usr/local/sbin/h30ng-groups\"; };" > /etc/apt/apt.conf.d/02android-groups
    fi
    echo h30 > /etc/hostname
    grep -qw h30 /etc/hosts 2> /dev/null || printf "127.0.0.1 localhost h30\n::1 localhost\n" > /etc/hosts
    [ -s /etc/machine-id ] || tr -d - < /proc/sys/kernel/random/uuid > /etc/machine-id' > $S/debian.log 2>&1 && echo $V > $R/etc/h30ng
  r=$?; chown system:system $S/debian.log; [ $r = 0 ]
}
read -r A F < $S/debian.req; rm -f $S/debian.req; [ -d $H ] || mkdir -m 0700 -p $H
case "$A" in
  install)
    [ -e $R ] && { state error "already installed"; exit 1; }
    [ -f "$F" ] || { state error "file not found"; exit 1; }
    state installing "unpacking"; rm -rf $R.new; mkdir -p $R.new
    if gunzip -c "$F" | tar -xpf - -C $R.new && [ -e $R.new/etc/debian_version ]; then
      mv $R.new $R; up
      if setup; then state running "$(cat $R/etc/debian_version)"
      else m=$(tail -n 1 $S/debian.log | tr -d '\n' | cut -c1-120); down && rm -rf $R; state error "not suitable for this controller: $m"; exit 1; fi
    else rm -rf $R.new; state error "the file could not be unpacked"; exit 1; fi ;;
  start) [ -d $R ] || { state absent ""; exit 1; }; up; setup || log "setup: see debian.log"; state running "$(cat $R/etc/debian_version)" ;;
  stop) down && state stopped "" || state error "something is still using it" ;;
  remove)   # never delete while anything is mounted inside (that would reach /sdcard and /dev)
    if down; then rm -rf $R; state absent ""; else state error "something is still using it"; fi ;;
  *) if [ ! -d $R ]; then state absent ""; elif mounted; then state running "$(cat $R/etc/debian_version)"; else state stopped ""; fi ;;
esac
