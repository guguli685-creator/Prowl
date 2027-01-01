import 'dart:io';

import 'package:flutter_test/flutter_test.dart';

void main() {
  final base = 'android/app/src/main/java/com/jamie/proxy';
  String read(String f) => File('$base/$f').readAsStringSync();

  test('DnsLedger 账本上限与记录形', () {
    final src = read('DnsLedger.java');
    expect(src, contains('MAX = 200'));
    expect(src, contains('"internalDns", true'));
    expect(src, contains('"dns-"'));
    expect(src, contains('dnsType'));
    expect(src, contains('dnsResult'));
    expect(src, contains('dnsEngine'));
  });

  test('三核采集接线', () {
    expect(read('MihomoEngine.java'), contains('/logs?level=info'));
    expect(read('MihomoEngine.java'), contains('DnsLedger.ingest("mihomo"'));
    expect(read('ConcordEngine.java'), contains('"log.watch"'));
    expect(read('ConcordEngine.java'), contains('DnsLedger.ingest("concord"'));
    expect(read('Box.java'), contains('DnsLedger.ingest("sing-box"'));
    expect(read('KernelBridgeService.java'), contains('DnsLedger.snapshot()'));
  });

  test('活动页连接/DNS 胶囊页签', () {
    final dart = File('lib/main.dart').readAsStringSync();
    expect(dart, contains("'DNS \${dns.length}'"));
    expect(dart, contains('_keepActivityTab'));
    expect(dart, contains("t('noDns')"));
  });
}
