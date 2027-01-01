import 'dart:io';

import 'package:flutter_test/flutter_test.dart';

// v1.17：配置窗口布局统一（窗口内卡圆角16非胶囊）、
// 每行铅笔进编辑、长按多选（完成+全选/已选/删除）、
// 活动筛选「全部」不带计数（总数只在连接页签）。
void main() {
  final src = File('lib/main.dart').readAsStringSync();

  test('窗口内卡同心圆角16，页面卡28不动', () {
    expect(src, contains('Widget _sheetCard'));
    expect(src, contains('_card(context, children, radius: 16)'));
    expect(src, contains('borderRadius: BorderRadius.circular(28)'));
  });

  test('配置窗口编辑与多选真入口', () {
    expect(src, contains("ValueKey('config-edit-\$id')"));
    expect(src, contains('SubscriptionEditPage(config: c)'));
    expect(src, contains('ConfigEditorPage(config: c)'));
    expect(src, contains("ValueKey('config-sheet-done')"));
    expect(src, contains("ValueKey('config-sheet-select-all')"));
    expect(src, contains("ValueKey('config-sheet-delete')"));
    expect(src, contains("'deleteConfigs'"));
  });

  test('导入三个点悬浮菜单', () {
    expect(src, contains("ValueKey('config-import-menu')"));
    expect(src, contains('PopupMenuButton<String>'));
    expect(src, contains('Icons.more_horiz'));
    expect(src, contains('importFileAction(widget.outer)'));
    expect(src, contains('importPasteAction(widget.outer)'));
    expect(src, contains('importLinkAction(widget.outer)'));
    expect(src, isNot(contains('showImportSheet')));
  });

  test('活动全部不带计数', () {
    expect(src, contains("('all', t('actAll'), null)"));
    expect(src, isNot(contains("('all', t('actAll'), userConns.length)")));
  });
}
