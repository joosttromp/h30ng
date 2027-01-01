#!/bin/sh
# Build the H30NG app on the Pi (ARM64), no Gradle: aapt2 -> javac (R) -> kotlinc -> d8 -> apksigner.
# Toolchain: ~/h30/tools/android-build (kotlinc 2.0.21, platform-28 android.jar, build-tools 34 d8/apksigner jars).
# Output: out/H30NG.apk (+ sha256). Usage: [SIGN=platform] ./build.sh [--install SERIAL]
# SIGN=platform: sharedUserId android.uid.system + AOSP public test platform key (tools/android-build/aosp-testkey);
# runs as the system uid on our test-keys builds, no root needed. Output then out/H30NG-system.apk.
set -e
export LD_LIBRARY_PATH=${AAPT_LIBS:-$HOME/h30/tools/aapt29}   # Debian aapt2 needs the matching libziparchive
cd "$(dirname "$0")"
T=${H30_ABT:-$HOME/h30/tools/android-build}
BD=""
if [ -d "$HOME/h30build/jdk" ]; then          # a faster build host with its own JDK, aapt2 and build daemon
  export PATH=$HOME/h30build/jdk/bin:$HOME/h30build/aapt2:$PATH LD_LIBRARY_PATH=$HOME/h30build/aapt2/lib
  T=$HOME/h30build/android-build; BD=$HOME/h30build/buildd/bd
fi
AJ=$T/android-9/android.jar
KLIB=$T/kotlinc/lib
O=$PWD/out
rm -rf $O; mkdir -p $O/gen $O/classes $O/dex

aapt2 compile --dir res -o $O/res.zip
MF=AndroidManifest.xml
if [ "$SIGN" = platform ]; then MF=$O/AndroidManifest.xml; sed 's/package="org.h30ng.tool"/package="org.h30ng.tool" android:sharedUserId="android.uid.system"/' AndroidManifest.xml > $MF; fi
aapt2 link -o $O/base.apk -I $AJ --manifest $MF -A assets --java $O/gen \
  --min-sdk-version 28 --target-sdk-version 28 $O/res.zip
javac -nowarn -source 8 -target 8 -cp $AJ -d $O/classes $(find $O/gen -name '*.java') 2>&1 | grep -v "bootstrap classpath\|^warning\|^1 warning" || true
mkdir -p $O/stubs && javac -nowarn -source 8 -target 8 -cp $AJ -d $O/stubs $(find stubs -name '*.java') 2>&1 | grep -v "bootstrap classpath\|^warning\|^1 warning" || true
KARGS="-nowarn -jvm-target 1.8 -no-reflect -cp $AJ:$O/stubs:$O/classes -d $O/classes $(find $PWD/src -name '*.kt')"   # stubs: compile only, not dexed
if [ -n "$BD" ]; then $BD kotlinc -kotlin-home $T/kotlinc $KARGS; else $T/kotlinc/bin/kotlinc $KARGS; fi
(cd $O/classes && jar cf ../app.jar .)
DARGS="--release --min-api 28 --lib $AJ --output $O/dex $O/app.jar $KLIB/kotlin-stdlib.jar"
if [ -n "$BD" ]; then $BD d8 $DARGS; else java -cp $T/android-14/lib/d8.jar com.android.tools.r8.D8 $DARGS; fi
cp $O/base.apk $O/unsigned.apk
(cd $O/dex && zip -q -j ../unsigned.apk classes*.dex)

APK=$O/H30NG.apk
if [ "$SIGN" = platform ]; then
  K=$T/aosp-testkey; APK=$O/H30NG-system.apk
  java -jar $T/android-14/lib/apksigner.jar sign --key $K/platform.pk8 --cert $K/platform.x509.pem \
    --min-sdk-version 28 --out $APK $O/unsigned.apk
else
  KS=h30ng_app.jks   # project signing key, not a secret (same key keeps app updates possible)
  [ -f $KS ] || keytool -genkeypair -keystore $KS -storepass h30ngapp -keypass h30ngapp -alias h30ng \
    -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=H30NG" >/dev/null 2>&1
  java -jar $T/android-14/lib/apksigner.jar sign --ks $KS --ks-pass pass:h30ngapp --key-pass pass:h30ngapp \
    --min-sdk-version 28 --out $O/H30NG.apk $O/unsigned.apk
fi
sha256sum $APK | tee $APK.sha256
if [ "$1" = --install ]; then
  adb -s "$2" install -r $APK && adb -s "$2" shell am start -n org.h30ng.tool/.MainActivity
fi
