package com.superboyyy.mosinputglass.doubao;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.util.Map;

/** HyperOS 豆包模块的设置页；设置通过 LSPosed 远程配置传到豆包进程。 */
public class SettingsActivity extends Activity {
    private SharedPreferences sp;
    private SharedPreferences remote;
    private TextView status;
    private LinearLayout scopeBox;
    private final Runnable serviceChanged = () -> runOnUiThread(this::onServiceChanged);
    private boolean night;
    private boolean hasWechat;
    private int cText, cSub, cPage, cCard, cAccent, cDivider;
    private final java.util.List<Runnable> refreshers = new java.util.ArrayList<>();

    @Override
    protected void onCreate(Bundle bundle) {
        super.onCreate(bundle);
        if (getActionBar() != null) getActionBar().hide();
        sp = getSharedPreferences(Config.PREFS, Context.MODE_PRIVATE);
        initializeDefaults();
        cacheWeFont();
        hasWechat = installed(Config.PKG_WECHAT);
        night = (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
        cPage = night ? 0xFF000000 : 0xFFF2F2F7;
        cCard = night ? 0xFF1C1C1E : 0xFFFFFFFF;
        cText = night ? 0xFFFFFFFF : 0xFF000000;
        cSub = night ? 0x99EBEBF5 : 0x993C3C43;
        cAccent = night ? 0xFF0A84FF : 0xFF007AFF;
        cDivider = night ? 0x33FFFFFF : 0x1F000000;
        getWindow().setStatusBarColor(cPage);
        getWindow().setNavigationBarColor(cPage);
        getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                | WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN);
        build();
        App.addListener(serviceChanged);
        onServiceChanged();
    }

    @Override
    protected void onDestroy() {
        App.removeListener(serviceChanged);
        super.onDestroy();
    }

    private void initializeDefaults() {
        SharedPreferences.Editor editor = sp.edit();
        boolean changed = false;
        for (Map.Entry<String, String> entry : Config.DEFAULTS.entrySet()) {
            if (!sp.contains(entry.getKey())) {
                editor.putString(entry.getKey(), entry.getValue());
                changed = true;
            }
        }
        if (changed) editor.apply();
    }

