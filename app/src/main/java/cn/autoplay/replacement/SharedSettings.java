package cn.autoplay.replacement;

import android.app.AlertDialog;
import android.content.SharedPreferences;
import android.media.MediaCodecInfo;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.KeyEvent;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.TextView;

/** Both editions provide the rows and controls. Settings and device commands stay here. */
abstract class SharedSettings {
    abstract void section(String title);
    abstract void addRow(View row);
    abstract LinearLayout baseRow(boolean clickable);
    abstract TextView title(String label);
    abstract LinearLayout.LayoutParams grow();
    abstract void sliderRow(String title, int max, String key, int defaultValue, String unit,
            MainActivity.IntListener listener);
    abstract void choiceRow(String title, String key, String[] choices, int defaultIndex, Runnable changed);
    abstract Switch toggleRow(String title, String key, boolean initial,
            MainActivity.BooleanListener listener, Runnable help);

    final void toggleRow(String title, String key, boolean initial, MainActivity.BooleanListener listener) {
        toggleRow(title, key, initial, listener, null);
    }

    LinearLayout list;
    AdvancedSettings advanced;
    private TextView[] boxValues;

    final void addBoxInfoRows(int columns) {
        section("盒子信息");
        BoxDetails.Field[] fields = BoxDetails.Field.values();
        boxValues = new TextView[2 + fields.length];
        for (int start = 0; start < boxValues.length; start += columns) {
            LinearLayout row = baseRow(false);
            row.setMinimumHeight(dp(56));
            row.setPadding(dp(10), dp(5), dp(10), dp(5));
            for (int i = start; i < start + columns && i < boxValues.length; i++) {
                String label = i == 0 ? "盒子型号" : i == 1 ? "盒子版本" : fields[i - 2].label;
                LinearLayout cell = new LinearLayout(host);
                cell.setOrientation(LinearLayout.VERTICAL);
                cell.setPadding(dp(8), 0, dp(8), 0);
                TextView caption = Ui.text(host, label, 14, Ui.TEXT_SECONDARY, false);
                caption.setIncludeFontPadding(false);
                cell.addView(caption);
                boxValues[i] = Ui.text(host, "", 16, Ui.TEXT, false);
                boxValues[i].setIncludeFontPadding(false);
                cell.addView(boxValues[i]);
                row.addView(cell, grow());
            }
            addRow(row);
        }
        updateBoxFirmwareInfo();
    }

    final void releaseBoxInfo() {
        boxValues = null;
    }

    final void updateBoxFirmwareInfo() {
        if (boxValues == null) return;
        BoxModel model = host.boxModel();
        String version = host.boxVersion();
        boolean hasVersion = version != null && !version.trim().isEmpty();
        boolean hasInfo = model != BoxModel.UNKNOWN || hasVersion;
        setBoxValue(0, hasInfo ? model.label : "—");
        setBoxValue(1, hasVersion ? version : (hasInfo ? "—" : "未连接"));
        ConnectionService service = host.connectionService;
        for (BoxDetails.Field field : BoxDetails.Field.values()) {
            setBoxValue(2 + field.ordinal(), service == null ? "未上报" : service.boxDetails.display(field));
        }
    }

    private void setBoxValue(int index, String text) {
        TextView value = boxValues[index];
        if (!text.contentEquals(value.getText())) value.setText(text);
    }

    Switch addSwitch(LinearLayout row, String label) {
        Switch toggle = new Switch(host);
        toggle.setContentDescription(label);
        row.addView(toggle);
        return toggle;
    }

    final void updateAdvancedStatus() {
        if (advanced != null) advanced.refresh();
    }

    final void updateAdvancedUsb() {
        if (advanced != null) advanced.refreshUsb();
    }

    Switch gpsToggle;
    Switch navigationOverlayToggle;

    final void addNavigationSettings() {
        navigationOverlayToggle = toggleRow("导航数据悬浮窗", NavigationDataOverlay.PREF_ENABLED, false,
                host::onNavigationOverlayChanged, host::showNavigationOverlayHelp);
        gpsToggle = toggleRow("车机 GPS 定位共享", CarGps.PREF_ENABLED, false,
                host::onGpsSharingChanged, host::showGpsSharingHelp);
        toggleRow("歌曲封面显示", S111AlbumCover.PREF_ENABLED, true, host::onAlbumCoverChanged);
    }

