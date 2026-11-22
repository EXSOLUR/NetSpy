package com.netspy.monitor;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public class TrafficDbHelper extends SQLiteOpenHelper {
    private static final String DB_NAME = "netspy_v2.db";
    private static final int DB_VERSION = 1;

    private static TrafficDbHelper instance;

    public static synchronized TrafficDbHelper get(Context ctx) {
        if (instance == null) {
            instance = new TrafficDbHelper(ctx.getApplicationContext());
        }
        return instance;
    }

    private TrafficDbHelper(Context context) {
        super(context, DB_NAME, null, DB_VERSION);
    }

    @Override
    public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE net_usage (" +
                "bucket_min INTEGER NOT NULL, " +
                "category TEXT NOT NULL, " +
                "rx INTEGER NOT NULL DEFAULT 0, " +
                "tx INTEGER NOT NULL DEFAULT 0, " +
                "PRIMARY KEY (bucket_min, category))");

        db.execSQL("CREATE TABLE app_usage (" +
                "bucket_min INTEGER NOT NULL, " +
                "uid INTEGER NOT NULL, " +
                "app_name TEXT NOT NULL, " +
                "category TEXT NOT NULL, " +
                "rx INTEGER NOT NULL DEFAULT 0, " +
                "tx INTEGER NOT NULL DEFAULT 0, " +
                "last_seen INTEGER NOT NULL DEFAULT 0, " +
                "PRIMARY KEY (bucket_min, uid, category))");

        db.execSQL("CREATE INDEX idx_net_bucket ON net_usage(bucket_min)");
        db.execSQL("CREATE INDEX idx_app_bucket ON app_usage(bucket_min)");
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        db.execSQL("DROP TABLE IF EXISTS net_usage");
        db.execSQL("DROP TABLE IF EXISTS app_usage");
        onCreate(db);
    }

    public static class BytesPair {
        public final long rx;
        public final long tx;

        public BytesPair(long rx, long tx) {
            this.rx = rx;
            this.tx = tx;
        }

        public long total() {
            return rx + tx;
        }
    }

    public static class AppSummary {
        public final int uid;
        public final String appName;
        public final long rx;
        public final long tx;
        public final long lastSeen;

        public AppSummary(int uid, String appName, long rx, long tx, long lastSeen) {
            this.uid = uid;
            this.appName = appName;
            this.rx = rx;
            this.tx = tx;
            this.lastSeen = lastSeen;
        }

        public long total() {
            return rx + tx;
        }
    }

    public synchronized void recordNetwork(long nowMs, List<String> categories, long rx, long tx) {
        if ((rx <= 0 && tx <= 0) || categories == null || categories.isEmpty()) return;
        long bucketMin = nowMs / 60000L;
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            for (String cat : categories) {
                db.execSQL("UPDATE net_usage SET rx = rx + ?, tx = tx + ? WHERE bucket_min = ? AND category = ?",
                        new Object[]{rx, tx, bucketMin, cat});
                Cursor c = db.rawQuery("SELECT changes()", null);
                int changed = 0;
                if (c.moveToFirst()) changed = c.getInt(0);
                c.close();
                if (changed == 0) {
                    ContentValues cv = new ContentValues();
                    cv.put("bucket_min", bucketMin);
                    cv.put("category", cat);
                    cv.put("rx", rx);
                    cv.put("tx", tx);
                    db.insertWithOnConflict("net_usage", null, cv, SQLiteDatabase.CONFLICT_IGNORE);
                }
            }
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    public synchronized void recordApps(long nowMs, List<String> categories, List<MonitorService.AppTraffic> apps) {
        if (apps == null || apps.isEmpty() || categories == null || categories.isEmpty()) return;
        long bucketMin = nowMs / 60000L;
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            for (MonitorService.AppTraffic a : apps) {
                if (a.deltaRx <= 0 && a.deltaTx <= 0) continue;
                for (String cat : categories) {
                    db.execSQL("UPDATE app_usage SET rx = rx + ?, tx = tx + ?, app_name = ?, last_seen = ? " +
                                    "WHERE bucket_min = ? AND uid = ? AND category = ?",
                            new Object[]{a.deltaRx, a.deltaTx, a.name, nowMs, bucketMin, a.uid, cat});
                    Cursor c = db.rawQuery("SELECT changes()", null);
                    int changed = 0;
                    if (c.moveToFirst()) changed = c.getInt(0);
                    c.close();
                    if (changed == 0) {
                        ContentValues cv = new ContentValues();
                        cv.put("bucket_min", bucketMin);
                        cv.put("uid", a.uid);
                        cv.put("app_name", a.name);
                        cv.put("category", cat);
                        cv.put("rx", a.deltaRx);
                        cv.put("tx", a.deltaTx);
                        cv.put("last_seen", nowMs);
                        db.insertWithOnConflict("app_usage", null, cv, SQLiteDatabase.CONFLICT_IGNORE);
                    }
                }
            }
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    public synchronized Map<String, BytesPair> queryNetworkTotals(long startMs, long endMs) {
        Map<String, BytesPair> map = new HashMap<>();
        long startMin = startMs / 60000L;
        long endMin = endMs / 60000L;
        SQLiteDatabase db = getReadableDatabase();
        Cursor c = db.rawQuery(
                "SELECT category, SUM(rx), SUM(tx) FROM net_usage WHERE bucket_min >= ? AND bucket_min <= ? GROUP BY category",
                new String[]{String.valueOf(startMin), String.valueOf(endMin)}
        );
        while (c.moveToNext()) {
            map.put(c.getString(0), new BytesPair(c.getLong(1), c.getLong(2)));
        }
        c.close();
        return map;
    }

    public synchronized BytesPair queryDeviceTotal(long startMs, long endMs) {
        Map<String, BytesPair> map = queryNetworkTotals(startMs, endMs);
        BytesPair explicitTotal = map.get(NetworkCategory.TOTAL);
        if (explicitTotal != null && explicitTotal.total() > 0) {
            return explicitTotal;
        }
        // Fallback for older v2 rows before TOTAL category existed
        long rx = 0, tx = 0;
        String[] baseCats = {NetworkCategory.MOBILE, NetworkCategory.WIFI, NetworkCategory.BLUETOOTH, NetworkCategory.WIRED};
        for (String cat : baseCats) {
            BytesPair bp = map.get(cat);
            if (bp != null) {
                rx += bp.rx;
                tx += bp.tx;
            }
        }
        return new BytesPair(rx, tx);
    }

    public synchronized List<AppSummary> queryAppTotals(long startMs, long endMs, String categoryFilter) {
        List<AppSummary> list = new ArrayList<>();
        long startMin = startMs / 60000L;
        long endMin = endMs / 60000L;
        SQLiteDatabase db = getReadableDatabase();

        Cursor c;
        if (categoryFilter == null || categoryFilter.equals("ALL")) {
            c = db.rawQuery(
                    "SELECT uid, MAX(app_name), SUM(rx), SUM(tx), MAX(last_seen) FROM (" +
                            "SELECT bucket_min, uid, MAX(app_name) AS app_name, MAX(rx) AS rx, MAX(tx) AS tx, MAX(last_seen) AS last_seen " +
                            "FROM app_usage WHERE bucket_min >= ? AND bucket_min <= ? GROUP BY bucket_min, uid" +
                            ") GROUP BY uid ORDER BY (SUM(rx) + SUM(tx)) DESC LIMIT 120",
                    new String[]{String.valueOf(startMin), String.valueOf(endMin)}
            );
        } else {
            c = db.rawQuery(
                    "SELECT uid, MAX(app_name), SUM(rx), SUM(tx), MAX(last_seen) " +
                            "FROM app_usage WHERE bucket_min >= ? AND bucket_min <= ? AND category = ? " +
                            "GROUP BY uid ORDER BY (SUM(rx) + SUM(tx)) DESC LIMIT 120",
                    new String[]{String.valueOf(startMin), String.valueOf(endMin), categoryFilter}
            );
        }

        while (c.moveToNext()) {
            list.add(new AppSummary(c.getInt(0), c.getString(1), c.getLong(2), c.getLong(3), c.getLong(4)));
        }
        c.close();
        return list;
    }

    public synchronized void clearAll() {
        SQLiteDatabase db = getWritableDatabase();
        db.execSQL("DELETE FROM net_usage");
        db.execSQL("DELETE FROM app_usage");
    }
}
