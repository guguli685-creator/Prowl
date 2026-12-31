import 'dart:io';
import 'package:flutter_test/flutter_test.dart';

void main() {
  test('TUN 默认 mixed 栈 + 内核日志 warn（吞吐默认）', () {
    final prefs = File(
            'android/app/src/main/java/com/jamie/proxy/Prefs.java')
        .readAsStringSync();
    expect(prefs, contains('getString("tun_stack", "mixed")'));
    expect(prefs, contains('tun_stack_mixed_migrated'));
    final store = File(
            'android/app/src/main/java/com/jamie/proxy/Store.java')
        .readAsStringSync();
    expect(store, contains('tun.put("stack", "mixed")'));
    expect(store, contains('logObj.put("level", "warn")'));
    expect(store, isNot(contains('log.put("level", "info")')));
    final main = File('lib/main.dart').readAsStringSync();
    expect(main, contains("const ['mixed', 'system', 'gvisor']"));
    // 连通性检查类域名直连+本地解析，防 Play 等待下载
    expect(store, contains('connectivitycheck.gstatic.com'));
    expect(store, contains('captive.apple.com'));
    expect(store, contains('cc.put("outbound", "direct")'));
  });
}
