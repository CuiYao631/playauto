package cn.autoplay.replacement;

import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Build;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** Standard pages with themes, custom home images and a configurable OEM logo. */
public final class MainActivity extends CarPlayActivity {
    private static final int CONNECTION_BAR_BACKGROUND = 0xF508090A;
    private static final int CONNECTION_BAR_BORDER = 0x38FFFFFF;
    private static final int CONNECTION_BAR_ICON = 0xFFD2D5DA;
    private static final int CONNECTION_BAR_RIPPLE = 0x33FFFFFF;
    private static final int REQUEST_HOME_IMAGE_DISCONNECTED = 707;
    private static final int REQUEST_HOME_IMAGE_CONNECTED = 708;
    private boolean homeImageChangeInProgress;
    private static final int PAGE_ENVIRONMENT = 2;
    private static final int PAGE_ABOUT = 6;
    private static final int PAGE_ABOUT_BOX = 7;
    private static final int PAGE_HOME_IMAGES = 8;
    private List<CarLogoOption> carLogoOptions;
    private CarLogoOption selectedCarLogo;

    @Override SettingsScreens createScreens() {
        carLogoOptions = loadCarLogoOptions();
        selectedCarLogo = findCarLogo(getPreferences(MODE_PRIVATE)
            .getString("CarPlayOEMIconPath", CarLogoUpload.DEFAULT_PATH));
        if (selectedCarLogo == null && !carLogoOptions.isEmpty()) {
            selectedCarLogo = carLogoOptions.get(0);
        }
        return new SettingsScreens(this);
    }

