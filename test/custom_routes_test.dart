import 'package:material_ui/material_ui.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:proxy/main.dart';

void main() {
  test('route summary human readable', () {
    final s = routeSummary({
      'domains': ['example.com', 'foo.bar'],
      'cidrs': ['1.2.3.0/24'],
      'apps': ['com.a.b', 'com.c.d'],
      'ports': ['443', '8000-9000'],
      'network': 'udp',
      'ruleSetUrl': 'https://x.test/rules.srs',
    });
    expect(s, contains('example.com +1'));
    expect(s, contains('1.2.3.0/24'));
    expect(s, contains('UDP'));
    expect(s, contains('rules.srs'));
  });

  testWidgets('custom routes page empty state + add entry', (tester) async {
    await tester.pumpWidget(
      const MaterialApp(home: CustomRoutesPage()),
    );
    await tester.pump();
    expect(tester.takeException(), isNull);
    expect(find.byKey(const ValueKey('custom-empty')), findsOneWidget);
    expect(find.byKey(const ValueKey('custom-add')), findsOneWidget);
    expect(find.byKey(const ValueKey('custom-more')), findsOneWidget);
    expect(find.byIcon(Icons.file_download_outlined), findsNothing);
    await tester.tap(find.byKey(const ValueKey('custom-more')));
    await tester.pumpAndSettle();
    expect(find.byIcon(Icons.file_download_outlined), findsOneWidget);
    expect(find.byIcon(Icons.file_upload_outlined), findsOneWidget);
  });
}
