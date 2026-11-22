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
import android.graphics.drawable.GradientDrawable;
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

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

public class MonitorService extends Service {
    public static final String ACTION_START = "com.netspy.START";
    public static final String ACTION_STOP = "com.netspy.STOP";
    public static final String ACTION_TOGGLE_OVERLAY = "com.netspy.TOGGLE_OVERLAY";
    public static final String ACTION_CLEAR_HISTORY = "com.netspy.CLEAR_HISTORY";

    private static final String CHANNEL_ID = "netspy_live_channel";
    private static final int NOTIF_ID = 1001;

    public static volatile boolean isRunning = false;
    public static volatile boolean overlayEnabled = false;
    public static volatile String rootError = null;

    public static class AppTraffic {
        public final int uid;
        public final String name;
        public final long rxSpeed;
        public final long txSpeed;
        public final long totalSpeed;

        public AppTraffic(int uid, String name, long rxSpeed, long txSpeed) {
            this.uid = uid;
            this.name = name;
            this.rxSpeed = rxSpeed;
            this.txSpeed = txSpeed;
            this.totalSpeed = rxSpeed + txSpeed;
        }
    }

    public static class HistoryEntry {
        public final String time;
        public final String appName;
        public final long rx;
        public final long tx;

        public HistoryEntry(String time, String appName, long rx, long tx) {
            this.time = time;
            this.appName = appName;
            this.rx = rx;
            this.tx = tx;
        }
    }

    public interface Listener {
        void onUpdate(long totalRx, long totalTx, List<AppTraffic> activeApps, List<HistoryEntry> history, String error);
    }

    public static volatile Listener listener;
    public static final LinkedList<HistoryEntry> historyLog = new LinkedList<>();
    private static final SimpleDateFormat TIME_FMT = new SimpleDateFormat("HH:mm:ss", Locale.US);

    private final Map<Integer, String> uidNameCache = new ConcurrentHashMap<>();
    private Map<Integer, RootStatsReader.UidBytes> prevStats = null;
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

        if (ACTION_CLEAR_HISTORY.equals(action)) {
            synchronized (historyLog) {
                historyLog.clear();
            }
            return START_STICKY;
        }

        if (ACTION_TOGGLE_OVERLAY.equals(action)) {
            if (overlayEnabled) {
                hideOverlay();
            } else {
                showOverlay();
            }
            if (!isRunning) {
                startMonitoring();
            }
            return START_STICKY;
        }

