package com.netspy.monitor;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public class MainActivity extends Activity implements MonitorService.Listener {

    private static final int TAB_LIVE = 0;
    private static final int TAB_PANEL = 1;
    private static final int TAB_APPS = 2;
    private static final int TAB_SETTINGS = 3;

    private static final int RANGE_SEC = 0;
    private static final int RANGE_MIN = 1;
    private static final int RANGE_HOUR = 2;
    private static final int RANGE_DAY = 3;
    private static final int RANGE_WEEK = 4;
    private static final int RANGE_MONTH = 5;
    private static final int RANGE_YEAR = 6;
    private static final int RANGE_CUSTOM = 7;

    private static final String[] RANGE_LABELS = {
            "Saniyelik", "Dakikalık", "Saatlik", "Günlük", "Haftalık", "Aylık", "Yıllık", "Özel"
    };

    private int currentTab = TAB_LIVE;
    private int selectedRange = RANGE_DAY;
    private String selectedCategoryFilter = "ALL";
    private int customMinutes = 30;

    private TextView tvTotalSpeed;
    private TextView tvStatus;
    private Button btnStartStop;
    private Button btnOverlay;
    private Button[] tabButtons = new Button[4];
    private LinearLayout bodyContainer;

    private final Map<Integer, MonitorService.AppTraffic> liveAppMap = new HashMap<>();
    private final SimpleDateFormat timeFmt = new SimpleDateFormat("HH:mm:ss", Locale.US);

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        requestNotifPermission();
        buildRootUi();
        renderCurrentTab();
    }

    private void requestNotifPermission() {
        if (Build.VERSION.SDK_INT >= 33) {
            if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 101);
            }
        }
    }

    private void buildRootUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.parseColor("#0B0F19"));
        root.setPadding(28, 52, 28, 20);

        // Header
        TextView title = new TextView(this);
        title.setText("NetSpy v2");
        title.setTextColor(Color.WHITE);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        title.setTypeface(null, Typeface.BOLD);
        root.addView(title);

        tvTotalSpeed = new TextView(this);
        tvTotalSpeed.setText("↓ 0 B/s   ↑ 0 B/s");
        tvTotalSpeed.setTextColor(Color.parseColor("#4ADE80"));
        tvTotalSpeed.setTextSize(TypedValue.COMPLEX_UNIT_SP, 21);
        tvTotalSpeed.setTypeface(null, Typeface.BOLD);
        tvTotalSpeed.setPadding(0, 8, 0, 2);
        root.addView(tvTotalSpeed);

        tvStatus = new TextView(this);
        tvStatus.setText("Durum: " + MonitorService.statusMessage);
        tvStatus.setTextColor(Color.parseColor("#94A3B8"));
        tvStatus.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        tvStatus.setPadding(0, 0, 0, 14);
        root.addView(tvStatus);

        // Control buttons
        LinearLayout ctrlRow = new LinearLayout(this);
        ctrlRow.setOrientation(LinearLayout.HORIZONTAL);

        btnStartStop = makeButton("Başlat", "#2563EB");
        btnStartStop.setOnClickListener(v -> {
            Intent i = new Intent(this, MonitorService.class);
            if (MonitorService.isRunning) {
                i.setAction(MonitorService.ACTION_STOP);
                startService(i);
            } else {
                i.setAction(MonitorService.ACTION_START);
                startForegroundService(i);
            }
            root.postDelayed(this::refreshHeaderButtons, 250);
        });

        btnOverlay = makeButton("Ekran Üstü: Kapalı", "#1E293B");
        btnOverlay.setOnClickListener(v -> {
            if (!Settings.canDrawOverlays(this)) {
                Toast.makeText(this, "Üstte gösterme iznini aç", Toast.LENGTH_LONG).show();
                startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:" + getPackageName())));
                return;
            }
            Intent i = new Intent(this, MonitorService.class);
            i.setAction(MonitorService.ACTION_TOGGLE_OVERLAY);
            startForegroundService(i);
            root.postDelayed(this::refreshHeaderButtons, 250);
        });

        LinearLayout.LayoutParams lp1 = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        lp1.setMargins(0, 0, 10, 0);
        LinearLayout.LayoutParams lp2 = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        ctrlRow.addView(btnStartStop, lp1);
        ctrlRow.addView(btnOverlay, lp2);
        root.addView(ctrlRow);

        // Navigation Tabs
        LinearLayout tabRow = new LinearLayout(this);
        tabRow.setOrientation(LinearLayout.HORIZONTAL);
        tabRow.setPadding(0, 16, 0, 12);
        String[] tabNames = {"Canlı", "7 Ağ Paneli", "Uygulamalar", "Ayarlar"};
        for (int i = 0; i < 4; i++) {
            final int idx = i;
            Button tb = makeSmallTab(tabNames[i], i == currentTab);
            tb.setOnClickListener(v -> {
                currentTab = idx;
                updateTabHighlights();
                renderCurrentTab();
            });
            LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            if (i < 3) tlp.setMargins(0, 0, 6, 0);
            tabRow.addView(tb, tlp);
            tabButtons[i] = tb;
        }
        root.addView(tabRow);

        // Scrollable body
        ScrollView scroll = new ScrollView(this);
        bodyContainer = new LinearLayout(this);
        bodyContainer.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(bodyContainer);
        root.addView(scroll, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        setContentView(root);
        refreshHeaderButtons();
    }

    private void updateTabHighlights() {
        for (int i = 0; i < 4; i++) {
            GradientDrawable bg = (GradientDrawable) tabButtons[i].getBackground();
            bg.setColor(Color.parseColor(i == currentTab ? "#0284C7" : "#1E293B"));
        }
    }

    private void refreshHeaderButtons() {
        btnStartStop.setText(MonitorService.isRunning ? "Durdur" : "Başlat");
        ((GradientDrawable) btnStartStop.getBackground()).setColor(
                Color.parseColor(MonitorService.isRunning ? "#DC2626" : "#2563EB"));

        btnOverlay.setText(MonitorService.overlayEnabled ? "Ekran Üstü: Açık" : "Ekran Üstü: Kapalı");
        ((GradientDrawable) btnOverlay.getBackground()).setColor(
                Color.parseColor(MonitorService.overlayEnabled ? "#16A34A" : "#1E293B"));
    }

    private void renderCurrentTab() {
        bodyContainer.removeAllViews();
        switch (currentTab) {
            case TAB_LIVE:
                renderLiveTab();
                break;
            case TAB_PANEL:
                renderPanelTab();
                break;
            case TAB_APPS:
                renderAppsTab();
                break;
            case TAB_SETTINGS:
                renderSettingsTab();
                break;
        }
    }

    // --- TAB 0: CANLI ---
    private void renderLiveTab() {
        bodyContainer.addView(makeSectionHeader("ANLIK AKTİF UYGULAMALAR (ROOT eBPF)"));
        if (!MonitorService.rootActive && MonitorService.isRunning) {
            bodyContainer.addView(makeInfoCard(
                    "Root'suz moddasın. Anlık toplam hız ve 7 ağ paneli çalışır. Uygulama bazlı toplam harcamayı 'Uygulamalar' sekmesinden (Kullanım Erişimi izniyle) görebilirsin; saniyelik uygulama hızı için Root modu gerekir."));
        } else if (MonitorService.lastActiveApps.isEmpty()) {
            bodyContainer.addView(makeCardRow("Şu an veri akışı yok", "", "#64748B", "#64748B"));
        } else {
            for (MonitorService.AppTraffic a : MonitorService.lastActiveApps) {
                String right = "↓ " + FormatUtils.formatSpeed(a.rxSpeed) + "  ↑ " + FormatUtils.formatSpeed(a.txSpeed);
                bodyContainer.addView(makeCardRow(a.name, right, "#FFFFFF", "#4ADE80"));
            }
        }

        bodyContainer.addView(makeSectionHeader("SON 1 SAATTE VERİ HARCAYANLAR (TEKRARSIZ TOPLAM)"));
        long now = System.currentTimeMillis();
        List<TrafficDbHelper.AppSummary> recent = TrafficDbHelper.get(this)
                .queryAppTotals(now - 3600_000L, now, "ALL");
        if (recent.isEmpty() && !MonitorService.rootActive) {
            recent = UsageStatsHelper.querySystemAppUsage(this, now - 3600_000L, now, "ALL");
        }
        if (recent.isEmpty()) {
            bodyContainer.addView(makeCardRow("Son 1 saatte kayıt yok", "", "#64748B", "#64748B"));
        } else {
            int max = Math.min(20, recent.size());
            for (int i = 0; i < max; i++) {
                TrafficDbHelper.AppSummary s = recent.get(i);
                String left = s.appName + "  (" + timeFmt.format(new Date(s.lastSeen)) + ")";
                String right = FormatUtils.formatBytes(s.total());
                bodyContainer.addView(makeCardRow(left, right, "#E2E8F0", "#38BDF8"));
            }
        }
    }

    // --- TAB 1: 7 AĞ PANELİ ---
    private void renderPanelTab() {
        bodyContainer.addView(makeRangeSelectorRow());

        long[] bounds = getRangeBounds(selectedRange);
        long startMs = bounds[0];
        long endMs = bounds[1];

        if (selectedRange == RANGE_SEC) {
            bodyContainer.addView(makeSectionHeader("SANİYELİK CANLI AKIŞ (SON 60 SANİYE)"));
            synchronized (MonitorService.secondRing) {
                if (MonitorService.secondRing.isEmpty()) {
                    bodyContainer.addView(makeCardRow("Henüz saniyelik veri yok", "", "#64748B", "#64748B"));
                } else {
                    int max = Math.min(25, MonitorService.secondRing.size());
                    for (int i = 0; i < max; i++) {
                        MonitorService.SecondSample s = MonitorService.secondRing.get(i);
                        String left = "[" + timeFmt.format(new Date(s.timeMs)) + "] " + s.netLabel;
                        String right = "↓" + FormatUtils.formatBytes(s.rxBytes) + " ↑" + FormatUtils.formatBytes(s.txBytes);
                        bodyContainer.addView(makeCardRow(left, right, "#E2E8F0", "#60A5FA"));
                    }
                }
            }
            return;
        }

        String headerText = "AĞ KATEGORİLERİ (" + RANGE_LABELS[selectedRange].toUpperCase(Locale.ROOT)
                + (selectedRange == RANGE_CUSTOM ? " - " + customMinutes + " DK" : "") + ")";
        bodyContainer.addView(makeSectionHeader(headerText));

        Map<String, TrafficDbHelper.BytesPair> totals = TrafficDbHelper.get(this).queryNetworkTotals(startMs, endMs);

        for (String cat : NetworkCategory.ALL) {
            TrafficDbHelper.BytesPair bp = totals.get(cat);
            long rx = bp != null ? bp.rx : 0;
            long tx = bp != null ? bp.tx : 0;
            String right = FormatUtils.formatBytes(rx + tx)
                    + "  (↓" + FormatUtils.formatBytes(rx) + " ↑" + FormatUtils.formatBytes(tx) + ")";
            bodyContainer.addView(makeCardRow(NetworkCategory.label(cat), right, "#FFFFFF",
                    (rx + tx) > 0 ? "#4ADE80" : "#64748B"));
        }
    }

    // --- TAB 2: UYGULAMALAR ---
    private void renderAppsTab() {
        bodyContainer.addView(makeRangeSelectorRow());
        bodyContainer.addView(makeCategoryFilterRow());

        long[] bounds = getRangeBounds(selectedRange);
        long startMs = bounds[0];
        long endMs = bounds[1];

        List<TrafficDbHelper.AppSummary> list = TrafficDbHelper.get(this)
                .queryAppTotals(startMs, endMs, selectedCategoryFilter);

        // Fallback to Android NetworkStatsManager if rootless or DB empty
        if (list.isEmpty() && !MonitorService.rootActive) {
            if (!UsageStatsHelper.hasUsagePermission(this)) {
                bodyContainer.addView(makeInfoCard(
                        "Root'suz modda uygulama harcamalarını görmek için Ayarlar sekmesinden 'Kullanım Erişimi İzni'ni aç."));
                return;
            }
            list = UsageStatsHelper.querySystemAppUsage(this, startMs, endMs, selectedCategoryFilter);
        }

        bodyContainer.addView(makeSectionHeader("UYGULAMA VERİ HARCAMASI (TOPLAM)"));
        if (list.isEmpty()) {
            bodyContainer.addView(makeCardRow("Seçili aralıkta veri kaydı yok", "", "#64748B", "#64748B"));
        } else {
            for (TrafficDbHelper.AppSummary a : list) {
                MonitorService.AppTraffic live = liveAppMap.get(a.uid);
                String left = a.appName;
                if (live != null && live.totalSpeed > 0) {
                    left += "  • CANLI " + FormatUtils.formatSpeed(live.totalSpeed);
                }
                String right = FormatUtils.formatBytes(a.total())
                        + " (↓" + FormatUtils.formatBytes(a.rx) + " ↑" + FormatUtils.formatBytes(a.tx) + ")";
                bodyContainer.addView(makeCardRow(left, right,
                        live != null ? "#4ADE80" : "#FFFFFF", "#38BDF8"));
            }
        }
    }

    // --- TAB 3: AYARLAR ---
    private void renderSettingsTab() {
        bodyContainer.addView(makeSectionHeader("ÇALIŞMA MODU VE İZİNLER"));

        boolean rootPref = Prefs.isRootMode(this);
        bodyContainer.addView(makeSettingButton(
                "Root Modu (Anlık eBPF Takibi): " + (rootPref ? "AÇIK" : "KAPALI (Root'suz)"),
                v -> {
                    Prefs.setRootMode(this, !rootPref);
                    notifyServiceRefresh();
                    renderCurrentTab();
                }));

        boolean hasUsage = UsageStatsHelper.hasUsagePermission(this);
        bodyContainer.addView(makeSettingButton(
                "Kullanım Erişimi İzni (Root'suz Uygulama Takibi): " + (hasUsage ? "VERİLDİ" : "İZİN VER"),
                v -> startActivity(new Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))));

        bodyContainer.addView(makeSectionHeader("GÖRÜNÜM VE BİLDİRİM"));

        boolean notifPopup = Prefs.isNotifOpensPopup(this);
        bodyContainer.addView(makeSettingButton(
                "Bildirime Tıklayınca: " + (notifPopup ? "Minimal Pencere Aç" : "Tam Uygulamayı Aç"),
                v -> {
                    Prefs.setNotifOpensPopup(this, !notifPopup);
                    notifyServiceRefresh();
                    renderCurrentTab();
                }));

        int interval = Prefs.getIntervalSec(this);
        bodyContainer.addView(makeSettingButton(
                "Güncelleme Sıklığı: " + interval + " saniye (Değiştirmek için bas)",
                v -> {
                    int next = interval == 1 ? 2 : (interval == 2 ? 5 : 1);
                    Prefs.setIntervalSec(this, next);
                    notifyServiceRefresh();
                    renderCurrentTab();
                }));

        int sp = Prefs.getOverlayTextSp(this);
        bodyContainer.addView(makeSettingButton(
                "Ekran Üstü Yazı Boyutu: " + sp + " sp (Değiştir)",
                v -> {
                    int next = sp == 10 ? 11 : (sp == 11 ? 13 : 10);
                    Prefs.setOverlayTextSp(this, next);
                    notifyServiceRefresh();
                    renderCurrentTab();
                }));

        int alpha = Prefs.getOverlayAlpha(this);
        bodyContainer.addView(makeSettingButton(
                "Ekran Üstü Şeffaflık: %" + Math.round(alpha * 100f / 255f) + " (Değiştir)",
                v -> {
                    int next = alpha == 210 ? 150 : (alpha == 150 ? 255 : 210);
                    Prefs.setOverlayAlpha(this, next);
                    notifyServiceRefresh();
                    renderCurrentTab();
                }));

        bodyContainer.addView(makeSectionHeader("VERİTABANI"));
        Button btnReset = makeButton("Tüm Kayıtlı Verileri Temizle", "#991B1B");
        btnReset.setOnClickListener(v -> {
            TrafficDbHelper.get(this).clearAll();
            synchronized (MonitorService.secondRing) {
                MonitorService.secondRing.clear();
            }
            Toast.makeText(this, "Tüm geçmiş temizlendi", Toast.LENGTH_SHORT).show();
        });
        bodyContainer.addView(btnReset);
    }

    private void notifyServiceRefresh() {
        if (MonitorService.isRunning) {
            Intent i = new Intent(this, MonitorService.class);
            i.setAction(MonitorService.ACTION_REFRESH_SETTINGS);
            startService(i);
        }
    }

    private View makeRangeSelectorRow() {
        HorizontalScrollView hsv = new HorizontalScrollView(this);
        hsv.setHorizontalScrollBarEnabled(false);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, 4, 0, 10);

        for (int i = 0; i < RANGE_LABELS.length; i++) {
            final int idx = i;
            if (currentTab == TAB_APPS && idx == RANGE_SEC) continue;
            Button chip = makeChip(RANGE_LABELS[i], idx == selectedRange);
            chip.setOnClickListener(v -> {
                if (idx == RANGE_CUSTOM) {
                    promptCustomMinutes();
                } else {
                    selectedRange = idx;
                    renderCurrentTab();
                }
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            lp.setMargins(0, 0, 8, 0);
            row.addView(chip, lp);
        }
        hsv.addView(row);
        return hsv;
    }

    private View makeCategoryFilterRow() {
        HorizontalScrollView hsv = new HorizontalScrollView(this);
        hsv.setHorizontalScrollBarEnabled(false);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, 0, 0, 10);

        String[] keys = new String[NetworkCategory.ALL.length + 1];
        keys[0] = "ALL";
        System.arraycopy(NetworkCategory.ALL, 0, keys, 1, NetworkCategory.ALL.length);

        for (String k : keys) {
            String lbl = k.equals("ALL") ? "Tümü" : NetworkCategory.label(k);
            Button chip = makeChip(lbl, k.equals(selectedCategoryFilter));
            chip.setOnClickListener(v -> {
                selectedCategoryFilter = k;
                renderCurrentTab();
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            lp.setMargins(0, 0, 8, 0);
            row.addView(chip, lp);
        }
        hsv.addView(row);
        return hsv;
    }

    private void promptCustomMinutes() {
        EditText input = new EditText(this);
        input.setInputType(InputType.TYPE_CLASS_NUMBER);
        input.setHint("Dakika (örn: 15, 45, 180)");
        input.setText(String.valueOf(customMinutes));

        new AlertDialog.Builder(this)
                .setTitle("Özel Zaman Aralığı (Son X Dakika)")
                .setView(input)
                .setPositiveButton("Uygula", (d, w) -> {
                    try {
                        int val = Integer.parseInt(input.getText().toString().trim());
                        customMinutes = Math.max(1, val);
                        selectedRange = RANGE_CUSTOM;
                        renderCurrentTab();
                    } catch (Exception ignored) {}
                })
                .setNegativeButton("İptal", null)
                .show();
    }

    private long[] getRangeBounds(int range) {
        long now = System.currentTimeMillis();
        Calendar cal = Calendar.getInstance();
        switch (range) {
            case RANGE_SEC:
                return new long[]{now - 60_000L, now};
            case RANGE_MIN:
                return new long[]{now - 60_000L, now};
            case RANGE_HOUR:
                return new long[]{now - 3600_000L, now};
            case RANGE_DAY:
                cal.set(Calendar.HOUR_OF_DAY, 0);
                cal.set(Calendar.MINUTE, 0);
                cal.set(Calendar.SECOND, 0);
                return new long[]{cal.getTimeInMillis(), now};
            case RANGE_WEEK:
                return new long[]{now - 7L * 24 * 3600_000L, now};
            case RANGE_MONTH:
                return new long[]{now - 30L * 24 * 3600_000L, now};
            case RANGE_YEAR:
                return new long[]{now - 365L * 24 * 3600_000L, now};
            case RANGE_CUSTOM:
                return new long[]{now - customMinutes * 60_000L, now};
            default:
                return new long[]{now - 24 * 3600_000L, now};
        }
    }

    private Button makeButton(String text, String colorHex) {
        Button b = new Button(this);
        b.setText(text);
        b.setTextColor(Color.WHITE);
        b.setAllCaps(false);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.parseColor(colorHex));
        bg.setCornerRadius(16f);
        b.setBackground(bg);
        return b;
    }

    private Button makeSmallTab(String text, boolean active) {
        Button b = new Button(this);
        b.setText(text);
        b.setTextColor(Color.WHITE);
        b.setAllCaps(false);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        b.setPadding(6, 14, 6, 14);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.parseColor(active ? "#0284C7" : "#1E293B"));
        bg.setCornerRadius(14f);
        b.setBackground(bg);
        return b;
    }

    private Button makeChip(String text, boolean active) {
        Button b = new Button(this);
        b.setText(text);
        b.setTextColor(Color.WHITE);
        b.setAllCaps(false);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        b.setPadding(22, 10, 22, 10);
        b.setMinimumHeight(0);
        b.setMinHeight(0);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.parseColor(active ? "#2563EB" : "#1E293B"));
        bg.setCornerRadius(24f);
        b.setBackground(bg);
        return b;
    }

    private View makeSettingButton(String text, View.OnClickListener listener) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(Color.WHITE);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        tv.setPadding(24, 24, 24, 24);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.parseColor("#161D2C"));
        bg.setCornerRadius(14f);
        tv.setBackground(bg);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = 10;
        tv.setLayoutParams(lp);
        tv.setOnClickListener(listener);
        return tv;
    }

    private TextView makeSectionHeader(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(Color.parseColor("#94A3B8"));
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        tv.setTypeface(null, Typeface.BOLD);
        tv.setPadding(0, 14, 0, 8);
        return tv;
    }

    private View makeInfoCard(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(Color.parseColor("#CBD5E1"));
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        tv.setPadding(22, 18, 22, 18);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.parseColor("#172554"));
        bg.setCornerRadius(14f);
        tv.setBackground(bg);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = 10;
        tv.setLayoutParams(lp);
        return tv;
    }

    private View makeCardRow(String left, String right, String leftHex, String rightHex) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(22, 18, 22, 18);

        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.parseColor("#141B29"));
        bg.setCornerRadius(14f);
        row.setBackground(bg);

        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        rlp.bottomMargin = 8;
        row.setLayoutParams(rlp);

        TextView tvL = new TextView(this);
        tvL.setText(left);
        tvL.setTextColor(Color.parseColor(leftHex));
        tvL.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        row.addView(tvL, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        if (!right.isEmpty()) {
            TextView tvR = new TextView(this);
            tvR.setText(right);
            tvR.setTextColor(Color.parseColor(rightHex));
            tvR.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            row.addView(tvR);
        }
        return row;
    }

    @Override
    protected void onResume() {
        super.onResume();
        MonitorService.mainListener = this;
        refreshHeaderButtons();
        renderCurrentTab();
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (MonitorService.mainListener == this) {
            MonitorService.mainListener = null;
        }
    }

    @Override
    public void onLiveUpdate(long totalRx, long totalTx, String netLabel, boolean isRoot, List<MonitorService.AppTraffic> activeApps) {
        tvTotalSpeed.setText("↓ " + FormatUtils.formatSpeed(totalRx) + "   ↑ " + FormatUtils.formatSpeed(totalTx));
        tvStatus.setText("Ağ: " + netLabel + "  •  " + (isRoot ? "Root eBPF Aktif" : "Root'suz Mod"));

        liveAppMap.clear();
        for (MonitorService.AppTraffic a : activeApps) {
            liveAppMap.put(a.uid, a);
        }

        if (currentTab == TAB_LIVE || (currentTab == TAB_PANEL && selectedRange == RANGE_SEC)) {
            renderCurrentTab();
        }
    }
}