    @Override LinearLayout addConnectionBar(FrameLayout stage, LinearLayout connectionState, boolean wideHero) {
        LinearLayout connectionBar = new LinearLayout(this);
        connectionBar.setGravity(android.view.Gravity.CENTER_VERTICAL);
        connectionBar.setBackground(Ui.outlined(this, CONNECTION_BAR_BACKGROUND, 22, CONNECTION_BAR_BORDER));
        connectionBar.setPadding(dp(6), dp(6), dp(8), dp(6));
        // Keep touches on the status bar from activating the artwork underneath.
        connectionBar.setOnTouchListener((view, event) -> true);

        connectionBar.addView(connectionState, new LinearLayout.LayoutParams(0, -2, 1));

        connectionBar.addView(homeActionIcon(Widgets.LinkIcon.GEAR, "设置", this::showSettings),
                new LinearLayout.LayoutParams(dp(48), dp(48)));
        FrameLayout.LayoutParams barParams = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT,
                android.view.Gravity.BOTTOM);
        int barMargin = dp(wideHero ? 24 : 16);
        barParams.setMargins(barMargin, 0, barMargin, dp(16));
        stage.addView(connectionBar, barParams);
        return connectionBar;
    }

    private View homeActionIcon(int kind, String label, Runnable action) {
        View icon = new Widgets.LinkIcon(this, kind, CONNECTION_BAR_ICON);
        icon.setBackground(Ui.ripple(CONNECTION_BAR_RIPPLE,
                Ui.outlined(this, Ui.BAR_CONTROL, 18, 0x18FFFFFF), null));
        icon.setContentDescription(label);
        if (Build.VERSION.SDK_INT >= 26) icon.setTooltipText(label);
        icon.setFocusable(true);
        icon.setOnClickListener(view -> action.run());
        return icon;
    }

    @Override void onConnectionChanged(boolean ready, boolean bluetooth, boolean wifi) {
        stagePicture.setBoxConnected(ready);
        screens.updateConnectionStatus(bluetooth, wifi);
    }

    @Override boolean isSteeringPage() {
        return settingsPage == PAGE_STEERING;
    }

    @Override void refreshEnvironmentPage() {
        if (settingsPage == PAGE_ENVIRONMENT) screens.refreshEnvironmentCheck();
    }

    @Override View createSettingsPage(int page) {
        switch (page) {
            case PAGE_MORE: return screens.morePage();
            case PAGE_ADVANCED: return screens.advancedPage();
            case PAGE_ENVIRONMENT: return screens.environmentPage();
            case PAGE_NAVIGATION: return screens.navigationTestPage();
            case PAGE_STEERING: return screens.steeringPage();
            case PAGE_ABOUT: return screens.aboutPage();
            case PAGE_ABOUT_BOX: return screens.aboutBoxPage();
            case PAGE_HOME_IMAGES: return screens.homeImagesPage();
            default: return screens.settingsPage();
        }
    }

    void showEnvironmentCheck() {
        showSettingsPageOf(PAGE_ENVIRONMENT);
        requestEnvironmentMicrophone();
    }

    @Override void restoreDefaults() {
        selectedCarLogo = findCarLogo(CarLogoUpload.DEFAULT_PATH);
        super.restoreDefaults();
    }

    void updateConnectionStatusViews() {
        updateStage();
    }

    private int themeMode() {
        return getPreferences(MODE_PRIVATE).getInt("theme_mode", 2);
    }

    private boolean isDarkTheme() {
        int mode = themeMode();
        if (mode == 1) {
            return false;
        }
        if (mode == 2) {
            return true;
        }
        return (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
    }

    @Override void configureWindow() {
        boolean dark = isDarkTheme();
        Ui.applyTheme(dark);
        int themeId = getResources().getIdentifier(dark ? "AppThemeDark" : "AppTheme", "style", getPackageName());
        if (themeId != 0) {
            setTheme(themeId);
        }
        getWindow().setBackgroundDrawable(Ui.pageBackground());
        if (Build.VERSION.SDK_INT >= 21) {
            getWindow().setStatusBarColor(Ui.BG_TOP);
            getWindow().setNavigationBarColor(Ui.BG_BOTTOM);
        }
        if (Build.VERSION.SDK_INT < 23) return;
        View decor = getWindow().getDecorView();
        int flags = decor.getSystemUiVisibility();
        decor.setSystemUiVisibility(dark
                ? flags & ~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
                : flags | View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR);
    }

    void refreshTheme() {
        configureWindow();
        if (settingsVisible) showSettingsPageOf(settingsPage);
    }

    void showHomeImages() {
        showSettingsPageOf(PAGE_HOME_IMAGES);
    }

    void showHomeImageOptions(HomeImageStore.Slot slot) {
        if (homeImageChangeInProgress) {
            Toast.makeText(this, "正在处理主页图片", Toast.LENGTH_SHORT).show();
            return;
        }
        AlertDialog.Builder options = new AlertDialog.Builder(this)
                .setTitle(slot.label + "的主页图片")
                .setPositiveButton("选择图片", (dialog, which) -> chooseHomeImage(slot))
                .setNegativeButton("取消", null);
        if (HomeImageStore.hasCustom(this, slot)) {
            options.setNeutralButton("恢复默认", (dialog, which) -> changeHomeImage(slot, null));
        }
        options.show();
    }

    private void chooseHomeImage(HomeImageStore.Slot slot) {
        int request = slot == HomeImageStore.Slot.CONNECTED
                ? REQUEST_HOME_IMAGE_CONNECTED : REQUEST_HOME_IMAGE_DISCONNECTED;
        Intent picker = new Intent(Intent.ACTION_GET_CONTENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType("image/*")
                .setPackage(ROOT_EXPLORER_PACKAGE);
        try {
            startActivityForResult(picker, request);
            return;
        } catch (ActivityNotFoundException unavailable) {
            picker.setPackage(null);
            picker.setAction(Intent.ACTION_OPEN_DOCUMENT);
        }
        try {
            startActivityForResult(picker, request);
        } catch (ActivityNotFoundException unavailable) {
            picker.setAction(Intent.ACTION_GET_CONTENT);
            try {
                startActivityForResult(picker, request);
            } catch (ActivityNotFoundException noPicker) {
                Toast.makeText(this, "车机没有可用的图片选择器", Toast.LENGTH_LONG).show();
            }
        }
    }

    private void prepareHomeImageCrop(HomeImageStore.Slot slot, Uri uri) {
        homeImageChangeInProgress = true;
        Context context = getApplicationContext();
        HomeImageStore.IO.execute(() -> {
            try {
                Bitmap image = HomeImageStore.readSelection(context, uri);
                runOnUiThread(() -> {
                    homeImageChangeInProgress = false;
                    if (isFinishing() || isDestroyed()) return;
                    showHomeImageCrop(slot, image);
                });
            } catch (IOException | RuntimeException exception) {
                reportHomeImageError(slot, exception);
            }
        });
    }

    private void showHomeImageCrop(HomeImageStore.Slot slot, Bitmap image) {
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(20), dp(8), dp(20), dp(8));
        HomeImageCropView preview = new HomeImageCropView(this, image);
        content.addView(preview, new LinearLayout.LayoutParams(-1, -2));

        LinearLayout zoomRow = new LinearLayout(this);
        zoomRow.setGravity(android.view.Gravity.CENTER_VERTICAL);
        zoomRow.addView(Ui.text(this, "缩放", 14, Ui.TEXT, false));
        SeekBar zoom = new SeekBar(this);
        zoom.setContentDescription("裁切缩放");
        zoom.setMax(200);
        zoom.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                preview.setZoom(1f + progress / 100f);
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) { }
            @Override public void onStopTrackingTouch(SeekBar seekBar) { }
        });
        LinearLayout.LayoutParams slider = new LinearLayout.LayoutParams(0, dp(48), 1);
        slider.leftMargin = dp(12);
        zoomRow.addView(zoom, slider);
        content.addView(zoomRow, new LinearLayout.LayoutParams(-1, -2));
        new AlertDialog.Builder(this)
                .setTitle("裁切主页图片（1920 × 720）")
                .setView(content)
                .setNegativeButton("取消", null)
                .setPositiveButton("保存裁切", (dialog, which) -> changeHomeImage(slot, preview.renderCrop()))
                .show();
    }

    private void changeHomeImage(HomeImageStore.Slot slot, Bitmap image) {
        homeImageChangeInProgress = true;
        Context context = getApplicationContext();
        HomeImageStore.IO.execute(() -> {
            String message;
            try {
                if (image == null) {
                    HomeImageStore.reset(context, slot);
                    message = "已恢复默认主页图片";
                } else {
                    HomeImageStore.save(context, slot, image);
                    message = "主页图片已保存";
                }
            } catch (IOException | RuntimeException exception) {
                reportHomeImageError(slot, exception);
                return;
            }
            finishHomeImageChange(slot, image, message, true);
        });
    }

    private void reportHomeImageError(HomeImageStore.Slot slot, Exception exception) {
        Log.w("AutoPlay", "Unable to change home image", exception);
        String message = exception instanceof IOException ? exception.getMessage() : null;
        finishHomeImageChange(slot, null, message == null ? "无法更换主页图片" : message, false);
    }

    private void finishHomeImageChange(HomeImageStore.Slot slot, Bitmap image, String message,
            boolean success) {
        runOnUiThread(() -> {
            homeImageChangeInProgress = false;
            if (isFinishing() || isDestroyed()) return;
            if (success) {
                stagePicture.replaceImage(slot, image);
                if (settingsVisible && settingsPage == PAGE_HOME_IMAGES) showHomeImages();
            }
            Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
        });
    }

    void showAbout() {
        showSettingsPageOf(PAGE_ABOUT);
    }

    void showAboutBox() {
        showSettingsPageOf(PAGE_ABOUT_BOX);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if ((requestCode == REQUEST_HOME_IMAGE_DISCONNECTED || requestCode == REQUEST_HOME_IMAGE_CONNECTED)
                && resultCode == RESULT_OK && data != null && data.getData() != null) {
            HomeImageStore.Slot slot = requestCode == REQUEST_HOME_IMAGE_CONNECTED
                    ? HomeImageStore.Slot.CONNECTED : HomeImageStore.Slot.DISCONNECTED;
            prepareHomeImageCrop(slot, data.getData());
        }
    }

    Bitmap carLogoBitmap() {
        return loadCarLogoBitmap(selectedCarLogo);
    }

    void showRebootAfterUpgradeHelp() {
        new AlertDialog.Builder(this)
                .setTitle("升级成功后重启盒子")
                .setMessage("固件升级成功（盒子回报状态 2 或 6）后，PlayAuto 会在约 1.5 秒后"
                        + "向盒子下发重启指令（CMD 206），让新固件立即生效。"
                        + "\n\n部分盒子固件升级完会自行重启。此时指令可能因为 USB 已断开"
                        + "而写入失败，属正常现象，不会提示错误。"
                        + "\n\n重启期间投屏会中断，盒子重新枚举后自动恢复连接。"
                        + "如果升级后出现异常，可在下方「立即重启盒子」手动重试。")
                .setPositiveButton("知道了", null)
                .show();
    }

    void showCarLogoPicker() {
        if (carLogoOptions == null || carLogoOptions.isEmpty()) {
            Toast.makeText(this, "未能读取汽车图标列表", Toast.LENGTH_SHORT).show();
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("选择汽车图标")
                .setAdapter(new CarLogoAdapter(), (dialog, position) -> {
                    CarLogoOption selected = carLogoOptions.get(position);
                    selectedCarLogo = selected;
                    getPreferences(MODE_PRIVATE).edit()
                            .putString("CarPlayOEMIconPath", selected.path)
                            .putString("CarPlayOEMIconName", selected.label)
                            .apply();
                    updateCarLogoViews();
                    if (connectionService != null) connectionService.syncCarLogo();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private List<CarLogoOption> loadCarLogoOptions() {
        List<CarLogoOption> options = new ArrayList<>();
        try {
            JSONArray logos = new JSONArray(readAssetText("carlogo.json"));
            for (int index = 0; index < logos.length(); index++) {
                JSONObject logo = logos.getJSONObject(index);
                String name = logo.optString("name", "");
                int brandId = logo.optInt("brandID", 0);
                String path = logo.optString("path", "");
                String label = logo.optString("zh-CN", name);
                if (path.isEmpty() || name.equalsIgnoreCase("addCustomLogo")) {
                    continue;
                }
                options.add(new CarLogoOption(name, label, path, brandId));
            }
        } catch (IOException | JSONException exception) {
            android.util.Log.e("AutoPlay", "Failed to load car logo list", exception);
        }
        return options;
    }

    private String readAssetText(String assetPath) throws IOException {
        return new String(readAssetBytes(assetPath), StandardCharsets.UTF_8);
    }

    private byte[] readAssetBytes(String assetPath) throws IOException {
        try (InputStream input = getAssets().open(assetPath);
             ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[4096];
            int count;
            while ((count = input.read(buffer)) != -1) {
                output.write(buffer, 0, count);
            }
            return output.toByteArray();
        }
    }

    private Bitmap loadCarLogoBitmap(CarLogoOption option) {
        if (option == null) {
            return null;
        }
        if (option.bitmap == null) {
            try (InputStream input = getAssets().open(option.path)) {
                option.bitmap = BitmapFactory.decodeStream(input);
            } catch (IOException exception) {
                android.util.Log.e("AutoPlay", "Failed to load car logo " + option.path, exception);
            }
        }
        return option.bitmap;
    }

    private CarLogoOption findCarLogo(String path) {
        if (carLogoOptions == null) {
            return null;
        }
        for (CarLogoOption option : carLogoOptions) {
            if (option.path.equals(path)) {
                return option;
            }
        }
        return null;
    }

    private void updateCarLogoViews() {
        if (screens != null) {
            screens.refreshCarLogo();
        }
        updateStage();
    }

    private final class CarLogoAdapter extends BaseAdapter {
        @Override
        public int getCount() {
            return carLogoOptions.size();
        }

        @Override
        public CarLogoOption getItem(int position) {
            return carLogoOptions.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            CarLogoOption option = getItem(position);
            LinearLayout row = new LinearLayout(MainActivity.this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(android.view.Gravity.CENTER_VERTICAL);
            row.setPadding(dp(16), dp(10), dp(16), dp(10));

            ImageView icon = new ImageView(MainActivity.this);
            icon.setScaleType(ImageView.ScaleType.FIT_CENTER);
            icon.setImageBitmap(loadCarLogoBitmap(option));
            row.addView(icon, new LinearLayout.LayoutParams(dp(48), dp(48)));

            boolean selected = option == selectedCarLogo;
            TextView name = Ui.text(MainActivity.this, option.label, 16, Ui.TEXT, selected);
            name.setPadding(dp(16), 0, 0, 0);
            row.addView(name, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
            if (selected) {
                row.addView(Ui.text(MainActivity.this, "✓", 18, Ui.ACCENT, true));
            }
            return row;
        }
    }

    private static final class CarLogoOption {
        final String name;
        final String label;
        final String path;
        final int brandId;
        Bitmap bitmap;

        CarLogoOption(String name, String label, String path, int brandId) {
            this.name = name;
            this.label = label;
            this.path = path;
            this.brandId = brandId;
        }
    }
}
