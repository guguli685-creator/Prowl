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
      'auto', // 自动选择钉顶
      'SG01', 'DIRECT', 'US02', 'US03', 'US01', // DIRECT 按延迟参与排序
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
    // 开：自动选择钉顶，direct 1089 按延迟沉到对应位置
    expect(tags(orderMenuItems(items, true)), [
      '自动选择',
      'US01', 'MY02', 'SG01', 'US02', 'direct', 'US03', 'US04',
      'NEW', 'KR01',
    ]);
    // 关：配置原序原样
    expect(tags(orderMenuItems(items, false)), tags(items));
  });
  test('favorites pin after auto, before DIRECT, any delay, fav order', () {
    final items = [
      {'tag': '自动选择', 'type': 'selector', 'delay': 100},
      {'tag': 'direct', 'type': 'direct', 'delay': 50},
      {'tag': 'US01', 'type': 'vless', 'delay': 900},
      {'tag': 'JP01', 'type': 'vless', 'delay': 92},
      {'tag': 'KR01', 'type': 'vless', 'delay': -1},
    ];
    List<Object?> tags(List<dynamic> l) =>
        l.map((e) => (e as Map)['tag']).toList();
    // 排序开：收藏（900ms 与超时）仍在 DIRECT 前，按收藏顺序
    expect(
      tags(pinFavorites(orderMenuItems(items, true), ['KR01', 'US01'])),
      ['自动选择', 'KR01', 'US01', 'direct', 'JP01'],
    );
    // 排序关：收藏置顶，其余配置原序
    expect(
      tags(pinFavorites(orderMenuItems(items, false), ['US01'])),
      ['自动选择', 'US01', 'direct', 'JP01', 'KR01'],
    );
    // 取消收藏回原位；空收藏不改序；不存在的收藏忽略
    expect(tags(pinFavorites(items, [])), tags(items));
    expect(tags(pinFavorites(items, ['NOPE'])), tags(items));
  });
}

