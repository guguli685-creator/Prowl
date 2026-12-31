package com.jamie.proxy;

import com.jamie.prowl.R;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.net.VpnService;
import android.os.Build;
import android.widget.RemoteViews;

/**
 * 桌面小部件：点按真开关连接，状态文字与内核同一来源。
 * 没配置/VPN 未授权时打开应用，不假装。
 */
public class ProxyWidgetProvider extends AppWidgetProvider {
    // 动作随包名隔离：正式/测试版小部件不串
    private static String actionToggle(Context c) {
        return c.getPackageName() + ".WIDGET_TOGGLE";
    }

    static void updateAll(Context c) {
        try {
            AppWidgetManager mgr = AppWidgetManager.getInstance(c);
            int[] ids = mgr.getAppWidgetIds(new ComponentName(
                    c, ProxyWidgetProvider.class));
            for (int id : ids) updateOne(c, mgr, id);
        } catch (Throwable ignored) { }
    }

    private static void updateOne(Context c, AppWidgetManager mgr,
                                  int id) {
        RemoteViews views = new RemoteViews(
                c.getPackageName(), R.layout.widget_proxy);
        boolean on = KernelStateFile.isOn(c);
        views.setImageViewResource(R.id.widget_icon, Prefs.currentIconRes(c));
        views.setTextViewText(R.id.widget_state,
                Prefs.t(c, on ? "connected" : "disconnected"));
        Intent toggle = new Intent(c, ProxyWidgetProvider.class)
                .setAction(actionToggle(c));
        PendingIntent pi = PendingIntent.getBroadcast(c, 0, toggle,
                PendingIntent.FLAG_UPDATE_CURRENT
                        | PendingIntent.FLAG_IMMUTABLE);
        views.setOnClickPendingIntent(R.id.widget_root, pi);
        mgr.updateAppWidget(id, views);
    }

    @Override public void onUpdate(Context c, AppWidgetManager mgr,
                                   int[] ids) {
        for (int id : ids) updateOne(c, mgr, id);
    }

    @Override public void onReceive(Context c, Intent intent) {
        super.onReceive(c, intent);
        if (!actionToggle(c).equals(intent.getAction())) return;
        try {
            if (KernelStateFile.isOn(c)) {
                c.startService(new Intent(c, VpnSvc.class)
                        .setAction(VpnSvc.ACTION_STOP));
            } else if (Store.selected(c) == null
                    || VpnService.prepare(c) != null) {
                Intent open = new Intent(c, MainActivity.class)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                                | Intent.FLAG_ACTIVITY_CLEAR_TOP
                                | Intent.FLAG_ACTIVITY_SINGLE_TOP);
                c.startActivity(open);
            } else {
                Intent start = new Intent(c, VpnSvc.class)
                        .setAction(VpnSvc.ACTION_START);
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    c.startForegroundService(start);
                } else {
                    c.startService(start);
                }
            }
        } catch (Throwable e) {
            Box.appendLog("widget toggle failed: " + e);
        }
        updateAll(c);
    }
}
