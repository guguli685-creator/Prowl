import 'package:material_ui/material_ui.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:proxy/main.dart';

void main() {
  testWidgets('activity filters merge into one menu entry', (tester) async {
    final now = DateTime.now().millisecondsSinceEpoch;
    Map conn(String dest, String app, String out, {int closedAt = 0}) => {
      'destination': dest,
      'domain': dest.split(':').first,
      'appName': app,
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
        conn('a.qq.com:443', 'QQ', 'node1'),
        conn('b.qq.com:443', 'QQ', 'node1', closedAt: now - 500),
        conn('c.example.cn:443', 'Telegram', 'direct'),
      ],
    });
    await tester.pumpWidget(const MaterialApp(home: ActivityPage()));
    await tester.pumpAndSettle();

    // 右侧三个点开筛选悬浮菜单，搜索收成图标（v1.18）
    expect(find.byKey(const ValueKey('act-filter-menu')), findsOneWidget);
    expect(find.byKey(const ValueKey('act-search-toggle')), findsOneWidget);
    expect(find.byIcon(Icons.more_horiz), findsOneWidget);
    expect(find.text(t('actAll')), findsNothing);
    expect(find.text('${t('actProxy')} 2'), findsNothing);
    expect(find.text('${t('directLabel')} 1'), findsNothing);
    // 列表本身不变：连接行照常显示
    expect(find.textContaining('a.qq.com:443'), findsOneWidget);

    // 点开菜单：四项带各自计数，选中打勾
    await tester.tap(find.byKey(const ValueKey('act-filter-menu')));
    await tester.pumpAndSettle();
    expect(find.text(t('actAll')), findsWidgets);
    expect(find.text('${t('actProxy')} 2'), findsOneWidget);
    expect(find.text('${t('directLabel')} 1'), findsOneWidget);
    expect(find.text('${t('connClosed')} 1'), findsOneWidget);
    expect(find.byIcon(Icons.check), findsOneWidget);

    // 点选直连：菜单收起、原筛选生效
    await tester.tap(find.byKey(const ValueKey('act-filter-direct')));
    await tester.pumpAndSettle();
    expect(find.text('${t('directLabel')} 1'), findsNothing);
    expect(find.text('${t('actProxy')} 2'), findsNothing);
    expect(find.textContaining('c.example.cn:443'), findsOneWidget);
    expect(find.textContaining('a.qq.com:443'), findsNothing);
  });
}
