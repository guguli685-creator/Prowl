import 'package:material_ui/material_ui.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:proxy/main.dart';

void main() {
  test('active counts: live user conns only, tcp+udp same source', () {
    final snap = Snap()
      ..m = {
        'connections': [
          {'network': 'tcp', 'closedAt': 0, 'destination': 'a.com:443'},
          {'network': 'udp', 'closedAt': 0, 'destination': 'b.com:443'},
          // 已断开保留记录不算活跃（旧版 TCP/UDP 把它数进去）
          {'network': 'tcp', 'closedAt': 123, 'destination': 'c.com:443'},
          {'network': 'udp', 'closedAt': 456, 'destination': 'd.com:443'},
          // 内部 DNS 不算用户连接
          {
            'network': 'udp',
            'closedAt': 0,
            'internalDns': true,
            'destination': '223.5.5.5:53',
          },
        ],
      };
    final counts = connActiveCounts(snap);
    expect(counts.active, 2);
    expect(counts.tcp, 1);
    expect(counts.udp, 1);
    expect(counts.tcp + counts.udp, counts.active);
  });

  testWidgets('activity filter: one menu entry, no four capsules', (
    tester,
  ) async {
    final now = DateTime.now().millisecondsSinceEpoch;
    Map conn(String dest, String out, {int closedAt = 0}) => {
      'destination': dest,
      'domain': dest.split(':').first,
      'appName': 'App',
      'appPackage': '',
      'appIcon': '',
      'outbound': out,
      'rule': out == 'direct' ? 'geosite cn' : 'geosite google',
      'createdAt': now - 1000,
      'closedAt': closedAt,
      'downlinkTotal': 2048,
      'uplinkTotal': 512,
    };
    debugSetSnapForTest({
      'connections': [
        conn('a.example.com:443', 'node1'),
        conn('b.example.com:443', 'node1', closedAt: now - 500),
        conn('c.example.cn:443', 'direct'),
      ],
    });
    await tester.pumpWidget(const MaterialApp(home: ActivityPage()));
    await tester.pumpAndSettle();
    // 只有一个菜单入口，四胶囊横排不存在
    expect(find.byKey(const ValueKey('act-filter-menu')), findsOneWidget);
    expect(find.text('${t('actAll')} 3'), findsOneWidget);
    expect(find.text('${t('actProxy')} 2'), findsNothing);
    expect(find.text('${t('directLabel')} 1'), findsNothing);
    expect(find.text('${t('connClosed')} 1'), findsNothing);
    // 点选已断开真过滤
    await tester.tap(find.byKey(const ValueKey('act-filter-menu')));
    await tester.pumpAndSettle();
    await tester.tap(find.byKey(const ValueKey('act-filter-closed')));
    await tester.pumpAndSettle();
    expect(find.text('${t('connClosed')} 1'), findsOneWidget);
    expect(find.textContaining('b.example.com:443'), findsOneWidget);
    expect(find.textContaining('a.example.com:443'), findsNothing);
  });
}
