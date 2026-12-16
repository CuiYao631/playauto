#!/bin/sh
set -eu

PROJECT_DIR=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
SDK_DIR=${ANDROID_HOME:-${ANDROID_SDK_ROOT:-"$HOME/Library/Android/sdk"}}
ANDROID_JAR="$SDK_DIR/platforms/${ANDROID_PLATFORM:-android-35}/android.jar"
TOOLS="$SDK_DIR/build-tools/${ANDROID_BUILD_TOOLS_VERSION:-35.0.0}"
OUT="$PROJECT_DIR/build/connection-tests"
case "${EDITION:-standard}" in
    standard) MAIN="$PROJECT_DIR/build/manual"; APK="$MAIN/AppleCarplay-Release.apk" ;;
    s111) MAIN="$PROJECT_DIR/build/manual/s111"; APK="$PROJECT_DIR/build/s111/AppleCarplay-S111.apk" ;;
    *) echo "EDITION must be standard or s111" >&2; exit 2 ;;
esac
SERIAL=${ANDROID_SERIAL:-emulator-5554}
if [ "${COMPATIBILITY_TEST:-0}" = 1 ]; then
    RUNNER=CompatibilityInstrumentation
    RESULT=compatibility_passed
else
    RUNNER=ConnectionServiceInstrumentation
    RESULT=lifecycle_passed
fi
rm -rf "$OUT/classes" "$OUT/dex"
mkdir -p "$OUT/classes" "$OUT/dex"
sed 's/<manifest /<manifest package="cn.autoplay.replacement.tests" /' \
    "$PROJECT_DIR/app/src/androidTest/AndroidManifest.xml" > "$OUT/AndroidManifest.xml"

# Run build-apk.sh first; use the exact compiled production classes and signing key.
find "$PROJECT_DIR/app/src/androidTest/java" -name '*.java' -print0 |
    xargs -0 javac -source 17 -target 17 -classpath "$ANDROID_JAR:$MAIN/classes.jar" -d "$OUT/classes"
jar --create --file "$OUT/tests.jar" -C "$OUT/classes" .
"$TOOLS/aapt" package -f -M "$OUT/AndroidManifest.xml" \
    -I "$ANDROID_JAR" --min-sdk-version 19 --target-sdk-version 35 -F "$OUT/base.apk"
"$TOOLS/d8" --lib "$ANDROID_JAR" --classpath "$MAIN/classes.jar" --min-api 19 \
    --output "$OUT/dex" "$OUT/tests.jar"
(
    cd "$OUT/dex"
    zip -q -u "$OUT/base.apk" classes.dex
)
"$TOOLS/zipalign" -f 4 "$OUT/base.apk" "$OUT/aligned.apk"
"$TOOLS/apksigner" sign --ks "${PLAYAUTO_KEYSTORE:-$PROJECT_DIR/keys/playauto.keystore}" \
    --ks-key-alias "${PLAYAUTO_KEY_ALIAS:-androiddebugkey}" \
    --ks-pass "pass:${PLAYAUTO_KS_PASS:-android}" --key-pass "pass:${PLAYAUTO_KEY_PASS:-android}" --out "$OUT/tests.apk" "$OUT/aligned.apk"
adb -s "$SERIAL" install -r "$APK"
adb -s "$SERIAL" install -r "$OUT/tests.apk"
adb -s "$SERIAL" shell am instrument -w \
    "cn.autoplay.replacement.tests/cn.autoplay.replacement.$RUNNER" > "$OUT/result.txt"
cat "$OUT/result.txt"
adb -s "$SERIAL" shell am start -W -n cn.autoplay.replacement/.MainActivity
grep -q "$RESULT=true" "$OUT/result.txt"
