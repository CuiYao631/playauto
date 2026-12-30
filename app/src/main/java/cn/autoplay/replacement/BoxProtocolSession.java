package cn.autoplay.replacement;

import android.os.SystemClock;
import android.util.Log;



import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.SequenceInputStream;
import java.net.SocketTimeoutException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

public final class BoxProtocolSession implements AutoCloseable {
    private static final String TAG = "AutoPlayProtocol";
    private static final int CMD_OPEN = 1;
    private static final int CMD_PLUG = 2;
    private static final int CMD_PHASE = 3;
    private static final int CMD_PLUG_OUT = 4;
    private static final int CMD_VIDEO_FRAME = 6;
    /** 仅识别并统计副屏包，导航和歌词使用 CMD 42。 */
    private static final int CMD_DASHBOARD_FRAME = 44;
    private static final int CMD_CARPLAY = 8;
    private static final int CMD_CARPLAY_MODE = 11;
    private static final int CMD_GNSS_DATA = 41;
    // CMD 8 的子命令，和顶层 18/19 蓝牙列表无关。
    private static final int START_GNSS_REPORT = 18;
    private static final int STOP_GNSS_REPORT = 19;
    private static final int CMD_AUTO_CONNECT = 8;
    private static final int CMD_SET_CAR_LOGO_TYPE = 9;
    private static final int CMD_SET_CAR_BRAND = 20;
    /**
     * 要求盒子断开当前连接的手机（零负载）。
     *
     * <p>原版 {@code sendManualDisconnectTemp()} 只在两个场景下发：盒子设置页打开时
     * 收到「手机插入」（把手机踢掉，避免设置在投屏中途被改），以及两块车机型号在
     * 屏幕配置变化后强制手机重连。playAuto 改为设置页里的手动入口。
     *
     * <p>与 {@link #CMD_BOX_REBOOT} 一样是零负载命令：原版 {@code oO0O00o._oOoOOO()}
     * 在 {@code len == 0} 时直接返回，既不加密也不切 magic，所以帧头必须保持明文
     * {@code 0x55AA55AA}，见 {@link #createManualDisconnectFrame()}。
     */
    private static final int CMD_MANUAL_DISCONNECT = 15;
    private static final int CMD_UPLOAD_FILE = 153;
    private static final int CARPLAY_REQUEST_KEY_FRAME = 12;
    private static final int CARPLAY_LAUNCH_PHONE = 401;
    private static final int CARPLAY_LAUNCH_NOW_PLAYING = 403;
    // Same per-transfer limit as the original app; larger bulk writes fail on many hosts.
    private static final int USB_WRITE_CHUNK_SIZE = 16384;
    /** 单次指定回连，负载为 17 字节的蓝牙地址。自动回连仍由 8 / 1002 让盒子选择。 */
    private static final int CMD_CONNECT_BY_BT_ADDRESS = 17;
    private static final int CMD_BLUETOOTH_PAIR_LIST = 18;
    private static final int CMD_BLUETOOTH_ONLINE_LIST = 19;
    private static final int CMD_BLUETOOTH_CONNECT_START = 35;
    private static final int CMD_BLUETOOTH_CONNECTED = 36;
    private static final int CMD_BLUETOOTH_DISCONNECT = 37;
    private static final int CMD_ENABLE_CRYPT = 240;
    /** 盒子固件升级进度（4 字节 int，0~100）。 */
    private static final int CMD_UPDATE_PROGRESS = 177;
    /** 盒子固件升级状态（4 字节 int）。 */
    private static final int CMD_UPDATE = 187;
    /** 盒子信息上报（JSON），含 uuid / MFD / productType / fileName。 */
    private static final int CMD_BOX_INFO = 25;
    /**
     * 要求盒子重启（零负载）。
     *
     * <p>原版 {@code o__oOo0oO0_oO0_()} 只在读帧出错时用它做恢复；这里额外用于
     * 固件升级成功后主动重启。原版该类命令依赖 {@code len == 0} 提前返回，
     * 因此帧头始终是明文 magic {@code 0x55AA55AA}，见 {@link #createRebootFrame()}。
     */
    private static final int CMD_BOX_REBOOT = 206;
    /** 盒子固件升级包在盒子侧的落盘路径。 */
    public static final String FIRMWARE_BOX_PATH = "/tmp/Auto_Box_Update.img\0";
    /** 与盒子固件升级包大小上限一致（50MB）。 */
    public static final int MAX_FIRMWARE_SIZE = 50 * 1024 * 1024;
    private static final int MAX_PAYLOAD_SIZE = 16 * 1024 * 1024;
    private static final int READ_TIMEOUT_MS = 250;
    // The original app re-sends the open command every second until the box answers.
    private static final int OPEN_RETRY_INTERVAL_MS = 1000;
    private volatile int screenDpi = 160;
    private volatile boolean openReplyReceived;
    private long lastOpenSequenceAt = -1;
    private volatile long protocolReadyAt;
    private volatile boolean firmwareReported;

    void setScreenDpi(int dpi) {
        if (screenDpi == dpi) return;
        screenDpi = dpi;
        if (protocolReady) runOnControlExecutor(() -> uploadFile("/tmp/screen_dpi\0", leInt(screenDpi)));
    }
    private static final long HEARTBEAT_INTERVAL_MS = 2000L;
    /** 连续多少次心跳写失败才判定链路断开（单次超时通常只是 USB 忙）。 */
    private static final int MAX_HEARTBEAT_FAILURES = 3;
    private static final long AUTO_CONNECT_RETRY_DELAY_MS = 8_000L;
    private static final long AUTO_CONNECT_TIMEOUT_RETRY_DELAY_MS = 2_000L;
    private static final long BLUETOOTH_ONLINE_QUERY_INTERVAL_MS = 6_000L;
    /**
     * 手机阶段转变时补发 {@code naviScreenInfo} 的最小间隔。
     *
     * <p>盒子拿不到副屏尺寸就不会下发 {@code CMD_DASHBOARD_FRAME}(44)；
     * 5 秒内已经报过就不再重复，避免盒子反复上报同一阶段时刷帧。
     */
    private static final long NAVI_SCREEN_INFO_REFRESH_MS = 5000L;
    /** 仪表配置写失败后的退避重试：首次 2 秒，逐次翻倍，上限 30 秒。 */
    private static final long DASHBOARD_CONFIG_RETRY_BASE_MS = 2_000L;
    private static final long DASHBOARD_CONFIG_RETRY_MAX_MS = 30_000L;
    /**
     * 单次 bulk 写超时。原版固定用 4000 ms（{@code bulkTransfer(..., 4000)}）。
     *
     * <p>盒子在写 /etc 配置、重启 CarPlay 服务、固件升级期间会短暂停止读 USB，
     * 1 秒的等待不足以覆盖这种停顿，会误报「USB bulk write timed out」并打断会话。
     */
    private static final int USB_WRITE_TIMEOUT_MS = 4000;
    /** 汽车图标同步失败后最多重试一次（盒子忙时第二次通常就能成功）。 */
    private static final int CAR_LOGO_UPLOAD_ATTEMPTS = 2;
    private static final long CAR_LOGO_RETRY_DELAY_MS = 800L;
    /**
     * 升级成功后等待多久再下发重启。留出时间让盒子把 187 状态与 177 进度发完，
     * 否则重启指令可能抢在成功回报之前把 USB 掐断。
     */
    private static final long UPGRADE_REBOOT_DELAY_MS = 1500L;
    /**
     * 手动断开后抑制自动回连的时长。
     *
     * <p>盒子被踢掉手机后会进入等待阶段并触发 {@link #maybeAutoConnect()}，
     * 若不抑制，手动断开后可能马上又连回来。
     */
    static final long MANUAL_DISCONNECT_COOLDOWN_MS = 60_000L;

    /**
     * 盒子 {@code CMD_BLUETOOTH_PAIR_LIST}(18) 里的一条已配对手机。
     *
     * <p>原始行格式为「17 字符 MAC + 设备名」，见 {@link #parseBluetoothPairList(String)}。
     */
    public static final class PairedDevice {
        private final String mac;
        private final String name;

        PairedDevice(String mac, String name) {
            this.mac = mac;
            this.name = name;
        }

        public String getMac() {
            return mac;
        }

        public String getName() {
            return name;
        }

        @Override
        public String toString() {
            return name == null || name.isEmpty() ? mac : name + "（" + mac + "）";
        }
    }

    public interface Listener {
        default void onBoxName(boolean bluetooth, String name) { }

        default void onError(String message, Throwable error) { }
        default void onNavigationData(String data) { }
        default void onNavigationUpdate(org.json.JSONObject data) { }
        default void onNavigationEnded() { }
        default void onNavigationMode(boolean active) { }

        /** 盒子通知导航开始（{@code CMD_CARPLAY_CMD 8 / 506}）。 */
        default void onNavigationStarted() { }

        /**
         * 媒体/歌词增量包（{@code CMD_DASHBOARD_DATA 42} 子类型 {@code 1}）。
         *
         * <p>只包含发生变化的字段，接收方必须做字段级合并，详见 {@code MediaText}。
         */
        default void onMediaUpdate(org.json.JSONObject data) { }
        /** 只读的 CMD 42 原包，前 4 字节为子类型，空封面传 null。 */
        default void onAlbumCover(byte[] packet) { }
        default void onIncomingCallChanged(IncomingCall call) { }
        default void onCarPlayActivityChanged() { }
        default void onCallerInfo(String name, String number) { }
        default void onHostUiRequested() { }
        default void onVideoFocusChanged(boolean requested) { }
        default void onFirstCarPlayFrame() { }
        void onStatus(String status);

        void onPhoneStatus(String status);
        default void onPhoneNameChanged() { }
        default void onPhoneDiscoveryChanged() { }
        default void onPhoneConnectionStarted() { }
        default void onPhoneDisconnected() { }
        void onVideoFrame(VideoFrame frame);

        void onAudioFrame(AudioFrame frame, BoxVolume channel);

        void onAudioStreamStopped(int decodeType, int audioType);
        default void onNavigationPromptStopped() { }
        void onMicrophoneStart(int decodeType);
        void onMicrophoneStop();

        default void onLinkState(boolean phonePlugged, boolean bluetoothConnected, boolean wifiConnected) {
        }

        default void onBoxVersion(String version) {
        }

        /** 盒子上报的已配对手机列表（CMD 18），mac 为 {@code AA:BB:CC:DD:EE:FF} 形式。 */
        default void onPairedDevices(List<PairedDevice> devices) {
        }

        /** 盒子固件升级进度，0~100。 */
        default void onFirmwareProgress(int percent) {
        }

        /** 盒子固件升级状态，对应 CMD_UPDATE：1 开始、2 成功、3 失败、5/6/7 OTA。 */
        default void onFirmwareStatus(int status) {
        }

        /**
         * 盒子信息上报（CMD_BOX_INFO 25），用于识别当前盒子。
         *
         * @param firmwareName 盒子建议的固件文件名，已按 productType 推导
         */
        default void onBoxInfo(String uuid, String manufacturer, String productType,
                               String firmwareName) {
        }

        /** 只读的 CMD 25 分包，包括没有盒子身份字段的手机链路报告。 */
        default void onBoxReport(org.json.JSONObject report) { }

        default void onProtocolReady() {
        }

        default void onSessionEnded() {
        }

        /**
         * 非致命问题（单条命令发送失败、触控/图标/配对等辅助操作失败）。
         *
         * <p>这类问题不会中断 USB 会话，视频与心跳仍可正常工作，因此不能当作
         * 「连接失败」展示，只在连接详情里留档，避免误导用户去拔插盒子。
         */
        default void onDiagnostic(String message) {
        }

        default void onBoxStatus(String message) { }
    }

    private final BoxStatusMonitor boxStatusMonitor = new BoxStatusMonitor();
    private final UsbTransport connection;
    private int width;
    private int height;
    private int frameRate;
    private volatile int activeBoxVersionCode = BoxOpenRequest.DEFAULT_BOX_VERSION_CODE;
    private final Listener listener;
    private volatile boolean closed;
    private volatile boolean cryptEnabled;
    private volatile long earlyCryptDeadline;
    private int earlyCryptFrames;
    private volatile boolean phoneWorking;
    private volatile boolean bluetoothConnected;
    private volatile boolean wifiConnected;
    private volatile boolean phonePlugged;
    private volatile String phoneName = "";
    private volatile boolean autoConnectEnabled = true;
    private volatile int nightModeSetting = -1;
    private volatile int micSourceSetting;
    private static final long AUTO_CONNECT_PROGRESS_TIMEOUT_MS = 30_000L;
    private volatile long lastConnectProgressAt;
    private volatile boolean awaitingBoxResponse;
    // 仅记录 CMD 2 前真实的蓝牙断开边沿，正常投屏后的 1008 不启动快速重试。
    private volatile long earlyBluetoothDropAt = -1;
    private volatile boolean autoConnectRequested;
    private final AtomicBoolean autoConnectPending = new AtomicBoolean();
    private volatile long autoConnectRetryAt;
    private volatile boolean protocolReady;
    private volatile boolean heartbeatStarted;
    private volatile boolean boxSupportsAutoConnect;
    private int pairedDeviceCount;
    private volatile List<PairedDevice> pairedDevices = Collections.emptyList();
    private volatile List<String> onlineBluetoothAddresses = Collections.emptyList();
    private String bluetoothScanAddress = "";
    private volatile boolean phoneDiscoveryVisible;
    private volatile long nextBluetoothOnlineQueryAt;
    private int lastOnlineBluetoothCount = -1;
    private volatile int phoneType = -2;
    // 每次手机接入都是独立会话。USB 接收线程设置焦点，控制队列独占音量写入记录。
    private static final class PhoneControls {
        volatile int videoFocus;
        volatile int navigation;
        volatile boolean receivedVideo;
        boolean navigationPrompt;
        long clockOffsetMillis = Long.MIN_VALUE;
        final EnumMap<BoxVolume, Float> sentVolumes = new EnumMap<>(BoxVolume.class);
    }
    private volatile PhoneControls phoneControls = new PhoneControls();
    private volatile boolean gpsEnabled;
    private volatile Object gpsEpoch = new Object();
    private final AtomicBoolean gpsQueued = new AtomicBoolean();
    // 仅在 controlExecutor 中读写。
    private boolean gpsReporting;
    private volatile int phonePhase = -1;
    private int microphoneDecodeType = -1;
    private boolean microphoneRequested;
    /**
     * 本次会话见过的音频流，键为 {@code (decodeType << 8) | audioType}。
     * 只用于诊断日志，见 {@link #noteAudioStream}。
     */
    private final java.util.Map<Integer, Long> audioStreamsSeen = new java.util.HashMap<>();
    private Thread worker;
    private int nonce;
    private volatile CarLogoSelection selectedCarLogo;
    private volatile List<BoxSetting> boxSettings = Collections.emptyList();
    private volatile boolean autoPlayMusic;
    private boolean autoPlaySent;
    private volatile boolean rebootAfterUpgrade = true;
    /** 本会话是否已经安排过重启，避免重复下发。 */
    private boolean rebootRequested;
    /** 手动断开后的自动回连抑制截止时刻（{@link SystemClock#elapsedRealtime()}）。 */
    private volatile long autoConnectSuppressedUntil;
    private static final BoxSetting NAVIGATION_SCREEN = BoxSetting.naviScreenInfo(800, 480, 30, 160);
    /** 上次成功写入副屏尺寸的时间，用于阶段转变时的补发限速。 */
    private volatile long lastNaviScreenInfoSentAt;
    /** 上次成功写入 {@code CMD 25} 仪表配置的时间，用于补发限速。 */
    private volatile long lastDashboardConfigSentAt;
    /** 仪表配置补发的下次重试时刻；{@code 0} 表示没有待重试。 */
    private volatile long dashboardConfigRetryAt;
    /** 仪表配置连续写失败次数，用于指数退避。 */
    private volatile int dashboardConfigRetryAttempt;
    /** 各类 cmd 42 子类型的上次日志时间（只用于日志限速）。 */
    private final java.util.HashMap<Integer, Long> dashboardSubtypeLogAt =
            new java.util.HashMap<>();
    private volatile String boxUuid = "";
    private volatile String boxManufacturer = "";
    private volatile String boxProductType = "";
    private volatile String boxFirmwareName = "";
    private final ThreadPoolExecutor touchExecutor = new ThreadPoolExecutor(
            1, 1, 0L, TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(16),
            runnable -> {
                Thread thread = new Thread(runnable, "autoplay-touch-sender");
                thread.setDaemon(true);
                return thread;
            },
            new ThreadPoolExecutor.DiscardOldestPolicy());
    private final ThreadPoolExecutor controlExecutor = new ThreadPoolExecutor(
            1, 1, 0L, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(64),
            runnable -> new Thread(runnable, "autoplay-control-sender"),
            new ThreadPoolExecutor.AbortPolicy());

