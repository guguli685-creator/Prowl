import 'dart:io';

import 'package:flutter_test/flutter_test.dart';
import 'package:proxy/main.dart' show mergeSnapMap;

// v0.55 双任务修复审计：图标别名必须是 activity-alias 指向
// MainActivity（组件名沿用旧子类名，升级图标不消失），
// MainActivity singleTask、无 taskAffinity，子类文件已删。
void main() {
  final manifest = File('android/app/src/main/AndroidManifest.xml')
      .readAsStringSync();

  test('31 个图标别名都是 activity-alias 且指向 MainActivity', () {
    expect("<activity-alias".allMatches(manifest).length, 31);
    expect(
      'android:targetActivity="com.jamie.proxy.MainActivity"'
          .allMatches(manifest)
          .length,
      31,
    );
    const aliases = [
      'MainAliasTeal',
      'MainAliasPurple',
      'MainAliasBlue',
      'MainAliasGreen',
      'MainAliasRose',
      'MainAliasOrange',
      'MainAliasPink',
      'MainAliasRed',
      'MainAliasCyan',
      'MainAliasIndigo',
      'MainAliasBrown',
      'MainAliasSlate',
      'MainAliasBlack',
      'MainAliasGold',
      'MainAliasMint',
      'MainAliasLavender',
    ];
    for (final a in aliases) {
      expect(
        manifest,
        contains('android:name="com.jamie.proxy.$a"'),
        reason: a,
      );
      expect(
        File('android/app/src/main/java/com/jamie/proxy/$a.java').existsSync(),
        isFalse,
        reason: '$a 子类应已删除',
      );
    }
    // 恰好一个别名默认启用（蓝），其余禁用
    expect('android:enabled="true"'.allMatches(manifest).length, 1);
    expect('android:enabled="false"'.allMatches(manifest).length, 30);
  });

  test('MainActivity singleTask、无 taskAffinity、无 singleTop 残留', () {
    expect('android:launchMode="singleTask"'.allMatches(manifest).length, 1);
    expect(manifest, isNot(contains('taskAffinity')));
    expect(manifest, isNot(contains('singleTop')));
    // 深链仍在：MainActivity + 31 别名
    expect('android:scheme="clash"'.allMatches(manifest).length, 32);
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
  test('旧九款+复刻七款图标别名与资源齐全、已删款不残留', () {
    for (final n in [
      'Night',
      'Classic',
      'DeepSea',
      'SignalBlue',
      'BlackGold',
      'Mint',
      'Lavender',
      'Coral',
    ]) {
      expect(
        manifest,
        contains('android:name="com.jamie.proxy.MainAliasScheme$n"'),
      );
      final lower = n.toLowerCase();
      expect(
        File('android/app/src/main/res/mipmap-anydpi-v26/ic_scheme_$lower.xml')
            .existsSync(),
        isTrue,
      );
      expect(
        File('android/app/src/main/res/drawable/ic_scheme_${lower}_fg.xml')
            .existsSync(),
        isTrue,
      );
    }
    for (final n in [
      'Classic',
      'DeepSea',
      'SignalBlue',
      'BlackGold',
      'Mint',
      'Lavender',
      'Coral',
    ]) {
      expect(
        manifest,
        contains('android:name="com.jamie.proxy.MainAliasReplica$n"'),
      );
      final lower = n.toLowerCase();
      expect(
        File('android/app/src/main/res/mipmap-anydpi-v26/ic_replica_$lower.xml')
            .existsSync(),
        isTrue,
      );
      expect(
        File(
          'android/app/src/main/res/drawable-nodpi/ic_replica_${lower}_fg.png',
        ).existsSync(),
        isTrue,
      );
      expect(File('assets/icons/$lower.png').existsSync(), isTrue);
    }
    for (final n in ['Letter', 'Shield', 'Globe', 'Plane']) {
      expect(manifest, isNot(contains('MainAliasScheme$n')));
    }
    final main = File('lib/main.dart').readAsStringSync();
    expect(main, contains('_IconCarousel'));
    expect(main, contains('icon-carousel'));
    // 轮播滑动只预览、按钮式应用（滑动切别名闪退，Jamie v0.94）
    expect(main, contains("ValueKey('icon-apply')"));
    expect(main, contains('onPageChanged: (i) => setState(() => _page = i)'));
    expect(main, isNot(contains('_apply(_order[i])')));
    expect(main, contains('old.style != widget.style'));
    // 新图标为主旧只信号/夜幕，堆叠模糊，色盘不管图标
    expect(main, contains('_order = [9, 10, 11, 12, 13, 14, 15, 0, 1]'));
    expect(main, contains('ui.ImageFilter.blur'));
    expect(main, isNot(contains("setIconMode")));
    expect(main, isNot(contains("setIconIndex")));
    final prefs = File('android/app/src/main/java/com/jamie/proxy/Prefs.java')
        .readAsStringSync();
    expect(prefs, contains('colorMode'));
    expect(prefs, contains('色盘只管主题不管图标'));
    expect(main, isNot(contains('_iconSchemeTile')));
    expect(main, contains('iconSchemeSignalBlue'));
    expect(main, contains("setIconStyle"));
    // 主流别名策略+小米缓存：单启用不变式、对账、延迟重申，
    // 设置页 application 图标用新款信号蓝
    final activity = File(
      'android/app/src/main/java/com/jamie/proxy/MainActivity.java',
    ).readAsStringSync();
    expect(activity, contains('reconcileIconAlias'));
    expect(activity, contains('expectedIconAlias'));
    expect(activity, contains('isXiaomi'));
    expect(activity, contains('icon alias reassert(mi)'));
    expect(manifest, contains('android:icon="@mipmap/ic_replica_signalblue"'));
    // 图标下面桌面预览删（Jamie v0.96），滑动名称/指示点实时跟随
    expect(main, isNot(contains("ValueKey('icon-desktop-preview')")));
    // 代理范围文件导入导出+配置页正常刷新指示器（放大镜删）
    expect(main, contains("'importProxyScope'"));
    expect(main, contains("'exportProxyScope'"));
    expect(main, isNot(contains('_SmoothRefresh')));
    // 未引用规则集定义剪掉，导入/启动不被孤儿集拖死
    final store = File('android/app/src/main/java/com/jamie/proxy/Store.java')
        .readAsStringSync();
    expect(store, contains('pruneUnreferencedRuleSets(root);'));
    expect(store, contains('collectRuleSetRefs'));
    // 悬空引用修复：dns 引 category-ads-all 无定义不再导入失败
    expect(store, contains('officialRuleSetUrl'));
    expect(store, contains('dangling rule-set refs repaired'));
    expect(main, contains('_ctl.addListener(_onScroll)'));
    // 全风格底栏悬浮黄金比例：无贴底/撑开选项
    expect(main, contains('bool _floatingNav(Snap snap) => true;'));
    expect(main, isNot(contains('setNavStyle')));
    expect(main, contains('final itemTarget = navGoldenItemW(barH);'));
    // 活动详情复制图标圆形底同返回键
    expect(main, contains('复制图标圆形底，同返回键'));
    // 简洁主题：浅灰选中胶囊 + 独立圆钮 + 大留白
    expect(main, contains('styleSimple'));
    expect(main, contains('简洁主题：胶囊旁独立圆钮'));
    expect(main, contains('0xFFE8EAED'));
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
    final prev = <dynamic, dynamic>{
      'configs': [1],
      'stale': 'x',
    };
    final full = <dynamic, dynamic>{
      '_full': true,
      'configs': [2],
    };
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
