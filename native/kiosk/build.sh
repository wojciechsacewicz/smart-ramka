#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"

ANDROID_HOME="${ANDROID_HOME:?Set ANDROID_HOME to your Android SDK}"
BT="${BUILD_TOOLS:-$ANDROID_HOME/build-tools/36.1.0}"
JAR="$ANDROID_HOME/platforms/android-34/android.jar"
KS="${SMART_RAMKA_KEYSTORE:?Set SMART_RAMKA_KEYSTORE to the existing private signing key}"
KIOSK_VERSION_CODE="${KIOSK_VERSION_CODE:-1}"
KIOSK_VERSION_NAME="${KIOSK_VERSION_NAME:-0.1.0}"
[[ "$KIOSK_VERSION_CODE" =~ ^[1-9][0-9]*$ ]] || { echo "Version code must be a positive integer" >&2; exit 2; }
[[ "$KIOSK_VERSION_NAME" =~ ^[a-zA-Z0-9._-]+$ ]] || exit 2
export SMART_RAMKA_KS_PASS="${SMART_RAMKA_KS_PASS:?Provide the signing password through the environment}"
[ -f "$KS" ] || { echo "Existing signing key required" >&2; exit 1; }

rm -rf build/gen build/classes build/bench build/tests
rm -f build/res.zip build/base.apk build/classes.dex build/aligned.apk
mkdir -p build/gen build/classes
python3 tools/prepare_build.py
app=$(cat build/gen/application-id)
sources=src
if [[ -d build/gen/src ]]; then sources=build/gen/src; fi

"$BT/aapt2" compile --dir res -o build/res.zip
"$BT/aapt2" link -o build/base.apk -I "$JAR" --manifest build/gen/AndroidManifest.xml -A assets build/res.zip \
  --java build/gen/res --min-sdk-version 23 --target-sdk-version 23 --version-code "$KIOSK_VERSION_CODE" --version-name "$KIOSK_VERSION_NAME"

javac -nowarn -source 8 -target 8 -classpath "$JAR" -d build/classes \
  "$sources"/*.java build/gen/*.java "build/gen/res/${app//.//}/R.java"

"$BT/d8" --min-api 23 --lib "$JAR" --output build $(find build/classes -name '*.class')
python3 -c "import zipfile; z=zipfile.ZipFile('build/base.apk','a'); z.write('build/classes.dex','classes.dex',compress_type=zipfile.ZIP_DEFLATED); z.close()"
"$BT/zipalign" -f 4 build/base.apk build/aligned.apk

"$BT/apksigner" sign --ks "$KS" --ks-pass env:SMART_RAMKA_KS_PASS --key-pass env:SMART_RAMKA_KS_PASS --out build/smart-ramka.apk build/aligned.apk
"$BT/apksigner" verify --min-sdk-version 23 build/smart-ramka.apk
echo "Built kiosk/build/smart-ramka.apk (versionCode $KIOSK_VERSION_CODE)"
