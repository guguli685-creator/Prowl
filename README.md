<div align="center">

<img src="docs/icon.svg" width="144" alt="Prowl 信号猫图标">

# Prowl

**干净的代理客户端 · 信号与守护猫**

无广告、无统计、无账号、不内嵌节点。难的东西不留给用户：
默认规则开箱即用，新手粘贴订阅链接、打开开关就能用；想调的人有看得懂的规则页。

[中文](README.md) | [English](README.en.md)

![Version](https://img.shields.io/badge/version-v1.24-E91E63)
![License](https://img.shields.io/badge/license-GPL--3.0-blue)
![Platform](https://img.shields.io/badge/platform-Android%20arm64-3DDC84)
![Kernel](https://img.shields.io/badge/kernel-sing--box%20%2B%20mihomo%20%2B%20Concord-16283C)

</div>

## 下载

<table width="100%">
<tr><th align="left">平台</th><th align="left">直链</th></tr>
<tr><td>Android arm64</td><td><a href="https://github.com/guguli685-creator/Prowl/releases/download/v1.24/Prowl-v1.24.apk">Prowl-v1.24.apk</a></td></tr>
</table>

> v1.24 覆盖 v1.22 安装保留数据。⚠️ v1.00 起包名 `com.jamie.prowl`，与更旧版（`com.jamie.proxy`）并存、不自动迁移数据；更旧版用户需重新导入配置并重新授权 VPN。

官网：[guguli685-creator.github.io/Prowl](https://guguli685-creator.github.io/Prowl/) · md5 `220f38be330f8f000ab476090f99453e`

### v1.24 更新（v1.03–v1.24）

- 配置不丢：导入成功即落盘备份，系统杀后台 / 划掉后台重开自动读回；卸载 / 清除数据干净删除
- 智能模式国内直连基线排在广告 / 自定义规则之前，国内域名与 `.cn` 直连、国内 DNS 走国内 DoH，国外仍走节点
- 同一订阅重复导入生成副本（1）（2），不限制分享；多选各自独立
- 假连接修复：VPN 已断且未开自动连接时重开显示未连接，不再假装连着
- 剪贴板识别订阅先弹窗确认，不再静默导入
- 关于页加入 QQ 群聊，点击跳转加群
- 表单统一苹果分组样式，订阅链接默认遮挡、可查看 / 复制
- 活动页气泡标签一眼看懂：国内 `Bypassed`、国外 `Proxied`、出口 `direct`
- 点当前配置底部弹窗选配置 / 导入，不跳页，导入三行直显、点选关窗
- 活动筛选收成单菜单，筛选结果与活跃计数同源
- 修 mihomo / Concord 启动失败回退：智能模式 DNS 的 `.cn` 不再误写进 geosite 列表，三核切换恢复
- 配置窗口布局统一，每行铅笔进编辑、长按多选删除；导入收进顶栏三个点悬浮菜单
- 活动页搜索与筛选收成标题栏右侧图标，「全部」不带重复计数
- 活动页 DNS 页签采集真实 DNS 查询记录
- 配置窗口高度固定为适中比例，不再拉满屏；卡片多了在窗口内滚动
- 多选选中底色铺满整行，蓝勾圆与容器圆角成比例，全 app 多选行统一
- 修多选双状态重影：勾圆与空圆瞬间互斥切换，底部多选栏只滑不淡
- 蓝色圆形快速开关清爽、简洁两种风格都显示，设置 → 外观可显示 / 隐藏

minSdk 29 · Android arm64 · 作者 Su Wanqing

Telegram 备份频道：[t.me/ProwlSuWanqing](https://t.me/ProwlSuWanqing)，GitHub 下不动时去那儿。

## 上手

首次打开会进入设置引导并请求所需权限。粘贴订阅链接导入，打开连接开关，就这两步。节点、分组、规则默认自动处理好；
想换节点点首页的组，想调规则进「规则」页，都不用懂 sing-box 配置。

## 功能

### 连接与节点

| | |
|---|---|
| **导入** | 文件 / 剪贴板 / 链接 / 一键导入深链（clash://、prowl://、sing-box://，弹确认窗不静默导入）；sing-box JSON、Base64 节点串、Clash YAML（含 proxy-providers 节点源与 rule-providers 规则集，壳缓存按 interval 更新）；不支持的节点（如 XHTTP）计数提示跳过，不静默丢弃 |
| **订阅** | 自动更新、更新时去重、剩余流量 / 已用总量 / 到期日期显示（信息头优先，假节点文案兜底，不编造） |
| **分组自动识别** | 每份配置的分组都不一样，靠结构认组（selector / urltest / select / url-test / fallback / load-balance / relay），组名、顺序、成员、默认选中都从配置本身读，不按订阅一家家适配；纯节点配置才生成模板「节点选择」。首页是组列表，点组打开底部窗口看成员 |
| **模式** | 只有智能 / 全局 / 直连。智能走内置模板：国内直连、广告屏蔽、AI / YouTube / Google / Telegram / GitHub / TikTok 等服务分流，规则集内置兜底、后台更新 |
| **测速** | 未连接 TCP 延迟、已连接代理延迟，分开标注；按延迟排序、隐藏超时节点、自动选择由壳子选最低延迟；只有一个自动测速开关 |
| **收藏置顶** | 长按节点收藏置顶，钉在最顶部，延迟排序与隐藏超时都动不了它；取消还是长按同一个菜单，按配置分别记住 |
| **托管生成** | 默认订阅只取节点与分组，规则 / DNS / 规则集由客户端统一生成；手写配置可在编辑深处切「按配置原样」 |

### 规则

| | |
|---|---|
| **规则页** | 独立「规则」页：总开关一键全关/全开，下面内置规则 / 秋风广告规则 / 自定义导入三类，卡外整类开关、点进详情逐项开关（屏蔽广告、屏蔽 QUIC、AI / 影音 / Google / Telegram / GitHub / TikTok / 推送分流）。规则全局生效，切换节点不用重设，开关改完立即热更新 |
| **秋风广告规则** | 独立卡带更新状态与手动更新；开 = 秋风替代内置广告，关 = 回内置；壳下载校验、每日自动更新、失败回退内置不断连；也可手动导入本地规则文件作后路，导入后暂停自动更新、点立即更新恢复 |
| **自定义路由** | 卡片式规则：域名 / IP / 应用 / 端口 / 网络匹配，动作胶囊 代理 / 直连 / 屏蔽点按切换，长按多选删除；可导入规则文件与规则集链接、可导出，排在内置规则之前，智能模式生效 |

### 状态与更新

| | |
|---|---|
| **状态** | 速度点阵均衡器（上下行点阵动画 + 本次流量）、首页活动连接 + 内存双卡（真实数据，点进活动页看应用图标与流量）、诊断日志、崩溃日志（摘要优先） |
| **应用内更新** | 每日自动检查新版，SHA-256 同哈希不弹窗不重下，弹窗看更新说明，下载带进度可取消，安装前校验包名 / 版本 / 签名；关于页可手动检查并直达官网 |

### 设置与系统

| | |
|---|---|
| **分应用范围** | 选哪些应用绕过代理，保存后自动重新连接立即生效，不用手动重启 |
| **TUN 设置** | 协议栈（gVisor / system / mixed）、MTU、严格路由、自动路由，默认最优，特殊网络才需要动 |
| **自动连接** | 一个开关：开机或打开应用时自动连上；保活引导（电池白名单 / 自启动） |
| **设置套件** | 语言（跟随系统 / 简体中文 / English / 日本語 / 한국어）、主题（跟随系统 / 浅色 / 深色，清爽 / 简洁两种风格，首次安装默认清爽）、全局色盘、权限页（全部声明权限的真实状态，一键全部开启）、设置引导、多款软件图标（桌面 / 通知 / 后台 / 系统设置统一生效，可自动跟随图标主题） |
| **多内核** | sing-box / mihomo / Concord 三核全内置，设置→内核胶囊单选切换、不用重启 APP，失败如实报错并记核心日志，可复制脱敏失败报告；支持导入自定义 `.pkpack` 内核包、多选删除、一键重置 |
| **系统集成** | 快捷设置磁贴、桌面小部件、通知只显示一行上下行速度 |

软件图标：信号猫与多款配色方案可选，轮播预览、点按应用，桌面、通知、后台任务与系统设置统一生效。

Windows 桌面版概念图与完整二开交接（架构、UI 规范、踩坑全表、验收清单）
见 [`docs/二开交接.md`](docs/二开交接.md)。

## 架构

```
Flutter UI（表现层，lib/main.dart）
    │ MethodChannel / EventChannel
原生 Java 业务层（App / Box / Store / Prefs / VpnSvc / SubParser / RuleSets / NodeDns / CrashLog）
    │ libbox CommandClient（状态 / 日志 / 分组 / 连接流）
内核进程（:kernel，一次只跑选中内核）
    ├─ 官方 sing-box libbox（v1.14.12，默认）
    ├─ mihomo c-shared 自建桥（v1.19.36，Clash YAML 直喂）
    └─ Concord（0.1.1，Rust，Clash YAML 直喂）
    │
Android VpnService TUN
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

内核：官方 sing-box **v1.14.12**（commit `68c269c0f816ab3740a29f8531ba544e56694506`）
自编 libbox AAR（arm64，Go 1.26.12、SagerNet gomobile、NDK 30）。
`libbox.aar` 29,082,903 B，SHA-256
`b814457dcaad193438bb3e5b848bc7775afc286cfd3832ce6733e7b452a4b217`，
体积大不进 git 历史，放 Release 附件。重编：checkout sing-box v1.14.12 后
`gomobile bind -target android/arm64 -androidapi 24 -javapkg=io.nekohasekai -libname=box`
带官方移动端构建标签（with_gvisor / with_quic / with_wireguard / with_utls /
with_naive_outbound / with_clash_api 等），目标 `./experimental/libbox`。

内置规则集（核心三集 + 服务集）取自 SagerNet 官方 rule-set 分支；
壳子后台下载新版替换，libbox 不下载规则集。

签名：发布包使用同一 debug 签名（keystore 不入仓）；签名丢失则无法覆盖升级，请妥善备份。

## 致谢与引用

### 真引用依赖（代码/数据直接使用）

- **sing-box / libbox 内核** — [@SagerNet](https://github.com/SagerNet)，
  https://github.com/SagerNet/sing-box ，GPL-3.0-or-later。
  本项目的代理内核就是官方 sing-box 的 libbox（v1.14.12 自行编译），
  图形壳为自写；因内核为 GPL，本项目整包同为 GPL-3.0。
- **mihomo 内核** — [@MetaCubeX](https://github.com/MetaCubeX)，
  https://github.com/MetaCubeX/mihomo ，GPL-3.0。
  内置第二内核（v1.19.36 自建 c-shared 桥，
  `tools/build-mihomo.sh`），设置→内核胶囊切换；
  geodata 取自 MetaCubeX/meta-rules-dat。
- **Concord 内核** — [@concord-net](https://github.com/concord-net)，
  https://github.com/concord-net/concord ，GPL-3.0-or-later。
  内置第三内核（0.1.1 自建，`tools/build-concord.sh`），
  设置→内核胶囊切换；也可导入自定义 `.pkpack` 内核包。
- **规则集数据** — [@SagerNet](https://github.com/SagerNet) 的
  [sing-geosite](https://github.com/SagerNet/sing-geosite) 与
  [sing-geoip](https://github.com/SagerNet/sing-geoip) rule-set 分支。
- **Flutter** — [@flutter](https://github.com/flutter)，
  https://github.com/flutter/flutter ，界面框架。
- **秋风广告规则（可选来源）** — [@TG-Twilight](https://github.com/TG-Twilight) 的 [AWAvenue-Ads-Rule](https://github.com/TG-Twilight/AWAvenue-Ads-Rule)，GPL-3.0；选「秋风」时壳下载其 sing-box JSON 规则集，失败回退内置。
- **gomobile 构建链** — SagerNet 的 gomobile/gobind 分支用于把
  sing-box 编译为 Android libbox AAR。

### 设计参考（仅借鉴结构思路，未复制代码）

- **FlClash** — 分组呈现与隐藏超时节点的判定逻辑参考。
- **NextBox** — 立项时调研过其功能取舍、规则集由壳下载的思路受其启发，未复制代码与界面。
- **Shadowrocket** — 早期布局结构参考。
- **Lumen / Keyo** — 作者自有应用的外观套件模板（语言/主题/色盘/权限页）。

以上参考项目均未复制其代码、图标与品牌；信号猫图标、界面与文案为本项目自有。

## 许可

**GPL-3.0**，全文见 [LICENSE](LICENSE)。作者 Su Wanqing，AI 辅助开发。
不含任何节点与凭据。
