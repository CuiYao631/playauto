package cn.autoplay.replacement;

import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.view.Gravity;
import android.view.View;
import android.view.KeyEvent;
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

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Settings pages: application settings, more settings and the environment check. */
final class SettingsScreens {
    static final class CheckResult {
        final boolean ok;
        final String text;

        CheckResult(boolean ok, String text) {
            this.ok = ok;
            this.text = text;
        }
    }

    private final MainActivity host;
    private LinearLayout list;
    private LinearLayout secondColumn;
    private LinearLayout group;
    private static final String[] STEERING_LABELS = {
            "上一曲 / 接听", "下一曲 / 挂断", "播放 / 暂停", "Siri", "主页", "返回"
    };
    private static final int[] STEERING_COMMANDS = {10001, 10002, 203, 10003, 200, 106};
    /** 按键日志开关，默认关闭。 */
    static final String STEERING_LOG_PREFERENCE = "steering_log";
    private int learningCommand = -1;
    private int learningKey = KeyEvent.KEYCODE_UNKNOWN;
    /** 学习时按下按键的时刻，用于区分单击/长按槽位。0 表示未按下。 */
    private long learningDownTime;
    /** 学习厂家广播时按下时刻。 */
    private long learningVendorDownTime;
    private String learningVendor;
    private TextView steeringHint;
    private TextView overlayPermissionStatus;
    private TextView steeringLog;
    private LinearLayout steeringLogCard;
    private TextView boxBluetoothName;
    private TextView boxWifiName;
    private TextView boxModelValue;
    private TextView boxVersionValue;
    private final java.util.ArrayDeque<String> steeringLogLines = new java.util.ArrayDeque<>();
    private final TextView[] steeringBindings = new TextView[STEERING_COMMANDS.length];
    private TextView environmentTab;
    private Runnable refreshChecks;
    private TextView advancedRootStatus;
    private TextView advancedUsbStatus;

    /**
     * 仪表导航调试用的状态机。
     *
     * <p>优先复用 {@link ConnectionService} 里的共享实例：自动桥接和手工调试
     * 必须看到同一个 {@code active} 状态，否则手工点过 ① 之后自动逻辑会重复发 ①。
     * 服务未就绪（未连接）时退回本地实例，页面仍可操作。
     */
    private ClusterNavi clusterNaviInstance;

    private ClusterNavi clusterNavi() {
        ClusterNavi shared = host.clusterNavi();
        if (shared != null) {
            clusterNaviInstance = shared;
        } else if (clusterNaviInstance == null) {
            clusterNaviInstance = new ClusterNavi();
        }
        return clusterNaviInstance;
    }
    /** 当前选中的仪表图标 ID，默认左转（规范 §6.1，已实车验证）。 */
    private int clusterNaviIconId = 27;
    private TextView clusterNaviStatus;
    private TextView clusterNaviIconValue;
    private TextView clusterNaviStateLabel;
    private EditText clusterNaviDistance;

    private final java.util.ArrayList<Runnable> voiceStatusRefreshers = new java.util.ArrayList<>();

    SettingsScreens(MainActivity host) {
        this.host = host;
    }

    private SharedPreferences prefs() {
        return host.getPreferences(MainActivity.MODE_PRIVATE);
    }

    private int dp(int value) {
        return Ui.dp(host, value);
    }

    // ---- pages ----

