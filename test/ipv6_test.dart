import 'dart:io';

import 'package:flutter_test/flutter_test.dart';

// IPv6 开关（只加这一个）：默认关=现状 TUN 只有 inet4；
// 关不分配 v6/不路由 v6/DNS reject AAAA 防泄漏；
// 开完整 IPv6。状态一处管理，保存已连接自动重连。
void main() {
  final store = File(
    'android/app/src/main/java/com/jamie/proxy/Store.java',
  ).readAsStringSync();
  final prefs = File(
    'android/app/src/main/java/com/jamie/proxy/Prefs.java',
  ).readAsStringSync();
  final main = File(
    'android/app/src/main/java/com/jamie/proxy/MainActivity.java',
  ).readAsStringSync();
  final dart = File('lib/main.dart').readAsStringSync();

  test('默认值关，与现状一致', () {
    expect(prefs, contains('getBoolean("tun_ipv6", false)'));
    expect(dart, contains("snap.boolOr('tunIpv6', false)"));
  });

  test('状态一处管理：快照读、保存写、重连生效', () {
    expect(main, contains('m.put("tunIpv6", Prefs.tunIpv6(this))'));
    expect(main, contains('call.<Boolean>argument("ipv6")'));
    expect(main, contains('applyReconnectChange()'));
    expect(dart, contains("'ipv6': _ipv6"));
  });

  test('运行副本一处变换，三模式都过', () {
    expect(store, contains('applyIpv6(root, Prefs.tunIpv6(c))'));
    expect(store, contains('static void applyIpv6(JSONObject root, boolean on)'));
  });

  test('关态：去 v6 地址/路由、AAAA reject、ipv4_only', () {
    expect(store, contains('if (v6 && !on) continue;'));
    expect(store, contains('rej.put("action", "reject")'));
    expect(store, contains('dns.put("strategy", "ipv4_only")'));
    expect(store, contains('sv.remove("inet6_range")'));
  });

  test('开态：TUN v6 地址、FakeIP inet6、摘 reject', () {
    expect(store, contains('fdfe:dcba:9876::1/126'));
    expect(store, contains('sv.put("inet6_range", "fc00::/18")'));
    expect(store, contains('if (on) continue; // 开态摘掉关态 reject'));
  });

  test('更新通道不依赖分流：代理入口规则+镜像兜底+重试', () {
    final update = File(
      'android/app/src/main/java/com/jamie/proxy/Update.java',
    ).readAsStringSync();
    expect(store, contains('更新通道不依赖分流模式'));
    // 自包名动态取：正式/测试版更新规则都只认自己
    expect(store, contains('c.getPackageName()'));
    expect(store, contains('.put("githubusercontent.com")'));
    expect(update, contains('https://gh-proxy.com/'));
    expect(update, contains('channels.add(m + LATEST_PAGE)'));
    expect(update, contains('channels.add(m + apkUrl)'));
    expect(dart, contains('await _manualCheckUpdate(context);'));
  });

  test('TUN 页开关行四语言文案', () {
    expect(dart, contains("'tunIpv6Sub'"));
    expect(dart, contains('关闭时只走 IPv4，防泄漏'));
    expect(dart, contains('Off: IPv4 only, no IPv6 leak'));
    expect(dart, contains('title: t(\'tunIpv6\')'));
  });
}
