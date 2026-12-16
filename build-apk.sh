#!/bin/sh
set -eu

PROJECT_DIR=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
SDK_DIR=${ANDROID_HOME:-${ANDROID_SDK_ROOT:-"$HOME/Library/Android/sdk"}}
PLATFORM=${ANDROID_PLATFORM:-android-35}
BUILD_TOOLS_VERSION=${ANDROID_BUILD_TOOLS_VERSION:-35.0.0}
BUILD_TOOLS="$SDK_DIR/build-tools/$BUILD_TOOLS_VERSION"
ANDROID_JAR="$SDK_DIR/platforms/$PLATFORM/android.jar"
OUT_DIR="$PROJECT_DIR/build/manual"
S111_DIR="$PROJECT_DIR/build/s111"
APP_DIR="$PROJECT_DIR/app/src/main"

for tool in aapt d8 zipalign apksigner; do
    if [ ! -x "$BUILD_TOOLS/$tool" ]; then
        echo "Missing Android SDK tool: $BUILD_TOOLS/$tool" >&2
        exit 1
    fi
done
if [ ! -f "$ANDROID_JAR" ]; then
    echo "Missing Android platform: $ANDROID_JAR" >&2
    exit 1
fi

BUILD_VERSION=$(TZ=Asia/Shanghai date '+%Y.%m.%d.%H%M')
# versionCode 必须单调递增，供系统升级与在线更新判断使用。
# 8 位 YYMMDDHH，既小于 int 上限（2147483647），又保证到 2099 年都不回绕；
# 小时级精度意味着同一小时内多次构建会得到相同 code，仅影响覆盖安装识别。
BUILD_VERSION_CODE=$(TZ=Asia/Shanghai date '+%y%m%d%H')

rm -rf "$OUT_DIR"
mkdir -p "$OUT_DIR/native" "$S111_DIR"
mkdir -p "$OUT_DIR/mcu-api"
find "$PROJECT_DIR/app/src/mcuApi/java" -name '*.java' -print0 |
    xargs -0 javac -source 17 -target 17 -d "$OUT_DIR/mcu-api"

if [ -d "$APP_DIR/jniLibs" ]; then
    cp -R "$APP_DIR/jniLibs" "$OUT_DIR/native/lib"
fi

# 签名密钥必须固定，否则每次构建的证书都不同，Android 会拒绝覆盖安装
# （INSTALL_FAILED_UPDATE_INCOMPATIBLE，即应用内更新显示“签名不一致”）。
# 默认使用仓库内 keys/playauto.keystore；CI 可通过环境变量指向自己的密钥。
KEYSTORE=${PLAYAUTO_KEYSTORE:-"$PROJECT_DIR/keys/playauto.keystore"}
KEY_ALIAS=${PLAYAUTO_KEY_ALIAS:-androiddebugkey}
KS_PASS=${PLAYAUTO_KS_PASS:-android}
KEY_PASS=${PLAYAUTO_KEY_PASS:-android}

if [ ! -f "$KEYSTORE" ]; then
    echo "缺少签名密钥：$KEYSTORE" >&2
    echo "请先执行：" >&2
    echo "  keytool -genkeypair -keystore \"$KEYSTORE\" -storepass android -keypass android \\" >&2
    echo "      -alias $KEY_ALIAS -dname \"CN=PlayAuto,O=PlayAuto,C=CN\" \\" >&2
    echo "      -keyalg RSA -keysize 2048 -validity 10000" >&2
    echo "生成的密钥请妥善备份：一旦更换，已安装的应用必须卸载后才能重装。" >&2
    exit 1
fi

