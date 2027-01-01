import 'dart:io';

import 'package:flutter_test/flutter_test.dart';

// v0.74 清爽风格：浅灰底白卡蓝强调、模式大胶囊、
// 悬浮胶囊底栏，设置外观可选，与明暗三档独立。
void main() {
  String src(String f) => File(f).readAsStringSync();

  test('清爽风格一处状态真保存真读回', () {
    final prefs = src('android/app/src/main/java/com/jamie/proxy/Prefs.java');
    expect(prefs, contains('"theme_style"'));
    expect(prefs, contains('setThemeStyle'));
    final main = src(
      'android/app/src/main/java/com/jamie/proxy/MainActivity.java',
    );
    expect(main, contains('m.put("themeStyle"'));
    expect(main, contains('case "setThemeStyle":'));
    final dart = src('lib/main.dart');
    expect(dart, contains("t('styleFresh')"));
    expect(dart, contains("'setThemeStyle'"));
    expect(dart, contains("for (var i = 1; i < 3; i++)"));
    // 经典风格已删（Jamie v0.95）：无入口无文案，旧值归位清爽
    expect(dart, isNot(contains('styleClassic')));
    expect(prefs, contains('return v == 2 ? 2 : 1;'));
    // 初次清爽默认：无存储值读 1（清爽），旧经典归位清爽
    expect(prefs, contains('getInt("theme_style", 1)'));
    expect(dart, contains("t('styleSimple')"));
  });

  test('清爽配色浅灰底白卡、悬浮底栏、大胶囊', () {
    final dart = src('lib/main.dart');
    expect(dart, contains('Color(0xFFF2F3F5)'));
    expect(dart, contains('surfaceContainerLowest: Colors.white'));
    expect(dart, contains('bool _floatingNav(Snap snap)'));
    expect(dart, contains('minHeight: compact ? 32 : 46'));
    expect(dart, contains('const Size(0, 52)'));
  });
  dynamicColorDeletedTests();
  test('设置摆放：外观权限靠前、诊断后置、关于重置垫底', () {
    final dart = src('lib/main.dart');
    final set = dart.substring(dart.indexOf('class SettingsPage'));
    expect(
      set.indexOf("t('setLookPerm')") < set.indexOf("t('setNetwork')"),
      isTrue,
    );
    expect(
      set.indexOf("t('setKernelNet')") < set.indexOf("t('setConnDiag')"),
      isTrue,
    );
    expect(
      set.indexOf("t('about')") < set.indexOf("t('resetDefaults')"),
      isTrue,
    );
    final app = dart.substring(dart.indexOf('class AppearancePage'));
    expect(app.indexOf("t('theme')") < app.indexOf("t('themeStyle')"), isTrue);
    expect(
      app.indexOf("t('themeStyle')") < app.indexOf("t('palette')"),
      isTrue,
    );
    expect(app.indexOf("t('palette')") < app.indexOf("t('appIcon')"), isTrue);
    expect(app.indexOf("t('appIcon')") < app.indexOf("t('language')"), isTrue);
  });
}

// v0.95 动态颜色已删：无开关/状态/壁纸取色，色盘只剩自选/默认。
void dynamicColorDeletedTests() {
  test('动态颜色全删', () {
    final dart = File('lib/main.dart').readAsStringSync();
    expect(dart, isNot(contains('dynamicColor')));
    expect(dart, isNot(contains('setDynamicColor')));
    final prefs = File('android/app/src/main/java/com/jamie/proxy/Prefs.java')
        .readAsStringSync();
    expect(prefs, isNot(contains('boolean dynamicColor')));
    expect(prefs, contains('.remove("dynamicColor")'));
    expect(prefs, isNot(contains('wallpaperColor')));
    expect(prefs, contains('return accentExplicit(c) ? "custom" : "default";'));
    // 超时分类初始化：超时值落盘回填，隐藏立即生效
    expect(prefs, contains('v == -1 || v == -3'));
    final dart2 = File('lib/main.dart').readAsStringSync();
    expect(dart2, contains('timedOut == tested'));
    // v0.95 现代清爽：活动胶囊分段+轻筛选、内核当前大卡+勾选、
    // 规则三类一整张分组卡；换包名 com.jamie.prowl 组件全名不丢
    // v1.11 筛选四项合一菜单：单入口 + 菜单项 key
    expect(dart2, contains("ValueKey('act-filter-menu')"));
    expect(dart2, contains("ValueKey('act-filter-\${o.\$1}')"));
    expect(dart2, contains("ValueKey('kernel-current')"));
    final act = dart2.substring(dart2.indexOf('class ActivityPage'));
    expect(act.substring(0, act.indexOf('class _ActivityPageState') + 4000),
        isNot(contains('SegmentedButton')));
    final manifest = File('android/app/src/main/AndroidManifest.xml')
        .readAsStringSync();
    expect(manifest, contains('package="com.jamie.prowl"'));
    expect(manifest, contains('android:name="com.jamie.proxy.MainActivity"'));
    expect(manifest, contains('com.jamie.prowl.fileprovider'));
    final gradle = File('android/app/build.gradle.kts').readAsStringSync();
    expect(gradle, contains('applicationId = "com.jamie.prowl"'));
    expect(dart2, contains('palette-swatches'));
    expect(dart2, isNot(contains('_ColorWheel')));
    expect(dart2, contains('iconThemeColor(style)'));
    expect(dart2, isNot(contains('cardOrder')));
    expect(dart2, contains('homeCardOrder'));
    final prefs2 = File('android/app/src/main/java/com/jamie/proxy/Prefs.java')
        .readAsStringSync();
    expect(prefs2, contains('iconStyleForNotification'));
    expect(prefs2, isNot(contains('R.mipmap.ic_cat_app')));
  });
}
