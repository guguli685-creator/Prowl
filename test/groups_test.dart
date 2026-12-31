import 'package:material_ui/material_ui.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:proxy/main.dart';

Map<String, dynamic> _group(
  String tag,
  String kind,
  String selected,
  List<Map<String, Object>> items,
) => {
  'tag': tag,
  'kind': kind,
  'selected': selected,
  'delay': 116,
  'total': items.length,
  'items': items,
};

void main() {
  final groups = [
    _group('节点选择', 'selector', '自动选择', [
      {'tag': '自动选择', 'type': 'urltest', 'delay': 116, 'current': 'JP01'},
      {'tag': 'direct', 'type': 'direct', 'delay': 180},
      {'tag': 'JP01', 'type': 'vless', 'delay': 116},
      {
        'tag': 'Very Long Node Name For Wrapping 01',
        'type': 'vless',
        'delay': 200,
      },
      {'tag': 'DEAD01', 'type': 'vless', 'delay': -1},
    ]),
    _group('AI服务', 'selector', 'US01', [
      {'tag': 'US01', 'type': 'vless', 'delay': 244},
    ]),
    _group('故障转移', 'fallback', 'JP01', [
      {'tag': 'JP01', 'type': 'vless', 'delay': 116},
      {'tag': 'US01', 'type': 'vless', 'delay': 244},
    ]),
  ];

  testWidgets('group list: rows only, tap opens sheet callback', (
    tester,
  ) async {
    tester.view.physicalSize = const Size(360, 1600);
    tester.view.devicePixelRatio = 1;
    addTearDown(tester.view.reset);
    String? opened;
    await tester.pumpWidget(
      MaterialApp(
        home: Scaffold(
          body: MediaQuery(
            data: const MediaQueryData(
              size: Size(360, 1600),
              textScaler: TextScaler.linear(1.6),
            ),
            child: SingleChildScrollView(
              child: GroupListCard(
                groups: groups,
                hiddenCounts: const {'节点选择': 1},
                onOpenGroup: (t) => opened = t,
              ),
            ),
          ),
        ),
      ),
    );
    await tester.pump();
    expect(tester.takeException(), isNull);
    expect(find.byKey(const ValueKey('group-row-节点选择')), findsOneWidget);
    expect(find.byKey(const ValueKey('group-row-AI服务')), findsOneWidget);
    expect(find.byKey(const ValueKey('group-row-故障转移')), findsOneWidget);
    // v0.41 化繁为简：组行不再堆类型/可见总数，只留延迟
    expect(find.text('Selector'), findsNothing);
    expect(find.text('Fallback'), findsNothing);
    expect(find.textContaining('/'), findsNothing);
    expect(find.text('116 ms'), findsNWidgets(3));
    // v0.87 箭头表达：组行尾 chevron 提示可进入
    expect(find.byIcon(Icons.chevron_right), findsWidgets);
    // 首页不再内嵌成员
    expect(find.byKey(const ValueKey('member-row-节点选择-JP01')), findsNothing);
    final titleSize = tester.getSize(
      find.byKey(const ValueKey('group-title-节点选择')),
    );
    expect(titleSize.width, greaterThan(titleSize.height));
    await tester.tap(find.byKey(const ValueKey('group-row-AI服务')));
    expect(opened, 'AI服务');
  });

  testWidgets('group sheet: members, sort/test/select/hidden all fire', (
    tester,
  ) async {
    tester.view.physicalSize = const Size(360, 800);
    tester.view.devicePixelRatio = 1;
    addTearDown(tester.view.reset);
    final snap = Snap()
      ..m = {'groups': groups, 'hideTimeout': true, 'sortByDelay': true};
    String? selectedGroup;
    String? selectedTag;
    var sortToggled = false;
    var hideToggled = false;
    String? favToggled;
    await tester.pumpWidget(
      MaterialApp(
        home: Scaffold(
          body: GroupSheet(
            snap: snap,
            groupTag: '节点选择',
            onSelect: (g, t) {
              selectedGroup = g;
              selectedTag = t;
            },
            onToggleSort: () => sortToggled = true,
            onToggleHide: () => hideToggled = true,
            onToggleFavorite: (t) => favToggled = t,
            onRefresh: () async {},
          ),
        ),
      ),
    );
    await tester.pumpAndSettle();
    expect(tester.takeException(), isNull);
    expect(find.byKey(const ValueKey('sheet-title')), findsOneWidget);
    expect(find.text('Selector'), findsNothing);
    // 成员在窗口内，超时节点被隐藏并有计数行
    expect(find.byKey(const ValueKey('member-row-节点选择-JP01')), findsOneWidget);
    expect(find.byKey(const ValueKey('member-row-节点选择-DEAD01')), findsNothing);
    expect(find.byKey(const ValueKey('sheet-hidden')), findsOneWidget);
    // 测速已删；搜索/排序/反灰小眼睛保留且真触发
    expect(find.byKey(const ValueKey('sheet-search')), findsOneWidget);
    expect(find.byKey(const ValueKey('sheet-test')), findsNothing);
    expect(find.byKey(const ValueKey('sheet-hide')), findsOneWidget);
    expect(find.text('1 timed-out nodes'), findsOneWidget);
    await tester.tap(find.byKey(const ValueKey('sheet-sort')));
    expect(sortToggled, isTrue);
    await tester.tap(find.byKey(const ValueKey('sheet-hide')));
    expect(hideToggled, isTrue);
    // 点节点真切换，勾立即更新
    await tester.tap(find.byKey(const ValueKey('member-row-节点选择-JP01')));
    await tester.pump();
    expect(selectedGroup, '节点选择');
    expect(selectedTag, 'JP01');
    // 长按节点弹收藏菜单，点收藏真触发
    await tester.longPress(find.byKey(const ValueKey('member-row-节点选择-JP01')));
    await tester.pumpAndSettle();
    expect(find.byKey(const ValueKey('favorite-toggle')), findsOneWidget);
    await tester.tap(find.byKey(const ValueKey('favorite-toggle')));
    await tester.pumpAndSettle();
    expect(favToggled, 'JP01');
    // 展开超时分类卡，卡内全是超时节点
    await tester.tap(find.byKey(const ValueKey('sheet-hidden')));
    await tester.pumpAndSettle();
    expect(
      find.byKey(const ValueKey('member-row-节点选择-DEAD01')),
      findsOneWidget,
    );
    expect(tester.takeException(), isNull);
  });

  testWidgets('group sheet: fixed height, pull refresh, barrier dismiss', (
    tester,
  ) async {
    tester.view.physicalSize = const Size(360, 800);
    tester.view.devicePixelRatio = 1;
    addTearDown(tester.view.reset);
    final snap = Snap()
      ..m = {'groups': groups, 'hideTimeout': true, 'sortByDelay': true};
    var refreshed = 0;
    await tester.pumpWidget(
      MaterialApp(
        home: Scaffold(
          body: Builder(
            builder: (ctx) => TextButton(
              onPressed: () => showModalBottomSheet<void>(
                context: ctx,
                isScrollControlled: true,
                backgroundColor: Colors.transparent,
                builder: (_) => GroupSheet(
                  snap: snap,
                  groupTag: '节点选择',
                  onSelect: (_, _) {},
                  onToggleSort: () {},
                  onToggleHide: () {},
                  onToggleFavorite: (_) {},
                  onRefresh: () async => refreshed++,
                ),
              ),
              child: const Text('open'),
            ),
          ),
        ),
      ),
    );
    await tester.tap(find.text('open'));
    await tester.pumpAndSettle();
    final h1 = tester
        .getSize(find.byKey(const ValueKey('group-sheet-fixed')))
        .height;
    expect(h1, closeTo(640, 1));
    // 下拉列表真刷新
    await tester.fling(
      find.byKey(const ValueKey('sheet-refresh')),
      const Offset(0, 300),
      1000,
    );
    await tester.pumpAndSettle();
    expect(refreshed, greaterThan(0));
    // 高度不跳
    final h2 = tester
        .getSize(find.byKey(const ValueKey('group-sheet-fixed')))
        .height;
    expect(h2, h1);
    // 点空白遮罩返回
    await tester.tapAt(const Offset(180, 60));
    await tester.pumpAndSettle();
    expect(find.byKey(const ValueKey('group-sheet-fixed')), findsNothing);
  });
}
