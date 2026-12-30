import 'package:flutter_test/flutter_test.dart';
import 'package:proxy/main.dart';

void main() {
  // 底栏 4 项、每项 74dp：首页[0,74) 配置[74,148) 规则[148,222) 设置[222,296)
  const itemW = 74.0;
  const count = 4;

  test('页签定位左右对称：左滑回退逐格命中', () {
    expect(navPosAt(259, itemW, count), 3); // 设置中心
    expect(navPosAt(221, itemW, count), 2); // 刚越过左边界 -> 规则
    expect(navPosAt(185, itemW, count), 2); // 规则中心
    expect(navPosAt(111, itemW, count), 1); // 配置中心
    expect(navPosAt(37, itemW, count), 0); // 首页中心
    expect(navPosAt(-50, itemW, count), 0); // 左端钳制
    expect(navPosAt(999, itemW, count), 3); // 右端钳制
  });

  test('快速左滑：长按未到期先移动也要进入滑动（v0.56 左滑死掉根因）', () {
    // 按下设置(259)，120ms 内左移到规则(185)：移动 74px
    expect(
      navSlideShouldActivate(movedPx: -74, heldMs: 120),
      isTrue,
      reason: '旧实现长按识别器移动超容差即取消且无拖动兜底，快速左滑无响应',
    );
    // 快速右滑同理
    expect(navSlideShouldActivate(movedPx: 74, heldMs: 120), isTrue);
    // 中间页左滑一格
    expect(navSlideShouldActivate(movedPx: -40, heldMs: 90), isTrue);
  });

  test('长按停留进入滑动；普通点按不进入（不放大）', () {
    expect(navSlideShouldActivate(movedPx: 0, heldMs: 300), isTrue);
    expect(navSlideShouldActivate(movedPx: 3, heldMs: 80), isFalse);
    expect(navSlideShouldActivate(movedPx: -5, heldMs: 150), isFalse);
  });
}
