package com.longqi.r2chandle;

import android.Manifest;
import android.app.Activity;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.os.Bundle;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Spinner;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

/** Settings UI. Every change is written to Settings.Global and applies live. */
public class LedSettingsActivity extends Activity {
    private static final int[] PRESETS = {
            0xFFFF0000, 0xFFFF6D00, 0xFFFFFF00, 0xFF76FF03, 0xFF00FF00, 0xFF00E5FF,
            0xFF2979FF, 0xFF651FFF, 0xFFD500F9, 0xFFFF4081, 0xFFFFFFFF, 0xFF00BFA5
    };
    private static final String[] MODES = {"原样（只改颜色）", "常亮", "闪烁", "呼吸（硬件）"};

    private final List<Runnable> refreshers = new ArrayList<>();
    private boolean writeWarned = false;

    // ---------- config io ----------
    private int get(String name, int def) {
        return Settings.Global.getInt(getContentResolver(), LedConfig.key(name), def);
    }

    private void put(String name, int value) {
        try {
            boolean ok = Settings.Global.putInt(getContentResolver(), LedConfig.key(name), value);
            if (!ok) warnWrite();
        } catch (SecurityException e) {
            warnWrite();
        }
    }

    private void warnWrite() {
        if (writeWarned) return;
        writeWarned = true;
        Toast.makeText(this, "写设置被拒：需要先用 Root 授权 WRITE_SECURE_SETTINGS",
                Toast.LENGTH_LONG).show();
    }

