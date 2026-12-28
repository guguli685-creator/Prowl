import 'package:flutter_test/flutter_test.dart';
import 'package:proxy/main.dart';

void main() {
  test('failKindOf: plain-language failure classes', () {
    expect(failKindOf(''), '');
    expect(failKindOf('需要 VPN 权限'), 'vpn');
    expect(failKindOf('VPN permission denied'), 'vpn');
    expect(failKindOf('HTTP 403（链接可能过期或无权限）'), 'subExpired');
    expect(failKindOf('订阅已过期'), 'subExpired');
    expect(failKindOf('dial tcp: i/o timeout'), 'nodeTimeout');
    expect(failKindOf('节点连接超时'), 'nodeTimeout');
    expect(failKindOf('decode config: invalid outbound'), 'config');
    expect(failKindOf('network unreachable'), 'network');
    expect(failKindOf('暂时全部走代理，后台自动处理，不用操作'), 'ruleset');
    expect(failKindOf('something odd'), 'unknown');
  });
}
