package cn.autoplay.replacement;

import android.app.AlertDialog;
import android.graphics.Bitmap;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.EditText;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;


/** Settings pages: application settings, more settings and the environment check. */
final class SettingsScreens extends SharedSettings {
    private Runnable refreshChecks;
    private CheckRow mcuRow;
    private CheckRow gpsRow;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private LinearLayout secondColumn;
    private LinearLayout group;
    private TextView overlayPermissionStatus;
    private TextView boxBluetoothName;
    private TextView boxWifiName;
    private TextView boxModelValue;
    private TextView boxVersionValue;
    private ImageView carLogoPreview;
    private Widgets.LinkIcon bluetoothStatusIcon;
    private Widgets.LinkIcon wifiStatusIcon;
    private TextView advancedRootStatus;
    private TextView advancedUsbStatus;

    private final java.util.ArrayList<Runnable> voiceStatusRefreshers = new java.util.ArrayList<>();

    SettingsScreens(MainActivity host) {
        super(host);
    }

    // ---- pages ----

    View settingsPage() {
        LinearLayout page = newPage("设置", "环境检测", host::showEnvironmentCheck, host::showMain,
                true, true);
        host.updateConnectionStatusViews();

        section("显示");
        resolutionRow();
        int[] rates = VideoOptions.SELECTABLE_FRAME_RATES;
        String[] rateLabels = new String[rates.length];
        for (int i = 0; i < rates.length; i++) rateLabels[i] = rates[i] + "fps";
        if (prefs().getInt("decoder_mode", VideoOptions.HARDWARE) == VideoOptions.SOFTWARE) {
            infoRow("帧率", "25fps（软解，与原版一致）");
        } else {
            valueChoiceRow("帧率", "frame_rate", rateLabels, rates,
                    VideoOptions.DEFAULT_FPS,
                    host::onVideoSettingsChanged);
        }
        // 只保留「跟随手机」与「大灯联动」，偏好值沿用 2 / 3。
        segmentedValueRow("夜间模式", new String[]{"跟随手机", "大灯联动"}, "night_mode",
                new int[]{2, 3}, 0, host::onNightModeChanged);
        if (prefs().getInt("decoder_mode", VideoOptions.HARDWARE) == VideoOptions.SOFTWARE) {
            infoRow("显示大小（投屏 DPI）", "160（软解，与原版一致）");
        } else {
            int savedDpi = prefs().getInt("screen_dpi", 0);
            boolean legacyDpi = savedDpi == 240 || savedDpi == 320;
            valueChoiceRow("显示大小（投屏 DPI）", "screen_dpi",
                    legacyDpi ? new String[]{"自适应", "120", "140", "160", "180", "200", savedDpi + "（已保存）"}
                            : new String[]{"自适应", "120", "140", "160", "180", "200"},
                    legacyDpi ? new int[]{0, 120, 140, 160, 180, 200, savedDpi}
                            : new int[]{0, 120, 140, 160, 180, 200},
                    0, host::onBoxSettingsChanged);
        }
        valueChoiceRow("解码方式", "decoder_mode", new String[]{"软解（原版 OpenH264）", "硬解"},
                new int[]{VideoOptions.SOFTWARE, VideoOptions.HARDWARE},
                VideoOptions.HARDWARE, host::onDecoderChanged);

        section("副屏（仪表投射）");
        toggleRow("副屏悬浮窗", SecondaryScreenOverlay.PREF_ENABLED, false,
                host::onSecondaryScreenChanged, host::showSecondaryScreenHelp);
        segmentedRow("副屏大小", new String[]{"小", "中", "大"},
                SecondaryScreenOverlay.PREF_SCALE, 1, host::onSecondaryScreenScaleChanged);
        toggleRow("歌曲封面显示", S111AlbumCover.PREF_ENABLED, true, host::onAlbumCoverChanged);
        gpsToggle = toggleRow("车机 GPS 定位共享", CarGps.PREF_ENABLED, false,
                host::onGpsSharingChanged, host::showGpsSharingHelp);
        navigationRow("仪表导航调试", host::showNavigationTest);

        useSecondColumn();
        section("个性化");
        navigationRow("主页图片", host::showHomeImages);
        carLogoRow();
        segmentedRow("OEM按钮设置", new String[]{"软件", "主页"},
                MainActivity.PREF_OEM_ICON_ACTION, MainActivity.OEM_ICON_ACTION_APP, null);
        segmentedRow("主题", new String[]{"跟随系统", "浅色", "深色"}, "theme_mode", 2, host::refreshTheme);
        navigationRow("方控学习", host::showSteeringLearning);

        section("其他");
        navigationRow("更多设置", host::showMore);
        navigationRow("关于软件", host::showAbout);
        navigationRow(Ui.BOX_SETTINGS, host::showAboutBox);

        return page;
    }

    View homeImagesPage() {
        LinearLayout page = newPage("主页图片", null, null, host::showSettings);
        for (HomeImageStore.Slot slot : HomeImageStore.Slot.values()) {
            String detail = HomeImageStore.hasCustom(host, slot) ? "自定义图片" : "默认图片";
            navigationRow(slot.label, detail, () -> host.showHomeImageOptions(slot));
        }
        return page;
    }

