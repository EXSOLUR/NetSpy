package com.netspy.monitor;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.TrafficStats;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.provider.Settings;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MonitorService extends Service {
    public static final String ACTION_START = "com.netspy.START";
    public static final String ACTION_STOP = "com.netspy.STOP";
    public static final String ACTION_TOGGLE_OVERLAY = "com.netspy.TOGGLE_OVERLAY";
    public static final String ACTION_REFRESH_SETTINGS = "com.netspy.REFRESH_SETTINGS";
    public static final String ACTION_TOGGLE_ROOT_INSTANT = "com.netspy.TOGGLE_ROOT_INSTANT";
    public static final String ACTION_SHOW_POPUP_OVERLAY = "com.netspy.SHOW_POPUP_OVERLAY";
    public static final String ACTION_RUN_DIAG = "com.netspy.RUN_DIAG";

    private static final String CHANNEL_ID = "netspy_v4_channel";
    private static final int NOTIF_ID = 4001;

    public static volatile boolean isRunning = false;
    public static volatile boolean overlayEnabled = false;
    public static volatile boolean rootActive = false;
    public static volatile String statusMessage = "Bekleniyor";
    public static volatile String currentNetLabel = "-";
    public static volatile long lastTotalRxSpeed = 0;
    public static volatile long lastTotalTxSpeed = 0;
    public static volatile List<AppTraffic> lastActiveApps = Collections.emptyList();

    public static class AppTraffic {
        public final int uid;
        public final String name;
        public final long rxSpeed;
        public final long txSpeed;
        public final long totalSpeed;
        public final long deltaRx;
        public final long deltaTx;

        public AppTraffic(int uid, String name, long rxSpeed, long txSpeed, long deltaRx, long deltaTx) {
            this.uid = uid;
            this.name = name;
            this.rxSpeed = rxSpeed;
            this.txSpeed = txSpeed;
            this.totalSpeed = rxSpeed + txSpeed;
            this.deltaRx = deltaRx;
            this.deltaTx = deltaTx;
        }
    }

    public static class AppSecondRecord {
        public final long timeMs;
        public final int uid;
        public final String appName;
        public final long rxBytes;
        public final long txBytes;
        public final String netLabel;

        public AppSecondRecord(long timeMs, int uid, String appName, long rxBytes, long txBytes, String netLabel) {
            this.timeMs = timeMs;
            this.uid = uid;
            this.appName = appName;
            this.rxBytes = rxBytes;
            this.txBytes = txBytes;
            this.netLabel = netLabel;
        }
    }

    public static class LastMinApp {
        public final int uid;
        public final String name;
        public final long rx60;
        public final long tx60;
        public final long liveSpeed; // >0 if still active right now

        public LastMinApp(int uid, String name, long rx60, long tx60, long liveSpeed) {
            this.uid = uid;
            this.name = name;
            this.rx60 = rx60;
            this.tx60 = tx60;
            this.liveSpeed = liveSpeed;
        }

        public long total60() {
            return rx60 + tx60;
        }
    }

    // In-memory 60-second ring buffer for ZERO-LAG popup & Saniyelik App tab
    public static final LinkedList<AppSecondRecord> appSecondRing = new LinkedList<>();

    public interface Listener {
        void onLiveUpdate(long totalRx, long totalTx, String netLabel, boolean isRoot, List<AppTraffic> activeApps);
    }

    public static volatile Listener mainListener;

    private final Map<Integer, String> uidNameCache = new ConcurrentHashMap<>();
    private final ExecutorService bgExec = Executors.newSingleThreadExecutor();
    private Map<Integer, RootStatsReader.UidBytes> prevRootStats = null;
    private long prevTotalRx = -1;
    private long prevTotalTx = -1;
    private long prevTimestamp = 0;
    private int tickCounter = 0;

    private Thread workerThread;
    private volatile boolean keepWorking = false;
    private volatile boolean rootModeDirty = false;
    private RootStatsReader reader;

    private Handler mainHandler;
    private NotificationManager notifManager;
    private WindowManager windowManager;

    private TextView overlayView;
    private WindowManager.LayoutParams overlayParams;

    // Zero-lag floating popup overlay
    private View popupOverlayRoot;
    private TextView popupTvSpeed;
    private TextView popupTvNet;
    private TextView popupTvToday;
    private LinearLayout popupLastMinBox;
    private LinearLayout popupTodayAppsBox;
    private long lastTodayBgFetchMs = 0;
    private long cachedTodayTotalBytes = 0;
    private List<TrafficDbHelper.AppSummary> cachedTodayApps = Collections.emptyList();

    @Override
    public void onCreate() {
        super.onCreate();
        mainHandler = new Handler(Looper.getMainLooper());
        notifManager = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        windowManager = (WindowManager) getSystemService(WINDOW_SERVICE);
        createChannel();
        DebugLog.add("SVC", "MonitorService olusturuldu (v4.0)");
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent != null ? intent.getAction() : ACTION_START;

        if (ACTION_STOP.equals(action)) {
            DebugLog.add("SVC", "Servis durduruldu");
            stopMonitoring();
            stopSelf();
            return START_NOT_STICKY;
        }

        if (ACTION_SHOW_POPUP_OVERLAY.equals(action)) {
            if (Settings.canDrawOverlays(this)) {
                mainHandler.post(this::togglePopupOverlay);
            } else {
                Intent fallback = new Intent(this, PopupActivity.class);
                fallback.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(fallback);
            }
            return START_STICKY;
        }

        if (ACTION_RUN_DIAG.equals(action)) {
            bgExec.execute(this::collectDiagnostics);
            return START_STICKY;
        }

        if (ACTION_TOGGLE_OVERLAY.equals(action)) {
            if (overlayEnabled) {
                hideOverlay();
                Prefs.setOverlayEnabled(this, false);
            } else {
                showOverlay();
                Prefs.setOverlayEnabled(this, true);
            }
            if (!isRunning) startMonitoring();
            return START_STICKY;
        }

        if (ACTION_TOGGLE_ROOT_INSTANT.equals(action)) {
            rootModeDirty = true;
            DebugLog.add("SVC", "Root modu anlik degistirildi -> " + Prefs.isRootMode(this));
            if (workerThread != null) workerThread.interrupt();
            return START_STICKY;
        }

        if (ACTION_REFRESH_SETTINGS.equals(action)) {
            applyOverlayStyle();
            if (isRunning) {
                notifManager.notify(NOTIF_ID, buildNotification(
                        "↓ " + FormatUtils.formatSpeed(lastTotalRxSpeed) + "  ↑ " + FormatUtils.formatSpeed(lastTotalTxSpeed),
                        "Ağ: " + currentNetLabel));
            }
            return START_STICKY;
        }

        if (!isRunning) {
            startMonitoring();
            if (Prefs.isOverlayEnabled(this)) showOverlay();
        }
        return START_STICKY;
    }

    private void collectDiagnostics() {
        DebugLog.add("DIAG", "--- TESHIS BASLADI (v4.0) ---");
        NetworkCategory.ActiveState ns = NetworkCategory.detect(this);
        DebugLog.add("DIAG", "Ag: " + ns.displayLabel + " | cats=" + ns.categories
                + " | vpn=" + ns.hasVpn + " wifi=" + ns.hasWifi + " mob=" + ns.hasMobile);
        DebugLog.add("DIAG", "RootPref=" + Prefs.isRootMode(this) + " rootActive=" + rootActive
                + " intervalMs=" + Prefs.getIntervalMs(this)
                + " usagePerm=" + UsageStatsHelper.hasUsagePermission(this)
                + " overlayPerm=" + Settings.canDrawOverlays(this));
        DebugLog.add("DIAG", "eBPF: mAppUidStatsMap=" + RootStatsReader.lastAppMapCount
                + " mStatsMapA/B=" + RootStatsReader.lastStatsABCount
                + " okuma=" + RootStatsReader.lastReadDurationMs + "ms");

        RootStatsReader diagReader = new RootStatsReader();
        String raw = diagReader.runRawDiagnostic();
        diagReader.close();
        for (String line : raw.split("\n")) {
            if (!line.trim().isEmpty()) DebugLog.add("RAW", line.trim());
        }
        DebugLog.add("DIAG", "--- TESHIS BITTI ---");
    }

    private void startMonitoring() {
        isRunning = true;
        Notification notif = buildNotification("NetSpy başlatılıyor...", "Ağ sayaçları hazırlanıyor");
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } else {
            startForeground(NOTIF_ID, notif);
        }
        keepWorking = true;
        rootModeDirty = true;
        prevRootStats = null;
        prevTotalRx = -1;
        prevTotalTx = -1;
        prevTimestamp = 0;
        tickCounter = 0;
        workerThread = new Thread(this::monitorLoop, "NetSpyWorkerV4");
        workerThread.start();
    }

    private void stopMonitoring() {
        keepWorking = false;
        isRunning = false;
        rootActive = false;
        if (reader != null) {
            reader.close();
            reader = null;
        }
        if (workerThread != null) {
            workerThread.interrupt();
            workerThread = null;
        }
        hideOverlay();
        hidePopupOverlay();
        stopForeground(STOP_FOREGROUND_REMOVE);
    }

    private void applyRootModeIfDirty() {
        if (!rootModeDirty) return;
        rootModeDirty = false;
        boolean wantRoot = Prefs.isRootMode(this);
        if (wantRoot) {
            if (reader == null) {
                reader = new RootStatsReader();
                if (reader.open()) {
                    rootActive = true;
                    prevRootStats = null;
                    statusMessage = "Root Modu Aktif (eBPF)";
                } else {
                    reader.close();
                    reader = null;
                    rootActive = false;
                    statusMessage = "Root'suz Mod (İzin alınamadı)";
                }
            }
        } else {
            if (reader != null) {
                reader.close();
                reader = null;
            }
            rootActive = false;
            prevRootStats = null;
            statusMessage = "Root'suz Mod";
        }
        DebugLog.add("LOOP", "Aktif mod: " + statusMessage);
    }

    private void monitorLoop() {
        TrafficDbHelper db = TrafficDbHelper.get(this);

        while (keepWorking) {
            applyRootModeIfDirty();

            long now = System.currentTimeMillis();
            NetworkCategory.ActiveState netState = NetworkCategory.detect(this);
            currentNetLabel = netState.displayLabel;

            long totalRxSpeed = 0;
            long totalTxSpeed = 0;
            long deltaTotalRx = 0;
            long deltaTotalTx = 0;
            List<AppTraffic> activeApps = new ArrayList<>();

            long sysRx = TrafficStats.getTotalRxBytes();
            long sysTx = TrafficStats.getTotalTxBytes();
            double dtSec = prevTimestamp > 0 ? Math.max(0.25, (now - prevTimestamp) / 1000.0) : 1.0;

            if (prevTotalRx >= 0 && sysRx >= prevTotalRx && sysTx >= prevTotalTx) {
                deltaTotalRx = sysRx - prevTotalRx;
                deltaTotalTx = sysTx - prevTotalTx;
                totalRxSpeed = Math.round(deltaTotalRx / dtSec);
                totalTxSpeed = Math.round(deltaTotalTx / dtSec);
            }
            prevTotalRx = sysRx;
            prevTotalTx = sysTx;

            if (rootActive && reader != null) {
                Map<Integer, RootStatsReader.UidBytes> current = reader.readStats();
                if (current != null && prevRootStats != null && prevTimestamp > 0) {
                    long sumAppRx = 0;
                    long sumAppTx = 0;
                    for (Map.Entry<Integer, RootStatsReader.UidBytes> entry : current.entrySet()) {
                        int uid = entry.getKey();
                        RootStatsReader.UidBytes cur = entry.getValue();
                        RootStatsReader.UidBytes old = prevRootStats.get(uid);
                        if (old == null) continue;

                        long dRx = Math.max(0, cur.rx - old.rx);
                        long dTx = Math.max(0, cur.tx - old.tx);
                        if (dRx > 0 || dTx > 0) {
                            sumAppRx += dRx;
                            sumAppTx += dTx;
                            long rxS = Math.round(dRx / dtSec);
                            long txS = Math.round(dTx / dtSec);
                            String name = resolveUidName(uid);
                            activeApps.add(new AppTraffic(uid, name, rxS, txS, dRx, dTx));
                        }
                    }

                    Collections.sort(activeApps, new Comparator<AppTraffic>() {
                        @Override
                        public int compare(AppTraffic a, AppTraffic b) {
                            return Long.compare(b.totalSpeed, a.totalSpeed);
                        }
                    });

                    if (deltaTotalRx == 0 && deltaTotalTx == 0 && (sumAppRx > 0 || sumAppTx > 0)) {
                        deltaTotalRx = sumAppRx;
                        deltaTotalTx = sumAppTx;
                        totalRxSpeed = Math.round(sumAppRx / dtSec);
                        totalTxSpeed = Math.round(sumAppTx / dtSec);
                    }

                    tickCounter++;
                    if (tickCounter == 2 || tickCounter % 20 == 0) {
                        String topInfo = activeApps.isEmpty() ? "yok"
                                : activeApps.get(0).name + "(" + FormatUtils.formatSpeed(activeApps.get(0).totalSpeed) + ")";
                        DebugLog.add("TICK", "Ag=" + netState.displayLabel
                                + " Top=" + topInfo
                                + " Aktif=" + activeApps.size()
                                + " Sys=" + FormatUtils.formatSpeed(totalRxSpeed + totalTxSpeed)
                                + " eBPF=" + RootStatsReader.lastAppMapCount + "/" + RootStatsReader.lastStatsABCount
                                + " (" + RootStatsReader.lastReadDurationMs + "ms)");
                    }
                }
                if (current != null) prevRootStats = current;
            }

            if (prevTimestamp > 0) {
                if (deltaTotalRx > 0 || deltaTotalTx > 0) {
                    db.recordNetwork(now, netState.categories, deltaTotalRx, deltaTotalTx);
                }
                if (!activeApps.isEmpty()) {
                    db.recordApps(now, netState.categories, activeApps);
                }

                // Update 60-second in-memory app ring
                synchronized (appSecondRing) {
                    if (!activeApps.isEmpty()) {
                        for (AppTraffic a : activeApps) {
                            appSecondRing.addFirst(new AppSecondRecord(now, a.uid, a.name, a.deltaRx, a.deltaTx, netState.displayLabel));
                        }
                    } else if (deltaTotalRx > 0 || deltaTotalTx > 0) {
                        appSecondRing.addFirst(new AppSecondRecord(now, -1, "Toplam (" + netState.displayLabel + ")", deltaTotalRx, deltaTotalTx, netState.displayLabel));
                    }
                    long cutoff = now - 60_000L;
                    Iterator<AppSecondRecord> it = appSecondRing.iterator();
                    while (it.hasNext()) {
                        if (it.next().timeMs < cutoff) it.remove();
                    }
                    while (appSecondRing.size() > 300) appSecondRing.removeLast();
                }

                lastTotalRxSpeed = totalRxSpeed;
                lastTotalTxSpeed = totalTxSpeed;
                lastActiveApps = activeApps;

                final long fRx = totalRxSpeed;
                final long fTx = totalTxSpeed;
                final String fNet = netState.displayLabel;
                final boolean fRoot = rootActive;
                final List<AppTraffic> fApps = activeApps;

                mainHandler.post(() -> updateNotificationAndListeners(fRx, fTx, fNet, fRoot, fApps));
            }

            prevTimestamp = now;

            int sleepMs = Prefs.getIntervalMs(this);
            try {
                Thread.sleep(sleepMs);
            } catch (InterruptedException e) {
                if (!keepWorking) break;
                // Otherwise woken up by instant root toggle -> loop immediately
            }
        }
    }

    public static List<LastMinApp> computeLastMinuteApps() {
        Map<Integer, long[]> sumMap = new HashMap<>();
        Map<Integer, String> nameMap = new HashMap<>();
        long cutoff = System.currentTimeMillis() - 60_000L;

        synchronized (appSecondRing) {
            for (AppSecondRecord r : appSecondRing) {
                if (r.timeMs < cutoff || r.uid < 0) continue;
                long[] cur = sumMap.get(r.uid);
                if (cur == null) {
                    cur = new long[]{0L, 0L};
                    sumMap.put(r.uid, cur);
                }
                cur[0] += r.rxBytes;
                cur[1] += r.txBytes;
                nameMap.put(r.uid, r.appName);
            }
        }

        Map<Integer, Long> liveSpeedMap = new HashMap<>();
        for (AppTraffic a : lastActiveApps) {
            liveSpeedMap.put(a.uid, a.totalSpeed);
            if (!sumMap.containsKey(a.uid)) {
                sumMap.put(a.uid, new long[]{a.deltaRx, a.deltaTx});
                nameMap.put(a.uid, a.name);
            }
        }

        List<LastMinApp> list = new ArrayList<>();
        for (Map.Entry<Integer, long[]> e : sumMap.entrySet()) {
            int uid = e.getKey();
            long live = liveSpeedMap.containsKey(uid) ? liveSpeedMap.get(uid) : 0L;
            list.add(new LastMinApp(uid, nameMap.get(uid), e.getValue()[0], e.getValue()[1], live));
        }

        Collections.sort(list, new Comparator<LastMinApp>() {
            @Override
            public int compare(LastMinApp a, LastMinApp b) {
                // Active right now goes first, then by 60s total bytes
                boolean aLive = a.liveSpeed > 0;
                boolean bLive = b.liveSpeed > 0;
                if (aLive != bLive) return aLive ? -1 : 1;
                return Long.compare(b.total60(), a.total60());
            }
        });
        return list;
    }

    private void updateNotificationAndListeners(long rx, long tx, String netLabel, boolean isRoot, List<AppTraffic> activeApps) {
        String topApp = activeApps.isEmpty() ? netLabel : activeApps.get(0).name;
        String title = "↓ " + FormatUtils.formatSpeed(rx) + "  ↑ " + FormatUtils.formatSpeed(tx) + "  |  " + topApp;

        StringBuilder body = new StringBuilder();
        body.append("Ağ: ").append(netLabel);
        if (!activeApps.isEmpty()) {
            body.append("  •  ");
            int count = Math.min(3, activeApps.size());
            for (int i = 0; i < count; i++) {
                AppTraffic a = activeApps.get(i);
                if (i > 0) body.append(", ");
                body.append(a.name).append(" (↓").append(FormatUtils.formatSpeed(a.rxSpeed)).append(")");
            }
        } else if (!isRoot) {
            body.append("  •  Root'suz Mod");
        }

        notifManager.notify(NOTIF_ID, buildNotification(title, body.toString()));

        if (overlayEnabled && overlayView != null) {
            String txt = "↓ " + FormatUtils.formatSpeed(rx) + "  ↑ " + FormatUtils.formatSpeed(tx);
            if (!activeApps.isEmpty() && activeApps.get(0).totalSpeed >= 512) {
                txt += "\n" + activeApps.get(0).name;
            }
            overlayView.setText(txt);
        }

        if (popupOverlayRoot != null) {
            renderPopupFast();
            refreshTodayCacheAsyncIfNeeded();
        }

        if (mainListener != null) {
            mainListener.onLiveUpdate(rx, tx, netLabel, isRoot, activeApps);
        }
    }

    // --- ZERO-LAG NOTIFICATION POPUP OVERLAY ---
    private void togglePopupOverlay() {
        if (popupOverlayRoot != null) {
            hidePopupOverlay();
            return;
        }
        showPopupOverlay();
    }

    private void showPopupOverlay() {
        if (!Settings.canDrawOverlays(this) || popupOverlayRoot != null) return;

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(30, 24, 30, 22);

        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xF5111622);
        bg.setCornerRadius(28f);
        bg.setStroke(2, 0xFF38BDF8);
        card.setBackground(bg);

        // Top row: Title + Close X
        LinearLayout topRow = new LinearLayout(this);
        topRow.setOrientation(LinearLayout.HORIZONTAL);
        topRow.setGravity(Gravity.CENTER_VERTICAL);

        TextView header = new TextView(this);
        header.setText("NetSpy — Canlı Özet");
        header.setTextColor(Color.parseColor("#94A3B8"));
        header.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        header.setTypeface(null, Typeface.BOLD);
        topRow.addView(header, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        TextView btnX = new TextView(this);
        btnX.setText("✕");
        btnX.setTextColor(Color.parseColor("#94A3B8"));
        btnX.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        btnX.setPadding(16, 4, 8, 4);
        btnX.setOnClickListener(v -> hidePopupOverlay());
        topRow.addView(btnX);
        card.addView(topRow);

        popupTvSpeed = new TextView(this);
        popupTvSpeed.setTextColor(Color.parseColor("#4ADE80"));
        popupTvSpeed.setTextSize(TypedValue.COMPLEX_UNIT_SP, 19);
        popupTvSpeed.setTypeface(null, Typeface.BOLD);
        popupTvSpeed.setPadding(0, 4, 0, 2);
        card.addView(popupTvSpeed);

        popupTvNet = new TextView(this);
        popupTvNet.setTextColor(Color.parseColor("#38BDF8"));
        popupTvNet.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        card.addView(popupTvNet);

        popupTvToday = new TextView(this);
        popupTvToday.setTextColor(Color.parseColor("#E2E8F0"));
        popupTvToday.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        popupTvToday.setPadding(0, 4, 0, 10);
        card.addView(popupTvToday);

        ScrollView sc = new ScrollView(this);
        LinearLayout inner = new LinearLayout(this);
        inner.setOrientation(LinearLayout.VERTICAL);

        TextView t1 = new TextView(this);
        t1.setText("SON 1 DAKİKA & ŞU AN AKTİF (ROOT eBPF)");
        t1.setTextColor(Color.parseColor("#4ADE80"));
        t1.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        t1.setTypeface(null, Typeface.BOLD);
        t1.setPadding(0, 4, 0, 6);
        inner.addView(t1);

        popupLastMinBox = new LinearLayout(this);
        popupLastMinBox.setOrientation(LinearLayout.VERTICAL);
        inner.addView(popupLastMinBox);

        TextView t2 = new TextView(this);
        t2.setText("BUGÜN EN ÇOK HARCAYANLAR (ORAN & DK ORT.)");
        t2.setTextColor(Color.parseColor("#94A3B8"));
        t2.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        t2.setTypeface(null, Typeface.BOLD);
        t2.setPadding(0, 14, 0, 6);
        inner.addView(t2);

        popupTodayAppsBox = new LinearLayout(this);
        popupTodayAppsBox.setOrientation(LinearLayout.VERTICAL);
        inner.addView(popupTodayAppsBox);

        sc.addView(inner);
        int maxH = (int) (getResources().getDisplayMetrics().heightPixels * 0.42);
        card.addView(sc, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, maxH));

        LinearLayout btnRow = new LinearLayout(this);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        btnRow.setPadding(0, 14, 0, 0);

        Button btnFull = makeOverlayBtn("Tam Uygulama", "#2563EB");
        btnFull.setOnClickListener(v -> {
            hidePopupOverlay();
            Intent i = new Intent(this, MainActivity.class);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            startActivity(i);
        });

        Button btnClose = makeOverlayBtn("Kapat", "#334155");
        btnClose.setOnClickListener(v -> hidePopupOverlay());

        LinearLayout.LayoutParams lp1 = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        lp1.setMargins(0, 0, 10, 0);
        LinearLayout.LayoutParams lp2 = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        btnRow.addView(btnFull, lp1);
        btnRow.addView(btnClose, lp2);
        card.addView(btnRow);

        int widthPx = (int) (getResources().getDisplayMetrics().widthPixels * 0.90);
        WindowManager.LayoutParams params = new WindowManager.LayoutParams(
                widthPx,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH,
                PixelFormat.TRANSLUCENT
        );
        params.gravity = Gravity.CENTER;

        card.setOnTouchListener((v, event) -> {
            if (event.getAction() == MotionEvent.ACTION_OUTSIDE) {
                hidePopupOverlay();
                return true;
            }
            return false;
        });

        popupOverlayRoot = card;
        windowManager.addView(popupOverlayRoot, params);

        // Instant in-memory render (0ms, zero UI lock!)
        renderPopupFast();
        // Async DB/System refresh in background
        lastTodayBgFetchMs = 0;
        refreshTodayCacheAsyncIfNeeded();
    }

    private void renderPopupFast() {
        if (popupOverlayRoot == null) return;
        popupTvSpeed.setText("↓ " + FormatUtils.formatSpeed(lastTotalRxSpeed) + "   ↑ " + FormatUtils.formatSpeed(lastTotalTxSpeed));
        popupTvNet.setText("Aktif Ağ: " + currentNetLabel + (rootActive ? "  •  Root eBPF" : "  •  Root'suz"));

        long minsToday = getElapsedMinutesToday();
        long avgPerMin = cachedTodayTotalBytes / minsToday;
        popupTvToday.setText("Bugün Toplam: " + FormatUtils.formatBytes(cachedTodayTotalBytes)
                + "  (Ort. " + FormatUtils.formatPerMin(avgPerMin) + ")");

        // 1. Last 1 minute & currently active apps (instant from memory)
        popupLastMinBox.removeAllViews();
        if (!rootActive) {
            TextView tv = new TextView(this);
            tv.setText("Anlık uygulama takibi için Ayarlar'dan Root Modunu aç.");
            tv.setTextColor(Color.parseColor("#94A3B8"));
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
            popupLastMinBox.addView(tv);
        } else {
            List<LastMinApp> lastMin = computeLastMinuteApps();
            if (lastMin.isEmpty()) {
                TextView tv = new TextView(this);
                tv.setText("Son 1 dakikada aktif uygulama yok");
                tv.setTextColor(Color.parseColor("#64748B"));
                tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
                popupLastMinBox.addView(tv);
            } else {
                int max = Math.min(8, lastMin.size());
                for (int i = 0; i < max; i++) {
                    LastMinApp a = lastMin.get(i);
                    LinearLayout row = new LinearLayout(this);
                    row.setOrientation(LinearLayout.HORIZONTAL);
                    row.setPadding(0, 5, 0, 5);

                    TextView l = new TextView(this);
                    String nameTxt = a.liveSpeed > 0 ? ("● " + a.name) : a.name;
                    l.setText(nameTxt);
                    l.setTextColor(a.liveSpeed > 0 ? Color.parseColor("#4ADE80") : Color.WHITE);
                    l.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
                    row.addView(l, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

                    TextView r = new TextView(this);
                    String rightTxt = FormatUtils.formatBytes(a.total60()) + "/dk";
                    if (a.liveSpeed > 0) {
                        rightTxt = FormatUtils.formatSpeed(a.liveSpeed) + "  (" + rightTxt + ")";
                    }
                    r.setText(rightTxt);
                    r.setTextColor(a.liveSpeed > 0 ? Color.parseColor("#4ADE80") : Color.parseColor("#60A5FA"));
                    r.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
                    row.addView(r);
                    popupLastMinBox.addView(row);
                }
            }
        }

        // 2. Today's top apps with proportion bar + per-minute average
        popupTodayAppsBox.removeAllViews();
        if (cachedTodayApps.isEmpty()) {
            TextView tv = new TextView(this);
            tv.setText("Bugünkü veriler yükleniyor...");
            tv.setTextColor(Color.parseColor("#64748B"));
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
            popupTodayAppsBox.addView(tv);
        } else {
            long denom = Math.max(1L, cachedTodayTotalBytes);
            long maxAppBytes = Math.max(1L, cachedTodayApps.get(0).total());
            int max = Math.min(5, cachedTodayApps.size());
            for (int i = 0; i < max; i++) {
                TrafficDbHelper.AppSummary a = cachedTodayApps.get(i);
                int pct = (int) Math.min(100, Math.round(a.total() * 100.0 / denom));
                long appPerMin = a.total() / minsToday;

                LinearLayout item = new LinearLayout(this);
                item.setOrientation(LinearLayout.VERTICAL);
                item.setPadding(0, 4, 0, 6);

                LinearLayout top = new LinearLayout(this);
                top.setOrientation(LinearLayout.HORIZONTAL);
                TextView l = new TextView(this);
                l.setText(a.appName + "  (%" + pct + ")");
                l.setTextColor(Color.WHITE);
                l.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
                top.addView(l, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

                TextView r = new TextView(this);
                r.setText(FormatUtils.formatBytes(a.total()) + " • " + FormatUtils.formatPerMin(appPerMin));
                r.setTextColor(Color.parseColor("#93C5FD"));
                r.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
                top.addView(r);
                item.addView(top);

                // Proportional bar
                LinearLayout barBg = new LinearLayout(this);
                barBg.setBackgroundColor(Color.parseColor("#1E293B"));
                LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 6);
                blp.topMargin = 4;
                barBg.setLayoutParams(blp);

                View barFill = new View(this);
                barFill.setBackgroundColor(Color.parseColor("#38BDF8"));
                float weight = Math.max(0.03f, (float) a.total() / (float) maxAppBytes);
                barBg.addView(barFill, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, weight));
                View barEmpty = new View(this);
                barBg.addView(barEmpty, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, Math.max(0f, 1f - weight)));

                item.addView(barBg);
                popupTodayAppsBox.addView(item);
            }
        }
    }

    private void refreshTodayCacheAsyncIfNeeded() {
        long now = System.currentTimeMillis();
        if (now - lastTodayBgFetchMs < 4000) return;
        lastTodayBgFetchMs = now;

        bgExec.execute(() -> {
            Calendar cal = Calendar.getInstance();
            cal.set(Calendar.HOUR_OF_DAY, 0);
            cal.set(Calendar.MINUTE, 0);
            cal.set(Calendar.SECOND, 0);
            long startToday = cal.getTimeInMillis();

            TrafficDbHelper db = TrafficDbHelper.get(MonitorService.this);
            long dbTot = db.queryDeviceTotal(startToday, now, false).total();
            long sysTot = UsageStatsHelper.querySystemDeviceTotal(MonitorService.this, startToday, now, "ALL").total();
            long tot = Math.max(dbTot, sysTot);

            List<TrafficDbHelper.AppSummary> merged = mergeAppSummaries(
                    db.queryAppTotals(startToday, now, "ALL", false),
                    UsageStatsHelper.querySystemAppUsage(MonitorService.this, startToday, now, "ALL")
            );

            cachedTodayTotalBytes = tot;
            cachedTodayApps = merged;
            mainHandler.post(this::renderPopupFast);
        });
    }

    private long getElapsedMinutesToday() {
        Calendar cal = Calendar.getInstance();
        long mins = cal.get(Calendar.HOUR_OF_DAY) * 60L + cal.get(Calendar.MINUTE);
        return Math.max(1L, mins);
    }

    private Button makeOverlayBtn(String text, String hex) {
        Button b = new Button(this);
        b.setText(text);
        b.setTextColor(Color.WHITE);
        b.setAllCaps(false);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(Color.parseColor(hex));
        gd.setCornerRadius(14f);
        b.setBackground(gd);
        return b;
    }

    private void hidePopupOverlay() {
        if (popupOverlayRoot != null) {
            try { windowManager.removeView(popupOverlayRoot); } catch (Exception ignored) {}
            popupOverlayRoot = null;
        }
    }

    public static List<TrafficDbHelper.AppSummary> mergeAppSummaries(
            List<TrafficDbHelper.AppSummary> dbList,
            List<TrafficDbHelper.AppSummary> sysList) {
        Map<Integer, TrafficDbHelper.AppSummary> map = new HashMap<>();
        if (sysList != null) {
            for (TrafficDbHelper.AppSummary s : sysList) map.put(s.uid, s);
        }
        if (dbList != null) {
            for (TrafficDbHelper.AppSummary d : dbList) {
                TrafficDbHelper.AppSummary ex = map.get(d.uid);
                if (ex == null) {
                    map.put(d.uid, d);
                } else {
                    map.put(d.uid, new TrafficDbHelper.AppSummary(
                            d.uid, d.appName,
                            Math.max(ex.rx, d.rx),
                            Math.max(ex.tx, d.tx),
                            Math.max(ex.lastSeen, d.lastSeen)
                    ));
                }
            }
        }
        List<TrafficDbHelper.AppSummary> merged = new ArrayList<>(map.values());
        Collections.sort(merged, new Comparator<TrafficDbHelper.AppSummary>() {
            @Override
            public int compare(TrafficDbHelper.AppSummary a, TrafficDbHelper.AppSummary b) {
                return Long.compare(b.total(), a.total());
            }
        });
        return merged;
    }

    private String resolveUidName(int uid) {
        String cached = uidNameCache.get(uid);
        if (cached != null) return cached;
        String name = UsageStatsHelper.resolveName(this, uid);
        uidNameCache.put(uid, name);
        return name;
    }

    private void showOverlay() {
        if (!Settings.canDrawOverlays(this) || overlayView != null) return;

        overlayView = new TextView(this);
        overlayView.setTextColor(Color.WHITE);
        overlayView.setPadding(18, 10, 18, 10);
        overlayView.setText("↓ 0 B/s  ↑ 0 B/s");
        applyOverlayStyle();

        overlayParams = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                PixelFormat.TRANSLUCENT
        );
        overlayParams.gravity = Gravity.TOP | Gravity.START;
        overlayParams.x = 40;
        overlayParams.y = 140;

        overlayView.setOnTouchListener(new View.OnTouchListener() {
            private int initX, initY;
            private float touchX, touchY;
            private long lastTapTime = 0;

            @Override
            public boolean onTouch(View v, MotionEvent event) {
                switch (event.getAction()) {
                    case MotionEvent.ACTION_DOWN:
                        initX = overlayParams.x;
                        initY = overlayParams.y;
                        touchX = event.getRawX();
                        touchY = event.getRawY();
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        overlayParams.x = initX + (int) (event.getRawX() - touchX);
                        overlayParams.y = initY + (int) (event.getRawY() - touchY);
                        windowManager.updateViewLayout(overlayView, overlayParams);
                        return true;
                    case MotionEvent.ACTION_UP:
                        float dx = Math.abs(event.getRawX() - touchX);
                        float dy = Math.abs(event.getRawY() - touchY);
                        if (dx < 15 && dy < 15) {
                            long now = System.currentTimeMillis();
                            if (now - lastTapTime <= 350) {
                                lastTapTime = 0;
                                Intent open = new Intent(MonitorService.this, MainActivity.class);
                                open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
                                startActivity(open);
                            } else {
                                lastTapTime = now;
                            }
                        }
                        return true;
                }
                return false;
            }
        });

        windowManager.addView(overlayView, overlayParams);
        overlayEnabled = true;
    }

    private void applyOverlayStyle() {
        if (overlayView == null) return;
        int sp = Prefs.getOverlayTextSp(this);
        int alpha = Prefs.getOverlayAlpha255(this);
        overlayView.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);

        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.argb(alpha, 15, 20, 30));
        bg.setCornerRadius(20f);
        bg.setStroke(2, 0x8838BDF8);
        overlayView.setBackground(bg);
    }

    private void hideOverlay() {
        if (overlayView != null) {
            try { windowManager.removeView(overlayView); } catch (Exception ignored) {}
            overlayView = null;
        }
        overlayEnabled = false;
    }

    private void createChannel() {
        NotificationChannel channel = new NotificationChannel(
                CHANNEL_ID,
                "NetSpy Canlı İzleyici",
                NotificationManager.IMPORTANCE_LOW
        );
        channel.setShowBadge(false);
        channel.setSound(null, null);
        notifManager.createNotificationChannel(channel);
    }

    private Notification buildNotification(String title, String content) {
        PendingIntent pi;
        if (Prefs.isNotifOpensPopup(this) && Settings.canDrawOverlays(this)) {
            Intent svcIntent = new Intent(this, MonitorService.class);
            svcIntent.setAction(ACTION_SHOW_POPUP_OVERLAY);
            pi = PendingIntent.getService(this, 10, svcIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        } else {
            Class<?> target = Prefs.isNotifOpensPopup(this) ? PopupActivity.class : MainActivity.class;
            Intent openIntent = new Intent(this, target);
            openIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            pi = PendingIntent.getActivity(this, 0, openIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        }

        return new Notification.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_speed)
                .setContentTitle(title)
                .setContentText(content)
                .setStyle(new Notification.BigTextStyle().bigText(content))
                .setContentIntent(pi)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .build();
    }

    @Override
    public void onDestroy() {
        stopMonitoring();
        bgExec.shutdownNow();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
