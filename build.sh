#!/bin/bash
# Prowl 手动构建（版本单一来源 pubspec.yaml）（Flutter 界面 + 原生真链路）
# Gradle daemon 本机 TCP 被 Muse 权限拦截（other_tcp=Deny）时走此路：
# flutter assemble 出 AOT+assets，aapt2/javac/d8 手动打包，同旧版 keystore。
# 内核：官方 sing-box v1.14.12 libbox.aar（arm64，自建，见旧项目 README）
set -e
export LANG=C.UTF-8 LC_ALL=C.UTF-8
cd "$(dirname "$0")"
TOOLCHAIN="$HOME/workspace/android-toolchain"
export JAVA_HOME="${JAVA_HOME:-$TOOLCHAIN/jdk}"
export ANDROID_HOME="${ANDROID_HOME:-$TOOLCHAIN/sdk}"
export TAR_OPTIONS=--no-same-owner
export GRADLE_USER_HOME=/home/hatch/.gradle
FLUTTER="$HOME/workspace/flutter-sdk/bin/flutter"
export PATH="$HOME/workspace/flutter-sdk/bin:$JAVA_HOME/bin:$PATH"
SDK="$TOOLCHAIN/sdk"; BT="$SDK/build-tools/36.0.0"
ANDROID_JAR="$SDK/platforms/android-36/android.jar"
ENGINE="$HOME/workspace/flutter-sdk/bin/cache/artifacts/engine/android-arm64-release"
FLUTTER_JAR="$ENGINE/flutter.jar"
ROOT="$PWD"
# 版本单一来源：pubspec.yaml version: X.Y.Z+CODE
VERSION_FULL=$(grep -E '^version:' pubspec.yaml | awk '{print $2}')
VERSION_CODE="${VERSION_FULL##*+}"
VERSION_NAME="${VERSION_FULL%%+*}"
VERSION_NAME="${VERSION_NAME%.0}"
# flavor：./build.sh [prod|test]，默认 prod 正式版不变；
# test 独立测试版并存（包名 .test、名 Prowl 测试、-test 后缀）
FLAVOR="${1:-prod}"
case "$FLAVOR" in
  prod) APP_ID="com.jamie.prowl"; OUT_APK="proxy.apk" ;;
  test) APP_ID="com.jamie.prowl.test"
        # 测试版独立版本线：1.02-test/102，正式版 pubspec 不动
        VERSION_NAME="1.02-test"
        VERSION_CODE="102"
        OUT_APK="$HOME/workspace/user/files/prowl-test.apk" ;;
  *) echo "未知 flavor: $FLAVOR（prod|test）" >&2; exit 1 ;;
esac
echo "flavor=$FLAVOR appId=$APP_ID version=$VERSION_NAME+$VERSION_CODE out=$OUT_APK"
BUILD=build/manual-apk
rm -rf "$BUILD"; mkdir -p "$BUILD/gen" "$BUILD/classes" "$BUILD/dex" "$BUILD/aar" "$BUILD/reszips" "$BUILD/assets"

[ -f android/app/libs/libbox.aar ] || { echo "缺少 libbox.aar" >&2; exit 1; }
[ -d deps ] || python3 tools/fetch_deps.py

# 1) Dart AOT + flutter_assets
"$FLUTTER" assemble --output="$BUILD/flutter-out" \
  -dTargetPlatform=android-arm64 -dBuildMode=release -dTrackWidgetCreation=false \
  android_aot_bundle_release_android-arm64 copy_flutter_bundle >/dev/null
mkdir -p "$BUILD/assets/flutter_assets"
cp -r "$BUILD/flutter-out/flutter_assets/." "$BUILD/assets/flutter_assets/"
# 应用自带 assets（内置核心规则集兜底）
[ -d android/app/src/main/assets ] && cp -r android/app/src/main/assets/. "$BUILD/assets/"
# release 不带 kernel_blob
rm -f "$BUILD/assets/flutter_assets/kernel_blob.bin"

