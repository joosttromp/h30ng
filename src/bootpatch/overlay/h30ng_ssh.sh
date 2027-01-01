#!/system/bin/sh
# SSH server (Dropbear, root login). Off by default; the app switches it on.
# From the app: /data/system/h30ng/ssh/authorized_keys and /ssh/password (PBKDF2 hash). Without either nobody can log in.
A=/data/system/h30ng/ssh; H=/data/h30ng; R=/dev/h30ng_ssh; T=${0%/*}; B=$T/h30ng_sshd
log() { echo "h30ng_ssh: $*" > /dev/kmsg; }
umask 077
mkdir -p $H/ssh $H/home $R; chmod 0700 $H; chmod 0700 $H/ssh $H/home $R
cat $A/authorized_keys > $R/authorized_keys 2>/dev/null; cat $A/password > $R/password 2>/dev/null
chmod 0600 $R/authorized_keys $R/password
[ -s $R/authorized_keys ] || [ -s $R/password ] || { log "no key and no password set: not started"; setprop ctl.stop h30ng_ssh; exit 1; }
ln -sf $B $R/dropbearkey; ln -sf $B $R/dropbear; ln -sf $B $T/scp 2>/dev/null
for t in ed25519 ecdsa; do [ -s $H/ssh/host_$t ] || $R/dropbearkey -t $t -f $H/ssh/host_$t > /dev/null 2>&1; done
# fingerprint for the app
$R/dropbearkey -y -f $H/ssh/host_ed25519 2>/dev/null | sed -n 's/^Fingerprint: //p' > $A/fingerprint; chown system:system $A/fingerprint; chmod 0644 $A/fingerprint
export H30NG_PWFILE=$R/password H30NG_HOME=$H/home
N=; [ -s $R/password ] || N=-s
log "started, port 22${N:+, keys only}"
# -e: keep the environment, Android's own tools (input, am, pm) need BOOTCLASSPATH and the like
exec $R/dropbear -F -e $N -D $R -r $H/ssh/host_ed25519 -r $H/ssh/host_ecdsa -p 22 -P $R/pid
