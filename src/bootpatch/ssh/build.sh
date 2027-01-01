#!/bin/sh
# Static Dropbear (server, key generator, scp) for the H30, built on the Pi. Source: matt.ucc.asn.au, SHA-256 checked.
set -e; cd "$(dirname "$0")"; V=2025.88
T=${SRC:-$HOME/h30/downloads/dropbear/dropbear-$V.tar.bz2}
echo "783f50ea27b17c16da89578fafdb6decfa44bb8f6590e5698a4e4d3672dc53d4  $T" | sha256sum -c -
rm -rf dropbear-$V; tar xjf "$T"; cp localoptions.h dropbear-$V/; mkdir -p out
cd dropbear-$V; cp ../android_compat.c src/compat_h30ng.c
INC="$(cd .. && pwd)/android_compat.h"
./configure --enable-static --disable-zlib --disable-pam --disable-syslog --disable-lastlog --disable-utmp --disable-utmpx \
  --disable-wtmp --disable-wtmpx --disable-loginfunc --disable-pututline --disable-pututxline CFLAGS="-Os -ffunction-sections -fdata-sections -include $INC" LDFLAGS="-Wl,--gc-sections" > ../out/configure.log 2>&1
sed -i 's/atomicio.o compat.o fake-rfc2553.o/atomicio.o compat.o compat_h30ng.o fake-rfc2553.o/' Makefile
make -j4 PROGRAMS="dropbear dropbearkey scp" MULTI=1 > ../out/make.log 2>&1 || { grep -E "error|undefined" ../out/make.log | cut -c1-200 | head -20; exit 1; }
strip -o ../out/h30ng_sshd dropbearmulti; cd ..; rm -rf dropbear-$V; ls -l out/h30ng_sshd; sha256sum out/h30ng_sshd