    // ---------- ui helpers ----------
    private TextView label(String text, float size, boolean bold) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(size);
        if (bold) tv.setTypeface(tv.getTypeface(), android.graphics.Typeface.BOLD);
        tv.setPadding(0, dp(10), 0, dp(4));
        return tv;
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    private LinearLayout column() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return l;
    }

    private Switch switchRow(LinearLayout parent, String text, String key, int def) {
        Switch sw = new Switch(this);
        sw.setText(text);
        sw.setTextSize(16);
        sw.setPadding(0, dp(8), 0, dp(8));
        sw.setChecked(get(key, def) != 0);
        sw.setOnCheckedChangeListener((b, checked) -> put(key, checked ? 1 : 0));
        parent.addView(sw);
        refreshers.add(() -> sw.setChecked(get(key, def) != 0));
        return sw;
    }

    /** Color editor: preview + hex + preset palette + RGB sliders. */
    private void colorEditor(LinearLayout parent, String title, String key, int def) {
        parent.addView(label(title, 15, true));

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        View preview = new View(this);
        preview.setLayoutParams(new LinearLayout.LayoutParams(dp(56), dp(36)));
        TextView hex = new TextView(this);
        hex.setTextSize(15);
        hex.setPadding(dp(12), 0, 0, 0);
        row.addView(preview);
        row.addView(hex);
        parent.addView(row);

        int[] rgb = new int[3];
        SeekBar[] bars = new SeekBar[3];
        String[] names = {"红 R", "绿 G", "蓝 B"};

        Runnable apply = () -> {
            int color = Color.rgb(rgb[0], rgb[1], rgb[2]);
            preview.setBackgroundColor(color);
            hex.setText(String.format("#%02X%02X%02X", rgb[0], rgb[1], rgb[2]));
        };
        Runnable save = () -> {
            apply.run();
            put(key, Color.rgb(rgb[0], rgb[1], rgb[2]));
        };

        HorizontalScrollView hsv = new HorizontalScrollView(this);
        LinearLayout palette = new LinearLayout(this);
        palette.setOrientation(LinearLayout.HORIZONTAL);
        for (int preset : PRESETS) {
            Button b = new Button(this);
            b.setBackgroundColor(preset);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(44), dp(36));
            lp.setMargins(dp(3), dp(6), dp(3), dp(6));
            b.setLayoutParams(lp);
            b.setOnClickListener(v -> {
                rgb[0] = Color.red(preset);
                rgb[1] = Color.green(preset);
                rgb[2] = Color.blue(preset);
                for (int i = 0; i < 3; i++) bars[i].setProgress(rgb[i]);
                save.run();
            });
            palette.addView(b);
        }
        hsv.addView(palette);
        parent.addView(hsv);

        for (int i = 0; i < 3; i++) {
            final int idx = i;
            TextView t = label(names[i], 13, false);
            parent.addView(t);
            SeekBar bar = new SeekBar(this);
            bar.setMax(255);
            bars[i] = bar;
            bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                @Override public void onProgressChanged(SeekBar s, int p, boolean fromUser) {
                    rgb[idx] = p;
                    t.setText(names[idx] + "  " + p);
                    apply.run();
                    if (fromUser) put(key, Color.rgb(rgb[0], rgb[1], rgb[2]));
                }
                @Override public void onStartTrackingTouch(SeekBar s) {}
                @Override public void onStopTrackingTouch(SeekBar s) {}
            });
            parent.addView(bar);
        }

        Runnable refresh = () -> {
            int c = get(key, def);
            rgb[0] = Color.red(c); rgb[1] = Color.green(c); rgb[2] = Color.blue(c);
            for (int i = 0; i < 3; i++) bars[i].setProgress(rgb[i]);
            apply.run();
        };
        refresh.run();
        refreshers.add(refresh);
    }

    private void modeSpinner(LinearLayout parent, String key, int def) {
        parent.addView(label("模式", 15, true));
        Spinner sp = new Spinner(this);
        sp.setAdapter(new ArrayAdapter<>(this,
                android.R.layout.simple_spinner_dropdown_item, MODES));
        sp.setSelection(get(key, def));
        sp.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(AdapterView<?> p, View v, int pos, long id) {
                put(key, pos);
            }
            @Override public void onNothingSelected(AdapterView<?> p) {}
        });
        parent.addView(sp);
        refreshers.add(() -> sp.setSelection(get(key, def)));
    }

    /** Slider storing raw value = progress + min. */
    private void slider(LinearLayout parent, String title, String key, int def,
                        int min, int max, String unit) {
        TextView t = label(title, 14, false);
        parent.addView(t);
        SeekBar bar = new SeekBar(this);
        bar.setMax(max - min);
        bar.setProgress(get(key, def) - min);
        t.setText(title + "：" + get(key, def) + unit);
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int p, boolean fromUser) {
                int v = p + min;
                t.setText(title + "：" + v + unit);
                if (fromUser) put(key, v);
            }
            @Override public void onStartTrackingTouch(SeekBar s) {}
            @Override public void onStopTrackingTouch(SeekBar s) {}
        });
        parent.addView(bar);
        refreshers.add(() -> {
            bar.setProgress(get(key, def) - min);
            t.setText(title + "：" + get(key, def) + unit);
        });
    }

    private void section(LinearLayout root, String title) {
        TextView tv = label(title, 19, true);
        tv.setPadding(0, dp(22), 0, dp(2));
        root.addView(tv);
        View line = new View(this);
        line.setBackgroundColor(0xFF888888);
        line.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(1)));
        root.addView(line);
    }

    // ---------- activity ----------
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 1);
        }

        ScrollView scroll = new ScrollView(this);
        LinearLayout root = column();
        root.setPadding(dp(20), dp(16), dp(20), dp(32));
        scroll.addView(root);

        root.addView(label("夏普 R2C 呼吸灯", 24, true));
        TextView hint = label("改完约 3 秒内生效，不用重启。开关关 = 对应灯灭。"
                + "通知灯息屏才亮，充电灯亮屏也亮。", 13, false);
        root.addView(hint);

        switchRow(root, "总开关", "master", LedConfig.DEF_MASTER);

        section(root, "通知灯");
        switchRow(root, "启用自定义通知灯", "notif_on", LedConfig.DEF_NOTIF_ON);
        colorEditor(root, "通知颜色", "notif_color", LedConfig.DEF_NOTIF_COLOR);
        modeSpinner(root, "notif_mode", LedConfig.DEF_NOTIF_MODE);
        slider(root, "亮的时间", "notif_on_ms", LedConfig.DEF_NOTIF_ON_MS, 100, 3000, "ms");
        slider(root, "灭的时间", "notif_off_ms", LedConfig.DEF_NOTIF_OFF_MS, 100, 5000, "ms");
        slider(root, "亮度", "notif_bright", LedConfig.DEF_NOTIF_BRIGHT, 5, 100, "%");

        section(root, "充电 / 电池灯");
        switchRow(root, "启用自定义电池灯", "batt_on", LedConfig.DEF_BATT_ON);
        colorEditor(root, "充电中颜色", "batt_charging_color", LedConfig.DEF_BATT_CHARGING);
        colorEditor(root, "充满颜色", "batt_full_color", LedConfig.DEF_BATT_FULL);
        colorEditor(root, "低电量颜色", "batt_low_color", LedConfig.DEF_BATT_LOW);
        slider(root, "低电量阈值", "batt_low_pct", LedConfig.DEF_BATT_LOW_PCT, 5, 50, "%");
        modeSpinner(root, "batt_mode", LedConfig.DEF_BATT_MODE);
        slider(root, "亮的时间", "batt_on_ms", LedConfig.DEF_BATT_ON_MS, 100, 3000, "ms");
        slider(root, "灭的时间", "batt_off_ms", LedConfig.DEF_BATT_OFF_MS, 100, 5000, "ms");
        slider(root, "亮度", "batt_bright", LedConfig.DEF_BATT_BRIGHT, 5, 100, "%");

        section(root, "提醒灯（Attention）");
        switchRow(root, "跟随通知灯设置", "att_follow", LedConfig.DEF_ATT_FOLLOW);
        switchRow(root, "启用自定义提醒灯（不跟随时）", "att_on", LedConfig.DEF_ATT_ON);
        colorEditor(root, "提醒颜色", "att_color", LedConfig.DEF_ATT_COLOR);
        modeSpinner(root, "att_mode", LedConfig.DEF_ATT_MODE);
        slider(root, "亮的时间", "att_on_ms", LedConfig.DEF_ATT_ON_MS, 100, 3000, "ms");
        slider(root, "灭的时间", "att_off_ms", LedConfig.DEF_ATT_OFF_MS, 100, 5000, "ms");
        slider(root, "亮度", "att_bright", LedConfig.DEF_ATT_BRIGHT, 5, 100, "%");

        section(root, "测试");
        Button test = new Button(this);
        test.setText("发测试通知（息屏看灯）");
        test.setOnClickListener(v -> sendTestNotification());
        root.addView(test);
        Button cancel = new Button(this);
        cancel.setText("取消测试通知");
        cancel.setOnClickListener(v -> {
            NotificationManager nm = getSystemService(NotificationManager.class);
            if (nm != null) nm.cancel(1001);
        });
        root.addView(cancel);
        Button reset = new Button(this);
        reset.setText("恢复默认");
        reset.setOnClickListener(v -> resetDefaults());
        root.addView(reset);

        setContentView(scroll);
    }

    private void sendTestNotification() {
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm == null) return;
        NotificationChannel ch = new NotificationChannel(
                "led_test", "呼吸灯测试", NotificationManager.IMPORTANCE_DEFAULT);
        ch.enableLights(true);
        ch.setLightColor(Color.CYAN);
        nm.createNotificationChannel(ch);
        Notification n = new Notification.Builder(this, "led_test")
                .setSmallIcon(android.R.drawable.presence_online)
                .setContentTitle("R2C 呼吸灯测试")
                .setContentText("息屏看呼吸灯颜色和节奏")
                .setLights(Color.CYAN, 1000, 1000)
                .setAutoCancel(true)
                .build();
        n.flags |= Notification.FLAG_SHOW_LIGHTS;
        nm.notify(1001, n);
        Toast.makeText(this, "已发，息屏看灯", Toast.LENGTH_SHORT).show();
    }

    private void resetDefaults() {
        put("master", LedConfig.DEF_MASTER);
        put("notif_on", LedConfig.DEF_NOTIF_ON);
        put("notif_color", LedConfig.DEF_NOTIF_COLOR);
        put("notif_mode", LedConfig.DEF_NOTIF_MODE);
        put("notif_on_ms", LedConfig.DEF_NOTIF_ON_MS);
        put("notif_off_ms", LedConfig.DEF_NOTIF_OFF_MS);
        put("notif_bright", LedConfig.DEF_NOTIF_BRIGHT);
        put("batt_on", LedConfig.DEF_BATT_ON);
        put("batt_charging_color", LedConfig.DEF_BATT_CHARGING);
        put("batt_full_color", LedConfig.DEF_BATT_FULL);
        put("batt_low_color", LedConfig.DEF_BATT_LOW);
        put("batt_low_pct", LedConfig.DEF_BATT_LOW_PCT);
        put("batt_mode", LedConfig.DEF_BATT_MODE);
        put("batt_on_ms", LedConfig.DEF_BATT_ON_MS);
        put("batt_off_ms", LedConfig.DEF_BATT_OFF_MS);
        put("batt_bright", LedConfig.DEF_BATT_BRIGHT);
        put("att_follow", LedConfig.DEF_ATT_FOLLOW);
        put("att_on", LedConfig.DEF_ATT_ON);
        put("att_color", LedConfig.DEF_ATT_COLOR);
        put("att_mode", LedConfig.DEF_ATT_MODE);
        put("att_on_ms", LedConfig.DEF_ATT_ON_MS);
        put("att_off_ms", LedConfig.DEF_ATT_OFF_MS);
        put("att_bright", LedConfig.DEF_ATT_BRIGHT);
        for (Runnable r : refreshers) r.run();
        Toast.makeText(this, "已恢复默认", Toast.LENGTH_SHORT).show();
    }
}
