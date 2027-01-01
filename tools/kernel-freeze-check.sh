#!/bin/bash
# Prowl 三核冻结检查（Jamie 2027-01-01 铁律）：
# 未经 Jamie 明确下令改内核/切核/DNS/分流，冻结区文件
# 一个字节不许动。交付前必跑；不一致 = 停下报告，不许交付。
# 只有 Jamie 明确下令改内核时，才许 --update 更新清单，
# 且交付说明必须写明动了哪个冻结文件、为什么。
set -e
cd "$(dirname "$0")/.."
MANIFEST=tools/kernel-frozen.sha256
FILES="android/app/src/main/java/com/jamie/proxy/MihomoYaml.java
android/app/src/main/java/com/jamie/proxy/CompilerCore.java
android/app/src/main/java/com/jamie/proxy/ConfigCompiler.java
android/app/src/main/java/com/jamie/proxy/MihomoEngine.java
android/app/src/main/java/com/jamie/proxy/MihomoNative.java
android/app/src/main/java/com/jamie/proxy/ConcordEngine.java
android/app/src/main/java/com/jamie/proxy/ConcordNative.java
android/app/src/main/java/com/jamie/proxy/Kernel.java
android/app/src/main/java/com/jamie/proxy/KernelBridgeService.java
android/app/src/main/java/com/jamie/proxy/KernelClient.java
android/app/src/main/java/com/jamie/proxy/CustomKernels.java
android/app/src/main/java/com/jamie/proxy/VpnSvc.java
android/app/src/main/java/com/jamie/proxy/Store.java"
if [ "$1" = "--update" ]; then
  echo "$FILES" | xargs sha256sum > "$MANIFEST"
  echo "kernel-frozen manifest updated"
  exit 0
fi
sha256sum -c "$MANIFEST"
echo "KERNEL_FREEZE_OK"