    public BoxProtocolSession(
            UsbTransport connection,
            int width,
            int height,
            int frameRate,
            Listener listener) {
        this.connection = connection;
        this.width = width;
        this.height = height;
        this.frameRate = frameRate;
        this.listener = listener;
    }

    public synchronized void start() {
        if (worker != null) {
            return;
        }
        worker = new Thread(this::runSession, "autoplay-box-protocol");
        worker.start();
    }

    synchronized void setDisplayParameters(int width, int height, int frameRate) {
        BoxOpenRequest.createPayload(width, height, frameRate, activeBoxVersionCode);
        if (this.width == width && this.height == height && this.frameRate == frameRate) return;
        Log.i(TAG, "更新投屏参数：" + this.width + "x" + this.height + " @ "
                + this.frameRate + " → " + width + "x" + height + " @ " + frameRate);
        this.width = width;
        this.height = height;
        this.frameRate = frameRate;
        if (protocolReady && !closed) {
            runOnControlExecutor(() -> sendOpen(cryptEnabled, activeBoxVersionCode));
        }
    }

    public void requestKeyFrame() {
        if (!protocolReady || closed) {
            return;
        }
        byte[] payload = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(CARPLAY_REQUEST_KEY_FRAME).array();
        try {
            touchExecutor.execute(() -> {
                try {
                    writeFrame(ProtocolFrame.encode(CMD_CARPLAY, payload, cryptEnabled, nonce));
                } catch (IOException ignored) {
                }
            });
        } catch (java.util.concurrent.RejectedExecutionException ignored) {
        }
    }

    public void setCarLogo(String iconName, String displayName, int brandId,
            boolean showOemLabel, byte[] icon120, byte[] icon180, byte[] icon256) {
        if (iconName == null || displayName == null || isEmpty(icon120) || isEmpty(icon180)
                || isEmpty(icon256)) {
            return;
        }
        selectedCarLogo = new CarLogoSelection(iconName, displayName, brandId, showOemLabel,
                icon120.clone(), icon180.clone(), icon256.clone());
        if (protocolReady && !closed) {
            uploadSelectedCarLogo();
        }
    }

    private static boolean isEmpty(byte[] data) {
        return data == null || data.length == 0;
    }

    public void setAutoConnectEnabled(boolean enabled) {
        autoConnectEnabled = enabled;
        if (enabled) {
            maybeAutoConnect();
        }
    }

    /** -1 leaves day/night to the phone, 0 forces day, 1 forces night. */
    public void setNightMode(int setting) {
        nightModeSetting = setting;
        if (protocolReady && !closed) {
            sendNightMode();
        }
    }

    /** 0 car microphone, 1 phone microphone, 2 box microphone. */
    public void setMicSource(int source) {
        micSourceSetting = source;
        if (protocolReady && !closed) {
            sendMicSource();
        }
    }

    private void applyRuntimeConfig() {
        sendMicSource();
        sendNightMode();
        if (gpsEnabled) sendGpsCapability();
        sendBoxSettings();
        // 握手完成后上报固定的虚拟副屏参数
        flushNaviScreenInfo();
    }

    boolean carPlayConnected() {
        return isProtocolReady() && phonePlugged && phoneType == 3
                && (phoneWorking || phonePhase == -1);
    }

    /** 只请求打开 CarPlay 正在播放页，保留当前播放器和播放/暂停状态。 */
    void requestNowPlaying() {
        requestCarPlayPage(CARPLAY_LAUNCH_NOW_PLAYING);
    }

    /** 只打开电话 App，不拨号、不接听。 */
    void requestPhonePage() {
        requestCarPlayPage(CARPLAY_LAUNCH_PHONE);
    }

    private void requestCarPlayPage(int command) {
        PhoneControls current = phoneControls;
        if (!carPlayConnected()) return;
        runOnControlExecutor(() -> {
            if (current != phoneControls || !carPlayConnected()) return;
            writeCarPlayCommand(command);
            Log.i(TAG, "桌面卡片已请求 CarPlay 页面（CMD 8 / " + command + "）");
        });
    }

    boolean hasVideoFocusRequest(boolean requested) {
        return isProtocolReady() && phonePlugged && phoneType == 3
                && phoneControls.videoFocus == (requested ? 500 : 501);
    }

    // 老固件可能省略 CMD 3 的工作阶段。此时等第一帧到达，不能仅凭接入包发送。
    private boolean canSyncVolume(PhoneControls current) {
        return current == phoneControls && carPlayConnected() && (isPhoneWorking() || current.receivedVideo);
    }

    // 只在 CarPlay 出图后单独校时。开机时车机可能还没有可信的时间，系统校时后再同步。
    void syncClock() {
        PhoneControls current = phoneControls;
        if (!current.receivedVideo || !carPlayConnected()) return;
        runOnControlExecutor(() -> {
            if (current != phoneControls || !carPlayConnected()) return;
            long now = System.currentTimeMillis();
            long offset = now - SystemClock.elapsedRealtime();
            if (current.clockOffsetMillis != Long.MIN_VALUE
                    && Math.abs(offset - current.clockOffsetMillis) < 2000L) return;
            long seconds = TimeUnit.MILLISECONDS.toSeconds(now);
            if (seconds < 1577836800L || seconds > Integer.MAX_VALUE) {
                publishDiagnostic("车机时间超出盒子支持的范围，暂不校时");
                return;
            }
            // 原厂 syncTime 使用 Unix 秒，不叠加车机时区。
            byte[] data = ("{\"syncTime\":" + seconds + "}").getBytes(java.nio.charset.StandardCharsets.UTF_8);
            writeFrame(ProtocolFrame.encode(25, data, cryptEnabled, nonce));
            current.clockOffsetMillis = offset;
            publishDiagnostic("CMD 25 校时已写入 USB，syncTime=" + seconds);
        });
    }

    // 这里的 CMD 25 不参与握手、仪表配置或其重试计时。
    void syncBoxVolumes(EnumMap<BoxVolume, Float> levels) {
        PhoneControls current = phoneControls;
        if (!canSyncVolume(current)) return;
        EnumMap<BoxVolume, Float> changes = new EnumMap<>(levels);
        runOnControlExecutor(() -> {
            if (!canSyncVolume(current)) return;
            EnumMap<BoxVolume, Float> sent = current.sentVolumes;
            sent.keySet().retainAll(changes.keySet());
            for (BoxVolume channel : sent.keySet()) {
                if (sent.get(channel).equals(changes.get(channel))) changes.remove(channel);
            }
            if (changes.isEmpty()) return;
            writeFrame(ProtocolFrame.encode(25, BoxVolume.payload(changes), cryptEnabled, nonce));
            sent.putAll(changes);
            publishDiagnostic("CMD 25 独立音量已写入 USB（0～1）" + changes);
        });
    }

    void setGpsEnabled(boolean enabled) {
        if (gpsEnabled == enabled) return;
        gpsEnabled = enabled;
        if (!enabled) stopGpsReport();
        if (isProtocolReady()) sendGpsCapability();
    }

    private void sendGpsCapability() {
        runOnControlExecutor(() -> {
            BoxSetting setting = BoxSetting.gpsCapability(gpsEnabled);
            writeFrame(ProtocolFrame.encode(setting.command, setting.payload(), cryptEnabled, nonce));
        });
    }

    void stopGpsReport() {
        gpsEpoch = new Object();
        if (!isProtocolReady()) return;
        runOnControlExecutor(() -> {
            if (gpsReporting) {
                gpsReporting = false;
                writeCarPlayCommand(STOP_GNSS_REPORT);
            }
        });
    }

    /** 最多排队一个定位点。获得 USB 写锁后再核对时效、开关和手机会话。 */
    void sendGps(byte[] payload, long fixMs, Runnable written) {
        if (!gpsEnabled || !carPlayConnected() || !gpsQueued.compareAndSet(false, true)) return;
        Object epoch = gpsEpoch;
        try {
            controlExecutor.execute(() -> {
                try {
                    synchronized (this) {
                        if (!gpsEnabled || epoch != gpsEpoch || !carPlayConnected()
                                || !GpsNmea.fresh(fixMs, SystemClock.elapsedRealtime())) return;
                        if (!gpsReporting) {
                            writeCarPlayCommand(START_GNSS_REPORT);
                            gpsReporting = true;
                        }
                        if (!gpsEnabled || epoch != gpsEpoch || !carPlayConnected()
                                || !GpsNmea.fresh(fixMs, SystemClock.elapsedRealtime())) return;
                        writeFrame(ProtocolFrame.encode(CMD_GNSS_DATA, payload, cryptEnabled, nonce));
                    }
                    written.run();
                } catch (IOException failure) {
                    if (!closed) publishDiagnostic("车机 GPS 写入失败，等待下一次定位");
                } finally {
                    gpsQueued.set(false);
                }
            });
        } catch (RejectedExecutionException ignored) {
            gpsQueued.set(false);
        }
    }

    void setBoxSettings(List<BoxSetting> settings) {
        boxSettings = Collections.unmodifiableList(new ArrayList<>(settings));
        if (protocolReady && !closed) {
            sendBoxSettings();
        }
    }

    private void sendBoxSettings() {
        List<BoxSetting> settings = boxSettings;
        runOnControlExecutor(() -> {
            for (BoxSetting setting : settings) {
                try {
                    writeFrame(ProtocolFrame.encode(setting.command, setting.payload(), cryptEnabled, nonce));
                } catch (IOException exception) {
                    if (setting.command == 25) {
                        // 盒子在写 /etc 或重启 CarPlay 服务时会短暂拒收，交给退避重试
                        scheduleDashboardConfigRetry();
                    }
                    if (setting.command == 25 && listener != null) {
                        listener.onNavigationData("CMD 25 配置写入失败："
                                + new String(setting.payload(), java.nio.charset.StandardCharsets.UTF_8)
                                + "\n" + exception.getMessage());
                    }
                    throw exception;
                }
                if (setting.command == 25) {
                    lastDashboardConfigSentAt = SystemClock.elapsedRealtime();
                }
                if (setting.command == 25 && listener != null) {
                    listener.onNavigationData("CMD 25 配置已写入 USB："
                            + new String(setting.payload(), java.nio.charset.StandardCharsets.UTF_8)
                            + "\n仅确认本地写入完成，不代表盒子确认；等待 CMD 42 / 200 导航 JSON。");
                }
            }
        });
    }

    void setAutoPlayMusic(boolean enabled) {
        autoPlayMusic = enabled;
    }

    boolean sendMediaCommand(int command) {
        int state;
        IncomingCall target;
        synchronized (callLock) {
            state = callState;
            target = incomingCall;
        }
        int[] commands = steeringCommands(command, state);
        if (!protocolReady || !phonePlugged || closed) {
            android.util.Log.w("AutoPlayKeys", "command_rejected button="
                    + SettingsScreens.steeringActionName(command) + " phoneConnected=" + phonePlugged
                    + " protocolReady=" + protocolReady + " closed=" + closed);
            return false;
        }
        android.util.Log.i("AutoPlayKeys", "command_queued button="
                + SettingsScreens.steeringActionName(command) + " callState=" + state
                + " wireCommands=" + java.util.Arrays.toString(commands));
        Log.i("AutoPlayKeys", "方控动作=" + command + "，电话状态=" + state
                + "，排队命令=" + java.util.Arrays.toString(commands));
        for (int value : commands) {
            if (value == 301) sendSteeringHangup(target);
            else sendCarPlayCommand(value);
        }
        return true;
    }

    private void sendSteeringHangup(IncomingCall target) {
        runOnControlExecutor(() -> {
            synchronized (this) {
                // 等到 USB 写锁可用后再检查，避免排队期间已换成下一通来电。
                if (closed || !protocolReady || !phonePlugged || callState == 0 || target != incomingCall) return;
                writeCarPlayCommand(301);
            }
            // 响铃时方控拒接成功即收起。接通后等盒子上报通话结束，避免提前隐藏挂断按钮。
            synchronized (callLock) {
                if (target == null || target != incomingCall || callState != 2) return;
                target.steeringRejectWritten = true;
                if (listener != null) listener.onIncomingCallChanged(target);
            }
        });
    }

    // Local action IDs never go on the wire. Audio controls 14/4/5 report incoming/active/ended calls.
    static int[] steeringCommands(int action, int callState) {
        if (action == 10004) return callState != 0 ? new int[]{301} : new int[]{205};
        if (action == 10005) return callState != 0 ? new int[]{300} : new int[]{204};
        if (action == 10001) return callState != 0 ? new int[]{300} : new int[]{205};
        if (action == 10002) return callState != 0 ? new int[]{301} : new int[]{204};
        if (action == 10003) return new int[]{5, 6};
        if (action == 106 || action >= 200 && action <= 205) return new int[]{action};
        throw new IllegalArgumentException("Invalid media command: " + action);
    }

