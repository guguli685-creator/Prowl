package com.jamie.proxy;

import android.app.PendingIntent;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.graphics.drawable.Icon;
import android.net.VpnService;
import android.os.Build;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

/**
 * 快捷设置磁贴：真开关连接，状态与内核同一来源（Box.state）。
 * 没配置或 VPN 还没授权时打开应用走正常流程，不假装能连。
 */
public class ProxyTileService extends TileService {

    static void requestUpdate(Context c) {
        try {
            TileService.requestListeningState(c,
                    new ComponentName(c, ProxyTileService.class));
        } catch (Throwable ignored) { }
    }

    @Override public void onStartListening() {
        super.onStartListening();
        refresh();
    }

    @Override public void onTileAdded() {
        super.onTileAdded();
        refresh();
    }

    private void refresh() {
        Tile tile = getQsTile();
        if (tile == null) return;
        boolean on = Box.state == Box.STARTED
                || Box.state == Box.STARTING;
        tile.setState(on ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE);
        tile.setLabel(getString(R.string.app_name));
        if (Build.VERSION.SDK_INT >= 29) {
            Store.ConfigMeta meta = Store.selected(this);
            tile.setSubtitle(on ? Prefs.t(this, "connected")
                    : meta == null ? Prefs.t(this, "noConfig")
                    : Prefs.t(this, "disconnected"));
        }
        tile.setIcon(Icon.createWithResource(this,
                R.drawable.ic_cat_mono_full));
        tile.updateTile();
    }

    // startActivityAndCollapse(Intent) 仅 API<34 分支用，
    // >=34 已走 PendingIntent 新 API，旧分支为兼容保留。
    @SuppressWarnings("deprecation")
    @Override public void onClick() {
        super.onClick();
        try {
            if (Box.state == Box.STARTED
                    || Box.state == Box.STARTING) {
                startService(new Intent(this, VpnSvc.class)
                        .setAction(VpnSvc.ACTION_STOP));
            } else if (Store.selected(this) == null
                    || VpnService.prepare(this) != null) {
                // 没配置/VPN 未授权：打开应用说清下一步
                Intent open = new Intent(this, MainActivity.class)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                                | Intent.FLAG_ACTIVITY_CLEAR_TOP
                                | Intent.FLAG_ACTIVITY_SINGLE_TOP);
                if (Build.VERSION.SDK_INT >= 34) {
                    PendingIntent pi = PendingIntent.getActivity(
                            this, 0, open,
                            PendingIntent.FLAG_UPDATE_CURRENT
                                    | PendingIntent.FLAG_IMMUTABLE);
                    startActivityAndCollapse(pi);
                } else {
                    startActivityAndCollapse(open);
                }
            } else {
                Intent start = new Intent(this, VpnSvc.class)
                        .setAction(VpnSvc.ACTION_START);
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    startForegroundService(start);
                } else {
                    startService(start);
                }
            }
        } catch (Throwable e) {
            Box.appendLog("tile click failed: " + e);
        }
        refresh();
    }
}
