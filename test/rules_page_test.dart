import 'package:material_ui/material_ui.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:proxy/main.dart';

void main() {
  testWidgets('rules page: master + builtin/awa/custom cards', (tester) async {
    await tester.pumpWidget(
      const MaterialApp(home: Scaffold(body: RulesPage())),
    );
    await tester.pump();
    expect(tester.takeException(), isNull);
    // 顶部总开关 + 三张大卡（内置/秋风/自定义导入）各带整类开关
    expect(find.byType(Switch), findsNWidgets(4));
    expect(find.byIcon(Icons.tune_outlined), findsOneWidget);
    expect(find.byIcon(Icons.block_outlined), findsOneWidget);
    expect(find.byIcon(Icons.route_outlined), findsOneWidget);
    // v0.87 箭头表达：分类卡尾 chevron 提示可进入
    expect(find.byIcon(Icons.chevron_right), findsNWidgets(3));
  });

  testWidgets('tap category switch toggles only, does not open detail', (
    tester,
  ) async {
    await tester.pumpWidget(
      const MaterialApp(home: Scaffold(body: RulesPage())),
    );
    await tester.pump();
    // 第二个开关是内置规则整类开关
    await tester.tap(find.byType(Switch).at(1));
    await tester.pumpAndSettle();
    // 还在规则页（4 开关），没进详情（10 开关）
    expect(find.byType(Switch), findsNWidgets(4));
    expect(find.byIcon(Icons.tune_outlined), findsOneWidget);
  });

  testWidgets('tap builtin card opens all preset switches, back returns', (
    tester,
  ) async {
    await tester.pumpWidget(
      const MaterialApp(home: Scaffold(body: RulesPage())),
    );
    await tester.pump();
    await tester.tap(find.byIcon(Icons.tune_outlined));
    await tester.pumpAndSettle();
    // 详情：基础 2 + 服务 7 全部开关（国内直连开关已删，基线内置）
    expect(find.byType(Switch), findsNWidgets(9));
    await tester.tap(find.byType(BackButton));
    await tester.pumpAndSettle();
    expect(find.byType(Switch), findsNWidgets(4));
  });

  testWidgets('tap awa card opens awa detail with update row', (tester) async {
    await tester.pumpWidget(
      const MaterialApp(home: Scaffold(body: RulesPage())),
    );
    await tester.pump();
    await tester.tap(find.byIcon(Icons.block_outlined));
    await tester.pumpAndSettle();
    // 详情：启用开关 + 更新状态 + 立即更新
    expect(find.byType(Switch), findsOneWidget);
    expect(find.byIcon(Icons.refresh_outlined), findsOneWidget);
    await tester.tap(find.byType(BackButton));
    await tester.pumpAndSettle();
    expect(find.byType(Switch), findsNWidgets(4));
  });
}
