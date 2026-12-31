import 'dart:io';

import 'package:flutter_test/flutter_test.dart';

// 智能模式分流类修复 + 测速口径对齐 FlClash：
// 国内域名直连、国内 IP 仅无域名直连、其余 final 代理；
// 自定义规则优先于服务预置；测速 gstatic/并发16/超时8s/单次。
void main() {
  final store = File(
    'android/app/src/main/java/com/jamie/proxy/Store.java',
  ).readAsStringSync();
  final box = File(
    'android/app/src/main/java/com/jamie/proxy/Box.java',
  ).readAsStringSync();
  final prefs = File(
    'android/app/src/main/java/com/jamie/proxy/Prefs.java',
  ).readAsStringSync();

  test('绕过大陆拆分：geosite 直连，geoip 仅无域名直连', () {
    expect(store, contains('bypassCnRules()'));
    expect(store, contains('site.put("rule_set", "geosite-cn")'));
    expect(store, contains('subs.put(new JSONObject().put("rule_set", "geoip-cn"))'));
    expect(store, contains('noDomain.put("domain_regex", ".+")'));
    expect(store, contains('noDomain.put("invert", true)'));
    // 旧合并规则不许回来：geosite+geoip 同一条无条件直连
    expect(
      store,
      isNot(contains('.put("geosite-cn").put("geoip-cn")')),
    );
  });

  test('智能 final 兜底代理入口，自定义覆写在其后', () {
    expect(store, contains('ensureSmartFinal(root)'));
    final ensureAt = store.lastIndexOf('ensureSmartFinal(root)');
    final overrideAt = store.indexOf('applyCustomOverride(c, root);', ensureAt);
    expect(overrideAt, greaterThan(ensureAt));
  });

  test('服务预置排自定义规则之后', () {
    expect(store, contains('r.optBoolean("_prowl_custom")'));
    expect(store, contains('服务预置排自定义规则之后'));
  });

  test('入口订阅默认直连且用户未选过时改非直连成员', () {
    expect(store, contains('入口组订阅默认直连'));
    expect(store, contains('leafIsDirect(outs, entryTagOut)'));
  });

  test('测速与 FlClash 同口径：gstatic/并发16/超时8s/单次', () {
    expect(
      prefs,
      contains('return "https://www.gstatic.com/generate_204"'),
    );
    expect(box, contains('final int window = large ? 6 : 16;'));
    expect(box, contains('final long nodeWaitMs = 8000;'));
    expect(box, isNot(contains('关键节点二次取样取低')));
    expect(box, isNot(contains('失败/超时重试一次')));
  });

  test('模式最高且切换不弹窗：智能国内直连恒定', () {
    expect(store, contains('模式最高：智能国内直连恒定'));
    final main = File(
      'android/app/src/main/java/com/jamie/proxy/MainActivity.java',
    ).readAsStringSync();
    final at = main.indexOf('case "setMode":');
    final seg = main.substring(at, at + 220);
    expect(seg, contains('Prefs.setMode'));
    expect(seg, isNot(contains('Toast')));
    expect(seg, isNot(contains('Dialog')));
  });

  test('DNS 与路由同序：服务集 FakeIP 在 cn 本地解析之前', () {
    // 官方 sing-box 直喂商店能下、托管卡：重叠主机先被
    // cn->local 解析成真实国内 IP 再被服务集判代理。
    expect(store, contains('DNS 与路由同序'));
    expect(store, contains('serviceTags'));
    expect(store, contains('svcDns.put("rule_set", serviceTags)'));
    // connectivitycheck DNS 只限 A，AAAA 交回 reject
    expect(store, contains('只限 A：AAAA 交回'));
  });
}
