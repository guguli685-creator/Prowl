import 'package:material_ui/material_ui.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:proxy/main.dart';

const _singBox = {
  'id': 'sing-box',
  'name': 'sing-box',
  'version': '1.14.12',
  'format': 'singboxJson',
  'source': 'builtin',
  'enabled': true,
  'available': true,
  'note': '',
};
const _clash = {
  'id': 'clash',
  'name': 'Clash',
  'version': '',
  'format': 'clashYaml',
  'source': 'builtin',
  'enabled': false,
  'available': false,
  'note': '即将加入',
};
const _custom = {
  'id': 'custom-1',
  'name': 'My Kernel',
  'version': '2.0',
  'format': 'singboxJson',
  'source': 'custom',
  'enabled': false,
  'available': true,
  'note': '',
};

void main() {
  group('kernel single-select', () {
    test('enabled flag wins, kernelId is fallback', () {
      expect(kernelEnabledId([_singBox, _clash], 'clash'), 'sing-box');
      expect(kernelEnabledId([_clash], 'sing-box'), 'sing-box');
      expect(kernelEnabledId(const [], ''), '');
    });

    test('only available non-enabled kernel can be selected', () {
      // 当前启用关不掉（单选互斥）
      expect(kernelCanSelect(_singBox, 'sing-box'), isFalse);
      // 未就绪占位不可点
      expect(kernelCanSelect(_clash, 'sing-box'), isFalse);
      // 可用且非当前才可点选
      expect(kernelCanSelect(_custom, 'sing-box'), isTrue);
      expect(kernelCanSelect(_custom, 'custom-1'), isFalse);
    });

    test('current name resolves from enabled, falls back to id', () {
      expect(currentKernelName([_singBox, _clash], ''), 'sing-box');
      expect(currentKernelName(const [], 'sing-box'), 'sing-box');
      expect(currentKernelName(const [], ''), '');
    });
  });

  group('kernel multi-select delete', () {
    test('builtin kernels are never deletable or selectable', () {
      expect(kernelDeletable(_singBox), isFalse);
      expect(kernelDeletable(_clash), isFalse);
      expect(kernelDeletable(_custom), isTrue);
      expect(kernelToggleSelection({}, _singBox), isEmpty);
      expect(kernelToggleSelection({'custom-1'}, _clash), {'custom-1'});
    });

    test('toggle custom on and off', () {
      expect(kernelToggleSelection({}, _custom), {'custom-1'});
      expect(kernelToggleSelection({'custom-1'}, _custom), isEmpty);
    });

    test('select-all covers custom only; empty when none', () {
      expect(kernelDeletableIds([_singBox, _clash, _custom]), ['custom-1']);
      expect(kernelDeletableIds([_singBox, _clash]), isEmpty);
      expect(kernelHasCustom([_singBox, _clash]), isFalse);
      expect(kernelHasCustom([_singBox, _custom]), isTrue);
    });
  });

  group('kernel labels', () {
    test('subtitle short: version and source only', () {
      expect(kernelSubtitle(_singBox), contains('1.14.12'));
      expect(kernelSubtitle(_singBox), isNot(contains('JSON')));
      expect(kernelSubtitle(_clash), isNot(contains('YAML')));
      expect(kernelSubtitle(_clash), isNot(contains('comingSoon')));
      expect(kernelSubtitle(_clash), isNot(contains('clashYaml')));
      expect(kernelSubtitle(_singBox), isNot(contains('\n')));
    });

    test('capability labels map known, pass through unknown', () {
      expect(kernelCapLabel('tun'), 'TUN');
      expect(kernelCapLabel('clashYaml'), 'Clash YAML');
      expect(kernelCapLabel('singboxJson'), 'sing-box JSON');
      expect(kernelCapLabel('fakeIp'), 'FakeIP');
      expect(kernelCapLabel('quicBlock'), isNot('quicBlock'));
      expect(kernelCapLabel('perApp'), isNot('perApp'));
      expect(kernelCapLabel('clashYamlImport'),
          isNot('clashYamlImport'));
    });
  });

  testWidgets('kernel page empty snapshot: honest empty states', (
    tester,
  ) async {
    await tester.pumpWidget(const MaterialApp(home: KernelPage()));
    await tester.pump();
    expect(tester.takeException(), isNull);
    // 无内核数据不摆假开关；导入/重置入口在
    expect(find.byType(Switch), findsNothing);
    expect(find.byIcon(Icons.file_download_outlined), findsOneWidget);
    expect(find.byIcon(Icons.restart_alt), findsOneWidget);
    expect(find.byIcon(Icons.extension_outlined), findsOneWidget);
  });
test('midEllipsis keeps head and tail', () {
    expect(midEllipsis('short'), 'short');
    final long = 'a' * 30 + 'b' * 30;
    final out = midEllipsis(long);
    expect(out.length, lessThanOrEqualTo(43));
    expect(out.startsWith('a'), isTrue);
    expect(out.endsWith('b'), isTrue);
    expect(out.contains('…'), isTrue);
  });
}
