import 'package:flutter_test/flutter_test.dart';
import 'package:material_ui/material_ui.dart';
import 'package:proxy/main.dart';

Widget _app(Widget home, {bool reduced = false}) => MaterialApp(
  builder: (context, child) => MediaQuery(
    data: MediaQuery.of(context).copyWith(disableAnimations: reduced),
    child: child!,
  ),
  home: home,
);

void main() {
  test('动效 token：时长 150–350ms、曲线端点、减弱动效归零', () {
    final durations = [
      ProwlMotion.press,
      ProwlMotion.fast,
      ProwlMotion.base,
      ProwlMotion.page,
      ProwlMotion.pageReverse,
      ProwlMotion.sheet,
      ProwlMotion.sheetReverse,
      ProwlMotion.dialog,
    ];
    for (final d in durations) {
      expect(d.inMilliseconds, inInclusiveRange(150, 350));
      expect(ProwlMotion.durationFor(true, d), Duration.zero);
      expect(ProwlMotion.durationFor(false, d), d);
    }
    for (final c in [
      ProwlMotion.emphasized,
      ProwlMotion.emphasizedDecelerate,
      ProwlMotion.emphasizedAccelerate,
      ProwlMotion.spring,
    ]) {
      expect(c.transform(0), 0);
      expect(c.transform(1), closeTo(1, 0.001));
    }
    // 弹性曲线中途轻过冲（胶囊/分段落位果冻感）
    expect(ProwlMotion.spring.transform(0.7), greaterThan(1));
  });

  test('果冻速度衰减：手指停住拉伸放松', () {
    expect(jellyDecayedVelocity(1000, 0), 1000);
    expect(jellyDecayedVelocity(1000, 0.2), lessThan(400));
    expect(jellyDecayedVelocity(-1000, 1), closeTo(0, 10));
  });

  testWidgets('分段胶囊：选中药丸滑动、点按真切换、按压缩放', (tester) async {
    var selected = 0;
    await tester.pumpWidget(
      _app(
        Scaffold(
          body: StatefulBuilder(
            builder: (context, setState) => Padding(
              padding: const EdgeInsets.all(16),
              child: segmentedCapsule<int>(
                options: const [(0, '智能'), (1, '全局'), (2, '直连')],
                selected: selected,
                onChanged: (v) => setState(() => selected = v),
              ),
            ),
          ),
        ),
      ),
    );
    final pill = find.byKey(const ValueKey('segmented-pill'));
    final startX = tester.getTopLeft(pill).dx;
    await tester.tap(find.text('直连'));
    await tester.pump();
    await tester.pump(const Duration(milliseconds: 80));
    final midX = tester.getTopLeft(pill).dx;
    expect(selected, 2);
    expect(midX, greaterThan(startX)); // 滑动中途
    await tester.pumpAndSettle();
    final endX = tester.getTopLeft(pill).dx;
    expect(endX, greaterThan(midX));
    // 药丸落在第三段（总宽 800-32-8=760，三段各约 253）
    expect(endX - startX, closeTo(2 * 760 / 3, 2));

    // 按压反馈：按下未松时缩放 <1
    final gesture = await tester.startGesture(
      tester.getCenter(find.text('智能')),
    );
    await tester.pump(const Duration(milliseconds: 160));
    final scales = tester
        .widgetList<AnimatedScale>(find.byType(AnimatedScale))
        .map((w) => w.scale)
        .toList();
    expect(scales.any((v) => v < 1), isTrue);
    await gesture.up();
    await tester.pumpAndSettle();
  });

  testWidgets('分段胶囊减弱动效：药丸直接到位无滑动中途', (tester) async {
    var selected = 0;
    await tester.pumpWidget(
      _app(
        Scaffold(
          body: StatefulBuilder(
            builder: (context, setState) => Padding(
              padding: const EdgeInsets.all(16),
              child: segmentedCapsule<int>(
                options: const [(0, '智能'), (1, '全局')],
                selected: selected,
                onChanged: (v) => setState(() => selected = v),
              ),
            ),
          ),
        ),
        reduced: true,
      ),
    );
    final pill = find.byKey(const ValueKey('segmented-pill'));
    final startX = tester.getTopLeft(pill).dx;
    await tester.tap(find.text('全局'));
    await tester.pump();
    expect(tester.getTopLeft(pill).dx, greaterThan(startX + 300));
  });

  testWidgets('子页进出减弱动效：零时长直接到位、返回直接回', (tester) async {
    await tester.pumpWidget(
      _app(const Scaffold(body: RulesPage()), reduced: true),
    );
    await tester.pump();
    await tester.tap(find.byIcon(Icons.tune_outlined));
    await tester.pump(); // 不等动画：一帧内详情已在
    expect(find.byType(Switch), findsNWidgets(10));
    await tester.tap(find.byType(BackButton));
    await tester.pump();
    await tester.pump();
    expect(find.byType(Switch), findsNWidgets(4));
  });

  testWidgets('子页全宽推入不重影：中途底层视差、中途返回可打断', (tester) async {
    await tester.pumpWidget(_app(const Scaffold(body: RulesPage())));
    await tester.pump();
    await tester.tap(find.byIcon(Icons.tune_outlined));
    await tester.pump();
    await tester.pump(const Duration(milliseconds: 120));
    // 推入中途：详情页还没到位（返回键不在左缘），规则页已被覆盖大半
    expect(tester.getTopLeft(find.byType(BackButton)).dx, greaterThan(40));
    // 中途打断返回，从当前位置反向滑回，不卡不叠
    await tester.tap(find.byType(BackButton));
    await tester.pumpAndSettle();
    expect(find.byType(Switch), findsNWidgets(4));
    expect(find.byType(BackButton), findsNothing);
    // 完整进出同样顺
    await tester.tap(find.byIcon(Icons.tune_outlined));
    await tester.pumpAndSettle();
    expect(find.byType(Switch), findsNWidgets(10));
    expect(tester.getTopLeft(find.byType(BackButton)).dx, lessThan(40));
    await tester.tap(find.byType(BackButton));
    await tester.pump(const Duration(milliseconds: 120));
    expect(find.byType(BackButton), findsOneWidget); // 滑出中途仍在
    await tester.pumpAndSettle();
    expect(find.byType(Switch), findsNWidgets(4));
  });

  testWidgets('底栏果冻：无滤镜层，长按滑动胶囊跟手放大，松手落位', (tester) async {
    await tester.pumpWidget(_app(const Shell()));
    await tester.pump(const Duration(milliseconds: 100));
    expect(find.byType(BackdropFilter), findsNothing); // 待机干净

    final capsule = find.byKey(const ValueKey('nav-capsule'));
    final homeCenter = tester.getCenter(find.byIcon(Icons.home));
    final gesture = await tester.startGesture(homeCenter);
    await tester.pump(const Duration(milliseconds: 650)); // 长按成立
    await gesture.moveBy(const Offset(80, 0));
    await tester.pump(const Duration(milliseconds: 120));
    // 滑动期无任何滤镜层，胶囊果冻放大
    expect(find.byType(BackdropFilter), findsNothing);
    final capsuleTransform = tester.widget<Transform>(
      find.descendant(
        of: find.byKey(const ValueKey('nav-capsule')),
        matching: find.byType(Transform),
      ),
    );
    expect(capsuleTransform.transform.getMaxScaleOnAxis(), greaterThan(1.05));
    final dragLeft = tester.getTopLeft(capsule).dx;
    expect(dragLeft, greaterThan(30)); // 胶囊跟随手指右移

    await gesture.up();
    // 弹簧收回停稳（点阵 repeat 动画，
    // 不能 pumpAndSettle，手动步进）
    for (var i = 0; i < 30; i++) {
      await tester.pump(const Duration(milliseconds: 50));
    }
    expect(find.byType(BackdropFilter), findsNothing);
    expect(tester.takeException(), isNull);
  });

  testWidgets('底栏减弱动效：长按滑动不放大，胶囊跟手，松手吸附切页', (tester) async {
    await tester.pumpWidget(_app(const Shell(), reduced: true));
    await tester.pump(const Duration(milliseconds: 100));
    final capsule = find.byKey(const ValueKey('nav-capsule'));
    final startLeft = tester.getTopLeft(capsule).dx;
    final homeCenter = tester.getCenter(find.byIcon(Icons.home));
    final gesture = await tester.startGesture(homeCenter);
    await tester.pump(const Duration(milliseconds: 650));
    await gesture.moveBy(const Offset(240, 0));
    await tester.pump(const Duration(milliseconds: 50));
    expect(find.byType(BackdropFilter), findsNothing);
    expect(tester.getTopLeft(capsule).dx, greaterThan(startLeft + 100));
    await gesture.up();
    await tester.pump(const Duration(milliseconds: 50));
    expect(find.byType(BackdropFilter), findsNothing);
    expect(tester.takeException(), isNull);
  });
}
