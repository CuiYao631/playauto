package cn.autoplay.replacement;

import android.content.Context;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

/** 盒子配置中的只读升级进度。状态和退出条件由两个版本共用的升级流程控制。 */
final class S111FirmwarePage implements CarPlayActivity.FirmwarePage {
    private final View page;
    private final TextView status, warning, hint, percent;
    private final ProgressBar progress;
    private final Button exitButton;

    S111FirmwarePage(MainActivity host, SettingsScreens screens, String title, String notice, Runnable exit) {
        ScrollView content = new ScrollView(host);
        content.setFillViewport(true);
        page = screens.firmwareShell(content, exit);
        android.content.res.Configuration config = host.getResources().getConfiguration();
        boolean compact = config.screenWidthDp < 1120 || config.screenHeightDp < 560;
        LinearLayout row = new LinearLayout(host);
        row.setGravity(Gravity.CENTER);
        int x = host.dp(compact ? 22 : 64);
        int y = host.dp(compact ? 14 : 28);
        row.setPadding(x, y, x, y);
        content.addView(row, new ScrollView.LayoutParams(-1, -2));

        // S111_Setting 的 USB 升级图和按钮，背景直接透出原车壁纸。
        if (config.screenWidthDp >= 960) {
            ImageView usb = new ImageView(host);
            usb.setImageResource(drawable(host, "oem_firmware_usb"));
            usb.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            LinearLayout.LayoutParams icon = new LinearLayout.LayoutParams(
                    host.dp(compact ? 78 : 119), host.dp(compact ? 182 : 278));
            icon.rightMargin = host.dp(compact ? 36 : 74);
            row.addView(usb, icon);
        }

        LinearLayout detail = new LinearLayout(host);
        detail.setOrientation(LinearLayout.VERTICAL);
        detail.setMinimumWidth(host.dp(compact ? 700 : 1000));
        row.addView(detail, new LinearLayout.LayoutParams(-2, -2));
        LinearLayout heading = new LinearLayout(host);
        heading.setGravity(Gravity.CENTER_VERTICAL);
        heading.addView(Ui.text(host, title, compact ? 26 : 36, Ui.TEXT, false),
                new LinearLayout.LayoutParams(0, -2, 1));
        percent = Ui.text(host, "", compact ? 32 : 46, Ui.ACCENT, false);
        heading.addView(percent);
        detail.addView(heading, -1, -2);

        progress = new ProgressBar(host, null, android.R.attr.progressBarStyleHorizontal);
        progress.setProgressDrawable(host.getResources().getDrawable(drawable(host, "oem_firmware_progress")));
        progress.setMax(100);
        progress.setPadding(0, 0, 0, 0);
        LinearLayout.LayoutParams track = new LinearLayout.LayoutParams(-1, host.dp(compact ? 9 : 13));
        track.topMargin = host.dp(compact ? 10 : 18);
        track.bottomMargin = host.dp(compact ? 16 : 30);
        detail.addView(progress, track);

        status = Ui.text(host, "", compact ? 21 : 28, Ui.TEXT, false);
        detail.addView(status, -1, -2);
        hint = Ui.text(host, "", compact ? 18 : 23, Ui.TEXT_SECONDARY, false);
        hint.setPadding(0, host.dp(compact ? 6 : 12), 0, 0);
        detail.addView(hint, -1, -2);
        warning = Ui.text(host, notice, compact ? 18 : 23, Ui.ACCENT, false);
        warning.setPadding(0, host.dp(compact ? 14 : 28), 0, 0);
        detail.addView(warning, -1, -2);

        exitButton = Ui.button(host, "退出升级页", false);
        exitButton.setTextColor(Ui.TEXT);
        exitButton.setTextSize(compact ? 20 : 25);
        exitButton.setBackgroundResource(drawable(host, "oem_firmware_button"));
        exitButton.setOnClickListener(v -> exit.run());
        LinearLayout.LayoutParams button = new LinearLayout.LayoutParams(
                host.dp(compact ? 190 : 255), host.dp(compact ? 60 : 82));
        button.topMargin = host.dp(compact ? 16 : 28);
        detail.addView(exitButton, button);
        setExitVisible(false);
    }

    private static int drawable(Context context, String name) {
        return context.getResources().getIdentifier(name, "drawable", context.getPackageName());
    }

    @Override public View root() { return page; }

    @Override public void setProgress(int value) {
        progress.setProgress(Math.max(0, Math.min(100, value)));
        percent.setText(progress.getProgress() + "%");
    }

    @Override public void setStatus(CharSequence text, int color) {
        status.setText(text);
        status.setTextColor(color);
    }

    @Override public void setHint(CharSequence text) {
        hint.setText(text);
        hint.setVisibility(TextUtils.isEmpty(text) ? View.GONE : View.VISIBLE);
    }

    @Override public void setExitVisible(boolean visible) {
        exitButton.setVisibility(visible ? View.VISIBLE : View.GONE);
        warning.setVisibility(visible ? View.GONE : View.VISIBLE);
    }
}