    final void syncNavigationOverlayToggle() {
        if (navigationOverlayToggle != null) {
            navigationOverlayToggle.setChecked(prefs().getBoolean(NavigationDataOverlay.PREF_ENABLED, false));
        }
    }

    final void syncGpsToggle() {
        if (gpsToggle != null) gpsToggle.setChecked(prefs().getBoolean(CarGps.PREF_ENABLED, false));
    }

    final int dp(int value) {
        return Ui.dp(host, value);
    }

    final void addAudioSettings() {
        section("音频");
        toggleRow(MicrophoneEffects.Feature.NS.title, MicrophoneEffects.Feature.NS.key, true,
                enabled -> host.onMicrophoneEffectsChanged());
        toggleRow(MicrophoneEffects.Feature.AEC.title, MicrophoneEffects.Feature.AEC.key, true,
                enabled -> host.onMicrophoneEffectsChanged());
        choiceRow(MicrophoneEffects.Feature.AGC.title, MicrophoneEffects.Feature.AGC.key,
                new String[]{"跟随系统", "开启", "关闭"}, MicrophoneEffects.SYSTEM,
                host::onMicrophoneEffectsChanged);
        sliderRow("麦克风增益", 30, "mic_gain_db", 0, "dB", host::onMicGainChanged);
        sliderRow("媒体播放增益", 100, "audio_output_gain", 100, "%", host::onOutputGainChanged);
        LinearLayout volumes = baseRow(true);
        volumes.addView(title("独立音量"), grow());
        TextView summary = Ui.text(host, BoxVolumeDialog.summary(host),
                Ui.USE_WALLPAPER ? 19 : 15, Ui.ACCENT, false);
        volumes.addView(summary);
        volumes.setOnClickListener(view -> BoxVolumeDialog.show(host, summary));
        addRow(volumes);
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
    }

    private final Handler checkHandler = new Handler(Looper.getMainLooper());
    private final EnvironmentPanel.Row[] microphoneChecks =
            new EnvironmentPanel.Row[MicrophoneEffects.Feature.values().length];
    private EnvironmentPanel.Row mcuRow;
    private EnvironmentPanel.Row gpsRow;
    private Runnable refreshChecks;
    private EnvironmentPanel environment;

    final void addEnvironmentCheck() {
        environment = new EnvironmentPanel(host, list, () -> {
            host.requestEnvironmentMicrophone();
            refreshEnvironmentCheck();
        });
        LinearLayout vehicle = environment.optionalGroup(EnvironmentPanel.Icon.CAR, "原车组件");
        EnvironmentPanel.Row cluster = environment.optionalRow(vehicle, "仪表导航");
        mcuRow = environment.optionalRow(vehicle, "大灯联动");
        gpsRow = environment.optionalRow(vehicle, "车机 GPS");

        LinearLayout audio = environment.optionalGroup(EnvironmentPanel.Icon.AUDIO, "麦克风处理");
        for (MicrophoneEffects.Feature feature : MicrophoneEffects.Feature.values()) {
            microphoneChecks[feature.ordinal()] = environment.optionalRow(audio, feature.title);
        }

        refreshChecks = () -> {
            if (!environment.isShown() || host.isFinishing() || host.isDestroyed()) return;
            environment.showBasicResults(host.checkMicrophone(), host.checkUsb(), checkDecoder());

            CheckResult component = host.checkClusterComponents();
            cluster.show(component.ok ? "已启用" : "不可用", component.ok ? Ui.SUCCESS : Ui.TEXT_SECONDARY,
                    component.ok ? "仪表服务组件已安装并启用" : "仪表服务未安装或已停用");
            refreshMcuCheck();
            refreshGpsCheck();
            refreshMicrophoneChecks();
        };
    }

    void refreshEnvironmentCheck() {
        if (refreshChecks == null) return;
        environment.checking();
        checkHandler.removeCallbacks(refreshChecks);
        checkHandler.postDelayed(refreshChecks, 200);
    }

