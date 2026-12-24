#!/usr/bin/env bash
# Same steps as build.ps1, for Linux / GitHub Actions.
set -euo pipefail
cd "$(dirname "$0")"

SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:?set ANDROID_HOME}}"
BT="$(ls -d "$SDK"/build-tools/* | sort -V | tail -1)"
PLAT="$(ls "$SDK"/platforms/android-3[4-9]*/android.jar | sort -V | tail -1)"

rm -rf build LyricBridge.apk
mkdir -p build/gen build/classes build/dex

"$BT/aapt2" compile --dir res -o build/res.zip
"$BT/aapt2" link -o build/base.apk -I "$PLAT" --manifest AndroidManifest.xml --java build/gen build/res.zip
javac -encoding UTF-8 -source 11 -target 11 -nowarn -classpath "$PLAT:$(printf '%s:' libs/*.jar)" \
    -d build/classes $(find src build/gen -name '*.java')
# Inner class names contain '$', so pass the class files as one jar.
(cd build/classes && jar cf ../classes.jar .)
"$BT/d8" --release --lib "$PLAT" --min-api 26 --output build/dex build/classes.jar libs/*.jar
(cd build/dex && zip -q ../base.apk classes.dex)
"$BT/zipalign" -f 4 build/base.apk build/aligned.apk

# A keystore kept in the KEYSTORE_B64 secret lets later builds install as updates.
if [ -n "${KEYSTORE_B64:-}" ]; then
    echo "$KEYSTORE_B64" | base64 -d > build/sign.keystore
else
    keytool -genkeypair -keystore build/sign.keystore -storepass android -keypass android \
        -alias androiddebugkey -keyalg RSA -keysize 2048 -validity 10000 \
        -dname "CN=Android Debug,O=Android,C=US"
fi
"$BT/apksigner" sign --ks build/sign.keystore --ks-pass pass:android --key-pass pass:android \
    --min-sdk-version 26 --out LyricBridge.apk build/aligned.apk
"$BT/apksigner" verify LyricBridge.apk
echo "Built LyricBridge.apk"
