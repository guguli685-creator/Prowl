import 'dart:io';

import 'package:flutter_test/flutter_test.dart';

// 自动连接双开关合并审计：一个开关一处状态，开机广播与打开
// 应用两条路径读同一新键；旧双键任一为开迁移为开，迁移后删除。
void main() {
  final dart = File('lib/main.dart').readAsStringSync();
  final prefs = File(
    'android/app/src/main/java/com/jamie/proxy/Prefs.java',
  ).readAsStringSync();
  final main = File(
    'android/app/src/main/java/com/jamie/proxy/MainActivity.java',
  ).readAsStringSync();
  final boot = File(
    'android/app/src/main/java/com/jamie/proxy/SubUpdateReceiver.java',
  ).readAsStringSync();

  test('UI 只有一个自动连接开关，旧入口无残留', () {
    expect("t('autoConnect')".allMatches(dart).length, 1);
    expect("snap.boolean('autoConnect')".allMatches(dart).length, 1);
    expect("_call('setAutoConnect'".allMatches(dart).length, 1);
    for (final old in [
      'bootAutoConnect',
      'launchAutoConnect',
      'setBootAutoConnect',
      'setLaunchAutoConnect',
    ]) {
      expect(dart, isNot(contains(old)), reason: old);
      expect(main, isNot(contains(old)), reason: old);
      expect(prefs, isNot(contains(old)), reason: old);
    }
  });

  test('迁移：任一旧开关为开则新开关为开，旧键删除', () {
    expect(prefs, contains('p.contains("auto_connect")'));
    expect(
      prefs,
      contains('p.getBoolean("boot_auto_connect", false)\n'
          '                || p.getBoolean("launch_auto_connect", false)'),
    );
    expect('.remove("boot_auto_connect")'.allMatches(prefs).length, 2);
    expect('.remove("launch_auto_connect")'.allMatches(prefs).length, 2);
    expect(prefs, contains('putBoolean("auto_connect", merged)'));
    expect(prefs, contains('putBoolean("auto_connect", v)'));
  });

  test('开机与打开应用两条路径读同一状态', () {
    expect(boot, contains('Prefs.autoConnect(context)'));
    expect(main, contains('Prefs.autoConnect(this)'));
    expect(main, contains('m.put("autoConnect", Prefs.autoConnect(this))'));
    expect(main, contains('case "setAutoConnect":'));
    expect(main, contains('Prefs.setAutoConnect(this,'));
    // 打开应用每进程只试一次：手动断开后本次不立刻重连
    expect(main, contains('!launchAutoTried'));
    // 开机未授权 VPN 不硬连守卫保留
    expect(boot, contains('VpnService.prepare(context)'));
  });
}
