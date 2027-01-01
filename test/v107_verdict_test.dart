import 'package:flutter_test/flutter_test.dart';
import 'package:proxy/main.dart';

void main() {
  test('v1.07 verdict labels match website wording', () {
    expect(
      connVerdictKey({'outbound': 'direct', 'rule': 'rule_set=geosite-cn'}, 0),
      'verdictBypassOk',
    );
    expect(
      connVerdictKey({
        'outbound': 'direct',
        'rule': 'rule_set=geoip-cn &&!(domain_regex=.+)',
      }, 0),
      'verdictBypassOk',
    );
    expect(
      connVerdictKey({
        'outbound': 'Japan 03',
        'rule': 'rule_set=geosite-google',
      }, 0),
      'verdictProxyOk',
    );
    expect(
      connVerdictKey({
        'outbound': 'Japan 03',
        'domain': 'cloud.tencent.com',
        'rule': 'DOMAIN-SUFFIX,cn,DIRECT',
      }, 0),
      'verdictBypassFail',
    );
    expect(
      connVerdictKey({'outbound': 'Japan 03', 'domain': 'example.cn'}, 0),
      'verdictBypassFail',
    );
    expect(connVerdictKey({'outbound': 'Japan 03'}, 1), 'verdictGlobal');
    expect(connVerdictKey({'outbound': 'direct'}, 2), 'verdictDirect');
    expect(
      connVerdictKey({'outbound': 'direct', 'rule': 'custom'}, 0),
      'verdictDirect',
    );
    expect(connSiteKey({'outbound': 'block'}), 'siteBlocked');
    expect(
      connSiteKey({'outbound': 'direct', 'rule': 'geosite-cn'}),
      'siteDomestic',
    );
    expect(
      connSiteKey({'outbound': 'Japan 03', 'rule': 'geosite-google'}),
      'siteForeign',
    );
  });
}
