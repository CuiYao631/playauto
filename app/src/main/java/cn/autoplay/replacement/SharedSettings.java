package cn.autoplay.replacement;

import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.media.MediaCodecInfo;
import android.view.Gravity;
import android.view.View;
import android.view.KeyEvent;
import android.widget.EditText;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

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
    abstract void toggleRow(String title, String key, boolean initial, MainActivity.BooleanListener listener);

    LinearLayout list;
    android.widget.Switch gpsToggle;
    android.widget.Switch navigationOverlayToggle;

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
        section("交互与音频");
        sliderRow("麦克风增益", 30, "mic_gain_db", 0, "dB", host::onMicGainChanged);
        Button preview = Ui.button(host, "测试来电弹窗", false);
        preview.setOnClickListener(view -> host.previewIncomingCall());
        addRow(preview);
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
    }

    static final class CheckResult {
        final boolean ok;
        final String text;

        CheckResult(boolean ok, String text) {
            this.ok = ok;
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
                if (found) return new CheckResult(true, "支持 H.264；此系统无法查询分辨率上限");
                return new CheckResult(false, "未找到 H.264 解码器");
            }
            return new CheckResult(true, "解码能力: " + bestWidth + "x" + bestHeight);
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


    // Manual cluster tests share the active session with ConnectionService.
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
    private EditText clusterRemainingMeters;
    private EditText clusterRemainingSeconds;

    final void releaseClusterViews() {
        // 仪表调试的视图引用随页面重建失效，状态机本身（clusterNavi）要保留
        clusterNaviStatus = null;
        clusterNaviIconValue = null;
        clusterNaviStateLabel = null;
        clusterNaviDistance = null;
        clusterRemainingMeters = clusterRemainingSeconds = null;
    }

    /**
     * 仪表导航调试区（规范 {@code docs/仪表导航控制说明.md}）。
     *
     * <p>旧版只发 {@code NAVIGATION_UPDATES}(②)、从不发 {@code 10001} 摘要(③)，
     * 按规范 §4.1「只发 ② 不发 ③，仪表不会更新」，等于从未真正可用。这里改为
     * 完整的 ①→②③→④ 序列，并按 §8 加状态机保护。
     */
    final void buildClusterNaviDebugSection() {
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

        clusterNaviDistance = clusterNumberRow("路口距离（米）", "300");
        if (prefs().getBoolean(FullClusterNavigation.PREF_ENABLED, false)) {
            clusterRemainingMeters = clusterNumberRow("剩余距离（米）", "3500");
            clusterRemainingSeconds = clusterNumberRow("剩余时间（秒）", "600");
        }

        Button sendTurn = clusterNaviButton("②③ 发送", true,
                view -> sendClusterTurnAndFlush());
        sendTurn.setContentDescription("②③ 发送转向和摘要，触发提交");
        Button endNavigation = clusterNaviButton("④ 结束", false,
                view -> {
                    if (host.connectionService != null) host.connectionService.endFullClusterTest();
                    sendClusterMessages(host, clusterNavi().stop(), "④ 结束导航");
                    refreshClusterNaviStatus();
                });
        endNavigation.setContentDescription("④ 结束导航，清除图标");
        Button exitNavigation = clusterNaviButton("退出导航", false, view -> {
            if (host.connectionService != null) host.connectionService.endFullClusterTest();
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

    private EditText clusterNumberRow(String label, String initial) {
        LinearLayout row = baseRow(false);
        row.addView(title(label), grow());
        EditText field = new EditText(host);
        field.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        field.setSingleLine(true);
        field.setText(initial);
        field.setTextSize(14);
        field.setGravity(Gravity.END);
        field.setWidth(dp(96));
        field.setContentDescription(label);
        row.addView(field);
        addRow(row);
        return field;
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
        boolean full = clusterRemainingMeters != null && clusterRemainingSeconds != null;
        int meters = distance, seconds = 0;
        if (full) {
            try {
                meters = Integer.parseInt(clusterRemainingMeters.getText().toString().trim());
                seconds = Integer.parseInt(clusterRemainingSeconds.getText().toString().trim());
            } catch (NumberFormatException exception) {
                setClusterNaviMessage("剩余距离和时间都需要填写整数。", Ui.WARNING);
                return;
            }
            if (meters < 0 || meters > FullClusterNavigation.MAX_METERS
                    || seconds < 0 || seconds > FullClusterNavigation.MAX_SECONDS) {
                setClusterNaviMessage("剩余距离范围 0～" + FullClusterNavigation.MAX_METERS
                        + " 米，剩余时间范围 0～" + FullClusterNavigation.MAX_SECONDS + " 秒。", Ui.WARNING);
                return;
            }
        }
        List<ClusterNavi.Message> messages;
        try {
            messages = ClusterNavi.combine(
                    clusterNavi().turn(iconId, distance),
                    clusterNavi().flush(meters, seconds, ClusterNaviBridge.remainText(seconds), 0, "", ""));
        } catch (IllegalArgumentException exception) {
            setClusterNaviMessage(exception.getMessage(), Ui.WARNING);
            return;
        }
        clusterNaviDistance.clearFocus();
        boolean sent = sendClusterMessages(host, messages,
                "②③ " + ClusterNaviIcons.describe(icon) + "，" + distance + " 米");
        if (sent && full) {
            if (host.connectionService != null) {
                host.connectionService.testFullCluster(iconId, distance, meters, seconds);
            } else {
                setClusterNaviMessage("连接服务未就绪，仅已发送普通广播。", Ui.WARNING);
            }
        }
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
    private boolean sendClusterMessages(android.content.Context context,
            List<ClusterNavi.Message> messages, String label) {
        if (messages.isEmpty()) {
            setClusterNaviMessage("没有可发送的消息（" + label + "）"
                    + "\n未开始导航时 ②③④ 都会被忽略，请先点 ①。", Ui.WARNING);
            return false;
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
                return false;
            }
        }
        String time = new java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.ROOT)
                .format(new java.util.Date());
        String summary = time + " 已发送 " + sent + " 条：" + label
                + "\n" + text + "仅表示本应用调用了发送，不代表仪表已切换。";
        android.util.Log.i("AutoPlayClusterNavi", label + " → " + text);
        setClusterNaviMessage(summary, Ui.TEXT_SECONDARY);
        return true;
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
}
