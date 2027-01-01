import 'dart:io';

import 'package:flutter_test/flutter_test.dart';

String src(String path) => File(path).readAsStringSync();

void main() {
  group('test flavor 并存隔离', () {
    test('gradle prod/test flavor，正式版默认不变', () {
      final gradle = src('android/app/build.gradle.kts');
      expect(gradle, contains('applicationId = "com.jamie.prowl"'));
      expect(gradle, contains('create("prod")'));
      expect(gradle, contains('isDefault = true'));
      expect(gradle, contains('create("test")'));
      expect(gradle, contains('applicationIdSuffix = ".test"'));
      expect(gradle, contains('versionName = "1.22-test"'));
      expect(gradle, contains('versionCode = 122'));
    });

    test('test 资源覆盖桌面名', () {
      expect(
        src('android/app/src/test/res/values/strings.xml'),
        contains('Prowl 测试'),
      );
      expect(
        src('android/app/src/test/res/values-en/strings.xml'),
        contains('Prowl Test'),
      );
    });

    test('手动构建 test 改写包名/authority/深链/小部件动作', () {
      final build = src('build.sh');
      expect(build, contains('APP_ID="com.jamie.prowl.test"'));
      expect(build, contains('prowl-test.apk'));
      expect(build, contains('com.jamie.prowl.test.fileprovider'));
      expect(build, contains('com.jamie.prowl.test.WIDGET_TOGGLE'));
      expect(build, contains('"prowl-test"'));
      // prod 默认输出不变
      expect(build, contains('OUT_APK="proxy.apk"'));
    });

    test('运行时一处判定，更新禁用，关于标识', () {
      final app = src('android/app/src/main/java/com/jamie/proxy/App.java');
      expect(app, contains('isTestBuild'));
      expect(app, contains('"com.jamie.prowl.test"'));
      final update = src(
        'android/app/src/main/java/com/jamie/proxy/Update.java',
      );
      expect(update, contains('App.isTestBuild(c)'));
      expect(update, contains('state = "test"'));
      final main = src(
        'android/app/src/main/java/com/jamie/proxy/'
        'MainActivity.java',
      );
      expect(main, contains('m.put("isTestBuild"'));
      final dart = src('lib/main.dart');
      expect(dart, contains('appNameTest'));
      expect(dart, contains('channelTest'));
      expect(dart, contains('testNoUpdate'));
    });

    test('小部件动作与自排除随包名，不写死正式版', () {
      final widget = src(
        'android/app/src/main/java/com/jamie/proxy/'
        'ProxyWidgetProvider.java',
      );
      expect(widget, contains('c.getPackageName() + ".WIDGET_TOGGLE"'));
      expect(widget, isNot(contains('"com.jamie.prowl.WIDGET_TOGGLE"')));
      final store = src(
        'android/app/src/main/java/com/jamie/proxy/'
        'Store.java',
      );
      expect(store, contains('finalizeRuntime(Context c, JSONObject root)'));
      expect(store, isNot(contains('put("com.jamie.prowl")')));
    });
  });
}
