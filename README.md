<div align="center">

<img src="docs/icon.svg" width="144" alt="Prowl 信号猫图标">

# Prowl

**干净的 sing-box 代理客户端 · 信号与守护猫**

无广告、无统计、无账号、不内嵌节点。难的东西不留给用户：
规则是隐藏的内部逻辑，新手粘贴订阅链接、打开开关就能用。

[中文](README.md) | [English](README.en.md)

![Version](https://img.shields.io/badge/version-v0.40-E91E63)
![License](https://img.shields.io/badge/license-GPL--3.0-blue)
![Platform](https://img.shields.io/badge/platform-Android%20arm64-3DDC84)
![Kernel](https://img.shields.io/badge/kernel-sing--box%20v1.14.11-16283C)

</div>

## 下载

| 平台 | 直链 |
|---|---|
| Android arm64 | [Prowl-v0.40.apk](https://github.com/guguli685-creator/Prowl/releases/download/v0.40/Prowl-v0.40.apk) |

覆盖安装保留数据 · 包名 `com.jamie.proxy` · minSdk 29 · 作者 Su Wanqing

## 功能

| | |
|---|---|
| **导入** | 文件 / 剪贴板 / 链接；sing-box JSON、Base64 节点串、Clash YAML（vless / vmess / trojan / ss / hysteria2 等） |
| **订阅** | 自动更新、更新时去重、剩余流量 / 已用总量 / 到期日期显示（信息头优先，假节点文案兜底，不编造） |
| **分组自动识别** | 每份配置的分组都不一样，靠结构认组（selector / urltest / select / url-test / fallback / load-balance / relay），组名、顺序、成员、默认选中都从配置本身读，不按订阅一家家适配；纯节点配置才生成模板「节点选择」。首页是组列表，点组打开底部窗口看成员，顶部有延迟排序与测速 |
| **模式** | 只有智能 / 全局 / 直连。智能是固定内置模板：绕过大陆、广告屏蔽、AI / YouTube / Google / Telegram / GitHub / TikTok 等服务分流，规则集内置兜底、后台更新。没有规则编辑、规则集管理、覆写脚本 |
| **托管生成** | 默认订阅只取节点与分组，规则 / DNS / 规则集由客户端统一生成；手写配置可在编辑深处切「按配置原样」 |
| **测速** | 未连接 TCP 延迟、已连接代理延迟，分开标注；按延迟排序、隐藏超时节点、自动选择由壳子选最低延迟；只有一个自动测速开关 |
| **状态** | 速度大卡（上下行 + 波形 + 本次流量）、活动连接（应用图标与流量）、诊断日志、崩溃日志（摘要优先） |
| **设置套件** | 语言（跟随系统 / 简体中文 / English / 日本語 / 한국어）、主题（跟随系统 / 浅色 / 深色）、动态颜色、全局自定义色盘、权限页（全部声明权限的真实状态）、图标颜色跟随（背景恒白） |
| **系统集成** | 快捷设置磁贴、桌面小部件、通知只显示一行上下行速度 |

信号猫图标：白底线条猫，胡须向外变成绿色信号弧，背景恒白、只变猫线条颜色。

Windows 桌面版概念图与完整二开交接（架构、UI 规范、踩坑全表、验收清单）
见 [`docs/二开交接.md`](docs/二开交接.md)。

## 架构

```
Flutter UI（表现层，lib/main.dart）
    │ MethodChannel / EventChannel
原生 Java 业务层（App / Box / Store / Prefs / VpnSvc / SubParser / RuleSets / NodeDns / CrashLog）
    │ libbox CommandClient（状态 / 日志 / 分组 / 连接流）
官方 sing-box libbox 内核（协议 / 路由 / DNS）
    │
Android VpnService TUN（gVisor）
```

UI 不直触内核；配置存 `filesDir/configs/*.json`，偏好存 SharedPreferences。

## 构建

版本号单一来源：`pubspec.yaml` 的 `version: X.Y.Z+CODE`。

```bash
# 先把 Release 附件 libbox.aar 放到 android/app/libs/libbox.aar
# 内置规则集 .srs 放到 android/app/src/main/assets/rulesets/
flutter build apk --release --target-platform android-arm64
```

Gradle daemon 不可用时用 `./build.sh` 手动构建（flutter assemble +
`tools/fetch_deps.py` + aapt2 / javac / d8 / zipalign / apksigner）。

内核：官方 sing-box **v1.14.11**（commit `dd41fd809165ededc39f55d8017713cc7a223b30`）
自编 libbox AAR（arm64，Go 1.26.12、SagerNet gomobile、NDK 30）。
`libbox.aar` 29,078,264 B，SHA-256
`5aeb7cf925034b13f74e49b06b4458cfbecc6b163e5670eb7558089022f759e8`，
体积大不进 git 历史，放 Release 附件。重编：checkout sing-box v1.14.11 后
`gomobile bind -target android/arm64 -androidapi 24 -javapkg=io.nekohasekai -libname=box`
带官方移动端构建标签（with_gvisor / with_quic / with_wireguard / with_utls /
with_naive_outbound / with_clash_api 等），目标 `./experimental/libbox`。

内置规则集（核心三集 + 服务集）取自 SagerNet 官方 rule-set 分支；
壳子后台下载新版替换，libbox 不下载规则集。

签名：当前开发版用 debug.keystore（不入仓）；正式发版前换正式签名并妥善备份，
签名丢失则无法覆盖升级。

## 致谢与引用

### 真引用依赖（代码/数据直接使用）

- **sing-box / libbox 内核** — [@SagerNet](https://github.com/SagerNet)，
  https://github.com/SagerNet/sing-box ，GPL-3.0-or-later。
  本项目的代理内核就是官方 sing-box 的 libbox（v1.14.11 自行编译），
  图形壳为自写；因内核为 GPL，本项目整包同为 GPL-3.0。
- **规则集数据** — [@SagerNet](https://github.com/SagerNet) 的
  [sing-geosite](https://github.com/SagerNet/sing-geosite) 与
  [sing-geoip](https://github.com/SagerNet/sing-geoip) rule-set 分支。
- **Flutter** — [@flutter](https://github.com/flutter)，
  https://github.com/flutter/flutter ，界面框架。
- **gomobile 构建链** — SagerNet 的 gomobile/gobind 分支用于把
  sing-box 编译为 Android libbox AAR。

### 设计参考（仅借鉴结构思路，未复制代码）

- **FlClash** — 分组呈现与隐藏超时节点的判定逻辑参考。
- **NextBox** — 立项时调研过其功能取舍、规则集由壳下载的思路受其启发，未复制代码与界面。
- **Shadowrocket** — 早期布局结构参考。
- **Lumen / Keyo** — 作者自有应用的外观套件模板（语言/主题/动态色/色盘/权限页）。

以上参考项目均未复制其代码、图标与品牌；信号猫图标、界面与文案为本项目自有。

## 许可

**GPL-3.0**，全文见 [LICENSE](LICENSE)。作者 Su Wanqing，AI 辅助开发。
不含任何节点与凭据。
