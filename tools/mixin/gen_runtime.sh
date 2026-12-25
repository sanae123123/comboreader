#!/bin/sh
# 生成「运行时 mixin 包」：只编译注解和 runtime-src 里的 mixin 类，不织入。
# 产物是一个 dex（mixin.dex），由宿主启动时的 RuntimeMixinEngine 在设备上应用。
#
# 用法：sh tools/mixin/gen_runtime.sh [输出目录]
set -eu

ROOT=$(cd "$(dirname "$0")/../.." && pwd)
ANDROID_HOME=${ANDROID_HOME:-/data/local/tmp/android-sdk}
BUILD_TOOLS=${BUILD_TOOLS:-37.0.0}
PLATFORM_JAR=${PLATFORM_JAR:-$ANDROID_HOME/platforms/android-36/android.jar}

OUT=${1:-$ROOT/build/patchgen/out/runtime-mixin}
WORK=$ROOT/build/patchgen/work-runtime
CLASSES=$WORK/classes
DEXOUT=$WORK/dex

rm -rf "$CLASSES" "$DEXOUT" "$OUT"
mkdir -p "$CLASSES" "$DEXOUT" "$OUT"

# 1) 编译注解 + mixin 类（不织入）
find "$ROOT/tools/mixin/src/com/yg/mixin" -name 'Mixin.java' -o -name 'Inject.java' -o -name 'Overwrite.java' > "$WORK/sources.txt"
find "$ROOT/tools/mixin/runtime-src" -name '*.java' >> "$WORK/sources.txt"
javac -encoding UTF-8 --release 17 -d "$CLASSES" @"$WORK/sources.txt"

# 2) 打成一个 mixin.dex（注解类也带上，供 dexlib2 读取注解时解析）
INPUTS=$(find "$CLASSES" -name '*.class' | sort | tr '\n' ' ')
# shellcheck disable=SC2086
"$ANDROID_HOME/build-tools/$BUILD_TOOLS/d8" --min-api 26 --lib "$PLATFORM_JAR" --output "$DEXOUT" $INPUTS
mv "$DEXOUT/classes.dex" "$OUT/mixin.dex"

echo "[gen-runtime] out: $OUT"
ls -l "$OUT"
