import 'dart:io';

import 'package:flutter_test/flutter_test.dart';

// v0.65 TUN 交接回归：mihomo/Concord 切换后不能连外网。
// 根因类：VpnService 地址/DNS 与内核栈期望错位、托管
// selector default 在 YAML 路丢失、api 通误报 TUN 通。
void main() {
  String src(String f) =>
      File('android/app/src/main/java/com/jamie/proxy/$f').readAsStringSync();

  test('mihomo TUN 直调 sing_tun.New（v0.74 ClashH 口径）', () {
    final vpn = src('VpnSvc.java');
    // 直调绕 YAML parseTun 写死 198.18.0.1/30：
    // builder 172.19.0.1/30、DNS 下一址、MTU 1400。
    expect(vpn, contains('builder.addAddress("172.19.0.1", 30)'));
    expect(vpn, contains('builder.addDnsServer("172.19.0.2")'));
    expect(vpn, contains('.setMtu(1400)'));
    final yaml = src('MihomoYaml.java');
    expect(yaml, contains('tun:\\n  enable: false'));
    expect(yaml, contains('fake-ip-range: 198.18.0.1/16'));
    final bridge = File(
            'android/app/src/main/go/mihomo-bridge/main.go')
        .readAsStringSync();
    expect(bridge, contains('sing_tun.New(opts, tunnel.Tunnel)'));
    expect(bridge, contains('constant.TunGvisor'));
    expect(bridge, contains('MTU:                 1400'));
    expect(bridge, contains('EndpointIndependentNat: false'));
    expect(bridge, contains('172.19.0.1/30'));
    // protect 确认门闩：超时/代际不拨号
    expect(bridge, contains('protect gate timeout'));
    expect(bridge, contains('protect gate stale generation'));
    expect(bridge, contains('make(chan struct{}, 128)'));
  });

  test('mihomo DNS/sniffer 对照官方示例不缺项', () {
    final yaml = src('MihomoYaml.java');
    expect(yaml, isNot(contains('listen: 127.0.0.1:1053')));
    expect(yaml, contains('https://doh.pub/dns-query'));
    expect(yaml, contains('https://223.5.5.5/dns-query'));
    expect(yaml, contains('parse-pure-ip: true'));
    expect(yaml, contains('mode == 2 ? "redir-host" : "fake-ip"'));
    // dns 劫持在桥内直调参数，不在 YAML
    final bridge = File(
            'android/app/src/main/go/mihomo-bridge/main.go')
        .readAsStringSync();
    expect(bridge, contains('DNSMode:             "hijack"'));
    expect(bridge, contains('"tcp://any:53"'));
    expect(yaml, contains('find-process-mode: strict'));
    expect(yaml, contains('store-fake-ip: true'));
    expect(yaml, contains('override-destination: false'));
    expect(yaml, contains('TLS:'));
    expect(yaml, contains('respect-rules: false'));
    expect(yaml, isNot(contains('global-client-fingerprint:')));
    expect(yaml, contains('p.put("client-fingerprint", "chrome")'));
    // v1.01：nameserver-policy 国内 DoH、direct/
    // proxy-server 全 DoH，不回落 UDP DNS。
    expect(yaml, contains('nameserver-policy:'));
    expect(yaml, contains('direct-nameserver-follow-policy:'));
    expect(yaml, isNot(contains('dns-query#')));
    expect(yaml, isNot(contains('y.append("  fallback:')));
    expect(yaml, isNot(contains('GEOIP,private,DIRECT,no-resolve')));
    expect(yaml, contains('p.put("plugin-opts", opts)'));
    expect(yaml, contains('v2ray-http-upgrade'));
    final engine2 = src('MihomoEngine.java');
    expect(engine2, contains('scanDialErrors'));
    expect(engine2, contains('"dial"'));
    // smux 是映射不是布尔；udp 不硬开
    expect(yaml, contains('smux.put("enabled", true)'));
    expect(yaml, isNot(contains('p.put("smux", true)')));
    expect(yaml, contains('!"tcp".equals'));
    final engine = src('MihomoEngine.java');
    expect(engine, contains('"dns-verify"'));
    expect(engine, contains('"first-host"'));
  });

  test('Concord DNS 是接口下一址 172.19.0.2', () {
    final vpn = src('VpnSvc.java');
    expect(vpn, contains('builder.addDnsServer("172.19.0.2")'));
    final concord = src('ConcordEngine.java');
    expect(concord, contains('.put("172.19.0.1/30")'));
    expect(concord, contains('.put("172.19.0.2")'));
    expect(concord, isNot(contains('.put("198.18.0.2")')));
  });

  test('托管 default 选择不丢：记录+首位+启动应用', () {
    final yaml = src('MihomoYaml.java');
    expect(yaml, contains('r.selections.put(tag, def)'));
    expect(yaml, contains('mem.add(0, def)'));
    expect(yaml, contains('store-selected: false'));
    final engine = src('MihomoEngine.java');
    expect(engine, contains('applySelections'));
    expect(engine, contains('enc(entry)'));
    final concord = src('ConcordEngine.java');
    expect(concord, contains('defaultSelections'));
  });

  test('Concord timing 不直达 Flutter codec', () {
    final ledger = src('ConnectionLedger.java');
    expect(ledger, contains('codecSafe(o.opt(k))'));
    expect(ledger, contains('v instanceof JSONObject'));
    expect(ledger, contains('codecSafe(arr.opt(i))'));
    final main = src('MainActivity.java');
    expect(main, contains('ConnectionLedger.codecSafe(m)'));
    expect(main, contains('ConnectionLedger.codecSafe(apps)'));
  });

  test('api 通不误报 TUN 通：验直调真 fd', () {
    final engine = src('MihomoEngine.java');
    expect(engine, contains('verifyTun'));
    expect(engine, contains('MihomoNative.tunFd()'));
    expect(engine, contains('"tun-verify"'));
    expect(engine, contains('direct=true'));
    expect(src('VpnSvc.java'), contains('"tun-establish"'));
  });

  test('mihomo 流量首轮基线与 DNS 验证口径', () {
    final engine = src('MihomoEngine.java');
    // 首轮只建基线不算速度，日志带 B/s 单位与 dt
    expect(engine, contains('firstPoll = true'));
    expect(engine, contains('upBps='));
    expect(engine, contains('dtMs='));
    // dns 验证：yaml 国内 DoH + 直调 TUN 真 fd
    expect(engine, contains('verifyDns(c, yaml)'));
    expect(engine, contains('directDoh=true'));
    expect(engine, contains('policyCn='));
    expect(engine, isNot(contains('no dns section')));
    // FakeIP 看域名映射，destinationIP 是真实 IP
    expect(engine, contains('fakeIpMapped=true'));
    expect(engine, contains('internalDns'));
  });
  test('mihomo 出站 protect 钩子注入（CMFA 同路）', () {
    // 旧版只靠自身包名排除，:kernel 出站被取消
    // （dial context canceled、DoH 全死）。上游
    // DefaultSocketHook 必须注入 VpnService.protect。
    final bridge = File(
            'android/app/src/main/go/mihomo-bridge/main.go')
        .readAsStringSync();
    expect(bridge, contains('dialer.DefaultSocketHook'));
    expect(bridge, contains('prowl_mihomo_set_protect'));
    final jni = File(
            'android/app/src/main/go/mihomo-bridge/jni.c')
        .readAsStringSync();
    expect(jni, contains('prowl_mihomo_set_protect(protect_cb)'));
    expect(jni, contains('"onProtect"'));
    expect(src('VpnSvc.java'),
        contains('MihomoNative.host = fd -> protect(fd)'));
    expect(src('MihomoEngine.java'), contains('"protect"'));
    // dial 日志节点域名脱敏
    expect(src('MihomoEngine.java'), contains('<node>'));
  });

  test('mihomo UDP/QUIC 出站不进黑洞', () {
    final yaml = src('MihomoYaml.java');
    // vless UDP 默认 xudp，裸中继 Xray 系不认
    expect(yaml, contains('p.put("packet-encoding", "xudp")'));
    // v0.74 已验证口径：ein false + gVisor 在桥内直调
    expect(yaml, isNot(contains('endpoint-independent-nat: true')));
    expect(yaml, isNot(contains('stack = "mips"')));
    final engine = src('MihomoEngine.java');
    expect(engine, contains('"udp-dial"'));
    expect(engine, contains('"conn-closed"'));
    expect(engine, contains('no-reply'));
  });
}
