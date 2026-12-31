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
    expect(find.text(t('guideConnect')), findsOneWidget);
    expect(find.text(t('guideNode')), findsOneWidget);
    expect(find.text(t('onboardPaste')), findsOneWidget);
    expect(find.text(t('guideModeTitle')), findsOneWidget);
    expect(find.text(t('guideCommon')), findsOneWidget);
    expect(find.text(t('permissions')), findsOneWidget);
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

  testWidgets('guide buttons truly fire shared import/connect actions',
      (tester) async {
    tester.view.physicalSize = const Size(390, 1600);
    tester.view.devicePixelRatio = 1;
    addTearDown(tester.view.reset);
    final calls = <String>[];
    const channel = MethodChannel('com.jamie.proxy/methods');
    tester.binding.defaultBinaryMessenger
        .setMockMethodCallHandler(channel, (call) async {
      calls.add(call.method);
      if (call.method == 'getSnapshot') return <String, Object?>{};
      if (call.method == 'toggleConnect') return 'noConfig';
      return 'ok';
    });
    addTearDown(() => tester.binding.defaultBinaryMessenger
        .setMockMethodCallHandler(channel, null));
    await tester.pumpWidget(const MaterialApp(home: GuidePage()));
    await tester.pump();

    await tester.tap(find.text(t('onboardPaste')));
    await tester.pumpAndSettle();
    expect(calls, contains('importClipboard'));

    await tester.tap(find.text(t('importFile')));
    await tester.pumpAndSettle();
    expect(calls, contains('pickFile'));

    await tester.tap(find.text(t('importUrl')));
    await tester.pumpAndSettle();
    await tester.enterText(
        find.byType(TextField), 'https://example.com/sub');
    await tester.tap(find.text(t('confirm')));
    await tester.pumpAndSettle();
    expect(calls, contains('importUrl'));

    await tester.ensureVisible(find.text(t('guideConnectBtn')));
    await tester.tap(find.text(t('guideConnectBtn')));
    await tester.pumpAndSettle();
    expect(calls, contains('toggleConnect'));
    expect(tester.takeException(), isNull);
  });

  test('home onboard card deleted, guide first only with no config', () {
    final main = File('lib/main.dart').readAsStringSync();
    expect(main, isNot(contains('_onboardCard')));
    expect(main, isNot(contains('onboardStep1')));
    expect(main, contains("snap.list('configs').isNotEmpty"));
    expect(main, contains('Navigator.push(ctx, _route(ctx, const GuidePage()))'));
    // 设置入口保留 + 配置页/引导页同一套导入动作
    expect('const GuidePage()'.allMatches(main).length, 2);
    expect('importPasteAction(context)'.allMatches(main).length, 2);
    expect('importFileAction(context)'.allMatches(main).length, 2);
    expect('importLinkAction(context)'.allMatches(main).length, 2);
  });
}
