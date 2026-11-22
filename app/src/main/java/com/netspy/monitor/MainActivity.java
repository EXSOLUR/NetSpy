package com.netspy.monitor;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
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
    private static final int TAB_LOG = 3;
    private static final int TAB_SETTINGS = 4;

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
    private final Button[] tabButtons = new Button[5];

    // Persistent filter bars (NEVER rebuilt on click or 1s refresh -> zero scroll jump!)
    private HorizontalScrollView rangeScrollBar;
    private final Button[] rangeChips = new Button[RANGE_LABELS.length];
    private HorizontalScrollView categoryScrollBar;
    private final Map<String, Button> categoryChips = new HashMap<>();

    private ScrollView mainScroll;
    private LinearLayout contentContainer;

    private final Map<Integer, MonitorService.AppTraffic> liveAppMap = new HashMap<>();
    private final SimpleDateFormat timeFmt = new SimpleDateFormat("HH:mm:ss", Locale.US);

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        requestNotifPermission();
        buildRootUi();
        updateFilterBarVisibility();
        renderContentOnly();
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
        root.setPadding(24, 50, 24, 18);

        TextView title = new TextView(this);
        title.setText("NetSpy v3");
        title.setTextColor(Color.WHITE);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 19);
        title.setTypeface(null, Typeface.BOLD);
        root.addView(title);

        tvTotalSpeed = new TextView(this);
        tvTotalSpeed.setText("↓ 0 B/s   ↑ 0 B/s");
        tvTotalSpeed.setTextColor(Color.parseColor("#4ADE80"));
        tvTotalSpeed.setTextSize(TypedValue.COMPLEX_UNIT_SP, 21);
        tvTotalSpeed.setTypeface(null, Typeface.BOLD);
        tvTotalSpeed.setPadding(0, 6, 0, 2);
        root.addView(tvTotalSpeed);

        tvStatus = new TextView(this);
        tvStatus.setText("Durum: " + MonitorService.statusMessage);
        tvStatus.setTextColor(Color.parseColor("#94A3B8"));
        tvStatus.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        tvStatus.setPadding(0, 0, 0, 12);
        root.addView(tvStatus);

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

        // 5 Navigation Tabs
        LinearLayout tabRow = new LinearLayout(this);
        tabRow.setOrientation(LinearLayout.HORIZONTAL);
        tabRow.setPadding(0, 14, 0, 10);
        String[] tabNames = {"Canlı", "7 Ağ", "Uygulama", "Log", "Ayarlar"};
        for (int i = 0; i < 5; i++) {
            final int idx = i;
            Button tb = makeSmallTab(tabNames[i], i == currentTab);
            tb.setOnClickListener(v -> {
                currentTab = idx;
                updateTabHighlights();
                updateFilterBarVisibility();
                mainScroll.scrollTo(0, 0);
                renderContentOnly();
            });
            LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            if (i < 4) tlp.setMargins(0, 0, 5, 0);
            tabRow.addView(tb, tlp);
            tabButtons[i] = tb;
        }
        root.addView(tabRow);

        // Persistent Range Bar
        rangeScrollBar = buildPersistentRangeBar();
        root.addView(rangeScrollBar);

        // Persistent Category Bar
        categoryScrollBar = buildPersistentCategoryBar();
        root.addView(categoryScrollBar);

        // Scrollable Content Area
        mainScroll = new ScrollView(this);
        contentContainer = new LinearLayout(this);
        contentContainer.setOrientation(LinearLayout.VERTICAL);
        mainScroll.addView(contentContainer);
        root.addView(mainScroll, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        setContentView(root);
        refreshHeaderButtons();
    }

    private HorizontalScrollView buildPersistentRangeBar() {
        HorizontalScrollView hsv = new HorizontalScrollView(this);
        hsv.setHorizontalScrollBarEnabled(false);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, 4, 0, 8);

        for (int i = 0; i < RANGE_LABELS.length; i++) {
            final int idx = i;
            Button chip = makeChip(RANGE_LABELS[i], idx == selectedRange);
            chip.setOnClickListener(v -> {
                if (idx == RANGE_CUSTOM) {
                    promptCustomMinutes();
                } else {
                    selectedRange = idx;
                    refreshRangeChipColors();
                    renderContentOnly();
                }
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            lp.setMargins(0, 0, 8, 0);
            row.addView(chip, lp);
            rangeChips[i] = chip;
        }
        hsv.addView(row);
        return hsv;
    }

    private HorizontalScrollView buildPersistentCategoryBar() {
        HorizontalScrollView hsv = new HorizontalScrollView(this);
        hsv.setHorizontalScrollBarEnabled(false);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, 2, 0, 8);

        String[] keys = new String[NetworkCategory.ALL.length + 1];
        keys[0] = "ALL";
        System.arraycopy(NetworkCategory.ALL, 0, keys, 1, NetworkCategory.ALL.length);

        for (String k : keys) {
            final String key = k;
            String lbl = key.equals("ALL") ? "Tümü" : NetworkCategory.label(key);
            Button chip = makeChip(lbl, key.equals(selectedCategoryFilter));
            chip.setOnClickListener(v -> {
                selectedCategoryFilter = key;
                refreshCategoryChipColors();
                renderContentOnly();
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            lp.setMargins(0, 0, 8, 0);
            row.addView(chip, lp);
            categoryChips.put(key, chip);
        }
        hsv.addView(row);
        return hsv;
    }

    private void updateFilterBarVisibility() {
        boolean showRange = (currentTab == TAB_PANEL || currentTab == TAB_APPS);
        rangeScrollBar.setVisibility(showRange ? View.VISIBLE : View.GONE);
        if (rangeChips[RANGE_SEC] != null) {
            rangeChips[RANGE_SEC].setVisibility(currentTab == TAB_APPS ? View.GONE : View.VISIBLE);
            if (currentTab == TAB_APPS && selectedRange == RANGE_SEC) {
                selectedRange = RANGE_DAY;
                refreshRangeChipColors();
            }
        }
        categoryScrollBar.setVisibility(currentTab == TAB_APPS ? View.VISIBLE : View.GONE);
    }

    private void refreshRangeChipColors() {
        for (int i = 0; i < rangeChips.length; i++) {
            GradientDrawable bg = (GradientDrawable) rangeChips[i].getBackground();
            bg.setColor(Color.parseColor(i == selectedRange ? "#2563EB" : "#1E293B"));
        }
    }

    private void refreshCategoryChipColors() {
        for (Map.Entry<String, Button> e : categoryChips.entrySet()) {
            GradientDrawable bg = (GradientDrawable) e.getValue().getBackground();
            bg.setColor(Color.parseColor(e.getKey().equals(selectedCategoryFilter) ? "#2563EB" : "#1E293B"));
        }
    }

    private void updateTabHighlights() {
        for (int i = 0; i < tabButtons.length; i++) {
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

    private void renderContentOnly() {
        contentContainer.removeAllViews();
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
            case TAB_LOG:
                renderLogTab();
                break;
            case TAB_SETTINGS:
                renderSettingsTab();
                break;
        }
    }

    // --- TAB 0: CANLI ---
    private void renderLiveTab() {
        contentContainer.addView(makeSectionHeader("ANLIK AKTİF UYGULAMALAR (ROOT eBPF)"));
        if (!MonitorService.rootActive && MonitorService.isRunning) {
            contentContainer.addView(makeInfoCard(
                    "Root'suz moddasın. Anlık toplam hız ve 7 ağ paneli çalışır. Uygulama harcamaları 'Uygulama' sekmesindedir; saniyelik uygulama hızı için Root gerekir."));
        } else if (MonitorService.lastActiveApps.isEmpty()) {
            contentContainer.addView(makeCardRow("Şu an veri akışı yok", "", "#64748B", "#64748B"));
        } else {
            for (MonitorService.AppTraffic a : MonitorService.lastActiveApps) {
                String right = "↓ " + FormatUtils.formatSpeed(a.rxSpeed) + "  ↑ " + FormatUtils.formatSpeed(a.txSpeed);
                contentContainer.addView(makeCardRow(a.name, right, "#FFFFFF", "#4ADE80"));
            }
        }

        contentContainer.addView(makeSectionHeader("SON 1 SAATTE VERİ HARCAYANLAR (TEKRARSIZ TOPLAM)"));
        long now = System.currentTimeMillis();
        List<TrafficDbHelper.AppSummary> recent = MonitorService.mergeAppSummaries(
                TrafficDbHelper.get(this).queryAppTotals(now - 3600_000L, now, "ALL"),
                UsageStatsHelper.querySystemAppUsage(this, now - 3600_000L, now, "ALL")
        );
        if (recent.isEmpty()) {
            contentContainer.addView(makeCardRow("Son 1 saatte kayıt yok", "", "#64748B", "#64748B"));
        } else {
            int max = Math.min(20, recent.size());
            for (int i = 0; i < max; i++) {
                TrafficDbHelper.AppSummary s = recent.get(i);
                String left = s.appName;
                String right = FormatUtils.formatBytes(s.total());
                contentContainer.addView(makeCardRow(left, right, "#E2E8F0", "#38BDF8"));
            }
        }
    }

    // --- TAB 1: 7 AĞ PANELİ ---
    private void renderPanelTab() {
        long[] bounds = getRangeBounds(selectedRange);
        long startMs = bounds[0];
        long endMs = bounds[1];

        if (selectedRange == RANGE_SEC) {
            contentContainer.addView(makeSectionHeader("SANİYELİK CANLI AKIŞ (SON 60 SANİYE)"));
            synchronized (MonitorService.secondRing) {
                if (MonitorService.secondRing.isEmpty()) {
                    contentContainer.addView(makeCardRow("Henüz saniyelik veri yok", "", "#64748B", "#64748B"));
                } else {
                    int max = Math.min(25, MonitorService.secondRing.size());
                    for (int i = 0; i < max; i++) {
                        MonitorService.SecondSample s = MonitorService.secondRing.get(i);
                        String left = "[" + timeFmt.format(new Date(s.timeMs)) + "] " + s.netLabel;
                        String right = "↓" + FormatUtils.formatBytes(s.rxBytes) + " ↑" + FormatUtils.formatBytes(s.txBytes);
                        contentContainer.addView(makeCardRow(left, right, "#E2E8F0", "#60A5FA"));
                    }
                }
            }
            return;
        }

        TrafficDbHelper db = TrafficDbHelper.get(this);
        TrafficDbHelper.BytesPair dbTot = db.queryDeviceTotal(startMs, endMs);
        TrafficDbHelper.BytesPair sysTot = UsageStatsHelper.querySystemDeviceTotal(this, startMs, endMs, "ALL");
        long totRx = Math.max(dbTot.rx, sysTot.rx);
        long totTx = Math.max(dbTot.tx, sysTot.tx);

        contentContainer.addView(makeTotalHighlightCard(
                "CİHAZ TOPLAM VERİ (" + RANGE_LABELS[selectedRange].toUpperCase(Locale.ROOT)
                        + (selectedRange == RANGE_CUSTOM ? " - " + customMinutes + " DK" : "") + ")",
                totRx, totTx));

        contentContainer.addView(makeSectionHeader("7 AĞ KATEGORİSİ KIRILIMI"));
        Map<String, TrafficDbHelper.BytesPair> totals = db.queryNetworkTotals(startMs, endMs);

        for (String cat : NetworkCategory.ALL) {
            TrafficDbHelper.BytesPair bp = totals.get(cat);
            long rx = bp != null ? bp.rx : 0;
            long tx = bp != null ? bp.tx : 0;
            // For Wi-Fi / Mobile, also consider system stats if DB is smaller
            if (cat.equals(NetworkCategory.WIFI) || cat.equals(NetworkCategory.MOBILE)) {
                TrafficDbHelper.BytesPair sb = UsageStatsHelper.querySystemDeviceTotal(this, startMs, endMs, cat);
                rx = Math.max(rx, sb.rx);
                tx = Math.max(tx, sb.tx);
            }
            String right = FormatUtils.formatBytes(rx + tx)
                    + "  (↓" + FormatUtils.formatBytes(rx) + " ↑" + FormatUtils.formatBytes(tx) + ")";
            contentContainer.addView(makeCardRow(NetworkCategory.label(cat), right, "#FFFFFF",
                    (rx + tx) > 0 ? "#4ADE80" : "#64748B"));
        }
    }

    // --- TAB 2: UYGULAMALAR ---
    private void renderAppsTab() {
        long[] bounds = getRangeBounds(selectedRange);
        long startMs = bounds[0];
        long endMs = bounds[1];

        TrafficDbHelper db = TrafficDbHelper.get(this);

        // Device total for selected filter
        long totRx = 0, totTx = 0;
        if (selectedCategoryFilter.equals("ALL")) {
            TrafficDbHelper.BytesPair dbTot = db.queryDeviceTotal(startMs, endMs);
            TrafficDbHelper.BytesPair sysTot = UsageStatsHelper.querySystemDeviceTotal(this, startMs, endMs, "ALL");
            totRx = Math.max(dbTot.rx, sysTot.rx);
            totTx = Math.max(dbTot.tx, sysTot.tx);
        } else {
            Map<String, TrafficDbHelper.BytesPair> map = db.queryNetworkTotals(startMs, endMs);
            TrafficDbHelper.BytesPair bp = map.get(selectedCategoryFilter);
            if (bp != null) {
                totRx = bp.rx;
                totTx = bp.tx;
            }
            if (UsageStatsHelper.supportsCategory(selectedCategoryFilter)) {
                TrafficDbHelper.BytesPair sysTot = UsageStatsHelper.querySystemDeviceTotal(this, startMs, endMs, selectedCategoryFilter);
                totRx = Math.max(totRx, sysTot.rx);
                totTx = Math.max(totTx, sysTot.tx);
            }
        }

        String filterTitle = selectedCategoryFilter.equals("ALL") ? "TÜM AĞLAR" : NetworkCategory.label(selectedCategoryFilter).toUpperCase(Locale.ROOT);
        contentContainer.addView(makeTotalHighlightCard("TOPLAM VERİ (" + filterTitle + ")", totRx, totTx));

        List<TrafficDbHelper.AppSummary> dbList = db.queryAppTotals(startMs, endMs, selectedCategoryFilter);
        List<TrafficDbHelper.AppSummary> sysList = UsageStatsHelper.supportsCategory(selectedCategoryFilter)
                ? UsageStatsHelper.querySystemAppUsage(this, startMs, endMs, selectedCategoryFilter)
                : null;

        List<TrafficDbHelper.AppSummary> merged = MonitorService.mergeAppSummaries(dbList, sysList);

        if (merged.isEmpty() && !UsageStatsHelper.hasUsagePermission(this) && !MonitorService.rootActive) {
            contentContainer.addView(makeInfoCard(
                    "Uygulama harcamalarını görmek için Ayarlar sekmesinden 'Kullanım Erişimi İzni'ni aç."));
            return;
        }

        contentContainer.addView(makeSectionHeader("UYGULAMA VERİ HARCAMASI"));
        if (merged.isEmpty()) {
            contentContainer.addView(makeCardRow("Seçili aralık / kategoride veri kaydı yok", "", "#64748B", "#64748B"));
        } else {
            for (TrafficDbHelper.AppSummary a : merged) {
                MonitorService.AppTraffic live = liveAppMap.get(a.uid);
                String left = a.appName;
                if (live != null && live.totalSpeed > 0) {
                    left += "  • " + FormatUtils.formatSpeed(live.totalSpeed);
                }
                String right = FormatUtils.formatBytes(a.total())
                        + " (↓" + FormatUtils.formatBytes(a.rx) + " ↑" + FormatUtils.formatBytes(a.tx) + ")";
                contentContainer.addView(makeCardRow(left, right,
                        live != null ? "#4ADE80" : "#FFFFFF", "#38BDF8"));
            }
        }
    }

    // --- TAB 3: LOG PANELİ ---
    private void renderLogTab() {
        LinearLayout btnRow = new LinearLayout(this);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        btnRow.setPadding(0, 6, 0, 12);

        Button btnDiag = makeButton("eBPF Teşhis Al", "#0284C7");
        btnDiag.setOnClickListener(v -> {
            Intent i = new Intent(this, MonitorService.class);
            i.setAction(MonitorService.ACTION_RUN_DIAG);
            startService(i);
            Toast.makeText(this, "Teşhis alınıyor (2 sn)...", Toast.LENGTH_SHORT).show();
            contentContainer.postDelayed(this::renderContentOnly, 1800);
        });

        Button btnCopy = makeButton("Kopyala", "#16A34A");
        btnCopy.setOnClickListener(v -> {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText("NetSpyLog", DebugLog.dumpAll()));
                Toast.makeText(this, "Loglar panoya kopyalandı", Toast.LENGTH_SHORT).show();
            }
        });

        Button btnClr = makeButton("Temizle", "#991B1B");
        btnClr.setOnClickListener(v -> {
            DebugLog.clear();
            renderContentOnly();
        });

        LinearLayout.LayoutParams p1 = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.3f);
        p1.setMargins(0, 0, 8, 0);
        LinearLayout.LayoutParams p2 = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        p2.setMargins(0, 0, 8, 0);
        LinearLayout.LayoutParams p3 = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 0.9f);
        btnRow.addView(btnDiag, p1);
        btnRow.addView(btnCopy, p2);
        btnRow.addView(btnClr, p3);
        contentContainer.addView(btnRow);

        contentContainer.addView(makeSectionHeader("CANLI TEŞHİS LOGLARI"));
        List<String> lines = DebugLog.snapshot();
        if (lines.isEmpty()) {
            contentContainer.addView(makeCardRow("Henüz log yok. 'eBPF Teşhis Al' butonuna bas.", "", "#64748B", "#64748B"));
        } else {
            TextView tv = new TextView(this);
            StringBuilder sb = new StringBuilder();
            for (String s : lines) {
                sb.append(s).append("\n");
            }
            tv.setText(sb.toString());
            tv.setTextColor(Color.parseColor("#CBD5E1"));
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
            tv.setTypeface(Typeface.MONOSPACE);
            tv.setPadding(18, 16, 18, 16);
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(Color.parseColor("#0F172A"));
            bg.setCornerRadius(12f);
            tv.setBackground(bg);
            contentContainer.addView(tv);
        }
    }

    // --- TAB 4: AYARLAR ---
    private void renderSettingsTab() {
        contentContainer.addView(makeSectionHeader("ÇALIŞMA MODU VE İZİNLER"));

        boolean rootPref = Prefs.isRootMode(this);
        contentContainer.addView(makeSettingButton(
                "Root Modu (Anlık eBPF Takibi): " + (rootPref ? "AÇIK" : "KAPALI (Root'suz)"),
                v -> {
                    Prefs.setRootMode(this, !rootPref);
                    notifyServiceRefresh();
                    renderContentOnly();
                }));

        boolean hasUsage = UsageStatsHelper.hasUsagePermission(this);
        contentContainer.addView(makeSettingButton(
                "Kullanım Erişimi İzni (Sistem Geçmişi): " + (hasUsage ? "VERİLDİ" : "İZİN VER"),
                v -> startActivity(new Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))));

        contentContainer.addView(makeSectionHeader("GÖRÜNÜM VE BİLDİRİM"));

        boolean notifPopup = Prefs.isNotifOpensPopup(this);
        contentContainer.addView(makeSettingButton(
                "Bildirime Tıklayınca: " + (notifPopup ? "Ekran Üstü Minimal Pencere" : "Tam Uygulama"),
                v -> {
                    Prefs.setNotifOpensPopup(this, !notifPopup);
                    notifyServiceRefresh();
                    renderContentOnly();
                }));

        int interval = Prefs.getIntervalSec(this);
        contentContainer.addView(makeSettingButton(
                "Güncelleme Sıklığı: " + interval + " saniye (Değiştir)",
                v -> {
                    int next = interval == 1 ? 2 : (interval == 2 ? 5 : 1);
                    Prefs.setIntervalSec(this, next);
                    notifyServiceRefresh();
                    renderContentOnly();
                }));

        int sp = Prefs.getOverlayTextSp(this);
        contentContainer.addView(makeSettingButton(
                "Ekran Üstü Yazı Boyutu: " + sp + " sp (Değiştir)",
                v -> {
                    int next = sp == 10 ? 11 : (sp == 11 ? 13 : 10);
                    Prefs.setOverlayTextSp(this, next);
                    notifyServiceRefresh();
                    renderContentOnly();
                }));

        int alpha = Prefs.getOverlayAlpha(this);
        contentContainer.addView(makeSettingButton(
                "Ekran Üstü Şeffaflık: %" + Math.round(alpha * 100f / 255f) + " (Değiştir)",
                v -> {
                    int next = alpha == 210 ? 150 : (alpha == 150 ? 255 : 210);
                    Prefs.setOverlayAlpha(this, next);
                    notifyServiceRefresh();
                    renderContentOnly();
                }));

        contentContainer.addView(makeSectionHeader("VERİTABANI"));
        Button btnReset = makeButton("Tüm Kayıtlı Verileri Temizle", "#991B1B");
        btnReset.setOnClickListener(v -> {
            TrafficDbHelper.get(this).clearAll();
            synchronized (MonitorService.secondRing) {
                MonitorService.secondRing.clear();
            }
            Toast.makeText(this, "Yerel veritabanı temizlendi", Toast.LENGTH_SHORT).show();
        });
        contentContainer.addView(btnReset);
    }

    private void notifyServiceRefresh() {
        if (MonitorService.isRunning) {
            Intent i = new Intent(this, MonitorService.class);
            i.setAction(MonitorService.ACTION_REFRESH_SETTINGS);
            startService(i);
        }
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
                        refreshRangeChipColors();
                        renderContentOnly();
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

    private View makeTotalHighlightCard(String label, long rx, long tx) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(24, 20, 24, 20);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.parseColor("#172554"));
        bg.setCornerRadius(16f);
        bg.setStroke(2, Color.parseColor("#2563EB"));
        box.setBackground(bg);

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = 4;
        lp.bottomMargin = 10;
        box.setLayoutParams(lp);

        TextView t1 = new TextView(this);
        t1.setText(label);
        t1.setTextColor(Color.parseColor("#93C5FD"));
        t1.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        t1.setTypeface(null, Typeface.BOLD);
        box.addView(t1);

        TextView t2 = new TextView(this);
        t2.setText(FormatUtils.formatBytes(rx + tx));
        t2.setTextColor(Color.WHITE);
        t2.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22);
        t2.setTypeface(null, Typeface.BOLD);
        t2.setPadding(0, 4, 0, 2);
        box.addView(t2);

        TextView t3 = new TextView(this);
        t3.setText("İndirme: ↓ " + FormatUtils.formatBytes(rx) + "    Yükleme: ↑ " + FormatUtils.formatBytes(tx));
        t3.setTextColor(Color.parseColor("#CBD5E1"));
        t3.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        box.addView(t3);

        return box;
    }

    private Button makeButton(String text, String colorHex) {
        Button b = new Button(this);
        b.setText(text);
        b.setTextColor(Color.WHITE);
        b.setAllCaps(false);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.parseColor(colorHex));
        bg.setCornerRadius(14f);
        b.setBackground(bg);
        return b;
    }

    private Button makeSmallTab(String text, boolean active) {
        Button b = new Button(this);
        b.setText(text);
        b.setTextColor(Color.WHITE);
        b.setAllCaps(false);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        b.setPadding(4, 14, 4, 14);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.parseColor(active ? "#0284C7" : "#1E293B"));
        bg.setCornerRadius(12f);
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
        tv.setPadding(24, 22, 24, 22);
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
        tv.setPadding(0, 12, 0, 8);
        return tv;
    }

    private View makeInfoCard(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(Color.parseColor("#CBD5E1"));
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        tv.setPadding(22, 16, 22, 16);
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
        row.setPadding(22, 16, 22, 16);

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
        renderContentOnly();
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

        // Update live data every second on all data tabs (never resets filter bars or Settings!)
        if (currentTab == TAB_LIVE || currentTab == TAB_PANEL || currentTab == TAB_APPS || currentTab == TAB_LOG) {
            renderContentOnly();
        }
    }
}