    final void refreshGpsCheck() {
        if (gpsRow == null || !gpsRow.badge.isShown()) return;
        if (!prefs().getBoolean(CarGps.PREF_ENABLED, false)) {
            gpsRow.show("未开启", Ui.TEXT_SECONDARY, "可在导航设置中开启定位共享");
            return;
        }
        CheckResult result = host.checkGps();
        gpsRow.show(result.ok ? "已定位" : "未定位", result.ok ? Ui.SUCCESS : Ui.TEXT_SECONDARY,
                result.text.replace("已定位 · ", ""));
    }

    final void refreshMcuCheck() {
        if (mcuRow == null || !mcuRow.badge.isShown()) return;
        CheckResult result = host.checkMcu();
        mcuRow.show(result.label, result.ok ? Ui.SUCCESS : Ui.TEXT_SECONDARY,
                result.text.replace("不可用：", ""));
    }

    final void refreshMicrophoneChecks() {
        if (microphoneChecks[0] == null || !microphoneChecks[0].badge.isShown()) return;
        for (MicrophoneEffects.Feature feature : MicrophoneEffects.Feature.values()) {
            MicrophoneEffects.Status status = host.connectionService == null
                    ? feature.idleStatus() : host.connectionService.microphoneEffectStatus(feature);
            int mode = feature.configuredMode(prefs());
            String setting = "应用设置 · " + (mode == MicrophoneEffects.SYSTEM ? "跟随系统"
                    : mode == MicrophoneEffects.ON ? "开启" : "关闭");
            microphoneChecks[feature.ordinal()].show(status.text,
                    status == MicrophoneEffects.Status.ENABLED ? Ui.SUCCESS : Ui.TEXT_SECONDARY, setting);
        }
    }

    final void releaseEnvironmentCheck() {
        if (refreshChecks != null) checkHandler.removeCallbacks(refreshChecks);
        refreshChecks = null;
        environment = null;
        mcuRow = gpsRow = null;
        java.util.Arrays.fill(microphoneChecks, null);
    }

    static final class CheckResult {
        final boolean ok;
        final String label;
        final String text;

        CheckResult(boolean ok, String text) {
            this(ok, ok ? "可用" : "不可用", text);
        }

        CheckResult(boolean ok, String label, String text) {
            this.ok = ok;
            this.label = label;
            this.text = text;
        }
    }

