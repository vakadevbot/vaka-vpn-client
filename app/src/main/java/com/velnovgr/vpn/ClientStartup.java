package com.velnovgr.vpn;

import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.VpnService;

public final class ClientStartup extends BroadcastReceiver {
    static boolean atBoot(Context c) {
        return c.getPackageManager()
                        .getComponentEnabledSetting(new ComponentName(c, ClientStartup.class))
                == PackageManager.COMPONENT_ENABLED_STATE_ENABLED;
    }

    static void atBoot(Context c, boolean enable) {
        c.getPackageManager()
                .setComponentEnabledSetting(
                        new ComponentName(c, ClientStartup.class),
                        enable
                                ? PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                                : PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                        PackageManager.DONT_KILL_APP);
    }

    static boolean autoConnect(Context c) {
        return c.getSharedPreferences("startup", Context.MODE_PRIVATE).getBoolean("connect", false);
    }

    static void autoConnect(Context c, boolean enable) {
        c.getSharedPreferences("startup", Context.MODE_PRIVATE)
                .edit()
                .putBoolean("connect", enable)
                .apply();
    }

    static void connectIfEnabled(Context c) {
        if (!autoConnect(c) || TunnelService.running) return;
        try {
            if (Panel.get(c).state().optJSONObject("profile") == null) return;
            if (VpnService.prepare(c) != null) {
                ClientErrors.report(
                        c, "Для автоподключения разрешите VPN в настройках автозапуска.");
                return;
            }
            c.startForegroundService(new Intent(c, TunnelService.class).setAction("start"));
        } catch (Exception failure) {
            ClientJournal.add(c, "VPN · Автоподключение не удалось запустить");
            ClientErrors.report(c, "Не удалось автоматически запустить VPN. Откройте VakaVPN.");
        }
    }

    @Override
    public void onReceive(Context c, Intent intent) {
        if (!Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction()) || !atBoot(c)) return;
        BackendHealth.schedule(c);
        connectIfEnabled(c);
    }
}
