package com.deskhub.sunrise;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.PowerManager;
import android.provider.Settings;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;

/** One simple screen: where the lights are, how long the sunrise is, and what's scheduled. */
public class MainActivity extends Activity {

    private TextView status, detail;
    private EditText ip, sunrise, stay;
    private Switch enabled;

    private int dp(float v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics());
    }

    private GradientDrawable round(int color, float r) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(r));
        return g;
    }

    private TextView text(String s, float size, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(size);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        return t;
    }

    private EditText field(String value, boolean number) {
        EditText e = new EditText(this);
        e.setText(value);
        e.setTextColor(Color.WHITE);
        e.setTextSize(17);
        e.setBackground(round(0x14FFFFFF, 14));
        e.setPadding(dp(16), dp(12), dp(16), dp(12));
        e.setSingleLine(true);
        e.setInputType(number ? InputType.TYPE_CLASS_NUMBER : InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        return e;
    }

    private Button button(String label, boolean primary) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(16);
        b.setTextColor(primary ? 0xFF1A0E05 : Color.WHITE);
        b.setBackground(round(primary ? 0xFFFFB061 : 0x1AFFFFFF, 26));
        b.setStateListAnimator(null);
        b.setPadding(dp(18), dp(12), dp(18), dp(12));
        return b;
    }

    private void addLabeled(LinearLayout parent, String label, View v) {
        TextView l = text(label, 13, 0x99FFFFFF, true);
        l.setPadding(dp(4), dp(18), 0, dp(6));
        parent.addView(l);
        parent.addView(v, new LinearLayout.LayoutParams(-1, -2));
    }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().setStatusBarColor(0xFF0B0806);
        getWindow().setNavigationBarColor(0xFF0B0806);

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(0xFF0B0806);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(22), dp(28), dp(22), dp(28));
        scroll.addView(col);

        TextView title = text("Sunrise", 34, Color.WHITE, true);
        col.addView(title);
        TextView sub = text("Your light strip slowly brightens before each alarm, then turns off if you don't get up.", 15, 0x99FFFFFF, false);
        sub.setPadding(0, dp(6), 0, dp(18));
        col.addView(sub);

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(round(0x22FF9329, 22));
        card.setPadding(dp(18), dp(16), dp(18), dp(16));
        status = text("…", 18, Color.WHITE, true);
        detail = text("", 13, 0x99FFFFFF, false);
        detail.setPadding(0, dp(6), 0, 0);
        card.addView(status);
        card.addView(detail);
        col.addView(card);

        enabled = new Switch(this);
        enabled.setText("Sunrise before alarms");
        enabled.setTextColor(Color.WHITE);
        enabled.setTextSize(16);
        enabled.setChecked(Sunrise.enabled(this));
        enabled.setPadding(dp(4), dp(18), dp(4), 0);
        col.addView(enabled);

        ip = field(Sunrise.ip(this), false);
        sunrise = field(String.valueOf(Sunrise.sunriseMin(this)), true);
        stay = field(String.valueOf(Sunrise.stayOnMin(this)), true);
        addLabeled(col, "LIGHT STRIP (WLED) ADDRESS", ip);
        addLabeled(col, "SUNRISE LENGTH (MINUTES BEFORE ALARM)", sunrise);
        addLabeled(col, "TURN OFF AFTER (MINUTES AFTER ALARM, IF NOT UP)", stay);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, dp(22), 0, 0);
        Button save = button("Save & sync", true);
        Button test = button("Test (1 min)", false);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1);
        lp.setMarginEnd(dp(10));
        row.addView(save, lp);
        row.addView(test, new LinearLayout.LayoutParams(0, -2, 1));
        col.addView(row);

        TextView tip = text("Tip: so Android doesn't put this app to sleep, set its battery use to "
                + "\"Unrestricted\" (button below). The schedule itself is stored on the light strip, "
                + "so it still runs if this phone is off.", 13, 0x77FFFFFF, false);
        tip.setPadding(dp(4), dp(22), dp(4), dp(10));
        col.addView(tip);
        Button battery = button("Battery settings", false);
        col.addView(battery, new LinearLayout.LayoutParams(-1, -2));

        setContentView(scroll);

        save.setOnClickListener(v -> {
            int s = parse(sunrise, 20, 1, 120), k = parse(stay, 15, 1, 240);
            Sunrise.prefs(this).edit().putString("ip", ip.getText().toString().trim())
                    .putInt("sunriseMin", s).putInt("stayOnMin", k)
                    .putBoolean("enabled", enabled.isChecked()).apply();
            runSync();
        });
        enabled.setOnCheckedChangeListener((v, on) -> {
            Sunrise.prefs(this).edit().putBoolean("enabled", on).apply();
            runSync();
        });
        test.setOnClickListener(v -> {
            Sunrise.prefs(this).edit().putString("ip", ip.getText().toString().trim()).apply();
            status.setText("Starting test…");
            new Thread(() -> {
                String r = Sunrise.test(this);
                runOnUiThread(() -> status.setText(r));
            }).start();
        });
        battery.setOnClickListener(v -> openBatterySettings());

        Sunrise.scheduleBackupJob(this);
        runSync();
    }

    private int parse(EditText e, int def, int min, int max) {
        try { return Math.max(min, Math.min(max, Integer.parseInt(e.getText().toString().trim()))); }
        catch (Exception x) { return def; }
    }

    private void runSync() {
        status.setText("Syncing with your lights…");
        new Thread(() -> {
            String r = Sunrise.sync(this);
            runOnUiThread(() -> { status.setText(r); showDetail(); });
        }).start();
    }

    private void showDetail() {
        long last = Sunrise.prefs(this).getLong("lastSync", 0);
        String err = Sunrise.prefs(this).getString("error", "");
        String d = last == 0 ? "" : "Last synced " + Sunrise.fmt(this, last);
        if (!err.isEmpty()) d += "\nCheck the phone is on home Wi-Fi and the address is right.";
        detail.setText(d);
    }

    @SuppressWarnings("BatteryLife")
    private void openBatterySettings() {
        try {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            if (Build.VERSION.SDK_INT >= 23 && pm != null && !pm.isIgnoringBatteryOptimizations(getPackageName())) {
                Intent i = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS);
                i.setData(Uri.parse("package:" + getPackageName()));
                startActivity(i);
                return;
            }
            Intent i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
            i.setData(Uri.parse("package:" + getPackageName()));
            startActivity(i);
        } catch (Exception ignored) {}
    }
}
