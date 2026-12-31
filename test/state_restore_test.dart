import 'package:flutter_test/flutter_test.dart';
import 'package:proxy/main.dart';

void main() {
  group('冷启动页签恢复 restoredNavPage', () {
    test('记住的页可见就回原页', () {
      expect(restoredNavPage(2, [0, 1, 2, 3]), 2);
      expect(restoredNavPage(3, [0, 3]), 3);
      expect(restoredNavPage(0, [0, 1, 2, 3]), 0);
    });
    test('记住的页被菜单栏显示关掉回首页', () {
      expect(restoredNavPage(1, [0, 2, 3]), 0);
      expect(restoredNavPage(2, [3]), 0);
    });
    test('越界存值回首页', () {
      expect(restoredNavPage(9, [0, 1, 2, 3]), 0);
      expect(restoredNavPage(-1, [0, 1, 2, 3]), 0);
    });
  });
}
