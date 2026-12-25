#!/bin/sh
# 生成插件自带的运行时 mixin：编译注解 + plugin-src 里的 mixin 类 -> mixin.dex，
# 放到 plugins/main-ui/src/main/assets/mixin.dex（gradle 打包时进插件 APK 的 assets）。
set -eu

ROOT=$(cd "$(dirname "$0")/../.." && pwd)
ANDROID_HOME=${ANDROID_HOME:-/data/local/tmp/android-sdk}
BUILD_TOOLS=${BUILD_TOOLS:-37.0.0}
PLATFORM_JAR=${PLATFORM_JAR:-$ANDROID_HOME/platforms/android-36/android.jar}

WORK=$ROOT/build/patchgen/work-plugin-mixin
CLASSES=$WORK/classes
DEXOUT=$WORK/dex
ASSET_DIR=$ROOT/plugins/main-ui/src/main/assets

rm -rf "$CLASSES" "$DEXOUT"
mkdir -p "$CLASSES" "$DEXOUT" "$ASSET_DIR"

find "$ROOT/tools/mixin/src/com/yg/mixin" -name 'Mixin.java' -o -name 'Inject.java' -o -name 'Overwrite.java' > "$WORK/sources.txt"
find "$ROOT/tools/mixin/plugin-src" -name '*.java' >> "$WORK/sources.txt"
javac -encoding UTF-8 --release 17 -d "$CLASSES" @"$WORK/sources.txt"

INPUTS=$(find "$CLASSES" -name '*.class' | sort | tr '\n' ' ')
# shellcheck disable=SC2086
"$ANDROID_HOME/build-tools/$BUILD_TOOLS/d8" --min-api 26 --lib "$PLATFORM_JAR" --output "$DEXOUT" $INPUTS
cp "$DEXOUT/classes.dex" "$ASSET_DIR/mixin.dex"

echo "[gen-plugin-mixin] -> $ASSET_DIR/mixin.dex"
ls -l "$ASSET_DIR/mixin.dex"