    View settingsPage(boolean openMore) {
        LinearLayout page = newPage("设置", null, null, host::showMain, true);
        LinearLayout body = list;
        body.setOrientation(LinearLayout.HORIZONTAL);
        ScrollView categories = new ScrollView(host);
        LinearLayout menu = new LinearLayout(host);
        menu.setOrientation(LinearLayout.VERTICAL);
        categories.addView(menu);
        body.addView(categories, new LinearLayout.LayoutParams(sidebarWidth(), -1));
        ScrollView scroll = new ScrollView(host);
        body.addView(scroll, new LinearLayout.LayoutParams(0, -1, 1));
        FrameLayout panels = new FrameLayout(host);
        panels.setPadding(dp(30), dp(20), dp(32), dp(20));
        scroll.addView(panels);

        category(menu, panels, "显示", helpTabIcon("vedio"), false);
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

        category(menu, panels, "仪表投射", helpTabIcon("yongche"), false);
        toggleRow("副屏悬浮窗", SecondaryScreenOverlay.PREF_ENABLED, false,
                host::onSecondaryScreenChanged, host::showSecondaryScreenHelp);
        segmentedRow("副屏大小", new String[]{"小", "中", "大"},
                SecondaryScreenOverlay.PREF_SCALE, 1, host::onSecondaryScreenScaleChanged);
        navigationRow("仪表导航调试", host::showNavigationTest);

        if (openMore) selectedCategory = menu.getChildCount();
        category(menu, panels, "更多设置", settingsTabIcon("more_settings"), true);
        addMoreSettings();

        environmentTab = category(menu, panels, "环境检测", settingsTabIcon("environment"), false);
        addEnvironmentCheck();

        category(menu, panels, "关于软件", settingsTabIcon("about_software"), false);
        addSoftwareInfo();
        category(menu, panels, "关于盒子", settingsTabIcon("about_box"), true);
        addBoxInfo();

        selectCategory(menu, panels, selectedCategory);
        // Keep the highlighted item in view on shorter screens after returning from a subpage.
        categories.post(() -> {
            View tab = menu.getChildAt(selectedCategory);
            if (tab.getBottom() > categories.getHeight()) {
                categories.scrollTo(0, tab.getBottom() - categories.getHeight());
            }
        });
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

    private TextView category(LinearLayout menu, FrameLayout panels, String name,
            android.graphics.drawable.Drawable icon, boolean splitOnWideScreens) {
        int index = menu.getChildCount();
        TextView tab = Ui.text(host, name, 27, Ui.TEXT, false);
        tab.setGravity(Gravity.LEFT | Gravity.CENTER_VERTICAL);
        int inset = (dp(44) - icon.getBounds().width()) / 2;
        tab.setPadding(dp(12) + inset, 0, 0, 0);
        tab.setCompoundDrawables(icon, null, null, null);
        tab.setCompoundDrawablePadding(dp(12) + inset);
        tab.setFocusable(true);
        tab.setOnClickListener(view -> {
            selectCategory(menu, panels, index);
            if (view == environmentTab) host.requestEnvironmentMicrophone();
        });
        menu.addView(tab, new LinearLayout.LayoutParams(-1, dp(84)));
        boolean split = splitOnWideScreens && host.getResources().getConfiguration().screenWidthDp >= 1360;
        panels.addView(createColumns(split), new FrameLayout.LayoutParams(-1, -2));
        group = null;
        return tab;
    }

    private void selectCategory(LinearLayout menu, FrameLayout panels, int selected) {
        selectedCategory = selected;
        ((ScrollView) panels.getParent()).scrollTo(0, 0);
        for (int i = 0; i < menu.getChildCount(); i++) {
            boolean active = i == selected;
            TextView tab = (TextView) menu.getChildAt(i);
            tab.setSelected(active);
            tab.setTextColor(active ? 0xFFFFFFFF : 0xFFC9C9C9);
            tab.setShadowLayer(active ? dp(3) : 0, 0, dp(2), 0xFF000000);
            // The OEM highlight is translucent. Stack it for contrast over the wallpaper.
            android.graphics.drawable.Drawable[] art = new android.graphics.drawable.Drawable[active ? 5 : 1];
            for (int j = 0; j < art.length; j++) {
                art[j] = helpArt(active ? "help_button_zuo_p" : "help_button_line");
            }
            android.graphics.drawable.LayerDrawable layers = new android.graphics.drawable.LayerDrawable(art);
            if (!active) layers.setLayerInset(0, 0, dp(84) - dp(1), 0, 0);
            tab.setBackground(Ui.ripple(Ui.RIPPLE, layers, null));
            panels.getChildAt(i).setVisibility(active ? View.VISIBLE : View.GONE);
        }
        refreshEnvironmentCheck();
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
        section("盒子信息");
        boxModelValue = Ui.text(host, "", 15, Ui.TEXT_SECONDARY, false);
        boxVersionValue = Ui.text(host, "", 15, Ui.TEXT_SECONDARY, false);
        infoRow("盒子型号", boxModelValue);
        infoRow("盒子版本", boxVersionValue);
        updateBoxFirmwareInfo();

        section("连接管理");
        navigationRow("断开当前连接的手机", host::onManualDisconnectTapped);
        navigationRow("删除已配对手机", host::showPairedDeviceRemoval);
        navigationRow("立即重启盒子", host::onRebootBoxTapped);

        useSecondColumn();
        section("盒子配置（部分设置需重连手机）");
        boxBluetoothName = boxNameRow("蓝牙名称", true);
        boxWifiName = boxNameRow("Wi-Fi 名称", false);
        segmentedRow("Wi-Fi 频段", new String[]{"2.4 GHz", "5 GHz"}, "wifi_band", 1, host::onBoxSettingsChanged);
        segmentedRow("Dock 栏位置", new String[]{"默认", "底部", "驾驶侧"},
                "dock_position", 0, host::onBoxSettingsChanged);
        toggleRow("升级成功后重启盒子", "reboot_after_upgrade", true,
                value -> host.onBoxSettingsChanged(), host::showRebootAfterUpgradeHelp);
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
        section("交互与音频");
        sliderRow("麦克风增益", 30, "mic_gain_db", 0, "dB", host::onMicGainChanged);
        sliderRow("媒体播放增益", 100, "audio_output_gain", 100, "%", host::onOutputGainChanged);
        choiceRow("媒体延迟", "media_delay_choice",
                new String[]{"0 ms", "100 ms", "200 ms", "500 ms", "1000 ms"}, 0, () -> {
                    int[] delays = {0, 100, 200, 500, 1000};
                    prefs().edit().putInt("media_delay", delays[prefs().getInt("media_delay_choice", 0)]).apply();
                    host.onBoxSettingsChanged();
                });
        toggleRow("自动播放音乐", ConnectionService.PREF_AUTO_PLAY_MUSIC, true,
                value -> host.onBoxSettingsChanged());
        sliderRow("导航/提示音期间媒体音量", 100, "navigation_media_gain", 100, "%",
                host::onNavigationGainChanged);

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
        LinearLayout page = newPage("高级功能", null, null, host::showMore);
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
        LinearLayout page = newPage("仪表导航调试", null, null, host::showSettings);
        buildClusterNaviDebugSection();
        return page;
    }

    /**
     * 仪表导航调试区（规范 {@code docs/仪表导航控制说明.md}）。
     *
     * <p>旧版只发 {@code NAVIGATION_UPDATES}(②)、从不发 {@code 10001} 摘要(③)，
     * 按规范 §4.1「只发 ② 不发 ③，仪表不会更新」，等于从未真正可用。这里改为
     * 完整的 ①→②③→④ 序列，并按 §8 加状态机保护。
     */
    private void buildClusterNaviDebugSection() {
        section("仪表手动测试");
        TextView warning = Ui.text(host, "仅在车辆停稳时测试。这是向原车仪表投送导航，"
                + "无需连接盒子。\n"
                + "顺序必须是 ① 开始 → ②③ 发送 → ④ 结束；只发 ② 不发 ③ 仪表不会更新。\n"
                + "广播提交不代表仪表已接收，实际效果请观察仪表。", 13, Ui.TEXT_SECONDARY, false);
        warning.setPadding(dp(8), dp(12), dp(8), dp(12));
        list.addView(warning);

        clusterNaviStatus = Ui.text(host, "", 13, Ui.TEXT_SECONDARY, false);
        clusterNaviStatus.setTextIsSelectable(true);
        clusterNaviStatus.setPadding(dp(8), dp(4), dp(8), dp(4));
        clusterNaviStateLabel = Ui.text(host, "", 12, Ui.TEXT_SECONDARY, false);
        clusterNaviStateLabel.setPadding(dp(8), 0, dp(8), dp(8));
        LinearLayout statusCard = Ui.card(host);
        statusCard.addView(clusterNaviStatus);
        statusCard.addView(clusterNaviStateLabel);
        list.addView(statusCard);

        Button checkComponents = clusterNaviButton("原车组件自检", false,
                view -> checkClusterComponents());
        Button startNavigation = clusterNaviButton("① 开始导航", true, view -> {
            sendClusterMessages(host, clusterNavi().start(), "① 开始导航");
            refreshClusterNaviStatus();
        });
        addClusterNaviButtonRow(checkComponents, startNavigation);

        // 图标选择：47 项较多，用弹窗列表而不是下拉框
        LinearLayout iconRow = baseRow(true);
        iconRow.addView(title("② 转向图标"), grow());
        clusterNaviIconValue = Ui.text(host, "", 13, Ui.ACCENT, false);
        iconRow.addView(clusterNaviIconValue);
        iconRow.setOnClickListener(view -> showClusterIconPicker());
        addRow(iconRow);

        LinearLayout distanceRow = baseRow(false);
        distanceRow.addView(title("路口距离（米）"), grow());
        clusterNaviDistance = new EditText(host);
        clusterNaviDistance.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        clusterNaviDistance.setSingleLine(true);
        clusterNaviDistance.setText("300");
        clusterNaviDistance.setTextSize(14);
        clusterNaviDistance.setGravity(Gravity.END);
        clusterNaviDistance.setWidth(dp(96));
        clusterNaviDistance.setContentDescription("路口距离（米）");
        distanceRow.addView(clusterNaviDistance);
        addRow(distanceRow);

        Button sendTurn = clusterNaviButton("②③ 发送", true,
                view -> sendClusterTurnAndFlush());
        sendTurn.setContentDescription("②③ 发送转向和摘要，触发提交");
        Button endNavigation = clusterNaviButton("④ 结束", false,
                view -> {
                    sendClusterMessages(host, clusterNavi().stop(), "④ 结束导航");
                    refreshClusterNaviStatus();
                });
        endNavigation.setContentDescription("④ 结束导航，清除图标");
        Button exitNavigation = clusterNaviButton("退出导航", false, view -> {
            // 规范 §4.2 可选项：直接让原车退出导航
            Map<String, Object> extras = new LinkedHashMap<>();
            extras.put("KEY_TYPE", ClusterNavi.KEY_TYPE_STATE);
            extras.put("EXTRA_STATE", 2);
            sendClusterMessages(host, Collections.singletonList(
                    new ClusterNavi.Message(ClusterNavi.ACT_STANDARD, extras)), "退出导航");
        });
        exitNavigation.setContentDescription("退出导航，可选，EXTRA_STATE=2");
        addClusterNaviButtonRow(sendTurn, endNavigation, exitNavigation);

        refreshClusterNaviStatus();
    }

    private void addClusterNaviButtonRow(Button... buttons) {
        LinearLayout row = new LinearLayout(host);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(dp(8), dp(6), dp(8), dp(6));
        for (int i = 0; i < buttons.length; i++) {
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.WRAP_CONTENT, 1);
            if (i > 0) params.leftMargin = dp(6);
            row.addView(buttons[i], params);
        }
        addRow(row);
    }