    // 按顺序派发盒子的状态变化和方控写入结果，避免持有此锁进行 USB 读写。
    private final Object callLock = new Object();
    private volatile int callState;
    private volatile IncomingCall incomingCall;
    private static final long RING_STALE_MS = 90_000L;
    private String lastEndedCallId = "";

    // CMD 11 只表明电话是否占用，不能据此推断来电方向、接听或允许方控挂断。
    private enum PhoneMode { UNKNOWN, IDLE, IN_USE, ENDED }
    private PhoneMode phoneMode = PhoneMode.UNKNOWN;

    enum SiriState {
        UNKNOWN("未上报"), IDLE("空闲"), SPEAKING("正在播报"), RECOGNIZING("正在聆听");

        final String label;
        SiriState(String label) { this.label = label; }
    }
    private SiriState siriState = SiriState.UNKNOWN;
    private volatile SiriAudioSession siriAudio;

    // Keep one identity from ringing through hang-up. Never apply a delayed action to another call.
    final class IncomingCall {
        private volatile boolean muted;
        private boolean steeringRejectWritten;
        private String callId = "";
        private long lastRingAt = SystemClock.elapsedRealtime();

        private boolean matches(int state) {
            synchronized (callLock) {
                return this == incomingCall && callState == state && phonePlugged && !closed
                        && (state != 2 || !steeringRejectWritten);
            }
        }

        boolean ringing() { return matches(2); }
        boolean connected() { return matches(1); }

        boolean respond(boolean answer) {
            return sendIfCurrent(2, answer ? 300 : 301);
        }

        boolean hangUp() {
            return sendIfCurrent(1, 301);
        }

        private boolean sendIfCurrent(int expectedState, int command) {
            if (!protocolReady || !matches(expectedState)) return false;
            runOnControlExecutor(() -> {
                // A reject queued during ringing must not hang up a call answered elsewhere.
                synchronized (BoxProtocolSession.this) {
                    if (protocolReady && matches(expectedState)) writeCarPlayCommand(command);
                }
            });
            return true;
        }

        void setMuted(boolean value) { muted = value; }
        boolean isMuted() { return muted; }
    }

    private void setCallState(int state) {
        synchronized (callLock) {
            if (state == 2 && callState == 2 && incomingCall != null) {
                incomingCall.lastRingAt = SystemClock.elapsedRealtime();
            }
            if (callState == state && state != 0) return;
            // 明确结束后，其他字段变化带来的重复 phoneMode=1 不应恢复上一通电话。
            if (state == 0 && phoneMode == PhoneMode.IN_USE) phoneMode = PhoneMode.ENDED;
            if (state == 0 && phoneMode == PhoneMode.UNKNOWN) phoneMode = PhoneMode.IDLE;
            if (state != 0 && phoneMode == PhoneMode.ENDED) phoneMode = PhoneMode.UNKNOWN;
            updateCallLocked(state);
        }
    }

    private void updateCallLocked(int state) {
        if (state != 0 && siriAudio != null) {
            siriAudio = null;
            siriState = SiriState.IDLE;
        }
        callState = state;
        if (state == 0) {
            if (incomingCall != null && !incomingCall.callId.isEmpty()) {
                lastEndedCallId = incomingCall.callId;
            }
            incomingCall = null;
        }
        if (state == 2 && phoneType == 3 && phonePlugged) incomingCall = new IncomingCall();
        if (listener != null) listener.onIncomingCallChanged(incomingCall);
    }

    boolean hasActiveCall() {
        synchronized (callLock) {
            return !closed && phonePlugged && (callState != 0 || phoneMode == PhoneMode.IN_USE);
        }
    }

    private void resetPhoneActivity() {
        phoneControls = new PhoneControls();
        boxStatusMonitor.resetPhone();
        synchronized (callLock) {
            phoneMode = PhoneMode.UNKNOWN;
            siriState = SiriState.UNKNOWN;
            siriAudio = null;
            updateCallLocked(0);
            lastEndedCallId = "";
        }
    }

    // 对方在响铃时取消来电，盒子可能只发 CMD 42/100 的 {"CallStatus":0}，
    // 没有音频结束指令。姓名、号码和 CallID 均不写入日志。
    private void handleCallInfo(org.json.JSONObject data) {
        String status = data.optString("CallStatus", "").trim();
        String id = data.isNull("CallID") ? "" : data.optString("CallID").trim();
        synchronized (callLock) {
            IncomingCall current = incomingCall;
            if (!id.isEmpty() && (id.equals(lastEndedCallId)
                    || (current != null && !current.callId.isEmpty() && !id.equals(current.callId)))) {
                return;
            }
            // 不能用 optInt 的默认 0；盒子还可能只发联系人增量。
            if ("0".equals(status)) {
                if (callState != 0 || phoneMode == PhoneMode.IN_USE) {
                    noteCallEvent("CMD 42/100 CallStatus=0，通话结束");
                }
                if (!id.isEmpty()) lastEndedCallId = id;
                setCallState(0);
                return;
            }
            if (current != null && !"2".equals(data.optString("CallDirection"))) {
                if (!id.isEmpty()) current.callId = id;
                if ("2".equals(status) || "3".equals(status)) {
                    current.lastRingAt = SystemClock.elapsedRealtime();
                } else if ("4".equals(status) && callState == 2) {
                    // 已接听，沿用响铃时的弹窗和按键身份。
                    setCallState(1);
                    noteCallEvent("CMD 42/100 CallStatus=4，通话已接通");
                }
            }
            String name = data.isNull("CallName") ? "" : data.optString("CallName").trim();
            String number = data.isNull("CallNumber") ? "" : data.optString("CallNumber").trim();
            if (listener != null && (!name.isEmpty() || !number.isEmpty())) listener.onCallerInfo(name, number);
        }
    }

    private void expireStaleRing() {
        synchronized (callLock) {
            if (callState != 2 || incomingCall == null
                    || SystemClock.elapsedRealtime() - incomingCall.lastRingAt < RING_STALE_MS) return;
            // 仅清除长期无更新的响铃，绝不向手机发送拒接或挂断指令。
            setCallState(0);
            noteCallEvent("来电响铃超过 90 秒无更新，已清除本地响铃");
        }
    }

    private void noteCallEvent(String event) {
        Log.i("AutoPlayCall", event);
        if (listener != null) listener.onBoxStatus(event);
    }

    private void handleCarPlayMode(byte[] payload) {
        BoxStatusMonitor.Mode mode = BoxStatusMonitor.Mode.parse(payload);
        String event = boxStatusMonitor.observeMode(mode, payload.length);
        if (event != null && listener != null) listener.onBoxStatus(event);
        if (mode == null || !isProtocolReady() || !phonePlugged || phoneType != 3) return;

        // 导航和电话、Siri 可同时变化。0 和未定义值都不构成状态切换。
        if ((mode.navigation == 1 || mode.navigation == -1)
                && phoneControls.navigation != mode.navigation) {
            phoneControls.navigation = mode.navigation;
            if (listener != null) listener.onNavigationMode(mode.navigation == 1);
        }

        synchronized (callLock) {
            PhoneMode previousPhone = phoneMode;
            SiriState previousSiri = siriState;
            // 0 表示未提供，未知取值也保留上一次有效判断。两项可独立变化。
            if (mode.speech == 2) siriState = SiriState.RECOGNIZING;
            else if (mode.speech == 1) siriState = SiriState.SPEAKING;
            else if (mode.speech == -1) siriState = SiriState.IDLE;
            // 盒子明确给出语音阶段时，停止根据播放流推断。
            if (mode.speech == 2 || mode.speech == 1 || mode.speech == -1) siriAudio = null;

            if (mode.phone == 1 && phoneMode != PhoneMode.ENDED) {
                phoneMode = PhoneMode.IN_USE;
                if (siriAudio != null) {
                    siriAudio = null;
                    siriState = SiriState.IDLE;
                }
            } else if (mode.phone == -1) {
                phoneMode = PhoneMode.IDLE;
                // 只有本次电话已被模式报文确认，才在缺少 CMD 7/5 时补做本地结束。
                if (previousPhone == PhoneMode.IN_USE && callState != 0) {
                    updateCallLocked(0);
                    if (listener != null) listener.onBoxStatus("CMD 11  电话由占用转为空闲，已清除本地通话状态");
                    return;
                }
            }
            if (listener != null && (previousPhone != phoneMode || previousSiri != siriState)) {
                listener.onCarPlayActivityChanged();
            }
        }
    }

    // 有些固件完全不发 CMD 11。只有收到专用的 Siri 开始信号才跟踪播放流。
    private void handleSiriControl(int control, int decodeType, int audioType) {
        if (!isProtocolReady() || !phonePlugged || phoneType != 3) return;
        synchronized (callLock) {
            if (control == 8) {
                if (!SiriAudioSession.isVoice(decodeType, audioType) || callState != 0
                        || phoneMode == PhoneMode.IN_USE || siriState == SiriState.RECOGNIZING
                        || siriState == SiriState.SPEAKING) return;
                siriAudio = new SiriAudioSession(decodeType, SystemClock.elapsedRealtime());
                setAudioSiriLocked(SiriState.RECOGNIZING, "CMD 7/8");
            } else if (siriAudio != null && (control == 9
                    || (control == 2 && siriAudio.matches(decodeType, audioType)))) {
                // 音乐流也会在 Siri 启动后立刻停止，不能把它的 7/2 当成语音结束。
                setAudioSiriLocked(SiriState.IDLE, "CMD 7/" + control);
            }
        }
    }

    private void observeSiriPlayback(AudioFrame frame) {
        synchronized (callLock) {
            if (siriAudio != null && siriAudio.beginsSpeaking(frame, SystemClock.elapsedRealtime())) {
                setAudioSiriLocked(SiriState.SPEAKING, "CMD 7 语音播放推断");
            }
        }
    }

    private void expireSiriAudio() {
        if (siriAudio == null) return;
        synchronized (callLock) {
            if (siriAudio != null && siriAudio.expired(SystemClock.elapsedRealtime())) {
                setAudioSiriLocked(SiriState.IDLE, "语音流超时");
            }
        }
    }

    private void setAudioSiriLocked(SiriState state, String source) {
        if (state == SiriState.IDLE && siriAudio != null) {
            Log.i(TAG, siriAudio.detectionSummary());
            siriAudio = null;
        }
        siriState = state;
        String event = source + "  Siri " + state.label;
        Log.i(TAG, event);
        if (listener != null) {
            listener.onBoxStatus(event);
            listener.onCarPlayActivityChanged();
        }
    }

    private String callLabel() {
        if (callState == 2) return "来电响铃";
        if (callState == 1) return "通话中";
        return phoneMode == PhoneMode.IN_USE ? "电话使用中" : "";
    }

    String carPlayActivityLabel() {
        synchronized (callLock) {
            if (!isProtocolReady() || !phonePlugged || phoneType != 3) return "";
            String call = callLabel();
            if (!call.isEmpty()) return call;
            return siriState == SiriState.RECOGNIZING || siriState == SiriState.SPEAKING
                    ? "Siri " + siriState.label : "";
        }
    }

    String callStatusLabel() {
        synchronized (callLock) {
            String call = callLabel();
            if (!call.isEmpty()) return call;
            return phoneMode == PhoneMode.UNKNOWN ? "未上报" : "空闲";
        }
    }

    String siriStatusLabel() {
        synchronized (callLock) {
            return siriState.label;
        }
    }

    String carPlayActivityDiagnostics() {
        synchronized (callLock) {
            if (!isProtocolReady() || !phonePlugged || phoneType != 3) return "";
            int navigation = phoneControls.navigation;
            return "\nCarPlay 通话：" + callStatusLabel() + "\nSiri：" + siriState.label
                    + "\n导航模式（CMD 11）：" + (navigation == 1 ? "导航中" : navigation == -1 ? "空闲" : "未上报");
        }
    }

    private void sendMicSource() {
        int source = micSourceSetting;
        sendCarPlayCommand(source == 1 ? 15 : source == 2 ? 21 : 7);
    }

    private void sendNightMode() {
        int night = nightModeSetting;
        if (night < 0) {
            return;
        }
        // 夜间模式开=16 / 关=17，落 logcat 便于验证「大灯联动」整条链路
        Log.i(TAG, "下发夜间模式=" + night + "（cmd 8 / " + (night == 1 ? 16 : 17) + "）");
        sendCarPlayCommand(night == 1 ? 16 : 17);
        byte[] flag = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(night).array();
        runOnControlExecutor(() -> uploadFile("/tmp/night_mode\0", flag));
    }

    private void sendCarPlayCommand(int value) {
        runOnControlExecutor(() -> writeCarPlayCommand(value));
    }

    private void writeCarPlayCommand(int value) throws IOException {
        byte[] payload = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(value).array();
        writeFrame(ProtocolFrame.encode(CMD_CARPLAY, payload, cryptEnabled, nonce));
        if (value == 300 || value == 301) {
            Log.i("AutoPlayKeys", "已写入 USB：CMD 8 / " + value
                    + "（不代表手机已执行）");
        }
    }

    private interface IoTask {
        void run() throws IOException;
    }

    private void runOnControlExecutor(IoTask task) {
        try {
            controlExecutor.execute(() -> {
                try {
                    task.run();
                } catch (IOException exception) {
                    if (!closed) {
                        if (listener != null) listener.onError("设置或控制命令发送失败", exception);
                        publishDiagnostic("设置或控制命令发送失败：" + exception.getMessage());
                    }
                }
            });
        } catch (java.util.concurrent.RejectedExecutionException exception) {
            if (!closed) {
                publishDiagnostic("设置或控制命令队列已停止");
            }
        }
    }

    private void publishLinkState() {
        if (!phonePlugged) {
            autoPlaySent = false;
        } else if (phoneWorking && autoPlayMusic && !autoPlaySent) {
            autoPlaySent = true;
            sendMediaCommand(201);
        }
        if (listener != null) {
            listener.onLinkState(phonePlugged, bluetoothConnected, wifiConnected);
        }
    }

