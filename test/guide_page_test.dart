import 'dart:io';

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
}
