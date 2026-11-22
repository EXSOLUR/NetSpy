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
    private static final int DB_VERSION = 2;

    private static TrafficDbHelper instance;
    private long lastPruneMs = 0;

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
        db.execSQL("CREATE TABLE IF NOT EXISTS net_usage (" +
                "bucket_min INTEGER NOT NULL, " +
                "category TEXT NOT NULL, " +
                "rx INTEGER NOT NULL DEFAULT 0, " +
                "tx INTEGER NOT NULL DEFAULT 0, " +
                "PRIMARY KEY (bucket_min, category))");

        db.execSQL("CREATE TABLE IF NOT EXISTS app_usage (" +
                "bucket_min INTEGER NOT NULL, " +
                "uid INTEGER NOT NULL, " +
                "app_name TEXT NOT NULL, " +
                "category TEXT NOT NULL, " +
                "rx INTEGER NOT NULL DEFAULT 0, " +
                "tx INTEGER NOT NULL DEFAULT 0, " +
                "last_seen INTEGER NOT NULL DEFAULT 0, " +
                "PRIMARY KEY (bucket_min, uid, category))");

        db.execSQL("CREATE INDEX IF NOT EXISTS idx_net_bucket ON net_usage(bucket_min)");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_app_bucket ON app_usage(bucket_min)");
        createSecondTables(db);
        DebugLog.add("DB", "Veritabani olusturuldu (v" + DB_VERSION + ")");
    }

    private void createSecondTables(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE IF NOT EXISTS sec_net_usage (" +
                "ts_sec INTEGER NOT NULL, " +
                "category TEXT NOT NULL, " +
                "rx INTEGER NOT NULL DEFAULT 0, " +
                "tx INTEGER NOT NULL DEFAULT 0, " +
                "PRIMARY KEY (ts_sec, category))");

        db.execSQL("CREATE TABLE IF NOT EXISTS sec_app_usage (" +
                "ts_sec INTEGER NOT NULL, " +
                "uid INTEGER NOT NULL, " +
                "app_name TEXT NOT NULL, " +
                "category TEXT NOT NULL, " +
                "rx INTEGER NOT NULL DEFAULT 0, " +
                "tx INTEGER NOT NULL DEFAULT 0, " +
                "PRIMARY KEY (ts_sec, uid, category))");

        db.execSQL("CREATE INDEX IF NOT EXISTS idx_sec_net ON sec_net_usage(ts_sec)");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_sec_app ON sec_app_usage(ts_sec)");
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        if (oldVersion < 2) {
            createSecondTables(db);
            DebugLog.add("DB", "Veritabani yukseltildi: v" + oldVersion + " -> v" + newVersion);
        }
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
        long tsSec = nowMs / 1000L;
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            for (String cat : categories) {
                db.execSQL("UPDATE net_usage SET rx = rx + ?, tx = tx + ? WHERE bucket_min = ? AND category = ?",
                        new Object[]{rx, tx, bucketMin, cat});
                Cursor c = db.rawQuery("SELECT changes()", null);
                int changed = c.moveToFirst() ? c.getInt(0) : 0;
                c.close();
                if (changed == 0) {
                    ContentValues cv = new ContentValues();
                    cv.put("bucket_min", bucketMin);
                    cv.put("category", cat);
                    cv.put("rx", rx);
                    cv.put("tx", tx);
                    db.insertWithOnConflict("net_usage", null, cv, SQLiteDatabase.CONFLICT_IGNORE);
                }

                db.execSQL("UPDATE sec_net_usage SET rx = rx + ?, tx = tx + ? WHERE ts_sec = ? AND category = ?",
                        new Object[]{rx, tx, tsSec, cat});
                Cursor c2 = db.rawQuery("SELECT changes()", null);
                int ch2 = c2.moveToFirst() ? c2.getInt(0) : 0;
                c2.close();
                if (ch2 == 0) {
                    ContentValues cv2 = new ContentValues();
                    cv2.put("ts_sec", tsSec);
                    cv2.put("category", cat);
                    cv2.put("rx", rx);
                    cv2.put("tx", tx);
                    db.insertWithOnConflict("sec_net_usage", null, cv2, SQLiteDatabase.CONFLICT_IGNORE);
                }
            }
            pruneOldSecondsIfNeeded(db, nowMs);
            db.setTransactionSuccessful();
        } catch (Exception e) {
            DebugLog.err("DB", "recordNetwork yazma hatasi", e);
        } finally {
            db.endTransaction();
        }
    }

    public synchronized void recordApps(long nowMs, List<String> categories, List<MonitorService.AppTraffic> apps) {
        if (apps == null || apps.isEmpty() || categories == null || categories.isEmpty()) return;
        long bucketMin = nowMs / 60000L;
        long tsSec = nowMs / 1000L;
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
                    int changed = c.moveToFirst() ? c.getInt(0) : 0;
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

                    db.execSQL("UPDATE sec_app_usage SET rx = rx + ?, tx = tx + ?, app_name = ? " +
                                    "WHERE ts_sec = ? AND uid = ? AND category = ?",
                            new Object[]{a.deltaRx, a.deltaTx, a.name, tsSec, a.uid, cat});
                    Cursor c2 = db.rawQuery("SELECT changes()", null);
                    int ch2 = c2.moveToFirst() ? c2.getInt(0) : 0;
                    c2.close();
                    if (ch2 == 0) {
                        ContentValues cv2 = new ContentValues();
                        cv2.put("ts_sec", tsSec);
                        cv2.put("uid", a.uid);
                        cv2.put("app_name", a.name);
                        cv2.put("category", cat);
                        cv2.put("rx", a.deltaRx);
                        cv2.put("tx", a.deltaTx);
                        db.insertWithOnConflict("sec_app_usage", null, cv2, SQLiteDatabase.CONFLICT_IGNORE);
                    }
                }
            }
            db.setTransactionSuccessful();
        } catch (Exception e) {
            DebugLog.err("DB", "recordApps yazma hatasi", e);
        } finally {
            db.endTransaction();
        }
    }

    private void pruneOldSecondsIfNeeded(SQLiteDatabase db, long nowMs) {
        if (nowMs - lastPruneMs < 600_000L) return;
        lastPruneMs = nowMs;
        long cutoffSec = (nowMs - 48L * 3600_000L) / 1000L;
        db.execSQL("DELETE FROM sec_net_usage WHERE ts_sec < ?", new Object[]{cutoffSec});
        db.execSQL("DELETE FROM sec_app_usage WHERE ts_sec < ?", new Object[]{cutoffSec});
    }

    public synchronized Map<String, BytesPair> queryNetworkTotals(long startMs, long endMs, boolean exactSeconds) {
        Map<String, BytesPair> map = new HashMap<>();
        try {
            SQLiteDatabase db = getReadableDatabase();
            if (exactSeconds && (endMs - startMs) <= 48L * 3600_000L) {
                long sSec = startMs / 1000L;
                long eSec = endMs / 1000L;
                Cursor c = db.rawQuery(
                        "SELECT category, SUM(rx), SUM(tx) FROM sec_net_usage WHERE ts_sec >= ? AND ts_sec <= ? GROUP BY category",
                        new String[]{String.valueOf(sSec), String.valueOf(eSec)}
                );
                while (c.moveToNext()) map.put(c.getString(0), new BytesPair(c.getLong(1), c.getLong(2)));
                c.close();
                if (!map.isEmpty()) return map;
            }

            long startMin = startMs / 60000L;
            long endMin = endMs / 60000L;
            Cursor c = db.rawQuery(
                    "SELECT category, SUM(rx), SUM(tx) FROM net_usage WHERE bucket_min >= ? AND bucket_min <= ? GROUP BY category",
                    new String[]{String.valueOf(startMin), String.valueOf(endMin)}
            );
            while (c.moveToNext()) map.put(c.getString(0), new BytesPair(c.getLong(1), c.getLong(2)));
            c.close();
        } catch (Exception e) {
            DebugLog.err("DB", "queryNetworkTotals okuma hatasi", e);
        }
        return map;
    }

    public synchronized BytesPair queryDeviceTotal(long startMs, long endMs, boolean exactSeconds) {
        Map<String, BytesPair> map = queryNetworkTotals(startMs, endMs, exactSeconds);
        BytesPair explicitTotal = map.get(NetworkCategory.TOTAL);
        if (explicitTotal != null && explicitTotal.total() > 0) return explicitTotal;

        long rx = 0, tx = 0;
        String[] baseCats = {NetworkCategory.MOBILE, NetworkCategory.WIFI, NetworkCategory.BLUETOOTH, NetworkCategory.WIRED};
        for (String cat : baseCats) {
            BytesPair bp = map.get(cat);
            if (bp != null) { rx += bp.rx; tx += bp.tx; }
        }
        return new BytesPair(rx, tx);
    }

    public synchronized List<AppSummary> queryAppTotals(long startMs, long endMs, String categoryFilter, boolean exactSeconds) {
        List<AppSummary> list = new ArrayList<>();
        try {
            SQLiteDatabase db = getReadableDatabase();
            if (exactSeconds && (endMs - startMs) <= 48L * 3600_000L) {
                long sSec = startMs / 1000L;
                long eSec = endMs / 1000L;
                Cursor c;
                if (categoryFilter == null || categoryFilter.equals("ALL")) {
                    c = db.rawQuery(
                            "SELECT uid, MAX(app_name), SUM(rx), SUM(tx), MAX(ts_sec)*1000 FROM (" +
                                    "SELECT ts_sec, uid, MAX(app_name) AS app_name, MAX(rx) AS rx, MAX(tx) AS tx " +
                                    "FROM sec_app_usage WHERE ts_sec >= ? AND ts_sec <= ? GROUP BY ts_sec, uid" +
                                    ") GROUP BY uid ORDER BY (SUM(rx) + SUM(tx)) DESC LIMIT 120",
                            new String[]{String.valueOf(sSec), String.valueOf(eSec)}
                    );
                } else {
                    c = db.rawQuery(
                            "SELECT uid, MAX(app_name), SUM(rx), SUM(tx), MAX(ts_sec)*1000 " +
                                    "FROM sec_app_usage WHERE ts_sec >= ? AND ts_sec <= ? AND category = ? " +
                                    "GROUP BY uid ORDER BY (SUM(rx) + SUM(tx)) DESC LIMIT 120",
                            new String[]{String.valueOf(sSec), String.valueOf(eSec), categoryFilter}
                    );
                }
                while (c.moveToNext()) {
                    list.add(new AppSummary(c.getInt(0), c.getString(1), c.getLong(2), c.getLong(3), c.getLong(4)));
                }
                c.close();
                if (!list.isEmpty()) return list;
            }

            long startMin = startMs / 60000L;
            long endMin = endMs / 60000L;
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
        } catch (Exception e) {
            DebugLog.err("DB", "queryAppTotals okuma hatasi", e);
        }
        return list;
    }

    public synchronized void clearAll() {
        try {
            SQLiteDatabase db = getWritableDatabase();
            db.execSQL("DELETE FROM net_usage");
            db.execSQL("DELETE FROM app_usage");
            db.execSQL("DELETE FROM sec_net_usage");
            db.execSQL("DELETE FROM sec_app_usage");
            DebugLog.add("DB", "Tum veritabani tablolari temizlendi");
        } catch (Exception e) {
            DebugLog.err("DB", "clearAll hatasi", e);
        }
    }
}
