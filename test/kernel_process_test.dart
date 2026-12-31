import 'dart:io';

import 'package:flutter_test/flutter_test.dart';

// v0.60 三核第一期：进程隔离地基回归。
// VpnSvc 与 KernelBridgeService 在 :kernel 进程，
// 主进程不加载 libbox，状态经 IPC 镜像+连接账本。
void main() {
  final manifest =
      File('android/app/src/main/AndroidManifest.xml').readAsStringSync();
  String src(String f) =>
      File('android/app/src/main/java/com/jamie/proxy/$f')
          .readAsStringSync();

  test('VpnSvc 与内核桥都在 :kernel 进程', () {
    expect('android:process=":kernel"'.allMatches(manifest).length, 2);
    expect(manifest, contains('android:name=".KernelBridgeService"'));
  });

  test('主进程入口不直调 libbox', () {
    for (final f in [
      'MainActivity.java',
      'SubUpdateReceiver.java',
      'ProxyTileService.java',
      'ProxyWidgetProvider.java',
    ]) {
      expect(src(f), isNot(contains('Libbox.')), reason: f);
      expect(src(f), isNot(contains('ensureLibbox')), reason: f);
    }
    // App.ensureLibbox 有进程守卫
    expect(src('App.java'), contains('libbox only in kernel process'));
  });

  test('统一内核接口与 capabilities 声明', () {
    final kernel = src('Kernel.java');
    for (final m in [
      'selectOutbound',
      'urlTest',
      'tcpTest',
      'checkConfig',
      'capabilities',
    ]) {
      expect(kernel, contains(m), reason: m);
    }
    expect(kernel, contains('"mihomo"'));
    expect(kernel, contains('"concord"'));
  });

  test('事件直推 snapshot+增量+resync 与连接账本', () {
    final bridge = src('KernelBridgeService.java');
    expect(bridge, contains('"snapshot"'));
    expect(bridge, contains('"delta"'));
    expect(bridge, contains('MSG_RESYNC'));
    final ledger = src('ConnectionLedger.java');
    expect(ledger, contains('applySnapshot'));
    expect(ledger, contains('applyDelta'));
    // 活动快照读账本不读 libbox Connection
    expect(src('MainActivity.java'),
        contains('ConnectionLedger.records()'));
  });

  test('磁贴小部件读状态文件不读同进程静态', () {
    for (final f in ['ProxyTileService.java', 'ProxyWidgetProvider.java']) {
      expect(src(f), contains('KernelStateFile.isOn'), reason: f);
    }
  });
}
