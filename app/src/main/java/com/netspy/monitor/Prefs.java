package com.netspy.monitor;

import android.content.Context;
import android.content.SharedPreferences;

public class Prefs {
    private static final String NAME = "netspy_prefs";

    public static SharedPreferences get(Context ctx) {
        return ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE);
    }

    public static boolean isRootMode(Context ctx) {
        return get(ctx).getBoolean("root_mode", true);
    }

    public static void setRootMode(Context ctx, boolean val) {
        get(ctx).edit().putBoolean("root_mode", val).apply();
    }

    public static int getIntervalMs(Context ctx) {
        return Math.max(500, get(ctx).getInt("interval_ms", 1000));
    }

    public static void setIntervalMs(Context ctx, int ms) {
        get(ctx).edit().putInt("interval_ms", Math.max(500, Math.min(60000, ms))).apply();
    }

    public static boolean isNotifOpensPopup(Context ctx) {
        return get(ctx).getBoolean("notif_popup", true);
    }

    public static void setNotifOpensPopup(Context ctx, boolean val) {
        get(ctx).edit().putBoolean("notif_popup", val).apply();
    }

    public static int getOverlayTextSp(Context ctx) {
        return Math.max(8, Math.min(24, get(ctx).getInt("overlay_sp", 11)));
    }

    public static void setOverlayTextSp(Context ctx, int sp) {
        get(ctx).edit().putInt("overlay_sp", Math.max(8, Math.min(24, sp))).apply();
    }

    public static int getOverlayAlphaPct(Context ctx) {
        return Math.max(10, Math.min(100, get(ctx).getInt("overlay_alpha_pct", 82)));
    }

    public static void setOverlayAlphaPct(Context ctx, int pct) {
        get(ctx).edit().putInt("overlay_alpha_pct", Math.max(10, Math.min(100, pct))).apply();
    }

    public static int getOverlayAlpha255(Context ctx) {
        return Math.round(getOverlayAlphaPct(ctx) * 255f / 100f);
    }

    public static boolean isOverlayEnabled(Context ctx) {
        return get(ctx).getBoolean("overlay_enabled", false);
    }

    public static void setOverlayEnabled(Context ctx, boolean val) {
        get(ctx).edit().putBoolean("overlay_enabled", val).apply();
    }
}
