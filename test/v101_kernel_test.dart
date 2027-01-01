import 'dart:io';

import 'package:flutter_test/flutter_test.dart';

// v1.01：三核互切状态机、mihomo/Concord DNS/UDP、
// 转换完整性、脱敏报告、SHA-256 更新判定。
void main() {
  String src(String f) =>
      File('android/app/src/main/java/com/jamie/proxy/$f')
          .readAsStringSync();
  final yaml = src('MihomoYaml.java');
  final client = src('KernelClient.java');
  final update = src('Update.java');
  final sub = src('SubUpdateReceiver.java');

  test('切核状态机：旧pid死透才启动，新pid回推确认', () {
    expect(client, contains('switchOldPids'));
    expect(client, contains('oldAlive && elapsed < 6000'));
    expect(client, contains('acked && Box.state == Box.STARTED'));
    expect(client, contains('switchAttempts >= 3'));
    expect(client, contains('"switch", "timeout"'));
    expect(client, contains('gen != switchGen'));
    // 固定900ms盲发不许回来
    expect(client, isNot(contains('}, 900);')));
    // 切核中点连接排队
    expect(src('MainActivity.java'), contains('queued-switching'));
    expect(src('MainActivity.java'), contains('KernelClient.isSwitching()'));
    // 选中节点跨进程保留
    expect(src('Prefs.java'), contains('saveGroupSelected'));
    expect(client, contains('新进程空选择不许清掉'));
    expect(src('VpnSvc.java'), contains('loadGroupSelected'));
    // 桥回推 pid/engine 代际证据
    expect(src('KernelBridgeService.java'), contains('s.put("pid"'));
  });

  test('DNS分工：policy国内DoH，direct/proxy-server全DoH', () {
    // geosite: 前缀套逗号后每一项，+.cn 混入会被当
    // geosite 列表名致 mihomo/Concord 启动失败（v1.08
    // 真机），必须独立成键，校验器同拦。
    expect(yaml, contains("'geosite:cn,private':"));
    expect(yaml, contains("'+.cn':"));
    expect(yaml, isNot(contains('geosite:cn,private,+')));
    expect(src('CompilerCore.java'),
        contains('yaml-geosite-wildcard-mixed'));
    expect(yaml, contains('direct-nameserver:\\n'));
    expect(yaml, contains('proxy-server-nameserver:\\n'));
    expect(yaml, contains('https://223.5.5.5/dns-query'));
    // direct 不许纯UDP回落
    expect(yaml, isNot(contains(
        'direct-nameserver:\\n    - 223.5.5.5')));
    expect(yaml, contains('direct-nameserver-follow-policy:'));
    // GeoIP cn 只兜底纯IP，内网CIDR no-resolve
    expect(yaml, contains('"GEOIP,cn,DIRECT,no-resolve"'));
    expect(yaml, isNot(contains('"GEOIP,cn,DIRECT"')));
    expect(yaml, contains('"IP-CIDR,10.0.0.0/8,DIRECT,no-resolve"'));
  });

  test('QUIC：节点全不支持UDP时拒绝促TCP回退', () {
    expect(yaml, contains('r.udpNodes == 0'));
    expect(yaml, contains(
        '"AND,((NETWORK,UDP),(DST-PORT,443)),REJECT"'));
    expect(yaml, contains('mode != 2'));
  });

  test('转换完整性：协议字段与组剪枝默认不落DIRECT', () {
    for (final f in [
      'packet-encoding',
      'global-padding',
      'udp-over-tcp',
      'ports',
      'hop-interval',
      'udp-relay-mode',
      'reduce-rtt',
      'idle-session-check-interval',
      'socks5',
      'hysteria',
      'h2-opts',
      'validGroups',
      '首个非 DIRECT/REJECT 成员',
    ]) {
      expect(yaml, contains(f), reason: f);
    }
    final parser = src('SubParser.java');
    for (final f in [
      'case "wireguard"',
      'case "socks5"',
      'case "http"',
      'case "hysteria"',
      'dialer-proxy',
      'h2-opts.host',
    ]) {
      expect(parser, contains(f), reason: f);
    }
    // Concord 自排除防回环与 mihomo 同口径
    expect(src('VpnSvc.java'), contains('selfExcluded='));
  });

  test('脱敏报告：聚合无订阅/UUID/节点地址', () {
    final report = src('FailureReport.java');
    expect(report, contains('oldPackageInstalled='));
    expect(report, contains('protocolTypes='));
    expect(report, contains('errorAgg='));
    expect(report, contains('<uuid>'));
    expect(report, contains('<url>'));
    expect(src('MainActivity.java'),
        contains('copyFailureReport'));
    // 核心日志不记目标host/dest清单
    final engine = src('MihomoEngine.java');
    expect(engine, isNot(contains('" host="')));
    expect(engine, contains('ruleClass='));
  });

  test('SHA-256更新：同哈希不弹，异哈希弹，缺失回退版本', () {
    expect(update, contains('static String decide('));
    expect(update, contains(
        'remoteDigest.equalsIgnoreCase(installedHash)'));
    expect(update, contains('return "latest";'));
    expect(update, contains(
        'remoteDigest.equalsIgnoreCase(\n                    downloadedHash)'));
    expect(update, contains('return "ready";'));
    expect(update, contains(
        'return cmp > 0 ? "available" : "latest";'));
    expect(update, contains('installedHash(c)'));
    expect(update, contains('same-hash no redownload'));
  });

  test('订阅同哈希不重载：只更新检查时间', () {
    expect(sub, contains('sameContent(existing, content)'));
    final sameAt = sub.indexOf('sameContent(existing, content)');
    final checkAt = sub.indexOf('checkConfigSync', sameAt);
    final writeAt = sub.indexOf('writeContent', sameAt);
    final reloadAt = sub.indexOf('ACTION_RELOAD', sameAt);
    expect(checkAt, greaterThan(sameAt));
    expect(writeAt, greaterThan(checkAt));
    expect(reloadAt, greaterThan(writeAt));
    expect(sub, contains('return UNCHANGED;'));
    expect(sub, contains('跳过重载'));
  });
}