    private Button clusterNaviButton(String label, boolean primary,
            View.OnClickListener listener) {
        Button button = Ui.button(host, label, primary);
        button.setMinimumHeight(dp(48));
        button.setPadding(dp(8), dp(8), dp(8), dp(8));
        button.setOnClickListener(listener);
        return button;
    }

    /** ②③ 必须成对发送（规范 §4.1），所以两者合成一个按钮。 */
    private void sendClusterTurnAndFlush() {
        int iconId = clusterNaviIconId;
        ClusterNaviIcons.Icon icon = ClusterNaviIcons.find(iconId);
        if (icon == null) {
            android.widget.Toast.makeText(host, "请先选择转向图标",
                    android.widget.Toast.LENGTH_SHORT).show();
            return;
        }
        if (!ClusterNaviIcons.selectable(icon)) {
            setClusterNaviMessage(icon.label + "（ID " + icon.id + "）不显示："
                    + icon.excluded + "，请换一个图标。", Ui.WARNING);
            return;
        }
        int distance;
        try {
            distance = Integer.parseInt(clusterNaviDistance.getText().toString().trim());
        } catch (NumberFormatException exception) {
            setClusterNaviMessage("路口距离必须是整数（1~" + ClusterNavi.MAX_DISTANCE + " 米）",
                    Ui.WARNING);
            return;
        }
        if (!clusterNavi().isActive()) {
            setClusterNaviMessage("未开始导航，已忽略。请先点 ① 开始导航。", Ui.WARNING);
            return;
        }
        List<ClusterNavi.Message> messages;
        try {
            messages = ClusterNavi.combine(
                    clusterNavi().turn(iconId, distance),
                    clusterNavi().flush(distance, 0, "", 0, "", ""));
        } catch (IllegalArgumentException exception) {
            setClusterNaviMessage(exception.getMessage(), Ui.WARNING);
            return;
        }
        clusterNaviDistance.clearFocus();
        sendClusterMessages(host, messages,
                "②③ " + ClusterNaviIcons.describe(icon) + "，" + distance + " 米");
        refreshClusterNaviStatus();
    }

