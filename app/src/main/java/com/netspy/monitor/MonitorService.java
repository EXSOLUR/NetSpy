package com.netspy.monitor;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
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
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

public class MonitorService extends Service {
    public static final String ACTION_START = "com.netspy.START";
    public static final String ACTION_STOP = "com.netspy.STOP";
    public static final String ACTION_TOGGLE_OVERLAY = "com.netspy.TOGGLE_OVERLAY";
    public static final String ACTION_REFRESH_SETTINGS = "com.netspy.REFRESH_SETTINGS";
    public static final String ACTION_SHOW_POPUP_OVERLAY = "com.netspy.SHOW_POPUP_OVERLAY";
    public static final String ACTION_RUN_DIAG = "com.netspy.RUN_DIAG";

    private static final String CHANNEL_ID = "netspy_v3_channel";
    private static final int NOTIF_ID = 3001;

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

    public static class SecondSample {
        public final long timeMs;
        public final long rxBytes;
        public final long txBytes;
        public final String netLabel;

        public SecondSample(long timeMs, long rxBytes, long txBytes, String netLabel) {
            this.timeMs = timeMs;
            this.rxBytes = rxBytes;
            this.txBytes = txBytes;
            this.netLabel = netLabel;
        }
    }

    public static final LinkedList<SecondSample> secondRing = new LinkedList<>();

    public interface Listener {
        void onLiveUpdate(long totalRx, long totalTx, String netLabel, boolean isRoot, List<AppTraffic> activeApps);
    }

    public static volatile Listener mainListener;
    public static volatile Listener popupListener;

    private final Map<Integer, String> uidNameCache = new ConcurrentHashMap<>();
    private Map<Integer, RootStatsReader.UidBytes> prevRootStats = null;
    private long prevTotalRx = -1;
    private long prevTotalTx = -1;
    private long prevTimestamp = 0;
    private int tickCounter = 0;

    private Thread workerThread;
    private volatile boolean keepWorking = false;
    private RootStatsReader reader;

    private Handler mainHandler;
    private NotificationManager notifManager;
    private WindowManager windowManager;

    // Small speed overlay
    private TextView overlayView;
    private WindowManager.LayoutParams overlayParams;

    // Floating minimal popup overlay (does NOT trigger PiP on YouTube!)
    private View popupOverlayRoot;
    private TextView popupTvSpeed;
    private TextView popupTvNet;
    private TextView popupTvToday;
    private LinearLayout popupAppsBox;

    @Override
    public void onCreate() {
        super.onCreate();
        mainHandler = new Handler(Looper.getMainLooper());
        notifManager = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        windowManager = (WindowManager) getSystemService(WINDOW_SERVICE);
        createChannel();
        DebugLog.add("SVC", "MonitorService olusturuldu (v3.0)");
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
            new Thread(this::collectDiagnostics).start();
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
            if (!isRunning) {
                startMonitoring();
            }
            return START_STICKY;
        }

        if (ACTION_REFRESH_SETTINGS.equals(action)) {
            applyOverlayStyle();
            if (isRunning) {
                DebugLog.add("SVC", "Ayarlar yenilendi (Root=" + Prefs.isRootMode(this)
                        + ", Interval=" + Prefs.getIntervalSec(this) + "s)");
                stopWorkerOnly();
                startWorkerOnly();
            }
            return START_STICKY;
        }

