#!/bin/bash
# 自建 mihomo c-shared 桥（钉版本 v1.19.36，GPL-3.0，
# 上游 MetaCubeX/mihomo）。产物进 jniLibs，build.sh 打包。
# 用法：GO=/path/to/go ./tools/build-mihomo.sh
# cmfa 标签必需：非 cmfa 的 android 构建在 TUN 启动时无条件
# 读 /data/system/packages.xml 建包名规则，应用沙箱无权限
# 必失败（tun.enable=false）。cmfa 路 buildAndroidRules 为
# 空操作，分应用由 VpnService addAllowed/Disallowed 承担。
set -e
cd "$(dirname "$0")/.."
GO="${GO:-go}"
NDK_BIN=$(echo "$HOME"/workspace/android-toolchain/sdk/ndk/*/toolchains/llvm/prebuilt/*/bin | cut -d" " -f1)
export GOTMPDIR="${GOTMPDIR:-$HOME/workspace/prowl-kernels/gotmp}"
export TMPDIR="$GOTMPDIR"
mkdir -p "$GOTMPDIR" android/app/src/main/jniLibs/arm64-v8a
cd android/app/src/main/go/mihomo-bridge
CGO_ENABLED=1 GOOS=android GOARCH=arm64 \
  CC="$NDK_BIN/aarch64-linux-android29-clang" \
  "$GO" build -tags "with_gvisor cmfa" -trimpath -buildmode=c-shared \
  -ldflags '-s -w -X "github.com/metacubex/mihomo/constant.Version=1.19.36" -extldflags "-Wl,-soname,libmihomo.so"' \
  -o ../../jniLibs/arm64-v8a/libmihomo.so .
rm -f ../../jniLibs/arm64-v8a/libmihomo.h
"$NDK_BIN/aarch64-linux-android29-clang" -shared -fPIC -O2 \
  -o ../../jniLibs/arm64-v8a/libprowl_mihomo_jni.so jni.c \
  -L../../jniLibs/arm64-v8a -lmihomo
ls -la ../../jniLibs/arm64-v8a/