# 2) 解 AAR（libbox + AndroidX 依赖）
mkdir -p "$BUILD/aar/libbox"
(cd "$BUILD/aar/libbox" && jar xf "$ROOT/android/app/libs/libbox.aar")
DEP_JARS="$BUILD/aar/libbox/classes.jar"
EXTRA_PACKAGES=""
for aar in deps/*.aar; do
  name=$(basename "$aar" .aar)
  mkdir -p "$BUILD/aar/$name"
  (cd "$BUILD/aar/$name" && jar xf "$ROOT/$aar")
  [ -f "$BUILD/aar/$name/classes.jar" ] && DEP_JARS="$DEP_JARS:$BUILD/aar/$name/classes.jar"
  pkg=$(python3 -c "
import xml.etree.ElementTree as ET,sys
try:
    print(ET.parse('$BUILD/aar/$name/AndroidManifest.xml').getroot().get('package') or '')
except Exception:
    print('')
")
  [ -n "$pkg" ] && EXTRA_PACKAGES="${EXTRA_PACKAGES:+$EXTRA_PACKAGES:}$pkg"
done
for j in deps/*.jar; do DEP_JARS="$DEP_JARS:$j"; done

# 3) 合并 Manifest + 资源链接
python3 tools/merge_manifest.py android/app/src/main/AndroidManifest.xml deps "$BUILD/AndroidManifest.xml" "$APP_ID"
if [ "$FLAVOR" = "test" ]; then
  # 测试版 manifest 改写：包名/FileProvider/小部件动作随包名，
  # 深链只认 prowl-test，不与正式版抢 clash/prowl/sing-box
  python3 - "$BUILD/AndroidManifest.xml" <<'PYEOF'
import sys, xml.etree.ElementTree as ET
A = "{http://schemas.android.com/apk/res/android}"
ET.register_namespace("android", "http://schemas.android.com/apk/res/android")
path = sys.argv[1]
tree = ET.parse(path); root = tree.getroot()
root.set("package", "com.jamie.prowl.test")
for e in root.iter():
    auth = e.get(f"{A}authorities")
    if auth == "com.jamie.prowl.fileprovider":
        e.set(f"{A}authorities", "com.jamie.prowl.test.fileprovider")
    name = e.get(f"{A}name")
    if name == "com.jamie.prowl.WIDGET_TOGGLE":
        e.set(f"{A}name", "com.jamie.prowl.test.WIDGET_TOGGLE")
for parent in root.iter():
    for child in list(parent):
        if child.tag == "data":
            scheme = child.get(f"{A}scheme")
            if scheme in ("clash", "sing-box"):
                parent.remove(child)
            elif scheme == "prowl":
                child.set(f"{A}scheme", "prowl-test")
tree.write(path, encoding="utf-8", xml_declaration=True)
print("test manifest rewritten")
PYEOF
  # 资源覆盖：test flavor strings（app_name=Prowl 测试）盖 main
  rm -rf "$BUILD/res-test"; cp -r android/app/src/main/res "$BUILD/res-test"
  for d in values values-en values-ja values-ko; do
    cp "android/app/src/test/res/$d/strings.xml" "$BUILD/res-test/$d/strings.xml"
  done
  "$BT/aapt2" compile --dir "$BUILD/res-test" -o "$BUILD/reszips/app.zip"
else
  "$BT/aapt2" compile --dir android/app/src/main/res -o "$BUILD/reszips/app.zip"
fi
for d in "$BUILD"/aar/*/res; do
  [ -d "$d" ] && [ -n "$(ls -A "$d")" ] || continue
  n=$(basename "$(dirname "$d")")
  "$BT/aapt2" compile --dir "$d" -o "$BUILD/reszips/$n.zip"
done
# R 类命名空间恒为 gradle namespace，test flavor 只换 applicationId
"$BT/aapt2" link -o "$BUILD/unsigned.apk" -I "$ANDROID_JAR" \
  --manifest "$BUILD/AndroidManifest.xml" --java "$BUILD/gen" \
  --custom-package com.jamie.prowl \
  --extra-packages "$EXTRA_PACKAGES" \
  --min-sdk-version 29 --target-sdk-version 34 \
  --version-code "$VERSION_CODE" --version-name "$VERSION_NAME" \
  -A "$BUILD/assets" \
  "$BUILD"/reszips/*.zip

# 4) Java 编译 + dex
CP="$ANDROID_JAR:$FLUTTER_JAR:$DEP_JARS"
find android/app/src/main/java "$BUILD/gen" -name '*.java' > "$BUILD/sources.txt"
javac -J-Xmx1g -encoding UTF-8 -source 17 -target 17 -cp "$CP" \
  -d "$BUILD/classes" @"$BUILD/sources.txt"
jar cf "$BUILD/classes.jar" -C "$BUILD/classes" .
# shellcheck disable=SC2086
java -Xmx3g -cp "$BT/lib/d8.jar" com.android.tools.r8.D8 \
  --lib "$ANDROID_JAR" --min-api 29 --output "$BUILD/dex" \
  "$BUILD/classes.jar" "$FLUTTER_JAR" $(echo "$DEP_JARS" | tr ':' ' ')
for dex in "$BUILD"/dex/*.dex; do
  jar uf "$BUILD/unsigned.apk" -C "$BUILD/dex" "$(basename "$dex")"
done

# 5) native libs: libflutter + libapp(AOT) + libbox
mkdir -p "$BUILD/nativelib/lib/arm64-v8a" "$BUILD/flutterjar"
(cd "$BUILD/flutterjar" && jar xf "$FLUTTER_JAR" lib/arm64-v8a/libflutter.so)
cp "$BUILD/flutterjar/lib/arm64-v8a/libflutter.so" "$BUILD/nativelib/lib/arm64-v8a/"
cp "$BUILD/flutter-out/arm64-v8a/app.so" "$BUILD/nativelib/lib/arm64-v8a/libapp.so"
cp "$BUILD"/aar/libbox/jni/arm64-v8a/*.so "$BUILD/nativelib/lib/arm64-v8a/"
# mihomo 双内核 .so（c-shared 自建桥，tools/build-mihomo.sh）
cp android/app/src/main/jniLibs/arm64-v8a/*.so "$BUILD/nativelib/lib/arm64-v8a/"
STRIP=$(ls "$SDK"/ndk/*/toolchains/llvm/prebuilt/*/bin/llvm-strip | head -1)
"$STRIP" --strip-unneeded "$BUILD"/nativelib/lib/arm64-v8a/*.so
jar uf "$BUILD/unsigned.apk" -C "$BUILD/nativelib" lib

# 6) 对齐 + 签名（同旧版 debug.keystore）
"$BT/zipalign" -P 16 -f 4 "$BUILD/unsigned.apk" "$BUILD/aligned.apk"
java -Xmx256m -jar "$BT/lib/apksigner.jar" sign \
  --ks android/app/debug.keystore --ks-pass pass:android --key-pass pass:android \
  --v4-signing-enabled false --out "$OUT_APK" "$BUILD/aligned.apk"
java -Xmx256m -jar "$BT/lib/apksigner.jar" verify --verbose "$OUT_APK"
"$BT/aapt2" dump badging "$OUT_APK" | head -5
ls -la "$OUT_APK"; echo BUILD_OK
