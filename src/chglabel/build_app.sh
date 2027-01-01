#!/bin/sh
# The charging-label overlay as the app installs it: not static, signed with the platform test key (same signer as SystemUI).
set -e; cd "$(dirname "$0")"; T=$HOME/h30/tools/android-build; export LD_LIBRARY_PATH=$HOME/h30/tools/aapt29
mkdir -p out; aapt2 compile --dir res -o out/a.zip
aapt2 link -o out/a.apk -I $T/android-9/android.jar --manifest app/AndroidManifest.xml out/a.zip --min-sdk-version 28 --target-sdk-version 28
java -jar $T/android-14/lib/apksigner.jar sign --key $T/aosp-testkey/platform.pk8 --cert $T/aosp-testkey/platform.x509.pem --min-sdk-version 28 --out out/h30ng_label.apk out/a.apk
rm -f out/a.zip out/a.apk out/h30ng_label.apk.idsig; ls -l out/h30ng_label.apk
