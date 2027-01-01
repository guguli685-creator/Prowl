import 'dart:io';

import 'package:flutter_test/flutter_test.dart';

// 智能模式分流类修复 + 测速口径对齐 FlClash：
// 国内域名直连、国内 IP 仅无域名直连、其余 final 代理；
// 自定义规则优先于服务预置；测速 gstatic/并发16/超时8s/单次。
void main() {
  final store = File('android/app/src/main/java/com/jamie/proxy/Store.java')
      .readAsStringSync();
  final box = File('android/app/src/main/java/com/jamie/proxy/Box.java')
      .readAsStringSync();
  final prefs = File('android/app/src/main/java/com/jamie/proxy/Prefs.java')
      .readAsStringSync();

  test('绕过大陆拆分：geosite 直连，geoip 仅无域名直连', () {
    expect(store, contains('bypassCnRules()'));
    expect(store, contains('site.put("rule_set", "geosite-cn")'));
    expect(
      store,
      contains('subs.put(new JSONObject().put("rule_set", "geoip-cn"))'),
    );
    expect(store, contains('noDomain.put("domain_regex", ".+")'));
    expect(store, contains('noDomain.put("invert", true)'));
    // 旧合并规则不许回来：geosite+geoip 同一条无条件直连
    expect(store, isNot(contains('.put("geosite-cn").put("geoip-cn")')));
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
    expect(prefs, contains('return "https://www.gstatic.com/generate_204"'));
    expect(box, contains('final int window = large ? 6 : 16;'));
    expect(box, contains('final long nodeWaitMs = 8000;'));
    expect(box, isNot(contains('关键节点二次取样取低')));
    expect(box, isNot(contains('失败/超时重试一次')));
  });

  test('模式最高且切换不弹窗：智能国内直连基线', () {
    expect(store, contains('智能国内直连是内置基线'));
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

  // 矩阵：智能国内域名/国外域名/国内纯IP/国外纯IP/内网、
  // 全局国内、直连国外、总开关关时智能基线仍在。
  // 三核同逻辑：sing-box 走 Store，mihomo/Concord 共用 MihomoYaml。
  test('矩阵 sing-box：智能基线/全局全代理/直连全直连', () {
    // 智能：国内域名 geosite 直连，geoip 仅无域名纯 IP，
    // 国外域名/国外纯 IP 落 final 代理，内网直连
    expect(store, contains('priv.put("ip_is_private", true)'));
    expect(store, contains('normalizeCnDirectRules(route)'));
    expect(store, contains('unconditionalGeoIp'));
    // 全局：清分流规则 + 摘国内本地 DNS，final 入口组
    expect(store, contains('stripCnLocalDns(root)'));
    expect(store, contains('全局全部代理'));
    // 直连：final direct + 本地真实 DNS
    expect(store, contains('route.put("final", "direct")'));
    expect(store, contains('forceDirectDns(root)'));
    expect(store, contains('dns.put("final", "local")'));
    // 总开关关：基线保留注入
    expect(store, contains('智能国内'));
    expect(store, contains('boolean cnDirect'));
    // 开关已删：旧偏好不再读
    expect(prefs, isNot(contains('bypass_cn')));
    expect(prefs, isNot(contains('bypassCn')));
  });

  test('矩阵 mihomo/Concord：GEOIP 纯IP兜底，全局无直连规则', () {
    final yaml = File(
      'android/app/src/main/java/com/jamie/proxy/MihomoYaml.java',
    ).readAsStringSync();
    final vpn = File('android/app/src/main/java/com/jamie/proxy/VpnSvc.java')
        .readAsStringSync();
    // Concord 与 mihomo 共用同一编译器入口生成 YAML
    expect(
      'ConfigCompiler.compileYaml('.allMatches(vpn).length,
      greaterThanOrEqualTo(2),
    );
    // 智能：国内域名直连，GEOIP cn 只兜底纯 IP（no-resolve），
    // 国外域名解析到国内 CDN 不误判；内网直连
    expect(yaml, contains('"GEOSITE,cn,DIRECT"'));
    expect(yaml, contains('"GEOIP,cn,DIRECT,no-resolve"'));
    expect(yaml, isNot(contains('"GEOIP,cn,DIRECT"')));
    // 内网 CIDR+no-resolve，不触发国外域名真实解析
    expect(yaml, contains('"IP-CIDR,192.168.0.0/16,DIRECT,no-resolve"'));
    expect(yaml, isNot(contains('"GEOIP,private,DIRECT"')));
    // 基线在总开关块之外：总开关关仍在
    final masterAt = yaml.indexOf('Prefs.rulesMaster(c)');
    final cnAt = yaml.indexOf('"GEOSITE,cn,DIRECT"');
    expect(cnAt, greaterThan(masterAt));
    // 全局/直连模式字段最高，MATCH 对应入口/DIRECT
    expect(yaml, contains('mode == 1 ? "global"'));
    expect(yaml, contains('mode == 2 ? "direct" : "rule"'));
    expect(yaml, contains('mode == 2 ? "DIRECT" : entry'));
    // 连通性直连与 cn filter 只在智能
    expect(yaml, contains('连通性检测直连只在智能模式'));
    expect(yaml, contains("y.append(\"    - 'geosite:cn'\\n\")"));
  });

  test('规则集内置兜底+每日更新链', () {
    final rs = File('android/app/src/main/java/com/jamie/proxy/RuleSets.java')
        .readAsStringSync();
    expect(rs, contains('BUNDLED.put("geosite-cn.srs"'));
    expect(rs, contains('BUNDLED.put("geoip-cn.srs"'));
    expect(rs, contains('DEFAULT_INTERVAL_MS = 24L * 3600 * 1000'));
    expect(
      File('android/app/src/main/assets/rulesets/geosite-cn.srs').existsSync(),
      isTrue,
    );
    expect(
      File('android/app/src/main/assets/rulesets/geoip-cn.srs').existsSync(),
      isTrue,
    );
  });

  test('v1.04 基线优先于广告/自定义，.cn 整类直连，国内 DoH', () {
    expect(store, contains('promoteSmartBaseline(root)'));
    expect(store, contains('基线优先'));
    expect(store, contains('cnDnsServer.put("server", "223.5.5.5")'));
    expect(store, contains('new JSONArray().put(".cn")'));
    final yaml = File(
      'android/app/src/main/java/com/jamie/proxy/MihomoYaml.java',
    ).readAsStringSync();
    expect(yaml, contains('"DOMAIN-SUFFIX,cn,DIRECT"'));
    expect(
      yaml.indexOf('"GEOSITE,cn,DIRECT"'),
      lessThan(yaml.indexOf('"GEOSITE,category-ads-all,REJECT"')),
    );
    final core = File(
      'android/app/src/main/java/com/jamie/proxy/CompilerCore.java',
    ).readAsStringSync();
    expect(core, contains('baseline-after-ads'));
    expect(core, contains('yaml-baseline-after-ads'));
  });

  test('v1.05 同订阅导入副本编号，改名只改一份', () {
    expect(store, contains('mergeDuplicatesOnce'));
    expect(store, contains('uniqueConfigName'));
    expect(store, contains('base + "（" + i + "）"'));
    expect(store, contains('同订阅链接/同内容再次导入 = 有意副本'));
    expect(store, isNot(contains('sameUrl || sameContent')));
    expect(store, contains('只合并同 ID 真重复'));
    expect(store, contains('改名只改一份'));
    expect(store, contains('UUID.randomUUID'));
  });

  test('v1.04 假状态：desired 不冒充已连接，自动连接关不恢复', () {
    final dart = File('lib/main.dart').readAsStringSync();
    expect(dart, contains('bool get on => state == 1 || state == 2;'));
    final main = File(
      'android/app/src/main/java/com/jamie/proxy/MainActivity.java',
    ).readAsStringSync();
    expect(main, contains('fake-state'));
    expect(main, contains('vpn-dead auto-connect-off'));
  });

  test('v1.05 剪贴板同链接自动复制，异链接弹窗确认', () {
    final dart = File('lib/main.dart').readAsStringSync();
    expect(dart, contains('clipFoundTitle'));
    expect(dart, contains('同链接已有配置：不弹窗，直接导入副本'));
    expect(dart, contains('无配置/异链接：弹窗确认'));
    expect(dart, contains('markClipboardAutoHandled'));
    expect(dart, contains('https://qm.qq.com/q/rJ9e04g0WO'));
    expect(dart, contains("'qqGroup': ['QQ 群聊'"));
  });

  test('v1.05 苹果分组表单统一，订阅链接脱敏复制，MTU 校验', () {
    final dart = File('lib/main.dart').readAsStringSync();
    expect(dart, contains('_appleFormCard'));
    expect(dart, contains('_appleFieldRow'));
    expect(dart, contains('obscureText: !_urlVisible'));
    expect(dart, contains('Icons.content_copy'));
    expect(dart, contains("ClipboardData(text: _url.text.trim())"));
    expect(dart, contains('mtu < 576 || mtu > 65535'));
    expect(dart, contains("'576–65535'"));
    expect(dart, contains('苹果设置行式：左标签右数值'));
    expect(dart, isNot(contains("helper: '576-65535'")));
    expect(dart, contains('https://qm.qq.com/q/rJ9e04g0WO'));
  });

  test('v1.04 清数据真空：配置只存应用内，禁云备份复活', () {
    final manifest = File('android/app/src/main/AndroidManifest.xml')
        .readAsStringSync();
    expect(manifest, contains('android:allowBackup="false"'));
    expect(store, contains('new File(c.getFilesDir(), "configs")'));
    expect(store, isNot(contains('getExternalFilesDir')));
  });
}
