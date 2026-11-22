package com.netspy.monitor;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.Window;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

public class PopupActivity extends Activity {
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        requestWindowFeature(Window.FEATURE_NO_TITLE);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(34, 30, 34, 26);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.parseColor("#111622"));
        bg.setCornerRadius(24f);
        root.setBackground(bg);

        TextView tv = new TextView(this);
        tv.setText("Ekran üstü minimal pencere için NetSpy'a 'Üstte Gösterme' iznini aç.");
        tv.setTextColor(Color.WHITE);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        tv.setPadding(0, 0, 0, 18);
        root.addView(tv);

        Button btn = new Button(this);
        btn.setText("Uygulamayı Aç");
        btn.setTextColor(Color.WHITE);
        btn.setOnClickListener(v -> {
            startActivity(new Intent(this, MainActivity.class));
            finish();
        });
        root.addView(btn);
        setContentView(root);
    }
}
