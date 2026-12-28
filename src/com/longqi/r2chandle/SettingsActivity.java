package com.longqi.r2chandle;

import android.app.Activity;
import android.os.Bundle;
import android.provider.Settings;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

public class SettingsActivity extends Activity {
    private boolean writeWarned;

    private int get(String name, int def) {
        return Settings.Global.getInt(getContentResolver(), Config.key(name), def);
    }

    private void put(String name, int value) {
        try {
            if (!Settings.Global.putInt(getContentResolver(), Config.key(name), value)) warn();
        } catch (SecurityException e) {
            warn();
        }
    }

    private void warn() {
        if (writeWarned) return;
        writeWarned = true;
        Toast.makeText(this, "写设置被拒：需要先用 Root 授权 WRITE_SECURE_SETTINGS",
                Toast.LENGTH_LONG).show();
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    private TextView label(String text, float size, boolean bold) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(size);
        if (bold) tv.setTypeface(tv.getTypeface(), android.graphics.Typeface.BOLD);
        tv.setPadding(0, dp(14), 0, dp(4));
        return tv;
    }

    private void addSlider(LinearLayout root, String title, String key,
                           int min, int max, int def, String note) {
        addSlider(root, title, key, min, max, def, note, "dp");
    }

    private void addSlider(LinearLayout root, String title, String key,
                           int min, int max, int def, String note, String unit) {
        TextView tv = label("", 16, true);
        root.addView(tv);
        SeekBar bar = new SeekBar(this);
        bar.setMax(max - min);
        int cur = Math.max(min, Math.min(max, get(key, def)));
        bar.setProgress(cur - min);
        tv.setText(title + "：" + cur + unit);
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int p, boolean fromUser) {
                int v = min + p;
                tv.setText(title + "：" + v + unit);
                if (fromUser) put(key, v);
            }
            @Override public void onStartTrackingTouch(SeekBar s) {}
            @Override public void onStopTrackingTouch(SeekBar s) {}
        });
        root.addView(bar);
        TextView n = label(note, 13, false);
        n.setPadding(0, 0, 0, dp(4));
        root.addView(n);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        ScrollView scroll = new ScrollView(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(20), dp(16), dp(20), dp(24));
        root.setLayoutParams(new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        scroll.addView(root);

        root.addView(label("R2C小白条 · 指纹键 · 呼吸灯", 22, true));
        root.addView(label("把底部手势小白条抬高，避开前面指纹凸起；"
                + "同时缩小底部手势区，上滑回桌面没那么容易误触。\n"
                + "原厂：小白条离底 6dp，手势区 32dp。拖动即时生效，不用重启。",
                14, false));

        Switch master = new Switch(this);
        master.setText("总开关");
        master.setTextSize(16);
        master.setChecked(get("master", Config.DEF_MASTER) != 0);
        master.setPadding(0, dp(14), 0, dp(4));
        master.setOnCheckedChangeListener((b, checked) -> put("master", checked ? 1 : 0));
        root.addView(master);

        Switch fpHome = new Switch(this);
        fpHome.setText("指纹键轻触回主页");
        fpHome.setTextSize(16);
        fpHome.setChecked(get("fp_home_only", Config.DEF_FP_HOME_ONLY) != 0);
        fpHome.setPadding(0, dp(14), 0, dp(4));
        fpHome.setOnCheckedChangeListener((b, checked) ->
                put("fp_home_only", checked ? 1 : 0));
        root.addView(fpHome);
        TextView fpNote = label("开：轻触前面指纹键回主页，左右滑和长按没反应，"
                + "息屏轻触唤醒保留。关：恢复原厂轻触返回/长按主页/左右滑多任务。"
                + "需系统设置里「主屏幕键手势导航」保持开启。", 13, false);
        root.addView(fpNote);

        Switch noTaskbar = new Switch(this);
        noTaskbar.setText("上滑不弹出任务栏");
        noTaskbar.setTextSize(16);
        noTaskbar.setChecked(get("no_taskbar", Config.DEF_NO_TASKBAR) != 0);
        noTaskbar.setPadding(0, dp(14), 0, dp(4));
        noTaskbar.setOnCheckedChangeListener((b, checked) ->
                put("no_taskbar", checked ? 1 : 0));
        root.addView(noTaskbar);
        TextView ntNote = label("开：在应用里上滑只回桌面/多任务，不再弹出底部那排应用图标的任务栏，小白条保留。", 13, false);
        root.addView(ntNote);

        addSlider(root, "小白条离底边", "handle_bottom_dp", 6, 36,
                Config.DEF_HANDLE_BOTTOM_DP,
                "越大越靠上。默认 24dp，刚好越过指纹凸起；太大会挡住底部内容。");
        addSlider(root, "小白条长度", "width_percent", 40, 100,
                Config.DEF_WIDTH_PERCENT,
                "原厂 100%。越小越短，默认 65%。", "%");
        addSlider(root, "底部手势区高度", "gesture_height_dp", 8, 40,
                Config.DEF_GESTURE_HEIGHT_DP,
                "越小越钝、越不容易误触，但手指要更贴底边起滑。默认 20dp。");

        android.widget.Button ledBtn = new android.widget.Button(this);
        ledBtn.setText("呼吸灯设置");
        ledBtn.setOnClickListener(v -> startActivity(
                new android.content.Intent(this, LedSettingsActivity.class)));
        root.addView(ledBtn);

        setContentView(scroll);
    }
}
