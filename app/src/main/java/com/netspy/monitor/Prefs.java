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

    public static int getIntervalSec(Context ctx) {
        return get(ctx).getInt("interval_sec", 1);
    }

    public static void setIntervalSec(Context ctx, int sec) {
        get(ctx).edit().putInt("interval_sec", Math.max(1, sec)).apply();
    }

    public static boolean isNotifOpensPopup(Context ctx) {
        return get(ctx).getBoolean("notif_popup", true);
    }

    public static void setNotifOpensPopup(Context ctx, boolean val) {
        get(ctx).edit().putBoolean("notif_popup", val).apply();
    }

    public static int getOverlayTextSp(Context ctx) {
        return get(ctx).getInt("overlay_sp", 11);
    }

    public static void setOverlayTextSp(Context ctx, int sp) {
        get(ctx).edit().putInt("overlay_sp", sp).apply();
    }

    public static int getOverlayAlpha(Context ctx) {
        return get(ctx).getInt("overlay_alpha", 210);
    }

    public static void setOverlayAlpha(Context ctx, int alpha) {
        get(ctx).edit().putInt("overlay_alpha", alpha).apply();
    }

    public static boolean isOverlayEnabled(Context ctx) {
        return get(ctx).getBoolean("overlay_enabled", false);
    }

    public static void setOverlayEnabled(Context ctx, boolean val) {
        get(ctx).edit().putBoolean("overlay_enabled", val).apply();
    }
}