build_edition() (
    edition=$1
    variant_dir=$2
    apk=$3
    launcher=$4
    edition_src="$PROJECT_DIR/app/src/$edition"
    mkdir -p "$variant_dir/classes" "$variant_dir/dex"
    echo "Building $edition ($BUILD_VERSION)"
    sed -e "s|[$]{launcherIcon}|$launcher|g" \
        -e "s|[$]{updateVariant}|$edition|g" \
        "$APP_DIR/AndroidManifest.xml" > "$variant_dir/AndroidManifest.xml"

    find "$APP_DIR/java" "$edition_src/java" -name '*.java' -print0 |
        xargs -0 javac -source 17 -target 17 \
            -classpath "$ANDROID_JAR:$OUT_DIR/mcu-api" \
            -d "$variant_dir/classes"

    jar --create --file "$variant_dir/classes.jar" -C "$variant_dir/classes" .
    mkdir -p "$variant_dir/test-classes"
    find "$PROJECT_DIR/app/src/test/java" -name '*.java' -print0 |
        xargs -0 javac -source 17 -target 17 \
            -classpath "$variant_dir/classes:$ANDROID_JAR" \
            -d "$variant_dir/test-classes"
    java -cp "$variant_dir/test-classes:$variant_dir/classes:$ANDROID_JAR" \
        cn.autoplay.replacement.ProtocolFrameSelfTest

    "$BUILD_TOOLS/d8" --lib "$ANDROID_JAR" --classpath "$OUT_DIR/mcu-api" --min-api 19 \
        --output "$variant_dir/dex" "$variant_dir/classes.jar"

    "$BUILD_TOOLS/aapt" package -f \
        -M "$variant_dir/AndroidManifest.xml" \
        --auto-add-overlay -S "$edition_src/res" \
        -S "$APP_DIR/res" \
        -A "$APP_DIR/assets" \
        -I "$ANDROID_JAR" \
        --min-sdk-version 19 \
        --target-sdk-version 35 \
        --version-code "$BUILD_VERSION_CODE" \
        --version-name "$BUILD_VERSION" \
        --rename-manifest-package cn.autoplay.replacement \
        -F "$variant_dir/base.apk"
    (
        cd "$variant_dir/dex"
        zip -q -u "$variant_dir/base.apk" classes.dex
    )
    if [ -d "$OUT_DIR/native/lib" ]; then
        (
            cd "$OUT_DIR/native"
            zip -q -u "$variant_dir/base.apk" -r lib
        )
    fi
    "$BUILD_TOOLS/zipalign" -f 4 "$variant_dir/base.apk" "$variant_dir/aligned.apk"
    "$BUILD_TOOLS/apksigner" sign \
        --ks "$KEYSTORE" \
        --ks-key-alias "$KEY_ALIAS" \
        --ks-pass "pass:$KS_PASS" \
        --key-pass "pass:$KEY_PASS" \
        --out "$apk" "$variant_dir/aligned.apk"
    "$BUILD_TOOLS/apksigner" verify --verbose "$apk"

    # The installed marker selects the release asset on every subsequent update.
    "$BUILD_TOOLS/aapt" dump xmltree "$apk" AndroidManifest.xml > "$variant_dir/manifest-tree.txt"
    if ! grep -F -A 1 'cn.autoplay.replacement.update_variant' "$variant_dir/manifest-tree.txt" |
            grep -Fq "=\"$edition\""; then
        echo "Unexpected update channel for $apk" >&2
        exit 1
    fi
)

STANDARD_APK="$OUT_DIR/AppleCarplay-Release.apk"
S111_STAGE="$OUT_DIR/s111"
S111_APK="$S111_DIR/AppleCarplay-S111.apk"
build_edition standard "$OUT_DIR" "$STANDARD_APK" playauto_launcher
build_edition s111 "$S111_STAGE" "$S111_STAGE/AppleCarplay-S111.apk" playauto_s111
if cmp -s "$OUT_DIR/dex/classes.dex" "$S111_STAGE/dex/classes.dex"; then
    echo "Standard and S111 unexpectedly share the same UI code" >&2
    exit 1
fi
mv -f "$S111_STAGE/AppleCarplay-S111.apk" "$S111_APK"
printf 'Built: %s\n' "$STANDARD_APK" "$S111_APK"
