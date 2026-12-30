import 'package:flutter_test/flutter_test.dart';
import 'package:proxy/main.dart';

void main() {
  test('节点名简化：去技术标签段，留国旗地区编号倍率', () {
    expect(shortNodeName('🇸🇬新加坡高速05|BGP|CTCUC|0.5x'), '🇸🇬 新加坡高速05 · 0.5x');
    expect(shortNodeName('🇯🇵日本东京01|IPLC|2x'), '🇯🇵 日本东京01 · 2x');
    expect(shortNodeName('🇺🇸 美国洛杉矶 03 | BGP'), '🇺🇸 美国洛杉矶 03');
    expect(shortNodeName('香港节点07|0.8X|CMI'), '香港节点07 · 0.8X');
  });

  test('无竖线原样，国旗保留', () {
    expect(shortNodeName('🇰🇷韩国首尔01'), '🇰🇷韩国首尔01');
    expect(shortNodeName('My Node 01'), 'My Node 01');
    expect(shortNodeName('DIRECT'), 'DIRECT');
    expect(shortNodeName(''), '');
  });

  test('简化后重名加回区分段，不一模一样', () {
    final out = shortNodeNames([
      '🇸🇬新加坡高速05|BGP|0.5x',
      '🇸🇬新加坡高速05|IPLC|0.5x',
      '🇸🇬新加坡高速06|BGP|0.5x',
    ]);
    expect(out[0], isNot(out[1]));
    expect(out[0], contains('BGP'));
    expect(out[1], contains('IPLC'));
    expect(out[2], '🇸🇬 新加坡高速06 · 0.5x'); // 不重名不加段
    // 首段也相同、靠第二段之后区分
    final out2 = shortNodeNames(['节点01|BGP|A线', '节点01|BGP|B线']);
    expect(out2[0], isNot(out2[1]));
  });
}
