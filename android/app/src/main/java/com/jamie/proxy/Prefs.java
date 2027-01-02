package com.jamie.proxy;

import com.jamie.prowl.R;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.os.Build;

import java.util.HashSet;
import java.util.Set;

/**
 * 全部偏好与全局强调色的唯一来源。
 * 外观套件：主题跟随系统、调色盘预设 + 全色轮，
 * tonal 色阶一处派生。
 */
public final class Prefs {
    private Prefs() {}

    /** 默认蓝（小火箭式蓝顶栏 #1B6EF3），Jamie 2026-12-27 定。 */
    public static final int DEFAULT_ACCENT = 0xFF1B6EF3;

    @SuppressWarnings("deprecation") // MODE_MULTI_PROCESS:
    // 内核进程读主进程写的偏好，靠它查文件 mtime 重载；
    // 官方弃用但 AOSP 仍生效，配合 flush() 同步落盘。
    public static SharedPreferences sp(Context c) {
        SharedPreferences sp = c.getSharedPreferences("proxy",
                Context.MODE_PRIVATE
                        | Context.MODE_MULTI_PROCESS);
        // v0.10 一次性迁移：旧版动态色/自定义色残留把界面染成绿粉，
        // 强制重置蓝白；标记防重复，之后用户在设置里改的尊重。
        if (!sp.getBoolean("appearanceResetV11", false)) {
            // v0.11：v10 迁移后真机顶栏仍是青灰（旧动态色残留），
            // 同步 commit 强制蓝白，并清掉「用户明确选色」标记；
            // 之后只有用户在设置里亲手改色盘/动态色才跟随。
            sp.edit()
                    .putInt("customColor", DEFAULT_ACCENT)
                    .putBoolean("accentExplicit", false)
                    .putBoolean("appearanceResetV10", true)
                    .putBoolean("appearanceResetV11", true)
                    .commit();
        }
        // v0.18 一次性迁移：底栏显示文字默认开、三项全显。
        if (!sp.getBoolean("navTextResetV18", false)) {
            sp.edit()
                    .putBoolean("nav_show_text", true)
                    .putBoolean("navTextResetV18", true)
                    .commit();
        }
        // v0.28 新手开箱标记：老用户（已有配置）一律不覆盖
        // 已选外观与服务开关（服务开关没存过就冻结为空集，
        // 升级不突然改变分流）。清数据=新装，同样开箱默认。
        if (!sp.getBoolean("onboardV28", false)) {
            java.io.File cfgDir = new java.io.File(
                    c.getFilesDir(), "configs");
            String[] files = cfgDir.list();
            boolean oldUser = (files != null && files.length > 0)
                    || !sp.getString("selectedConfig", "").isEmpty();
            SharedPreferences.Editor e = sp.edit()
                    .putBoolean("onboardV28", true)
                    .putBoolean("freshInstallV28", !oldUser);
            if (oldUser && !sp.contains("override_services")) {
                e.putStringSet("override_services", new HashSet<>());
            }
            e.commit();
        }
        // v0.95 残留清空：动态颜色/图标跟随模式已删，清旧存值；
        // 旧经典风格归位清爽并落盘。
        if (!sp.getBoolean("appearanceV95", false)) {
            SharedPreferences.Editor e = sp.edit()
                    .remove("dynamicColor").remove("icon_mode")
                    .remove("nav_style").remove("nav_expand")
                    .remove("card_order")
                    .putBoolean("appearanceV95", true);
            if (sp.getInt("theme_style", 1) != 2) {
                e.putInt("theme_style", 1);
            }
            e.commit();
        }
        return sp;
    }

    /** 语言：-1 跟随系统 / 0 中 / 1 英 / 2 日 / 3 韩，默认跟随系统。 */
    public static int languagePref(Context c) {
        return sp(c).getInt("language", -1);
    }
    public static void setLanguagePref(Context c, int v) {
        sp(c).edit().putInt("language", v).apply();
    }
    public static int lang(Context c) { return Str.resolveLang(c); }
    public static String t(Context c, String key) {
        if ("appName".equals(key) && App.isTestBuild(c)) {
            return Str.t(lang(c), "appNameTest");
        }
        return Str.t(lang(c), key);
    }

    /** 0 跟随系统 / 1 浅色 / 2 深色，默认跟随系统。 */
    public static int themePref(Context c) { return sp(c).getInt("theme", 0); }
    public static void setThemePref(Context c, int v) {
        sp(c).edit().putInt("theme", v).apply();
    }

    /** 主题风格：1 清爽 / 2 简洁，与明暗三档独立，一处状态。
     *  旧经典（0）已删，读到旧值归位清爽。 */
    public static int themeStyle(Context c) {
        int v = sp(c).getInt("theme_style", 1);
        return v == 2 ? 2 : 1;
    }
    public static void setThemeStyle(Context c, int v) {
        sp(c).edit().putInt("theme_style", v == 2 ? 2 : 1).apply();
    }

    public static boolean isDark(Context c) {
        int t = themePref(c);
        if (t == 1) return false;
        if (t == 2) return true;
        int mode = c.getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK;
        return mode == Configuration.UI_MODE_NIGHT_YES;
    }

    /** 色盘状态：自选/默认两态一处派生，色盘只管主题不管图标。 */
    public static String colorMode(Context c) {
        return accentExplicit(c) ? "custom" : "default";
    }
    /** 用户是否在设置里亲手选过颜色；没选过一律蓝 #1B6EF3。 */
    public static boolean accentExplicit(Context c) {
        return sp(c).getBoolean("accentExplicit", false);
    }
    public static int customColor(Context c) {
        return sp(c).getInt("customColor", DEFAULT_ACCENT);
    }
    /** 色盘空选择：清自选色与显式标记，回默认蓝。 */
    public static void clearCustomColor(Context c) {
        sp(c).edit().remove("customColor").remove("accentExplicit").apply();
    }
    /** 选自选色原子一步：存色+显式标记。 */
    public static void setCustomColor(Context c, int color) {
        sp(c).edit().putInt("customColor", color)
                .putBoolean("accentExplicit", true).apply();
    }

    /** 全局强调色：一处来源。自选优先，没选过回默认蓝。 */
    public static int accent(Context c) {
        if (!accentExplicit(c)) return DEFAULT_ACCENT;
        return customColor(c);
    }

