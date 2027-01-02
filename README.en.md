<div align="center">

<img src="docs/icon.svg" width="144" alt="Prowl signal-cat icon">

# Prowl

**A clean proxy client · the signal guardian cat**

No ads, no analytics, no accounts, no bundled nodes. Hard things are
never left to the user: default rules work out of the box — paste a
subscription link, flip the switch, done. Those who want control get a
plain-language rules page.

[中文](README.md) | [English](README.en.md)

![Version](https://img.shields.io/badge/version-v1.24-E91E63)
![License](https://img.shields.io/badge/license-GPL--3.0-blue)
![Platform](https://img.shields.io/badge/platform-Android%20arm64-3DDC84)
![Kernel](https://img.shields.io/badge/kernel-sing--box%20%2B%20mihomo%20%2B%20Concord-16283C)

</div>

## Download

<table width="100%">
<tr><th align="left">Platform</th><th align="left">Direct link</th></tr>
<tr><td>Android arm64</td><td><a href="https://github.com/guguli685-creator/Prowl/releases/download/v1.24/Prowl-v1.24.apk">Prowl-v1.24.apk</a></td></tr>
</table>

> v1.24 installs over v1.22 and keeps data. ⚠️ Since v1.00 the package is `com.jamie.prowl`, alongside the older app (`com.jamie.proxy`) with no automatic data migration; older users must re-import configs and grant VPN permission again.

Website: [guguli685-creator.github.io/Prowl](https://guguli685-creator.github.io/Prowl/) · md5 `220f38be330f8f000ab476090f99453e`

### What's new in v1.24 (v1.03–v1.24)

- Configs no longer vanish: imports are persisted with backup on success and read back after the system kills the app or you swipe it away; uninstall / clear-data deletes cleanly
- Smart-mode mainland-direct baseline now runs before ad / custom rules: mainland domains and `.cn` go direct with mainland DoH, foreign traffic still goes through your node
- Re-importing the same subscription creates copies (1) (2) instead of being blocked; multi-select is independent per copy
- Fake-connected state fixed: if the VPN is really down and auto-connect is off, reopening shows disconnected
- Clipboard subscription detection asks first instead of importing silently
- QQ group link in About, tap to join
- Forms unified to Apple-style grouped cards; subscription link masked by default with view / copy
- Activity bubble tags at a glance: mainland `Bypassed`, foreign `Proxied`, exit `direct`
- Tap the current config for a bottom sheet to switch or import — no page jump, three import rows shown directly
- Activity filters collapsed into one menu, sharing the same source as the active counts
- Fixed mihomo / Concord startup fallback: `.cn` is no longer written into the geosite list in smart-mode DNS; three-core switching works again
- Config sheet layout unified, per-row edit pencil and long-press multi-select delete; import moved into a top-bar overflow floating menu
- Activity search and filter collapsed into title-bar icons; All no longer repeats the count
- Activity DNS tab collects real DNS query records
- Config sheet height fixed at a moderate proportion, no longer full screen; extra cards scroll inside
- Multi-select highlight fills the whole row, check circle sized in proportion to the row corner, unified across the app
- Fixed multi-select double-state ghosting: check and empty circles switch instantly, bottom bar slides without fading
- Blue round quick switch now shows in both Fresh and Simple styles, show / hide in Settings → Appearance

minSdk 29 · Android arm64 · by Su Wanqing

Telegram backup channel: [t.me/ProwlSuWanqing](https://t.me/ProwlSuWanqing) — grab releases there when GitHub is unreachable.

## Quick start

First launch opens the setup guide and requests the needed permissions. Paste a subscription link, flip the connect switch — that's it. Nodes,
groups and rules are handled automatically; tap a group on Home to switch
nodes, open the Rules tab to tune routing. No sing-box config knowledge needed.

## Features

### Connection & nodes

| | |
|---|---|
| **Import** | File / clipboard / link / one-tap deep links (clash://, prowl://, sing-box://, with a confirmation dialog — never silent); sing-box JSON, Base64 node strings, Clash YAML (including proxy-providers and rule-providers, shell-cached and refreshed by interval); unsupported nodes (e.g. XHTTP) are counted and reported, never silently dropped |
| **Subscriptions** | Auto-update, dedupe on update, remaining / used / total traffic and expiry date (userinfo header first, info-node text as fallback, never fabricated) |
| **Group auto-recognition** | Every config groups nodes differently, so groups are recognized by structure (selector / urltest / select / url-test / fallback / load-balance / relay). Names, order, members and defaults come from the config itself — no per-provider adaptation. Pure-node configs get a template group. Home is a group list; tap a group to open a bottom sheet with its members |
| **Modes** | Smart / Global / Direct only. Smart uses a built-in template: mainland-China traffic goes direct, ad blocking, AI / YouTube / Google / Telegram / GitHub / TikTok service routing, bundled rule-sets with background updates |
| **Latency** | TCP latency when disconnected, proxy latency when connected, labelled separately; sort by latency, hide timed-out nodes, auto-select picks the lowest, one auto-test switch |
| **Pinned favorites** | Long-press a node to pin it to the very top — latency sorting and hide-timeout never move it; unpin from the same menu; remembered per config |
| **Managed generation** | By default only nodes and groups are taken from a subscription; rules / DNS / rule-sets are generated by the client. Hand-written configs can switch to "as-is" deep in the editor |

### Rules

| | |
|---|---|
| **Rules page** | A dedicated Rules tab: one master switch, then Built-in / AWAvenue ads / Custom import categories, each with a whole-category switch outside and per-rule switches inside (ad blocking, block QUIC, AI / streaming / Google / Telegram / GitHub / TikTok / push routing). Rules apply globally across nodes and hot-reload on toggle |
| **AWAvenue ads rule** | Its own card with update status and manual update; on = AWAvenue replaces built-in ad blocking, off = back to built-in; the shell downloads and validates it daily, falling back to built-in on failure without dropping the connection; a local rule file can also be imported manually as a fallback, pausing auto-update until manual update resumes it |
| **Custom routing** | Card rules matching domain / IP / app / port / network, with a Proxy / Direct / Block action capsule; long-press multi-select; import rule files and rule-set links, export your rules. Runs before built-in rules, Smart mode only |

### Status & updates

| | |
|---|---|
| **Status** | Dot-matrix speed equalizer (up/down + session traffic), home active-connections + memory cards with real numbers, tap through to connections with app icons, diagnostic log, crash log (summary first) |
| **In-app updates** | Daily check for new versions (same SHA-256 = no prompt, no re-download), release-notes dialog, cancellable download with progress, package / version / signature verified before install; manual check and website link in About |

### Settings & system

| | |
|---|---|
| **Per-app scope** | Choose which apps bypass the proxy; saving reconnects automatically so it applies immediately |
| **TUN settings** | Stack (gVisor / system / mixed), MTU, strict route, auto route — optimal by default, there for special networks |
| **Auto-connect** | One switch: connect on boot or when opening the app; keep-alive guide (battery whitelist / auto-start) |
| **Settings suite** | Language (system / 简体中文 / English / 日本語 / 한국어), theme (system / light / dark, Fresh / Minimal styles, Fresh by default on first install), global palette, permissions page with real states and one-tap enable-all, setup guide, multiple app icons applied consistently across launcher / notifications / recents / system settings, with optional icon-theme following |
| **Multi-kernel** | sing-box / mihomo / Concord built in, single-select in Settings → Kernel without restarting the app, honest failure reporting with a core log and copyable sanitized report; custom `.pkpack` kernel import, multi-select delete, one-tap reset |
| **System** | Quick-settings tile, home-screen widget, notification shows one line of up/down speed |

App icons: the signal cat plus several color schemes, previewed in a carousel and applied on tap, consistently across launcher, notifications, recents and system settings.

Windows desktop concept renders and the full fork handoff (architecture,
UI spec, pitfalls, acceptance checklist) live in
[`docs/二开交接.md`](docs/二开交接.md).

## Architecture

```
Flutter UI (presentation, lib/main.dart)
    │ MethodChannel / EventChannel
Native Java layer (App / Box / Store / Prefs / VpnSvc / SubParser / RuleSets / NodeDns / CrashLog)
    │ libbox CommandClient (status / log / groups / connection streams)
Kernel process (:kernel, only the selected kernel runs)
    ├─ Official sing-box libbox (v1.14.12, default)
    ├─ mihomo c-shared bridge (v1.19.36, Clash YAML direct-feed)
    └─ Concord (0.1.1, Rust, Clash YAML direct-feed)
    │
Android VpnService TUN
```

The UI never touches the kernel directly; configs live in
`filesDir/configs/*.json`, preferences in SharedPreferences.

## Build

Single version source: `version: X.Y.Z+CODE` in `pubspec.yaml`.

```bash
# Put the Release asset libbox.aar at android/app/libs/libbox.aar
# Put the bundled .srs rule-sets in android/app/src/main/assets/rulesets/
flutter build apk --release --target-platform android-arm64
```

Without a Gradle daemon, `./build.sh` builds manually (flutter assemble +
`tools/fetch_deps.py` + aapt2 / javac / d8 / zipalign / apksigner).

Kernel: official sing-box **v1.14.12**
(commit `68c269c0f816ab3740a29f8531ba544e56694506`), self-built libbox AAR
(arm64, Go 1.26.12, SagerNet gomobile, NDK 30). `libbox.aar` is
29,082,903 B, SHA-256
`b814457dcaad193438bb3e5b848bc7775afc286cfd3832ce6733e7b452a4b217`;
it ships as a Release asset, not in git history. To rebuild: check out
sing-box v1.14.12 and run
`gomobile bind -target android/arm64 -androidapi 24 -javapkg=io.nekohasekai -libname=box`
with the official mobile build tags (with_gvisor / with_quic /
with_wireguard / with_utls / with_naive_outbound / with_clash_api),
targeting `./experimental/libbox`.

Bundled rule-sets (core + services) come from SagerNet's official
rule-set branches; the shell downloads updates in the background,
libbox never downloads rule-sets.

Signing: release builds use the same debug signing key (keystore not in the repo); losing it means no upgrade installs, so keep it backed up.

## Credits

### Direct dependencies (code/data actually used)

- **sing-box / libbox kernel** — [@SagerNet](https://github.com/SagerNet),
  https://github.com/SagerNet/sing-box , GPL-3.0-or-later. The proxy
  kernel is the official sing-box libbox (v1.14.12, self-built); the
  shell is original. Because the kernel is GPL, this project is GPL-3.0.
- **mihomo kernel** — [@MetaCubeX](https://github.com/MetaCubeX),
  https://github.com/MetaCubeX/mihomo , GPL-3.0. Second built-in
  kernel (v1.19.36, self-built c-shared bridge,
  `tools/build-mihomo.sh`); geodata from MetaCubeX/meta-rules-dat.
- **Concord kernel** — [@concord-net](https://github.com/concord-net),
  https://github.com/concord-net/concord , GPL-3.0-or-later. Third
  built-in kernel (0.1.1, self-built, `tools/build-concord.sh`).
  Switch kernels in Settings → Kernel; custom `.pkpack` kernel
  packages can also be imported.
- **Rule-set data** — [@SagerNet](https://github.com/SagerNet)'s
  [sing-geosite](https://github.com/SagerNet/sing-geosite) and
  [sing-geoip](https://github.com/SagerNet/sing-geoip) rule-set branches.
- **Flutter** — [@flutter](https://github.com/flutter),
  https://github.com/flutter/flutter , UI framework.
- **AWAvenue ads rule (optional source)** — [@TG-Twilight](https://github.com/TG-Twilight)'s [AWAvenue-Ads-Rule](https://github.com/TG-Twilight/AWAvenue-Ads-Rule), GPL-3.0; when selected, the shell downloads its sing-box JSON rule-set and falls back to the built-in set on failure.
- **gomobile toolchain** — SagerNet's gomobile/gobind fork builds the
  Android libbox AAR.

### Design references (structure ideas only, no code copied)

- **FlClash** — group presentation and hide-timeout logic.
- **NextBox** — feature trade-offs researched at kickoff; the
  shell-downloads-rule-sets idea was inspired by it. No code or UI copied.
- **Shadowrocket** — early layout structure.
- **Lumen / Keyo** — the author's own appearance-suite template
  (language / theme / palette / permissions).

No code, icons or branding were copied from these projects; the
signal-cat icon, UI and copy are original to Prowl.

## License

**GPL-3.0**, see [LICENSE](LICENSE). By Su Wanqing, AI-assisted.
Contains no nodes or credentials.
