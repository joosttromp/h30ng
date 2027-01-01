#!/bin/sh
# Tests of the Android-free code on the Pi (JVM).
set -e
cd "$(dirname "$0")"; K=${H30_ABT:-$HOME/h30/tools/android-build}/kotlinc/lib; T=$(mktemp -d)
java -cp $K/kotlin-compiler.jar:$K/kotlin-stdlib.jar:$K/kotlin-script-runtime.jar:$K/kotlin-reflect.jar:$K/kotlinx-coroutines-core-jvm.jar:$K/trove4j.jar:$K/annotations-13.0.jar \
  org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -no-reflect -no-stdlib -cp $K/kotlin-stdlib.jar -d $T ../src/org/h30ng/tool/TelemData.kt ../src/org/h30ng/tool/FlightLog.kt ../src/org/h30ng/tool/Units.kt TelemDataTest.kt FlightLogTest.kt ../src/org/h30ng/tool/AirUpdate.kt AirUpdateTest.kt
java -cp $T:$K/kotlin-stdlib.jar TelemDataTestKt ../../luahost/captures/20261221_2342_mlrs_fakefc_40s.json
# the air unit update against a simulated bootloader; with AIR_ORIGINAL=<file of the original 1.19> also the check of that file
python3 airsim.py 21901 big lose $T/got.bin & S=$!; sleep 1
java -cp $T:$K/kotlin-stdlib.jar AirUpdateTestKt 21901 ../assets/airunit/h30ng-air.bin $T/got.bin $AIR_ORIGINAL; R=$?; kill $S; [ $R = 0 ]
rm -rf $T
