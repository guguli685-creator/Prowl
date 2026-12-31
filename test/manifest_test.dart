import 'dart:io';

import 'package:flutter_test/flutter_test.dart';
import 'package:proxy/main.dart' show mergeSnapMap;

// v0.55 双任务修复审计：图标别名必须是 activity-alias 指向
// MainActivity（组件名沿用旧子类名，升级图标不消失），
// MainActivity singleTask、无 taskAffinity，子类文件已删。
void main() {
  final manifest =
      File('android/app/src/main/AndroidManifest.xml').readAsStringSync();

  test('16 个图标别名都是 activity-alias 且指向 MainActivity', () {
    expect('<activity-alias'.allMatches(manifest).length, 16);
    expect('android:targetActivity=".MainActivity"'
        .allMatches(manifest)
        .length, 16);
    const aliases = [
      'MainAliasTeal', 'MainAliasPurple', 'MainAliasBlue', 'MainAliasGreen',
      'MainAliasRose', 'MainAliasOrange', 'MainAliasPink', 'MainAliasRed',
      'MainAliasCyan', 'MainAliasIndigo', 'MainAliasBrown', 'MainAliasSlate', 'MainAliasBlack', 'MainAliasGold', 'MainAliasMint', 'MainAliasLavender',
    ];
    for (final a in aliases) {
      expect(manifest, contains('android:name=".$a"'), reason: a);
      expect(
        File('android/app/src/main/java/com/jamie/proxy/$a.java')
            .existsSync(),
        isFalse,
        reason: '$a 子类应已删除',
      );
    }
    // 恰好一个别名默认启用（蓝），其余禁用
    expect('android:enabled="true"'.allMatches(manifest).length, 1);
    expect('android:enabled="false"'.allMatches(manifest).length, 15);
  });

  test('MainActivity singleTask、无 taskAffinity、无 singleTop 残留', () {
    expect('android:launchMode="singleTask"'.allMatches(manifest).length, 1);
    expect(manifest, isNot(contains('taskAffinity')));
    expect(manifest, isNot(contains('singleTop')));
    // 深链仍在：MainActivity + 16 别名
    expect('android:scheme="clash"'.allMatches(manifest).length, 17);
  });

  test('拉起 MainActivity 的入口统一 NEW_TASK|CLEAR_TOP|SINGLE_TOP', () {
    // Update.java 不再发通知拉起主界面（打开软件弹窗替代），不在此列。
    const files = [
      'VpnSvc.java',
      'ProxyTileService.java',
      'ProxyWidgetProvider.java',
    ];
    for (final f in files) {
      final src = File('android/app/src/main/java/com/jamie/proxy/$f')
          .readAsStringSync();
      expect(src, contains('MainActivity.class'), reason: f);
      expect(src, contains('FLAG_ACTIVITY_CLEAR_TOP'), reason: f);
      expect(src, contains('FLAG_ACTIVITY_SINGLE_TOP'), reason: f);
    }
  });
  mergeTests();
}


void mergeTests() {
  test('增量合并保留未推大块、覆盖高频字段', () {
    final prev = <dynamic, dynamic>{
      'configs': [1, 2],
      'groups': ['g'],
      'uplink': 10,
      'state': 2,
    };
    final inc = <dynamic, dynamic>{'_full': false, 'uplink': 99};
    final merged = mergeSnapMap(prev, inc);
    expect(merged['configs'], [1, 2]);
    expect(merged['groups'], ['g']);
    expect(merged['uplink'], 99);
    expect(merged.containsKey('_full'), isFalse);
  });

  test('全量替换不留陈旧字段', () {
    final prev = <dynamic, dynamic>{'configs': [1], 'stale': 'x'};
    final full = <dynamic, dynamic>{'_full': true, 'configs': [2]};
    final merged = mergeSnapMap(prev, full);
    expect(merged['configs'], [2]);
    expect(merged.containsKey('stale'), isFalse);
  });

  test('本地为空时增量也整表接纳（冷启动对齐）', () {
    final merged = mergeSnapMap(const {}, {'_full': false, 'state': 0});
    expect(merged['state'], 0);
  });

  test('大块变化时新值覆盖旧值', () {
    final prev = <dynamic, dynamic>{
      'configs': [1],
      'connections': ['a'],
    };
    final inc = <dynamic, dynamic>{
      '_full': false,
      'connections': ['a', 'b'],
    };
    final merged = mergeSnapMap(prev, inc);
    expect(merged['configs'], [1]);
    expect(merged['connections'], ['a', 'b']);
  });
}
