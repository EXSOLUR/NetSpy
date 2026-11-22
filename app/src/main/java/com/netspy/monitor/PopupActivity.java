package com.netspy.monitor;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.Window;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.Calendar;
import java.util.List;
import java.util.Map;

public class PopupActivity extends Activity implements MonitorService.Listener {

    private TextView tvSpeed;
    private TextView tvNet;
    private TextView tvTodaySummary;
    private LinearLayout appsBox;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        requestWindowFeature(Window.FEATURE_NO_TITLE);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(36, 32, 36, 28);

        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.parseColor("#111622"));
        bg.setCornerRadius(28f);
        bg.setStroke(2, Color.parseColor("#2A3447"));
        root.setBackground(bg);

        TextView header = new TextView(this);
        header.setText("NetSpy — Anlık Özet");
        header.setTextColor(Color.parseColor("#94A3B8"));
        header.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        header.setTypeface(null, Typeface.BOLD);
        root.addView(header);

        tvSpeed = new TextView(this);
        tvSpeed.setText("↓ " + FormatUtils.formatSpeed(MonitorService.lastTotalRxSpeed)
                + "   ↑ " + FormatUtils.formatSpeed(MonitorService.lastTotalTxSpeed));
        tvSpeed.setTextColor(Color.parseColor("#4ADE80"));
        tvSpeed.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        tvSpeed.setTypeface(null, Typeface.BOLD);
        tvSpeed.setPadding(0, 8, 0, 4);
        root.addView(tvSpeed);

        tvNet = new TextView(this);
        tvNet.setText("Aktif Ağ: " + MonitorService.currentNetLabel);
        tvNet.setTextColor(Color.parseColor("#38BDF8"));
        tvNet.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        tvNet.setPadding(0, 0, 0, 14);
        root.addView(tvNet);

        tvTodaySummary = new TextView(this);
        tvTodaySummary.setTextColor(Color.parseColor("#E2E8F0"));
        tvTodaySummary.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        tvTodaySummary.setPadding(0, 0, 0, 16);
        root.addView(tvTodaySummary);

        TextView appsTitle = new TextView(this);
        appsTitle.setText("BUGÜN EN ÇOK HARCAYAN / AKTİF");
        appsTitle.setTextColor(Color.parseColor("#94A3B8"));
        appsTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        appsTitle.setTypeface(null, Typeface.BOLD);
        appsTitle.setPadding(0, 4, 0, 8);
        root.addView(appsTitle);

        appsBox = new LinearLayout(this);
        appsBox.setOrientation(LinearLayout.VERTICAL);
        root.addView(appsBox);

        LinearLayout btnRow = new LinearLayout(this);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        btnRow.setPadding(0, 20, 0, 0);

        Button btnFull = makeBtn("Tam Uygulama", "#2563EB");
        btnFull.setOnClickListener(v -> {
            Intent i = new Intent(this, MainActivity.class);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            startActivity(i);
            finish();
        });

        Button btnClose = makeBtn("Kapat", "#334155");
        btnClose.setOnClickListener(v -> finish());

        LinearLayout.LayoutParams lp1 = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        lp1.setMargins(0, 0, 12, 0);
        LinearLayout.LayoutParams lp2 = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        btnRow.addView(btnFull, lp1);
        btnRow.addView(btnClose, lp2);
        root.addView(btnRow);

        setContentView(root);

        Window w = getWindow();
        if (w != null) {
            w.setBackgroundDrawableResource(android.R.color.transparent);
            WindowManager.LayoutParams p = w.getAttributes();
            p.width = (int) (getResources().getDisplayMetrics().widthPixels * 0.90);
            p.gravity = Gravity.CENTER;
            w.setAttributes(p);
        }

        refreshSummary();
    }

    private Button makeBtn(String text, String hex) {
        Button b = new Button(this);
        b.setText(text);
        b.setTextColor(Color.WHITE);
        b.setAllCaps(false);
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(Color.parseColor(hex));
        gd.setCornerRadius(16f);
        b.setBackground(gd);
        return b;
    }

    private void refreshSummary() {
        long now = System.currentTimeMillis();
        Calendar cal = Calendar.getInstance();
        cal.set(Calendar.HOUR_OF_DAY, 0);
        cal.set(Calendar.MINUTE, 0);
        cal.set(Calendar.SECOND, 0);
        long startToday = cal.getTimeInMillis();

        TrafficDbHelper db = TrafficDbHelper.get(this);
        Map<String, TrafficDbHelper.BytesPair> totals = db.queryNetworkTotals(startToday, now);

        StringBuilder sb = new StringBuilder("Bugün → ");
        boolean any = false;
        for (String cat : NetworkCategory.ALL) {
            TrafficDbHelper.BytesPair bp = totals.get(cat);
            if (bp != null && bp.total() > 0) {
                if (any) sb.append("  |  ");
                sb.append(NetworkCategory.label(cat)).append(": ").append(FormatUtils.formatBytes(bp.total()));
                any = true;
            }
        }
        if (!any) sb.append("Henüz kayıt yok");
        tvTodaySummary.setText(sb.toString());

        appsBox.removeAllViews();
        List<TrafficDbHelper.AppSummary> top = db.queryAppTotals(startToday, now, "ALL");
        if (top.isEmpty() && !MonitorService.rootActive) {
            top = UsageStatsHelper.querySystemAppUsage(this, startToday, now, "ALL");
        }

        if (top.isEmpty()) {
            TextView tv = new TextView(this);
            tv.setText("Henüz uygulama verisi yok");
            tv.setTextColor(Color.parseColor("#64748B"));
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            appsBox.addView(tv);
        } else {
            int max = Math.min(5, top.size());
            for (int i = 0; i < max; i++) {
                TrafficDbHelper.AppSummary a = top.get(i);
                LinearLayout row = new LinearLayout(this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setPadding(0, 6, 0, 6);

                TextView l = new TextView(this);
                l.setText(a.appName);
                l.setTextColor(Color.WHITE);
                l.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
                row.addView(l, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

                TextView r = new TextView(this);
                r.setText(FormatUtils.formatBytes(a.total()));
                r.setTextColor(Color.parseColor("#60A5FA"));
                r.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
                row.addView(r);

                appsBox.addView(row);
            }
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        MonitorService.popupListener = this;
        refreshSummary();
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (MonitorService.popupListener == this) {
            MonitorService.popupListener = null;
        }
    }

    @Override
    public void onLiveUpdate(long totalRx, long totalTx, String netLabel, boolean isRoot, List<MonitorService.AppTraffic> activeApps) {
        tvSpeed.setText("↓ " + FormatUtils.formatSpeed(totalRx) + "   ↑ " + FormatUtils.formatSpeed(totalTx));
        tvNet.setText("Aktif Ağ: " + netLabel + (isRoot ? " (Root)" : " (Root'suz)"));
        refreshSummary();
    }
}
