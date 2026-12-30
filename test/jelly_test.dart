import 'package:flutter_test/flutter_test.dart';
import 'package:proxy/main.dart';

void main() {
  test('safeClampD 上下限反转/NaN 不抛（v0.52 底栏崩溃根因）', () {
    // screenW 瞬态 0：clamp(0, -32) 原生抛 Invalid argument
    expect(safeClampD(296, 0, -32), 0);
    expect(safeClampD(296, 0, 0), 0);
    expect(safeClampD(double.nan, 0, 1), 0);
    expect(safeClampD(5, double.nan, double.nan), 0);
    expect(safeClampD(5, 0, 10), 5);
    expect(safeClampD(-3, 0, 10), 0);
    expect(safeClampD(99, 0, 10), 10);
    // 极窄屏 barW：菜单 2-4 项 x 74，屏宽 0/20/100 都不抛且不为负
    for (final screenW in [0.0, 20.0, 32.0, 100.0, 360.0]) {
      for (final n in [2, 3, 4]) {
        final barW = safeClampD(n * 74.0, 0.0, screenW - 32);
        expect(barW, greaterThanOrEqualTo(0));
        expect(barW, lessThanOrEqualTo(screenW > 32 ? screenW - 32 : 0));
      }
    }
  });

  test('safeClampI 上下限反转不抛', () {
    expect(safeClampI(3, 0, -1), 0);
    expect(safeClampI(3, 0, 2), 2);
    expect(safeClampI(-1, 0, 2), 0);
  });

  test('果冻拉伸随速度增大且钳制', () {
    expect(jellyStretchForVelocity(0), 0);
    expect(jellyStretchForVelocity(336), closeTo(0.12, 0.001));
    expect(jellyStretchForVelocity(1400), 0.24);
    expect(jellyStretchForVelocity(-1400), jellyStretchForVelocity(1400));
    expect(jellyStretchForVelocity(99999), 0.24);
    expect(jellyStretchForVelocity(double.nan), 0);
  });

  test('果冻弹簧放大过冲后停稳回 1', () {
    final spring = JellySpring(1, stiffness: 170, damping: 13);
    var peak = 1.0;
    // 长按放大到 1.34
    for (var i = 0; i < 240; i++) {
      spring.step(1 / 60, 1.34);
      if (spring.x > peak) peak = spring.x;
    }
    expect(peak, greaterThan(1.34)); // 过冲 = 果冻感
    expect(spring.x, closeTo(1.34, 0.01));
    // 松手回 1 并停稳
    var minAfter = 1.34;
    for (var i = 0; i < 600 && !spring.settled(1); i++) {
      spring.step(1 / 60, 1);
      if (spring.x < minAfter) minAfter = spring.x;
    }
    expect(minAfter, lessThan(1.0)); // 回弹过冲到 1 以下
    expect(spring.settled(1), isTrue);
  });

  test('快速来回滑弹簧不发散', () {
    final spring = JellySpring(0, stiffness: 260, damping: 15);
    for (var i = 0; i < 1200; i++) {
      final target = (i ~/ 6).isEven ? 0.24 : 0.0;
      spring.step(0.033, target);
      expect(spring.x.isFinite, isTrue);
      expect(spring.x.abs(), lessThan(0.6));
    }
  });
}