    private void showClusterIconPicker() {
        List<ClusterNaviIcons.Icon> icons = ClusterNaviIcons.SELECTABLE;
        String[] labels = new String[icons.size()];
        int checked = 0;
        for (int index = 0; index < labels.length; index++) {
            ClusterNaviIcons.Icon icon = icons.get(index);
            labels[index] = ClusterNaviIcons.describe(icon);
            if (icon.id == clusterNaviIconId) {
                checked = index;
            }
        }
        new AlertDialog.Builder(host)
                .setTitle("选择转向图标（规范 §6）")
                .setSingleChoiceItems(labels, checked, (dialog, which) -> {
                    clusterNaviIconId = icons.get(which).id;
                    dialog.dismiss();
                    refreshClusterNaviStatus();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    /**
     * 原车组件自检（规范 §4.5）。
     *
     * <p>只报告 {@code tsetservices} 的安装/启用状态——实测没有
     * {@code com.chinatsp.dual.service} 也能操控仪表，检测它只会误报。
     *
     * <p><b>「已安装」不等于「服务在运行」</b>：接收器是动态注册的，
     * 普通广播不会拉起这些服务。
     */
    private void checkClusterComponents() {
        String[] packages = VehicleComponents.CLUSTER_PACKAGES;
        StringBuilder report = new StringBuilder("原车组件自检（仅安装/启用状态，"
                + "不代表服务在运行）：");
        for (String packageName : packages) {
            VehicleComponents.Presence state = VehicleComponents.presence(host, packageName);
            report.append('\n').append(packageName).append('：')
                    .append(VehicleComponents.describe(state));
            android.util.Log.i("AutoPlayClusterNavi",
                    packageName + " → " + VehicleComponents.describe(state));
        }
        report.append("\n\n本项只影响仪表能否收到广播。未安装/禁用时先诊断原车服务，"
                + "不要改本应用的协议字段。");
        setClusterNaviMessage(report.toString(), Ui.TEXT_SECONDARY);
    }

    /**
     * 按 {@link ClusterNavi.Message} 组装并发送广播。
     *
     * <p>{@code putExtra} 必须传<b>基本类型 int</b>：传装箱的 {@code Integer} 会走
     * {@code Serializable} 重载，原车用 {@code getIntExtra} 读会拿到默认值，
     * 表现为「发出去了但没反应」（规范 §2.2）。
     */
    private void sendClusterMessages(android.content.Context context,
            List<ClusterNavi.Message> messages, String label) {
        if (messages.isEmpty()) {
            setClusterNaviMessage("没有可发送的消息（" + label + "）"
                    + "\n未开始导航时 ②③④ 都会被忽略，请先点 ①。", Ui.WARNING);
            return;
        }
        StringBuilder text = new StringBuilder();
        int sent = 0;
        for (ClusterNavi.Message message : messages) {
            Intent intent = new Intent(message.action);
            for (Map.Entry<String, Object> entry : message.extras.entrySet()) {
                Object value = entry.getValue();
                if (value instanceof Integer) {
                    // 关键：intValue() 让重载解析到 putExtra(String, int)
                    intent.putExtra(entry.getKey(), ((Integer) value).intValue());
                } else {
                    intent.putExtra(entry.getKey(), String.valueOf(value));
                }
            }
            try {
                context.sendBroadcast(intent);
                sent++;
                text.append("TX ").append(message).append('\n');
            } catch (SecurityException exception) {
                android.util.Log.e("AutoPlayClusterNavi", "广播被拒绝：" + message.action, exception);
                setClusterNaviMessage("发送失败（SecurityException）：" + exception
                        + "\n" + message.action, Ui.ERROR);
                return;
            }
        }
        String time = new java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.ROOT)
                .format(new java.util.Date());
        String summary = time + " 已发送 " + sent + " 条：" + label
                + "\n" + text + "仅表示本应用调用了发送，不代表仪表已切换。";
        android.util.Log.i("AutoPlayClusterNavi", label + " → " + text);
        setClusterNaviMessage(summary, Ui.TEXT_SECONDARY);
    }

    private void setClusterNaviMessage(String message, int color) {
        if (clusterNaviStatus == null) {
            return;
        }
        clusterNaviStatus.setText(message);
        clusterNaviStatus.setTextColor(color);
    }

    /** 刷新图标/状态显示，让「未开始导航」这类前置条件一眼可见。 */
    private void refreshClusterNaviStatus() {
        if (clusterNaviIconValue != null) {
            ClusterNaviIcons.Icon icon = ClusterNaviIcons.find(clusterNaviIconId);
            clusterNaviIconValue.setText(icon == null
                    ? "未选择"
                    : icon.label + " · ID " + icon.id);
        }
        if (clusterNaviStateLabel != null) {
            clusterNaviStateLabel.setText(clusterNavi().isActive() ? "导航中（可发 ②③）" : "未开始");
            clusterNaviStateLabel.setTextColor(clusterNavi().isActive() ? Ui.ACCENT : Ui.TEXT_SECONDARY);
        }
        if (clusterNaviStatus != null && clusterNaviStatus.getText().length() == 0) {
            setClusterNaviMessage("尚未发送。顺序：① → ②③ → ④。", Ui.TEXT_SECONDARY);
        }
    }

    /**
     * Activity 销毁时的仪表收尾。
     *
     * <p>状态机现在由 {@link ConnectionService} 持有（盒子断开时才真正结束导航），
     * <b>不能</b>在这里 {@code stop()}：那会让每次退出界面都把仪表清掉，而导航还在继续。
     *
     * <p>只有在拿到的是本地兜底实例（服务未就绪）时才需要显式收尾，避免仪表停住。
     */
    void releaseClusterNavi() {
        if (host.clusterNavi() != null) {
            return;
        }
        if (!clusterNavi().isActive()) {
            return;
        }
        List<ClusterNavi.Message> messages = clusterNavi().stop();
        for (ClusterNavi.Message message : messages) {
            Intent intent = new Intent(message.action);
            for (Map.Entry<String, Object> entry : message.extras.entrySet()) {
                Object value = entry.getValue();
                if (value instanceof Integer) {
                    intent.putExtra(entry.getKey(), ((Integer) value).intValue());
                } else {
                    intent.putExtra(entry.getKey(), String.valueOf(value));
                }
            }
            try {
                host.sendBroadcast(intent);
            } catch (SecurityException exception) {
                android.util.Log.e("AutoPlayClusterNavi", "退出时清除仪表失败", exception);
            }
        }
        android.util.Log.i("AutoPlayClusterNavi", "页面销毁，已发送仪表导航结束");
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

        TextView note = Ui.text(host, "仅检查原车组件是否已安装并启用，服务运行状态需在车机上确认。", 17, Ui.TEXT_SECONDARY, false);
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

    private LinearLayout newPage(String title, String rightText, Runnable rightAction, Runnable back) {
        return newPage(title, rightText, rightAction, back, false);
    }

    // Keep the selected category and navigation state, not the detached view hierarchy.
    void releasePageViews() {
        list = secondColumn = group = null;
        advancedRootStatus = advancedUsbStatus = null;
        voiceStatusRefreshers.clear();
        overlayPermissionStatus = null;
        cancelSteeringLearning();
        steeringHint = null;
        steeringLog = null;
        steeringLogCard = null;
        // 仪表调试的视图引用随页面重建失效，状态机本身（clusterNavi）要保留
        clusterNaviStatus = null;
        clusterNaviIconValue = null;
        clusterNaviStateLabel = null;
        clusterNaviDistance = null;
        boxBluetoothName = boxWifiName = null;
        boxModelValue = boxVersionValue = null;
        java.util.Arrays.fill(steeringBindings, null);
        environmentTab = null;
        refreshChecks = null;
    }

    private LinearLayout newPage(String title, String rightText, Runnable rightAction, Runnable back,
            boolean settingsRoot) {
        releasePageViews();
        LinearLayout page = new LinearLayout(host);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setBackgroundColor(0x66000000);
        if (android.os.Build.VERSION.SDK_INT >= 21) page.setOnApplyWindowInsetsListener((view, insets) -> {
            view.setPadding(insets.getSystemWindowInsetLeft(), insets.getSystemWindowInsetTop(),
                    insets.getSystemWindowInsetRight(), insets.getSystemWindowInsetBottom());
            return insets;
        });

        LinearLayout bar = new LinearLayout(host);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(24), dp(10), dp(24), dp(10));

        String backLabel = settingsRoot ? "返回软件主页" : "返回";
        View backButton = new Widgets.LinkIcon(host, Widgets.LinkIcon.BACK);
        backButton.setContentDescription(backLabel);
        Ui.pressable(backButton);
        backButton.setFocusable(true);
        if (android.os.Build.VERSION.SDK_INT >= 26) backButton.setTooltipText(backLabel);
        backButton.setOnClickListener(view -> back.run());
        bar.addView(backButton, new LinearLayout.LayoutParams(dp(48), dp(48)));

        TextView titleView = Ui.text(host, title, 30, Ui.TEXT, false);
        titleView.setTypeface(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.ITALIC);
        titleView.setPadding(dp(16), 0, dp(8), 0);
        bar.addView(titleView, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));

        if (rightText != null) {
            Button action = Ui.button(host, rightText, false);
            action.setOnClickListener(view -> rightAction.run());
            bar.addView(action);
        }
        android.content.res.Configuration configuration = host.getResources().getConfiguration();
        boolean landscape = configuration.orientation
                == android.content.res.Configuration.ORIENTATION_LANDSCAPE;
        boolean wide = landscape && configuration.screenWidthDp >= 1120;
        int paneWidth = landscape
                ? Math.min(dp(configuration.screenWidthDp), dp(wide ? 1420 : 940))
                : FrameLayout.LayoutParams.MATCH_PARENT;
        FrameLayout toolbar = new FrameLayout(host);
        if (settingsRoot) {
            bar.setPadding(dp(24), 0, dp(28), 0);
            titleView.setTypeface(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD_ITALIC);
            if (configuration.screenWidthDp >= 900) {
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
            page.addView(toolbar, new LinearLayout.LayoutParams(-1, dp(58)));
            list = new LinearLayout(host);
            addSettingsContent(page, list, true);
            secondColumn = group = null;
            return page;
        }
        toolbar.setBackground(Ui.pageBackground());
        toolbar.addView(bar, new FrameLayout.LayoutParams(
                paneWidth, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL));
        page.addView(toolbar);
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
                paneWidth, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        content.addView(columns, listParams);
        scroll.addView(content, new ScrollView.LayoutParams(
                ScrollView.LayoutParams.MATCH_PARENT, ScrollView.LayoutParams.WRAP_CONTENT));
        addSettingsContent(page, scroll, false);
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
        button.setOnClickListener(v -> action.run());
        return button;
    }

    /** Reserve the bottom strip so scrolling settings never pass under the OEM buttons. */
    private void addSettingsContent(LinearLayout page, View content, boolean sidebar) {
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
        frame.addView(vehicleFooter(null), new FrameLayout.LayoutParams(-1, height, Gravity.BOTTOM));
    }

    private int footerHeight() {
        return Math.max(dp(50), Math.min(dp(105),
                host.getResources().getDisplayMetrics().heightPixels * 105 / 720));
    }

    LinearLayout vehicleFooter(View connectionState) {
        int height = footerHeight();
        LinearLayout footer = new LinearLayout(host);
        footer.setGravity(Gravity.CENTER_VERTICAL);
        footer.addView(cornerButton("home", "返回车机主页", host::goToCarHome),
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
        actions.addView(cornerButton("di_button_user", "用户中心", host::openVehicleUserCenter),
                new LinearLayout.LayoutParams(width, -1));
        View endButton;
        if (connectionState == null) {
            endButton = cornerButton("di_button_yuyin", "原车语音", host::startVehicleVoice);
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

    private void section(String title) {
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

    private void addRow(View row) {
        if (group == null) {
            group = Ui.card(host);
            list.addView(group, new LinearLayout.LayoutParams(-1, -2));
        } else {
            group.addView(Ui.divider(host));
        }
        group.addView(row, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
    }

    private LinearLayout baseRow(boolean clickable) {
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

    private LinearLayout.LayoutParams grow() {
        return new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1);
    }

    private TextView title(String text) {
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

    private void choiceRow(String title, String key, String[] choices, int defaultIndex, Runnable changed) {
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
        String[] steeringLabels = STEERING_LABELS.clone();
        if (SteeringProtocol.vendorEnabled(prefs())) {
            steeringLabels[0] = "上一曲 / 挂断";
            steeringLabels[1] = "下一曲 / 接听";
        }
        LinearLayout page = newPage("方控学习", "取消学习", this::cancelSteeringLearning, host::showSettings);
        section("协议");
        choiceRow("方控协议", SteeringProtocol.PREFERENCE, SteeringProtocol.LABELS,
                SteeringProtocol.DEFAULT_PROTOCOL, host::onSteeringProtocolChanged);
        steeringHint = Ui.text(host, "选择功能后按一下方向盘键：短按绑定单击，按住 0.8 秒绑定长按",
                15, Ui.TEXT, true);
        steeringHint.setPadding(dp(8), dp(8), dp(8), dp(8));
        list.addView(steeringHint);
        int columns = host.getResources().getConfiguration().orientation
                == android.content.res.Configuration.ORIENTATION_LANDSCAPE ? 3 : 2;
        LinearLayout tileRow = null;
        for (int i = 0; i < STEERING_COMMANDS.length; i++) {
            final int index = i;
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
            TextView label = Ui.text(host, steeringLabels[i], 16, Ui.TEXT, true);
            label.setGravity(Gravity.CENTER);
            labels.addView(label);
            steeringBindings[i] = Ui.text(host, "", 13, Ui.TEXT_SECONDARY, false);
            steeringBindings[i].setGravity(Gravity.CENTER);
            steeringBindings[i].setMaxLines(3);
            steeringBindings[i].setPadding(0, dp(6), 0, 0);
            labels.addView(steeringBindings[i]);
            row.addView(labels);
            row.setContentDescription("学习" + steeringLabels[i]);
            row.setOnClickListener(view -> {
                learningCommand = STEERING_COMMANDS[index];
                learningKey = KeyEvent.KEYCODE_UNKNOWN;
                learningVendor = null;
                android.util.Log.i("AutoPlayKeys", "learn_start button=" + steeringLabels[index]
                        + " action=" + learningCommand);
                steeringHint.setText("正在学习「" + steeringLabels[index] + "」，请按下并松开方控按键");
                steeringHint.setTextColor(Ui.ACCENT);
            });
            LinearLayout.LayoutParams tileParams = new LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.MATCH_PARENT, 1);
            tileParams.setMargins(dp(4), dp(4), dp(4), dp(4));
            tileRow.addView(row, tileParams);
        }
        Button clear = Ui.button(host, "清除已学习按键", false);
        clear.setOnClickListener(view -> {
            cancelSteeringLearning();
            new AlertDialog.Builder(host).setTitle("清除方控绑定")
                    .setMessage("清除当前协议已学习的按键并恢复默认绑定？其他协议和设置不受影响。")
                    .setNegativeButton("取消", null)
                    .setPositiveButton("清除", (dialog, which) -> {
                        SharedPreferences.Editor editor = prefs().edit();
                        for (String key : prefs().getAll().keySet()) {
                            if (key.startsWith(SteeringProtocol.androidPrefix(prefs()))
                                    || (SteeringProtocol.vendorEnabled(prefs())
                                    && key.startsWith(SteeringProtocol.vendorPrefix()))) editor.remove(key);
                        }
                        editor.apply();
                        android.util.Log.i("AutoPlayKeys", "bindings_cleared");
                        updateSteeringBindings();
                        steeringHint.setText("已清除学习记录，恢复默认绑定");
                    }).show();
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
                SteeringProtocol.vendorEnabled(prefs())
                        ? "厂家按键仅在应用处于前台且手机已连接时控制。PRE、NEXT 和 VR 已有默认绑定，可重新学习。最新在上，保留 50 条。"
                        : "无需学习即可检测 Android 按键；通用协议不接收厂家广播。最新在上，保留 50 条。",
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

    /** 按键日志默认关闭，关闭时隐藏整个日志卡片。 */
    private void updateSteeringLogCard() {
        if (steeringLogCard == null) return;
        boolean enabled = prefs().getBoolean(STEERING_LOG_PREFERENCE, false);
        steeringLogCard.setVisibility(enabled ? View.VISIBLE : View.GONE);
    }

    void cancelSteeringLearning() {
        if (learningCommand >= 0) {
            android.util.Log.i("AutoPlayKeys", "learn_end button=" + selectedSteeringActionName(learningCommand));
        }
        learningCommand = -1;
        learningKey = KeyEvent.KEYCODE_UNKNOWN;
        learningDownTime = 0;
        learningVendor = null;
        learningVendorDownTime = 0;
        if (steeringHint != null) {
            steeringHint.setText("选择功能后按一下方向盘键：短按绑定单击，按住 0.8 秒绑定长按");
            steeringHint.setTextColor(Ui.TEXT);
        }
    }

    boolean handleSteeringKey(KeyEvent event) {
        if (learningCommand < 0) return false;
        if (learningVendor != null) return true;
        int code = event.getKeyCode();
        if (code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_HOME
                || code == KeyEvent.KEYCODE_POWER || code == KeyEvent.KEYCODE_APP_SWITCH
                || code == KeyEvent.KEYCODE_UNKNOWN) return false;
        if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
            learningKey = code;
            learningDownTime = android.os.SystemClock.elapsedRealtime();
        } else if (event.getAction() == KeyEvent.ACTION_UP && code == learningKey) {
            if (event.isCanceled()) {
                cancelSteeringLearning();
                return true;
            }

            // 按住时长决定绑定到单击还是长按槽位。
            long duration = android.os.SystemClock.elapsedRealtime() - learningDownTime;
            boolean longPress = learningDownTime > 0 && duration >= SteeringProtocol.LONG_PRESS_MS;
            prefs().edit().putInt(
                    SteeringProtocol.androidBindingKey(prefs(), code, longPress),
                    learningCommand).apply();
            android.util.Log.i("AutoPlayKeys", "learn_bound button=" + selectedSteeringActionName(learningCommand)
                    + " key=" + KeyEvent.keyCodeToString(code) + " keyCode=" + code
                    + " longPress=" + longPress + " held=" + duration
                    + "ms scanCode=" + event.getScanCode());
            cancelSteeringLearning();
            updateSteeringBindings();
            steeringHint.setText((longPress ? "已绑定长按：" : "已绑定单击：")
                    + KeyEvent.keyCodeToString(code));
            steeringHint.setTextColor(Ui.ACCENT);
        }
        return true;
    }

    /**
     * 厂家广播的学习处理。
     *
     * <p>语音键（VR）按松手时长决定写入单击还是长按槽位；MAIN 只有按下事件，
     * 只能学习单击。返回 {@code true} 表示已消费该事件。
     */
    boolean handleVendorKey(String code, String state, boolean press, long now) {
        if (!SteeringProtocol.vendorEnabled(prefs())) return false;
        if (learningCommand < 0) return false;
        if (learningKey != KeyEvent.KEYCODE_UNKNOWN) return true;
        if (press && learningVendor == null) {
            learningVendor = code;
            learningVendorDownTime = now;
        }
        if (!code.equals(learningVendor)) return true;
        boolean bind;
        boolean longPress = false;
        if ("MAIN".equals(code)) {
            bind = press;
        } else if ("UP".equals(state)) {
            bind = true;
            longPress = VendorKeys.supportsLongPress(code)
                    && learningVendorDownTime > 0
                    && now - learningVendorDownTime >= SteeringProtocol.LONG_PRESS_MS;
        } else {
            bind = false;
        }
        if (!bind) return true;
        prefs().edit().putInt(SteeringProtocol.vendorBindingKey(prefs(), code, longPress),
                learningCommand).apply();
        android.util.Log.i("AutoPlayKeys", "learn_bound vendor=" + code
                + " action=" + learningCommand + " longPress=" + longPress);
        cancelSteeringLearning();
        updateSteeringBindings();
        steeringHint.setText((longPress ? "已绑定长按：厂家 " : "已绑定单击：厂家 ") + code);
        steeringHint.setTextColor(Ui.ACCENT);
        return true;
    }

    private String selectedSteeringActionName(int action) {
        return steeringActionName(SteeringProtocol.playbackAction(prefs(), action));
    }

    static String steeringActionName(int action) {
        if (action == 10004) return "上一曲 / 挂断";
        if (action == 10005) return "下一曲 / 接听";
        for (int i = 0; i < STEERING_COMMANDS.length; i++) {
            if (STEERING_COMMANDS[i] == action) return STEERING_LABELS[i];
        }
        if (action == 201) return "播放";
        if (action == 202) return "暂停";
        if (action == 204) return "下一曲";
        if (action == 205) return "上一曲";
        return "未映射(" + action + ")";
    }

    static void logSteeringKey(String source, KeyEvent event, int action) {
        android.util.Log.i("AutoPlayKeys", "key source=" + source
                + " event=" + (event.getAction() == KeyEvent.ACTION_DOWN ? "DOWN"
                        : event.getAction() == KeyEvent.ACTION_UP ? "UP" : "MULTIPLE")
                + " key=" + KeyEvent.keyCodeToString(event.getKeyCode())
                + " keyCode=" + event.getKeyCode() + " scanCode=" + event.getScanCode()
                + " repeat=" + event.getRepeatCount() + " deviceId=" + event.getDeviceId()
                + " action=" + action);
    }

    void recordSteeringKey(KeyEvent event, int action) {
        String phase = event.getAction() == KeyEvent.ACTION_DOWN ? "按下"
                : event.getAction() == KeyEvent.ACTION_UP ? "松开" : "连续";
        String time = android.text.format.DateFormat.format("HH:mm:ss", System.currentTimeMillis()).toString();
        appendSteeringLog(time + " [Android按键] " + phase + " "
                + KeyEvent.keyCodeToString(event.getKeyCode())
                + "\n键码=" + event.getKeyCode() + " 扫描码=" + event.getScanCode()
                + " 重复=" + event.getRepeatCount() + " 设备=" + event.getDeviceId()
                + "\n功能：" + selectedSteeringActionName(action)
                + (learningCommand >= 0 ? " | 正在学习：" + selectedSteeringActionName(learningCommand) : ""));
    }

    void recordVendorKey(String code, String state, boolean ordered, boolean noAbort) {
        String safeCode = vendorLogValue(code);
        String safeState = vendorLogValue(state);
        android.util.Log.i("AutoPlayKeys", "vendor_broadcast Key_code=" + safeCode + " Key_state=" + safeState);
        String time = android.text.format.DateFormat.format("HH:mm:ss", System.currentTimeMillis()).toString();
        int action = VendorKeys.supported(code) ? SteeringProtocol.vendorCommand(prefs(), code) : -1;
        appendSteeringLog(time + " [厂家广播]\nKey_code=" + safeCode
                + "\nKey_state=" + safeState
                + "\n广播类型：" + (ordered ? "有序广播" : "普通广播")
                + "\n禁止中止标记：" + (noAbort ? "是" : "否")
                + "\n" + (!ordered ? "普通广播无法通过中止阻止其他软件接收"
                        : noAbort ? "发送方禁止中止，不能依靠 abortBroadcast 拦截"
                        : "可进一步测试中止后续接收；不保证最先收到或阻止系统动作")
                + "\n当前行为：仅检测，不拦截"
                + "\n功能：" + selectedSteeringActionName(action));
    }

    private String vendorLogValue(String value) {
        String bounded = value.length() > 128 ? value.substring(0, 128) + "..." : value;
        return bounded.replace('\n', ' ').replace('\r', ' ').replace('\t', ' ');
    }

    void clearSteeringLog() {
        steeringLogLines.clear();
        updateSteeringLog();
    }

    private void appendSteeringLog(String line) {
        // 日志默认关闭；关闭时不缓存，避免无谓的内存占用。
        if (!prefs().getBoolean(STEERING_LOG_PREFERENCE, false)) return;
        steeringLogLines.addFirst(line);
        while (steeringLogLines.size() > 50) steeringLogLines.removeLast();
        updateSteeringLog();
    }

    private void updateSteeringLog() {
        if (steeringLog == null) return;
        StringBuilder text = new StringBuilder();
        for (String line : steeringLogLines) {
            if (text.length() > 0) text.append("\n\n");
            text.append(line);
        }
        steeringLog.setText(text.length() == 0 ? "等待按键事件..." : text);
    }

    private void updateSteeringBindings() {
        SharedPreferences prefs = prefs();
        boolean vendor = SteeringProtocol.vendorEnabled(prefs);
        String androidPrefix = SteeringProtocol.androidPrefix(prefs);
        String vendorPrefix = SteeringProtocol.vendorPrefix();
        java.util.Map<String, ?> all = prefs.getAll();
        for (int i = 0; i < STEERING_COMMANDS.length; i++) {
            StringBuilder single = new StringBuilder();
            StringBuilder held = new StringBuilder();
            Integer command = STEERING_COMMANDS[i];
            for (java.util.Map.Entry<String, ?> entry : all.entrySet()) {
                if (!command.equals(entry.getValue())) {
                    continue;
                }
                String key = entry.getKey();
                if (vendor && key.startsWith(vendorPrefix)) {
                    String suffix = key.substring(vendorPrefix.length());
                    boolean vendorLong = suffix.startsWith(SteeringProtocol.LONG_SUFFIX);
                    if (vendorLong) {
                        suffix = suffix.substring(SteeringProtocol.LONG_SUFFIX.length());
                    }
                    appendBinding(vendorLong ? held : single, "厂家 " + suffix);
                    continue;
                }
                AndroidBinding binding = parseAndroidBinding(key, androidPrefix);
                if (binding == null) {
                    // 历史遗留或外部写入的脏键，跳过以免崩溃。
                    android.util.Log.w("AutoPlayKeys", "skip_unknown_binding key=" + key);
                    continue;
                }
                appendBinding(binding.longPress ? held : single,
                        KeyEvent.keyCodeToString(binding.keyCode));
            }
            // 按按键和按压方式判断覆盖，避免重新学习后原功能仍显示默认绑定。
            if (vendor) {
                for (SteeringProtocol.VendorDefault binding : SteeringProtocol.VendorDefault.values()) {
                    if (binding.command != command) continue;
                    String key = SteeringProtocol.vendorBindingKey(prefs, binding.code, binding.longPress);
                    if (prefs.getInt(key, -1) < 0) {
                        appendBinding(binding.longPress ? held : single, "厂家 " + binding.code + "（默认）");
                    }
                }
            }
            if (steeringBindings[i] != null) {
                steeringBindings[i].setText(describeBindings(single, held));
            }
        }
    }

    private static void appendBinding(StringBuilder builder, String value) {
        if (builder.length() > 0) builder.append("、");
        builder.append(value);
    }

    /** 单击/长按分别成行展示，都为空时提示「点击学习」。 */
    private static String describeBindings(StringBuilder single, StringBuilder held) {
        if (single.length() == 0 && held.length() == 0) return "点击学习";
        StringBuilder text = new StringBuilder();
        if (single.length() > 0) text.append("单击：").append(single);
        if (held.length() > 0) {
            if (text.length() > 0) text.append('\n');
            text.append("长按：").append(held);
        }
        return text.toString();
    }

    /** Android 按键绑定的解析结果：键码 + 是否长按槽位。 */
    static final class AndroidBinding {
        final int keyCode;
        final boolean longPress;

        AndroidBinding(int keyCode, boolean longPress) {
            this.keyCode = keyCode;
            this.longPress = longPress;
        }
    }

    /**
     * 从 {@code <prefix>[long_]<keyCode>} 形式的偏好键中解析绑定。
     *
     * <p>偏好数据的来源不受本应用完全控制（历史版本或外部写入都可能留下非数字后缀），
     * 因此解析失败时返回 {@code null} 而不是抛出异常。
     */
    static AndroidBinding parseAndroidBinding(String key, String prefix) {
        if (key == null || prefix == null || !key.startsWith(prefix)) {
            return null;
        }
        String suffix = key.substring(prefix.length());
        boolean longPress = suffix.startsWith(SteeringProtocol.LONG_SUFFIX);
        if (longPress) {
            suffix = suffix.substring(SteeringProtocol.LONG_SUFFIX.length());
        }
        if (suffix.isEmpty()) {
            return null;
        }
        for (int index = 0; index < suffix.length(); index++) {
            char value = suffix.charAt(index);
            // 只接受可选负号加纯数字，避免 NumberFormatException 拖垮界面。
            if (index == 0 && value == '-' && suffix.length() > 1) {
                continue;
            }
            if (value < '0' || value > '9') {
                return null;
            }
        }
        try {
            return new AndroidBinding(Integer.parseInt(suffix), longPress);
        } catch (NumberFormatException exception) {
            return null;
        }
    }

    /** 仅取键码的兼容版本；长按绑定同样返回其键码。 */
    static Integer parseAndroidKeyCode(String key, String prefix) {
        AndroidBinding binding = parseAndroidBinding(key, prefix);
        return binding == null ? null : binding.keyCode;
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

    private void toggleRow(String title, String key, boolean defaultValue, MainActivity.BooleanListener listener) {
        toggleRow(title, key, defaultValue, listener, null);
    }

    private void toggleRow(String title, String key, boolean defaultValue,
            MainActivity.BooleanListener listener, Runnable help) {
        addToggleRow(title, prefs().getBoolean(key, defaultValue), checked -> {
            prefs().edit().putBoolean(key, checked).apply();
            listener.onChanged(checked);
        }, help);
    }

    private void addToggleRow(String title, boolean initialValue,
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
    }

    private void sliderRow(String title, int max, String key, int defaultValue, String unit,
            MainActivity.IntListener listener) {
        LinearLayout row = new LinearLayout(host);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setPadding(dp(16), dp(12), dp(16), dp(6));

        LinearLayout top = new LinearLayout(host);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.addView(title(title), grow());
        int current = prefs().getInt(key, defaultValue);
        TextView chip = Ui.text(host, current + " " + unit, 13, Ui.ACCENT, true);
        chip.setPadding(dp(10), dp(4), dp(10), dp(4));
        chip.setBackground(Ui.rounded(Ui.ACCENT_SOFT, dp(10)));
        top.addView(chip);
        row.addView(top);

        SeekBar bar = new SeekBar(host);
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

    private CheckResult checkDecoder() {
        try {
            int bestWidth = 0;
            int bestHeight = 0;
            boolean found = false;
            for (MediaCodecInfo info : AndroidCompat.decoders()) {
                if (info.isEncoder()) {
                    continue;
                }
                for (String type : info.getSupportedTypes()) {
                    if (!AndroidCompat.AVC_MIME_TYPE.equalsIgnoreCase(type)) {
                        continue;
                    }
                    found = true;
                    int[] size = AndroidCompat.videoSize(info, type);
                    if (size == null) {
                        continue;
                    }
                    int width = size[0];
                    int height = size[1];
                    if ((long) width * height > (long) bestWidth * bestHeight) {
                        bestWidth = width;
                        bestHeight = height;
                    }
                }
            }
            if (bestWidth == 0) {
                if (found) return new CheckResult(true, "支持 H.264；此系统无法查询分辨率上限");
                return new CheckResult(false, "未找到 H.264 解码器");
            }
            return new CheckResult(true, "解码能力: " + bestWidth + "x" + bestHeight);
        } catch (RuntimeException exception) {
            return new CheckResult(false, "解码器查询失败");
        }
    }
}
