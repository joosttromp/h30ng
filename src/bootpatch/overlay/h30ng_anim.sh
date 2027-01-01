#!/system/bin/sh
# Boot animation from the app. It must be on /oem: Android looks there first and /oem is mounted before the animation starts;
# /data opens seconds later on encrypted units. Run at boot and when the app asks (so a new one shows at the very next start).
#   app's file present: goes to /oem/media, the unit's own one is kept next to it.   app's file gone: the own one comes back.
BA=/data/system/h30ng/bootanimation.zip; M=/oem/media; T=$M/bootanimation.zip; O=$M/bootanimation.orig; N=$M/.h30ng
log() { echo "h30ng_anim: $*" > /dev/kmsg; }
grep -q " /data tmpfs " /proc/mounts && exit 0
grep -q " /oem " /proc/mounts || { log "no /oem"; exit 1; }
if [ -s $BA ]; then
  mkdir -p $M
  if [ ! -e $N ]; then                     # first one: keep what is there now (often nothing)
    if [ -f $T ]; then cp -p $T $O.new && cmp -s $T $O.new && mv $O.new $O || { rm -f $O.new; log "could not keep the original"; exit 1; }; fi
    sync; touch $N
  fi
  cmp -s $BA $T && exit 0
  if cp $BA $T.new && cmp -s $BA $T.new; then chmod 0644 $T.new; sync; mv $T.new $T; sync; log "from the app"
  else rm -f $T.new; log "could not be written"; exit 1; fi
elif [ -e $N ]; then
  if [ -f $O ]; then mv $O $T; else rm -f $T; fi
  rm -f $N; sync; log "original back"
fi