    private void runSession() {
        java.util.concurrent.ScheduledExecutorService openTimer = java.util.concurrent.Executors.newSingleThreadScheduledExecutor();
        try {
            nonce = nextNonce();
            String boxSoftwareVersion = "";
            openTimer.scheduleWithFixedDelay(() -> {
                if (closed || openReplyReceived) return;
                // Android USB 读取可能一直阻塞，超时由独立的握手定时器处理。
                long deadline = earlyCryptDeadline;
                if (deadline != 0 && SystemClock.elapsedRealtime() >= deadline && !cryptEnabled) {
                    publishDiagnostic("等待 CMD 240 超时，重新建立 USB 会话");
                    close();
                    if (listener != null) listener.onSessionEnded();
                    return;
                }
                try {
                    sendOpenSequence(false);
                } catch (IOException ex) {
                    if (!closed) publishDiagnostic("USB 握手发送失败：" + ex.getMessage());
                }
            }, 0, OPEN_RETRY_INTERVAL_MS, java.util.concurrent.TimeUnit.MILLISECONDS);
            while (!closed) {
                Packet packet;
                try {
                    packet = readPacket();
                    if (packet == null) continue;
                } catch (SocketTimeoutException timeout) {
                    continue;
                }
                if (packet.command == CMD_ENABLE_CRYPT) {
                    cryptEnabled = true;
                    if (earlyCryptFrames > 0) {
                        publishDiagnostic("CMD 240 已确认，握手期间跳过加密帧 " + earlyCryptFrames + " 个");
                        earlyCryptFrames = 0;
                        earlyCryptDeadline = 0;
                    }
                    publishDiagnostic("收到 CMD 240，USB 加密已启用");
                } else if (packet.command == CMD_OPEN) {
                    if (packet.payload.length == 0) {
                        sendOpenSequence(true);
                        continue;
                    }
                    if (packet.payload.length != BoxOpenRequest.PAYLOAD_SIZE) {
                        publish("收到长度异常的 CMD_OPEN 响应：" + packet.payload.length + " 字节");
                        continue;
                    }
                    ByteBuffer open = ByteBuffer.wrap(packet.payload).order(ByteOrder.LITTLE_ENDIAN);
                    int boxWidth = open.getInt(0);
                    int boxHeight = open.getInt(4);
                    int frameRate = open.getInt(8);
                    int boxVersion = open.getInt(20);
                    if (boxWidth <= 0 || boxWidth > 4000 || boxHeight <= 0 || boxHeight > 4000
                            || frameRate <= 0 || frameRate > 60) {
                        publish("车机盒返回的显示参数无效");
                        continue;
                    }
                    if (!cryptEnabled && earlyCryptFrames > 0) continue;
                    if (boxVersion == 0 || (!cryptEnabled && boxSoftwareVersion.compareTo("2024.07.08.0000") > 0)) {
                        publish("盒子未通过 OPEN 版本或加密检查");
                        return;
                    }
                    if (protocolReady) continue;
                    openReplyReceived = true;
                    activeBoxVersionCode = boxVersion;
                    protocolReadyAt = SystemClock.elapsedRealtime();
                    protocolReady = true;
                    startHeartbeat();
                    applyRuntimeConfig();
                    uploadSelectedCarLogo();
                    maybeAutoConnect();
                    requestBluetoothOnlineList();
                    if (listener != null) listener.onProtocolReady();
                    publish("USB 握手完成，等待手机连接");
                } else if (packet.command == 204 && packet.payload.length >= 18) {
                    boxSoftwareVersion = new String(
                            packet.payload, 0, 18, java.nio.charset.StandardCharsets.ISO_8859_1).trim();
                    Log.i(TAG, "CMD 204 盒子软件版本=" + boxSoftwareVersion);
                    publish("车机盒软件版本：" + boxSoftwareVersion);
                    if (listener != null) {
                        listener.onBoxVersion(boxSoftwareVersion);
                    }
                    firmwareReported = !boxSoftwareVersion.trim().isEmpty();
                    maybeAutoConnect();
                } else if (packet.command == CMD_PLUG) {
                    handlePhonePlug(packet.payload);
                } else if (packet.command == CMD_PHASE) {
                    handlePhonePhase(packet.payload);
                } else if (packet.command == CMD_PLUG_OUT) {
                    int reason = packet.payload.length == 4
                            ? ByteBuffer.wrap(packet.payload).order(ByteOrder.LITTLE_ENDIAN).getInt() : -1;
                    if (reason == 1) {
                        autoConnectSuppressedUntil = SystemClock.elapsedRealtime() + MANUAL_DISCONNECT_COOLDOWN_MS;
                    }
                    publishDiagnostic("CMD_PLUG_OUT：盒子报告手机断开，原因码=" + reason
                            + "，负载长度=" + packet.payload.length + "，上一阶段=" + phonePhase
                            + "，Wi-Fi=" + wifiConnected + "，断开前传输状态="
                            + boxStatusMonitor.wifiSummary(SystemClock.elapsedRealtime()));
                    earlyBluetoothDropAt = -1;
                    phoneWorking = false;
                    phonePhase = -1;
                    phoneName = "";
                    nextBluetoothOnlineQueryAt = 0;
                    clearPhoneDiscovery();
                    publishPhoneStatus("手机已断开");
                    if (listener != null) listener.onPhoneDisconnected();
                    autoConnectRequested = false;
                    autoConnectRetryAt = 0;
                    phonePlugged = false;
                    if (gpsEnabled) stopGpsReport();
                    resetPhoneActivity();
                    wifiConnected = false;
                    // 新会话必须重新下发仪表配置，不能沿用上一轮的「已发送」标记
                    resetDashboardConfigState();
                    publishLinkState();
                    // 手机主动或意外断开后立即进入盒子的等待手机状态；
                    // 手动断开仍由 autoConnectSuppressedUntil 窗口压制回连。
                    maybeAutoConnect();
                } else if (packet.command == 13 || packet.command == 14) {
                    try {
                        String name = BoxName.decode(packet.payload);
                        if (listener != null) listener.onBoxName(packet.command == 13, name);
                    } catch (IOException exception) {
                        if (listener != null) listener.onError("读取盒子"
                                + (packet.command == 13 ? "蓝牙" : "Wi-Fi") + "名称失败", exception);
                    }
                } else if (packet.command == 42) {
                    handleDashboardData(packet.payload);
                } else if (packet.command == CMD_CARPLAY) {
                    handleCarPlayStatus(packet.payload);
                } else if (packet.command == CMD_BLUETOOTH_PAIR_LIST) {
                    handleBluetoothPairList(packet.payload);
                } else if (packet.command == CMD_BLUETOOTH_ONLINE_LIST) {
                    handleBluetoothOnlineList(packet.payload);
                } else if (packet.command == CMD_BLUETOOTH_CONNECT_START
                        || packet.command == CMD_BLUETOOTH_CONNECTED) {
                    handleBluetoothPeer(packet.command, packet.payload);
                } else if (packet.command == CMD_BLUETOOTH_DISCONNECT) {
                    clearPhoneDiscovery();
                } else if (packet.command == CMD_UPDATE_PROGRESS) {
                    if (packet.payload.length >= 4) {
                        int percent = ByteBuffer.wrap(packet.payload)
                                .order(ByteOrder.LITTLE_ENDIAN).getInt(0);
                        if (percent >= 0 && percent <= 100 && listener != null) {
                            listener.onFirmwareProgress(percent);
                        }
                    }
                } else if (packet.command == CMD_UPDATE) {
                    if (packet.payload.length >= 4) {
                        int status = ByteBuffer.wrap(packet.payload)
                                .order(ByteOrder.LITTLE_ENDIAN).getInt(0);
                        publish("盒子固件升级状态：" + describeFirmwareStatus(status));
                        if (listener != null) {
                            listener.onFirmwareStatus(status);
                        }
                        if (shouldRebootAfterUpgrade(status)) {
                            scheduleRebootAfterUpgrade();
                        }
                    }
                } else if (packet.command == CMD_BOX_INFO) {
                    handleBoxInfo(packet.payload);
                } else if (packet.command == CMD_VIDEO_FRAME && protocolReady) {
                    boolean hasTimestamp = boxSoftwareVersion != null
                            && boxSoftwareVersion.compareTo("2024.12.13.1130") >= 0;
                    VideoFrame frame = VideoFrame.parse(packet.payload, hasTimestamp);
                    if (listener != null) {
                        if (!phoneControls.receivedVideo && phonePlugged && phoneType == 3) {
                            phoneControls.receivedVideo = true;
                            syncClock();
                            if (phonePhase == -1 && !phoneWorking) listener.onFirstCarPlayFrame();
                        }
                        listener.onVideoFrame(frame);
                    }
                } else if (packet.command == 7 && protocolReady) {
                    handleAudioPacket(packet.payload);
                } else if (packet.command == CMD_CARPLAY_MODE) {
                    handleCarPlayMode(packet.payload);
                }
            }
        } catch (IOException | RuntimeException exception) {
            if (!closed) {
                if (listener != null) listener.onError("协议通信失败", exception);
                publish("协议通信失败：" + exception.getMessage());
            }
        } catch (LinkageError error) {
            if (!closed) {
                if (listener != null) listener.onError("原生加密桥调用失败", error);
                publish("native 加密桥调用失败：" + error.getClass().getSimpleName());
            }
        } finally {
            openTimer.shutdownNow();
            if (!closed && listener != null) {
                listener.onSessionEnded();
            }
        }
    }

    private static byte[] leInt(int value) {
        return ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(value).array();
    }

    static boolean shouldSendOpen(boolean boxRequest, boolean replied, long last, long now) {
        // 定时器可能在等待写锁时已收到确认。盒子仍可主动要求重新初始化。
        if (boxRequest) return true;
        return !replied && (last < 0 || now - last >= OPEN_RETRY_INTERVAL_MS);
    }

    private synchronized void sendOpenSequence(boolean boxRequest) throws IOException {
        if (closed) return;
        long now = SystemClock.elapsedRealtime();
        String source = boxRequest ? "盒子空 OPEN" : "握手定时器";
        if (!shouldSendOpen(boxRequest, openReplyReceived, lastOpenSequenceAt, now)) {
            Log.i(TAG, "跳过重复握手：" + source + "，间隔=" + (now - lastOpenSequenceAt) + "ms");
            return;
        }
        Log.i(TAG, "开始 USB 握手：" + source);

        byte[] pid = ("{\"pid\":" + android.os.Process.myPid() + "}").getBytes(java.nio.charset.StandardCharsets.UTF_8);
        writeFrame(ProtocolFrame.encode(160, pid, cryptEnabled, nonce));
        writeFrame(ProtocolFrame.encode(CMD_ENABLE_CRYPT, leInt(nonce), cryptEnabled, nonce));
        uploadFile("/tmp/screen_dpi\0", leInt(screenDpi));
        uploadFile("/etc/android_work_mode\0", leInt(1));
        sendOpen(cryptEnabled, activeBoxVersionCode);
        lastOpenSequenceAt = now;
    }

    private synchronized void sendOpen(boolean encrypt, int boxVersionCode) throws IOException {
        byte[] payload = BoxOpenRequest.createPayload(width, height, frameRate, boxVersionCode);
        byte[] frame = ProtocolFrame.encode(CMD_OPEN, payload, encrypt, nonce);
        writeFrame(frame);
        Log.i(TAG, "已发送 CMD_OPEN：" + width + "x" + height + " @ " + frameRate + " fps");
    }

