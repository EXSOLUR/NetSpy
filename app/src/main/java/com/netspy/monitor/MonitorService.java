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
import android.text.TextUtils;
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

    private static final String CHANNEL_ID = "netspy_v5_channel";
    private static final int NOTIF_ID = 5001;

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
        public final long liveSpeed;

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
    private String lastLoggedNetLabel = "";

    private Thread workerThread;
    private volatile boolean keepWorking = false;
    private volatile boolean rootModeDirty = false;
    private RootStatsReader reader;

    private Handler mainHandler;
    private NotificationManager notifManager;
    private WindowManager windowManager;

    // Small speed overlay + drag lock
    private TextView overlayView;
    private WindowManager.LayoutParams overlayParams;
    private volatile boolean isOverlayDragging = false;

    // Side-by-side compact floating popup overlay
    private View popupOverlayRoot;
    private TextView popupTvSpeed;
    private TextView popupTvMeta;
    private LinearLayout popupLeftColBox;
    private LinearLayout popupRightColBox;
    private long lastTodayBgFetchMs = 0;
    private long cachedTodayTotalBytes = 0;
    private List<TrafficDbHelper.AppSummary> cachedTodayApps = Collections.emptyList();

    @Override
    public void onCreate() {
        super.onCreate();
        DebugLog.installCrashHandler();
        mainHandler = new Handler(Looper.getMainLooper());
        notifManager = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        windowManager = (WindowManager) getSystemService(WINDOW_SERVICE);
        createChannel();
        DebugLog.add("SVC", "MonitorService olusturuldu (v5.0)");
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent != null ? intent.getAction() : ACTION_START;

        if (ACTION_STOP.equals(action)) {
            DebugLog.add("SVC", "Kullanici servisi durdurdu");
            stopMonitoring();
            stopSelf();
            return START_NOT_STICKY;
        }

        if (ACTION_SHOW_POPUP_OVERLAY.equals(action)) {
            DebugLog.add("NOTIF", "Bildirime dokunuldu -> popup tetiklendi (root=" + rootActive + ")");
            if (rootActive || Prefs.isRootMode(this)) {
                // Immediately collapse notification shade so user doesn't get stuck!
                RootStatsReader.collapseStatusBarAsync();
            }
            if (Settings.canDrawOverlays(this)) {
                mainHandler.post(this::togglePopupOverlay);
            } else {
                DebugLog.warn("PERM", "Overlay izni yok, PopupActivity fallback aciliyor");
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
                DebugLog.add("OVERLAY", "Ekran ustu gosterge kapatildi");
            } else {
                showOverlay();
                Prefs.setOverlayEnabled(this, true);
                DebugLog.add("OVERLAY", "Ekran ustu gosterge acildi");
            }
            if (!isRunning) startMonitoring();
            return START_STICKY;
        }

        if (ACTION_TOGGLE_ROOT_INSTANT.equals(action)) {
            rootModeDirty = true;
            DebugLog.add("SET", "Root modu anlik degistirildi -> " + Prefs.isRootMode(this));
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
        DebugLog.add("DIAG", "--- MANUEL TESHIS (v5.0) ---");
        NetworkCategory.ActiveState ns = NetworkCategory.detect(this);
        DebugLog.add("DIAG", "Ag=" + ns.displayLabel + " cats=" + ns.categories
                + " | RootPref=" + Prefs.isRootMode(this) + " rootActive=" + rootActive
                + " | UsagePerm=" + UsageStatsHelper.hasUsagePermission(this)
                + " OverlayPerm=" + Settings.canDrawOverlays(this));
        DebugLog.add("DIAG", "eBPF: mAppUidStatsMap=" + RootStatsReader.lastAppMapCount
                + " mStatsMapA/B=" + RootStatsReader.lastStatsABCount
                + " sonOkuma=" + RootStatsReader.lastReadDurationMs + "ms");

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
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
            } else {
                startForeground(NOTIF_ID, notif);
            }
        } catch (Exception e) {
            DebugLog.err("SVC", "startForeground hatasi", e);
        }
        keepWorking = true;
        rootModeDirty = true;
        prevRootStats = null;
        prevTotalRx = -1;
        prevTotalTx = -1;
        prevTimestamp = 0;
        workerThread = new Thread(this::monitorLoop, "NetSpyWorkerV5");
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
                    DebugLog.warn("ROOT", "Root izni alinamadi, Root'suz moda dusuldu");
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
        DebugLog.add("SVC", "Calisma modu guncellendi: " + statusMessage);
    }

    private void monitorLoop() {
        TrafficDbHelper db = TrafficDbHelper.get(this);

        while (keepWorking) {
            applyRootModeIfDirty();

            long now = System.currentTimeMillis();
            NetworkCategory.ActiveState netState = NetworkCategory.detect(this);
            currentNetLabel = netState.displayLabel;
            if (!currentNetLabel.equals(lastLoggedNetLabel)) {
                lastLoggedNetLabel = currentNetLabel;
                DebugLog.add("NET", "Aktif ag degisti -> " + currentNetLabel + " " + netState.categories);
            }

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
                if (cur == null) { cur = new long[]{0L, 0L}; sumMap.put(r.uid, cur); }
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

        // Skip text layout mutation while user is dragging the overlay -> silky smooth drag!
        if (overlayEnabled && overlayView != null && !isOverlayDragging) {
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

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    // --- COMPACT SIDE-BY-SIDE POPUP OVERLAY (Closes ONLY on X, Fixed Height, Zero Gap!) ---
    private void togglePopupOverlay() {
        if (popupOverlayRoot != null) {
            hidePopupOverlay();
            return;
        }
        showPopupOverlay();
    }

    private void showPopupOverlay() {
        if (!Settings.canDrawOverlays(this) || popupOverlayRoot != null) return;
        long t0 = System.currentTimeMillis();

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(14), dp(12), dp(14), dp(12));

        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xF5111622);
        bg.setCornerRadius(dp(18));
        bg.setStroke(dp(1), 0xFF38BDF8);
        card.setBackground(bg);

        // Header Row: Speed + X close button
        LinearLayout topRow = new LinearLayout(this);
        topRow.setOrientation(LinearLayout.HORIZONTAL);
        topRow.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout titleCol = new LinearLayout(this);
        titleCol.setOrientation(LinearLayout.VERTICAL);

        popupTvSpeed = new TextView(this);
        popupTvSpeed.setTextColor(Color.parseColor("#4ADE80"));
        popupTvSpeed.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        popupTvSpeed.setTypeface(null, Typeface.BOLD);
        titleCol.addView(popupTvSpeed);

        popupTvMeta = new TextView(this);
        popupTvMeta.setTextColor(Color.parseColor("#94A3B8"));
        popupTvMeta.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        titleCol.addView(popupTvMeta);

        topRow.addView(titleCol, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        TextView btnX = new TextView(this);
        btnX.setText("✕");
        btnX.setTextColor(Color.WHITE);
        btnX.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        btnX.setGravity(Gravity.CENTER);
        GradientDrawable xBg = new GradientDrawable();
        xBg.setColor(Color.parseColor("#334155"));
        xBg.setCornerRadius(dp(16));
        btnX.setBackground(xBg);
        btnX.setOnClickListener(v -> {
            DebugLog.add("POPUP", "Popup X butonuyla kapatildi");
            hidePopupOverlay();
        });
        topRow.addView(btnX, new LinearLayout.LayoutParams(dp(32), dp(32)));
        card.addView(topRow);

        // Divider
        View hDiv = new View(this);
        hDiv.setBackgroundColor(Color.parseColor("#243044"));
        LinearLayout.LayoutParams divLp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1));
        divLp.topMargin = dp(8);
        divLp.bottomMargin = dp(8);
        card.addView(hDiv, divLp);

        // Side-by-Side 2-Column Body (Fixed balanced height -> never jumps/resizes, zero wasted space!)
        LinearLayout colsRow = new LinearLayout(this);
        colsRow.setOrientation(LinearLayout.HORIZONTAL);

        // Left Column: Son 1 Dakika / Anlık (Root)
        LinearLayout leftWrap = new LinearLayout(this);
        leftWrap.setOrientation(LinearLayout.VERTICAL);
        TextView lblLeft = new TextView(this);
        lblLeft.setText("ANLIK / SON 1 DK");
        lblLeft.setTextColor(Color.parseColor("#4ADE80"));
        lblLeft.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        lblLeft.setTypeface(null, Typeface.BOLD);
        lblLeft.setPadding(0, 0, 0, dp(4));
        leftWrap.addView(lblLeft);

        ScrollView leftScroll = new ScrollView(this);
        leftScroll.setVerticalScrollBarEnabled(false);
        popupLeftColBox = new LinearLayout(this);
        popupLeftColBox.setOrientation(LinearLayout.VERTICAL);
        leftScroll.addView(popupLeftColBox);
        leftWrap.addView(leftScroll, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.MATCH_PARENT));

        // Vertical Divider
        View vDiv = new View(this);
        vDiv.setBackgroundColor(Color.parseColor("#243044"));
        LinearLayout.LayoutParams vDivLp = new LinearLayout.LayoutParams(dp(1), LinearLayout.LayoutParams.MATCH_PARENT);
        vDivLp.leftMargin = dp(8);
        vDivLp.rightMargin = dp(8);

        // Right Column: Bugün En Çok Harcayanlar (% + GB, NO /dk!)
        LinearLayout rightWrap = new LinearLayout(this);
        rightWrap.setOrientation(LinearLayout.VERTICAL);
        TextView lblRight = new TextView(this);
        lblRight.setText("BUGÜN EN ÇOK");
        lblRight.setTextColor(Color.parseColor("#38BDF8"));
        lblRight.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        lblRight.setTypeface(null, Typeface.BOLD);
        lblRight.setPadding(0, 0, 0, dp(4));
        rightWrap.addView(lblRight);

        ScrollView rightScroll = new ScrollView(this);
        rightScroll.setVerticalScrollBarEnabled(false);
        popupRightColBox = new LinearLayout(this);
        popupRightColBox.setOrientation(LinearLayout.VERTICAL);
        rightScroll.addView(popupRightColBox);
        rightWrap.addView(rightScroll, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.MATCH_PARENT));

        colsRow.addView(leftWrap, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f));
        colsRow.addView(vDiv, vDivLp);
        colsRow.addView(rightWrap, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f));

        // Compact fixed height (205dp fits ~5-6 apps cleanly without bottom gap or jitter)
        card.addView(colsRow, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(205)));

        // Bottom single action button: "Uygulamayı Aç"
        Button btnOpen = new Button(this);
        btnOpen.setText("Uygulamayı Aç");
        btnOpen.setTextColor(Color.WHITE);
        btnOpen.setAllCaps(false);
        btnOpen.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        btnOpen.setMinimumHeight(0);
        btnOpen.setMinHeight(0);
        btnOpen.setPadding(0, dp(9), 0, dp(9));
        GradientDrawable btnBg = new GradientDrawable();
        btnBg.setColor(Color.parseColor("#2563EB"));
        btnBg.setCornerRadius(dp(12));
        btnOpen.setBackground(btnBg);
        btnOpen.setOnClickListener(v -> {
            DebugLog.add("POPUP", "Uygulamayi Ac tiklandi");
            hidePopupOverlay();
            Intent i = new Intent(this, MainActivity.class);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            startActivity(i);
        });
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        blp.topMargin = dp(10);
        card.addView(btnOpen, blp);

        // FLAG_NOT_FOCUSABLE | FLAG_NOT_TOUCH_MODAL -> NEVER blocks outside touches and NEVER closes on outside tap!
        int widthPx = (int) (getResources().getDisplayMetrics().widthPixels * 0.94);
        WindowManager.LayoutParams params = new WindowManager.LayoutParams(
                widthPx,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                PixelFormat.TRANSLUCENT
        );
        params.gravity = Gravity.CENTER;

        try {
            popupOverlayRoot = card;
            windowManager.addView(popupOverlayRoot, params);
            DebugLog.add("POPUP", "Popup penceresi acildi (" + (System.currentTimeMillis() - t0) + "ms)");
            renderPopupFast();
            lastTodayBgFetchMs = 0;
            refreshTodayCacheAsyncIfNeeded();
        } catch (Exception e) {
            popupOverlayRoot = null;
            DebugLog.err("POPUP", "Popup ekleme hatasi", e);
        }
    }

    private void renderPopupFast() {
        if (popupOverlayRoot == null) return;
        popupTvSpeed.setText("↓ " + FormatUtils.formatSpeed(lastTotalRxSpeed) + "   ↑ " + FormatUtils.formatSpeed(lastTotalTxSpeed));
        popupTvMeta.setText(currentNetLabel + (rootActive ? " • Root" : " • Root'suz")
                + "  •  Bugün: " + FormatUtils.formatBytes(cachedTodayTotalBytes));

        // LEFT COLUMN: Son 1 Dakika & Aktif
        popupLeftColBox.removeAllViews();
        if (!rootActive) {
            TextView tv = new TextView(this);
            tv.setText("Anlık takip için Ayarlar'dan Root Modunu aç.");
            tv.setTextColor(Color.parseColor("#94A3B8"));
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
            popupLeftColBox.addView(tv);
        } else {
            List<LastMinApp> lastMin = computeLastMinuteApps();
            if (lastMin.isEmpty()) {
                TextView tv = new TextView(this);
                tv.setText("Son 1 dk aktif yok");
                tv.setTextColor(Color.parseColor("#64748B"));
                tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
                popupLeftColBox.addView(tv);
            } else {
                int max = Math.min(8, lastMin.size());
                for (int i = 0; i < max; i++) {
                    LastMinApp a = lastMin.get(i);
                    LinearLayout item = new LinearLayout(this);
                    item.setOrientation(LinearLayout.VERTICAL);
                    item.setPadding(0, dp(3), 0, dp(4));

                    TextView tName = new TextView(this);
                    tName.setText(a.liveSpeed > 0 ? ("● " + a.name) : a.name);
                    tName.setTextColor(a.liveSpeed > 0 ? Color.parseColor("#4ADE80") : Color.WHITE);
                    tName.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
                    tName.setSingleLine(true);
                    tName.setEllipsize(TextUtils.TruncateAt.END);
                    item.addView(tName);

                    TextView tVal = new TextView(this);
                    String valStr = a.liveSpeed > 0
                            ? (FormatUtils.formatSpeed(a.liveSpeed) + " • " + FormatUtils.formatBytes(a.total60()))
                            : FormatUtils.formatBytes(a.total60());
                    tVal.setText(valStr);
                    tVal.setTextColor(a.liveSpeed > 0 ? Color.parseColor("#86EFAC") : Color.parseColor("#60A5FA"));
                    tVal.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
                    item.addView(tVal);

                    popupLeftColBox.addView(item);
                }
            }
        }

        // RIGHT COLUMN: Bugün En Çok Harcayanlar (% oran + toplam GB/MB, NO /dk!)
        popupRightColBox.removeAllViews();
        if (cachedTodayApps.isEmpty()) {
            TextView tv = new TextView(this);
            tv.setText("Yükleniyor...");
            tv.setTextColor(Color.parseColor("#64748B"));
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
            popupRightColBox.addView(tv);
        } else {
            long denom = Math.max(1L, cachedTodayTotalBytes);
            long maxAppBytes = Math.max(1L, cachedTodayApps.get(0).total());
            int max = Math.min(6, cachedTodayApps.size());
            for (int i = 0; i < max; i++) {
                TrafficDbHelper.AppSummary a = cachedTodayApps.get(i);
                int pct = (int) Math.min(100, Math.round(a.total() * 100.0 / denom));

                LinearLayout item = new LinearLayout(this);
                item.setOrientation(LinearLayout.VERTICAL);
                item.setPadding(0, dp(3), 0, dp(5));

                LinearLayout top = new LinearLayout(this);
                top.setOrientation(LinearLayout.HORIZONTAL);

                TextView l = new TextView(this);
                l.setText(a.appName);
                l.setTextColor(Color.WHITE);
                l.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
                l.setSingleLine(true);
                l.setEllipsize(TextUtils.TruncateAt.END);
                top.addView(l, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

                TextView r = new TextView(this);
                r.setText("%" + pct + " • " + FormatUtils.formatBytes(a.total()));
                r.setTextColor(Color.parseColor("#93C5FD"));
                r.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
                r.setPadding(dp(4), 0, 0, 0);
                top.addView(r);
                item.addView(top);

                // Ratio progress bar
                LinearLayout barBg = new LinearLayout(this);
                barBg.setBackgroundColor(Color.parseColor("#1E293B"));
                LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(3));
                blp.topMargin = dp(3);
                barBg.setLayoutParams(blp);

                View barFill = new View(this);
                barFill.setBackgroundColor(Color.parseColor("#38BDF8"));
                float weight = Math.max(0.04f, (float) a.total() / (float) maxAppBytes);
                barBg.addView(barFill, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, weight));
                View barEmpty = new View(this);
                barBg.addView(barEmpty, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, Math.max(0f, 1f - weight)));

                item.addView(barBg);
                popupRightColBox.addView(item);
            }
        }
    }

    private void refreshTodayCacheAsyncIfNeeded() {
        long now = System.currentTimeMillis();
        if (now - lastTodayBgFetchMs < 4000) return;
        lastTodayBgFetchMs = now;

        bgExec.execute(() -> {
            long t0 = System.currentTimeMillis();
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

            long dt = System.currentTimeMillis() - t0;
            if (dt > 250) DebugLog.warn("PERF", "Bugun verisi sorgusu yavas: " + dt + "ms");

            cachedTodayTotalBytes = tot;
            cachedTodayApps = merged;
            mainHandler.post(this::renderPopupFast);
        });
    }

    private void hidePopupOverlay() {
        if (popupOverlayRoot != null) {
            try { windowManager.removeView(popupOverlayRoot); } catch (Exception e) {
                DebugLog.err("POPUP", "Popup kaldirma hatasi", e);
            }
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
        overlayView.setPadding(dp(8), dp(4), dp(8), dp(4));
        overlayView.setText("↓ 0 B/s  ↑ 0 B/s");
        applyOverlayStyle();

        overlayParams = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT
        );
        overlayParams.gravity = Gravity.TOP | Gravity.START;
        overlayParams.x = dp(16);
        overlayParams.y = dp(48);

        final int maxX = getResources().getDisplayMetrics().widthPixels;
        final int maxY = getResources().getDisplayMetrics().heightPixels;

        overlayView.setOnTouchListener(new View.OnTouchListener() {
            private int initX, initY;
            private float touchX, touchY;
            private long lastTapTime = 0;

            @Override
            public boolean onTouch(View v, MotionEvent event) {
                switch (event.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        isOverlayDragging = true;
                        initX = overlayParams.x;
                        initY = overlayParams.y;
                        touchX = event.getRawX();
                        touchY = event.getRawY();
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        int nx = initX + Math.round(event.getRawX() - touchX);
                        int ny = initY + Math.round(event.getRawY() - touchY);
                        overlayParams.x = Math.max(0, Math.min(maxX - v.getWidth(), nx));
                        overlayParams.y = Math.max(0, Math.min(maxY - v.getHeight(), ny));
                        try {
                            windowManager.updateViewLayout(overlayView, overlayParams);
                        } catch (Exception e) {
                            DebugLog.err("OVERLAY", "Surukleme guncelleme hatasi", e);
                        }
                        return true;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        isOverlayDragging = false;
                        float dx = Math.abs(event.getRawX() - touchX);
                        float dy = Math.abs(event.getRawY() - touchY);
                        if (dx < dp(8) && dy < dp(8)) {
                            long now = System.currentTimeMillis();
                            if (now - lastTapTime <= 350) {
                                lastTapTime = 0;
                                DebugLog.add("OVERLAY", "Cift tiklama -> MainActivity aciliyor");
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

        try {
            windowManager.addView(overlayView, overlayParams);
            overlayEnabled = true;
        } catch (Exception e) {
            overlayView = null;
            DebugLog.err("OVERLAY", "Ekran ustu gosterge ekleme hatasi", e);
        }
    }

    private void applyOverlayStyle() {
        if (overlayView == null) return;
        int sp = Prefs.getOverlayTextSp(this);
        int alpha = Prefs.getOverlayAlpha255(this);
        overlayView.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);

        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.argb(alpha, 15, 20, 30));
        bg.setCornerRadius(dp(10));
        bg.setStroke(dp(1), 0x8838BDF8);
        overlayView.setBackground(bg);
    }

    private void hideOverlay() {
        isOverlayDragging = false;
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
