import 'dart:async';
import 'dart:convert';
import 'dart:math' as math;
import 'dart:ui' as ui;

import 'package:flutter/services.dart';
import 'package:flutter_localizations/flutter_localizations.dart'
    hide GlobalMaterialLocalizations;
import 'package:material_ui/material_ui.dart';

// Prowl Flutter 界面：Material 3 Expressive 换皮（大标题/柔和粉彩 tonal/
// 大圆角卡/胶囊分段/底栏选中胶囊，学 Mornye 样式不抄品牌），图标文案自有。
// 原生真链路经 MethodChannel/EventChannel 桥接，功能不增不删。
// tonal 全部由当前强调色同色相派生，禁止移色相串色（v0.9 绿粉教训）。

const _methods = MethodChannel('com.jamie.proxy/methods');
const _events = EventChannel('com.jamie.proxy/events');

/// 官网地址单一来源（关于页入口）。
const _websiteUrl = 'https://guguli685-creator.github.io/Prowl/';
const _websiteHost = 'guguli685-creator.github.io/Prowl';
const _qqGroupUrl = 'https://qm.qq.com/q/rJ9e04g0WO';

const double _s6 = 6, _s10 = 10, _s16 = 16, _s26 = 26;
const double _rowH = 48, _radius = 24;
// 同心圆角 token：内 = 外 - 内距。卡 24 / 内嵌 16（内距 8）
// / 小件 12；底部窗贴边 28；胶囊=高/2 本身同心。
const double _rInner = 16, _rChip = 12, _rSheet = 28;
// 图标档位（光学对齐，Jamie 2026-12-29）：同档同一视觉尺寸，
// 容器固定、中心线一条线；字形留白/重心不同靠 _optIcon 微调
// 缩放与偏移，不靠改容器大小。行内小图标 18、底栏/顶栏/表头
// 动作 22、勾选圆 28（与它替换的 32 图标块等比例，Jamie
// 2027-01-01：内圆太小与行容器圆角 24 不成比例）、应用图标 36、行图标块 32。
const double _iconRow = 18, _iconAction = 22, _iconCheck = 28;

/// 全 app 动效 token（Jamie 2026-12-30「现在我们少了动效」）：
/// 一套时长一套曲线，150–320ms，只动 transform/opacity 不动
/// layout；系统减弱动效或设置里关动画（统一走 MediaQuery
/// disableAnimations）时时长归零、直接到位，不留延迟消失。
class ProwlMotion {
  const ProwlMotion._();
  static const press = Duration(milliseconds: 150);
  static const fast = Duration(milliseconds: 180);
  static const base = Duration(milliseconds: 240);
  static const page = Duration(milliseconds: 340);
  static const pageReverse = Duration(milliseconds: 300);
  static const sheet = Duration(milliseconds: 320);
  static const sheetReverse = Duration(milliseconds: 240);
  static const dialog = Duration(milliseconds: 220);
  // M3 emphasized 三曲线 + 胶囊/分段落位的轻过冲弹性
  static const emphasized = Cubic(0.2, 0, 0, 1);
  static const emphasizedDecelerate = Cubic(0.05, 0.7, 0.1, 1);
  static const emphasizedAccelerate = Cubic(0.3, 0, 0.8, 0.15);
  static const spring = Cubic(0.34, 1.35, 0.64, 1);
  static bool reduced(BuildContext context) =>
      MediaQuery.disableAnimationsOf(context);
  static Duration durationFor(bool reducedMotion, Duration d) =>
      reducedMotion ? Duration.zero : d;
  static Duration of(BuildContext context, Duration d) =>
      durationFor(reduced(context), d);
}

/// 速度数字平滑：数值插值过渡（240ms），等宽数字不叠字不跳宽。
class _AnimatedRate extends StatelessWidget {
  final int bps;
  final TextStyle style;
  const _AnimatedRate({required this.bps, required this.style});
  @override
  Widget build(BuildContext context) {
    if (ProwlMotion.reduced(context)) {
      return Text(_rate(bps), maxLines: 1, style: style);
    }
    return TweenAnimationBuilder<double>(
      tween: Tween<double>(end: bps.toDouble()),
      duration: ProwlMotion.base,
      curve: ProwlMotion.emphasizedDecelerate,
      builder: (context, v, _) =>
          Text(_rate(v.round()), maxLines: 1, style: style),
    );
  }
}

/// 按压缩放反馈：自定义瓷砖/色块没有 Ink 水波时用，
/// 按下 0.96、松开回弹，只动 transform 不改布局/命中区。
class _PressScale extends StatefulWidget {
  final Widget child;
  const _PressScale({required this.child});
  @override
  State<_PressScale> createState() => _PressScaleState();
}

class _PressScaleState extends State<_PressScale> {
  bool _down = false;
  @override
  Widget build(BuildContext context) {
    final reduced = ProwlMotion.reduced(context);
    return Listener(
      onPointerDown: (_) => setState(() => _down = true),
      onPointerUp: (_) => setState(() => _down = false),
      onPointerCancel: (_) => setState(() => _down = false),
      child: AnimatedScale(
        scale: _down && !reduced ? 0.96 : 1,
        duration: ProwlMotion.of(context, ProwlMotion.press),
        curve: ProwlMotion.emphasized,
        child: widget.child,
      ),
    );
  }
}

/// 列表项入场：新出现的项淡入+上移约 6dp 一次（key 不变不重演，
/// 每秒快照重建不闪）；减弱动效直接显示。
class _Appear extends StatefulWidget {
  final Widget child;
  const _Appear({super.key, required this.child});
  @override
  State<_Appear> createState() => _AppearState();
}

class _AppearState extends State<_Appear> with SingleTickerProviderStateMixin {
  late final AnimationController _c = AnimationController(
    vsync: this,
    duration: ProwlMotion.base,
  );
  bool _started = false;

  @override
  void didChangeDependencies() {
    super.didChangeDependencies();
    if (ProwlMotion.reduced(context)) {
      _c.value = 1;
    } else if (!_started) {
      _started = true;
      _c.forward();
    }
  }

  @override
  void dispose() {
    _c.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    if (ProwlMotion.reduced(context)) return widget.child;
    final curved = CurvedAnimation(
      parent: _c,
      curve: ProwlMotion.emphasizedDecelerate,
    );
    // 只滑不淡，避免列表文字半透明重影。
    return SlideTransition(
      position: Tween(
        begin: const Offset(0, 0.04),
        end: Offset.zero,
      ).animate(curved),
      child: widget.child,
    );
  }
}

/// 底栏页签切换过渡：IndexedStack 保状态/滚动位置不变，
/// 切入页按方向滑入 14dp+淡入；隐藏页 TickerMode 暂停
/// 其内部动画（速度点阵不在后台页空转耗电）。
class _TabTransition extends StatefulWidget {
  final bool active;
  final int direction;
  final Widget child;
  const _TabTransition({
    required this.active,
    required this.direction,
    required this.child,
  });
  @override
  State<_TabTransition> createState() => _TabTransitionState();
}

class _TabTransitionState extends State<_TabTransition>
    with SingleTickerProviderStateMixin {
  late final AnimationController _c = AnimationController(
    vsync: this,
    duration: ProwlMotion.fast,
    value: widget.active ? 1 : 0,
  );
  int _dir = 1;

  @override
  void didUpdateWidget(_TabTransition old) {
    super.didUpdateWidget(old);
    if (widget.active && !old.active) {
      _dir = widget.direction == 0 ? 1 : widget.direction;
      if (ProwlMotion.reduced(context)) {
        _c.value = 1;
      } else {
        _c.forward(from: 0);
      }
    }
  }

  @override
  void dispose() {
    _c.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    return TickerMode(
      enabled: widget.active,
      child: AnimatedBuilder(
        animation: _c,
        builder: (context, child) {
          final v = ProwlMotion.emphasizedDecelerate.transform(_c.value);
          // 只滑不淡：淡入时旧页已隐藏、新页半透明，文字重影（真机视频）。
          return Transform.translate(
            offset: Offset((1 - v) * 10 * _dir, 0),
            child: child,
          );
        },
        child: widget.child,
      ),
    );
  }
}

/// 光学对齐图标：固定 size 方框居中，内部按字形视觉重心微调。
/// 浅而宽的展开箭头放大、密实的芯片/虫子缩小、非对称的
/// 发送/搜索/编辑按重心反向偏移，勾与星上提。
Widget _optIcon(
  IconData icon, {
  Key? key,
  double size = _iconAction,
  Color? color,
}) {
  var scale = 1.0, dx = 0.0, dy = 0.0;
  if (icon == Icons.chevron_right) {
    scale = 1.1;
    dx = 0.02;
  } else if (icon == Icons.expand_more || icon == Icons.keyboard_arrow_down) {
    scale = 1.12;
    dy = 0.03;
  } else if (icon == Icons.expand_less || icon == Icons.keyboard_arrow_up) {
    scale = 1.12;
    dy = -0.03;
  } else if (icon == Icons.check) {
    scale = 1.06;
    dy = -0.03;
  } else if (icon == Icons.star || icon == Icons.star_border) {
    scale = 1.02;
    dy = -0.03;
  } else if (icon == Icons.home || icon == Icons.home_outlined) {
    scale = 0.98;
    dy = 0.01;
  } else if (icon == Icons.inventory_2 || icon == Icons.inventory_2_outlined) {
    scale = 1.08;
    dx = 0.01;
  } else if (icon == Icons.settings || icon == Icons.settings_outlined) {
    scale = 1.03;
  } else if (icon == Icons.folder ||
      icon == Icons.folder_outlined ||
      icon == Icons.folder_open_outlined) {
    dy = -0.01;
  } else if (icon == Icons.send || icon == Icons.send_outlined) {
    scale = 0.96;
    dx = -0.03;
    dy = 0.03;
  } else if (icon == Icons.play_circle_outline) {
    scale = 1.04;
    dx = 0.01;
  } else if (icon == Icons.bolt_outlined) {
    scale = 0.94;
    dx = 0.01;
  } else if (icon == Icons.memory ||
      icon == Icons.bug_report_outlined ||
      icon == Icons.apps ||
      icon == Icons.apps_outlined ||
      icon == Icons.smart_toy_outlined ||
      icon == Icons.hub_outlined) {
    scale = 0.95;
  } else if (icon == Icons.search) {
    dx = 0.02;
    dy = 0.02;
  } else if (icon == Icons.edit_outlined || icon == Icons.colorize) {
    scale = 0.98;
    dx = 0.02;
    dy = -0.02;
  } else if (icon == Icons.delete_outline) {
    scale = 1.04;
    dy = -0.01;
  } else if (icon == Icons.more_vert ||
      icon == Icons.swap_vert ||
      icon == Icons.swap_horiz ||
      icon == Icons.code_outlined ||
      icon == Icons.add) {
    scale = 1.05;
  } else if (icon == Icons.visibility_outlined ||
      icon == Icons.visibility_off_outlined ||
      icon == Icons.speed_outlined ||
      icon == Icons.alt_route_outlined ||
      icon == Icons.tune_outlined ||
      icon == Icons.restart_alt ||
      icon == Icons.restart_alt_outlined ||
      icon == Icons.refresh ||
      icon == Icons.autorenew) {
    scale = 1.02;
  } else if (icon == Icons.power_settings_new) {
    scale = 0.98;
    dy = 0.01;
  } else if (icon == Icons.open_in_new) {
    dx = 0.02;
    dy = -0.02;
  } else if (icon == Icons.rss_feed_outlined) {
    dx = -0.02;
    dy = 0.02;
  } else if (icon == Icons.music_note_outlined) {
    dx = 0.02;
  } else if (icon == Icons.cloud_download_outlined ||
      icon == Icons.cloud_sync_outlined ||
      icon == Icons.file_download_outlined ||
      icon == Icons.file_upload_outlined ||
      icon == Icons.system_update_outlined) {
    dy = 0.01;
  } else if (icon == Icons.save_alt_outlined) {
    dy = 0.02;
  } else if (icon == Icons.lock_outline ||
      icon == Icons.notifications_outlined ||
      icon == Icons.filter_alt_outlined) {
    dy = -0.01;
  }
  return SizedBox(
    key: key,
    width: size,
    height: size,
    child: Center(
      child: Transform.translate(
        offset: Offset(dx * size, dy * size),
        child: Transform.scale(
          scale: scale,
          child: Icon(icon, size: size, color: color),
        ),
      ),
    ),
  );
}

// 全站视觉 token：间距 6/10/16/26、行高 56（节点紧凑 44）、
// 卡圆角 24 内嵌控件 14/16 同心、字号 13/15/16/17/20/28 层级。
// 页面边距按屏宽适配，大字体靠 minHeight+换行不截断。
const Color _seedBlue = Color(0xFF1B6EF3);

/// 图标主题色：应用图标时外观自动跟随（经典白回默认蓝）。
/// null = 清除自选色回默认。
Color? iconThemeColor(int style) => switch (style) {
  0 || 4 || 11 => _seedBlue,
  1 => const Color(0xFF2B3A67),
  3 || 10 => const Color(0xFF0B3C6C),
  5 || 12 => const Color(0xFFC9A227),
  6 || 13 => const Color(0xFF2EBF9B),
  7 || 14 => const Color(0xFF8B7CF0),
  8 || 15 => const Color(0xFFFF7A66),
  _ => null,
};

void _reportError(Object error, StackTrace? stack) {
  _methods
      .invokeMethod('logError', {'message': '$error\n$stack'})
      .catchError((_) => null);
}

void main() {
  WidgetsFlutterBinding.ensureInitialized();
  // edge-to-edge：浅色顶栏与状态栏融合、底栏与导航栏融合，无黑边。
  SystemChrome.setEnabledSystemUIMode(SystemUiMode.edgeToEdge);
  // 初始 overlay，之后由 MaterialApp builder 按当前主题接管且恒定不变色。
  SystemChrome.setSystemUIOverlayStyle(
    const SystemUiOverlayStyle(
      statusBarColor: Colors.transparent,
      statusBarIconBrightness: Brightness.dark,
      statusBarBrightness: Brightness.light,
      systemNavigationBarColor: Colors.transparent,
      systemNavigationBarIconBrightness: Brightness.dark,
      systemNavigationBarDividerColor: Colors.transparent,
    ),
  );
  // Flutter 侧错误与原生崩溃落同一日志，下次启动可查。
  FlutterError.onError = (details) {
    FlutterError.presentError(details);
    _reportError(details.exception, details.stack);
  };
  WidgetsBinding.instance.platformDispatcher.onError = (error, stack) {
    _reportError(error, stack);
    return true;
  };
  runZonedGuarded(
    () => runApp(const ProxyApp()),
    (error, stack) => _reportError(error, stack),
  );
}

// ---- 四语文案（默认跟随系统，外观里可手动切换） ----

int _langOverride = -1; // -1 跟随系统 / 0 中 / 1 英 / 2 日 / 3 韩

int _lang() {
  if (_langOverride >= 0) return _langOverride;
  final code = WidgetsBinding.instance.platformDispatcher.locale.languageCode;
  if (code == 'zh') return 0;
  if (code == 'ja') return 2;
  if (code == 'ko') return 3;
  return 1;
}

const _str = <String, List<String>>{
  'appName': ['Prowl', 'Prowl', 'Prowl', 'Prowl'],
  'appNameTest': ['Prowl 测试', 'Prowl Test', 'Prowl テスト', 'Prowl 테스트'],
  'testBuild': ['测试版', 'Test build', 'テスト版', '테스트판'],
  'testNoUpdate': [
    '测试版不检查正式版更新',
    'Test build skips stable updates',
    'テスト版は正式版更新を確認しません',
    '테스트판은 정식판 업데이트를 확인하지 않습니다',
  ],
  'home': ['首页', 'Home', 'ホーム', '홈'],
  'configs': ['配置', 'Configs', '設定一覧', '설정 목록'],
  'data': ['数据', 'Data', 'データ', '데이터'],
  'settings': ['设置', 'Settings', '設定', '설정'],
  'more': ['更多', 'More', 'その他', '더보기'],
  'connected': ['已连接', 'Connected', '接続済み', '연결됨'],
  'disconnected': ['未连接', 'Disconnected', '未接続', '연결 안 됨'],
  'connecting': ['连接中', 'Connecting', '接続中', '연결 중'],
  'stopping': ['断开中', 'Disconnecting', '切断中', '연결 해제 중'],
  'globalRoute': ['代理模式', 'Proxy mode', 'プロキシモード', '프록시 모드'],
  'connectivityTest': ['连通性测试', 'Connectivity test', '接続テスト', '연결 테스트'],
  'needConnect': ['连接后可测', 'Connect first', '接続後に測定', '연결 후 측정'],
  'tcpDelay': ['TCP 延迟', 'TCP latency', 'TCP 遅延', 'TCP 지연'],
  'proxyDelay': ['代理延迟', 'Proxy latency', 'プロキシ遅延', '프록시 지연'],
  'testing': ['测速中…', 'Testing…', '測定中…', '측정 중…'],
  'testProgress': [
    '已测 {done}/{total}',
    'Tested {done}/{total}',
    '{done}/{total} 測定済み',
    '{done}/{total} 측정됨',
  ],
  'timeout': ['超时', 'Timeout', 'タイムアウト', '시간 초과'],
  'testFailed': ['失败', 'Failed', '失敗', '실패'],
  'hiddenTimeout': [
    '{n} 个超时节点',
    '{n} timed-out nodes',
    'タイムアウト {n} 件',
    '시간 초과 {n}개',
  ],
  'modeRule': ['智能', 'Smart', 'スマート', '스마트'],
  'modeGlobal': ['全局', 'Global', '全体', '전역'],
  'modeDirect': ['直连', 'Direct', '直接', '직접'],
  'modeSmartSub': [
    '国内直连，国外走代理，自动配好',
    'China direct, abroad via proxy, auto setup',
    '国内直結、海外はプロキシ、自動設定',
    '국내 직결, 해외는 프록시, 자동 설정',
  ],
  'modeGlobalSub': ['全部走代理', 'Everything via proxy', 'すべてプロキシ経由', '전부 프록시 경유'],
  'modeDirectSub': ['全部不走代理', 'Everything direct', 'すべて直接接続', '전부 직접 연결'],
  'currentConfig': ['当前配置', 'Current config', '現在の設定', '현재 설정'],
  'useConfig': ['使用此配置', 'Use this config', 'この設定を使う', '이 설정 사용'],
  'nodesN': ['%d 个节点', '%d nodes', '%d ノード', '노드 %d개'],
  'localConfig': ['本地配置', 'Local config', 'ローカル設定', '로컬 설정'],
  'noConfig': ['还没有配置', 'No config yet', '設定がありません', '설정 없음'],
  'noConfigFile': [
    '没有配置文件，请先添加配置文件',
    'No config file yet, add one first',
    '設定ファイルがありません',
    '설정 파일이 없습니다',
  ],
  'noNodes': [
    '配置里没有节点分组',
    'No outbound groups in config',
    '設定にグループがありません',
    '설정에 그룹 없음',
  ],
  'importTitle': ['导入配置', 'Import config', '設定をインポート', '설정 가져오기'],
  'importFileSub': [
    '选择 JSON 配置文件',
    'Pick a JSON config file',
    'JSON設定ファイルを選択',
    'JSON 설정 파일 선택',
  ],
  'importClipboardSub': [
    '读取剪贴板中的配置',
    'Read config from clipboard',
    'クリップボードから読み取る',
    '클립보드에서 읽기',
  ],
  'importUrlSub': ['填写配置链接', 'Enter a config URL', '設定URLを入力', '설정 URL 입력'],
  'download': ['下行', 'Download', '下り', '다운로드'],
  'upload': ['上行', 'Upload', '上り', '업로드'],
  'importFile': ['从文件导入', 'From file', 'ファイルから', '파일에서'],
  'importClipboard': ['从剪贴板导入', 'From clipboard', 'クリップボードから', '클립보드에서'],
  'importUrl': ['从链接导入', 'From URL', 'URLから', 'URL에서'],
  'importing': ['导入中', 'Importing', '読み込み中', '가져오는 중'],
  'deepImportTitle': [
    '导入这个订阅？',
    'Import this subscription?',
    'この購読をインポート？',
    '이 구독을 가져올까요?',
  ],
  'deepImportSource': ['来源', 'Source', 'ソース', '출처'],
  'deepImportAction': ['导入', 'Import', 'インポート', '가져오기'],
  'confirm': ['确定', 'OK', 'OK', '확인'],
  'cancel': ['取消', 'Cancel', 'キャンセル', '취소'],
  'done': ['完成', 'Done', '完了', '완료'],
  'close': ['关闭', 'Close', '閉じる', '닫기'],
  'delete': ['删除', 'Delete', '削除', '삭제'],
  'selectAll': ['全选', 'Select all', 'すべて選択', '전체 선택'],
  'deselectAll': ['取消全选', 'Deselect all', '選択解除', '선택 해제'],
  'activeShort': ['活跃', 'Active', '接続', '활성'],
  'sessionTraffic': ['本次流量', 'Session', '今回の通信量', '이번 사용량'],
  'entryNode': ['入口', 'Entry', '入口', '입구'],
  'exitNode': ['出口', 'Exit', '出口', '출구'],
  'activity': ['活动', 'Activity', 'アクティビティ', '활동'],
  'activitySub': [
    '查看活动连接',
    'View active connections',
    'アクティブ接続を表示',
    '활성 연결 보기',
  ],
  'modeGlobalFull': ['全局代理', 'Global proxy', '全体プロキシ', '전체 프록시'],
  'modeRuleFull': ['智能模式', 'Smart mode', 'スマートモード', '스마트 모드'],
  'modeDirectFull': ['全部直连', 'All direct', '全て直接', '모두 직접'],
  'nodeSelect': ['节点选择', 'Nodes', 'ノード選択', '노드 선택'],
  'autoSelect': ['自动选择', 'Auto', '自動選択', '자동 선택'],
  'directLabel': ['直连', 'Direct', '直接', '직결'],
  'sortByDelay': ['按延迟排序', 'Sort by delay', '遅延順', '지연순 정렬'],
  'favoritePin': ['收藏置顶', 'Pin favorite', 'お気に入りを固定', '즐겨찾기 고정'],
  'unfavorite': ['取消收藏', 'Unpin favorite', 'お気に入りを解除', '즐겨찾기 해제'],
  'nodeRemark': ['备注', 'Note', 'メモ', '메모'],
  'nodeRemarkHint': [
    '写点说明，卡片不显示',
    'Shown only in node details',
    '詳細でのみ表示',
    '상세에서만 표시',
  ],
  'nodeDetail': ['节点详情', 'Node details', 'ノード詳細', '노드 상세'],
  'managedMode': ['自动配好', 'Auto setup', '自動設定', '자동 설정'],
  'managedModeSub': [
    '只用节点，其余自动配好，不用管',
    'Nodes only; the rest is set up for you',
    'ノードのみ、他は自動設定',
    '노드만 사용, 나머지는 자동 설정',
  ],
  'rawMode': ['按配置原样', 'As written', '設定のまま', '설정 원본대로'],
  'rawModeSub': [
    '手写配置才用，照原文跑',
    'For hand-written configs; runs as written',
    '手書き設定用、そのまま実行',
    '수동 작성 설정용, 원본대로 실행',
  ],
  'logs': ['日志', 'Logs', 'ログ', '로그'],
  'diagnosticLog': ['诊断日志', 'Diagnostic log', '診断ログ', '진단 로그'],
  'crashLog': ['异常日志', 'Issue log', 'クラッシュログ', '충돌 로그'],
  'crashLogSub': ['查看异常记录', 'View issue records', 'クラッシュ記録', '충돌 기록'],
  'coreLog': ['核心日志', 'Core log', 'コアログ', '코어 로그'],
  'coreLogSub': [
    '切换与启动记录',
    'Switch and start records',
    '切替と起動の記録',
    '전환과 시작 기록',
  ],
  'noCoreLog': ['暂无核心日志', 'No core log yet', 'コアログなし', '코어 로그 없음'],
  'crashUnread': ['有新的异常日志', 'New issue log', '新しいクラッシュログ', '새 충돌 로그'],
  'noCrash': ['暂无异常记录', 'No issues recorded', '記録なし', '기록 없음'],
  'crashFullNote': [
    '摘要版 · 完整原文见 crash-full.log',
    'Summary · full text in crash-full.log',
    '要約版 · 全文は crash-full.log',
    '요약본 · 전체는 crash-full.log',
  ],
  'logsSub': ['查看内核日志', 'View core logs', 'コアログを表示', '코어 로그 보기'],
  'memoryInfo': ['内存信息', 'Memory', 'メモリ', '메모리'],
  'activeConn': ['活跃连接', 'Active connections', 'アクティブ接続', '활성 연결'],
  'processMem': ['进程', 'Process', 'プロセス', '프로세스'],
  'kernelMem': ['内核', 'Core', 'コア', '코어'],
  'goroutines': ['协程', 'Goroutines', 'ゴルーチン', '고루틴'],
  'connections': ['条连接', 'connections', '接続', '연결'],
  'actConnections': ['连接', 'Connections', '接続', '연결'],
  'noDns': ['暂无 DNS 记录', 'No DNS records', 'DNS 記録がありません', 'DNS 기록 없음'],
  'noActivity': ['暂无连接', 'No connections', '接続がありません', '연결 없음'],
  'connActive': ['活跃中', 'Active', '通信中', '활성'],
  'connConnected': ['已联通', 'Connected', '接続済み', '연결됨'],
  'connConnecting': ['连接中', 'Connecting', '接続中', '연결 중'],
  'connStuck': ['无回包', 'No reply', '応答なし', '응답 없음'],
  'connClosed': ['已断开', 'Closed', '切断済み', '종료됨'],
  'connUnknown': ['未知', 'Unknown', '不明', '알 수 없음'],
  'diagTitle': ['连接诊断', 'Connection diagnosis', '接続診断', '연결 진단'],
  'diagDns': ['域名解析', 'DNS', '名前解決', 'DNS'],
  'diagRoute': ['分流', 'Routing', 'ルーティング', '라우팅'],
  'diagExit': ['出口', 'Exit', '出口', '출구'],
  'diagEstablished': ['连接建立', 'Established', '接続確立', '연결 수립'],
  'diagTls': ['TLS / 首字节', 'TLS / first byte', 'TLS / 初回応答', 'TLS / 첫 응답'],
  'diagTraffic': ['流量', 'Traffic', '通信量', '트래픽'],
  'diagRule': ['命中规则', 'Matched rule', '一致ルール', '적용 규칙'],
  'diagAge': ['已持续', 'Duration', '継続時間', '지속 시간'],
  'diagLastActive': ['最后活跃', 'Last active', '最終通信', '마지막 활동'],
  'diagUnknownNote': [
    '内核不提供此项',
    'Not provided by core',
    'コアから取得不可',
    '코어에서 제공 안 함',
  ],
  'diagTimeline': ['时间线', 'Timeline', 'タイムライン', '타임라인'],
  'diagInfo': ['信息', 'Info', '情報', '정보'],
  'diagRuleHit': ['规则命中', 'Rule matched', 'ルール一致', '규칙 일치'],
  // 气泡简写（Jamie）：国内/国外/拦截/直连/代理一眼看，
  // 绕过大陆判定用英文 Bypassed / Not bypassed。
  'verdictBypassOk': ['Bypassed', 'Bypassed', 'Bypassed', 'Bypassed'],
  'verdictProxyOk': ['Proxied', 'Proxied', 'Proxied', 'Proxied'],
  'verdictBypassFail': [
    'Not bypassed',
    'Not bypassed',
    'Not bypassed',
    'Not bypassed',
  ],
  'verdictGlobal': ['全局', 'Global', '全体', '전체'],
  'verdictDirect': ['直连', 'Direct', '直接', '직접'],
  'verdictBlocked': ['拦截', 'Blocked', 'ブロック', '차단'],
  'siteDomestic': ['国内', 'Domestic', '国内', '국내'],
  'siteForeign': ['国外', 'Foreign', '海外', '해외'],
  'siteBlocked': ['拦截', 'Blocked', 'ブロック', '차단'],
  'diagDefaultRoute': ['默认出口', 'Default route', '既定の出口', '기본 출구'],
  'diagNode': ['节点', 'Node', 'ノード', '노드'],
  'diagDelay': ['延迟', 'Delay', '遅延', '지연'],
  'diagChain': ['链路', 'Chain', '経路', '경로'],
  'diagDownload': ['下载', 'Download', 'ダウンロード', '다운로드'],
  'diagUpload': ['上传', 'Upload', 'アップロード', '업로드'],
  'diagSource': ['来源', 'Source', '送信元', '출발지'],
  'diagDest': ['目标地址', 'Destination', '宛先', '목적지'],
  'diagHost': ['主机', 'Host', 'ホスト', '호스트'],
  'diagNetwork': ['网络类型', 'Network', 'ネットワーク', '네트워크'],
  'diagDnsMode': ['DNS 模式', 'DNS mode', 'DNS モード', 'DNS 모드'],
  'diagCreated': ['创建时间', 'Created', '作成時刻', '생성 시간'],
  'diagClosedAt': ['关闭时间', 'Closed', '終了時刻', '종료 시간'],
  'diagDuration': ['持续', 'Duration', '継続', '지속'],
  'copy': ['复制', 'Copy', 'コピー', '복사'],
  'show': ['显示', 'Show', '表示', '표시'],
  'hide': ['隐藏', 'Hide', '非表示', '숨기기'],
  'copyFailureReport': [
    '复制脱敏失败报告',
    'Copy sanitized report',
    '匿名化レポートをコピー',
    '익명화된 보고서 복사',
  ],
  'clear': ['清空', 'Clear', '消去', '지우기'],
  'copied': ['已复制', 'Copied', 'コピーしました', '복사됨'],
  'theme': ['主题', 'Theme', 'テーマ', '테마'],
  'language': ['语言', 'Language', '言語', '언어'],
  'insecureTls': [
    '忽略证书错误',
    'Ignore certificate errors',
    '証明書エラーを無視',
    '인증서 오류 무시',
  ],
  'insecureTlsSub': [
    '不验证节点证书，有中间人风险',
    'Skips node certificate verification; MITM risk',
    'ノード証明書を検証しません（中間者リスク）',
    '노드 인증서를 검증하지 않음 (MITM 위험)',
  ],
  'perAppBypass': ['代理范围', 'Proxy scope', 'プロキシ範囲', '프록시 범위'],
  'nodeSub': ['节点与订阅', 'Nodes & subscriptions', 'ノードと購読', '노드 및 구독'],
  'autoUpdateSub': [
    '自动更新订阅',
    'Auto-update subscriptions',
    '購読の自動更新',
    '구독 자동 업데이트',
  ],
  'testUrl': ['测速地址', 'Test URL', 'テストURL', '테스트 URL'],
  'autoTest': ['自动测速', 'Auto speed test', '自動テスト', '자동 속도 테스트'],
  'dedupeUpdate': ['更新时去重', 'Dedupe on update', '更新時に重複除去', '업데이트 시 중복 제거'],
  'scopeAll': ['所有应用', 'All apps', 'すべてのアプリ', '모든 앱'],
  'scopeOnly': ['只代理选中', 'Only selected', '選択のみ', '선택만'],
  'scopeExclude': ['排除选中', 'Exclude selected', '選択を除外', '선택 제외'],
  'scopeAllHint': [
    '所有应用走代理，智能模式自动决定出口',
    'All apps use the proxy; smart mode decides',
    'すべてのアプリがプロキシ経由',
    '모든 앱이 프록시 경유',
  ],
  'scopeOnlyHint': [
    '只有选中应用走代理，其余直连',
    'Only selected apps use the proxy',
    '選択したアプリのみプロキシ経由',
    '선택한 앱만 프록시 경유',
  ],
  'scopeExcludeHint': [
    '选中应用绕过代理直连，其余走代理',
    'Selected apps bypass the proxy, others use it',
    '選択したアプリは直結、他はプロキシ経由',
    '선택한 앱은 직결, 나머지는 프록시 경유',
  ],
  'invert': ['反选', 'Invert', '反転', '반전'],
  'copyList': ['复制包名', 'Copy packages', 'パッケージをコピー', '패키지 복사'],
  'pasteList': ['粘贴包名', 'Paste packages', 'パッケージを貼付', '패키지 붙여넣기'],
  'hideTimeout': [
    '隐藏超时节点',
    'Hide timed-out nodes',
    'タイムアウトを隠す',
    '시간 초과 노드 숨기기',
  ],
  'search': ['搜索', 'Search', '検索', '검색'],
  'searchApps': ['搜索应用', 'Search apps', 'アプリを検索', '앱 검색'],
  'tunSettings': ['TUN 设置', 'TUN settings', 'TUN 設定', 'TUN 설정'],
  'tunStack': ['协议栈', 'Stack', 'スタック', '스택'],
  'tunStrict': ['严格路由', 'Strict route', '厳密ルーティング', '엄격 라우팅'],
  'tunAutoRoute': ['自动路由', 'Auto route', '自動ルーティング', '자동 라우팅'],
  'tunIpv6': ['IPv6', 'IPv6', 'IPv6', 'IPv6'],
  'tunIpv6Sub': [
    '关闭时只走 IPv4，防泄漏',
    'Off: IPv4 only, no IPv6 leak',
    'オフ時は IPv4 のみ',
    '꺼짐: IPv4만 사용',
  ],
  'errorDetail': ['点按看详情', 'Tap for details', 'タップで詳細', '탭하여 상세 보기'],
  'tunSub': [
    '连接走系统 VpnService TUN',
    'Traffic via system VpnService TUN',
    'システム VpnService TUN 経由',
    '시스템 VpnService TUN 경유',
  ],
  'kernel': ['内核', 'Kernel', 'コア', '코어'],
  'kernelImport': ['导入内核', 'Import kernel', 'コアをインポート', '코어 가져오기'],
  'kernelImportSub': [
    '从文件导入自定义内核',
    'Import a custom kernel from file',
    'ファイルからカスタムコア',
    '파일에서 사용자 코어 가져오기',
  ],
  'kernelNoCustom': ['暂无自定义内核', 'No custom kernels', 'カスタムコアなし', '사용자 코어 없음'],
  'kernelBuiltin': ['内置', 'Built-in', '内蔵', '내장'],
  'kernelCustom': ['自定义', 'Custom', 'カスタム', '사용자'],
  'kernelComing': ['即将加入', 'Coming soon', '近日対応', '곧 지원'],
  'kernelBuiltinLocked': [
    '内置不可删除',
    'Built-in, cannot delete',
    '内蔵は削除不可',
    '내장은 삭제 불가',
  ],
  'kernelReset': ['一键重置内核', 'Reset kernel', 'コアをリセット', '코어 초기화'],
  'kernelResetTitle': ['重置内核？', 'Reset kernel?', 'コアをリセット？', '코어를 초기화할까요?'],
  'kernelResetBody': [
    '恢复默认内核，自定义内核将被删除。',
    'Restores the default kernel; custom kernels are removed.',
    '既定のコアに戻し、カスタムコアは削除されます。',
    '기본 코어로 복원되며 사용자 코어는 삭제됩니다.',
  ],
  'kernelResetDone': ['已重置内核', 'Kernel reset', 'リセット完了', '코어 초기화 완료'],
  'kernelImportWarnTitle': [
    '导入自定义内核？',
    'Import custom kernel?',
    'カスタムコアを取り込む？',
    '사용자 코어를 가져올까요?',
  ],
  'kernelImportWarnBody': [
    '内核能看到全部流量，只导入可信来源。',
    'A kernel can see all traffic. Only import trusted sources.',
    'コアは全トラフィックを見られます。信頼できる入手元のみ。',
    '코어는 모든 트래픽을 볼 수 있습니다. 신뢰할 수 있는 출처만 가져오세요.',
  ],
  'kernelCap': ['能力', 'Capabilities', '機能', '기능'],
  'kernelCapClashImport': [
    'Clash 导入',
    'Clash import',
    'Clash 取込',
    'Clash 가져오기',
  ],
  'kernelCapQuic': ['屏蔽 QUIC', 'Block QUIC', 'QUIC ブロック', 'QUIC 차단'],
  'kernelCapPerApp': ['分应用代理', 'Per-app proxy', 'アプリ別プロキシ', '앱별 프록시'],
  'diagAddress': ['地址', 'Address', 'アドレス', '주소'],
  'actAll': ['全部', 'All', 'すべて', '전체'],
  'actProxy': ['代理', 'Proxy', 'プロキシ', '프록시'],
  'actSearch': ['搜索域名或应用', 'Search domain or app', 'ドメイン・アプリ検索', '도메인·앱 검색'],
  'actJustNow': ['刚刚', 'Just now', 'たった今', '방금'],
  'setConnDiag': ['连接与诊断', 'Connection & diagnostics', '接続と診断', '연결 및 진단'],
  'setNetwork': ['网络与订阅', 'Network & subscriptions', 'ネットワークと購読', '네트워크 및 구독'],
  'setKernelNet': ['内核与 TUN', 'Core & TUN', 'コアと TUN', '코어 및 TUN'],
  'setLookPerm': ['外观与权限', 'Appearance & permissions', '外観と権限', '모양 및 권한'],
  'diagApp': ['应用', 'App', 'アプリ', '앱'],
  'copyDest': ['复制目标地址', 'Copy destination', '宛先をコピー', '목적지 복사'],
  'copySummary': ['复制摘要', 'Copy summary', '概要をコピー', '요약 복사'],
  'copyDomain': ['复制域名', 'Copy domain', 'ドメインをコピー', '도메인 복사'],
  'copyFullDiag': ['复制完整诊断', 'Copy full diagnosis', '診断全文をコピー', '전체 진단 복사'],
  'kernelCapUrlTest': ['测速', 'Speed test', '速度テスト', '속도 테스트'],
  'kernelCapConnections': ['连接', 'Connections', '接続', '연결'],
  'kernelCapGroups': ['分组', 'Groups', 'グループ', '그룹'],
  'kernelCapRules': ['规则', 'Rules', 'ルール', '규칙'],
  'reconnectHint': [
    '已保存，正在重新连接',
    'Saved, reconnecting',
    '保存しました。再接続中',
    '저장됨. 다시 연결 중',
  ],
  'themeSystem': ['跟随系统', 'System', 'システム', '시스템'],
  'themeLight': ['浅色', 'Light', 'ライト', '라이트'],
  'themeDark': ['深色', 'Dark', 'ダーク', '다크'],
  'themeStyle': ['风格', 'Style', 'スタイル', '스타일'],
  'styleFresh': ['清爽', 'Fresh', 'フレッシュ', '프레시'],
  'styleSimple': ['简洁', 'Simple', 'シンプル', '심플'],
  'themeSub': [
    '跟随系统、浅色或深色',
    'System, light or dark',
    'システム・ライト・ダーク',
    '시스템·라이트·다크',
  ],
  'palette': ['色盘', 'Palette', 'パレット', '팔레트'],
  'paletteSub': [
    '预设色板与全色轮',
    'Presets and color wheel',
    'プリセットとカラーホイール',
    '프리셋과 색상환',
  ],
  'permissions': ['权限', 'Permissions', '権限', '권한'],
  'permAll': ['全部开启', 'Enable all', 'すべて有効化', '모두 켜기'],
  'permSub': [
    '查看全部权限状态',
    'View all permission states',
    '権限の状態を表示',
    '모든 권한 상태 보기',
  ],
  'allowed': ['已允许', 'Allowed', '許可済み', '허용됨'],
  'notAllowed': ['未允许', 'Not allowed', '未許可', '허용 안 됨'],
  'appPermSettings': [
    '应用权限设置',
    'App permission settings',
    'アプリの権限設定',
    '앱 권한 설정',
  ],
  'permInternet': ['网络', 'Internet', 'インターネット', '인터넷'],
  'permNetworkState': ['网络状态', 'Network state', 'ネットワーク状態', '네트워크 상태'],
  'permNotification': ['通知', 'Notifications', '通知', '알림'],
  'permForeground': ['前台服务', 'Foreground service', 'フォアグラウンドサービス', '포그라운드 서비스'],
  'permForegroundExempt': [
    '前台服务（系统豁免）',
    'Foreground service (exempt)',
    'FGサービス（免除）',
    'FG 서비스(면제)',
  ],
  'permQueryAll': [
    '查询已安装应用',
    'Query installed apps',
    'インストール済みアプリの照会',
    '설치된 앱 조회',
  ],
  'appearance': ['外观', 'Appearance', '外観', '외관'],
  'appearanceSub': [
    '主题、颜色、图标、菜单栏',
    'Theme, color, icon, nav bar',
    'テーマ・色・アイコン・バー',
    '테마·색상·아이콘·메뉴바',
  ],
  'preview': ['预览', 'Preview', 'プレビュー', '미리보기'],
  'customColorTile': ['自定义', 'Custom', 'カスタム', '사용자 지정'],
  'appIcon': ['软件图标', 'App icon', 'アプリアイコン', '앱 아이콘'],
  'iconSchemeCat': ['信号猫', 'Signal cat', 'シグナル猫', '신호 고양이'],
  'iconSchemeNight': ['夜幕猫', 'Night cat', '夜の猫', '밤 고양이'],
  'iconSchemeClassic': ['经典白', 'Classic white', 'クラシック白', '클래식 화이트'],
  'iconSchemeDeepSea': ['深海蓝', 'Deep sea', '深海ブルー', '딥씨 블루'],
  'iconSchemeSignalBlue': ['信号蓝', 'Signal blue', 'シグナルブルー', '시그널 블루'],
  'iconSchemeBlackGold': ['黑金', 'Black gold', 'ブラックゴールド', '블랙 골드'],
  'iconSchemeMint': ['薄荷', 'Mint', 'ミント', '민트'],
  'iconSchemeLavender': ['薰衣草', 'Lavender', 'ラベンダー', '라벤더'],
  'iconSchemeCoral': ['珊瑚', 'Coral', 'コーラル', '코랄'],
  'iconReplicaClassic': ['经典白', 'Classic', 'クラシック', '클래식'],
  'iconReplicaDeepSea': ['深海蓝', 'Deep sea', '深海', '딥씨'],
  'iconReplicaSignalBlue': ['信号蓝', 'Signal', 'シグナル', '시그널'],
  'iconReplicaBlackGold': ['黑金', 'Black gold', '黒金', '블랙골드'],
  'iconReplicaMint': ['薄荷', 'Mint', 'ミント', '민트'],
  'iconReplicaLavender': ['薰衣草', 'Lavender', 'ラベンダー', '라벤더'],
  'iconReplicaCoral': ['珊瑚', 'Coral', 'コーラル', '코랄'],
  'iconApply': ['应用图标', 'Apply icon', 'アイコンを適用', '아이콘 적용'],
  'iconApplied': ['已应用', 'Applied', '適用済み', '적용됨'],
  'followSystemFont': [
    '跟随系统字体',
    'Follow system font size',
    'システムフォントサイズに追従',
    '시스템 글꼴 크기 따르기',
  ],
  'animations': ['动画效果', 'Animations', 'アニメーション', '애니메이션'],
  'navShowText': ['显示文字', 'Show labels', 'ラベルを表示', '텍스트 표시'],
  'navShowItems': ['菜单栏显示', 'Nav bar items', 'バー項目', '메뉴바 항목'],
  'permBoot': [
    '开机自启（订阅更新）',
    'Boot (subscription update)',
    '起動時（購読更新）',
    '부팅 시(구독 업데이트)',
  ],
  'subscription': ['订阅', 'Subscription', '購読', '구독'],
  'subName': ['名称', 'Name', '名前', '이름'],
  'subUrl': ['订阅链接', 'Subscription URL', '購読URL', '구독 URL'],
  'subAuto': ['自动更新', 'Auto update', '自動更新', '자동 업데이트'],
  'subInterval': ['更新间隔', 'Interval', '更新間隔', '업데이트 간격'],
  'minutesUnit': ['分钟', 'minutes', '分', '분'],
  'subUpdateNow': ['立即更新', 'Update now', '今すぐ更新', '지금 업데이트'],
  'subLastUpdate': ['更新时间', 'Updated', '更新日時', '업데이트 시간'],
  'subSize': ['大小', 'Size', 'サイズ', '크기'],
  'nodeCount': ['节点数', 'Nodes', 'ノード数', '노드 수'],
  'subNever': ['未更新', 'Never', '未更新', '업데이트 안 됨'],
  'subRemain': ['剩余', 'Remaining', '残り', '남음'],
  'subUsed': ['已用', 'Used', '使用済み', '사용'],
  'subExpire': ['到期', 'Expires', '期限', '만료'],
  'subDaysLeft': ['剩 %d 天', '%d days left', '残り%d日', '%d일 남음'],
  'subExpired': ['已过期', 'Expired', '期限切れ', '만료됨'],
  'subResetDays': ['%d 天后重置', 'Resets in %d days', '%d日後にリセット', '%d일 후 초기화'],
  'subReset': ['重置', 'Reset', 'リセット', '초기화'],
  'subInfo': ['订阅信息', 'Subscription info', '購読情報', '구독 정보'],
  'subUnlimited': ['不限量', 'Unlimited', '無制限', '무제한'],
  'editConfig': ['编辑配置', 'Edit config', '設定を編集', '설정 편집'],
  'editContent': ['编辑内容', 'Edit content', '内容を編集', '내용 편집'],
  'rename': ['重命名', 'Rename', '名前を変更', '이름 변경'],
  'formatJson': ['格式化', 'Format', '整形', '서식'],
  'find': ['查找', 'Find', '検索', '찾기'],
  'save': ['保存', 'Save', '保存', '저장'],
  'saved': ['已保存', 'Saved', '保存しました', '저장됨'],
  'subEditWarn': [
    '手动修改后，下次订阅更新会覆盖这些修改。',
    'Manual edits will be overwritten by the next subscription update.',
    '手動編集は次回の購読更新で上書きされます。',
    '수동 수정은 다음 구독 업데이트 때 덮어씌워집니다.',
  ],
  'about': ['关于', 'About', '情報', '정보'],
  'aboutSub': ['版本与内核信息', 'Version and core info', 'バージョンとコア情報', '버전 및 코어 정보'],
  'version': ['版本', 'Version', 'バージョン', '버전'],
  'author': ['作者', 'Author', '作者', '제작자'],
  'coreVersion': ['内核', 'Core', 'コア', '코어'],
  'website': ['官网', 'Website', '公式サイト', '공식 웹사이트'],
  'qqGroup': ['QQ 群聊', 'QQ group', 'QQグループ', 'QQ 그룹'],
  'projectUrl': ['项目地址', 'Project', 'プロジェクト', '프로젝트'],
  'checkUpdate': ['检查更新', 'Check for updates', 'アップデート確認', '업데이트 확인'],
  'autoCheckUpdate': ['自动检查更新', 'Auto check updates', '自動確認', '자동 확인'],
  'autoCheckUpdateSub': [
    '打开软件时检查，有新版弹窗',
    'Check on launch, prompt on new version',
    '起動時に確認、新版はポップアップ',
    '실행 시 확인, 새 버전 팝업',
  ],
  'checkingUpdate': ['正在检查…', 'Checking…', '確認中…', '확인 중…'],
  'latestVersion': ['已是最新版本', 'Already up to date', '最新版です', '최신 버전입니다'],
  'newVersion': ['发现新版本', 'New version', '新バージョン', '새 버전'],
  'updateNow': ['下载更新', 'Download update', 'ダウンロード', '업데이트 다운로드'],
  'later': ['稍后', 'Later', '後で', '나중에'],
  'downloading': ['正在下载', 'Downloading', 'ダウンロード中', '다운로드 중'],
  'cancelDownload': ['取消下载', 'Cancel download', 'キャンセル', '다운로드 취소'],
  'installPermHint': [
    '允许安装后返回，即可继续安装',
    'Allow installs, then return to continue',
    'インストールを許可して戻ると続行',
    '설치를 허용하고 돌아오면 계속됩니다',
  ],
  'updateFailed': ['更新失败', 'Update failed', '更新に失敗', '업데이트 실패'],
  'retry': ['重试', 'Retry', '再試行', '다시 시도'],
  'openReleasePage': [
    '打开 Release 页',
    'Open Releases page',
    'Releases を開く',
    'Releases 열기',
  ],
  'permInstall': [
    '安装应用（更新）',
    'Install apps (updates)',
    'アプリのインストール（更新）',
    '앱 설치(업데이트)',
  ],
  'aboutTagline': [
    '干净的代理客户端',
    'A clean proxy client',
    'クリーンな sing-box プロキシ',
    '깔끔한 sing-box 프록시',
  ],
  'updateChannel': ['更新渠道', 'Update channel', '更新チャンネル', '업데이트 채널'],
  'channelStable': ['正式版', 'Stable', '正式版', '정식판'],
  'channelTest': ['测试版', 'Test', 'テスト版', '테스트판'],
  'moreSection': ['更多', 'More', 'その他', '더보기'],
  'contributors': ['贡献者', 'Contributors', '貢献者', '기여자'],
  'coreRepo': ['内核', 'Core', 'コア', '코어'],
  'archSection': ['架构', 'Architecture', 'アーキテクチャ', '구조'],
  'archUi': ['界面', 'UI', 'UI', 'UI'],
  'archNative': ['原生', 'Native', 'ネイティブ', '네이티브'],
  'archNativeVal': [
    'Java · TUN 与订阅',
    'Java · TUN & subscriptions',
    'Java · TUN と購読',
    'Java · TUN 및 구독',
  ],
  'aboutText': [
    'v1.22：多选勾选圆放大，与行容器圆角等比例。v1.21：配置窗口高度固定为适中比例，不再拉满屏；多选选中底色铺满整行。v1.20：活动页 DNS 页签采集真实 DNS 查询记录。v1.19：修配置窗口三个点压小白条、恢复上拉。v1.18：配置窗口顶栏三个点悬浮菜单导入，高度贴内容。v1.17：配置窗口布局统一，每行可进编辑、长按多选；活动全部不带重复计数。v1.16：修 mihomo/Concord 启动失败回退，智能模式 DNS 的 .cn 不再误写进 geosite 列表。v1.15：配置窗口滚回 v1.09 原样，导入三行直显、点选关窗；活动筛选单菜单与活跃计数同源保留。v1.09：点当前配置底部弹窗选配置/导入，不跳页。v1.08：活动详情去重，判定标签只留顶部一处。v1.07：活动连接加生效判定标签，国内直连、国外代理、没生效一眼可见。v1.06：MTU 改苹果设置行式与等宽分段预设，范围小字移卡下。v1.05：同订阅再次导入直接生成副本并自动编号（1）（2），不弹窗限制分享；剪贴板同链接自动复制、异链接弹窗确认。智能模式国内站真直连，配置编译器三核统一生成、校验失败自动回滚。Prowl 是图形壳，连接走系统 VpnService TUN，内置 sing-box、mihomo、Concord 三内核可切换。AI 辅助开发。无广告、无统计、无账号。基于 GPL-3.0 开源。',
    'v1.22: Multi-select check circle enlarged to match row corner proportion. v1.21: Config sheet height fixed at a moderate proportion, no longer full-screen. v1.20: Activity DNS tab collects real DNS query records. v1.19: Fixed config sheet overflow overlapping handle, drag-up restored. v1.18: Config sheet import via top-bar overflow floating menu, height fits content. v1.17: Config sheet layout unified, per-row edit and long-press multi-select; activity All no longer repeats the count. v1.16: Fixed mihomo/Concord startup fallback; .cn is no longer written into the geosite list in smart-mode DNS. v1.15: Config sheet rolled back to the v1.09 form, three import rows shown directly, tap to switch and close; activity filter menu and active counts kept. v1.09: Tap the current config for a bottom sheet to switch or import, no page jump. v1.08: Activity details deduped; the verdict label appears once at the top. v1.07: Activity connections now carry verdict labels for China bypass, proxy, and not-working cases. v1.06: MTU uses an Apple settings row with equal segmented presets. v1.05: re-importing the same subscription creates a numbered copy (1)(2) with no blocking prompt; clipboard duplicates copy automatically, new links ask first. Smart mode keeps domestic sites direct; config compiler unifies all three cores with rollback. Prowl is a graphical shell; traffic goes through the system VpnService TUN, with sing-box, mihomo and Concord cores built in. Built with AI assistance. No ads, no telemetry, no accounts. Open source under GPL-3.0.',
    'v1.22：複数選択のチェック円を行の角丸と釣り合う大きさに拡大。v1.21：設定シートの高さを適度な割合に固定し、全画面にしない。v1.20：アクティビティ DNS タブに実際の DNS クエリ記録を表示。v1.19：設定シートのメニュー位置とドラッグ修正。v1.18：設定シート上部メニューからインポート。v1.17：設定シートのレイアウト統一、行ごと編集と長押し複数選択。v1.16：mihomo/Concord の起動失敗を修正。スマート DNS で .cn を geosite 一覧に誤記しない。v1.15：設定シートは v1.09 の形に戻し、読み込み三行を直接表示、タップで切替して閉じる。アクティビティのフィルタメニューと接続数は維持。v1.09：現在の設定をタップすると下部シートで切替・読み込み。v1.08：アクティビティ詳細の重複を整理し、判定ラベルは上部に一度だけ表示。v1.07：アクティビティ接続に有効判定ラベルを追加。v1.06：MTU を Apple 設定行と等幅セグメントに変更。v1.05：同じ購読の再読み込みは番号付きコピー（1）（2）を作成し、共有を妨げません。クリップボードの同一リンクは自動コピー、新規リンクは確認します。スマート国内直結と設定コンパイラ三コア一本化・自動復元。Prowl はグラフィカルシェルです。sing-box、mihomo、Concord の三つのコアを内蔵。AI 支援で開発。広告・統計・アカウントなし。GPL-3.0 で公開。',
    'v1.22: 다중 선택 체크 원을 행 모서리 비율에 맞게 확대. v1.21: 설정 시트 높이를 적당한 비율로 고정, 전체 화면 아님. v1.20: 활동 DNS 탭에 실제 DNS 쿼리 기록 표시. v1.19: 설정 시트 메뉴 위치와 드래그 수정. v1.18: 설정 시트 상단 메뉴에서 가져오기. v1.17: 설정 시트 레이아웃 통일, 행별 편집과 길게 눌러 다중 선택. v1.16: mihomo/Concord 시작 실패 수정. 스마트 DNS에서 .cn을 geosite 목록에 잘못 쓰지 않음. v1.15: 설정 시트를 v1.09 형태로 되돌리고 가져오기 세 줄을 직접 표시, 눌러 전환 후 닫힘. 활동 필터 메뉴와 연결 수는 유지. v1.09: 현재 설정을 누르면 하단 시트에서 전환·가져오기. v1.08: 활동 상세 중복 정리, 판정 라벨은 상단에 한 번만 표시. v1.07: 활동 연결에 작동 판정 라벨 추가. v1.06: MTU를 Apple 설정 행과 등폭 세그먼트로 변경. v1.05: 같은 구독을 다시 가져오면 번호 복사본(1)(2)을 만들며 공유를 막지 않습니다. 클립보드 동일 링크는 자동 복사, 새 링크는 먼저 확인합니다. 스마트 국내 직결과 설정 컴파일러 세 코어 일원화·자동 복원. Prowl은 그래픽 셸이며 sing-box, mihomo, Concord 코어를 내장했습니다. AI 도움으로 개발. 광고·통계·계정 없음. GPL-3.0 오픈소스.',
  ],
  'aboutTextTest': [
    'v1.22-test 测试版：多选勾选圆比例验证。Prowl 是图形壳，连接走系统 VpnService TUN，内置 sing-box、mihomo、Concord 三内核可切换。AI 辅助开发。无广告、无统计、无账号。基于 GPL-3.0 开源。',
    'v1.22-test: Multi-select check circle proportion. Prowl is a graphical shell; traffic goes through the system VpnService TUN, with sing-box, mihomo and Concord cores built in. Built with AI assistance. No ads, no telemetry, no accounts. Open source under GPL-3.0.',
    'v1.22-test：複数選択チェック円の比例検証。Prowl はグラフィカルシェルです。sing-box、mihomo、Concord の三つのコアを内蔵。AI 支援で開発。広告・統計・アカウントなし。GPL-3.0 で公開。',
    'v1.22-test: 다중 선택 체크 원 비율 검증. Prowl은 그래픽 셸이며 sing-box, mihomo, Concord 코어를 내장했습니다. AI 도움으로 개발. 광고·통계·계정 없음. GPL-3.0 오픈소스.',
  ],
  'startFailed': ['启动失败', 'Failed to start', '起動に失敗', '시작 실패'],
  'reloadFailed': ['重载失败', 'Reload failed', '再読み込み失敗', '다시 로드 실패'],
  'selectedN': ['已选 %d 项', '%d selected', '%d 件選択', '%d개 선택'],
  // 新手开箱 v0.28
  'permBattery': [
    '电池优化白名单（保活）',
    'Battery exemption (keep alive)',
    '電池最適化の除外（常駐）',
    '배터리 최적화 제외(유지)',
  ],
  'onboardTitle': ['两步就能用', 'Ready in 2 steps', '2ステップで使える', '2단계면 사용 가능'],
  'onboardPaste': [
    '粘贴订阅链接导入',
    'Paste subscription link to import',
    '購読リンクを貼り付けて読み込む',
    '구독 링크 붙여넣어 가져오기',
  ],
  'onboardNote': [
    '导入成功自动回首页，用首页开关连接；国内直连和自动选节点已配好。',
    'After import you return Home; connect with the Home switch. China-direct and auto-select are ready.',
    '国内直結・海外プロキシ・最速ノード自動選択は設定済みです。',
    '국내 직결·해외 프록시·최速 노드 자동 선택이 설정되어 있습니다.',
  ],
  // 设置引导 v0.99
  'setupGuide': ['设置引导', 'Setup guide', 'セットアップガイド', '설정 가이드'],
  'guideImport': ['导入订阅', 'Import subscription', '購読を読み込む', '구독 가져오기'],
  'guideImportSub': [
    '复制订阅链接，回来自动导入',
    'Copy a subscription link; returning imports it automatically',
    '購読リンクをコピーして貼り付けるだけ',
    '구독 링크를 복사해 붙여넣으면 됩니다',
  ],
  'guideNode': ['选节点', 'Pick a node', 'ノードを選ぶ', '노드 선택'],
  'guideNodeSub': [
    '自动选择已配好，首页点分组可手动选',
    'Auto-select is ready; tap a group on Home to pick manually',
    '自動選択は設定済み。ホームで手動選択も可',
    '자동 선택 준비 완료, 홈에서 수동 선택 가능',
  ],
  'guideModeTitle': ['模式怎么选', 'Choosing a mode', 'モードの選び方', '모드 선택'],
  'guideCommon': ['常用设置', 'Common settings', 'よく使う設定', '자주 쓰는 설정'],
  'guidePermSub': [
    '保活与通知，防后台被杀断连',
    'Keep-alive and notifications',
    '常駐と通知、バックグラウンド対策',
    '유지와 알림, 백그라운드 종료 방지',
  ],
  'guideLookSub': [
    '主题、色盘、软件图标',
    'Theme, palette and app icon',
    'テーマ・パレット・アイコン',
    '테마·팔레트·앱 아이콘',
  ],
  'guideNodeSubSub': [
    '更新订阅、测速与节点选项',
    'Subscription updates and node options',
    '購読更新とノード設定',
    '구독 업데이트와 노드 옵션',
  ],
  'guideKernelSub': [
    'sing-box / mihomo / Concord 切换',
    'Switch sing-box / mihomo / Concord',
    'sing-box / mihomo / Concord 切替',
    'sing-box / mihomo / Concord 전환',
  ],
  'guideImportFirst': [
    '先导入订阅，再连接',
    'Import a subscription first',
    '先に購読を読み込んでください',
    '먼저 구독을 가져오세요',
  ],
  'legacyTitle': [
    '检测到旧版 Prowl',
    'Old Prowl found',
    '旧版 Prowl があります',
    '이전 Prowl 발견',
  ],
  'legacySub': [
    '旧版配置在旧应用里，不会自动过来。打开旧版复制订阅链接，回来自动导入；本地配置用文件导入。',
    'Configs stay in the old app. Open it, copy the subscription link, then return here to import automatically; use file import for local configs.',
    '設定は旧アプリ内にあります。旧版で購読リンクをコピーして戻ると自動で読み込みます。ローカル設定はファイルから。',
    '설정은 이전 앱에 있습니다. 이전 앱에서 구독 링크를 복사해 돌아오면 자동 가져오기됩니다. 로컬 설정은 파일로 가져오세요.',
  ],
  'openLegacy': ['打开旧版', 'Open old app', '旧版を開く', '이전 앱 열기'],
  'emptyConfigTitle': ['还没有配置', 'No config yet', '設定がありません', '설정 없음'],
  'emptyConfigSub': [
    '复制订阅链接后打开引导，会识别并弹窗确认导入；也可以用上面的导入入口。',
    'Copy a subscription link and open the guide to import automatically, or use the import entries above.',
    '購読リンクをコピーしてガイドを開くと自動で読み込みます。上の入口も使えます。',
    '구독 링크를 복사하고 가이드를 열면 자동 가져오기됩니다. 위 항목도 사용할 수 있습니다.',
  ],
  'openGuide': ['打开设置引导', 'Open setup guide', 'ガイドを開く', '설정 가이드 열기'],
  'clipFoundTitle': [
    '发现订阅链接',
    'Subscription link found',
    '購読リンクを検出',
    '구독 링크 발견',
  ],
  'clipFoundSub': [
    '剪贴板里有订阅，导入吗？',
    'Import the subscription from clipboard?',
    'クリップボードの購読を読み込みますか？',
    '클립보드 구독을 가져올까요?',
  ],
  'clipImport': ['导入', 'Import', '読み込む', '가져오기'],
  'autoImported': [
    '已自动导入',
    'Imported automatically',
    '自動で読み込みました',
    '자동으로 가져왔습니다',
  ],
  'failVpn': [
    '没拿到 VPN 权限，连接开不了。点重新授权，在系统弹窗选允许。',
    'VPN permission not granted. Tap retry and allow it in the system dialog.',
    'VPN権限がありません。再試行して許可してください。',
    'VPN 권한이 없습니다. 다시 시도해 허용하세요.',
  ],
  'failNodeTimeout': [
    '节点连不上。先换自动选择（选最快的），还不行就更新订阅。',
    'Nodes unreachable. Switch to auto-select, or update the subscription.',
    'ノードに接続できません。自動選択に切り替えるか購読を更新。',
    '노드에 연결할 수 없습니다. 자동 선택으로 바꾸거나 구독을 업데이트하세요.',
  ],
  'failSubExpired': [
    '订阅链接可能过期了。先更新订阅，还不行去机场换新链接。',
    'Subscription link may have expired. Update it, or get a new link.',
    '購読リンクが期限切れの可能性があります。更新するか新しいリンクを。',
    '구독 링크가 만료됐을 수 있습니다. 업데이트하거나 새 링크를 받으세요.',
  ],
  'failConfig': [
    '这份配置有问题。换一份配置，或重新导入订阅。',
    'This config has a problem. Pick another or re-import.',
    'この設定に問題があります。別の設定を選ぶか再読み込みを。',
    '이 설정에 문제가 있습니다. 다른 설정을 고르거나 다시 가져오세요.',
  ],
  'failNetwork': [
    '网络没通。检查 Wi-Fi/流量后重试。',
    'Network unreachable. Check Wi-Fi/data and retry.',
    'ネットワークに接続できません。確認して再試行。',
    '네트워크에 연결할 수 없습니다. 확인 후 재시도하세요.',
  ],
  'retryConnect': ['重试连接', 'Retry', '再試行', '다시 연결'],
  'reauthorize': ['重新授权', 'Authorize again', '再許可', '다시 권한 허용'],
  'switchAuto': ['换自动选择', 'Use auto-select', '自動選択に切替', '자동 선택으로'],
  'updateSub': ['更新订阅', 'Update subscription', '購読を更新', '구독 업데이트'],
  'goConfigs': ['去配置页', 'Go to configs', '設定ページへ', '설정 페이지로'],
  'keepAliveTitle': [
    '防止被系统杀后台',
    'Keep it running in background',
    'バックグラウンドで止められないために',
    '백그라운드에서 종료되지 않도록',
  ],
  'keepAliveSub': [
    '把本应用加入电池优化白名单并允许自启动，连接更稳。',
    'Exempt from battery optimization and allow auto-start for a stable connection.',
    '電池最適化を除外し自動起動を許可すると安定します。',
    '배터리 최적화 제외와 자동 시작 허용 시 더 안정적입니다.',
  ],
  'batteryWhitelist': ['电池白名单', 'Battery whitelist', '電池ホワイトリスト', '배터리 화이트리스트'],
  'autoStartSettings': ['自启动设置', 'Auto-start settings', '自動起動設定', '자동 시작 설정'],
  'dontShowAgain': ['不再提示', "Don't show again", '再表示しない', '다시 표시 안 함'],
  'autoConnect': ['自动连接', 'Auto-connect', '自動接続', '자동 연결'],
  'autoConnectSub': [
    '开机或打开应用时自动连上',
    'Connect on boot or when opening the app',
    '起動時・アプリを開いたときに自動接続',
    '부팅 시·앱 열 때 자동 연결',
  ],
  'resetDefaults': ['恢复默认设置', 'Reset defaults', 'デフォルトに戻す', '기본값 복원'],
  'resetDefaultsSub': [
    '模式与测速回到开箱默认',
    'Mode & testing back to defaults',
    'モードを初期値へ',
    '모드 기본값으로',
  ],
  'resetConfirmTitle': [
    '恢复默认设置？',
    'Reset defaults?',
    'デフォルトに戻しますか？',
    '기본값으로 복원할까요?',
  ],
  'resetConfirmBody': [
    '恢复：智能模式、按延迟排序、测速地址、默认出口自动选择、自动配好。\n保留：配置/订阅/链接、外观语言主题、代理范围。',
    'Restores smart mode, sort, test URL, auto-select exit, auto setup. Keeps configs, appearance, per-app scope.',
    'スマートモード等を初期値に戻します。設定・外観は保持。',
    '스마트 모드 등을 기본값으로 복원합니다. 구성·외관은 유지.',
  ],
  'resetDone': ['已恢复默认设置', 'Defaults restored', 'デフォルトに戻しました', '기본값 복원 완료'],
  'rulesSection': ['规则', 'Rules', 'ルール', '규칙'],
  'on': ['开', 'On', 'オン', '켬'],
  'off': ['关', 'Off', 'オフ', '끔'],
  'rulesMaster': ['规则总开关', 'All rules', 'ルール全体', '규칙 전체'],
  'rulesMasterSub': [
    '关掉全部规则不生效，子开关保留',
    'Off disables all rules; sub-switches kept',
    'オフで全ルール無効、子設定は保持',
    '끄면 모든 규칙 비활성, 하위 설정 유지',
  ],
  'rulesSmartOnly': [
    '智能模式生效，全局/直连不受影响',
    'Smart mode only; Global/Direct unaffected',
    'スマート時のみ有効',
    '스마트 모드에서만 적용',
  ],
  'basicRules': ['基础规则', 'Basic rules', '基本ルール', '기본 규칙'],
  'serviceRules': ['服务分流', 'Service routing', 'サービス分流', '서비스 라우팅'],
  'enabledOf': ['已开 %d/%d', '%d/%d on', '%d/%d オン', '%d/%d 켬'],
  'noData': ['暂无数据', 'No data', 'データなし', '데이터 없음'],
  'presetAdBlock': ['屏蔽广告', 'Block ads', '広告をブロック', '광고 차단'],
  'presetAdBlockSub': [
    '内置广告域名直接拦下',
    'Built-in ad domains are rejected',
    '内蔵広告ドメインを遮断',
    '내장 광고 도메인 차단',
  ],
  'presetQuic': ['屏蔽 QUIC', 'Block QUIC', 'QUICをブロック', 'QUIC 차단'],
  'presetQuicSub': [
    '拦 UDP 443，强制走 TCP',
    'Rejects UDP 443, forcing TCP',
    'UDP 443を遮断しTCPへ',
    'UDP 443 차단, TCP 강제',
  ],
  'presetAi': ['AI 服务分流', 'AI services', 'AIサービス', 'AI 서비스'],
  'presetAiSub': [
    'ChatGPT 等走 AI 分组',
    'ChatGPT etc. via the AI group',
    'ChatGPT等をAIグループへ',
    'ChatGPT 등 AI 그룹으로',
  ],
  'presetYoutube': ['影音娱乐分流', 'Streaming', '動画・配信', '스트리밍'],
  'presetYoutubeSub': [
    'YouTube 走影音分组',
    'YouTube via the streaming group',
    'YouTubeを動画グループへ',
    'YouTube를 스트리밍 그룹으로',
  ],
  'presetGoogle': ['Google 分流', 'Google', 'Google', 'Google'],
  'presetGoogleSub': [
    'Google 服务走代理',
    'Google services via proxy',
    'Googleサービスをプロキシへ',
    'Google 서비스 프록시로',
  ],
  'presetTelegram': ['Telegram 分流', 'Telegram', 'Telegram', 'Telegram'],
  'presetTelegramSub': [
    '电报走代理',
    'Telegram via proxy',
    'Telegramをプロキシへ',
    'Telegram 프록시로',
  ],
  'presetGithub': ['GitHub 分流', 'GitHub', 'GitHub', 'GitHub'],
  'presetGithubSub': [
    'GitHub 走代理',
    'GitHub via proxy',
    'GitHubをプロキシへ',
    'GitHub 프록시로',
  ],
  'presetTiktok': ['TikTok 分流', 'TikTok', 'TikTok', 'TikTok'],
  'presetTiktokSub': [
    'TikTok 走影音分组',
    'TikTok via the streaming group',
    'TikTokを動画グループへ',
    'TikTok를 스트리밍 그룹으로',
  ],
  'presetFcm': ['推送分流', 'Push (FCM)', 'プッシュ (FCM)', '푸시 (FCM)'],
  'presetFcmSub': [
    '谷歌推送走代理',
    'Google push via proxy',
    'Googleプッシュをプロキシへ',
    'Google 푸시 프록시로',
  ],
  'builtinRules': ['内置规则', 'Built-in rules', '内蔵ルール', '내장 규칙'],
  'awaRules': ['秋风广告规则', 'AWAvenue ads', '秋風広告ルール', 'AWAvenue 광고 규칙'],
  'awaRulesSub': [
    '开=替代内置广告，关=用内置',
    'On replaces built-in ads; off uses built-in',
    'オンで内蔵広告を置換',
    '켜면 내장 광고 대체, 끄면 내장 사용',
  ],
  'awaAbout': [
    'TG-Twilight · GPL-3.0，每天自动更新，失败回退内置',
    'TG-Twilight · GPL-3.0, daily update, falls back to built-in',
    'TG-Twilight · GPL-3.0、毎日更新、失敗時は内蔵へ',
    'TG-Twilight · GPL-3.0, 매일 업데이트, 실패 시 내장 사용',
  ],
  'awaUpdated': ['已更新 %s', 'Updated %s', '%s 更新', '%s 업데이트'],
  'awaNever': [
    '还没下载，开启后自动下载',
    'Not downloaded yet; downloads when on',
    '未ダウンロード、オンで自動取得',
    '아직 없음, 켜면 자동 다운로드',
  ],
  'awaDownloading': ['正在下载…', 'Downloading…', 'ダウンロード中…', '다운로드 중…'],
  'awaUpdateNow': ['立即更新', 'Update now', '今すぐ更新', '지금 업데이트'],
  'awaUpdateDone': [
    '秋风规则已更新',
    'AWAvenue rules updated',
    '秋風ルールを更新しました',
    'AWAvenue 규칙 업데이트 완료',
  ],
  'awaImport': ['导入规则文件', 'Import rule file', 'ファイルをインポート', '파일 가져오기'],
  'awaImported': [
    '已导入 · 自动更新已暂停',
    'Imported · auto-update paused',
    'インポート済み · 自動更新停止中',
    '가져옴 · 자동 업데이트 일시중지',
  ],
  'awaImportDone': [
    '秋风规则已导入',
    'AWAvenue rules imported',
    '秋風ルールをインポートしました',
    'AWAvenue 규칙 가져오기 완료',
  ],
  'awaImportInvalid': [
    '不是有效的秋风规则文件',
    'Not a valid AWAvenue rule file',
    '有効な秋風ルールファイルではありません',
    '유효한 AWAvenue 규칙 파일이 아닙니다',
  ],
  'customImport': ['自定义导入', 'Custom & imported', 'カスタム・インポート', '사용자·가져오기'],
  'customRoutes': ['自定义路由', 'Custom routes', 'カスタムルート', '사용자 라우팅'],
  'customRoutesSub': [
    '自己的规则优先于内置',
    'Your rules come first',
    '自分のルールが最優先',
    '내 규칙이 최우선',
  ],
  'addRoute': ['新增规则', 'Add rule', 'ルール追加', '규칙 추가'],
  'editRoute': ['编辑规则', 'Edit rule', 'ルール編集', '규칙 편집'],
  'routeName': ['名称', 'Name', '名前', '이름'],
  'routeDomains': ['域名', 'Domains', 'ドメイン', '도메인'],
  'routeDomainsHint': [
    '一行一个，如 example.com（含子域名）',
    'One per line, e.g. example.com (incl. subdomains)',
    '1行に1つ、例 example.com',
    '한 줄에 하나, 예 example.com',
  ],
  'routeCidrs': ['IP 段', 'IP ranges', 'IP範囲', 'IP 대역'],
  'routeCidrsHint': [
    '一行一个，如 1.2.3.0/24',
    'One per line, e.g. 1.2.3.0/24',
    '1行に1つ、例 1.2.3.0/24',
    '한 줄에 하나, 예 1.2.3.0/24',
  ],
  'routeApps': ['应用', 'Apps', 'アプリ', '앱'],
  'routeAppsHint': ['点按选择应用', 'Tap to pick apps', 'タップして選択', '눌러서 앱 선택'],
  'routePorts': ['端口', 'Ports', 'ポート', '포트'],
  'routePortsHint': [
    '如 443 或 8000-9000，逗号分隔',
    'e.g. 443 or 8000-9000, comma separated',
    '例 443、8000-9000',
    '예 443, 8000-9000',
  ],
  'routeNetwork': ['网络', 'Network', 'ネットワーク', '네트워크'],
  'netAll': ['全部', 'All', 'すべて', '전체'],
  'routeAction': ['动作', 'Action', 'アクション', '동작'],
  'actionProxy': ['代理', 'Proxy', 'プロキシ', '프록시'],
  'actionDirect': ['直连', 'Direct', '直接', '직결'],
  'actionBlock': ['屏蔽', 'Block', 'ブロック', '차단'],
  'noCustomRoutes': [
    '还没有自定义规则',
    'No custom rules yet',
    'カスタムルールはまだありません',
    '사용자 규칙이 없습니다',
  ],
  'importRoutes': ['导入', 'Import', 'インポート', '가져오기'],
  'exportRoutes': ['导出', 'Export', 'エクスポート', '내보내기'],
  'importRouteFile': ['从文件导入', 'Import from file', 'ファイルから', '파일에서 가져오기'],
  'importRouteFileSub': [
    '规则 JSON 或规则集 .srs',
    'Rules JSON or rule-set .srs',
    'ルールJSON / .srs',
    '규칙 JSON 또는 .srs',
  ],
  'importRouteUrl': [
    '从链接导入规则集',
    'Import rule-set from URL',
    'URLからルールセット',
    'URL에서 규칙 세트',
  ],
  'importRouteUrlSub': [
    '.srs 或 .json 链接，下载校验后启用',
    '.srs/.json link; verified before enabling',
    '.srs/.json、検証後に有効化',
    '.srs/.json, 검증 후 활성화',
  ],
  'exportRouteFile': ['导出到文件', 'Export to file', 'ファイルへ', '파일로 내보내기'],
  'shareRoutes': ['分享', 'Share', '共有', '공유'],
  'importedN': ['已导入 %d 条', 'Imported %d rules', '%d 件インポート', '%d개 가져옴'],
  'exported': ['已导出', 'Exported', 'エクスポート完了', '내보냄'],
  'ruleSetLabel': ['规则集', 'Rule-set', 'ルールセット', '규칙 세트'],
  'appsN': ['%d 个应用', '%d apps', '%d アプリ', '앱 %d개'],
  'portsLabel': ['端口 %s', 'Port %s', 'ポート %s', '포트 %s'],
};

/// 测试版 flavor（com.jamie.prowl.test）一处状态，
/// 快照 isTestBuild 喂入；应用名/关于/更新区都读它。
bool _isTestBuild = false;

String t(String key) {
  if (key == 'appName' && _isTestBuild) key = 'appNameTest';
  return _str[key]?[_lang()] ?? key;
}

// ---- 状态 ----

class Snap {
  Map<dynamic, dynamic> m = {};
  int get state => (m['state'] as num?)?.toInt() ?? 0;
  // 真实状态为准：desired 只是意图，不冒充已连接（v1.04）
  bool get on => state == 1 || state == 2;

  String get lastError => (m['lastError'] as String?) ?? '';
  String get lastErrorDetail => (m['lastErrorDetail'] as String?) ?? '';
  List<dynamic> list(String k) => (m[k] as List?) ?? const [];
  String str(String k) => (m[k] as String?) ?? '';
  int integer(String k) => (m[k] as num?)?.toInt() ?? 0;
  bool boolean(String k) => m[k] == true;
  bool boolOr(String k, bool def) => m[k] is bool ? m[k] as bool : def;
  int intOr(String k, int def) => (m[k] as num?)?.toInt() ?? def;
}

final _snap = ValueNotifier<Snap>(Snap());

/// 测试种子：只供 widget 测试注入配置列表。
void debugSetSnapForTest(Map<dynamic, dynamic> m) {
  _snap.value = Snap()..m = Map<dynamic, dynamic>.of(m);
}

/// 全风格底栏悬浮黄金比例（Jamie v0.95）：无贴底选项。
bool _floatingNav(Snap snap) => true;

/// 首页布局固定（Jamie v0.95 删卡片顺序）：流量→活跃内存→开关。
const homeCardOrder = ['speed', 'live', 'control'];

/// 增量快照合并：原生大块字段（配置/分组/连接等）哈希未变
/// 时不重推，Dart 保留旧值；带 _full 标记或本地为空时整表
/// 替换（冷启动/回前台/getSnapshot 全量对齐，不陈旧）。
Map<dynamic, dynamic> mergeSnapMap(
  Map<dynamic, dynamic> prev,
  Map<dynamic, dynamic> incoming,
) {
  if (incoming['_full'] == true || prev.isEmpty) {
    return Map<dynamic, dynamic>.of(incoming)..remove('_full');
  }
  return <dynamic, dynamic>{...prev, ...incoming}..remove('_full');
}

final _navKey = GlobalKey<NavigatorState>();
final _pageStorageBucket = PageStorageBucket();
// 设置各页后台保活：离开/切后台再回来状态不死（筛选/搜索/日志/未保存编辑）
int _keepActivityTab = 0;
String _keepActivityFilter = 'all';
String _keepActivityQuery = '';
String _keepDiagLog = '';
String _keepCrashLog = '';
String _keepCoreLog = '';
Set<String>? _keepPerAppSelected;
int? _keepPerAppMode;
String _keepPerAppQuery = '';
bool _keepKernelEdit = false;
Set<String> _keepKernelSelected = {};
Map<String, Object?>? _keepTunEdit;
bool _updateDialogShowing = false;

/// 本次打开已自动弹过的版本：同一版不重复弹，新版再弹；
/// 点「稍后」另有原生当天记录，下次打开（次日）再弹。
String _updatePromptShownTag = '';

/// 等安装授权回来续装：下完校验过但无安装权限时置位，
/// 从系统授权页返回且已授权就自动拉起安装，用户只点安装。
bool _pendingInstall = false;

/// 自动弹窗判定（打开软件查到新版才弹）：自动检查关、
/// 当天点过稍后、本次已弹过同版、弹窗已在，一律不弹。
bool shouldShowUpdatePrompt({
  required String state,
  required bool autoOn,
  required bool snoozedToday,
  required String tag,
  required String shownTag,
  required bool dialogShowing,
}) =>
    (state == 'available' || state == 'ready') &&
    autoOn &&
    !snoozedToday &&
    tag.isNotEmpty &&
    tag != shownTag &&
    !dialogShowing;

/// 下载进度窗动作判定。根因修复（Jamie 真机「点了下载不会跳转」）：
/// 快照是异步构建推送的，点下载后进度窗先打开、快照里还是旧的
/// available；旧逻辑把 available 当终态，进度窗一打开就自关，
/// 下载在后台跑完也没人拉安装，点了跟没点一样。
/// 现在：available 只在用户点了取消时才关窗；error 只认本次
/// 真下载过之后出现的；ready 立刻进安装。
String updateDownloadAction({
  required String state,
  required bool seenDownloading,
  required bool cancelRequested,
}) {
  if (state == 'ready') return 'install';
  if (state == 'error' && seenDownloading) return 'error';
  if (state == 'available' && cancelRequested) return 'close';
  return 'wait';
}

/// 授权回来续装判定：待装、已授权、包已下好校验过才续，
/// 未授权不反复跳授权页。
bool shouldResumeInstall({
  required bool pending,
  required bool canInstall,
  required String state,
}) => pending && canInstall && state == 'ready';

/// 无配置引导判定：只冷启动首次、无配置、根页面且不在
/// 设置页、无弹窗时自动推。设置页只点引导按钮才打开；
/// 回前台/快照到达/删光配置都不自动弹。
bool shouldAutoShowGuide({
  required bool configsKnown,
  required int configCount,
  required bool shownThisEpisode,
  required bool rootRoute,
  required bool dialogBusy,
  bool coldStart = true,
  bool onSettingsPage = false,
}) =>
    coldStart &&
    !onSettingsPage &&
    configsKnown &&
    configCount == 0 &&
    !shownThisEpisode &&
    rootRoute &&
    !dialogBusy;

/// 更新说明简洁版：去掉 Markdown 标记与下载表格/链接段，
/// 只留标题行与条目，弹窗里一眼看完。
String cleanUpdateNotes(String raw) {
  final out = <String>[];
  for (var line in raw.split('\n')) {
    line = line.trim();
    if (line.isEmpty) continue;
    if (line.startsWith('|')) continue; // 下载表格
    if (line.startsWith('##')) continue; // 段标题（本次更新/下载）
    line = line.replaceAll('**', '');
    line = line.replaceAllMapped(
      RegExp(r'\[([^\]]+)\]\([^)]*\)'),
      (m) => m.group(1) ?? '',
    );
    if (line.startsWith('- ')) line = '· ${line.substring(2)}';
    if (line.contains('覆盖安装保留数据')) continue;
    out.add(line);
    if (out.length >= 10) break;
  }
  return out.join('\n');
}

/// 深链导入成功后跳配置页的请求（Shell 监听）。
final _pageRequest = ValueNotifier<int>(-1);
final _currentPage = ValueNotifier<int>(0);
int _deepHandledSeq = 0;
bool _deepDialogShowing = false;

/// 一键导入深链确认窗：显示名称与来源域名，用户点导入才拉取，
/// 取消什么都不发生。订阅地址不进 Dart 层。
void _maybeShowDeepLink(Snap snap) {
  final seq = snap.integer('deepLinkSeq');
  if (seq == 0 || seq == _deepHandledSeq || _deepDialogShowing) {
    return;
  }
  if (_updateDialogShowing) return;
  final ctx = _navKey.currentContext;
  if (ctx == null || !ctx.mounted) return;
  _deepHandledSeq = seq;
  _deepDialogShowing = true;
  final name = snap.str('deepLinkName');
  final host = snap.str('deepLinkHost');
  _showProwlDialog<void>(
    context: ctx,
    builder: (dlgCtx) => AlertDialog(
      title: Text(t('deepImportTitle')),
      content: Column(
        mainAxisSize: MainAxisSize.min,
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          if (name.isNotEmpty) Text(name),
          if (host.isNotEmpty) Text('${t('deepImportSource')}：$host'),
        ],
      ),
      actions: [
        TextButton(
          onPressed: () async {
            await _call('dismissDeepLink').catchError((_) => null);
            if (dlgCtx.mounted) Navigator.pop(dlgCtx);
          },
          child: Text(t('cancel')),
        ),
        FilledButton(
          onPressed: () async {
            Navigator.pop(dlgCtx);
            try {
              final r = await _withImportProgress(
                ctx,
                () => _call('confirmDeepLinkImport'),
              );
              await _refresh();
              _pageRequest.value = 1;
              if (ctx.mounted && r is String) _toast(ctx, r);
            } catch (e) {
              if (ctx.mounted) _toast(ctx, '$e');
            }
          },
          child: Text(t('deepImportAction')),
        ),
      ],
    ),
  ).whenComplete(() => _deepDialogShowing = false);
}

/// 更新窗口（照参考体验）：新版本号+更新说明+立即更新/稍后。
Future<void> _showUpdateDialog(BuildContext context) async {
  if (_updateDialogShowing) return;
  _updateDialogShowing = true;
  final snap = _snap.value;
  try {
    await _showProwlDialog<void>(
      context: context,
      builder: (ctx) => AlertDialog(
        title: Text('${t('newVersion')} ${snap.str('updTag')}'),
        content: ConstrainedBox(
          constraints: const BoxConstraints(maxHeight: 320),
          child: SingleChildScrollView(
            child: SelectableText(
              cleanUpdateNotes(snap.str('updNotes')).isEmpty
                  ? snap.str('updTag')
                  : cleanUpdateNotes(snap.str('updNotes')),
            ),
          ),
        ),
        actions: [
          TextButton(
            onPressed: () async {
              await _call('snoozeUpdate').catchError((_) => null);
              if (ctx.mounted) Navigator.pop(ctx);
            },
            child: Text(t('later')),
          ),
          FilledButton(
            onPressed: () {
              Navigator.pop(ctx);
              _startUpdateDownload(context);
            },
            child: Text(t('updateNow')),
          ),
        ],
      ),
    );
  } finally {
    _updateDialogShowing = false;
  }
}

/// 下载进度窗口：进度条+已下载/总大小，取消真取消，
/// 下完校验通过自动拉起系统安装。
bool _updateDownloadShowing = false;

/// 下载进度窗：点下载立刻出窗（不等原生返回），进度条+已下载/总大小，
/// 取消真取消，失败窗内重试，下完校验通过自动拉起系统安装。
/// 旧 available 快照不关窗（见 updateDownloadAction 根因说明）。
Future<void> _startUpdateDownload(BuildContext context) async {
  if (_updateDownloadShowing) return;
  _updateDownloadShowing = true;
  var seenDownloading = false;
  var cancelRequested = false;
  var handled = false;
  String? startError;
  var kickedOff = false;
  try {
    await _showProwlDialog<void>(
      context: context,
      barrierDismissible: false,
      builder: (ctx) => StatefulBuilder(
        builder: (ctx, setLocal) {
          Future<void> kickOff() async {
            final r = await _call('downloadUpdate').catchError((_) => null);
            if (r == 'noUrl' || r == null) {
              if (ctx.mounted) {
                setLocal(() => startError = t('updateFailed'));
              }
            }
          }

          // 首帧后立刻启动下载，窗已可见，点击有即时反馈
          if (!kickedOff) {
            kickedOff = true;
            WidgetsBinding.instance.addPostFrameCallback((_) {
              if (ctx.mounted && !handled) kickOff();
            });
          }
          return ValueListenableBuilder<Snap>(
            valueListenable: _snap,
            builder: (ctx, snap, _) {
              final state = snap.str('updState');
              if (state == 'downloading') seenDownloading = true;
              final action = updateDownloadAction(
                state: state,
                seenDownloading: seenDownloading,
                cancelRequested: cancelRequested,
              );
              if ((action == 'install' || action == 'close') && !handled) {
                handled = true;
                WidgetsBinding.instance.addPostFrameCallback((_) async {
                  if (!ctx.mounted) return;
                  Navigator.pop(ctx);
                  if (action == 'install') {
                    final r = await _call('installUpdate')
                        .catchError((_) => null);
                    if (r == 'needPermission') {
                      _pendingInstall = true;
                      if (context.mounted) {
                        _toast(context, t('installPermHint'));
                      }
                    } else if (r != 'installing' && context.mounted) {
                      _toast(context, t('updateFailed'));
                    }
                  }
                });
              }
              final failed = startError != null || action == 'error';
              final done = snap.integer('updDownloaded');
              final total = snap.integer('updTotal');
              return AlertDialog(
                title: Text(
                  failed
                      ? t('updateFailed')
                      : '${t('downloading')} ${snap.str('updTag')}',
                ),
                content: failed
                    ? SelectableText(startError ?? snap.str('updError'))
                    : Column(
                        mainAxisSize: MainAxisSize.min,
                        crossAxisAlignment: CrossAxisAlignment.start,
                        children: [
                          LinearProgressIndicator(
                            value: total > 0 && seenDownloading
                                ? snap.integer('updProgress') / 100
                                : null,
                          ),
                          const SizedBox(height: 12),
                          Text(
                            total > 0 && seenDownloading
                                ? '${_bytes(done)} / ${_bytes(total)} · ${snap.integer('updProgress')}%'
                                : _bytes(seenDownloading ? done : 0),
                            style: const TextStyle(
                              fontFeatures: [FontFeature.tabularFigures()],
                            ),
                          ),
                        ],
                      ),
                actions: failed
                    ? [
                        TextButton(
                          onPressed: () => Navigator.pop(ctx),
                          child: Text(t('later')),
                        ),
                        FilledButton(
                          onPressed: () {
                            setLocal(() {
                              startError = null;
                              seenDownloading = false;
                              cancelRequested = false;
                              handled = false;
                            });
                            kickOff();
                          },
                          child: Text(t('retry')),
                        ),
                      ]
                    : [
                        TextButton(
                          onPressed: () async {
                            setLocal(() => cancelRequested = true);
                            await _call('cancelUpdate').catchError((_) => null);
                          },
                          child: Text(t('cancelDownload')),
                        ),
                      ],
              );
            },
          );
        },
      ),
    );
  } finally {
    _updateDownloadShowing = false;
  }
}

/// 手动检查：有新版弹窗口，已最新明确提示，失败给 Release 入口。
Future<void> _manualCheckUpdate(BuildContext context) async {
  if (_isTestBuild) {
    _toast(context, t('testNoUpdate'));
    return;
  }
  _toast(context, t('checkingUpdate'));
  Object? r;
  try {
    r = await _call('checkUpdate', {'auto': false});
  } catch (_) {}
  await _refresh();
  if (!context.mounted) return;
  if (r == 'available' || r == 'ready') {
    await _showUpdateDialog(context);
  } else if (r == 'latest') {
    _toast(context, t('latestVersion'));
  } else {
    final snap = _snap.value;
    await _showProwlDialog<void>(
      context: context,
      builder: (ctx) => AlertDialog(
        title: Text(t('updateFailed')),
        content: SelectableText(snap.str('updError')),
        actions: [
          TextButton(
            onPressed: () => Navigator.pop(ctx),
            child: Text(t('later')),
          ),
          TextButton(
            onPressed: () async {
              Navigator.pop(ctx);
              await _call('openUrl', {
                'url': 'https://github.com/guguli685-creator/Prowl/releases',
              }).catchError((_) => null);
            },
            child: Text(t('openReleasePage')),
          ),
          FilledButton(
            onPressed: () async {
              Navigator.pop(ctx);
              await _manualCheckUpdate(context);
            },
            child: Text(t('retry')),
          ),
        ],
      ),
    );
  }
}

/// 多选态底栏覆盖：配置页多选时发布多选栏，Shell 用它替换
/// 导航栏（同一位置同一形态），退出多选置空恢复导航栏。
final _bottomBarOverride = ValueNotifier<Widget?>(null);

/// 最近 60 秒上下行真采样（每秒快照一份），首页波形图用。
final _downHist = <double>[];
final _upHist = <double>[];
final _memHist = <double>[];
int _lastSampleMs = 0;
int _histVersion = 0;

void _sampleRates(Snap snap) {
  final now = DateTime.now().millisecondsSinceEpoch;
  if (now - _lastSampleMs < 900) return;
  _lastSampleMs = now;
  final on = snap.state == 2;
  // 计数器重置/重连/回滚时内核速率差分可为负，入历史前钳到 0，
  // 负样本会把波形画到基线以下压文字（Jamie 真机截图根因）
  double clampRate(int v) => on && v > 0 ? v.toDouble() : 0;
  _downHist.add(clampRate(snap.integer('downlink')));
  _upHist.add(clampRate(snap.integer('uplink')));
  final kernelMem = snap.integer('memory');
  _memHist.add(
    (kernelMem > 0 ? kernelMem : snap.integer('memoryPss')).toDouble(),
  );
  while (_downHist.length > 60) {
    _downHist.removeAt(0);
    _upHist.removeAt(0);
  }
  while (_memHist.length > 60) {
    _memHist.removeAt(0);
  }
  _histVersion++;
}

Future<void> _refresh() async {
  try {
    final r = await _methods
        .invokeMethod<Map<dynamic, dynamic>>('getSnapshot')
        .timeout(const Duration(seconds: 4));
    // 合并进现有快照：单飞构建可能回增量图，大块不能丢
    if (r != null) {
      _snap.value = Snap()..m = mergeSnapMap(_snap.value.m, r);
      _isTestBuild = _snap.value.boolean('isTestBuild');
    }
  } catch (_) {}
}

Future<Object?> _call(String method, [Map<String, Object?>? args]) async {
  try {
    return await _methods.invokeMethod(method, args);
  } on PlatformException catch (e) {
    throw e.message ?? e.code;
  }
}

String _rate(num bps) {
  if (bps < 1024) return '$bps B/s';
  if (bps < 1024 * 1024) return '${(bps / 1024).toStringAsFixed(1)} KB/s';
  return '${(bps / 1024 / 1024).toStringAsFixed(1)} MB/s';
}

String _bytes(num b) {
  if (b < 1024) return '$b B';
  if (b < 1024 * 1024) return '${(b / 1024).toStringAsFixed(1)} KB';
  if (b < 1024 * 1024 * 1024) {
    return '${(b / 1024 / 1024).toStringAsFixed(1)} MB';
  }
  return '${(b / 1024 / 1024 / 1024).toStringAsFixed(2)} GB';
}

void _toast(BuildContext context, String msg) {
  // 长错误完整显示可复制，不塞胶囊截断；短提示小圆角 snackbar。
  if (msg.length > 60) {
    _showProwlDialog<void>(
      context: context,
      builder: (ctx) => AlertDialog(
        content: SingleChildScrollView(child: SelectableText(msg)),
        actions: [
          TextButton(
            onPressed: () async {
              await Clipboard.setData(ClipboardData(text: msg));
              if (ctx.mounted) Navigator.pop(ctx);
            },
            child: Text(t('copy')),
          ),
          TextButton(
            onPressed: () => Navigator.pop(ctx),
            child: Text(t('close')),
          ),
        ],
      ),
    );
    return;
  }
  final m = ScaffoldMessenger.of(context);
  m.clearSnackBars();
  m.showSnackBar(
    SnackBar(
      content: Text(msg),
      duration: const Duration(milliseconds: 1600),
      behavior: SnackBarBehavior.floating,
      shape: RoundedRectangleBorder(
        borderRadius: BorderRadius.circular(_rInner),
      ),
      margin: const EdgeInsets.fromLTRB(_s16, 0, _s16, 76),
    ),
  );
}

/// 首页错误只显一行中文摘要，英文长详情进弹窗可复制、
/// 诊断日志留全文，不再整屏红字铺首页。
String _errorSummary(Snap snap) {
  final err = snap.lastError;
  // 后台自动处理文案本身说清去向，完整显示不截断、不加后缀，
  // 不引用户去任何管理页（规则是隐藏逻辑）
  if (err.contains('后台自动处理')) return err;
  String head;
  if (err.contains('已回滚')) {
    head = '${t('reloadFailed')}，已回滚，连接保持';
  } else if (err.contains('连接保持')) {
    head = '${t('reloadFailed')}，连接保持';
  } else {
    var s = err.split('（').first.split('(').first.trim();
    if (s.length > 36 || s.isEmpty) {
      s = snap.state == 2 ? t('reloadFailed') : t('startFailed');
    }
    head = s;
  }
  return snap.lastErrorDetail.isEmpty ? head : '$head · ${t('errorDetail')}';
}

/// 失败分类（与原生 Box.classifyError 同口径，旧快照兜底）：
/// 只认关键词，认不出 unknown，不编造原因。
String failKindOf(String err) {
  if (err.isEmpty) return '';
  final s = err.toLowerCase();
  if (err.contains('后台自动处理')) return 'ruleset';
  if (s.contains('vpn') &&
      (err.contains('权限') ||
          s.contains('permission') ||
          s.contains('denied'))) {
    return 'vpn';
  }
  if (err.contains('过期') ||
      s.contains('http 401') ||
      s.contains('http 403') ||
      err.contains('无权限')) {
    return 'subExpired';
  }
  if (err.contains('超时') || s.contains('timeout') || s.contains('timed out')) {
    return 'nodeTimeout';
  }
  if (err.contains('配置') ||
      s.contains('decode') ||
      s.contains('check') ||
      s.contains('invalid')) {
    return 'config';
  }
  if (s.contains('network') ||
      s.contains('connect') ||
      s.contains('dns') ||
      err.contains('网络')) {
    return 'network';
  }
  return 'unknown';
}

/// 子页进出：全宽推入（不透明底，只滑不淡），底层页
/// 视差左移 22%+轻压暗，两页文字永不同位叠加（旧版只滑
/// 8%，两页标题几乎同位，真机重影）。emphasized 曲线
/// 起步收尾都顺，中途返回从当前位置反向，可打断。
Widget _pageTransition(
  BuildContext context,
  Animation<double> animation,
  Animation<double> secondaryAnimation,
  Widget child,
) {
  if (ProwlMotion.reduced(context)) return child;
  final primary = Tween(
    begin: const Offset(1, 0),
    end: Offset.zero,
  ).chain(CurveTween(curve: ProwlMotion.emphasized)).animate(animation);
  final secondary = Tween(begin: Offset.zero, end: const Offset(-0.22, 0))
      .chain(CurveTween(curve: ProwlMotion.emphasized))
      .animate(secondaryAnimation);
  return SlideTransition(
    position: secondary,
    child: SlideTransition(
      position: primary,
      child: Stack(
        fit: StackFit.expand,
        children: [
          ColoredBox(
            color: Theme.of(context).scaffoldBackgroundColor,
            child: child,
          ),
          // 被覆盖时轻压暗，深度感不靠文字淡入淡出
          Positioned.fill(
            child: IgnorePointer(
              child: AnimatedBuilder(
                animation: secondaryAnimation,
                builder: (context, _) => ColoredBox(
                  color: Colors.black.withValues(
                    alpha:
                        0.12 *
                        ProwlMotion.emphasized.transform(
                          secondaryAnimation.value.clamp(0.0, 1.0),
                        ),
                  ),
                ),
              ),
            ),
          ),
        ],
      ),
    ),
  );
}

Route<T> _route<T>(BuildContext context, Widget page) => PageRouteBuilder<T>(
  pageBuilder: (_, _, _) => page,
  transitionDuration: ProwlMotion.of(context, ProwlMotion.page),
  reverseTransitionDuration: ProwlMotion.of(context, ProwlMotion.pageReverse),
  transitionsBuilder: (ctx, animation, secondaryAnimation, child) =>
      _pageTransition(ctx, animation, secondaryAnimation, child),
);

/// 弹窗统一入口：缩放 0.92->1+淡入（框架 _buildMaterialDialog
/// Transitions），时长曲线走 token，减弱动效零时长。
Future<T?> _showProwlDialog<T>({
  required BuildContext context,
  required WidgetBuilder builder,
  bool barrierDismissible = true,
}) => showDialog<T>(
  context: context,
  builder: builder,
  barrierDismissible: barrierDismissible,
  animationStyle: AnimationStyle(
    duration: ProwlMotion.of(context, ProwlMotion.dialog),
    curve: ProwlMotion.emphasizedDecelerate,
    reverseCurve: ProwlMotion.emphasizedAccelerate,
  ),
);

/// 底部窗口统一入口：升起/收起走 token（拖动跟手逻辑不变，
/// 拖到哪停哪）；减弱动效零时长。
Future<T?> _showProwlSheet<T>({
  required BuildContext context,
  required WidgetBuilder builder,
  bool isScrollControlled = false,
  bool isDismissible = true,
  bool? showDragHandle,
  Color? backgroundColor,
  Color? barrierColor,
  ShapeBorder? shape,
}) => showModalBottomSheet<T>(
  context: context,
  builder: builder,
  isScrollControlled: isScrollControlled,
  isDismissible: isDismissible,
  enableDrag: true,
  showDragHandle: showDragHandle ?? isDismissible,
  backgroundColor: backgroundColor,
  barrierColor: barrierColor,
  shape: shape,
  sheetAnimationStyle: AnimationStyle(
    duration: ProwlMotion.of(context, ProwlMotion.sheet),
    reverseDuration: ProwlMotion.of(context, ProwlMotion.sheetReverse),
    curve: ProwlMotion.emphasizedDecelerate,
    reverseCurve: ProwlMotion.emphasizedAccelerate,
  ),
);

/// 共用壳窗口的系统 sheet 层必须隐形（v1.14 根修叠层）：
/// 主题 bottomSheetTheme 自带圆角形状背景、showDragHandle
/// 自带手柄，与壳的圆角背景+手柄叠成双顶边横缝。壳窗口
/// 一律透明底、方角、无系统手柄，顶边/手柄只剩壳一份。
const _shellSheetShape = RoundedRectangleBorder(
  borderRadius: BorderRadius.zero,
);

/// 节点组底部窗口壳：固定八成高、顶部圆角、手柄、表头、
/// 拖拽下拉关闭（拖到哪停哪、无吸附点、无标题×）。
/// 配置窗口 v1.15 已滚回 v1.09 原样，不再共用此壳。
class _ProwlSheetShell extends StatefulWidget {
  final Key? shellKey;
  final Widget Function(
    BuildContext context,
    Widget Function(Widget child) dragArea,
  )
  builder;

  const _ProwlSheetShell({this.shellKey, required this.builder});

  @override
  State<_ProwlSheetShell> createState() => _ProwlSheetShellState();
}

class _ProwlSheetShellState extends State<_ProwlSheetShell> {
  double _dragDy = 0;
  bool _closing = false;

  void _close() {
    if (_closing || !mounted) return;
    _closing = true;
    Navigator.pop(context);
  }

  /// 拖手柄/表头下拉：整窗跟手下移，松手过阈值/快甩关闭，
  /// 不够则回弹原位（节点组窗口原逻辑，原样共用）。
  Widget _dragArea(Widget child) => GestureDetector(
    behavior: HitTestBehavior.opaque,
    onVerticalDragUpdate: (d) =>
        setState(() => _dragDy = (_dragDy + d.delta.dy).clamp(0.0, 320.0)),
    onVerticalDragEnd: (d) {
      final v = d.primaryVelocity ?? 0;
      if (_dragDy > 60 || (v > 500 && _dragDy > 16)) {
        _close();
      } else {
        setState(() => _dragDy = 0);
      }
    },
    child: child,
  );

  @override
  Widget build(BuildContext context) {
    final cs = Theme.of(context).colorScheme;
    return AnimatedContainer(
      duration: _dragDy > 0
          ? Duration.zero
          : ProwlMotion.of(context, ProwlMotion.fast),
      curve: ProwlMotion.emphasized,
      transform: Matrix4.translationValues(0, _dragDy, 0),
      child: FractionallySizedBox(
        key: widget.shellKey,
        alignment: Alignment.bottomCenter,
        heightFactor: 0.8,
        child: Container(
          decoration: BoxDecoration(
            color: cs.surfaceContainerLowest,
            borderRadius: BorderRadius.vertical(
              top: Radius.circular(_sheetRadius.value),
            ),
          ),
          child: Column(
            children: [
              _dragArea(
                Column(
                  children: [
                    const SizedBox(height: 10),
                    Container(
                      key: const ValueKey('sheet-handle'),
                      width: 36,
                      height: 4,
                      decoration: BoxDecoration(
                        color: cs.outlineVariant,
                        borderRadius: BorderRadius.circular(999),
                      ),
                    ),
                  ],
                ),
              ),
              Expanded(child: widget.builder(context, _dragArea)),
            ],
          ),
        ),
      ),
    );
  }
}

/// 节点组窗口表头：左大标题+副标题，右上图标位，下方分隔线。
Widget _sheetHeader(
  BuildContext context, {
  required String title,
  Key? titleKey,
  String? subtitle,
  required List<Widget> actions,
  Widget? below,
  Widget? dividerOverlay,
}) {
  final cs = Theme.of(context).colorScheme;
  return Column(
    children: [
      Padding(
        padding: const EdgeInsets.fromLTRB(_s16, 12, 8, 8),
        child: Row(
          crossAxisAlignment: CrossAxisAlignment.center,
          children: [
            Expanded(
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  Text(
                    title,
                    key: titleKey,
                    style: const TextStyle(
                      fontSize: 18,
                      height: 1.3,
                      fontWeight: FontWeight.w700,
                    ),
                  ),
                  if (subtitle != null) ...[
                    const SizedBox(height: 2),
                    Text(
                      subtitle,
                      style: TextStyle(
                        fontSize: 12.5,
                        height: 1.3,
                        color: cs.onSurfaceVariant,
                      ),
                    ),
                  ],
                ],
              ),
            ),
            ...actions,
          ],
        ),
      ),
      ?below,
      Stack(
        children: [
          Divider(
            height: 1,
            thickness: 0.6,
            color: cs.outlineVariant.withValues(alpha: 0.5),
          ),
          if (dividerOverlay != null)
            Positioned(
              left: _s16,
              right: _s16,
              bottom: 0,
              child: dividerOverlay,
            ),
        ],
      ),
    ],
  );
}

/// 柔和粉彩 tonal：全部由 seed 同色相派生（只变饱和/明度，绝不移色相），
/// 杜绝 fromSeed expressive 那种绿/粉串色。seed 为色盘选择，默认蓝。
Color _tonal(Color seed, double saturation, double lightness) {
  final hsl = HSLColor.fromColor(seed);
  // 灰色 seed 保持灰，不硬造色相
  final sat = hsl.saturation < 0.08 ? hsl.saturation : saturation;
  return hsl
      .withSaturation(safeClampD(sat, 0.0, 1.0))
      .withLightness(safeClampD(lightness, 0.0, 1.0))
      .toColor();
}

/// 清爽风格（吸收 ClashBorbo 式浅灰底/白卡/蓝强调，
/// 做 Prowl 自己的）：表面中性灰不染色，强调色仍走
/// 色盘 seed（默认蓝），明暗三档照常。
ColorScheme _scheme(Color seed, Brightness b, {bool simple = false}) {
  final base = _schemeBase(seed, b);
  if (b == Brightness.dark) {
    final scheme = base.copyWith(
      surface: const Color(0xFF131417),
      onSurface: const Color(0xFFF2F3F5),
      onSurfaceVariant: const Color(0xFFA7ABB3),
      surfaceContainerLowest: const Color(0xFF1D1F23),
      surfaceContainerLow: const Color(0xFF22252A),
      surfaceContainer: const Color(0xFF26292F),
      surfaceContainerHigh: const Color(0xFF2C2F36),
      surfaceContainerHighest: const Color(0xFF33373F),
      outline: const Color(0xFF6B7078),
      outlineVariant: const Color(0xFF33373F),
    );
    // 简洁：选中胶囊浅灰，不染色
    return simple
        ? scheme.copyWith(
            surface: const Color(0xFF101114),
            primaryContainer: const Color(0xFF2C2F36),
            onPrimaryContainer: const Color(0xFFF2F3F5),
          )
        : scheme;
  }
  final scheme = base.copyWith(
    surface: const Color(0xFFF2F3F5),
    onSurface: const Color(0xFF17191C),
    onSurfaceVariant: const Color(0xFF6B7078),
    surfaceContainerLowest: Colors.white,
    surfaceContainerLow: const Color(0xFFFAFAFB),
    surfaceContainer: const Color(0xFFECEEF1),
    surfaceContainerHigh: const Color(0xFFE3E6EA),
    surfaceContainerHighest: const Color(0xFFD9DDE3),
    outline: const Color(0xFFB9BEC7),
    outlineVariant: const Color(0xFFE3E6EA),
  );
  return simple
      ? scheme.copyWith(
          surface: const Color(0xFFF7F7F8),
          primaryContainer: const Color(0xFFE8EAED),
          onPrimaryContainer: const Color(0xFF17191C),
        )
      : scheme;
}

ColorScheme _schemeBase(Color seed, Brightness b) {
  if (b == Brightness.dark) {
    final primary = _tonal(seed, 0.55, 0.78);
    return ColorScheme(
      brightness: b,
      primary: primary,
      onPrimary: _tonal(seed, 0.45, 0.14),
      primaryContainer: _tonal(seed, 0.38, 0.38),
      onPrimaryContainer: _tonal(seed, 0.55, 0.90),
      secondary: _tonal(seed, 0.28, 0.76),
      onSecondary: _tonal(seed, 0.30, 0.14),
      secondaryContainer: _tonal(seed, 0.24, 0.32),
      onSecondaryContainer: _tonal(seed, 0.35, 0.90),
      tertiary: _tonal(seed, 0.28, 0.76),
      onTertiary: _tonal(seed, 0.30, 0.14),
      tertiaryContainer: _tonal(seed, 0.24, 0.32),
      onTertiaryContainer: _tonal(seed, 0.35, 0.88),
      error: const Color(0xFFFF8A80),
      onError: const Color(0xFF2A0E0E),
      errorContainer: const Color(0xFF3A2222),
      onErrorContainer: const Color(0xFFFFDAD6),
      // 暗色三层：背景 .10 < 卡片 .16 < 内嵌 .21/.24，
      // 次级文字 .78 对卡片对比 >8:1（v0.44 提亮）
      surface: _tonal(seed, 0.20, 0.10),
      onSurface: _tonal(seed, 0.18, 0.95),
      onSurfaceVariant: _tonal(seed, 0.14, 0.78),
      surfaceContainerLowest: _tonal(seed, 0.20, 0.16),
      surfaceContainerLow: _tonal(seed, 0.20, 0.18),
      surfaceContainer: _tonal(seed, 0.20, 0.21),
      surfaceContainerHigh: _tonal(seed, 0.20, 0.24),
      surfaceContainerHighest: _tonal(seed, 0.20, 0.28),
      outline: _tonal(seed, 0.16, 0.52),
      outlineVariant: _tonal(seed, 0.16, 0.32),
      inverseSurface: _tonal(seed, 0.20, 0.90),
      onInverseSurface: _tonal(seed, 0.30, 0.12),
      inversePrimary: seed,
      shadow: Colors.black,
      scrim: Colors.black,
      surfaceTint: Colors.transparent,
    );
  }
  return ColorScheme(
    brightness: b,
    primary: seed,
    onPrimary: Colors.white,
    primaryContainer: _tonal(seed, 0.55, 0.88),
    onPrimaryContainer: _tonal(seed, 0.55, 0.24),
    secondary: _tonal(seed, 0.30, 0.42),
    onSecondary: Colors.white,
    secondaryContainer: _tonal(seed, 0.38, 0.90),
    onSecondaryContainer: _tonal(seed, 0.35, 0.26),
    tertiary: _tonal(seed, 0.30, 0.42),
    onTertiary: Colors.white,
    tertiaryContainer: _tonal(seed, 0.38, 0.90),
    onTertiaryContainer: _tonal(seed, 0.35, 0.26),
    error: const Color(0xFFB3261E),
    onError: Colors.white,
    errorContainer: const Color(0xFFF9DEDC),
    onErrorContainer: const Color(0xFF8C1D18),
    surface: _tonal(seed, 0.42, 0.975),
    onSurface: _tonal(seed, 0.22, 0.11),
    onSurfaceVariant: _tonal(seed, 0.16, 0.44),
    surfaceContainerLowest: Colors.white,
    surfaceContainerLow: _tonal(seed, 0.45, 0.985),
    surfaceContainer: _tonal(seed, 0.40, 0.94),
    surfaceContainerHigh: _tonal(seed, 0.38, 0.915),
    surfaceContainerHighest: _tonal(seed, 0.36, 0.89),
    outline: _tonal(seed, 0.22, 0.72),
    outlineVariant: _tonal(seed, 0.30, 0.90),
    inverseSurface: _tonal(seed, 0.25, 0.16),
    onInverseSurface: Colors.white,
    inversePrimary: _tonal(seed, 0.55, 0.80),
    shadow: Colors.black,
    scrim: Colors.black,
    surfaceTint: Colors.transparent,
  );
}

// ---- 应用 ----

class ProxyApp extends StatefulWidget {
  const ProxyApp({super.key});
  @override
  State<ProxyApp> createState() => _ProxyAppState();
}

class _ProxyAppState extends State<ProxyApp> with WidgetsBindingObserver {
  StreamSubscription<dynamic>? _sub;
  Timer? _autoTestTimer;
  bool _resumed = true;
  // 快照每秒推送只更新页面数据；主题没变就复用同一 MaterialApp，
  // 不重建主题、不触发 AnimatedTheme 交叉淡入重影。
  String? _appKey;
  Widget? _cachedApp;

  void _autoTest() {
    final snap = _snap.value;
    if (!_resumed || !snap.boolOr('autoTest', true)) return;
    if (snap.str('selectedConfigId').isEmpty) return;
    _call('testDelay').catchError((_) => null);
  }

  /// 贴边底窗圆角读系统屏幕圆角（每台手机自己报，不写死机型）；
  /// 首帧 insets 可能未到，读不到延迟重试一次，再不行回退 _rSheet。
  Future<void> _fetchSheetRadius([bool retry = true]) async {
    try {
      final v = await _call('screenCornerRadius');
      final r = v is num ? v.toDouble() : null;
      if (r != null && r > 0) {
        _sheetRadius.value = sheetRadiusForScreenRadius(r);
        if (mounted) setState(() {});
        return;
      }
    } catch (_) {}
    if (retry) {
      Future.delayed(
        const Duration(milliseconds: 600),
        () => _fetchSheetRadius(false),
      );
    }
  }

  bool _guideShownThisEpisode = false;
  bool _guidePushQueued = false;
  bool _guideColdStartPending = true;

  /// 无配置引导：只冷启动首次判定（快照晚到可等到已知）。
  /// 判定过即关闭自动路：回前台、快照变化、删光配置、
  /// 进入设置页都不自动弹，设置里只点按钮打开。
  void _maybeFirstGuide() {
    if (!_guideColdStartPending) return;
    final snap = _snap.value;
    if (!snap.m.containsKey('configs')) return;
    final count = snap.list('configs').length;
    if (count > 0) {
      _guideColdStartPending = false;
      _guideShownThisEpisode = false;
      _call('setPrefBool', {
        'key': 'guide_seen',
        'value': true,
      }).catchError((_) => null);
      return;
    }
    if (_guideShownThisEpisode || _guidePushQueued) return;
    _guidePushQueued = true;
    WidgetsBinding.instance.addPostFrameCallback((_) {
      _guidePushQueued = false;
      if (!mounted) return;
      final cur = _snap.value;
      final nav = _navKey.currentState;
      final ctx = _navKey.currentContext;
      if (!shouldAutoShowGuide(
        configsKnown: cur.m.containsKey('configs'),
        configCount: cur.list('configs').length,
        shownThisEpisode: _guideShownThisEpisode,
        rootRoute: nav != null && !nav.canPop(),
        dialogBusy: _deepDialogShowing || _updateDialogShowing,
        coldStart: _guideColdStartPending,
        onSettingsPage: _currentPage.value == 3,
      )) {
        // 冷启动判定已完成（有配置/在设置页/已弹过等）：
        // 关闭自动路，之后只点引导按钮。弹窗忙时保留重试。
        if (!_deepDialogShowing && !_updateDialogShowing) {
          _guideColdStartPending = false;
        }
        return;
      }
      _guideColdStartPending = false;
      if (ctx == null || !ctx.mounted) return;
      _guideShownThisEpisode = true;
      Navigator.push(ctx, _route(ctx, const GuidePage()));
    });
  }

  void _onSnapForGuide() => _maybeFirstGuide();

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    _resumed = state == AppLifecycleState.resumed;
    // 回到前台自动测（合并开关开时）；后台不测。
    if (_resumed) {
      _refresh().then((_) {
        _autoTest();
        // 从安装授权页回来：已授权就自动拉起安装，只点安装。
        final snap = _snap.value;
        if (shouldResumeInstall(
          pending: _pendingInstall,
          canInstall: snap.boolean('updCanInstall'),
          state: snap.str('updState'),
        )) {
          _pendingInstall = false;
          _call('installUpdate').catchError((_) => null);
        }
      });
    }
  }

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    _snap.addListener(_onSnapForGuide);
    _fetchSheetRadius();
    _refresh().then((_) {
      _maybeFirstGuide();
      _maybeShowDeepLink(_snap.value);
      // 启动提速：测速与更新检查后置 2s，不抢首秒帧率
      // （FlClash 重活 unawaited 后置同款）。
      Future.delayed(const Duration(seconds: 2), () {
        if (!mounted) return;
        _autoTest();
        _call('checkUpdate', {'auto': true}).catchError((_) => null);
      });
    });
    // 前台每 60 秒自动重测，延迟实时刷新；后台不测。
    _autoTestTimer = Timer.periodic(
      const Duration(seconds: 60),
      (_) => _autoTest(),
    );
    _sub = _events.receiveBroadcastStream().listen((e) {
      if (e is Map) {
        final snap = Snap()
          ..m = mergeSnapMap(_snap.value.m, Map<dynamic, dynamic>.from(e));
        _sampleRates(snap);
        _isTestBuild = snap.boolean('isTestBuild');
        _snap.value = snap;
        _maybeShowDeepLink(snap);
        if (!_deepDialogShowing &&
            shouldShowUpdatePrompt(
              state: snap.str('updState'),
              autoOn: snap.boolOr('autoUpdate', true),
              snoozedToday: snap.boolean('updSnoozed'),
              tag: snap.str('updTag'),
              shownTag: _updatePromptShownTag,
              dialogShowing: _updateDialogShowing,
            )) {
          final ctx = _navKey.currentContext;
          if (ctx != null && ctx.mounted) {
            _updatePromptShownTag = snap.str('updTag');
            _showUpdateDialog(ctx);
          }
        }
      }
    }, onError: (_) {});
  }

  @override
  void dispose() {
    WidgetsBinding.instance.removeObserver(this);
    _snap.removeListener(_onSnapForGuide);
    _autoTestTimer?.cancel();
    _sub?.cancel();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    return ValueListenableBuilder<Snap>(
      valueListenable: _snap,
      builder: (context, snap, _) {
        final accent = snap.integer('accent');
        // 原生 accent 是唯一来源：自选优先、没选过回默认蓝。
        final seed = accent != 0 ? Color(accent & 0xFFFFFFFF) : _seedBlue;
        final themePref = snap.integer('theme');
        final simple = snap.integer('themeStyle') == 2;
        _langOverride = snap.m['language'] is num
            ? (snap.m['language'] as num).toInt()
            : -1;
        final followFont = snap.boolOr('followSystemFont', true);
        final animations = snap.boolOr('animations', true);
        final appKey =
            '${seed.toARGB32()}/$themePref/$simple/$followFont/$animations/$_langOverride/${_sheetRadius.value}';
        if (_cachedApp != null && _appKey == appKey) return _cachedApp!;
        _appKey = appKey;
        ThemeData theme(Brightness b) {
          final cs = _scheme(seed, b, simple: simple);
          return ThemeData(
            useMaterial3: true,
            brightness: b,
            colorScheme: cs,
            // 按下只有同色系轻水波，绝不橙/黄/异色。
            splashColor: cs.primary.withValues(alpha: 0.08),
            highlightColor: Colors.transparent,
            focusColor: Colors.transparent,
            hoverColor: Colors.transparent,
            pageTransitionsTheme: const PageTransitionsTheme(
              builders: {
                TargetPlatform.android: _ProwlTransitionBuilder(),
                TargetPlatform.iOS: _ProwlTransitionBuilder(),
                TargetPlatform.macOS: _ProwlTransitionBuilder(),
                TargetPlatform.windows: _ProwlTransitionBuilder(),
                TargetPlatform.linux: _ProwlTransitionBuilder(),
                TargetPlatform.fuchsia: _ProwlTransitionBuilder(),
              },
            ),
            scaffoldBackgroundColor: cs.surface,
            cardTheme: CardThemeData(
              elevation: 0,
              margin: EdgeInsets.zero,
              color: cs.surfaceContainerLowest,
              surfaceTintColor: Colors.transparent,
              clipBehavior: Clip.antiAlias,
              shape: RoundedRectangleBorder(
                borderRadius: BorderRadius.circular(28),
                side: b == Brightness.dark
                    ? BorderSide(
                        color: cs.outlineVariant.withValues(alpha: 0.5),
                      )
                    : BorderSide.none,
              ),
            ),
            appBarTheme: AppBarTheme(
              elevation: 0,
              scrolledUnderElevation: 0,
              toolbarHeight: 52,
              backgroundColor: cs.surface,
              foregroundColor: cs.onSurface,
              surfaceTintColor: Colors.transparent,
              centerTitle: false,
              titleSpacing: _s16,
              systemOverlayStyle: SystemUiOverlayStyle(
                statusBarColor: Colors.transparent,
                statusBarIconBrightness: b == Brightness.dark
                    ? Brightness.light
                    : Brightness.dark,
                statusBarBrightness: b == Brightness.dark
                    ? Brightness.dark
                    : Brightness.light,
                systemNavigationBarColor: Colors.transparent,
                systemNavigationBarIconBrightness: b == Brightness.dark
                    ? Brightness.light
                    : Brightness.dark,
                systemNavigationBarDividerColor: Colors.transparent,
              ),
              titleTextStyle: TextStyle(
                fontSize: 20,
                fontWeight: FontWeight.w600,
                letterSpacing: 0.2,
                color: cs.onSurface,
              ),
              iconTheme: IconThemeData(color: cs.onSurface, size: _iconAction),
              actionsIconTheme: IconThemeData(
                color: cs.onSurface,
                size: _iconAction,
              ),
            ),
            navigationBarTheme: NavigationBarThemeData(
              elevation: 0,
              height: 68,
              backgroundColor: cs.surface,
              surfaceTintColor: Colors.transparent,
              indicatorColor: cs.primaryContainer,
              indicatorShape: const StadiumBorder(),
              labelTextStyle: WidgetStateProperty.resolveWith(
                (states) => TextStyle(
                  fontSize: 13,
                  fontWeight: states.contains(WidgetState.selected)
                      ? FontWeight.w700
                      : FontWeight.w500,
                  color: states.contains(WidgetState.selected)
                      ? cs.onSurface
                      : cs.onSurfaceVariant,
                ),
              ),
              iconTheme: WidgetStateProperty.resolveWith(
                (states) => IconThemeData(
                  size: 25,
                  color: states.contains(WidgetState.selected)
                      ? cs.onPrimaryContainer
                      : cs.onSurfaceVariant,
                ),
              ),
            ),
            switchTheme: SwitchThemeData(
              trackColor: WidgetStateProperty.resolveWith(
                (states) => states.contains(WidgetState.selected)
                    ? cs.primary
                    : cs.surfaceContainerHigh,
              ),
              thumbColor: WidgetStateProperty.resolveWith(
                (states) => states.contains(WidgetState.selected)
                    ? cs.onPrimary
                    : cs.onSurfaceVariant,
              ),
              trackOutlineColor: WidgetStateProperty.all(Colors.transparent),
            ),
            segmentedButtonTheme: SegmentedButtonThemeData(
              style: ButtonStyle(
                shape: WidgetStateProperty.all(const StadiumBorder()),
                side: WidgetStateProperty.all(BorderSide.none),
                // 固定 44 高、文字行高 1.2 垂直居中，大字体靠
                // minimumSize 只保底不截断（高度随字号长）。
                minimumSize: WidgetStateProperty.all(const Size(0, 52)),
                tapTargetSize: MaterialTapTargetSize.shrinkWrap,
                textStyle: WidgetStateProperty.all(
                  const TextStyle(fontSize: 14, height: 1.2),
                ),
                padding: WidgetStateProperty.all(
                  const EdgeInsets.symmetric(horizontal: 12, vertical: 10),
                ),
                backgroundColor: WidgetStateProperty.resolveWith(
                  (states) => states.contains(WidgetState.selected)
                      ? cs.primary
                      : cs.surfaceContainer,
                ),
                foregroundColor: WidgetStateProperty.resolveWith(
                  (states) => states.contains(WidgetState.selected)
                      ? cs.onPrimary
                      : cs.onSurfaceVariant,
                ),
              ),
            ),
            filledButtonTheme: FilledButtonThemeData(
              style: FilledButton.styleFrom(
                animationDuration: ProwlMotion.fast,
                backgroundColor: cs.primary,
                foregroundColor: cs.onPrimary,
                shape: const StadiumBorder(),
                padding: const EdgeInsets.symmetric(
                  horizontal: 22,
                  vertical: 12,
                ),
              ),
            ),
            textButtonTheme: TextButtonThemeData(
              style: TextButton.styleFrom(
                animationDuration: ProwlMotion.fast,
                foregroundColor: cs.primary,
                shape: const StadiumBorder(),
                padding: const EdgeInsets.symmetric(
                  horizontal: 18,
                  vertical: 10,
                ),
              ),
            ),
            outlinedButtonTheme: OutlinedButtonThemeData(
              style: OutlinedButton.styleFrom(
                animationDuration: ProwlMotion.fast,
                shape: const StadiumBorder(),
              ),
            ),
            iconButtonTheme: IconButtonThemeData(
              style: ButtonStyle(animationDuration: ProwlMotion.fast),
            ),
            checkboxTheme: CheckboxThemeData(
              fillColor: WidgetStateProperty.resolveWith(
                (states) => states.contains(WidgetState.selected)
                    ? cs.primary
                    : Colors.transparent,
              ),
              checkColor: WidgetStateProperty.all(cs.onPrimary),
              shape: RoundedRectangleBorder(
                borderRadius: BorderRadius.circular(6),
              ),
            ),
            radioTheme: RadioThemeData(
              fillColor: WidgetStateProperty.resolveWith(
                (states) => states.contains(WidgetState.selected)
                    ? cs.primary
                    : cs.onSurfaceVariant,
              ),
            ),
            listTileTheme: ListTileThemeData(
              iconColor: cs.primary,
              textColor: cs.onSurface,
              shape: RoundedRectangleBorder(
                borderRadius: BorderRadius.circular(_rInner),
              ),
            ),
            popupMenuTheme: PopupMenuThemeData(
              color: cs.surfaceContainerLowest,
              surfaceTintColor: Colors.transparent,
              elevation: 1,
              labelTextStyle: WidgetStateProperty.all(
                TextStyle(fontSize: 15, color: cs.onSurface),
              ),
              shape: RoundedRectangleBorder(
                borderRadius: BorderRadius.circular(_radius - 4),
              ),
            ),
            dialogTheme: DialogThemeData(
              backgroundColor: cs.surfaceContainerLowest,
              surfaceTintColor: Colors.transparent,
              titleTextStyle: TextStyle(
                fontSize: 17,
                fontWeight: FontWeight.w600,
                color: cs.onSurface,
              ),
              contentTextStyle: TextStyle(
                fontSize: 14,
                height: 1.45,
                color: cs.onSurfaceVariant,
              ),
              shape: RoundedRectangleBorder(
                borderRadius: BorderRadius.circular(_radius),
              ),
            ),
            bottomSheetTheme: BottomSheetThemeData(
              backgroundColor: cs.surfaceContainerLowest,
              surfaceTintColor: Colors.transparent,
              // 贴边容器跟系统屏幕圆角走（动态读，见 _sheetRadius）
              shape: RoundedRectangleBorder(
                borderRadius: BorderRadius.vertical(
                  top: Radius.circular(_sheetRadius.value),
                ),
              ),
            ),
            snackBarTheme: SnackBarThemeData(
              backgroundColor: cs.inverseSurface,
              contentTextStyle: TextStyle(
                fontSize: 14,
                color: cs.onInverseSurface,
              ),
              behavior: SnackBarBehavior.floating,
              shape: RoundedRectangleBorder(
                borderRadius: BorderRadius.circular(_rInner),
              ),
            ),
            // 输入框一套（v0.99）：大圆角填充、留白足，
            // 聚焦主题色描边，错误/禁用同形不跳版。
            inputDecorationTheme: InputDecorationTheme(
              filled: true,
              fillColor: cs.surfaceContainer,
              contentPadding: const EdgeInsets.symmetric(
                horizontal: 18,
                vertical: 16,
              ),
              hintStyle: TextStyle(
                fontSize: 15,
                height: 1.3,
                color: cs.onSurfaceVariant.withValues(alpha: 0.75),
              ),
              labelStyle: TextStyle(
                fontSize: 15,
                height: 1.3,
                color: cs.onSurfaceVariant,
              ),
              floatingLabelStyle: TextStyle(
                fontSize: 13,
                height: 1.3,
                fontWeight: FontWeight.w600,
                color: cs.primary,
              ),
              prefixIconColor: cs.onSurfaceVariant,
              suffixIconColor: cs.onSurfaceVariant,
              border: OutlineInputBorder(
                borderRadius: BorderRadius.circular(20),
                borderSide: BorderSide.none,
              ),
              enabledBorder: OutlineInputBorder(
                borderRadius: BorderRadius.circular(20),
                borderSide: BorderSide.none,
              ),
              focusedBorder: OutlineInputBorder(
                borderRadius: BorderRadius.circular(20),
                borderSide: BorderSide(color: cs.primary, width: 1.8),
              ),
              errorBorder: OutlineInputBorder(
                borderRadius: BorderRadius.circular(20),
                borderSide: BorderSide(color: cs.error, width: 1.4),
              ),
              focusedErrorBorder: OutlineInputBorder(
                borderRadius: BorderRadius.circular(20),
                borderSide: BorderSide(color: cs.error, width: 1.8),
              ),
              disabledBorder: OutlineInputBorder(
                borderRadius: BorderRadius.circular(20),
                borderSide: BorderSide.none,
              ),
            ),
            dividerTheme: DividerThemeData(
              color: cs.outlineVariant.withValues(alpha: 0.4),
              thickness: 1,
              space: 1,
            ),
            // 视觉层级梯度：大标题28/页题20/卡题16-17/
            // 正文15/次级12-13，字重 700/600/500 分档
            textTheme: TextTheme(
              headlineMedium: TextStyle(
                fontSize: 28,
                height: 1.2,
                fontWeight: FontWeight.w700,
                color: cs.onSurface,
              ),
              titleLarge: TextStyle(
                fontSize: 20,
                height: 1.25,
                fontWeight: FontWeight.w600,
                color: cs.onSurface,
              ),
              titleMedium: TextStyle(
                fontSize: 16,
                height: 1.3,
                fontWeight: FontWeight.w600,
                color: cs.onSurface,
              ),
              bodyLarge: TextStyle(
                fontSize: 15,
                height: 1.4,
                color: cs.onSurface,
              ),
              bodyMedium: TextStyle(
                fontSize: 14,
                height: 1.4,
                color: cs.onSurface,
              ),
              bodySmall: TextStyle(
                fontSize: 12,
                height: 1.35,
                color: cs.onSurfaceVariant,
              ),
              labelMedium: TextStyle(
                fontSize: 13,
                fontWeight: FontWeight.w500,
                color: cs.onSurfaceVariant,
              ),
            ),
          );
        }

        return _cachedApp = MaterialApp(
          restorationScopeId: 'prowl',
          navigatorKey: _navKey,
          locale: _langOverride < 0
              ? null
              : const [
                  Locale('zh', 'CN'),
                  Locale('en'),
                  Locale('ja'),
                  Locale('ko'),
                ][_langOverride],
          supportedLocales: const [
            Locale('zh', 'CN'),
            Locale('en'),
            Locale('ja'),
            Locale('ko'),
          ],
          localizationsDelegates: const [
            GlobalMaterialLocalizations.delegate,
            GlobalWidgetsLocalizations.delegate,
          ],
          themeAnimationDuration: Duration.zero,
          title: t('appName'),
          debugShowCheckedModeBanner: false,
          theme: theme(Brightness.light),
          darkTheme: theme(Brightness.dark),
          themeMode: themePref == 1
              ? ThemeMode.light
              : themePref == 2
              ? ThemeMode.dark
              : ThemeMode.system,
          builder: (context, child) {
            final dark = Theme.of(context).brightness == Brightness.dark;
            final mq = MediaQuery.of(context);
            return MediaQuery(
              data: mq.copyWith(
                textScaler: followFont
                    ? mq.textScaler
                    : const TextScaler.linear(1),
                // 系统减弱动效与设置开关任一关闭都关动画，
                // 不许设置把系统的减弱动效覆盖回去
                disableAnimations: mq.disableAnimations || !animations,
              ),
              child: PageStorage(
                bucket: _pageStorageBucket,
                child: AnnotatedRegion<SystemUiOverlayStyle>(
                  value: SystemUiOverlayStyle(
                    statusBarColor: Colors.transparent,
                    statusBarIconBrightness: dark
                        ? Brightness.light
                        : Brightness.dark,
                    statusBarBrightness: dark
                        ? Brightness.dark
                        : Brightness.light,
                    systemNavigationBarColor: Colors.transparent,
                    systemNavigationBarIconBrightness: dark
                        ? Brightness.light
                        : Brightness.dark,
                    systemNavigationBarDividerColor: Colors.transparent,
                  ),
                  child: child ?? const SizedBox.shrink(),
                ),
              ),
            );
          },
          home: const Shell(),
        );
      },
    );
  }
}

class _ProwlTransitionBuilder extends PageTransitionsBuilder {
  const _ProwlTransitionBuilder();
  @override
  Widget buildTransitions<T>(
    PageRoute<T> route,
    BuildContext context,
    Animation<double> animation,
    Animation<double> secondaryAnimation,
    Widget child,
  ) => _pageTransition(context, animation, secondaryAnimation, child);
}

/// 安全 clamp：上下限反转/NaN 时不抛 Invalid argument。
/// v0.52 真机崩溃根因：底栏 barW 的 clamp(0, screenW-32) 在窗口尺寸
/// 瞬态为 0/极窄（连接切换重建撞上）时上限变负、下限大于上限直接抛。
double safeClampD(double v, double lo, double hi) {
  if (lo.isNaN) lo = 0;
  if (hi.isNaN || hi < lo) hi = lo;
  if (v.isNaN) return lo;
  return v.clamp(lo, hi).toDouble();
}

int safeClampI(int v, int lo, int hi) {
  if (hi < lo) hi = lo;
  return v.clamp(lo, hi);
}

/// 节点名展示简化（只改展示，不改真实名/选择/收藏/测速键）：
/// 竖线分隔的技术标签段（BGP/线路代号等）去掉，保留首段
/// （国旗+地区+编号）与倍率段，如「🇸🇬新加坡高速05|BGP|CTCUC|0.5x」
/// ->「🇸🇬 新加坡高速05 · 0.5x」。无竖线原样。
final _rateSeg = RegExp(r'^\d+(\.\d+)?x$', caseSensitive: false);

List<String> _nodeSegs(String raw) =>
    raw.split('|').map((e) => e.trim()).where((e) => e.isNotEmpty).toList();

String shortNodeName(String raw) {
  final segs = _nodeSegs(raw);
  if (segs.length <= 1) return raw.trim();
  final head = segs.first.replaceFirstMapped(
    RegExp(r'^(\p{Regional_Indicator}{2})\s*', unicode: true),
    (m) => '${m[1]} ',
  );
  final rates = segs.skip(1).where(_rateSeg.hasMatch);
  return [head, ...rates].join(' · ');
}

/// 同一列表内简化后重名时，逐段加回被去掉的段直到能区分，
/// 不许两个不同节点显示成一模一样。返回与输入等长的展示名。
List<String> shortNodeNames(List<String> raws) {
  final out = [for (final r in raws) shortNodeName(r)];
  final dropped = [
    for (final r in raws)
      _nodeSegs(r).skip(1).where((e) => !_rateSeg.hasMatch(e)).toList(),
  ];
  for (var round = 0; round < 8; round++) {
    final seen = <String, int>{};
    for (final o in out) {
      seen[o] = (seen[o] ?? 0) + 1;
    }
    var changed = false;
    for (var i = 0; i < out.length; i++) {
      if ((seen[out[i]] ?? 0) > 1 && dropped[i].isNotEmpty) {
        out[i] = '${out[i]} · ${dropped[i].removeAt(0)}';
        changed = true;
      }
    }
    if (!changed) break;
  }
  return out;
}

/// 手动/自动二选一显示（v0.85，用户建议）：选手动节点就
/// 显示手动节点，选自动选择就显示 APP 自动选的落点，二者
/// 不同时出现。沿组选中/item current 递归到真实节点，
/// 自动落点随快照实时变（签名含 current，不陈旧）。
String resolveDisplayNode(String selected, List<dynamic> groups) {
  var cur = selected.trim();
  final seen = <String>{};
  while (cur.isNotEmpty && seen.add(cur)) {
    String? next;
    for (final g in groups) {
      final gm = g as Map;
      if ('${gm['tag']}' == cur) {
        final sel = '${gm['selected'] ?? ''}'.trim();
        if (sel.isNotEmpty) next = sel;
      }
      for (final item in (gm['items'] as List? ?? const [])) {
        final im = item as Map;
        if ('${im['tag']}' == cur) {
          final c = '${im['current'] ?? ''}'.trim();
          if (c.isNotEmpty) next = c;
        }
      }
    }
    if (next == null || next.isEmpty || next == cur) break;
    cur = next;
  }
  return cur;
}

/// 首页出口显示名：exitNode 已递归到真实节点（自动落点/
/// 手动节点），直连模式显示 DIRECT；为空回退 current 解析。
String effectiveNodeName(String current, String exit, List<dynamic> groups) {
  final e = exit.trim();
  if (e.toLowerCase() == 'direct') return 'DIRECT';
  if (e.isNotEmpty) return resolveDisplayNode(e, groups);
  return resolveDisplayNode(current, groups);
}

/// 果冻弹簧（底栏长按放大/滑动形变）。
/// 欠阻尼弹簧：松手回弹带过冲衰减，停稳后 ticker 停，不持续重绘。
class JellySpring {
  JellySpring(this.x, {required this.stiffness, required this.damping});
  double x;
  double v = 0;
  final double stiffness;
  final double damping;
  void step(double dt, double target) {
    // 半隐式欧拉，dt 已在调用方钳制，快速来回滑不发散
    final a = -stiffness * (x - target) - damping * v;
    v += a * dt;
    x += v * dt;
  }

  bool settled(double target) => (x - target).abs() < 0.002 && v.abs() < 0.02;
  void snap(double target) {
    x = target;
    v = 0;
  }
}

/// 滑动速度(px/s) -> 果冻横向拉伸量，钳制防夸张。
double jellyStretchForVelocity(double pxPerSec) =>
    safeClampD(pxPerSec.abs() / 2800, 0.0, 0.24);

/// 手指停住时滑动速度指数衰减，果冻拉伸/倾斜随之放松，
/// 不僵在最后一帧速度上。
double jellyDecayedVelocity(double v, double dt) => v * math.exp(-dt * 5);

/// 底栏手指 x -> 页签位置，左右对称钳制。
int navPosAt(double dx, double itemW, int count) => itemW <= 0 || count <= 0
    ? 0
    : safeClampI((dx / itemW).floor(), 0, count - 1);

/// 是否进入底栏滑动：长按停留 300ms，或横向移动满 16px。
/// 不用系统长按识别器——它在到期前移动超容差就取消且无拖动兜底，
/// 快速左滑（v0.56 Jamie 真机反馈）整段手势直接死掉。
bool navSlideShouldActivate({required double movedPx, required int heldMs}) =>
    heldMs >= 300 || movedPx.abs() >= 16;

/// 同心圆角公式（Jamie 铁律）：内半径 = 外半径 − 内距，
/// 边框算进内距；减太小留最小 4，不许负数/尖角混圆角。
/// 动态算，不写死任何机型/尺寸。
double concentricInnerRadius(double outerRadius, double inset) {
  if (!outerRadius.isFinite || outerRadius <= 0) return 4;
  final i = inset.isFinite ? math.max(0.0, inset) : 0.0;
  return safeClampD(outerRadius - i, math.min(4.0, outerRadius), outerRadius);
}

/// 格宽黄金比例（栏高×1.382）；内距收小到栏高×0.09375
/// （有字64→6、无字52→4.875）：选中胶囊高52/42.25，
/// 图标+文字整组包进底色内留呼吸，不再探出胶囊外。
const double _phi = 1.61803398875;
double navOptimalInset(double barH) =>
    barH.isFinite && barH > 0 ? barH * 0.09375 : 0;
double navGoldenItemW(double barH) =>
    barH.isFinite && barH > 0 ? barH * (2 - 1 / _phi) : 0;

/// 底栏选中胶囊几何：四边同一内距才同心（旧版上下距 10、
/// 左右距 6，Jamie 真机指出不同心）。外框胶囊形外半径=栏高/2，
/// 胶囊高=栏高−2×内距、宽=格宽−2×内距，内半径走同心公式
/// （=胶囊高/2）。栏高/格宽变了自动跟，不适配单机。
({double inset, double capsuleW, double capsuleH, double outerR, double innerR})
navCapsuleGeometry({
  required double barH,
  required double itemW,
  required double inset,
}) {
  final h = barH.isFinite ? math.max(0.0, barH) : 0.0;
  final w = itemW.isFinite ? math.max(0.0, itemW) : 0.0;
  final i = safeClampD(inset, 0.0, math.min(h, w) / 2);
  final outerR = h / 2;
  return (
    inset: i,
    capsuleW: math.max(0.0, w - i * 2),
    capsuleH: math.max(0.0, h - i * 2),
    outerR: outerR,
    innerR: concentricInnerRadius(outerR, i),
  );
}

/// 贴边底部窗顶圆角：跟系统屏幕圆角走（原生 WindowInsets
/// roundedCorners 动态读，每台手机自己报），读不到回退 _rSheet；
/// 钳 20–36 防个别机型报极端值把窗顶做成半圆/尖角。
double sheetRadiusForScreenRadius(double? screenRadius) {
  if (screenRadius == null || !screenRadius.isFinite || screenRadius <= 0) {
    return _rSheet;
  }
  return safeClampD(screenRadius, 20, 36);
}

/// 当前底窗圆角（系统屏幕圆角派生，启动后原生回填）。
final _sheetRadius = ValueNotifier<double>(_rSheet);

class Shell extends StatefulWidget {
  const Shell({super.key});
  @override
  State<Shell> createState() => _ShellState();
}

/// 冷启动页签恢复：记住的页还可见就回原页，被菜单栏显示
/// 关掉的页回首页（设置页恒可见兜底在 build 里）。
int restoredNavPage(int saved, List<int> visible) =>
    visible.contains(saved) ? saved : 0;

class _ShellState extends State<Shell> with SingleTickerProviderStateMixin {
  int _page = 0;
  int _tabDir = 1;
  bool _pageRestored = false;

  void _restorePageOnce() {
    if (_pageRestored) return;
    final snap = _snap.value;
    if (!snap.m.containsKey('navPage')) return;
    _pageRestored = true;
    _snap.removeListener(_restorePageOnce);
    final saved = restoredNavPage(snap.integer('navPage'), _visiblePages(snap));
    _currentPage.value = saved;
    if (saved != _page && mounted) setState(() => _page = saved);
  }

  double? _dragX;
  int? _dragPos;

  void _setPage(int v) {
    if (v == _page) return;
    _pageRestored = true; // 用户已选，冷启动恢复不再抢
    _tabDir = v > _page ? 1 : -1;
    _currentPage.value = v;
    setState(() => _page = v);
    _call('setNavPage', {'value': v}).catchError((_) => null);
  }

  // 果冻悬浮栏滑动：长按进入滑动，胶囊放大+速度拉伸/挤压/倾斜，
  // 松手欠阻尼弹簧过冲落位；待机零形变，普通点按不放大。
  bool _jellyMotion = true;
  final _scaleSpring = JellySpring(1, stiffness: 170, damping: 13);
  final _stretchSpring = JellySpring(0, stiffness: 260, damping: 15);
  double _dragVel = 0; // px/s，长按滑动速度
  double _skew = 0;
  int? _lastMoveUs;
  // 底栏原始指针滑动（替代长按识别器，见 navSlideShouldActivate）
  int? _navPointer;
  double _navDownX = 0;
  double _navLastX = 0;
  Timer? _navHoldTimer;
  final _jellyTick = ValueNotifier<int>(0);
  late final _jellyTicker = createTicker(_onJellyTick);
  Duration? _lastTickAt;

  void _onJellyTick(Duration elapsed) {
    final last = _lastTickAt;
    _lastTickAt = elapsed;
    if (last == null) return;
    final dt = safeClampD((elapsed - last).inMicroseconds / 1e6, 0.0, 0.033);
    if (dt <= 0) return;
    final dragging = _dragX != null;
    final scaleTarget = dragging ? 1.34 : 1.0;
    final stretchTarget = dragging ? jellyStretchForVelocity(_dragVel) : 0.0;
    _scaleSpring.step(dt, scaleTarget);
    _stretchSpring.step(dt, stretchTarget);
    // 移动事件持续补充速度；手指停住则衰减，果冻放松
    _dragVel = jellyDecayedVelocity(_dragVel, dt);
    final skewTarget = dragging
        ? safeClampD(_dragVel / 14000, -0.06, 0.06)
        : 0.0;
    _skew += (skewTarget - _skew) * (1 - math.exp(-dt * 14));
    _jellyTick.value++;
    if (!dragging &&
        _scaleSpring.settled(1) &&
        _stretchSpring.settled(0) &&
        _skew.abs() < 0.001) {
      _scaleSpring.snap(1);
      _stretchSpring.snap(0);
      _skew = 0;
      _dragVel = 0;
      _jellyTicker.stop();
      _lastTickAt = null;
      _jellyTick.value++;
    }
  }

  void _jellyKick(bool animations) {
    _jellyMotion = animations;
    if (!animations) {
      // 减弱动效：不放大、不果冻，
      // 胶囊只跟随手指位置，松手直接吸附
      _scaleSpring.snap(1);
      _stretchSpring.snap(0);
      _skew = 0;
      _dragVel = 0;
      if (_jellyTicker.isActive) _jellyTicker.stop();
      _lastTickAt = null;
      _jellyTick.value++;
      return;
    }
    if (!_jellyTicker.isActive) {
      _lastTickAt = null;
      _jellyTicker.start();
    }
  }

  void _onPageRequest() {
    final v = _pageRequest.value;
    if (v >= 0 && mounted) _setPage(v);
  }

  @override
  void initState() {
    super.initState();
    _pageRequest.addListener(_onPageRequest);
    // 冷启动回最后页签：快照可能还没到，监听到第一份带
    // navPage 的快照恢复一次；用户先点了页签就不再抢。
    _snap.addListener(_restorePageOnce);
    _restorePageOnce();
  }

  @override
  void dispose() {
    _snap.removeListener(_restorePageOnce);
    _pageRequest.removeListener(_onPageRequest);
    _navHoldTimer?.cancel();
    _jellyTicker.dispose();
    _jellyTick.dispose();
    super.dispose();
  }

  /// 选中胶囊本体：果冻形变全走 Transform 不触发布局；
  /// 滑动中加高光描边，待机原 primaryContainer 零效果。
  /// 图标文字在 Row 层之上，清晰不扭曲。
  Widget _jellyCapsule(
    ColorScheme cs,
    double capsuleW,
    double capsuleH,
    double innerR,
    bool dark,
  ) {
    final scale = _scaleSpring.x;
    final stretch = _stretchSpring.x;
    final sx = (1 + (scale - 1) * 0.72) * (1 + stretch);
    final sy = scale * (1 - stretch * 0.55);
    final sliding =
        _jellyMotion &&
        (_dragX != null ||
            !_scaleSpring.settled(1) ||
            !_stretchSpring.settled(0) ||
            _skew.abs() >= 0.001);
    return Transform(
      alignment: Alignment.center,
      transform: Matrix4.identity()
        ..setEntry(0, 1, _skew)
        ..scaleByDouble(sx, sy, 1, 1),
      child: SizedBox(
        width: capsuleW,
        height: capsuleH,
        child: Container(
          decoration: BoxDecoration(
            color: cs.primaryContainer,
            // 同心：内半径 = 外半径 − 内距（navCapsuleGeometry 派生）
            borderRadius: BorderRadius.circular(innerR),
            border: sliding
                ? Border.all(
                    color: Colors.white.withValues(alpha: dark ? 0.22 : 0.5),
                  )
                : null,
          ),
        ),
      ),
    );
  }

  List<int> _visiblePages(Snap snap) => [
    if (snap.boolOr('navShowHome', true)) 0,
    if (snap.boolOr('navShowConfigs', true)) 1,
    if (snap.boolOr('navShowRules', true)) 2,
    3,
  ];

  /// 底栏/悬浮栏：长按横滑跟手、胶囊跟随手指、松手吸附切页（照 Lumen）。
  Widget _navBar(BuildContext context, Snap snap) {
    final cs = Theme.of(context).colorScheme;
    final visible = _visiblePages(snap);
    final floating = _floatingNav(snap);
    final showText = snap.boolOr('navShowText', true);
    // MediaQuery 已合并系统减弱动效与设置开关
    final animations = !ProwlMotion.reduced(context);
    final icons = [
      Icons.home_outlined,
      Icons.folder_outlined,
      Icons.inventory_2_outlined,
      Icons.settings_outlined,
    ];
    final selIcons = [
      Icons.home,
      Icons.folder,
      Icons.inventory_2,
      Icons.settings,
    ];
    final labels = [t('home'), t('configs'), t('rulesSection'), t('settings')];
    var selPos = visible.indexOf(_page);
    if (selPos < 0) selPos = visible.length - 1;
    final activePos = _dragPos ?? selPos;
    // 窄胶囊居中：宽度按实际菜单数自适应（关菜单自动变窄），
    // 图标间距收紧，不再全宽摊开（v0.44）
    final screenW = MediaQuery.sizeOf(context).width;
    // 格宽配最优内距（栏高/6）使胶囊高宽比约 1:1.4：
    // 有字栏高64→胶囊高42.7，格82→宽60.7（比1.42）；
    // 无字栏高52→胶囊高34.7，格66→宽48.7（比1.40）。
    // 文字撑开只加宽格子，不再改内距（内距一律栏高/6）。
    // 简洁主题：胶囊旁独立圆钮（电源，真开关）
    final simple = snap.integer('themeStyle') == 2;
    // 全风格同几何：栏高有字64/无字52，格宽恒黄金比例
    final barH = showText ? 64.0 : 52.0;
    final itemTarget = navGoldenItemW(barH);
    final barW = safeClampD(
      visible.length * itemTarget,
      0.0,
      screenW - _s16 * 2 - (simple ? 66 : 0),
    );
    final navInset = navOptimalInset(barH);
    return SafeArea(
      top: false,
      child: Padding(
        padding: const EdgeInsets.fromLTRB(_s16, _s6, _s16, _s10),
        child: Align(
          alignment: Alignment.center,
          heightFactor: 1,
          child: Row(
            mainAxisSize: MainAxisSize.min,
            children: [
              SizedBox(
                width: barW,
                child: Container(
                  height: barH,
                  decoration: const BoxDecoration(color: Colors.transparent),
                  child: LayoutBuilder(
                    builder: (context, constraints) {
                      final w = constraints.maxWidth;
                      final itemW = w / visible.length;
                      // 同心几何动态派生：胶囊四边距外框/格界同一内距，
                      // 内半径 = 外半径 − 内距（见 navCapsuleGeometry）
                      final geo = navCapsuleGeometry(
                        barH: barH,
                        itemW: itemW,
                        inset: navInset,
                      );
                      final capsuleW = geo.capsuleW;
                      final capsuleLeft = _dragX != null
                          ? safeClampD(
                              _dragX! - capsuleW / 2,
                              geo.inset,
                              w - capsuleW - geo.inset,
                            )
                          : activePos * itemW + geo.inset;
                      int posAt(double dx) =>
                          navPosAt(dx, itemW, visible.length);
                      void activateSlide(double dx) {
                        HapticFeedback.selectionClick();
                        _dragVel = 0;
                        _lastMoveUs = DateTime.now().microsecondsSinceEpoch;
                        setState(() {
                          _dragX = dx;
                          _dragPos = posAt(dx);
                        });
                        _jellyKick(animations);
                      }

                      void endSlide({required bool commit}) {
                        _navHoldTimer?.cancel();
                        _navHoldTimer = null;
                        _navPointer = null;
                        final target = commit ? _dragPos : null;
                        if (_dragX != null) {
                          setState(() {
                            _dragX = null;
                            _dragPos = null;
                          });
                        }
                        if (target != null) _setPage(visible[target]);
                        _jellyKick(animations);
                      }

                      return Listener(
                        behavior: HitTestBehavior.opaque,
                        onPointerDown: (e) {
                          if (_navPointer != null) return;
                          _navPointer = e.pointer;
                          _navDownX = e.localPosition.dx;
                          _navLastX = e.localPosition.dx;
                          // 按下即选页（原点按手感不变）；滑动落位再覆盖
                          _setPage(visible[posAt(e.localPosition.dx)]);
                          _navHoldTimer?.cancel();
                          _navHoldTimer = Timer(
                            const Duration(milliseconds: 300),
                            () {
                              if (!mounted || _navPointer == null) return;
                              if (_dragX == null) activateSlide(_navLastX);
                            },
                          );
                        },
                        onPointerMove: (e) {
                          if (e.pointer != _navPointer) return;
                          final dx = e.localPosition.dx;
                          _navLastX = dx;
                          if (_dragX == null) {
                            // 快速横滑不等长按到期，直接进入滑动（左滑修复）
                            if (navSlideShouldActivate(
                              movedPx: dx - _navDownX,
                              heldMs: 0,
                            )) {
                              _navHoldTimer?.cancel();
                              activateSlide(dx);
                            }
                            return;
                          }
                          final now = DateTime.now().microsecondsSinceEpoch;
                          final lastUs = _lastMoveUs;
                          if (lastUs != null && _dragX != null) {
                            final dt = (now - lastUs) / 1e6;
                            if (dt > 0.004) {
                              final v = (dx - _dragX!) / dt;
                              // 低通平滑速度，果冻拉伸不抖
                              _dragVel = _dragVel * 0.55 + v * 0.45;
                            }
                          }
                          _lastMoveUs = now;
                          final pos = posAt(dx);
                          if (pos != _dragPos) {
                            HapticFeedback.selectionClick();
                          }
                          setState(() {
                            _dragX = dx;
                            _dragPos = pos;
                          });
                          _jellyKick(animations);
                        },
                        onPointerUp: (e) {
                          if (e.pointer != _navPointer) return;
                          endSlide(commit: true);
                        },
                        onPointerCancel: (e) {
                          if (e.pointer != _navPointer) return;
                          endSlide(commit: false);
                        },
                        child: ValueListenableBuilder<int>(
                          valueListenable: _jellyTick,
                          builder: (context, _, _) {
                            final barColor = floating
                                ? cs.surfaceContainerLowest
                                : cs.surface;
                            return Stack(
                              clipBehavior: Clip.none,
                              children: [
                                Positioned.fill(
                                  child: ClipRRect(
                                    borderRadius: floating
                                        ? BorderRadius.circular(geo.outerR)
                                        : BorderRadius.zero,
                                    child: Container(color: barColor),
                                  ),
                                ),
                                TweenAnimationBuilder<double>(
                                  tween: Tween<double>(
                                    begin: capsuleLeft,
                                    end: capsuleLeft,
                                  ),
                                  // 拖动期零时长跟手；松手/点按弹性滑到选中项
                                  duration: _dragX != null || !animations
                                      ? Duration.zero
                                      : ProwlMotion.base,
                                  curve: ProwlMotion.spring,
                                  builder: (context, left, _) => Positioned(
                                    key: const ValueKey('nav-capsule'),
                                    left: left,
                                    top: geo.inset,
                                    width: capsuleW,
                                    height: geo.capsuleH,
                                    child: _jellyCapsule(
                                      cs,
                                      capsuleW,
                                      geo.capsuleH,
                                      geo.innerR,
                                      Theme.of(context).brightness ==
                                          Brightness.dark,
                                    ),
                                  ),
                                ),
                                Row(
                                  children: [
                                    for (
                                      var pos = 0;
                                      pos < visible.length;
                                      pos++
                                    )
                                      Expanded(
                                        child: Transform.scale(
                                          scale: pos == activePos
                                              ? 1 + (_scaleSpring.x - 1) * 0.8
                                              : 1,
                                          child: Column(
                                            mainAxisAlignment:
                                                MainAxisAlignment.center,
                                            children: [
                                              AnimatedSwitcher(
                                                // 只留新子，旧新同栈叠加会重影
                                                layoutBuilder:
                                                    (current, previous) =>
                                                        current ??
                                                        const SizedBox.shrink(),
                                                duration: ProwlMotion.of(
                                                  context,
                                                  ProwlMotion.fast,
                                                ),
                                                switchInCurve: ProwlMotion
                                                    .emphasizedDecelerate,
                                                switchOutCurve: ProwlMotion
                                                    .emphasizedAccelerate,
                                                transitionBuilder:
                                                    (child, anim) =>
                                                        FadeTransition(
                                                          opacity: anim,
                                                          child:
                                                              ScaleTransition(
                                                                scale: Tween(
                                                                  begin: 0.8,
                                                                  end: 1.0,
                                                                ).animate(anim),
                                                                child: child,
                                                              ),
                                                        ),
                                                child: _optIcon(
                                                  pos == activePos
                                                      ? selIcons[visible[pos]]
                                                      : icons[visible[pos]],
                                                  key: ValueKey(
                                                    pos == activePos
                                                        ? selIcons[visible[pos]]
                                                        : icons[visible[pos]],
                                                  ),
                                                  size: _iconAction,
                                                  color: pos == activePos
                                                      ? cs.onPrimaryContainer
                                                      : cs.onSurfaceVariant,
                                                ),
                                              ),
                                              if (showText)
                                                Text(
                                                  labels[visible[pos]],
                                                  maxLines: 1,
                                                  style: TextStyle(
                                                    fontSize: 12,
                                                    height: 1.2,
                                                    fontWeight: pos == activePos
                                                        ? FontWeight.w700
                                                        : FontWeight.w500,
                                                    color: pos == activePos
                                                        ? cs.onPrimaryContainer
                                                        : cs.onSurfaceVariant,
                                                  ),
                                                ),
                                            ],
                                          ),
                                        ),
                                      ),
                                  ],
                                ),
                                Positioned.fill(
                                  child: IgnorePointer(
                                    child: Container(
                                      decoration: BoxDecoration(
                                        borderRadius: floating
                                            ? BorderRadius.circular(geo.outerR)
                                            : null,
                                        border: floating
                                            ? Border.all(
                                                color: cs.outlineVariant,
                                              )
                                            : Border(
                                                top: BorderSide(
                                                  color: cs.outlineVariant,
                                                ),
                                              ),
                                      ),
                                    ),
                                  ),
                                ),
                              ],
                            );
                          },
                        ),
                      );
                    },
                  ),
                ),
              ),
              if (simple) ...[
                const SizedBox(width: 10),
                Material(
                  color: snap.state == 2
                      ? cs.primary
                      : cs.surfaceContainerLowest,
                  shape: CircleBorder(
                    side: BorderSide(color: cs.outlineVariant),
                  ),
                  child: SizedBox(
                    width: 56,
                    height: 56,
                    child: IconButton(
                      onPressed: () async {
                        try {
                          await _call('toggleConnect');
                          await _refresh();
                        } catch (_) {}
                      },
                      icon: _optIcon(
                        Icons.power_settings_new,
                        size: 24,
                        color: snap.state == 2
                            ? cs.onPrimary
                            : cs.onSurfaceVariant,
                      ),
                    ),
                  ),
                ),
              ],
            ],
          ),
        ),
      ),
    );
  }

  late final List<Widget> _pages = [
    HomePage(onGoConfigs: () => _setPage(1)),
    const ConfigsPage(),
    const RulesPage(),
    const SettingsPage(),
  ];

  @override
  Widget build(BuildContext context) {
    final pages = _pages;
    return ValueListenableBuilder<Snap>(
      valueListenable: _snap,
      builder: (context, snap, _) {
        final floating = _floatingNav(snap);
        final index = _visiblePages(snap).contains(_page) ? _page : 3;
        // 根页返回=最小化不退出（吸收 FlClash minimizeOnExit）：
        // Activity/引擎/状态全活着，下次打开只是 resume。
        // 子页/底窗在 Navigator 上层，返回先关它们，不受影响。
        return PopScope(
          canPop: false,
          onPopInvokedWithResult: (didPop, _) {
            if (!didPop) _call('moveToBack').catchError((_) => null);
          },
          child: Scaffold(
            // 悬浮栏：内容铺到栏下透过，外层全透明，只留胶囊本体
            extendBody: floating,
            body: SafeArea(
              bottom: false,
              child: IndexedStack(
                index: index,
                children: [
                  for (var i = 0; i < pages.length; i++)
                    _TabTransition(
                      active: i == index,
                      direction: _tabDir,
                      child: pages[i],
                    ),
                ],
              ),
            ),
            bottomNavigationBar: ValueListenableBuilder<Widget?>(
              valueListenable: _bottomBarOverride,
              builder: (context, override, _) {
                final multi = _page == 1 && override != null;
                // 多选栏与导航栏同位置替换：淡入+上移 8dp，不叠窗
                return AnimatedSwitcher(
                  // 只留新子，旧新同栈叠加会重影
                  layoutBuilder: (current, previous) =>
                      current ?? const SizedBox.shrink(),
                  duration: ProwlMotion.of(context, ProwlMotion.fast),
                  switchInCurve: ProwlMotion.emphasizedDecelerate,
                  switchOutCurve: ProwlMotion.emphasizedAccelerate,
                  transitionBuilder: (child, anim) => FadeTransition(
                    opacity: anim,
                    child: SlideTransition(
                      position: Tween(
                        begin: const Offset(0, 0.12),
                        end: Offset.zero,
                      ).animate(anim),
                      child: child,
                    ),
                  ),
                  child: KeyedSubtree(
                    key: ValueKey(multi ? 'multi-bar' : 'nav-bar'),
                    child: multi ? override : _navBar(context, snap),
                  ),
                );
              },
            ),
          ),
        );
      },
    );
  }
}

Future<String?> _urlDialog(BuildContext context) {
  return _showProwlDialog<String>(
    context: context,
    builder: (ctx) {
      final c = TextEditingController();
      return AlertDialog(
        title: Text(t('importUrl')),
        content: _appleFormCard(ctx, [
          _appleFieldRow(
            ctx,
            label: t('subUrl'),
            controller: c,
            keyboardType: TextInputType.url,
            hint: 'https://…/config.json',
          ),
        ]),
        actions: [
          TextButton(
            onPressed: () => Navigator.pop(ctx),
            child: Text(t('cancel')),
          ),
          TextButton(
            onPressed: () => Navigator.pop(ctx, c.text.trim()),
            child: Text(t('confirm')),
          ),
        ],
      );
    },
  );
}

/// 导入进度条：网络导入期间居中弹窗+不确定进度条，
/// 完成/失败自动关，不再只靠一闪而过的 toast。
/// 文件选择类导入不套（选择器本身就是界面）。
Future<T> _withImportProgress<T>(
  BuildContext context,
  Future<T> Function() task,
) async {
  var shown = true;
  showDialog<void>(
    context: context,
    barrierDismissible: false,
    builder: (ctx) => AlertDialog(
      key: const ValueKey('import-progress'),
      content: Column(
        mainAxisSize: MainAxisSize.min,
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Text(
            t('importing'),
            style: const TextStyle(fontSize: 16, fontWeight: FontWeight.w600),
          ),
          const SizedBox(height: _s16),
          ClipRRect(
            borderRadius: BorderRadius.circular(999),
            child: const LinearProgressIndicator(minHeight: 6),
          ),
        ],
      ),
    ),
  ).whenComplete(() => shown = false);
  try {
    return await task();
  } finally {
    if (shown && context.mounted) {
      Navigator.of(context, rootNavigator: true).pop();
    }
  }
}

/// 导入动作唯一一套：引导页与配置页共用，不各写一份。
/// 返回是否真导入成功，引导页据此自动回首页；失败不覆盖
/// 已有配置（原生校验通过后才落盘）。
Future<bool> importPasteAction(BuildContext context) async {
  try {
    final r = await _withImportProgress(
      context,
      () => _call('importClipboard'),
    );
    await _refresh();
    if (context.mounted && r is String && r != 'cancelled') {
      _toast(context, r);
    }
    return r is String && r != 'cancelled';
  } catch (e) {
    if (context.mounted) _toast(context, '$e');
    return false;
  }
}

Future<bool> importFileAction(BuildContext context) async {
  try {
    final r = await _call('pickFile');
    await _refresh();
    if (context.mounted && r is String && r != 'cancelled') {
      _toast(context, r);
    }
    return r is String && r != 'cancelled';
  } catch (e) {
    if (context.mounted) _toast(context, '$e');
    return false;
  }
}

Future<bool> importLinkAction(BuildContext context) async {
  final url = await _urlDialog(context);
  if (url == null || url.isEmpty || !context.mounted) return false;
  try {
    final r = await _withImportProgress(
      context,
      () => _call('importUrl', {'url': url}),
    );
    await _refresh();
    if (context.mounted && r is String) _toast(context, r);
    return r is String;
  } catch (e) {
    if (context.mounted) _toast(context, '$e');
    return false;
  }
}

/// 当前配置底部弹窗：首页点当前配置开底部窗口不跳页；
/// 配置列表点选真切换并关窗、当前打勾，每行铅笔进编辑，
/// 长按进多选（蓝勾圆+完成+底部全选/已选/删除，与配置
/// 页同一套）；顶栏三个点悬浮菜单导入。无
/// 标题×、灰底分组白卡、高度贴内容。单实例守卫保留。
bool _configSheetOpen = false;
bool _groupSheetOpen = false;

Future<void> showConfigSheet(BuildContext context) {
  // 单实例守卫：重复点/快照刷新不许再叠一层窗口
  if (_configSheetOpen) return Future.value();
  _configSheetOpen = true;
  // 高度固定屏幕 60%（Jamie 2027-01-01：满屏太极端，这个比例最好）
  final sheetCtl = DraggableScrollableController();
  return _showProwlSheet<void>(
    context: context,
    isScrollControlled: true,
    showDragHandle: false,
    backgroundColor: Colors.transparent,
    barrierColor: Colors.black.withValues(alpha: 0.45),
    shape: _shellSheetShape,
    builder: (ctx) => DraggableScrollableSheet(
      controller: sheetCtl,
      initialChildSize: 0.6,
      minChildSize: 0.18,
      maxChildSize: 0.6,
      snap: false,
      expand: false,
      builder: (ctx, scrollController) => _ConfigSheetBody(
        outer: context,
        scrollController: scrollController,
        sheetController: sheetCtl,
      ),
    ),
  ).whenComplete(() => _configSheetOpen = false);
}

class _ConfigSheetBody extends StatefulWidget {
  final BuildContext outer;
  final ScrollController scrollController;
  final DraggableScrollableController sheetController;
  const _ConfigSheetBody({
    required this.outer,
    required this.scrollController,
    required this.sheetController,
  });
  @override
  State<_ConfigSheetBody> createState() => _ConfigSheetBodyState();
}

class _ConfigSheetBodyState extends State<_ConfigSheetBody> {
  bool _edit = false;
  final _selected = <String>{};

  void _exitEdit() => setState(() {
    _edit = false;
    _selected.clear();
  });

  Widget _multiBar(List configs) {
    final cs = Theme.of(context).colorScheme;
    final allSelected =
        configs.isNotEmpty && _selected.length >= configs.length;
    return Padding(
      padding: EdgeInsets.fromLTRB(
        _s16,
        _s6,
        _s16,
        MediaQuery.paddingOf(context).bottom + _s10,
      ),
      child: Container(
        height: 64,
        decoration: BoxDecoration(
          color: cs.surfaceContainerLowest,
          borderRadius: BorderRadius.circular(32),
          border: Border.all(color: cs.outlineVariant),
        ),
        child: Row(
          children: [
            Expanded(
              child: Center(
                child: TextButton(
                  key: const ValueKey('config-sheet-select-all'),
                  onPressed: () => setState(() {
                    if (allSelected) {
                      _selected.clear();
                    } else {
                      _selected
                        ..clear()
                        ..addAll(
                          configs.map((c) => (c as Map)['id'] as String),
                        );
                    }
                  }),
                  child: Text(
                    allSelected ? t('deselectAll') : t('selectAll'),
                    maxLines: 1,
                  ),
                ),
              ),
            ),
            Expanded(
              child: Text(
                t('selectedN').replaceAll('%d', '${_selected.length}'),
                maxLines: 1,
                textAlign: TextAlign.center,
              ),
            ),
            Expanded(
              child: Center(
                child: TextButton(
                  key: const ValueKey('config-sheet-delete'),
                  onPressed: _selected.isEmpty
                      ? null
                      : () async {
                          await _call('deleteConfigs', {
                            'ids': _selected.toList(),
                          });
                          if (!mounted) return;
                          _exitEdit();
                          await _refresh();
                        },
                  child: Text(
                    t('delete'),
                    maxLines: 1,
                    style: TextStyle(
                      color: _selected.isEmpty
                          ? cs.onSurfaceVariant.withValues(alpha: 0.5)
                          : cs.error,
                    ),
                  ),
                ),
              ),
            ),
          ],
        ),
      ),
    );
  }

  @override
  Widget build(BuildContext context) {
    final cs = Theme.of(context).colorScheme;
    return Container(
      key: const ValueKey('config-sheet'),
      decoration: BoxDecoration(
        color: cs.surface,
        borderRadius: BorderRadius.vertical(
          top: Radius.circular(_sheetRadius.value),
        ),
      ),
      child: ValueListenableBuilder<Snap>(
        valueListenable: _snap,
        builder: (ctx, snap, _) {
          final configs = snap.list('configs');
          if (_edit) {
            final ids = configs.map((c) => (c as Map)['id']).toSet();
            _selected.retainWhere(ids.contains);
          }
          final bottomPad = MediaQuery.paddingOf(ctx).bottom;
          // 高度贴内容：不用可拖拽表撑高，内容多高窗口多高；
          // 顶栏右侧三个点开悬浮菜单导入（Jamie 2027-01-01）
          return Column(
            children: [
              GestureDetector(
                // 小白条/顶栏可拖：高度固定 60%，只往下关
                behavior: HitTestBehavior.opaque,
                onVerticalDragUpdate: (d) {
                  final h = MediaQuery.sizeOf(context).height;
                  final next = (widget.sheetController.size - d.delta.dy / h)
                      .clamp(0.18, 0.6);
                  widget.sheetController.jumpTo(next);
                },
                onVerticalDragEnd: (d) {
                  final v = d.primaryVelocity ?? 0;
                  if (v > 700 && widget.sheetController.size < 0.4) {
                    Navigator.of(context).pop();
                  } else if (v < -700) {
                    widget.sheetController.animateTo(
                      0.6,
                      duration: const Duration(milliseconds: 280),
                      curve: Curves.easeOutCubic,
                    );
                  }
                },
                child: SizedBox(
                  width: double.infinity,
                  height: 44,
                  child: Stack(
                    alignment: Alignment.center,
                    children: [
                      Container(
                        key: const ValueKey('sheet-handle'),
                        width: 36,
                        height: 4,
                        decoration: BoxDecoration(
                          color: cs.outlineVariant,
                          borderRadius: BorderRadius.circular(999),
                        ),
                      ),
                      Positioned(
                        // 与下方铅笔同一列（Jamie 2027-01-01）
                        right: 12,
                        child: _edit
                            ? TextButton(
                                key: const ValueKey('config-sheet-done'),
                                onPressed: _exitEdit,
                                child: Text(t('done')),
                              )
                            : PopupMenuButton<String>(
                                key: const ValueKey('config-import-menu'),
                                icon: const Icon(Icons.more_horiz),
                                tooltip: t('importTitle'),
                                onSelected: (v) {
                                  Navigator.of(ctx).pop();
                                  if (!widget.outer.mounted) return;
                                  if (v == 'file') {
                                    importFileAction(widget.outer);
                                  } else if (v == 'clipboard') {
                                    importPasteAction(widget.outer);
                                  } else {
                                    importLinkAction(widget.outer);
                                  }
                                },
                                itemBuilder: (ctx) => [
                                  PopupMenuItem(
                                    value: 'file',
                                    child: Row(
                                      children: [
                                        const Icon(
                                          Icons.folder_open_outlined,
                                          size: _iconRow,
                                        ),
                                        const SizedBox(width: 12),
                                        Text(t('importFile')),
                                      ],
                                    ),
                                  ),
                                  PopupMenuItem(
                                    value: 'clipboard',
                                    child: Row(
                                      children: [
                                        const Icon(
                                          Icons.content_paste,
                                          size: _iconRow,
                                        ),
                                        const SizedBox(width: 12),
                                        Text(t('importClipboard')),
                                      ],
                                    ),
                                  ),
                                  PopupMenuItem(
                                    value: 'url',
                                    child: Row(
                                      children: [
                                        const Icon(Icons.link, size: _iconRow),
                                        const SizedBox(width: 12),
                                        Text(t('importUrl')),
                                      ],
                                    ),
                                  ),
                                ],
                              ),
                      ),
                    ],
                  ),
                ),
              ),
              Expanded(
                child: ListView(
                  controller: widget.scrollController,
                  physics: const AlwaysScrollableScrollPhysics(),
                  padding: EdgeInsets.fromLTRB(
                    _s16,
                    0,
                    _s16,
                    _edit ? 12 : bottomPad + 16,
                  ),
                  children: [
                    if (configs.isNotEmpty)
                      _sheetCard(ctx, [
                        for (final raw in configs)
                          _configSheetRow(ctx, snap, raw as Map),
                      ]),
                  ],
                ),
              ),
              if (_edit) _multiBar(configs),
            ],
          );
        },
      ),
    );
  }

  /// 配置窗口行：图标块、名称、副标题、当前打勾、铅笔进
  /// 编辑；点选切换关窗，长按进多选（与配置页同一套）。
  Widget _configSheetRow(BuildContext context, Snap snap, Map c) {
    final id = c['id'] as String? ?? '';
    final isCurrent = id == snap.str('selectedConfigId');
    final isSub = c['isSub'] == true;
    final subtitle = isSub
        ? _subCardText(c['subInfo'] as String? ?? '')
        : t('nodesN')
              .replaceAll('%d', '${(c['nodeCount'] as num?)?.toInt() ?? 0}');
    if (_edit) {
      final picked = _selected.contains(id);
      return _row(
        context,
        key: ValueKey('config-row-$id'),
        leading: SizedBox(
          width: 32,
          child: Center(child: _checkCircle(context, picked)),
        ),
        title: c['name'] as String? ?? '',
        subtitle: subtitle.isEmpty ? null : subtitle,
        strong: isCurrent,
        picked: picked,
        singleLine: true,
        onTap: () =>
            setState(() => picked ? _selected.remove(id) : _selected.add(id)),
      );
    }
    return _row(
      context,
      key: ValueKey('config-row-$id'),
      icon: isSub ? Icons.cloud_download_outlined : Icons.description_outlined,
      title: c['name'] as String? ?? '',
      subtitle: subtitle.isEmpty ? null : subtitle,
      strong: isCurrent,
      selected: isCurrent,
      singleLine: true,
      trailing: Row(
        mainAxisSize: MainAxisSize.min,
        children: [
          if (isCurrent)
            _optIcon(
              Icons.check,
              key: const ValueKey('config-check'),
              size: _iconRow,
              color: Theme.of(context).colorScheme.primary,
            ),
          IconButton(
            key: ValueKey('config-edit-$id'),
            icon: _optIcon(Icons.edit_outlined, size: _iconAction),
            tooltip: t('editConfig'),
            onPressed: () {
              Navigator.of(context).pop();
              if (widget.outer.mounted) {
                Navigator.push(
                  widget.outer,
                  _route(
                    widget.outer,
                    isSub
                        ? SubscriptionEditPage(config: c)
                        : ConfigEditorPage(config: c),
                  ),
                );
              }
            },
          ),
        ],
      ),
      onTap: () async {
        final nav = Navigator.of(context);
        await _call('selectConfig', {'id': id});
        await _refresh();
        if (mounted) nav.pop();
      },
      onLongPress: () => setState(() {
        _edit = true;
        _selected.add(id);
      }),
    );
  }
}

/// 打开旧包 com.jamie.proxy；旧沙盒读不到，只给真跳转，
/// 用户在旧版复制订阅链接后回新版自动导入。
Future<void> openLegacyAction(BuildContext context) async {
  try {
    await _call('openLegacyApp');
  } catch (e) {
    if (context.mounted) _toast(context, '$e');
  }
}

/// 旧版迁移卡：引导页与配置页空状态共用一套。
Widget legacyMigrationCard(BuildContext context) {
  return _card(context, [
    _row(
      context,
      icon: Icons.history_outlined,
      title: t('legacyTitle'),
      subtitle: t('legacySub'),
    ),
    Padding(
      padding: const EdgeInsets.fromLTRB(_s16, 4, _s16, _s16),
      child: OutlinedButton.icon(
        onPressed: () => openLegacyAction(context),
        icon: _optIcon(Icons.open_in_new, size: _iconRow),
        label: Text(t('openLegacy')),
      ),
    ),
  ]);
}

/// 引导导入成功：回根页面并切首页，连接只用首页开关。
void returnHomeFromGuide(BuildContext context) {
  _pageRequest.value = 0;
  Navigator.of(context).popUntil((route) => route.isFirst);
}

// ---- 通用行/卡 ----

Widget _card(
  BuildContext context,
  List<Widget> children, {
  double dividerIndent = _s16 + 32 + 10,
  double? radius,
}) {
  final divider = Divider(
    height: 1,
    indent: dividerIndent,
    endIndent: _s16,
    color: Theme.of(context).colorScheme.outlineVariant,
  );
  final rows = <Widget>[];
  for (var i = 0; i < children.length; i++) {
    if (i > 0) rows.add(divider);
    rows.add(children[i]);
  }
  // mainAxisSize.min：底部窗口里按内容自适应高度，
  // 不撑满窗口留大片空白（Jamie 截图 bug，全 app 同修）
  return Card(
    shape: radius == null
        ? null
        : RoundedRectangleBorder(borderRadius: BorderRadius.circular(radius)),
    child: Column(mainAxisSize: MainAxisSize.min, children: rows),
  );
}

/// 底部窗口内卡片：窗口圆角减内距的同心档（16），不用
/// 页面卡的 28——单行卡会成胶囊、与多行卡形状不一
/// （Jamie 2027-01-01 截图）。同类窗口统一走这里。
Widget _sheetCard(BuildContext context, List<Widget> children) =>
    _card(context, children, radius: 16);

/// 苹果分组表单模板（全 app 同类输入统一）：灰底页上
/// 分组白卡、行内标签+输入、发丝分隔、输入无填充底，
/// 留白与光学对齐同 _row。搜索框与代码编辑器不属表单。
Widget _appleFormCard(BuildContext context, List<Widget> rows) =>
    _card(context, rows, dividerIndent: _s16);

Widget _appleFieldRow(
  BuildContext context, {
  required String label,
  required TextEditingController controller,
  String? hint,
  String? helper,
  TextInputType? keyboardType,
  bool obscureText = false,
  int minLines = 1,
  int maxLines = 1,
  Widget? suffix,
  TextAlign textAlign = TextAlign.start,
  ValueChanged<String>? onChanged,
  ValueChanged<String>? onSubmitted,
}) {
  final cs = Theme.of(context).colorScheme;
  return Padding(
    padding: const EdgeInsets.symmetric(horizontal: _s16, vertical: 6),
    child: ConstrainedBox(
      constraints: const BoxConstraints(minHeight: 40),
      child: Row(
        crossAxisAlignment: CrossAxisAlignment.center,
        children: [
          SizedBox(
            width: 104,
            child: FittedBox(
              fit: BoxFit.scaleDown,
              alignment: Alignment.centerLeft,
              child: Text(
                label,
                maxLines: 1,
                style: TextStyle(
                  fontSize: 15,
                  height: 1.3,
                  fontWeight: FontWeight.w500,
                  color: cs.onSurface,
                ),
              ),
            ),
          ),
          const SizedBox(width: _s10),
          Expanded(
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              mainAxisSize: MainAxisSize.min,
              children: [
                TextField(
                  controller: controller,
                  keyboardType: keyboardType,
                  obscureText: obscureText,
                  minLines: minLines,
                  maxLines: maxLines,
                  onChanged: onChanged,
                  onSubmitted: onSubmitted,
                  textAlign: textAlign,
                  style: TextStyle(
                    fontSize: 15,
                    height: 1.35,
                    color: cs.onSurface,
                  ),
                  decoration: InputDecoration(
                    hintText: hint,
                    filled: false,
                    isDense: true,
                    contentPadding: const EdgeInsets.symmetric(vertical: 4),
                    border: InputBorder.none,
                    enabledBorder: InputBorder.none,
                    focusedBorder: InputBorder.none,
                    hintStyle: TextStyle(
                      fontSize: 15,
                      height: 1.35,
                      color: cs.onSurfaceVariant.withValues(alpha: 0.75),
                    ),
                  ),
                ),
              ],
            ),
          ),
          if (helper != null) ...[
            const SizedBox(width: _s10),
            Text(
              helper,
              maxLines: 1,
              style: TextStyle(
                fontSize: 12,
                height: 1.3,
                color: cs.onSurfaceVariant,
              ),
            ),
          ],
          ?suffix,
        ],
      ),
    ),
  );
}

/// 虚拟化列表的卡片分段：逐行 builder 构建时仍拼成一整张卡
/// （首行上圆角、末行下圆角、行间分隔线缩进与 _card 一致），
/// 不为虚拟化牺牲卡片外观。dividerIndent 为分隔线左缩进。
Widget _cardSegment(
  BuildContext context, {
  required bool first,
  required bool last,
  double dividerIndent = _s16 + 32 + 10,
  required Widget child,
}) {
  final cs = Theme.of(context).colorScheme;
  final dark = Theme.of(context).brightness == Brightness.dark;
  final side = dark
      ? BorderSide(color: cs.outlineVariant.withValues(alpha: 0.5))
      : BorderSide.none;
  return Container(
    decoration: BoxDecoration(
      color: cs.surfaceContainerLowest,
      borderRadius: BorderRadius.vertical(
        top: first ? const Radius.circular(_radius) : Radius.zero,
        bottom: last ? const Radius.circular(_radius) : Radius.zero,
      ),
      border: Border(
        left: side,
        right: side,
        top: first ? side : BorderSide.none,
        bottom: last ? side : BorderSide.none,
      ),
    ),
    child: Column(
      mainAxisSize: MainAxisSize.min,
      children: [
        if (!first)
          Divider(
            height: 1,
            indent: dividerIndent,
            endIndent: _s16,
            color: cs.outlineVariant,
          ),
        child,
      ],
    ),
  );
}

/// 底部三段栏（多选统一模板）：三段等宽、中心等距
/// （1/6、1/2、5/6），高 48，文字垂直居中一行不截断。
Widget _bottomThreeBar(
  BuildContext context, {
  required Widget left,
  required Widget center,
  required Widget right,
}) {
  return Card(
    child: ConstrainedBox(
      constraints: const BoxConstraints(minHeight: 48),
      child: Row(
        children: [
          Expanded(child: Center(child: left)),
          Expanded(child: Center(child: center)),
          Expanded(child: Center(child: right)),
        ],
      ),
    ),
  );
}

/// 分段胶囊统一模板：等宽分段、文字单行居中、高 44 起
/// 随大字体长高不截断。代理范围/模式/配置编辑共用。
Widget segmentedCapsule<T>({
  required List<(T, String)> options,
  required T selected,
  required ValueChanged<T> onChanged,
  bool compact = false,
}) {
  return Builder(
    builder: (context) {
      final cs = Theme.of(context).colorScheme;
      final found = options.indexWhere((o) => o.$1 == selected);
      final sel = found < 0 ? 0 : found;
      return Container(
        padding: EdgeInsets.all(compact ? 3 : 5),
        decoration: BoxDecoration(
          color: cs.surfaceContainer,
          borderRadius: BorderRadius.circular(999),
        ),
        child: LayoutBuilder(
          builder: (context, constraints) {
            final totalW = constraints.maxWidth.isFinite
                ? constraints.maxWidth
                : options.length * 96.0;
            final segW = totalW / options.length;
            return SizedBox(
              width: totalW,
              child: Stack(
                children: [
                  // 选中药丸弹性滑动到目标段（只动 transform 位置）
                  TweenAnimationBuilder<double>(
                    tween: Tween<double>(
                      begin: sel.toDouble(),
                      end: sel.toDouble(),
                    ),
                    duration: ProwlMotion.of(context, ProwlMotion.base),
                    curve: ProwlMotion.spring,
                    // 蓝底收小（v0.87 用户反馈）：上下左右各收一点，
                    // 不占满整段，留白呼吸
                    builder: (context, pos, _) => Positioned(
                      left: pos * segW + (compact ? 2.5 : 3),
                      top: compact ? 2.5 : 3,
                      bottom: compact ? 2.5 : 3,
                      width: segW - (compact ? 5 : 6),
                      child: Container(
                        key: const ValueKey('segmented-pill'),
                        decoration: BoxDecoration(
                          color: cs.primary,
                          borderRadius: BorderRadius.circular(999),
                        ),
                      ),
                    ),
                  ),
                  Row(
                    children: [
                      for (var i = 0; i < options.length; i++)
                        Expanded(
                          child: _PressScale(
                            child: Semantics(
                              button: true,
                              selected: i == sel,
                              child: InkWell(
                                onTap: () {
                                  if (i != sel) onChanged(options[i].$1);
                                },
                                borderRadius: BorderRadius.circular(999),
                                splashColor: cs.primary.withValues(alpha: 0.08),
                                highlightColor: Colors.transparent,
                                child: ConstrainedBox(
                                  constraints: BoxConstraints(
                                    minHeight: compact ? 32 : 46,
                                  ),
                                  child: Center(
                                    child: Padding(
                                      padding: EdgeInsets.symmetric(
                                        horizontal: compact ? 6 : 12,
                                        vertical: compact ? 6 : 8,
                                      ),
                                      child: AnimatedDefaultTextStyle(
                                        duration: ProwlMotion.of(
                                          context,
                                          ProwlMotion.fast,
                                        ),
                                        curve: ProwlMotion.emphasized,
                                        style: TextStyle(
                                          fontSize: compact ? 13.5 : 15,
                                          height: 1.2,
                                          fontWeight: i == sel
                                              ? FontWeight.w700
                                              : FontWeight.w500,
                                          color: i == sel
                                              ? cs.onPrimary
                                              : cs.onSurfaceVariant,
                                        ),
                                        child: Text(
                                          options[i].$2,
                                          maxLines: 1,
                                          overflow: TextOverflow.ellipsis,
                                          textAlign: TextAlign.center,
                                        ),
                                      ),
                                    ),
                                  ),
                                ),
                              ),
                            ),
                          ),
                        ),
                    ],
                  ),
                ],
              ),
            );
          },
        ),
      );
    },
  );
}

/// 开关动态层次（v0.87）：主开关 64x38 最大，次要 54x33
/// 不比主大；总开关关时次要置灰禁用（调用方 opacity+null）。
Widget _switch({
  required bool value,
  required ValueChanged<bool>? onChanged,
  bool main = false,
}) => SizedBox(
  width: main ? 64 : 54,
  height: main ? 38 : 33,
  child: FittedBox(
    fit: BoxFit.contain,
    alignment: Alignment.centerRight,
    child: Switch(
      value: value,
      onChanged: onChanged,
      materialTapTargetSize: MaterialTapTargetSize.shrinkWrap,
    ),
  ),
);

/// 多选勾圆（配置/自定义路由/分应用共用）：选中弹性缩放淡入。
Widget _checkCircle(BuildContext context, bool picked) {
  final cs = Theme.of(context).colorScheme;
  return AnimatedSwitcher(
    // 只留新子，旧新同栈叠加会重影
    layoutBuilder: (current, previous) => current ?? const SizedBox.shrink(),
    duration: ProwlMotion.of(context, ProwlMotion.fast),
    switchInCurve: ProwlMotion.spring,
    switchOutCurve: ProwlMotion.emphasizedAccelerate,
    transitionBuilder: (child, anim) => FadeTransition(
      opacity: anim,
      child: ScaleTransition(scale: anim, child: child),
    ),
    child: _optIcon(
      picked ? Icons.check_circle : Icons.radio_button_unchecked,
      key: ValueKey(picked),
      size: _iconCheck,
      color: picked ? cs.primary : cs.onSurfaceVariant,
    ),
  );
}

/// 子菜单箭头（v0.87，Jamie 定）：有子页/子菜单的行尾
/// 灰色 chevron 提示可进入，不用引导点。
Widget guideArrow(BuildContext context) => _optIcon(
  Icons.chevron_right,
  key: const ValueKey('guide-chevron'),
  size: 20,
  color: Theme.of(context).colorScheme.onSurfaceVariant.withValues(alpha: 0.7),
);

Widget _row(
  BuildContext context, {
  Key? key,
  IconData? icon,
  Widget? leading,
  required String title,
  Widget? titleSuffix,
  String? subtitle,
  String? value,
  Widget? trailing,
  VoidCallback? onTap,
  VoidCallback? onLongPress,
  bool selected = false,
  bool picked = false,
  bool strong = false,
  bool singleLine = false,
  bool danger = false,
  bool guide = false,
}) {
  final cs = Theme.of(context).colorScheme;
  final content = ConstrainedBox(
    constraints: const BoxConstraints(minHeight: _rowH),
    child: Padding(
      padding: const EdgeInsets.symmetric(horizontal: _s16, vertical: 8),
      child: Row(
        children: [
          if (leading != null) ...[
            leading,
            const SizedBox(width: 10),
          ] else if (icon != null) ...[
            AnimatedContainer(
              duration: ProwlMotion.of(context, ProwlMotion.base),
              curve: ProwlMotion.emphasized,
              width: 32,
              height: 32,
              decoration: BoxDecoration(
                color: (danger ? cs.errorContainer : cs.primaryContainer)
                    .withValues(alpha: 0.75),
                borderRadius: BorderRadius.circular(_rChip - 2),
              ),
              child: Center(
                child: TweenAnimationBuilder<Color?>(
                  tween: ColorTween(
                    begin: danger ? cs.error : cs.primary,
                    end: danger ? cs.error : cs.primary,
                  ),
                  duration: ProwlMotion.of(context, ProwlMotion.base),
                  curve: ProwlMotion.emphasized,
                  builder: (context, color, _) =>
                      _optIcon(icon, size: _iconRow, color: color),
                ),
              ),
            ),
            const SizedBox(width: 10),
          ],
          Expanded(
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              mainAxisAlignment: MainAxisAlignment.center,
              children: [
                Row(
                  children: [
                    Flexible(
                      // 状态标题（已连接/连接中…）切换淡入上移，不硬跳
                      child: AnimatedSwitcher(
                        duration: ProwlMotion.of(context, ProwlMotion.fast),
                        switchInCurve: ProwlMotion.emphasizedDecelerate,
                        switchOutCurve: ProwlMotion.emphasizedAccelerate,
                        // 只留新文字，旧文字同栈淡出会重影
                        layoutBuilder: (current, previous) =>
                            current ?? const SizedBox.shrink(),
                        transitionBuilder: (child, anim) => FadeTransition(
                          opacity: anim,
                          child: SlideTransition(
                            position: Tween(
                              begin: const Offset(0, 0.25),
                              end: Offset.zero,
                            ).animate(anim),
                            child: child,
                          ),
                        ),
                        child: Text(
                          title,
                          key: ValueKey(title),
                          maxLines: singleLine ? 1 : null,
                          overflow: singleLine ? TextOverflow.ellipsis : null,
                          style: TextStyle(
                            fontSize: strong ? 16 : 15,
                            height: 1.25,
                            fontWeight: strong
                                ? FontWeight.w600
                                : FontWeight.w500,
                            color: danger
                                ? cs.error
                                : selected
                                ? cs.primary
                                : cs.onSurface,
                          ),
                        ),
                      ),
                    ),
                    if (titleSuffix != null) ...[
                      const SizedBox(width: 8),
                      titleSuffix,
                    ],
                  ],
                ),
                if (subtitle != null && subtitle.isNotEmpty) ...[
                  const SizedBox(height: 2),
                  Text(
                    subtitle,
                    maxLines: singleLine ? 1 : null,
                    overflow: singleLine ? TextOverflow.ellipsis : null,
                    style: TextStyle(
                      fontSize: 12,
                      height: 1.3,
                      color: cs.onSurfaceVariant,
                    ),
                  ),
                ],
              ],
            ),
          ),
          if (value != null) ...[
            const SizedBox(width: _s10),
            ConstrainedBox(
              constraints: BoxConstraints(
                maxWidth: MediaQuery.sizeOf(context).width * 0.42,
              ),
              // 右侧值直接替换：动画叠字会重影（真机证据），
              // 等宽数字不跳宽。
              child: Text(
                value,
                maxLines: 1,
                overflow: TextOverflow.ellipsis,
                textAlign: TextAlign.right,
                style: TextStyle(
                  fontSize: 13,
                  height: 1.3,
                  fontWeight: FontWeight.w400,
                  color: selected ? cs.primary : cs.onSurfaceVariant,
                  fontFeatures: const [FontFeature.tabularFigures()],
                ),
              ),
            ),
          ],
          if (trailing != null) ...[const SizedBox(width: _s10), trailing],
          if (guide) ...[const SizedBox(width: 8), guideArrow(context)],
        ],
      ),
    ),
  );
  return InkWell(
    key: key,
    onTap: onTap,
    onLongPress: onLongPress,
    splashColor: cs.primary.withValues(alpha: 0.08),
    highlightColor: Colors.transparent,
    focusColor: Colors.transparent,
    hoverColor: Colors.transparent,
    borderRadius: BorderRadius.circular(_radius),
    // 多选选中浅蓝底铺满整行，圆角靠卡片裁切同心，不露白边
    child: picked
        ? Ink(
            decoration: BoxDecoration(
              color: cs.primaryContainer.withValues(alpha: 0.55),
            ),
            child: content,
          )
        : content,
  );
}

/// 延迟真实分档色：低绿、中橙、高红，超时红、未测灰。
/// 只有真协议显协议小字；direct/block/selector/urltest/dns
/// 不是协议（DIRECT 行不许再写 DIRECT DIRECT）。
bool _isProtocolType(String type) =>
    type.isNotEmpty &&
    !const {
      'direct',
      'block',
      'selector',
      'urltest',
      'fallback',
      'relay',
      'dns',
    }.contains(type);

/// 按延迟排序（只改显示）：自动选择等组入口钉顶（显示的是
/// 最低节点）；DIRECT 按延迟值参与排序（Jamie：红色 1001ms
/// 还钉在上面是 bug），与真节点同档升序，未测/测速中在
/// 超时/失败前，同档同值按原序稳定不抖。
List<dynamic> sortItemsByDelay(List<dynamic> items) {
  const pinned = {'block', 'selector', 'urltest', 'fallback', 'relay', 'dns'};
  int rank(Map im) {
    if (pinned.contains(im['type'])) return 0;
    final d = displayDelay(im);
    if (d != null && d > 0) return 1;
    if (d == null || d == -2) return 2;
    return 3; // 超时/失败沉底
  }

  final indexed = [for (var i = 0; i < items.length; i++) (i, items[i])];
  indexed.sort((a, b) {
    final am = a.$2 as Map, bm = b.$2 as Map;
    final ra = rank(am), rb = rank(bm);
    if (ra != rb) return ra.compareTo(rb);
    if (ra == 1) {
      final cmp = (am['delay'] as num).compareTo(bm['delay'] as num);
      if (cmp != 0) return cmp;
    }
    return a.$1.compareTo(b.$1);
  });
  return [for (final e in indexed) e.$2];
}

/// 菜单显示顺序（样本断言同一逻辑）：排序开=自动选择钉顶+
/// DIRECT 与真节点按延迟升序；关=配置原序。选中不钉顶。
List<dynamic> orderMenuItems(List<dynamic> items, bool sortByDelay) =>
    sortByDelay ? sortItemsByDelay(items) : items;

/// 收藏置顶（v0.46，Jamie：收藏优先级最高）：自动选择之后、
/// DIRECT 与普通节点之前，多个收藏按收藏顺序；不受延迟排序
/// 与隐藏超时影响（超时收藏也显示，隐藏判定在调用处豁免）。
/// 其余保持原有顺序（排序开=延迟序，关=配置原序），取消
/// 收藏即回原位置。
List<dynamic> pinFavorites(List<dynamic> items, List<String> favorites) {
  if (favorites.isEmpty) return items;
  final favSet = favorites.toSet();
  bool isAuto(Map im) => '${im['tag']}' == '自动选择' || im['type'] == 'urltest';
  final byTag = {for (final i in items) '${(i as Map)['tag']}': i};
  return [
    for (final i in items)
      if (isAuto(i as Map) && !favSet.contains('${i['tag']}')) i,
    for (final tag in favorites)
      if (byTag.containsKey(tag)) byTag[tag],
    for (final i in items)
      if (!isAuto(i as Map) && !favSet.contains('${(i)['tag']}')) i,
  ];
}

/// direct/block/dns 不是节点：测速失败不显超时/失败，
/// 只显真测到的正延迟，没有就 —。
num? displayDelay(Map im) {
  final d = im['delay'] as num?;
  final type = '${im['type'] ?? ''}'.toLowerCase();
  if (d != null && d < 0 && const {'direct', 'block', 'dns'}.contains(type)) {
    return null;
  }
  return d;
}

String _delayLabel(num? delay) => delay == null
    ? '—'
    : (delay == -2
          ? t('testing')
          : (delay == -3
                ? t('testFailed')
                : (delay < 0 ? t('timeout') : '${delay.toInt()} ms')));

/// 测速进度一行：快照 testDone/testTotal，测速中且总数>200
/// 才显（小订阅一轮就测完，不占一行）。首页连通性行与
/// 分组底部窗口共用同一判定。
String? testProgressLabel(Snap snap) {
  final total = snap.integer('testTotal');
  final testing = snap.boolean('tcpTesting') || snap.boolean('proxyTesting');
  if (!testing || total <= 200) return null;
  return t('testProgress')
      .replaceAll('{done}', '${snap.integer('testDone')}')
      .replaceAll('{total}', '$total');
}

/// 测速进度条：与 testProgressLabel 同一判定（测速中且
/// 总数>200），done/total 补间推进；无进度返回 null 不占位。
Widget? _testProgressBar(BuildContext context, Snap snap) {
  if (testProgressLabel(snap) == null) return null;
  final cs = Theme.of(context).colorScheme;
  final total = snap.integer('testTotal');
  final frac = total > 0
      ? safeClampD(snap.integer('testDone') / total, 0.0, 1.0)
      : 0.0;
  return TweenAnimationBuilder<double>(
    tween: Tween<double>(begin: frac, end: frac),
    duration: ProwlMotion.of(context, ProwlMotion.base),
    curve: ProwlMotion.emphasized,
    builder: (context, v, _) => LinearProgressIndicator(
      value: v,
      minHeight: 3,
      backgroundColor: cs.surfaceContainerHigh,
      color: cs.primary,
      borderRadius: BorderRadius.circular(999),
    ),
  );
}

Color _delayColor(BuildContext context, num? delay) {
  final cs = Theme.of(context).colorScheme;
  if (delay == null || delay == -2) return cs.onSurfaceVariant;
  if (delay < 0) return cs.error;
  if (delay < 300) return const Color(0xFF2E9E5B);
  if (delay < 600) return const Color(0xFFD9820B);
  return const Color(0xFFD64545);
}

/// 单菜单成员去重（样本断言同一逻辑）：同 tag 只留首个，
/// 自动/DIRECT/节点各一次，不再多组重复。
List<dynamic> dedupeMenuItems(List<dynamic> items) {
  final seen = <String>{};
  return [
    for (final item in items)
      if (seen.add('${(item as Map)['tag']}')) item,
  ];
}

/// 首页单菜单（v0.34 列表版）：只有一个「节点选择」菜单，
/// 展开后自动选择 + DIRECT + 全部真实节点单列列表，
/// 每节点只一次。组头一行标题永不竖排；选中整行染色+左侧勾，
/// 未选中同宽占位，右侧只留延迟。
/// 虚拟化（v0.56）：展开列表是固定上限高窗口内的
/// ListView.builder，只建可见行（5000 节点不一次建全表）；
/// 行高按名称估算行数（1~3 行）随 textScaler 放大不截断，
/// itemExtentBuilder 给定每行确切高度，展开/选中变化时
/// 按前缀和 jumpTo 定位选中行，滚动中不跳。
class NodeMenuCard extends StatefulWidget {
  final List<dynamic> items;
  final String selected;
  final String autoTag;
  final bool collapsed;
  final String countLabel;
  final num? headDelay;
  final String exitName;
  final int hiddenCount;
  final bool expandedHidden;
  final VoidCallback onToggle;
  final ValueChanged<String> onSelect;
  final VoidCallback onToggleHidden;
  // 测速进度（快照 testDone/testTotal）：测速中且总数>200 才显。
  final bool testing;
  final int testDone;
  final int testTotal;

  const NodeMenuCard({
    super.key,
    required this.items,
    required this.selected,
    required this.autoTag,
    required this.collapsed,
    required this.countLabel,
    required this.headDelay,
    required this.exitName,
    required this.hiddenCount,
    required this.expandedHidden,
    required this.onToggle,
    required this.onSelect,
    required this.onToggleHidden,
    this.testing = false,
    this.testDone = 0,
    this.testTotal = 0,
  });

  @override
  State<NodeMenuCard> createState() => _NodeMenuCardState();
}

class _NodeMenuCardState extends State<NodeMenuCard> {
  final _scroll = ScrollController();
  // 最近一次构建算出的每行高度（含 1px 分隔线），定位用前缀和。
  List<double> _extents = const [];
  // 点按本行选中时不定位（行就在眼前，跳走反而找不到）。
  String? _suppressLocate;
  bool _initialLocated = false;

  @override
  void dispose() {
    _scroll.dispose();
    super.dispose();
  }

  @override
  void didUpdateWidget(NodeMenuCard old) {
    super.didUpdateWidget(old);
    final expandedNow = old.collapsed && !widget.collapsed;
    final selectedChanged =
        old.selected != widget.selected && widget.selected != _suppressLocate;
    final hiddenToggled = old.expandedHidden != widget.expandedHidden;
    if (!widget.collapsed &&
        (expandedNow || selectedChanged || hiddenToggled)) {
      _scheduleLocate();
    }
    if (widget.selected == _suppressLocate && old.selected != widget.selected) {
      _suppressLocate = null;
    }
  }

  void _scheduleLocate() {
    WidgetsBinding.instance.addPostFrameCallback((_) {
      if (!mounted || widget.collapsed || !_scroll.hasClients) return;
      final idx = widget.items.indexWhere(
        (e) => '${(e as Map)['tag']}' == widget.selected,
      );
      if (idx < 0 || idx >= _extents.length) return;
      var offset = 0.0;
      for (var i = 0; i < idx; i++) {
        offset += _extents[i];
      }
      // 留一行上文，选中行不在窗口最顶贴边。
      offset -= _extents[idx];
      final max = _scroll.position.maxScrollExtent;
      _scroll.jumpTo(offset.clamp(0.0, max < 0 ? 0.0 : max).toDouble());
    });
  }

  List<dynamic>? _shortItems;
  Map<String, String> _shortByTag = const {};

  String _name(Map im) {
    final tag = '${im['tag']}';
    if (tag == widget.autoTag) return t('autoSelect');
    if (im['type'] == 'direct') return 'DIRECT';
    if (!identical(_shortItems, widget.items)) {
      _shortItems = widget.items;
      final tags = [for (final e in widget.items) '${(e as Map)['tag']}'];
      final shorts = shortNodeNames(tags);
      _shortByTag = {for (var i = 0; i < tags.length; i++) tags[i]: shorts[i]};
    }
    return _shortByTag[tag] ?? shortNodeName(tag);
  }

  String _subtitle(Map im) {
    final tag = '${im['tag']}';
    if (tag == widget.autoTag) {
      final cur = '${im['current'] ?? ''}';
      return cur.isEmpty ? 'URLTest' : shortNodeName(cur);
    }
    if (im['type'] == 'direct') return t('directLabel');
    final type = '${im['type'] ?? ''}';
    return _isProtocolType(type) ? type.toUpperCase() : '';
  }

  /// 名称估算行数：按可用宽与字宽估算（CJK 全宽、拉丁约
  /// 0.55em），1~3 行；行高据此定死，文字不下半截断。
  int _nameLines(Map im, double availW, double factor) {
    final name = _name(im);
    var em = 0.0;
    for (final r in name.runes) {
      em += r > 0x2e80 ? 1.0 : (r == 0x20 ? 0.35 : 0.55);
    }
    final capEm = availW / (14.5 * factor);
    if (capEm <= 0) return 1;
    return (em / capEm).ceil().clamp(1, 3).toInt();
  }

  double _extentFor(Map im, double width, double factor) {
    final sub = _subtitle(im);
    // 勾位 22 + 间距 8 + 延迟预留 64 + 副标题实际宽（上限 120）
    final subW = sub.isEmpty
        ? 0.0
        : math.min(120.0, sub.length * 6.2 * factor + 6);
    final availW = math.max(60.0, width - 22 - 8 - 64 - subW);
    final lines = _nameLines(im, availW, factor);
    final textH = 14.5 * 1.3 * factor * lines;
    // 上下 padding 各 10、最小 48（随字号放大），+1 分隔线。
    return math.max(48.0, textH + 20) + 1;
  }

  Widget _nodeRow(BuildContext context, Map im, int lines) {
    final cs = Theme.of(context).colorScheme;
    final tag = '${im['tag']}';
    final sel = tag == widget.selected;
    final delay = displayDelay(im);
    final sub = _subtitle(im);
    return InkWell(
      key: ValueKey('node-row-$tag'),
      onTap: () {
        _suppressLocate = tag;
        widget.onSelect(tag);
      },
      borderRadius: BorderRadius.circular(_rChip),
      splashColor: cs.primary.withValues(alpha: 0.08),
      highlightColor: Colors.transparent,
      child: Container(
        decoration: BoxDecoration(
          color: sel
              ? cs.primaryContainer.withValues(alpha: 0.75)
              : Colors.transparent,
          borderRadius: BorderRadius.circular(_rChip),
        ),
        padding: const EdgeInsets.symmetric(horizontal: 2, vertical: 10),
        child: Row(
          crossAxisAlignment: CrossAxisAlignment.center,
          children: [
            SizedBox(
              width: 18,
              child: sel
                  ? _optIcon(Icons.check, size: _iconRow, color: cs.primary)
                  : null,
            ),
            const SizedBox(width: 2),
            Expanded(
              child: Row(
                crossAxisAlignment: CrossAxisAlignment.baseline,
                textBaseline: TextBaseline.alphabetic,
                children: [
                  Expanded(
                    child: Text(
                      _name(im),
                      maxLines: lines,
                      overflow: TextOverflow.ellipsis,
                      style: TextStyle(
                        fontSize: 14.5,
                        height: 1.3,
                        fontWeight: sel ? FontWeight.w600 : FontWeight.w500,
                        color: sel ? cs.primary : cs.onSurface,
                      ),
                    ),
                  ),
                  if (sub.isNotEmpty) ...[
                    const SizedBox(width: 6),
                    ConstrainedBox(
                      constraints: const BoxConstraints(maxWidth: 120),
                      child: Text(
                        sub,
                        maxLines: lines,
                        overflow: TextOverflow.ellipsis,
                        style: TextStyle(
                          fontSize: 11,
                          height: 1.3,
                          color: cs.onSurfaceVariant,
                        ),
                      ),
                    ),
                  ],
                ],
              ),
            ),
            const SizedBox(width: 8),
            Text(
              _delayLabel(delay),
              maxLines: 1,
              softWrap: false,
              style: TextStyle(
                fontSize: 13,
                height: 1.3,
                fontWeight: FontWeight.w500,
                color: _delayColor(context, delay),
              ),
            ),
          ],
        ),
      ),
    );
  }

  @override
  Widget build(BuildContext context) {
    final cs = Theme.of(context).colorScheme;
    final showProgress = widget.testing && widget.testTotal > 200;
    final children = <Widget>[
      InkWell(
        key: const ValueKey('node-menu-header'),
        onTap: widget.onToggle,
        borderRadius: BorderRadius.circular(_rInner),
        splashColor: cs.primary.withValues(alpha: 0.08),
        highlightColor: Colors.transparent,
        child: Padding(
          padding: const EdgeInsets.symmetric(vertical: 4),
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              Row(
                children: [
                  _optIcon(
                    widget.collapsed ? Icons.expand_more : Icons.expand_less,
                    size: 20,
                    color: cs.onSurfaceVariant,
                  ),
                  const SizedBox(width: 6),
                  Text(
                    t('nodeSelect'),
                    key: const ValueKey('node-menu-title'),
                    maxLines: 1,
                    softWrap: false,
                    style: const TextStyle(
                      fontSize: 16,
                      height: 1.3,
                      fontWeight: FontWeight.w600,
                    ),
                  ),
                  const SizedBox(width: 8),
                  Container(
                    padding: const EdgeInsets.symmetric(
                      horizontal: 7,
                      vertical: 2,
                    ),
                    decoration: BoxDecoration(
                      color: cs.surfaceContainerHighest,
                      borderRadius: BorderRadius.circular(999),
                    ),
                    child: Text(
                      widget.countLabel,
                      maxLines: 1,
                      softWrap: false,
                      style: TextStyle(
                        fontSize: 11,
                        height: 1.2,
                        fontWeight: FontWeight.w600,
                        color: cs.onSurfaceVariant,
                      ),
                    ),
                  ),
                  if (showProgress) ...[
                    const SizedBox(width: 6),
                    Flexible(
                      child: Container(
                        key: const ValueKey('node-menu-test-progress'),
                        padding: const EdgeInsets.symmetric(
                          horizontal: 7,
                          vertical: 2,
                        ),
                        decoration: BoxDecoration(
                          color: cs.primaryContainer,
                          borderRadius: BorderRadius.circular(999),
                        ),
                        child: Text(
                          t('testProgress')
                              .replaceAll('{done}', '${widget.testDone}')
                              .replaceAll('{total}', '${widget.testTotal}'),
                          maxLines: 1,
                          overflow: TextOverflow.ellipsis,
                          style: TextStyle(
                            fontSize: 11,
                            height: 1.2,
                            fontWeight: FontWeight.w600,
                            color: cs.onPrimaryContainer,
                          ),
                        ),
                      ),
                    ),
                  ],
                ],
              ),
              if (widget.exitName.isNotEmpty)
                Padding(
                  padding: const EdgeInsets.only(left: 26, top: 2),
                  child: Row(
                    children: [
                      Expanded(
                        child: Text(
                          shortNodeName(widget.exitName),
                          style: TextStyle(
                            fontSize: 12.5,
                            height: 1.3,
                            color: cs.onSurfaceVariant,
                          ),
                        ),
                      ),
                      const SizedBox(width: 8),
                      Text(
                        _delayLabel(widget.headDelay),
                        maxLines: 1,
                        softWrap: false,
                        style: TextStyle(
                          fontSize: 13,
                          height: 1.3,
                          fontWeight: FontWeight.w500,
                          color: _delayColor(context, widget.headDelay),
                        ),
                      ),
                    ],
                  ),
                ),
            ],
          ),
        ),
      ),
    ];
    if (!widget.collapsed) {
      children.add(const SizedBox(height: 6));
      children.add(
        LayoutBuilder(
          builder: (context, constraints) {
            final factor = MediaQuery.textScalerOf(context).scale(14.5) / 14.5;
            final width = constraints.maxWidth;
            final extents = [
              for (final e in widget.items) _extentFor(e as Map, width, factor),
            ];
            _extents = extents;
            var totalH = 0.0;
            for (final e in extents) {
              totalH += e;
            }
            // 窗口高：内容高与 420 取小，少节点不留空窗。
            final windowH = math.min(totalH, 420.0);
            return SizedBox(
              height: windowH,
              child: ListView.builder(
                key: const ValueKey('node-menu-list'),
                controller: _scroll,
                padding: EdgeInsets.zero,
                scrollCacheExtent: const ScrollCacheExtent.pixels(100),
                itemCount: widget.items.length,
                itemExtentBuilder: (i, _) => extents[i],
                itemBuilder: (context, i) {
                  final im = widget.items[i] as Map;
                  final sub = _subtitle(im);
                  final subW = sub.isEmpty
                      ? 0.0
                      : math.min(120.0, sub.length * 6.2 * factor + 6);
                  final lines = _nameLines(
                    im,
                    math.max(60.0, width - 22 - 8 - 64 - subW),
                    factor,
                  );
                  return Column(
                    children: [
                      if (i > 0)
                        Padding(
                          padding: const EdgeInsets.only(left: 22),
                          child: Divider(
                            height: 1,
                            thickness: 0.6,
                            color: cs.outlineVariant.withValues(alpha: 0.5),
                          ),
                        )
                      else
                        const SizedBox(height: 1),
                      Expanded(child: _nodeRow(context, im, lines)),
                    ],
                  );
                },
              ),
            );
          },
        ),
      );
      if (widget.hiddenCount > 0) {
        children.add(const SizedBox(height: 6));
        children.add(
          InkWell(
            key: const ValueKey('node-menu-hidden'),
            onTap: widget.onToggleHidden,
            borderRadius: BorderRadius.circular(_rChip),
            child: ConstrainedBox(
              constraints: const BoxConstraints(minHeight: 42),
              child: Row(
                children: [
                  const SizedBox(width: 26),
                  Expanded(
                    child: Text(
                      t('hiddenTimeout')
                          .replaceAll('{n}', '${widget.hiddenCount}'),
                      style: TextStyle(
                        fontSize: 13,
                        height: 1.3,
                        color: cs.onSurfaceVariant,
                      ),
                    ),
                  ),
                  _optIcon(
                    widget.expandedHidden
                        ? Icons.expand_less
                        : Icons.expand_more,
                    size: 20,
                    color: cs.onSurfaceVariant,
                  ),
                ],
              ),
            ),
          ),
        );
      }
    }
    if (!_initialLocated && !widget.collapsed) {
      _initialLocated = true;
      _scheduleLocate();
    }
    return Card(
      child: Padding(
        padding: const EdgeInsets.fromLTRB(_s16, _s10, _s16, _s16),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.stretch,
          children: children,
        ),
      ),
    );
  }
}

String _kindLabel(String kind) => switch (kind) {
  'urltest' => 'URLTest',
  'fallback' => 'Fallback',
  'relay' => 'Relay',
  _ => 'Selector',
};

String _displayName(Map im) {
  final tag = '${im['tag']}';
  if (im['type'] == 'direct' || tag.toLowerCase() == 'direct') {
    return 'DIRECT';
  }
  return shortNodeName(tag);
}

String _memberSubtitle(Map im) {
  final type = '${im['type'] ?? ''}';
  if (type == 'direct') return t('directLabel');
  if (const {'selector', 'urltest', 'fallback', 'relay'}.contains(type)) {
    final cur = '${im['current'] ?? ''}';
    return cur.isEmpty ? _kindLabel(type) : shortNodeName(cur);
  }
  return _isProtocolType(type) ? type.toUpperCase() : '';
}

/// 成员行（底部窗口内）：左勾、完整名不截断、协议小字、
/// 右延迟，选中整行染色。首页组列表不再内嵌成员。
/// 长按节点菜单（v0.46）：收藏置顶/取消收藏一项，带星标，
/// 点按即生效关闭；自动选择/DIRECT 不给菜单（调用处传 null）。
/// 节点详情子页面（底部窗）：备注只在这里显示/编辑，
/// 卡片列表不显示，空备注不占位。
void _nodeDetailSheet(BuildContext context, Map im, String remark) {
  final controller = TextEditingController(text: remark);
  _showProwlSheet<void>(
    context: context,
    showDragHandle: true,
    builder: (ctx) {
      final cs = Theme.of(ctx).colorScheme;
      return SafeArea(
        child: Padding(
          padding: const EdgeInsets.fromLTRB(_s16, 0, _s16, _s16),
          child: Column(
            mainAxisSize: MainAxisSize.min,
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              Text(
                t('nodeDetail'),
                style: const TextStyle(
                  fontSize: 18,
                  height: 1.3,
                  fontWeight: FontWeight.w700,
                ),
              ),
              const SizedBox(height: 8),
              Text(
                '${im['tag']}',
                style: TextStyle(
                  fontSize: 14,
                  height: 1.35,
                  color: cs.onSurfaceVariant,
                ),
              ),
              const SizedBox(height: 16),
              _appleFormCard(ctx, [
                _appleFieldRow(
                  ctx,
                  label: t('nodeRemark'),
                  controller: controller,
                  maxLines: 3,
                  hint: t('nodeRemarkHint'),
                ),
              ]),
              const SizedBox(height: 12),
              Align(
                alignment: Alignment.centerRight,
                child: FilledButton(
                  onPressed: () async {
                    await _call('setNodeRemark', {
                      'tag': '${im['tag']}',
                      'remark': controller.text,
                    });
                    await _refresh();
                    if (ctx.mounted) Navigator.pop(ctx);
                  },
                  child: Text(t('done')),
                ),
              ),
            ],
          ),
        ),
      );
    },
  );
}

void _favoriteMenu(
  BuildContext context,
  Map im,
  bool favorite,
  VoidCallback onToggle, {
  String remark = '',
  VoidCallback? onRemark,
}) {
  _showProwlSheet<void>(
    context: context,
    showDragHandle: true,
    builder: (ctx) {
      final cs = Theme.of(ctx).colorScheme;
      return SafeArea(
        child: Padding(
          padding: const EdgeInsets.fromLTRB(_s16, 0, _s16, _s16),
          child: Column(
            mainAxisSize: MainAxisSize.min,
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              Text(
                // 长按菜单是核对处，显示完整原名
                '${im['tag']}',
                style: const TextStyle(
                  fontSize: 16,
                  height: 1.3,
                  fontWeight: FontWeight.w600,
                ),
              ),
              const SizedBox(height: 8),
              if (onRemark != null)
                InkWell(
                  key: const ValueKey('node-detail'),
                  onTap: () {
                    Navigator.pop(ctx);
                    onRemark();
                  },
                  borderRadius: BorderRadius.circular(_rChip),
                  child: ConstrainedBox(
                    constraints: const BoxConstraints(minHeight: 48),
                    child: Row(
                      children: [
                        _optIcon(
                          Icons.sticky_note_2_outlined,
                          size: _iconAction,
                          color: cs.primary,
                        ),
                        const SizedBox(width: 12),
                        Text(
                          t('nodeDetail'),
                          style: const TextStyle(fontSize: 15, height: 1.3),
                        ),
                      ],
                    ),
                  ),
                ),
              InkWell(
                key: const ValueKey('favorite-toggle'),
                onTap: () {
                  Navigator.pop(ctx);
                  onToggle();
                },
                borderRadius: BorderRadius.circular(_rChip),
                child: ConstrainedBox(
                  constraints: const BoxConstraints(minHeight: 48),
                  child: Row(
                    children: [
                      _optIcon(
                        favorite ? Icons.star : Icons.star_border,
                        size: _iconAction,
                        color: cs.primary,
                      ),
                      const SizedBox(width: 12),
                      Text(
                        favorite ? t('unfavorite') : t('favoritePin'),
                        style: const TextStyle(fontSize: 15, height: 1.3),
                      ),
                    ],
                  ),
                ),
              ),
            ],
          ),
        ),
      );
    },
  );
}

Widget _memberRow(
  BuildContext context,
  String groupTag,
  Map im,
  String selected,
  void Function(String group, String tag) onSelect, {
  bool favorite = false,
  VoidCallback? onToggleFavorite,
  String? displayName,
  String remark = '',
  VoidCallback? onRemark,
}) {
  final cs = Theme.of(context).colorScheme;
  final tag = '${im['tag']}';
  final sel = tag == selected;
  final delay = im['delay'] as num?;
  final sub = _memberSubtitle(im);
  return InkWell(
    key: ValueKey('member-row-$groupTag-$tag'),
    onTap: () => onSelect(groupTag, tag),
    onLongPress: onToggleFavorite == null
        ? null
        : () => _favoriteMenu(
            context,
            im,
            favorite,
            onToggleFavorite,
            remark: remark,
            onRemark: onRemark,
          ),
    borderRadius: BorderRadius.circular(_rChip),
    splashColor: cs.primary.withValues(alpha: 0.08),
    highlightColor: Colors.transparent,
    child: AnimatedContainer(
      duration: ProwlMotion.of(context, ProwlMotion.fast),
      curve: ProwlMotion.emphasized,
      decoration: BoxDecoration(
        color: sel
            ? cs.primaryContainer.withValues(alpha: 0.75)
            : Colors.transparent,
        borderRadius: BorderRadius.circular(_rChip),
      ),
      constraints: const BoxConstraints(minHeight: 48),
      padding: const EdgeInsets.symmetric(horizontal: 2, vertical: 10),
      child: Row(
        children: [
          SizedBox(
            width: 18,
            child: AnimatedSwitcher(
              // 只留新子，旧新同栈叠加会重影
              layoutBuilder: (current, previous) =>
                  current ?? const SizedBox.shrink(),
              duration: ProwlMotion.of(context, ProwlMotion.fast),
              switchInCurve: ProwlMotion.spring,
              switchOutCurve: ProwlMotion.emphasizedAccelerate,
              transitionBuilder: (child, anim) => FadeTransition(
                opacity: anim,
                child: ScaleTransition(scale: anim, child: child),
              ),
              child: sel
                  ? _optIcon(
                      Icons.check,
                      key: const ValueKey('member-check'),
                      size: _iconRow,
                      color: cs.primary,
                    )
                  : const SizedBox.shrink(key: ValueKey('member-none')),
            ),
          ),
          const SizedBox(width: 2),
          Expanded(
            child: Row(
              crossAxisAlignment: CrossAxisAlignment.baseline,
              textBaseline: TextBaseline.alphabetic,
              children: [
                Expanded(
                  child: Text(
                    displayName ?? _displayName(im),
                    style: TextStyle(
                      fontSize: 14.5,
                      height: 1.3,
                      fontWeight: sel ? FontWeight.w600 : FontWeight.w500,
                      color: sel ? cs.primary : cs.onSurface,
                    ),
                  ),
                ),
                if (sub.isNotEmpty) ...[
                  const SizedBox(width: 6),
                  ConstrainedBox(
                    constraints: const BoxConstraints(maxWidth: 130),
                    child: Text(
                      sub,
                      style: TextStyle(
                        fontSize: 11,
                        height: 1.3,
                        color: cs.onSurfaceVariant,
                      ),
                    ),
                  ),
                ],
              ],
            ),
          ),
          if (favorite) ...[
            const SizedBox(width: 6),
            _optIcon(Icons.star, size: 15, color: cs.primary),
          ],
          const SizedBox(width: 8),
          AnimatedDefaultTextStyle(
            duration: ProwlMotion.of(context, ProwlMotion.fast),
            curve: ProwlMotion.emphasized,
            style: TextStyle(
              fontSize: 13,
              height: 1.3,
              fontWeight: FontWeight.w500,
              color: _delayColor(context, delay),
            ),
            child: Text(_delayLabel(delay), maxLines: 1, softWrap: false),
          ),
        ],
      ),
    ),
  );
}

int _groupsCacheSig = 0;
({
  List<dynamic> groups,
  Map<String, int> hiddenCounts,
  Map<String, List<dynamic>> hiddenItems,
  bool delayAnomaly,
})?
_groupsCache;

/// 显示分组计算（首页组列表与底部窗口共用同一份）：去重、
/// 隐藏超时（选中永不隐藏）、按延迟排序、测速异常不隐藏。
/// 每秒快照大多只变速度，签名没变直接复用上次结果，
/// 不每秒重算去重排序拖滚动。
({
  List<dynamic> groups,
  Map<String, int> hiddenCounts,
  Map<String, List<dynamic>> hiddenItems,
  bool delayAnomaly,
})
displayGroupsOf(Snap snap) {
  final rawGroups = snap.list('groups');
  final favorites = [for (final e in snap.list('favoriteNodes')) '$e'];
  var sig = Object.hash(
    snap.boolOr('hideTimeout', true),
    snap.boolOr('sortByDelay', true),
    snap.boolean('delayAnomaly'),
    Object.hashAll(favorites),
  );
  for (final g in rawGroups) {
    final gm = g as Map;
    sig = Object.hash(
      sig,
      '${gm['tag']}',
      '${gm['kind'] ?? gm['type'] ?? ''}',
      '${gm['selected'] ?? ''}',
      gm['delay'],
    );
    for (final item in ((gm['items'] as List? ?? const []))) {
      final im = item as Map;
      sig = Object.hash(
        sig,
        '${im['tag']}',
        '${im['type'] ?? ''}',
        im['delay'],
        '${im['current'] ?? ''}',
      );
    }
  }
  final cached = _groupsCache;
  if (cached != null && sig == _groupsCacheSig) return cached;
  var delayAnomaly = snap.boolean('delayAnomaly');
  if (!delayAnomaly) {
    var tested = 0, timedOut = 0;
    final seenTags = <String>{};
    for (final g in rawGroups) {
      for (final item in ((g as Map)['items'] as List? ?? const [])) {
        final im = item as Map;
        if (!seenTags.add('${im['tag']}')) continue;
        if (!_isProtocolType('${im['type'] ?? ''}')) continue;
        final d = im['delay'] as num?;
        if (d == null || d == -2) continue;
        tested++;
        if (d == -1 || d == -3) timedOut++;
      }
    }
    // 全军覆没才异常；有真值时隐藏超时照常生效（初始化缓存同理）
    delayAnomaly = tested >= 4 && timedOut == tested;
  }
  final hideTimeout = snap.boolOr('hideTimeout', true) && !delayAnomaly;
  final hiddenCounts = <String, int>{};
  final hiddenItems = <String, List<dynamic>>{};
  final displayGroups = <dynamic>[];
  for (final g in rawGroups) {
    final gm = Map<String, dynamic>.from(g as Map);
    final selected = '${gm['selected'] ?? ''}';
    final allItems = dedupeMenuItems((gm['items'] as List? ?? const []));
    bool isHiddenTimeout(Object? item) {
      final im = item as Map;
      return hideTimeout &&
          !favorites.contains('${im['tag']}') &&
          '${im['tag']}' != selected &&
          _isProtocolType('${im['type'] ?? ''}') &&
          ((im['delay'] as num?) == -1 || (im['delay'] as num?) == -3);
    }

    final hidden = allItems.where(isHiddenTimeout).toList();
    hiddenCounts['${gm['tag']}'] = hidden.length;
    hiddenItems['${gm['tag']}'] = hidden;
    var visible = allItems.where((i) => !isHiddenTimeout(i)).toList();
    visible = pinFavorites(
      orderMenuItems(visible, snap.boolOr('sortByDelay', true)),
      favorites,
    );
    gm['items'] = visible;
    gm['total'] = allItems.length;
    displayGroups.add(gm);
  }
  final result = (
    groups: displayGroups,
    hiddenCounts: hiddenCounts,
    hiddenItems: hiddenItems,
    delayAnomaly: delayAnomaly,
  );
  _groupsCacheSig = sig;
  _groupsCache = result;
  return result;
}

/// 首页分组列表（v0.41 化繁为简）：组行只留组名+当前节点+
/// 延迟+进入箭头，点组打开底部窗口看全部节点（类型与
/// 可见总数在窗口顶部），首页不再被成员撑长。组名未知
/// 也原样显示，长名完整换行。
class GroupListCard extends StatelessWidget {
  final List<dynamic> groups;
  final Map<String, int> hiddenCounts;
  final ValueChanged<String> onOpenGroup;

  const GroupListCard({
    super.key,
    required this.groups,
    required this.hiddenCounts,
    required this.onOpenGroup,
  });

  Widget _groupRow(BuildContext context, Map gm) {
    final cs = Theme.of(context).colorScheme;
    final tag = '${gm['tag']}';
    final selected = resolveDisplayNode('${gm['selected'] ?? ''}', groups);
    final delay = gm['delay'] as num?;
    // 化繁为简（v0.41，Jamie：表格不好看）：去掉首字块，
    // 只留组名+当前节点，右侧只留延迟+箭头；类型与可见
    // 总数在底部窗口顶部已有，不在行里堆三层。
    return InkWell(
      key: ValueKey('group-row-$tag'),
      onTap: () => onOpenGroup(tag),
      borderRadius: BorderRadius.circular(_rInner),
      splashColor: cs.primary.withValues(alpha: 0.08),
      highlightColor: Colors.transparent,
      child: Padding(
        padding: const EdgeInsets.symmetric(vertical: 13),
        child: Row(
          crossAxisAlignment: CrossAxisAlignment.center,
          children: [
            Expanded(
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  Text(
                    tag,
                    key: ValueKey('group-title-$tag'),
                    maxLines: 1,
                    overflow: TextOverflow.ellipsis,
                    style: const TextStyle(
                      fontSize: 15.5,
                      height: 1.3,
                      fontWeight: FontWeight.w600,
                    ),
                  ),
                  if (selected.isNotEmpty) ...[
                    const SizedBox(height: 2),
                    Text(
                      selected.toLowerCase() == 'direct'
                          ? 'DIRECT'
                          : shortNodeName(selected),
                      maxLines: 1,
                      overflow: TextOverflow.ellipsis,
                      style: TextStyle(
                        fontSize: 12.5,
                        height: 1.3,
                        color: cs.onSurfaceVariant,
                      ),
                    ),
                  ],
                ],
              ),
            ),
            const SizedBox(width: 12),
            AnimatedDefaultTextStyle(
              duration: ProwlMotion.of(context, ProwlMotion.fast),
              curve: ProwlMotion.emphasized,
              style: TextStyle(
                fontSize: 13,
                height: 1.3,
                fontWeight: FontWeight.w500,
                fontFeatures: const [FontFeature.tabularFigures()],
                color: _delayColor(context, delay),
              ),
              child: Text(_delayLabel(delay), maxLines: 1, softWrap: false),
            ),
            const SizedBox(width: 8),
            guideArrow(context),
          ],
        ),
      ),
    );
  }

  @override
  Widget build(BuildContext context) {
    final cs = Theme.of(context).colorScheme;
    return Card(
      child: Padding(
        padding: const EdgeInsets.fromLTRB(_s16, 2, _s16, 2),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.stretch,
          children: [
            for (var i = 0; i < groups.length; i++) ...[
              if (i > 0)
                Divider(
                  height: 1,
                  thickness: 0.6,
                  color: cs.outlineVariant.withValues(alpha: 0.5),
                ),
              _groupRow(context, groups[i] as Map),
            ],
          ],
        ),
      ),
    );
  }
}

/// 分组底部窗口（v0.40，Lumen 元数据窗口同款逻辑）：抓手+
/// 圆角大窗口，约八成高可上拉，拖抓手/标题跟手，下拉或
/// 点空白关闭；成员单列独立滚动。顶部组名+类型+当前选择，
/// 右上只留搜索与延迟排序；测速实时自动，隐藏超时归设置开关。
/// 可收藏：真节点与嵌套组；自动选择/DIRECT 不收藏。
bool _canFavorite(Map im) =>
    '${im['tag']}' != '自动选择' &&
    im['type'] != 'urltest' &&
    im['type'] != 'direct' &&
    im['type'] != 'block' &&
    im['type'] != 'dns';

class GroupSheet extends StatefulWidget {
  final Snap snap;
  final String groupTag;
  final void Function(String group, String tag) onSelect;
  final VoidCallback onToggleSort;
  final VoidCallback onToggleHide;
  final ValueChanged<String> onToggleFavorite;

  const GroupSheet({
    super.key,
    required this.snap,
    required this.groupTag,
    required this.onSelect,
    required this.onToggleSort,
    required this.onToggleHide,
    required this.onToggleFavorite,
  });

  @override
  State<GroupSheet> createState() => _GroupSheetState();
}

class _GroupSheetState extends State<GroupSheet> {
  final _scroll = ScrollController();
  bool _timeoutOpen = false;
  String? _optimistic;
  // 首开定位选中行一次，之后滚动/快照更新不跳。
  bool _located = false;
  bool _searchOpen = false;
  String _query = '';
  final _searchCtl = TextEditingController();

  @override
  void dispose() {
    _scroll.dispose();
    _searchCtl.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final cs = Theme.of(context).colorScheme;
    final snap = widget.snap;
    final data = displayGroupsOf(snap);
    Map? gm;
    for (final g in data.groups) {
      if ('${(g as Map)['tag']}' == widget.groupTag) gm = g;
    }
    if (gm == null) {
      return const SizedBox(height: 200);
    }
    final snapSelected = '${gm['selected'] ?? ''}';
    if (_optimistic == snapSelected) _optimistic = null;
    final selected = _optimistic ?? snapSelected;
    final rawItems = (gm['items'] as List? ?? const []);
    final q = _query.trim().toLowerCase();
    final items = q.isEmpty
        ? rawItems
        : rawItems.where((e) {
            final m = e as Map;
            return '${m['tag']}'.toLowerCase().contains(q) ||
                '${m['type'] ?? ''}'.toLowerCase().contains(q) ||
                shortNodeName('${m['tag']}').toLowerCase().contains(q);
          }).toList();
    final total = gm['total'] as int? ?? items.length;
    final rawHidden = data.hiddenItems[widget.groupTag] ?? const [];
    final hiddenItems = q.isEmpty
        ? rawHidden
        : rawHidden.where((e) {
            final m = e as Map;
            return '${m['tag']}'.toLowerCase().contains(q) ||
                '${m['type'] ?? ''}'.toLowerCase().contains(q) ||
                shortNodeName('${m['tag']}').toLowerCase().contains(q);
          }).toList();
    final hiddenCount = hiddenItems.length;
    final sortOn = snap.boolOr('sortByDelay', true);
    // 固定八成高壳：内容多少/
    // 搜索展开都不跳高；点空白遮罩返回，键盘靠列表 inset 让位。
    return _ProwlSheetShell(
      shellKey: const ValueKey('group-sheet-fixed'),
      builder: (context, dragArea) => Column(
        children: [
          dragArea(
            _sheetHeader(
              context,
              title: widget.groupTag,
              titleKey: const ValueKey('sheet-title'),
              subtitle:
                  '${resolveDisplayNode(selected, data.groups).toLowerCase() == 'direct' ? 'DIRECT' : shortNodeName(resolveDisplayNode(selected, data.groups))}'
                  ' · ${items.length}/$total'
                  '${testProgressLabel(snap) == null ? '' : ' · ${testProgressLabel(snap)}'}',
              actions: [
                IconButton(
                  key: const ValueKey('sheet-search'),
                  tooltip: t('search'),
                  onPressed: () => setState(() {
                    _searchOpen = !_searchOpen;
                    if (!_searchOpen) {
                      _query = '';
                      _searchCtl.clear();
                    }
                  }),
                  icon: _optIcon(
                    Icons.search,
                    size: 20,
                    color: _searchOpen ? cs.primary : cs.onSurfaceVariant,
                  ),
                  style: IconButton.styleFrom(
                    minimumSize: const Size(36, 36),
                    padding: EdgeInsets.zero,
                    tapTargetSize: MaterialTapTargetSize.shrinkWrap,
                  ),
                ),
                IconButton(
                  key: const ValueKey('sheet-sort'),
                  tooltip: t('sortByDelay'),
                  onPressed: widget.onToggleSort,
                  icon: _optIcon(
                    Icons.swap_vert,
                    size: 20,
                    color: sortOn ? cs.primary : cs.onSurfaceVariant,
                  ),
                  color: sortOn ? cs.primary : cs.onSurfaceVariant,
                  style: IconButton.styleFrom(
                    minimumSize: const Size(36, 36),
                    padding: EdgeInsets.zero,
                    tapTargetSize: MaterialTapTargetSize.shrinkWrap,
                  ),
                ),
                IconButton(
                  key: const ValueKey('sheet-hide'),
                  tooltip: t('hideTimeout'),
                  onPressed: widget.onToggleHide,
                  icon: _optIcon(
                    snap.boolOr('hideTimeout', true)
                        ? Icons.visibility_off_outlined
                        : Icons.visibility_outlined,
                    size: 20,
                    color: cs.onSurfaceVariant.withValues(alpha: 0.55),
                  ),
                  style: IconButton.styleFrom(
                    minimumSize: const Size(36, 36),
                    padding: EdgeInsets.zero,
                    tapTargetSize: MaterialTapTargetSize.shrinkWrap,
                  ),
                ),
              ],
              below: _searchOpen
                  ? Padding(
                      padding: const EdgeInsets.fromLTRB(_s16, 0, _s16, 10),
                      child: TextField(
                        key: const ValueKey('sheet-search-field'),
                        controller: _searchCtl,
                        autofocus: true,
                        onChanged: (v) => setState(() => _query = v),
                        decoration: InputDecoration(
                          hintText: t('search'),
                          prefixIcon: _optIcon(
                            Icons.search,
                            size: 20,
                            color: cs.onSurfaceVariant,
                          ),
                          suffixIcon: _query.isEmpty
                              ? null
                              : IconButton(
                                  key: const ValueKey('sheet-search-clear'),
                                  onPressed: () => setState(() {
                                    _query = '';
                                    _searchCtl.clear();
                                  }),
                                  icon: _optIcon(
                                    Icons.close,
                                    size: 20,
                                    color: cs.onSurfaceVariant,
                                  ),
                                ),
                          filled: true,
                          fillColor: cs.surfaceContainerHighest.withValues(
                            alpha: 0.55,
                          ),
                          border: OutlineInputBorder(
                            borderRadius: BorderRadius.circular(20),
                            borderSide: BorderSide.none,
                          ),
                          contentPadding: const EdgeInsets.symmetric(
                            vertical: 10,
                          ),
                        ),
                      ),
                    )
                  : null,
              dividerOverlay: _testProgressBar(context, snap),
            ),
          ),
          Expanded(
            child: Builder(
              builder: (context) {
                if (!_located && items.isNotEmpty) {
                  _located = true;
                  final selIdx = items.indexWhere(
                    (e) => '${(e as Map)['tag']}' == selected,
                  );
                  if (selIdx > 0) {
                    WidgetsBinding.instance.addPostFrameCallback((_) {
                      if (!mounted || !_scroll.hasClients) {
                        return;
                      }
                      final factor =
                          MediaQuery.textScalerOf(context).scale(14.5) / 14.5;
                      // 行高估算：minHeight48 随字号放大 + 分隔线 1，
                      // 长名多行时近似定位，选中行落在窗口内。
                      final est = math.max(48.0, 14.5 * 1.3 * factor + 20) + 1;
                      final target = (selIdx - 1) * est;
                      final max = _scroll.position.maxScrollExtent;
                      _scroll.jumpTo(
                        target.clamp(0.0, max < 0 ? 0.0 : max).toDouble(),
                      );
                    });
                  }
                }
                final shortNames = shortNodeNames([
                  for (final e in items) '${(e as Map)['tag']}',
                ]);
                return ListView.builder(
                  controller: _scroll,
                  physics: const AlwaysScrollableScrollPhysics(),
                  scrollCacheExtent: const ScrollCacheExtent.pixels(100),
                  padding: EdgeInsets.fromLTRB(
                    _s16,
                    6,
                    _s16,
                    MediaQuery.paddingOf(context).bottom +
                        MediaQuery.viewInsetsOf(context).bottom +
                        16,
                  ),
                  itemCount: items.length + (hiddenCount > 0 ? 1 : 0),
                  itemBuilder: (context, i) {
                    final idx = i;
                    if (idx >= items.length) {
                      // 超时分类卡：一行干净，展开卡内全是超时节点。
                      return Padding(
                        padding: const EdgeInsets.only(top: 12),
                        child: Container(
                          decoration: BoxDecoration(
                            color: cs.surfaceContainerHighest.withValues(
                              alpha: 0.45,
                            ),
                            borderRadius: BorderRadius.circular(_rInner),
                          ),
                          child: Column(
                            children: [
                              InkWell(
                                key: const ValueKey('sheet-hidden'),
                                onTap: () => setState(
                                  () => _timeoutOpen = !_timeoutOpen,
                                ),
                                borderRadius: BorderRadius.circular(_rInner),
                                child: ConstrainedBox(
                                  constraints: const BoxConstraints(
                                    minHeight: 48,
                                  ),
                                  child: Padding(
                                    padding: const EdgeInsets.symmetric(
                                      horizontal: _s16,
                                    ),
                                    child: Row(
                                      children: [
                                        Expanded(
                                          child: Text(
                                            t(
                                              'hiddenTimeout',
                                            ).replaceAll('{n}', '$hiddenCount'),
                                            style: TextStyle(
                                              fontSize: 14,
                                              height: 1.3,
                                              color: cs.onSurfaceVariant,
                                            ),
                                          ),
                                        ),
                                        _optIcon(
                                          _timeoutOpen
                                              ? Icons.expand_less
                                              : Icons.expand_more,
                                          size: 20,
                                          color: cs.onSurfaceVariant,
                                        ),
                                      ],
                                    ),
                                  ),
                                ),
                              ),
                              if (_timeoutOpen)
                                for (
                                  var h = 0;
                                  h < hiddenItems.length;
                                  h++
                                ) ...[
                                  Padding(
                                    padding: const EdgeInsets.only(left: 32),
                                    child: Divider(
                                      height: 1,
                                      thickness: 0.6,
                                      color: cs.outlineVariant.withValues(
                                        alpha: 0.5,
                                      ),
                                    ),
                                  ),
                                  Padding(
                                    padding: EdgeInsets.zero,
                                    child: _memberRow(
                                      context,
                                      widget.groupTag,
                                      hiddenItems[h] as Map,
                                      selected,
                                      (group, tag) {
                                        setState(() => _optimistic = tag);
                                        widget.onSelect(group, tag);
                                      },
                                      favorite: snap
                                          .list('favoriteNodes')
                                          .contains(
                                            '${(hiddenItems[h] as Map)['tag']}',
                                          ),
                                      onToggleFavorite:
                                          _canFavorite(hiddenItems[h] as Map)
                                          ? () => widget.onToggleFavorite(
                                              '${(hiddenItems[h] as Map)['tag']}',
                                            )
                                          : null,
                                    ),
                                  ),
                                ],
                            ],
                          ),
                        ),
                      );
                    }
                    return Column(
                      children: [
                        if (idx > 0)
                          Padding(
                            padding: const EdgeInsets.only(left: 22),
                            child: Divider(
                              height: 1,
                              thickness: 0.6,
                              color: cs.outlineVariant.withValues(alpha: 0.5),
                            ),
                          ),
                        _memberRow(
                          context,
                          widget.groupTag,
                          items[idx] as Map,
                          selected,
                          (group, tag) {
                            setState(() => _optimistic = tag);
                            widget.onSelect(group, tag);
                          },
                          displayName: shortNames[idx],
                          favorite: snap
                              .list('favoriteNodes')
                              .contains('${(items[idx] as Map)['tag']}'),
                          onToggleFavorite: _canFavorite(items[idx] as Map)
                              ? () => widget.onToggleFavorite(
                                  '${(items[idx] as Map)['tag']}',
                                )
                              : null,
                          remark:
                              '${(snap.m['nodeRemarks'] as Map?)?['${(items[idx] as Map)['tag']}'] ?? ''}',
                          onRemark: () => _nodeDetailSheet(
                            context,
                            items[idx] as Map,
                            '${(snap.m['nodeRemarks'] as Map?)?['${(items[idx] as Map)['tag']}'] ?? ''}',
                          ),
                        ),
                      ],
                    );
                  },
                );
              },
            ),
          ),
        ],
      ),
    );
  }
}

Widget _pageKeyed(String k, List<Widget> c) => _page(c, storageKey: k);
Widget _page(List<Widget> children, {String? storageKey}) => Builder(
  builder: (context) {
    final w = MediaQuery.sizeOf(context).width;
    final simple = _snap.value.integer('themeStyle') == 2;
    // 简洁大留白：边距与组间距放大
    final hPad = (w > 720 ? 32.0 : (w > 520 ? 24.0 : _s16)) + (simple ? 8 : 0);
    final floating = _floatingNav(_snap.value);
    final list = ListView(
      key: storageKey == null ? null : PageStorageKey(storageKey),
      physics: const AlwaysScrollableScrollPhysics(),
      padding: EdgeInsets.fromLTRB(hPad, _s10, hPad, floating ? 128 : _s26 + 8),
      children: [
        for (var i = 0; i < children.length; i++) ...[
          if (i > 0) SizedBox(height: simple ? 22 : _s16),
          children[i],
        ],
      ],
    );
    return list;
  },
);

/// 首页速度大卡：两列严格等宽（左下行右上行），标签圆点与
/// 波形线色对应、大数字等宽数字同基线不跳动；当前节点名
/// 一行省略号截断；波形独立一块裁剪不压字；本次流量与上方
/// 同列对齐。间距统一 16/10/6。
Widget _speedCard(BuildContext context, Snap snap) {
  final cs = Theme.of(context).colorScheme;
  const tabular = [FontFeature.tabularFigures()];
  final on = snap.state == 2;
  Widget rateCol(String label, int bps, Color color) => Expanded(
    child: Column(
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
        Row(
          children: [
            // 状态点：连接亮主题色、断开灰，过渡不硬跳
            AnimatedContainer(
              duration: ProwlMotion.of(context, ProwlMotion.base),
              curve: ProwlMotion.emphasized,
              width: 8,
              height: 8,
              decoration: BoxDecoration(
                color: on ? color : cs.outlineVariant,
                shape: BoxShape.circle,
              ),
            ),
            const SizedBox(width: 6),
            Text(
              label,
              maxLines: 1,
              style: TextStyle(fontSize: 13, color: cs.onSurfaceVariant),
            ),
          ],
        ),
        const SizedBox(height: 4),
        FittedBox(
          fit: BoxFit.scaleDown,
          alignment: Alignment.centerLeft,
          child: _AnimatedRate(
            bps: bps,
            style: const TextStyle(
              fontSize: 26,
              height: 1.15,
              fontWeight: FontWeight.w700,
              fontFeatures: tabular,
            ),
          ),
        ),
      ],
    ),
  );
  // 化繁为简：只显示当前节点名（出口真实节点），展示简化
  // 去技术标签段，一行省略号截断不折行。
  String pathLine() {
    if (snap.state != 2) return t('disconnected');
    final name = effectiveNodeName(
      snap.str('currentNode'),
      snap.str('exitNode'),
      snap.list('groups'),
    );
    return name == 'DIRECT' ? name : shortNodeName(name);
  }

  Widget totalCol(String arrow, int bytes) => Expanded(
    child: FittedBox(
      fit: BoxFit.scaleDown,
      alignment: Alignment.centerLeft,
      child: Text(
        '$arrow ${_bytes(bytes)}',
        maxLines: 1,
        style: TextStyle(
          fontSize: 13,
          color: cs.onSurfaceVariant,
          fontFeatures: tabular,
        ),
      ),
    ),
  );
  return Card(
    child: Padding(
      padding: const EdgeInsets.all(_s16),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Row(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              rateCol(
                t('download'),
                on ? snap.integer('downlink') : 0,
                cs.primary,
              ),
              const SizedBox(width: _s16),
              rateCol(
                t('upload'),
                on ? snap.integer('uplink') : 0,
                cs.tertiary,
              ),
            ],
          ),
          const SizedBox(height: _s10),
          AnimatedSwitcher(
            duration: ProwlMotion.of(context, ProwlMotion.fast),
            switchInCurve: ProwlMotion.emphasizedDecelerate,
            switchOutCurve: ProwlMotion.emphasizedAccelerate,
            layoutBuilder: (current, previous) =>
                current ?? const SizedBox.shrink(),
            transitionBuilder: (child, anim) =>
                FadeTransition(opacity: anim, child: child),
            child: Text(
              pathLine(),
              key: ValueKey(pathLine()),
              maxLines: 1,
              overflow: TextOverflow.ellipsis,
              style: TextStyle(
                fontSize: 13,
                height: 1.35,
                color: cs.onSurfaceVariant,
              ),
            ),
          ),
          const SizedBox(height: _s10),
          SizedBox(
            height: 72,
            width: double.infinity,
            child: _DotMatrix(
              down: _downHist,
              up: _upHist,
              version: _histVersion,
              downColor: cs.primary,
              upColor: cs.tertiary,
              idleColor: cs.outlineVariant,
            ),
          ),
          const SizedBox(height: _s16),
          Text(
            t('sessionTraffic'),
            maxLines: 1,
            style: TextStyle(fontSize: 12, color: cs.onSurfaceVariant),
          ),
          const SizedBox(height: 4),
          Row(
            children: [
              totalCol('↓', snap.integer('downlinkTotal')),
              const SizedBox(width: _s16),
              totalCol('↑', snap.integer('uplinkTotal')),
            ],
          ),
        ],
      ),
    ),
  );
}

/// 圆点矩阵均衡器（Prowl 自有创意，替代折线图）：下行/上行
/// 各一带圆点，列=最近采样，点大小/亮度随速度起伏，颜色
/// 主题色深浅渐变；帧间平滑补间不跳变，静止时呼吸微光。
class _DotMatrix extends StatefulWidget {
  final List<double> down;
  final List<double> up;
  final int version;
  final Color downColor;
  final Color upColor;
  final Color idleColor;
  const _DotMatrix({
    required this.down,
    required this.up,
    required this.version,
    required this.downColor,
    required this.upColor,
    required this.idleColor,
  });
  @override
  State<_DotMatrix> createState() => _DotMatrixState();
}

class _DotMatrixState extends State<_DotMatrix>
    with SingleTickerProviderStateMixin {
  late final AnimationController _anim;
  final _shownDown = List<double>.filled(30, 0);
  final _shownUp = List<double>.filled(30, 0);

  @override
  void initState() {
    super.initState();
    _anim = AnimationController(
      vsync: this,
      duration: const Duration(milliseconds: 2400),
    );
    _anim.addListener(_tick);
  }

  void _snapToTargets() {
    final td = _targets(widget.down);
    final tu = _targets(widget.up);
    for (var i = 0; i < 30; i++) {
      _shownDown[i] = td[i];
      _shownUp[i] = tu[i];
    }
  }

  @override
  void didChangeDependencies() {
    super.didChangeDependencies();
    if (ProwlMotion.reduced(context)) {
      _anim.stop();
      _snapToTargets();
    } else if (!_anim.isAnimating) {
      _anim.repeat();
    }
  }

  @override
  void didUpdateWidget(_DotMatrix old) {
    super.didUpdateWidget(old);
    // 减弱动效时无 ticker 补间，新采样直接到位
    if (ProwlMotion.reduced(context)) _snapToTargets();
  }

  void _tick() {
    // 向目标采样平滑补间（每帧靠拢 18%），不跳变
    final td = _targets(widget.down);
    final tu = _targets(widget.up);
    var moved = false;
    for (var i = 0; i < 30; i++) {
      final nd = _shownDown[i] + (td[i] - _shownDown[i]) * 0.18;
      final nu = _shownUp[i] + (tu[i] - _shownUp[i]) * 0.18;
      if ((nd - _shownDown[i]).abs() > 0.0005 ||
          (nu - _shownUp[i]).abs() > 0.0005) {
        moved = true;
      }
      _shownDown[i] = nd;
      _shownUp[i] = nu;
    }
    if (moved || _idle()) setState(() {});
  }

  bool _idle() =>
      _shownDown.every((v) => v < 0.02) && _shownUp.every((v) => v < 0.02);

  List<double> _targets(List<double> hist) {
    var maxV = 1024.0;
    for (final v in [...widget.down, ...widget.up]) {
      if (v > maxV) maxV = v;
    }
    final out = List<double>.filled(30, 0);
    final start = hist.length > 30 ? hist.length - 30 : 0;
    for (var i = start; i < hist.length; i++) {
      final v = hist[i] < 0 ? 0.0 : hist[i];
      // 对数刻度：小流量也看得见律动，大流量不爆顶
      out[30 - (hist.length - i)] = math.log(1 + v) / math.log(1 + maxV);
    }
    return out;
  }

  @override
  void dispose() {
    _anim.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    return RepaintBoundary(
      child: CustomPaint(
        painter: _DotPainter(
          down: _shownDown,
          up: _shownUp,
          phase: _anim.value,
          downColor: widget.downColor,
          upColor: widget.upColor,
          idleColor: widget.idleColor,
        ),
        size: Size.infinite,
      ),
    );
  }
}

class _DotPainter extends CustomPainter {
  final List<double> down;
  final List<double> up;
  final double phase;
  final Color downColor;
  final Color upColor;
  final Color idleColor;
  const _DotPainter({
    required this.down,
    required this.up,
    required this.phase,
    required this.downColor,
    required this.upColor,
    required this.idleColor,
  });

  @override
  void paint(Canvas canvas, Size size) {
    canvas.clipRect(Offset.zero & size);
    const cols = 30;
    const rows = 5;
    final dx = size.width / cols;
    final bandH = size.height / 2;
    final dy = bandH / rows;
    final maxR = math.min(dx, dy) * 0.42;
    void band(List<double> data, Color base, double top) {
      for (var c = 0; c < cols; c++) {
        final v = safeClampD(data[c], 0.0, 1.0);
        final lit = (v * rows).ceil();
        // 呼吸微光：静止时整带缓慢明暗，列间相位错开成波
        final breath =
            0.5 + 0.5 * math.sin((phase * 2 + c / cols) * math.pi * 2);
        for (var r = 0; r < rows; r++) {
          final level = rows - r; // 1=底行 5=顶行
          final on = level <= lit;
          final cx = dx * c + dx / 2;
          final cy = top + dy * r + dy / 2;
          if (on) {
            // 深浅渐变：越靠顶越亮、越大，列越新越实
            final t = level / rows;
            final color = Color.lerp(
              base.withValues(alpha: 0.45),
              base,
              t,
            )!.withValues(alpha: 0.55 + 0.45 * (c / cols));
            canvas.drawCircle(
              Offset(cx, cy),
              maxR * (0.55 + 0.45 * t) * (0.7 + 0.3 * v),
              Paint()..color = color,
            );
          } else {
            canvas.drawCircle(
              Offset(cx, cy),
              maxR * 0.32,
              Paint()
                ..color = idleColor.withValues(alpha: 0.18 + 0.14 * breath),
            );
          }
        }
      }
    }

    band(down, downColor, 0);
    band(up, upColor, bandH);
  }

  @override
  bool shouldRepaint(_DotPainter old) => true;
}

/// 活跃连接计数单一口径（v1.13 根修）：大数字由同一份快照
/// 同一时刻的 TCP+UDP 直接相加，构造上不可能不等。只算
/// 未断开（closedAt==0）的用户 TCP/UDP 连接；已断开保留
/// 记录、内部 DNS、非 TCP/UDP（如 icmp/空 network，v1.12
/// 差的 2 条就是这类被 active 数了却没进 TCP/UDP）都不算。
({int active, int tcp, int udp}) connActiveCounts(Snap snap) {
  var tcp = 0, udp = 0;
  for (final raw in snap.list('connections')) {
    final c = raw as Map;
    if (((c['closedAt'] as num?) ?? 0) > 0) continue;
    if (connIsDns(c)) continue;
    final net = '${c['network'] ?? ''}'.toLowerCase();
    if (net == 'udp') {
      udp++;
    } else if (net == 'tcp') {
      tcp++;
    }
  }
  return (active: tcp + udp, tcp: tcp, udp: udp);
}

/// 首页双卡：活跃连接（真数，点按跳活动页）+ 内存信息
/// （进程 PSS 现取 + 内核 Go 内存/协程，圆点迷你趋势）。
Widget _liveCards(BuildContext context, Snap snap) {
  final cs = Theme.of(context).colorScheme;
  final counts = connActiveCounts(snap);
  final tcp = counts.tcp, udp = counts.udp;
  Widget miniDots() {
    final data = _memHist.length > 24
        ? _memHist.sublist(_memHist.length - 24)
        : _memHist;
    var maxV = 1.0, minV = double.infinity;
    for (final v in data) {
      if (v > maxV) maxV = v;
      if (v < minV) minV = v;
    }
    if (minV == double.infinity) minV = 0;
    return SizedBox(
      height: 14,
      child: Row(
        crossAxisAlignment: CrossAxisAlignment.end,
        children: [
          for (var i = 0; i < 24; i++)
            Expanded(
              child: Center(
                child: Container(
                  width: 4,
                  height: 4,
                  margin: EdgeInsets.only(
                    bottom: i < data.length && maxV > minV
                        ? ((data[i] - minV) / (maxV - minV)) * 8
                        : 0,
                  ),
                  decoration: BoxDecoration(
                    color: cs.primary.withValues(
                      alpha: i < data.length ? 0.35 + 0.65 * (i / 24) : 0.15,
                    ),
                    shape: BoxShape.circle,
                  ),
                ),
              ),
            ),
        ],
      ),
    );
  }

  Widget card({
    required IconData icon,
    required String title,
    required String big,
    required String sub,
    VoidCallback? onTap,
    Widget? extra,
  }) {
    return Expanded(
      child: Card(
        margin: EdgeInsets.zero,
        child: InkWell(
          onTap: onTap,
          borderRadius: BorderRadius.circular(24),
          child: Padding(
            padding: const EdgeInsets.all(_s16),
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                SizedBox(
                  height: 20,
                  child: Row(
                    children: [
                      _optIcon(icon, size: _iconRow, color: cs.primary),
                      const SizedBox(width: 6),
                      Expanded(
                        child: Text(
                          title,
                          maxLines: 1,
                          style: TextStyle(
                            fontSize: 13,
                            color: cs.onSurfaceVariant,
                          ),
                        ),
                      ),
                    ],
                  ),
                ),
                const SizedBox(height: 6),
                // 大数字定高基线对齐，长数字只缩放不撑卡
                SizedBox(
                  height: 28,
                  child: Align(
                    alignment: Alignment.centerLeft,
                    child: FittedBox(
                      fit: BoxFit.scaleDown,
                      alignment: Alignment.centerLeft,
                      child: Text(
                        big,
                        maxLines: 1,
                        style: const TextStyle(
                          fontSize: 24,
                          height: 1.15,
                          fontWeight: FontWeight.w700,
                          fontFeatures: [FontFeature.tabularFigures()],
                        ),
                      ),
                    ),
                  ),
                ),
                const SizedBox(height: 2),
                SizedBox(
                  height: 16,
                  child: Align(
                    alignment: Alignment.centerLeft,
                    child: FittedBox(
                      fit: BoxFit.scaleDown,
                      alignment: Alignment.centerLeft,
                      child: Text(
                        sub,
                        maxLines: 1,
                        style: TextStyle(
                          fontSize: 12,
                          height: 1.3,
                          color: cs.onSurfaceVariant,
                          fontFeatures: const [FontFeature.tabularFigures()],
                        ),
                      ),
                    ),
                  ),
                ),
                const SizedBox(height: 6),
                // 圆点趋势行两卡同高占位（无趋势的卡留空同高）
                extra ?? const SizedBox(height: 14),
              ],
            ),
          ),
        ),
      ),
    );
  }

  final pss = snap.integer('memoryPss');
  final kernel = snap.integer('memory');
  return RepaintBoundary(
    child: IntrinsicHeight(
      child: Row(
        crossAxisAlignment: CrossAxisAlignment.stretch,
        children: [
          card(
            icon: Icons.swap_horiz,
            title: t('activeConn'),
            big: '${counts.active}',
            sub: 'TCP $tcp · UDP $udp',
            onTap: () =>
                Navigator.push(context, _route(context, const ActivityPage())),
          ),
          const SizedBox(width: _s16),
          card(
            icon: Icons.memory,
            title: t('memoryInfo'),
            // 大字=内核 Go 内存真值；未连接/取不到如实显进程
            // PSS 并标注状态，不打横线不假装。
            big: kernel > 0
                ? _bytes(kernel)
                : (pss > 0 ? _bytes(pss) : t('noData')),
            sub: kernel > 0
                ? '${t('kernelMem')} · ${t('processMem')} PSS ${_bytes(pss)}'
                : snap.state == 2
                ? '${t('processMem')} PSS · ${t('kernelMem')} ${t('noData')}'
                : '${t('disconnected')} · ${t('processMem')} PSS',
            extra: miniDots(),
          ),
        ],
      ),
    ),
  );
}

// ---- 首页 ----

class HomePage extends StatefulWidget {
  final VoidCallback onGoConfigs;
  const HomePage({super.key, required this.onGoConfigs});
  @override
  State<HomePage> createState() => _HomePageState();
}

class _HomePageState extends State<HomePage> {
  // 组卡缓存：每秒快照只变速度时组行数据没变，复用同一
  // widget 实例，Flutter 直接跳过整卡重建，滚动不被拖。
  String _groupCardSig = '';
  Widget? _groupCardCache;

  /// 点组打开底部窗口：窗口内实时跟随快照（延迟填充/选中/
  /// 排序状态），点节点真切换并同步组行与首页当前节点。
  void _openGroupSheet(String tag) {
    if (_groupSheetOpen) return;
    _groupSheetOpen = true;
    _showProwlSheet<void>(
      context: context,
      isScrollControlled: true,
      showDragHandle: false,
      backgroundColor: Colors.transparent,
      barrierColor: Colors.black.withValues(alpha: 0.45),
      shape: _shellSheetShape,
      builder: (ctx) => ValueListenableBuilder<Snap>(
        valueListenable: _snap,
        builder: (ctx, snap, _) => GroupSheet(
          snap: snap,
          groupTag: tag,
          onSelect: (group, node) async {
            try {
              await _call('selectNode', {'group': group, 'tag': node});
              await _refresh();
            } catch (e) {
              if (ctx.mounted) _toast(ctx, '$e');
            }
          },
          onToggleSort: () async {
            try {
              await _call('setSortByDelay', {
                'value': !snap.boolOr('sortByDelay', true),
              });
              await _refresh();
            } catch (e) {
              if (ctx.mounted) _toast(ctx, '$e');
            }
          },
          onToggleHide: () async {
            try {
              await _call('setHideTimeout', {
                'value': !snap.boolOr('hideTimeout', true),
              });
              await _refresh();
            } catch (e) {
              if (ctx.mounted) _toast(ctx, '$e');
            }
          },
          onToggleFavorite: (node) async {
            try {
              await _call('toggleFavorite', {'tag': node});
              await _refresh();
            } catch (e) {
              if (ctx.mounted) _toast(ctx, '$e');
            }
          },
        ),
      ),
    ).whenComplete(() => _groupSheetOpen = false);
  }

  Future<void> _toggle() async {
    try {
      final r = await _call('toggleConnect');
      if (r == 'noConfig') widget.onGoConfigs();
      await _refresh();
    } catch (e) {
      if (mounted) _toast(context, '$e');
      await _refresh();
    }
  }

  /// 连接失败说人话：按分类给下一步 + 一键动作真执行。
  Widget? _failCard(BuildContext context, Snap snap) {
    final kind = snap.str('lastErrorKind').isNotEmpty
        ? snap.str('lastErrorKind')
        : failKindOf(snap.lastError);
    if (snap.lastError.isEmpty || kind.isEmpty || kind == 'ruleset') {
      return null;
    }
    if (snap.state == 2) return null;
    final cs = Theme.of(context).colorScheme;
    final (
      String msg,
      List<(String, Future<void> Function())> actions,
    ) = switch (kind) {
      'vpn' => (t('failVpn'), [(t('reauthorize'), _toggle)]),
      'nodeTimeout' => (
        t('failNodeTimeout'),
        [
          (
            t('switchAuto'),
            () async {
              try {
                await _call('selectNode', {'group': '节点选择', 'tag': '自动选择'});
              } catch (e) {
                if (context.mounted) _toast(context, '$e');
              }
              await _refresh();
            },
          ),
          (t('updateSub'), () => _updateSelectedSub(snap)),
        ],
      ),
      'subExpired' => (
        t('failSubExpired'),
        [
          (t('updateSub'), () => _updateSelectedSub(snap)),
          (t('goConfigs'), () async => widget.onGoConfigs()),
        ],
      ),
      'config' => (
        t('failConfig'),
        [(t('goConfigs'), () async => widget.onGoConfigs())],
      ),
      'network' => (t('failNetwork'), [(t('retryConnect'), _toggle)]),
      _ => (_errorSummary(snap), [(t('retryConnect'), _toggle)]),
    };
    return Card(
      color: cs.errorContainer,
      child: Padding(
        padding: const EdgeInsets.all(_s16),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.stretch,
          children: [
            InkWell(
              onTap: snap.lastErrorDetail.isEmpty
                  ? null
                  : () => _toast(context, snap.lastErrorDetail),
              child: Text(
                msg,
                style: TextStyle(fontSize: 14, color: cs.onErrorContainer),
              ),
            ),
            const SizedBox(height: _s10),
            Wrap(
              spacing: 8,
              runSpacing: 8,
              children: [
                for (final a in actions)
                  FilledButton(onPressed: () => a.$2(), child: Text(a.$1)),
              ],
            ),
          ],
        ),
      ),
    );
  }

  Future<void> _updateSelectedSub(Snap snap) async {
    final id = snap.str('selectedConfigId');
    if (id.isEmpty) {
      widget.onGoConfigs();
      return;
    }
    try {
      final r = await _call('updateSubscription', {'id': id});
      await _refresh();
      if (mounted && r is String) _toast(context, r);
    } catch (e) {
      if (mounted) _toast(context, '$e');
    }
  }

  /// 首次连接成功后一次性保活引导；已白名单/已关不再提示。
  Widget? _keepAliveCard(BuildContext context, Snap snap) {
    if (snap.state != 2 ||
        snap.boolean('batteryIgnoring') ||
        snap.boolean('keepAliveDismissed')) {
      return null;
    }
    final cs = Theme.of(context).colorScheme;
    return Card(
      child: Padding(
        padding: const EdgeInsets.all(_s16),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.stretch,
          children: [
            Text(
              t('keepAliveTitle'),
              style: const TextStyle(fontSize: 16, fontWeight: FontWeight.w700),
            ),
            const SizedBox(height: 6),
            Text(
              t('keepAliveSub'),
              style: TextStyle(fontSize: 13, color: cs.onSurfaceVariant),
            ),
            const SizedBox(height: _s10),
            Wrap(
              spacing: 8,
              runSpacing: 8,
              children: [
                FilledButton(
                  onPressed: () async {
                    try {
                      await _call('openBatterySettings');
                    } catch (e) {
                      if (context.mounted) _toast(context, '$e');
                    }
                  },
                  child: Text(t('batteryWhitelist')),
                ),
                OutlinedButton(
                  onPressed: () async {
                    try {
                      await _call('openAutoStartSettings');
                    } catch (e) {
                      if (context.mounted) _toast(context, '$e');
                    }
                  },
                  child: Text(t('autoStartSettings')),
                ),
                TextButton(
                  onPressed: () async {
                    await _call('dismissKeepAlive');
                    await _refresh();
                  },
                  child: Text(t('dontShowAgain')),
                ),
              ],
            ),
          ],
        ),
      ),
    );
  }

  @override
  Widget build(BuildContext context) {
    return ValueListenableBuilder<Snap>(
      valueListenable: _snap,
      builder: (context, snap, _) {
        final stateText = snap.state == 2
            ? t('connected')
            : snap.state == 1
            ? t('connecting')
            : snap.state == 3
            ? t('stopping')
            : t('disconnected');
        final effNode = effectiveNodeName(
          snap.str('currentNode'),
          snap.str('exitNode'),
          snap.list('groups'),
        );
        final node = snap.str('selectedConfigId').isEmpty
            ? t('noConfig')
            : (effNode == 'DIRECT' ? effNode : shortNodeName(effNode));
        final modes = [t('modeRule'), t('modeGlobal'), t('modeDirect')];
        final curDelay = snap.m['currentDelay'] as num?;
        final topRows = <Widget>[
          _row(
            context,
            icon: Icons.power_settings_new,
            title: stateText,
            subtitle: node,
            strong: true,
            singleLine: true,
            selected: snap.on,
            trailing: _switch(
              value: snap.on,
              onChanged: (_) => _toggle(),
              main: true,
            ),
            onTap: _toggle,
          ),
          // 代理模式分段上首页行中（网友建议 v0.86）：
          // 智能/全局/直连一步切换，不再绕子页。
          Padding(
            padding: const EdgeInsets.symmetric(horizontal: _s16, vertical: 8),
            child: Row(
              children: [
                Container(
                  width: 32,
                  height: 32,
                  decoration: BoxDecoration(
                    color: Theme.of(context).colorScheme.primaryContainer
                        .withValues(alpha: 0.75),
                    borderRadius: BorderRadius.circular(_rChip - 2),
                  ),
                  child: Center(
                    child: _optIcon(
                      Icons.explore_outlined,
                      size: _iconRow,
                      color: Theme.of(context).colorScheme.primary,
                    ),
                  ),
                ),
                const SizedBox(width: 10),
                Text(
                  t('globalRoute'),
                  maxLines: 1,
                  style: const TextStyle(
                    fontSize: 15,
                    height: 1.25,
                    fontWeight: FontWeight.w500,
                  ),
                ),
                const SizedBox(width: 12),
                Expanded(
                  child: segmentedCapsule<int>(
                    compact: true,
                    options: [for (var i = 0; i < 3; i++) (i, modes[i])],
                    selected: safeClampI(snap.integer('mode'), 0, 2),
                    onChanged: (v) async {
                      await _call('setMode', {'value': v});
                      await _refresh();
                    },
                  ),
                ),
              ],
            ),
          ),
          _row(
            context,
            icon: Icons.bolt_outlined,
            title: t('connectivityTest'),
            subtitle: testProgressLabel(snap) != null
                ? '${t('testing')} · ${testProgressLabel(snap)}'
                : snap.boolean('tcpTesting')
                ? t('testing')
                : (snap.str('delayKind') == 'proxy' || snap.state == 2
                      ? t('proxyDelay')
                      : t('tcpDelay')),
            value: curDelay == null
                ? null
                : (curDelay == -3
                      ? t('testFailed')
                      : (curDelay < 0
                            ? t('timeout')
                            : '${curDelay.toInt()} ms')),
            onTap: () async {
              try {
                await _call('testDelay');
              } catch (e) {
                if (context.mounted) _toast(context, '$e');
              }
            },
          ),
        ];
        if (snap.str('selectedConfigId').isNotEmpty) {
          topRows.add(
            _row(
              context,
              icon: Icons.folder_outlined,
              title: snap.str('selectedConfigName'),
              subtitle: t('currentConfig'),
              strong: true,
              singleLine: true,
              guide: true,
              onTap: () => showConfigSheet(context),
            ),
          );
        }
        if (snap.boolean('crashUnread')) {
          topRows.add(
            _row(
              context,
              icon: Icons.bug_report_outlined,
              title: t('crashUnread'),
              subtitle: t('crashLogSub'),
              guide: true,
              onTap: () => Navigator.push(
                context,
                _route(context, const CrashLogPage()),
              ),
            ),
          );
        }
        if (snap.str('selectedConfigId').isEmpty) {
          topRows.add(
            _row(
              context,
              icon: Icons.folder_outlined,
              title: t('configs'),
              subtitle: t('noConfigFile'),
              guide: true,
              onTap: () => showConfigSheet(context),
            ),
          );
        }
        final noConfig = snap.str('selectedConfigId').isEmpty;
        final failCard = _failCard(context, snap);
        final keepAliveCard = _keepAliveCard(context, snap);
        final cardWidgets = <String, Widget>{
          if (!noConfig)
            'speed': RepaintBoundary(child: _speedCard(context, snap)),
          if (!noConfig) 'live': _liveCards(context, snap),
          'control': RepaintBoundary(
            child: Stack(
              children: [
                _card(context, topRows),
                if (_testProgressBar(context, snap) != null)
                  Positioned(
                    left: _s16,
                    right: _s16,
                    bottom: 0,
                    child: _testProgressBar(context, snap)!,
                  ),
              ],
            ),
          ),
        };
        final children = <Widget>[
          for (final id in homeCardOrder)
            if (cardWidgets[id] != null) cardWidgets[id]!,
          ?failCard,
          ?keepAliveCard,
        ];
        if (snap.lastError.isNotEmpty && failCard == null) {
          children.add(
            Padding(
              padding: const EdgeInsets.symmetric(horizontal: _s10),
              child: InkWell(
                onTap: snap.lastErrorDetail.isEmpty
                    ? null
                    : () => _toast(context, snap.lastErrorDetail),
                child: Text(
                  _errorSummary(snap),
                  style: TextStyle(
                    fontSize: 13,
                    color: Theme.of(context).colorScheme.error,
                  ),
                ),
              ),
            ),
          );
        }
        if (snap.str('selectedConfigId').isNotEmpty &&
            snap.list('groups').isEmpty) {
          children.add(
            Padding(
              padding: const EdgeInsets.only(top: 60),
              child: Text(t('noNodes'), textAlign: TextAlign.center),
            ),
          );
        } else if (snap.list('groups').isNotEmpty) {
          // 分组列表（v0.40）：只剩组行，点组打开底部窗口
          // 看全部节点，首页不再被成员撑长。
          final data = displayGroupsOf(snap);
          final cs = Theme.of(context).colorScheme;
          final sig = StringBuffer()
            ..write('${cs.primary.toARGB32()}/${cs.brightness}');
          for (final g in data.groups) {
            final gm = g as Map;
            sig.write('|${gm['tag']}:${gm['selected']}:${gm['delay']}');
          }
          if (_groupCardCache == null || sig.toString() != _groupCardSig) {
            _groupCardSig = sig.toString();
            _groupCardCache = RepaintBoundary(
              child: GroupListCard(
                groups: data.groups,
                hiddenCounts: data.hiddenCounts,
                onOpenGroup: _openGroupSheet,
              ),
            );
          }
          children.add(_groupCardCache!);
        }
        return _page(children);
      },
    );
  }
}

/// 代理模式三选一在首页行内分段（v0.86）；智能模式
/// 国内直连是内置基线，无开关（Jamie 2026-12-31 拍板）。
/// 预置规则清单（key, 图标, 标题键, 说明键, 当前值）：
/// 与原生模板同一状态，开关真生效。
List<(String, IconData, String, String, bool)> _presetRules(Snap snap) {
  final svc = snap.m['presetServices'] as Map? ?? const {};
  bool svcOn(String k) => svc[k] is bool ? svc[k] as bool : true;
  return [
    (
      'adblock',
      Icons.block_outlined,
      'presetAdBlock',
      'presetAdBlockSub',
      snap.boolOr('presetAdBlock', true),
    ),
    (
      'quic',
      Icons.speed_outlined,
      'presetQuic',
      'presetQuicSub',
      snap.boolOr('presetQuic', false),
    ),
    ('ai', Icons.smart_toy_outlined, 'presetAi', 'presetAiSub', svcOn('ai')),
    (
      'youtube',
      Icons.play_circle_outline,
      'presetYoutube',
      'presetYoutubeSub',
      svcOn('youtube'),
    ),
    (
      'google',
      Icons.search_outlined,
      'presetGoogle',
      'presetGoogleSub',
      svcOn('google'),
    ),
    (
      'telegram',
      Icons.send_outlined,
      'presetTelegram',
      'presetTelegramSub',
      svcOn('telegram'),
    ),
    (
      'github',
      Icons.code_outlined,
      'presetGithub',
      'presetGithubSub',
      svcOn('github'),
    ),
    (
      'tiktok',
      Icons.music_note_outlined,
      'presetTiktok',
      'presetTiktokSub',
      svcOn('tiktok'),
    ),
    (
      'fcm',
      Icons.notifications_outlined,
      'presetFcm',
      'presetFcmSub',
      svcOn('fcm'),
    ),
  ];
}

/// 自定义规则列表（快照 JSON 字符串解析，坏数据按空）。
List<Map<dynamic, dynamic>> _customRouteList(Snap snap) {
  try {
    final v = jsonDecode(snap.str('customRoutes'));
    if (v is List) {
      return [
        for (final e in v)
          if (e is Map) e,
      ];
    }
  } catch (_) {}
  return const [];
}

/// 规则页（底部导航独立一栏，v0.45 二级分类）：
/// 顶部规则总开关管全部；下面内置规则/秋风广告规则/
/// 自定义导入三张大卡，卡外右侧是整类总开关（关=整类
/// 不生效、子状态保留），点卡片其他区域进详情。返回回规则页。
const _basicKeys = ['adblock', 'quic'];
const _serviceKeys = [
  'ai',
  'youtube',
  'google',
  'telegram',
  'github',
  'tiktok',
  'fcm',
];

String _enabledOf(int on, int total) =>
    t('enabledOf').replaceFirst('%d', '$on').replaceFirst('%d', '$total');

Future<void> _setPreset(BuildContext context, String key, bool v) async {
  try {
    await _call('setPresetRule', {'key': key, 'value': v});
  } catch (e) {
    if (context.mounted) _toast(context, '$e');
  }
  await _refresh();
}

Future<void> _setAwa(BuildContext context, bool v) async {
  try {
    await _call('setAwa', {'value': v});
  } catch (e) {
    if (context.mounted) _toast(context, '$e');
  }
  await _refresh();
}

/// 秋风更新状态一行：下载中/失败原因/已更新时间/还没下载。
String _awaStatus(Snap snap) {
  if (snap.boolean('awaDownloading')) return t('awaDownloading');
  final fail = snap.str('awaFailure');
  final at = snap.integer('awaUpdatedAt');
  if (at > 0) {
    return t('awaUpdated').replaceFirst('%s', _fmtTimeShort(at));
  }
  if (fail.isNotEmpty) return fail;
  return t('awaNever');
}

/// 内置规则详情：基础+服务分流全部开关（分节标明），
/// 总开关关时置灰；旧基础/服务整类关着的节单独置灰，
/// 状态保留（迁移不丢，拨大卡开关整类恢复）。
class BuiltinRulesPage extends StatelessWidget {
  const BuiltinRulesPage({super.key});

  Widget _section(
    BuildContext context,
    Snap snap,
    String title,
    List<String> keys,
    bool enabled,
  ) {
    final presets = {for (final p in _presetRules(snap)) p.$1: p};
    return Column(
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
        Padding(
          padding: const EdgeInsets.fromLTRB(_s6, _s6, _s6, _s10),
          child: Text(
            title,
            style: TextStyle(
              fontSize: 13,
              fontWeight: FontWeight.w600,
              color: Theme.of(context).colorScheme.onSurfaceVariant,
            ),
          ),
        ),
        AnimatedOpacity(
          opacity: enabled ? 1 : 0.45,
          duration: ProwlMotion.of(context, ProwlMotion.base),
          curve: ProwlMotion.emphasized,
          child: _card(context, [
            for (final key in keys)
              _switchRow(
                context,
                icon: presets[key]!.$2,
                title: t(presets[key]!.$3),
                subtitle: t(presets[key]!.$4),
                value: presets[key]!.$5,
                onChanged: enabled ? (v) => _setPreset(context, key, v) : null,
              ),
          ]),
        ),
      ],
    );
  }

  @override
  Widget build(BuildContext context) {
    return Scaffold(
      appBar: AppBar(
        leading: _backButton(context),
        title: Text(t('builtinRules')),
        elevation: 0,
      ),
      body: ValueListenableBuilder<Snap>(
        valueListenable: _snap,
        builder: (context, snap, _) {
          final master = snap.boolOr('rulesMaster', true);
          return _page([
            _section(
              context,
              snap,
              t('basicRules'),
              _basicKeys,
              master && snap.boolOr('rulesCatBasic', true),
            ),
            _section(
              context,
              snap,
              t('serviceRules'),
              _serviceKeys,
              master && snap.boolOr('rulesCatService', true),
            ),
          ]);
        },
      ),
    );
  }
}

/// 秋风广告规则详情：启用开关、更新状态、手动更新、来源说明。
/// 开=秋风替代内置广告，关=回内置（内置屏蔽广告开时）。
class AwaRulesPage extends StatelessWidget {
  const AwaRulesPage({super.key});

  @override
  Widget build(BuildContext context) {
    return Scaffold(
      appBar: AppBar(
        leading: _backButton(context),
        title: Text(t('awaRules')),
        elevation: 0,
      ),
      body: ValueListenableBuilder<Snap>(
        valueListenable: _snap,
        builder: (context, snap, _) {
          final master = snap.boolOr('rulesMaster', true);
          final downloading = snap.boolean('awaDownloading');
          return _page([
            AnimatedOpacity(
              opacity: master ? 1 : 0.45,
              duration: ProwlMotion.of(context, ProwlMotion.base),
              curve: ProwlMotion.emphasized,
              child: _card(context, [
                _switchRow(
                  context,
                  icon: Icons.block_outlined,
                  title: t('awaRules'),
                  subtitle: t('awaRulesSub'),
                  value: snap.boolean('awaOn'),
                  onChanged: master ? (v) => _setAwa(context, v) : null,
                ),
                _row(
                  context,
                  icon: Icons.schedule_outlined,
                  title: _awaStatus(snap),
                  subtitle: snap.boolean('awaImported')
                      ? t('awaImported')
                      : t('awaAbout'),
                ),
                _row(
                  context,
                  icon: Icons.refresh_outlined,
                  title: t('awaUpdateNow'),
                  onTap: downloading
                      ? null
                      : () async {
                          try {
                            await _call('updateAwa');
                            if (context.mounted) {
                              _toast(context, t('awaUpdateDone'));
                            }
                          } catch (e) {
                            if (context.mounted) _toast(context, '$e');
                          }
                          await _refresh();
                        },
                ),
                _row(
                  context,
                  icon: Icons.folder_open_outlined,
                  title: t('awaImport'),
                  onTap: downloading
                      ? null
                      : () async {
                          try {
                            final r = await _call('importAwaFile');
                            if (r != 'cancelled' && context.mounted) {
                              _toast(context, t('awaImportDone'));
                            }
                          } on PlatformException catch (e) {
                            if (context.mounted) {
                              _toast(
                                context,
                                e.code == 'awa_invalid'
                                    ? t('awaImportInvalid')
                                    : '$e',
                              );
                            }
                          } catch (e) {
                            if (context.mounted) _toast(context, '$e');
                          }
                          await _refresh();
                        },
                ),
              ]),
            ),
          ]);
        },
      ),
    );
  }
}

class RulesPage extends StatelessWidget {
  const RulesPage({super.key});

  /// 分类行：点行进详情，右侧整类总开关（三类一整张分组卡）。
  Widget _categoryCard(
    BuildContext context, {
    required IconData icon,
    required String title,
    required String subtitle,
    required bool catOn,
    required bool master,
    required VoidCallback onTap,
    required ValueChanged<bool> onCatChanged,
  }) {
    return AnimatedOpacity(
      opacity: master ? 1 : 0.45,
      duration: ProwlMotion.of(context, ProwlMotion.base),
      curve: ProwlMotion.emphasized,
      child: _row(
        context,
        icon: icon,
        title: title,
        subtitle: subtitle,
        strong: true,
        // 整行点按进详情；开关独立，点开关只切整类不进详情
        trailing: _switch(
          value: catOn,
          onChanged: master ? onCatChanged : null,
        ),
        guide: true,
        onTap: onTap,
      ),
    );
  }

  Future<void> _setCategory(BuildContext context, String key, bool v) async {
    try {
      await _call('setRuleCategory', {'key': key, 'value': v});
    } catch (e) {
      if (context.mounted) _toast(context, '$e');
    }
    await _refresh();
  }

  @override
  Widget build(BuildContext context) {
    return ValueListenableBuilder<Snap>(
      valueListenable: _snap,
      builder: (context, snap, _) {
        final master = snap.boolOr('rulesMaster', true);
        final presets = {for (final p in _presetRules(snap)) p.$1: p.$5};
        // 内置已开数只数整类开着的节（旧基础/服务迁移状态如实）
        int onCount(List<String> keys, bool catOn) =>
            catOn ? keys.where((k) => presets[k] == true).length : 0;
        final builtinOn =
            onCount(_basicKeys, snap.boolOr('rulesCatBasic', true)) +
            onCount(_serviceKeys, snap.boolOr('rulesCatService', true));
        final builtinTotal = _basicKeys.length + _serviceKeys.length;
        final custom = _customRouteList(snap);
        final customOn = custom.where((r) => r['enabled'] != false).length;
        return _page([
          Padding(
            padding: const EdgeInsets.only(left: _s6, top: _s6),
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                Text(
                  t('rulesSection'),
                  style: const TextStyle(
                    fontSize: 28,
                    fontWeight: FontWeight.w700,
                  ),
                ),
                const SizedBox(height: 4),
                Text(
                  t('rulesSmartOnly'),
                  style: TextStyle(
                    fontSize: 13,
                    color: Theme.of(context).colorScheme.onSurfaceVariant,
                  ),
                ),
              ],
            ),
          ),
          _card(context, [
            _switchRow(
              context,
              icon: Icons.inventory_2_outlined,
              title: t('rulesMaster'),
              subtitle: t('rulesMasterSub'),
              value: master,
              main: true,
              onChanged: (v) async {
                try {
                  await _call('setRulesMaster', {'value': v});
                } catch (e) {
                  if (context.mounted) _toast(context, '$e');
                }
                await _refresh();
              },
            ),
          ]),
          _card(context, [
            _categoryCard(
              context,
              icon: Icons.tune_outlined,
              title: t('builtinRules'),
              subtitle: _enabledOf(builtinOn, builtinTotal),
              catOn: snap.boolOr('rulesCatBuiltin', true),
              master: master,
              onTap: () => Navigator.push(
                context,
                _route(context, const BuiltinRulesPage()),
              ),
              onCatChanged: (v) => _setCategory(context, 'builtin', v),
            ),
            _categoryCard(
              context,
              icon: Icons.block_outlined,
              title: t('awaRules'),
              subtitle: snap.boolean('awaOn')
                  ? (snap.boolean('awaImported')
                        ? t('awaImported')
                        : _awaStatus(snap))
                  : t('awaRulesSub'),
              catOn: snap.boolean('awaOn'),
              master: master,
              onTap: () => Navigator.push(
                context,
                _route(context, const AwaRulesPage()),
              ),
              onCatChanged: (v) => _setAwa(context, v),
            ),
            _categoryCard(
              context,
              icon: Icons.route_outlined,
              title: t('customImport'),
              subtitle: _enabledOf(customOn, custom.length),
              catOn: snap.boolOr('rulesCatCustom', true),
              master: master,
              onTap: () => Navigator.push(
                context,
                _route(context, const CustomRoutesPage()),
              ),
              onCatChanged: (v) => _setCategory(context, 'custom', v),
            ),
          ]),
        ]);
      },
    );
  }
}

// ---- 自定义路由（v0.42，参考 NekoBox 化繁为简） ----

/// 规则匹配摘要（人话一行）：域名/IP/应用/端口/规则集。
String routeSummary(Map r) {
  List<dynamic> l(String k) => (r[k] as List?) ?? const [];
  final parts = <String>[];
  final domains = l('domains');
  if (domains.isNotEmpty) {
    parts.add(
      domains.length == 1
          ? '${domains.first}'
          : '${domains.first} +${domains.length - 1}',
    );
  }
  final cidrs = l('cidrs');
  if (cidrs.isNotEmpty) {
    parts.add(
      cidrs.length == 1
          ? '${cidrs.first}'
          : '${cidrs.first} +${cidrs.length - 1}',
    );
  }
  final apps = l('apps');
  if (apps.isNotEmpty) {
    parts.add(t('appsN').replaceAll('%d', '${apps.length}'));
  }
  final ports = l('ports');
  if (ports.isNotEmpty) {
    parts.add(t('portsLabel').replaceAll('%s', ports.join(',')));
  }
  final net = '${r['network'] ?? 'all'}';
  if (net != 'all') parts.add(net.toUpperCase());
  final url = '${r['ruleSetUrl'] ?? ''}';
  final file = '${r['ruleSetName'] ?? ''}';
  if (url.isNotEmpty || file.isNotEmpty) {
    parts.add(
      '${t('ruleSetLabel')} ${file.isNotEmpty ? file : url.split('/').last}',
    );
  }
  return parts.join(' · ');
}

class CustomRoutesPage extends StatefulWidget {
  const CustomRoutesPage({super.key});
  @override
  State<CustomRoutesPage> createState() => _CustomRoutesPageState();
}

class _CustomRoutesPageState extends State<CustomRoutesPage> {
  bool _edit = false;
  final _selected = <String>{};

  void _exitEdit() => setState(() {
    _edit = false;
    _selected.clear();
  });

  Future<void> _guard(Future<Object?> Function() fn) async {
    try {
      final r = await fn();
      await _refresh();
      if (!mounted) return;
      if (r is num) {
        _toast(context, t('importedN').replaceAll('%d', '$r'));
      } else if (r == 'exported') {
        _toast(context, t('exported'));
      }
    } catch (e) {
      if (mounted) _toast(context, '$e');
    }
  }

  Future<void> _importMenu() async {
    await _showProwlSheet<void>(
      context: context,
      showDragHandle: true,
      builder: (ctx) => SafeArea(
        child: Padding(
          padding: const EdgeInsets.fromLTRB(_s16, 0, _s16, _s16),
          child: _sheetCard(ctx, [
            _row(
              ctx,
              icon: Icons.folder_open_outlined,
              title: t('importRouteFile'),
              subtitle: t('importRouteFileSub'),
              onTap: () {
                Navigator.pop(ctx);
                _guard(() => _call('importCustomRouteFile'));
              },
            ),
            _row(
              ctx,
              icon: Icons.link,
              title: t('importRouteUrl'),
              subtitle: t('importRouteUrlSub'),
              onTap: () {
                Navigator.pop(ctx);
                _importUrl();
              },
            ),
          ]),
        ),
      ),
    );
  }

  Future<void> _importUrl() async {
    final urlCtl = TextEditingController();
    final nameCtl = TextEditingController();
    var action = 'proxy';
    final ok = await _showProwlDialog<bool>(
      context: context,
      builder: (ctx) => StatefulBuilder(
        builder: (ctx, setDlg) => AlertDialog(
          title: Text(t('importRouteUrl')),
          content: Column(
            mainAxisSize: MainAxisSize.min,
            children: [
              _appleFormCard(ctx, [
                _appleFieldRow(ctx, label: t('routeName'), controller: nameCtl),
                _appleFieldRow(
                  ctx,
                  label: t('subUrl'),
                  controller: urlCtl,
                  keyboardType: TextInputType.url,
                  hint: 'https://…/rules.srs',
                ),
              ]),
              const SizedBox(height: _s10),
              _actionChips(action, (v) => setDlg(() => action = v)),
            ],
          ),
          actions: [
            TextButton(
              onPressed: () => Navigator.pop(ctx, false),
              child: Text(t('cancel')),
            ),
            FilledButton(
              onPressed: () => Navigator.pop(ctx, true),
              child: Text(t('importRoutes')),
            ),
          ],
        ),
      ),
    );
    if (ok != true || urlCtl.text.trim().isEmpty) return;
    if (!mounted) return;
    await _guard(
      () => _withImportProgress(
        context,
        () => _call('importCustomRuleSetUrl', {
          'url': urlCtl.text.trim(),
          'name': nameCtl.text.trim(),
          'action': action,
        }),
      ),
    );
  }

  Future<void> _exportMenu() async {
    await _showProwlSheet<void>(
      context: context,
      showDragHandle: true,
      builder: (ctx) => SafeArea(
        child: Padding(
          padding: const EdgeInsets.fromLTRB(_s16, 0, _s16, _s16),
          child: _sheetCard(ctx, [
            _row(
              ctx,
              icon: Icons.save_alt_outlined,
              title: t('exportRouteFile'),
              onTap: () {
                Navigator.pop(ctx);
                _guard(() => _call('exportCustomRoutes'));
              },
            ),
            _row(
              ctx,
              icon: Icons.share_outlined,
              title: t('shareRoutes'),
              onTap: () {
                Navigator.pop(ctx);
                _guard(() => _call('shareCustomRoutes'));
              },
            ),
          ]),
        ),
      ),
    );
  }

  Future<void> _moreMenu() async {
    await _showProwlSheet<void>(
      context: context,
      showDragHandle: true,
      builder: (ctx) => SafeArea(
        child: Padding(
          padding: const EdgeInsets.fromLTRB(_s16, 0, _s16, _s16),
          child: _sheetCard(ctx, [
            _row(
              ctx,
              icon: Icons.add,
              title: t('addRoute'),
              onTap: () {
                Navigator.pop(ctx);
                _editRoute(context, null);
              },
            ),
            _row(
              ctx,
              icon: Icons.file_download_outlined,
              title: t('importRoutes'),
              onTap: () {
                Navigator.pop(ctx);
                _importMenu();
              },
            ),
            _row(
              ctx,
              icon: Icons.file_upload_outlined,
              title: t('exportRoutes'),
              onTap: () {
                Navigator.pop(ctx);
                _exportMenu();
              },
            ),
          ]),
        ),
      ),
    );
  }

  @override
  Widget build(BuildContext context) {
    final cs = Theme.of(context).colorScheme;
    return PopScope(
      canPop: !_edit,
      onPopInvokedWithResult: (didPop, _) {
        if (!didPop && _edit) _exitEdit();
      },
      child: Scaffold(
        appBar: AppBar(
          leading: _backButton(context),
          elevation: 0,
          actions: _edit
              ? [TextButton(onPressed: _exitEdit, child: Text(t('done')))]
              : [
                  IconButton(
                    key: const ValueKey('custom-more'),
                    icon: _optIcon(Icons.more_horiz, size: _iconAction),
                    tooltip: t('more'),
                    onPressed: _moreMenu,
                  ),
                ],
        ),
        body: ValueListenableBuilder<Snap>(
          valueListenable: _snap,
          builder: (context, snap, _) {
            final rules = _customRouteList(snap);
            if (_edit) {
              final ids = rules.map((r) => '${r['id']}').toSet();
              _selected.retainWhere(ids.contains);
            }
            final allSelected =
                rules.isNotEmpty && _selected.length >= rules.length;
            return Column(
              children: [
                Padding(
                  padding: const EdgeInsets.fromLTRB(_s16 + 6, _s6, _s16, 0),
                  child: Column(
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                      Text(
                        t('customImport'),
                        style: const TextStyle(
                          fontSize: 28,
                          height: 1.25,
                          fontWeight: FontWeight.w700,
                        ),
                      ),
                    ],
                  ),
                ),
                Expanded(
                  child: rules.isEmpty
                      ? Center(
                          child: Padding(
                            padding: const EdgeInsets.all(_s16),
                            // 空状态无卡片：内容直接居中，不套卡片页。
                            child: Padding(
                              key: const ValueKey('custom-empty'),
                              padding: const EdgeInsets.fromLTRB(
                                _s26,
                                32,
                                _s26,
                                _s26,
                              ),
                              child: Column(
                                mainAxisSize: MainAxisSize.min,
                                children: [
                                  Container(
                                    width: 56,
                                    height: 56,
                                    decoration: BoxDecoration(
                                      color: cs.primaryContainer,
                                      shape: BoxShape.circle,
                                    ),
                                    child: _optIcon(
                                      Icons.route_outlined,
                                      size: 26,
                                      color: cs.onPrimaryContainer,
                                    ),
                                  ),
                                  const SizedBox(height: _s16),
                                  Text(
                                    t('noCustomRoutes'),
                                    textAlign: TextAlign.center,
                                    style: const TextStyle(
                                      fontSize: 16,
                                      height: 1.35,
                                      fontWeight: FontWeight.w600,
                                    ),
                                  ),
                                  const SizedBox(height: 6),
                                  Text(
                                    t('customRoutesSub'),
                                    textAlign: TextAlign.center,
                                    style: TextStyle(
                                      fontSize: 13,
                                      height: 1.35,
                                      color: cs.onSurfaceVariant,
                                    ),
                                  ),
                                  const SizedBox(height: _s16),
                                  FilledButton.icon(
                                    key: const ValueKey('custom-add'),
                                    onPressed: () => _editRoute(context, null),
                                    icon: _optIcon(Icons.add, size: 18),
                                    label: Text(t('addRoute')),
                                  ),
                                  TextButton(
                                    onPressed: _importMenu,
                                    child: Text(t('importRoutes')),
                                  ),
                                ],
                              ),
                            ),
                          ),
                        )
                      : ListView.builder(
                          physics: const AlwaysScrollableScrollPhysics(),
                          padding: const EdgeInsets.fromLTRB(
                            _s16,
                            _s10,
                            _s16,
                            _s26,
                          ),
                          scrollCacheExtent: const ScrollCacheExtent.pixels(
                            200,
                          ),
                          itemCount: rules.length,
                          itemBuilder: (context, i) => Padding(
                            padding: const EdgeInsets.only(bottom: _s10),
                            child: _Appear(
                              key: ValueKey(
                                'route-appear-${rules[i]['id'] ?? i}',
                              ),
                              child: _routeCard(context, rules[i]),
                            ),
                          ),
                        ),
                ),
                if (_edit)
                  SafeArea(
                    top: false,
                    child: Padding(
                      padding: const EdgeInsets.fromLTRB(_s16, _s6, _s16, _s10),
                      child: _bottomThreeBar(
                        context,
                        left: TextButton(
                          onPressed: () => setState(() {
                            if (allSelected) {
                              _selected.clear();
                            } else {
                              _selected
                                ..clear()
                                ..addAll(rules.map((r) => '${r['id']}'));
                            }
                          }),
                          child: Text(
                            allSelected ? t('deselectAll') : t('selectAll'),
                            maxLines: 1,
                          ),
                        ),
                        center: Text(
                          t('selectedN')
                              .replaceAll('%d', '${_selected.length}'),
                          maxLines: 1,
                          textAlign: TextAlign.center,
                        ),
                        right: TextButton(
                          onPressed: _selected.isEmpty
                              ? null
                              : () async {
                                  await _guard(
                                    () => _call('deleteCustomRoutes', {
                                      'ids': _selected.toList(),
                                    }),
                                  );
                                  if (mounted) _exitEdit();
                                },
                          child: Text(
                            t('delete'),
                            maxLines: 1,
                            style: TextStyle(
                              color: _selected.isEmpty
                                  ? cs.onSurfaceVariant.withValues(alpha: 0.5)
                                  : cs.error,
                            ),
                          ),
                        ),
                      ),
                    ),
                  ),
              ],
            );
          },
        ),
      ),
    );
  }

  Widget _routeCard(BuildContext context, Map r) {
    final cs = Theme.of(context).colorScheme;
    final id = '${r['id']}';
    final enabled = r['enabled'] != false;
    final picked = _selected.contains(id);
    return Card(
      color: _edit && picked
          ? cs.primaryContainer.withValues(alpha: 0.55)
          : null,
      child: InkWell(
        borderRadius: BorderRadius.circular(_radius),
        onTap: _edit
            ? () => setState(
                () => picked ? _selected.remove(id) : _selected.add(id),
              )
            : () => _editRoute(context, r),
        onLongPress: _edit
            ? null
            : () => setState(() {
                _edit = true;
                _selected.add(id);
              }),
        child: Padding(
          padding: const EdgeInsets.fromLTRB(_s16, _s10, _s16, _s10),
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              Row(
                children: [
                  if (_edit) ...[
                    _checkCircle(context, picked),
                    const SizedBox(width: 10),
                  ],
                  Expanded(
                    child: Column(
                      crossAxisAlignment: CrossAxisAlignment.start,
                      children: [
                        Text(
                          '${r['name'] ?? ''}',
                          style: TextStyle(
                            fontSize: 15,
                            height: 1.3,
                            fontWeight: FontWeight.w600,
                            color: enabled ? cs.onSurface : cs.onSurfaceVariant,
                          ),
                        ),
                        const SizedBox(height: 2),
                        Text(
                          routeSummary(r),
                          style: TextStyle(
                            fontSize: 12,
                            height: 1.35,
                            color: cs.onSurfaceVariant,
                          ),
                        ),
                      ],
                    ),
                  ),
                  if (!_edit)
                    _switch(
                      value: enabled,
                      onChanged: (v) => _guard(
                        () => _call('setCustomRouteEnabled', {
                          'id': id,
                          'value': v,
                        }),
                      ),
                    ),
                ],
              ),
              if (!_edit) ...[
                const SizedBox(height: _s10),
                _actionChips(
                  '${r['action'] ?? 'proxy'}',
                  (v) => _guard(
                    () =>
                        _call('setCustomRouteAction', {'id': id, 'action': v}),
                  ),
                ),
              ],
            ],
          ),
        ),
      ),
    );
  }

  Future<void> _editRoute(BuildContext context, Map? existing) async {
    final r = existing ?? const {};
    String joinLines(String k) =>
        ((r[k] as List?) ?? const []).map((e) => '$e').join('\n');
    final nameCtl = TextEditingController(text: '${r['name'] ?? ''}');
    final domainCtl = TextEditingController(text: joinLines('domains'));
    final cidrCtl = TextEditingController(text: joinLines('cidrs'));
    final portCtl = TextEditingController(
      text: ((r['ports'] as List?) ?? const []).join(', '),
    );
    var apps = <String>{
      for (final e in ((r['apps'] as List?) ?? const [])) '$e',
    };
    var action = '${r['action'] ?? 'proxy'}';
    var network = '${r['network'] ?? 'all'}';
    final ruleSetUrl = '${r['ruleSetUrl'] ?? ''}';
    final ruleSetName = '${r['ruleSetName'] ?? ''}';
    await _showProwlSheet<void>(
      context: context,
      isScrollControlled: true,
      showDragHandle: true,
      builder: (ctx) {
        final cs = Theme.of(ctx).colorScheme;
        return StatefulBuilder(
          builder: (ctx, setSheet) => SafeArea(
            child: Padding(
              padding: EdgeInsets.fromLTRB(
                _s16,
                0,
                _s16,
                MediaQuery.viewInsetsOf(ctx).bottom + _s16,
              ),
              child: SingleChildScrollView(
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  mainAxisSize: MainAxisSize.min,
                  children: [
                    Text(
                      existing == null ? t('addRoute') : t('editRoute'),
                      style: const TextStyle(
                        fontSize: 17,
                        fontWeight: FontWeight.w700,
                      ),
                    ),
                    const SizedBox(height: _s10),
                    _appleFormCard(ctx, [
                      _appleFieldRow(
                        ctx,
                        label: t('routeName'),
                        controller: nameCtl,
                      ),
                      _appleFieldRow(
                        ctx,
                        label: t('routeDomains'),
                        controller: domainCtl,
                        minLines: 1,
                        maxLines: 4,
                        keyboardType: TextInputType.url,
                        hint: t('routeDomainsHint'),
                      ),
                      _appleFieldRow(
                        ctx,
                        label: t('routeCidrs'),
                        controller: cidrCtl,
                        minLines: 1,
                        maxLines: 3,
                        hint: t('routeCidrsHint'),
                      ),
                    ]),
                    const SizedBox(height: _s10),
                    _sheetCard(ctx, [
                      _row(
                        ctx,
                        icon: Icons.apps_outlined,
                        title: t('routeApps'),
                        subtitle: apps.isEmpty
                            ? t('routeAppsHint')
                            : t('appsN').replaceAll('%d', '${apps.length}'),
                        onTap: () async {
                          final picked = await _pickApps(ctx, apps);
                          if (picked != null) {
                            setSheet(() => apps = picked);
                          }
                        },
                      ),
                    ]),
                    const SizedBox(height: _s10),
                    _appleFormCard(ctx, [
                      _appleFieldRow(
                        ctx,
                        label: t('routePorts'),
                        controller: portCtl,
                        hint: t('routePortsHint'),
                      ),
                    ]),
                    if (ruleSetUrl.isNotEmpty || ruleSetName.isNotEmpty) ...[
                      const SizedBox(height: _s10),
                      Text(
                        '${t('ruleSetLabel')} ${ruleSetName.isNotEmpty ? ruleSetName : ruleSetUrl.split('/').last}',
                        style: TextStyle(
                          fontSize: 12,
                          color: cs.onSurfaceVariant,
                        ),
                      ),
                    ],
                    const SizedBox(height: _s16),
                    Text(
                      t('routeNetwork'),
                      style: TextStyle(
                        fontSize: 13,
                        color: cs.onSurfaceVariant,
                      ),
                    ),
                    const SizedBox(height: _s6),
                    _chips(
                      [('all', t('netAll')), ('tcp', 'TCP'), ('udp', 'UDP')],
                      network,
                      (v) => setSheet(() => network = v),
                    ),
                    const SizedBox(height: _s10),
                    Text(
                      t('routeAction'),
                      style: TextStyle(
                        fontSize: 13,
                        color: cs.onSurfaceVariant,
                      ),
                    ),
                    const SizedBox(height: _s6),
                    _actionChips(action, (v) => setSheet(() => action = v)),
                    const SizedBox(height: _s16),
                    SizedBox(
                      width: double.infinity,
                      child: FilledButton(
                        onPressed: () async {
                          List<String> lines(String s) => s
                              .split(RegExp(r'[\n,;]+'))
                              .map((e) => e.trim())
                              .where((e) => e.isNotEmpty)
                              .toList();
                          final rule = {
                            'id': '${r['id'] ?? ''}',
                            'name': nameCtl.text.trim(),
                            'enabled': r['enabled'] != false,
                            'action': action,
                            'network': network,
                            'domains': lines(domainCtl.text),
                            'cidrs': lines(cidrCtl.text),
                            'apps': apps.toList(),
                            'ports': lines(portCtl.text),
                            'ruleSetUrl': ruleSetUrl,
                            'ruleSetFile': '${r['ruleSetFile'] ?? ''}',
                            'ruleSetName': ruleSetName,
                          };
                          try {
                            await _call('saveCustomRoute', {
                              'rule': jsonEncode(rule),
                            });
                            await _refresh();
                            if (ctx.mounted) Navigator.pop(ctx);
                            if (context.mounted) _toast(context, t('saved'));
                          } catch (e) {
                            // 非法输入不保存，窗口留着改
                            if (ctx.mounted) _toast(ctx, '$e');
                          }
                        },
                        child: Text(t('save')),
                      ),
                    ),
                  ],
                ),
              ),
            ),
          ),
        );
      },
    );
  }

  /// 选应用：复用代理范围列表缓存，搜索+勾选，保存回编辑窗。
  Future<Set<String>?> _pickApps(
    BuildContext context,
    Set<String> initial,
  ) async {
    var apps = _appsCache ?? const <dynamic>[];
    final selected = {...initial};
    var query = '';
    var loading = _appsCache == null;
    return _showProwlSheet<Set<String>>(
      context: context,
      isScrollControlled: true,
      showDragHandle: true,
      builder: (ctx) {
        final cs = Theme.of(ctx).colorScheme;
        return StatefulBuilder(
          builder: (ctx, setSheet) {
            if (loading) {
              _call('getInstalledApps')
                  .then((r) {
                    final fresh = r is List ? r : const <dynamic>[];
                    _appsCache = fresh;
                    if (ctx.mounted) {
                      setSheet(() {
                        apps = fresh;
                        loading = false;
                      });
                    }
                  })
                  .catchError((_) {
                    if (ctx.mounted) setSheet(() => loading = false);
                    return null;
                  });
            }
            final q = query.trim().toLowerCase();
            final filtered = [
              for (final a in apps)
                if (q.isEmpty ||
                    '${(a as Map)['name']}'.toLowerCase().contains(q) ||
                    '${a['package']}'.toLowerCase().contains(q))
                  a,
            ];
            return SafeArea(
              child: SizedBox(
                height: MediaQuery.sizeOf(ctx).height * 0.8,
                child: Padding(
                  padding: const EdgeInsets.fromLTRB(_s16, 0, _s16, _s16),
                  child: Column(
                    children: [
                      TextField(
                        onChanged: (v) => setSheet(() => query = v),
                        decoration: InputDecoration(
                          hintText: t('searchApps'),
                          prefixIcon: _optIcon(Icons.search, size: _iconAction),
                        ),
                      ),
                      const SizedBox(height: _s10),
                      Expanded(
                        child: loading
                            ? const Center(child: CircularProgressIndicator())
                            : Card(
                                child: ListView.separated(
                                  itemCount: filtered.length,
                                  separatorBuilder: (_, _) => Divider(
                                    height: 1,
                                    indent: _appRowTextLeft,
                                    color: cs.outlineVariant,
                                  ),
                                  scrollCacheExtent:
                                      const ScrollCacheExtent.pixels(200),
                                  itemBuilder: (context, i) {
                                    final a = filtered[i] as Map;
                                    final pkg = '${a['package']}';
                                    final sel = selected.contains(pkg);
                                    return _appPickRow(
                                      context,
                                      app: a,
                                      selected: sel,
                                      onTap: () => setSheet(
                                        () => sel
                                            ? selected.remove(pkg)
                                            : selected.add(pkg),
                                      ),
                                    );
                                  },
                                ),
                              ),
                      ),
                      const SizedBox(height: _s10),
                      ConstrainedBox(
                        constraints: const BoxConstraints(minHeight: 48),
                        child: Row(
                          crossAxisAlignment: CrossAxisAlignment.center,
                          children: [
                            Expanded(
                              child: Text(
                                t('selectedN')
                                    .replaceAll('%d', '${selected.length}'),
                                maxLines: 1,
                              ),
                            ),
                            FilledButton(
                              onPressed: () => Navigator.pop(ctx, selected),
                              child: Text(t('done'), maxLines: 1),
                            ),
                          ],
                        ),
                      ),
                    ],
                  ),
                ),
              ),
            );
          },
        );
      },
    );
  }
}

/// 动作胶囊三选（代理/直连/屏蔽），卡片与编辑窗共用。
Widget _actionChips(String value, ValueChanged<String> onChanged) => _chips(
  [
    ('proxy', t('actionProxy')),
    ('direct', t('actionDirect')),
    ('block', t('actionBlock')),
  ],
  value,
  onChanged,
);

Widget _chips(
  List<(String, String)> options,
  String value,
  ValueChanged<String> onChanged,
) => Builder(
  builder: (context) {
    final cs = Theme.of(context).colorScheme;
    return Wrap(
      spacing: 8,
      runSpacing: 8,
      children: [
        for (final o in options)
          _PressScale(
            child: ChoiceChip(
              label: Text(o.$2),
              selected: value == o.$1,
              showCheckmark: false,
              selectedColor: cs.primaryContainer,
              labelStyle: TextStyle(
                fontSize: 13,
                height: 1.3,
                color: value == o.$1 ? cs.onPrimaryContainer : cs.onSurface,
              ),
              visualDensity: VisualDensity.comfortable,
              onSelected: (_) => onChanged(o.$1),
            ),
          ),
      ],
    );
  },
);

// ---- 配置页 ----

class ConfigsPage extends StatefulWidget {
  const ConfigsPage({super.key});
  @override
  State<ConfigsPage> createState() => _ConfigsPageState();
}

class _ConfigsPageState extends State<ConfigsPage> {
  bool _edit = false;
  final _selected = <String>{};
  String _barSig = '';

  @override
  void dispose() {
    if (_bottomBarOverride.value != null) {
      Future.microtask(() => _bottomBarOverride.value = null);
    }
    super.dispose();
  }

  void _exitEdit() {
    setState(() {
      _edit = false;
      _selected.clear();
    });
  }

  /// 多选栏发布给 Shell 占导航栏位置（同一位置同一形态替换，
  /// 不再浮一层叠罗汉）；退出多选置空恢复导航栏。
  void _schedulePublish(List configs, Snap snap) {
    final cs = Theme.of(context).colorScheme;
    final sig = _edit
        ? '${_selected.length}/${configs.length}/'
              '${cs.primary.toARGB32()}'
        : '';
    if (sig == _barSig) return;
    _barSig = sig;
    WidgetsBinding.instance.addPostFrameCallback((_) {
      if (!mounted) return;
      _bottomBarOverride.value = _edit ? _multiBar(configs, snap) : null;
    });
  }

  Widget _multiBar(List configs, Snap snap) {
    final cs = Theme.of(context).colorScheme;
    final allSelected =
        configs.isNotEmpty && _selected.length >= configs.length;
    return SafeArea(
      top: false,
      child: Padding(
        padding: const EdgeInsets.fromLTRB(_s16, _s6, _s16, _s10),
        child: Container(
          height: 64,
          decoration: BoxDecoration(
            color: cs.surfaceContainerLowest,
            borderRadius: BorderRadius.circular(32),
            border: Border.all(color: cs.outlineVariant),
          ),
          child: Row(
            children: [
              Expanded(
                child: Center(
                  child: TextButton(
                    onPressed: () => setState(() {
                      if (allSelected) {
                        _selected.clear();
                      } else {
                        _selected
                          ..clear()
                          ..addAll(
                            configs.map((c) => (c as Map)['id'] as String),
                          );
                      }
                    }),
                    child: Text(
                      allSelected ? t('deselectAll') : t('selectAll'),
                      maxLines: 1,
                    ),
                  ),
                ),
              ),
              Expanded(
                child: Text(
                  t('selectedN').replaceAll('%d', '${_selected.length}'),
                  maxLines: 1,
                  textAlign: TextAlign.center,
                ),
              ),
              Expanded(
                child: Center(
                  child: TextButton(
                    onPressed: _selected.isEmpty
                        ? null
                        : () async {
                            await _call('deleteConfigs', {
                              'ids': _selected.toList(),
                            });
                            if (!mounted) return;
                            _exitEdit();
                            await _refresh();
                          },
                    child: Text(
                      t('delete'),
                      maxLines: 1,
                      style: TextStyle(
                        color: _selected.isEmpty
                            ? cs.onSurfaceVariant.withValues(alpha: 0.5)
                            : cs.error,
                      ),
                    ),
                  ),
                ),
              ),
            ],
          ),
        ),
      ),
    );
  }

  @override
  Widget build(BuildContext context) {
    // 返回键先退出多选，不退出 app
    return PopScope(
      canPop: !_edit,
      onPopInvokedWithResult: (didPop, _) {
        if (!didPop && _edit) _exitEdit();
      },
      child: ValueListenableBuilder<Snap>(
        valueListenable: _snap,
        builder: (context, snap, _) {
          final configs = snap.list('configs');
          if (_edit) {
            // snapshot 重建后剔除已不存在的 id，多选状态不幽灵
            final ids = configs.map((c) => (c as Map)['id']).toSet();
            _selected.retainWhere(ids.contains);
          }
          _schedulePublish(configs, snap);
          final w = MediaQuery.sizeOf(context).width;
          final simple = _snap.value.integer('themeStyle') == 2;
          // 简洁大留白：边距与组间距放大
          final hPad =
              (w > 720 ? 32.0 : (w > 520 ? 24.0 : _s16)) + (simple ? 8 : 0);
          final floating = _floatingNav(snap);
          // 导入卡置顶固定可见，配置列表在下独立滚动——配置越加
          // 越多也不把导入入口顶出屏幕。多选态隐藏导入卡，
          // 顶部右上「完成」退出（统一多选模板）。
          return Column(
            children: [
              Padding(
                padding: EdgeInsets.fromLTRB(hPad, _s10, hPad, 0),
                child: _edit
                    ? Row(
                        children: [
                          const Spacer(),
                          TextButton(
                            onPressed: _exitEdit,
                            child: Text(t('done')),
                          ),
                        ],
                      )
                    : _card(context, [
                        _row(
                          context,
                          icon: Icons.folder_open_outlined,
                          title: t('importFile'),
                          onTap: () => importFileAction(context),
                        ),
                        _row(
                          context,
                          icon: Icons.content_paste,
                          title: t('importClipboard'),
                          onTap: () => importPasteAction(context),
                        ),
                        _row(
                          context,
                          icon: Icons.link,
                          title: t('importUrl'),
                          onTap: () => importLinkAction(context),
                        ),
                      ]),
              ),
              Expanded(
                // 下拉刷新（正常刷新指示器）：真更新全部订阅+列表
                // 原地刷新；多选态禁用，不与长按多选/底栏滑动打架。
                child: _edit
                    ? _configList(context, snap, configs, hPad, floating)
                    : RefreshIndicator(
                        onRefresh: () async {
                          try {
                            final r = await _call('updateAllSubscriptions');
                            await _refresh();
                            if (context.mounted && r is String) {
                              _toast(context, r);
                            }
                          } catch (e) {
                            await _refresh();
                            if (context.mounted) _toast(context, '$e');
                          }
                        },
                        child: _configList(
                          context,
                          snap,
                          configs,
                          hPad,
                          floating,
                        ),
                      ),
              ),
            ],
          );
        },
      ),
    );
  }

  Widget _configList(
    BuildContext context,
    Snap snap,
    List configs,
    double hPad,
    bool floating,
  ) {
    // 分类分组卡：订阅组在上、本地组在下，空组不显；
    // 多选跨组（全选=全部配置，计数跨组累计）。
    // 虚拟化：扁平条目（组头/行/间隔）ListView.builder 懒构建，
    // 行用 _cardSegment 拼回整卡外观，配置再多不一次建全表。
    final groups = [
      (
        t('subscription'),
        [
          for (final c in configs)
            if ((c as Map)['isSub'] == true) c,
        ],
      ),
      (
        t('localConfig'),
        [
          for (final c in configs)
            if ((c as Map)['isSub'] != true) c,
        ],
      ),
    ];
    // 条目: (类型, 数据, 首行, 末行)
    final entries = <(String, Object?, bool, bool)>[];
    for (final group in groups) {
      if (group.$2.isEmpty) continue;
      entries.add(('header', '${group.$1} · ${group.$2.length}', false, false));
      for (var i = 0; i < group.$2.length; i++) {
        entries.add(('row', group.$2[i], i == 0, i == group.$2.length - 1));
      }
      entries.add(('spacer', null, false, false));
    }
    if (configs.isEmpty) entries.add(('empty', null, false, false));
    return ListView.builder(
      physics: const AlwaysScrollableScrollPhysics(),
      padding: EdgeInsets.fromLTRB(hPad, _s16, hPad, floating ? 128 : _s26 + 8),
      scrollCacheExtent: const ScrollCacheExtent.pixels(200),
      itemCount: entries.length,
      itemBuilder: (context, i) {
        final e = entries[i];
        return switch (e.$1) {
          'header' => Padding(
            padding: const EdgeInsets.only(left: _s6, bottom: 8),
            child: Text(
              e.$2 as String,
              maxLines: 1,
              style: TextStyle(
                fontSize: 13,
                fontWeight: FontWeight.w600,
                color: Theme.of(context).colorScheme.onSurfaceVariant,
              ),
            ),
          ),
          'row' => _Appear(
            key: ValueKey('config-appear-${(e.$2 as Map)['id']}'),
            child: _cardSegment(
              context,
              first: e.$3,
              last: e.$4,
              child: _configRow(context, snap, e.$2 as Map),
            ),
          ),
          'empty' => Column(
            crossAxisAlignment: CrossAxisAlignment.stretch,
            children: [
              if (snap.boolean('legacyInstalled')) ...[
                legacyMigrationCard(context),
                const SizedBox(height: _s16),
              ],
              _card(context, [
                _row(
                  context,
                  icon: Icons.folder_off_outlined,
                  title: t('emptyConfigTitle'),
                  subtitle: t('emptyConfigSub'),
                ),
                Padding(
                  padding: const EdgeInsets.fromLTRB(_s16, 4, _s16, _s16),
                  child: FilledButton.icon(
                    onPressed: () => Navigator.push(
                      context,
                      _route(context, const GuidePage()),
                    ),
                    icon: _optIcon(Icons.auto_awesome_outlined, size: _iconRow),
                    label: Text(t('openGuide')),
                  ),
                ),
              ]),
            ],
          ),
          _ => const SizedBox(height: _s16),
        };
      },
    );
  }

  Widget _configRow(BuildContext context, Snap snap, Map c) {
    final id = c['id'] as String? ?? '';
    final name = c['name'] as String? ?? '';
    final isCurrent = id == snap.str('selectedConfigId');
    final isSub0 = c['isSub'] == true;
    final nodeCount0 = (c['nodeCount'] as num?)?.toInt() ?? 0;
    // 订阅卡化繁为简：名称 + 一行剩余/剩天 + 进度条；
    // 节点数/更新时间/已用/总量/到期日都在编辑页。
    // 本地配置副标题只留节点数（Jamie：字多难看）；
    // 使用中靠右侧对勾+名称加粗，日期在编辑页。
    final subtitle0 = isSub0
        ? _subCardText(c['subInfo'] as String? ?? '')
        : t('nodesN').replaceAll('%d', '$nodeCount0');
    if (_edit) {
      final picked = _selected.contains(id);
      return _row(
        context,
        // 裸勾圆直接替换图标块，不套粉方块双层容器；勾只表示
        // 待删除选中，使用中靠名称加粗区分
        leading: SizedBox(
          width: 32,
          child: Center(child: _checkCircle(context, picked)),
        ),
        title: name,
        subtitle: subtitle0,
        strong: isCurrent,
        picked: picked,
        singleLine: true,
        onTap: () =>
            setState(() => picked ? _selected.remove(id) : _selected.add(id)),
      );
    }
    final isSub = isSub0;
    final ratio = isSub
        ? _parseSubInfo(c['subInfo'] as String? ?? '')?.ratio
        : null;
    final row = _row(
      context,
      icon: isSub ? Icons.cloud_download_outlined : Icons.description_outlined,
      title: name,
      strong: isCurrent,
      subtitle: subtitle0,
      selected: isCurrent,
      singleLine: true,
      trailing: Row(
        mainAxisSize: MainAxisSize.min,
        children: [
          if (isCurrent)
            _optIcon(
              Icons.check,
              size: _iconRow,
              color: Theme.of(context).colorScheme.primary,
            ),
          IconButton(
            icon: _optIcon(Icons.edit_outlined, size: _iconAction),
            tooltip: t('editConfig'),
            onPressed: () => Navigator.push(
              context,
              _route(
                context,
                isSub
                    ? SubscriptionEditPage(config: c)
                    : ConfigEditorPage(config: c),
              ),
            ),
          ),
        ],
      ),
      onTap: () => showConfigSheet(context),
      onLongPress: () => setState(() {
        _edit = true;
        _selected.add(id);
      }),
    );
    if (ratio == null) return row;
    return Column(
      crossAxisAlignment: CrossAxisAlignment.stretch,
      children: [
        row,
        Padding(
          padding: const EdgeInsets.fromLTRB(_s16 + 42, 0, _s16, 10),
          child: ClipRRect(
            borderRadius: BorderRadius.circular(3),
            child: LinearProgressIndicator(
              value: ratio,
              minHeight: 5,
              backgroundColor: Theme.of(context)
                  .colorScheme
                  .surfaceContainerHigh,
            ),
          ),
        ),
      ],
    );
  }
}

/// 短时间：今天只显时分，今年显月-日 时分（秋风更新状态用）。
String _fmtTimeShort(int ms) {
  if (ms <= 0) return '';
  final d = DateTime.fromMillisecondsSinceEpoch(ms);
  final now = DateTime.now();
  String two(int v) => v.toString().padLeft(2, '0');
  final hm = '${two(d.hour)}:${two(d.minute)}';
  if (d.year == now.year && d.month == now.month && d.day == now.day) {
    return hm;
  }
  if (d.year == now.year) return '${two(d.month)}-${two(d.day)} $hm';
  return '${d.year}-${two(d.month)}-${two(d.day)}';
}

String _fmtTime(int ms) {
  if (ms <= 0) return t('subNever');
  final d = DateTime.fromMillisecondsSinceEpoch(ms);
  String two(int v) => v.toString().padLeft(2, '0');
  return '${d.year}-${two(d.month)}-${two(d.day)} ${two(d.hour)}:${two(d.minute)}';
}

class _SubInfo {
  final int used;
  final int total;
  final int remain;
  final int expire;
  final int resetDays;
  const _SubInfo(
    this.used,
    this.total,
    this.remain,
    this.expire,
    this.resetDays,
  );
  double? get ratio => total > 0 ? safeClampD(used / total, 0.0, 1.0) : null;
}

_SubInfo? _parseSubInfo(String info) {
  if (info.isEmpty) return null;
  final map = <String, int>{};
  for (final part in info.split(';')) {
    final kv = part.trim().split('=');
    if (kv.length == 2) {
      map[kv[0].trim()] = int.tryParse(kv[1].trim()) ?? 0;
    }
  }
  if (map.isEmpty) return null;
  final used = (map['upload'] ?? 0) + (map['download'] ?? 0);
  var total = map['total'] ?? 0;
  var remain = map['remain'] ?? -1;
  if (remain < 0 && total > 0) remain = safeClampI(total - used, 0, total);
  if (total == 0 && remain > 0 && used > 0) total = remain + used;
  final expire = map['expire'] ?? 0;
  final resetDays = map['resetDays'] ?? -1;
  if (used == 0 && total == 0 && remain < 0 && expire == 0 && resetDays < 0) {
    return null;
  }
  return _SubInfo(used, total, remain, expire, resetDays);
}

String _gb(int bytes) =>
    '${(bytes / 1024 / 1024 / 1024).toStringAsFixed(1)} GB';

/// 订阅卡一行：剩余流量 · 剩天数，不废话。
String _subCardText(String info) {
  final si = _parseSubInfo(info);
  if (si == null) return '';
  final parts = <String>[];
  if (si.remain >= 0) {
    parts.add('${t('subRemain')} ${_gb(si.remain)}');
  } else if (si.used > 0 && si.total == 0) {
    parts.add('${t('subRemain')} ${t('subUnlimited')}');
  }
  if (si.expire > 0) {
    final d = DateTime.fromMillisecondsSinceEpoch(si.expire * 1000);
    final days = d.difference(DateTime.now()).inDays;
    parts.add(
      days < 0 ? t('subExpired') : t('subDaysLeft').replaceAll('%d', '$days'),
    );
  }
  return parts.join(' · ');
}

/// 编辑页订阅信息卡（v0.46 排版，Jamie：一线条一大进度条
/// 一线条太丑）：独立卡、无分割线、细进度条，剩余/已用/
/// 到期/重置各一行标签+值对齐，呼吸感。
Widget? _subInfoCard(BuildContext context, String info) {
  final si = _parseSubInfo(info);
  if (si == null) return null;
  final cs = Theme.of(context).colorScheme;
  final rows = <(String, String)>[];
  if (si.remain >= 0) {
    rows.add((t('subRemain'), _gb(si.remain)));
  } else if (si.used > 0 && si.total == 0) {
    rows.add((t('subRemain'), t('subUnlimited')));
  }
  if (si.total > 0) {
    rows.add((t('subUsed'), '${_gb(si.used)} / ${_gb(si.total)}'));
  } else if (si.used > 0 && si.remain < 0) {
    rows.add((t('subUsed'), _gb(si.used)));
  }
  if (si.expire > 0) {
    final d = DateTime.fromMillisecondsSinceEpoch(si.expire * 1000);
    String two(int v) => v.toString().padLeft(2, '0');
    final date = '${d.year}-${two(d.month)}-${two(d.day)}';
    final days = d.difference(DateTime.now()).inDays;
    rows.add((
      t('subExpire'),
      days < 0
          ? '$date · ${t('subExpired')}'
          : '$date · ${t('subDaysLeft').replaceAll('%d', '$days')}',
    ));
  }
  if (si.resetDays >= 0) {
    rows.add((
      t('subReset'),
      t('subResetDays').replaceAll('%d', '${si.resetDays}'),
    ));
  }
  if (rows.isEmpty) return null;
  return Card(
    child: Padding(
      padding: const EdgeInsets.fromLTRB(_s16, 14, _s16, 14),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Row(
            children: [
              _optIcon(
                Icons.pie_chart_outline,
                size: _iconRow,
                color: cs.primary,
              ),
              const SizedBox(width: 8),
              Text(
                t('subInfo'),
                style: const TextStyle(
                  fontSize: 15,
                  height: 1.3,
                  fontWeight: FontWeight.w600,
                ),
              ),
            ],
          ),
          if (si.ratio != null) ...[
            const SizedBox(height: 12),
            ClipRRect(
              borderRadius: BorderRadius.circular(999),
              child: LinearProgressIndicator(
                value: si.ratio,
                minHeight: 3,
                backgroundColor: cs.surfaceContainerHigh,
              ),
            ),
          ],
          const SizedBox(height: 6),
          for (final (label, value) in rows)
            Padding(
              padding: const EdgeInsets.symmetric(vertical: 5),
              child: Row(
                crossAxisAlignment: CrossAxisAlignment.baseline,
                textBaseline: TextBaseline.alphabetic,
                children: [
                  Text(
                    label,
                    style: TextStyle(
                      fontSize: 13,
                      height: 1.3,
                      color: cs.onSurfaceVariant,
                    ),
                  ),
                  const SizedBox(width: 16),
                  Expanded(
                    child: Text(
                      value,
                      textAlign: TextAlign.right,
                      style: const TextStyle(
                        fontSize: 14,
                        height: 1.3,
                        fontWeight: FontWeight.w500,
                        fontFeatures: [FontFeature.tabularFigures()],
                      ),
                    ),
                  ),
                ],
              ),
            ),
        ],
      ),
    ),
  );
}

/// 订阅编辑：名称/URL/自动更新/间隔/信任，立即更新，编辑内容。
class SubscriptionEditPage extends StatefulWidget {
  final Map config;
  const SubscriptionEditPage({super.key, required this.config});
  @override
  State<SubscriptionEditPage> createState() => _SubscriptionEditPageState();
}

class _SubscriptionEditPageState extends State<SubscriptionEditPage> {
  late final _name = TextEditingController(
    text: widget.config['name'] as String? ?? '',
  );
  late final _url = TextEditingController(
    text: widget.config['url'] as String? ?? '',
  );
  late final _interval = TextEditingController(
    text: '${(widget.config['intervalMin'] as num?)?.toInt() ?? 1440}',
  );
  late bool _auto = widget.config['autoUpdate'] == true;
  late final bool _trust = widget.config['trust'] == true;
  late final bool _rawMode = widget.config['rawMode'] == true;
  bool _busy = false;
  bool _urlVisible = false;

  Future<void> _save({bool silent = false}) async {
    try {
      await _call('saveSubscription', {
        'id': widget.config['id'],
        'name': _name.text.trim(),
        'url': _url.text.trim(),
        'autoUpdate': _auto,
        'intervalMin': int.tryParse(_interval.text.trim()) ?? 1440,
        'trust': _trust,
        'rawMode': _rawMode,
      });
      await _refresh();
      if (mounted && !silent) _toast(context, t('saved'));
    } catch (e) {
      if (mounted) _toast(context, '$e');
    }
  }

  @override
  Widget build(BuildContext context) {
    final c = widget.config;
    final infoCard = _subInfoCard(context, c['subInfo'] as String? ?? '');
    return Scaffold(
      appBar: AppBar(
        leading: _backButton(context),
        title: Text(t('subscription')),
        elevation: 0,
        actions: [
          IconButton(
            icon: _optIcon(Icons.check, size: _iconAction),
            tooltip: t('save'),
            onPressed: _save,
          ),
        ],
      ),
      body: _page([
        _card(context, [
          _row(
            context,
            icon: Icons.check_circle_outline,
            title: c['id'] == _snap.value.str('selectedConfigId')
                ? t('currentConfig')
                : t('useConfig'),
            strong: c['id'] == _snap.value.str('selectedConfigId'),
            selected: c['id'] == _snap.value.str('selectedConfigId'),
            trailing: c['id'] == _snap.value.str('selectedConfigId')
                ? _optIcon(
                    Icons.check,
                    size: _iconRow,
                    color: Theme.of(context).colorScheme.primary,
                  )
                : guideArrow(context),
            onTap: c['id'] == _snap.value.str('selectedConfigId')
                ? null
                : () async {
                    await _call('selectConfig', {'id': c['id']});
                    await _refresh();
                    if (!context.mounted) return;
                    setState(() {});
                  },
          ),
        ]),
        _appleFormCard(context, [
          _appleFieldRow(context, label: t('subName'), controller: _name),
          _appleFieldRow(
            context,
            label: t('subUrl'),
            controller: _url,
            keyboardType: TextInputType.url,
            obscureText: !_urlVisible,
            suffix: Row(
              mainAxisSize: MainAxisSize.min,
              children: [
                IconButton(
                  tooltip: _urlVisible ? t('hide') : t('show'),
                  visualDensity: VisualDensity.compact,
                  icon: _optIcon(
                    _urlVisible
                        ? Icons.visibility_off_outlined
                        : Icons.visibility_outlined,
                    size: _iconRow,
                  ),
                  onPressed: () => setState(() => _urlVisible = !_urlVisible),
                ),
                IconButton(
                  tooltip: t('copy'),
                  visualDensity: VisualDensity.compact,
                  icon: _optIcon(Icons.content_copy, size: _iconRow),
                  onPressed: () async {
                    await Clipboard.setData(
                      ClipboardData(text: _url.text.trim()),
                    );
                    if (context.mounted) _toast(context, t('copied'));
                  },
                ),
              ],
            ),
          ),
          _appleFieldRow(
            context,
            label: t('subInterval'),
            controller: _interval,
            keyboardType: TextInputType.number,
            textAlign: TextAlign.end,
            suffix: Padding(
              padding: const EdgeInsets.only(left: 8),
              child: Text(
                t('minutesUnit'),
                maxLines: 1,
                style: TextStyle(
                  fontSize: 13,
                  height: 1.3,
                  color: Theme.of(context).colorScheme.onSurfaceVariant,
                ),
              ),
            ),
          ),
        ]),
        _card(context, [
          _switchRow(
            context,
            icon: Icons.autorenew,
            title: t('subAuto'),
            value: _auto,
            onChanged: (v) {
              setState(() => _auto = v);
              _save(silent: true);
            },
          ),
          _row(
            context,
            icon: Icons.hub_outlined,
            title: t('nodeCount'),
            value: '${(c['nodeCount'] as num?)?.toInt() ?? 0}',
          ),
          _row(
            context,
            icon: Icons.schedule_outlined,
            title: t('subLastUpdate'),
            value: _fmtTime((c['lastUpdate'] as num?)?.toInt() ?? 0),
          ),
          _row(
            context,
            icon: Icons.data_usage_outlined,
            title: t('subSize'),
            value: _bytes((c['size'] as num?)?.toInt() ?? 0),
          ),
          _row(
            context,
            icon: Icons.refresh,
            title: t('subUpdateNow'),
            onTap: _busy
                ? null
                : () async {
                    setState(() => _busy = true);
                    try {
                      await _save();
                      final r = await _call('updateSubscription', {
                        'id': c['id'],
                      });
                      await _refresh();
                      if (context.mounted && r is String) _toast(context, r);
                    } catch (e) {
                      if (context.mounted) _toast(context, '$e');
                    } finally {
                      if (mounted) setState(() => _busy = false);
                    }
                  },
          ),
          _row(
            context,
            icon: Icons.edit_outlined,
            title: t('editContent'),
            subtitle: t('subEditWarn'),
            guide: true,
            onTap: () => Navigator.push(
              context,
              _route(context, ConfigEditorPage(config: c)),
            ),
          ),
        ]),
        ?infoCard,
      ]),
    );
  }
}

/// JSON 配置编辑器：等宽、查找、格式化、保存前 libbox 校验。
class ConfigEditorPage extends StatefulWidget {
  final Map config;
  const ConfigEditorPage({super.key, required this.config});
  @override
  State<ConfigEditorPage> createState() => _ConfigEditorPageState();
}

class _ConfigEditorPageState extends State<ConfigEditorPage> {
  final _text = TextEditingController();
  final _find = TextEditingController();
  final _name = TextEditingController();
  bool _loaded = false;
  bool _busy = false;
  String _error = '';
  late bool _rawMode = widget.config['rawMode'] == true;

  @override
  void initState() {
    super.initState();
    _name.text = widget.config['name'] as String? ?? '';
    _load();
  }

  Future<void> _load() async {
    try {
      final r = await _call('getConfigContent', {'id': widget.config['id']});
      if (mounted) {
        setState(() {
          _text.text = r as String? ?? '';
          _loaded = true;
        });
      }
    } catch (e) {
      if (mounted) setState(() => _error = '$e');
    }
  }

  void _format() {
    try {
      final decoded = jsonDecode(_text.text);
      setState(() {
        _text.text = const JsonEncoder.withIndent('  ').convert(decoded);
        _error = '';
      });
    } catch (e) {
      setState(() => _error = '$e');
    }
  }

  void _findNext() {
    final q = _find.text;
    if (q.isEmpty) return;
    final start = safeClampI(_text.selection.end, 0, _text.text.length);
    var idx = _text.text.indexOf(q, start);
    if (idx < 0) idx = _text.text.indexOf(q);
    if (idx >= 0) {
      _text.selection = TextSelection(
        baseOffset: idx,
        extentOffset: idx + q.length,
      );
    }
  }

  Future<void> _save() async {
    setState(() {
      _busy = true;
      _error = '';
    });
    try {
      if (_name.text.trim().isNotEmpty &&
          _name.text.trim() != widget.config['name']) {
        await _call('renameConfig', {
          'id': widget.config['id'],
          'name': _name.text.trim(),
        });
      }
      final r = await _call('saveConfigContent', {
        'id': widget.config['id'],
        'content': _text.text,
      });
      await _refresh();
      if (mounted) {
        _toast(context, r is String ? r : t('saved'));
        Navigator.pop(context);
      }
    } catch (e) {
      if (mounted) setState(() => _error = '$e');
    } finally {
      if (mounted) setState(() => _busy = false);
    }
  }

  @override
  Widget build(BuildContext context) {
    final cs = Theme.of(context).colorScheme;
    final isSub = widget.config['isSub'] == true;
    return Scaffold(
      appBar: AppBar(
        leading: _backButton(context),
        title: Text(t('editConfig')),
        elevation: 0,
        actions: [
          IconButton(
            icon: _optIcon(Icons.format_align_left, size: _iconAction),
            tooltip: t('formatJson'),
            onPressed: _loaded ? _format : null,
          ),
          IconButton(
            icon: _optIcon(Icons.check, size: _iconAction),
            tooltip: t('save'),
            onPressed: _loaded && !_busy ? _save : null,
          ),
        ],
      ),
      body: Padding(
        padding: const EdgeInsets.all(_s16),
        child: Column(
          children: [
            _card(context, [
              _row(
                context,
                icon: Icons.check_circle_outline,
                title:
                    widget.config['id'] == _snap.value.str('selectedConfigId')
                    ? t('currentConfig')
                    : t('useConfig'),
                strong:
                    widget.config['id'] == _snap.value.str('selectedConfigId'),
                selected:
                    widget.config['id'] == _snap.value.str('selectedConfigId'),
                onTap:
                    widget.config['id'] == _snap.value.str('selectedConfigId')
                    ? null
                    : () async {
                        await _call('selectConfig', {
                          'id': widget.config['id'],
                        });
                        await _refresh();
                        if (!context.mounted) return;
                        setState(() {});
                      },
              ),
            ]),
            const SizedBox(height: _s10),
            _appleFormCard(context, [
              _appleFieldRow(context, label: t('subName'), controller: _name),
            ]),
            const SizedBox(height: 6),
            Align(
              alignment: Alignment.centerLeft,
              child: Text(
                '${t('nodesN').replaceAll('%d', '${(widget.config['nodeCount'] as num?)?.toInt() ?? 0}')}'
                ' · ${t('subLastUpdate')} '
                '${_fmtTime(((widget.config['updated'] as num?)?.toInt() ?? 0))}',
                maxLines: 1,
                overflow: TextOverflow.ellipsis,
                style: TextStyle(fontSize: 13, color: cs.onSurfaceVariant),
              ),
            ),
            const SizedBox(height: _s10),
            // 每一个配置默认托管生成，本地 JSON 也一样：
            // 节点照取、规则我们生成；原样只作手动选项。
            segmentedCapsule<bool>(
              options: [(false, t('managedMode')), (true, t('rawMode'))],
              selected: _rawMode,
              onChanged: (v) async {
                setState(() => _rawMode = v);
                try {
                  await _call('setConfigMode', {
                    'id': widget.config['id'],
                    'rawMode': v,
                  });
                  await _refresh();
                } catch (e) {
                  if (context.mounted) _toast(context, '$e');
                }
              },
            ),
            const SizedBox(height: 6),
            Align(
              alignment: Alignment.centerLeft,
              child: Text(
                _rawMode ? t('rawModeSub') : t('managedModeSub'),
                style: TextStyle(fontSize: 13, color: cs.onSurfaceVariant),
              ),
            ),
            const SizedBox(height: _s10),
            TextField(
              controller: _find,
              decoration: InputDecoration(
                hintText: t('find'),
                prefixIcon: _optIcon(Icons.search, size: _iconAction),
                suffixIcon: IconButton(
                  icon: _optIcon(Icons.keyboard_arrow_down, size: _iconAction),
                  onPressed: _findNext,
                ),
              ),
              onSubmitted: (_) => _findNext(),
            ),
            if (isSub) ...[
              const SizedBox(height: _s10),
              Row(
                children: [
                  _optIcon(
                    Icons.info_outline,
                    size: _iconRow,
                    color: cs.primary,
                  ),
                  const SizedBox(width: _s6),
                  Expanded(child: Text(t('subEditWarn'))),
                ],
              ),
            ],
            if (_error.isNotEmpty) ...[
              const SizedBox(height: _s10),
              Text(_error, style: TextStyle(color: cs.error)),
            ],
            const SizedBox(height: _s10),
            Expanded(
              child: _loaded
                  ? TextField(
                      controller: _text,
                      maxLines: null,
                      expands: true,
                      keyboardType: TextInputType.multiline,
                      style: const TextStyle(
                        fontFamily: 'monospace',
                        fontSize: 13,
                        height: 1.4,
                      ),
                      decoration: const InputDecoration(
                        alignLabelWithHint: true,
                      ),
                    )
                  : const Center(child: CircularProgressIndicator()),
            ),
          ],
        ),
      ),
    );
  }
}

// ---- 设置页（数据并入设置） ----

/// 分组标题一处样式（设置/关于同档）。
Widget _sectionTitle(BuildContext context, String title) => Padding(
  padding: const EdgeInsets.fromLTRB(_s6, _s6, _s6, 2),
  child: Text(
    title,
    maxLines: 1,
    style: TextStyle(
      fontSize: 13,
      fontWeight: FontWeight.w700,
      color: Theme.of(context).colorScheme.onSurfaceVariant,
    ),
  ),
);

/// 当前软件图标统一组件：桌面/关于/设置/外观同一款。
class _AppIconBox extends StatelessWidget {
  const _AppIconBox({
    required this.style,
    required this.iconColor,
    this.size = 48,
    this.selected = false,
  });
  final int style;
  final Color iconColor;
  final double size;
  final bool selected;
  @override
  Widget build(BuildContext context) {
    final cs = Theme.of(context).colorScheme;
    const bgs = [
      Colors.white,
      Color(0xFF111827),
      Colors.white,
      Color(0xFF12263A),
      Color(0xFF2563EB),
      Color(0xFF0A0A0A),
      Color(0xFFD9F7E8),
      Color(0xFFE9E4FF),
      Color(0xFFFF6B57),
      Colors.white,
      Color(0xFF112035),
      Color(0xFF2464EC),
      Color(0xFF111113),
      Color(0xFFD0FAE4),
      Color(0xFFEDEAFF),
      Color(0xFFFF6B57),
    ];
    final glyph = switch (style) {
      0 => _CatIcon(size: size * 0.75, color: iconColor, pawFill: Colors.white),
      1 => _CatIcon(size: size * 0.75, color: Colors.white),
      2 => _CatIcon(
        size: size * 0.75,
        color: Color(0xFF12263A),
        pawFill: Colors.white,
      ),
      3 => _CatIcon(
        size: size * 0.75,
        color: Colors.white,
        signalColor: Color(0xFF14C8B8),
      ),
      4 => _FilledCatIcon(
        size: size * 0.84,
        fill: Colors.white,
        face: Color(0xFF93C5FD),
      ),
      5 => _CatIcon(
        size: size * 0.75,
        color: Color(0xFFF5B921),
        signalColor: Color(0xFFF5B921),
      ),
      6 => _CatIcon(
        size: size * 0.75,
        color: Color(0xFF064E3B),
        pawFill: Color(0xFFD9F7E8),
      ),
      7 => _FilledCatIcon(
        size: size * 0.84,
        fill: Color(0xFF4C1D95),
        face: Color(0xFFA78BFA),
      ),
      8 => _CatIcon(
        size: size * 0.75,
        color: Colors.white,
        signalColor: Color(0xFFFFD166),
      ),
      _ => Image.asset(
        'assets/icons/${const ['classic', 'deepsea', 'signalblue', 'blackgold', 'mint', 'lavender', 'coral'][style - 9]}.png',
        width: size,
        height: size,
        fit: BoxFit.cover,
      ),
    };
    // 四角无残影：整盒抗锯齿裁剪，边框走前景层同半径，
    // 图形按盒尺寸等比绘制，不缩放固定画布留接缝。
    return AnimatedContainer(
      duration: ProwlMotion.of(context, ProwlMotion.fast),
      curve: ProwlMotion.emphasized,
      width: size,
      height: size,
      clipBehavior: Clip.antiAlias,
      decoration: BoxDecoration(
        color: bgs[style.clamp(0, 15)],
        borderRadius: BorderRadius.circular(size * 0.27),
      ),
      foregroundDecoration: BoxDecoration(
        borderRadius: BorderRadius.circular(size * 0.27),
        border: Border.all(
          width: selected ? 2.5 : 1,
          color: selected ? cs.primary : cs.outlineVariant,
        ),
      ),
      child: Center(child: glyph),
    );
  }
}

class SettingsPage extends StatelessWidget {
  const SettingsPage({super.key});
  @override
  Widget build(BuildContext context) {
    return ValueListenableBuilder<Snap>(
      valueListenable: _snap,
      builder: (context, snap, _) {
        final counts = connActiveCounts(snap);
        final tcp = counts.tcp, udp = counts.udp;
        final cs = Theme.of(context).colorScheme;
        Widget rateCol(String label, int bps) => Expanded(
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              Text(
                label,
                maxLines: 1,
                style: TextStyle(fontSize: 13, color: cs.onSurfaceVariant),
              ),
              const SizedBox(height: 4),
              FittedBox(
                fit: BoxFit.scaleDown,
                alignment: Alignment.centerLeft,
                child: _AnimatedRate(
                  bps: bps,
                  style: const TextStyle(
                    fontSize: 22,
                    fontWeight: FontWeight.w700,
                    fontFeatures: [FontFeature.tabularFigures()],
                  ),
                ),
              ),
            ],
          ),
        );
        return _pageKeyed('settings', [
          Card(
            child: Padding(
              padding: const EdgeInsets.all(_s16),
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  Row(
                    children: [
                      rateCol('↓ ${t('download')}', snap.integer('downlink')),
                      const SizedBox(width: _s16),
                      rateCol('↑ ${t('upload')}', snap.integer('uplink')),
                    ],
                  ),
                  const SizedBox(height: _s16),
                  Divider(color: cs.outlineVariant),
                  const SizedBox(height: _s10),
                  Row(
                    children: [
                      for (final txt in [
                        '${t('sessionTraffic')} ↓ ${_bytes(snap.integer('downlinkTotal'))}',
                        '↑ ${_bytes(snap.integer('uplinkTotal'))}',
                      ])
                        Expanded(
                          child: FittedBox(
                            fit: BoxFit.scaleDown,
                            alignment: Alignment.centerLeft,
                            child: Text(
                              txt,
                              maxLines: 1,
                              style: TextStyle(
                                fontSize: 13,
                                color: cs.onSurfaceVariant,
                              ),
                            ),
                          ),
                        ),
                    ],
                  ),
                  const SizedBox(height: 4),
                  Text(
                    '${t('activeShort')} ${counts.active} · TCP $tcp · UDP $udp',
                    maxLines: 1,
                    style: TextStyle(fontSize: 12, color: cs.onSurfaceVariant),
                  ),
                ],
              ),
            ),
          ),
          _sectionTitle(context, t('setLookPerm')),
          _card(context, [
            _row(
              context,
              icon: Icons.palette_outlined,
              title: t('appearance'),
              guide: true,
              onTap: () => Navigator.push(
                context,
                _route(context, const AppearancePage()),
              ),
            ),
            _row(
              context,
              icon: Icons.lock_outline,
              title: t('permissions'),
              value:
                  '${snap.list('permissions').where((e) => (e as Map)['granted'] == true).length}/${snap.list('permissions').length}',
              guide: true,
              onTap: () => Navigator.push(
                context,
                _route(context, const PermissionsPage()),
              ),
            ),
          ]),
          _sectionTitle(context, t('setNetwork')),
          _card(context, [
            _row(
              context,
              icon: Icons.verified_user_outlined,
              title: t('insecureTls'),
              trailing: _switch(
                value: snap.boolean('insecureTls'),
                onChanged: (v) async {
                  try {
                    await _call('setInsecureTls', {'value': v});
                    await _refresh();
                  } catch (e) {
                    if (context.mounted) _toast(context, '$e');
                  }
                },
              ),
            ),
            _row(
              context,
              icon: Icons.apps_outlined,
              title: t('perAppBypass'),
              value: '${snap.list('bypassApps').length}',
              guide: true,
              onTap: () =>
                  Navigator.push(context, _route(context, const PerAppPage())),
            ),
            _row(
              context,
              icon: Icons.cloud_sync_outlined,
              title: t('nodeSub'),
              guide: true,
              onTap: () =>
                  Navigator.push(context, _route(context, const NodeSubPage())),
            ),
          ]),
          _sectionTitle(context, t('setKernelNet')),
          _card(context, [
            _row(
              context,
              icon: Icons.hub_outlined,
              title: t('tunSettings'),
              value: snap.str('tunStack').isEmpty
                  ? 'mixed'
                  : snap.str('tunStack'),
              guide: true,
              onTap: () =>
                  Navigator.push(context, _route(context, const TunPage())),
            ),
            _row(
              context,
              icon: Icons.developer_board_outlined,
              title: t('kernel'),
              value: () {
                final name = currentKernelName(
                  snap.list('kernels'),
                  snap.str('kernelId'),
                );
                return name.isEmpty ? '—' : name;
              }(),
              singleLine: true,
              guide: true,
              onTap: () =>
                  Navigator.push(context, _route(context, const KernelPage())),
            ),
          ]),
          _sectionTitle(context, t('setConnDiag')),
          _card(context, [
            _row(
              context,
              icon: Icons.swap_horiz,
              title: t('activity'),
              value: '${counts.active} ${t('connections')}',
              guide: true,
              onTap: () => Navigator.push(
                context,
                _route(context, const ActivityPage()),
              ),
            ),
            _row(
              context,
              icon: Icons.article_outlined,
              title: t('logs'),
              value: snap.boolean('crashUnread') ? t('crashUnread') : null,
              guide: true,
              onTap: () =>
                  Navigator.push(context, _route(context, const LogsHubPage())),
            ),
            _row(
              context,
              icon: Icons.memory,
              title: t('memoryInfo'),
              trailing: const _StableMemoryText(),
            ),
          ]),
          _card(context, [
            _row(
              context,
              icon: Icons.explore_outlined,
              title: t('setupGuide'),
              guide: true,
              onTap: () =>
                  Navigator.push(context, _route(context, const GuidePage())),
            ),
            _row(
              context,
              leading: _AppIconBox(
                style: snap.integer('iconStyle'),
                iconColor: _seedBlue,
                size: 32,
              ),
              title: t('about'),
              value: snap.str('versionName'),
              guide: true,
              onTap: () =>
                  Navigator.push(context, _route(context, const AboutPage())),
            ),
          ]),
          _card(context, [
            _row(
              context,
              icon: Icons.restart_alt,
              title: t('resetDefaults'),
              onTap: () => _resetDefaults(context),
            ),
          ]),
        ]);
      },
    );
  }
}

/// 应用图标解码缓存：base64 只解一次，滚动不重复解码；
/// 代理范围页与活动页共用同一份。
final _iconBytesCache = <String, Uint8List>{};
Uint8List _iconBytes(String b64) {
  final hit = _iconBytesCache[b64];
  if (hit != null) return hit;
  if (_iconBytesCache.length >= 128) _iconBytesCache.clear();
  return _iconBytesCache[b64] = base64Decode(b64);
}

/// 代理范围应用列表缓存：首次加载后留内存，再打开先显
/// 缓存秒开，后台静默刷新比对增删。
List<dynamic>? _appsCache;
String _appsSig(List<dynamic> apps) => apps
    .map((a) {
      final m = a as Map;
      return '${m['package']}|${m['name']}|${m['system']}|'
          '${'${m['icon'] ?? ''}'.length}';
    })
    .join(';');

Widget _appFallback(ColorScheme cs, {double size = 36}) => Container(
  width: size,
  height: size,
  color: cs.primaryContainer.withValues(alpha: 0.75),
  child: Center(
    child: _optIcon(Icons.apps, size: _iconAction, color: cs.primary),
  ),
);

/// 应用选择行统一模板（代理范围页与自定义路由选应用共用
/// 一套几何）：左内边距 16、勾选圆 28、间距 10、应用图标
/// 36、间距 10、名称/包名左缘 = 100，分隔线缩进同为 100；
/// 勾选圆/图标/文字块垂直居中同一中心线，大字体行高自长。
const double _appRowTextLeft = _s16 + _iconCheck + 10 + 36 + 10; // 100

Widget _appPickRow(
  BuildContext context, {
  required Map app,
  required bool selected,
  required VoidCallback onTap,
}) {
  final cs = Theme.of(context).colorScheme;
  final pkg = '${app['package']}';
  final icon = '${app['icon'] ?? ''}';
  return InkWell(
    key: ValueKey('app-row-$pkg'),
    onTap: onTap,
    child: Ink(
      decoration: BoxDecoration(
        color: selected
            ? cs.primaryContainer.withValues(alpha: 0.55)
            : Colors.transparent,
      ),
      child: Padding(
        padding: const EdgeInsets.symmetric(horizontal: _s16, vertical: 8),
        child: Row(
          crossAxisAlignment: CrossAxisAlignment.center,
          children: [
            _checkCircle(context, selected),
            const SizedBox(width: 10),
            ClipRRect(
              borderRadius: BorderRadius.circular(_rChip - 4),
              child: icon.isNotEmpty
                  ? Image.memory(
                      _iconBytes(icon),
                      width: 36,
                      height: 36,
                      cacheWidth: 72,
                      gaplessPlayback: true,
                      errorBuilder: (_, _, _) => _appFallback(cs),
                    )
                  : _appFallback(cs),
            ),
            const SizedBox(width: 10),
            Expanded(
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.start,
                mainAxisAlignment: MainAxisAlignment.center,
                children: [
                  Text(
                    '${app['name']}',
                    maxLines: 1,
                    overflow: TextOverflow.ellipsis,
                    style: const TextStyle(fontSize: 15, height: 1.25),
                  ),
                  const SizedBox(height: 2),
                  Text(
                    pkg,
                    maxLines: 1,
                    overflow: TextOverflow.ellipsis,
                    style: TextStyle(
                      fontSize: 12,
                      height: 1.3,
                      color: cs.onSurfaceVariant,
                    ),
                  ),
                ],
              ),
            ),
          ],
        ),
      ),
    ),
  );
}

/// 连接状态（真实数据判定，不编造）：内核事件只有新建/更新/关闭，
/// 无 TLS/首字节字段。已断开=关闭事件；活跃中=近 5 秒有流量增量；
/// 已联通=收到过下行；无回包=发出上行超 10 秒仍零下行；
/// 连接中=刚建尚无流量；其余未知。
String connStatusKey(Map c, int nowMs) {
  final closedAt = (c['closedAt'] as num?)?.toInt() ?? 0;
  if (closedAt > 0) return 'connClosed';
  final up = (c['uplinkTotal'] as num?) ?? 0;
  final down = (c['downlinkTotal'] as num?) ?? 0;
  final createdAt = (c['createdAt'] as num?)?.toInt() ?? 0;
  final lastActive = (c['lastActiveAt'] as num?)?.toInt() ?? 0;
  if (lastActive > 0 && nowMs - lastActive < 5000 && down > 0) {
    return 'connActive';
  }
  if (down > 0) return 'connConnected';
  final ageMs = createdAt > 0 ? nowMs - createdAt : -1;
  if (up > 0 && ageMs > 10000) return 'connStuck';
  if (ageMs >= 0 && ageMs <= 10000) return 'connConnecting';
  if (up == 0 && down == 0 && ageMs > 10000) return 'connStuck';
  return 'connUnknown';
}

/// 生效判定标签（与官网文档同口径）：mode 0 智能/1 全局/2 直连。
/// 国内判定只认真实证据：命中 cn 规则集/GeoIP cn/.cn 域名/内网，
/// 不凭印象猜站点国籍；无国内证据走节点按国外代理生效，
/// 无国内证据直连只标直连，不冒充绕过大陆。
bool connIsDomestic(Map c) {
  final rule = (c['rule'] as String? ?? '').toLowerCase();
  final domain = (c['domain'] as String? ?? c['destination'] as String? ?? '')
      .toLowerCase()
      .split(':')
      .first;
  return rule.contains('geosite-cn') ||
      rule.contains('geosite cn') ||
      rule.contains('geoip-cn') ||
      rule.contains('geoip cn') ||
      rule.contains('cn-direct') ||
      rule.contains('domain-suffix,cn') ||
      rule.contains('+.cn') ||
      rule.contains('private') ||
      domain.endsWith('.cn');
}

/// 站点气泡（同官网）：拦截/国内网站/国外网站。
String connSiteKey(Map c) {
  final outbound = (c['outbound'] as String? ?? '').toLowerCase();
  if (outbound == 'block') return 'siteBlocked';
  return connIsDomestic(c) ? 'siteDomestic' : 'siteForeign';
}

String connVerdictKey(Map c, int mode) {
  final outbound = (c['outbound'] as String? ?? '').toLowerCase();
  if (outbound == 'block') return 'verdictBlocked';
  if (mode == 1) return 'verdictGlobal';
  if (mode == 2) return 'verdictDirect';
  final domestic = connIsDomestic(c);
  if (outbound == 'direct') {
    return domestic ? 'verdictBypassOk' : 'verdictDirect';
  }
  return domestic ? 'verdictBypassFail' : 'verdictProxyOk';
}

/// 一句人话结论，基于状态与出口真实判定。
String connDiagnosis(Map c, int nowMs) {
  final status = connStatusKey(c, nowMs);
  final outbound = (c['outbound'] as String? ?? '').toLowerCase();
  final zh = _lang() == 0;
  switch (status) {
    case 'connActive':
      return zh ? '正在传输，连接正常' : 'Transferring, connection healthy';
    case 'connConnected':
      return zh ? '已联通，当前空闲' : 'Connected, currently idle';
    case 'connConnecting':
      return zh ? '刚建立，等服务器回数据' : 'Just opened, waiting for reply';
    case 'connStuck':
      if (outbound == 'direct') {
        return zh
            ? '直连无回包，可能被墙或服务器不通，建议走代理'
            : 'Direct with no reply, try via proxy';
      }
      if (outbound == 'block') {
        return zh ? '已被规则屏蔽' : 'Blocked by rule';
      }
      return zh
          ? '已发出但无回包，节点或服务器没回数据，换节点试试'
          : 'Sent but no reply, try another node';
    case 'connClosed':
      return zh ? '连接已结束' : 'Connection ended';
    default:
      return zh ? '状态未知，内核未提供足够数据' : 'Unknown, core data insufficient';
  }
}

/// 时间线一步：标题/明细/时刻/状态（done/active/closed/stuck）。
/// 数据全来自连接快照真实字段，内核不提供的（握手耗时/关闭
/// 原因）不出现，绝不编造数字。
typedef ConnStep = ({String title, String detail, String time, String state});

String _clock(int ms) {
  if (ms <= 0) return '';
  final d = DateTime.fromMillisecondsSinceEpoch(ms);
  String two(int v) => v.toString().padLeft(2, '0');
  return '${two(d.hour)}:${two(d.minute)}:${two(d.second)}';
}

String _dur(int ms) {
  if (ms < 0) ms = 0;
  final sec = ms ~/ 1000;
  if (sec < 60) return '${sec}s';
  if (sec < 3600) return '${sec ~/ 60}m ${sec % 60}s';
  return '${sec ~/ 3600}h ${(sec % 3600) ~/ 60}m';
}

/// 连接时间线组装：规则命中 → 节点 → 连接建立 → 当前状态。
List<ConnStep> connTimeline(Map c, int nowMs) {
  final outbound = c['outbound'] as String? ?? '';
  final rule = c['rule'] as String? ?? '';
  final network = c['network'] as String? ?? '';
  final protocol = c['protocol'] as String? ?? '';
  final createdAt = (c['createdAt'] as num?)?.toInt() ?? 0;
  final closedAt = (c['closedAt'] as num?)?.toInt() ?? 0;
  final lastActive = (c['lastActiveAt'] as num?)?.toInt() ?? 0;
  final up = (c['uplinkTotal'] as num?) ?? 0;
  final down = (c['downlinkTotal'] as num?) ?? 0;
  final delay = (c['delay'] as num?)?.toInt() ?? 0;
  final lower = outbound.toLowerCase();
  final outLabel = lower == 'direct'
      ? 'direct'
      : lower == 'block'
      ? t('actionBlock')
      : outbound;
  final statusKey = connStatusKey(c, nowMs);
  final endMs = closedAt > 0 ? closedAt : nowMs;
  return [
    (
      title: rule.isEmpty ? t('diagDefaultRoute') : rule,
      detail: t('diagRuleHit'),
      time: _clock(createdAt),
      state: 'done',
    ),
    (
      title: outLabel.isEmpty ? t('connUnknown') : outLabel,
      detail:
          '${t('diagNode')}${delay > 0 ? ' · ${t('diagDelay')} $delay ms' : ''}',
      time: '',
      state: 'done',
    ),
    (
      title:
          '${network.isEmpty ? t('connUnknown') : network.toUpperCase()}'
          '${protocol.isEmpty ? '' : ' · $protocol'}',
      detail:
          '${t('diagEstablished')} · ${t('diagDuration')} '
          '${createdAt > 0 ? _dur(endMs - createdAt) : t('connUnknown')}',
      time: _clock(createdAt),
      state: 'done',
    ),
    (
      title: t(statusKey),
      detail:
          '↓${_bytes(down)} ↑${_bytes(up)}'
          '${lastActive > 0 && closedAt == 0 ? ' · ${t('diagLastActive')} ${_dur(nowMs - lastActive)}' : ''}',
      time: _clock(closedAt),
      state: switch (statusKey) {
        'connClosed' => 'closed',
        'connStuck' => 'stuck',
        'connActive' || 'connConnected' => 'active',
        _ => 'done',
      },
    ),
  ];
}

/// DNS 模式如实判定：目标落在 FakeIP 段（198.18.0.0/15 /
/// fc00::/18）才是 FakeIP，其余真实解析，不猜。
String connDnsMode(Map c) {
  final dest = (c['destAddr'] as String? ?? '').toLowerCase();
  final ip = dest.startsWith('[')
      ? dest.substring(
          1,
          dest.indexOf(']') > 0 ? dest.indexOf(']') : dest.length,
        )
      : dest.split(':').first;
  final parts = ip.split('.');
  if (parts.length == 4) {
    final a = int.tryParse(parts[0]) ?? -1;
    final b = int.tryParse(parts[1]) ?? -1;
    if (a == 198 && (b == 18 || b == 19)) return 'FakeIP';
    return _lang() == 0 ? '真实解析' : 'Real DNS';
  }
  if (ip.startsWith('fc')) return 'FakeIP';
  return t('connUnknown');
}

/// 连接诊断底部窗口：顶部域名/应用/出口/状态，结论置顶，
/// 时间线/信息双页签。已断开连接保留期内同样可点开。
void _showConnDiagnosis(BuildContext context, Map c) {
  final nowMs = DateTime.now().millisecondsSinceEpoch;
  final dest = c['destination'] as String? ?? '';
  final appName = c['appName'] as String? ?? '';
  final appPackage = c['appPackage'] as String? ?? '';
  final outbound = c['outbound'] as String? ?? '';
  final lower = outbound.toLowerCase();
  final outLabel = lower == 'direct'
      ? 'direct'
      : lower == 'block'
      ? t('actionBlock')
      : shortNodeName(outbound);
  final statusKey = connStatusKey(c, nowMs);
  var tab = 0;
  _showProwlSheet<void>(
    context: context,
    isScrollControlled: true,
    showDragHandle: true,
    builder: (context) {
      final cs = Theme.of(context).colorScheme;
      Color stateColor(String state) => switch (state) {
        'active' => const Color(0xFF2E9E5B),
        'stuck' => cs.error,
        'closed' => cs.onSurfaceVariant,
        _ => cs.primary,
      };
      Widget chip(String text, Color bg, Color fg) => Container(
        padding: const EdgeInsets.symmetric(horizontal: 9, vertical: 4),
        decoration: BoxDecoration(
          color: bg,
          borderRadius: BorderRadius.circular(999),
        ),
        child: Text(
          text,
          maxLines: 1,
          softWrap: false,
          style: TextStyle(
            fontSize: 11.5,
            height: 1.3,
            fontWeight: FontWeight.w600,
            color: fg,
          ),
        ),
      );
      // 标签列固定宽不换行；值列弹性最多 2 行省略，
      // 长域名/包名中间省略保头尾，点按复制完整值。
      Widget infoRow(String label, String value, {Widget? trailing}) => Padding(
        padding: const EdgeInsets.symmetric(vertical: 7),
        child: Row(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            SizedBox(
              width: 96,
              child: Text(
                label,
                maxLines: 1,
                softWrap: false,
                overflow: TextOverflow.ellipsis,
                style: TextStyle(
                  fontSize: 13,
                  height: 1.4,
                  color: cs.onSurfaceVariant,
                ),
              ),
            ),
            const SizedBox(width: 12),
            Expanded(
              child: GestureDetector(
                onTap: () async {
                  await Clipboard.setData(ClipboardData(text: value));
                  if (context.mounted) _toast(context, t('copied'));
                },
                child: Text(
                  midEllipsis(value),
                  maxLines: 2,
                  overflow: TextOverflow.ellipsis,
                  style: const TextStyle(
                    fontSize: 13,
                    height: 1.4,
                    fontFeatures: [FontFeature.tabularFigures()],
                  ),
                ),
              ),
            ),
            if (trailing != null) ...[const SizedBox(width: 8), trailing],
          ],
        ),
      );
      Widget sectionTitle(String text) => Padding(
        padding: const EdgeInsets.only(top: 14, bottom: 4),
        child: Text(
          text,
          style: TextStyle(
            fontSize: 13,
            height: 1.3,
            fontWeight: FontWeight.w700,
            color: cs.onSurfaceVariant,
          ),
        ),
      );
      return StatefulBuilder(
        builder: (context, setState) {
          final steps = connTimeline(c, nowMs);
          final createdAt = (c['createdAt'] as num?)?.toInt() ?? 0;
          final closedAt = (c['closedAt'] as num?)?.toInt() ?? 0;
          final uid = (c['uid'] as num?)?.toInt() ?? 0;
          final chain = (c['chain'] as List?)?.cast<String>() ?? const [];
          final rule = c['rule'] as String? ?? '';
          final network = c['network'] as String? ?? '';
          final ipVersion = (c['ipVersion'] as num?)?.toInt() ?? 0;
          String orUnknown(String v) => v.isEmpty ? t('connUnknown') : v;
          return SafeArea(
            child: ConstrainedBox(
              constraints: BoxConstraints(
                maxHeight: MediaQuery.of(context).size.height * 0.86,
              ),
              child: SingleChildScrollView(
                padding: const EdgeInsets.fromLTRB(_s16, 4, _s16, _s26),
                child: Column(
                  mainAxisSize: MainAxisSize.min,
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    Row(
                      crossAxisAlignment: CrossAxisAlignment.center,
                      children: [
                        Expanded(
                          child: Text(
                            dest.isEmpty ? t('diagTitle') : dest,
                            maxLines: 2,
                            overflow: TextOverflow.ellipsis,
                            style: const TextStyle(
                              fontSize: 18,
                              fontWeight: FontWeight.w600,
                              height: 1.3,
                            ),
                          ),
                        ),
                        // 复制入口只显示图标，子菜单各项带文字
                        PopupMenuButton<String>(
                          // 复制图标圆形底，同返回键（Jamie 2026-12-31）
                          icon: Material(
                            color: cs.surfaceContainerHigh,
                            shape: const CircleBorder(),
                            child: SizedBox(
                              width: 32,
                              height: 32,
                              child: Center(
                                child: _optIcon(
                                  Icons.copy_outlined,
                                  size: 20,
                                  color: cs.onSurface,
                                ),
                              ),
                            ),
                          ),
                          tooltip: t('copy'),
                          onSelected: (v) async {
                            final domain = c['domain'] as String? ?? '';
                            final destAddr = c['destAddr'] as String? ?? '';
                            final summary = [
                              if (domain.isNotEmpty) domain,
                              if (appName.isNotEmpty) appName,
                              outLabel,
                              if (rule.isNotEmpty) rule,
                              t(statusKey),
                              '↓${_bytes((c['downlinkTotal'] as num?) ?? 0)} '
                                  '↑${_bytes((c['uplinkTotal'] as num?) ?? 0)}',
                            ].join(' · ');
                            final text = switch (v) {
                              'dest' => destAddr.isEmpty ? dest : destAddr,
                              'domain' => domain.isEmpty ? dest : domain,
                              'full' =>
                                '${connDiagnosis(c, nowMs)}\n$summary\n'
                                    '${t('diagDest')}: $destAddr\n'
                                    '${t('diagSource')}: ${c['source'] ?? ''}\n'
                                    '${t('diagChain')}: ${chain.join(' → ')}',
                              _ => summary,
                            };
                            await Clipboard.setData(ClipboardData(text: text));
                            if (context.mounted) {
                              _toast(context, t('copied'));
                            }
                          },
                          itemBuilder: (context) => [
                            PopupMenuItem(
                              value: 'dest',
                              child: Text(t('copyDest')),
                            ),
                            PopupMenuItem(
                              value: 'summary',
                              child: Text(t('copySummary')),
                            ),
                            PopupMenuItem(
                              value: 'domain',
                              child: Text(t('copyDomain')),
                            ),
                            PopupMenuItem(
                              value: 'full',
                              child: Text(t('copyFullDiag')),
                            ),
                          ],
                        ),
                      ],
                    ),
                    Text(
                      [
                        if (appName.isNotEmpty) appName,
                        if (appPackage.isNotEmpty) appPackage,
                      ].join(' · '),
                      maxLines: 1,
                      overflow: TextOverflow.ellipsis,
                      style: TextStyle(
                        fontSize: 12.5,
                        height: 1.3,
                        color: cs.onSurfaceVariant,
                      ),
                    ),
                    const SizedBox(height: 6),
                    Wrap(
                      spacing: 8,
                      runSpacing: 6,
                      children: [
                        // 直连/拦截由判定标签表达，不再重复一枚
                        if (outLabel.isNotEmpty &&
                            lower != 'direct' &&
                            lower != 'block')
                          chip(
                            outLabel,
                            lower == 'direct'
                                ? cs.surfaceContainerHighest
                                : lower == 'block'
                                ? cs.errorContainer
                                : cs.primaryContainer,
                            lower == 'direct'
                                ? cs.onSurfaceVariant
                                : lower == 'block'
                                ? cs.onErrorContainer
                                : cs.onPrimaryContainer,
                          ),
                        Builder(
                          builder: (context) {
                            final sk = connSiteKey(c);
                            final (bg, fg) = switch (sk) {
                              'siteBlocked' => (
                                const Color(0xFFFDECEA),
                                const Color(0xFFC0392B),
                              ),
                              'siteDomestic' =>
                                lower == 'direct'
                                    ? (
                                        const Color(0xFFE3F4E8),
                                        const Color(0xFF1E7A3C),
                                      )
                                    : (
                                        const Color(0xFFFDECEA),
                                        const Color(0xFFC0392B),
                                      ),
                              _ =>
                                lower == 'direct'
                                    ? (
                                        cs.surfaceContainerHighest,
                                        cs.onSurfaceVariant,
                                      )
                                    : (
                                        const Color(0xFFE3ECFD),
                                        const Color(0xFF1D5FD1),
                                      ),
                            };
                            return chip(t(sk), bg, fg);
                          },
                        ),
                        Builder(
                          builder: (context) {
                            final vk = connVerdictKey(
                              c,
                              _snap.value.integer('mode'),
                            );
                            final (bg, fg) = switch (vk) {
                              'verdictBypassOk' || 'verdictProxyOk' => (
                                const Color(0xFFE3F4E8),
                                const Color(0xFF1E7A3C),
                              ),
                              'verdictBypassFail' => (
                                const Color(0xFFFDECEA),
                                const Color(0xFFC0392B),
                              ),
                              'verdictBlocked' => (
                                cs.errorContainer,
                                cs.onErrorContainer,
                              ),
                              _ => (cs.primaryContainer, cs.onPrimaryContainer),
                            };
                            return chip(t(vk), bg, fg);
                          },
                        ),
                      ],
                    ),
                    const SizedBox(height: 8),
                    Container(
                      width: double.infinity,
                      padding: const EdgeInsets.symmetric(
                        horizontal: 14,
                        vertical: 10,
                      ),
                      decoration: BoxDecoration(
                        color: cs.primaryContainer.withValues(alpha: 0.6),
                        borderRadius: BorderRadius.circular(_rInner),
                      ),
                      child: Text(
                        connDiagnosis(c, nowMs),
                        style: TextStyle(
                          fontSize: 15,
                          height: 1.35,
                          fontWeight: FontWeight.w600,
                          color: cs.onPrimaryContainer,
                        ),
                      ),
                    ),
                    const SizedBox(height: 10),
                    SizedBox(
                      width: double.infinity,
                      child: SegmentedButton<int>(
                        segments: [
                          ButtonSegment(
                            value: 0,
                            label: Text(t('diagTimeline')),
                          ),
                          ButtonSegment(value: 1, label: Text(t('diagInfo'))),
                        ],
                        selected: {tab},
                        showSelectedIcon: false,
                        onSelectionChanged: (v) =>
                            setState(() => tab = v.first),
                      ),
                    ),
                    if (tab == 0) ...[
                      const SizedBox(height: 16),
                      for (var i = 0; i < steps.length; i++)
                        IntrinsicHeight(
                          child: Row(
                            crossAxisAlignment: CrossAxisAlignment.stretch,
                            children: [
                              SizedBox(
                                width: 22,
                                child: Column(
                                  children: [
                                    Container(
                                      width: 10,
                                      height: 10,
                                      margin: const EdgeInsets.only(top: 4),
                                      decoration: BoxDecoration(
                                        color: i == steps.length - 1
                                            ? stateColor(steps[i].state)
                                            : Colors.transparent,
                                        border: Border.all(
                                          color: stateColor(steps[i].state),
                                          width: 2,
                                        ),
                                        shape: BoxShape.circle,
                                      ),
                                    ),
                                    if (i < steps.length - 1)
                                      Expanded(
                                        child: Container(
                                          width: 2,
                                          color: cs.outlineVariant,
                                        ),
                                      ),
                                  ],
                                ),
                              ),
                              const SizedBox(width: 10),
                              Expanded(
                                child: Padding(
                                  padding: EdgeInsets.only(
                                    bottom: i < steps.length - 1 ? 18 : 2,
                                  ),
                                  child: Column(
                                    crossAxisAlignment:
                                        CrossAxisAlignment.start,
                                    children: [
                                      Row(
                                        crossAxisAlignment:
                                            CrossAxisAlignment.start,
                                        children: [
                                          Expanded(
                                            child: SelectableText(
                                              steps[i].title,
                                              style: const TextStyle(
                                                fontSize: 14.5,
                                                height: 1.35,
                                                fontWeight: FontWeight.w600,
                                              ),
                                            ),
                                          ),
                                          if (steps[i].time.isNotEmpty)
                                            Text(
                                              steps[i].time,
                                              style: TextStyle(
                                                fontSize: 12,
                                                height: 1.35,
                                                color: cs.onSurfaceVariant,
                                                fontFeatures: const [
                                                  FontFeature.tabularFigures(),
                                                ],
                                              ),
                                            ),
                                        ],
                                      ),
                                      const SizedBox(height: 3),
                                      Text(
                                        midEllipsis(steps[i].detail, 72),
                                        maxLines: 2,
                                        overflow: TextOverflow.ellipsis,
                                        style: TextStyle(
                                          fontSize: 12.5,
                                          height: 1.4,
                                          color: cs.onSurfaceVariant,
                                          fontFeatures: const [
                                            FontFeature.tabularFigures(),
                                          ],
                                        ),
                                      ),
                                    ],
                                  ),
                                ),
                              ),
                            ],
                          ),
                        ),
                    ] else ...[
                      sectionTitle(t('diagChain')),
                      if (uid > 0) infoRow(t('diagApp'), 'UID $uid'),
                      if (rule.isNotEmpty) infoRow(t('diagRule'), rule),
                      infoRow(
                        t('diagExit'),
                        chain.isNotEmpty
                            ? chain.join(' → ')
                            : orUnknown(outbound),
                      ),
                      sectionTitle(t('diagTraffic')),
                      Row(
                        children: [
                          Expanded(
                            child: Container(
                              padding: const EdgeInsets.symmetric(
                                horizontal: 14,
                                vertical: 12,
                              ),
                              decoration: BoxDecoration(
                                color: cs.surfaceContainerHighest.withValues(
                                  alpha: 0.55,
                                ),
                                borderRadius: BorderRadius.circular(_rInner),
                              ),
                              child: Column(
                                crossAxisAlignment: CrossAxisAlignment.start,
                                children: [
                                  Text(
                                    '↓ ${t('diagDownload')}',
                                    style: TextStyle(
                                      fontSize: 12,
                                      height: 1.3,
                                      color: cs.onSurfaceVariant,
                                    ),
                                  ),
                                  const SizedBox(height: 4),
                                  Text(
                                    _bytes((c['downlinkTotal'] as num?) ?? 0),
                                    style: const TextStyle(
                                      fontSize: 17,
                                      height: 1.25,
                                      fontWeight: FontWeight.w700,
                                      fontFeatures: [
                                        FontFeature.tabularFigures(),
                                      ],
                                    ),
                                  ),
                                ],
                              ),
                            ),
                          ),
                          const SizedBox(width: 10),
                          Expanded(
                            child: Container(
                              padding: const EdgeInsets.symmetric(
                                horizontal: 14,
                                vertical: 12,
                              ),
                              decoration: BoxDecoration(
                                color: cs.surfaceContainerHighest.withValues(
                                  alpha: 0.55,
                                ),
                                borderRadius: BorderRadius.circular(_rInner),
                              ),
                              child: Column(
                                crossAxisAlignment: CrossAxisAlignment.start,
                                children: [
                                  Text(
                                    '↑ ${t('diagUpload')}',
                                    style: TextStyle(
                                      fontSize: 12,
                                      height: 1.3,
                                      color: cs.onSurfaceVariant,
                                    ),
                                  ),
                                  const SizedBox(height: 4),
                                  Text(
                                    _bytes((c['uplinkTotal'] as num?) ?? 0),
                                    style: const TextStyle(
                                      fontSize: 17,
                                      height: 1.25,
                                      fontWeight: FontWeight.w700,
                                      fontFeatures: [
                                        FontFeature.tabularFigures(),
                                      ],
                                    ),
                                  ),
                                ],
                              ),
                            ),
                          ),
                        ],
                      ),
                      sectionTitle(t('diagAddress')),
                      infoRow(
                        t('diagSource'),
                        orUnknown(c['source'] as String? ?? ''),
                      ),
                      infoRow(
                        t('diagDest'),
                        orUnknown(c['destAddr'] as String? ?? ''),
                      ),
                      if ((c['domain'] as String? ?? '').isNotEmpty &&
                          c['domain'] != dest)
                        infoRow(t('diagHost'), c['domain'] as String),
                      infoRow(
                        t('diagNetwork'),
                        '${network.isEmpty ? t('connUnknown') : network.toUpperCase()}'
                        '${ipVersion > 0 ? ' · IPv$ipVersion' : ''}'
                        '${(c['protocol'] as String? ?? '').isEmpty ? '' : ' · ${c['protocol']}'}',
                      ),
                      infoRow(t('diagDnsMode'), connDnsMode(c)),
                      infoRow(
                        t('diagCreated'),
                        createdAt > 0 ? _clock(createdAt) : t('connUnknown'),
                      ),
                      if (closedAt > 0)
                        infoRow(t('diagClosedAt'), _clock(closedAt)),
                      infoRow(
                        t('diagTls'),
                        '${t('connUnknown')} · ${t('diagUnknownNote')}',
                      ),
                    ],
                  ],
                ),
              ),
            ),
          );
        },
      );
    },
  );
}

/// 活动连接行：出口是排查分流时最要紧的信息，做成副行
/// 右侧不收缩胶囊完整可见；应用名让位省略，域名一行省略，
/// 流量右对齐。规则只在点开详情里，不占行宽。
/// DNS 记录判定（三核同一口径）：协议/出口为 dns、目标
/// 53 端口，或内核内部 DoH 上游连接（mihomo/Concord
/// fallback 1.1.1.1、8.8.8.8:443，无域名/无应用/无 uid）。
/// 内部 DNS 不进连接列表；用户应用自己连
/// 同一地址（有应用/uid）仍是普通连接，不误归。
bool connIsDns(Map c) {
  final proto = '${c['protocol'] ?? ''}'.toLowerCase();
  final outType = '${c['outboundType'] ?? ''}'.toLowerCase();
  final inbound = '${c['inbound'] ?? ''}'.toLowerCase();
  if (c['internalDns'] == true ||
      proto == 'dns' ||
      outType == 'dns' ||
      inbound == 'inner' ||
      inbound == 'dns') {
    return true;
  }
  final destAddr = '${c['destAddr'] ?? ''}'.trim();
  final dest = '${c['destination'] ?? ''}'.trim();
  String hostOf(String v) {
    if (v.startsWith('[')) {
      final end = v.indexOf(']');
      return end > 0 ? v.substring(1, end) : v;
    }
    final i = v.lastIndexOf(':');
    return i > 0 ? v.substring(0, i) : v;
  }

  String portOf(String v) {
    final i = v.lastIndexOf(':');
    return i > 0 ? v.substring(i + 1) : '';
  }

  if (portOf(destAddr) == '53' || portOf(dest) == '53') return true;
  final target = destAddr.isNotEmpty ? destAddr : dest;
  const dohHosts = {'1.1.1.1', '8.8.8.8'};
  final uid = (c['uid'] as num?)?.toInt() ?? 0;
  final noApp =
      '${c['appPackage'] ?? ''}'.isEmpty &&
      '${c['appName'] ?? ''}'.isEmpty &&
      uid == 0;
  final noDomain = '${c['domain'] ?? ''}'.isEmpty;
  return dohHosts.contains(hostOf(target)) &&
      portOf(target) == '443' &&
      noApp &&
      noDomain;
}

class ConnRow extends StatelessWidget {
  const ConnRow({super.key, required this.conn});
  final Map conn;

  @override
  Widget build(BuildContext context) {
    final c = conn;
    final dest = c['destination'] as String? ?? '';
    final appName = c['appName'] as String? ?? '';
    final appIcon = c['appIcon'] as String? ?? '';
    final outbound = c['outbound'] as String? ?? '';
    final cs = Theme.of(context).colorScheme;
    final lower = outbound.toLowerCase();
    final outLabel = lower == 'direct'
        ? 'direct'
        : lower == 'block'
        ? t('actionBlock')
        : shortNodeName(outbound);
    final chipBg = lower == 'direct'
        ? cs.surfaceContainerHighest
        : lower == 'block'
        ? cs.errorContainer
        : cs.primaryContainer;
    final chipFg = lower == 'direct'
        ? cs.onSurfaceVariant
        : lower == 'block'
        ? cs.onErrorContainer
        : cs.onPrimaryContainer;
    final statusKey = connStatusKey(c, DateTime.now().millisecondsSinceEpoch);
    Color statusColor(ColorScheme cs) => switch (statusKey) {
      'connActive' || 'connConnected' => const Color(0xFF2E9E5B),
      'connConnecting' => const Color(0xFFE8A13A),
      'connStuck' => cs.error,
      _ => cs.onSurfaceVariant,
    };
    return InkWell(
      onTap: () => _showConnDiagnosis(context, c),
      splashColor: cs.primary.withValues(alpha: 0.08),
      highlightColor: Colors.transparent,
      child: ConstrainedBox(
        constraints: const BoxConstraints(minHeight: _rowH),
        child: Padding(
          padding: const EdgeInsets.symmetric(horizontal: _s16, vertical: 6),
          child: Row(
            children: [
              ClipRRect(
                borderRadius: BorderRadius.circular(_rChip - 2),
                child: appIcon.isNotEmpty
                    ? Image.memory(
                        _iconBytes(appIcon),
                        width: 40,
                        height: 40,
                        cacheWidth: 80,
                        fit: BoxFit.cover,
                        gaplessPlayback: true,
                        errorBuilder: (_, _, _) => _appFallback(cs, size: 40),
                      )
                    : _appFallback(cs, size: 40),
              ),
              const SizedBox(width: 10),
              Expanded(
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  mainAxisAlignment: MainAxisAlignment.center,
                  children: [
                    Row(
                      children: [
                        Expanded(
                          child: Text(
                            // 单行中间省略保头尾，不在连字符/冒号处硬断
                            midEllipsis(dest, 36),
                            key: const ValueKey('conn-destination'),
                            maxLines: 1,
                            softWrap: false,
                            overflow: TextOverflow.ellipsis,
                            style: TextStyle(
                              fontSize: 15,
                              height: 1.25,
                              fontWeight: FontWeight.w500,
                              color: cs.onSurface,
                            ),
                          ),
                        ),
                        const SizedBox(width: _s10),
                        ConstrainedBox(
                          constraints: const BoxConstraints(maxWidth: 108),
                          child: FittedBox(
                            fit: BoxFit.scaleDown,
                            alignment: Alignment.centerRight,
                            child: Text(
                              '↓${_bytes((c['downlinkTotal'] as num?) ?? 0)} '
                              '↑${_bytes((c['uplinkTotal'] as num?) ?? 0)}',
                              key: const ValueKey('conn-traffic'),
                              maxLines: 1,
                              softWrap: false,
                              textAlign: TextAlign.right,
                              style: TextStyle(
                                fontSize: 12.5,
                                height: 1.25,
                                color: cs.onSurfaceVariant,
                                fontFeatures: const [
                                  FontFeature.tabularFigures(),
                                ],
                              ),
                            ),
                          ),
                        ),
                      ],
                    ),
                    const SizedBox(height: 4),
                    Row(
                      children: [
                        Container(
                          key: const ValueKey('conn-status-dot'),
                          width: 8,
                          height: 8,
                          decoration: BoxDecoration(
                            color: statusColor(cs),
                            shape: BoxShape.circle,
                          ),
                        ),
                        const SizedBox(width: 5),
                        Text(
                          t(statusKey),
                          maxLines: 1,
                          softWrap: false,
                          style: TextStyle(
                            fontSize: 12,
                            height: 1.3,
                            fontWeight: FontWeight.w600,
                            color: statusColor(cs),
                          ),
                        ),
                        const SizedBox(width: 8),
                        Expanded(
                          child: Text(
                            appName,
                            maxLines: 1,
                            overflow: TextOverflow.ellipsis,
                            style: TextStyle(
                              fontSize: 12,
                              height: 1.3,
                              color: cs.onSurfaceVariant,
                            ),
                          ),
                        ),
                        Builder(
                          builder: (context) {
                            final vk = connVerdictKey(
                              c,
                              _snap.value.integer('mode'),
                            );
                            final (bg, fg) = switch (vk) {
                              'verdictBypassOk' || 'verdictProxyOk' => (
                                const Color(0xFFE3F4E8),
                                const Color(0xFF1E7A3C),
                              ),
                              'verdictBypassFail' => (
                                const Color(0xFFFDECEA),
                                const Color(0xFFC0392B),
                              ),
                              'verdictBlocked' => (
                                cs.errorContainer,
                                cs.onErrorContainer,
                              ),
                              _ => (cs.primaryContainer, cs.onPrimaryContainer),
                            };
                            return Flexible(
                              child: Padding(
                                padding: const EdgeInsets.only(left: 8),
                                child: FittedBox(
                                  fit: BoxFit.scaleDown,
                                  child: Container(
                                    key: const ValueKey('conn-verdict'),
                                    padding: const EdgeInsets.symmetric(
                                      horizontal: 8,
                                      vertical: 3,
                                    ),
                                    decoration: BoxDecoration(
                                      color: bg,
                                      borderRadius: BorderRadius.circular(999),
                                    ),
                                    child: Text(
                                      t(vk),
                                      maxLines: 1,
                                      softWrap: false,
                                      style: TextStyle(
                                        fontSize: 11.5,
                                        height: 1.3,
                                        fontWeight: FontWeight.w600,
                                        color: fg,
                                      ),
                                    ),
                                  ),
                                ),
                              ),
                            );
                          },
                        ),
                        if (outLabel.isNotEmpty) ...[
                          const SizedBox(width: 8),
                          Flexible(
                            child: FittedBox(
                              fit: BoxFit.scaleDown,
                              alignment: Alignment.centerRight,
                              child: Container(
                                key: const ValueKey('conn-outbound'),
                                padding: const EdgeInsets.symmetric(
                                  horizontal: 8,
                                  vertical: 3,
                                ),
                                decoration: BoxDecoration(
                                  color: chipBg,
                                  borderRadius: BorderRadius.circular(999),
                                ),
                                child: Text(
                                  outLabel,
                                  maxLines: 1,
                                  softWrap: false,
                                  style: TextStyle(
                                    fontSize: 11.5,
                                    height: 1.3,
                                    fontWeight: FontWeight.w600,
                                    color: chipFg,
                                  ),
                                ),
                              ),
                            ),
                          ),
                        ],
                      ],
                    ),
                  ],
                ),
              ),
            ],
          ),
        ),
      ),
    );
  }
}

/// 活动页：只有连接列表（Jamie 2027-01-01 删 DNS 页签，
/// 默认连接）。可按全部/代理/直连/已断开筛选，时间倒序
/// +相对时间分组，标题栏搜索。内部 DNS/DoH 连接仍排除
/// （connIsDns 三核同一判定），不污染列表。
class ActivityPage extends StatefulWidget {
  const ActivityPage({super.key});
  @override
  State<ActivityPage> createState() => _ActivityPageState();
}

class _ActivityPageState extends State<ActivityPage> {
  int _tab = _keepActivityTab;
  String _filter = _keepActivityFilter;
  String _query = _keepActivityQuery;
  bool _searchOpen = _keepActivityQuery.isNotEmpty;
  late final _queryCtl = TextEditingController(text: _keepActivityQuery);
  @override
  void dispose() {
    _keepActivityTab = _tab;
    _keepActivityFilter = _filter;
    _keepActivityQuery = _query;
    _queryCtl.dispose();
    super.dispose();
  }

  String _groupLabel(int createdAt, int nowMs) {
    final diff = nowMs - createdAt;
    if (diff < 60 * 1000) return t('actJustNow');
    if (diff < 60 * 60 * 1000) return '${diff ~/ 60000} ${t('minutesUnit')}';
    return _clock(createdAt);
  }

  @override
  Widget build(BuildContext context) {
    final cs = Theme.of(context).colorScheme;
    // 搜索与筛选放标题栏右上角（Jamie 2027-01-01），不挤胶囊
    final userConnsTop = _snap.value
        .list('connections')
        .where((c) => !connIsDns(c as Map))
        .toList();
    final filterOptions = <(String, String, int?)>[
      ('all', t('actAll'), null),
      (
        'proxy',
        t('actProxy'),
        userConnsTop.where((raw) {
          final out = '${(raw as Map)['outbound'] ?? ''}'.toLowerCase();
          return out != 'direct' && out != 'block';
        }).length,
      ),
      (
        'direct',
        t('directLabel'),
        userConnsTop
            .where(
              (raw) =>
                  '${(raw as Map)['outbound'] ?? ''}'.toLowerCase() == 'direct',
            )
            .length,
      ),
      (
        'closed',
        t('connClosed'),
        userConnsTop
            .where((raw) => (((raw as Map)['closedAt'] as num?) ?? 0) > 0)
            .length,
      ),
    ];
    final currentFilter = filterOptions.firstWhere(
      (o) => o.$1 == _filter,
      orElse: () => filterOptions.first,
    );
    return Scaffold(
      appBar: AppBar(
        leading: _backButton(context),
        title: Text(t('activity')),
        elevation: 0,
        actions: [
          IconButton(
            key: const ValueKey('act-search-toggle'),
            icon: Icon(_searchOpen ? Icons.search_off : Icons.search),
            tooltip: t('actSearch'),
            color: _query.isNotEmpty ? cs.primary : null,
            onPressed: () => setState(() {
              _searchOpen = !_searchOpen;
              if (!_searchOpen) {
                _query = '';
                _queryCtl.clear();
              }
            }),
          ),
          if (_tab == 0)
            PopupMenuButton<String>(
              key: const ValueKey('act-filter-menu'),
              icon: Icon(
                Icons.more_horiz,
                color: _filter != 'all' ? cs.primary : null,
              ),
              tooltip: currentFilter.$2,
              onSelected: (v) => setState(() => _filter = v),
              itemBuilder: (ctx) => [
                for (final o in filterOptions)
                  PopupMenuItem(
                    key: ValueKey('act-filter-${o.$1}'),
                    value: o.$1,
                    child: Row(
                      children: [
                        SizedBox(
                          width: 24,
                          child: o.$1 == _filter
                              ? _optIcon(
                                  Icons.check,
                                  size: _iconRow,
                                  color: cs.primary,
                                )
                              : null,
                        ),
                        const SizedBox(width: 6),
                        Text(
                          o.$3 == null ? o.$2 : '${o.$2} ${o.$3}',
                          maxLines: 1,
                          style: TextStyle(
                            fontWeight: o.$1 == _filter
                                ? FontWeight.w600
                                : FontWeight.w400,
                            color: o.$1 == _filter ? cs.primary : cs.onSurface,
                            fontFeatures: const [FontFeature.tabularFigures()],
                          ),
                        ),
                      ],
                    ),
                  ),
              ],
            ),
        ],
      ),
      body: ValueListenableBuilder<Snap>(
        valueListenable: _snap,
        builder: (context, snap, _) {
          final all = [...snap.list('connections')]
            ..sort(
              (a, b) => (((b as Map)['createdAt'] as num?) ?? 0).compareTo(
                ((a as Map)['createdAt'] as num?) ?? 0,
              ),
            );
          final dns = all.where((c) => connIsDns(c as Map)).toList();
          final userConns = all.where((c) => !connIsDns(c as Map)).toList();
          var conns = _tab == 1 ? dns : userConns;
          if (_tab == 0 && _filter != 'all') {
            conns = conns.where((raw) {
              final c = raw as Map;
              final out = '${c['outbound'] ?? ''}'.toLowerCase();
              return switch (_filter) {
                'proxy' => out != 'direct' && out != 'block',
                'direct' => out == 'direct',
                'closed' => ((c['closedAt'] as num?) ?? 0) > 0,
                _ => true,
              };
            }).toList();
          }
          if (_query.isNotEmpty) {
            final q = _query.toLowerCase();
            conns = conns.where((raw) {
              final c = raw as Map;
              return '${c['destination'] ?? ''}'.toLowerCase().contains(q) ||
                  '${c['appName'] ?? ''}'.toLowerCase().contains(q) ||
                  '${c['domain'] ?? ''}'.toLowerCase().contains(q);
            }).toList();
          }
          final w = MediaQuery.sizeOf(context).width;
          final simple = _snap.value.integer('themeStyle') == 2;
          // 简洁大留白：边距与组间距放大
          final hPad =
              (w > 720 ? 32.0 : (w > 520 ? 24.0 : _s16)) + (simple ? 8 : 0);
          final nowMs = DateTime.now().millisecondsSinceEpoch;
          return Column(
            children: [
              Padding(
                padding: EdgeInsets.fromLTRB(hPad, _s6, hPad, 0),
                child: Column(
                  children: [
                    segmentedCapsule<int>(
                      options: [
                        (0, '${t('actConnections')} ${userConns.length}'),
                        (1, 'DNS ${dns.length}'),
                      ],
                      selected: _tab,
                      onChanged: (v) => setState(() => _tab = v),
                    ),
                    if (_searchOpen) ...[
                      const SizedBox(height: 10),
                      TextField(
                        controller: _queryCtl,
                        autofocus: true,
                        onChanged: (v) => setState(() => _query = v.trim()),
                        decoration: InputDecoration(
                          hintText: t('actSearch'),
                          prefixIcon: const Icon(Icons.search, size: 20),
                          isDense: true,
                          border: OutlineInputBorder(
                            borderRadius: BorderRadius.circular(20),
                            borderSide: BorderSide.none,
                          ),
                          filled: true,
                          fillColor: cs.surfaceContainerHighest.withValues(
                            alpha: 0.55,
                          ),
                        ),
                      ),
                    ],
                  ],
                ),
              ),
              Expanded(
                child: conns.isEmpty
                    ? Center(
                        child: Column(
                          mainAxisSize: MainAxisSize.min,
                          children: [
                            _optIcon(
                              Icons.swap_horiz_outlined,
                              size: 40,
                              color: cs.outlineVariant,
                            ),
                            const SizedBox(height: _s10),
                            Text(
                              _tab == 1 ? t('noDns') : t('noActivity'),
                              style: TextStyle(
                                fontSize: 14,
                                color: cs.onSurfaceVariant,
                              ),
                            ),
                          ],
                        ),
                      )
                    : ListView.builder(
                        key: const PageStorageKey('activity'),
                        physics: const AlwaysScrollableScrollPhysics(),
                        padding: EdgeInsets.fromLTRB(hPad, _s10, hPad, _s26),
                        scrollCacheExtent: const ScrollCacheExtent.pixels(200),
                        itemCount: conns.length,
                        itemBuilder: (context, i) {
                          final c = conns[i] as Map;
                          final createdAt = ((c['createdAt'] as num?) ?? 0)
                              .toInt();
                          final label = _groupLabel(createdAt, nowMs);
                          final prevLabel = i == 0
                              ? ''
                              : _groupLabel(
                                  (((conns[i - 1] as Map)['createdAt']
                                              as num?) ??
                                          0)
                                      .toInt(),
                                  nowMs,
                                );
                          return Column(
                            crossAxisAlignment: CrossAxisAlignment.start,
                            children: [
                              if (label != prevLabel)
                                Padding(
                                  padding: EdgeInsets.fromLTRB(
                                    4,
                                    i == 0 ? 0 : 14,
                                    4,
                                    6,
                                  ),
                                  child: Text(
                                    label,
                                    style: TextStyle(
                                      fontSize: 12,
                                      fontWeight: FontWeight.w700,
                                      color: cs.onSurfaceVariant,
                                      fontFeatures: const [
                                        FontFeature.tabularFigures(),
                                      ],
                                    ),
                                  ),
                                ),
                              _cardSegment(
                                context,
                                first: label != prevLabel,
                                last:
                                    i == conns.length - 1 ||
                                    _groupLabel(
                                          (((conns[i + 1] as Map)['createdAt']
                                                      as num?) ??
                                                  0)
                                              .toInt(),
                                          nowMs,
                                        ) !=
                                        label,
                                dividerIndent: _s16 + 40 + 10,
                                child: ConnRow(
                                  key: ValueKey(
                                    '${c['destination']}'
                                    '-${c['createdAt']}',
                                  ),
                                  conn: c,
                                ),
                              ),
                            ],
                          );
                        },
                      ),
              ),
            ],
          );
        },
      ),
    );
  }
}

/// 一键恢复默认：确认弹窗列清范围与保留项，真执行热重载。
Future<void> _resetDefaults(BuildContext context) async {
  final ok = await _showProwlDialog<bool>(
    context: context,
    builder: (ctx) => AlertDialog(
      title: Text(t('resetConfirmTitle')),
      content: Text(t('resetConfirmBody')),
      actions: [
        TextButton(
          onPressed: () => Navigator.pop(ctx, false),
          child: Text(t('cancel')),
        ),
        TextButton(
          onPressed: () => Navigator.pop(ctx, true),
          child: Text(t('resetDefaults')),
        ),
      ],
    ),
  );
  if (ok != true || !context.mounted) return;
  try {
    await _call('resetDefaults');
    await _refresh();
    if (context.mounted) _toast(context, t('resetDone'));
  } catch (e) {
    if (context.mounted) _toast(context, '$e');
  }
}

/// 日志二级页（v0.87）：诊断/崩溃/核心归一类，箭头表达、无描述。

/// 设置引导：只负责导入。复制订阅链接后打开/回到引导，
/// 无配置时自动识别导入，成功直接回首页；连接只用首页
/// 开关一处管理，引导不留连接按钮/开关/已连接状态。
class GuidePage extends StatefulWidget {
  const GuidePage({super.key});
  @override
  State<GuidePage> createState() => _GuidePageState();
}

/// 本进程已自动尝试过的剪贴板哈希：失败不回前台反复重试，
/// 手动粘贴按钮仍可重试；内容本身不进 Dart。
final _autoClipAttempted = <String>{};

class _GuidePageState extends State<GuidePage> with WidgetsBindingObserver {
  bool _autoBusy = false;

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    WidgetsBinding.instance.addPostFrameCallback((_) => _autoImport());
  }

  @override
  void dispose() {
    WidgetsBinding.instance.removeObserver(this);
    super.dispose();
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    if (state == AppLifecycleState.resumed) _autoImport();
  }

  Future<void> _finishImport(Future<bool> action) async {
    final ok = await action;
    if (ok && mounted) returnHomeFromGuide(context);
  }

  /// 自动填充/识别：原生只回状态+哈希，非订阅文本不导入。
  /// 同链接已有配置：不弹窗，直接导入副本自动编号
  /// （1）（2）；无配置/异链接：弹窗确认，防清数据
  /// 自动复活。同一剪贴板哈希只自动处理一次。
  Future<void> _autoImport() async {
    if (_autoBusy || !mounted) return;
    await _refresh();
    if (!mounted) return;
    _autoBusy = true;
    try {
      final r = await _call('clipboardCandidate');
      if (!mounted || r is! Map) return;
      final status = '${r['status'] ?? 'none'}';
      final hash = '${r['hash'] ?? ''}';
      if (hash.isEmpty || r['autoHandled'] == true) return;
      if (!_autoClipAttempted.add(hash)) return;
      Future<void> markHandled() => _call('markClipboardAutoHandled', {
        'hash': hash,
      }).catchError((_) => null);
      if (status == 'duplicate') {
        await markHandled();
        if (!mounted) return;
        final ok = await importPasteAction(context);
        if (ok && mounted) returnHomeFromGuide(context);
        return;
      }
      if (status != 'candidate') return;
      // 无配置/异链接弹窗确认；取消后同一链接不反复弹，
      // 手动点粘贴仍直接导入。
      final host = '${r['host'] ?? ''}';
      final confirmed = await showDialog<bool>(
        context: context,
        builder: (ctx) => AlertDialog(
          title: Text(t('clipFoundTitle')),
          content: Text(
            host.isEmpty ? t('clipFoundSub') : '${t('clipFoundSub')}\n$host',
          ),
          actions: [
            TextButton(
              onPressed: () => Navigator.pop(ctx, false),
              child: Text(t('cancel')),
            ),
            FilledButton(
              onPressed: () => Navigator.pop(ctx, true),
              child: Text(t('clipImport')),
            ),
          ],
        ),
      );
      await markHandled();
      if (confirmed != true || !mounted) return;
      final ok = await importPasteAction(context);
      if (ok && mounted) returnHomeFromGuide(context);
    } catch (_) {
      // 自动识别失败不打扰；手动粘贴会给明确错误。
    } finally {
      _autoBusy = false;
    }
  }

  Widget _stepNum(BuildContext context, int n) {
    final cs = Theme.of(context).colorScheme;
    return Container(
      width: 32,
      height: 32,
      decoration: BoxDecoration(
        color: cs.primaryContainer.withValues(alpha: 0.75),
        borderRadius: BorderRadius.circular(_rChip - 2),
      ),
      child: Center(
        child: Text(
          '$n',
          style: TextStyle(
            fontSize: 15,
            fontWeight: FontWeight.w700,
            color: cs.primary,
            fontFeatures: const [FontFeature.tabularFigures()],
          ),
        ),
      ),
    );
  }

  @override
  Widget build(BuildContext context) {
    final cs = Theme.of(context).colorScheme;
    return Scaffold(
      appBar: AppBar(
        leading: _backButton(context),
        title: Text(t('setupGuide')),
        elevation: 0,
      ),
      body: ValueListenableBuilder<Snap>(
        valueListenable: _snap,
        builder: (context, snap, _) {
          return _pageKeyed('guide', [
            if (snap.boolean('legacyInstalled') &&
                snap.list('configs').isEmpty) ...[
              legacyMigrationCard(context),
              const SizedBox(height: _s16),
            ],
            _sectionTitle(context, t('onboardTitle')),
            _card(context, [
              _row(
                context,
                leading: _stepNum(context, 1),
                title: t('guideImport'),
                subtitle: t('guideImportSub'),
              ),
              Padding(
                padding: const EdgeInsets.fromLTRB(_s16, 4, _s16, _s16),
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.stretch,
                  children: [
                    FilledButton.icon(
                      onPressed: () =>
                          _finishImport(importPasteAction(context)),
                      icon: _optIcon(Icons.content_paste, size: _iconRow),
                      label: Text(t('onboardPaste')),
                    ),
                    const SizedBox(height: 8),
                    Row(
                      children: [
                        Expanded(
                          child: OutlinedButton.icon(
                            onPressed: () =>
                                _finishImport(importFileAction(context)),
                            icon: _optIcon(
                              Icons.folder_open_outlined,
                              size: _iconRow,
                            ),
                            label: Text(t('importFile')),
                          ),
                        ),
                        const SizedBox(width: 8),
                        Expanded(
                          child: OutlinedButton.icon(
                            onPressed: () =>
                                _finishImport(importLinkAction(context)),
                            icon: _optIcon(Icons.link, size: _iconRow),
                            label: Text(t('importUrl')),
                          ),
                        ),
                      ],
                    ),
                  ],
                ),
              ),
              _row(
                context,
                leading: _stepNum(context, 2),
                title: t('guideNode'),
                subtitle: t('guideNodeSub'),
              ),
            ]),
            Padding(
              padding: const EdgeInsets.symmetric(horizontal: 4),
              child: Text(
                t('onboardNote'),
                style: TextStyle(fontSize: 13, color: cs.onSurfaceVariant),
              ),
            ),
            _sectionTitle(context, t('guideModeTitle')),
            _card(context, [
              _row(
                context,
                icon: Icons.auto_awesome_outlined,
                title: t('modeRuleFull'),
                subtitle: t('modeSmartSub'),
              ),
              _row(
                context,
                icon: Icons.public_outlined,
                title: t('modeGlobalFull'),
                subtitle: t('modeGlobalSub'),
              ),
              _row(
                context,
                icon: Icons.arrow_forward_outlined,
                title: t('modeDirectFull'),
                subtitle: t('modeDirectSub'),
              ),
            ]),
            _sectionTitle(context, t('guideCommon')),
            _card(context, [
              _row(
                context,
                icon: Icons.lock_outline,
                title: t('permissions'),
                subtitle: t('guidePermSub'),
                guide: true,
                onTap: () => Navigator.push(
                  context,
                  _route(context, const PermissionsPage()),
                ),
              ),
              _row(
                context,
                icon: Icons.palette_outlined,
                title: t('appearance'),
                subtitle: t('guideLookSub'),
                guide: true,
                onTap: () => Navigator.push(
                  context,
                  _route(context, const AppearancePage()),
                ),
              ),
              _row(
                context,
                icon: Icons.cloud_sync_outlined,
                title: t('nodeSub'),
                subtitle: t('guideNodeSubSub'),
                guide: true,
                onTap: () => Navigator.push(
                  context,
                  _route(context, const NodeSubPage()),
                ),
              ),
              _row(
                context,
                icon: Icons.developer_board_outlined,
                title: t('kernel'),
                subtitle: t('guideKernelSub'),
                guide: true,
                onTap: () => Navigator.push(
                  context,
                  _route(context, const KernelPage()),
                ),
              ),
            ]),
          ]);
        },
      ),
    );
  }
}

class LogsHubPage extends StatelessWidget {
  const LogsHubPage({super.key});
  @override
  Widget build(BuildContext context) {
    return Scaffold(
      appBar: AppBar(
        leading: _backButton(context),
        title: Text(t('logs')),
        elevation: 0,
      ),
      body: _pageKeyed('logs-hub', [
        _card(context, [
          _row(
            context,
            icon: Icons.article_outlined,
            title: t('diagnosticLog'),
            guide: true,
            onTap: () =>
                Navigator.push(context, _route(context, const LogsPage())),
          ),
          _row(
            context,
            icon: Icons.bug_report_outlined,
            title: t('crashLog'),
            guide: true,
            onTap: () =>
                Navigator.push(context, _route(context, const CrashLogPage())),
          ),
          _row(
            context,
            icon: Icons.developer_board_outlined,
            title: t('coreLog'),
            guide: true,
            onTap: () => Navigator.push(
              context,
              _route(context, const CrashLogPage(core: true)),
            ),
          ),
        ]),
      ]),
    );
  }
}

class LogsPage extends StatefulWidget {
  const LogsPage({super.key});
  @override
  State<LogsPage> createState() => _LogsPageState();
}

class _LogsPageState extends State<LogsPage> {
  String _logs = _keepDiagLog;
  Timer? _timer;

  Future<void> _load() async {
    try {
      final r = await _call('getLogs');
      if (r is String) _keepDiagLog = r;
      if (mounted && r is String && r != _logs) setState(() => _logs = r);
    } catch (_) {}
  }

  @override
  void initState() {
    super.initState();
    _load();
    _timer = Timer.periodic(const Duration(seconds: 1), (_) => _load());
  }

  @override
  void dispose() {
    _timer?.cancel();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    return Scaffold(
      appBar: AppBar(
        leading: _backButton(context),
        title: Text(t('diagnosticLog')),
        elevation: 0,
      ),
      body: _pageKeyed('logs', [
        _card(context, [
          _row(
            context,
            icon: Icons.content_copy,
            title: t('copy'),
            onTap: () async {
              await _call('copyLogs');
              if (context.mounted) _toast(context, t('copied'));
            },
          ),
          _row(
            context,
            icon: Icons.delete_outline,
            title: t('clear'),
            onTap: () async {
              await _call('clearLogs');
              _keepDiagLog = '';
              if (mounted) setState(() => _logs = '');
            },
          ),
        ]),
        Card(
          child: Padding(
            padding: const EdgeInsets.all(_s16),
            child: SelectableText(
              _logs,
              style: const TextStyle(fontSize: 11, fontFamily: 'monospace'),
            ),
          ),
        ),
      ]),
    );
  }
}

/// 崩溃日志（v0.56 自有简洁表达）：顶栏只留返回+标题，
/// 副标题一行，空状态居中无框，有内容纯文本滚动；
/// 复制/删除在底部两个圆形钮（圆内图标+下方小字，
/// 与底栏圆形语言一致，删除红色），空/有内容同布局。
class CrashLogPage extends StatefulWidget {
  const CrashLogPage({super.key, this.core = false});
  final bool core;
  @override
  State<CrashLogPage> createState() => _CrashLogPageState();
}

class _CrashLogPageState extends State<CrashLogPage> {
  String _logs = '';
  @override
  void initState() {
    super.initState();
    _logs = widget.core ? _keepCoreLog : _keepCrashLog;
    _load();
  }

  Future<void> _load() async {
    try {
      final r = await _call(widget.core ? 'getCoreLog' : 'getCrashLog');
      if (r is String) {
        if (widget.core) {
          _keepCoreLog = r;
        } else {
          _keepCrashLog = r;
        }
      }
      if (mounted && r is String) setState(() => _logs = r);
    } catch (_) {}
  }

  @override
  Widget build(BuildContext context) {
    return Scaffold(
      appBar: AppBar(
        leading: _backButton(context),
        title: Text(t(widget.core ? 'coreLog' : 'crashLog')),
        elevation: 0,
      ),
      body: _pageKeyed('crash-log', [
        _card(context, [
          if (widget.core)
            _row(
              context,
              icon: Icons.bug_report_outlined,
              title: t('copyFailureReport'),
              onTap: () async {
                await _call('copyFailureReport');
                if (context.mounted) _toast(context, t('copied'));
              },
            ),
          _row(
            context,
            icon: Icons.content_copy,
            title: t('copy'),
            onTap: () async {
              await _call(widget.core ? 'copyCoreLog' : 'copyCrashLog');
              if (context.mounted) _toast(context, t('copied'));
            },
          ),
          _row(
            context,
            icon: Icons.delete_outline,
            title: t('clear'),
            onTap: () async {
              await _call(widget.core ? 'clearCoreLog' : 'clearCrashLog');
              if (widget.core) {
                _keepCoreLog = '';
              } else {
                _keepCrashLog = '';
              }
              if (mounted) setState(() => _logs = '');
            },
          ),
        ]),
        Card(
          child: Padding(
            padding: const EdgeInsets.all(_s16),
            child: SelectableText(
              _logs.trim().isEmpty
                  ? t(widget.core ? 'noCoreLog' : 'noCrash')
                  : _logs,
              style: const TextStyle(fontSize: 11, fontFamily: 'monospace'),
            ),
          ),
        ),
      ]),
    );
  }
}

/// 色盘保存：有符号 32 位传参（无符号 ARGB 会变 Long 导致原生
/// ClassCast），异常界面提示+写日志，绝不闪退。
Future<void> _saveColor(BuildContext context, Color c) async {
  try {
    await _call('setCustomColor', {'value': c.toARGB32().toSigned(32)});
    await _refresh();
  } catch (e) {
    _reportError(e, null);
    if (context.mounted) _toast(context, '$e');
  }
}

Future<void> _prefBool(BuildContext context, String key, bool value) async {
  try {
    await _call('setPrefBool', {'key': key, 'value': value});
    await _refresh();
  } catch (e) {
    _reportError(e, null);
    if (context.mounted) _toast(context, '$e');
  }
}

Widget _switchRow(
  BuildContext context, {
  required IconData icon,
  required String title,
  String? subtitle,
  required bool value,
  required ValueChanged<bool>? onChanged,
  bool main = false,
}) => _row(
  context,
  icon: icon,
  title: title,
  subtitle: subtitle,
  trailing: _switch(value: value, onChanged: onChanged, main: main),
);

/// 外观套件整套（照 Lumen/Keyo）：预览卡、四象限预设+
/// 彩虹自定义、图标色档、主题三卡、字体/动画、菜单栏样式与显示。

/// 子页返回键：圆形底（Jamie 2026-12-31），全站统一。
Widget _backButton(BuildContext context) {
  // 根页无返回：不摆假按钮（占位保标题位置）
  if (!Navigator.canPop(context)) return const SizedBox(width: 46);
  final cs = Theme.of(context).colorScheme;
  return Padding(
    padding: const EdgeInsets.only(left: _s10),
    child: Center(
      child: Material(
        color: cs.surfaceContainerHigh,
        shape: const CircleBorder(),
        child: SizedBox(
          width: 36,
          height: 36,
          child: BackButton(
            color: cs.onSurface,
            style: IconButton.styleFrom(
              padding: EdgeInsets.zero,
              minimumSize: const Size(36, 36),
              iconSize: 20,
            ),
          ),
        ),
      ),
    ),
  );
}

/// 软件图标轮播：新图标为主，旧只留信号猫/夜幕猫。
/// 左右滑动只预览（堆叠+近滑模糊），点「应用图标」才真替换。
/// 色盘只管主题不管图标，完全解耦。
class _IconCarousel extends StatefulWidget {
  const _IconCarousel({required this.style, required this.iconColor});
  final int style;
  final Color iconColor;
  @override
  State<_IconCarousel> createState() => _IconCarouselState();
}

class _IconCarouselState extends State<_IconCarousel> {
  // 新款在前，旧款只留信号猫(0)/夜幕猫(1)垫后；旧 2-8 已下架，
  // 当前若是旧款预览定位到同名新款，点应用才迁移。
  static const _order = [9, 10, 11, 12, 13, 14, 15, 0, 1];
  static int _pageFor(int style) =>
      _order.indexOf(style >= 2 && style <= 8 ? style + 7 : style);
  late final PageController _ctl = PageController(
    initialPage: _pageFor(widget.style.clamp(0, 15)),
    viewportFraction: 0.46,
  );
  int _page = 0;
  bool _applying = false;

  @override
  void initState() {
    super.initState();
    _page = _pageFor(widget.style.clamp(0, 15));
    // 所见即所得：滑动中名称/指示点/桌面预览/应用按钮
    // 实时跟随最近页，不等落位才更新。
    _ctl.addListener(_onScroll);
  }

  void _onScroll() {
    if (!_ctl.hasClients || !_ctl.position.haveDimensions) return;
    final nearest = (_ctl.page ?? _page.toDouble()).round().clamp(
      0,
      _order.length - 1,
    );
    if (nearest != _page && mounted) setState(() => _page = nearest);
  }

  @override
  void didUpdateWidget(_IconCarousel old) {
    super.didUpdateWidget(old);
    // 外部真改图标才跟随定位；父级普通刷新
    // style 没变时绝不拽回预览页（滑动中 jumpToPage 会闪退）。
    final idx = _pageFor(widget.style.clamp(0, 15));
    if (old.style != widget.style &&
        !_applying &&
        idx != _page &&
        _ctl.hasClients) {
      _page = idx;
      _ctl.jumpToPage(idx);
    }
  }

  @override
  void dispose() {
    _ctl.removeListener(_onScroll);
    _ctl.dispose();
    super.dispose();
  }

  Future<void> _apply(int style) async {
    if (_applying || style == widget.style) return;
    setState(() => _applying = true);
    try {
      await _call('setIconStyle', {'value': style});
      // 外观自动跟随图标主题：同一次应用里切主题色
      final theme = iconThemeColor(style);
      if (theme == null) {
        await _call('clearCustomColor');
      } else {
        await _call('setCustomColor', {'value': theme.toARGB32().toSigned(32)});
      }
      PaintingBinding.instance.imageCache.clear();
      PaintingBinding.instance.imageCache.clearLiveImages();
      _iconBytesCache.clear();
      await _refresh();
    } catch (e) {
      if (mounted) _toast(context, '$e');
    } finally {
      if (mounted) setState(() => _applying = false);
    }
  }

  @override
  Widget build(BuildContext context) {
    final cs = Theme.of(context).colorScheme;
    final names = [
      t('iconSchemeCat'),
      t('iconSchemeNight'),
      t('iconSchemeClassic'),
      t('iconSchemeDeepSea'),
      t('iconSchemeSignalBlue'),
      t('iconSchemeBlackGold'),
      t('iconSchemeMint'),
      t('iconSchemeLavender'),
      t('iconSchemeCoral'),
      t('iconReplicaClassic'),
      t('iconReplicaDeepSea'),
      t('iconReplicaSignalBlue'),
      t('iconReplicaBlackGold'),
      t('iconReplicaMint'),
      t('iconReplicaLavender'),
      t('iconReplicaCoral'),
    ];
    final style = _order[_page];
    return Padding(
      padding: const EdgeInsets.symmetric(vertical: _s16),
      child: Column(
        children: [
          SizedBox(
            height: 104,
            child: PageView.builder(
              key: const ValueKey('icon-carousel'),
              controller: _ctl,
              itemCount: _order.length,
              // 滑动只预览，不切桌面图标；按钮式触发应用。
              onPageChanged: (i) => setState(() => _page = i),
              itemBuilder: (context, i) => AnimatedBuilder(
                animation: _ctl,
                builder: (context, child) {
                  var scale = 0.82;
                  var opacity = 0.6;
                  var blur = 5.0;
                  var shift = 0.0;
                  if (_ctl.hasClients && _ctl.position.haveDimensions) {
                    final cur = _ctl.page ?? _page.toDouble();
                    final d = (cur - i).abs().clamp(0.0, 1.0);
                    scale = 1 - d * 0.18;
                    opacity = 1 - d * 0.4;
                    blur = d * 5;
                    // 堆叠：邻页向中心收拢压在主图后。
                    shift = (cur - i).clamp(-1.0, 1.0) * 22;
                  } else if (i == _page) {
                    scale = 1;
                    opacity = 1;
                    blur = 0;
                  }
                  return Opacity(
                    opacity: opacity,
                    child: Transform.translate(
                      offset: Offset(shift, 0),
                      child: Transform.scale(
                        scale: scale,
                        child: blur < 0.1
                            ? child
                            : ImageFiltered(
                                imageFilter: ui.ImageFilter.blur(
                                  sigmaX: blur,
                                  sigmaY: blur,
                                ),
                                child: child,
                              ),
                      ),
                    ),
                  );
                },
                child: Center(
                  child: GestureDetector(
                    onTap: () => _ctl.animateToPage(
                      i,
                      duration: ProwlMotion.of(context, ProwlMotion.base),
                      curve: ProwlMotion.emphasized,
                    ),
                    child: _AppIconBox(
                      style: _order[i],
                      iconColor: widget.iconColor,
                      size: 88,
                      selected: _order[i] == widget.style,
                    ),
                  ),
                ),
              ),
            ),
          ),
          const SizedBox(height: _s10),
          Text(
            names[style],
            maxLines: 1,
            style: const TextStyle(fontSize: 15, fontWeight: FontWeight.w600),
          ),
          const SizedBox(height: 6),
          Row(
            mainAxisAlignment: MainAxisAlignment.center,
            children: [
              for (var i = 0; i < _order.length; i++)
                AnimatedContainer(
                  duration: ProwlMotion.of(context, ProwlMotion.fast),
                  curve: ProwlMotion.emphasized,
                  width: i == _page ? 14 : 5,
                  height: 5,
                  margin: const EdgeInsets.symmetric(horizontal: 2),
                  decoration: BoxDecoration(
                    color: i == _page ? cs.primary : cs.outlineVariant,
                    borderRadius: BorderRadius.circular(999),
                  ),
                ),
            ],
          ),
          const SizedBox(height: _s16),
          FilledButton(
            key: const ValueKey('icon-apply'),
            onPressed: (_applying || style == widget.style)
                ? null
                : () => _apply(style),
            style: FilledButton.styleFrom(
              minimumSize: const Size(160, 48),
              padding: const EdgeInsets.symmetric(horizontal: 28, vertical: 12),
              shape: const StadiumBorder(),
            ),
            child: Text(
              style == widget.style ? t('iconApplied') : t('iconApply'),
              maxLines: 1,
              style: const TextStyle(fontSize: 15, fontWeight: FontWeight.w600),
            ),
          ),
        ],
      ),
    );
  }
}

class AppearancePage extends StatelessWidget {
  const AppearancePage({super.key});

  Widget _section(BuildContext context, String title) => Padding(
    padding: const EdgeInsets.fromLTRB(_s6, _s6, _s6, _s10),
    child: Text(
      title,
      style: TextStyle(
        fontSize: 13,
        fontWeight: FontWeight.w600,
        color: Theme.of(context).colorScheme.onSurfaceVariant,
      ),
    ),
  );

  /// 色盘空选择：斜杠圆，点选清除自选色回默认。
  Widget _emptyColorTile(
    BuildContext context, {
    required bool selected,
    required VoidCallback onTap,
    bool circle = false,
  }) {
    final cs = Theme.of(context).colorScheme;
    return _PressScale(
      child: GestureDetector(
        key: const ValueKey('palette-empty'),
        onTap: onTap,
        child: AnimatedContainer(
          duration: ProwlMotion.of(context, ProwlMotion.fast),
          curve: ProwlMotion.emphasized,
          width: circle ? 40 : null,
          height: circle ? 40 : null,
          decoration: BoxDecoration(
            shape: circle ? BoxShape.circle : BoxShape.rectangle,
            borderRadius: circle ? null : BorderRadius.circular(_rInner),
            color: cs.surfaceContainerLowest,
            border: selected
                ? Border.all(width: 3, color: cs.primary)
                : Border.all(color: cs.outlineVariant),
          ),
          child: Center(
            child: _optIcon(
              Icons.block_outlined,
              size: 20,
              color: selected ? cs.primary : cs.onSurfaceVariant,
            ),
          ),
        ),
      ),
    );
  }

  Widget _presetTile(
    BuildContext context,
    Snap snap,
    Color seed,
    bool selected,
    VoidCallback onTap,
  ) {
    final cs = Theme.of(context).colorScheme;
    return _PressScale(
      child: GestureDetector(
        onTap: onTap,
        child: AnimatedContainer(
          duration: ProwlMotion.of(context, ProwlMotion.fast),
          curve: ProwlMotion.emphasized,
          decoration: BoxDecoration(
            borderRadius: BorderRadius.circular(_rInner),
            border: selected
                ? Border.all(width: 3, color: cs.primary)
                : Border.all(color: cs.outlineVariant),
          ),
          child: ClipRRect(
            borderRadius: BorderRadius.circular(_rChip + 1),
            child: CustomPaint(painter: _QuadrantPainter(seed)),
          ),
        ),
      ),
    );
  }

  /// 实时预览：底栏悬浮黄金比例、显示文字、显示项实时渲染，
  /// 胶囊走黄金内距公式，与真底栏同几何。
  Widget _previewCard(
    BuildContext context,
    Snap snap,
    ColorScheme cs,
    Color iconColor,
  ) {
    const floating = true;
    final showText = snap.boolOr('navShowText', true);
    final items = <(IconData, IconData, String)>[
      if (snap.boolOr('navShowHome', true))
        (Icons.home, Icons.home_outlined, t('home')),
      if (snap.boolOr('navShowConfigs', true))
        (Icons.folder, Icons.folder_outlined, t('configs')),
      if (snap.boolOr('navShowRules', true))
        (Icons.inventory_2, Icons.inventory_2_outlined, t('rulesSection')),
      (Icons.settings, Icons.settings_outlined, t('settings')),
    ];
    final barH = showText ? 64.0 : 52.0;
    final itemW = navGoldenItemW(barH);
    final barW = itemW * items.length;
    return Card(
      child: Padding(
        padding: const EdgeInsets.all(_s16),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            Text(
              t('preview'),
              style: TextStyle(fontSize: 13, color: cs.onSurfaceVariant),
            ),
            const SizedBox(height: _s10),
            Container(
              padding: const EdgeInsets.fromLTRB(_s10, _s10, _s10, 0),
              decoration: BoxDecoration(
                color: cs.surface,
                borderRadius: BorderRadius.circular(_rInner),
                border: Border.all(color: cs.outlineVariant),
              ),
              child: Column(
                children: [
                  Row(
                    children: [
                      CircleAvatar(
                        radius: 14,
                        backgroundColor: Colors.white,
                        child: _CatIcon(
                          size: 24,
                          color: iconColor,
                          pawFill: Colors.white,
                        ),
                      ),
                      const SizedBox(width: _s10),
                      Expanded(
                        child: Container(
                          height: 10,
                          decoration: BoxDecoration(
                            color: cs.surfaceContainerHigh,
                            borderRadius: BorderRadius.circular(5),
                          ),
                        ),
                      ),
                      const SizedBox(width: _s10),
                      _switch(value: true, onChanged: (_) {}),
                    ],
                  ),
                  const SizedBox(height: _s16),
                  // 底栏预览：悬浮居中窄胶囊，贴底全宽贴边
                  Padding(
                    padding: const EdgeInsets.only(bottom: _s10),
                    child: FittedBox(
                      fit: BoxFit.scaleDown,
                      child: SizedBox(
                        width: barW,
                        child: _previewNav(
                          cs,
                          items,
                          floating,
                          showText,
                          barH,
                          itemW,
                        ),
                      ),
                    ),
                  ),
                ],
              ),
            ),
          ],
        ),
      ),
    );
  }

  Widget _previewNav(
    ColorScheme cs,
    List<(IconData, IconData, String)> items,
    bool floating,
    bool showText,
    double barH,
    double itemW,
  ) {
    final geo = navCapsuleGeometry(
      barH: barH,
      itemW: itemW,
      inset: navOptimalInset(barH),
    );
    return Container(
      height: barH,
      decoration: BoxDecoration(
        color: floating ? cs.surfaceContainerLowest : cs.surface,
        borderRadius: floating
            ? BorderRadius.circular(geo.outerR)
            : BorderRadius.zero,
        border: floating ? Border.all(color: cs.outlineVariant) : null,
      ),
      child: Stack(
        children: [
          Positioned(
            left: geo.inset,
            top: geo.inset,
            width: geo.capsuleW,
            height: geo.capsuleH,
            child: Container(
              decoration: BoxDecoration(
                color: cs.primaryContainer,
                borderRadius: BorderRadius.circular(geo.innerR),
              ),
            ),
          ),
          Row(
            children: [
              for (var i = 0; i < items.length; i++)
                SizedBox(
                  width: itemW,
                  child: Column(
                    mainAxisAlignment: MainAxisAlignment.center,
                    children: [
                      _optIcon(
                        i == 0 ? items[i].$1 : items[i].$2,
                        size: _iconAction,
                        color: i == 0 ? cs.primary : cs.onSurfaceVariant,
                      ),
                      if (showText)
                        Text(
                          items[i].$3,
                          maxLines: 1,
                          style: TextStyle(
                            fontSize: 11,
                            color: i == 0 ? cs.primary : cs.onSurfaceVariant,
                          ),
                        ),
                    ],
                  ),
                ),
            ],
          ),
        ],
      ),
    );
  }

  @override
  Widget build(BuildContext context) {
    return Scaffold(
      appBar: AppBar(
        leading: _backButton(context),
        title: Text(t('appearance')),
        elevation: 0,
      ),
      body: ValueListenableBuilder<Snap>(
        valueListenable: _snap,
        builder: (context, snap, _) {
          final cs = Theme.of(context).colorScheme;
          final presets = snap.list('presets');
          return _pageKeyed('appearance', [
            Column(
              crossAxisAlignment: CrossAxisAlignment.stretch,
              children: [
                _section(context, t('theme')),
                IntrinsicHeight(
                  child: Row(
                    crossAxisAlignment: CrossAxisAlignment.stretch,
                    children: [
                      for (var i = 0; i < 3; i++) ...[
                        if (i > 0) const SizedBox(width: _s10),
                        Expanded(
                          child: GestureDetector(
                            onTap: () async {
                              await _call('setTheme', {'value': i});
                              await _refresh();
                            },
                            child: AnimatedContainer(
                              duration: ProwlMotion.of(
                                context,
                                ProwlMotion.fast,
                              ),
                              curve: ProwlMotion.emphasized,
                              padding: const EdgeInsets.symmetric(
                                vertical: _s16,
                              ),
                              decoration: BoxDecoration(
                                color: snap.integer('theme') == i
                                    ? cs.primaryContainer
                                    : cs.surfaceContainerLowest,
                                borderRadius: BorderRadius.circular(_radius),
                                border: Border.all(
                                  color: snap.integer('theme') == i
                                      ? cs.primary
                                      : cs.outlineVariant,
                                ),
                              ),
                              child: Column(
                                children: [
                                  _optIcon(
                                    [
                                      Icons.brightness_auto_outlined,
                                      Icons.light_mode_outlined,
                                      Icons.dark_mode_outlined,
                                    ][i],
                                    size: _iconAction,
                                    color: snap.integer('theme') == i
                                        ? cs.onPrimaryContainer
                                        : cs.onSurfaceVariant,
                                  ),
                                  const SizedBox(height: _s6),
                                  Text(
                                    [
                                      t('themeSystem'),
                                      t('themeLight'),
                                      t('themeDark'),
                                    ][i],
                                    maxLines: 1,
                                    style: TextStyle(
                                      fontSize: 13,
                                      fontWeight: snap.integer('theme') == i
                                          ? FontWeight.w700
                                          : FontWeight.w500,
                                    ),
                                  ),
                                  SizedBox(
                                    height: 20,
                                    child: snap.integer('theme') == i
                                        ? _optIcon(
                                            Icons.check,
                                            size: _iconRow,
                                            color: cs.onPrimaryContainer,
                                          )
                                        : null,
                                  ),
                                ],
                              ),
                            ),
                          ),
                        ),
                      ],
                    ],
                  ),
                ),
              ],
            ),
            Column(
              crossAxisAlignment: CrossAxisAlignment.stretch,
              children: [
                _section(context, t('themeStyle')),
                IntrinsicHeight(
                  child: Row(
                    crossAxisAlignment: CrossAxisAlignment.stretch,
                    children: [
                      for (var i = 1; i < 3; i++) ...[
                        if (i > 1) const SizedBox(width: _s10),
                        Expanded(
                          child: GestureDetector(
                            onTap: () async {
                              await _call('setThemeStyle', {'value': i});
                              await _refresh();
                            },
                            child: AnimatedContainer(
                              duration: ProwlMotion.of(
                                context,
                                ProwlMotion.fast,
                              ),
                              curve: ProwlMotion.emphasized,
                              padding: const EdgeInsets.all(_s10),
                              decoration: BoxDecoration(
                                color: snap.integer('themeStyle') == i
                                    ? cs.primaryContainer
                                    : cs.surfaceContainerLowest,
                                borderRadius: BorderRadius.circular(_radius),
                                border: Border.all(
                                  color: snap.integer('themeStyle') == i
                                      ? cs.primary
                                      : cs.outlineVariant,
                                ),
                              ),
                              child: Column(
                                children: [
                                  // 小预览：浅灰底白卡蓝点
                                  Container(
                                    height: 56,
                                    padding: const EdgeInsets.all(8),
                                    decoration: BoxDecoration(
                                      color: const Color(0xFFF2F3F5),
                                      borderRadius: BorderRadius.circular(
                                        _rInner,
                                      ),
                                    ),
                                    child: Container(
                                      decoration: BoxDecoration(
                                        color: Colors.white,
                                        borderRadius: BorderRadius.circular(14),
                                      ),
                                      child: Row(
                                        children: [
                                          const SizedBox(width: 10),
                                          Container(
                                            width: 18,
                                            height: 18,
                                            decoration: BoxDecoration(
                                              color: cs.primary,
                                              shape: BoxShape.circle,
                                            ),
                                          ),
                                          const SizedBox(width: 8),
                                          Expanded(
                                            child: Container(
                                              height: 8,
                                              decoration: BoxDecoration(
                                                color:
                                                    cs.surfaceContainerHighest,
                                                borderRadius:
                                                    BorderRadius.circular(4),
                                              ),
                                            ),
                                          ),
                                          const SizedBox(width: 10),
                                        ],
                                      ),
                                    ),
                                  ),
                                  const SizedBox(height: _s10),
                                  Text(
                                    i == 2 ? t('styleSimple') : t('styleFresh'),
                                    maxLines: 1,
                                    style: TextStyle(
                                      fontSize: 13,
                                      height: 1.2,
                                      fontWeight:
                                          snap.integer('themeStyle') == i
                                          ? FontWeight.w700
                                          : FontWeight.w500,
                                    ),
                                  ),
                                  SizedBox(
                                    height: 20,
                                    child: snap.integer('themeStyle') == i
                                        ? _optIcon(
                                            Icons.check,
                                            size: _iconRow,
                                            color: cs.onPrimaryContainer,
                                          )
                                        : null,
                                  ),
                                ],
                              ),
                            ),
                          ),
                        ),
                      ],
                    ],
                  ),
                ),
              ],
            ),
            Column(
              crossAxisAlignment: CrossAxisAlignment.stretch,
              children: [
                _section(context, t('palette')),
                Card(
                  child: Padding(
                    padding: const EdgeInsets.all(_s16),
                    child: GridView.count(
                      crossAxisCount: 6,
                      shrinkWrap: true,
                      physics: const NeverScrollableScrollPhysics(),
                      mainAxisSpacing: 12,
                      crossAxisSpacing: 12,
                      children: [
                        _emptyColorTile(
                          context,
                          selected: !snap.boolean('accentExplicit'),
                          onTap: () async {
                            try {
                              await _call('clearCustomColor');
                              await _refresh();
                            } catch (e) {
                              if (context.mounted) _toast(context, '$e');
                            }
                          },
                        ),
                        for (final p in presets)
                          _presetTile(
                            context,
                            snap,
                            Color((p as num).toInt() & 0xFFFFFFFF),
                            snap.boolean('accentExplicit') &&
                                snap.integer('customColor') == p.toInt(),
                            () => _saveColor(
                              context,
                              Color(p.toInt() & 0xFFFFFFFF),
                            ),
                          ),
                        GestureDetector(
                          onTap: () => Navigator.push(
                            context,
                            _route(context, const PalettePage()),
                          ),
                          child: Container(
                            decoration: BoxDecoration(
                              borderRadius: BorderRadius.circular(_rInner),
                              border: Border.all(color: cs.outlineVariant),
                              gradient: const SweepGradient(
                                colors: [
                                  Colors.red,
                                  Colors.orange,
                                  Colors.yellow,
                                  Colors.green,
                                  Colors.blue,
                                  Colors.purple,
                                  Colors.red,
                                ],
                              ),
                            ),
                            child: _optIcon(
                              Icons.colorize,
                              size: _iconAction,
                              color: Colors.white,
                            ),
                          ),
                        ),
                      ],
                    ),
                  ),
                ),
              ],
            ),
            Column(
              crossAxisAlignment: CrossAxisAlignment.stretch,
              children: [
                _section(context, t('appIcon')),
                Card(
                  child: _IconCarousel(
                    style: snap.integer('iconStyle'),
                    iconColor: _seedBlue,
                  ),
                ),
              ],
            ),
            Column(
              crossAxisAlignment: CrossAxisAlignment.stretch,
              children: [
                _section(context, t('language')),
                _card(context, [
                  for (final opt in const [
                    (-1, ''),
                    (0, '简体中文'),
                    (1, 'English'),
                    (2, '日本語'),
                    (3, '한국어'),
                  ])
                    _row(
                      context,
                      icon: Icons.language_outlined,
                      title: opt.$1 == -1 ? t('themeSystem') : opt.$2,
                      selected:
                          (snap.m['language'] is num
                              ? (snap.m['language'] as num).toInt()
                              : -1) ==
                          opt.$1,
                      trailing:
                          (snap.m['language'] is num
                                  ? (snap.m['language'] as num).toInt()
                                  : -1) ==
                              opt.$1
                          ? _optIcon(
                              Icons.check,
                              size: _iconRow,
                              color: cs.primary,
                            )
                          : null,
                      onTap: () async {
                        try {
                          await _call('setLanguage', {'value': opt.$1});
                          await _refresh();
                        } catch (e) {
                          if (context.mounted) _toast(context, '$e');
                        }
                      },
                    ),
                ]),
              ],
            ),
            _card(context, [
              _switchRow(
                context,
                icon: Icons.text_fields,
                title: t('followSystemFont'),
                value: snap.boolOr('followSystemFont', true),
                onChanged: (v) => _prefBool(context, 'follow_system_font', v),
              ),
              _switchRow(
                context,
                icon: Icons.animation_outlined,
                title: t('animations'),
                value: snap.boolOr('animations', true),
                onChanged: (v) => _prefBool(context, 'animations', v),
              ),
            ]),
            _card(context, [
              _switchRow(
                context,
                icon: Icons.label_outline,
                title: t('navShowText'),
                value: snap.boolOr('navShowText', true),
                onChanged: (v) => _prefBool(context, 'nav_show_text', v),
              ),
            ]),
            _previewCard(context, snap, cs, _seedBlue),
            Column(
              crossAxisAlignment: CrossAxisAlignment.stretch,
              children: [
                _section(context, t('navShowItems')),
                _card(context, [
                  _switchRow(
                    context,
                    icon: Icons.home_outlined,
                    title: t('home'),
                    value: snap.boolOr('navShowHome', true),
                    onChanged: (v) => _prefBool(context, 'nav_show_home', v),
                  ),
                  _switchRow(
                    context,
                    icon: Icons.folder_outlined,
                    title: t('configs'),
                    value: snap.boolOr('navShowConfigs', true),
                    onChanged: (v) => _prefBool(context, 'nav_show_configs', v),
                  ),
                  _switchRow(
                    context,
                    icon: Icons.inventory_2_outlined,
                    title: t('rulesSection'),
                    value: snap.boolOr('navShowRules', true),
                    onChanged: (v) => _prefBool(context, 'nav_show_rules', v),
                  ),
                  _switchRow(
                    context,
                    icon: Icons.settings_outlined,
                    title: t('settings'),
                    value: true,
                    onChanged: null,
                  ),
                ]),
              ],
            ),
          ]);
        },
      ),
    );
  }
}

/// Prowl 信号猫图标：按 Jamie 定稿主图标比例描摹（主体占画布约
/// 85% 宽、四周留白，三道信号弧）。线条色跟随图标色/强调色，
/// 信号弧保留绿，与桌面图标同几何。
class _CatIcon extends StatelessWidget {
  final double size;
  final Color color;
  final Color pawFill;
  final Color signalColor;
  const _CatIcon({
    required this.size,
    required this.color,
    this.pawFill = Colors.transparent,
    this.signalColor = const Color(0xFF0DBD8B),
  });
  @override
  Widget build(BuildContext context) => CustomPaint(
    size: Size(size, size),
    painter: _CatPainter(color, pawFill, signalColor),
  );
}

class _CatPainter extends CustomPainter {
  final Color color;
  final Color pawFill;
  final Color _signal;
  const _CatPainter(this.color, this.pawFill, this._signal);
  @override
  void paint(Canvas canvas, Size size) {
    final k = size.width / 100;
    Paint stroke(Color c, double w) => Paint()
      ..style = PaintingStyle.stroke
      ..strokeCap = StrokeCap.round
      ..strokeJoin = StrokeJoin.round
      // 小尺寸保线宽可辨，大尺寸严格按定稿比例
      ..strokeWidth = math.max(w * k, w * 0.42)
      ..color = c;
    canvas.drawPath(
      Path()
        ..moveTo(22.1 * k, 49.6 * k)
        ..cubicTo(22.7 * k, 44.5 * k, 24 * k, 41.8 * k, 23.2 * k, 37 * k)
        ..cubicTo(22.2 * k, 30 * k, 23 * k, 21.6 * k, 26.2 * k, 18.9 * k)
        ..cubicTo(28 * k, 17.4 * k, 31 * k, 19 * k, 34 * k, 21.6 * k)
        ..cubicTo(37 * k, 24 * k, 39.5 * k, 26.5 * k, 41 * k, 28.3 * k)
        ..cubicTo(46 * k, 26.7 * k, 54 * k, 26.7 * k, 59 * k, 28.3 * k)
        ..cubicTo(60.5 * k, 26.5 * k, 63 * k, 24 * k, 66 * k, 21.6 * k)
        ..cubicTo(69 * k, 19 * k, 72 * k, 17.4 * k, 73.8 * k, 18.9 * k)
        ..cubicTo(77 * k, 21.6 * k, 77.8 * k, 30 * k, 76.8 * k, 37 * k)
        ..cubicTo(76 * k, 41.8 * k, 77.3 * k, 44.5 * k, 77.9 * k, 49.6 * k),
      stroke(color, 1.42),
    );
    canvas.drawPath(
      Path()
        ..moveTo(23.8 * k, 59 * k)
        ..cubicTo(25 * k, 65 * k, 29 * k, 70 * k, 34.5 * k, 72.2 * k)
        ..cubicTo(41 * k, 75.3 * k, 59 * k, 75.3 * k, 65.5 * k, 72.2 * k)
        ..cubicTo(71 * k, 69.6 * k, 75 * k, 65 * k, 76.2 * k, 59 * k),
      stroke(color, 1.42),
    );
    canvas.drawPath(
      Path()
        ..moveTo(29 * k, 24 * k)
        ..quadraticBezierTo(33.5 * k, 27.5 * k, 35.5 * k, 31.8 * k)
        ..quadraticBezierTo(32 * k, 35 * k, 28.8 * k, 38.5 * k),
      stroke(color, 1.28),
    );
    canvas.drawPath(
      Path()
        ..moveTo(71 * k, 24 * k)
        ..quadraticBezierTo(66.5 * k, 27.5 * k, 64.5 * k, 31.8 * k)
        ..quadraticBezierTo(68 * k, 35 * k, 71.2 * k, 38.5 * k),
      stroke(color, 1.28),
    );
    canvas.drawPath(
      Path()
        ..moveTo(17.8 * k, 51 * k)
        ..quadraticBezierTo(14.6 * k, 57.2 * k, 17.8 * k, 63.5 * k),
      stroke(_signal, 1.42),
    );
    canvas.drawPath(
      Path()
        ..moveTo(82.2 * k, 51 * k)
        ..quadraticBezierTo(85.4 * k, 57.2 * k, 82.2 * k, 63.5 * k),
      stroke(_signal, 1.55),
    );
    canvas.drawPath(
      Path()
        ..moveTo(14.7 * k, 48.5 * k)
        ..quadraticBezierTo(9.7 * k, 57.2 * k, 14.7 * k, 65.8 * k),
      stroke(_signal, 1.42),
    );
    canvas.drawPath(
      Path()
        ..moveTo(85.3 * k, 48.5 * k)
        ..quadraticBezierTo(90.3 * k, 57.2 * k, 85.3 * k, 65.8 * k),
      stroke(_signal, 1.55),
    );
    canvas.drawPath(
      Path()
        ..moveTo(11 * k, 46.2 * k)
        ..quadraticBezierTo(5.4 * k, 57.2 * k, 11.5 * k, 68.1 * k),
      stroke(_signal, 1.42),
    );
    canvas.drawPath(
      Path()
        ..moveTo(89 * k, 46.2 * k)
        ..quadraticBezierTo(94.6 * k, 57.2 * k, 88.5 * k, 68.1 * k),
      stroke(_signal, 1.55),
    );
    canvas.drawPath(
      Path()
        ..moveTo(32.3 * k, 53.8 * k)
        ..lineTo(19.5 * k, 51.8 * k),
      stroke(_signal, 1.36),
    );
    canvas.drawPath(
      Path()
        ..moveTo(67.7 * k, 53.8 * k)
        ..lineTo(80.5 * k, 51.8 * k),
      stroke(_signal, 1.45),
    );
    canvas.drawPath(
      Path()
        ..moveTo(32.5 * k, 57.2 * k)
        ..lineTo(19.6 * k, 57.2 * k),
      stroke(_signal, 1.36),
    );
    canvas.drawPath(
      Path()
        ..moveTo(67.5 * k, 57.2 * k)
        ..lineTo(80.4 * k, 57.2 * k),
      stroke(_signal, 1.45),
    );
    canvas.drawPath(
      Path()
        ..moveTo(32.3 * k, 60.8 * k)
        ..lineTo(20 * k, 63.8 * k),
      stroke(_signal, 1.36),
    );
    canvas.drawPath(
      Path()
        ..moveTo(67.7 * k, 60.8 * k)
        ..lineTo(80 * k, 63.8 * k),
      stroke(_signal, 1.45),
    );
    canvas.drawPath(
      Path()
        ..moveTo(33.2 * k, 49.8 * k)
        ..quadraticBezierTo(38 * k, 44.7 * k, 42.9 * k, 49.8 * k),
      stroke(color, 1.42),
    );
    canvas.drawPath(
      Path()
        ..moveTo(66.8 * k, 49.8 * k)
        ..quadraticBezierTo(62 * k, 44.7 * k, 57.1 * k, 49.8 * k),
      stroke(color, 1.55),
    );
    canvas.drawPath(
      Path()
        ..moveTo(46.9 * k, 54.2 * k)
        ..quadraticBezierTo(50 * k, 53.1 * k, 53.1 * k, 54.2 * k)
        ..quadraticBezierTo(52.4 * k, 57.6 * k, 50 * k, 57.9 * k)
        ..quadraticBezierTo(47.6 * k, 57.6 * k, 46.9 * k, 54.2 * k)
        ..close(),
      Paint()..color = color,
    );
    canvas.drawPath(
      Path()
        ..moveTo(50 * k, 57.9 * k)
        ..cubicTo(50 * k, 60.6 * k, 48.4 * k, 61.9 * k, 45.7 * k, 61.7 * k)
        ..cubicTo(43.9 * k, 61.6 * k, 42.7 * k, 60.7 * k, 42.3 * k, 59.2 * k),
      stroke(color, 1.36),
    );
    canvas.drawPath(
      Path()
        ..moveTo(50 * k, 57.9 * k)
        ..cubicTo(50 * k, 60.6 * k, 51.6 * k, 61.9 * k, 54.3 * k, 61.7 * k)
        ..cubicTo(56.1 * k, 61.6 * k, 57.3 * k, 60.7 * k, 57.7 * k, 59.2 * k),
      stroke(color, 1.45),
    );
    final pawPath = Path()
      ..moveTo(28.8 * k, 79.5 * k)
      ..cubicTo(27.9 * k, 75 * k, 30 * k, 71 * k, 34.5 * k, 70.6 * k)
      ..cubicTo(40 * k, 70.2 * k, 44 * k, 73.5 * k, 44.3 * k, 77.5 * k)
      ..cubicTo(44.4 * k, 79.5 * k, 44 * k, 81.5 * k, 42.4 * k, 82.2 * k)
      ..quadraticBezierTo(40.4 * k, 82.3 * k, 39.2 * k, 80.7 * k)
      ..quadraticBezierTo(38 * k, 82.3 * k, 36.4 * k, 82.2 * k)
      ..quadraticBezierTo(35.4 * k, 82.1 * k, 34.8 * k, 80.7 * k)
      ..quadraticBezierTo(34 * k, 82.2 * k, 32.2 * k, 82.2 * k)
      ..cubicTo(30.2 * k, 82.2 * k, 29 * k, 81.2 * k, 28.8 * k, 79.5 * k)
      ..close();
    if (pawFill != Colors.transparent) {
      canvas.drawPath(pawPath, Paint()..color = pawFill);
    }
    canvas.drawPath(pawPath, stroke(color, 1.42));
    final pawPath2 = Path()
      ..moveTo(71.2 * k, 79.5 * k)
      ..cubicTo(72.1 * k, 75 * k, 70 * k, 71 * k, 65.5 * k, 70.6 * k)
      ..cubicTo(60 * k, 70.2 * k, 56 * k, 73.5 * k, 55.7 * k, 77.5 * k)
      ..cubicTo(55.6 * k, 79.5 * k, 56 * k, 81.5 * k, 57.6 * k, 82.2 * k)
      ..quadraticBezierTo(59.6 * k, 82.3 * k, 60.8 * k, 80.7 * k)
      ..quadraticBezierTo(62 * k, 82.3 * k, 63.6 * k, 82.2 * k)
      ..quadraticBezierTo(64.6 * k, 82.1 * k, 65.2 * k, 80.7 * k)
      ..quadraticBezierTo(66 * k, 82.2 * k, 67.8 * k, 82.2 * k)
      ..cubicTo(69.8 * k, 82.2 * k, 71 * k, 81.2 * k, 71.2 * k, 79.5 * k)
      ..close();
    if (pawFill != Colors.transparent) {
      canvas.drawPath(pawPath2, Paint()..color = pawFill);
    }
    canvas.drawPath(pawPath2, stroke(color, 1.55));
    canvas.drawPath(
      Path()
        ..moveTo(34.8 * k, 78.4 * k)
        ..lineTo(34.8 * k, 80.7 * k),
      stroke(color, 1.22),
    );
    canvas.drawPath(
      Path()
        ..moveTo(65.2 * k, 78.4 * k)
        ..lineTo(65.2 * k, 80.7 * k),
      stroke(color, 1.3),
    );
    canvas.drawPath(
      Path()
        ..moveTo(39.2 * k, 78.4 * k)
        ..lineTo(39.2 * k, 80.7 * k),
      stroke(color, 1.22),
    );
    canvas.drawPath(
      Path()
        ..moveTo(60.8 * k, 78.4 * k)
        ..lineTo(60.8 * k, 80.7 * k),
      stroke(color, 1.3),
    );
  }

  @override
  bool shouldRepaint(_CatPainter old) =>
      old.color != color || old.pawFill != pawFill || old._signal != _signal;
}

/// 记忆点款实心猫：剪影 + 信号胡须，与桌面图标同几何（108 画布）。
class _FilledCatIcon extends StatelessWidget {
  final double size;
  final Color fill;
  final Color face;
  const _FilledCatIcon({
    required this.size,
    required this.fill,
    required this.face,
  });
  @override
  Widget build(BuildContext context) => CustomPaint(
    size: Size(size, size),
    painter: _FilledCatPainter(fill, face),
  );
}

class _FilledCatPainter extends CustomPainter {
  final Color fill;
  final Color face;
  const _FilledCatPainter(this.fill, this.face);
  @override
  void paint(Canvas canvas, Size size) {
    final k = size.width / 108;
    canvas.drawPath(
      Path()
        ..moveTo(30 * k, 50 * k)
        ..lineTo(27 * k, 26 * k)
        ..lineTo(45 * k, 38 * k)
        ..quadraticBezierTo(54 * k, 34 * k, 63 * k, 38 * k)
        ..lineTo(81 * k, 26 * k)
        ..lineTo(78 * k, 50 * k)
        ..quadraticBezierTo(84 * k, 64 * k, 74 * k, 74 * k)
        ..quadraticBezierTo(64 * k, 84 * k, 54 * k, 84 * k)
        ..quadraticBezierTo(44 * k, 84 * k, 34 * k, 74 * k)
        ..quadraticBezierTo(24 * k, 64 * k, 30 * k, 50 * k)
        ..close(),
      Paint()..color = fill,
    );
    final stroke = Paint()
      ..style = PaintingStyle.stroke
      ..strokeCap = StrokeCap.round
      ..strokeWidth = 3 * k
      ..color = face;
    canvas.drawPath(
      Path()
        ..moveTo(38 * k, 58 * k)
        ..quadraticBezierTo(42 * k, 54 * k, 46 * k, 58 * k)
        ..moveTo(62 * k, 58 * k)
        ..quadraticBezierTo(66 * k, 54 * k, 70 * k, 58 * k)
        ..moveTo(48 * k, 68 * k)
        ..quadraticBezierTo(51 * k, 71 * k, 54 * k, 68 * k)
        ..quadraticBezierTo(57 * k, 71 * k, 60 * k, 68 * k),
      stroke,
    );
    canvas.drawPath(
      Path()
        ..moveTo(51 * k, 63 * k)
        ..lineTo(57 * k, 63 * k)
        ..lineTo(54 * k, 67 * k)
        ..close(),
      Paint()..color = face,
    );
    final sig = Paint()
      ..style = PaintingStyle.stroke
      ..strokeCap = StrokeCap.round
      ..strokeWidth = 3.2 * k
      ..color = face;
    canvas.drawPath(
      Path()
        ..moveTo(34 * k, 56 * k)
        ..lineTo(20 * k, 53 * k)
        ..moveTo(34 * k, 62 * k)
        ..lineTo(20 * k, 62 * k)
        ..moveTo(74 * k, 56 * k)
        ..lineTo(88 * k, 53 * k)
        ..moveTo(74 * k, 62 * k)
        ..lineTo(88 * k, 62 * k)
        ..moveTo(17 * k, 48 * k)
        ..quadraticBezierTo(11 * k, 58 * k, 17 * k, 68 * k)
        ..moveTo(91 * k, 48 * k)
        ..quadraticBezierTo(97 * k, 58 * k, 91 * k, 68 * k)
        ..moveTo(12 * k, 44 * k)
        ..quadraticBezierTo(4 * k, 58 * k, 12 * k, 72 * k)
        ..moveTo(96 * k, 44 * k)
        ..quadraticBezierTo(104 * k, 58 * k, 96 * k, 72 * k),
      sig,
    );
  }

  @override
  bool shouldRepaint(_FilledCatPainter old) =>
      old.fill != fill || old.face != face;
}

class _QuadrantPainter extends CustomPainter {
  final Color seed;
  const _QuadrantPainter(this.seed);
  @override
  void paint(Canvas canvas, Size size) {
    final w = size.width / 2;
    final h = size.height / 2;
    final colors = [
      _tonal(seed, 0.55, 0.88),
      seed,
      _tonal(seed, 0.38, 0.90),
      _tonal(seed, 0.55, 0.30),
    ];
    final rects = [
      Rect.fromLTWH(0, 0, w, h),
      Rect.fromLTWH(w, 0, w, h),
      Rect.fromLTWH(0, h, w, h),
      Rect.fromLTWH(w, h, w, h),
    ];
    for (var i = 0; i < 4; i++) {
      canvas.drawRect(rects[i], Paint()..color = colors[i]);
    }
  }

  @override
  bool shouldRepaint(_QuadrantPainter old) => old.seed != seed;
}

/// 稳妥色板 24 色：覆盖图标主题色与常用强调色，点选即存。
const _stableSwatches = <Color>[
  Color(0xFF1B6EF3),
  Color(0xFF0B3C6C),
  Color(0xFF2B3A67),
  Color(0xFF00A3FF),
  Color(0xFF00B8A9),
  Color(0xFF2EBF9B),
  Color(0xFF34C759),
  Color(0xFF7AC74F),
  Color(0xFFC9A227),
  Color(0xFFFFB020),
  Color(0xFFFF7A1A),
  Color(0xFFFF7A66),
  Color(0xFFF04438),
  Color(0xFFE5488C),
  Color(0xFFB45CF0),
  Color(0xFF8B7CF0),
  Color(0xFF5B5BD6),
  Color(0xFF7A5C3E),
  Color(0xFF8E8E93),
  Color(0xFF48484A),
  Color(0xFF0F766E),
  Color(0xFF0369A1),
  Color(0xFFBE185D),
  Color(0xFFB45309),
];

class PalettePage extends StatelessWidget {
  const PalettePage({super.key});
  @override
  Widget build(BuildContext context) {
    return Scaffold(
      appBar: AppBar(
        leading: _backButton(context),
        title: Text(t('palette')),
        elevation: 0,
      ),
      body: ValueListenableBuilder<Snap>(
        valueListenable: _snap,
        builder: (context, snap, _) {
          final presets = snap.list('presets');
          return _pageKeyed('palette', [
            Card(
              child: Padding(
                padding: const EdgeInsets.all(_s26),
                child: Column(
                  children: [
                    Row(
                      children: [
                        Expanded(
                          child: Center(
                            child: GestureDetector(
                              key: const ValueKey('palette-empty'),
                              onTap: () async {
                                try {
                                  await _call('clearCustomColor');
                                  await _refresh();
                                } catch (e) {
                                  if (context.mounted) _toast(context, '$e');
                                }
                              },
                              child: Container(
                                width: 46,
                                height: 46,
                                decoration: BoxDecoration(
                                  shape: BoxShape.circle,
                                  color: Theme.of(context)
                                      .colorScheme
                                      .surfaceContainerLowest,
                                  border: !snap.boolean('accentExplicit')
                                      ? Border.all(
                                          width: 3,
                                          color: Theme.of(context)
                                              .colorScheme
                                              .primary,
                                        )
                                      : Border.all(
                                          color: Theme.of(context)
                                              .colorScheme
                                              .outlineVariant,
                                        ),
                                ),
                                child: _optIcon(
                                  Icons.block_outlined,
                                  size: 20,
                                  color: Theme.of(context)
                                      .colorScheme
                                      .onSurfaceVariant,
                                ),
                              ),
                            ),
                          ),
                        ),
                        for (final p in presets)
                          Expanded(
                            child: Center(
                              child: GestureDetector(
                                onTap: () => _saveColor(
                                  context,
                                  Color(p.toInt() & 0xFFFFFFFF),
                                ),
                                child: AnimatedContainer(
                                  duration: ProwlMotion.of(
                                    context,
                                    ProwlMotion.fast,
                                  ),
                                  curve: ProwlMotion.emphasized,
                                  width: 46,
                                  height: 46,
                                  decoration: BoxDecoration(
                                    shape: BoxShape.circle,
                                    color: Color(p.toInt()),
                                    border:
                                        snap.boolean('accentExplicit') &&
                                            snap.integer('customColor') ==
                                                p.toInt()
                                        ? Border.all(
                                            width: 3,
                                            color: Theme.of(context)
                                                .colorScheme
                                                .onSurface,
                                          )
                                        : null,
                                  ),
                                ),
                              ),
                            ),
                          ),
                      ],
                    ),
                    const SizedBox(height: _s26),
                    // 稳妥色板：点选即生效（旧色轮拖动与滚动打架、无法使用，已删）
                    GridView.count(
                      key: const ValueKey('palette-swatches'),
                      crossAxisCount: 6,
                      shrinkWrap: true,
                      physics: const NeverScrollableScrollPhysics(),
                      mainAxisSpacing: 12,
                      crossAxisSpacing: 12,
                      children: [
                        for (final c in _stableSwatches)
                          GestureDetector(
                            onTap: () => _saveColor(context, c),
                            child: AnimatedContainer(
                              duration: ProwlMotion.of(
                                context,
                                ProwlMotion.fast,
                              ),
                              curve: ProwlMotion.emphasized,
                              decoration: BoxDecoration(
                                shape: BoxShape.circle,
                                color: c,
                                border:
                                    snap.boolean('accentExplicit') &&
                                        snap.integer('customColor') ==
                                            c.toARGB32().toSigned(32)
                                    ? Border.all(
                                        width: 3,
                                        color: Theme.of(context)
                                            .colorScheme
                                            .onSurface,
                                      )
                                    : null,
                              ),
                              child:
                                  snap.boolean('accentExplicit') &&
                                      snap.integer('customColor') ==
                                          c.toARGB32().toSigned(32)
                                  ? _optIcon(
                                      Icons.check,
                                      size: 20,
                                      color: Colors.white,
                                    )
                                  : null,
                            ),
                          ),
                      ],
                    ),
                  ],
                ),
              ),
            ),
          ]);
        },
      ),
    );
  }
}

class PermissionsPage extends StatelessWidget {
  const PermissionsPage({super.key});
  @override
  Widget build(BuildContext context) {
    return Scaffold(
      appBar: AppBar(
        leading: _backButton(context),
        title: Text(t('permissions')),
        elevation: 0,
      ),
      body: ValueListenableBuilder<Snap>(
        valueListenable: _snap,
        builder: (context, snap, _) => _pageKeyed('permissions', [
          _card(context, [
            _row(
              context,
              icon: Icons.lock_open_outlined,
              title: t('permAll'),
              trailing: _switch(
                main: true,
                value: snap
                    .list('permissions')
                    .every((p) => (p as Map)['granted'] == true),
                onChanged: (v) async {
                  if (!v) return;
                  try {
                    await _call('permAll');
                  } catch (e) {
                    if (context.mounted) _toast(context, '$e');
                  }
                  await _refresh();
                },
              ),
            ),
            for (final p in snap.list('permissions'))
              _row(
                context,
                icon: Icons.lock_outline,
                title: t((p as Map)['labelKey'] as String? ?? ''),
                value: p['granted'] == true ? t('allowed') : t('notAllowed'),
                onTap: () async {
                  try {
                    final r = await _call('permClick', {
                      'key': p['key'] as String,
                    });
                    if (r == 'allowed' && context.mounted) {
                      _toast(context, t('allowed'));
                    }
                  } catch (e) {
                    if (context.mounted) _toast(context, '$e');
                  }
                  await _refresh();
                },
              ),
            _row(
              context,
              icon: Icons.restart_alt_outlined,
              title: t('autoStartSettings'),
              subtitle: t('keepAliveSub'),
              onTap: () async {
                try {
                  await _call('openAutoStartSettings');
                } catch (e) {
                  if (context.mounted) _toast(context, '$e');
                }
              },
            ),
            _row(
              context,
              icon: Icons.settings_outlined,
              title: t('appPermSettings'),
              onTap: () async {
                try {
                  await _call('openAppSettings');
                } catch (e) {
                  if (context.mounted) _toast(context, '$e');
                }
              },
            ),
          ]),
        ]),
      ),
    );
  }
}

/// 分应用绕过：统一多选模板，保存后 VpnService 真绕过。

class NodeSubPage extends StatelessWidget {
  const NodeSubPage({super.key});

  String _intervalLabel(int hours) => switch (hours) {
    0 => t('off'),
    6 => '每 6 小时',
    12 => '每 12 小时',
    24 => '每 1 天',
    72 => '每 3 天',
    _ => '$hours h',
  };

  @override
  Widget build(BuildContext context) {
    return ValueListenableBuilder<Snap>(
      valueListenable: _snap,
      builder: (context, snap, _) => Scaffold(
        appBar: AppBar(
          leading: _backButton(context),
          title: Text(t('nodeSub')),
          elevation: 0,
        ),
        body: _pageKeyed('node-sub', [
          _card(context, [
            _row(
              context,
              icon: Icons.cloud_sync_outlined,
              title: t('autoUpdateSub'),
              value: _intervalLabel(snap.integer('subAutoHours')),
              onTap: () async {
                final v = await _showProwlSheet<int>(
                  context: context,
                  showDragHandle: true,
                  builder: (ctx) => SafeArea(
                    child: Padding(
                      padding: const EdgeInsets.fromLTRB(_s16, 0, _s16, _s16),
                      child: _sheetCard(ctx, [
                        for (final h in const [0, 6, 12, 24, 72])
                          _row(
                            ctx,
                            icon: Icons.schedule_outlined,
                            title: _intervalLabel(h),
                            selected: snap.integer('subAutoHours') == h,
                            trailing: snap.integer('subAutoHours') == h
                                ? _optIcon(
                                    Icons.check,
                                    size: _iconRow,
                                    color: Theme.of(ctx).colorScheme.primary,
                                  )
                                : null,
                            onTap: () => Navigator.pop(ctx, h),
                          ),
                      ]),
                    ),
                  ),
                );
                if (v != null) {
                  await _call('setSubAutoHours', {'value': v});
                  await _refresh();
                }
              },
            ),
            _row(
              context,
              icon: Icons.speed_outlined,
              title: t('autoTest'),
              trailing: _switch(
                value: snap.boolOr('autoTest', true),
                onChanged: (v) async {
                  await _call('setAutoTest', {'value': v});
                  await _refresh();
                },
              ),
            ),
            _row(
              context,
              icon: Icons.visibility_off_outlined,
              title: t('hideTimeout'),
              trailing: _switch(
                value: snap.boolOr('hideTimeout', true),
                onChanged: (v) async {
                  await _call('setHideTimeout', {'value': v});
                  await _refresh();
                },
              ),
            ),
            _row(
              context,
              icon: Icons.filter_alt_outlined,
              title: t('dedupeUpdate'),
              trailing: _switch(
                value: snap.boolean('dedupeOnUpdate'),
                onChanged: (v) async {
                  await _call('setDedupeOnUpdate', {'value': v});
                  await _refresh();
                },
              ),
            ),
          ]),
          _card(context, [
            _row(
              context,
              icon: Icons.power_settings_new,
              title: t('autoConnect'),
              subtitle: t('autoConnectSub'),
              trailing: _switch(
                value: snap.boolean('autoConnect'),
                onChanged: (v) async {
                  await _call('setAutoConnect', {'value': v});
                  await _refresh();
                },
              ),
            ),
          ]),
          _card(context, [
            _row(
              context,
              icon: Icons.link_outlined,
              title: t('testUrl'),
              subtitle: snap.str('testUrl'),
              onTap: () async {
                final controller = TextEditingController(
                  text: snap.str('testUrl'),
                );
                final ok = await _showProwlDialog<bool>(
                  context: context,
                  builder: (ctx) => AlertDialog(
                    title: Text(t('testUrl')),
                    content: _appleFormCard(ctx, [
                      _appleFieldRow(
                        ctx,
                        label: t('testUrl'),
                        controller: controller,
                        keyboardType: TextInputType.url,
                        hint: 'https://cp.cloudflare.com/generate_204',
                      ),
                    ]),
                    actions: [
                      TextButton(
                        onPressed: () => Navigator.pop(ctx, false),
                        child: Text(t('cancel')),
                      ),
                      TextButton(
                        onPressed: () => Navigator.pop(ctx, true),
                        child: Text(t('save')),
                      ),
                    ],
                  ),
                );
                if (ok == true) {
                  try {
                    await _call('setTestUrl', {
                      'value': controller.text.trim(),
                    });
                    await _refresh();
                  } catch (e) {
                    if (context.mounted) _toast(context, '$e');
                  }
                }
              },
            ),
          ]),
        ]),
      ),
    );
  }
}

class PerAppPage extends StatefulWidget {
  const PerAppPage({super.key});
  @override
  State<PerAppPage> createState() => _PerAppPageState();
}

class _PerAppPageState extends State<PerAppPage> {
  List<dynamic> _apps = _appsCache ?? const [];
  final _selected = <String>{};
  String _query = _keepPerAppQuery;
  late final _queryCtl = TextEditingController(text: _keepPerAppQuery);
  bool _loading = _appsCache == null;
  int _mode = 2;
  Timer? _applyTimer;
  bool _applying = false;
  bool _applyQueued = false;

  /// 实时状态：勾选/模式一改就生效（防抖合并连点），不点保存。
  void _applyRealtime() {
    _applyTimer?.cancel();
    _applyTimer = Timer(const Duration(milliseconds: 350), _applyNow);
  }

  Future<void> _applyNow() async {
    if (_applying) {
      _applyQueued = true;
      return;
    }
    _applying = true;
    try {
      await _call('setProxyScope', {
        'mode': _mode,
        'packages': _selected.toList(),
      });
      await _refresh();
    } catch (e) {
      if (mounted) _toast(context, '$e');
    } finally {
      _applying = false;
      if (_applyQueued) {
        _applyQueued = false;
        _applyNow();
      }
    }
  }

  @override
  void dispose() {
    if (_applyTimer?.isActive ?? false) {
      _applyTimer?.cancel();
      _applyNow();
    }
    _keepPerAppSelected = {..._selected};
    _keepPerAppMode = _mode;
    _keepPerAppQuery = _query;
    _queryCtl.dispose();
    super.dispose();
  }

  @override
  void initState() {
    super.initState();
    _selected.addAll(
      _keepPerAppSelected ?? _snap.value.list('bypassApps').map((e) => '$e'),
    );
    _mode = _keepPerAppMode ?? _snap.value.integer('proxyScopeMode');
    _load();
  }

  Future<void> _load() async {
    // 先显缓存秒开，后台静默刷新：增删/改名才更新列表，
    // 搜索词与勾选状态都在 state 里，不被刷新冲掉。
    try {
      final r = await _call('getInstalledApps');
      final fresh = r is List ? r : const <dynamic>[];
      final changed =
          _appsCache == null || _appsSig(fresh) != _appsSig(_appsCache!);
      _appsCache = fresh;
      if (mounted && (changed || _loading)) {
        setState(() {
          _apps = fresh;
          _loading = false;
        });
      }
    } catch (e) {
      if (mounted && _loading) {
        setState(() => _loading = false);
        _toast(context, '$e');
      }
    }
  }

  /// 右上菜单：统一现代 sheet（图标+文字严格左对齐、开关状态
  /// 右侧可见），不用默认 PopupMenu 复古大字菜单。
  Future<void> _perAppMenu(List<dynamic> filtered) async {
    await _showProwlSheet<void>(
      context: context,
      showDragHandle: true,
      builder: (ctx) => SafeArea(
        child: Padding(
          padding: const EdgeInsets.fromLTRB(_s16, 0, _s16, _s16),
          child: StatefulBuilder(
            builder: (ctx, setSheetState) => _sheetCard(ctx, [
              _row(
                ctx,
                icon: Icons.swap_horiz,
                title: t('invert'),
                onTap: () {
                  setState(() {
                    for (final a in filtered) {
                      final pkg = '${(a as Map)['package']}';
                      _selected.contains(pkg)
                          ? _selected.remove(pkg)
                          : _selected.add(pkg);
                    }
                  });
                  _applyRealtime();
                  Navigator.pop(ctx);
                },
              ),
              _row(
                ctx,
                icon: Icons.clear_all,
                title: t('clear'),
                onTap: () {
                  setState(() => _selected.clear());
                  _applyRealtime();
                  Navigator.pop(ctx);
                },
              ),
              _row(
                ctx,
                icon: Icons.content_copy_outlined,
                title: t('copyList'),
                onTap: () async {
                  await Clipboard.setData(
                    ClipboardData(
                      text: (_selected.toList()..sort()).join('\n'),
                    ),
                  );
                  if (ctx.mounted) Navigator.pop(ctx);
                  if (mounted) _toast(context, t('copied'));
                },
              ),
              _row(
                ctx,
                icon: Icons.content_paste_outlined,
                title: t('pasteList'),
                onTap: () async {
                  final data = await Clipboard.getData(Clipboard.kTextPlain);
                  final installed = {
                    for (final a in _apps) '${(a as Map)['package']}',
                  };
                  final pkgs = (data?.text ?? '')
                      .split(RegExp(r'[\s,;]+'))
                      .map((e) => e.trim())
                      .where(installed.contains)
                      .toSet();
                  setState(() => _selected.addAll(pkgs));
                  _applyRealtime();
                  if (ctx.mounted) Navigator.pop(ctx);
                  if (mounted) {
                    _toast(
                      context,
                      t('selectedN').replaceAll('%d', '${pkgs.length}'),
                    );
                  }
                },
              ),
              _row(
                ctx,
                icon: Icons.folder_open_outlined,
                title: t('importRouteFile'),
                onTap: () {
                  Navigator.pop(ctx);
                  _importScope();
                },
              ),
              _row(
                ctx,
                icon: Icons.save_alt_outlined,
                title: t('exportRouteFile'),
                onTap: () {
                  Navigator.pop(ctx);
                  _exportScope();
                },
              ),
            ]),
          ),
        ),
      ),
    );
  }

  /// 导入代理范围文件：模式+包名填回本页（只认已安装），
  /// 与粘贴清单一致，导入即实时生效。
  Future<void> _importScope() async {
    try {
      final r = await _call('importProxyScope');
      if (!mounted || r == 'cancelled' || r is! Map) return;
      final installed = {for (final a in _apps) '${(a as Map)['package']}'};
      final pkgs = ((r['packages'] as List?) ?? const [])
          .map((e) => '$e')
          .where(installed.contains)
          .toSet();
      final mode = (r['mode'] as num?)?.toInt();
      setState(() {
        _selected
          ..clear()
          ..addAll(pkgs);
        if (mode != null && mode >= 0 && mode <= 2) _mode = mode;
      });
      _applyRealtime();
      _toast(context, t('selectedN').replaceAll('%d', '${pkgs.length}'));
    } catch (e) {
      if (mounted) _toast(context, '$e');
    }
  }

  /// 导出当前页模式+勾选包名到 JSON 文件。
  Future<void> _exportScope() async {
    try {
      final r = await _call('exportProxyScope', {
        'mode': _mode,
        'packages': (_selected.toList()..sort()),
      });
      if (mounted && r == 'exported') _toast(context, t('exported'));
    } catch (e) {
      if (mounted) _toast(context, '$e');
    }
  }

  @override
  Widget build(BuildContext context) {
    final cs = Theme.of(context).colorScheme;
    final q = _query.trim().toLowerCase();
    final filtered = [
      for (final a in _apps)
        if ((q.isEmpty ||
            ('${(a as Map)['name']}'.toLowerCase().contains(q) ||
                '${a['package']}'.toLowerCase().contains(q))))
          a,
    ];
    final allFilteredSelected =
        filtered.isNotEmpty &&
        filtered.every((a) => _selected.contains('${(a as Map)['package']}'));
    return Scaffold(
      appBar: AppBar(
        leading: _backButton(context),
        title: Text(t('perAppBypass')),
        elevation: 0,
        actions: [
          IconButton(
            icon: _optIcon(Icons.more_vert, size: _iconAction),
            onPressed: () => _perAppMenu(filtered),
          ),
        ],
      ),
      body: Column(
        children: [
          Padding(
            padding: const EdgeInsets.fromLTRB(_s16, _s10, _s16, 0),
            child: segmentedCapsule<int>(
              options: [
                (0, t('scopeAll')),
                (1, t('scopeOnly')),
                (2, t('scopeExclude')),
              ],
              selected: _mode,
              onChanged: (v) {
                setState(() => _mode = v);
                _applyRealtime();
              },
            ),
          ),
          Padding(
            padding: const EdgeInsets.fromLTRB(_s16, _s10, _s16, 0),
            child: Align(
              alignment: Alignment.centerLeft,
              child: Text(
                _mode == 0
                    ? t('scopeAllHint')
                    : _mode == 1
                    ? t('scopeOnlyHint')
                    : t('scopeExcludeHint'),
                style: TextStyle(
                  fontSize: 12,
                  height: 1.3,
                  color: cs.onSurfaceVariant,
                ),
              ),
            ),
          ),
          Padding(
            padding: const EdgeInsets.fromLTRB(_s16, _s10, _s16, _s10),
            child: TextField(
              controller: _queryCtl,
              onChanged: (v) => setState(() => _query = v),
              decoration: InputDecoration(
                hintText: t('searchApps'),
                prefixIcon: _optIcon(Icons.search, size: _iconAction),
              ),
            ),
          ),
          Expanded(
            child: _loading
                ? const Center(child: CircularProgressIndicator())
                : Padding(
                    padding: const EdgeInsets.symmetric(horizontal: _s16),
                    child: Card(
                      child: ListView.separated(
                        key: const PageStorageKey('per-app'),
                        itemCount: filtered.length,
                        separatorBuilder: (_, _) => Divider(
                          height: 1,
                          indent: _appRowTextLeft,
                          color: cs.outlineVariant,
                        ),
                        scrollCacheExtent: const ScrollCacheExtent.pixels(200),
                        itemBuilder: (context, i) {
                          final a = filtered[i] as Map;
                          final pkg = '${a['package']}';
                          final sel = _selected.contains(pkg);
                          return _appPickRow(
                            context,
                            app: a,
                            selected: sel,
                            onTap: () {
                              setState(
                                () => sel
                                    ? _selected.remove(pkg)
                                    : _selected.add(pkg),
                              );
                              _applyRealtime();
                            },
                          );
                        },
                      ),
                    ),
                  ),
          ),
          SafeArea(
            top: false,
            child: Padding(
              padding: const EdgeInsets.fromLTRB(_s16, _s10, _s16, _s10),
              child: _bottomThreeBar(
                context,
                left: TextButton(
                  onPressed: () {
                    setState(() {
                      if (allFilteredSelected) {
                        for (final a in filtered) {
                          _selected.remove('${(a as Map)['package']}');
                        }
                      } else {
                        for (final a in filtered) {
                          _selected.add('${(a as Map)['package']}');
                        }
                      }
                    });
                    _applyRealtime();
                  },
                  child: Text(
                    allFilteredSelected ? t('deselectAll') : t('selectAll'),
                    maxLines: 1,
                  ),
                ),
                center: Text(
                  t('selectedN').replaceAll('%d', '${_selected.length}'),
                  maxLines: 1,
                  textAlign: TextAlign.center,
                ),
                right: Text(
                  t('saved'),
                  maxLines: 1,
                  style: TextStyle(fontSize: 13, color: cs.onSurfaceVariant),
                ),
              ),
            ),
          ),
        ],
      ),
    );
  }
}

/// TUN 设置：协议栈/MTU/严格路由/自动路由/IPv6，真写入运行副本。
class TunPage extends StatefulWidget {
  const TunPage({super.key});
  @override
  State<TunPage> createState() => _TunPageState();
}

class _TunPageState extends State<TunPage> {
  late String _stack;
  late final TextEditingController _mtu;
  late bool _strict;
  late bool _autoRoute;
  late bool _ipv6;

  @override
  void initState() {
    super.initState();
    final snap = _snap.value;
    final keep = _keepTunEdit;
    _stack =
        (keep?['stack'] as String?) ??
        (snap.str('tunStack').isEmpty ? 'mixed' : snap.str('tunStack'));
    _mtu = TextEditingController(
      text:
          (keep?['mtu'] as String?) ??
          '${snap.integer('tunMtu') == 0 ? 9000 : snap.integer('tunMtu')}',
    );
    _strict = (keep?['strict'] as bool?) ?? snap.boolOr('tunStrict', true);
    _autoRoute =
        (keep?['autoRoute'] as bool?) ?? snap.boolOr('tunAutoRoute', true);
    _ipv6 = (keep?['ipv6'] as bool?) ?? snap.boolOr('tunIpv6', false);
  }

  @override
  void dispose() {
    _keepTunEdit = {
      'stack': _stack,
      'mtu': _mtu.text,
      'strict': _strict,
      'autoRoute': _autoRoute,
      'ipv6': _ipv6,
    };
    _mtu.dispose();
    super.dispose();
  }

  Future<void> _save() async {
    final mtu = int.tryParse(_mtu.text.trim()) ?? 0;
    if (mtu < 576 || mtu > 65535) {
      _toast(context, 'MTU 576-65535');
      return;
    }
    try {
      final r = await _call('setTunSettings', {
        'stack': _stack,
        'mtu': mtu,
        'strict': _strict,
        'autoRoute': _autoRoute,
        'ipv6': _ipv6,
      });
      await _refresh();
      if (mounted) {
        _toast(context, r == 'reconnecting' ? t('reconnectHint') : t('saved'));
      }
    } catch (e) {
      if (mounted) _toast(context, '$e');
    }
  }

  @override
  Widget build(BuildContext context) {
    final cs = Theme.of(context).colorScheme;
    return Scaffold(
      appBar: AppBar(
        leading: _backButton(context),
        title: Text(t('tunSettings')),
        elevation: 0,
        actions: [
          IconButton(
            icon: _optIcon(Icons.check, size: _iconAction),
            tooltip: t('save'),
            onPressed: _save,
          ),
        ],
      ),
      body: _pageKeyed('tun', [
        Padding(
          padding: const EdgeInsets.symmetric(horizontal: _s10),
          child: Text(
            t('tunSub'),
            style: TextStyle(fontSize: 13, color: cs.onSurfaceVariant),
          ),
        ),
        _card(context, [
          for (final stack in const ['mixed', 'system', 'gvisor'])
            _row(
              context,
              icon: Icons.layers_outlined,
              title: '${t('tunStack')} · $stack',
              selected: _stack == stack,
              trailing: _stack == stack
                  ? _optIcon(Icons.check, size: _iconRow, color: cs.primary)
                  : null,
              onTap: () => setState(() => _stack = stack),
            ),
        ]),
        _appleFormCard(context, [
          // 苹果设置行式：左标签右数值；预设等宽分段胶囊整行
          Padding(
            padding: const EdgeInsets.symmetric(horizontal: _s16, vertical: 6),
            child: Row(
              children: [
                const Text(
                  'MTU',
                  style: TextStyle(fontSize: 15, fontWeight: FontWeight.w500),
                ),
                const Spacer(),
                SizedBox(
                  width: 120,
                  child: TextField(
                    controller: _mtu,
                    keyboardType: TextInputType.number,
                    textAlign: TextAlign.end,
                    onChanged: (_) => setState(() {}),
                    style: TextStyle(
                      fontSize: 15,
                      height: 1.35,
                      color: cs.onSurfaceVariant,
                    ),
                    decoration: const InputDecoration(
                      filled: false,
                      isDense: true,
                      contentPadding: EdgeInsets.symmetric(vertical: 10),
                      border: InputBorder.none,
                      enabledBorder: InputBorder.none,
                      focusedBorder: InputBorder.none,
                    ),
                  ),
                ),
              ],
            ),
          ),
          Padding(
            padding: const EdgeInsets.fromLTRB(_s16, 10, _s16, _s16),
            child: Container(
              height: 40,
              padding: const EdgeInsets.all(3),
              decoration: BoxDecoration(
                color: cs.surfaceContainerHighest.withValues(alpha: 0.55),
                borderRadius: BorderRadius.circular(20),
              ),
              child: Row(
                children: [
                  for (final preset in const [9000, 1500, 1400])
                    Expanded(
                      child: InkWell(
                        borderRadius: BorderRadius.circular(17),
                        onTap: () => setState(() => _mtu.text = '$preset'),
                        child: Container(
                          alignment: Alignment.center,
                          decoration: BoxDecoration(
                            color: _mtu.text.trim() == '$preset'
                                ? cs.surfaceContainerLowest
                                : Colors.transparent,
                            borderRadius: BorderRadius.circular(17),
                          ),
                          child: Text(
                            '$preset',
                            maxLines: 1,
                            style: TextStyle(
                              fontSize: 14,
                              height: 1.3,
                              fontWeight: _mtu.text.trim() == '$preset'
                                  ? FontWeight.w600
                                  : FontWeight.w400,
                              color: cs.onSurface,
                            ),
                          ),
                        ),
                      ),
                    ),
                ],
              ),
            ),
          ),
        ]),
        Padding(
          padding: const EdgeInsets.fromLTRB(_s16 + _s10, 2, _s16, 0),
          child: Text(
            '576–65535',
            style: TextStyle(
              fontSize: 12,
              height: 1.3,
              color: cs.onSurfaceVariant,
            ),
          ),
        ),
        _card(context, [
          _row(
            context,
            icon: Icons.route_outlined,
            title: t('tunStrict'),
            trailing: _switch(
              value: _strict,
              onChanged: (v) => setState(() => _strict = v),
            ),
          ),
          _row(
            context,
            icon: Icons.alt_route_outlined,
            title: t('tunAutoRoute'),
            trailing: _switch(
              value: _autoRoute,
              onChanged: (v) => setState(() => _autoRoute = v),
            ),
          ),
          _row(
            context,
            icon: Icons.language_outlined,
            title: t('tunIpv6'),
            subtitle: t('tunIpv6Sub'),
            trailing: _switch(
              value: _ipv6,
              onChanged: (v) => setState(() => _ipv6 = v),
            ),
          ),
        ]),
      ]),
    );
  }
}

/// 内核单选/多选纯逻辑（快照 kernels 列表为唯一来源）：
/// 当前启用以 enabled 标记为准，缺失时回退 kernelId；
/// 只有 available 且非当前启用的内核可点选（单选互斥，
/// 当前启用的开关关不掉、未就绪的灰显不可点，不假事件）；
/// 只有自定义（source=custom）可多选删除，内置不可选。
String kernelEnabledId(List<dynamic> kernels, String kernelId) {
  for (final k in kernels) {
    if (k is Map && k['enabled'] == true) return '${k['id'] ?? ''}';
  }
  return kernelId;
}

bool kernelAvailable(Map k) => k['available'] == true;

bool kernelCanSelect(Map k, String enabledId) =>
    kernelAvailable(k) &&
    '${k['id'] ?? ''}'.isNotEmpty &&
    '${k['id']}' != enabledId;

bool kernelDeletable(Map k) => k['source'] == 'custom';

List<String> kernelDeletableIds(List<dynamic> kernels) => [
  for (final k in kernels)
    if (k is Map && kernelDeletable(k) && '${k['id'] ?? ''}'.isNotEmpty)
      '${k['id']}',
];

bool kernelHasCustom(List<dynamic> kernels) =>
    kernels.any((k) => k is Map && kernelDeletable(k));

/// 多选切换：内置/不可删原样返回，不进选中集。
Set<String> kernelToggleSelection(Set<String> selected, Map k) {
  if (!kernelDeletable(k) || '${k['id'] ?? ''}'.isEmpty) return selected;
  final next = {...selected};
  final id = '${k['id']}';
  if (!next.remove(id)) next.add(id);
  return next;
}

String currentKernelName(List<dynamic> kernels, String kernelId) {
  final enabledId = kernelEnabledId(kernels, kernelId);
  for (final k in kernels) {
    if (k is Map && '${k['id'] ?? ''}' == enabledId) {
      final name = '${k['name'] ?? ''}';
      return name.isNotEmpty ? name : enabledId;
    }
  }
  return enabledId;
}

String kernelSourceLabel(String source) => switch (source) {
  'builtin' => t('kernelBuiltin'),
  'custom' => t('kernelCustom'),
  _ => source,
};

/// 副标题一行化繁为简：版本 · 内置/自定义，
/// 未就绪缀「即将加入」。格式长描述不显示。
String kernelSubtitle(Map k) {
  final parts = <String>[
    '${k['version'] ?? ''}',
    kernelSourceLabel('${k['source'] ?? ''}'),
    if (!kernelAvailable(k)) t('kernelComing'),
  ]..removeWhere((e) => e.isEmpty);
  return parts.join(' · ');
}

String kernelFormatLabel(String format) => switch (format) {
  'clashYaml' => 'Clash YAML',
  'singboxJson' => 'sing-box JSON',
  _ => format,
};

/// 能力内部名 -> 人话（界面不再展示 chips，保留映射防直出）。
String kernelCapLabel(String cap) => switch (cap) {
  'tun' => 'TUN',
  'urlTest' => t('kernelCapUrlTest'),
  'connections' => t('kernelCapConnections'),
  'groups' => t('kernelCapGroups'),
  'rules' => t('kernelCapRules'),
  'clashYaml' => 'Clash YAML',
  'singboxJson' => 'sing-box JSON',
  'clashYamlImport' => t('kernelCapClashImport'),
  'fakeIp' => 'FakeIP',
  'quicBlock' => t('kernelCapQuic'),
  'perApp' => t('kernelCapPerApp'),
  'reality' => 'Reality',
  'vision' => 'Vision',
  'hysteria2' => 'Hysteria2',
  'tuic' => 'TUIC',
  'shadowtls' => 'ShadowTLS',
  'anytls' => 'AnyTLS',
  'wireguard' => 'WireGuard',
  _ => cap,
};

/// 长值中间省略保头尾（长域名/包名）。
String midEllipsis(String v, [int max = 42]) {
  if (v.length <= max) return v;
  final keep = (max - 1) ~/ 2;
  return '${v.substring(0, keep)}…${v.substring(v.length - keep)}';
}

/// 内存/协程稳定显示：2 秒采样一次、局部更新不重建整页、
/// 等宽数字。快照 120ms 高频推送时数字疯狂跳动/重影，
/// 这里一处降频（速度等同类数字走 _row 等宽直替）。
class _StableMemoryText extends StatefulWidget {
  const _StableMemoryText();
  @override
  State<_StableMemoryText> createState() => _StableMemoryTextState();
}

class _StableMemoryTextState extends State<_StableMemoryText> {
  Timer? _timer;
  String _text = '—';

  String _read() {
    final snap = _snap.value;
    final mem = snap.integer('memory');
    if (mem <= 0) return '—';
    return '${_bytes(mem)} · ${t('goroutines')} '
        '${snap.integer('goroutines')}';
  }

  @override
  void initState() {
    super.initState();
    _text = _read();
    _timer = Timer.periodic(const Duration(seconds: 2), (_) {
      if (!mounted) return;
      final next = _read();
      if (next != _text) setState(() => _text = next);
    });
  }

  @override
  void dispose() {
    _timer?.cancel();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final cs = Theme.of(context).colorScheme;
    return Text(
      _text,
      maxLines: 1,
      style: TextStyle(
        fontSize: 13,
        height: 1.3,
        color: cs.onSurfaceVariant,
        fontFeatures: const [FontFeature.tabularFigures()],
      ),
    );
  }
}

/// 内核页：每内核一行卡，胶囊开关单选互斥；长按进多选
/// （同配置页模板：左蓝勾圆/右上完成/底部全选·已选N项·
/// 删除），内置不可选；导入与一键重置如实走原生返回。
class KernelPage extends StatefulWidget {
  const KernelPage({super.key});
  @override
  State<KernelPage> createState() => _KernelPageState();
}

class _KernelPageState extends State<KernelPage> {
  bool _edit = _keepKernelEdit;
  bool _busy = false;
  Set<String> _selected = {..._keepKernelSelected};
  @override
  void dispose() {
    _keepKernelEdit = _edit;
    _keepKernelSelected = {..._selected};
    super.dispose();
  }

  void _exitEdit() => setState(() {
    _edit = false;
    _selected = {};
  });

  Future<void> _select(String id) async {
    if (_busy) return;
    _busy = true;
    try {
      await _call('kernelSelect', {'id': id});
      await _refresh();
    } catch (e) {
      if (mounted) _toast(context, '$e');
    } finally {
      _busy = false;
    }
  }

  Future<void> _import() async {
    if (_busy) return;
    final cs = Theme.of(context).colorScheme;
    final ok = await _showProwlDialog<bool>(
      context: context,
      builder: (ctx) => AlertDialog(
        title: Text(t('kernelImportWarnTitle')),
        content: Text(t('kernelImportWarnBody')),
        actions: [
          TextButton(
            onPressed: () => Navigator.pop(ctx, false),
            child: Text(t('cancel')),
          ),
          TextButton(
            onPressed: () => Navigator.pop(ctx, true),
            child: Text(t('kernelImport'), style: TextStyle(color: cs.error)),
          ),
        ],
      ),
    );
    if (ok != true || !mounted) return;
    _busy = true;
    try {
      final r = await _call('kernelImport');
      await _refresh();
      if (mounted && r is String && r.isNotEmpty && r != 'cancelled') {
        _toast(context, r);
      }
    } catch (e) {
      if (mounted) _toast(context, '$e');
    } finally {
      _busy = false;
    }
  }

  Future<void> _delete() async {
    if (_busy || _selected.isEmpty) return;
    _busy = true;
    try {
      final r = await _call('kernelDelete', {'ids': _selected.toList()});
      if (!mounted) return;
      _exitEdit();
      await _refresh();
      if (mounted && r is String && r.isNotEmpty) _toast(context, r);
    } catch (e) {
      if (mounted) _toast(context, '$e');
    } finally {
      _busy = false;
    }
  }

  Future<void> _reset() async {
    if (_busy) return;
    final cs = Theme.of(context).colorScheme;
    final ok = await _showProwlDialog<bool>(
      context: context,
      builder: (ctx) => AlertDialog(
        title: Text(t('kernelResetTitle')),
        content: Text(t('kernelResetBody')),
        actions: [
          TextButton(
            onPressed: () => Navigator.pop(ctx, false),
            child: Text(t('cancel')),
          ),
          TextButton(
            onPressed: () => Navigator.pop(ctx, true),
            child: Text(t('kernelReset'), style: TextStyle(color: cs.error)),
          ),
        ],
      ),
    );
    if (ok != true || !mounted) return;
    _busy = true;
    try {
      final r = await _call('kernelReset');
      await _refresh();
      if (mounted) {
        _toast(context, r is String && r.isNotEmpty ? r : t('kernelResetDone'));
      }
    } catch (e) {
      if (mounted) _toast(context, '$e');
    } finally {
      _busy = false;
    }
  }

  Widget _kernelCard(BuildContext context, Map k, String enabledId) {
    final cs = Theme.of(context).colorScheme;
    final id = '${k['id'] ?? ''}';
    final name = '${k['name'] ?? ''}'.isNotEmpty ? '${k['name']}' : id;
    final enabled = id.isNotEmpty && id == enabledId;
    final available = kernelAvailable(k);
    final deletable = kernelDeletable(k);
    final picked = _selected.contains(id);
    final Widget row;
    if (_edit) {
      row = _row(
        context,
        leading: SizedBox(
          width: 32,
          child: Center(
            child: deletable
                ? _checkCircle(context, picked)
                : _optIcon(
                    Icons.lock_outline,
                    size: _iconCheck,
                    color: cs.onSurfaceVariant,
                  ),
          ),
        ),
        title: name,
        subtitle: deletable
            ? kernelSubtitle(k)
            : [
                kernelSubtitle(k),
                t('kernelBuiltinLocked'),
              ].where((e) => e.isNotEmpty).join(' · '),
        strong: enabled,
        selected: enabled,
        picked: picked && deletable,
        singleLine: true,
        onTap: deletable
            ? () => setState(
                () => _selected = kernelToggleSelection(_selected, k),
              )
            : () => _toast(context, t('kernelBuiltinLocked')),
      );
    } else {
      row = _row(
        context,
        icon: deletable
            ? Icons.extension_outlined
            : Icons.developer_board_outlined,
        title: name,
        subtitle: kernelSubtitle(k),
        strong: enabled,
        selected: enabled,
        singleLine: true,
        // 单选互斥用勾选圆表达，不用开关（开关暗示可单独关）
        trailing: _checkCircle(context, enabled),
        onTap: available && kernelCanSelect(k, enabledId)
            ? () => _select(id)
            : null,
        onLongPress: () => setState(() {
          _edit = true;
          _selected = kernelToggleSelection({}, k);
        }),
      );
    }
    return available || _edit ? row : Opacity(opacity: 0.55, child: row);
  }

  @override
  Widget build(BuildContext context) {
    final cs = Theme.of(context).colorScheme;
    return PopScope(
      canPop: !_edit,
      onPopInvokedWithResult: (didPop, _) {
        if (!didPop && _edit) _exitEdit();
      },
      child: Scaffold(
        appBar: AppBar(
          leading: _backButton(context),
          title: Text(t('kernel')),
          elevation: 0,
          actions: _edit
              ? [TextButton(onPressed: _exitEdit, child: Text(t('done')))]
              : null,
        ),
        body: ValueListenableBuilder<Snap>(
          valueListenable: _snap,
          builder: (context, snap, _) {
            final kernels = snap.list('kernels');
            final enabledId = kernelEnabledId(kernels, snap.str('kernelId'));
            final deletableIds = kernelDeletableIds(kernels);
            if (_edit) {
              _selected = _selected.intersection(deletableIds.toSet());
            }
            final allSelected =
                deletableIds.isNotEmpty &&
                _selected.length >= deletableIds.length;
            final w = MediaQuery.sizeOf(context).width;
            final simple = _snap.value.integer('themeStyle') == 2;
            // 简洁大留白：边距与组间距放大
            final hPad =
                (w > 720 ? 32.0 : (w > 520 ? 24.0 : _s16)) + (simple ? 8 : 0);
            final current = kernels
                .whereType<Map>()
                .where((k) => '${k['id'] ?? ''}' == enabledId)
                .firstOrNull;
            final children = <Widget>[
              // 当前内核大卡：名称+版本一眼看清，状态点真状态
              if (current != null && !_edit)
                Card(
                  key: const ValueKey('kernel-current'),
                  child: Padding(
                    padding: const EdgeInsets.all(_s16),
                    child: Row(
                      children: [
                        Container(
                          width: 52,
                          height: 52,
                          decoration: BoxDecoration(
                            color: Theme.of(context)
                                .colorScheme
                                .primaryContainer
                                .withValues(alpha: 0.75),
                            borderRadius: BorderRadius.circular(_rInner),
                          ),
                          child: Center(
                            child: _optIcon(
                              Icons.developer_board_outlined,
                              size: 26,
                              color: Theme.of(context).colorScheme.primary,
                            ),
                          ),
                        ),
                        const SizedBox(width: _s16),
                        Expanded(
                          child: Column(
                            crossAxisAlignment: CrossAxisAlignment.start,
                            children: [
                              Text(
                                '${current['name'] ?? enabledId}',
                                maxLines: 1,
                                overflow: TextOverflow.ellipsis,
                                style: const TextStyle(
                                  fontSize: 18,
                                  height: 1.25,
                                  fontWeight: FontWeight.w700,
                                ),
                              ),
                              const SizedBox(height: 2),
                              Text(
                                kernelSubtitle(current),
                                maxLines: 1,
                                overflow: TextOverflow.ellipsis,
                                style: TextStyle(
                                  fontSize: 13,
                                  height: 1.3,
                                  color: Theme.of(context)
                                      .colorScheme
                                      .onSurfaceVariant,
                                ),
                              ),
                            ],
                          ),
                        ),
                        Container(
                          width: 10,
                          height: 10,
                          decoration: BoxDecoration(
                            color: kernelAvailable(current)
                                ? const Color(0xFF2E9E5B)
                                : Theme.of(context).colorScheme.outlineVariant,
                            shape: BoxShape.circle,
                          ),
                        ),
                      ],
                    ),
                  ),
                ),
              // 内核列表一整张分组卡（清爽白卡+分隔线）
              if (kernels.isEmpty)
                _card(context, [
                  _row(
                    context,
                    icon: Icons.developer_board_outlined,
                    title: t('noData'),
                    singleLine: true,
                  ),
                  _row(
                    context,
                    icon: Icons.extension_outlined,
                    title: t('kernelNoCustom'),
                    singleLine: true,
                  ),
                ])
              else
                _card(context, [
                  for (final k in kernels)
                    if (k is Map) _kernelCard(context, k, enabledId),
                  if (!kernelHasCustom(kernels))
                    _row(
                      context,
                      icon: Icons.extension_outlined,
                      title: t('kernelNoCustom'),
                      singleLine: true,
                    ),
                ]),
              if (!_edit)
                _card(context, [
                  _row(
                    context,
                    icon: Icons.file_download_outlined,
                    title: t('kernelImport'),
                    subtitle: t('kernelImportSub'),
                    singleLine: true,
                    guide: true,
                    onTap: _import,
                  ),
                  _row(
                    context,
                    icon: Icons.restart_alt,
                    title: t('kernelReset'),
                    danger: true,
                    singleLine: true,
                    onTap: _reset,
                  ),
                ]),
            ];
            return Column(
              children: [
                Expanded(
                  child: ListView(
                    key: const PageStorageKey('kernel'),
                    physics: const AlwaysScrollableScrollPhysics(),
                    padding: EdgeInsets.fromLTRB(hPad, _s10, hPad, _s26),
                    children: [
                      for (var i = 0; i < children.length; i++) ...[
                        if (i > 0) SizedBox(height: simple ? 22 : _s16),
                        children[i],
                      ],
                    ],
                  ),
                ),
                if (_edit)
                  SafeArea(
                    top: false,
                    child: Padding(
                      padding: const EdgeInsets.fromLTRB(_s16, _s6, _s16, _s10),
                      child: _bottomThreeBar(
                        context,
                        left: TextButton(
                          onPressed: deletableIds.isEmpty
                              ? null
                              : () => setState(
                                  () => _selected = allSelected
                                      ? {}
                                      : deletableIds.toSet(),
                                ),
                          child: Text(
                            allSelected ? t('deselectAll') : t('selectAll'),
                            maxLines: 1,
                          ),
                        ),
                        center: Text(
                          t('selectedN')
                              .replaceAll('%d', '${_selected.length}'),
                          maxLines: 1,
                          textAlign: TextAlign.center,
                        ),
                        right: TextButton(
                          onPressed: _selected.isEmpty ? null : _delete,
                          child: Text(
                            t('delete'),
                            maxLines: 1,
                            style: TextStyle(
                              color: _selected.isEmpty
                                  ? cs.onSurfaceVariant.withValues(alpha: 0.5)
                                  : cs.error,
                            ),
                          ),
                        ),
                      ),
                    ),
                  ),
              ],
            );
          },
        ),
      ),
    );
  }
}

class AboutPage extends StatelessWidget {
  const AboutPage({super.key});
  @override
  Widget build(BuildContext context) {
    final cs = Theme.of(context).colorScheme;
    Future<void> open(String url) async {
      try {
        await _call('openUrl', {'url': url});
      } catch (e) {
        if (context.mounted) _toast(context, '$e');
      }
    }

    Widget section(String title) => Padding(
      padding: const EdgeInsets.fromLTRB(_s6, _s6, _s6, _s10),
      child: Text(
        title,
        style: TextStyle(
          fontSize: 13,
          fontWeight: FontWeight.w600,
          color: cs.onSurfaceVariant,
        ),
      ),
    );
    Widget linkRow(String title, String sub, String url, {IconData? icon}) =>
        _row(
          context,
          icon: icon,
          title: title,
          subtitle: sub,
          trailing: _optIcon(
            Icons.open_in_new,
            size: _iconRow,
            color: cs.onSurfaceVariant,
          ),
          onTap: () => open(url),
        );
    return Scaffold(
      appBar: AppBar(
        leading: _backButton(context),
        title: Text(t('about')),
        elevation: 0,
      ),
      body: ValueListenableBuilder<Snap>(
        valueListenable: _snap,
        builder: (context, snap, _) => _pageKeyed('about', [
          Padding(
            padding: const EdgeInsets.symmetric(vertical: _s16),
            child: Column(
              children: [
                _AppIconBox(
                  style: snap.integer('iconStyle'),
                  iconColor: _seedBlue,
                  size: 72,
                ),
                const SizedBox(height: _s10),
                Text(
                  t('appName'),
                  style: const TextStyle(
                    fontSize: 20,
                    fontWeight: FontWeight.w700,
                  ),
                ),
                const SizedBox(height: 6),
                Row(
                  mainAxisAlignment: MainAxisAlignment.center,
                  children: [
                    for (final label in [
                      'v${snap.str('versionName')}',
                      if (snap.boolean('isTestBuild')) t('testBuild'),
                      'GPL-3.0',
                    ]) ...[
                      Container(
                        padding: const EdgeInsets.symmetric(
                          horizontal: 9,
                          vertical: 3,
                        ),
                        decoration: BoxDecoration(
                          color: cs.surfaceContainerHighest,
                          borderRadius: BorderRadius.circular(999),
                        ),
                        child: Text(
                          label,
                          maxLines: 1,
                          softWrap: false,
                          style: TextStyle(
                            fontSize: 12,
                            height: 1.25,
                            fontWeight: FontWeight.w600,
                            color: cs.onSurfaceVariant,
                          ),
                        ),
                      ),
                      const SizedBox(width: 6),
                    ],
                  ],
                ),
                const SizedBox(height: 8),
                Text(
                  t('aboutTagline'),
                  textAlign: TextAlign.center,
                  style: TextStyle(fontSize: 13, color: cs.onSurfaceVariant),
                ),
                const SizedBox(height: _s16),
                FilledButton.icon(
                  onPressed:
                      snap.boolean('isTestBuild') ||
                          snap.str('updState') == 'checking'
                      ? null
                      : () => _manualCheckUpdate(context),
                  icon: _optIcon(Icons.system_update_outlined, size: _iconRow),
                  label: Text(switch (snap.str('updState')) {
                    _ when snap.boolean('isTestBuild') => t('testNoUpdate'),
                    'checking' => t('checkingUpdate'),
                    'available' ||
                    'ready' => '${t('newVersion')} ${snap.str('updTag')}',
                    'latest' => t('latestVersion'),
                    _ => t('checkUpdate'),
                  }),
                ),
              ],
            ),
          ),
          section(t('checkUpdate')),
          _card(context, [
            _switchRow(
              context,
              icon: Icons.notifications_outlined,
              title: t('autoCheckUpdate'),
              subtitle: t('autoCheckUpdateSub'),
              value: snap.boolean('isTestBuild')
                  ? false
                  : snap.boolOr('autoUpdate', true),
              onChanged: snap.boolean('isTestBuild')
                  ? null
                  : (v) async {
                      await _call('setAutoUpdate', {
                        'value': v,
                      }).catchError((_) => null);
                      await _refresh();
                    },
            ),
            _row(
              context,
              icon: Icons.rss_feed_outlined,
              title: t('updateChannel'),
              value: snap.boolean('isTestBuild')
                  ? t('channelTest')
                  : t('channelStable'),
            ),
          ], dividerIndent: _s16),
          section(t('moreSection')),
          _card(context, [
            linkRow(
              t('website'),
              _websiteHost,
              _websiteUrl,
              icon: Icons.language,
            ),
            linkRow(
              t('projectUrl'),
              'github.com/guguli685-creator/Prowl',
              'https://github.com/guguli685-creator/Prowl',
              icon: Icons.code_outlined,
            ),
            linkRow(
              '${t('coreRepo')} sing-box ${snap.str('coreVersion')}',
              'github.com/SagerNet/sing-box',
              'https://github.com/SagerNet/sing-box',
              icon: Icons.hub_outlined,
            ),
            linkRow(
              '${t('coreRepo')} mihomo 1.19.36',
              'github.com/MetaCubeX/mihomo',
              'https://github.com/MetaCubeX/mihomo',
              icon: Icons.alt_route_outlined,
            ),
            linkRow(
              '${t('coreRepo')} Concord 0.1.1',
              'github.com/concord-net/concord',
              'https://github.com/concord-net/concord',
              icon: Icons.bolt_outlined,
            ),
            linkRow(
              'Telegram',
              't.me/ProwlSuWanqing',
              'https://t.me/ProwlSuWanqing',
              icon: Icons.send_outlined,
            ),
            linkRow(
              t('qqGroup'),
              'Prowl',
              _qqGroupUrl,
              icon: Icons.groups_outlined,
            ),
          ], dividerIndent: _s16),
          section(t('archSection')),
          _card(context, [
            _row(context, title: t('archUi'), value: 'Flutter · Material 3'),
            _row(context, title: t('archNative'), value: t('archNativeVal')),
            _row(
              context,
              title: t('coreRepo'),
              value: 'sing-box · mihomo · Concord',
            ),
          ], dividerIndent: _s16),
          section(t('contributors')),
          _card(context, [
            _row(context, title: 'Su Wanqing', subtitle: t('author')),
            _row(
              context,
              title: 'SagerNet',
              subtitle: 'sing-box ${t('coreRepo')}',
            ),
            _row(
              context,
              title: 'MetaCubeX',
              subtitle: 'mihomo ${t('coreRepo')}',
            ),
            _row(
              context,
              title: 'concord-net',
              subtitle: 'Concord ${t('coreRepo')}',
            ),
            _row(
              context,
              title: 'TG-Twilight',
              subtitle: 'AWAvenue 秋风广告规则 · GPL-3.0',
            ),
          ], dividerIndent: _s16),
          Card(
            child: Padding(
              padding: const EdgeInsets.all(_s16),
              child: Text(
                t(snap.boolean('isTestBuild') ? 'aboutTextTest' : 'aboutText'),
                style: TextStyle(
                  fontSize: 13,
                  height: 1.6,
                  color: cs.onSurfaceVariant,
                ),
              ),
            ),
          ),
        ]),
      ),
    );
  }
}