    View aboutPage() {
        LinearLayout page = newPage("关于软件", null, null, host::showSettings);
        LinearLayout identity = Ui.card(host);
        identity.setOrientation(LinearLayout.HORIZONTAL);
        identity.setGravity(Gravity.CENTER_VERTICAL);
        identity.setPadding(dp(20), dp(20), dp(20), dp(20));

        ImageView icon = new ImageView(host);
        icon.setImageDrawable(host.getApplicationInfo().loadIcon(host.getPackageManager()));
        icon.setScaleType(ImageView.ScaleType.FIT_CENTER);
        icon.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        LinearLayout.LayoutParams iconParams = new LinearLayout.LayoutParams(dp(64), dp(64));
        iconParams.rightMargin = dp(16);
        identity.addView(icon, iconParams);

        LinearLayout copy = new LinearLayout(host);
        copy.setOrientation(LinearLayout.VERTICAL);
        copy.addView(Ui.text(host, "Apple Carplay", 24, Ui.TEXT, true));
        TextView description = Ui.text(host, "支持 CarPlay 投屏、仪表导航和方控学习。",
                14, Ui.TEXT_SECONDARY, false);
        description.setPadding(0, dp(4), 0, 0);
        copy.addView(description);
        identity.addView(copy, grow());
        LinearLayout.LayoutParams identityParams = new LinearLayout.LayoutParams(-1, -2);
        identityParams.topMargin = dp(10);
        list.addView(identity, identityParams);

        section("软件信息");
        LinearLayout version = baseRow(true);
        version.addView(title("软件版本"), grow());
        version.addView(Ui.text(host, host.appVersion(), 15, Ui.TEXT_SECONDARY, false));
        version.setOnClickListener(view -> host.onVersionTapped());
        addRow(version);
        navigationRow("检查更新", host::showUpdateCheck);
        navigationRow("赞助一下", () -> new SponsorDialog().show(host.getFragmentManager(), "sponsor"));

        section("特别鸣谢");
        LinearLayout contributor = baseRow(false);
        ImageView avatar = new ImageView(host);
        int avatarId = host.getResources().getIdentifier("credits_yi_avatar", "drawable", host.getPackageName());
        avatar.setImageResource(avatarId);
        avatar.setScaleType(ImageView.ScaleType.CENTER_CROP);
        avatar.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        avatar.setBackground(Ui.rounded(Ui.ACCENT_SOFT, dp(10)));
        if (android.os.Build.VERSION.SDK_INT >= 21) avatar.setClipToOutline(true);
        LinearLayout.LayoutParams avatarParams = new LinearLayout.LayoutParams(dp(44), dp(44));
        avatarParams.rightMargin = dp(12);
        contributor.addView(avatar, avatarParams);
        contributor.addView(Ui.text(host, "藝", 17, Ui.TEXT, true), grow());
        contributor.addView(Ui.text(host, "车友", 14, Ui.TEXT_SECONDARY, false));
        addRow(contributor);

        LinearLayout thanks = new LinearLayout(host);
        thanks.setOrientation(LinearLayout.VERTICAL);
        thanks.setPadding(dp(16), dp(12), dp(16), dp(12));
        thanks.addView(Ui.text(host, "实车测试与反馈", 16, Ui.TEXT, true));
        TextView thanksDetail = Ui.text(host, "感谢参与实车测试、提供导航和诊断日志、反馈使用问题的用户。",
                14, Ui.TEXT_SECONDARY, false);
        thanksDetail.setPadding(0, dp(4), 0, 0);
        thanks.addView(thanksDetail);
        addRow(thanks);
        infoRow("OpenH264", "视频软解码");
        return page;
    }

    View aboutBoxPage() {
        LinearLayout page = newPage(Ui.BOX_SETTINGS, null, null, host::showSettings, false, true);
        page.setFocusableInTouchMode(true);
        page.requestFocus();

        section("盒子信息");
        boxModelValue = Ui.text(host, "", 15, Ui.TEXT_SECONDARY, false);
        boxVersionValue = Ui.text(host, "", 15, Ui.TEXT_SECONDARY, false);
        infoRow("盒子型号", boxModelValue);
        infoRow("盒子版本", boxVersionValue);
        updateBoxFirmwareInfo();

        section("盒子配置（部分设置需重连手机）");
        boxBluetoothName = boxNameRow("蓝牙名称", true);
        boxWifiName = boxNameRow("Wi-Fi 名称", false);
        segmentedRow("Wi-Fi 频段", new String[]{"2.4 GHz", "5 GHz"}, "wifi_band", 1, host::onBoxSettingsChanged);
        segmentedRow("Dock 栏位置", new String[]{"默认", "底部", "驾驶侧"},
                "dock_position", 0, host::onBoxSettingsChanged);
        toggleRow("升级成功后重启盒子", "reboot_after_upgrade", true,
                value -> host.onBoxSettingsChanged(), host::showRebootAfterUpgradeHelp);
        navigationRow("立即重启盒子", host::onRebootBoxTapped);

        useSecondColumn();
        section("连接管理");
        navigationRow("指定回连手机", host::showAutoConnectDevicePicker);
        navigationRow("断开当前连接的手机", host::onManualDisconnectTapped);
        navigationRow("删除已配对手机", host::showPairedDeviceRemoval);

        return page;
    }

    View morePage() {
        LinearLayout page = newPage("更多设置", null, null, host::showSettings, false, true);
        LinearLayout primaryColumn = list;

        section("显示");
        segmentedRow("应用全屏", new String[]{"开", "关"}, "fullscreen", 0, host::onFullscreenChanged);
        toggleRow("保持屏幕常亮", "keep_screen_on", true, host::onKeepScreenOnChanged);
        toggleRow("隐藏系统导航栏", "hide_navigation", false, value -> host.onNavigationBarChanged());
        segmentedRow("字体大小", new String[]{"标准", "大", "更大"}, "font_size", 0, host::refreshUiLayout);

        section("系统权限与启动");
        LinearLayout overlayRow = baseRow(true);
        overlayRow.addView(title("显示在其他应用上层"), grow());
        overlayPermissionStatus = Ui.text(host, "", 14, Ui.ACCENT, false);
        overlayRow.addView(overlayPermissionStatus);
        overlayRow.addView(chevron());
        overlayRow.setOnClickListener(view -> host.openOverlayPermission());
        addRow(overlayRow);
        updateOverlayPermissionStatus();
        toggleRow("开机自动启动", BootStartReceiver.PREFERENCE, true,
                host::onBootAutoStartChanged, host::showBootAutoStartHelp);

        useSecondColumn();
        addAudioSettings();

        list = primaryColumn;
        section("调试");
        navigationRow("导出诊断日志", host::exportDiagnosticLog);
        navigationRow("导出导航日志", host::exportNavigationLog);

        if (host.advancedFeaturesUnlocked()) {
            section("高级功能");
            navigationRow("高级功能", host::showAdvanced);
        }

        Button restore = Ui.button(host, "恢复默认设置", false);
        restore.setOnClickListener(view -> new AlertDialog.Builder(host)
                .setTitle("恢复默认设置")
                .setMessage("所有设置将恢复为默认值。")
                .setPositiveButton("恢复", (dialog, which) -> host.restoreDefaults())
                .setNegativeButton("取消", null)
                .show());
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        params.topMargin = dp(24);
        list.addView(restore, params);
        return page;
    }

