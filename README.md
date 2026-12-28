# Prowl

干净的 sing-box 代理客户端。Flutter 界面（Material 3 Expressive）+ 原生 Java
业务层 + 官方 sing-box libbox 内核。无广告、无统计、无账号、不内嵌节点，
不加奇奇怪怪的东西。难的东西不留给用户：规则是隐藏的内部逻辑，
新手粘贴订阅链接、打开开关就能用。

图标是信号猫：白底线条猫，胡须向外变成绿色信号弧
（见 `docs/windows-ui/prowl-icon-preview.png`）。

当前版本 **v0.40**（versionCode 40），包名 `com.jamie.proxy`，
minSdk 29，arm64-v8a only。作者 Su Wanqing，AI 辅助开发。

## 功能

- 导入：文件 / 剪贴板 / 链接；sing-box JSON、Base64 节点串、Clash YAML
  （vless / vmess / trojan / ss / hysteria2 等常见协议与传输方式）。
- 订阅：自动更新、更新时去重、剩余流量 / 已用总量 / 到期日期显示
  （subscription-userinfo 头优先，信息假节点文案兜底，不编造）。
- 分组自动识别：每份配置的分组都不一样，靠结构认组
  （selector / urltest / select / url-test / fallback / load-balance / relay），
  组名、顺序、成员、默认选中都从配置本身读，不按订阅一家家适配；
  纯节点配置才生成模板「节点选择」。首页是组列表，点组打开底部窗口看成员。
- 模式只有智能 / 全局 / 直连。智能模式是固定内置模板：
  绕过大陆、广告屏蔽、AI / YouTube / Google / Telegram / GitHub / TikTok
  等服务分流，规则集内置兜底、后台更新。没有规则编辑、规则集管理、覆写脚本。
- 托管生成为默认：订阅只取节点与分组，规则 / DNS / 规则集由客户端统一生成；
  手写配置可在编辑深处切「按配置原样」。
- 测速：未连接 TCP 延迟、已连接代理延迟，分开标注；按延迟排序、
  隐藏超时节点、自动选择由壳子选最低延迟；只有一个自动测速开关。
- 速度大卡（上下行 + 波形 + 本次流量）、活动连接（应用图标与流量）、
  诊断日志、崩溃日志（摘要优先，完整转储单独存）。
- 设置套件：语言（跟随系统 / 简体中文 / English / 日本語 / 한국어）、
  主题（跟随系统 / 浅色 / 深色）、动态颜色、全局自定义色盘、
  权限页（全部声明权限的真实状态）、外观（图标颜色跟随，背景恒白）。
- 快捷设置磁贴、桌面小部件、通知只显示一行上下行速度。

## 架构

```
Flutter UI（表现层，lib/main.dart）
    │ MethodChannel / EventChannel
原生 Java 业务层（App / Box / Store / Prefs / Str / VpnSvc / SubParser / RuleSets / NodeDns / CrashLog）
    │ libbox CommandClient（状态 / 日志 / 分组 / 连接流）
官方 sing-box libbox 内核（协议 / 路由 / DNS）
    │
Android VpnService TUN（gVisor）
```

UI 不直触内核；配置存 `filesDir/configs/*.json`，偏好存 SharedPreferences。
Windows 二开的完整交接（架构、UI 规范、踩坑全表、验收清单）见
[`docs/二开交接.md`](docs/二开交接.md)，概念图在 `docs/windows-ui/`。

## 内核来源

- 官方 sing-box **v1.14.11**，commit `dd41fd809165ededc39f55d8017713cc7a223b30`，
  自编 libbox AAR（arm64）：Go 1.26.12、OpenJDK 17、SagerNet gomobile、
  NDK 30.0.16248370（官方固定 28.0.13004108，可复现性警告）。
- `android/app/libs/libbox.aar`：29,078,264 B，SHA-256
  `5aeb7cf925034b13f74e49b06b4458cfbecc6b163e5670eb7558089022f759e8`。
  体积大，不进 git 历史（已在 `.gitignore`）：仓库里请放 Release 附件或 Git LFS，
  构建前放到 `android/app/libs/libbox.aar`；源码备份包内附带一份。
- 重编方法：checkout sing-box v1.14.11 后
  `gomobile bind -target android/arm64 -androidapi 24 -javapkg=io.nekohasekai -libname=box`
  并带官方移动端构建标签（with_gvisor / with_quic / with_wireguard / with_utls /
  with_naive_outbound / with_clash_api 等全集），目标 `./experimental/libbox`。

## 构建

版本号单一来源：`pubspec.yaml` 的 `version: X.Y.Z+CODE`
（build.sh 解析注入，Gradle 读 flutter.versionCode/versionName）。

标准构建（需 Flutter SDK、JDK 17、Android SDK）：

```bash
flutter build apk --release --target-platform android-arm64
```

