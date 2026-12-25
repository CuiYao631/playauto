package cn.autoplay.replacement;

import android.app.AlertDialog;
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
    private LinearLayout secondColumn;
    private LinearLayout group;
    private TextView steeringTab;
    private TextView overlayPermissionStatus;
    private TextView boxBluetoothName;
    private TextView boxWifiName;
    private TextView boxModelValue;
    private TextView boxVersionValue;
    private TextView environmentTab;
    private Runnable refreshChecks;
    private CheckRow mcuRow;
    private CheckRow gpsRow;
    private TextView advancedRootStatus;
    private TextView advancedUsbStatus;

    private final java.util.ArrayList<Runnable> voiceStatusRefreshers = new java.util.ArrayList<>();

    SettingsScreens(MainActivity host) {
        super(host);
    }

    // ---- pages ----

    View settingsPage(int targetPage) {
        releasePageViews();
        Sidebar sidebar = new Sidebar();
        ScrollView scroll = new ScrollView(host);
        LinearLayout page = settingsShell(sidebar, scroll, host::showMain, false);
        FrameLayout panels = new FrameLayout(host);
        panels.setPadding(dp(30), dp(20), dp(32), dp(20));
        scroll.addView(panels);

        sidebar.category(sidebar.display, panels, false);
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
        segmentedValueRow("夜间模式", new String[]{"跟随手机", "大灯联动"}, HeadlightNightMode.PREF_MODE,
                new int[]{HeadlightNightMode.FOLLOW_PHONE, HeadlightNightMode.FOLLOW_HEADLIGHTS},
                EditionPreferences.DEFAULT_NIGHT_MODE, host::onNightModeChanged);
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

        sidebar.category(sidebar.projection, panels, false);
        toggleRow("歌曲封面显示", S111AlbumCover.PREF_ENABLED, true, host::onAlbumCoverChanged);
        gpsToggle = toggleRow("车机 GPS 定位共享", CarGps.PREF_ENABLED, false,
                host::onGpsSharingChanged, host::showGpsSharingHelp);
        navigationRow("仪表导航调试", host::showNavigationTest);

        steeringTab = sidebar.steering;
        sidebar.category(steeringTab, panels, false);
        addSteeringLearning();

        sidebar.category(sidebar.more, panels, true);
        addMoreSettings();

        environmentTab = sidebar.environment;
        sidebar.category(environmentTab, panels, false);
        addEnvironmentCheck();

        sidebar.category(sidebar.box, panels, true);
        addBoxInfo();
        sidebar.category(sidebar.about, panels, false);
        addSoftwareInfo();

        if (targetPage == MainActivity.PAGE_STEERING) selectedCategory = sidebar.tabs.indexOfChild(steeringTab);
        if (targetPage == MainActivity.PAGE_MORE) selectedCategory = sidebar.tabs.indexOfChild(sidebar.more);
        sidebar.select(panels, selectedCategory);
        return page;
    }

    private android.graphics.drawable.Drawable helpArt(String name) {
        int id = host.getResources().getIdentifier("oem_" + name, "drawable", host.getPackageName());
        return host.getResources().getDrawable(id);
    }

    private int selectedCategory;

    private android.graphics.drawable.Drawable helpTabIcon(String name) {
        android.graphics.drawable.StateListDrawable icon = new android.graphics.drawable.StateListDrawable();
        icon.addState(new int[]{android.R.attr.state_selected}, helpArt("help_icon_" + name + "_p"));
        icon.addState(new int[0], helpArt("help_icon_" + name + "_n"));
        icon.setBounds(0, 0, dp(44), dp(34));
        return icon;
    }

    private android.graphics.drawable.Drawable settingsTabIcon(String name) {
        android.graphics.drawable.StateListDrawable icon = new android.graphics.drawable.StateListDrawable();
        for (boolean active : new boolean[]{true, false}) {
            android.graphics.drawable.Drawable image = helpArt(name).mutate();
            image.setColorFilter(active ? 0xFFFFFFFF : 0xFF96999D, android.graphics.PorterDuff.Mode.SRC_IN);
            icon.addState(active ? new int[]{android.R.attr.state_selected} : new int[0], image);
        }
        icon.setBounds(0, 0, dp(34), dp(34));
        return icon;
    }

    boolean isSteeringSelected() {
        return steeringTab != null && steeringTab.isSelected();
    }

    // 升级页和普通设置共用一份菜单。仅普通设置绑定面板和导航事件。
    private final class Sidebar extends ScrollView {
        final LinearLayout tabs = new LinearLayout(host);
        final TextView display = tab("显示", helpTabIcon("vedio"));
        final TextView projection = tab("仪表投射", helpTabIcon("yongche"));
        final TextView steering = tab("方控学习", Widgets.steeringIcon(dp(34)));
        final TextView more = tab("更多设置", settingsTabIcon("more_settings"));
        final TextView environment = tab("环境检测", settingsTabIcon("environment"));
        final TextView box = tab(Ui.BOX_SETTINGS, settingsTabIcon("about_box"));
        final TextView about = tab("关于软件", settingsTabIcon("about_software"));

        Sidebar() {
            super(host);
            tabs.setOrientation(LinearLayout.VERTICAL);
            addView(tabs);
        }

        private TextView tab(String name, android.graphics.drawable.Drawable icon) {
            TextView tab = Ui.text(host, name, 27, Ui.TEXT, false);
            tab.setGravity(Gravity.LEFT | Gravity.CENTER_VERTICAL);
            int inset = (dp(44) - icon.getBounds().width()) / 2;
            tab.setPadding(dp(12) + inset, 0, 0, 0);
            tab.setCompoundDrawables(icon, null, null, null);
            tab.setCompoundDrawablePadding(dp(12) + inset);
            tabs.addView(tab, new LinearLayout.LayoutParams(-1, dp(76)));
            return tab;
        }

        void category(TextView tab, FrameLayout panels, boolean splitOnWideScreens) {
            tab.setFocusable(true);
            tab.setOnClickListener(view -> {
                select(panels, tabs.indexOfChild(view));
                if (view == environmentTab) host.requestEnvironmentMicrophone();
            });
            boolean split = splitOnWideScreens && host.getResources().getConfiguration().screenWidthDp >= 1360;
            panels.addView(createColumns(split), new FrameLayout.LayoutParams(-1, -2));
            group = null;
        }

        void select(FrameLayout panels, int selected) {
            if (isSteeringSelected() && selected != selectedCategory) cancelSteeringLearning();
            selectedCategory = selected;
            ((ScrollView) panels.getParent()).scrollTo(0, 0);
            for (int i = 0; i < tabs.getChildCount(); i++) {
                panels.getChildAt(i).setVisibility(i == selected ? VISIBLE : GONE);
            }
            highlight(selected);
            refreshEnvironmentCheck();
        }

        void highlight(int selected) {
            for (int i = 0; i < tabs.getChildCount(); i++) {
                styleTab((TextView) tabs.getChildAt(i), i == selected);
            }
            View tab = tabs.getChildAt(selected);
            post(() -> {
                if (tab.getBottom() > getScrollY() + getHeight()) scrollTo(0, tab.getBottom() - getHeight());
                else if (tab.getTop() < getScrollY()) scrollTo(0, tab.getTop());
            });
        }

        private void styleTab(TextView tab, boolean active) {
            tab.setSelected(active);
            tab.setTextColor(active ? 0xFFFFFFFF : 0xFFC9C9C9);
            tab.setShadowLayer(active ? dp(3) : 0, 0, dp(2), 0xFF000000);
            // The OEM highlight is translucent. Stack it for contrast over the wallpaper.
            android.graphics.drawable.Drawable[] art = new android.graphics.drawable.Drawable[active ? 5 : 1];
            for (int j = 0; j < art.length; j++) {
                art[j] = helpArt(active ? "help_button_zuo_p" : "help_button_line");
            }
            android.graphics.drawable.LayerDrawable layers = new android.graphics.drawable.LayerDrawable(art);
            if (!active) layers.setLayerInset(0, 0, tab.getLayoutParams().height - dp(1), 0, 0);
            tab.setBackground(Ui.ripple(Ui.RIPPLE, layers, null));
        }
    }

    private void addSoftwareInfo() {
        list.setGravity(Gravity.CENTER_HORIZONTAL);
        int top = host.getResources().getConfiguration().screenHeightDp >= 640 ? 72 : 16;
        list.setPadding(0, dp(top), 0, dp(16));

        // Apple Developer CarPlay artwork, independent of the launcher variant.
        ImageView icon = new ImageView(host);
        icon.setImageResource(host.getResources().getIdentifier("about_carplay", "drawable", host.getPackageName()));
        icon.setScaleType(ImageView.ScaleType.FIT_CENTER);
        icon.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        list.addView(icon, new LinearLayout.LayoutParams(dp(128), dp(128)));

        TextView name = Ui.text(host, "Apple CarPlay", 30, Ui.TEXT, true);
        name.setGravity(Gravity.CENTER);
        name.setPadding(0, dp(12), 0, 0);
        list.addView(name);

        TextView version = Ui.text(host, "软件版本  " + host.appVersion(), 18, Ui.TEXT_SECONDARY, false);
        version.setGravity(Gravity.CENTER);
        version.setMinHeight(dp(52));
        Ui.pressable(version);
        version.setPadding(dp(16), 0, dp(16), 0);
        version.setOnClickListener(view -> host.onVersionTapped());
        list.addView(version, new LinearLayout.LayoutParams(-2, -2));

        LinearLayout actions = new LinearLayout(host);
        actions.setMinimumWidth(dp(464));
        Button update = Ui.button(host, "检查更新", false);
        update.setOnClickListener(view -> host.showUpdateCheck());
        actions.addView(update, new LinearLayout.LayoutParams(0, dp(58), 1));
        Button sponsor = Ui.button(host, "赞助一下", false);
        sponsor.setOnClickListener(view -> new SponsorDialog().show(host.getFragmentManager(), "sponsor"));
        LinearLayout.LayoutParams sponsorParams = new LinearLayout.LayoutParams(0, dp(58), 1);
        sponsorParams.leftMargin = dp(16);
        actions.addView(sponsor, sponsorParams);
        LinearLayout.LayoutParams actionParams = new LinearLayout.LayoutParams(-2, -2);
        actionParams.topMargin = dp(24);
        list.addView(actions, actionParams);
    }

    private void addBoxInfo() {
        // 1920 × 720 下左栏七行均可见，避免重启入口落到底栏下方。
        int rowHeight = dp(56);
        section("盒子信息");
        boxModelValue = Ui.text(host, "", 15, Ui.TEXT_SECONDARY, false);
        boxVersionValue = Ui.text(host, "", 15, Ui.TEXT_SECONDARY, false);
        infoRow("盒子型号", boxModelValue).setMinimumHeight(rowHeight);
        infoRow("盒子版本", boxVersionValue).setMinimumHeight(rowHeight);
        navigationRow("连接详情", host::showConnectionDetails).setMinimumHeight(rowHeight);
        updateBoxFirmwareInfo();

        section("连接管理");
        navigationRow("断开当前连接的手机", host::onManualDisconnectTapped).setMinimumHeight(rowHeight);
        navigationRow("指定回连手机", host::showAutoConnectDevicePicker).setMinimumHeight(rowHeight);
        navigationRow("删除已配对手机", host::showPairedDeviceRemoval).setMinimumHeight(rowHeight);
        navigationRow("立即重启盒子", host::onRebootBoxTapped).setMinimumHeight(rowHeight);

        useSecondColumn();
        section("盒子配置（部分设置需重连手机）");
        boxBluetoothName = boxNameRow("蓝牙名称", true);
        boxWifiName = boxNameRow("Wi-Fi 名称", false);
        segmentedRow("Wi-Fi 频段", new String[]{"2.4 GHz", "5 GHz"}, "wifi_band", 1, host::onBoxSettingsChanged);
        segmentedRow("Dock 栏位置", new String[]{"默认", "底部", "驾驶侧"},
                "dock_position", 0, host::onBoxSettingsChanged);
    }

    private void addMoreSettings() {
        LinearLayout primaryColumn = list;

        section("显示");
        // Keep the existing integer preference used by projection and older installs.
        addToggleRow("应用全屏", host.isFullscreenApp(), enabled -> {
            prefs().edit().putInt("fullscreen", enabled ? 0 : 1).apply();
            host.onFullscreenChanged();
        }, null);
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
    }

    View advancedPage() {
        LinearLayout page = newPage("高级功能", host::showMore);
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

    private Switch oemSwitch(LinearLayout row, String label) {
        int layout = host.getResources().getIdentifier("oem_switch", "layout", host.getPackageName());
        Switch toggle = (Switch) host.getLayoutInflater().inflate(layout, row, false);
        toggle.setContentDescription(label);
        row.addView(toggle);
        return toggle;
    }

    private void vehicleVoiceRow(String label, String packageName, String warning) {
        LinearLayout row = baseRow(true);
        row.addView(title(label), grow());
        Switch toggle = oemSwitch(row, label);
        Runnable refresh = () -> {
            try {
                android.content.pm.ApplicationInfo application = VehicleVoiceControl.application(host, packageName);
                toggle.setText("");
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
        LinearLayout page = newPage("仪表导航调试", host::showSettings);
        navigationOverlayToggle = toggleRow("导航数据悬浮窗", NavigationDataOverlay.PREF_ENABLED, false,
                host::onNavigationOverlayChanged, host::showNavigationOverlayHelp);
        buildClusterNaviDebugSection();
        return page;
    }

    void refreshEnvironmentCheck() {
        if (environmentTab != null && environmentTab.isSelected()) refreshChecks.run();
    }

    private void addEnvironmentCheck() {
        LinearLayout summary = Ui.card(host);
        summary.setOrientation(LinearLayout.HORIZONTAL);
        summary.setGravity(Gravity.CENTER_VERTICAL);
        summary.setPadding(dp(12), dp(16), dp(18), dp(16));
        FrameHolder holder = new FrameHolder(host);
        summary.addView(holder.view, new LinearLayout.LayoutParams(dp(64), dp(64)));
        LinearLayout summaryText = new LinearLayout(host);
        summaryText.setOrientation(LinearLayout.VERTICAL);
        summaryText.setPadding(dp(16), 0, 0, 0);
        TextView summaryTitle = Ui.text(host, "正在检测环境", 27, Ui.TEXT, true);
        TextView summaryHint = Ui.text(host,
                "正在检查麦克风、USB 连接和视频解码", 18, Ui.TEXT_SECONDARY, false);
        summaryText.addView(summaryTitle);
        summaryHint.setPadding(0, dp(4), dp(8), 0);
        summaryText.addView(summaryHint);
        summary.addView(summaryText, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        Button retry = Ui.button(host, "重新检测", false);
        retry.setMinWidth(dp(144));
        retry.setMinHeight(dp(58));
        retry.setOnClickListener(view -> {
            host.requestEnvironmentMicrophone();
            refreshEnvironmentCheck();
        });
        summary.addView(retry);
        list.addView(summary);

        LinearLayout panel = list;
        panel.addView(createColumns(host.getResources().getConfiguration().screenWidthDp >= 1360));
        section("基础功能", 21);
        CheckRow mic = checkRow("麦克风");
        CheckRow usb = checkRow("USB 连接");
        CheckRow decode = checkRow("视频解码");

        useSecondColumn();
        section("原车组件", 21);
        CheckRow cluster = checkRow("仪表投射");
        CheckRow mcu = checkRow("大灯联动");
        mcuRow = mcu;
        gpsRow = checkRow("车机 GPS");

        TextView note = Ui.text(host, "仪表投射仅检查原车组件。开启定位共享并连接 CarPlay 后，可查看 GPS 状态。", 17, Ui.TEXT_SECONDARY, false);
        note.setPadding(dp(18), dp(22), dp(18), dp(8));
        list.addView(note);

        Runnable check = () -> {
            if (!summary.isShown()) return;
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
            int passed = (micResult.ok ? 1 : 0) + (usbResult.ok ? 1 : 0) + (decodeResult.ok ? 1 : 0);
            boolean allOk = passed == 3;
            holder.showResult(allOk);
            summaryTitle.setText(allOk ? "基础功能正常" : "基础功能有 " + (3 - passed) + " 项未通过");
            summaryHint.setText(allOk ? "麦克风、USB 连接和视频解码均可用"
                    : !micResult.ok ? micResult.text : !usbResult.ok ? usbResult.text : decodeResult.text);
            summaryTitle.setTextColor(allOk ? Ui.SUCCESS : Ui.WARNING);
        };
        refreshChecks = () -> {
            holder.showProgress();
            summaryTitle.setText("正在检测环境");
            summaryHint.setText("正在检查麦克风、USB 连接和视频解码");
            summaryTitle.setTextColor(Ui.TEXT);
            for (CheckRow row : new CheckRow[]{mic, usb, decode, cluster, mcu}) row.showProgress();
            summary.removeCallbacks(check);
            summary.postDelayed(check, 300);
        };
    }

    // ---- scaffolding ----

    void refreshGpsCheck() {
        if (gpsRow == null || !gpsRow.badge.isShown()) return;
        CheckResult result = host.checkGps();
        gpsRow.detail.setVisibility(View.VISIBLE);
        gpsRow.detail.setText(result.text);
        gpsRow.badge.setText(result.ok ? "可用" : "—");
        gpsRow.badge.setTextColor(result.ok ? Ui.SUCCESS : Ui.TEXT_SECONDARY);
    }

    void refreshMcuCheck() {
        if (mcuRow != null && mcuRow.badge.isShown()) mcuRow.show(host.checkMcu());
    }

    // Keep the selected category and navigation state, not the detached view hierarchy.
    void releasePageViews() {
        mcuRow = null;
        gpsRow = null;
        gpsToggle = null;
        navigationOverlayToggle = null;
        list = secondColumn = group = null;
        advancedRootStatus = advancedUsbStatus = null;
        voiceStatusRefreshers.clear();
        overlayPermissionStatus = null;
        cancelSteeringLearning();
        steeringTab = null;
        steeringAction = null;
        steeringHint = null;
        steeringLog = null;
        steeringLogCard = null;
        releaseClusterViews();
        boxBluetoothName = boxWifiName = null;
        boxModelValue = boxVersionValue = null;
        java.util.Arrays.fill(steeringBindings, null);
        environmentTab = null;
        refreshChecks = null;
    }

    private LinearLayout vehiclePage() {
        LinearLayout page = new LinearLayout(host);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setBackgroundColor(0x66000000);
        if (android.os.Build.VERSION.SDK_INT >= 21) page.setOnApplyWindowInsetsListener((view, insets) -> {
            view.setPadding(insets.getSystemWindowInsetLeft(), insets.getSystemWindowInsetTop(),
                    insets.getSystemWindowInsetRight(), insets.getSystemWindowInsetBottom());
            return insets;
        });
        return page;
    }

    LinearLayout firmwareShell(View content, Runnable exit) {
        Sidebar sidebar = new Sidebar();
        sidebar.highlight(sidebar.tabs.indexOfChild(sidebar.box));
        return settingsShell(sidebar, content, exit, true);
    }

    private LinearLayout settingsShell(Sidebar sidebar, View content, Runnable back, boolean locked) {
        LinearLayout page = vehiclePage();
        String backLabel = locked ? "返回" : "返回软件主页";
        page.addView(titleBar("设置", backButton(backLabel, back), true),
                new LinearLayout.LayoutParams(-1, dp(58)));
        LinearLayout body = new LinearLayout(host);
        body.addView(sidebar, new LinearLayout.LayoutParams(sidebarWidth(), -1));
        body.addView(content, new LinearLayout.LayoutParams(0, -1, 1));
        addSettingsContent(page, body, true, locked);
        return page;
    }

    private int paneWidth() {
        android.content.res.Configuration configuration = host.getResources().getConfiguration();
        boolean landscape = configuration.orientation
                == android.content.res.Configuration.ORIENTATION_LANDSCAPE;
        boolean wide = landscape && configuration.screenWidthDp >= 1120;
        return landscape
                ? Math.min(dp(configuration.screenWidthDp), dp(wide ? 1420 : 940))
                : FrameLayout.LayoutParams.MATCH_PARENT;
    }

    private FrameLayout titleBar(String title, View leading, boolean vehicleStyle) {
        LinearLayout bar = new LinearLayout(host);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(24), dp(10), dp(24), dp(10));

        bar.addView(leading, new LinearLayout.LayoutParams(dp(48), dp(48)));

        TextView titleView = Ui.text(host, title, 30, Ui.TEXT, false);
        titleView.setTypeface(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.ITALIC);
        titleView.setPadding(dp(16), 0, dp(8), 0);
        bar.addView(titleView, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));

        FrameLayout toolbar = new FrameLayout(host);
        if (vehicleStyle) {
            bar.setPadding(dp(24), 0, dp(28), 0);
            titleView.setTypeface(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD_ITALIC);
            if (host.getResources().getConfiguration().screenWidthDp >= 900) {
                android.widget.TextClock clock = new android.widget.TextClock(host);
                clock.setFormat12Hour("a h:mm");
                clock.setFormat24Hour("HH:mm");
                clock.setTextColor(Ui.TEXT);
                clock.setTextSize(32);
                clock.setPadding(dp(32), 0, 0, 0);
                bar.addView(clock);
            }
            toolbar.setBackground(helpArt("help_top_bg"));
            toolbar.addView(bar, new FrameLayout.LayoutParams(-1, -1));
        } else {
            toolbar.setBackground(Ui.pageBackground());
            toolbar.addView(bar, new FrameLayout.LayoutParams(
                    paneWidth(), FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL));
        }
        return toolbar;
    }

    private View backButton(String backLabel, Runnable back) {
        View backButton = new Widgets.LinkIcon(host, Widgets.LinkIcon.BACK);
        backButton.setContentDescription(backLabel);
        Ui.pressable(backButton);
        backButton.setFocusable(true);
        if (android.os.Build.VERSION.SDK_INT >= 26) backButton.setTooltipText(backLabel);
        backButton.setOnClickListener(view -> back.run());
        return backButton;
    }

    private LinearLayout newPage(String title, Runnable back) {
        releasePageViews();
        LinearLayout page = vehiclePage();
        page.addView(titleBar(title, backButton("返回", back), false));
        View rule = new View(host);
        rule.setBackgroundColor(Ui.DIVIDER);
        page.addView(rule, new LinearLayout.LayoutParams(-1, Math.max(1, dp(1))));

        ScrollView scroll = new ScrollView(host);
        scroll.setScrollbarFadingEnabled(true);
        scroll.setFillViewport(true);
        LinearLayout columns = createColumns(false);
        columns.setPadding(dp(24), dp(8), dp(24), dp(24));
        FrameLayout content = new FrameLayout(host);
        FrameLayout.LayoutParams listParams = new FrameLayout.LayoutParams(
                paneWidth(), FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        content.addView(columns, listParams);
        scroll.addView(content, new ScrollView.LayoutParams(
                ScrollView.LayoutParams.MATCH_PARENT, ScrollView.LayoutParams.WRAP_CONTENT));
        addSettingsContent(page, scroll, false, false);
        group = null;
        return page;
    }

    private LinearLayout createColumns(boolean twoColumns) {
        LinearLayout columns = new LinearLayout(host);
        columns.setOrientation(LinearLayout.HORIZONTAL);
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
        return columns;
    }

    private int sidebarWidth() {
        return Math.max(dp(190), host.getResources().getDisplayMetrics().widthPixels * 335 / 1920);
    }

    private ImageView cornerButton(String art, String description, Runnable action) {
        android.graphics.drawable.StateListDrawable states = new android.graphics.drawable.StateListDrawable();
        states.addState(new int[]{android.R.attr.state_pressed}, helpArt(art + "_p"));
        states.addState(new int[]{android.R.attr.state_focused}, helpArt(art + "_p"));
        states.addState(new int[0], helpArt(art + "_n"));
        android.widget.ImageButton button = new android.widget.ImageButton(host);
        button.setBackground(null);
        button.setPadding(0, 0, 0, 0);
        button.setImageDrawable(states);
        button.setScaleType(ImageView.ScaleType.FIT_CENTER);
        button.setContentDescription(description);
        if (action != null) {
            button.setOnClickListener(v -> action.run());
        } else {
            button.setEnabled(false);
            button.setFocusable(false);
            button.setClickable(false);
            button.setAlpha(0.52f);
        }
        return button;
    }

    /** Reserve the bottom strip so scrolling settings never pass under the OEM buttons. */
    private void addSettingsContent(LinearLayout page, View content, boolean sidebar, boolean locked) {
        FrameLayout frame = new FrameLayout(host);
        page.addView(frame, new LinearLayout.LayoutParams(-1, 0, 1));
        if (sidebar) {
            ImageView glow = new ImageView(host);
            glow.setImageDrawable(helpArt("common_bg_sidebar_light"));
            glow.setScaleType(ImageView.ScaleType.FIT_XY);
            FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(dp(300), dp(425), Gravity.BOTTOM);
            params.leftMargin = sidebarWidth() - dp(9);
            frame.addView(glow, params);
        }
        int height = footerHeight();
        FrameLayout.LayoutParams viewport = new FrameLayout.LayoutParams(-1, -1);
        viewport.bottomMargin = height;
        frame.addView(content, viewport);
        frame.addView(vehicleFooter(null, locked), new FrameLayout.LayoutParams(-1, height, Gravity.BOTTOM));
    }

    private int footerHeight() {
        return Math.max(dp(50), Math.min(dp(105),
                host.getResources().getDisplayMetrics().heightPixels * 105 / 720));
    }

    LinearLayout vehicleFooter(View connectionState) {
        return vehicleFooter(connectionState, false);
    }

    private LinearLayout vehicleFooter(View connectionState, boolean locked) {
        int height = footerHeight();
        LinearLayout footer = new LinearLayout(host);
        footer.setGravity(Gravity.CENTER_VERTICAL);
        footer.addView(cornerButton("home", "返回车机主页", locked ? null : host::goToCarHome),
                new LinearLayout.LayoutParams(height, height));
        if (connectionState != null) {
            View divider = new View(host);
            divider.setBackgroundColor(0x66B9D3E9);
            footer.addView(divider, new LinearLayout.LayoutParams(dp(1), height / 3));
        }
        footer.addView(connectionState != null ? connectionState : new View(host),
                new LinearLayout.LayoutParams(0, -2, 1));
        LinearLayout actions = new LinearLayout(host);
        actions.setBackground(helpArt("bg_bottom_right"));
        actions.setGravity(Gravity.RIGHT | Gravity.CENTER_VERTICAL);
        int width = height * 112 / 105;
        actions.addView(cornerButton("di_button_user", "用户中心", locked ? null : host::openVehicleUserCenter),
                new LinearLayout.LayoutParams(width, -1));
        View endButton;
        if (connectionState == null) {
            endButton = cornerButton("di_button_yuyin", "原车语音", locked ? null : host::startVehicleVoice);
        } else {
            endButton = new Widgets.LinkIcon(host, Widgets.LinkIcon.GEAR, Ui.TEXT);
            endButton.setContentDescription("设置");
            endButton.setFocusable(true);
            Ui.pressable(endButton);
            endButton.setOnClickListener(v -> host.showSettings());
        }
        actions.addView(endButton, new LinearLayout.LayoutParams(width, -1));
        footer.addView(actions, new LinearLayout.LayoutParams(height * 292 / 105, height));
        return footer;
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
        section(title, 15);
    }

    private void section(String title, int size) {
        LinearLayout heading = new LinearLayout(host);
        heading.setGravity(Gravity.CENTER_VERTICAL);
        heading.setPadding(dp(4), dp(17), 0, dp(10));
        View accent = new View(host);
        accent.setBackground(Ui.rounded(Ui.ACCENT, dp(2)));
        LinearLayout.LayoutParams accentParams = new LinearLayout.LayoutParams(dp(3), dp(14));
        accentParams.rightMargin = dp(9);
        heading.addView(accent, accentParams);
        TextView label = Ui.text(host, title, size, Ui.TEXT, true);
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
        row.setMinimumHeight(dp(78));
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
        return Ui.text(host, text, 22, Ui.TEXT, false);
    }

    // ---- rows ----

    private void segmentedRow(String title, String[] options, String key, int defaultIndex,
            Runnable onChange) {
        int selected = clamp(prefs().getInt(key, defaultIndex), options.length);
        addSegmentedRow(title, options, selected, index -> prefs().edit().putInt(key, index).apply(),
                onChange);
    }

    private void segmentedValueRow(String title, String[] options, String key, int[] values,
            int defaultValue, Runnable onChange) {
        if (options.length != values.length) {
            throw new IllegalArgumentException("options and values must match: " + title);
        }
        int selected = selectedValueIndex(values, prefs().getInt(key, defaultValue), 0);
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
        control.setBackground(Ui.outlined(host, android.graphics.Color.TRANSPARENT, 4, Ui.DIVIDER));
        TextView[] segments = new TextView[options.length];
        for (int i = 0; i < options.length; i++) {
            final int index = i;
            TextView segment = Ui.text(host, options[i], 17, Ui.TEXT_SECONDARY, false);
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
            segments[i].setTextColor(on ? Ui.ACCENT : Ui.TEXT_SECONDARY);
            segments[i].setTypeface(on ? android.graphics.Typeface.DEFAULT_BOLD : android.graphics.Typeface.DEFAULT);
            segments[i].setBackground(Ui.ripple(Ui.RIPPLE,
                    Ui.rounded(android.graphics.Color.TRANSPARENT, dp(3)),
                    Ui.rounded(android.graphics.Color.WHITE, dp(3))));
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
        TextView value = Ui.text(host, selected, 19, Ui.ACCENT, true);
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
        TextView value = Ui.text(host, choices[selected], 19, Ui.ACCENT, true);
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

    private void addSteeringLearning() {
        SteeringProtocol.migrate(prefs());
        LinearLayout controls = baseRow(false);
        steeringHint = Ui.text(host, "", 18, Ui.TEXT_SECONDARY, false);
        controls.addView(steeringHint, grow());
        steeringAction = Ui.button(host, "清除已学习按键", false);
        steeringAction.setOnClickListener(view -> {
            if (learningCommand >= 0) cancelSteeringLearning();
            else confirmClearSteeringBindings();
        });
        controls.addView(steeringAction);
        addRow(controls);
        cancelSteeringLearning();
        int columns = host.getResources().getConfiguration().screenWidthDp >= 960 ? 3 : 2;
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
            row.setMinimumHeight(dp(106));
            row.setPadding(dp(12), dp(10), dp(12), dp(10));
            row.setGravity(Gravity.CENTER);
            row.setFocusable(true);
            android.graphics.drawable.StateListDrawable tile = new android.graphics.drawable.StateListDrawable();
            tile.addState(new int[]{android.R.attr.state_selected},
                    Ui.outlined(host, 0x22FFA451, 4, Ui.ACCENT));
            tile.addState(new int[0], Ui.outlined(host, Ui.CARD, 4, Ui.DIVIDER));
            row.setBackground(Ui.ripple(Ui.RIPPLE, tile, null));
            LinearLayout labels = new LinearLayout(host);
            labels.setOrientation(LinearLayout.VERTICAL);
            labels.setGravity(Gravity.CENTER);
            TextView label = Ui.text(host, actionName, 22, Ui.TEXT, false);
            label.setGravity(Gravity.CENTER);
            labels.addView(label);
            steeringBindings[i] = Ui.text(host, "", 17, Ui.TEXT_SECONDARY, false);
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
        // 日志开关单独放在按键网格下方。
        group = null;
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
        clearLog.setOnClickListener(view -> clearSteeringLog());
        LinearLayout.LayoutParams clearLogParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        clearLogParams.gravity = Gravity.END;
        clearLogParams.bottomMargin = dp(8);
        logCard.addView(clearLog, clearLogParams);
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
    }

    private LinearLayout navigationRow(String title, Runnable action) {
        LinearLayout row = baseRow(true);
        row.addView(title(title), grow());
        row.addView(chevron());
        row.setOnClickListener(view -> action.run());
        addRow(row);
        return row;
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

    @Override void toggleRow(String title, String key, boolean defaultValue, MainActivity.BooleanListener listener) {
        toggleRow(title, key, defaultValue, listener, null);
    }

    private Switch toggleRow(String title, String key, boolean defaultValue,
            MainActivity.BooleanListener listener, Runnable help) {
        return addToggleRow(title, prefs().getBoolean(key, defaultValue), checked -> {
            prefs().edit().putBoolean(key, checked).apply();
            listener.onChanged(checked);
        }, help);
    }

    private Switch addToggleRow(String title, boolean initialValue,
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
            helpButton.setContentDescription(title + "说明");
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
        Switch toggle = oemSwitch(row, title);
        toggle.setChecked(initialValue);
        toggle.setOnCheckedChangeListener((button, checked) -> listener.onChanged(checked));
        row.setOnClickListener(view -> toggle.toggle());
        addRow(row);
        return toggle;
    }

    @Override void sliderRow(String title, int max, String key, int defaultValue, String unit,
            MainActivity.IntListener listener) {
        LinearLayout row = new LinearLayout(host);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setPadding(dp(18), dp(6), dp(18), 0);

        LinearLayout top = new LinearLayout(host);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.addView(title(title), grow());
        TextView value = Ui.text(host, "", 20, Ui.ACCENT, false);
        top.addView(value);
        row.addView(top);

        LinearLayout control = new LinearLayout(host);
        control.setGravity(Gravity.CENTER_VERTICAL);
        control.addView(sliderLimit(0, Gravity.START));
        int layout = host.getResources().getIdentifier("oem_audio_slider", "layout", host.getPackageName());
        SeekBar bar = (SeekBar) host.getLayoutInflater().inflate(layout, control, false);
        bar.setContentDescription(title);
        bar.setMax(max);
        bar.setProgress(prefs().getInt(key, defaultValue));
        value.setText(bar.getProgress() + " " + unit);
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                value.setText(progress + " " + unit);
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
        control.addView(bar);
        control.addView(sliderLimit(max, Gravity.END));
        row.addView(control);
        addRow(row);
    }

    private TextView sliderLimit(int limit, int gravity) {
        TextView label = Ui.text(host, String.valueOf(limit), 20, 0xB2FFFFFF, false);
        label.setMinWidth(dp(40));
        label.setGravity(gravity);
        return label;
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

        void showProgress() {
            mark.setVisibility(View.GONE);
            view.setBackground(Ui.rounded(Ui.ACCENT_SOFT, dp(32)));
            spinner.setVisibility(View.VISIBLE);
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

        void showProgress() {
            badge.setText("检测中");
            badge.setTextColor(Ui.TEXT_SECONDARY);
            detail.setVisibility(View.GONE);
        }

        void show(CheckResult result) {
            badge.setText(result.ok ? "可用" : "不可用");
            badge.setTextColor(result.ok ? Ui.SUCCESS : Ui.WARNING);
            detail.setText(result.text.replaceFirst("^不可用：", ""));
            detail.setVisibility(View.VISIBLE);
        }
    }

    private CheckRow checkRow(String title) {
        LinearLayout row = baseRow(false);
        row.setMinimumHeight(dp(98));
        LinearLayout labels = new LinearLayout(host);
        labels.setOrientation(LinearLayout.VERTICAL);
        labels.setPadding(0, 0, dp(12), 0);
        labels.addView(Ui.text(host, title, 24, Ui.TEXT, false));
        TextView detail = Ui.text(host, "", 18, Ui.TEXT_SECONDARY, false);
        detail.setPadding(0, dp(4), 0, 0);
        labels.addView(detail);
        row.addView(labels, grow());
        TextView badge = Ui.text(host, "检测中", 21, Ui.TEXT_SECONDARY, true);
        row.addView(badge);
        addRow(row);
        return new CheckRow(badge, detail);
    }
}
