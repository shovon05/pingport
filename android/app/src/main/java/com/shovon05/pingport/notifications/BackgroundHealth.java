package com.shovon05.pingport.notifications;

import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.PowerManager;
import android.provider.Settings;

/**
 * Checks battery optimisation status and opens OEM-friendly settings so HyperOS/Android
 * does not kill the listener service (adapted from vmd1/gossip, Apache-2.0).
 * Requires zero extra permissions.
 */
public final class BackgroundHealth {
    private BackgroundHealth() {}

    public static boolean isBatteryOptimizationExempt(Context context) {
        PowerManager powerManager = context.getSystemService(PowerManager.class);
        return powerManager != null && powerManager.isIgnoringBatteryOptimizations(context.getPackageName());
    }

    public static void openBatterySettings(Context context) {
        Intent intent = new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            context.startActivity(intent);
        } catch (RuntimeException ignored) {
            Intent fallback = new Intent(Settings.ACTION_SETTINGS);
            fallback.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            context.startActivity(fallback);
        }
    }

    public static boolean isXiaomiOrPoco() {
        String manufacturer = Build.MANUFACTURER == null ? "" : Build.MANUFACTURER.toLowerCase();
        String brand = Build.BRAND == null ? "" : Build.BRAND.toLowerCase();
        return manufacturer.contains("xiaomi")
                || brand.contains("xiaomi")
                || brand.contains("poco")
                || brand.contains("redmi");
    }

    public static boolean isSamsung() {
        String manufacturer = Build.MANUFACTURER == null ? "" : Build.MANUFACTURER.toLowerCase();
        return manufacturer.contains("samsung");
    }
}
