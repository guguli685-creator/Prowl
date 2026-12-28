import 'package:flutter_test/flutter_test.dart';
import 'package:proxy/main.dart';

void main() {
  test('sort by delay: pinned top, asc, untested before timeout, stable', () {
    final items = [
      {'tag': 'US01', 'type': 'vless', 'delay': 605},
      {'tag': 'auto', 'type': 'urltest', 'delay': 605},
      {'tag': 'SG01', 'type': 'vless', 'delay': 104},
      {'tag': 'MY01', 'type': 'vless', 'delay': -1},
      {'tag': 'NEW', 'type': 'vless', 'delay': null},
      {'tag': 'DIRECT', 'type': 'direct', 'delay': 180},
      {'tag': 'US02', 'type': 'vless', 'delay': 212},
      {'tag': 'US03', 'type': 'vless', 'delay': 212},
      {'tag': 'FAIL', 'type': 'vless', 'delay': -3},
    ];
    final sorted = sortItemsByDelay(items)
        .map((e) => (e as Map)['tag'])
        .toList();
    expect(sorted, [
      'auto', 'DIRECT', // pinned original order
      'SG01', 'US02', 'US03', 'US01', // asc, stable tie
      'NEW', // untested
      'MY01', 'FAIL', // timeout/failed last
    ]);
  });
  test('screenshot order: sort on reorders, off keeps config order', () {
    final items = [
      {'tag': '自动选择', 'type': 'selector', 'delay': 244},
      {'tag': 'direct', 'type': 'direct', 'delay': 1089},
      {'tag': 'US01', 'type': 'vless', 'delay': 244},
      {'tag': 'US02', 'type': 'vless', 'delay': 418},
      {'tag': 'US03', 'type': 'vless', 'delay': 1207},
      {'tag': 'US04', 'type': 'vless', 'delay': 1219},
      {'tag': 'MY02', 'type': 'vless', 'delay': 244},
      {'tag': 'SG01', 'type': 'vless', 'delay': 246},
      {'tag': 'NEW', 'type': 'vless', 'delay': null},
      {'tag': 'KR01', 'type': 'vless', 'delay': -1},
    ];
    List<Object?> tags(List<dynamic> l) =>
        l.map((e) => (e as Map)['tag']).toList();
    // 开：自动/DIRECT 前两位，244 不再排在 1207 后面
    expect(tags(orderMenuItems(items, true)), [
      '自动选择', 'direct',
      'US01', 'MY02', 'SG01', 'US02', 'US03', 'US04',
      'NEW', 'KR01',
    ]);
    // 关：配置原序原样
    expect(tags(orderMenuItems(items, false)), tags(items));
  });
}
