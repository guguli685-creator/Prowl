import 'package:flutter_test/flutter_test.dart';
import 'package:proxy/main.dart';

void main() {
  test('同心公式：内半径 = 外半径 − 内距，最小 4 不负数', () {
    expect(concentricInnerRadius(32, 6), 26);
    expect(concentricInnerRadius(32, 10), 22);
    expect(concentricInnerRadius(24, 8), 16); // 卡24/内嵌16
    expect(concentricInnerRadius(10, 20), 4); // 减过头留最小
    expect(concentricInnerRadius(0, 6), 4);
    expect(concentricInnerRadius(double.nan, 6), 4);
    expect(concentricInnerRadius(32, double.nan), 32);
  });

  test('底栏胶囊四边等距同心（旧版上下10左右6不同心）', () {
    // 悬浮栏高64、格宽74、文字撑开内距6
    final g = navCapsuleGeometry(barH: 64, itemW: 74, inset: 6);
    expect(g.outerR, 32);
    expect(g.capsuleH, 52);
    expect(g.capsuleW, 62);
    expect(g.innerR, 26);
    expect(g.innerR, g.capsuleH / 2);
    // 四边距：上=下=内距，左=右=内距（边缘格距外框）
    expect((64 - g.capsuleH) / 2, closeTo(g.inset, 0.001));
    expect((74 - g.capsuleW) / 2, g.inset);
    // 关撑开内距10
    final g2 = navCapsuleGeometry(barH: 64, itemW: 74, inset: 10);
    expect(g2.capsuleH, 44);
    expect(g2.capsuleW, 54);
    expect(g2.innerR, 22);
    // 贴底栏高68
    final g3 = navCapsuleGeometry(barH: 68, itemW: 98, inset: 10);
    expect(g3.capsuleH, 48);
    expect(g3.innerR, g3.capsuleH / 2);
  });

  test('几何动态：栏高/格宽变了自动跟，极端值不崩', () {
    for (final barH in [0.0, 20.0, 56.0, 64.0, 80.0]) {
      for (final itemW in [0.0, 30.0, 62.0, 74.0, 120.0]) {
        final g = navCapsuleGeometry(barH: barH, itemW: itemW, inset: 6);
        expect(g.capsuleW, greaterThanOrEqualTo(0));
        expect(g.capsuleH, greaterThanOrEqualTo(0));
        expect(g.innerR.isFinite, isTrue);
        if (g.capsuleH > 8) expect(g.innerR, closeTo(g.capsuleH / 2, 0.001));
      }
    }
    final nan = navCapsuleGeometry(
      barH: double.nan,
      itemW: double.nan,
      inset: double.nan,
    );
    expect(nan.capsuleW, 0);
    expect(nan.innerR.isFinite, isTrue);
  });

  test('格宽黄金比例，胶囊包住图标文字', () {
    expect(navOptimalInset(64), closeTo(6, 0.01));
    expect(navOptimalInset(52), closeTo(4.875, 0.01));
    expect(navOptimalInset(0), 0);
    expect(navOptimalInset(double.nan), 0);
    // 有字：栏高64 格82
    final g = navCapsuleGeometry(
      barH: 64,
      itemW: navGoldenItemW(64),
      inset: navOptimalInset(64),
    );
    expect(g.capsuleH, closeTo(52, 0.01));
    // 图标22+文字14.4 整组在胶囊内留呼吸
    expect(g.capsuleH, greaterThan(22 + 14.4 + 8));
    expect((64 - g.capsuleH) / 2, closeTo(g.inset, 0.001));
    expect((navGoldenItemW(64) - g.capsuleW) / 2, closeTo(g.inset, 0.001));
    // 无字：栏高52 格66
    final g2 = navCapsuleGeometry(
      barH: 52,
      itemW: navGoldenItemW(52),
      inset: navOptimalInset(52),
    );
    expect(g2.capsuleH, closeTo(42.25, 0.01));
    // 关撑开：格78 仍顺
    final g3 = navCapsuleGeometry(
      barH: 64,
      itemW: navGoldenItemW(64),
      inset: navOptimalInset(64),
    );
    expect(g3.capsuleH, closeTo(52, 0.01));
  });

  test('底窗圆角跟系统屏幕圆角，读不到回退28，极端钳制', () {
    expect(sheetRadiusForScreenRadius(null), 28);
    expect(sheetRadiusForScreenRadius(0), 28);
    expect(sheetRadiusForScreenRadius(-1), 28);
    expect(sheetRadiusForScreenRadius(double.nan), 28);
    expect(sheetRadiusForScreenRadius(24), 24);
    expect(sheetRadiusForScreenRadius(30), 30);
    expect(sheetRadiusForScreenRadius(8), 20);
    expect(sheetRadiusForScreenRadius(60), 36);
  });
}
