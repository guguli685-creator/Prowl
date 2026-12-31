import 'dart:io';

import 'package:flutter_test/flutter_test.dart';

// 自动连接与手动开关竞态：期望状态一处管理，开关永远可点，
// 最终状态以用户最后一次操作为准，自动逻辑不抢手动。
void main() {
  final box = File(
    'android/app/src/main/java/com/jamie/proxy/Box.java',
  ).readAsStringSync();
  final main = File(
    'android/app/src/main/java/com/jamie/proxy/MainActivity.java',
  ).readAsStringSync();
  final svc = File(
    'android/app/src/main/java/com/jamie/proxy/VpnSvc.java',
  ).readAsStringSync();
  final dart = File('lib/main.dart').readAsStringSync();

  test('期望状态一处管理，手动标记防自动抢', () {
    expect(box, contains('static volatile int desiredOn = -1;'));
    expect(box, contains('static volatile boolean manualControl'));
    expect(main, contains('if (!Box.manualControl && Box.state == Box.STOPPED)'));
  });

  test('STOPPING 中点按记期望开不被吞，停完自动重启', () {
    expect(main, contains('已记期望开，VpnSvc 停完自动重启'));
    expect(svc, contains('restart after stop: desired on'));
  });

  test('STARTING 中点关检查点中止', () {
    expect(svc, contains('abortIfDesiredOff()'));
    expect(svc, contains('start aborted: user desired off'));
  });

  test('开关永远可点，显示期望状态', () {
    expect(dart, isNot(contains('snap.state == 3 ? null : (_) => _toggle()')));
    expect(dart, contains("m['desiredOn']"));
  });

  test('Reality 强制 uTLS 全路径', () {
    final sub = File(
      'android/app/src/main/java/com/jamie/proxy/SubParser.java',
    ).readAsStringSync();
    final store = File(
      'android/app/src/main/java/com/jamie/proxy/Store.java',
    ).readAsStringSync();
    expect(sub, contains('ensureRealityUtls(o)'));
    expect(sub, contains('client-fingerprint'));
    expect(store, contains('Reality 出站强制 uTLS'));
    expect(store, contains('utls.put("fingerprint", "chrome")'));
  });
}
