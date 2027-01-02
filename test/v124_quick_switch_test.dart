import 'dart:io';

import 'package:flutter_test/flutter_test.dart';

String src(String path) => File(path).readAsStringSync();

void main() {
  group('v1.24 快速开关双风格+显隐', () {
    final dart = src('lib/main.dart');

    test('底栏圆钮不按风格门控，只看 quickSwitch 偏好', () {
      expect(dart, contains("final showQuick = snap.boolOr('quickSwitch', true);"));
      expect(dart, contains('if (showQuick) ...['));
      expect(dart, contains('(showQuick ? 66 : 0)'));
      // 旧门控（仅简洁显示）不残留
      expect(dart, isNot(contains('if (simple) ...[')));
    });

    test('设置里一处开关，四语齐全', () {
      expect(dart, contains("title: t('quickSwitch')"));
      expect(dart, contains("_prefBool(context, 'quick_switch', v)"));
      expect(dart, contains("'quickSwitch': ['快速开关', 'Quick switch', 'クイック切替', '빠른 스위치']"));
      // 控制入口只有一处
      expect("title: t('quickSwitch')".allMatches(dart).length, 1);
    });

    test('原生持久化：默认显示、快照下发、白名单放行', () {
      final prefs = src('android/app/src/main/java/com/jamie/proxy/Prefs.java');
      expect(prefs, contains('getBoolean("quick_switch", true)'));
      final main = src('android/app/src/main/java/com/jamie/proxy/MainActivity.java');
      expect(main, contains('m.put("quickSwitch", Prefs.quickSwitch(this));'));
      expect(main, contains('"quick_switch"'));
    });
  });
}
