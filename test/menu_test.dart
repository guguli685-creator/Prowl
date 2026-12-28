import 'package:material_ui/material_ui.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:proxy/main.dart';

List<dynamic> sampleItems() => [
  {'tag': '自动选择', 'type': 'selector', 'delay': 116, 'current': 'SG01'},
  {'tag': 'direct', 'type': 'direct', 'delay': 180},
  for (var i = 1; i <= 30; i++)
    {
      'tag': 'Node ${i.toString().padLeft(2, '0')}',
      'type': 'vless',
      'delay': 100 + i,
    },
];

void main() {
  test('menu dedupe: auto + DIRECT + 30 nodes, each once', () {
    final items = dedupeMenuItems([
      ...sampleItems(),
      {'tag': 'Node 01', 'type': 'vless', 'delay': 101},
      {'tag': '自动选择', 'type': 'selector', 'delay': 116},
    ]);
    expect(items.length, 32);
    final tags = items.map((e) => (e as Map)['tag']).toList();
    expect(tags.toSet().length, 32);
    expect(tags.first, '自动选择');
    expect(tags[1], 'direct');
  });

  testWidgets('single menu list: full-width rows, title one line, long name wraps',
      (tester) async {
    tester.view.physicalSize = const Size(360, 2400);
    tester.view.devicePixelRatio = 1;
    addTearDown(tester.view.reset);
    final items = sampleItems();
    items[2] = {
      'tag': 'Very Long Node Name Without Spaces For Wrapping Test 01',
      'type': 'vless',
      'delay': 52,
    };
    await tester.pumpWidget(
      MaterialApp(
        home: Scaffold(
          body: MediaQuery(
            data: const MediaQueryData(
              size: Size(360, 2400),
              textScaler: TextScaler.linear(1.6),
            ),
            child: SingleChildScrollView(
              child: NodeMenuCard(
                items: items,
                selected: '自动选择',
                autoTag: '自动选择',
                collapsed: false,
                countLabel: '32',
                headDelay: 116,
                exitName: 'SG01',
                hiddenCount: 0,
                expandedHidden: false,
                onToggle: () {},
                onTest: () {},
                onSelect: (_) {},
                onToggleHidden: () {},
              ),
            ),
          ),
        ),
      ),
    );
    await tester.pump();
    expect(tester.takeException(), isNull);
    // 只有一个菜单标题，单行不竖排
    expect(find.byKey(const ValueKey('node-menu-title')), findsOneWidget);
    final titleSize =
        tester.getSize(find.byKey(const ValueKey('node-menu-title')));
    expect(titleSize.height, lessThan(40));
    expect(titleSize.width, greaterThan(titleSize.height));
    // 单列列表：每行整宽、上下排列不并排
    final autoBox = tester.getRect(
      find.byKey(const ValueKey('node-row-自动选择')),
    );
    final directBox = tester.getRect(
      find.byKey(const ValueKey('node-row-direct')),
    );
    expect((autoBox.width - directBox.width).abs(), lessThan(1));
    expect(autoBox.width, greaterThan(280));
    expect(directBox.top, greaterThanOrEqualTo(autoBox.bottom - 1));
    // 节点名一行优先：普通名不折成竖排
    final nameSize = tester.getSize(find.text('Node 02'));
    // 1.6 倍测试字体下不许一字一行竖排
    expect(nameSize.width, greaterThan(40));
    // 长名完整显示不省略
    expect(
      find.text('Very Long Node Name Without Spaces For Wrapping Test 01'),
      findsOneWidget,
    );
    // 选中勾只有一个
    expect(find.byIcon(Icons.check), findsOneWidget);
    // 节点行总数 = 自动+DIRECT+30，逐行 key 只出现一次
    for (var i = 2; i <= 30; i++) {
      expect(
        find.byKey(
          ValueKey('node-row-Node ${i.toString().padLeft(2, '0')}'),
        ),
        findsOneWidget,
      );
    }
  });


  testWidgets('list row: node name one line at normal scale', (tester) async {
    tester.view.physicalSize = const Size(360, 1200);
    tester.view.devicePixelRatio = 1;
    addTearDown(tester.view.reset);
    await tester.pumpWidget(
      MaterialApp(
        home: Scaffold(
          body: SingleChildScrollView(
            child: NodeMenuCard(
              items: [
                {'tag': '自动选择', 'type': 'selector', 'delay': 244, 'current': 'United States 01'},
                {'tag': 'direct', 'type': 'direct', 'delay': 1089},
                {'tag': 'United States 01', 'type': 'vless', 'delay': 244},
                {'tag': 'Singapore 01', 'type': 'vless', 'delay': 246},
              ],
              selected: 'United States 01',
              autoTag: '自动选择',
              collapsed: false,
              countLabel: '4',
              headDelay: 244,
              exitName: 'United States 01',
              hiddenCount: 0,
              expandedHidden: false,
              onToggle: () {},
              onTest: () {},
              onSelect: (_) {},
              onToggleHidden: () {},
            ),
          ),
        ),
      ),
    );
    await tester.pump();
    expect(tester.takeException(), isNull);
    for (final name in ['United States 01', 'Singapore 01']) {
      final size = tester.getSize(find.text(name).last);
      // 测试字体为等宽方块字、比真机宽：断言行高紧凑不竖排
      expect(size.height, lessThan(64), reason: '$name row compact');
      expect(size.width, greaterThan(90));
    }
    expect(find.byIcon(Icons.check), findsOneWidget);
  });

  testWidgets('collapsed menu: exit name second line, no rows',
      (tester) async {
    await tester.pumpWidget(
      MaterialApp(
        home: Scaffold(
          body: NodeMenuCard(
            items: sampleItems(),
            selected: 'Node 03',
            autoTag: '自动选择',
            collapsed: true,
            countLabel: '32',
            headDelay: 103,
            exitName: 'Node 03',
            hiddenCount: 0,
            expandedHidden: false,
            onToggle: () {},
            onTest: () {},
            onSelect: (_) {},
            onToggleHidden: () {},
          ),
        ),
      ),
    );
    expect(find.byKey(const ValueKey('node-menu-title')), findsOneWidget);
    expect(find.text('Node 03'), findsOneWidget);
    expect(find.byKey(const ValueKey('node-row-direct')), findsNothing);
    expect(tester.takeException(), isNull);
  });
}
