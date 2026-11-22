package com.netspy.monitor;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.List;

public class MainActivity extends Activity implements MonitorService.Listener {

    private TextView tvTotalSpeed;
    private TextView tvStatus;
    private Button btnToggleService;
    private Button btnToggleOverlay;
    private LinearLayout activeContainer;
    private LinearLayout historyContainer;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        requestNotifPermission();
        buildUi();
    }

    private void requestNotifPermission() {
        if (Build.VERSION.SDK_INT >= 33) {
            if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 101);
            }
        }
    }

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.parseColor("#0F1115"));
        root.setPadding(36, 60, 36, 36);

        TextView title = new TextView(this);
        title.setText("NetSpy — Canlı Ağ İzleyici");
        title.setTextColor(Color.WHITE);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        title.setTypeface(null, Typeface.BOLD);
        root.addView(title);

        tvTotalSpeed = new TextView(this);
        tvTotalSpeed.setText("↓ 0 B/s   ↑ 0 B/s");
        tvTotalSpeed.setTextColor(Color.parseColor("#4CAF50"));
        tvTotalSpeed.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22);
        tvTotalSpeed.setTypeface(null, Typeface.BOLD);
        tvTotalSpeed.setPadding(0, 20, 0, 8);
        root.addView(tvTotalSpeed);

        tvStatus = new TextView(this);
        tvStatus.setText("Durum: Bekleniyor");
        tvStatus.setTextColor(Color.parseColor("#AAAAAA"));
        tvStatus.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        tvStatus.setPadding(0, 0, 0, 24);
        root.addView(tvStatus);

        LinearLayout btnRow = new LinearLayout(this);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);

        btnToggleService = makeButton("Başlat", "#1E88E5");
        btnToggleService.setOnClickListener(v -> {
            Intent i = new Intent(this, MonitorService.class);
            if (MonitorService.isRunning) {
                i.setAction(MonitorService.ACTION_STOP);
                startService(i);
                tvStatus.setText("Durum: Durduruldu");
                tvTotalSpeed.setText("↓ 0 B/s   ↑ 0 B/s");
                activeContainer.removeAllViews();
            } else {
                i.setAction(MonitorService.ACTION_START);
                startForegroundService(i);
                tvStatus.setText("Durum: Çalışıyor (eBPF)");
            }
            root.postDelayed(this::refreshButtons, 250);
        });

        btnToggleOverlay = makeButton("Ekran Üstü: Kapalı", "#2C303A");
        btnToggleOverlay.setOnClickListener(v -> {
            if (!Settings.canDrawOverlays(this)) {
                Toast.makeText(this, "Üstte gösterme iznini aç", Toast.LENGTH_LONG).show();
                Intent perm = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:" + getPackageName()));
                startActivity(perm);
                return;
            }
            Intent i = new Intent(this, MonitorService.class);
            i.setAction(MonitorService.ACTION_TOGGLE_OVERLAY);
            startForegroundService(i);
            root.postDelayed(this::refreshButtons, 250);
        });

        LinearLayout.LayoutParams lp1 = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        lp1.setMargins(0, 0, 12, 0);
        LinearLayout.LayoutParams lp2 = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        btnRow.addView(btnToggleService, lp1);
        btnRow.addView(btnToggleOverlay, lp2);
        root.addView(btnRow);

        ScrollView scroll = new ScrollView(this);
        LinearLayout.LayoutParams scrollLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f);
        scrollLp.topMargin = 24;

        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);

        content.addView(makeSectionTitle("ANLIK VERİ ÇEKEN UYGULAMALAR"));
        activeContainer = new LinearLayout(this);
        activeContainer.setOrientation(LinearLayout.VERTICAL);
        content.addView(activeContainer);

        LinearLayout histHeader = new LinearLayout(this);
        histHeader.setOrientation(LinearLayout.HORIZONTAL);
        histHeader.setGravity(Gravity.CENTER_VERTICAL);
        histHeader.setPadding(0, 32, 0, 10);

        TextView histTitle = makeSectionTitle("SON HAREKETLER (SUÇLU KAYDI)");
        histTitle.setPadding(0, 0, 0, 0);
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        histHeader.addView(histTitle, hlp);

        TextView btnClear = new TextView(this);
        btnClear.setText("Temizle");
        btnClear.setTextColor(Color.parseColor("#EF5350"));
        btnClear.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        btnClear.setPadding(16, 8, 8, 8);
        btnClear.setOnClickListener(v -> {
            Intent i = new Intent(this, MonitorService.class);
            i.setAction(MonitorService.ACTION_CLEAR_HISTORY);
            startService(i);
            historyContainer.removeAllViews();
        });
        histHeader.addView(btnClear);
        content.addView(histHeader);

        historyContainer = new LinearLayout(this);
        historyContainer.setOrientation(LinearLayout.VERTICAL);
        content.addView(historyContainer);

        scroll.addView(content);
        root.addView(scroll, scrollLp);
        setContentView(root);
    }

    private Button makeButton(String text, String colorHex) {
        Button b = new Button(this);
        b.setText(text);
        b.setTextColor(Color.WHITE);
        b.setAllCaps(false);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.parseColor(colorHex));
        bg.setCornerRadius(18f);
        b.setBackground(bg);
        return b;
    }

    private TextView makeSectionTitle(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(Color.parseColor("#8E95A5"));
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        tv.setTypeface(null, Typeface.BOLD);
        tv.setPadding(0, 10, 0, 10);
        return tv;
    }

    private void refreshButtons() {
        btnToggleService.setText(MonitorService.isRunning ? "Durdur" : "Başlat");
        GradientDrawable bg1 = (GradientDrawable) btnToggleService.getBackground();
        bg1.setColor(Color.parseColor(MonitorService.isRunning ? "#D32F2F" : "#1E88E5"));

        btnToggleOverlay.setText(MonitorService.overlayEnabled ? "Ekran Üstü: Açık" : "Ekran Üstü: Kapalı");
        GradientDrawable bg2 = (GradientDrawable) btnToggleOverlay.getBackground();
        bg2.setColor(Color.parseColor(MonitorService.overlayEnabled ? "#2E7D32" : "#2C303A"));
    }

    @Override
    protected void onResume() {
        super.onResume();
        MonitorService.listener = this;
        refreshButtons();
        if (MonitorService.isRunning) {
            tvStatus.setText("Durum: Çalışıyor (eBPF)");
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (MonitorService.listener == this) {
            MonitorService.listener = null;
        }
    }

    @Override
    public void onUpdate(long totalRx, long totalTx, List<MonitorService.AppTraffic> activeApps,
                         List<MonitorService.HistoryEntry> history, String error) {
        if (error != null) {
            tvStatus.setText("Hata: " + error);
            tvStatus.setTextColor(Color.parseColor("#EF5350"));
            return;
        }
        tvStatus.setText("Durum: Canlı (Root eBPF)");
        tvStatus.setTextColor(Color.parseColor("#81C784"));
        tvTotalSpeed.setText("↓ " + FormatUtils.formatSpeed(totalRx) + "   ↑ " + FormatUtils.formatSpeed(totalTx));

        activeContainer.removeAllViews();
        if (activeApps.isEmpty()) {
            activeContainer.addView(makeRow("Şu an veri akışı yok", "", "#666666"));
        } else {
            for (MonitorService.AppTraffic a : activeApps) {
                String speed = "↓ " + FormatUtils.formatSpeed(a.rxSpeed) + "  ↑ " + FormatUtils.formatSpeed(a.txSpeed);
                activeContainer.addView(makeRow(a.name, speed, "#FFFFFF"));
            }
        }

        historyContainer.removeAllViews();
        if (history.isEmpty()) {
            historyContainer.addView(makeRow("Henüz kayıt yok (>2 KB hareketler düşer)", "", "#666666"));
        } else {
            int max = Math.min(25, history.size());
            for (int i = 0; i < max; i++) {
                MonitorService.HistoryEntry h = history.get(i);
                String left = "[" + h.time + "] " + h.appName;
                String right = "↓" + FormatUtils.formatBytes(h.rx) + " ↑" + FormatUtils.formatBytes(h.tx);
                historyContainer.addView(makeRow(left, right, "#CCCCCC"));
            }
        }
    }

    private View makeRow(String left, String right, String textColor) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(24, 18, 24, 18);

        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.parseColor("#181B22"));
        bg.setCornerRadius(14f);
        row.setBackground(bg);

        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        rlp.bottomMargin = 10;
        row.setLayoutParams(rlp);

        TextView tvL = new TextView(this);
        tvL.setText(left);
        tvL.setTextColor(Color.parseColor(textColor));
        tvL.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        row.addView(tvL, llp);

        if (!right.isEmpty()) {
            TextView tvR = new TextView(this);
            tvR.setText(right);
            tvR.setTextColor(Color.parseColor("#64B5F6"));
            tvR.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            row.addView(tvR);
        }

        return row;
    }
}