    private void uploadSelectedCarLogo() {
        CarLogoSelection logo = selectedCarLogo;
        if (logo == null || closed || !protocolReady) {
            return;
        }
        Thread uploadThread = new Thread(() -> {
            try {
                writeFrame(ProtocolFrame.encode(CMD_SET_CAR_BRAND,
                        createCarBrandPayload(logo.brandId), cryptEnabled, nonce));
                uploadFile("/etc/icon_120x120.png\0", logo.icon120);
                uploadFile("/etc/icon_180x180.png\0", logo.icon180);
                uploadFile("/etc/icon_256x256.png\0", logo.icon256);
                writeFrame(ProtocolFrame.encode(CMD_SET_CAR_LOGO_TYPE,
                        ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(1).array(),
                        cryptEnabled, nonce));
                String label = logo.showOemLabel ? "oemIconLabel = " + logo.displayName + "\n" : "";
                String config = "oemIconVisible = 1\n" + label
                        + "name = AutoPlay Replacement\n"
                        + "model = Magic-Car-Link-1.00\n"
                        + "oemIconPath = /etc/oem_icon.png\n";
                uploadFile("/etc/airplay.conf\0", config.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                publish("CarPlay 汽车图标已同步到车机盒：" + logo.displayName);
            } catch (IOException exception) {
                publishDiagnostic("CarPlay 汽车图标同步失败：" + exception.getMessage());
            }
        }, "autoplay-car-logo-upload");
        uploadThread.setDaemon(true);
        uploadThread.start();
    }

    private void uploadFile(String boxPath, byte[] data) throws IOException {
        byte[] payload = createBoxFilePayload(boxPath, data);
        writeFrame(ProtocolFrame.encode(CMD_UPLOAD_FILE, payload, cryptEnabled, nonce));
    }

    static byte[] createBoxFilePayload(String boxPath, byte[] data) {
        byte[] path = boxPath.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        return ByteBuffer.allocate(8 + path.length + data.length)
                .order(ByteOrder.LITTLE_ENDIAN)
                .putInt(path.length)
                .put(path)
                .putInt(data.length)
                .put(data)
                .array();
    }

    /**
     * 诊断音频流的上下线：只在出现<b>新的</b> {@code (decodeType, audioType)}
     * 组合时打一行 logcat。
     *
     * <p>盒子在导航语音播报期间才会开辟「导航提示音」通道，这条日志用来把
     * {@code CMD 8 / 506 → 507} 的时间窗和音频解码类型对上：
     * 若窗口内只出现 {@code decodeType=5/6/7}（语音类），说明 506/507 是
     * 语音播报开关而非导航起止。
     */
    private void noteAudioStream(int decodeType, int audioType, int payloadLength) {
        int key = (decodeType << 8) | (audioType & 0xFF);
        Long previous = audioStreamsSeen.put(key, SystemClock.elapsedRealtime());
        if (previous != null) return;
        Log.i(TAG, "CMD 7 新音频流 decodeType=" + decodeType + " audioType=" + audioType
                + "（" + (payloadLength - AudioFrame.HEADER_SIZE) + " B PCM）"
                + "；本次会话已见 " + audioStreamsSeen.size() + " 路");
    }

    static String describeFirmwareStatus(int status) {
        switch (status) {
            case 1: return "开始升级";
            case 2: return "升级成功";
            case 3: return "升级失败";
            case 5: return "OTA 开始";
            case 6: return "OTA 成功";
            case 7: return "OTA 失败";
            default: return "未知状态 " + status;
        }
    }

    /**
     * 解析 {@code CMD_BOX_INFO}(25) 上报的 JSON。
     *
     * <p>字段名与原版一致：{@code uuid}、{@code MFD}（厂商）、{@code productType}（型号）、
     * {@code fileName}（固件包名）。{@code fileName} 缺失时按 {@code productType} 推导。
     */
    private void handleBoxInfo(byte[] payload) {
        if (payload == null || payload.length < 4) {
            return;
        }
        try {
            String text = new String(payload, 0, payload.length,
                    java.nio.charset.StandardCharsets.UTF_8);
            int nul = text.indexOf('\0');
            if (nul >= 0) text = text.substring(0, nul);
            org.json.JSONObject json = new org.json.JSONObject(text);
            Log.i(TAG, "CMD_BOX_INFO：" + text);
            if (listener != null) listener.onBoxReport(json);
            if (json.has("MDLinkType")) {
                updatePhoneName(json);
                // 手机链路报告通常单独发送，不能覆盖此前收到的盒子身份。
                if (!json.has("uuid") && !json.has("MFD")
                        && !json.has("productType") && !json.has("fileName")) {
                    return;
                }
            }

            // CMD 25 可能分包上报，缺失的字段沿用本次 USB 会话中同一台盒子的信息。
            String uuid = boxInfoField(json, "uuid", boxUuid);
            boolean sameBox = boxUuid.isEmpty() || boxUuid.equals(uuid);
            String manufacturer = boxInfoField(json, "MFD", sameBox ? boxManufacturer : "");
            String productType = boxInfoField(json, "productType", sameBox ? boxProductType : "");
            String firmwareName = boxInfoField(json, "fileName",
                    sameBox && productType.equals(boxProductType) ? boxFirmwareName : "");
            if (firmwareName.isEmpty()) {
                if ("Auto_Box".equals(productType)) {
                    firmwareName = "Auto_Box_Update.img";
                } else if ("A15HW".equals(productType)) {
                    firmwareName = "A15H_Update.img";
                }
            }

            boxUuid = uuid;
            boxManufacturer = manufacturer;
            boxProductType = productType;
            boxFirmwareName = firmwareName;

            // supportFeatures 决定盒子是否支持 naviScreen（副屏/仪表），
            // 缺了它就不会有 cmd 44 / 42-200，与配置无关，必须留证
            String features = json.optString("supportFeatures", "");
            publish("盒子信息：uuid=" + uuid + "，厂商=" + manufacturer
                    + "，型号=" + productType + "，固件包=" + firmwareName
                    + (features.isEmpty() ? "" : "，特性=" + features));
            if (listener != null) {
                listener.onBoxInfo(uuid, manufacturer, productType, firmwareName);
            }
        } catch (org.json.JSONException exception) {
            Log.w("BoxProtocolSession", "CMD_BOX_INFO 解析失败", exception);
        }
    }

    private static String boxInfoField(org.json.JSONObject report, String name, String previous) {
        String value = report.isNull(name) ? "" : report.optString(name).trim();
        return value.isEmpty() ? previous : value;
    }

    private void updatePhoneName(org.json.JSONObject report) {
        if (!report.has("btName")) return;
        Object value = report.opt("btName");
        String name = value instanceof String
                ? ((String) value).replaceAll("\\p{Cntrl}+", " ").trim() : "";
        if (!name.equals(phoneName)) {
            phoneName = name;
            if (listener != null) listener.onPhoneNameChanged();
        }
    }

    String connectedPhoneName() {
        return phonePlugged ? phoneName : "";
    }

    String connectingPhoneName() {
        String reportedName = phoneName;
        if (!reportedName.isEmpty()) return reportedName;
        PairedDevice target = uniqueDiscoveredPhone();
        return target == null ? "" : target.getName();
    }

    boolean isPhoneWorking() {
        return phonePlugged && phoneWorking;
    }

    boolean isBluetoothPairing() {
        return isProtocolReady() && !phonePlugged && boxStatusMonitor.pairing();
    }

    boolean wifiTransferDegraded() {
        return isProtocolReady() && phonePlugged && boxStatusMonitor.wifiDegraded();
    }

    String wifiTransferLabel() {
        return boxStatusMonitor.transferLabel();
    }

    String wirelessDiagnostics() {
        int phase = phonePhase;
        return (phonePlugged && phase >= 0 ? "\n手机工作阶段：" + phase : "")
                + boxStatusMonitor.wirelessDiagnostics(SystemClock.elapsedRealtime());
    }

    boolean isProtocolReady() {
        return protocolReady && !closed;
    }

    interface FirmwareProgress {
        void sent(int percent);
    }

    /**
     * 和原厂应用一样，两种盒子均使用固定的 USB 暂存路径。文件名只用于本机筛选。
     * 一张镜像是一帧 CMD 153，整个负载共用同一加密流和写锁，避免大数组和心跳插帧。
     */
    synchronized void sendFirmwareImage(LocalFirmware image, FirmwareProgress progress) throws IOException {
        if (!isProtocolReady() || image.target.session != this || image.size <= 0
                || image.size > MAX_FIRMWARE_SIZE) throw new IOException("设备已变化或固件大小异常");
        byte[] path = FIRMWARE_BOX_PATH.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        byte[] prefix = ByteBuffer.allocate(8 + path.length).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(path.length).put(path).putInt(image.size).array();
        int length = prefix.length + image.size;
        boolean encrypt = cryptEnabled;
        byte[] header = ProtocolFrame.streamHeader(CMD_UPLOAD_FILE, length, encrypt);
        InputStream stream = new SequenceInputStream(new ByteArrayInputStream(prefix), image.input);
        if (encrypt) {
            stream = new javax.crypto.CipherInputStream(stream,
                    ProtocolFrame.payloadCipher(javax.crypto.Cipher.ENCRYPT_MODE, nonce));
        }
        try (DataInputStream input = new DataInputStream(stream)) {
            byte[] buffer = new byte[USB_WRITE_CHUNK_SIZE];
            writeSegment(header, 0, header.length);
            int lastPercent = 0;
            for (int offset = 0; offset < length;) {
                if (closed) throw new IOException("传输时盒子已断开");
                int chunk = Math.min(buffer.length, length - offset);
                input.readFully(buffer, 0, chunk);
                writeSegment(buffer, 0, chunk);
                if (closed) throw new IOException("传输时盒子已断开");
                offset += chunk;
                int percent = (int) (100L * offset / length);
                if (percent > lastPercent && percent < 100) progress.sent(percent);
                lastPercent = percent;
            }
        }
    }

    /**
     * 检查某个 {@code CMD_UPDATE} 状态是否属于「升级成功」，需要主动重启盒子。
     *
     * <p>{@code 2} 为普通升级成功，{@code 6} 为 OTA 升级成功。
     */
    static boolean shouldRebootAfterUpgrade(int status) {
        return status == 2 || status == 6;
    }

    /**
     * 构造重启命令帧（{@code CMD_BOX_REBOOT} 206）。
     *
     * <p>与其它命令不同，这一帧必须保持原版的明文形态：原版
     * {@code oO0O00o._oOoOOO()} 在负载长度为 0 时直接返回，既不调用 native 加密，
     * 也不会把 magic 切成 {@code 0x55BB55BB}。这样即使 {@code libnx1} 未加载或
     * 加密状态已失步，重启指令依然能送达。
     */
    static byte[] createRebootFrame() {
        return ProtocolFrame.encodeLegacy(CMD_BOX_REBOOT, new byte[0]);
    }

    /**
     * 立即要求盒子重启。
     *
     * @return 指令是否写入 USB（不代表盒子已经重启）
     */
    public boolean rebootBox() {
        if (closed) {
            return false;
        }
        try {
            writeFrame(createRebootFrame());
            publish(protocolReady
                    ? "已向盒子发送重启指令（CMD 206）"
                    : "已向盒子发送重启指令（CMD 206，协议未就绪时也可发送）");
            return true;
        } catch (IOException exception) {
            // 盒子自行重启时 USB 已断开，写失败属正常情况，不要当成错误弹窗。
            publish("盒子重启指令未送达：" + exception.getMessage()
                    + "（盒子可能已在自行重启）");
            return false;
        }
    }

    /**
     * 构造手动断开命令帧（{@code CMD_MANUAL_DISCONNECT} 15）。
     *
     * <p>零负载命令，必须保持原版的明文形态：既不加密也不切 {@code 0x55BB55BB}。
     */
    static byte[] createManualDisconnectFrame() {
        return ProtocolFrame.encodeLegacy(CMD_MANUAL_DISCONNECT, new byte[0]);
    }

    /**
     * 要求盒子断开当前连接的手机（{@code CMD_MANUAL_DISCONNECT} 15）。
     *
     * <p>下发后会压制自动回连 {@link #MANUAL_DISCONNECT_COOLDOWN_MS} 毫秒：盒子断开手机
     * 后会进入等待阶段并回调 {@link #maybeAutoConnect()}，不压制就会立刻又连回来。
     * 用户点名回连（cmd 17）或盒子重新上报手机工作时会提前解除压制。
     *
     * @return 指令是否写入 USB（不代表手机已经断开）
     */
    public boolean requestManualDisconnect() {
        if (closed) {
            publishDiagnostic("断开手机失败：连接已关闭");
            return false;
        }
        // 先占住抑制窗口：即使这一帧写失败，也要避免随后触发的自动回连
        autoConnectSuppressedUntil = SystemClock.elapsedRealtime() + MANUAL_DISCONNECT_COOLDOWN_MS;
        autoConnectRequested = false;
        try {
            writeFrame(createManualDisconnectFrame());
            publish("已要求盒子断开当前手机（CMD 15），"
                    + (MANUAL_DISCONNECT_COOLDOWN_MS / 1000) + " 秒内不再自动回连");
            return true;
        } catch (IOException exception) {
            publish("断开手机指令未送达：" + exception.getMessage());
            return false;
        }
    }

    /** 设置升级成功后是否主动重启盒子，默认开启。 */
    public void setRebootAfterUpgrade(boolean enabled) {
        rebootAfterUpgrade = enabled;
    }

    /** 升级成功后延时下发重启，避免抢在成功回报之前掐断 USB。 */
    private void scheduleRebootAfterUpgrade() {
        if (!rebootAfterUpgrade || rebootRequested || closed) {
            return;
        }
        rebootRequested = true;
        Thread rebootThread = new Thread(() -> {
            try {
                Thread.sleep(UPGRADE_REBOOT_DELAY_MS);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                return;
            }
            if (!closed) {
                rebootBox();
            }
        }, "autoplay-box-reboot");
        rebootThread.setDaemon(true);
        rebootThread.start();
    }

    static byte[] createCarBrandPayload(int brandId) {
        return ByteBuffer.allocate(8)
                .order(ByteOrder.LITTLE_ENDIAN)
                .putInt(brandId)
                .putInt(0)
                .array();
    }

    private void startHeartbeat() {
        if (heartbeatStarted || closed) {
            return;
        }
        heartbeatStarted = true;
        Thread heartbeatThread = new Thread(() -> {
            int consecutiveFailures = 0;
            while (!closed) {
                try {
                    Thread.sleep(HEARTBEAT_INTERVAL_MS);
                } catch (InterruptedException exception) {
                    Thread.currentThread().interrupt();
                    return;
                }
                if (!closed && protocolReady) {
                    try {
                        writeFrame(ProtocolFrame.encode(170, new byte[0], cryptEnabled, nonce));
                        consecutiveFailures = 0;
                    } catch (IOException exception) {
                        // 单次写超时多是 USB 忙，不能因此判定整个连接失败；
                        // 连续失败才说明链路真的断了，交给上层重连。
                        consecutiveFailures++;
                        publishDiagnostic("盒子心跳发送失败（第 "
                                + consecutiveFailures + " 次）：" + exception.getMessage());
                        if (consecutiveFailures >= MAX_HEARTBEAT_FAILURES) {
                            publish("盒子心跳连续发送失败，正在重新连接");
                            close();
                            // close() 会让读线程静默退出（finally 里不再回调），
                            // 所以这里显式通知上层释放连接并重连。
                            if (listener != null) listener.onSessionEnded();
                            return;
                        }
                    }
                    // 复用心跳节拍做仪表配置自检（写失败重试 / 导航中无数据补发）
                    tickAutoConnect();
                    tickDashboardConfig();
                    queryBluetoothOnlineListIfDue();
                    expireSiriAudio();
                    expireStaleRing();
                    expireBluetoothPairing();
                }
            }
        }, "autoplay-box-heartbeat");
        heartbeatThread.setDaemon(true);
        heartbeatThread.start();
    }

    public void sendMicrophonePcm(int decodeType, byte[] pcmData) throws IOException {
        if (closed || !protocolReady || pcmData == null || pcmData.length == 0) {
            return;
        }
        ByteBuffer payload = ByteBuffer.allocate(12 + pcmData.length).order(ByteOrder.LITTLE_ENDIAN);
        payload.putInt(decodeType);
        payload.putFloat(0.0f);
        payload.putInt(3);
        // Keep the USB audio cadence while muting only this call's car microphone.
        IncomingCall call = incomingCall;
        if (call == null || !call.isMuted()) payload.put(pcmData);
        writeFrame(ProtocolFrame.encode(7, payload.array(), cryptEnabled, nonce));
    }

    public void sendTouchFrame(byte[] touchData) {
        if (closed || !protocolReady || touchData == null || touchData.length == 0
                || touchData.length > TouchFrame.POINT_SIZE * TouchFrame.MAX_POINTERS
                || touchData.length % TouchFrame.POINT_SIZE != 0) {
            return;
        }
        byte[] data = touchData.clone();
        try {
            touchExecutor.execute(() -> {
                if (closed) {
                    return;
                }
                try {
                    writeFrame(ProtocolFrame.encode(23, data, cryptEnabled, nonce));
                } catch (IOException exception) {
                    publishDiagnostic("触控事件发送失败：" + exception.getMessage());
                }
            });
        } catch (java.util.concurrent.RejectedExecutionException ignored) {
        }
    }

    private void handlePhonePlug(byte[] payload) throws IOException {
        if (payload.length != 4 && payload.length != 8) {
            throw new IOException("Invalid CMD_PLUG payload length: " + payload.length);
        }
        ByteBuffer data = ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN);
        phoneType = data.getInt(0);

        phonePlugged = true;
        earlyBluetoothDropAt = -1;
        resetPhoneActivity();
        wifiConnected = payload.length == 8 && data.getInt(4) == 1;
        // 手机类型决定链路（CarPlay / Android Auto / HiCar…），
        // 42/200 导航数据只对 CarPlay 生效，必须能在 adb 侧直接看到
        Log.i(TAG, "CMD 2 手机类型=" + phoneType + "（" + phoneTypeName(phoneType)
                + "），Wi-Fi=" + wifiConnected + "，负载长度=" + payload.length);
        publishLinkState();
        publishPhoneStatus("已检测到 " + phoneTypeName(phoneType)
                + (wifiConnected ? "，Wi-Fi 已连接" : "，等待连接"));
    }

