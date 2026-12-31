#!/bin/bash
# 自建 Concord Android 库（钉 0.1.1 commit 6c554b4，
# GPL-3.0-or-later，上游 concord-net/concord）。
# Jamie 2026-12-30 批准构建上游源码；只构建，不运行其
# AI 配置/workflow/脚本钩子。产物进 jniLibs，build.sh 打包。
# 用法：CONCORD_SRC=~/workspace/prowl-kernels/concord-src \
#       ./tools/build-concord.sh
set -e
cd "$(dirname "$0")/.."
SRC="${CONCORD_SRC:-$HOME/workspace/prowl-kernels/concord-src}"
export CARGO_HOME="${CARGO_HOME:-$HOME/workspace/rust-toolchain/cargo}"
export RUSTUP_HOME="${RUSTUP_HOME:-$HOME/workspace/rust-toolchain/rustup}"
export PATH="$CARGO_HOME/bin:$PATH"
export CARGO_TARGET_DIR="${CARGO_TARGET_DIR:-$HOME/workspace/prowl-kernels/concord-target}"
export TMPDIR="${TMPDIR:-$HOME/workspace/prowl-kernels/concord-tmp}"
mkdir -p "$TMPDIR" android/app/src/main/jniLibs/arm64-v8a
NDK_BIN=$(echo "$HOME"/workspace/android-toolchain/sdk/ndk/*/toolchains/llvm/prebuilt/*/bin | cut -d" " -f1)
export CC_aarch64_linux_android="$NDK_BIN/aarch64-linux-android29-clang"
export CXX_aarch64_linux_android="$NDK_BIN/aarch64-linux-android29-clang++"
export AR_aarch64_linux_android="$NDK_BIN/llvm-ar"
export CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER="$NDK_BIN/aarch64-linux-android29-clang"
# 8GB 机器 fat LTO 单 rustc RSS 5.3GB 会 Terminated：
# 关 LTO + codegen-units=16 + jobs=2（体积代价如实，
# 大内存机器可去掉三变量走上游 xtask dist）。
export CARGO_BUILD_JOBS="${CARGO_BUILD_JOBS:-2}"
export CARGO_PROFILE_RELEASE_LTO="${CARGO_PROFILE_RELEASE_LTO:-false}"
export CARGO_PROFILE_RELEASE_CODEGEN_UNITS="${CARGO_PROFILE_RELEASE_CODEGEN_UNITS:-16}"
export BORING_BSSL_RUST_CPPLIB="${BORING_BSSL_RUST_CPPLIB:-c++_static}"
cd "$SRC"
cargo build --release --locked --target aarch64-linux-android -p concord-android
cd - >/dev/null
cp "$CARGO_TARGET_DIR/aarch64-linux-android/release/libconcord.so" \
  android/app/src/main/jniLibs/arm64-v8a/libconcord.so
"$NDK_BIN/aarch64-linux-android29-clang" -shared -fPIC -O2 \
  -o android/app/src/main/jniLibs/arm64-v8a/libprowl_concord_jni.so \
  android/app/src/main/concord/jni.c \
  -Landroid/app/src/main/jniLibs/arm64-v8a -lconcord
ls -la android/app/src/main/jniLibs/arm64-v8a/
