import 'dart:io';

import 'package:flutter/services.dart';
import 'package:material_ui/material_ui.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:proxy/main.dart';

void main() {
  testWidgets('guide page: three steps and real entries render', (
    tester,
  ) async {
    tester.view.physicalSize = const Size(390, 1600);
    tester.view.devicePixelRatio = 1;
    addTearDown(tester.view.reset);
    await tester.pumpWidget(const MaterialApp(home: GuidePage()));
    await tester.pump();
    expect(find.text(t('setupGuide')), findsWidgets);
    expect(find.text(t('guideImport')), findsOneWidget);
    expect(find.text('打开开关连接'), findsNothing);
    expect(find.text(t('guideNode')), findsOneWidget);
    expect(find.text(t('onboardPaste')), findsOneWidget);
    expect(find.text(t('guideModeTitle')), findsOneWidget);
    expect(find.text(t('guideCommon')), findsOneWidget);
    expect(find.text(t('permissions')), findsOneWidget);
    await tester.pump(const Duration(seconds: 5));
    expect(tester.takeException(), isNull);
  });

  test('direct negative delay never shows timeout', () {
    expect(displayDelay({'type': 'direct', 'delay': -1}), isNull);
    expect(displayDelay({'type': 'direct', 'delay': -3}), isNull);
    expect(displayDelay({'type': 'direct', 'delay': 42}), 42);
    expect(displayDelay({'type': 'vless', 'delay': -1}), -1);
  });

  test('china direct switch deleted, smart baseline built in', () {
    final main = File('lib/main.dart').readAsStringSync();
    expect(main, isNot(contains("'bypassCn'")));
    expect(main, isNot(contains("'bypass',")));
    expect(main, contains("'modeSmartSub'"));
    expect(main, contains('国内直连，国外走代理'));
  });

  testWidgets(
    'guide buttons truly fire shared import actions and return home',
    (tester) async {
      tester.view.physicalSize = const Size(390, 1600);
      tester.view.devicePixelRatio = 1;
      addTearDown(tester.view.reset);
      final calls = <String>[];
      const channel = MethodChannel('com.jamie.proxy/methods');
      tester.binding.defaultBinaryMessenger.setMockMethodCallHandler(channel, (
        call,
      ) async {
        calls.add(call.method);
        if (call.method == 'getSnapshot') return <String, Object?>{};
        if (call.method == 'clipboardCandidate') {
          return {'status': 'none', 'hash': ''};
        }
        return 'ok';
      });
      addTearDown(
        () => tester.binding.defaultBinaryMessenger.setMockMethodCallHandler(
          channel,
          null,
        ),
      );
      await tester.pumpWidget(
        MaterialApp(
          home: Builder(
            builder: (context) => FilledButton(
              onPressed: () => Navigator.push(
                context,
                MaterialPageRoute(builder: (_) => const GuidePage()),
              ),
              child: const Text('open-guide'),
            ),
          ),
        ),
      );
      await tester.tap(find.text('open-guide'));
      await tester.pumpAndSettle();

      await tester.tap(find.text(t('importFile')));
      await tester.pumpAndSettle();
      expect(calls, contains('pickFile'));
      expect(find.text('open-guide'), findsOneWidget);

      await tester.tap(find.text('open-guide'));
      await tester.pumpAndSettle();
      await tester.tap(find.text(t('importUrl')));
      await tester.pumpAndSettle();
      await tester.enterText(find.byType(TextField), 'https://example.com/sub');
      await tester.tap(find.text(t('confirm')));
      await tester.pumpAndSettle();
      expect(calls, contains('importUrl'));
      expect(find.text('open-guide'), findsOneWidget);

      await tester.tap(find.text('open-guide'));
      await tester.pumpAndSettle();
      await tester.tap(find.text(t('onboardPaste')));
      await tester.pumpAndSettle();
      expect(calls, contains('importClipboard'));
      expect(find.text('open-guide'), findsOneWidget);
      expect(calls, isNot(contains('toggleConnect')));
      expect(tester.takeException(), isNull);
    },
  );

  test('home onboard card deleted, guide first only with no config', () {
    final main = File('lib/main.dart').readAsStringSync();
    expect(main, isNot(contains('_onboardCard')));
    expect(main, isNot(contains('onboardStep1')));
    expect(main, contains('count > 0'));
    expect(
      main,
      contains('Navigator.push(ctx, _route(ctx, const GuidePage()))'),
    );
    // 设置入口保留 + 配置页/引导页同一套导入动作
    expect('const GuidePage()'.allMatches(main).length, 3);
    // 含定义共 6 处（弹窗三点菜单一处被格式化拆行）
    expect('importPasteAction('.allMatches(main).length, 6);
    // 含定义共 4 处（弹窗三点菜单一处被格式化拆行）
    expect('importFileAction('.allMatches(main).length, 4);
    expect('importLinkAction('.allMatches(main).length, 4);
  });

  test('auto guide decision matrix', () {
    bool d({
      bool known = true,
      int count = 0,
      bool shown = false,
      bool root = true,
      bool busy = false,
      bool cold = true,
      bool settings = false,
    }) => shouldAutoShowGuide(
      configsKnown: known,
      configCount: count,
      shownThisEpisode: shown,
      rootRoute: root,
      dialogBusy: busy,
      coldStart: cold,
      onSettingsPage: settings,
    );
    expect(d(), isTrue);
    expect(d(known: false), isFalse);
    expect(d(count: 1), isFalse);
    expect(d(shown: true), isFalse);
    expect(d(root: false), isFalse);
    expect(d(busy: true), isFalse);
    expect(d(cold: false), isFalse);
    expect(d(settings: true), isFalse);
  });

  test('guide has no connect step, auto import and legacy paths wired', () {
    final main = File('lib/main.dart').readAsStringSync();
    expect(main, isNot(contains("t('guideConnect')")));
    expect(main, isNot(contains('connectAction')));
    expect(main, contains("'clipboardCandidate'"));
    expect(main, contains('returnHomeFromGuide(context)'));
    expect(main, contains('legacyMigrationCard(context)'));
    expect(main, contains("snap.boolean('legacyInstalled')"));
    final java = File(
      'android/app/src/main/java/com/jamie/proxy/MainActivity.java',
    ).readAsStringSync();
    expect(java, contains('"com.jamie.proxy"'));
    expect(java, contains('clipboardCandidate()'));
    final store = File('android/app/src/main/java/com/jamie/proxy/Store.java')
        .readAsStringSync();
    expect(store, contains('ATOMIC_MOVE'));
    expect(store, contains('addInternal'));
    expect(store, contains('index.json.bak'));
    expect(store, contains('empty-overwrite-blocked'));
    expect(store, contains('rebuildIndexFromFiles'));
    expect(java, contains('snapshot-failed'));
    expect(java, contains('snapshotConfigsOnly'));
  });

  test('system kill wording and desired restore wired', () {
    final crash = File(
      'android/app/src/main/java/com/jamie/proxy/CrashLog.java',
    ).readAsStringSync();
    expect(crash, contains('系统杀进程（信号，非应用崩溃）'));
    final app = File('android/app/src/main/java/com/jamie/proxy/App.java')
        .readAsStringSync();
    expect(app, contains('系统杀进程，非应用崩溃；配置未丢'));
    final main = File(
      'android/app/src/main/java/com/jamie/proxy/MainActivity.java',
    ).readAsStringSync();
    expect(main, contains('scheduleDesiredRestore'));
    expect(main, contains('Prefs.setDesiredOn(this, Box.desiredOn)'));
    final svc = File('android/app/src/main/java/com/jamie/proxy/VpnSvc.java')
        .readAsStringSync();
    expect(svc, contains('onTaskRemoved'));
    expect(svc, contains('return START_STICKY;'));
    final manifest = File('android/app/src/main/AndroidManifest.xml')
        .readAsStringSync();
    expect(manifest, contains('android:stopWithTask="false"'));
    expect(main, contains('first-snapshot'));
    expect(main, contains('postDelayed(this::syncAccentSurfaces, 900)'));
    final client = File(
      'android/app/src/main/java/com/jamie/proxy/KernelClient.java',
    ).readAsStringSync();
    expect(client, contains('auto-recover'));
    expect(client, contains('drift-ignored'));
    expect(svc, contains('vpn-revoke'));
    expect(svc, contains('network-change'));
    expect(svc, contains('"fgs", "started"'));
  });
}
