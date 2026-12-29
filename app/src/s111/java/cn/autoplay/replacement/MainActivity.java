package cn.autoplay.replacement;

import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.util.Log;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.Toast;


/** Original inCall-style wallpaper, footer and sidebar. */
public final class MainActivity extends CarPlayActivity {
    private ConnectionMask connectionMask;

    @Override void addConnectionMask(FrameLayout page) {
        connectionMask = new ConnectionMask(this);
        page.addView(connectionMask, new FrameLayout.LayoutParams(-1, -1));
    }

    @Override void updateConnectionMask(String prompt, boolean openingVideo) {
        connectionMask.update(prompt, openingVideo);
    }

    @Override SettingsScreens createScreens() {
        return new SettingsScreens(this);
    }

    @Override FirmwarePage createFirmwarePage(String title, String warning, Runnable exit) {
        return new S111FirmwarePage(this, screens, title, warning, exit);
    }

    @Override void configureWindow() {
        // Keep the same window surface when switching from wallpaper to black and
        // attaching the video SurfaceView. Old Android otherwise replaces it mid-fade.
        getWindow().setFormat(android.graphics.PixelFormat.TRANSLUCENT);
        if (Build.VERSION.SDK_INT >= 21) {
            getWindow().setStatusBarColor(Ui.BG_TOP);
            getWindow().setNavigationBarColor(Ui.BG_BOTTOM);
        }
    }

    @Override LinearLayout addConnectionBar(FrameLayout stage, LinearLayout connectionState, boolean wideHero) {
        stagePicture.setBackground(Ui.wallpaperTint());
        LinearLayout connectionBar = screens.vehicleFooter(connectionState);
        // Consume taps in the gaps so they cannot trigger a phone reconnect.
        connectionBar.setClickable(true);
        stage.addView(connectionBar, new FrameLayout.LayoutParams(-1, -2, android.view.Gravity.BOTTOM));
        return connectionBar;
    }

    @Override int backStackPage(int page) {
        // 左侧分类共用设置主页，返回键直接回到软件主页。
        return page == PAGE_MORE || page == PAGE_STEERING ? PAGE_SETTINGS : page;
    }

    @Override View createSettingsPage(int page) {
        if (page == PAGE_ADVANCED) return screens.advancedPage();
        return screens.settingsPage(page);
    }

    @Override boolean isSteeringPage() {
        return settingsPage == PAGE_SETTINGS && screens.isSteeringSelected();
    }

    @Override void refreshEnvironmentPage() {
        if (settingsPage == PAGE_SETTINGS) screens.refreshEnvironmentCheck();
    }

    void openVehicleUserCenter() {
        try {
            String pkg = "com.incall.apps.usercenter";
            // B.5.9 loads this framework class unconditionally in InfoFragment.onViewCreated.
            if (getPackageManager().getPackageInfo(pkg, 0).versionCode == 88) {
                Class.forName("com.incall.proxy.setting.SettingManager", false, getClassLoader());
            }
            Intent launch = getPackageManager().getLaunchIntentForPackage(pkg);
            if (launch != null) {
                startActivity(launch);
                return;
            }
        } catch (ClassNotFoundException | LinkageError missingFramework) {
            Toast.makeText(this, "缺少原车系统组件，无法打开用户中心", Toast.LENGTH_SHORT).show();
            return;
        } catch (PackageManager.NameNotFoundException | ActivityNotFoundException | SecurityException unavailable) {
            Log.w("AutoPlay", "Cannot open inCall user center", unavailable);
        }
        Toast.makeText(this, "原车用户中心不可用", Toast.LENGTH_SHORT).show();
    }

    void startVehicleVoice() {
        android.media.AudioManager audio = (android.media.AudioManager) getSystemService(AUDIO_SERVICE);
        int mode = audio != null ? audio.getMode() : android.media.AudioManager.MODE_NORMAL;
        if ((protocolSession != null && protocolSession.hasActiveCall())
                || mode == android.media.AudioManager.MODE_IN_CALL
                || mode == android.media.AudioManager.MODE_IN_COMMUNICATION
                || mode == android.media.AudioManager.MODE_RINGTONE) {
            Toast.makeText(this, "通话期间无法启动原车语音", Toast.LENGTH_SHORT).show();
            return;
        }
        // The S111 assistant's launcher opens its settings. Its exported service starts voice input.
        Intent intent = new Intent().setClassName(VehicleVoiceControl.ASSISTANT_PACKAGE,
                "com.iflytek.autofly.SpeechClientService")
                .putExtra("fromservice", getPackageName()).putExtra("viewType", 1);
        try {
            if (startService(intent) != null) return;
        } catch (SecurityException | IllegalStateException unavailable) {
            Log.w("AutoPlay", "Cannot start inCall voice service", unavailable);
        }
        Toast.makeText(this, "原车语音助理不可用，请检查是否已安装并启用", Toast.LENGTH_SHORT).show();
    }
}
