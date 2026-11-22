package com.netspy.monitor;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.DatePickerDialog;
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
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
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
    private static final int TAB_NET = 1;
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
    private static final String[] TAB_NAMES = {"Canlı", "Ağ Verisi", "Uygulama", "Log", "Ayarlar"};

    private int currentTab = TAB_LIVE;
    private int selectedRange = RANGE_DAY;
    private String selectedCategoryFilter = "ALL";

    private long customStartMs = System.currentTimeMillis() - 3600_000L;
    private long customEndMs = System.currentTimeMillis();

    private TextView tvTotalSpeed;
    private TextView tvStatus;
    private Button btnStartStop;
    private Button btnOverlay;
    private final Button[] tabButtons = new Button[5];

    private LinearLayout filterPanelContainer;
    private LinearLayout rangeSectionBlock;
    private final Button[] rangeButtons = new Button[RANGE_LABELS.length];
    private LinearLayout categorySectionBlock;
    private final Map<String, Button> categoryButtons = new HashMap<>();

    private ScrollView mainScroll;
    private LinearLayout contentContainer;

    private final Map<Integer, MonitorService.AppTraffic> liveAppMap = new HashMap<>();
    private final SimpleDateFormat timeFmt = new SimpleDateFormat("HH:mm:ss", Locale.US);
    private final SimpleDateFormat dateFmt = new SimpleDateFormat("dd.MM.yyyy", Locale.US);
    private final SimpleDateFormat fullFmt = new SimpleDateFormat("dd.MM HH:mm:ss", Locale.US);

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        DebugLog.installCrashHandler();
        DebugLog.add("UI", "MainActivity acildi (v5.0)");
        requestNotifPermission();
        buildRootUi();
        updateGridVisibility();
        renderContentOnly();
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private int getStatusBarHeight() {
        int resId = getResources().getIdentifier("status_bar_height", "dimen", "android");
        if (resId > 0) return getResources().getDimensionPixelSize(resId);
        return dp(28);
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
        root.setPadding(dp(12), getStatusBarHeight() + dp(10), dp(12), dp(10));

        // Top compact header row
        LinearLayout headerRow = new LinearLayout(this);
        headerRow.setOrientation(LinearLayout.HORIZONTAL);
        headerRow.setGravity(Gravity.CENTER_VERTICAL);

        TextView title = new TextView(this);
        title.setText("NetSpy v5");
        title.setTextColor(Color.WHITE);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        title.setTypeface(null, Typeface.BOLD);
        headerRow.addView(title);

        tvTotalSpeed = new TextView(this);
        tvTotalSpeed.setText("↓ 0 B/s   ↑ 0 B/s");
        tvTotalSpeed.setTextColor(Color.parseColor("#4ADE80"));
        tvTotalSpeed.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        tvTotalSpeed.setTypeface(null, Typeface.BOLD);
        tvTotalSpeed.setGravity(Gravity.END);
        headerRow.addView(tvTotalSpeed, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        root.addView(headerRow);

        tvStatus = new TextView(this);
        tvStatus.setText("Durum: " + MonitorService.statusMessage);
        tvStatus.setTextColor(Color.parseColor("#94A3B8"));
        tvStatus.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        tvStatus.setPadding(0, dp(2), 0, dp(8));
        root.addView(tvStatus);

        // Start/Stop + Overlay buttons
        LinearLayout ctrlRow = new LinearLayout(this);
        ctrlRow.setOrientation(LinearLayout.HORIZONTAL);

        btnStartStop = makeButton("Başlat", "#2563EB");
        btnStartStop.setOnClickListener(v -> {
            Intent i = new Intent(this, MonitorService.class);
            if (MonitorService.isRunning) {
                DebugLog.add("UI", "Durdur butonuna basildi");
                i.setAction(MonitorService.ACTION_STOP);
                startService(i);
            } else {
                DebugLog.add("UI", "Baslat butonuna basildi");
                i.setAction(MonitorService.ACTION_START);
                startForegroundService(i);
            }
            root.postDelayed(this::refreshHeaderButtons, 250);
        });

        btnOverlay = makeButton("Ekran Üstü: Kapalı", "#1E293B");
        btnOverlay.setOnClickListener(v -> {
            if (!Settings.canDrawOverlays(this)) {
                DebugLog.warn("PERM", "Overlay izni istendi");
                Toast.makeText(this, "Üstte gösterme iznini aç", Toast.LENGTH_LONG).show();
                startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:" + getPackageName())));
                return;
            }
            DebugLog.add("UI", "Ekran ustu toggle tiklandi");
            Intent i = new Intent(this, MonitorService.class);
            i.setAction(MonitorService.ACTION_TOGGLE_OVERLAY);
            startForegroundService(i);
            root.postDelayed(this::refreshHeaderButtons, 250);
        });

        LinearLayout.LayoutParams lp1 = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        lp1.setMargins(0, 0, dp(6), 0);
        LinearLayout.LayoutParams lp2 = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        ctrlRow.addView(btnStartStop, lp1);
        ctrlRow.addView(btnOverlay, lp2);
        root.addView(ctrlRow);

        // 5 Navigation Tabs
        LinearLayout tabRow = new LinearLayout(this);
        tabRow.setOrientation(LinearLayout.HORIZONTAL);
        tabRow.setPadding(0, dp(10), 0, dp(8));
        for (int i = 0; i < 5; i++) {
            final int idx = i;
            Button tb = makeSmallTab(TAB_NAMES[i], i == currentTab);
            tb.setOnClickListener(v -> {
                currentTab = idx;
                DebugLog.add("UI", "Sekme degisti -> " + TAB_NAMES[idx]);
                updateTabHighlights();
                updateGridVisibility();
                mainScroll.scrollTo(0, 0);
                renderContentOnly();
            });
            LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            if (i < 4) tlp.setMargins(0, 0, dp(4), 0);
            tabRow.addView(tb, tlp);
            tabButtons[i] = tb;
        }
        root.addView(tabRow);

        // Prominent divider line below main tabs
        root.addView(makeDividerLine("#334155", 2, 0, 6));

        // Grouped Filter Panel (distinct visual card with clear dividers between ZAMAN ARALIĞI and AĞ FİLTRESİ)
        filterPanelContainer = new LinearLayout(this);
        filterPanelContainer.setOrientation(LinearLayout.VERTICAL);
        filterPanelContainer.setPadding(dp(8), dp(6), dp(8), dp(8));
        GradientDrawable fpBg = new GradientDrawable();
        fpBg.setColor(Color.parseColor("#111827"));
        fpBg.setCornerRadius(dp(12));
        fpBg.setStroke(dp(1), Color.parseColor("#243044"));
        filterPanelContainer.setBackground(fpBg);
        LinearLayout.LayoutParams fplp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        fplp.bottomMargin = dp(8);
        filterPanelContainer.setLayoutParams(fplp);

        rangeSectionBlock = buildRangeSection();
        filterPanelContainer.addView(rangeSectionBlock);

        categorySectionBlock = buildCategorySection();
        filterPanelContainer.addView(categorySectionBlock);

        root.addView(filterPanelContainer);

        mainScroll = new ScrollView(this);
        contentContainer = new LinearLayout(this);
        contentContainer.setOrientation(LinearLayout.VERTICAL);
        mainScroll.addView(contentContainer);
        root.addView(mainScroll, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        setContentView(root);
        refreshHeaderButtons();
    }

    private View makeDividerLine(String colorHex, int heightDp, int topDp, int bottomDp) {
        View line = new View(this);
        line.setBackgroundColor(Color.parseColor(colorHex));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(heightDp));
        lp.topMargin = dp(topDp);
        lp.bottomMargin = dp(bottomDp);
        line.setLayoutParams(lp);
        return line;
    }

    private LinearLayout buildRangeSection() {
        LinearLayout sec = new LinearLayout(this);
        sec.setOrientation(LinearLayout.VERTICAL);

        TextView lbl = new TextView(this);
        lbl.setText("ZAMAN ARALIĞI");
        lbl.setTextColor(Color.parseColor("#60A5FA"));
        lbl.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        lbl.setTypeface(null, Typeface.BOLD);
        lbl.setPadding(dp(2), 0, 0, dp(4));
        sec.addView(lbl);

        LinearLayout row1 = new LinearLayout(this);
        row1.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout row2 = new LinearLayout(this);
        row2.setOrientation(LinearLayout.HORIZONTAL);
        row2.setPadding(0, dp(4), 0, 0);

        for (int i = 0; i < RANGE_LABELS.length; i++) {
            final int idx = i;
            Button b = makeGridChip(RANGE_LABELS[i], idx == selectedRange);
            b.setOnClickListener(v -> {
                if (idx == RANGE_CUSTOM) {
                    openCustomDateTimePicker();
                } else {
                    selectedRange = idx;
                    DebugLog.add("UI", "Zaman araligi -> " + RANGE_LABELS[idx]);
                    refreshRangeColors();
                    renderContentOnly();
                }
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            if (i % 4 != 3) lp.setMargins(0, 0, dp(4), 0);
            if (i < 4) row1.addView(b, lp);
            else row2.addView(b, lp);
            rangeButtons[i] = b;
        }
        sec.addView(row1);
        sec.addView(row2);
        return sec;
    }

    private LinearLayout buildCategorySection() {
        LinearLayout sec = new LinearLayout(this);
        sec.setOrientation(LinearLayout.VERTICAL);

        // Clear divider separating Zaman Aralığı from Ağ Filtresi
        sec.addView(makeDividerLine("#2E3B52", 1, 8, 6));

        TextView lbl = new TextView(this);
        lbl.setText("AĞ FİLTRESİ");
        lbl.setTextColor(Color.parseColor("#2DD4BF"));
        lbl.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        lbl.setTypeface(null, Typeface.BOLD);
        lbl.setPadding(dp(2), 0, 0, dp(4));
        sec.addView(lbl);

        String[] keys = new String[NetworkCategory.ALL.length + 1];
        keys[0] = "ALL";
        System.arraycopy(NetworkCategory.ALL, 0, keys, 1, NetworkCategory.ALL.length);

        LinearLayout row1 = new LinearLayout(this);
        row1.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout row2 = new LinearLayout(this);
        row2.setOrientation(LinearLayout.HORIZONTAL);
        row2.setPadding(0, dp(4), 0, 0);

        for (int i = 0; i < keys.length; i++) {
            final String key = keys[i];
            String lblTxt = key.equals("ALL") ? "Tümü" : NetworkCategory.shortLabel(key);
            Button b = makeGridChip(lblTxt, key.equals(selectedCategoryFilter));
            b.setOnClickListener(v -> {
                selectedCategoryFilter = key;
                DebugLog.add("UI", "Ag filtresi -> " + key);
                refreshCategoryColors();
                renderContentOnly();
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            if (i % 4 != 3) lp.setMargins(0, 0, dp(4), 0);
            if (i < 4) row1.addView(b, lp);
            else row2.addView(b, lp);
            categoryButtons.put(key, b);
        }
        sec.addView(row1);
        sec.addView(row2);
        return sec;
    }

    private void updateGridVisibility() {
        boolean showPanel = (currentTab == TAB_NET || currentTab == TAB_APPS);
        filterPanelContainer.setVisibility(showPanel ? View.VISIBLE : View.GONE);

        if (rangeButtons[RANGE_SEC] != null) {
            rangeButtons[RANGE_SEC].setVisibility(currentTab == TAB_NET ? View.GONE : View.VISIBLE);
            if (currentTab == TAB_NET && selectedRange == RANGE_SEC) {
                selectedRange = RANGE_DAY;
                refreshRangeColors();
            }
        }
        categorySectionBlock.setVisibility(currentTab == TAB_APPS ? View.VISIBLE : View.GONE);
    }

    private void refreshRangeColors() {
        for (int i = 0; i < rangeButtons.length; i++) {
            GradientDrawable bg = (GradientDrawable) rangeButtons[i].getBackground();
            bg.setColor(Color.parseColor(i == selectedRange ? "#2563EB" : "#1E293B"));
        }
    }

    private void refreshCategoryColors() {
        for (Map.Entry<String, Button> e : categoryButtons.entrySet()) {
            GradientDrawable bg = (GradientDrawable) e.getValue().getBackground();
            bg.setColor(Color.parseColor(e.getKey().equals(selectedCategoryFilter) ? "#0D9488" : "#1E293B"));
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
            case TAB_LIVE: renderLiveTab(); break;
            case TAB_NET: renderNetTab(); break;
            case TAB_APPS: renderAppsTab(); break;
            case TAB_LOG: renderLogTab(); break;
            case TAB_SETTINGS: renderSettingsTab(); break;
        }
    }

    // --- TAB 0: CANLI ---
    private void renderLiveTab() {
        contentContainer.addView(makeSectionHeader("SON 1 DAKİKA & ŞU AN AKTİF (ROOT eBPF)"));
        if (!MonitorService.rootActive && MonitorService.isRunning) {
            contentContainer.addView(makeInfoCard(
                    "Root'suz moddasın. Anlık uygulama takibi için Ayarlar'dan Root Modu anahtarını aç."));
        } else {
            List<MonitorService.LastMinApp> lastMin = MonitorService.computeLastMinuteApps();
            if (lastMin.isEmpty()) {
                contentContainer.addView(makeCardRow("Son 1 dakikada aktif uygulama yok", "", "#64748B", "#64748B"));
            } else {
                for (MonitorService.LastMinApp a : lastMin) {
                    String left = a.liveSpeed > 0 ? ("● " + a.name) : a.name;
                    String right = FormatUtils.formatBytes(a.total60()) + " (son 1 dk)";
                    if (a.liveSpeed > 0) {
                        right = FormatUtils.formatSpeed(a.liveSpeed) + "  •  " + FormatUtils.formatBytes(a.total60());
                    }
                    contentContainer.addView(makeCardRow(left, right,
                            a.liveSpeed > 0 ? "#4ADE80" : "#FFFFFF",
                            a.liveSpeed > 0 ? "#4ADE80" : "#38BDF8"));
                }
            }
        }

        contentContainer.addView(makeSectionHeader("SON 1 SAATTE VERİ HARCAYANLAR"));
        long now = System.currentTimeMillis();
        List<TrafficDbHelper.AppSummary> recent = MonitorService.mergeAppSummaries(
                TrafficDbHelper.get(this).queryAppTotals(now - 3600_000L, now, "ALL", false),
                UsageStatsHelper.querySystemAppUsage(this, now - 3600_000L, now, "ALL")
        );
        if (recent.isEmpty()) {
            contentContainer.addView(makeCardRow("Son 1 saatte kayıt yok", "", "#64748B", "#64748B"));
        } else {
            int max = Math.min(18, recent.size());
            for (int i = 0; i < max; i++) {
                TrafficDbHelper.AppSummary s = recent.get(i);
                contentContainer.addView(makeCardRow(s.appName, FormatUtils.formatBytes(s.total()), "#E2E8F0", "#60A5FA"));
            }
        }
    }

    // --- TAB 1: AĞ VERİSİ ---
    private void renderNetTab() {
        long[] bounds = getRangeBounds(selectedRange);
        long startMs = bounds[0];
        long endMs = bounds[1];
        boolean exactSec = (selectedRange == RANGE_CUSTOM || selectedRange == RANGE_MIN);

        TrafficDbHelper db = TrafficDbHelper.get(this);
        TrafficDbHelper.BytesPair dbTot = db.queryDeviceTotal(startMs, endMs, exactSec);
        TrafficDbHelper.BytesPair sysTot = UsageStatsHelper.querySystemDeviceTotal(this, startMs, endMs, "ALL");
        long totRx = exactSec ? dbTot.rx : Math.max(dbTot.rx, sysTot.rx);
        long totTx = exactSec ? dbTot.tx : Math.max(dbTot.tx, sysTot.tx);

        String subTitle = selectedRange == RANGE_CUSTOM
                ? (fullFmt.format(new Date(startMs)) + " → " + fullFmt.format(new Date(endMs)))
                : RANGE_LABELS[selectedRange].toUpperCase(Locale.ROOT);
        contentContainer.addView(makeTotalHighlightCard("CİHAZ TOPLAM VERİ (" + subTitle + ")", totRx, totTx));

        contentContainer.addView(makeSectionHeader("AĞ KATEGORİLERİ"));
        Map<String, TrafficDbHelper.BytesPair> totals = db.queryNetworkTotals(startMs, endMs, exactSec);

        for (String cat : NetworkCategory.ALL) {
            TrafficDbHelper.BytesPair bp = totals.get(cat);
            long rx = bp != null ? bp.rx : 0;
            long tx = bp != null ? bp.tx : 0;
            if (!exactSec && (cat.equals(NetworkCategory.WIFI) || cat.equals(NetworkCategory.MOBILE))) {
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

    // --- TAB 2: UYGULAMA ---
    private void renderAppsTab() {
        if (selectedRange == RANGE_SEC) {
            contentContainer.addView(makeSectionHeader("SANİYELİK UYGULAMA AKIŞI (SON 60 SANİYE)"));
            synchronized (MonitorService.appSecondRing) {
                if (MonitorService.appSecondRing.isEmpty()) {
                    contentContainer.addView(makeCardRow("Son 60 saniyede veri akışı yok", "", "#64748B", "#64748B"));
                } else {
                    int max = Math.min(40, MonitorService.appSecondRing.size());
                    for (int i = 0; i < max; i++) {
                        MonitorService.AppSecondRecord r = MonitorService.appSecondRing.get(i);
                        String left = "[" + timeFmt.format(new Date(r.timeMs)) + "] " + r.appName;
                        String right = "↓" + FormatUtils.formatBytes(r.rxBytes) + " ↑" + FormatUtils.formatBytes(r.txBytes);
                        contentContainer.addView(makeCardRow(left, right, "#E2E8F0", "#4ADE80"));
                    }
                }
            }
            return;
        }

        long[] bounds = getRangeBounds(selectedRange);
        long startMs = bounds[0];
        long endMs = bounds[1];
        boolean exactSec = (selectedRange == RANGE_CUSTOM || selectedRange == RANGE_MIN);

        TrafficDbHelper db = TrafficDbHelper.get(this);

        long totRx = 0, totTx = 0;
        if (selectedCategoryFilter.equals("ALL")) {
            TrafficDbHelper.BytesPair dbTot = db.queryDeviceTotal(startMs, endMs, exactSec);
            TrafficDbHelper.BytesPair sysTot = exactSec
                    ? new TrafficDbHelper.BytesPair(0, 0)
                    : UsageStatsHelper.querySystemDeviceTotal(this, startMs, endMs, "ALL");
            totRx = Math.max(dbTot.rx, sysTot.rx);
            totTx = Math.max(dbTot.tx, sysTot.tx);
        } else {
            Map<String, TrafficDbHelper.BytesPair> map = db.queryNetworkTotals(startMs, endMs, exactSec);
            TrafficDbHelper.BytesPair bp = map.get(selectedCategoryFilter);
            if (bp != null) { totRx = bp.rx; totTx = bp.tx; }
            if (!exactSec && UsageStatsHelper.supportsCategory(selectedCategoryFilter)) {
                TrafficDbHelper.BytesPair sysTot = UsageStatsHelper.querySystemDeviceTotal(this, startMs, endMs, selectedCategoryFilter);
                totRx = Math.max(totRx, sysTot.rx);
                totTx = Math.max(totTx, sysTot.tx);
            }
        }

        String filterTitle = selectedCategoryFilter.equals("ALL") ? "TÜM AĞLAR" : NetworkCategory.label(selectedCategoryFilter).toUpperCase(Locale.ROOT);
        String rangeInfo = selectedRange == RANGE_CUSTOM
                ? (fullFmt.format(new Date(startMs)) + " → " + fullFmt.format(new Date(endMs)))
                : RANGE_LABELS[selectedRange].toUpperCase(Locale.ROOT);
        contentContainer.addView(makeTotalHighlightCard(filterTitle + " • " + rangeInfo, totRx, totTx));

        List<TrafficDbHelper.AppSummary> dbList = db.queryAppTotals(startMs, endMs, selectedCategoryFilter, exactSec);
        List<TrafficDbHelper.AppSummary> sysList = (!exactSec && UsageStatsHelper.supportsCategory(selectedCategoryFilter))
                ? UsageStatsHelper.querySystemAppUsage(this, startMs, endMs, selectedCategoryFilter)
                : null;
        List<TrafficDbHelper.AppSummary> merged = MonitorService.mergeAppSummaries(dbList, sysList);

        contentContainer.addView(makeSectionHeader("UYGULAMA VERİ HARCAMASI"));
        if (merged.isEmpty()) {
            contentContainer.addView(makeCardRow("Seçili aralık / kategoride veri kaydı yok", "", "#64748B", "#64748B"));
        } else {
            long denom = Math.max(1L, totRx + totTx);
            for (TrafficDbHelper.AppSummary a : merged) {
                MonitorService.AppTraffic live = liveAppMap.get(a.uid);
                int pct = (int) Math.min(100, Math.round(a.total() * 100.0 / denom));
                String left = a.appName + " (%" + pct + ")";
                if (live != null && live.totalSpeed > 0) {
                    left += "  ● " + FormatUtils.formatSpeed(live.totalSpeed);
                }
                String right = FormatUtils.formatBytes(a.total());
                contentContainer.addView(makeCardRow(left, right,
                        live != null ? "#4ADE80" : "#FFFFFF", "#38BDF8"));
            }
        }
    }

    // --- TAB 3: LOG (Developer / Error / Event Diagnostics) ---
    private void renderLogTab() {
        LinearLayout row1 = new LinearLayout(this);
        row1.setOrientation(LinearLayout.HORIZONTAL);
        row1.setPadding(0, dp(2), 0, dp(6));

        Button btnDiag = makeButton("Sistem Teşhisi Ekle", "#0284C7");
        btnDiag.setOnClickListener(v -> {
            Intent i = new Intent(this, MonitorService.class);
            i.setAction(MonitorService.ACTION_RUN_DIAG);
            startService(i);
            Toast.makeText(this, "Teşhis alınıyor...", Toast.LENGTH_SHORT).show();
            contentContainer.postDelayed(this::renderContentOnly, 1200);
        });

        Button btnExport = makeButton("Download'a Kaydet (.log)", "#16A34A");
        btnExport.setOnClickListener(v -> {
            String saved = DebugLog.exportToDownloads(this);
            if (saved != null) {
                Toast.makeText(this, "Kaydedildi: Download/" + saved, Toast.LENGTH_LONG).show();
            } else {
                Toast.makeText(this, "Kaydetme başarısız oldu", Toast.LENGTH_SHORT).show();
            }
            renderContentOnly();
        });

        LinearLayout.LayoutParams p1 = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        p1.setMargins(0, 0, dp(6), 0);
        LinearLayout.LayoutParams p2 = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.3f);
        row1.addView(btnDiag, p1);
        row1.addView(btnExport, p2);
        contentContainer.addView(row1);

        LinearLayout row2 = new LinearLayout(this);
        row2.setOrientation(LinearLayout.HORIZONTAL);
        row2.setPadding(0, 0, 0, dp(8));

        Button btnCopy = makeButton("Panoya Kopyala", "#334155");
        btnCopy.setOnClickListener(v -> {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText("NetSpyLog", DebugLog.dumpAll()));
                Toast.makeText(this, "Loglar panoya kopyalandı", Toast.LENGTH_SHORT).show();
            }
        });

        Button btnClr = makeButton("Logları Temizle", "#991B1B");
        btnClr.setOnClickListener(v -> {
            DebugLog.clear();
            renderContentOnly();
        });

        LinearLayout.LayoutParams p3 = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        p3.setMargins(0, 0, dp(6), 0);
        LinearLayout.LayoutParams p4 = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        row2.addView(btnCopy, p3);
        row2.addView(btnClr, p4);
        contentContainer.addView(row2);

        contentContainer.addView(makeSectionHeader("UYGULAMA OLAY, HATA VE PERFORMANS LOGU"));
        List<String> lines = DebugLog.snapshot();
        if (lines.isEmpty()) {
            contentContainer.addView(makeCardRow("Henüz olay/hata kaydı yok.", "", "#64748B", "#64748B"));
        } else {
            TextView tv = new TextView(this);
            StringBuilder sb = new StringBuilder();
            for (String s : lines) sb.append(s).append("\n");
            tv.setText(sb.toString());
            tv.setTextColor(Color.parseColor("#CBD5E1"));
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
            tv.setTypeface(Typeface.MONOSPACE);
            tv.setPadding(dp(10), dp(10), dp(10), dp(10));
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(Color.parseColor("#0F172A"));
            bg.setCornerRadius(dp(10));
            tv.setBackground(bg);
            contentContainer.addView(tv);
        }
    }

    // --- TAB 4: AYARLAR ---
    private void renderSettingsTab() {
        LinearLayout modCard = makeSettingsCard("ÇALIŞMA MODU VE İZİNLER");
        modCard.addView(makeSwitchRow(
                "Root Modu (Anlık eBPF Takibi)",
                "Uygulamayı kapatmadan anında aç/kapat",
                Prefs.isRootMode(this),
                checked -> {
                    Prefs.setRootMode(this, checked);
                    if (MonitorService.isRunning) {
                        Intent i = new Intent(this, MonitorService.class);
                        i.setAction(MonitorService.ACTION_TOGGLE_ROOT_INSTANT);
                        startService(i);
                    }
                    Toast.makeText(this, checked ? "Root modu anında aktif ediliyor" : "Root'suz moda geçildi", Toast.LENGTH_SHORT).show();
                }));

        boolean hasUsage = UsageStatsHelper.hasUsagePermission(this);
        modCard.addView(makeActionSettingRow(
                "Kullanım Erişimi İzni",
                hasUsage ? "İzin verildi (Sistem geçmişi aktif)" : "Root'suz geçmiş için dokunup izin ver",
                hasUsage ? "AÇIK" : "İZİN VER",
                hasUsage ? "#16A34A" : "#D97706",
                v -> {
                    DebugLog.add("UI", "Kullanim erisimi ayarlari acildi");
                    startActivity(new Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS));
                }));

        modCard.addView(makeSwitchRow(
                "Bildirim Minimal Penceresi",
                "Bildirime dokununca ekran üstü özet aç",
                Prefs.isNotifOpensPopup(this),
                checked -> {
                    Prefs.setNotifOpensPopup(this, checked);
                    DebugLog.add("SET", "Bildirim minimal pencere -> " + checked);
                    notifyServiceRefresh();
                }));
        contentContainer.addView(modCard);

        LinearLayout intCard = makeSettingsCard("GÜNCELLEME SIKLIĞI");
        int curMs = Prefs.getIntervalMs(this);
        TextView tvIntVal = new TextView(this);
        tvIntVal.setText("Seçili: " + formatMsLabel(curMs));
        tvIntVal.setTextColor(Color.parseColor("#38BDF8"));
        tvIntVal.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        tvIntVal.setTypeface(null, Typeface.BOLD);
        intCard.addView(tvIntVal);

        LinearLayout presets = new LinearLayout(this);
        presets.setOrientation(LinearLayout.HORIZONTAL);
        presets.setPadding(0, dp(8), 0, dp(8));
        int[] presetVals = {500, 1000, 2000, 5000};
        String[] presetLbls = {"0.5s", "1s", "2s", "5s"};
        for (int i = 0; i < presetVals.length; i++) {
            final int msVal = presetVals[i];
            Button pb = makeGridChip(presetLbls[i], curMs == msVal);
            pb.setOnClickListener(v -> {
                Prefs.setIntervalMs(this, msVal);
                DebugLog.add("SET", "Guncelleme sikligi -> " + msVal + "ms");
                renderContentOnly();
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            lp.setMargins(0, 0, dp(4), 0);
            presets.addView(pb, lp);
        }
        Button btnCustomInt = makeGridChip("Özel", false);
        btnCustomInt.setOnClickListener(v -> promptNumericValue(
                "Özel Güncelleme Sıklığı (ms)",
                "500 ile 60000 ms arası (örn: 750)",
                Prefs.getIntervalMs(this),
                val -> {
                    Prefs.setIntervalMs(this, val);
                    DebugLog.add("SET", "Ozel guncelleme sikligi -> " + val + "ms");
                    renderContentOnly();
                }));
        presets.addView(btnCustomInt, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        intCard.addView(presets);

        SeekBar sbInt = new SeekBar(this);
        sbInt.setMax(95);
        sbInt.setProgress(Math.max(0, Math.min(95, (curMs - 500) / 100)));
        sbInt.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (!fromUser) return;
                int ms = 500 + progress * 100;
                Prefs.setIntervalMs(MainActivity.this, ms);
                tvIntVal.setText("Seçili: " + formatMsLabel(ms));
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) {}
            @Override public void onStopTrackingTouch(SeekBar seekBar) {
                DebugLog.add("SET", "SeekBar guncelleme sikligi -> " + Prefs.getIntervalMs(MainActivity.this) + "ms");
            }
        });
        intCard.addView(sbInt);
        contentContainer.addView(intCard);

        LinearLayout ovCard = makeSettingsCard("EKRAN ÜSTÜ GÖSTERGE (OVERLAY)");
        int curSp = Prefs.getOverlayTextSp(this);
        LinearLayout spRow = new LinearLayout(this);
        spRow.setOrientation(LinearLayout.HORIZONTAL);
        spRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView tvSp = new TextView(this);
        tvSp.setText("Yazı Boyutu: " + curSp + " sp");
        tvSp.setTextColor(Color.WHITE);
        tvSp.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        spRow.addView(tvSp, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        Button btnSpCustom = makeGridChip("Özel", false);
        btnSpCustom.setOnClickListener(v -> promptNumericValue(
                "Yazı Boyutu (8 - 24 sp)", "Örn: 12", Prefs.getOverlayTextSp(this),
                val -> {
                    Prefs.setOverlayTextSp(this, val);
                    DebugLog.add("SET", "Overlay yazi boyutu -> " + val + "sp");
                    notifyServiceRefresh();
                    renderContentOnly();
                }));
        spRow.addView(btnSpCustom);
        ovCard.addView(spRow);

        SeekBar sbSp = new SeekBar(this);
        sbSp.setMax(16);
        sbSp.setProgress(curSp - 8);
        sbSp.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (!fromUser) return;
                int sp = 8 + progress;
                Prefs.setOverlayTextSp(MainActivity.this, sp);
                tvSp.setText("Yazı Boyutu: " + sp + " sp");
                notifyServiceRefresh();
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) {}
            @Override public void onStopTrackingTouch(SeekBar seekBar) {}
        });
        ovCard.addView(sbSp);

        int curAlphaPct = Prefs.getOverlayAlphaPct(this);
        LinearLayout alRow = new LinearLayout(this);
        alRow.setOrientation(LinearLayout.HORIZONTAL);
        alRow.setGravity(Gravity.CENTER_VERTICAL);
        alRow.setPadding(0, dp(12), 0, 0);
        TextView tvAl = new TextView(this);
        tvAl.setText("Arka Plan Opaklığı: %" + curAlphaPct);
        tvAl.setTextColor(Color.WHITE);
        tvAl.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        alRow.addView(tvAl, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        Button btnAlCustom = makeGridChip("Özel", false);
        btnAlCustom.setOnClickListener(v -> promptNumericValue(
                "Arka Plan Opaklığı (%10 - %100)", "Örn: 75", Prefs.getOverlayAlphaPct(this),
                val -> {
                    Prefs.setOverlayAlphaPct(this, val);
                    DebugLog.add("SET", "Overlay opaklik -> %" + val);
                    notifyServiceRefresh();
                    renderContentOnly();
                }));
        alRow.addView(btnAlCustom);
        ovCard.addView(alRow);

        SeekBar sbAl = new SeekBar(this);
        sbAl.setMax(90);
        sbAl.setProgress(curAlphaPct - 10);
        sbAl.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (!fromUser) return;
                int pct = 10 + progress;
                Prefs.setOverlayAlphaPct(MainActivity.this, pct);
                tvAl.setText("Arka Plan Opaklığı: %" + pct);
                notifyServiceRefresh();
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) {}
            @Override public void onStopTrackingTouch(SeekBar seekBar) {}
        });
        ovCard.addView(sbAl);
        contentContainer.addView(ovCard);

        LinearLayout dbCard = makeSettingsCard("VERİTABANI");
        Button btnReset = makeButton("Tüm Kayıtlı Verileri Temizle", "#991B1B");
        btnReset.setOnClickListener(v -> {
            new AlertDialog.Builder(this)
                    .setTitle("Verileri Temizle")
                    .setMessage("NetSpy'ın yerel veritabanındaki tüm geçmiş silinsin mi?")
                    .setPositiveButton("Sil", (d, w) -> {
                        TrafficDbHelper.get(this).clearAll();
                        synchronized (MonitorService.appSecondRing) { MonitorService.appSecondRing.clear(); }
                        Toast.makeText(this, "Veritabanı temizlendi", Toast.LENGTH_SHORT).show();
                    })
                    .setNegativeButton("İptal", null)
                    .show();
        });
        dbCard.addView(btnReset);
        contentContainer.addView(dbCard);
    }

    private String formatMsLabel(int ms) {
        if (ms % 1000 == 0) return (ms / 1000) + " saniye";
        return String.format(Locale.US, "%.1f sn (%d ms)", ms / 1000.0, ms);
    }

    private interface IntCallback { void onValue(int val); }
    private interface BoolCallback { void onChecked(boolean checked); }

    private void promptNumericValue(String title, String hint, int current, IntCallback cb) {
        EditText input = new EditText(this);
        input.setInputType(InputType.TYPE_CLASS_NUMBER);
        input.setHint(hint);
        input.setText(String.valueOf(current));
        new AlertDialog.Builder(this)
                .setTitle(title)
                .setView(input)
                .setPositiveButton("Uygula", (d, w) -> {
                    try { cb.onValue(Integer.parseInt(input.getText().toString().trim())); }
                    catch (Exception ignored) {}
                })
                .setNegativeButton("İptal", null)
                .show();
    }

    private void openCustomDateTimePicker() {
        final Calendar startCal = Calendar.getInstance();
        startCal.setTimeInMillis(customStartMs);
        final Calendar endCal = Calendar.getInstance();
        endCal.setTimeInMillis(System.currentTimeMillis());

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(18), dp(12), dp(18), dp(6));

        LinearLayout quick = new LinearLayout(this);
        quick.setOrientation(LinearLayout.HORIZONTAL);
        quick.setPadding(0, 0, 0, dp(10));
        int[] qMins = {5, 15, 60};
        String[] qLbls = {"Son 5 Dk", "Son 15 Dk", "Son 1 Saat"};

        Button btnStartDate = new Button(this);
        EditText etSH = makeNumInput(startCal.get(Calendar.HOUR_OF_DAY), "SS");
        EditText etSM = makeNumInput(startCal.get(Calendar.MINUTE), "DK");
        EditText etSS = makeNumInput(startCal.get(Calendar.SECOND), "SN");

        Button btnEndDate = new Button(this);
        EditText etEH = makeNumInput(endCal.get(Calendar.HOUR_OF_DAY), "SS");
        EditText etEM = makeNumInput(endCal.get(Calendar.MINUTE), "DK");
        EditText etES = makeNumInput(endCal.get(Calendar.SECOND), "SN");

        Runnable syncUi = () -> {
            btnStartDate.setText("Tarih: " + dateFmt.format(startCal.getTime()));
            etSH.setText(String.format(Locale.US, "%02d", startCal.get(Calendar.HOUR_OF_DAY)));
            etSM.setText(String.format(Locale.US, "%02d", startCal.get(Calendar.MINUTE)));
            etSS.setText(String.format(Locale.US, "%02d", startCal.get(Calendar.SECOND)));
            btnEndDate.setText("Tarih: " + dateFmt.format(endCal.getTime()));
            etEH.setText(String.format(Locale.US, "%02d", endCal.get(Calendar.HOUR_OF_DAY)));
            etEM.setText(String.format(Locale.US, "%02d", endCal.get(Calendar.MINUTE)));
            etES.setText(String.format(Locale.US, "%02d", endCal.get(Calendar.SECOND)));
        };

        for (int i = 0; i < qMins.length; i++) {
            final int m = qMins[i];
            Button qb = makeGridChip(qLbls[i], false);
            qb.setOnClickListener(v -> {
                long now = System.currentTimeMillis();
                endCal.setTimeInMillis(now);
                startCal.setTimeInMillis(now - m * 60_000L);
                syncUi.run();
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            if (i < 2) lp.setMargins(0, 0, dp(4), 0);
            quick.addView(qb, lp);
        }
        box.addView(quick);

        TextView lblS = new TextView(this);
        lblS.setText("BAŞLANGIÇ (Tarih + Saat:Dakika:Saniye)");
        lblS.setTypeface(null, Typeface.BOLD);
        lblS.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        box.addView(lblS);

        btnStartDate.setOnClickListener(v -> new DatePickerDialog(this, (dpv, y, m, d) -> {
            startCal.set(Calendar.YEAR, y);
            startCal.set(Calendar.MONTH, m);
            startCal.set(Calendar.DAY_OF_MONTH, d);
            btnStartDate.setText("Tarih: " + dateFmt.format(startCal.getTime()));
        }, startCal.get(Calendar.YEAR), startCal.get(Calendar.MONTH), startCal.get(Calendar.DAY_OF_MONTH)).show());
        box.addView(btnStartDate);
        box.addView(makeHmsRow(etSH, etSM, etSS));

        TextView lblE = new TextView(this);
        lblE.setText("BİTİŞ (Tarih + Saat:Dakika:Saniye)");
        lblE.setTypeface(null, Typeface.BOLD);
        lblE.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        lblE.setPadding(0, dp(10), 0, 0);
        box.addView(lblE);

        btnEndDate.setOnClickListener(v -> new DatePickerDialog(this, (dpv, y, m, d) -> {
            endCal.set(Calendar.YEAR, y);
            endCal.set(Calendar.MONTH, m);
            endCal.set(Calendar.DAY_OF_MONTH, d);
            btnEndDate.setText("Tarih: " + dateFmt.format(endCal.getTime()));
        }, endCal.get(Calendar.YEAR), endCal.get(Calendar.MONTH), endCal.get(Calendar.DAY_OF_MONTH)).show());
        box.addView(btnEndDate);
        box.addView(makeHmsRow(etEH, etEM, etES));

        syncUi.run();

        new AlertDialog.Builder(this)
                .setTitle("Özel Tarih ve Saat Aralığı")
                .setView(box)
                .setPositiveButton("Uygula", (d, w) -> {
                    startCal.set(Calendar.HOUR_OF_DAY, parseBound(etSH, 0, 23));
                    startCal.set(Calendar.MINUTE, parseBound(etSM, 0, 59));
                    startCal.set(Calendar.SECOND, parseBound(etSS, 0, 59));
                    endCal.set(Calendar.HOUR_OF_DAY, parseBound(etEH, 0, 23));
                    endCal.set(Calendar.MINUTE, parseBound(etEM, 0, 59));
                    endCal.set(Calendar.SECOND, parseBound(etES, 0, 59));

                    customStartMs = startCal.getTimeInMillis();
                    customEndMs = Math.max(customStartMs + 1000L, endCal.getTimeInMillis());
                    selectedRange = RANGE_CUSTOM;
                    DebugLog.add("UI", "Ozel aralik -> " + fullFmt.format(new Date(customStartMs)) + " - " + fullFmt.format(new Date(customEndMs)));
                    refreshRangeColors();
                    renderContentOnly();
                })
                .setNegativeButton("İptal", null)
                .show();
    }

    private EditText makeNumInput(int val, String hint) {
        EditText et = new EditText(this);
        et.setInputType(InputType.TYPE_CLASS_NUMBER);
        et.setGravity(Gravity.CENTER);
        et.setHint(hint);
        et.setText(String.format(Locale.US, "%02d", val));
        return et;
    }

    private LinearLayout makeHmsRow(EditText h, EditText m, EditText s) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.addView(h, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        TextView c1 = new TextView(this); c1.setText(":"); c1.setPadding(dp(4), 0, dp(4), 0); row.addView(c1);
        row.addView(m, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        TextView c2 = new TextView(this); c2.setText(":"); c2.setPadding(dp(4), 0, dp(4), 0); row.addView(c2);
        row.addView(s, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        return row;
    }

    private int parseBound(EditText et, int min, int max) {
        try {
            int v = Integer.parseInt(et.getText().toString().trim());
            return Math.max(min, Math.min(max, v));
        } catch (Exception e) { return min; }
    }

    private void notifyServiceRefresh() {
        if (MonitorService.isRunning) {
            Intent i = new Intent(this, MonitorService.class);
            i.setAction(MonitorService.ACTION_REFRESH_SETTINGS);
            startService(i);
        }
    }

    private long[] getRangeBounds(int range) {
        long now = System.currentTimeMillis();
        Calendar cal = Calendar.getInstance();
        switch (range) {
            case RANGE_SEC:
            case RANGE_MIN: return new long[]{now - 60_000L, now};
            case RANGE_HOUR: return new long[]{now - 3600_000L, now};
            case RANGE_DAY:
                cal.set(Calendar.HOUR_OF_DAY, 0);
                cal.set(Calendar.MINUTE, 0);
                cal.set(Calendar.SECOND, 0);
                return new long[]{cal.getTimeInMillis(), now};
            case RANGE_WEEK: return new long[]{now - 7L * 24 * 3600_000L, now};
            case RANGE_MONTH: return new long[]{now - 30L * 24 * 3600_000L, now};
            case RANGE_YEAR: return new long[]{now - 365L * 24 * 3600_000L, now};
            case RANGE_CUSTOM: return new long[]{customStartMs, customEndMs};
            default: return new long[]{now - 24 * 3600_000L, now};
        }
    }

    private LinearLayout makeSettingsCard(String headerTitle) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(12), dp(10), dp(12), dp(10));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.parseColor("#131B2B"));
        bg.setCornerRadius(dp(12));
        bg.setStroke(dp(1), Color.parseColor("#1E293B"));
        card.setBackground(bg);

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(10);
        card.setLayoutParams(lp);

        TextView h = new TextView(this);
        h.setText(headerTitle);
        h.setTextColor(Color.parseColor("#60A5FA"));
        h.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        h.setTypeface(null, Typeface.BOLD);
        h.setPadding(0, 0, 0, dp(8));
        card.addView(h);
        return card;
    }

    private View makeSwitchRow(String title, String sub, boolean checked, BoolCallback cb) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(4), 0, dp(8));

        LinearLayout textCol = new LinearLayout(this);
        textCol.setOrientation(LinearLayout.VERTICAL);
        TextView t1 = new TextView(this);
        t1.setText(title);
        t1.setTextColor(Color.WHITE);
        t1.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        textCol.addView(t1);

        TextView t2 = new TextView(this);
        t2.setText(sub);
        t2.setTextColor(Color.parseColor("#94A3B8"));
        t2.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        textCol.addView(t2);

        row.addView(textCol, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        Switch sw = new Switch(this);
        sw.setChecked(checked);
        sw.setOnCheckedChangeListener((btn, isChecked) -> cb.onChecked(isChecked));
        row.addView(sw);
        return row;
    }

    private View makeActionSettingRow(String title, String sub, String badge, String badgeHex, View.OnClickListener click) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(6), 0, dp(8));
        row.setOnClickListener(click);

        LinearLayout textCol = new LinearLayout(this);
        textCol.setOrientation(LinearLayout.VERTICAL);
        TextView t1 = new TextView(this);
        t1.setText(title);
        t1.setTextColor(Color.WHITE);
        t1.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        textCol.addView(t1);

        TextView t2 = new TextView(this);
        t2.setText(sub);
        t2.setTextColor(Color.parseColor("#94A3B8"));
        t2.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        textCol.addView(t2);

        row.addView(textCol, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        TextView b = new TextView(this);
        b.setText(badge);
        b.setTextColor(Color.WHITE);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        b.setTypeface(null, Typeface.BOLD);
        b.setPadding(dp(10), dp(4), dp(10), dp(4));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.parseColor(badgeHex));
        bg.setCornerRadius(dp(10));
        b.setBackground(bg);
        row.addView(b);
        return row;
    }

    private View makeTotalHighlightCard(String label, long rx, long tx) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(12), dp(10), dp(12), dp(10));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.parseColor("#172554"));
        bg.setCornerRadius(dp(12));
        bg.setStroke(dp(1), Color.parseColor("#2563EB"));
        box.setBackground(bg);

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(8);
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
        t2.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        t2.setTypeface(null, Typeface.BOLD);
        t2.setPadding(0, dp(2), 0, dp(2));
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
        b.setMinimumHeight(0);
        b.setMinHeight(0);
        b.setPadding(dp(8), dp(9), dp(8), dp(9));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.parseColor(colorHex));
        bg.setCornerRadius(dp(10));
        b.setBackground(bg);
        return b;
    }

    private Button makeSmallTab(String text, boolean active) {
        Button b = new Button(this);
        b.setText(text);
        b.setTextColor(Color.WHITE);
        b.setAllCaps(false);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        b.setPadding(dp(2), dp(8), dp(2), dp(8));
        b.setMinimumHeight(0);
        b.setMinHeight(0);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.parseColor(active ? "#0284C7" : "#1E293B"));
        bg.setCornerRadius(dp(9));
        b.setBackground(bg);
        return b;
    }

    private Button makeGridChip(String text, boolean active) {
        Button b = new Button(this);
        b.setText(text);
        b.setTextColor(Color.WHITE);
        b.setAllCaps(false);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
        b.setPadding(dp(3), dp(6), dp(3), dp(6));
        b.setMinimumHeight(0);
        b.setMinHeight(0);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.parseColor(active ? "#2563EB" : "#1E293B"));
        bg.setCornerRadius(dp(8));
        b.setBackground(bg);
        return b;
    }

    private TextView makeSectionHeader(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(Color.parseColor("#94A3B8"));
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
        tv.setTypeface(null, Typeface.BOLD);
        tv.setPadding(0, dp(6), 0, dp(4));
        return tv;
    }

    private View makeInfoCard(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(Color.parseColor("#CBD5E1"));
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        tv.setPadding(dp(10), dp(8), dp(10), dp(8));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.parseColor("#172554"));
        bg.setCornerRadius(dp(10));
        tv.setBackground(bg);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(6);
        tv.setLayoutParams(lp);
        return tv;
    }

    private View makeCardRow(String left, String right, String leftHex, String rightHex) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(12), dp(9), dp(12), dp(9));

        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.parseColor("#141B29"));
        bg.setCornerRadius(dp(10));
        row.setBackground(bg);

        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        rlp.bottomMargin = dp(5);
        row.setLayoutParams(rlp);

        TextView tvL = new TextView(this);
        tvL.setText(left);
        tvL.setTextColor(Color.parseColor(leftHex));
        tvL.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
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
        if (MonitorService.mainListener == this) MonitorService.mainListener = null;
    }

    @Override
    public void onLiveUpdate(long totalRx, long totalTx, String netLabel, boolean isRoot, List<MonitorService.AppTraffic> activeApps) {
        tvTotalSpeed.setText("↓ " + FormatUtils.formatSpeed(totalRx) + "   ↑ " + FormatUtils.formatSpeed(totalTx));
        tvStatus.setText("Ağ: " + netLabel + "  •  " + (isRoot ? "Root eBPF Aktif" : "Root'suz Mod"));

        liveAppMap.clear();
        for (MonitorService.AppTraffic a : activeApps) liveAppMap.put(a.uid, a);

        if (currentTab == TAB_LIVE || currentTab == TAB_NET || currentTab == TAB_APPS || currentTab == TAB_LOG) {
            renderContentOnly();
        }
    }
}