    private boolean installed(String pkg) {
        try {
            getPackageManager().getPackageInfo(pkg, 0);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private void onServiceChanged() {
        io.github.libxposed.service.XposedService service = App.service;
        remote = null;
        if (service != null) {
            try {
                remote = service.getRemotePreferences(Config.PREFS);
                SharedPreferences.Editor editor = remote.edit();
                for (Map.Entry<String, ?> entry : sp.getAll().entrySet()) {
                    editor.putString(entry.getKey(), String.valueOf(entry.getValue()));
                }
                editor.apply();
            } catch (Throwable t) {
                remote = null;
            }
        }
        if (status == null) return;
        scopeBox.removeAllViews();
        if (service == null || remote == null) {
            status.setText("● 未连接 LSPosed");
            status.setTextColor(0xFFFF3B30);
            return;
        }
        status.setText("● 已连接 · " + service.getFrameworkName() + " " + service.getFrameworkVersion());
        status.setTextColor(night ? 0xFF30D158 : 0xFF248A3D);
        java.util.List<String> scope;
        try {
            scope = service.getScope();
        } catch (Throwable t) {
            scope = java.util.Collections.emptyList();
        }
        if (!installed(Config.PKG_DOUBAO)) {
            TextView missing = text("未安装豆包输入法", 13, 0xFFFF3B30);
            missing.setGravity(Gravity.CENTER);
            missing.setPadding(0, dp(8), 0, dp(8));
            scopeBox.addView(missing, new LinearLayout.LayoutParams(-1, -2));
        } else if (!scope.contains(Config.PKG_DOUBAO)) {
            Button add = button("把「豆包输入法」加入作用域");
            add.setOnClickListener(v -> service.requestScope(
                    java.util.Collections.singletonList(Config.PKG_DOUBAO),
                    new io.github.libxposed.service.XposedService.OnScopeEventListener() {
                        @Override public void onScopeRequestApproved(java.util.List<String> approved) {
                            runOnUiThread(SettingsActivity.this::onServiceChanged);
                        }

                        @Override public void onScopeRequestFailed(String message) {
                            runOnUiThread(() -> Toast.makeText(SettingsActivity.this,
                                    "请求失败：" + message, Toast.LENGTH_LONG).show());
                        }
                    }));
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, dp(44));
            params.bottomMargin = dp(12);
            scopeBox.addView(add, params);
        }
    }

    private void restartIme() {
        if (remote == null) {
            Toast.makeText(this, "LSPosed 还没连上", Toast.LENGTH_SHORT).show();
            return;
        }
        android.view.inputmethod.InputMethodManager imm =
                getSystemService(android.view.inputmethod.InputMethodManager.class);
        View focus = getCurrentFocus();
        if (imm != null && focus != null) imm.hideSoftInputFromWindow(focus.getWindowToken(), 0);
        remote.edit().putString(Config.RESTART_IME, String.valueOf(System.currentTimeMillis())).apply();
        Toast.makeText(this, "已通知豆包输入法重启", Toast.LENGTH_SHORT).show();
    }

    private void pushAll() {
        if (remote == null) return;
        SharedPreferences.Editor editor = remote.edit();
        for (Map.Entry<String, ?> entry : sp.getAll().entrySet()) {
            editor.putString(entry.getKey(), String.valueOf(entry.getValue()));
        }
        editor.apply();
    }

    private void build() {
        refreshers.clear();
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(cPage);
        scroll.setFitsSystemWindows(true);
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setPadding(dp(16), dp(16), dp(16), dp(32));
        scroll.addView(page);

        LinearLayout head = new LinearLayout(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setPadding(dp(4), dp(8), dp(4), dp(16));
        android.widget.ImageView icon = new android.widget.ImageView(this);
        int glyph = getResources().getIdentifier("ic_launcher_art", "drawable", getPackageName());
        if (glyph != 0) icon.setImageResource(glyph);
        GradientDrawable tile = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                night ? new int[]{0xFF3A3A3C, 0xFF2C2C2E} : new int[]{0xFFFFFFFF, 0xFFE9EAEE});
        tile.setCornerRadius(dp(56) * 0.26f);
        tile.setStroke(Math.max(1, dp(0.75f)), night ? 0x33FFFFFF : 0x14000000);
        icon.setBackground(tile);
        head.addView(icon, new LinearLayout.LayoutParams(dp(56), dp(56)));

        LinearLayout titles = new LinearLayout(this);
        titles.setOrientation(LinearLayout.VERTICAL);
        titles.setPadding(dp(14), 0, 0, 0);
        TextView title = text("豆包液态输入", 24, cText);
        title.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        titles.addView(title);
        status = text("正在连接 LSPosed…", 12, cSub);
        status.setPadding(0, dp(4), 0, 0);
        titles.addView(status);
        head.addView(titles, new LinearLayout.LayoutParams(0, -2, 1f));
        page.addView(head);

        LinearLayout hero = card(page);
        toggle(hero, "总开关", "仅用于 HyperOS + 豆包输入法", Config.ENABLE, "1", "0", true);
        divider(hero);
        LinearLayout restart = new LinearLayout(this);
        restart.setOrientation(LinearLayout.VERTICAL);
        restart.setPadding(dp(16), dp(11), dp(16), dp(11));
        TextView restartTitle = text("重启豆包输入法", 16, cAccent);
        restartTitle.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        restart.addView(restartTitle);
        TextView restartSub = text("改动没有生效时点这里", 13, cSub);
        restartSub.setPadding(0, dp(2), 0, 0);
        restart.addView(restartSub);
        restart.setOnClickListener(v -> restartIme());
        hero.addView(restart, new LinearLayout.LayoutParams(-1, -2));
        divider(hero);
        EditText test = new EditText(this);
        test.setHint("点这里唤出键盘，边调边看");
        test.setTextColor(cText);
        test.setHintTextColor(cSub);
        test.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        test.setBackground(null);
        test.setPadding(dp(16), dp(14), dp(16), dp(14));
        hero.addView(test, new LinearLayout.LayoutParams(-1, -2));
        scopeBox = new LinearLayout(this);
        scopeBox.setOrientation(LinearLayout.VERTICAL);
        scopeBox.setPadding(dp(12), 0, dp(12), 0);
        hero.addView(scopeBox);

        LinearLayout common = section(page, "外观", null);
        slider(common, "键盘圆角", Config.RADIUS, 0, 40, 1, "dp");
        slider(common, "按键圆角", Config.KEY_RADIUS, 0, 16, 0.5f, "dp");
        toggle(common, "iOS 按键配色", "按键同色、无描边无阴影", Config.KEY_STYLE, "ios", "original", false);
        toggle(common, "小米 Logo", "替换豆包左上角标识", Config.LOGO, "xiaomi", "off", false);

        LinearLayout advanced = section(page, "高级", null);
        toggle(advanced, "去掉输入法自带底板", null, Config.SKIP, "1", "0", false);
        slider(advanced, "按键不透明度", Config.KEY_ALPHA, 0.3f, 1, 0.01f, "%");
        slider(advanced, "浅色按键亮度", Config.KEY_LIGHT, 0.2f, 1, 0.01f, "%");
        slider(advanced, "深色按键亮度", Config.KEY_DARK, 0.05f, 0.4f, 0.01f, "%");
        View font = toggle(advanced, "豆包用微信英文字体",
                hasWechat ? "从已安装的微信输入法读取" : "需要安装微信输入法",
                Config.DOUBAO_WE_FONT, "1", "0", false);
        if (!hasWechat) dim(font);
        slider(advanced, "拼音行下移", Config.COMPOSE_DY_DOUBAO, -4, 12, 0.5f, "dp");
        toggle(advanced, "边缘高光", null, Config.EDGE, "1", "0", false);

        LinearLayout resetCard = card(page);
        LinearLayout.LayoutParams resetCardParams = new LinearLayout.LayoutParams(-1, -2);
        resetCardParams.topMargin = dp(24);
        resetCard.setLayoutParams(resetCardParams);
        TextView reset = text("恢复默认设置", 16, 0xFFFF3B30);
        reset.setGravity(Gravity.CENTER);
        reset.setPadding(0, dp(14), 0, dp(14));
        reset.setOnClickListener(v -> new AlertDialog.Builder(this)
                .setMessage("恢复所有设置为默认值？")
                .setPositiveButton("恢复", (dialog, which) -> restoreDefaults())
                .setNegativeButton("取消", null)
                .show());
        resetCard.addView(reset, new LinearLayout.LayoutParams(-1, -2));

        TextView footer = text("HyperOS + 豆包专用版", 12, cSub);
        footer.setGravity(Gravity.CENTER);
        footer.setPadding(0, dp(24), 0, 0);
        page.addView(footer, new LinearLayout.LayoutParams(-1, -2));
        setContentView(scroll);
    }

    /** 从已安装的微信输入法读取 WE 字体；不可用时豆包继续使用系统字体。 */
    private void cacheWeFont() {
        try {
            android.content.pm.PackageInfo info =
                    getPackageManager().getPackageInfo(Config.PKG_WECHAT, 0);
            String source = info.getLongVersionCode() + ":" + info.lastUpdateTime;
            if (source.equals(sp.getString(Config.WE_FONT_SRC, "")) && sp.contains(Config.WE_FONT)) return;
            byte[] data;
            try (java.io.InputStream in = createPackageContext(Config.PKG_WECHAT, 0)
                    .getAssets().open(Config.WE_FONT_ASSET)) {
                java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
                byte[] buffer = new byte[16384];
                for (int count; (count = in.read(buffer)) > 0; ) out.write(buffer, 0, count);
                data = out.toByteArray();
            }
            sp.edit().putString(Config.WE_FONT, android.util.Base64.encodeToString(data, android.util.Base64.NO_WRAP))
                    .putString(Config.WE_FONT_SRC, source).apply();
        } catch (android.content.pm.PackageManager.NameNotFoundException e) {
            sp.edit().remove(Config.WE_FONT).remove(Config.WE_FONT_SRC).apply();
        } catch (Throwable ignored) {
        }
    }

    private String get(String key) {
        String value = sp.getString(key, null);
        return value == null || value.isEmpty() ? Config.def(key) : value;
    }

    private void put(String key, String value) {
        sp.edit().putString(key, value).apply();
        if (remote != null) remote.edit().putString(key, value).apply();
    }

    private void restoreDefaults() {
        SharedPreferences.Editor editor = sp.edit();
        for (Map.Entry<String, String> entry : Config.DEFAULTS.entrySet()) {
            editor.putString(entry.getKey(), entry.getValue());
        }
        editor.apply();
        pushAll();
        for (Runnable refresher : refreshers) refresher.run();
    }

    private LinearLayout card(LinearLayout page) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable background = new GradientDrawable();
        background.setColor(cCard);
        background.setCornerRadius(dp(16));
        card.setBackground(background);
        card.setClipToOutline(true);
        page.addView(card, new LinearLayout.LayoutParams(-1, -2));
        return card;
    }