    View advancedPage() {
        LinearLayout page = newPage("高级功能", null, null, host::showMore);
        section("仪表导航测试");
        toggleRow("完整仪表导航", FullClusterNavigation.PREF_ENABLED, false,
                host::onFullClusterChanged, host::showFullClusterHelp);
        section("盒子指令日志");
        toggleRow("盒子指令日志窗口", BoxLogOverlay.PREF_ENABLED, false,
                host::onBoxLogOverlayChanged, host::showBoxLogOverlayHelp);
        navigationRow("清空盒子指令日志", host::clearBoxCommandLog);
        section("Root 授权状态");
        LinearLayout rootCard = Ui.card(host);
        advancedRootStatus = Ui.text(host, "", 14, Ui.TEXT, false);
        rootCard.setPadding(dp(14), dp(12), dp(14), dp(12));
        rootCard.addView(advancedRootStatus);
        list.addView(rootCard);
        section("高权限操作");
        navigationRow("申请 Root 权限", host::showRootPermissionRequest);
        infoRow("系统应用身份", (host.getApplicationInfo().flags
                & (android.content.pm.ApplicationInfo.FLAG_SYSTEM
                | android.content.pm.ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0 ? "是" : "否");
        navigationRow("连接详情", host::showConnectionDetails);
        section("禁用原车语音");
        vehicleVoiceRow("禁用语音按键唤醒", VehicleVoiceControl.KEY_PACKAGE,
                "禁用后，原车语音按键广播不再通过此应用拉起语音助理。"
                        + "不会自动将语音按键绑定到 PlayAuto；语音助理的唤醒词可能仍可使用。");
        vehicleVoiceRow("禁用原车语音助理", VehicleVoiceControl.ASSISTANT_PACKAGE,
                "禁用后，原车语音助理及其唤醒引擎不可用，语音按键和唤醒词均无法使用该助理。"
                        + "其他原车语音功能也可能受到影响。");
        section("USB 权限状态");
        LinearLayout usbCard = Ui.card(host);
        advancedUsbStatus = Ui.text(host, "", 13, Ui.TEXT, false);
        advancedUsbStatus.setTextIsSelectable(true);
        usbCard.setPadding(dp(14), dp(12), dp(14), dp(12));
        usbCard.addView(advancedUsbStatus);
        list.addView(usbCard);
        TextView help = Ui.text(host, "进入本页不会自动请求 Root。Root 状态仅代表本次应用运行期间"
                + "最近一次检查，管理器可能随时撤销授权；再次点击申请可重新验证。"
                + "申请仅验证 Root 身份，不修改 USB 权限或系统文件。",
                13, Ui.TEXT_SECONDARY, false);
        help.setPadding(dp(8), dp(12), dp(8), dp(12));
        list.addView(help);
        updateAdvancedStatus();
        return page;
    }

    private void vehicleVoiceRow(String label, String packageName, String warning) {
        LinearLayout row = baseRow(true);
        row.addView(title(label), grow());
        Switch toggle = new Switch(host);
        toggle.setContentDescription(label);
        row.addView(toggle);
        Runnable refresh = () -> {
            try {
                android.content.pm.ApplicationInfo application = VehicleVoiceControl.application(host, packageName);
                toggle.setChecked(!application.enabled);
                toggle.setEnabled(true);
                row.setEnabled(true);
            } catch (android.content.pm.PackageManager.NameNotFoundException exception) {
                toggle.setChecked(false);
                toggle.setEnabled(false);
                row.setEnabled(false);
                toggle.setText("未安装");
                android.util.Log.i("AutoPlayVoice", "Vehicle voice package not installed: " + packageName);
            }
        };
        voiceStatusRefreshers.add(refresh);
        refresh.run();
        View.OnClickListener change = view -> {
            boolean disable;
            try {
                disable = VehicleVoiceControl.application(host, packageName).enabled;
                toggle.setChecked(!disable);
            } catch (android.content.pm.PackageManager.NameNotFoundException exception) {
                refresh.run();
                android.widget.Toast.makeText(host, "应用未安装：" + packageName,
                        android.widget.Toast.LENGTH_LONG).show();
                return;
            }
            new AlertDialog.Builder(host)
                    .setTitle(disable ? label : "恢复原车语音应用")
                    .setMessage((disable ? warning : "将重新启用此应用，恢复其运行资格。"
                            + "若另一个语音组件仍被禁用，完整语音功能可能仍不可用。")
                            + "\n\n" + packageName + "\n\n需要 Root，不卸载应用、不清除数据。"
                            + "禁用状态由系统保存，退出 PlayAuto 或恢复默认设置不会自动恢复。"
                            + "关闭此开关可重新启用，部分车机可能需要重启。")
                    .setNegativeButton("取消", null)
                    .setPositiveButton(disable ? "确认禁用" : "确认恢复", (dialog, which) -> {
                        AlertDialog progress = new AlertDialog.Builder(host)
                                .setTitle("正在修改原车语音状态")
                                .setMessage("请允许 Root 请求，最多等待 30 秒。")
                                .setCancelable(false).show();
                        VehicleVoiceControl.change(host, packageName, disable, result -> {
                            android.util.Log.i("AutoPlayVoice", result);
                            if (progress.isShowing()) progress.dismiss();
                            if (host.isFinishing() || host.isDestroyed()) return;
                            refresh.run();
                            new AlertDialog.Builder(host).setTitle("原车语音操作结果")
                                    .setMessage(result).setPositiveButton("知道了", null).show();
                        });
                    }).show();
        };
        toggle.setOnClickListener(change);
        row.setOnClickListener(change);
        addRow(row);
    }

    void updateAdvancedStatus() {
        if (advancedRootStatus != null) advancedRootStatus.setText(RootUsbAuthorization.rootStatus());
        if (advancedUsbStatus != null) advancedUsbStatus.setText(host.connectionDiagnostics());

        for (Runnable refresh : voiceStatusRefreshers) refresh.run();
    }

    View navigationTestPage() {
        LinearLayout page = newPage("仪表导航调试", null, null, host::showSettings);
        buildClusterNaviDebugSection();
        return page;
    }

    View environmentPage() {
        LinearLayout page = newPage("运行环境检测", "重新检测",
                host::showEnvironmentCheck, host::showSettings);

        LinearLayout summary = Ui.card(host);
        summary.setOrientation(LinearLayout.HORIZONTAL);
        summary.setGravity(Gravity.CENTER_VERTICAL);
        summary.setPadding(dp(20), dp(20), dp(20), dp(20));
        FrameHolder holder = new FrameHolder(host);
        summary.addView(holder.view, new LinearLayout.LayoutParams(dp(64), dp(64)));
        LinearLayout summaryText = new LinearLayout(host);
        summaryText.setOrientation(LinearLayout.VERTICAL);
        summaryText.setPadding(dp(16), 0, 0, 0);
        TextView summaryTitle = Ui.text(host, "检测中...", 18, Ui.TEXT, true);
        TextView summaryHint = Ui.text(host,
                "「可用」只代表组件已安装启用，不代表服务正在运行", 13, Ui.TEXT_SECONDARY, false);
        summaryText.addView(summaryTitle);
        summaryText.addView(summaryHint);
        summary.addView(summaryText, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        list.addView(summary, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        section("检测项目");
        CheckRow mic = checkRow("麦克风检测");
        CheckRow usb = checkRow("USB检测");
        CheckRow decode = checkRow("解码检测");

        section("原车组件");
        CheckRow cluster = checkRow("仪表投射");
        CheckRow mcu = checkRow("大灯联动");
        mcuRow = mcu;
        gpsRow = checkRow("车机 GPS");

        refreshChecks = () -> {
            if (host.isFinishing() || host.isDestroyed()) return;
            CheckResult micResult = host.checkMicrophone();
            CheckResult usbResult = host.checkUsb();
            CheckResult decodeResult = checkDecoder();
            CheckResult clusterResult = host.checkClusterComponents();
            CheckResult mcuResult = host.checkMcu();
            mic.show(micResult);
            usb.show(usbResult);
            decode.show(decodeResult);
            cluster.show(clusterResult);
            mcu.show(mcuResult);
            refreshGpsCheck();
            boolean allOk = micResult.ok && usbResult.ok && decodeResult.ok;
            holder.showResult(allOk);
            summaryTitle.setText(allOk ? "检测完成" : "存在问题");
            summaryTitle.setTextColor(allOk ? Ui.SUCCESS : Ui.WARNING);
        };
        handler.postDelayed(refreshChecks, 700);
        return page;
    }

    void refreshEnvironmentCheck() {
        if (refreshChecks == null) return;
        handler.removeCallbacks(refreshChecks);
        refreshChecks.run();
    }

    // ---- scaffolding ----

    private LinearLayout newPage(String title, String rightText, Runnable rightAction, Runnable back) {
        return newPage(title, rightText, rightAction, back, false, false);
    }

    private LinearLayout newPage(String title, String rightText, Runnable rightAction, Runnable back,
            boolean showConnectionIcons, boolean allowTwoColumns) {
        releasePageViews();
        LinearLayout page = new LinearLayout(host);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setBackground(Ui.pageBackground());
        if (android.os.Build.VERSION.SDK_INT >= 21) page.setOnApplyWindowInsetsListener((view, insets) -> {
            view.setPadding(insets.getSystemWindowInsetLeft(), insets.getSystemWindowInsetTop(),
                    insets.getSystemWindowInsetRight(), insets.getSystemWindowInsetBottom());
            return insets;
        });

        LinearLayout bar = new LinearLayout(host);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(24), dp(10), dp(24), dp(10));

        View backButton = new Widgets.LinkIcon(host, Widgets.LinkIcon.BACK);
        backButton.setContentDescription("返回");
        Ui.surfaceButton(backButton);
        backButton.setFocusable(true);
        if (android.os.Build.VERSION.SDK_INT >= 26) {
            backButton.setTooltipText("返回");
        }
        backButton.setOnClickListener(view -> back.run());
        bar.addView(backButton, new LinearLayout.LayoutParams(dp(48), dp(48)));

        TextView titleView = Ui.text(host, title, 26, Ui.TEXT, true);
        titleView.setPadding(dp(16), 0, dp(8), 0);
        bar.addView(titleView, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));

        if (showConnectionIcons && host.getResources().getConfiguration().screenWidthDp >= 420) {
            bluetoothStatusIcon = new Widgets.LinkIcon(host, Widgets.LinkIcon.BLUETOOTH);
            bar.addView(bluetoothStatusIcon, new LinearLayout.LayoutParams(dp(48), dp(48)));
            wifiStatusIcon = new Widgets.LinkIcon(host, Widgets.LinkIcon.WIFI);
            wifiStatusIcon.setOnClickListener(view -> host.showConnectionDetails());
            wifiStatusIcon.setFocusable(true);
            LinearLayout.LayoutParams wifiParams = new LinearLayout.LayoutParams(dp(48), dp(48));
            wifiParams.rightMargin = dp(8);
            bar.addView(wifiStatusIcon, wifiParams);
        }
        if (rightText != null) {
            Button action = Ui.button(host, rightText, false);
            action.setOnClickListener(view -> rightAction.run());
            bar.addView(action);
        }
        android.content.res.Configuration configuration = host.getResources().getConfiguration();
        boolean landscape = configuration.orientation
                == android.content.res.Configuration.ORIENTATION_LANDSCAPE;
        boolean wide = landscape && configuration.screenWidthDp >= 1120;
        boolean twoColumns = wide && allowTwoColumns;
        int paneWidth = landscape
                ? Math.min(dp(configuration.screenWidthDp), dp(twoColumns ? 1520 : wide ? 1080 : 840))
                : FrameLayout.LayoutParams.MATCH_PARENT;
        FrameLayout toolbar = new FrameLayout(host);
        toolbar.setBackgroundColor(Ui.BG_TOP);
        toolbar.addView(bar, new FrameLayout.LayoutParams(
                paneWidth, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL));
        page.addView(toolbar);
        View rule = new View(host);
        rule.setBackgroundColor(Ui.DIVIDER);
        page.addView(rule, new LinearLayout.LayoutParams(-1, Math.max(1, dp(1))));

        ScrollView scroll = new ScrollView(host);
        scroll.setScrollbarFadingEnabled(true);
        scroll.setFillViewport(true);
        LinearLayout columns = new LinearLayout(host);
        columns.setOrientation(LinearLayout.HORIZONTAL);
        columns.setPadding(dp(24), dp(8), dp(24), dp(24));
        list = new LinearLayout(host);
        list.setOrientation(LinearLayout.VERTICAL);
        columns.addView(list, new LinearLayout.LayoutParams(0, -2, 1));
        secondColumn = null;
        if (twoColumns) {
            secondColumn = new LinearLayout(host);
            secondColumn.setOrientation(LinearLayout.VERTICAL);
            LinearLayout.LayoutParams right = new LinearLayout.LayoutParams(0, -2, 1);
            right.leftMargin = dp(24);
            columns.addView(secondColumn, right);
        }
        FrameLayout content = new FrameLayout(host);
        FrameLayout.LayoutParams listParams = new FrameLayout.LayoutParams(
                paneWidth, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        content.addView(columns, listParams);
        scroll.addView(content, new ScrollView.LayoutParams(
                ScrollView.LayoutParams.MATCH_PARENT, ScrollView.LayoutParams.WRAP_CONTENT));
        page.addView(scroll, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1));
        group = null;
        return page;
    }

    private void useSecondColumn() {
        if (secondColumn == null) return;
        list = secondColumn;
        group = null;
    }

    void updateOverlayPermissionStatus() {
        if (overlayPermissionStatus == null) return;
        boolean allowed = AndroidCompat.canDrawOverlays(host);
        overlayPermissionStatus.setText(allowed ? "已允许" : "未允许");
        overlayPermissionStatus.setTextColor(allowed ? Ui.ACCENT : Ui.TEXT_SECONDARY);
    }

    void updateBoxFirmwareInfo() {
        if (boxModelValue == null || boxVersionValue == null) return;
        String version = host.boxVersion();
        boolean hasVersion = version != null && !version.trim().isEmpty();
        boxVersionValue.setText(hasVersion ? version : "未连接");
        boxModelValue.setText(hasVersion ? BoxModel.fromFirmwareVersion(version).label : "—");
    }

    @Override void section(String title) {
        LinearLayout heading = new LinearLayout(host);
        heading.setGravity(Gravity.CENTER_VERTICAL);
        heading.setPadding(dp(4), dp(17), 0, dp(10));
        View accent = new View(host);
        accent.setBackground(Ui.rounded(Ui.ACCENT, dp(2)));
        LinearLayout.LayoutParams accentParams = new LinearLayout.LayoutParams(dp(3), dp(14));
        accentParams.rightMargin = dp(9);
        heading.addView(accent, accentParams);
        TextView label = Ui.text(host, title, 15, Ui.TEXT, true);
        if (android.os.Build.VERSION.SDK_INT >= 28) label.setAccessibilityHeading(true);
        heading.addView(label);
        list.addView(heading);
        group = null;
    }

    @Override void addRow(View row) {
        if (group == null) {
            group = Ui.card(host);
            list.addView(group, new LinearLayout.LayoutParams(-1, -2));
        } else {
            group.addView(Ui.divider(host));
        }
        group.addView(row, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
    }

    @Override LinearLayout baseRow(boolean clickable) {
        LinearLayout row = new LinearLayout(host);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(56));
        row.setPadding(dp(18), dp(6), dp(18), dp(6));
        if (clickable) {
            Ui.pressable(row);
        }
        return row;
    }

    @Override LinearLayout.LayoutParams grow() {
        return new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1);
    }

    @Override TextView title(String text) {
        return Ui.text(host, text, 16, Ui.TEXT, false);
    }

    // ---- rows ----

    private void segmentedRow(String title, String[] options, String key, int defaultIndex,
            Runnable onChange) {
        int selected = clamp(prefs().getInt(key, defaultIndex), options.length);
        addSegmentedRow(title, options, selected, index -> prefs().edit().putInt(key, index).apply(),
                onChange);
    }

    private void segmentedValueRow(String title, String[] options, String key, int[] values,
            int defaultIndex, Runnable onChange) {
        if (options.length != values.length) {
            throw new IllegalArgumentException("options and values must match: " + title);
        }
        int selected = selectedValueIndex(values, prefs().getInt(key, values[defaultIndex]),
                defaultIndex);
        addSegmentedRow(title, options, selected,
                index -> prefs().edit().putInt(key, values[index]).apply(), onChange);
    }

    private void addSegmentedRow(String title, String[] options, int selected,
            MainActivity.IntListener selection, Runnable onChange) {
        LinearLayout row = baseRow(false);
        boolean stacked = options.length > 3
                || host.getResources().getConfiguration().screenWidthDp < 420
                || prefs().getInt("font_size", 0) > 0;
        if (stacked) {
            row.setOrientation(LinearLayout.VERTICAL);
            row.setGravity(Gravity.START);
            row.addView(title(title));
        } else {
            row.addView(title(title), grow());
        }

        LinearLayout control = new LinearLayout(host);
        control.setOrientation(LinearLayout.HORIZONTAL);
        control.setPadding(dp(3), dp(3), dp(3), dp(3));
        control.setBackground(Ui.outlined(host, Ui.BACKGROUND, 12, Ui.DIVIDER));
        TextView[] segments = new TextView[options.length];
        for (int i = 0; i < options.length; i++) {
            final int index = i;
            TextView segment = Ui.text(host, options[i], 14, Ui.TEXT_SECONDARY, false);
            segments[i] = segment;
            segment.setGravity(Gravity.CENTER);
            segment.setMinHeight(dp(44));
            segment.setPadding(dp(stacked ? 4 : 10), dp(6), dp(stacked ? 4 : 10), dp(6));
            segment.setOnClickListener(view -> {
                selection.onChanged(index);
                paintSegments(segments, index);
                if (onChange != null) onChange.run();
            });
            segment.setFocusable(true);
            if (stacked) {
                control.addView(segment, new LinearLayout.LayoutParams(0, -2, 1));
            } else {
                control.addView(segment);
            }
        }
        paintSegments(segments, selected);
        if (stacked) {
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
            params.topMargin = dp(8);
            row.addView(control, params);
        } else {
            row.addView(control);
        }
        addRow(row);
    }

    private void paintSegments(TextView[] segments, int selected) {
        for (int i = 0; i < segments.length; i++) {
            boolean on = i == selected;
            segments[i].setSelected(on);
            segments[i].setTextColor(on ? Ui.ON_ACCENT : Ui.TEXT_SECONDARY);
            segments[i].setTypeface(on ? android.graphics.Typeface.DEFAULT_BOLD : android.graphics.Typeface.DEFAULT);
            segments[i].setBackground(Ui.ripple(Ui.RIPPLE,
                    Ui.rounded(on ? Ui.ACCENT : android.graphics.Color.TRANSPARENT, dp(9)),
                    Ui.rounded(android.graphics.Color.WHITE, dp(9))));
        }
    }

    /**
     * 在 {@code values} 中定位当前值；历史遗留的越界值回退到默认项，
     * 避免下拉/分段控件因找不到下标而崩溃。
     */
    static int selectedValueIndex(int[] values, int current, int defaultIndex) {
        for (int i = 0; i < values.length; i++) {
            if (values[i] == current) return i;
        }
        return Math.min(Math.max(defaultIndex, 0), values.length - 1);
    }

    private void choiceRow(String title, String key, String[] choices, int defaultIndex) {
        choiceRow(title, key, choices, defaultIndex, () -> { });
    }

    private void resolutionRow() {
        String[] choices = host.resolutionChoices();
        String selected = host.requestedVideoSizeLabel();
        LinearLayout row = baseRow(true);
        row.addView(title("分辨率"), grow());
        TextView value = Ui.text(host, selected, 15, Ui.ACCENT, true);
        row.addView(value);
        row.addView(chevron());
        row.setOnClickListener(view -> new AlertDialog.Builder(host)
                .setTitle("分辨率")
                .setSingleChoiceItems(choices, java.util.Arrays.asList(choices)
                                .indexOf(host.requestedVideoSizeLabel()), (dialog, which) -> {
                    prefs().edit().putString("video_size", choices[which]).remove("resolution").apply();
                    value.setText(choices[which]);
                    dialog.dismiss();
                    host.onVideoSettingsChanged();
                }).setNegativeButton("取消", null).show());
        addRow(row);
    }

    private void valueChoiceRow(String title, String key, String[] choices, int[] values,
            int defaultValue, Runnable changed) {
        LinearLayout row = baseRow(true);
        row.addView(title(title), grow());
        int selected = valueIndex(values, prefs().getInt(key, defaultValue), defaultValue);
        TextView value = Ui.text(host, choices[selected], 15, Ui.ACCENT, true);
        row.addView(value);
        row.addView(chevron());
        row.setOnClickListener(view -> new AlertDialog.Builder(host)
                .setTitle(title)
                .setSingleChoiceItems(choices,
                        valueIndex(values, prefs().getInt(key, defaultValue), defaultValue),
                        (dialog, which) -> {
                            prefs().edit().putInt(key, values[which]).apply();
                            value.setText(choices[which]);
                            dialog.dismiss();
                            changed.run();
                        }).setNegativeButton("取消", null).show());
        addRow(row);
    }

    /** 定位选项下标；未匹配时回退到默认值对应的位置，避免历史越界值导致崩溃。 */
    private static int valueIndex(int[] values, int selected, int defaultValue) {
        for (int i = 0; i < values.length; i++) if (values[i] == selected) return i;
        for (int i = 0; i < values.length; i++) if (values[i] == defaultValue) return i;
        return 0;
    }

    @Override void choiceRow(String title, String key, String[] choices, int defaultIndex, Runnable changed) {
        LinearLayout row = baseRow(true);
        row.addView(title(title), grow());
        TextView value = Ui.text(host,
                choices[clamp(prefs().getInt(key, defaultIndex), choices.length)],
                15, Ui.ACCENT, true);
        row.addView(value);
        row.addView(chevron());
        row.setOnClickListener(view -> new AlertDialog.Builder(host)
                .setTitle(title)
                .setSingleChoiceItems(choices, clamp(prefs().getInt(key, defaultIndex), choices.length),
                        (dialog, which) -> {
                            prefs().edit().putInt(key, which).apply();
                            value.setText(choices[which]);
                            dialog.dismiss();
                            changed.run();
                        })
                .setNegativeButton("取消", null)
                .show());
        addRow(row);
    }

    private void nameDialog(boolean bluetooth) {
        String key = bluetooth ? "box_bt_name" : "box_wifi_name";
        EditText input = new EditText(host);
        input.setSingleLine();
        input.setText(prefs().getString(key, ""));
        input.setHint("名称最多 15 个 UTF-8 字节");
        AlertDialog dialog = new AlertDialog.Builder(host)
                .setTitle(bluetooth ? "盒子蓝牙名称" : "盒子 Wi-Fi 名称")
                .setView(input).setPositiveButton("保存", null).setNegativeButton("取消", null).create();
        dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            String name = input.getText().toString().trim();
            try {
                BoxSetting.name(bluetooth, name);
            } catch (IllegalArgumentException exception) {
                input.setError(exception.getMessage());
                return;
            }
            prefs().edit().putString(key, name).apply();
            host.onBoxSettingsChanged();
            dialog.dismiss();
        }));
        dialog.show();
    }

    void updateBoxNames() {
        if (boxBluetoothName != null) boxBluetoothName.setText(host.boxNameText(true));
        if (boxWifiName != null) boxWifiName.setText(host.boxNameText(false));
    }

    private TextView boxNameRow(String label, boolean bluetooth) {
        LinearLayout row = baseRow(true);
        row.addView(title(label), grow());
        TextView value = Ui.text(host, host.boxNameText(bluetooth), 14, Ui.TEXT_SECONDARY, false);
        value.setSingleLine();
        value.setEllipsize(android.text.TextUtils.TruncateAt.END);
        value.setMaxWidth(dp(220));
        value.setGravity(Gravity.END);
        row.addView(value);
        row.addView(chevron());
        row.setOnClickListener(view -> nameDialog(bluetooth));
        addRow(row);
        return value;
    }

    View steeringPage() {
        SteeringProtocol.migrate(prefs());
        LinearLayout page = newPage("方控学习", "取消学习", this::cancelSteeringLearning, host::showSettings);
        steeringHint = Ui.text(host, "选择功能后按一下方向盘键：短按绑定单击，按住 0.8 秒绑定长按",
                15, Ui.TEXT, true);
        steeringHint.setPadding(dp(8), dp(8), dp(8), dp(8));
        list.addView(steeringHint);
        int columns = host.getResources().getConfiguration().orientation
                == android.content.res.Configuration.ORIENTATION_LANDSCAPE ? 3 : 2;
        LinearLayout tileRow = null;
        for (int i = 0; i < STEERING_COMMANDS.length; i++) {
            int command = STEERING_COMMANDS[i];
            String actionName = selectedSteeringActionName(command);
            if (i % columns == 0) {
                tileRow = new LinearLayout(host);
                tileRow.setOrientation(LinearLayout.HORIZONTAL);
                list.addView(tileRow, new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
            }
            LinearLayout row = Ui.card(host);
            if (android.os.Build.VERSION.SDK_INT >= 21) row.setElevation(0);
            row.setMinimumHeight(dp(94));
            row.setPadding(dp(12), dp(10), dp(12), dp(10));
            row.setGravity(Gravity.CENTER);
            row.setBackground(Ui.ripple(
                    Ui.RIPPLE, Ui.rounded(Ui.CARD, dp(12)), null));
            LinearLayout labels = new LinearLayout(host);
            labels.setOrientation(LinearLayout.VERTICAL);
            labels.setGravity(Gravity.CENTER);
            TextView label = Ui.text(host, actionName, 16, Ui.TEXT, true);
            label.setGravity(Gravity.CENTER);
            labels.addView(label);
            steeringBindings[i] = Ui.text(host, "", 13, Ui.TEXT_SECONDARY, false);
            steeringBindings[i].setGravity(Gravity.CENTER);
            steeringBindings[i].setMaxLines(3);
            steeringBindings[i].setPadding(0, dp(6), 0, 0);
            labels.addView(steeringBindings[i]);
            row.addView(labels);
            row.setContentDescription("学习" + actionName);
            row.setOnClickListener(view -> startLearning(row, command));
            LinearLayout.LayoutParams tileParams = new LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.MATCH_PARENT, 1);
            tileParams.setMargins(dp(4), dp(4), dp(4), dp(4));
            tileRow.addView(row, tileParams);
        }
        Button clear = Ui.button(host, "清除已学习按键", false);
        clear.setOnClickListener(view -> {
            cancelSteeringLearning();
            confirmClearSteeringBindings();
        });
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        params.topMargin = dp(20);
        list.addView(clear, params);
        section("按键日志");
        toggleRow("记录按键日志", STEERING_LOG_PREFERENCE, false, value -> {
            if (!value) clearSteeringLog();
            updateSteeringLogCard();
        });
        LinearLayout logCard = Ui.card(host);
        steeringLogCard = logCard;
        if (android.os.Build.VERSION.SDK_INT >= 21) logCard.setElevation(0);
        logCard.setPadding(dp(14), dp(12), dp(14), dp(12));
        Button clearLog = Ui.button(host, "清除日志", false);
        clearLog.setMinimumHeight(dp(48));
        clearLog.setOnClickListener(view -> {
            clearSteeringLog();
        });
        LinearLayout.LayoutParams clearLogParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        clearLogParams.gravity = Gravity.END;
        clearLogParams.bottomMargin = dp(8);
        logCard.addView(clearLog, clearLogParams);
        logCard.addView(Ui.text(host,
                "记录 Android 按键和厂家广播，保留最近 50 条。",
                12, Ui.TEXT_SECONDARY, false));
        ScrollView logScroll = new ScrollView(host);
        steeringLog = Ui.text(host, "", 12, Ui.TEXT, false);
        steeringLog.setTypeface(android.graphics.Typeface.MONOSPACE);
        steeringLog.setPadding(0, dp(10), 0, 0);
        logScroll.addView(steeringLog);
        logCard.addView(logScroll, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(180)));
        list.addView(logCard);
        updateSteeringLog();
        updateSteeringLogCard();
        updateSteeringBindings();
        return page;
    }

    void refreshGpsCheck() {
        if (gpsRow == null || !gpsRow.badge.isShown()) return;
        CheckResult result = host.checkGps();
        gpsRow.detail.setVisibility(View.VISIBLE);
        gpsRow.detail.setText(result.text);
        gpsRow.badge.setText(result.ok ? "✓" : "—");
        gpsRow.badge.setTextColor(result.ok ? Ui.SUCCESS : Ui.TEXT_SECONDARY);
    }

    void refreshMcuCheck() {
        if (mcuRow != null && mcuRow.badge.isShown()) mcuRow.show(host.checkMcu());
    }

    void releasePageViews() {
        mcuRow = null;
        gpsRow = null;
        gpsToggle = null;
        if (refreshChecks != null) handler.removeCallbacks(refreshChecks);
        refreshChecks = null;
        list = secondColumn = group = null;
        advancedRootStatus = advancedUsbStatus = null;
        carLogoPreview = null;
        voiceStatusRefreshers.clear();
        overlayPermissionStatus = null;
        cancelSteeringLearning();
        steeringHint = null;
        steeringLog = null;
        steeringLogCard = null;
        releaseClusterViews();
        boxBluetoothName = boxWifiName = null;
        boxModelValue = boxVersionValue = null;
        java.util.Arrays.fill(steeringBindings, null);
        bluetoothStatusIcon = wifiStatusIcon = null;
    }

    private void navigationRow(String title, Runnable action) {
        navigationRow(title, null, action);
    }

    private void navigationRow(String title, String detail, Runnable action) {
        LinearLayout row = baseRow(true);
        row.addView(title(title), grow());
        if (detail != null) row.addView(Ui.text(host, detail, 14, Ui.TEXT_SECONDARY, false));
        row.addView(chevron());
        row.setOnClickListener(view -> action.run());
        addRow(row);
    }

    private LinearLayout infoRow(String title, String value) {
        return infoRow(title, Ui.text(host, value, 15, Ui.TEXT_SECONDARY, false));
    }

    private LinearLayout infoRow(String title, TextView valueView) {
        LinearLayout row = baseRow(false);
        row.addView(title(title), grow());
        valueView.setGravity(Gravity.END);
        row.addView(valueView);
        addRow(row);
        return row;
    }

    void updateConnectionStatus(boolean bluetooth, boolean wifi) {
        if (bluetoothStatusIcon != null) {
            bluetoothStatusIcon.setOn(bluetooth);
            bluetoothStatusIcon.setContentDescription(bluetooth ? "蓝牙已连接" : "蓝牙未连接");
        }
        if (wifiStatusIcon != null) {
            wifiStatusIcon.setOn(wifi);
            wifiStatusIcon.setContentDescription((wifi ? "Wi-Fi已连接" : "Wi-Fi未连接") + "，查看连接详情");
        }
    }

    @Override void toggleRow(String title, String key, boolean defaultValue, MainActivity.BooleanListener listener) {
        toggleRow(title, key, defaultValue, listener, null);
    }

    private Switch toggleRow(String title, String key, boolean defaultValue,
            MainActivity.BooleanListener listener, Runnable help) {
        LinearLayout row = baseRow(true);
        if (help == null) {
            row.addView(title(title), grow());
        } else {
            LinearLayout label = new LinearLayout(host);
            label.setOrientation(LinearLayout.HORIZONTAL);
            label.setGravity(Gravity.CENTER_VERTICAL);
            label.addView(title(title), grow());

            FrameLayout helpButton = new FrameLayout(host);
            helpButton.setContentDescription(BootStartReceiver.PREFERENCE.equals(key)
                    ? "开机启动说明" : title + "说明");
            Ui.pressable(helpButton);
            TextView icon = Ui.text(host, "!", 13, Ui.TEXT_SECONDARY, true);
            icon.setGravity(Gravity.CENTER);
            icon.setIncludeFontPadding(false);
            android.graphics.drawable.GradientDrawable circle =
                    new android.graphics.drawable.GradientDrawable();
            circle.setShape(android.graphics.drawable.GradientDrawable.OVAL);
            circle.setColor(android.graphics.Color.TRANSPARENT);
            circle.setStroke(dp(1), Ui.TEXT_SECONDARY);
            icon.setBackground(circle);
            helpButton.addView(icon, new FrameLayout.LayoutParams(dp(18), dp(18), Gravity.CENTER));
            helpButton.setOnClickListener(view -> help.run());
            label.addView(helpButton, new LinearLayout.LayoutParams(dp(48), dp(48)));
            row.addView(label, grow());
        }
        Switch toggle = new Switch(host);
        toggle.setContentDescription(title);
        toggle.setChecked(prefs().getBoolean(key, defaultValue));
        toggle.setOnCheckedChangeListener((button, checked) -> {
            prefs().edit().putBoolean(key, checked).apply();
            listener.onChanged(checked);
        });
        row.addView(toggle);
        row.setOnClickListener(view -> toggle.toggle());
        addRow(row);
        return toggle;
    }

    @Override void sliderRow(String title, int max, String key, int defaultValue, String unit,
            MainActivity.IntListener listener) {
        LinearLayout row = new LinearLayout(host);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setPadding(dp(16), dp(12), dp(16), dp(6));

        LinearLayout top = new LinearLayout(host);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.addView(title(title), grow());
        int current = Math.max(0, Math.min(max, prefs().getInt(key, defaultValue)));
        TextView chip = Ui.text(host, current + " " + unit, 13, Ui.ACCENT, true);
        chip.setPadding(dp(10), dp(4), dp(10), dp(4));
        chip.setBackground(Ui.rounded(Ui.ACCENT_SOFT, dp(10)));
        top.addView(chip);
        row.addView(top);

        SeekBar bar = new SeekBar(host);
        bar.setContentDescription(title);
        bar.setMax(max);
        bar.setProgress(current);
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                chip.setText(progress + " " + unit);
                if (fromUser) {
                    prefs().edit().putInt(key, progress).apply();
                    listener.onChanged(progress);
                }
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
            }
        });
        row.addView(bar, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        addRow(row);
    }

    private void carLogoRow() {
        LinearLayout row = baseRow(true);
        row.addView(title("OEM 设置"), grow());
        carLogoPreview = new ImageView(host);
        carLogoPreview.setScaleType(ImageView.ScaleType.FIT_CENTER);
        row.addView(carLogoPreview, new LinearLayout.LayoutParams(dp(44), dp(44)));
        row.addView(chevron());
        row.setOnClickListener(view -> host.showCarLogoPicker());
        addRow(row);
        refreshCarLogo();
    }

    void refreshCarLogo() {
        if (carLogoPreview != null) {
            Bitmap bitmap = host.carLogoBitmap();
            carLogoPreview.setImageBitmap(bitmap);
        }
    }

    private TextView chevron() {
        TextView arrow = Ui.text(host, "›", 24, Ui.TEXT_DISABLED, false);
        arrow.setPadding(dp(10), 0, 0, 0);
        return arrow;
    }

    private static int clamp(int index, int length) {
        return Math.max(0, Math.min(index, length - 1));
    }

    // ---- environment check ----

    private final class FrameHolder {
        final android.widget.FrameLayout view;
        private final ProgressBar spinner;
        private final TextView mark;

        FrameHolder(android.content.Context context) {
            view = new android.widget.FrameLayout(context);
            view.setBackground(Ui.rounded(Ui.ACCENT_SOFT, dp(32)));
            spinner = new ProgressBar(context, null, android.R.attr.progressBarStyleSmall);
            AndroidCompat.tintSpinner(spinner);
            spinner.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            view.addView(spinner, new android.widget.FrameLayout.LayoutParams(
                    dp(28), dp(28), Gravity.CENTER));
            mark = Ui.text(context, "", 30, Ui.ACCENT, true);
            mark.setGravity(Gravity.CENTER);
            mark.setVisibility(View.GONE);
            view.addView(mark, new android.widget.FrameLayout.LayoutParams(
                    android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
                    android.widget.FrameLayout.LayoutParams.MATCH_PARENT));
        }

        void showResult(boolean ok) {
            spinner.setVisibility(View.GONE);
            view.setBackground(Ui.rounded(ok ? Ui.ACCENT_SOFT : Ui.DIVIDER, dp(32)));
            mark.setText(ok ? "✓" : "!");
            mark.setTextColor(ok ? Ui.SUCCESS : Ui.WARNING);
            mark.setVisibility(View.VISIBLE);
        }
    }

    private final class CheckRow {
        private final TextView badge;
        private final TextView detail;

        CheckRow(TextView badge, TextView detail) {
            this.badge = badge;
            this.detail = detail;
        }

        void show(CheckResult result) {
            badge.setText(result.ok ? "✓" : "✗");
            badge.setTextColor(result.ok ? Ui.SUCCESS : Ui.WARNING);
            badge.setBackground(Ui.rounded(result.ok ? Ui.ACCENT_SOFT : Ui.DIVIDER, dp(16)));
            detail.setText(result.text);
        }
    }

    private CheckRow checkRow(String title) {
        LinearLayout row = baseRow(false);
        row.setMinimumHeight(dp(64));
        TextView badge = Ui.text(host, "…", 16, Ui.TEXT_DISABLED, true);
        badge.setGravity(Gravity.CENTER);
        badge.setBackground(Ui.rounded(Ui.DIVIDER, dp(16)));
        row.addView(badge, new LinearLayout.LayoutParams(dp(32), dp(32)));
        LinearLayout labels = new LinearLayout(host);
        labels.setOrientation(LinearLayout.VERTICAL);
        labels.setPadding(dp(14), 0, 0, 0);
        labels.addView(title(title));
        TextView detail = Ui.text(host, "检测中", 13, Ui.TEXT_SECONDARY, false);
        labels.addView(detail);
        row.addView(labels, grow());
        addRow(row);
        return new CheckRow(badge, detail);
    }
}