        if (!isRunning) {
            startMonitoring();
        }
        return START_STICKY;
    }

    private void startMonitoring() {
        isRunning = true;
        rootError = null;

        Notification notif = buildNotification("NetSpy başlatılıyor...", "Root eBPF sayaçları okunuyor");
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } else {
            startForeground(NOTIF_ID, notif);
        }

        keepWorking = true;
        reader = new RootStatsReader();
        workerThread = new Thread(this::monitorLoop, "NetSpyWorker");
        workerThread.start();
    }

    private void stopMonitoring() {
        keepWorking = false;
        isRunning = false;
        hideOverlay();
        if (reader != null) {
            reader.close();
        }
        if (workerThread != null) {
            workerThread.interrupt();
        }
        stopForeground(STOP_FOREGROUND_REMOVE);
    }

    private void monitorLoop() {
        if (!reader.open()) {
            rootError = "Root yetkisi alınamadı! KernelSU'dan NetSpy'a izin ver.";
            mainHandler.post(() -> {
                notifManager.notify(NOTIF_ID, buildNotification("Root Yetkisi Yok", rootError));
                if (listener != null) {
                    listener.onUpdate(0, 0, Collections.emptyList(), getHistorySnapshot(), rootError);
                }
            });
            return;
        }

        while (keepWorking) {
            long now = System.currentTimeMillis();
            Map<Integer, RootStatsReader.UidBytes> current = reader.readStats();
            if (current == null) {
                rootError = "eBPF sayaç okuma hatası (yeniden deneniyor...)";
                try { Thread.sleep(1500); } catch (InterruptedException e) { break; }
                continue;
            }
            rootError = null;

            if (prevStats != null && prevTimestamp > 0) {
                double dtSec = Math.max(0.2, (now - prevTimestamp) / 1000.0);
                long totalRx = 0;
                long totalTx = 0;
                List<AppTraffic> active = new ArrayList<>();

                for (Map.Entry<Integer, RootStatsReader.UidBytes> entry : current.entrySet()) {
                    int uid = entry.getKey();
                    RootStatsReader.UidBytes cur = entry.getValue();
                    RootStatsReader.UidBytes old = prevStats.get(uid);
                    if (old == null) continue;

                    long dRx = Math.max(0, cur.rx - old.rx);
                    long dTx = Math.max(0, cur.tx - old.tx);
                    if (dRx > 0 || dTx > 0) {
                        long rxPerSec = Math.round(dRx / dtSec);
                        long txPerSec = Math.round(dTx / dtSec);
                        totalRx += rxPerSec;
                        totalTx += txPerSec;
                        String appName = resolveUidName(uid);
                        active.add(new AppTraffic(uid, appName, rxPerSec, txPerSec));

                        if (dRx + dTx >= 2048) {
                            addHistory(appName, dRx, dTx);
                        }
                    }
                }

                Collections.sort(active, new Comparator<AppTraffic>() {
                    @Override
                    public int compare(AppTraffic a, AppTraffic b) {
                        return Long.compare(b.totalSpeed, a.totalSpeed);
                    }
                });

                final long fTotalRx = totalRx;
                final long fTotalTx = totalTx;
                final List<AppTraffic> fActive = active;
                final List<HistoryEntry> fHistory = getHistorySnapshot();

                mainHandler.post(() -> updateUiAndNotification(fTotalRx, fTotalTx, fActive, fHistory));
            }

            prevStats = current;
            prevTimestamp = now;

            try {
                Thread.sleep(1000);
            } catch (InterruptedException e) {
                break;
            }
        }
    }

    private void addHistory(String appName, long rx, long tx) {
        String timeStr = TIME_FMT.format(new Date());
        synchronized (historyLog) {
            if (!historyLog.isEmpty()) {
                HistoryEntry first = historyLog.getFirst();
                if (first.appName.equals(appName) && first.time.equals(timeStr)) {
                    historyLog.removeFirst();
                    historyLog.addFirst(new HistoryEntry(timeStr, appName, first.rx + rx, first.tx + tx));
                    return;
                }
            }
            historyLog.addFirst(new HistoryEntry(timeStr, appName, rx, tx));
            while (historyLog.size() > 60) {
                historyLog.removeLast();
            }
        }
    }

    private List<HistoryEntry> getHistorySnapshot() {
        synchronized (historyLog) {
            return new ArrayList<>(historyLog);
        }
    }

    private void updateUiAndNotification(long totalRx, long totalTx, List<AppTraffic> active, List<HistoryEntry> history) {
        String topApp = active.isEmpty() ? "Boşta" : active.get(0).name;
        String title = "↓ " + FormatUtils.formatSpeed(totalRx) + "  ↑ " + FormatUtils.formatSpeed(totalTx) + "  |  " + topApp;

        StringBuilder body = new StringBuilder();
        int count = Math.min(3, active.size());
        if (count == 0) {
            body.append("Aktif veri akışı yok");
        } else {
            for (int i = 0; i < count; i++) {
                AppTraffic a = active.get(i);
                if (i > 0) body.append("  •  ");
                body.append(a.name).append(": ↓").append(FormatUtils.formatSpeed(a.rxSpeed));
                if (a.txSpeed >= 512) {
                    body.append(" ↑").append(FormatUtils.formatSpeed(a.txSpeed));
                }
            }
        }

        notifManager.notify(NOTIF_ID, buildNotification(title, body.toString()));

        if (overlayEnabled && overlayView != null) {
            String overlayText = "↓ " + FormatUtils.formatSpeed(totalRx) + "  ↑ " + FormatUtils.formatSpeed(totalTx);
            if (!active.isEmpty() && active.get(0).totalSpeed >= 512) {
                overlayText += "\n" + active.get(0).name;
            }
            overlayView.setText(overlayText);
        }

        if (listener != null) {
            listener.onUpdate(totalRx, totalTx, active, history, null);
        }
    }

    private String resolveUidName(int uid) {
        String cached = uidNameCache.get(uid);
        if (cached != null) return cached;

        String name;
        switch (uid) {
            case 0: name = "Sistem (Root)"; break;
            case 1000: name = "Android Sistemi"; break;
            case 1001: name = "Telefon / RIL"; break;
            case 1013: name = "Medya Sunucusu"; break;
            case 1051: name = "Netd / DNS"; break;
            case 1073: name = "Ağ Yığını"; break;
            case 2000: name = "ADB Shell"; break;
            default:
                name = lookupPackageName(uid);
                break;
        }
        uidNameCache.put(uid, name);
        return name;
    }

    private String lookupPackageName(int uid) {
        try {
            PackageManager pm = getPackageManager();
            String[] pkgs = pm.getPackagesForUid(uid);
            if (pkgs != null && pkgs.length > 0) {
                ApplicationInfo info = pm.getApplicationInfo(pkgs[0], 0);
                CharSequence label = pm.getApplicationLabel(info);
                if (label != null && label.length() > 0) {
                    return label.toString();
                }
                return pkgs[0];
            }
        } catch (Exception ignored) {
        }
        return "UID " + uid;
    }

    private void showOverlay() {
        if (!Settings.canDrawOverlays(this)) return;
        if (overlayView != null) return;

        overlayView = new TextView(this);
        overlayView.setTextColor(Color.WHITE);
        overlayView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        overlayView.setPadding(18, 10, 18, 10);
        overlayView.setText("↓ 0 B/s  ↑ 0 B/s");

        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xCC121212);
        bg.setCornerRadius(20f);
        bg.setStroke(2, 0x664CAF50);
        overlayView.setBackground(bg);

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
                }
                return false;
            }
        });

        windowManager.addView(overlayView, overlayParams);
        overlayEnabled = true;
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
                "Anlık Ağ İzleyici",
                NotificationManager.IMPORTANCE_LOW
        );
        channel.setShowBadge(false);
        channel.setSound(null, null);
        notifManager.createNotificationChannel(channel);
    }

    private Notification buildNotification(String title, String content) {
        Intent openIntent = new Intent(this, MainActivity.class);
        PendingIntent pi = PendingIntent.getActivity(this, 0, openIntent, PendingIntent.FLAG_IMMUTABLE);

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
