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
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

public class MonitorService extends Service {
    public static final String ACTION_START = "com.netspy.START";
    public static final String ACTION_STOP = "com.netspy.STOP";
    public static final String ACTION_TOGGLE_OVERLAY = "com.netspy.TOGGLE_OVERLAY";
    public static final String ACTION_REFRESH_SETTINGS = "com.netspy.REFRESH_SETTINGS";

    private static final String CHANNEL_ID = "netspy_v2_channel";
    private static final int NOTIF_ID = 2001;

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

    private Thread workerThread;
    private volatile boolean keepWorking = false;
    private RootStatsReader reader;

    private Handler mainHandler;
    private NotificationManager notifManager;
    private WindowManager windowManager;
    private TextView overlayView;
    private WindowManager.LayoutParams overlayParams;

    @Override
    public void onCreate() {
        super.onCreate();
        mainHandler = new Handler(Looper.getMainLooper());
        notifManager = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        windowManager = (WindowManager) getSystemService(WINDOW_SERVICE);
        createChannel();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent != null ? intent.getAction() : ACTION_START;

        if (ACTION_STOP.equals(action)) {
            stopMonitoring();
            stopSelf();
            return START_NOT_STICKY;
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
                // Restart worker cleanly if root mode changed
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
        workerThread = new Thread(this::monitorLoop, "NetSpyWorkerV2");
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

            // Always read TrafficStats for accurate total speed (works rootless & catches VPN/all traffic)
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

            // If Root is active, also read per-app eBPF counters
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

                    // If TrafficStats returned 0/unsupported but eBPF caught traffic, use eBPF sum
                    if (deltaTotalRx == 0 && deltaTotalTx == 0 && (sumAppRx > 0 || sumAppTx > 0)) {
                        deltaTotalRx = sumAppRx;
                        deltaTotalTx = sumAppTx;
                        totalRxSpeed = Math.round(sumAppRx / dtSec);
                        totalTxSpeed = Math.round(sumAppTx / dtSec);
                    }
                }
                if (current != null) {
                    prevRootStats = current;
                }
            }

            if (prevTimestamp > 0) {
                // Save to SQLite (aggregated per minute, zero log bloat)
                if (deltaTotalRx > 0 || deltaTotalTx > 0) {
                    db.recordNetwork(now, netState.categories, deltaTotalRx, deltaTotalTx);
                }
                if (!activeApps.isEmpty()) {
                    db.recordApps(now, netState.categories, activeApps);
                }

                // Keep 60-sample second ring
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

        if (mainListener != null) {
            mainListener.onLiveUpdate(rx, tx, netLabel, isRoot, activeApps);
        }
        if (popupListener != null) {
            popupListener.onLiveUpdate(rx, tx, netLabel, isRoot, activeApps);
        }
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
        Class<?> target = Prefs.isNotifOpensPopup(this) ? PopupActivity.class : MainActivity.class;
        Intent openIntent = new Intent(this, target);
        openIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        PendingIntent pi = PendingIntent.getActivity(this, 0, openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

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
