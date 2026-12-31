import 'package:flutter_test/flutter_test.dart';
import 'package:proxy/main.dart';

void main() {
  group('首页卡片顺序 cardOrderOf', () {
    Snap snap(String v) => Snap()..m = {'cardOrder': v};
    test('默认流量活跃上开关下', () {
      expect(cardOrderOf(snap('')), ['speed', 'live', 'control']);
      expect(cardOrderOf(Snap()), ['speed', 'live', 'control']);
    });
    test('自定义顺序保留', () {
      expect(cardOrderOf(snap('control,speed,live')),
          ['control', 'speed', 'live']);
    });
    test('缺项补齐重项去重坏值丢弃', () {
      expect(cardOrderOf(snap('live,live,bogus')), ['live', 'speed', 'control']);
    });
  });
}
