import 'package:material_ui/material_ui.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:proxy/main.dart';

void main() {
  testWidgets('activity row: outbound chip fully visible on narrow screen', (
    tester,
  ) async {
    tester.view.physicalSize = const Size(360, 800);
    tester.view.devicePixelRatio = 1;
    addTearDown(tester.view.reset);
    await tester.pumpWidget(
      const MaterialApp(
        home: Scaffold(
          body: Column(
            children: [
              ConnRow(
                conn: {
                  'destination':
                      'play-lh.googleusercontent.com:443 very long host',
                  'appName': 'Google Play 商店 with a very long app name',
                  'appIcon': '',
                  'outbound': '🇸🇬新加坡高速05|BGP|CTCUC|0.5x',
                  'rule': 'geosite google',
                  'downlinkTotal': 11800,
                  'uplinkTotal': 1800,
                },
              ),
              ConnRow(
                conn: {
                  'destination': 'wetype.weixin.qq.com:443',
                  'appName': '微信输入法',
                  'appIcon': '',
                  'outbound': 'direct',
                  'rule': 'geosite cn',
                  'downlinkTotal': 1500,
                  'uplinkTotal': 5000,
                },
              ),
            ],
          ),
        ),
      ),
    );
    await tester.pump();
    expect(tester.takeException(), isNull);
    // 出口简化名完整渲染、无省略号截断（softWrap 关、无 overflow）
    final out = find.text('🇸🇬 新加坡高速05 · 0.5x');
    expect(out, findsOneWidget);
    final outText = tester.widget<Text>(out);
    expect(outText.overflow, isNull);
    expect(outText.softWrap, isFalse);
    final chipRect = tester.getRect(
      find.byKey(const ValueKey('conn-outbound')).first,
    );
    expect(chipRect.right, lessThanOrEqualTo(360));
    // 直连出口同样完整可见
    expect(find.text('direct'), findsOneWidget);
    // 流量右对齐：两行流量右缘一致
    final t1 = tester.getRect(find.textContaining('↓11.5 KB'));
    final t2 = tester.getRect(find.textContaining('↓1.5 KB'));
    expect((t1.right - t2.right).abs(), lessThan(1));
    // 状态点与文案在行内
    expect(find.byKey(const ValueKey('conn-status-dot')), findsNWidgets(2));
    // 点行开诊断底部窗口：时间线默认页（规则、完整出口）
    await tester.tap(out);
    await tester.pumpAndSettle();
    expect(find.textContaining('🇸🇬新加坡高速05|BGP|CTCUC|0.5x'), findsOneWidget);
    expect(find.textContaining('geosite google'), findsOneWidget);
    // 切信息页：TLS 未知如实标注
    await tester.tap(find.text('Info'));
    await tester.pumpAndSettle();
    expect(find.textContaining('Not provided by core'), findsOneWidget);
  });

  test('conn status from real data only', () {
    const now = 1000000;
    expect(connStatusKey({'closedAt': now - 1000}, now), 'connClosed');
    expect(
      connStatusKey({
        'createdAt': now - 60000,
        'lastActiveAt': now - 1000,
        'uplinkTotal': 100,
        'downlinkTotal': 200,
      }, now),
      'connActive',
    );
    expect(
      connStatusKey({
        'createdAt': now - 60000,
        'lastActiveAt': now - 30000,
        'uplinkTotal': 100,
        'downlinkTotal': 200,
      }, now),
      'connConnected',
    );
    expect(
      connStatusKey({
        'createdAt': now - 2000,
        'uplinkTotal': 0,
        'downlinkTotal': 0,
      }, now),
      'connConnecting',
    );
    expect(
      connStatusKey({
        'createdAt': now - 30000,
        'uplinkTotal': 500,
        'downlinkTotal': 0,
        'outbound': 'direct',
      }, now),
      'connStuck',
    );
    expect(
      connDiagnosis({
        'createdAt': now - 30000,
        'uplinkTotal': 500,
        'downlinkTotal': 0,
        'outbound': 'direct',
      }, now),
      contains('Direct'),
    );
  });

  test('conn timeline assembly from real fields only', () {
    const now = 1000000;
    final steps = connTimeline({
      'outbound': '🇭🇰香港高速01|BGP|CMCU',
      'rule': 'rule_set=geosite-google',
      'network': 'tcp',
      'protocol': 'tls',
      'createdAt': now - 65000,
      'closedAt': now - 5000,
      'uplinkTotal': 1000,
      'downlinkTotal': 24400000,
      'delay': 74,
    }, now);
    expect(steps.length, 4);
    expect(steps[0].title, 'rule_set=geosite-google');
    expect(steps[1].detail, contains('74 ms'));
    expect(steps[2].title, contains('TCP'));
    expect(steps[3].state, 'closed');
    expect(steps[3].detail, contains('23.3 MB'));
    // 无延迟数据不编造
    final noDelay = connTimeline({'outbound': 'direct'}, now);
    expect(noDelay[1].detail, isNot(contains('ms')));
    // DNS 模式按目标段如实判定
    expect(connDnsMode({'destAddr': '198.18.0.9:443'}), 'FakeIP');
    expect(connDnsMode({'destAddr': '142.250.1.1:443'}), isNot('FakeIP'));
  });

  test('internal DoH goes to DNS, user conn stays', () {
    // mihomo fallback 内部连接：无域名/应用/uid
    expect(
      connIsDns({
        'destination': '1.1.1.1:443',
        'destAddr': '1.1.1.1:443',
        'domain': '',
        'uid': 0,
        'appPackage': '',
        'appName': '',
      }),
      isTrue,
    );
    expect(
      connIsDns({
        'destination': '8.8.8.8:443',
        'destAddr': '8.8.8.8:443',
        'internalDns': true,
      }),
      isTrue,
    );
    // 用户应用自己连同一地址不误归
    expect(
      connIsDns({
        'destination': '1.1.1.1:443',
        'destAddr': '1.1.1.1:443',
        'domain': '',
        'uid': 10234,
        'appPackage': 'com.example.app',
        'appName': 'Example',
      }),
      isFalse,
    );
    // 53 端口与 dns 协议归 DNS 页
    expect(connIsDns({'destAddr': '223.5.5.5:53'}), isTrue);
    expect(connIsDns({'protocol': 'dns'}), isTrue);
    // 普通域名连接不归
    expect(
      connIsDns({
        'destination': 'hatch-api.meta.ai',
        'destAddr': '203.0.113.8:443',
        'domain': 'hatch-api.meta.ai',
        'uid': 10234,
      }),
      isFalse,
    );
  });

  testWidgets('long domain and traffic do not overlap', (tester) async {
    tester.view.physicalSize = const Size(360, 800);
    tester.view.devicePixelRatio = 1;
    addTearDown(tester.view.reset);
    await tester.pumpWidget(
      const MaterialApp(
        home: Scaffold(
          body: ConnRow(
            conn: {
              'destination':
                  'hatch-api.meta.ai.with.a.very.long.subdomain.example.com',
              'appName': 'Example',
              'appIcon': '',
              'outbound': '🇺🇸美国01|0.1x',
              'downlinkTotal': 2660,
              'uplinkTotal': 5630,
            },
          ),
        ),
      ),
    );
    await tester.pump();
    expect(tester.takeException(), isNull);
    final dest = tester.getRect(find.byKey(const ValueKey('conn-destination')));
    final traffic = tester.getRect(find.byKey(const ValueKey('conn-traffic')));
    expect(dest.right, lessThanOrEqualTo(traffic.left));
    expect(traffic.right, lessThanOrEqualTo(360));
    final destText = tester.widget<Text>(
      find.byKey(const ValueKey('conn-destination')),
    );
    expect(destText.maxLines, 1);
  });
}
