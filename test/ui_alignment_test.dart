import 'package:flutter/services.dart';
import 'package:material_ui/material_ui.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:proxy/main.dart';

const _channel = MethodChannel('com.jamie.proxy/methods');

void _mockChannel(Future<Object?> Function(MethodCall call) handler) {
  TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
      .setMockMethodCallHandler(_channel, handler);
}

void main() {
  tearDown(() {
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockMethodCallHandler(_channel, null);
  });

  testWidgets('crash log: bottom circle actions, delete back to empty', (
    tester,
  ) async {
    final calls = <String>[];
    _mockChannel((call) async {
      calls.add(call.method);
      if (call.method == 'getCrashLog') return 'crash summary line';
      return null;
    });
    await tester.pumpWidget(const MaterialApp(home: CrashLogPage()));
    await tester.pump();
    await tester.pump();
    expect(tester.takeException(), isNull);
    // 副标题一行简洁、内容纯文本
    expect(find.textContaining('crash-full.log'), findsOneWidget);
    expect(find.textContaining('crash summary line'), findsOneWidget);
    // 复制/删除只在底部圆形钮（各一），顶栏无图标
    expect(find.byKey(const ValueKey('crash-copy')), findsOneWidget);
    expect(find.byKey(const ValueKey('crash-delete')), findsOneWidget);
    expect(find.byIcon(Icons.content_copy), findsOneWidget);
    expect(find.byIcon(Icons.delete_outline), findsOneWidget);
    final appBar = find.byType(AppBar);
    expect(
      find.descendant(of: appBar, matching: find.byType(IconButton)),
      findsNothing,
    );
    // 两圆等大、同高、中心等距于中线两侧
    final copyRect = tester.getRect(find.byKey(const ValueKey('crash-copy')));
    final delRect = tester.getRect(find.byKey(const ValueKey('crash-delete')));
    expect(copyRect.width, 56);
    expect(delRect.width, 56);
    expect((copyRect.center.dy - delRect.center.dy).abs(), lessThan(1));
    // 真触发复制与删除，删除后回空状态且按钮仍在
    await tester.tap(find.byKey(const ValueKey('crash-copy')));
    await tester.pump();
    expect(calls, contains('copyCrashLog'));
    await tester.tap(find.byKey(const ValueKey('crash-delete')));
    await tester.pump();
    expect(calls, contains('clearCrashLog'));
    expect(find.byKey(const ValueKey('crash-empty')), findsOneWidget);
    expect(find.byKey(const ValueKey('crash-copy')), findsOneWidget);
    expect(find.byKey(const ValueKey('crash-delete')), findsOneWidget);
  });

  testWidgets('per-app page: row geometry and bottom three segments', (
    tester,
  ) async {
    tester.view.physicalSize = const Size(360, 800);
    tester.view.devicePixelRatio = 1;
    addTearDown(tester.view.reset);
    _mockChannel((call) async {
      if (call.method == 'getInstalledApps') {
        return [
          {'name': 'App A', 'package': 'com.a', 'system': false, 'icon': ''},
          {'name': 'App B', 'package': 'com.b', 'system': false, 'icon': ''},
        ];
      }
      return null;
    });
    await tester.pumpWidget(
      MaterialApp(
        // 与产品主题一致：Card margin 零（默认主题有 4 边距）
        theme: ThemeData(
          cardTheme: const CardThemeData(margin: EdgeInsets.zero),
        ),
        home: const PerAppPage(),
      ),
    );
    await tester.pump();
    await tester.pump();
    expect(tester.takeException(), isNull);
    // 名称左缘 = 页边距16 + 行内16 + 勾选圆22 + 10 + 图标36 + 10
    final nameRect = tester.getRect(find.text('App A'));
    expect(nameRect.left, closeTo(110, 1));
    final pkgRect = tester.getRect(find.text('com.a'));
    expect(pkgRect.left, closeTo(nameRect.left, 1));
    // 勾选圆中心与名称/包名文字块中心同一水平线
    final checkRect = tester.getRect(
      find.byIcon(Icons.radio_button_unchecked).first,
    );
    final textCenterY = (nameRect.top + pkgRect.bottom) / 2;
    expect((checkRect.center.dy - textCenterY).abs(), lessThan(2));
    // 分段胶囊文字垂直居中（自有滑动药丸，中心与文字同线）
    final segRect = tester.getRect(
      find.byKey(const ValueKey('segmented-pill')),
    );
    final segText = tester.getRect(find.text('All apps'));
    expect((segText.center.dy - segRect.center.dy).abs(), lessThan(2));
    // 说明行与搜索框左缘对齐（同为 16）
    final hintRect = tester.getRect(
      find.textContaining('All apps use the proxy'),
    );
    final searchRect = tester.getRect(find.byType(TextField));
    expect((hintRect.left - searchRect.left).abs(), lessThan(1));
    expect(searchRect.left, closeTo(16, 1));
    // 底部三段中心等距
    final left = tester.getRect(find.text('Select all')).center.dx;
    final center = tester.getRect(find.text('0 selected')).center.dx;
    final right = tester.getRect(find.text('Save')).center.dx;
    expect(((center - left) - (right - center)).abs(), lessThan(2));
  });

  testWidgets('group sheet: 5000 members bounded, selected located', (
    tester,
  ) async {
    tester.view.physicalSize = const Size(360, 800);
    tester.view.devicePixelRatio = 1;
    addTearDown(tester.view.reset);
    final snap = Snap()
      ..m = {
        'groups': [
          {
            'tag': '节点选择',
            'kind': 'selector',
            'selected': 'Node 4000',
            'delay': 116,
            'total': 5000,
            'items': [
              for (var i = 1; i <= 5000; i++)
                {'tag': 'Node $i', 'type': 'vless', 'delay': 100},
            ],
          },
        ],
        'hideTimeout': false,
        'sortByDelay': false,
        'tcpTesting': true,
        'testDone': 2222,
        'testTotal': 5000,
      };
    await tester.pumpWidget(
      MaterialApp(
        home: Scaffold(
          body: GroupSheet(
            snap: snap,
            groupTag: '节点选择',
            onSelect: (_, _) {},
            onToggleSort: () {},
            onToggleHide: () {},
            onToggleFavorite: (_) {},
            onRefresh: () async {},
          ),
        ),
      ),
    );
    await tester.pump();
    await tester.pump();
    expect(tester.takeException(), isNull);
    final built = find
        .byWidgetPredicate(
          (w) =>
              w.key is ValueKey &&
              '${(w.key as ValueKey).value}'.startsWith('member-row-'),
        )
        .evaluate()
        .length;
    expect(built, lessThan(60));
    expect(
      find.byKey(const ValueKey('member-row-节点选择-Node 4000')),
      findsOneWidget,
    );
    // 测速进度在表头副标题
    expect(find.textContaining('2222/5000'), findsOneWidget);
  });
}
