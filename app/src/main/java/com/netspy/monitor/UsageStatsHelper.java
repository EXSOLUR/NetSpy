package com.netspy.monitor;

import android.app.AppOpsManager;
import android.app.usage.NetworkStats;
import android.app.usage.NetworkStatsManager;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.net.ConnectivityManager;
import android.os.Process;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public class UsageStatsHelper {

    public static boolean hasUsagePermission(Context ctx) {
        try {
            AppOpsManager appOps = (AppOpsManager) ctx.getSystemService(Context.APP_OPS_SERVICE);
            int mode = appOps.unsafeCheckOpNoThrow(
                    AppOpsManager.OPSTR_GET_USAGE_STATS,
                    Process.myUid(),
                    ctx.getPackageName()
            );
            return mode == AppOpsManager.MODE_ALLOWED;
        } catch (Exception e) {
            return false;
        }
    }

    public static boolean supportsCategory(String categoryFilter) {
        return categoryFilter == null
                || categoryFilter.equals("ALL")
                || categoryFilter.equals(NetworkCategory.WIFI)
                || categoryFilter.equals(NetworkCategory.MOBILE);
    }

    public static List<TrafficDbHelper.AppSummary> querySystemAppUsage(Context ctx, long startMs, long endMs, String categoryFilter) {
        List<TrafficDbHelper.AppSummary> result = new ArrayList<>();
        if (!hasUsagePermission(ctx) || !supportsCategory(categoryFilter)) return result;

        NetworkStatsManager nsm = (NetworkStatsManager) ctx.getSystemService(Context.NETWORK_STATS_SERVICE);
        if (nsm == null) return result;

        Map<Integer, long[]> map = new HashMap<>();

        boolean queryWifi = categoryFilter == null || categoryFilter.equals("ALL")
                || categoryFilter.equals(NetworkCategory.WIFI);
        boolean queryMobile = categoryFilter == null || categoryFilter.equals("ALL")
                || categoryFilter.equals(NetworkCategory.MOBILE);

        if (queryWifi) {
            collectType(nsm, ConnectivityManager.TYPE_WIFI, startMs, endMs, map);
        }
        if (queryMobile) {
            collectType(nsm, ConnectivityManager.TYPE_MOBILE, startMs, endMs, map);
        }

        for (Map.Entry<Integer, long[]> e : map.entrySet()) {
            int uid = e.getKey();
            long rx = e.getValue()[0];
            long tx = e.getValue()[1];
            if (rx + tx > 0) {
                result.add(new TrafficDbHelper.AppSummary(uid, resolveName(ctx, uid), rx, tx, endMs));
            }
        }

        Collections.sort(result, new Comparator<TrafficDbHelper.AppSummary>() {
            @Override
            public int compare(TrafficDbHelper.AppSummary a, TrafficDbHelper.AppSummary b) {
                return Long.compare(b.total(), a.total());
            }
        });
        return result;
    }

    public static TrafficDbHelper.BytesPair querySystemDeviceTotal(Context ctx, long startMs, long endMs, String categoryFilter) {
        if (!hasUsagePermission(ctx) || !supportsCategory(categoryFilter)) {
            return new TrafficDbHelper.BytesPair(0, 0);
        }
        NetworkStatsManager nsm = (NetworkStatsManager) ctx.getSystemService(Context.NETWORK_STATS_SERVICE);
        if (nsm == null) return new TrafficDbHelper.BytesPair(0, 0);

        long rx = 0, tx = 0;
        boolean queryWifi = categoryFilter == null || categoryFilter.equals("ALL")
                || categoryFilter.equals(NetworkCategory.WIFI);
        boolean queryMobile = categoryFilter == null || categoryFilter.equals("ALL")
                || categoryFilter.equals(NetworkCategory.MOBILE);

        try {
            if (queryWifi) {
                NetworkStats.Bucket b = nsm.querySummaryForDevice(ConnectivityManager.TYPE_WIFI, null, startMs, endMs);
                if (b != null) {
                    rx += b.getRxBytes();
                    tx += b.getTxBytes();
                }
            }
            if (queryMobile) {
                NetworkStats.Bucket b = nsm.querySummaryForDevice(ConnectivityManager.TYPE_MOBILE, null, startMs, endMs);
                if (b != null) {
                    rx += b.getRxBytes();
                    tx += b.getTxBytes();
                }
            }
        } catch (Exception ignored) {}
        return new TrafficDbHelper.BytesPair(rx, tx);
    }

    private static void collectType(NetworkStatsManager nsm, int type, long startMs, long endMs, Map<Integer, long[]> map) {
        NetworkStats stats = null;
        try {
            stats = nsm.querySummary(type, null, startMs, endMs);
            if (stats == null) return;
            NetworkStats.Bucket bucket = new NetworkStats.Bucket();
            while (stats.hasNextBucket()) {
                stats.getNextBucket(bucket);
                int uid = bucket.getUid();
                long[] cur = map.get(uid);
                if (cur == null) {
                    cur = new long[]{0L, 0L};
                    map.put(uid, cur);
                }
                cur[0] += bucket.getRxBytes();
                cur[1] += bucket.getTxBytes();
            }
        } catch (Exception ignored) {
        } finally {
            if (stats != null) stats.close();
        }
    }

    public static String resolveName(Context ctx, int uid) {
        switch (uid) {
            case 0: return "Sistem (Root)";
            case 1000: return "Android Sistemi";
            case 1001: return "Telefon / RIL";
            case 1013: return "Medya Sunucusu";
            case 1051: return "Netd / DNS";
            case 1073: return "Ağ Yığını";
            case 2000: return "ADB Shell";
            case -4: return "Silinmiş Uygulamalar";
            case -5: return "Paylaşım / Hotspot";
        }
        try {
            PackageManager pm = ctx.getPackageManager();
            String[] pkgs = pm.getPackagesForUid(uid);
            if (pkgs != null && pkgs.length > 0) {
                ApplicationInfo info = pm.getApplicationInfo(pkgs[0], 0);
                CharSequence label = pm.getApplicationLabel(info);
                if (label != null && label.length() > 0) return label.toString();
                return pkgs[0];
            }
        } catch (Exception ignored) {}
        return "UID " + uid;
    }
}
