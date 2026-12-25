#!/bin/sh
# 构建期生成补丁包：mixin 织入 -> d8 -> patch.dex + manifest.json
#
# 用法（在 chroot 里跑，需要 JDK、ASM、Android SDK）：
#   sh tools/mixin/gen.sh [输出目录]
#
# 环境变量：
#   GRADLE_USER_HOME  Gradle 缓存（用来找 ASM 和 combolite-core 的 jar）
#   ANDROID_HOME      Android SDK
#   BUILD_TOOLS       构建工具版本，默认 35.0.0
#   PLATFORM_JAR      用来给 d8 当 lib 的 android.jar
#   ASM_VERSION       默认 9.7.1
#   PATCH_ID/PATCH_PRIORITY 输出清单里的条目字段
set -eu

ROOT=$(cd "$(dirname "$0")/../.." && pwd)
GRADLE_USER_HOME=${GRADLE_USER_HOME:-/data/local/tmp/gradle-home}
ANDROID_HOME=${ANDROID_HOME:-/data/local/tmp/android-sdk}
BUILD_TOOLS=${BUILD_TOOLS:-37.0.0}
PLATFORM_JAR=${PLATFORM_JAR:-$ANDROID_HOME/platforms/android-36/android.jar}
ASM_VERSION=${ASM_VERSION:-9.7.1}
PATCH_ID=${PATCH_ID:-core-startup-probe}
PATCH_PRIORITY=${PATCH_PRIORITY:-100}

OUT=${1:-$ROOT/build/patchgen/out/$PATCH_ID}
WORK=$ROOT/build/patchgen/work
CLASSES=$WORK/classes
PATCHED=$WORK/patched
DEXOUT=$WORK/dex

mkdir -p "$OUT" "$CLASSES" "$PATCHED" "$DEXOUT"
rm -f "$OUT"/*.dex "$OUT/manifest.json"
rm -rf "$CLASSES" "$PATCHED" "$DEXOUT"
mkdir -p "$CLASSES" "$PATCHED" "$DEXOUT"

ASM_JAR=$(find "$GRADLE_USER_HOME/caches/modules-2/files-2.1/org.ow2.asm/asm/$ASM_VERSION" -name "asm-$ASM_VERSION.jar" 2>/dev/null | head -1)
ASM_TREE_JAR=$(find "$GRADLE_USER_HOME/caches/modules-2/files-2.1/org.ow2.asm/asm-tree/$ASM_VERSION" -name "asm-tree-$ASM_VERSION.jar" 2>/dev/null | head -1)
CORE_VERSION=$(sed -n 's/^combolite = "\(.*\)"/\1/p' "$ROOT/gradle/libs.versions.toml" | head -1)
CORE_JAR=$(find "$GRADLE_USER_HOME/caches" -name "combolite-core-$CORE_VERSION-runtime.jar" 2>/dev/null | head -1)

[ -n "$ASM_JAR" ] || { echo "找不到 ASM $ASM_VERSION" >&2; exit 1; }
[ -n "$ASM_TREE_JAR" ] || { echo "找不到 ASM tree $ASM_VERSION" >&2; exit 1; }
[ -n "$CORE_JAR" ] || { echo "找不到 combolite-core-$CORE_VERSION-runtime.jar" >&2; exit 1; }

echo "[gen] asm=$ASM_JAR"
echo "[gen] core=$CORE_JAR"

# 1) 编译补丁类（注解 + weaver + 真正的 mixin 类）
find "$ROOT/tools/mixin/src" -name '*.java' > "$WORK/sources.txt"
javac -encoding UTF-8 --release 17 -cp "$ASM_JAR:$ASM_TREE_JAR" -d "$CLASSES" @"$WORK/sources.txt"

# 2) 织入目标类
java -cp "$CLASSES:$ASM_JAR:$ASM_TREE_JAR" com.yg.mixin.Weaver \
    --mixin "$CLASSES" --out "$PATCHED" --target "$CORE_JAR"

# 3) 打成补丁 dex
D8=$ANDROID_HOME/build-tools/$BUILD_TOOLS/d8
CLASS_LIST=$(find "$PATCHED" -name '*.class' | sort | tr '\n' ' ')
[ -n "$CLASS_LIST" ] || { echo "没有可打包的 class" >&2; exit 1; }
# shellcheck disable=SC2086
"$D8" --min-api 26 --lib "$PLATFORM_JAR" --output "$DEXOUT" $CLASS_LIST

DEX_NAME=patch-$PATCH_ID.dex
mv "$DEXOUT/classes.dex" "$OUT/$DEX_NAME"
SHA=$(sha256sum "$OUT/$DEX_NAME" | awk '{print $1}')

HOST_VERSION_NAME=$(sed -n 's/^val appVersionName = "\([^"]*\)".*/\1/p' "$ROOT/app/build.gradle.kts" | head -1)
HOST_VERSION_CODE=$(sed -n 's/^val appVersionCode = \([0-9][0-9]*\).*/\1/p' "$ROOT/app/build.gradle.kts" | head -1)
HOST_ID="$HOST_VERSION_NAME#$HOST_VERSION_CODE"

cat > "$OUT/manifest.json" <<EOF
{
  "hostId": "$HOST_ID",
  "patches": [
    {
      "id": "$PATCH_ID",
      "dex": "$DEX_NAME",
      "sha256": "$SHA",
      "priority": $PATCH_PRIORITY,
      "enabled": true
    }
  ]
}
EOF

echo "[gen] out: $OUT"
ls -l "$OUT"
