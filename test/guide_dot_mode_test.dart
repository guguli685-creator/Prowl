import 'package:material_ui/material_ui.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:proxy/main.dart';

void main() {
  testWidgets('home: mode segmented inline, one-step switch', (tester) async {
    tester.view.physicalSize = const Size(1080, 3200);
    tester.view.devicePixelRatio = 1;
    addTearDown(tester.view.reset);
    await tester.pumpWidget(
      MaterialApp(
        home: Scaffold(body: HomePage(onGoConfigs: () {})),
      ),
    );
    await tester.pump();
    expect(tester.takeException(), isNull);
    // 代理模式行内三段：智能/全局/直连，不绕子页
    expect(find.text(t('modeRule')), findsOneWidget);
    expect(find.text(t('modeGlobal')), findsOneWidget);
    expect(find.text(t('modeDirect')), findsOneWidget);
    expect(find.byKey(const ValueKey('segmented-pill')), findsWidgets);
    // 点全局一步切换（原生通道缺失被吞，不崩、不进子页）
    await tester.tap(find.text(t('modeGlobal')));
    await tester.pump();
    expect(tester.takeException(), isNull);
    expect(find.text(t('modeRule')), findsOneWidget);
  });

  testWidgets('rules category cards carry chevron arrows', (tester) async {
    await tester.pumpWidget(
      const MaterialApp(home: Scaffold(body: RulesPage())),
    );
    await tester.pump();
    // 内置/秋风/自定义三张分类卡各一个箭头，无引导点
    expect(find.byKey(const ValueKey('guide-chevron')), findsNWidgets(3));
    expect(find.byIcon(Icons.chevron_right), findsNWidgets(3));
  });

  testWidgets('settings submenu rows carry chevrons, no descriptions', (
    tester,
  ) async {
    tester.view.physicalSize = const Size(1080, 4000);
    tester.view.devicePixelRatio = 1;
    addTearDown(tester.view.reset);
    await tester.pumpWidget(
      const MaterialApp(home: Scaffold(body: SettingsPage())),
    );
    await tester.pump();
    expect(tester.takeException(), isNull);
    // 活动/日志/崩溃/核心/代理范围/节点订阅/TUN/内核/外观/权限/关于
    expect(
      find.byKey(const ValueKey('guide-chevron')),
      findsAtLeastNWidgets(9),
    );
    // 设置页不表达描述：副标题说明全删，只剩标题/值/箭头
    expect(find.text(t('coreLogSub')), findsNothing);
    expect(find.text(t('insecureTlsSub')), findsNothing);
    expect(find.text(t('tunSub')), findsNothing);
    expect(find.text(t('resetDefaultsSub')), findsNothing);
    // 日志归一类：设置只剩一个日志入口
    expect(find.text(t('logs')), findsOneWidget);
    expect(find.text(t('diagnosticLog')), findsNothing);
    expect(find.text(t('coreLog')), findsNothing);
  });

  testWidgets('logs hub: diagnostic/crash/core with chevrons', (tester) async {
    await tester.pumpWidget(
      const MaterialApp(home: Scaffold(body: LogsHubPage())),
    );
    await tester.pump();
    expect(find.text(t('diagnosticLog')), findsOneWidget);
    expect(find.text(t('crashLog')), findsOneWidget);
    expect(find.text(t('coreLog')), findsOneWidget);
    expect(find.byKey(const ValueKey('guide-chevron')), findsNWidgets(3));
  });
}