    /**
     * 当前强调色信号猫位图：最近任务图标用，按 Jamie 定稿主图标
     * 比例描摹（主体占画布约 85% 宽、四周留白），与桌面图标
     * 同几何。线条跟图标色，信号弧保留绿。通知不设大图标——
     * 系统左侧已显示应用图标，再加大图标会出现两个图标。
     */
    public static Bitmap catBitmap(Context c, int sizePx, int lineColor) {
        Bitmap bmp = Bitmap.createBitmap(sizePx, sizePx,
                Bitmap.Config.ARGB_8888);
        Canvas cv = new Canvas(bmp);
        Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG);
        bg.setColor(0xFFFFFFFF); // 背景恒白，只变猫线条色
        float r = sizePx * 0.225f;
        cv.drawRoundRect(new RectF(0, 0, sizePx, sizePx), r, r, bg);
        float k = sizePx / 100f;
        Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        fill.setColor(lineColor);
        Paint pawFill = new Paint(Paint.ANTI_ALIAS_FLAG);
        pawFill.setColor(0xFFFFFFFF);
        Path p0 = new Path();
        p0.moveTo(22.1f * k, 49.6f * k);
        p0.cubicTo(22.7f * k, 44.5f * k, 24f * k, 41.8f * k, 23.2f * k, 37f * k);
        p0.cubicTo(22.2f * k, 30f * k, 23f * k, 21.6f * k, 26.2f * k, 18.9f * k);
        p0.cubicTo(28f * k, 17.4f * k, 31f * k, 19f * k, 34f * k, 21.6f * k);
        p0.cubicTo(37f * k, 24f * k, 39.5f * k, 26.5f * k, 41f * k, 28.3f * k);
        p0.cubicTo(46f * k, 26.7f * k, 54f * k, 26.7f * k, 59f * k, 28.3f * k);
        p0.cubicTo(60.5f * k, 26.5f * k, 63f * k, 24f * k, 66f * k, 21.6f * k);
        p0.cubicTo(69f * k, 19f * k, 72f * k, 17.4f * k, 73.8f * k, 18.9f * k);
        p0.cubicTo(77f * k, 21.6f * k, 77.8f * k, 30f * k, 76.8f * k, 37f * k);
        p0.cubicTo(76f * k, 41.8f * k, 77.3f * k, 44.5f * k, 77.9f * k, 49.6f * k);
        cv.drawPath(p0, stroke(lineColor, 1.42f * k));
        Path p1 = new Path();
        p1.moveTo(23.8f * k, 59f * k);
        p1.cubicTo(25f * k, 65f * k, 29f * k, 70f * k, 34.5f * k, 72.2f * k);
        p1.cubicTo(41f * k, 75.3f * k, 59f * k, 75.3f * k, 65.5f * k, 72.2f * k);
        p1.cubicTo(71f * k, 69.6f * k, 75f * k, 65f * k, 76.2f * k, 59f * k);
        cv.drawPath(p1, stroke(lineColor, 1.42f * k));
        Path p2 = new Path();
        p2.moveTo(29f * k, 24f * k);
        p2.quadTo(33.5f * k, 27.5f * k, 35.5f * k, 31.8f * k);
        p2.quadTo(32f * k, 35f * k, 28.8f * k, 38.5f * k);
        cv.drawPath(p2, stroke(lineColor, 1.28f * k));
        Path p3 = new Path();
        p3.moveTo(71f * k, 24f * k);
        p3.quadTo(66.5f * k, 27.5f * k, 64.5f * k, 31.8f * k);
        p3.quadTo(68f * k, 35f * k, 71.2f * k, 38.5f * k);
        cv.drawPath(p3, stroke(lineColor, 1.28f * k));
        Path p4 = new Path();
        p4.moveTo(17.8f * k, 51f * k);
        p4.quadTo(14.6f * k, 57.2f * k, 17.8f * k, 63.5f * k);
        cv.drawPath(p4, stroke(0xFF0DBD8B, 1.42f * k));
        Path p5 = new Path();
        p5.moveTo(82.2f * k, 51f * k);
        p5.quadTo(85.4f * k, 57.2f * k, 82.2f * k, 63.5f * k);
        cv.drawPath(p5, stroke(0xFF0DBD8B, 1.55f * k));
        Path p6 = new Path();
        p6.moveTo(14.7f * k, 48.5f * k);
        p6.quadTo(9.7f * k, 57.2f * k, 14.7f * k, 65.8f * k);
        cv.drawPath(p6, stroke(0xFF0DBD8B, 1.42f * k));
        Path p7 = new Path();
        p7.moveTo(85.3f * k, 48.5f * k);
        p7.quadTo(90.3f * k, 57.2f * k, 85.3f * k, 65.8f * k);
        cv.drawPath(p7, stroke(0xFF0DBD8B, 1.55f * k));
        Path p8 = new Path();
        p8.moveTo(11f * k, 46.2f * k);
        p8.quadTo(5.4f * k, 57.2f * k, 11.5f * k, 68.1f * k);
        cv.drawPath(p8, stroke(0xFF0DBD8B, 1.42f * k));
        Path p9 = new Path();
        p9.moveTo(89f * k, 46.2f * k);
        p9.quadTo(94.6f * k, 57.2f * k, 88.5f * k, 68.1f * k);
        cv.drawPath(p9, stroke(0xFF0DBD8B, 1.55f * k));
        Path p10 = new Path();
        p10.moveTo(32.3f * k, 53.8f * k);
        p10.lineTo(19.5f * k, 51.8f * k);
        cv.drawPath(p10, stroke(0xFF0DBD8B, 1.36f * k));
        Path p11 = new Path();
        p11.moveTo(67.7f * k, 53.8f * k);
        p11.lineTo(80.5f * k, 51.8f * k);
        cv.drawPath(p11, stroke(0xFF0DBD8B, 1.45f * k));
        Path p12 = new Path();
        p12.moveTo(32.5f * k, 57.2f * k);
        p12.lineTo(19.6f * k, 57.2f * k);
        cv.drawPath(p12, stroke(0xFF0DBD8B, 1.36f * k));
        Path p13 = new Path();
        p13.moveTo(67.5f * k, 57.2f * k);
        p13.lineTo(80.4f * k, 57.2f * k);
        cv.drawPath(p13, stroke(0xFF0DBD8B, 1.45f * k));
        Path p14 = new Path();
        p14.moveTo(32.3f * k, 60.8f * k);
        p14.lineTo(20f * k, 63.8f * k);
        cv.drawPath(p14, stroke(0xFF0DBD8B, 1.36f * k));
        Path p15 = new Path();
        p15.moveTo(67.7f * k, 60.8f * k);
        p15.lineTo(80f * k, 63.8f * k);
        cv.drawPath(p15, stroke(0xFF0DBD8B, 1.45f * k));
        Path p16 = new Path();
        p16.moveTo(33.2f * k, 49.8f * k);
        p16.quadTo(38f * k, 44.7f * k, 42.9f * k, 49.8f * k);
        cv.drawPath(p16, stroke(lineColor, 1.42f * k));
        Path p17 = new Path();
        p17.moveTo(66.8f * k, 49.8f * k);
        p17.quadTo(62f * k, 44.7f * k, 57.1f * k, 49.8f * k);
        cv.drawPath(p17, stroke(lineColor, 1.55f * k));
        Path p18 = new Path();
        p18.moveTo(46.9f * k, 54.2f * k);
        p18.quadTo(50f * k, 53.1f * k, 53.1f * k, 54.2f * k);
        p18.quadTo(52.4f * k, 57.6f * k, 50f * k, 57.9f * k);
        p18.quadTo(47.6f * k, 57.6f * k, 46.9f * k, 54.2f * k);
        p18.close();
        cv.drawPath(p18, fill);
        Path p19 = new Path();
        p19.moveTo(50f * k, 57.9f * k);
        p19.cubicTo(50f * k, 60.6f * k, 48.4f * k, 61.9f * k, 45.7f * k, 61.7f * k);
        p19.cubicTo(43.9f * k, 61.6f * k, 42.7f * k, 60.7f * k, 42.3f * k, 59.2f * k);
        cv.drawPath(p19, stroke(lineColor, 1.36f * k));
        Path p20 = new Path();
        p20.moveTo(50f * k, 57.9f * k);
        p20.cubicTo(50f * k, 60.6f * k, 51.6f * k, 61.9f * k, 54.3f * k, 61.7f * k);
        p20.cubicTo(56.1f * k, 61.6f * k, 57.3f * k, 60.7f * k, 57.7f * k, 59.2f * k);
        cv.drawPath(p20, stroke(lineColor, 1.45f * k));
        Path p21 = new Path();
        p21.moveTo(28.8f * k, 79.5f * k);
        p21.cubicTo(27.9f * k, 75f * k, 30f * k, 71f * k, 34.5f * k, 70.6f * k);
        p21.cubicTo(40f * k, 70.2f * k, 44f * k, 73.5f * k, 44.3f * k, 77.5f * k);
        p21.cubicTo(44.4f * k, 79.5f * k, 44f * k, 81.5f * k, 42.4f * k, 82.2f * k);
        p21.quadTo(40.4f * k, 82.3f * k, 39.2f * k, 80.7f * k);
        p21.quadTo(38f * k, 82.3f * k, 36.4f * k, 82.2f * k);
        p21.quadTo(35.4f * k, 82.1f * k, 34.8f * k, 80.7f * k);
        p21.quadTo(34f * k, 82.2f * k, 32.2f * k, 82.2f * k);
        p21.cubicTo(30.2f * k, 82.2f * k, 29f * k, 81.2f * k, 28.8f * k, 79.5f * k);
        p21.close();
        cv.drawPath(p21, pawFill);
        cv.drawPath(p21, stroke(lineColor, 1.42f * k));
        Path p22 = new Path();
        p22.moveTo(71.2f * k, 79.5f * k);
        p22.cubicTo(72.1f * k, 75f * k, 70f * k, 71f * k, 65.5f * k, 70.6f * k);
        p22.cubicTo(60f * k, 70.2f * k, 56f * k, 73.5f * k, 55.7f * k, 77.5f * k);
        p22.cubicTo(55.6f * k, 79.5f * k, 56f * k, 81.5f * k, 57.6f * k, 82.2f * k);
        p22.quadTo(59.6f * k, 82.3f * k, 60.8f * k, 80.7f * k);
        p22.quadTo(62f * k, 82.3f * k, 63.6f * k, 82.2f * k);
        p22.quadTo(64.6f * k, 82.1f * k, 65.2f * k, 80.7f * k);
        p22.quadTo(66f * k, 82.2f * k, 67.8f * k, 82.2f * k);
        p22.cubicTo(69.8f * k, 82.2f * k, 71f * k, 81.2f * k, 71.2f * k, 79.5f * k);
        p22.close();
        cv.drawPath(p22, pawFill);
        cv.drawPath(p22, stroke(lineColor, 1.55f * k));
        Path p23 = new Path();
        p23.moveTo(34.8f * k, 78.4f * k);
        p23.lineTo(34.8f * k, 80.7f * k);
        cv.drawPath(p23, stroke(lineColor, 1.22f * k));
        Path p24 = new Path();
        p24.moveTo(65.2f * k, 78.4f * k);
        p24.lineTo(65.2f * k, 80.7f * k);
        cv.drawPath(p24, stroke(lineColor, 1.3f * k));
        Path p25 = new Path();
        p25.moveTo(39.2f * k, 78.4f * k);
        p25.lineTo(39.2f * k, 80.7f * k);
        cv.drawPath(p25, stroke(lineColor, 1.22f * k));
        Path p26 = new Path();
        p26.moveTo(60.8f * k, 78.4f * k);
        p26.lineTo(60.8f * k, 80.7f * k);
        cv.drawPath(p26, stroke(lineColor, 1.3f * k));
        return bmp;
    }

    private static Paint stroke(int color, float width) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStrokeJoin(Paint.Join.ROUND);
        p.setStrokeWidth(width);
        p.setColor(color);
        return p;
    }

    private static void quad(Canvas cv, Paint paint, float k,
            float x0, float y0, float qx, float qy, float x1, float y1,
            boolean lineToMid) {
        Path p = new Path();
        p.moveTo(x0 * k, y0 * k);
        if (lineToMid) {
            p.lineTo(qx * k, qy * k);
            p.lineTo(x1 * k, y1 * k);
        } else {
            p.quadTo(qx * k, qy * k, x1 * k, y1 * k);
        }
        cv.drawPath(p, paint);
    }

    /** 信号猫固定蓝：色盘只管主题不管图标，完全解耦。 */
    public static int iconDisplayColor(Context c) {
        return DEFAULT_ACCENT;
    }

    /** 预设种子：蓝（默认）/青绿/紫/绿/红棕，蓝排第一。 */
    public static final int[] SEED_PRESETS = {
            0xFF1B6EF3, 0xFF0E6B57, 0xFF6750A4, 0xFF386A20, 0xFF984061};

    public static boolean isPresetSeed(Context c) {
        for (int preset : SEED_PRESETS) if (preset == customColor(c)) return true;
        return false;
    }

    // ---- 外观套件（照 Lumen/Keyo 整套）----
    public static final int[] ICON_COLORS = {
            0xFF0A5A48, 0xFF6750A4, 0xFF0B57D0, 0xFF386A20, 0xFF984061,
            0xFFE65100, 0xFFC2185B, 0xFFB3261E, 0xFF00838F, 0xFF3949AB,
            0xFF6D4C41, 0xFF455A64, 0xFF111111, 0xFFB8860B,
            0xFF00A878, 0xFF7C6BD9};
    public static final String[] ICON_ALIASES = {
            "MainAliasTeal", "MainAliasPurple", "MainAliasBlue", "MainAliasGreen",
            "MainAliasRose", "MainAliasOrange", "MainAliasPink", "MainAliasRed",
            "MainAliasCyan", "MainAliasIndigo", "MainAliasBrown", "MainAliasSlate",
            "MainAliasBlack", "MainAliasGold", "MainAliasMint", "MainAliasLavender"};
    /** 图标方案：0 信号猫（可换色）/ 1 夜幕猫 / 2 经典白 / 3 深海蓝 /
     *  4 信号蓝 / 5 黑金 / 6 薄荷 / 7 薰衣草 / 8 珊瑚 / 9-15 同名复刻款。 */
    public static final String[] ICON_SCHEME_ALIASES = {
            "MainAliasSchemeNight", "MainAliasSchemeClassic",
            "MainAliasSchemeDeepSea", "MainAliasSchemeSignalBlue",
            "MainAliasSchemeBlackGold", "MainAliasSchemeMint",
            "MainAliasSchemeLavender", "MainAliasSchemeCoral",
            // v0.91 复刻款（参考图 1:1 裁切，旧款全部保留）：9-15
            "MainAliasReplicaClassic", "MainAliasReplicaDeepSea",
            "MainAliasReplicaSignalBlue", "MainAliasReplicaBlackGold",
            "MainAliasReplicaMint", "MainAliasReplicaLavender",
            "MainAliasReplicaCoral"};
    public static int iconStyle(Context c) {
        android.content.SharedPreferences sp = sp(c);
        int i = sp.getInt("icon_style", 0);
        if (!sp.getBoolean("icon_style_v2", false)) {
            // v0.90 迁移：旧 5 夜幕猫→1；旧 1-4（字母/盾牌/地球/纸飞机已删）→0 信号猫
            int mapped = i == 5 ? 1 : 0;
            sp.edit().putInt("icon_style", mapped)
                    .putBoolean("icon_style_v2", true)
                    .putBoolean("icon_migrate_pending", i >= 1 && i <= 5)
                    .apply();
            return mapped;
        }
        return i >= 0 && i <= ICON_SCHEME_ALIASES.length ? i : 0;
    }
    /** 迁移后需重启用对应别名（旧别名已删，防桌面图标消失），消费一次。 */
    public static boolean consumeIconMigratePending(Context c) {
        android.content.SharedPreferences sp = sp(c);
        boolean pending = sp.getBoolean("icon_migrate_pending", false);
        if (pending) sp.edit().putBoolean("icon_migrate_pending", false).apply();
        return pending;
    }
    /** 当前桌面图标资源名：通知/磁贴/小部件与桌面统一生效。 */
    public static String currentIconResName(Context c) {
        int style = iconStyle(c);
        if (style == 0) {
            String[] names = {"teal","purple","blue","green","rose","orange",
                "pink","red","cyan","indigo","brown","slate","black","gold",
                "mint","lavender"};
            return "ic_cat_" + names[iconIndex(c)];
        }
        String[] names = {"ic_scheme_night","ic_scheme_classic",
            "ic_scheme_deepsea","ic_scheme_signalblue","ic_scheme_blackgold",
            "ic_scheme_mint","ic_scheme_lavender","ic_scheme_coral",
            "ic_replica_classic","ic_replica_deepsea","ic_replica_signalblue",
            "ic_replica_blackgold","ic_replica_mint","ic_replica_lavender",
            "ic_replica_coral"};
        return names[Math.min(style - 1, names.length - 1)];
    }
    public static int currentIconRes(Context c) {
        int id = c.getResources().getIdentifier(
                currentIconResName(c), "mipmap", c.getPackageName());
        return id != 0 ? id : R.mipmap.ic_replica_signalblue;
    }
    public static android.graphics.Bitmap currentIconBitmap(Context c) {
        try {
            android.graphics.drawable.Drawable d =
                    c.getDrawable(currentIconRes(c));
            if (d == null) return null;
            android.graphics.Bitmap b = android.graphics.Bitmap.createBitmap(
                    192, 192, android.graphics.Bitmap.Config.ARGB_8888);
            android.graphics.Canvas canvas = new android.graphics.Canvas(b);
            d.setBounds(0, 0, 192, 192);
            d.draw(canvas);
            return b;
        } catch (Throwable e) { return null; }
    }
    public static void setIconStyle(Context c, int i) {
        sp(c).edit().putInt("icon_style", i).putBoolean("icon_style_v2", true).apply();
        // 通知在 :kernel 进程构建，SharedPreferences 跨进程缓存
        // 会读到旧图标（远古 bug）：同步写文件，通知侧读文件。
        try {
            java.io.File f = new java.io.File(c.getFilesDir(), "icon_style.txt");
            java.io.FileWriter w = new java.io.FileWriter(f);
            w.write(String.valueOf(i));
            w.close();
        } catch (Throwable ignored) { }
    }
    /** 通知侧当前图标样式：优先读跨进程文件，无文件回退偏好。 */
    public static int iconStyleForNotification(Context c) {
        try {
            java.io.File f = new java.io.File(c.getFilesDir(), "icon_style.txt");
            if (f.exists()) {
                String v = new String(java.nio.file.Files.readAllBytes(
                        f.toPath()), java.nio.charset.StandardCharsets.UTF_8).trim();
                int i = Integer.parseInt(v);
                if (i >= 0 && i <= ICON_SCHEME_ALIASES.length) return i;
            }
        } catch (Throwable ignored) { }
        return iconStyle(c);
    }
    public static android.graphics.Bitmap currentIconBitmapForNotification(
            Context c) {
        int style = iconStyleForNotification(c);
        String name;
        if (style == 0) {
            name = "ic_cat_blue";
        } else {
            String[] names = {"ic_scheme_night","ic_scheme_classic",
                "ic_scheme_deepsea","ic_scheme_signalblue","ic_scheme_blackgold",
                "ic_scheme_mint","ic_scheme_lavender","ic_scheme_coral",
                "ic_replica_classic","ic_replica_deepsea","ic_replica_signalblue",
                "ic_replica_blackgold","ic_replica_mint","ic_replica_lavender",
                "ic_replica_coral"};
            name = names[Math.min(style - 1, names.length - 1)];
        }
        try {
            int id = c.getResources().getIdentifier(
                    name, "mipmap", c.getPackageName());
            android.graphics.drawable.Drawable d = c.getDrawable(
                    id != 0 ? id : R.mipmap.ic_replica_signalblue);
            if (d == null) return null;
            android.graphics.Bitmap b = android.graphics.Bitmap.createBitmap(
                    192, 192, android.graphics.Bitmap.Config.ARGB_8888);
            android.graphics.Canvas canvas = new android.graphics.Canvas(b);
            d.setBounds(0, 0, 192, 192);
            d.draw(canvas);
            return b;
        } catch (Throwable e) { return null; }
    }
    public static int iconIndex(Context c) {
        int i = sp(c).getInt("icon_index", 2);
        return i >= 0 && i < ICON_COLORS.length ? i : 2;
    }
    public static void setIconIndex(Context c, int i) {
        sp(c).edit().putInt("icon_index", i).apply();
    }
    public static boolean followSystemFont(Context c) {
        return sp(c).getBoolean("follow_system_font", true);
    }
    public static boolean animations(Context c) {
        return sp(c).getBoolean("animations", true);
    }
    public static boolean navShowText(Context c) {
        return sp(c).getBoolean("nav_show_text", true);
    }
    public static boolean quickSwitch(Context c) {
        return sp(c).getBoolean("quick_switch", true);
    }
    public static boolean navShow(Context c, String key) {
        return sp(c).getBoolean(key, true);
    }
    public static boolean guideSeen(Context c) {
        return sp(c).getBoolean("guide_seen", false);
    }
    /** 剪贴板自动识别已处理哈希：同一链接只自动处理一次，
     *  防每次开引导都复制一份；清数据后随偏好一起消失，
     *  全新安装仍弹窗确认。手动导入不受此限制。 */
    public static String autoClipHash(Context c) {
        return sp(c).getString("auto_clip_hash", "");
    }
    public static void setAutoClipHash(Context c, String hash) {
        sp(c).edit().putString("auto_clip_hash",
                hash == null ? "" : hash).commit();
    }
    public static void setBool(Context c, String key, boolean v) {
        sp(c).edit().putBoolean(key, v).apply();
    }
    public static void setInt(Context c, String key, int v) {
        sp(c).edit().putInt(key, v).apply();
    }
    // ---- 代理模式：0 智能 / 1 全局 / 2 直连，一处状态多处联动。
    // 规则是隐藏逻辑（Jamie：难的东西不要留给用户）：智能模式
    // 内部固定绕过大陆+屏蔽广告+服务分流，用户没有开关，
    // 旧版本存的关/空集/停用/自定义一律不再应用。 ----
    public static int mode(Context c) { return sp(c).getInt("mode", 0); }
    public static void setMode(Context c, int m) {
        sp(c).edit().putInt("mode", m).apply();
    }
    // 国内直连开关已删（Jamie 2026-12-31 拍板）：智能模式
    // 内置国内直连基线，旧偏好不再读、不影响生成。
    /** 规则总开关（v0.43）：默认开；关=预置+自定义全部
     *  不注入，子开关状态保留。 */
    public static boolean rulesMaster(Context c) {
        return sp(c).getBoolean("rules_master", true);
    }
    public static void setRulesMaster(Context c, boolean on) {
        sp(c).edit().putBoolean("rules_master", on).commit();
    }
    /** 规则分类总开关：builtin/custom，默认开；关=整类不注入，
     *  子开关状态保留。v0.45 二级分类：内置=旧基础+服务合并，
     *  builtin 派生自旧两键（迁移不丢：任一旧类关着内置显关，
     *  拨动内置同时写两键），注入仍读旧两键同一状态。 */
    public static boolean ruleCategoryOn(Context c, String cat) {
        if ("builtin".equals(cat)) {
            return ruleCategoryOn(c, "basic")
                    && ruleCategoryOn(c, "service");
        }
        return sp(c).getBoolean("rules_cat_" + cat, true);
    }
    public static void setRuleCategoryOn(Context c, String cat, boolean on) {
        if ("builtin".equals(cat)) {
            sp(c).edit().putBoolean("rules_cat_basic", on)
                    .putBoolean("rules_cat_service", on).commit();
            return;
        }
        if (!"basic".equals(cat) && !"service".equals(cat)
                && !"custom".equals(cat)) return;
        sp(c).edit().putBoolean("rules_cat_" + cat, on).commit();
    }
    public static String ruleCategorySig(Context c) {
        return ruleCategoryOn(c, "basic") + "/"
                + ruleCategoryOn(c, "service") + "/"
                + ruleCategoryOn(c, "custom");
    }
    /** 屏蔽广告预置开关（v0.42 代理模式页规则区）：默认开
     *  =原固定模板；关则广告规则不注入。换新键避旧存值。 */
    public static boolean adBlock(Context c) {
        return sp(c).getBoolean("preset_adblock", true);
    }
    public static void setAdBlock(Context c, boolean on) {
        sp(c).edit().putBoolean("preset_adblock", on).commit();
    }
    /** 屏蔽 QUIC（UDP 443）：新预置，默认关不改现有行为。 */
    public static boolean blockQuic(Context c) {
        return sp(c).getBoolean("preset_quic", false);
    }
    public static void setBlockQuic(Context c, boolean on) {
        sp(c).edit().putBoolean("preset_quic", on).commit();
    }
    /** 服务分流预置开关：默认开=原固定模板，关则该服务
     *  规则不注入（流量落入口组）。 */
    /** 广告规则来源：builtin 内置 / awa 秋风（壳下载）。
     *  v0.45 起界面是秋风卡开关：开=awa 替代内置广告，
     *  关=内置（内置屏蔽广告开时）。状态仍只存这一处，
     *  旧存值直接迁移。 */
    public static String adSource(Context c) { return sp(c).getString("ad_source", "builtin"); }
    public static void setAdSource(Context c, String v) {
        sp(c).edit().putString("ad_source", "awa".equals(v) ? "awa" : "builtin").commit();
    }
    public static boolean awaOn(Context c) {
        return "awa".equals(adSource(c));
    }
    public static void setAwaOn(Context c, boolean on) {
        setAdSource(c, on ? "awa" : "builtin");
    }
    /** 秋风手动导入后路（v0.48）：导入本地规则文件后为 true，
     *  每日自动更新暂停（免得 bug 新版又被拉回来）；只有手动
     *  「立即更新」成功才清掉。开关关/开不清除，重启不丢。 */
    public static boolean awaImported(Context c) {
        return sp(c).getBoolean("awa_imported", false);
    }
    public static void setAwaImported(Context c, boolean v) {
        sp(c).edit().putBoolean("awa_imported", v).commit();
    }
    public static boolean serviceOn(Context c, String svc) {
        return sp(c).getBoolean("preset_svc_" + svc, true);
    }
    public static void setServiceOn(Context c, String svc, boolean on) {
        sp(c).edit().putBoolean("preset_svc_" + svc, on).commit();
    }
    /** 忽略证书错误：默认关，开则运行副本 outbounds tls.insecure=true。 */
    public static boolean insecureTls(Context c) {
        return sp(c).getBoolean("insecure_tls", false);
    }
    public static void setInsecureTls(Context c, boolean v) {
        sp(c).edit().putBoolean("insecure_tls", v).apply();
    }
    /** 隐藏无延迟/超时节点，默认开（设置开关一处状态）。 */
    public static boolean hideTimeout(Context c) {
        return sp(c).getBoolean("hide_timeout", true);
    }
    public static void setHideTimeout(Context c, boolean v) {
        sp(c).edit().putBoolean("hide_timeout", v).apply();
    }
    /** 按延迟排序（只改显示）：默认开，关恢复配置原序。 */
    public static boolean sortByDelay(Context c) {
        return sp(c).getBoolean("sort_by_delay", true);
    }
    public static void setSortByDelay(Context c, boolean v) {
        sp(c).edit().putBoolean("sort_by_delay", v).apply();
    }
    /** 收藏置顶节点（v0.46）：按配置存有序节点名，收藏顺序
     *  即置顶顺序；切换配置各自独立。JSON 数组存，节点名
     *  含任意字符不丢。 */
    public static java.util.List<String> favoriteNodes(Context c,
                                                       String configId) {
        java.util.List<String> out = new java.util.ArrayList<>();
        if (configId == null || configId.isEmpty()) return out;
        String raw = sp(c).getString("fav_nodes_" + configId, "");
        if (raw == null || raw.isEmpty()) return out;
        try {
            org.json.JSONArray a = new org.json.JSONArray(raw);
            for (int i = 0; i < a.length(); i++) {
                String t = a.optString(i, "");
                if (!t.isEmpty() && !out.contains(t)) out.add(t);
            }
        } catch (Exception ignored) {}
        return out;
    }
    /** 收藏/取消收藏，返回切换后是否收藏。 */
    public static boolean toggleFavoriteNode(Context c, String configId,
                                             String tag) {
        java.util.List<String> favs = favoriteNodes(c, configId);
        boolean now;
        if (favs.contains(tag)) { favs.remove(tag); now = false; }
        else { favs.add(tag); now = true; }
        org.json.JSONArray a = new org.json.JSONArray();
        for (String t : favs) a.put(t);
        sp(c).edit().putString("fav_nodes_" + configId, a.toString())
                .commit();
        return now;
    }
    /** 节点备注：按配置+节点名持久化，订阅更新保留
     *  （同收藏键路），空备注删键不占位。卡片不显示，
     *  点进节点子页面才显示（Jamie 2026-12-30）。 */
    public static java.util.Map<String, String> nodeRemarks(
            Context c, String configId) {
        java.util.Map<String, String> out =
                new java.util.LinkedHashMap<>();
        if (configId == null || configId.isEmpty()) return out;
        String raw = sp(c).getString("remarks_" + configId, "");
        if (raw == null || raw.isEmpty()) return out;
        try {
            org.json.JSONObject o = new org.json.JSONObject(raw);
            java.util.Iterator<String> keys = o.keys();
            while (keys.hasNext()) {
                String k = keys.next();
                String v = o.optString(k, "");
                if (!v.isEmpty()) out.put(k, v);
            }
        } catch (Exception ignored) {}
        return out;
    }
    public static void setNodeRemark(Context c, String configId,
                                     String tag, String remark) {
        java.util.Map<String, String> map =
                nodeRemarks(c, configId);
        String v = remark == null ? "" : remark.trim();
        if (v.isEmpty()) map.remove(tag); else map.put(tag, v);
        org.json.JSONObject o = new org.json.JSONObject();
        try {
            for (java.util.Map.Entry<String, String> e
                    : map.entrySet()) o.put(e.getKey(), e.getValue());
        } catch (Exception ignored) {}
        sp(c).edit().putString("remarks_" + configId,
                o.toString()).commit();
    }
    /** 分应用绕过包名集合。 */
    public static Set<String> bypassApps(Context c) {
        return new HashSet<>(sp(c).getStringSet("bypass_apps",
                new HashSet<>()));
    }
    public static void setBypassApps(Context c, Set<String> pkgs) {
        sp(c).edit().putStringSet("bypass_apps", new HashSet<>(pkgs)).apply();
    }
    // ---- TUN 设置：默认 mixed/9000/严格路由开/自动路由开 ----
    // mixed=sing-box 与 FlClash/mihomo 主流默认（TCP 走系统栈
    // 内核级吞吐、UDP 走 gvisor）；旧版强制 gvisor 全用户态
    // 逐包处理，大下载吞吐明显吃亏。存过 gvisor 的老用户
    // 一次性迁移到 mixed（TUN 页仍可手动改回，改后不再迁）。
    public static String tunStack(Context c) {
        android.content.SharedPreferences s = sp(c);
        if (!s.getBoolean("tun_stack_mixed_migrated", false)) {
            android.content.SharedPreferences.Editor e = s.edit()
                    .putBoolean("tun_stack_mixed_migrated", true);
            if ("gvisor".equals(s.getString("tun_stack", null))) {
                e.putString("tun_stack", "mixed");
            }
            e.apply();
        }
        String v = s.getString("tun_stack", "mixed");
        return "system".equals(v) || "gvisor".equals(v) ? v : "mixed";
    }
    public static int tunMtu(Context c) {
        int v = sp(c).getInt("tun_mtu", 9000);
        return v >= 576 && v <= 65535 ? v : 9000;
    }
    public static boolean tunStrict(Context c) {
        return sp(c).getBoolean("tun_strict", true);
    }
    public static boolean tunAutoRoute(Context c) {
        return sp(c).getBoolean("tun_auto_route", true);
    }
    /** IPv6 开关：默认关，与现状一致（TUN 只有 inet4）。
     *  开=完整 IPv6（TUN v6 地址+::/0 路由+AAAA FakeIP），
     *  关=只走 IPv4 且 DNS 不返回 AAAA 防泄漏。 */
    public static boolean tunIpv6(Context c) {
        return sp(c).getBoolean("tun_ipv6", false);
    }
    public static void setTun(Context c, String stack, int mtu,
                              boolean strict, boolean autoRoute,
                              boolean ipv6) {
        sp(c).edit().putString("tun_stack", stack)
                .putInt("tun_mtu", mtu)
                .putBoolean("tun_strict", strict)
                .putBoolean("tun_auto_route", autoRoute)
                .putBoolean("tun_ipv6", ipv6).apply();
    }
    // ---- 覆写：托管服务 + 自定义 JSON 深合并 ----
    public static String overrideMode(Context c) {
        return "manual"; // 服务组出口跟节点选择，旧存值忽略
    }
    /** 新装默认开的主流服务（AI/影音/Google/通讯/开发/推送）；
     *  Microsoft/Apple/Steam 不默认开（商店地区/下载体积，
     *  新手按需开）。老用户没存过在迁移里冻结为空集不覆盖。 */
    public static final String[] DEFAULT_SERVICES = {
            "ai", "youtube", "google", "telegram", "github",
            "tiktok", "fcm"};

    public static java.util.Set<String> overrideServices(Context c) {
        // 模板服务默认全开；代理模式页规则区开关关掉的摘除，
        // 与开关同一状态（v0.42），不再是假开关。
        java.util.Set<String> out = new HashSet<>();
        if (!ruleCategoryOn(c, "service")) return out;
        for (String svc : DEFAULT_SERVICES) {
            if (serviceOn(c, svc)) out.add(svc);
        }
        return out;
    }
    public static void setOverrideManaged(Context c, String mode,
                                          java.util.Set<String> services) {
        sp(c).edit().putString("override_mode", mode)
                .putStringSet("override_services", new HashSet<>(services))
                .apply();
    }
    /**
     * 地区分组已停生成（v0.33）：FlClash 默认导入不会自动
     * 生成地区组，截图里的地区组是我们托管生成自己加的，
     * 导致首页多菜单、节点重复。单菜单只自动+DIRECT+节点，
     * 旧存值一律忽略，运行时/展示都不再注入地区 selector。
     */
    public static boolean regionGroups(Context c) {
        return false;
    }
    /** 首页节点菜单折叠状态（记住展开/折叠）。 */
    public static boolean menuCollapsed(Context c) {
        return sp(c).getBoolean("menu_collapsed", false);
    }
    public static void setMenuCollapsed(Context c, boolean v) {
        sp(c).edit().putBoolean("menu_collapsed", v).apply();
    }
    /** 首页分组列表展开的组（configId|组名，空=默认展开入口组）。 */
    public static String expandedGroup(Context c, String configId) {
        return sp(c).getString("expanded_group_" + configId, "");
    }
    public static void setExpandedGroup(Context c, String configId,
                                        String groupTag) {
        sp(c).edit().putString("expanded_group_" + configId,
                groupTag == null ? "" : groupTag).apply();
    }
    public static void setRegionGroups(Context c, boolean v) {
        sp(c).edit().putBoolean("region_groups", v).apply();
    }
    /** 地区组选中节点持久化（地区组是运行时注入的，不在原配置里，
     *  default 写不回去，单独存一份 configId|组名 -> 节点）。 */
    public static String regionDefault(Context c, String configId,
                                       String groupTag) {
        try {
            org.json.JSONObject o = new org.json.JSONObject(
                    sp(c).getString("region_defaults", "{}"));
            return o.optString(configId + "|" + groupTag, "");
        } catch (Exception e) {
            return "";
        }
    }
    public static void setRegionDefault(Context c, String configId,
                                        String groupTag, String nodeTag) {
        try {
            org.json.JSONObject o = new org.json.JSONObject(
                    sp(c).getString("region_defaults", "{}"));
            o.put(configId + "|" + groupTag, nodeTag);
            sp(c).edit().putString("region_defaults", o.toString()).commit();
        } catch (Exception ignored) { }
    }
    public static boolean overrideEnabled(Context c) {
        return false; // 自定义覆写已删，旧存值不再应用
    }
    public static String overrideJson(Context c) {
        return sp(c).getString("override_json", "{\n}");
    }
    public static void setOverrideCustom(Context c, boolean enabled,
                                         String json) {
        sp(c).edit().putBoolean("override_enabled", enabled)
                .putString("override_json", json).apply();
    }
    // ---- 自定义路由（v0.42 卡片规则，custom_routes_v2）----
    public static String customRoutes(Context c) {
        return sp(c).getString("custom_routes_v2", "[]");
    }
    public static void setCustomRoutes(Context c, String json) {
        sp(c).edit().putString("custom_routes_v2", json).commit();
    }
    // ---- 旧自定义规则残留（已删功能，存值不再应用）----
    public static String customRules(Context c) {
        return "[]"; // 自定义规则已删，旧存值不再应用
    }
    public static void setCustomRules(Context c, String json) {
        sp(c).edit().putString("custom_rules", json).apply();
    }
    public static String customRuleSets(Context c) {
        return "[]"; // 自定义规则集已删，旧存值不再应用
    }
    public static void setCustomRuleSets(Context c, String json) {
        sp(c).edit().putString("custom_rule_sets", json).apply();
    }
    // ---- 节点与订阅 ----
    public static int subAutoHours(Context c) {
        return sp(c).getInt("sub_auto_hours", 24);
    }
    public static void setSubAutoHours(Context c, int v) {
        sp(c).edit().putInt("sub_auto_hours", v).apply();
    }
    public static String testUrl(Context c) {
        // 与 FlClash/mihomo 同口径：默认测速地址 gstatic
        // generate_204（内核单节点 urlTest 固定此地址，
        // HEAD 经代理真实延迟）。旧 Cloudflare 默认迁移回
        // gstatic，用户自定义其它地址不覆盖。
        String v = sp(c).getString("test_url", null);
        if (v == null || v.isEmpty()
                || "https://cp.cloudflare.com/generate_204".equals(v)) {
            return "https://www.gstatic.com/generate_204";
        }
        return v;
    }
    public static void setTestUrl(Context c, String v) {
        sp(c).edit().putString("test_url", v).apply();
    }
    /**
     * 自动测速（合并开关，默认开）：启动应用、连接成功后、
     * 回到前台/前台定时都自动测；关则都不自动测，手动
     * 连通性测试/下拉刷新仍可测。旧「连接后/启动」两开关
     * 迁移：任一曾开（未存按旧默认开）则合并后开，两个
     * 都存为关才关；迁移后只留 auto_test 一处状态。
     */
    public static boolean autoTest(Context c) {
        android.content.SharedPreferences sp = sp(c);
        if (sp.contains("auto_test")) {
            return sp.getBoolean("auto_test", true);
        }
        boolean merged = sp.getBoolean("auto_test_connect", true)
                || sp.getBoolean("auto_test_launch", true);
        sp.edit().putBoolean("auto_test", merged)
                .remove("auto_test_connect")
                .remove("auto_test_launch").apply();
        return merged;
    }
    public static void setAutoTest(Context c, boolean v) {
        sp(c).edit().putBoolean("auto_test", v)
                .remove("auto_test_connect")
                .remove("auto_test_launch").apply();
    }
    public static boolean dedupeOnUpdate(Context c) {
        return sp(c).getBoolean("dedupe_update", true);
    }
    public static void setDedupeOnUpdate(Context c, boolean v) {
        sp(c).edit().putBoolean("dedupe_update", v).apply();
    }
    /** 0 所有应用 1 只代理选中 2 排除选中（默认排除，兼容旧分应用绕过） */
    public static int proxyScopeMode(Context c) {
        return sp(c).getInt("proxy_scope_mode", 2);
    }
    public static void setProxyScopeMode(Context c, int v) {
        sp(c).edit().putInt("proxy_scope_mode", v).apply();
    }
    /** 托管生成分组默认选择：{configId:{groupTag:nodeTag}}，
     *  托管组不在原配置里，选中单独持久化。 */
    public static String managedDefault(Context c, String configId,
                                        String groupTag) {
        try {
            org.json.JSONObject all = new org.json.JSONObject(
                    sp(c).getString("managed_defaults", "{}"));
            org.json.JSONObject one = all.optJSONObject(configId);
            return one == null ? "" : one.optString(groupTag);
        } catch (Exception e) {
            return "";
        }
    }
    public static void setManagedDefault(Context c, String configId,
                                         String groupTag, String nodeTag) {
        try {
            org.json.JSONObject all = new org.json.JSONObject(
                    sp(c).getString("managed_defaults", "{}"));
            org.json.JSONObject one = all.optJSONObject(configId);
            if (one == null) {
                one = new org.json.JSONObject();
                all.put(configId, one);
            }
            one.put(groupTag, nodeTag);
            sp(c).edit().putString("managed_defaults", all.toString())
                    .commit();
        } catch (Exception ignored) { }
    }
    public static String managedDefaultsSig(Context c, String configId) {
        try {
            org.json.JSONObject all = new org.json.JSONObject(
                    sp(c).getString("managed_defaults", "{}"));
            org.json.JSONObject one = all.optJSONObject(configId);
            return one == null ? "" : one.toString();
        } catch (Exception e) {
            return "";
        }
    }

    // ---- 规则集逐个可控 ----
    // 不是所有规则集都能装上（下载失败/404/格式不对）：逐个
    // 开关停用，停用选择按配置各自记（configId -> [key]，
    // key=sha256(tag|url)，不落 URL 原文）。自动更新默认开，
    // 关掉只用内置/缓存、不后台下载，手动重试仍可。
    public static boolean ruleSetAutoUpdate(Context c) {
        return true; // 后台自动更新固定开，旧存值忽略
    }
    public static void setRuleSetAutoUpdate(Context c, boolean v) {
        sp(c).edit().putBoolean("rule_set_auto_update", v).commit();
    }
    public static java.util.Set<String> disabledRuleSets(
            Context c, String configId) {
        return new HashSet<>(); // 逐集停用已删，旧存值不再应用
    }
    public static void setRuleSetEnabled(Context c, String configId,
                                         String key, boolean enabled) {
        if (configId == null || key == null) return;
        try {
            org.json.JSONObject o = new org.json.JSONObject(
                    sp(c).getString("disabled_rule_sets", "{}"));
            java.util.Set<String> set = disabledRuleSets(c, configId);
            if (enabled) set.remove(key); else set.add(key);
            org.json.JSONArray a = new org.json.JSONArray();
            for (String k : set) a.put(k);
            o.put(configId, a);
            sp(c).edit().putString("disabled_rule_sets",
                    o.toString()).commit();
        } catch (Exception ignored) { }
    }

    // ---- 延迟真值缓存：开页先显上次真值，新值回填替换 ----
    public static java.util.Map<String, Integer> delayCache(Context c) {
        java.util.Map<String, Integer> out = new java.util.HashMap<>();
        try {
            org.json.JSONObject o = new org.json.JSONObject(
                    sp(c).getString("delay_cache", "{}"));
            java.util.Iterator<String> it = o.keys();
            while (it.hasNext()) {
                String k = it.next();
                int v = o.optInt(k, 0);
                // 超时/失败也回填：初始化即有超时分类、隐藏生效
                if (v > 0 || v == -1 || v == -3) out.put(k, v);
            }
        } catch (Exception ignored) { }
        return out;
    }
    public static void saveDelayCache(Context c,
            java.util.Map<String, Integer> delays) {
        try {
            org.json.JSONObject o = new org.json.JSONObject();
            for (java.util.Map.Entry<String, Integer> e
                    : delays.entrySet()) {
                if (e.getValue() != null && (e.getValue() > 0
                        || e.getValue() == -1 || e.getValue() == -3)) {
                    o.put(e.getKey(), e.getValue());
                }
            }
            sp(c).edit().putString("delay_cache", o.toString()).apply();
        } catch (Exception ignored) { }
    }

    /**
     * 一键恢复默认设置：模式/排序/隐藏超时/测速地址/默认出口
     * （清托管与旧地区默认选择，回到自动选择）。不碰配置/订阅/
     * 链接、外观语言主题、代理范围选择。
     */
    /** 同步落盘：跨进程前调用，内核进程读到的必是最新。 */
    public static void flush(Context c) {
        try { sp(c).edit().commit(); } catch (Throwable ignored) { }
    }

    /** 内核一键重置：回 sing-box 默认、清内核相关设置，
     *  不删订阅/节点/规则数据。自定义包下期在此清目录。 */
    public static void resetKernel(Context c) {
        CustomKernels.clearAll(c);
        sp(c).edit()
                .putString("kernelId", "sing-box")
                .remove("customKernels")
                .commit();
    }

    public static void resetDefaults(Context c) {
        sp(c).edit()
                .putInt("mode", 0)
                .remove("region_groups")
                .putBoolean("sort_by_delay", true)
                .putBoolean("hide_timeout", true)
                .remove("test_url")
                .putString("managed_defaults", "{}")
                .putString("region_defaults", "{}")
                .commit();
    }

    // ---- 新手开箱：自动连接 / 保活引导 ----
    /** 自动连接（唯一开关）：开=开机后与打开应用时都自动连，
     *  关=都不自动，默认关。旧「开机/打开应用」双开关迁移：
     *  任一旧开关为开则新开关为开，迁移后旧键删除不再读取。
     *  开机广播先于打开应用时也会在此完成迁移。 */
    public static boolean autoConnect(Context c) {
        android.content.SharedPreferences p = sp(c);
        if (p.contains("auto_connect")) {
            return p.getBoolean("auto_connect", false);
        }
        boolean merged = p.getBoolean("boot_auto_connect", false)
                || p.getBoolean("launch_auto_connect", false);
        p.edit().putBoolean("auto_connect", merged)
                .remove("boot_auto_connect")
                .remove("launch_auto_connect").commit();
        return merged;
    }
    public static void setAutoConnect(Context c, boolean v) {
        sp(c).edit().putBoolean("auto_connect", v)
                .remove("boot_auto_connect")
                .remove("launch_auto_connect").commit();
    }
    /** 保活引导「不再提示」：关掉后首页不再弹卡，权限页入口常在。 */
    public static boolean keepAliveDismissed(Context c) {
        return sp(c).getBoolean("keep_alive_dismissed", false);
    }
    public static void setKeepAliveDismissed(Context c, boolean v) {
        sp(c).edit().putBoolean("keep_alive_dismissed", v).commit();
    }

    /** 批量开/关当前清单全部规则集（管理页批量开关）。 */
    public static void setAllRuleSetsEnabled(
            Context c, String configId,
            java.util.Collection<String> keys, boolean enabled) {
        if (configId == null || keys == null) return;
        try {
            org.json.JSONObject o = new org.json.JSONObject(
                    sp(c).getString("disabled_rule_sets", "{}"));
            java.util.Set<String> set = disabledRuleSets(c, configId);
            if (enabled) set.removeAll(keys); else set.addAll(keys);
            org.json.JSONArray a = new org.json.JSONArray();
            for (String k : set) a.put(k);
            o.put(configId, a);
            sp(c).edit().putString("disabled_rule_sets",
                    o.toString()).commit();
        } catch (Exception ignored) { }
    }

    /** 连接期望状态落盘（状态记忆审计 v0.80）：1=用户开着，
     *  0=用户关了，-1=从未操作。只在用户意图处写（VpnSvc
     *  ACTION_START/STOP、系统收回授权），启动失败/崩溃不写，
     *  冷启动据此恢复「上次开着就接着开」，手动关不复活。 */
    /** 组选择持久化：切核杀 :kernel 进程后新进程
     *  Box.groupSelected 为空，靠此恢复选中节点。 */
    public static void saveGroupSelected(Context c,
            java.util.Map<String, String> map) {
        try {
            org.json.JSONObject o = new org.json.JSONObject();
            for (java.util.Map.Entry<String, String> e
                    : map.entrySet()) {
                o.put(e.getKey(), e.getValue());
            }
            sp(c).edit().putString("groupSelectedJson",
                    o.toString()).commit();
        } catch (Throwable ignored) { }
    }

    public static java.util.Map<String, String>
            loadGroupSelected(Context c) {
        java.util.Map<String, String> out =
                new java.util.LinkedHashMap<>();
        try {
            org.json.JSONObject o = new org.json.JSONObject(
                    sp(c).getString("groupSelectedJson", "{}"));
            java.util.Iterator<String> keys = o.keys();
            while (keys.hasNext()) {
                String k = keys.next();
                out.put(k, o.optString(k));
            }
        } catch (Throwable ignored) { }
        return out;
    }

    public static int desiredOn(Context c) {
        return sp(c).getInt("desired_on", -1);
    }
    public static void setDesiredOn(Context c, int v) {
        sp(c).edit().putInt("desired_on", v).commit();
    }
    /** 最后停留页签（0 首页/1 配置/2 规则/3 设置），冷启动回原页。 */
    public static int navPage(Context c) {
        int v = sp(c).getInt("nav_page", 0);
        return v >= 0 && v <= 3 ? v : 0;
    }
    public static void setNavPage(Context c, int v) {
        if (v >= 0 && v <= 3) sp(c).edit().putInt("nav_page", v).apply();
    }

    public static String selectedConfig(Context c) {
        return sp(c).getString("selectedConfig", "");
    }
    public static void setSelectedConfig(Context c, String id) {
        sp(c).edit().putString("selectedConfig", id).commit();
    }

    public static int withAlpha(int color, int alpha) {
        return Color.argb(alpha, Color.red(color), Color.green(color),
                Color.blue(color));
    }

    // ---- tonal 色阶：照 Lumen，种子色一处来源分档派生 ----
    private static int hsv(float h, float s, float v) {
        return Color.HSVToColor(new float[]{h, s, v});
    }

    private static float hue(Context c) {
        float[] f = new float[3];
        Color.colorToHSV(accent(c), f);
        return f[0];
    }

    private static float seedSat(Context c) {
        float[] f = new float[3];
        Color.colorToHSV(accent(c), f);
        return f[1];
    }

    public static int bg(Context c) {
        return isDark(c) ? hsv(hue(c), 0.10f, 0.07f)
                         : hsv(hue(c), 0.012f, 0.96f);
    }

    public static int card(Context c) {
        return isDark(c) ? hsv(hue(c), 0.08f, 0.16f)
                         : hsv(hue(c), 0.0f, 1.0f);
    }

    public static int cardStrong(Context c) {
        return isDark(c) ? hsv(hue(c), 0.09f, 0.13f)
                         : hsv(hue(c), 0.03f, 0.91f);
    }

    public static int primaryContainer(Context c) {
        return isDark(c) ? hsv(hue(c), 0.45f, 0.38f)
                         : hsv(hue(c), 0.30f, 0.90f);
    }

    public static int onPrimaryContainer(Context c) {
        if (isDark(c)) return hsv(hue(c), 0.35f, 0.95f);
        float sat = Math.max(0.70f, Math.min(0.85f, seedSat(c) + 0.2f));
        return hsv(hue(c), sat, 0.40f);
    }

    public static int accentDeep(Context c) {
        if (isDark(c)) {
            float sat = Math.max(0.55f, Math.min(0.75f, seedSat(c) + 0.1f));
            return hsv(hue(c), sat, 0.78f);
        }
        float sat = Math.max(0.70f, Math.min(0.85f, seedSat(c) + 0.2f));
        return hsv(hue(c), sat, 0.52f);
    }

    public static int text(Context c) {
        return isDark(c) ? hsv(hue(c), 0.03f, 0.96f)
                         : hsv(hue(c), 0.06f, 0.10f);
    }

    public static int subText(Context c) {
        return isDark(c) ? hsv(hue(c), 0.04f, 0.70f)
                         : hsv(hue(c), 0.05f, 0.42f);
    }

    public static int divider(Context c) {
        int o = isDark(c) ? hsv(hue(c), 0.06f, 0.38f)
                          : hsv(hue(c), 0.05f, 0.72f);
        return (o & 0x00FFFFFF) | 0x33000000;
    }

    public static int outline(Context c) {
        return isDark(c) ? hsv(hue(c), 0.06f, 0.38f)
                         : hsv(hue(c), 0.05f, 0.72f);
    }

}
