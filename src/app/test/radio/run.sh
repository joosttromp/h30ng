#!/bin/sh
# SkyRadio.kt against a simulated radio and air unit, on the Pi (JVM, loopback only).
cd "$(dirname "$0")"; K=${H30_ABT:-$HOME/h30/tools/android-build}/kotlinc/lib; T=$(mktemp -d); SRC=../../src/org/h30ng/tool/SkyRadio.kt
sed 's/InetSocketAddress(host, 80)/InetSocketAddress("127.0.0.1", 8066)/; s/AIR = "192.168.144.101"/AIR = "127.0.0.1"/; s/AIR_RADIO = "[0-9.]*"/AIR_RADIO = "127.0.0.2"/' $SRC > $T/SkyRadio.kt
java -cp $K/kotlin-compiler.jar:$K/kotlin-stdlib.jar:$K/kotlin-script-runtime.jar:$K/kotlin-reflect.jar:$K/kotlinx-coroutines-core-jvm.jar:$K/trove4j.jar:$K/annotations-13.0.jar \
  org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -nowarn -no-reflect -no-stdlib -cp $K/kotlin-stdlib.jar -d $T $T/SkyRadio.kt *.kt || exit 9
python3 sim.py "$(sed -n 's/.*PAIR_KEY = "\([^"]*\)".*/\1/p' $SRC)" & P=$!; sleep 1
java -cp $T:$K/kotlin-stdlib.jar SkyRadioTestKt; R=$?; kill $P 2>/dev/null; rm -rf $T; exit $R
