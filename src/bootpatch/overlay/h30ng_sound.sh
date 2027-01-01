#!/system/bin/sh
# Low-latency sound. Skydroid's sound settings offer an output "raw" without a route to the speaker: games that use it are silent and
# keep a processor core busy. With the switch in the app on, that output is taken out and games use the normal fast one.
#   h30ng_sound.sh early   from h30ng_boot, before the sound service starts: puts the changed settings over the original (until the next start)
#   h30ng_sound.sh         when the app asks: keeps the choice on /oem, because /data opens too late on encrypted units
# /vendor itself is never written. Only the exact file that is on every H30 version so far is changed.
P=/vendor/etc/audio/audio_policy_configuration.xml; N=/oem/media/.h30ng_sound; W=${0%/*}/h30ng_policy.xml
OLD=7ea099c4a9efda81b8122eb60cbbdc75690239d077fc1e9a6169a80406c3a298
NEW=624e200525a1ee916c354fd8b7d3637ecce80dfaf5cba0116d1a591416fe348e
log() { echo "h30ng_sound: $*" > /dev/kmsg; }
sum() { sha256sum "$1" 2>/dev/null | cut -d' ' -f1; }
grep -q " /oem " /proc/mounts || { log "no /oem"; exit 1; }
if [ "$1" != early ]; then
  grep -q " /data tmpfs " /proc/mounts && exit 0
  if [ "$(sed -n 's/^gamesound=//p' /data/system/h30ng/boot.conf 2>/dev/null | tail -n 1)" = on ]; then mkdir -p /oem/media && touch $N; else rm -f $N; fi
  sync; exit 0
fi
[ -e $N ] || exit 0
[ "$(sum $P)" = $NEW ] && exit 0            # second run on encrypted units
[ "$(sum $P)" = $OLD ] || { log "other sound settings than expected, left alone"; exit 0; }
sed -e '/<mixPort name="raw"/,/<\/mixPort>/d' -e 's/primary output,raw,/primary output,/' $P > $W
[ "$(sum $W)" = $NEW ] || { log "unexpected result, left alone"; rm -f $W; exit 1; }
chmod 0644 $W; chcon u:object_r:vendor_configs_file:s0 $W
mount -o bind $W $P && log "low-latency sound fix active"
