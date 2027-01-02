import 'dart:io';

import 'package:flutter_test/flutter_test.dart';

// v1.23：多选双状态叠加重影修复。勾圆与空圆瞬间互斥
// 切换，禁止 AnimatedSwitcher 交叉淡化同屏；底部多选
// 栏只滑不淡、文字单份渲染。
void main() {
  final src = File('lib/main.dart').readAsStringSync();

  String slice(String start, String end) {
    final i = src.indexOf(start);
    expect(i, greaterThanOrEqualTo(0), reason: 'missing $start');
    final j = src.indexOf(end, i);
    expect(j, greaterThan(i), reason: 'missing $end');
    return src.substring(i, j);
  }

  test('勾圆瞬间互斥，无交叉淡化', () {
    final body = slice(
      'Widget _checkCircle(BuildContext context, bool picked)',
      'Widget guideArrow',
    );
    expect(body, isNot(contains('AnimatedSwitcher')));
    expect(body, isNot(contains('FadeTransition')));
    expect(body, isNot(contains('ScaleTransition')));
    expect(body, contains('Icons.check_circle'));
    expect(body, contains('Icons.radio_button_unchecked'));
  });

  test('节点成员选中勾瞬间互斥', () {
    final i = src.indexOf("ValueKey('member-check')");
    expect(i, greaterThan(0));
    final around = src.substring(i - 400, i);
    expect(around, isNot(contains('AnimatedSwitcher')));
  });

  test('多选栏只滑不淡', () {
    final body = slice(
      '多选栏与导航栏同位置替换',
      "ValueKey(multi ? 'multi-bar' : 'nav-bar')",
    );
    expect(body, contains('SlideTransition'));
    expect(body, isNot(contains('FadeTransition')));
  });

  test('底部栏文字单份渲染（普通 Text，无切换动画）', () {
    for (final key in ["t('selectedN')", "t('deselectAll') : t('selectAll')"]) {
      expect(src, contains(key));
    }
  });
}
