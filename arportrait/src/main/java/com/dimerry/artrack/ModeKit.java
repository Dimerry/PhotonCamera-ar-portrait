package com.dimerry.artrack;

import android.app.Activity;
import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.view.Window;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;

import androidx.core.view.WindowCompat;

/**
 * 日间 / 夜间配色：跟随系统 uiMode，不用另一套 theme，避免和相机的纯黑界面互相干扰。
 */
public final class ModeKit {

    private ModeKit() {
    }

    private static final String PREFS = "artrack";
    private static final String KEY_THEME = "theme_mode";

    /** system / light / dark */
    public static String themeMode(Context c) {
        String m = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(KEY_THEME, "system");
        return "light".equals(m) || "dark".equals(m) ? m : "system";
    }

    public static void setThemeMode(Context c, String mode) {
        String m = "light".equals(mode) || "dark".equals(mode) ? mode : "system";
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString(KEY_THEME, m).apply();
    }

    public static String themeModeLabel(Context c) {
        switch (themeMode(c)) {
            case "light": return "白天";
            case "dark": return "夜间";
            default: return "跟随系统";
        }
    }

    public static String nextThemeMode(Context c) {
        switch (themeMode(c)) {
            case "light": return "dark";
            case "dark": return "system";
            default: return "light";
        }
    }

    public static boolean dark(Context c) {
        String m = themeMode(c);
        if ("light".equals(m)) return false;
        if ("dark".equals(m)) return true;
        // 默认跟随 Photon 设置的深色风格，避免出现白底与外层设置不一致
        return true;
    }

    public static int bg(Context c) {
        return dark(c) ? Color.parseColor("#151515") : Color.parseColor("#F6F6F7");
    }

    public static int card(Context c) {
        return dark(c) ? Color.parseColor("#1F1F1F") : Color.parseColor("#FFFFFF");
    }

    public static int text(Context c) {
        return dark(c) ? Color.parseColor("#F2F2F2") : Color.parseColor("#14171C");
    }

    public static int sub(Context c) {
        return dark(c) ? Color.parseColor("#A0A0A0") : Color.parseColor("#6B7280");
    }

    public static int line(Context c) {
        return dark(c) ? Color.parseColor("#2C2C2C") : Color.parseColor("#E4E7EC");
    }

    public static int accent(Context c) {
        return dark(c) ? Color.parseColor("#FF9A3D") : Color.parseColor("#D96A00");
    }

    public static int danger(Context c) {
        return dark(c) ? Color.parseColor("#FB7185") : Color.parseColor("#C81E45");
    }

    /** 系统栏跟随日/夜：状态栏透明 + 图标深浅切换，导航栏取页面底色 */
    public static void applyBars(Activity a) {
        Window w = a.getWindow();
        w.setStatusBarColor(Color.TRANSPARENT);
        w.setNavigationBarColor(bg(a));
        WindowCompat.setDecorFitsSystemWindows(w, false);
        WindowInsetsControllerCompat ctl = WindowCompat.getInsetsController(w, w.getDecorView());
        if (ctl != null) {
            ctl.setAppearanceLightStatusBars(!dark(a));
            ctl.setAppearanceLightNavigationBars(!dark(a));
        }
    }

    /** 隐藏状态栏（信号/电量/时间），与相机、相册等沉浸页面一致；下滑可临时唤出。 */
    public static void hideStatusBar(Activity a) {
        Window w = a.getWindow();
        WindowInsetsControllerCompat ctl = WindowCompat.getInsetsController(w, w.getDecorView());
        if (ctl != null) {
            ctl.hide(WindowInsetsCompat.Type.statusBars());
            ctl.setSystemBarsBehavior(
                    WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
        }
    }

    public static GradientDrawable cardBg(Context c, float radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.RECTANGLE);
        d.setColor(card(c));
        d.setCornerRadius(UiKit.dp(c, radiusDp));
        return d;
    }
}
