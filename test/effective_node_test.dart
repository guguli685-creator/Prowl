import 'package:flutter_test/flutter_test.dart';
import 'package:proxy/main.dart';

void main() {
  final groups = [
    {
      'tag': '节点选择',
      'selected': '自动选择',
      'items': [
        {'tag': '自动选择', 'type': 'selector', 'current': '🇯🇵日本东京04|BGP|0.1x'},
        {'tag': '🇸🇬新加坡高速03|BGP|0.5x', 'type': 'vless'},
      ],
    },
  ];
  group('手动自动节点显示 resolveDisplayNode', () {
    test('选自动显示自动落点', () {
      expect(resolveDisplayNode('自动选择', groups), '🇯🇵日本东京04|BGP|0.1x');
      expect(resolveDisplayNode('节点选择', groups), '🇯🇵日本东京04|BGP|0.1x');
    });
    test('选手动显示手动节点', () {
      expect(resolveDisplayNode('🇸🇬新加坡高速03|BGP|0.5x', groups),
          '🇸🇬新加坡高速03|BGP|0.5x');
    });
    test('自动落点变显示跟着变', () {
      final g2 = [
        {
          'tag': '节点选择',
          'selected': '自动选择',
          'items': [
            {'tag': '自动选择', 'type': 'selector', 'current': '🇺🇸美国02|0.1x'},
          ],
        },
      ];
      expect(resolveDisplayNode('自动选择', g2), '🇺🇸美国02|0.1x');
    });
    test('effectiveNodeName 出口优先直连 DIRECT', () {
      expect(effectiveNodeName('自动选择', '🇯🇵日本东京04', groups),
          '🇯🇵日本东京04');
      expect(effectiveNodeName('自动选择', 'direct', groups), 'DIRECT');
      expect(effectiveNodeName('自动选择', '', groups), '🇯🇵日本东京04|BGP|0.1x');
    });
  });
}
