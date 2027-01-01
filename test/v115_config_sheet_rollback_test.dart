import 'package:material_ui/material_ui.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:proxy/main.dart';

void main() {
  testWidgets('config sheet: import rows, edit pencil, no stacking', (
    tester,
  ) async {
    tester.view.physicalSize = const Size(360, 800);
    tester.view.devicePixelRatio = 1;
    addTearDown(tester.view.reset);
    final calls = <MethodCall>[];
    const channel = MethodChannel('com.jamie.proxy/methods');
    tester.binding.defaultBinaryMessenger.setMockMethodCallHandler(channel, (
      call,
    ) async {
      calls.add(call);
      return call.method == 'getSnapshot' ? <dynamic, dynamic>{} : 'ok';
    });
    addTearDown(
      () => tester.binding.defaultBinaryMessenger.setMockMethodCallHandler(
        channel,
        null,
      ),
    );
    debugSetSnapForTest({
      'selectedConfigId': 'c1',
      'configs': [
        {
          'id': 'c1',
          'name': 'Kitty Network',
          'isSub': true,
          'nodeCount': 12,
          'subInfo': 'upload=1073741824;download=0;total=10737418240;expire=1893456000',
        },
        {'id': 'c2', 'name': 'Local One', 'isSub': false, 'nodeCount': 3},
      ],
    });
    late BuildContext homeCtx;
    await tester.pumpWidget(
      MaterialApp(
        home: Scaffold(
          body: Builder(
            builder: (context) {
              homeCtx = context;
              return TextButton(
                onPressed: () => showConfigSheet(context),
                child: const Text('open'),
              );
            },
          ),
        ),
      ),
    );
    await tester.tap(find.text('open'));
    await tester.pumpAndSettle();
    // 重复触发不叠层（单实例守卫保留）
    showConfigSheet(homeCtx);
    showConfigSheet(homeCtx);
    await tester.pumpAndSettle();

    // 一个窗口、一个手柄、顶栏三个点悬浮菜单导入（v1.18）
    expect(find.byKey(const ValueKey('config-sheet')), findsOneWidget);
    expect(find.byKey(const ValueKey('sheet-handle')), findsOneWidget);
    expect(find.byKey(const ValueKey('config-import-menu')), findsOneWidget);
    expect(find.text(t('importFile')), findsNothing);
    // 顶栏三个点；每行铅笔进编辑（v1.17 Jamie 要求补回）
    expect(find.byIcon(Icons.more_horiz), findsOneWidget);
    expect(find.byKey(const ValueKey('config-edit-c1')), findsOneWidget);
    expect(find.byKey(const ValueKey('config-edit-c2')), findsOneWidget);
    expect(find.textContaining('· 1/2'), findsNothing);
    // 当前配置打勾，高度随配置数（不是固定八成高 640）
    expect(find.byKey(const ValueKey('config-check')), findsOneWidget);
    final sheetH = tester
        .getSize(find.byKey(const ValueKey('config-sheet')))
        .height;
    expect(sheetH, lessThan(640));
    expect(sheetH, lessThan(400));
    // 系统 sheet 层隐形（防叠层保留）
    final sheetWidget = tester.widget<BottomSheet>(find.byType(BottomSheet));
    expect(sheetWidget.showDragHandle, isFalse);
    expect(sheetWidget.backgroundColor, Colors.transparent);
    // 可上拉展开、无吸附（v1.19）
    final draggable = tester.widget<DraggableScrollableSheet>(
      find.byType(DraggableScrollableSheet),
    );
    expect(draggable.snap, isFalse);
    expect(draggable.maxChildSize, greaterThan(draggable.initialChildSize));
    // 三个点在小白条右侧，不重叠
    final handleC = tester.getCenter(find.byKey(const ValueKey('sheet-handle')));
    final dotsC = tester.getCenter(
      find.byKey(const ValueKey('config-import-menu')),
    );
    expect(dotsC.dx, greaterThan(handleC.dx + 100));

    // 非多选态无完成/删除栏（长按才进多选，v1.17）
    expect(find.byKey(const ValueKey('config-sheet-done')), findsNothing);
    expect(find.byKey(const ValueKey('config-sheet-delete')), findsNothing);

    // 点选真切换并关窗
    await tester.tap(find.byKey(const ValueKey('config-row-c2')));
    await tester.pumpAndSettle();
    final select = calls.where((c) => c.method == 'selectConfig');
    expect(select, isNotEmpty);
    expect((select.last.arguments as Map)['id'], 'c2');
    expect(find.byKey(const ValueKey('config-sheet')), findsNothing);

    // 关窗后守卫释放，可再开仍单层
    await tester.tap(find.text('open'));
    await tester.pumpAndSettle();
    expect(find.byKey(const ValueKey('config-sheet')), findsOneWidget);
    expect(find.byKey(const ValueKey('sheet-handle')), findsOneWidget);
    Navigator.of(homeCtx).pop();
    await tester.pumpAndSettle();
  });
}