    private LinearLayout section(LinearLayout page, String header, String footer) {
        TextView heading = text(header, 13, cSub);
        heading.setPadding(dp(16), dp(24), dp(16), dp(7));
        page.addView(heading);
        LinearLayout card = card(page);
        if (footer != null) {
            TextView note = text(footer, 12, cSub);
            note.setPadding(dp(16), dp(6), dp(16), 0);
            page.addView(note);
        }
        return card;
    }

    private void divider(LinearLayout card) {
        if (card.getChildCount() == 0) return;
        View divider = new View(this);
        divider.setBackgroundColor(cDivider);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, Math.max(1, dp(0.5f)));
        params.leftMargin = dp(16);
        card.addView(divider, params);
    }

    private View toggle(LinearLayout card, String label, String sub, String key,
                        String onValue, String offValue, boolean big) {
        divider(card);
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(16), dp(big ? 16 : 11), dp(12), dp(big ? 16 : 11));
        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        TextView title = text(label, big ? 19 : 16, cText);
        if (big) title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        texts.addView(title);
        if (sub != null) {
            TextView subtitle = text(sub, 13, cSub);
            subtitle.setPadding(0, dp(2), 0, 0);
            texts.addView(subtitle);
        }
        row.addView(texts, new LinearLayout.LayoutParams(0, -2, 1f));
        Switch sw = new Switch(this);
        sw.setChecked(onValue.equals(get(key)));
        int[][] states = {{android.R.attr.state_checked}, {}};
        sw.setThumbTintList(new android.content.res.ColorStateList(
                states, new int[]{0xFFFFFFFF, 0xFFFFFFFF}));
        sw.setTrackTintList(new android.content.res.ColorStateList(states,
                new int[]{0xFF34C759, night ? 0xFF39393D : 0xFFE9E9EA}));
        sw.setTrackTintMode(android.graphics.PorterDuff.Mode.SRC);
        sw.setOnCheckedChangeListener((button, checked) -> put(key, checked ? onValue : offValue));
        refreshers.add(() -> sw.setChecked(onValue.equals(get(key))));
        row.addView(sw);
        row.setOnClickListener(v -> sw.toggle());
        card.addView(row);
        return row;
    }

    private View slider(LinearLayout card, String label, String key,
                        float min, float max, float step, String unit) {
        divider(card);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(16), dp(10), dp(16), dp(6));
        LinearLayout top = new LinearLayout(this);
        top.addView(text(label, 16, cText), new LinearLayout.LayoutParams(0, -2, 1f));
        TextView value = text("", 15, cAccent);
        top.addView(value);
        box.addView(top);
        android.widget.SeekBar bar = new android.widget.SeekBar(this);
        int steps = Math.round((max - min) / step);
        bar.setMax(steps);
        float current;
        try {
            current = Float.parseFloat(get(key));
        } catch (Throwable t) {
            current = Float.parseFloat(Config.def(key));
        }
        bar.setProgress(Math.round((Math.max(min, Math.min(max, current)) - min) / step));
        bar.setProgressTintList(android.content.res.ColorStateList.valueOf(cAccent));
        bar.setThumbTintList(android.content.res.ColorStateList.valueOf(night ? 0xFFFFFFFF : cAccent));
        value.setText(format(min + bar.getProgress() * step, step, unit));
        bar.setOnSeekBarChangeListener(new android.widget.SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(android.widget.SeekBar seekBar, int progress, boolean fromUser) {
                float next = min + progress * step;
                value.setText(format(next, step, unit));
                if (fromUser) {
                    put(key, step >= 1 ? String.valueOf(Math.round(next))
                            : String.format(java.util.Locale.ROOT, "%.2f", next));
                }
            }

            @Override public void onStartTrackingTouch(android.widget.SeekBar seekBar) {}
            @Override public void onStopTrackingTouch(android.widget.SeekBar seekBar) {}
        });
        box.addView(bar, new LinearLayout.LayoutParams(-1, -2));
        refreshers.add(() -> {
            float next;
            try {
                next = Float.parseFloat(get(key));
            } catch (Throwable t) {
                next = Float.parseFloat(Config.def(key));
            }
            bar.setProgress(Math.round((Math.max(min, Math.min(max, next)) - min) / step));
        });
        card.addView(box);
        return box;
    }

    private static String format(float value, float step, String unit) {
        if ("%".equals(unit)) return Math.round(value * 100) + "%";
        if ("dp".equals(unit) && step < 1) {
            String number = Math.abs(value - Math.round(value)) < 0.01f
                    ? String.valueOf(Math.round(value))
                    : String.format(java.util.Locale.ROOT, "%.1f", value);
            return number + " dp";
        }
        if (step >= 1) return Math.round(value) + (unit.isEmpty() ? "" : " " + unit);
        return String.format(java.util.Locale.ROOT, "%.2f", value) + unit;
    }

    private static void dim(View view) {
        view.setAlpha(0.4f);
        setEnabledDeep(view, false);
    }

    private static void setEnabledDeep(View view, boolean enabled) {
        view.setEnabled(enabled);
        view.setClickable(enabled && view.isClickable());
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                setEnabledDeep(group.getChildAt(i), enabled);
            }
        }
    }

    private Button button(String label) {
        Button button = new Button(this);
        button.setText(label);
        button.setAllCaps(false);
        button.setTextColor(cAccent);
        button.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        button.setStateListAnimator(null);
        GradientDrawable background = new GradientDrawable();
        background.setColor(night ? 0x330A84FF : 0x14007AFF);
        background.setCornerRadius(dp(12));
        button.setBackground(background);
        return button;
    }

    private TextView text(String content, float size, int color) {
        TextView view = new TextView(this);
        view.setText(content);
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, size);
        view.setTextColor(color);
        return view;
    }

    private int dp(float value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
