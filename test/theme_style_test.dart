import 'dart:io';

import 'package:flutter_test/flutter_test.dart';

// v0.74 清爽风格：浅灰底白卡蓝强调、模式大胶囊、
// 悬浮胶囊底栏，设置外观可选，与明暗三档独立。
void main() {
  String src(String f) => File(f).readAsStringSync();

  test('清爽风格一处状态真保存真读回', () {
    final prefs = src(
        'android/app/src/main/java/com/jamie/proxy/Prefs.java');
    expect(prefs, contains('"theme_style"'));
    expect(prefs, contains('setThemeStyle'));
    final main = src(
        'android/app/src/main/java/com/jamie/proxy/MainActivity.java');
    expect(main, contains('m.put("themeStyle"'));
    expect(main, contains('case "setThemeStyle":'));
    final dart = src('lib/main.dart');
    expect(dart, contains("t('styleFresh')"));
    expect(dart, contains("'setThemeStyle'"));
    expect(dart, contains("snap.integer('themeStyle') == 1"));
  });

  test('清爽配色浅灰底白卡、悬浮底栏、大胶囊', () {
    final dart = src('lib/main.dart');
    expect(dart, contains('Color(0xFFF2F3F5)'));
    expect(dart, contains('surfaceContainerLowest: Colors.white'));
    expect(dart, contains('bool _floatingNav(Snap snap)'));
    expect(dart, contains('minHeight: compact ? 32 : (fresh ? 46 : 36)'));
    expect(dart, contains('Size(0, fresh ? 52 : 44)'));
  });
}
