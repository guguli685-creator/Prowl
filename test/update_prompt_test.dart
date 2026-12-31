import 'package:flutter_test/flutter_test.dart';
import 'package:proxy/main.dart';

void main() {
  group('打开软件自动弹窗', () {
    test('有新版且自动检查开：弹', () {
      expect(
        shouldShowUpdatePrompt(
          state: 'available',
          autoOn: true,
          snoozedToday: false,
          tag: 'v0.58',
          shownTag: '',
          dialogShowing: false,
        ),
        isTrue,
      );
      // 已下载好待安装也弹（点下载直接进安装）
      expect(
        shouldShowUpdatePrompt(
          state: 'ready',
          autoOn: true,
          snoozedToday: false,
          tag: 'v0.58',
          shownTag: '',
          dialogShowing: false,
        ),
        isTrue,
      );
    });

    test('同一版本本次已弹过：不重复弹', () {
      expect(
        shouldShowUpdatePrompt(
          state: 'available',
          autoOn: true,
          snoozedToday: false,
          tag: 'v0.58',
          shownTag: 'v0.58',
          dialogShowing: false,
        ),
        isFalse,
      );
      // 更新的版本出现则再弹
      expect(
        shouldShowUpdatePrompt(
          state: 'available',
          autoOn: true,
          snoozedToday: false,
          tag: 'v0.59',
          shownTag: 'v0.58',
          dialogShowing: false,
        ),
        isTrue,
      );
    });

    test('点稍后当天不再弹；自动检查关不弹；弹窗已在不叠', () {
      expect(
        shouldShowUpdatePrompt(
          state: 'available',
          autoOn: true,
          snoozedToday: true,
          tag: 'v0.58',
          shownTag: '',
          dialogShowing: false,
        ),
        isFalse,
      );
      expect(
        shouldShowUpdatePrompt(
          state: 'available',
          autoOn: false,
          snoozedToday: false,
          tag: 'v0.58',
          shownTag: '',
          dialogShowing: false,
        ),
        isFalse,
      );
      expect(
        shouldShowUpdatePrompt(
          state: 'available',
          autoOn: true,
          snoozedToday: false,
          tag: 'v0.58',
          shownTag: '',
          dialogShowing: true,
        ),
        isFalse,
      );
    });

    test('已最新/检查中/失败不弹', () {
      for (final s in ['latest', 'checking', 'error', 'idle', 'downloading']) {
        expect(
          shouldShowUpdatePrompt(
            state: s,
            autoOn: true,
            snoozedToday: false,
            tag: 'v0.58',
            shownTag: '',
            dialogShowing: false,
          ),
          isFalse,
          reason: s,
        );
      }
    });
  });

  test('更新说明清洗：去 Markdown 与下载表格，只留条目', () {
    const raw = '''
## 本次更新

**底栏长按滑动，左右都跟手**

- 修复底栏长按快速左滑切不了页面
- 胶囊跟手、逐格触感

## 下载

| 平台 | 直链 |
|---|---|
| Android arm64 | [Prowl-v0.57.apk](https://example.com/x.apk) |

覆盖安装保留数据 · [官网](https://example.com)
''';
    final cleaned = cleanUpdateNotes(raw);
    expect(cleaned, contains('底栏长按滑动，左右都跟手'));
    expect(cleaned, contains('· 修复底栏长按快速左滑切不了页面'));
    expect(cleaned, isNot(contains('##')));
    expect(cleaned, isNot(contains('**')));
    expect(cleaned, isNot(contains('|')));
    expect(cleaned, isNot(contains('http')));
    expect(cleaned, isNot(contains('下载')));
  });

  test('授权回来续装：待装+已授权+已下载才续', () {
    expect(
      shouldResumeInstall(pending: true, canInstall: true, state: 'ready'),
      isTrue,
    );
    expect(
      shouldResumeInstall(pending: true, canInstall: false, state: 'ready'),
      isFalse,
    );
    expect(
      shouldResumeInstall(pending: false, canInstall: true, state: 'ready'),
      isFalse,
    );
    expect(
      shouldResumeInstall(pending: true, canInstall: true, state: 'available'),
      isFalse,
    );
  });

  group('点下载到安装链路（旧 available 快照不关进度窗）', () {
    test('刚点下载快照还是 available：等，不关窗', () {
      expect(
        updateDownloadAction(
          state: 'available',
          seenDownloading: false,
          cancelRequested: false,
        ),
        'wait',
      );
    });

    test('下载中：等；下完 ready：进安装', () {
      expect(
        updateDownloadAction(
          state: 'downloading',
          seenDownloading: true,
          cancelRequested: false,
        ),
        'wait',
      );
      expect(
        updateDownloadAction(
          state: 'ready',
          seenDownloading: true,
          cancelRequested: false,
        ),
        'install',
      );
      // 缓存包瞬间 ready 也进安装
      expect(
        updateDownloadAction(
          state: 'ready',
          seenDownloading: false,
          cancelRequested: false,
        ),
        'install',
      );
    });

    test('用户取消后回到 available：关窗', () {
      expect(
        updateDownloadAction(
          state: 'available',
          seenDownloading: true,
          cancelRequested: true,
        ),
        'close',
      );
    });

    test('失败只认真下载过之后的 error，旧 error 不误关', () {
      expect(
        updateDownloadAction(
          state: 'error',
          seenDownloading: true,
          cancelRequested: false,
        ),
        'error',
      );
      expect(
        updateDownloadAction(
          state: 'error',
          seenDownloading: false,
          cancelRequested: false,
        ),
        'wait',
      );
    });
  });
}
