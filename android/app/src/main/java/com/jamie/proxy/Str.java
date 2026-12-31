package com.jamie.proxy;

import android.content.Context;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/** 四语文案表（zh/en/ja/ko），默认跟随系统，外观里可手动切换。 */
public final class Str {
    private Str() {}

    public static final int ZH = 0, EN = 1, JA = 2, KO = 3;

    public static int resolveLang(Context c) {
        int pref = c.getSharedPreferences("proxy", Context.MODE_PRIVATE)
                .getInt("language", -1);
        if (pref >= 0 && pref <= 3) return pref;
        String lang = c.getResources().getConfiguration().getLocales()
                .get(0).getLanguage();
        if ("zh".equals(lang)) return ZH;
        if ("ja".equals(lang)) return JA;
        if ("ko".equals(lang)) return KO;
        return EN;
    }

    private static final Map<String, String[]> M = new HashMap<>();
    private static void put(String k, String zh, String en, String ja, String ko) {
        M.put(k, new String[]{zh, en, ja, ko});
    }

    static {
        put("appName", "Prowl", "Prowl", "Prowl", "Prowl");
        put("appNameTest", "Prowl 测试", "Prowl Test",
                "Prowl テスト", "Prowl 테스트");
        put("home", "首页", "Home", "ホーム", "홈");
        put("nodes", "节点", "Nodes", "ノード", "노드");
        put("settings", "设置", "Settings", "設定", "설정");
        put("connected", "已连接", "Connected", "接続済み", "연결됨");
        put("disconnected", "未连接", "Disconnected", "未接続", "연결 안 됨");
        put("connecting", "连接中", "Connecting", "接続中", "연결 중");
        put("disconnect", "断开", "Disconnect", "切断", "연결 해제");
        put("newVersion", "发现新版本", "New version", "新バージョン", "새 버전");
        put("updateCheckFailed", "连不上 GitHub，镜像也试过了，点重试",
                "Can't reach GitHub (mirrors tried), tap Retry",
                "GitHub に接続できません。再試行",
                "GitHub 연결 실패, 다시 시도");
        put("updateDownloadFailed", "下载失败，镜像也试过了，点重试",
                "Download failed (mirrors tried), tap Retry",
                "ダウンロード失敗。再試行",
                "다운로드 실패, 다시 시도");
        put("download", "下载", "Download", "ダウンロード", "다운로드");
        put("upload", "上传", "Upload", "アップロード", "업로드");
        put("sessionTraffic", "本次流量", "Session", "今回の通信量", "이번 사용량");
        put("running", "已运行", "Running", "稼働中", "실행 중");
        put("tapPower", "点按启动开关开始", "Tap the start switch",
                "起動スイッチをタップ", "시작 스위치를 누르세요");
        put("modeRule", "智能", "Smart", "スマート", "스마트");
        put("modeGlobal", "全局", "Global", "全体", "전역");
        put("modeDirect", "直连", "Direct", "直接", "직접");
        put("activity", "活动", "Activity", "アクティビティ", "활동");
        put("searchNodes", "搜索节点", "Search nodes", "ノードを検索", "노드 검색");
        put("testDelay", "测延迟", "Test delay", "遅延テスト", "지연 테스트");
        put("needConnect", "连接后可测", "Connect first", "接続後に測定", "연결 후 측정");
        put("noConfig", "还没有配置", "No config yet", "設定がありません", "설정 없음");
        put("importConfig", "导入配置", "Import config", "設定を読み込む", "설정 가져오기");
        put("importFile", "从文件导入", "From file", "ファイルから", "파일에서");
        put("importClipboard", "从剪贴板导入", "From clipboard",
                "クリップボードから", "클립보드에서");
        put("importUrl", "从链接导入", "From URL", "URLから", "URL에서");
        put("configs", "配置", "Configs", "設定一覧", "설정 목록");
        put("currentConfig", "当前配置", "Current config", "現在の設定", "현재 설정");
        put("clipboardEmpty", "剪贴板是空的", "Clipboard is empty",
                "クリップボードが空です", "클립보드가 비어 있음");
        put("imported", "已导入，点首页开关连接", "Imported — tap the home switch to connect",
                "読み込みました。ホームのスイッチで接続", "가져옴 — 홈 스위치로 연결");
        put("importFailed", "导入失败", "Import failed", "読み込み失敗", "가져오기 실패");
        put("configInvalid", "配置校验未通过", "Config check failed",
                "設定の検証に失敗", "설정 검사 실패");
        put("urlHint", "https://…/config.json", "https://…/config.json",
                "https://…/config.json", "https://…/config.json");
        put("confirm", "确定", "OK", "OK", "확인");
        put("cancel", "取消", "Cancel", "キャンセル", "취소");
        put("delete", "删除", "Delete", "削除", "삭제");
        put("selectAll", "全选", "Select all", "すべて選択", "전체 선택");
        put("deselectAll", "取消全选", "Deselect all", "選択解除", "선택 해제");
        put("selectedN", "已选 %d 项", "%d selected", "%d 件選択", "%d개 선택");
        put("done", "完成", "Done", "完了", "완료");
        put("rename", "重命名", "Rename", "名前を変更", "이름 바꾸기");
        put("appearance", "外观", "Appearance", "外観", "외관");
        put("theme", "主题", "Theme", "テーマ", "테마");
        put("themeSystem", "跟随系统", "System", "システム", "시스템");
        put("themeLight", "浅色", "Light", "ライト", "라이트");
        put("themeDark", "深色", "Dark", "ダーク", "다크");
        put("palette", "色盘", "Palette", "パレット", "팔레트");
        put("permissions", "权限", "Permissions", "権限", "권한");
        put("allowed", "已允许", "Allowed", "許可済み", "허용됨");
        put("notAllowed", "未允许", "Not allowed", "未許可", "허용 안 됨");
        put("appPermSettings", "应用权限设置", "App permission settings",
                "アプリの権限設定", "앱 권한 설정");
        put("permQueryAll", "查询已安装应用", "Query installed apps",
                "インストール済みアプリの照会", "설치된 앱 조회");
        put("permBoot", "开机自启（订阅更新）", "Boot (subscription update)",
                "起動時（購読更新）", "부팅 시(구독 업데이트)");
        put("permBattery", "电池优化白名单（保活）",
                "Battery optimization exemption (keep alive)",
                "電池最適化の除外（常駐）", "배터리 최적화 제외(유지)");
        put("subUpdated", "订阅已更新", "Subscription updated",
                "購読を更新しました", "구독 업데이트됨");
        put("saved", "已保存", "Saved", "保存しました", "저장됨");
        put("permInternet", "网络", "Internet", "インターネット", "인터넷");
        put("permNetworkState", "网络状态", "Network state", "ネットワーク状態", "네트워크 상태");
        put("permWifi", "Wi-Fi 状态", "Wi-Fi state", "Wi-Fi 状態", "Wi-Fi 상태");
        put("permNotification", "通知", "Notifications", "通知", "알림");
        put("permForeground", "前台服务", "Foreground service",
                "フォアグラウンドサービス", "포그라운드 서비스");
        put("permVpn", "VPN", "VPN", "VPN", "VPN");
        put("diagnosticLog", "诊断日志", "Diagnostic log", "診断ログ", "진단 로그");
        put("copy", "复制", "Copy", "コピー", "복사");
        put("clear", "清空", "Clear", "消去", "지우기");
        put("copied", "已复制", "Copied", "コピーしました", "복사됨");
        put("about", "关于", "About", "情報", "정보");
        put("version", "版本", "Version", "バージョン", "버전");
        put("author", "作者", "Author", "作者", "제작자");
        put("coreVersion", "内核", "Core", "コア", "코어");
        put("aboutText",
                "Prowl 是图形壳，代理内核为官方 sing-box libbox。AI 辅助开发。无广告、无统计、无账号。基于 GPL-3.0 开源。",
                "Prowl is a graphical shell; the proxy core is the official sing-box libbox. Built with AI assistance. No ads, no telemetry, no accounts. Open source under GPL-3.0.",
                "Prowl はグラフィカルシェルです。プロキシコアは公式 sing-box libbox。AI 支援で開発。広告・統計・アカウントなし。GPL-3.0 で公開。",
                "Prowl은 그래픽 셸이며 프록시 코어는 공식 sing-box libbox입니다. AI 도움으로 개발. 광고·통계·계정 없음. GPL-3.0 오픈소스.");
        put("vpnPermission", "需要 VPN 权限", "VPN permission needed",
                "VPN 権限が必要です", "VPN 권한 필요");
        put("startFailed", "启动失败", "Failed to start", "起動に失敗", "시작 실패");
        put("noNodes", "配置里没有节点分组", "No outbound groups in config",
                "設定にグループがありません", "설정에 그룹 없음");
        put("connections", "条连接", "connections", "接続", "연결");
        put("noActivity", "暂无连接", "No connections", "接続がありません", "연결 없음");
        put("searchSettings", "搜索设置", "Search settings", "設定を検索", "설정 검색");
        put("connectionGroup", "连接", "Connection", "接続", "연결");
        put("otherGroup", "其他", "Other", "その他", "기타");
        put("importing", "导入中", "Importing", "読み込み中", "가져오는 중");
        put("defaultTag", "默认", "Default", "デフォルト", "기본");
        put("noTun", "配置缺少 TUN 入站", "Config has no TUN inbound",
                "TUN インバウンドがありません", "TUN 인바운드 없음");
        put("selectFailed", "切换失败", "Switch failed", "切り替え失敗", "전환 실패");
        put("reloadFailed", "重载失败", "Reload failed", "再読み込み失敗", "다시 로드 실패");
        put("permForegroundExempt", "前台服务（系统豁免）",
                "Foreground service (exempt)", "FGサービス（免除）", "FG 서비스(면제)");
        put("more", "更多", "More", "その他", "더 보기");
        put("closed", "已关闭", "Off", "オフ", "꺼짐");
        put("opened", "已开启", "On", "オン", "켜짐");
        put("activeShort", "活跃", "Active", "接続", "활성");
        put("activeConn", "活跃连接", "Active connections", "アクティブ接続", "활성 연결");
        put("memoryInfo", "内存信息", "Memory", "メモリ", "메모리");
        put("goroutines", "协程", "Goroutines", "ゴルーチン", "고루틴");
        put("total", "合计", "Total", "合計", "합계");
        put("startSwitch", "启动开关", "Start", "起動スイッチ", "시작 스위치");
        put("addConfigFirst", "请先添加配置", "Add a config first", "まず設定を追加", "먼저 설정을 추가");
        put("noConfigFile", "没有配置文件，请先添加配置文件", "No config file yet, add one first", "設定ファイルがありません", "설정 파일이 없습니다");
        put("mode", "模式", "Mode", "モード", "모드");
        put("activitySub", "查看活动连接", "View active connections", "アクティブ接続を表示", "활성 연결 보기");
        put("logsSub", "查看内核日志", "View core logs", "コアログを表示", "코어 로그 보기");
        put("themeSub", "跟随系统、浅色或深色", "System, light or dark", "システム・ライト・ダーク", "시스템·라이트·다크");
        put("dynamicSub", "跟随壁纸取色", "Follow wallpaper colors", "壁紙の色に合わせる", "배경화면 색상 따르기");
        put("paletteSub", "预设色板与全色轮", "Presets and color wheel", "プリセットとカラーホイール", "프리셋과 색상환");
        put("permSub", "查看全部权限状态", "View all permission states", "権限の状態を表示", "모든 권한 상태 보기");
        put("aboutSub", "版本与内核信息", "Version and core info", "バージョンとコア情報", "버전 및 코어 정보");
        put("configSub", "点按切换，长按多选删除", "Tap to switch, long-press to delete", "タップで切替、長押しで削除", "눌러 전환, 길게 눌러 삭제");
        put("globalRoute", "代理模式", "Proxy mode", "プロキシモード", "프록시 모드");
        put("connectivityTest", "连通性测试", "Connectivity test", "接続テスト", "연결 테스트");
        put("data", "数据", "Data", "データ", "데이터");
        put("clipboardName", "剪贴板配置", "Clipboard config",
                "クリップボード設定", "클립보드 설정");
    }

    public static String t(int lang, String key) {
        String[] v = M.get(key);
        if (v == null) return key;
        return v[Math.max(0, Math.min(3, lang))];
    }
}