        if (!isRunning) {
            startMonitoring();
            if (Prefs.isOverlayEnabled(this)) {
                showOverlay();
            }
        }
        return START_STICKY;
    }

    private void collectDiagnostics() {
        DebugLog.add("DIAG", "--- TESHIS BASLADI ---");
        NetworkCategory.ActiveState ns = NetworkCategory.detect(this);
        DebugLog.add("DIAG", "Ag: " + ns.displayLabel + " | cats=" + ns.categories
                + " | vpn=" + ns.hasVpn + " wifi=" + ns.hasWifi + " mob=" + ns.hasMobile);
        DebugLog.add("DIAG", "RootMod=" + Prefs.isRootMode(this) + " rootActive=" + rootActive
                + " usagePerm=" + UsageStatsHelper.hasUsagePermission(this)
                + " overlayPerm=" + Settings.canDrawOverlays(this));
        DebugLog.add("DIAG", "eBPF sayilar: mAppUidStatsMap=" + RootStatsReader.lastAppMapCount
                + " mStatsMapA/B=" + RootStatsReader.lastStatsABCount
                + " okumaSuresi=" + RootStatsReader.lastReadDurationMs + "ms");

        // Check YouTube UID
        try {
            PackageManager pm = getPackageManager();
            String[] ytPkgs = {"com.google.android.youtube", "app.revanced.android.youtube", "app.rvx.android.youtube"};
            for (String p : ytPkgs) {
                try {
                    ApplicationInfo ai = pm.getApplicationInfo(p, 0);
                    long tRx = TrafficStats.getUidRxBytes(ai.uid);
                    long tTx = TrafficStats.getUidTxBytes(ai.uid);
                    DebugLog.add("DIAG", "Bulunan YT: " + p + " uid=" + ai.uid
                            + " TrafficStats(rx=" + tRx + ", tx=" + tTx + ")");
                } catch (Exception ignored) {}
            }
        } catch (Exception ignored) {}

        RootStatsReader diagReader = new RootStatsReader();
        String raw = diagReader.runRawDiagnostic();
        diagReader.close();
        for (String line : raw.split("\n")) {
            if (!line.trim().isEmpty()) {
                DebugLog.add("RAW", line.trim());
            }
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
        startWorkerOnly();
    }

    private void startWorkerOnly() {
        keepWorking = true;
        prevRootStats = null;
        prevTotalRx = -1;
        prevTotalTx = -1;
        prevTimestamp = 0;
        tickCounter = 0;
        workerThread = new Thread(this::monitorLoop, "NetSpyWorkerV3");
        workerThread.start();
    }

    private void stopWorkerOnly() {
        keepWorking = false;
        if (reader != null) {
            reader.close();
            reader = null;
        }
        if (workerThread != null) {
            workerThread.interrupt();
            workerThread = null;
        }
    }

    private void stopMonitoring() {
        stopWorkerOnly();
        isRunning = false;
        rootActive = false;
        hideOverlay();
        hidePopupOverlay();
        stopForeground(STOP_FOREGROUND_REMOVE);
    }

    private void monitorLoop() {
        boolean wantRoot = Prefs.isRootMode(this);
        rootActive = false;

        if (wantRoot) {
            reader = new RootStatsReader();
            if (reader.open()) {
                rootActive = true;
                statusMessage = "Root Modu Aktif (eBPF)";
            } else {
                reader.close();
                reader = null;
                statusMessage = "Root'suz Mod (Root izni alınamadı)";
            }
        } else {
            statusMessage = "Root'suz Mod";
        }
        DebugLog.add("LOOP", "Dongu basladi: " + statusMessage);

        TrafficDbHelper db = TrafficDbHelper.get(this);

        while (keepWorking) {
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

                    // Periodic diagnostic log every 15 ticks
                    tickCounter++;
                    if (tickCounter == 2 || tickCounter % 15 == 0) {
                        String topInfo = activeApps.isEmpty() ? "yok"
                                : activeApps.get(0).name + "(" + FormatUtils.formatSpeed(activeApps.get(0).totalSpeed) + ")";
                        DebugLog.add("TICK", "Ag=" + netState.displayLabel
                                + " Top=" + topInfo
                                + " AktifUyg=" + activeApps.size()
                                + " SysTot=" + FormatUtils.formatSpeed(totalRxSpeed + totalTxSpeed)
                                + " AppSum=" + FormatUtils.formatSpeed(Math.round((sumAppRx + sumAppTx) / dtSec))
                                + " eBPF=" + RootStatsReader.lastAppMapCount + "/" + RootStatsReader.lastStatsABCount
                                + " (" + RootStatsReader.lastReadDurationMs + "ms)");
                    }
                }
                if (current != null) {
                    prevRootStats = current;
                }
            }

            if (prevTimestamp > 0) {
                if (deltaTotalRx > 0 || deltaTotalTx > 0) {
                    db.recordNetwork(now, netState.categories, deltaTotalRx, deltaTotalTx);
                }
                if (!activeApps.isEmpty()) {
                    db.recordApps(now, netState.categories, activeApps);
                }

                synchronized (secondRing) {
                    secondRing.addFirst(new SecondSample(now, deltaTotalRx, deltaTotalTx, netState.displayLabel));
                    while (secondRing.size() > 60) {
                        secondRing.removeLast();
                    }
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

            int sleepMs = Prefs.getIntervalSec(this) * 1000;
            try {
                Thread.sleep(sleepMs);
            } catch (InterruptedException e) {
                break;
            }
        }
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
            refreshPopupOverlayData(rx, tx, netLabel, isRoot);
        }

        if (mainListener != null) {
            mainListener.onLiveUpdate(rx, tx, netLabel, isRoot, activeApps);
        }
        if (popupListener != null) {
            popupListener.onLiveUpdate(rx, tx, netLabel, isRoot, activeApps);
        }
    }

    // --- TRUE OVERLAY MINIMAL POPUP (No PiP trigger on YouTube!) ---
    private void togglePopupOverlay() {
        if (popupOverlayRoot != null) {
            hidePopupOverlay();
            return;
        }
        showPopupOverlay();
    }

    private void showPopupOverlay() {
        if (!Settings.canDrawOverlays(this)) return;
        if (popupOverlayRoot != null) return;

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(34, 28, 34, 26);

        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xF2111622);
        bg.setCornerRadius(28f);
        bg.setStroke(2, 0xFF38BDF8);
        card.setBackground(bg);

        TextView header = new TextView(this);
        header.setText("NetSpy — Anlık Özet");
        header.setTextColor(Color.parseColor("#94A3B8"));
        header.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        header.setTypeface(null, Typeface.BOLD);
        card.addView(header);

        popupTvSpeed = new TextView(this);
        popupTvSpeed.setTextColor(Color.parseColor("#4ADE80"));
        popupTvSpeed.setTextSize(TypedValue.COMPLEX_UNIT_SP, 19);
        popupTvSpeed.setTypeface(null, Typeface.BOLD);
        popupTvSpeed.setPadding(0, 8, 0, 4);
        card.addView(popupTvSpeed);

        popupTvNet = new TextView(this);
        popupTvNet.setTextColor(Color.parseColor("#38BDF8"));
        popupTvNet.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        popupTvNet.setPadding(0, 0, 0, 10);
        card.addView(popupTvNet);

        popupTvToday = new TextView(this);
        popupTvToday.setTextColor(Color.parseColor("#E2E8F0"));
        popupTvToday.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        popupTvToday.setPadding(0, 0, 0, 14);
        card.addView(popupTvToday);

        TextView appsTitle = new TextView(this);
        appsTitle.setText("BUGÜN EN ÇOK HARCAYANLAR");
        appsTitle.setTextColor(Color.parseColor("#94A3B8"));
        appsTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        appsTitle.setTypeface(null, Typeface.BOLD);
        appsTitle.setPadding(0, 0, 0, 6);
        card.addView(appsTitle);

        popupAppsBox = new LinearLayout(this);
        popupAppsBox.setOrientation(LinearLayout.VERTICAL);
        card.addView(popupAppsBox);

        LinearLayout btnRow = new LinearLayout(this);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        btnRow.setPadding(0, 18, 0, 0);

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
        lp1.setMargins(0, 0, 12, 0);
        LinearLayout.LayoutParams lp2 = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        btnRow.addView(btnFull, lp1);
        btnRow.addView(btnClose, lp2);
        card.addView(btnRow);

        int widthPx = (int) (getResources().getDisplayMetrics().widthPixels * 0.88);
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
        refreshPopupOverlayData(lastTotalRxSpeed, lastTotalTxSpeed, currentNetLabel, rootActive);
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

    private void refreshPopupOverlayData(long rx, long tx, String netLabel, boolean isRoot) {
        if (popupOverlayRoot == null) return;
        popupTvSpeed.setText("↓ " + FormatUtils.formatSpeed(rx) + "   ↑ " + FormatUtils.formatSpeed(tx));
        popupTvNet.setText("Aktif Ağ: " + netLabel + (isRoot ? " (Root)" : " (Root'suz)"));

        long now = System.currentTimeMillis();
        Calendar cal = Calendar.getInstance();
        cal.set(Calendar.HOUR_OF_DAY, 0);
        cal.set(Calendar.MINUTE, 0);
        cal.set(Calendar.SECOND, 0);
        long startToday = cal.getTimeInMillis();

        TrafficDbHelper db = TrafficDbHelper.get(this);
        TrafficDbHelper.BytesPair dbTot = db.queryDeviceTotal(startToday, now);
        TrafficDbHelper.BytesPair sysTot = UsageStatsHelper.querySystemDeviceTotal(this, startToday, now, "ALL");
        long totBytes = Math.max(dbTot.total(), sysTot.total());
        popupTvToday.setText("Bugün Cihaz Toplamı: " + FormatUtils.formatBytes(totBytes));

        popupAppsBox.removeAllViews();
        List<TrafficDbHelper.AppSummary> merged = mergeAppSummaries(
                db.queryAppTotals(startToday, now, "ALL"),
                UsageStatsHelper.querySystemAppUsage(this, startToday, now, "ALL")
        );

        int max = Math.min(5, merged.size());
        if (max == 0) {
            TextView tv = new TextView(this);
            tv.setText("Henüz kayıt yok");
            tv.setTextColor(Color.parseColor("#64748B"));
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            popupAppsBox.addView(tv);
        } else {
            for (int i = 0; i < max; i++) {
                TrafficDbHelper.AppSummary a = merged.get(i);
                LinearLayout row = new LinearLayout(this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setPadding(0, 5, 0, 5);

                TextView l = new TextView(this);
                l.setText(a.appName);
                l.setTextColor(Color.WHITE);
                l.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
                row.addView(l, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

                TextView r = new TextView(this);
                r.setText(FormatUtils.formatBytes(a.total()));
                r.setTextColor(Color.parseColor("#60A5FA"));
                r.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
                row.addView(r);
                popupAppsBox.addView(row);
            }
        }
    }

    private void hidePopupOverlay() {
        if (popupOverlayRoot != null) {
            try {
                windowManager.removeView(popupOverlayRoot);
            } catch (Exception ignored) {}
            popupOverlayRoot = null;
        }
    }

    public static List<TrafficDbHelper.AppSummary> mergeAppSummaries(
            List<TrafficDbHelper.AppSummary> dbList,
            List<TrafficDbHelper.AppSummary> sysList) {
        Map<Integer, TrafficDbHelper.AppSummary> map = new HashMap<>();
        if (sysList != null) {
            for (TrafficDbHelper.AppSummary s : sysList) {
                map.put(s.uid, s);
            }
        }
        if (dbList != null) {
            for (TrafficDbHelper.AppSummary d : dbList) {
                TrafficDbHelper.AppSummary ex = map.get(d.uid);
                if (ex == null) {
                    map.put(d.uid, d);
                } else {
                    map.put(d.uid, new TrafficDbHelper.AppSummary(
                            d.uid,
                            d.appName,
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
        if (!Settings.canDrawOverlays(this)) return;
        if (overlayView != null) return;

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
        int alpha = Prefs.getOverlayAlpha(this);
        overlayView.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);

        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.argb(alpha, 15, 20, 30));
        bg.setCornerRadius(20f);
        bg.setStroke(2, 0x8838BDF8);
        overlayView.setBackground(bg);
    }

    private void hideOverlay() {
        if (overlayView != null) {
            try {
                windowManager.removeView(overlayView);
            } catch (Exception ignored) {}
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
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
