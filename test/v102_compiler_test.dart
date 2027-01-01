import 'dart:io';

import 'package:flutter_test/flutter_test.dart';

// v1.02：配置编译器流水线（测试版真机验过，进正式版）。
void main() {
  String src(String f) =>
      File('android/app/src/main/java/com/jamie/proxy/$f').readAsStringSync();
  final core = src('CompilerCore.java');
  final compiler = src('ConfigCompiler.java');
  final store = src('Store.java');
  final yaml = src('MihomoYaml.java');
  final vpn = src('VpnSvc.java');

  test('统一入口：三核生成都走编译器，驱动只翻译', () {
    expect(compiler, contains('compileSingBox'));
    expect(compiler, contains('compileYaml'));
    expect(vpn, contains('ConfigCompiler.compileSingBox'));
    expect(vpn, contains('"mihomo", content, meta.id'));
    expect(vpn, contains('"concord", content, meta.id'));
    // VpnSvc 不再直调生成器绕过编译器
    expect(vpn, isNot(contains('Store.buildRuntimeConfig')));
    expect(vpn, isNot(contains('MihomoYaml.build')));
    expect(src('Kernel.java'), contains('ConfigCompiler.compileYaml'));
  });

  test('严格生成：失败抛错不回退原配置，跳过端口探测保确定性', () {
    expect(store, contains('boolean strict'));
    expect(store, contains('if (!strict) fixPortConflicts(root);'));
    expect(store, contains('"no-nodes"'));
    expect(yaml, contains('controllerPort, boolean strict'));
    // 确定性：header 排序、入口按节点序
    expect(yaml, contains('Collections.sort(keys)'));
    expect(yaml, isNot(contains('okTags.iterator().next()')));
  });

  test('Dry-Run 不变量：域名先于 GeoIP 纯 IP、私网、模式优先级', () {
    for (final f in [
      'baseline-domain-after-geoip',
      'baseline-geoip-not-pure-ip',
      'baseline-no-private-direct',
      'baseline-cn-dns-not-local',
      'proxy-final-is-direct',
      'direct-dns-not-local',
      'yaml-geoip-unconditional',
      'yaml-global-has-cn-direct',
      'yaml-match-final',
    ]) {
      expect(core, contains(f), reason: f);
    }
  });

  test('原子快照与回滚：tmp+fsync+rename，失败保留上一份', () {
    expect(core, contains('ATOMIC_MOVE'));
    expect(core, contains('getFD().sync()'));
    expect(core, contains('snapshotFile'));
    expect(compiler, contains('rolledBack = true'));
    expect(compiler, contains('readFile(snap)'));
    // 回滚 YAML 控制端口/secret 对齐本次启动
    expect(compiler, contains('rewriteController'));
  });

  test('结构化报错不含秘密：只记阶段/类别/哈希前缀', () {
    expect(compiler, contains('"stage=" + e.stage'));
    expect(compiler, contains('substring(0, 12)'));
    expect(compiler, isNot(contains('e.getMessage() +')));
    expect(core, contains('绝不带订阅/节点秘密原文'));
  });

  test('双渠道同版：正式 1.22/122，测试 1.22-test/122 并存', () {
    final build = File('build.sh').readAsStringSync();
    expect(build, contains('-test'));
    expect(build, isNot(contains('VERSION_CODE="102"')));
    final gradle = File('android/app/build.gradle.kts').readAsStringSync();
    expect(gradle, contains('versionName = "1.22-test"'));
    expect(gradle, contains('versionCode = 122'));
    expect(
      File('pubspec.yaml').readAsStringSync(),
      contains('version: 1.22.0+122'),
    );
    // 编译器严格路双渠道启用，无 isTestBuild 门控
    expect(compiler, isNot(contains('App.isTestBuild')));
    final dart = File('lib/main.dart').readAsStringSync();
    expect(dart, contains('aboutTextTest'));
    expect(dart, contains('v1.22：多选勾选圆放大，与行容器圆角等比例。v1.21：配置窗口高度固定为适中比例，不再拉满屏；多选选中底色铺满整行。v1.20：活动页 DNS 页签采集真实 DNS 查询记录。v1.19：修配置窗口三个点压小白条、恢复上拉。v1.18：配置窗口顶栏三个点悬浮菜单导入，高度贴内容。v1.17：配置窗口布局统一，每行可进编辑、长按多选；活动全部不带重复计数'));
    expect(dart, contains('v1.22-test 测试版：多选勾选圆比例验证'));
  });
}