    private void handleAudioPacket(byte[] payload) throws IOException {
        if (payload.length < AudioFrame.HEADER_SIZE) {
            throw new IOException("Incomplete audio packet header");
        }
        ByteBuffer header = ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN);
        int decodeType = header.getInt(0);
        int audioType = header.getInt(8);
        noteAudioStream(decodeType, audioType, payload.length);
        if (payload.length == AudioFrame.HEADER_SIZE + 4) {
            // The original protocol uses a float volume transition, not a control byte.
            return;
        }
        if (payload.length == AudioFrame.HEADER_SIZE + 1) {
            int control = payload[AudioFrame.HEADER_SIZE] & 0xFF;
            if (control == 6 || control == 7) phoneControls.navigationPrompt = control == 6;
            if (control == 2 && audioType == 2) phoneControls.navigationPrompt = false;
            if (control == 14) setCallState(2);
            else if (control == 4) setCallState(1);
            else if (control == 5) setCallState(0);
            else if (control == 8 || control == 9 || control == 2) {
                handleSiriControl(control, decodeType, audioType);
            }
            if (control == 14 || control == 4 || control == 5) {
                if (listener != null) listener.onBoxStatus("CMD 7/" + control
                        + (control == 14 ? "  来电响铃" : control == 4 ? "  通话已接通" : "  通话结束"));
                android.util.Log.i("AutoPlayKeys", "phone_audio_control=" + control
                        + " callState=" + callState);
                Log.i("AutoPlayKeys", "电话音频控制=" + control + "，电话状态=" + callState
                        + "，音频类型=" + audioType + "，解码类型=" + decodeType);
            }
            if (control == 7 && listener != null) {
                listener.onNavigationPromptStopped();
            } else if (control == 2 && listener != null) {
                Log.i(TAG, "CMD 7 音频流停止 decodeType=" + decodeType + " audioType=" + audioType);
                listener.onAudioStreamStopped(decodeType, audioType);
            } else if (control == 3) {
                Log.i(TAG, "CMD 7 麦克风流开始 decodeType=" + decodeType + " audioType=" + audioType);
                microphoneDecodeType = decodeType;
                if (microphoneRequested && listener != null) {
                    listener.onMicrophoneStart(microphoneDecodeType);
                }
            }
            return;
        }
        AudioFrame frame = AudioFrame.parse(payload);
        if (siriAudio != null) observeSiriPlayback(frame);
        if (listener != null) {
            listener.onAudioFrame(frame, playbackChannel(frame));
        }
    }

    // 在接收 PCM 的同一线程确定用途，音频队列消费时电话或 Siri 状态可能已经变了。
    // 导航模式持续整段路线，只有副音频流或明确的播报控制才代表正在播音。
    BoxVolume playbackChannel(AudioFrame frame) {
        int type = frame.getAudioType();
        if (type == 2) return BoxVolume.NAVIGATION;
        if (!phonePlugged || phoneType != 3 || !SiriAudioSession.isVoice(frame.getDecodeType(), type)) {
            return BoxVolume.MEDIA;
        }
        synchronized (callLock) {
            if (callState == 2) return BoxVolume.RING;
            if (callState == 1 || phoneMode == PhoneMode.IN_USE) return BoxVolume.CALL;
            if (siriState == SiriState.SPEAKING || siriState == SiriState.RECOGNIZING) return BoxVolume.SIRI;
        }
        return phoneControls.navigationPrompt ? BoxVolume.NAVIGATION : BoxVolume.MEDIA;
    }

    private void reportWirelessChange(String event) {
        Log.i(TAG, event);
        if (listener != null) {
            listener.onBoxStatus(event);
            listener.onCarPlayActivityChanged();
        }
    }

    private void expireBluetoothPairing() {
        if (boxStatusMonitor.expirePairing(SystemClock.elapsedRealtime())) {
            reportWirelessChange("蓝牙配对提示超时，未收到配对结果");
        }
    }

    private void handlePhonePhase(byte[] payload) throws IOException {
        if (payload.length < 4) {
            throw new IOException("Invalid CMD_PHASE payload length: " + payload.length);
        }
        int phase = ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN).getInt();
        if ((phase == 10 || phase == 1003 || phase == 1004) && payload.length != 4) {
            publishDiagnostic("忽略非标准 CMD 3/" + phase + "，负载长度=" + payload.length);
            return;
        }
        // 传输质量通知不代表手机阶段切换，不能覆盖接入状态或触发链路操作。
        if (phase == 1003 || phase == 1004) {
            String event = boxStatusMonitor.observeWifi(phase, SystemClock.elapsedRealtime());
            if (event != null) reportWirelessChange(event);
            return;
        }
        // 部分固件以 10 上报工作状态。忽略拔出后迟到的通知，避免虚假连接。
        if (phase == 10) {
            if (phonePhase == 10 && isPhoneWorking()) return;
            boolean attached = phonePlugged && isProtocolReady();
            if (listener != null) listener.onBoxStatus("CMD 3/10  手机工作阶段 10"
                    + (attached ? "（已连接并工作）" : "（尚未接入，已忽略）"));
            if (!attached) return;
            // 同一轮可能先后上报 8 和 10。已工作时只记下阶段，不重复执行接入操作。
            if (phoneWorking) {
                phonePhase = phase;
                return;
            }
        }
        boolean connecting = phase == 3 || phase == 4 || phase == 5 || phase == 6
                || phase == 8 || phase == 10 || phase == 11;
        if (connecting || phase == 13 || phase == 1001 || phase == 1002) {
            boxStatusMonitor.finishPairing();
        }
        phonePhase = phase;
        Log.i(TAG, "CMD 3 手机阶段=" + phase);
        if (listener != null && connecting) {
            listener.onPhoneConnectionStarted();
        }
        switch (phase) {
            case 3:
                phoneWorking = true;
                // 手机已经连上，手动断开的抑制窗口不再需要
                autoConnectSuppressedUntil = 0;
                publishPhoneStatus(phoneTypeName(phoneType) + " 工作中");
                resendNaviScreenInfoIfStale();
                break;
            case 4:
                phoneWorking = false;
                noteConnectProgress();
                publishPhoneStatus("等待手机热点");
                break;
            case 5:
                phoneWorking = false;
                noteConnectProgress();
                publishPhoneStatus("等待 AirPlay");
                break;
            case 6:
            case 8:
            case 10:
                phoneWorking = true;
                autoConnectSuppressedUntil = 0;
                publishPhoneStatus(phoneTypeName(phoneType) + " 已连接并工作");
                // 盒子通常在这一阶段才真正建立 CarPlay 会话，此时补一次副屏尺寸
                resendNaviScreenInfoIfStale();
                break;
            case 11:
                noteConnectProgress();
                publishPhoneStatus("手机正在唤醒");
                break;
            case 13:
                phoneWorking = false;
                publishPhoneStatus("手机连接失败");
                retryAutoConnect();
                break;
            case 1001:
                publishPhoneStatus("连接失败：车机蓝牙异常");
                break;
            case 1002:
                publishPhoneStatus("连接失败：车机 Wi-Fi 异常");
                break;
            default:
                publishPhoneStatus("连接阶段：" + phase);
                break;
        }
        publishLinkState();
    }

    private void flushNaviScreenInfo() {
        if (!protocolReady || closed) return;
        runOnControlExecutor(() -> {
            if (writeDashboardSetting(NAVIGATION_SCREEN, "虚拟副屏 800x480")) {
                lastNaviScreenInfoSentAt = SystemClock.elapsedRealtime();
            }
        });
    }

    /**
     * 写入一条 {@code CMD_BOX_SETTINGS}(25) 仪表配置，成功后才更新「已下发」时间戳。
     *
     * <p>AutoKit 原版 {@code O0()} 在写失败时静默丢弃，盒子拿不到 {@code naviScreenInfo}
     * 就永远不下发导航数据；这里改为记下失败并交给 {@link #tickDashboardConfig()}
     * 按指数退避重试。
     *
     * @return 是否已写入 USB（不代表盒子已接受）
     */
    private boolean writeDashboardSetting(BoxSetting setting, String description) {
        try {
            writeFrame(ProtocolFrame.encode(setting.command, setting.payload(), cryptEnabled, nonce));
        } catch (IOException exception) {
            scheduleDashboardConfigRetry();
            publishDiagnostic("下发" + description + "失败，稍后自动重试：" + exception.getMessage());
            if (listener != null) {
                listener.onNavigationData("CMD 25 配置写入失败（将自动重试）：" + description
                        + "\n" + exception.getMessage());
            }
            return false;
        }
        dashboardConfigRetryAt = 0;
        dashboardConfigRetryAttempt = 0;
        lastDashboardConfigSentAt = SystemClock.elapsedRealtime();
        Log.i(TAG, "已下发" + description);
        if (listener != null) {
            listener.onNavigationData("CMD 25 配置已写入 USB：" + description
                    + "\n仅确认本地写入完成，不代表盒子确认；等待 CMD 42 / 200 导航 JSON。");
        }
        return true;
    }

    /** 安排一次退避重试；连续失败时延时间隔翻倍，避免盒子忙的时候刷 USB。 */
    private void scheduleDashboardConfigRetry() {
        int attempt = Math.min(dashboardConfigRetryAttempt + 1, 5);
        dashboardConfigRetryAttempt = attempt;
        long delay = Math.min(
                DASHBOARD_CONFIG_RETRY_BASE_MS << (attempt - 1), DASHBOARD_CONFIG_RETRY_MAX_MS);
        dashboardConfigRetryAt = SystemClock.elapsedRealtime() + delay;
    }

    /**
     * 主动补发仪表配置：{@code DashboardInfo=7} + 当前副屏尺寸。
     *
     * <p>盒子重启 CarPlay 服务、USB 抖动重连后配置会丢，而丢了配置就不会产生
     * {@code CMD 42 / 200} 导航数据（媒体/歌词走 CarPlay NowPlaying，另一路不受影响，
     * 所以现象是「歌词正常、导航为空」）。
     *
     * @param reason 触发原因，写进连接详情便于定位
     */
    private void resendDashboardConfig(String reason) {
        if (closed || !protocolReady) {
            return;
        }
        Log.i(TAG, "补发仪表配置（" + reason + "）");
        publishDiagnostic("补发仪表配置：" + reason);
        runOnControlExecutor(() -> {
            writeDashboardSetting(BoxSetting.dashboardInfo(), "DashboardInfo=7");
            if (writeDashboardSetting(NAVIGATION_SCREEN, "虚拟副屏 800x480")) {
                lastNaviScreenInfoSentAt = SystemClock.elapsedRealtime();
            }
        });
    }

    /**
     * 心跳节拍里的仪表配置重试。
     *
     * <p>只处理「上次写入 USB 失败」，按指数退避重发。
     *
     * <p><b>不要用「没有导航数据」触发补发</b>：实测 {@code CMD 42 / 200} 是事件驱动的，
     * 只在下发数值发生变化时推送（车停住时 85 秒内 {@code NaviRemainDistance} 只走 1 米，
     * 期间一个包都没有）。按「30 秒没有 200」补发会在每个红灯误触发，且实测补发
     * 8 次也救不回缺失的数据 —— 缺失来自 CarPlay 前台 App 不是导航，与配置无关。
     */
    private void tickDashboardConfig() {
        if (closed || !protocolReady) {
            return;
        }
        long retryAt = dashboardConfigRetryAt;
        if (retryAt == 0 || SystemClock.elapsedRealtime() < retryAt) {
            return;
        }
        dashboardConfigRetryAt = 0;
        resendDashboardConfig("上次写入失败，第 " + dashboardConfigRetryAttempt + " 次重试");
    }

    /** 手机断开/会话重置时清掉「已下发」标记，下一轮会话必须重新下发仪表配置。 */
    private void resetDashboardConfigState() {
        lastDashboardConfigSentAt = 0;
        dashboardConfigRetryAt = 0;
        dashboardConfigRetryAttempt = 0;
    }

    /**
     * 手机刚进入工作态时，若副屏尺寸已超过 {@link #NAVI_SCREEN_INFO_REFRESH_MS} 没上报，再发一次。
     *
     * <p>盒子在收到副屏尺寸前不会产生 {@code CMD_DASHBOARD_FRAME}(44)，而
     * 握手完成到手机真正投屏之间盒子可能重启 CarPlay 服务，所以阶段转变时
     * 补报一次比只报一次更可靠；用时间戳限速避免盒子反复上报同阶段时刷帧。
     */
    private void resendNaviScreenInfoIfStale() {
        if (!protocolReady || closed) {
            return;
        }
        if (dashboardConfigRetryAt != 0) {
            // 已经排了退避重试，别再叠加一帧
            return;
        }
        if (SystemClock.elapsedRealtime() - lastNaviScreenInfoSentAt
                < NAVI_SCREEN_INFO_REFRESH_MS) {
            return;
        }
        // 盒子新起一轮 CarPlay 会话时两份配置会一起丢，DashboardInfo 也补一遍
        resendDashboardConfig("手机进入工作态，补发仪表配置");
    }

    /**
     * 记录 {@code CMD 42} 的子类型与内容摘要，供排查「只有歌词没有导航」。
     *
     * <p>导航（200）每次都记；媒体（1）约 0.5 s 一条，
     * 只每 5 秒记一次，避免刷屏。
     */
    private void logDashboardSubtype(int subtype, int length, String data) {
        long now = SystemClock.elapsedRealtime();
        Long last = dashboardSubtypeLogAt.get(subtype);
        boolean key = subtype == 200;
        if (!key && last != null && now - last < 5000L) {
            return;
        }
        dashboardSubtypeLogAt.put(subtype, now);
        // 2/3 = 专辑封面 JPEG，202/203 = 原始数据，内容是二进制，不打印
        boolean binary = subtype == 2 || subtype == 3 || subtype == 202 || subtype == 203;
        String preview = binary ? "<二进制>"
                : data.length() > 300 ? data.substring(0, 300) + "…" : data;
        Log.i("AutoPlayNavigation", "CMD 42 子类型 " + subtype + "，"
                + length + " 字节：" + preview);
    }

    private void handleDashboardData(byte[] payload) {
        if (payload.length < 4) {
            android.util.Log.e("AutoPlayNavigation", "Dashboard packet shorter than subtype header");
            if (listener != null) listener.onNavigationData("数据错误：命令 42 缺少子类型头");
            return;
        }
        int subtype = ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN).getInt();
        if (subtype == 2 || subtype == 3) {
            // 图片可能包含 0 字节。保留原包供后台采样解码，不转换为字符串或写入日志。
            logDashboardSubtype(subtype, payload.length, "");
            if (listener != null) {
                int size = payload.length - 4;
                listener.onAlbumCover(size > 1 && size <= 4 * 1024 * 1024 ? payload : null);
            }
            return;
        }
        // 子类型 1 / 100 / 200 的 JSON 末尾带 \0，先裁掉再解析
        int end = payload.length;
        while (end > 4 && payload[end - 1] == 0) end--;
        if (end <= 4) {
            if (listener != null) {
                listener.onNavigationData("收到 CMD 42 / " + subtype + "，但负载为空");
            }
            return;
        }
        // Caller details can arrive before or after the ring. Keep them out of diagnostic logs.
        if (subtype == 100) {
            if (!phonePlugged || phoneType != 3 || closed || end - 4 > 16384) return;
            try {
                org.json.JSONObject call = new org.json.JSONObject(
                        new String(payload, 4, end - 4, java.nio.charset.StandardCharsets.UTF_8));
                handleCallInfo(call);
            } catch (org.json.JSONException invalid) {
                Log.w(TAG, "无法解析来电信息，继续使用默认来电提示");
            }
            return;
        }
        String data = new String(payload, 4, end - 4, java.nio.charset.StandardCharsets.UTF_8);
        logDashboardSubtype(subtype, payload.length, data);

        if (subtype == 1) {
            // 媒体信息（歌名/歌手/歌词/进度），增量包
            try {
                org.json.JSONObject media = new org.json.JSONObject(data);
                if (listener != null) listener.onMediaUpdate(media);
            } catch (org.json.JSONException exception) {
                android.util.Log.e("AutoPlayNavigation", "Invalid media JSON", exception);
                if (listener != null) {
                    listener.onNavigationData("媒体 JSON 解析失败：" + exception.getMessage()
                            + "\n原始数据：" + data);
                }
            }
            return;
        }
        if (subtype != 200) {
            if (listener != null) listener.onNavigationData("收到 CMD 42 / " + subtype
                    + "，载荷 " + payload.length + " 字节（未使用子类型，不记录内容）");
            return;
        }
        if (end - 4 > 16384) {
            android.util.Log.e("AutoPlayNavigation", "Navigation payload exceeds 16 KiB");
            if (listener != null) listener.onNavigationData("数据错误：导航 JSON 超过 16 KiB，未保存");
            return;
        }
        try {
            org.json.JSONObject navigation = new org.json.JSONObject(data);
            if (listener != null) listener.onNavigationUpdate(navigation);
        } catch (org.json.JSONException exception) {
            android.util.Log.e("AutoPlayNavigation", "Invalid navigation JSON", exception);
            data = "JSON 解析失败：" + exception.getMessage() + "\n原始数据：" + data;
        }
        if (listener != null) listener.onNavigationData("CMD 42 / 200\n" + data);
    }

    private void handleCarPlayStatus(byte[] payload) throws IOException {
        if (payload.length < 4) {
            throw new IOException("Invalid CarPlay command payload length: " + payload.length);
        }
        int subcommand = ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN).getInt();
        String status = boxStatusMonitor.observeControl(subcommand);
        if (status != null && listener != null) listener.onBoxStatus(status);
        if (subcommand == 500 || subcommand == 501) {
            if (isProtocolReady() && phonePlugged && phoneType == 3
                    && phoneControls.videoFocus != subcommand) {
                phoneControls.videoFocus = subcommand;
                if (listener != null) listener.onVideoFocusChanged(subcommand == 500);
            }
            return;
        }
        if (subcommand == 1011) {
            if (!phonePlugged && isProtocolReady() && boxStatusMonitor.startPairing(SystemClock.elapsedRealtime())) {
                reportWirelessChange("CMD 8/1011  开始蓝牙配对");
            }
            return;
        }
        // 未找到、连接失败、蓝牙或 Wi-Fi 链路变化都有各自的后续状态。
        if (subcommand >= 1005 && subcommand <= 1010) boxStatusMonitor.finishPairing();
        if (subcommand == 1) {
            microphoneRequested = true;
            if (microphoneDecodeType > 0 && listener != null) {
                listener.onMicrophoneStart(microphoneDecodeType);
            } else {
                publishPhoneStatus("等待盒子协商麦克风音频格式");
            }
        } else if (subcommand == 2) {
            microphoneRequested = false;
            if (listener != null) {
                listener.onMicrophoneStop();
            }
        } else if (subcommand == 3) {
            android.util.Log.i("AutoPlay", "CarPlay_RequestHostUI");
            if (listener != null) listener.onHostUiRequested();
        } else if (subcommand == 506 || subcommand == 507) {
            if (subcommand == 506) {
                if (listener != null) listener.onNavigationStarted();
            } else if (listener != null) {
                listener.onNavigationEnded();
            }
            if (listener != null) listener.onNavigationData("CMD 8 / " + subcommand
                    + (subcommand == 506 ? "：盒子通知导航开始" : "：盒子通知导航结束")
                    + "（独立状态消息，不是导航 JSON）");
        } else if (subcommand == 1001) {
            boxSupportsAutoConnect = true;
            publish("车机盒支持自动连接");
            maybeAutoConnect();
        } else if (subcommand == 1003 || subcommand == 1005) {
            clearPhoneDiscovery();
            if (!phonePlugged) {
                publishPhoneStatus(subcommand == 1003 ? "正在连接手机" : "等待手机连接");
                if (subcommand == 1003) {
                    noteConnectProgress();
                } else {
                    retryAutoConnect();
                }
            }
        } else if (subcommand == 1006 && !phonePlugged) {
            publishPhoneStatus("手机连接失败");
            retryAutoConnect();
        } else if (subcommand == 1004) {
            if (!bluetoothScanAddress.isEmpty()) {
                setOnlineBluetoothAddresses(Collections.singletonList(bluetoothScanAddress));
            } else {
                nextBluetoothOnlineQueryAt = 0;
                requestBluetoothOnlineList();
            }
        } else if (subcommand == 1007) {
            synchronized (this) {
                if (!bluetoothConnected) noteConnectProgress();
                bluetoothConnected = true;
                earlyBluetoothDropAt = -1;
            }
            publishLinkState();
            publishPhoneStatus("车机蓝牙已连接");
        } else if (subcommand == 1008) {
            // 盒子报告蓝牙链路状态；无线投屏也可能正在切换到 Wi-Fi。
            synchronized (this) {
                if (bluetoothConnected && !phonePlugged && !phoneWorking && autoConnectRequested) {
                    earlyBluetoothDropAt = SystemClock.elapsedRealtime();
                    publishDiagnostic("CMD 2 前蓝牙断开，等待手机接入，Wi-Fi=" + wifiConnected);
                }
                bluetoothConnected = false;
            }
            publishLinkState();
            publishPhoneStatus("车机蓝牙已断开");
        } else if (subcommand == 1009) {
            noteConnectProgress();
            wifiConnected = true;
            publishLinkState();
            publishPhoneStatus("车机 Wi-Fi 已连接");
        } else if (subcommand == 1010) {
            wifiConnected = false;
            publishLinkState();
            publishPhoneStatus("车机 Wi-Fi 已断开");
        }
    }

    private void handleBluetoothPeer(int command, byte[] payload) {
        bluetoothScanAddress = normalizeBluetoothAddress(new String(payload,
                java.nio.charset.StandardCharsets.US_ASCII).trim());
        // 开始尝试连接时的地址只用于关联后续搜索成功事件。
        if (command == CMD_BLUETOOTH_CONNECTED && !bluetoothScanAddress.isEmpty()) {
            setOnlineBluetoothAddresses(Collections.singletonList(bluetoothScanAddress));
        }
    }

    void setPhoneDiscoveryVisible(boolean visible) {
        boolean becameVisible = visible && !phoneDiscoveryVisible;
        phoneDiscoveryVisible = visible;
        if (becameVisible) {
            nextBluetoothOnlineQueryAt = 0;
            requestBluetoothOnlineList();
        }
    }

    private void requestBluetoothOnlineList() {
        if ((!phoneDiscoveryVisible && !autoConnectEnabled) || !protocolReady || closed || pairedDevices.isEmpty()) return;
        try {
            controlExecutor.execute(this::queryBluetoothOnlineListIfDue);
        } catch (RejectedExecutionException ignored) {
            // 控制线程忙时由下一次心跳继续查询。
        }
    }

    /** 在线列表用于刷新主页的命名连接按钮，查询本身不启动回连。 */
    private synchronized void queryBluetoothOnlineListIfDue() {
        if ((!phoneDiscoveryVisible && !autoConnectEnabled) || closed || !protocolReady || phonePlugged || phoneWorking
                || pairedDevices.isEmpty() || autoConnectPending.get() || bluetoothConnected) {
            return;
        }
        long now = SystemClock.elapsedRealtime();
        // 避开接入初期，长时间搜索时仍可刷新手动回连的设备名称。
        if (autoConnectRequested && now - lastConnectProgressAt < 8000L) return;
        long nextQuery = nextBluetoothOnlineQueryAt;
        if (now < nextQuery) return;
        nextBluetoothOnlineQueryAt = now + BLUETOOTH_ONLINE_QUERY_INTERVAL_MS;
        byte[] payload = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(1013).array();
        try {
            writeFrame(ProtocolFrame.encode(CMD_CARPLAY, payload, cryptEnabled, nonce));
            if (nextQuery == 0) Log.i(TAG, "已查询盒子在线设备列表（CMD 8 / 1013）");
        } catch (IOException exception) {
            Log.w(TAG, "查询盒子在线设备失败：" + exception.getMessage());
        }
    }

    private void handleBluetoothOnlineList(byte[] payload) {
        String list = new String(payload, java.nio.charset.StandardCharsets.US_ASCII).trim();
        List<String> addresses = new ArrayList<>();
        for (String item : list.split(",")) {
            String address = normalizeBluetoothAddress(item.trim());
            if (!address.isEmpty()) addresses.add(address);
        }
        if (addresses.size() != lastOnlineBluetoothCount) {
            lastOnlineBluetoothCount = addresses.size();
            Log.i(TAG, "盒子在线设备列表（CMD 19）：共 " + lastOnlineBluetoothCount + " 台");
        }
        setOnlineBluetoothAddresses(Collections.unmodifiableList(addresses));
    }

    private void clearPhoneDiscovery() {
        bluetoothScanAddress = "";
        setOnlineBluetoothAddresses(Collections.emptyList());
    }

    private void setOnlineBluetoothAddresses(List<String> addresses) {
        if (!addresses.equals(onlineBluetoothAddresses)) {
            onlineBluetoothAddresses = addresses;
            if (listener != null) listener.onPhoneDiscoveryChanged();
        }
    }

    private static String normalizeBluetoothAddress(String address) {
        return isValidBluetoothMac(address)
                ? address.toUpperCase(java.util.Locale.ROOT).replace('-', ':') : "";
    }

    private PairedDevice uniqueDiscoveredPhone() {
        if (closed || !protocolReady || phonePlugged || phoneWorking) return null;
        PairedDevice match = null;
        List<PairedDevice> paired = pairedDevices;
        for (String address : onlineBluetoothAddresses) {
            for (PairedDevice device : paired) {
                if (address.equals(normalizeBluetoothAddress(device.getMac()))) {
                    if (match != null && !match.getMac().equalsIgnoreCase(device.getMac())) return null;
                    match = device;
                }
            }
        }
        return match;
    }

    private void handleBluetoothPairList(byte[] payload) {
        String pairList = new String(payload, java.nio.charset.StandardCharsets.UTF_8);
        List<PairedDevice> devices = parseBluetoothPairList(pairList);
        pairedDevices = Collections.unmodifiableList(devices);
        boolean firstPairedDevices = pairedDeviceCount == 0 && !devices.isEmpty();
        pairedDeviceCount = devices.size();
        publishPhoneStatus(pairedDeviceCount == 0
                ? "没有已配对手机，自动连接不可用"
                : "已配对手机：" + pairedDeviceCount + " 台");
        if (listener != null) {
            listener.onPairedDevices(pairedDevices);
        }
        maybeAutoConnect();
        if (firstPairedDevices) requestBluetoothOnlineList();
    }

    /**
     * 解析盒子 {@code CMD_BLUETOOTH_PAIR_LIST}(18) 的负载。
     *
     * <p>原版格式：每行「17 字符 MAC + 设备名」，行间以 {@code \n} 分隔，
     * 整体可能带结尾 {@code \0}（原版按 {@code len - 1} 截断）。解析时对
     * 长度不足 17、MAC 格式非法的行直接丢弃，避免脏数据被当成设备。
     */
    static List<PairedDevice> parseBluetoothPairList(String raw) {
        List<PairedDevice> devices = new ArrayList<>();
        if (raw == null || raw.isEmpty()) {
            return devices;
        }
        int end = raw.length();
        while (end > 0 && raw.charAt(end - 1) == '\0') end--;
        String body = raw.substring(0, end);
        for (String line : body.split("\\r?\\n")) {
            if (line.isEmpty()) {
                continue;
            }
            if (line.length() < MAC_LENGTH) {
                continue;
            }
            String mac = line.substring(0, MAC_LENGTH).trim();
            if (!isValidBluetoothMac(mac)) {
                continue;
            }
            String name = line.substring(MAC_LENGTH).trim();
            devices.add(new PairedDevice(mac.toUpperCase(java.util.Locale.ROOT), name));
        }
        return devices;
    }

    /** MAC 在协议里固定 17 个 ASCII 字符（{@code AA:BB:CC:DD:EE:FF}）。 */
    static final int MAC_LENGTH = 17;

    /**
     * 校验 {@code AA:BB:CC:DD:EE:FF} 形式的蓝牙地址。
     *
     * <p>原版 {@code sendAutoConnByBtAddr} 只检查字节数是否为 17，
     * 这里额外校验字符集，避免把「名字里恰好含 17 个字符」的行发出去。
     */
    static boolean isValidBluetoothMac(String mac) {
        if (mac == null || mac.length() != MAC_LENGTH) {
            return false;
        }
        // 分隔符必须全程一致（盒子用 ':'，用户手输也可能用 '-'）
        char separator = mac.charAt(2);
        if (separator != ':' && separator != '-') {
            return false;
        }
        for (int index = 0; index < MAC_LENGTH; index++) {
            char c = mac.charAt(index);
            if (index % 3 == 2) {
                if (c != separator) {
                    return false;
                }
            } else if (Character.digit(c, 16) < 0) {
                return false;
            }
        }
        return true;
    }

    /** 盒子上报的已配对手机列表，未收到 cmd 18 时为空。 */
    public List<PairedDevice> getPairedDevices() {
        return pairedDevices;
    }

    /**
     * 构造写回盒子的已配对列表负载（{@code CMD_BLUETOOTH_PAIR_LIST} 18）。
     *
     * <p>格式与盒子下发时一致：每行「17 字符 MAC + 设备名 + {@code \n}」，
     * 整体以 {@code \0} 结尾。原版 {@code O00o_OooO___OOo_} 长按删除某条后
     * 就是用这个格式回写的。
     */
    static byte[] createPairedListPayload(List<PairedDevice> devices) {
        StringBuilder builder = new StringBuilder();
        if (devices != null) {
            for (PairedDevice device : devices) {
                if (device == null || !isValidBluetoothMac(device.getMac())) {
                    continue;
                }
                String name = device.getName() == null ? "" : device.getName();
                // 名称里不能带换行，否则盒子会把它当成另一条记录
                name = name.replace('\r', ' ').replace('\n', ' ');
                builder.append(device.getMac().toUpperCase(java.util.Locale.ROOT))
                        .append(name)
                        .append('\n');
            }
        }
        builder.append('\0');
        return builder.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8);
    }

    PairedDevice manualReconnectTarget() {
        PairedDevice discovered = uniqueDiscoveredPhone();
        if (discovered != null) return discovered;
        List<PairedDevice> paired = pairedDevices;
        return paired.size() == 1 ? paired.get(0) : null;
    }

    // 与 dispatchPendingAutoConnect 互斥，避免点名成功后又补发一次自动回连。
    synchronized boolean connectPairedPhone(String mac) {
        String target = normalizeBluetoothAddress(mac);
        if (closed || !protocolReady || phonePlugged || phoneWorking || target.isEmpty()) return false;
        for (PairedDevice device : pairedDevices) {
            if (!target.equals(normalizeBluetoothAddress(device.getMac()))) continue;
            try {
                byte[] address = target.getBytes(java.nio.charset.StandardCharsets.US_ASCII);
                writeFrame(ProtocolFrame.encode(CMD_CONNECT_BY_BT_ADDRESS, address, cryptEnabled, nonce));
                autoConnectSuppressedUntil = 0;
                earlyBluetoothDropAt = -1;
                noteConnectProgress();
                if (listener != null) listener.onPhoneConnectionStarted();
                if (!phonePlugged) publishPhoneStatus("正在连接手机");
                publishDiagnostic("已按用户选择发送手机回连请求");
                return true;
            } catch (IOException | RuntimeException exception) {
                publishDiagnostic("手动回连失败：" + exception.getMessage());
                return false;
            }
        }
        return false;
    }

    /**
     * 把已配对列表写回盒子（{@code CMD_BLUETOOTH_PAIR_LIST} 18）。
     *
     * <p>盒子以主机下发的列表为准，因此删除条目只需回写一份新列表。
     *
     * @return 指令是否写入 USB（不代表盒子已接受）
     */
    public boolean sendPairedDeviceList(List<PairedDevice> devices) {
        if (closed || !protocolReady) {
            publishDiagnostic("写回配对列表失败：协议未就绪");
            return false;
        }
        List<PairedDevice> snapshot = devices == null
                ? Collections.emptyList()
                : Collections.unmodifiableList(new ArrayList<>(devices));
        byte[] payload = createPairedListPayload(snapshot);
        try {
            writeFrame(ProtocolFrame.encode(CMD_BLUETOOTH_PAIR_LIST, payload, cryptEnabled, nonce));
            pairedDevices = snapshot;
            pairedDeviceCount = snapshot.size();
            publish("已把配对列表写回盒子：" + pairedDeviceCount + " 台");
            if (listener != null) {
                listener.onPairedDevices(snapshot);
            }
            return true;
        } catch (IOException exception) {
            publishDiagnostic("写回配对列表失败：" + exception.getMessage());
            if (listener != null) listener.onError("写回配对列表失败", exception);
            return false;
        }
    }

    /**
     * 从已配对列表里删除某一台手机并回写盒子。
     *
     * @param mac 目标手机的蓝牙地址
     * @return 指令是否写入 USB；地址不存在时返回 {@code false}
     */
    public boolean removePairedDevice(String mac) {
        if (!isValidBluetoothMac(mac)) {
            publishDiagnostic("删除配对失败：蓝牙地址格式不正确");
            return false;
        }
        String target = mac.toUpperCase(java.util.Locale.ROOT).replace('-', ':');
        List<PairedDevice> remaining = new ArrayList<>();
        boolean found = false;
        for (PairedDevice device : pairedDevices) {
            if (device.getMac().equalsIgnoreCase(target)) {
                found = true;
                continue;
            }
            remaining.add(device);
        }
        if (!found) {
            publishDiagnostic("删除配对失败：列表里没有 " + target);
            return false;
        }
        boolean sent = sendPairedDeviceList(remaining);
        if (sent && remaining.isEmpty()) {
            // 列表清空后自动连接不可用，需同步状态
            autoConnectRequested = false;
        }
        return sent;
    }

    private synchronized boolean sendAutoConnectRequest() throws IOException {
        byte[] payload = ByteBuffer.allocate(4)
                .order(ByteOrder.LITTLE_ENDIAN)
                .putInt(1002)
                .array();
        byte[] frame = ProtocolFrame.encode(CMD_AUTO_CONNECT, payload, cryptEnabled, nonce);
        int sent = connection.bulkWrite(frame, 0, ProtocolFrame.HEADER_SIZE, 500);
        if (sent <= 0) return false;
        writeSegment(frame, sent, ProtocolFrame.HEADER_SIZE - sent);
        writeSegment(frame, ProtocolFrame.HEADER_SIZE, frame.length - ProtocolFrame.HEADER_SIZE);
        if (closed) throw new IOException("Protocol session closed");
        if (listener != null) listener.onPhoneConnectionStarted();
        return true;
    }

    /** 当前是否处在「手动断开后的自动回连抑制窗口」内。 */
    private boolean autoConnectSuppressed() {
        return autoConnectSuppressedUntil > SystemClock.elapsedRealtime();
    }

    private void noteConnectProgress() {
        awaitingBoxResponse = false;
        lastConnectProgressAt = SystemClock.elapsedRealtime();
        autoConnectRequested = true;
    }

    static boolean autoConnectTimedOut(boolean awaitingResponse, long elapsed) {
        return elapsed >= (awaitingResponse ? 8000L : AUTO_CONNECT_PROGRESS_TIMEOUT_MS);
    }

    static boolean earlyHandoffStalled(long dropAt, long progressAt, long now,
            boolean bluetooth, boolean plugged, boolean working) {
        return dropAt >= 0 && !bluetooth && !plugged && !working
                && now - Math.max(dropAt, progressAt) >= 8000L;
    }

    private synchronized void tickAutoConnect() {
        long now = SystemClock.elapsedRealtime();
        boolean stalled = earlyHandoffStalled(earlyBluetoothDropAt, lastConnectProgressAt,
                now, bluetoothConnected, phonePlugged, phoneWorking);
        if (autoConnectRequested && !phonePlugged && !phoneWorking && !bluetoothConnected
                && !autoConnectSuppressed()
                && (stalled || autoConnectTimedOut(awaitingBoxResponse, now - lastConnectProgressAt))) {
            if (stalled) publishDiagnostic("蓝牙断开后未收到 CMD 2，准备重试回连");
            earlyBluetoothDropAt = -1;
            autoConnectRetryAt = now + AUTO_CONNECT_TIMEOUT_RETRY_DELAY_MS;
            autoConnectRequested = false;
        }
        maybeAutoConnect();
    }

    private boolean canAutoConnect() {
        return protocolReady && boxSupportsAutoConnect && autoConnectEnabled
                && firmwareReadyForConnect(firmwareReported, SystemClock.elapsedRealtime() - protocolReadyAt)
                && !pairedDevices.isEmpty() && !phonePlugged && !phoneWorking && !bluetoothConnected
                && !autoConnectRequested
                && !autoConnectSuppressed() && !closed;
    }

    private synchronized void retryAutoConnect() {
        if (phonePlugged || phoneWorking || autoConnectSuppressed()) return;
        // 从盒子明确报告未找到或连接失败时计时，心跳和配对列表刷新共用同一截止时间。
        autoConnectRetryAt = SystemClock.elapsedRealtime() + AUTO_CONNECT_RETRY_DELAY_MS;
        autoConnectRequested = false;
        maybeAutoConnect();
    }

    static boolean firmwareReadyForConnect(boolean reported, long sinceOpen) {
        // 旧固件可能不发 CMD 204，保留心跳兜底，避免永久卡住。
        return reported || sinceOpen >= 8000L;
    }

    private void maybeAutoConnect() {
        if (!canAutoConnect() || !autoConnectPending.compareAndSet(false, true)) return;
        Thread autoConnectThread = new Thread(() -> {
            try {
                // dispatchPendingAutoConnect 会在写入前再次检查手机和蓝牙状态。
                for (int delay : new int[]{0, 500, 400, 300}) {
                    if (delay > 0) Thread.sleep(delay);
                    long remaining;
                    while (!closed && (remaining = autoConnectRetryAt - SystemClock.elapsedRealtime()) > 0) {
                        Thread.sleep(remaining);
                    }
                    if (dispatchPendingAutoConnect()) break;
                }
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
            } finally {
                autoConnectPending.set(false);
            }
        }, "autoplay-auto-connect");
        autoConnectThread.setDaemon(true);
        autoConnectThread.start();
    }

    private synchronized boolean dispatchPendingAutoConnect() {
        if (!canAutoConnect() || SystemClock.elapsedRealtime() < autoConnectRetryAt) return true;
        earlyBluetoothDropAt = -1;
        awaitingBoxResponse = true;
        lastConnectProgressAt = SystemClock.elapsedRealtime();
        try {
            if (!sendAutoConnectRequest()) return false;
            autoConnectRequested = true;
            if (!phonePlugged) publishPhoneStatus("正在连接手机");
            publishDiagnostic("已发送自动回连 CMD 1002，等待盒子响应");
        } catch (IOException exception) {
            publishDiagnostic("自动连接传输异常，重新建立 USB 会话：" + exception.getMessage());
            close();
            if (listener != null) listener.onSessionEnded();
        }
        return true;
    }

    private static String phoneTypeName(int type) {
        switch (type) {
            case 1:
                return "Android 镜像";
            case 3:
                return "CarPlay";
            case 4:
                return "iPhone 镜像";
            case 5:
                return "Android Auto";
            case 6:
                return "HiCar";
            case 7:
                return "Carlink";
            default:
                return type == -2 ? "手机" : "未知手机类型 " + type;
        }
    }

    private Packet readPacket() throws IOException {
        byte[] headerBytes = readFully(ProtocolFrame.HEADER_SIZE, 3000,
                protocolReady ? 3000 : OPEN_RETRY_INTERVAL_MS);
        ProtocolFrame.Header header = ProtocolFrame.decodeHeader(headerBytes, 0, MAX_PAYLOAD_SIZE);
        byte[] payload = readFully(header.getPayloadLength(), 10000);
        // 先读完整帧再跳过，避免旧会话残留数据破坏下一帧的边界。
        if (header.isCryptFrame() && !cryptEnabled && header.getCommand() != CMD_ENABLE_CRYPT) {
            if (protocolReady) throw new IOException("会话中收到未协商的加密帧");
            if (++earlyCryptFrames == 1) {
                earlyCryptDeadline = SystemClock.elapsedRealtime() + 5L * OPEN_RETRY_INTERVAL_MS;
                publishDiagnostic("握手期间提前收到加密帧 CMD " + header.getCommand() + "，等待 CMD 240");
            }
            return null;
        }
        if (header.isCryptFrame()) {
            payload = ProtocolFrame.decodePayload(header, payload, nonce);
        }
        return new Packet(header.getCommand(), payload);
    }

    private byte[] readFully(int length, int timeoutMillis) throws IOException {
        return readFully(length, timeoutMillis, timeoutMillis);
    }

    // idleTimeoutMillis only applies while no byte of this read has arrived yet.
    private byte[] readFully(int length, int timeoutMillis, int idleTimeoutMillis) throws IOException {
        byte[] bytes = new byte[length];
        int offset = 0;
        long start = SystemClock.elapsedRealtime();
        long deadline = start + timeoutMillis;
        long idleDeadline = start + idleTimeoutMillis;
        while (offset < length && !closed) {
            int count = connection.bulkRead(bytes, offset, Math.min(length - offset, USB_WRITE_CHUNK_SIZE),
                    connection instanceof UsbConnection ? 0 : READ_TIMEOUT_MS);
            if (count > 0) {
                offset += count;
                continue;
            }
            if (connection instanceof UsbConnection && count < 0) throw new IOException("USB bulk IN 读取失败");
            long now = SystemClock.elapsedRealtime();
            if (now >= deadline || (offset == 0 && now >= idleDeadline)) {
                throw new SocketTimeoutException(count < 0
                        ? "Timed out waiting for USB bulk data"
                        : "Timed out reading protocol frame");
            }
        }
        if (closed) {
            throw new IOException("Protocol session closed");
        }
        return bytes;
    }

    private synchronized void writeFrame(byte[] frame) throws IOException {
        // The box parses the 16-byte header as its own USB transfer, as the original app sends it.
        int headerLength = Math.min(frame.length, ProtocolFrame.HEADER_SIZE);
        writeSegment(frame, 0, headerLength);
        int offset = headerLength;
        while (offset < frame.length) {
            int chunk = Math.min(frame.length - offset, USB_WRITE_CHUNK_SIZE);
            writeSegment(frame, offset, chunk);
            offset += chunk;
        }
        if (closed) {
            throw new IOException("Protocol session closed");
        }
    }

    private void writeSegment(byte[] data, int start, int length) throws IOException {
        int offset = 0;
        // 每次尝试都给足原版同款的 4 秒；整体再多留一次重试的余量。
        long deadline = SystemClock.elapsedRealtime() + (long) USB_WRITE_TIMEOUT_MS * 2;
        while (offset < length && !closed) {
            int count = connection.bulkWrite(data, start + offset, length - offset,
                    USB_WRITE_TIMEOUT_MS);
            if (count <= 0) {
                if (SystemClock.elapsedRealtime() >= deadline) {
                    throw new IOException("USB bulk write timed out（盒子可能正忙）");
                }
                continue;
            }
            offset += count;
        }
    }

    private int nextNonce() {
        int value;
        do {
            value = new SecureRandom().nextInt(Integer.MAX_VALUE);
        } while (value <= 0);
        return value;
    }

    private void publish(String status) {
        if (listener != null) {
            listener.onStatus(status);
        }
    }

    /** 非致命问题：只在连接详情留档，不改变连接状态。 */
    private void publishDiagnostic(String message) {
        Log.i(TAG, message);
        if (listener != null) {
            listener.onDiagnostic(message);
        }
    }

    private void publishPhoneStatus(String status) {
        if (listener != null) {
            listener.onPhoneStatus(status);
        }
    }

    @Override
    public void close() {
        closed = true;
        touchExecutor.shutdownNow();
        controlExecutor.shutdownNow();
        Thread currentWorker = worker;
        if (currentWorker != null) {
            currentWorker.interrupt();
        }
    }

    private static final class Packet {
        private final int command;
        private final byte[] payload;

        private Packet(int command, byte[] payload) {
            this.command = command;
            this.payload = payload;
        }
    }

    private static final class CarLogoSelection {
        final String iconName;
        final String displayName;
        final int brandId;
        final boolean showOemLabel;
        final byte[] icon120;
        final byte[] icon180;
        final byte[] icon256;

        CarLogoSelection(String iconName, String displayName, int brandId,
                boolean showOemLabel, byte[] icon120, byte[] icon180, byte[] icon256) {
            this.iconName = iconName;
            this.displayName = displayName;
            this.brandId = brandId;
            this.showOemLabel = showOemLabel;
            this.icon120 = icon120;
            this.icon180 = icon180;
            this.icon256 = icon256;
        }
    }
}