    final CheckResult checkDecoder() {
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
                if (found) return new CheckResult(true, "H.264 · 分辨率上限未知");
                return new CheckResult(false, "未找到 H.264 解码器");
            }
            return new CheckResult(true, "H.264 · " + bestWidth + " × " + bestHeight);
        } catch (RuntimeException exception) {
            return new CheckResult(false, "解码器查询失败");
        }
    }

    // CS35Plus steering wheel bindings and learning.
    final MainActivity host;
    private static final String[] STEERING_LABELS = {
            "上一曲 / 接听", "下一曲 / 挂断", "播放 / 暂停", "Siri", "主页", "返回"
    };
    static final int[] STEERING_COMMANDS = {10001, 10002, 203, 10003, 200, 106};
    /** 按键日志开关，默认关闭。 */
    static final String STEERING_LOG_PREFERENCE = "steering_log";
    int learningCommand = -1;
    private int learningKey = KeyEvent.KEYCODE_UNKNOWN;
    /** 学习时按下按键的时刻，用于区分单击/长按槽位。0 表示未按下。 */
    private long learningDownTime;
    /** 学习厂家广播时按下时刻。 */
    private long learningVendorDownTime;
    private String learningVendor;
    TextView steeringHint;
    Button steeringAction;
    private LinearLayout learningTile;
    TextView steeringLog;
    LinearLayout steeringLogCard;
    private final java.util.ArrayDeque<String> steeringLogLines = new java.util.ArrayDeque<>();
    final TextView[] steeringBindings = new TextView[STEERING_COMMANDS.length];

    SharedSettings(MainActivity host) {
        this.host = host;
    }

    final SharedPreferences prefs() {
        return host.getPreferences(MainActivity.MODE_PRIVATE);
    }

    final void startLearning(LinearLayout tile, int command) {
        cancelSteeringLearning();
        learningTile = tile;
        learningTile.setSelected(true);
        learningCommand = command;
        if (steeringAction != null) steeringAction.setText("取消学习");
        String name = selectedSteeringActionName(command);
        android.util.Log.i("AutoPlayKeys", "learn_start button=" + name + " action=" + command);
        steeringHint.setText("正在学习「" + name + "」，请按下并松开方控按键");
        steeringHint.setTextColor(Ui.ACCENT);
    }

    void confirmClearSteeringBindings() {
        new AlertDialog.Builder(host).setTitle("清除方控绑定")
                .setMessage("清除已学习的方控按键并恢复默认绑定？")
                .setNegativeButton("取消", null)
                .setPositiveButton("清除", (dialog, which) -> {
                    SharedPreferences prefs = prefs();
                    SharedPreferences.Editor editor = prefs.edit();
                    for (String key : prefs.getAll().keySet()) {
                        if (key.startsWith(SteeringProtocol.ANDROID_PREFIX)
                                || key.startsWith(SteeringProtocol.VENDOR_PREFIX)) editor.remove(key);
                    }
                    editor.apply();
                    updateSteeringBindings();
                    if (steeringHint != null) steeringHint.setText("已清除学习记录，恢复默认绑定");
                }).show();
    }

    /** 按键日志默认关闭，关闭时隐藏整个日志卡片。 */
    void updateSteeringLogCard() {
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
        if (learningTile != null) {
            learningTile.setSelected(false);
            learningTile = null;
        }
        if (steeringHint != null) {
            if (steeringAction != null) steeringAction.setText("清除已学习按键");
            steeringHint.setText("选择功能后按下并松开方向盘按键，支持长按的按键可按住 0.8 秒");
            steeringHint.setTextColor(Ui.TEXT_SECONDARY);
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
                    SteeringProtocol.androidBindingKey(code, longPress),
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
        prefs().edit().putInt(SteeringProtocol.vendorBindingKey(code, longPress),
                learningCommand).apply();
        android.util.Log.i("AutoPlayKeys", "learn_bound vendor=" + code
                + " action=" + learningCommand + " longPress=" + longPress);
        cancelSteeringLearning();
        updateSteeringBindings();
        steeringHint.setText((longPress ? "已绑定长按：厂家 " : "已绑定单击：厂家 ") + code);
        steeringHint.setTextColor(Ui.ACCENT);
        return true;
    }

    static String selectedSteeringActionName(int action) {
        return steeringActionName(SteeringProtocol.playbackAction(action));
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

    void updateSteeringLog() {
        if (steeringLog == null) return;
        StringBuilder text = new StringBuilder();
        for (String line : steeringLogLines) {
            if (text.length() > 0) text.append("\n\n");
            text.append(line);
        }
        steeringLog.setText(text.length() == 0 ? "等待按键事件..." : text);
    }

    void updateSteeringBindings() {
        SharedPreferences prefs = prefs();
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
                if (key.startsWith(SteeringProtocol.VENDOR_PREFIX)) {
                    String suffix = key.substring(SteeringProtocol.VENDOR_PREFIX.length());
                    boolean vendorLong = suffix.startsWith(SteeringProtocol.LONG_SUFFIX);
                    if (vendorLong) {
                        suffix = suffix.substring(SteeringProtocol.LONG_SUFFIX.length());
                    }
                    appendBinding(vendorLong ? held : single, "厂家 " + suffix);
                    continue;
                }
                if (!key.startsWith(SteeringProtocol.ANDROID_PREFIX)) continue;
                AndroidBinding binding = parseAndroidBinding(key, SteeringProtocol.ANDROID_PREFIX);
                if (binding == null) {
                    // 历史遗留或外部写入的脏键，跳过以免崩溃。
                    android.util.Log.w("AutoPlayKeys", "skip_unknown_binding key=" + key);
                    continue;
                }
                appendBinding(binding.longPress ? held : single,
                        KeyEvent.keyCodeToString(binding.keyCode));
            }
            // 按按键和按压方式判断覆盖，避免重新学习后原功能仍显示默认绑定。
            for (SteeringProtocol.VendorDefault binding : SteeringProtocol.VendorDefault.values()) {
                if (binding.command != command) continue;
                String key = SteeringProtocol.vendorBindingKey(binding.code, binding.longPress);
                if (prefs.getInt(key, -1) < 0) {
                    appendBinding(binding.longPress ? held : single, "厂家 " + binding.code + "（默认）");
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
}