手动构建（Gradle daemon 不可用时）：`./build.sh`——flutter assemble 出
AOT + assets，`tools/fetch_deps.py` 拉 AndroidX 依赖到 `deps/`（不入仓），
`tools/merge_manifest.py` 合并 Manifest，aapt2 / javac / d8 / zipalign /
apksigner 出包。构建需要 `android/app/libs/libbox.aar` 就位。

签名：当前开发版用 debug.keystore（不入仓，见 `.gitignore`）；
正式发版前换正式签名并妥善备份，签名丢失则无法覆盖升级。

## 内置核心规则集

`android/app/src/main/assets/rulesets/` 内置官方 SRS 兜底，首次启动/无缓存
直接 local 启动（绕过大陆/广告屏蔽开箱生效），壳子后台下载新版替换：

- `geosite-cn.srs`（61276 B，sha256 `e99f29156970c493a7d9d66031a3ea1c6d6a4a237647f7dbf70a0c67edf24ec3`）
  来源 https://raw.githubusercontent.com/SagerNet/sing-geosite/rule-set/geosite-cn.srs
- `geoip-cn.srs`（36036 B，sha256 `d6e50145ad38551756968453daa4477a4b8446870db93d4720fe1a2e5a390592`）
  来源 https://raw.githubusercontent.com/SagerNet/sing-geoip/rule-set/geoip-cn.srs
- `geosite-category-ads-all.srs`（8252 B，sha256 `2e4cb012fde154b548ec755396c8eb84f345664201ffb986f123216b3ac91969`）
  来源 https://raw.githubusercontent.com/SagerNet/sing-geosite/rule-set/geosite-category-ads-all.srs

服务规则集同样内置（内部固定模板 AI/YouTube/Google/Telegram/GitHub/
TikTok 恒开、FCM 用域名后缀；Microsoft/Apple/Steam 集保留在包内但不单独分流。
规则是隐藏逻辑，用户界面无规则/规则集/覆写管理，模式只有智能/全局/直连），2026-12-28
取自 SagerNet sing-geosite rule-set 分支，合计 37838 B：

- `geosite-category-ai-!cn.srs`（2658 B，sha256 `ab0a919536f34c2c84a1bed6bb6ce6094d0d8e078ce5b286bffa8c9643ad24b4`）
- `geosite-youtube.srs`（1303 B，sha256 `39795888360308fe9d05bcaf55294ee36a62761b7c0eb86c0e837a59b3f439d3`）
- `geosite-google.srs`（7843 B，sha256 `cc377257dc24af067510e66dcaebc4617a1daca9d6982029e570ed2453f360a3`）
- `geosite-telegram.srs`（262 B，sha256 `df9790ad68a8e9f9f586ce3658e0b68c1f06486af110f777988ff438d72f8001`）
- `geosite-github.srs`（816 B，sha256 `ed1f4ab72e375af86630d9797bcc533ac0026435da8649a888fd2eaf54d58886`）
- `geosite-microsoft.srs`（7328 B，sha256 `cae8a59a63d23e021df880b38041653a009c35ac2ad7be94e41f3921b3bb4eed`）
- `geosite-apple.srs`（16228 B，sha256 `db8d8b83d9720cca46bd594f54a7715cb8ecd20ba9c8c4975ba81fe385000e83`）
- `geosite-steam.srs`（860 B，sha256 `33d52b5765f38beb3018aa17ff1e224bffe498890037e06c159421b56a41ec7d`）
- `geosite-tiktok.srs`（540 B，sha256 `eb4f9453df7cb461aeb03bce2a6eb5f72ff3b953b4b67bca805b3b359a6e1b2e`）

来源均为 https://raw.githubusercontent.com/SagerNet/sing-geosite/rule-set/<文件名>。
2026-12-28 取自 SagerNet 官方仓库 rule-set 分支，核心三集合计 105564 B。
全部远程规则集由壳子托管下载到 `filesDir/rulesets/`，libbox 不再下载。

## 许可

内核 sing-box 为 GPL-3.0-or-later，本项目整包按 **GPL-3.0** 处理，
全文见 [LICENSE](LICENSE)。内置规则集来自 SagerNet 官方仓库，来源与哈希见上。
作者 Su Wanqing，AI 辅助开发。图形壳为本项目自写，渲染与代理内核为
官方 sing-box libbox；不含任何节点与凭据。

## 致谢与引用

### 真引用依赖（代码/数据直接使用）

- **sing-box / libbox 内核** — [@SagerNet](https://github.com/SagerNet)，
  https://github.com/SagerNet/sing-box ，GPL-3.0-or-later。
  本项目的代理内核就是官方 sing-box 的 libbox（v1.14.11 自行编译），
  图形壳为自写；因内核为 GPL，本项目整包同为 GPL-3.0。
- **规则集数据** — [@SagerNet](https://github.com/SagerNet) 的
  [sing-geosite](https://github.com/SagerNet/sing-geosite) 与
  [sing-geoip](https://github.com/SagerNet/sing-geoip) rule-set 分支，
  内置 .srs 文件来源与 sha256 见上文。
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
