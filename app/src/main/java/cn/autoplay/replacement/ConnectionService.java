package cn.autoplay.replacement;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbManager;
import android.os.Binder;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.util.Log;
import android.view.KeyEvent;

import cn.manstep.phonemirrorBox.BoxInterface.BoxCore;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Owns the USB session and audio independently of the projection Activity. */
public final class ConnectionService extends Service {
    static final String PREF_AUTO_PLAY_MUSIC = "auto_play_music";
    /**
     * 相邻两条**不同 Action** 的仪表广播之间要留的间隔。
     *
     * <p>① 和 ③ 走 {@code AUTONAVI_STANDARD_BROADCAST_SEND}，② 走
     * {@code NAVIGATION_UPDATES}，会进入不同的原车接收器；Android 不保证跨接收器
     * 的分发顺序。间隔虽小，但足以让前一条先被处理完。
     */
    private static final long CLUSTER_BROADCAST_GAP_MS = 40L;
    /** CCPW 距离与对应的转向可能分两包到达，实测相隔 17~66 ms。 */
    private static final long CLUSTER_MERGE_MS = 100L;
    private static final String TAG = "AutoPlayConnection";
    private static final String USB_PERMISSION = "cn.autoplay.replacement.USB_PERMISSION";
    private static final String MANAGE_USB = "android.permission.MANAGE_USB";
    private static final String CHANNEL = "connection";
    private static final int NOTIFICATION_ID = 1002;

    interface Client {
        default void recordVendorKey(String key, String phase, boolean ordered, boolean noAbort) {}
        default boolean handleVendorKey(String key, String phase, boolean press, long now) { return false; }
        default void onHostUiRequested() { }
        default void onBoxCommandLogChanged() { }
        default void onHeadlightStatusChanged() { }
        default void onGpsStatusChanged() { }
        void onConnectionState();
        void onVideoFrame(VideoFrame frame);
        void onMicrophonePermissionNeeded();
    }

    final class LocalBinder extends Binder {
        ConnectionService getService() { return ConnectionService.this; }
    }

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final HeadlightNightMode headlightNightMode =
            new HeadlightNightMode(this, handler, this::onHeadlightChanged, this::onHeadlightEvent);
    private final LocalBinder binder = new LocalBinder();
    private UsbManager usbManager;
    private UsbTransport connection;
    private volatile BoxProtocolSession session;
    private AudioPlayback playback;
    private AudioCapture capture;
    private PowerManager.WakeLock wakeLock;
    private MediaControls mediaSession;
    private Client client;
    /** 用悬浮窗模拟的副屏，承载 CMD_DASHBOARD_FRAME(44)。 */
    private SecondaryScreenOverlay secondaryScreen;
    /** 盒子指令日志悬浮窗（调试用），与副屏独立开关。 */
    private BoxLogOverlay boxLogOverlay;
    private IncomingCallOverlay incomingCallOverlay;
    private volatile boolean clientVisible;
    private boolean foreground;
    private boolean microphoneForeground;
    private boolean gpsForeground;
    private boolean started;
    private boolean destroyed;
    private boolean rootUsbPending;
    private String deviceName;
    private int openedProductId;
    private UsbDevice permissionRequest;
    private UsbDevice permissionDenied;
    private static final long USB_CHECK_MS = 2000L;
    private boolean usbCheckPending;
    private int width = 1920;
    private int height = 1080;
    private int microphoneDecodeType = -1;
    private int capturingDecodeType = -1;
    private volatile int generation;
    String boxStatus = "盒子：未连接";
    String phoneStatus = "手机：未连接";
    String boxVersion;
    /** 盒子固件检查所需的身份信息，来自 CMD_BOX_INFO(25)。 */
    String boxUuid;
    String boxManufacturer;
    String boxProductType;
    String boxFirmwareName;
    /** 盒子固件升级进度，-1 表示尚未开始。 */
    volatile int firmwareProgress = -1;
    /** 盒子固件升级状态，0 表示空闲；1 开始、2 成功、3 失败、5/6/7 OTA。 */
    volatile int firmwareStatus = 0;
    String boxBluetoothName;
    String boxWifiName;
    boolean phonePlugged;
    boolean bluetoothLinked;
    boolean wifiLinked;
    private String usbPermissionDiagnostic = "尚未申请 USB 授权";
    private String legacyUsbPermissionDiagnostic = "尚未尝试旧系统授权";
    private String rootUsbPermissionDiagnostic = "Root USB：尚未手动申请";

    private SharedPreferences prefs() {
        return getSharedPreferences("MainActivity", MODE_PRIVATE);
    }

    static final String VENDOR_KEY_ACTION = "com.coagent.intent.action.KEY_CHANGED";
    private final VendorKeys vendorKeys = new VendorKeys();
    private final BroadcastReceiver vendorKeyReceiver =
            new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (destroyed || !VENDOR_KEY_ACTION.equals(intent.getAction())) return;
            boolean ordered = isOrderedBroadcast();
            boolean noAbort = (intent.getFlags() & Intent.FLAG_RECEIVER_NO_ABORT) != 0;
            android.util.Log.i("AutoPlayKeys", "vendor_broadcast ordered=" + ordered
                    + " visible=" + clientVisible + " noAbort=" + noAbort + " intercepted=false");
            Client observer = clientVisible ? client : null;
            android.os.Bundle extras = intent.getExtras();
            Object code = extras == null ? null : extras.get("Key_code");
            Object state = extras == null ? null : extras.get("Key_state");
            if (!(code instanceof String) || !(state instanceof String)) {
                android.util.Log.w("AutoPlayKeys", "vendor_broadcast invalid Key_code/Key_state");
                if (observer != null) observer.recordVendorKey("无效字段",
                        "Key_code / Key_state 必须为字符串", ordered, noAbort);
                return;
            }
            String key = (String) code;
            String phase = (String) state;
            if (observer != null) observer.recordVendorKey(key, phase, ordered, noAbort);
            if (!VendorKeys.supported(key) || !VendorKeys.stateSupported(phase)) {
                android.util.Log.w("AutoPlayKeys", "Unsupported vendor key or state; ignored");
                return;
            }
            SharedPreferences prefs = prefs();
            long now = android.os.SystemClock.elapsedRealtime();
            boolean press = vendorKeys.press(key, phase, now);
            if (observer != null && observer.handleVendorKey(key, phase, press, now)) return;

            int single = SteeringProtocol.vendorCommand(prefs, key, false);
            int held = SteeringProtocol.vendorCommand(prefs, key, true);
            if (VendorKeys.supportsLongPress(key) && held >= 0) {
                // 语音键：DOWN 不立即执行，满 800ms 自动触发长按；UP 时未触发过长按才走单击
                if (press) {
                    handler.removeCallbacks(vendorLongPressTask);
                    vendorPress.begin(key, single, held, now);
                    handler.postDelayed(vendorLongPressTask, SteeringProtocol.LONG_PRESS_MS);
                } else if ("UP".equals(phase)) {
                    handler.removeCallbacks(vendorLongPressTask);
                    if (vendorPress.isPressed(key)) {
                        boolean longFired = vendorPress.isLongFired();
                        long heldMs = vendorPress.heldMs(now);
                        int action = vendorPress.finish(now);
                        android.util.Log.i("AutoPlayKeys", "vendor_dispatch key=" + key
                                + " held=" + heldMs + "ms longFired=" + longFired
                                + " action=" + action);
                        if (action >= 0 && phonePlugged) {
                            sendSteeringCommand(action, "vendor");
                        }
                    }
                }
                return;
            }
            if (press && single >= 0 && phonePlugged) {
                sendSteeringCommand(single, "vendor");
            }
        }
    };

    /** 厂家语音键的长按状态机，与 Android 按键互不干扰。 */
    private final SteeringProtocol.PressState vendorPress = new SteeringProtocol.PressState();
    /** 厂家语音键：按住满 800ms 立即触发长按（唤醒 Siri）。 */
    private final Runnable vendorLongPressTask = () -> {
        if (!vendorPress.isPressed()) {
            return;
        }
        long now = android.os.SystemClock.elapsedRealtime();
        int action = vendorPress.longActionIfDue(now);
        if (action < 0) {
            return;
        }
        android.util.Log.i("AutoPlayKeys", "vendor_long_press_fired key=" + vendorPress.pressedKey()
                + " action=" + action + " held=" + vendorPress.heldMs(now) + "ms");
        if (phonePlugged) {
            sendSteeringCommand(action, "vendor");
        }
    };

    void resetVendorKeys() {
        handler.removeCallbacks(vendorLongPressTask);
        vendorPress.reset();
        vendorKeys.reset();
    }

    private final BroadcastReceiver usbReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (destroyed || intent == null) return;
            Object extra;
            try {
                extra = Build.VERSION.SDK_INT >= 33
                        ? intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice.class)
                        : intent.getParcelableExtra(UsbManager.EXTRA_DEVICE);
            } catch (RuntimeException invalid) {
                Log.w(TAG, "USB 广播无法读取设备信息", invalid);
                return;
            }
            UsbDevice device = extra instanceof UsbDevice ? (UsbDevice) extra : null;
            String name = device == null ? null : device.getDeviceName();
            if (USB_PERMISSION.equals(intent.getAction())) {
                if (connection != null || permissionRequest == null
                        || (device != null && !sameBox(permissionRequest, device))) return;
                boolean allowed = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false);
                usbPermissionDiagnostic = "收到授权回调：" + (allowed ? "允许" : "拒绝")
                        + (device == null ? "；未返回设备" : "");
                Log.i(TAG, usbPermissionDiagnostic);
                // 回调可能早于设备列表刷新。以后续 hasPermission 为准，拒绝后不重复弹窗。
                if (!allowed && device != null && intent.hasExtra(UsbManager.EXTRA_PERMISSION_GRANTED)) {
                    permissionDenied = permissionRequest;
                    permissionRequest = null;
                    setBoxStatus("盒子：USB 授权未通过");
                }
                connectAttached();
            } else if (UsbManager.ACTION_USB_DEVICE_DETACHED.equals(intent.getAction())) {
                if (!isTarget(device)) return;
                if (sameBox(permissionRequest, device) || sameBox(permissionDenied, device)) {
                    permissionRequest = permissionDenied = null;
                    usbPermissionDiagnostic = "USB 设备已拔出，可以重新申请";
                    setBoxStatus("盒子：等待授权的 USB 设备已拔出");
                }
                if (matchesOpenBox(device)) {
                    recordDiagnostic("USB 已断开 " + name);
                    closeConnection();
                    setBoxStatus("盒子：车机盒已断开");
                }
                scheduleUsbCheck();
            } else if (isTarget(device)) {
                // 部分车机重新枚举时只送达新地址的插入事件。
                if (connection != null && !matchesOpenBox(device)) {
                    Map<String, UsbDevice> devices = UsbConnection.devices(usbManager);
                    if (sameBox(device, devices.get(name)) && !matchesOpenBox(devices.get(deviceName))) {
                        recordDiagnostic("USB 地址变化 " + deviceName + " → " + name);
                        closeConnection();
                    }
                }
                connectAttached();
            }
        }
    };

    @Override public void onCreate() {
        super.onCreate();
        if (prefs().contains("usb_transport")) {
            prefs().edit().remove("usb_transport").apply();
            Log.i(TAG, "Removed legacy USB transport selection; using Android USB");
        }
        VideoPreferences.migrate(prefs());
        SteeringProtocol.migrate(prefs());
        usbManager = (UsbManager) getSystemService(USB_SERVICE);
        playback = createPlayback();
        capture = new AudioCapture(error -> {
            Thread reader = Thread.currentThread();
            handler.post(() -> {
                if (destroyed || !capture.ownsReader(reader)) return;
                capturingDecodeType = -1;
                Log.e(TAG, "麦克风采集失败：" + error);
                setPhoneStatus("手机：麦克风采集失败：" + error);
            });
        });
        PowerManager power = (PowerManager) getSystemService(POWER_SERVICE);
        wakeLock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "AutoPlay:connection");
        wakeLock.setReferenceCounted(false);
        mediaSession = MediaControls.create(this);
        incomingCallOverlay = new IncomingCallOverlay(this);
        refreshSettings();
        // 提前在 :crypto-probe 进程探测 libnx1 是否可用，避免主进程调用时被 native 直接杀进程
        IntentFilter filter = new IntentFilter(USB_PERMISSION);
        filter.addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED);
        filter.addAction(UsbManager.ACTION_USB_DEVICE_DETACHED);
        AndroidCompat.registerReceiver(this, usbReceiver, filter, false);
        // One receiver across foreground/background transitions, including a held VR key.
        AndroidCompat.registerReceiver(this, vendorKeyReceiver, new IntentFilter(VENDOR_KEY_ACTION), true);
        AndroidCompat.registerReceiver(this, s111MusicReceiver,
                new IntentFilter(S111_MUSIC_REQUEST), true);
        AndroidCompat.registerReceiver(this, gpsProviderReceiver,
                new IntentFilter(android.location.LocationManager.PROVIDERS_CHANGED_ACTION), false);
        Log.i(TAG, "Connection service created");
    }

    @Override public IBinder onBind(Intent intent) { return binder; }

    private AudioPlayback createPlayback() {
        return new AudioPlayback(error -> handler.post(() -> {
            Log.e(TAG, "音频播放失败：" + error);
            setBoxStatus("盒子：音频播放失败：" + error);
        }));
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        started = true;
        if (intent != null && Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction())) {
            recordDiagnostic("开机自启，检查 USB 设备");
            if (connection != null) updateBackgroundPolicy();
            else connectAttached();
        } else {
            promoteToForeground();
        }
        // 日志窗口只与设置开关有关，未连接时也要按上次状态恢复
        updateBoxLogOverlay();
        // USB permission and the phone session must be re-established after process death.
        return START_NOT_STICKY;
    }

    void attach(Client newClient, int requestedWidth, int requestedHeight) {
        client = newClient;
        if (session == null) {
            width = requestedWidth;
            height = requestedHeight;
        }
        newClient.onConnectionState();
    }

    void updateVideoSettings(int requestedWidth, int requestedHeight) {
        width = requestedWidth;
        height = requestedHeight;
        if (session != null) {
            session.setDisplayParameters(width, height, VideoPreferences.frameRate(prefs()));
            refreshSettings();
        }
    }

    void updateVideoSettingsForDisplay(int requestedWidth, int requestedHeight) {
        if (width != requestedWidth || height != requestedHeight) {
            updateVideoSettings(requestedWidth, requestedHeight);
        }
    }

    void setClientVisible(boolean visible) {
        clientVisible = visible;
        if (session != null) session.setPhoneDiscoveryVisible(visible);
        if (visible) {
            updateBackgroundPolicy();
            refreshGpsSharing();
            connectAttached();
            if (session != null) session.requestKeyFrame();
            if (microphoneDecodeType > 0) startMicrophone(microphoneDecodeType);
        }
    }

    void detach(Client oldClient) {
        if (client == oldClient) {
            client = null;
            setClientVisible(false);
        }
    }

    BoxProtocolSession getSession() { return session; }

    void updateBackgroundPolicy() {
        if (connection == null || (!clientVisible && !started)) return;
        if (!started) {
            Intent intent = new Intent(this, ConnectionService.class);
            try {
                if (Build.VERSION.SDK_INT >= 26) startForegroundService(intent);
                else startService(intent);
                started = true;
            } catch (SecurityException | IllegalStateException exception) {
                Log.e(TAG, "Cannot start connection service", exception);
                setBoxStatus("盒子：后台连接启动失败：" + exception.getMessage());
                return;
            }
        }
        promoteToForeground();
    }

    private void promoteToForeground() {
        promoteToForeground(gpsForeground);
    }

    private void promoteToForeground(boolean location) {
        int types = Build.VERSION.SDK_INT >= 29 ? ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE : 0;
        if (Build.VERSION.SDK_INT >= 29 && location) types |= ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION;
        boolean microphone = clientVisible
                && AndroidCompat.hasMicrophone(this);
        if (Build.VERSION.SDK_INT >= 30 && (microphone || microphoneForeground)) {
            types |= ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE;
        }
        NotificationManager manager = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= 26) {
            manager.createNotificationChannel(new NotificationChannel(CHANNEL,
                    "后台连接", NotificationManager.IMPORTANCE_LOW));
        }
        PendingIntent open = PendingIntent.getActivity(this, 0,
                new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP),
                PendingIntent.FLAG_UPDATE_CURRENT
                        | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0));
        Notification.Builder builder = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CHANNEL) : new Notification.Builder(this);
        if (Build.VERSION.SDK_INT >= 21) builder.setCategory(Notification.CATEGORY_SERVICE);
        Notification notification = builder.setSmallIcon(android.R.drawable.ic_media_play)
                .setContentTitle("PlayAuto 后台连接")
                .setContentText(location ? "正在向 CarPlay 共享车机 GPS" : "保持盒子和手机连接，点击返回 PlayAuto")
                .setContentIntent(open).setOngoing(true).build();
        try {
            if (Build.VERSION.SDK_INT >= 29) startForeground(NOTIFICATION_ID, notification, types);
            else startForeground(NOTIFICATION_ID, notification);
            foreground = true;
            gpsForeground = location;
            microphoneForeground |= microphone;
            if (connection != null && !wakeLock.isHeld()) wakeLock.acquire();
            Log.i(TAG, "Foreground connection active; microphone=" + microphoneForeground);
        } catch (SecurityException | IllegalStateException exception) {
            if (location) {
                // 定位权限或前台条件变化时保留原 USB、音频服务。
                promoteToForeground(false);
                return;
            }
            Log.e(TAG, "Cannot start foreground connection", exception);
            setBoxStatus("盒子：后台连接启动失败：" + exception.getMessage());
            stopSelf();
            started = false;
        }
    }

    // 所有入口都在主线程。只有定时检查可以从“已打开”进入协议阶段，
    // 主页恢复、授权回调或重复的插入广播都不能提前触发握手。
    void connectAttached() {
        if (destroyed || connection != null) return;
        if (usbManager == null) usbManager = (UsbManager) getSystemService(USB_SERVICE);
        for (UsbDevice device : UsbConnection.devices(usbManager).values()) {
            if (!isTarget(device)) continue;
            if (!sameBox(permissionRequest, device)) permissionRequest = null;
            if (!sameBox(permissionDenied, device)) permissionDenied = null;
            if (UsbConnection.hasPermission(usbManager, device)) {
                if (permissionRequest != null || permissionDenied != null) {
                    usbPermissionDiagnostic = "系统已确认 USB 权限";
                }
                openDevice(device);
                return;
            }
            if (clientVisible && permissionRequest == null && permissionDenied == null) {
                tryLegacyUsbPermission(device);
                if (UsbConnection.hasPermission(usbManager, device)) {
                    openDevice(device);
                    return;
                }
                requestUsbPermission(device);
            }
            break;
        }
        // 授权回调和插入广播都可能丢失，继续检查实际权限，不重复弹窗。
        scheduleUsbCheck();
    }

    private void requestUsbPermission(UsbDevice device) {
        permissionRequest = device;
        try {
            PendingIntent permission = PendingIntent.getBroadcast(this, device.getDeviceId(),
                    new Intent(USB_PERMISSION).setPackage(getPackageName()),
                    PendingIntent.FLAG_CANCEL_CURRENT
                            | (Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0));
            usbManager.requestPermission(device, permission);
            usbPermissionDiagnostic = "已向系统申请 USB 授权，等待回调";
            Log.i(TAG, usbPermissionDiagnostic + " device=" + device.getDeviceName());
            setBoxStatus("盒子：等待 USB 授权…");
        } catch (RuntimeException exception) {
            permissionRequest = null;
            usbPermissionDiagnostic = "申请授权失败：" + exception.getClass().getSimpleName()
                    + "：" + exception.getMessage();
            Log.e(TAG, usbPermissionDiagnostic, exception);
            setBoxStatus("盒子：" + usbPermissionDiagnostic);
        }
    }

    private static boolean sameBox(UsbDevice expected, UsbDevice current) {
        return expected != null && isTarget(current)
                && current.getDeviceName().equals(expected.getDeviceName())
                && current.getProductId() == expected.getProductId();
    }

    private boolean matchesOpenBox(UsbDevice current) {
        return isTarget(current) && current.getDeviceName().equals(deviceName)
                && current.getProductId() == openedProductId;
    }

    private final Runnable usbCheck = () -> {
        usbCheckPending = false;
        if (destroyed || session != null) return;
        if (connection == null) {
            connectAttached();
            return;
        }
        UsbDevice current = UsbConnection.devices(usbManager).get(deviceName);
        boolean sameDevice = matchesOpenBox(current);
        if (!sameDevice || !UsbConnection.hasPermission(usbManager, current)) {
            recordDiagnostic("USB 复查未通过 " + deviceName
                    + (sameDevice ? "，授权失效" : "，设备已消失或变更"));
            closeConnection();
            connectAttached();
            return;
        }
        recordDiagnostic("USB 复查通过 " + deviceName + "，启动协议握手");
        try {
            if (client == null) {
                int[] size = VideoPreferences.requestedSize(this, prefs());
                width = size[0];
                height = size[1];
            }
            playback.close();
            playback = createPlayback();
            setBoxStatus("盒子：" + connection.name() + " 通道已建立");
            setPhoneStatus("手机：等待盒子状态");
            startProtocol();
        } catch (SecurityException | IllegalArgumentException exception) {
            Log.e(TAG, "USB 连接初始化失败", exception);
            closeConnection();
            setBoxStatus("盒子：连接失败：" + exception.getMessage());
            scheduleUsbCheck();
        }
    };

    private void scheduleUsbCheck() {
        if (destroyed || session != null || usbCheckPending) return;
        usbCheckPending = handler.postDelayed(usbCheck, USB_CHECK_MS);
    }

    private void cancelPendingUsbCheck() {
        handler.removeCallbacks(usbCheck);
        usbCheckPending = false;
    }

    private void tryLegacyUsbPermission(UsbDevice device) {
        if (Build.VERSION.SDK_INT > 20) {
            legacyUsbPermissionDiagnostic = "跳过旧系统授权：仅适用于 Android 4.4";
            return;
        }
        if (!hasUsbManagementPermission()) {
            legacyUsbPermissionDiagnostic = "跳过旧系统授权：未获得 MANAGE_USB 系统权限";
            Log.w(TAG, legacyUsbPermissionDiagnostic);
            return;
        }
        Log.i(TAG, "检查旧系统 USB 授权原生库");
        if (!BoxCore.isAvailable()) {
            legacyUsbPermissionDiagnostic = "旧系统授权不可用：libnx1 加载失败："
                    + BoxCore.getLoadError();
            Log.e(TAG, legacyUsbPermissionDiagnostic);
            Log.e(TAG, legacyUsbPermissionDiagnostic);
            return;
        }
        try {
            // Match the original app, but trust the framework's permission state, not JNI's return.
            Log.i(TAG, "调用旧系统 JNI USB 授权 BoxCore.stUsb");
            BoxCore.stUsb(device, usbManager);
            legacyUsbPermissionDiagnostic = UsbConnection.hasPermission(usbManager, device)
                    ? "旧系统授权成功：系统已确认 USB 权限"
                    : "旧系统授权未生效：继续申请系统弹窗";
            Log.i(TAG, legacyUsbPermissionDiagnostic);
        } catch (LinkageError | SecurityException exception) {
            legacyUsbPermissionDiagnostic = "旧系统授权失败："
                    + exception.getClass().getSimpleName() + "：" + exception.getMessage();
            Log.e(TAG, legacyUsbPermissionDiagnostic, exception);
            Log.e(TAG, legacyUsbPermissionDiagnostic, exception);
        }
    }

    private boolean hasUsbManagementPermission() {
        return checkPermission(MANAGE_USB, android.os.Process.myPid(), android.os.Process.myUid())
                == PackageManager.PERMISSION_GRANTED;
    }



    boolean isNativeUsbConnected() {
        return connection instanceof NativeUsbConnection;
    }

    /**
     * 连接失败时的可读诊断信息，供「连接详情」直接展示。
     *
     * <p>车机（尤其 Android 4.4）上拿不到 logcat，所以把判定失败所依赖的状态
     * 全部摊开：系统与机型、是否系统应用、USB 设备枚举结果、各条授权路径的
     * 最近结果、当前通道以及原生加密库是否可用。
     */
    String usbDiagnostics() {
        StringBuilder text = new StringBuilder();
        text.append("Android ").append(Build.VERSION.RELEASE)
                .append("（API ").append(Build.VERSION.SDK_INT).append("）")
                .append("\n机型：").append(Build.MODEL);

        boolean systemApp = false;
        try {
            ApplicationInfo info = getPackageManager()
                    .getApplicationInfo(getPackageName(), 0);
            systemApp = (info.flags & (ApplicationInfo.FLAG_SYSTEM
                    | ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0;
        } catch (PackageManager.NameNotFoundException ignored) {
            // 本应用必然已安装，忽略即可
        }
        text.append("\n系统应用：").append(systemApp ? "是" : "否")
                .append("；MANAGE_USB：")
                .append(hasUsbManagementPermission() ? "已授予" : "未授予");

        text.append("\n\nUSB 设备：");
        int found = 0;
        int targets = 0;
        if (usbManager == null) {
            text.append("\n  USB 服务不可用（UsbManager 为空）");
        } else {
            for (UsbDevice device : UsbConnection.devices(usbManager).values()) {
                found++;
                boolean target = isTarget(device);
                if (target) targets++;
                text.append("\n  ")
                        .append(String.format(java.util.Locale.US, "%04X:%04X",
                                device.getVendorId(), device.getProductId()))
                        .append(target ? "（盒子）" : "（非盒子）")
                        .append(device.getDeviceName() == null ? "" : " " + device.getDeviceName())
                        .append(target
                                ? "，权限：" + (UsbConnection.hasPermission(usbManager, device) ? "有" : "无") : "");
            }
        }
        if (found == 0) text.append("\n  系统未枚举到任何 USB 设备");
        else if (targets == 0) text.append("\n  未发现目标盒子（需要 VID 1314，PID 1520/1521）");

        text.append("\n\n当前通道：").append(connection == null
                ? "未连接" : connection.name()
                        + (deviceName == null ? "" : "（" + deviceName + "）"));
        text.append("\n系统授权：").append(usbPermissionDiagnostic);
        text.append("\n旧系统授权：").append(legacyUsbPermissionDiagnostic);
        text.append("\n").append(rootUsbPermissionDiagnostic);
        text.append("\nUSB 协议加密：AES/CFB/NoPadding");
        if (prefs().getInt("night_mode", 2) == 3) {
            text.append("\n大灯联动：").append(mcuReadingValid()
                    ? "MCU " + mcuRawStatus() : "MCU 暂不可用，" + mcuError());
        }
        if (!diagnosticLog.isEmpty()) {
            text.append("\n\n最近诊断记录：");
            for (String line : diagnosticLog) text.append("\n  ").append(line);
        }
        return text.toString();
    }

    void requestRootUsbPermission() {
        if (rootUsbPending) {
            Log.w(TAG, "Root USB authorization already pending");
            setBoxStatus("Root USB：已有请求正在进行，请等待完成");
            return;
        }
        if (!clientVisible) {
            rootUsbPermissionDiagnostic = "Root USB：请在应用前台手动申请";
            setBoxStatus(rootUsbPermissionDiagnostic);
            return;
        }
        UsbDevice target = null;
        for (UsbDevice device : UsbConnection.devices(usbManager).values()) {
            if (!isTarget(device)) continue;
            if (target != null) {
                rootUsbPermissionDiagnostic = "Root USB：检测到多个盒子，请仅连接一个后重试";
                setBoxStatus(rootUsbPermissionDiagnostic);
                return;
            }
            target = device;
        }
        if (target == null) {
            rootUsbPermissionDiagnostic = "Root USB：未检测到支持的 USB 盒子，未执行 su";
            setBoxStatus(rootUsbPermissionDiagnostic);
            return;
        }
        if (UsbConnection.hasPermission(usbManager, target)) {
            rootUsbPermissionDiagnostic = "Root USB：盒子已有 USB 权限，无需执行 su";
            setBoxStatus(rootUsbPermissionDiagnostic);
            connectAttached();
            return;
        }
        UsbDevice requested = target;
        rootUsbPending = true;
        rootUsbPermissionDiagnostic = "Root USB：正在请求，请在 root 管理器中确认（最多 30 秒）";
        setBoxStatus(rootUsbPermissionDiagnostic);
        RootUsbAuthorization.request(this, requested, result -> {
            rootUsbPending = false;
            if (destroyed) return;
            UsbDevice current = UsbConnection.devices(usbManager).get(requested.getDeviceName());
            boolean granted = current != null && current.getVendorId() == requested.getVendorId()
                    && current.getProductId() == requested.getProductId() && UsbConnection.hasPermission(usbManager, current);
            rootUsbPermissionDiagnostic = "Root USB：" + (granted
                    ? "系统已确认 USB 授权" : "未获得 USB 授权") + "\n" + result;
            Log.i(TAG, rootUsbPermissionDiagnostic);
            setBoxStatus(granted ? "盒子：Root USB 授权成功" : "盒子：Root USB 授权失败，请查看连接详情");
            if (granted && clientVisible) {
                permissionRequest = permissionDenied = null;
                connectAttached();
            }
        });
    }

    void retryUsbPermission() {
        if (!clientVisible) {
            Log.w(TAG, "USB permission retry requires a visible Activity");
            setBoxStatus("盒子：请返回应用前台重试 USB 授权");
            return;
        }
        if (connection != null) {
            Log.i(TAG, "USB already connected; permission retry unnecessary");
            return;
        }
        permissionRequest = permissionDenied = null;
        boolean found = false;
        for (UsbDevice device : UsbConnection.devices(usbManager).values()) {
            if (isTarget(device)) found = true;
        }
        if (!found) {
            setBoxStatus("盒子：未检测到支持的 USB 设备，请重新插拔");
            return;
        }
        connectAttached();
    }

    static boolean isTarget(UsbDevice device) {
        return device != null && device.getDeviceName() != null && device.getVendorId() == 0x1314
                && device.getInterfaceCount() <= 3;
    }

    private void openDevice(UsbDevice device) {
        if (connection != null || !isTarget(device)) return;
        try {
            Log.i(TAG, "打开 Android USB 设备");
            connection = UsbConnection.open(usbManager, device);
        } catch (IOException | RuntimeException exception) {
            Log.e(TAG, "Android USB 打开失败，改用原生 USB 通道", exception);
            try {
                // 部分 Android 4.x 车机的框架通道拿不到端点或 claim 失败，
                // 原版应用在这些机器上走的就是 libusb（libconnection）。
                connection = NativeUsbConnection.open(
                        device.getVendorId(), device.getProductId());
            } catch (IOException | RuntimeException | LinkageError fallback) {
                Log.e(TAG, "Android USB 连接初始化失败", exception);
                Log.e(TAG, "Cannot open USB device", exception);
                closeConnection();
                setBoxStatus("盒子：连接失败：" + exception.getMessage()
                        + "；原生通道：" + fallback.getMessage());
                recordDiagnostic("打开 USB 失败 " + device.getDeviceName() + "，等待下一轮检测");
                scheduleUsbCheck();
                return;
            }
        }
        deviceName = device.getDeviceName();
        openedProductId = device.getProductId();
        permissionRequest = permissionDenied = null;
        // 不能沿用搜索设备期间排队的短剩余时间，必须从实际打开成功起算。
        cancelPendingUsbCheck();
        updateBackgroundPolicy();
        setBoxStatus("盒子：等待 USB 设备就绪…");
        recordDiagnostic("已打开 " + connection.name() + " " + deviceName + "，2 秒后复查");
        scheduleUsbCheck();
    }

    private void dispatch(int epoch, Runnable action) {
        handler.post(() -> {
            if (generation == epoch) action.run();
        });
    }

    private void startProtocol() {
        Log.i(TAG, "初始化协议会话及盒子配置");
        int epoch = ++generation;
        // 调试日志：分隔不同会话，并开始每秒汇总高频帧计数
        handler.removeCallbacks(boxFrameFlush);
        appendBoxCommandLine(boxLogTime.format(new java.util.Date()) + "  —— 新会话 ——");
        handler.postDelayed(boxFrameFlush, 1000);
        AudioPlayback sessionPlayback = playback;
        session = new BoxProtocolSession(connection, width, height,
                VideoPreferences.frameRate(prefs()), new BoxProtocolSession.Listener() {
            @Override public void onBoxName(boolean bluetooth, String name) {
                dispatch(epoch, () -> {
                    if (bluetooth) boxBluetoothName = name;
                    else boxWifiName = name;
                    notifyClient();
                });
            }
            @Override public void onStatus(String status) {
                dispatch(epoch, () -> setBoxStatus("盒子：" + status));
            }
            @Override public void onError(String message, Throwable error) {
                dispatch(epoch, () -> {
                    Log.e(TAG, message, error);
                    notifyClient();
                });
            }

            @Override public void onPhoneStatus(String status) {
                dispatch(epoch, () -> {
                    String message = "手机：" + status;
                    if (navCaptureArmed && !message.equals(phoneStatus)) {
                        appendNavigationLog("连接状态", message);
                    }
                    setPhoneStatus(message);
                });
            }
            @Override public void onPhoneDiscoveryChanged() {
                dispatch(epoch, ConnectionService.this::notifyClient);
            }
            @Override public void onPhoneNameChanged() {
                dispatch(epoch, ConnectionService.this::notifyClient);
            }
            @Override public void onPhoneConnectionStarted() {
                dispatch(epoch, ConnectionService.this::startNavCapture);
            }
            @Override public void onPhoneDisconnected() {
                dispatch(epoch, () -> stopNavCapture("手机已断开"));
            }
            @Override public void onVideoFrame(VideoFrame frame) {
                if (!clientVisible) return;
                dispatch(epoch, () -> {
                    if (client != null && clientVisible) client.onVideoFrame(frame);
                });
            }
            @Override public void onDashboardFrame(VideoFrame frame) {
                // 副屏窗口常驻，不受主界面可见性影响；帧直接投递到解码队列，
                // 避免每帧都经主线程 Handler 中转。
                SecondaryScreenOverlay overlay = secondaryScreen;
                if (overlay != null && overlay.isShowing()) {
                    overlay.submitFrame(frame);
                    return;
                }
                dispatch(epoch, () -> {
                    if (generation != epoch) return;
                    if (!prefs().getBoolean(SecondaryScreenOverlay.PREF_ENABLED, false)) return;
                    showSecondaryScreen();
                    SecondaryScreenOverlay created = secondaryScreen;
                    if (created != null && created.isShowing()) created.submitFrame(frame);
                });
            }
            @Override public void onAudioFrame(AudioFrame frame) {
                if (generation == epoch) sessionPlayback.submit(frame);
            }
            @Override public void onAudioStreamStopped(int decodeType, int audioType) {
                if (generation == epoch) sessionPlayback.stopStream(decodeType, audioType);
            }
            @Override public void onMicrophoneStart(int decodeType) {
                dispatch(epoch, () -> startMicrophone(decodeType));
            }
            @Override public void onMicrophoneStop() {
                dispatch(epoch, () -> {
                    microphoneDecodeType = -1;
                    capturingDecodeType = -1;
                    capture.stop();
                    setPhoneStatus("手机：麦克风已停止");
                });
            }
            @Override public void onLinkState(boolean plugged, boolean bluetooth, boolean wifi) {
                dispatch(epoch, () -> {
                    if (plugged && !phonePlugged) {
                        applyAudioGains(prefs());
                        clearNavigationState("手机已连接，等待盒子上报导航数据");
                    }
                    if ((!phonePlugged && plugged) || (!bluetoothLinked && bluetooth)
                            || (!wifiLinked && wifi)) {
                        startNavCapture();
                    } else if (!plugged && !bluetooth && !wifi
                            && (phonePlugged || bluetoothLinked || wifiLinked)) {
                        stopNavCapture("手机链路已断开");
                    }
                    boolean phoneChanged = phonePlugged != plugged;
                    if (phoneChanged) resetVendorKeys();
                    phonePlugged = plugged;
                    bluetoothLinked = bluetooth;
                    wifiLinked = wifi;
                    // 主线程处理拔出通知时，USB 线程可能已经收到了下一部手机的接入包。
                    if (!plugged && phoneChanged && prefs().getBoolean(CarGps.PREF_ENABLED, false)) {
                        carGps.stop("等待 CarPlay 连接");
                    }
                    refreshGpsSharing();
                    if (!plugged) {
                        clearNavigationState("手机未连接，等待导航数据");
                        mediaText.clear();
                        albumCover.clear();
                        pushDashboardText();
                        microphoneDecodeType = -1;
                        capturingDecodeType = -1;
                        capture.stop();
                    }
                    if (phoneChanged) publishS111Music();
                    notifyClient();
                });
            }
            @Override public void onBoxVersion(String version) {
                dispatch(epoch, () -> {
                    boxVersion = version;
                    if (navCaptureArmed) appendNavigationLog("盒子版本", version);
                    notifyClient();
                });
            }
            @Override public void onPairedDevices(
                    java.util.List<BoxProtocolSession.PairedDevice> devices) {
                dispatch(epoch, ConnectionService.this::notifyClient);
            }
            @Override public void onBoxCommand(int command, int payloadLength, int value) {
                recordBoxCommand(command, payloadLength, value);
            }
            @Override public void onFirmwareProgress(int percent) {
                dispatch(epoch, () -> {
                    firmwareProgress = percent;
                    setBoxStatus("盒子：固件升级中 " + percent + "%");
                });
            }
            @Override public void onFirmwareStatus(int status) {
                dispatch(epoch, () -> {
                    firmwareStatus = status;
                    if (status == 1 || status == 5) {
                        firmwareProgress = 0;
                    } else if (status == 2 || status == 6) {
                        firmwareProgress = 100;
                    } else if (status == 3 || status == 7) {
                        firmwareProgress = -1;
                    }
                    setBoxStatus("盒子：固件" + BoxProtocolSession.describeFirmwareStatus(status));
                });
            }
            @Override public void onBoxInfo(String uuid, String manufacturer, String productType,
                                            String firmwareName) {
                dispatch(epoch, () -> {
                    boxUuid = uuid;
                    boxManufacturer = manufacturer;
                    boxProductType = productType;
                    boxFirmwareName = firmwareName;
                    notifyClient();
                });
            }
            @Override public void onNavigationData(String data) {
                dispatch(epoch, () -> recordNavigationData(data));
            }
            @Override public void onNavigationUpdate(org.json.JSONObject data) {
                dispatch(epoch, () -> updateNavigationText(data));
            }
            @Override public void onNavigationStarted() {
                dispatch(epoch, () -> {
                    long now = SystemClock.uptimeMillis();
                    navigationText.markStarted(now);
                    startNavCapture();
                    recordNavCapture("（盒子通知导航开始：CMD 8 / 506）", java.util.Collections.emptyList());
                    pushDashboardText();
                    scheduleNavigationClear(now);
                    if (!navigationText.hasContent()) publishToCluster(now, null);
                });
            }
            @Override public void onMediaUpdate(org.json.JSONObject data) {
                dispatch(epoch, () -> updateMediaText(data));
            }
            @Override public void onAlbumCover(byte[] packet) {
                dispatch(epoch, () -> {
                    if (phonePlugged && !destroyed) albumCover.receive(packet);
                });
            }
            @Override public void onIncomingCallChanged(BoxProtocolSession.IncomingCall call) {
                dispatch(epoch, () -> incomingCallOverlay.onCallChanged(call));
            }
            @Override public void onCallerInfo(String name, String number) {
                dispatch(epoch, () -> incomingCallOverlay.updateCaller(name, number));
            }
            @Override public void onNavigationEnded() {
                dispatch(epoch, () -> {
                    long now = SystemClock.uptimeMillis();
                    navigationText.markEnded(now);
                    publishToCluster(now, "（盒子通知导航结束：CMD 8 / 507）");
                    pushDashboardText();
                    scheduleNavigationClear(now);
                });
            }
            @Override public void onHostUiRequested() {
                dispatch(epoch, () -> {
                    if (client != null && clientVisible) {
                        client.onHostUiRequested();
                    } else {
                        Log.w(TAG, "CarPlay host UI request ignored: no visible Activity");
                    }
                });
            }
            @Override public void onProtocolReady() {
                dispatch(epoch, () -> {
                    recordDiagnostic("USB 握手完成 " + deviceName);
                    refreshGpsSharing();
                });
            }
            @Override public void onSessionEnded() {
                dispatch(epoch, () -> {
                    String failure = boxStatus;
                    recordDiagnostic("USB 会话结束 " + deviceName + "，" + failure);
                    closeConnection();
                    setBoxStatus(failure);
                    scheduleUsbCheck();
                });
            }
            @Override public void onDiagnostic(String message) {
                dispatch(epoch, () -> recordDiagnostic(message));
            }
        });
        session.setPhoneDiscoveryVisible(clientVisible);
        refreshSettings();
        session.start();
        Log.i(TAG, "协议线程已启动，准备汽车图标");
        syncCarLogo();
        notifyClient();
    }

    /**
     * 把固件镜像下发给盒子。盒子随后通过 177/187 回报进度与结果，
     * 进度会经 {@link #firmwareProgress} / {@link #firmwareStatus} 暴露给界面。
     */
    boolean sendFirmwareImage(byte[] image) {
        BoxProtocolSession current = session;
        if (current == null) {
            setBoxStatus("盒子：未连接，无法下发固件");
            return false;
        }
        firmwareProgress = 0;
        firmwareStatus = 0;
        notifyClient();
        return current.sendFirmwareImage(image);
    }

    /**
     * 主动要求盒子重启（{@code CMD_BOX_REBOOT} 206）。
     *
     * <p>固件升级成功后由协议层自动调用；设置页也提供手动入口，
     * 用于盒子卡死或需要验证命令是否生效的场景。
     */
    boolean rebootBox() {
        BoxProtocolSession current = session;
        if (current == null) {
            setBoxStatus("盒子：未连接，无法发送重启指令");
            return false;
        }
        // 升级过程中（187=1/5）重启盒子会损坏固件，必须拦住。
        if (firmwareStatus == 1 || firmwareStatus == 5) {
            setBoxStatus("盒子：固件升级中，不能重启");
            return false;
        }
        return current.rebootBox();
    }

    /** 盒子上报的已配对手机列表，供配对设备管理使用。 */
    java.util.List<BoxProtocolSession.PairedDevice> pairedDevices() {
        BoxProtocolSession current = session;
        if (current == null) {
            return java.util.Collections.emptyList();
        }
        return current.getPairedDevices();
    }

    /**
     * 从盒子的已配对列表里删除一台手机（{@code CMD_BLUETOOTH_PAIR_LIST} 18 回写）。
     *
     * @param mac 目标手机的蓝牙地址
     */
    boolean removePairedDevice(String mac) {
        BoxProtocolSession current = session;
        if (current == null) {
            setBoxStatus("盒子：未连接，无法修改配对列表");
            return false;
        }
        return current.removePairedDevice(mac);
    }

    /**
     * 要求盒子断开当前连接的手机（{@code CMD_MANUAL_DISCONNECT} 15）。
     *
     * 通过命令 15 断开当前手机。
     */
    boolean manualDisconnectPhone() {
        BoxProtocolSession current = session;
        if (current == null) {
            setBoxStatus("盒子：未连接，无法断开手机");
            return false;
        }
        return current.requestManualDisconnect();
    }

    void previewIncomingCall() {
        if (session != null && session.hasActiveCall()) {
            android.widget.Toast.makeText(this, "请在通话结束后测试", android.widget.Toast.LENGTH_SHORT).show();
            return;
        }
        incomingCallOverlay.preview();
    }

    // ---- 副屏悬浮窗 ----

    /** 按设置开关与悬浮窗权限决定副屏窗口是否显示。 */
    private void updateSecondaryScreen() {
        if (destroyed) {
            return;
        }
        if (!prefs().getBoolean(SecondaryScreenOverlay.PREF_ENABLED, false)) {
            hideSecondaryScreen();
            return;
        }
        if (!AndroidCompat.canDrawOverlays(this)) {
            Log.w(TAG, "副屏悬浮窗已开启，但缺少「显示在其他应用上层」权限");
            hideSecondaryScreen();
            return;
        }
        showSecondaryScreen();
    }

    private void showSecondaryScreen() {
        if (destroyed) {
            return;
        }
        if (secondaryScreen == null) {
            secondaryScreen = new SecondaryScreenOverlay(this, new SecondaryScreenOverlay.WindowListener() {
                @Override public void onCloseRequested() {
                    prefs().edit().putBoolean(SecondaryScreenOverlay.PREF_ENABLED, false).apply();
                    hideSecondaryScreen();
                    notifyClient();
                }

            });
        }
        if (!secondaryScreen.isShowing()) {
            secondaryScreen.show();
        }
        // 窗口刚显示时把当前导航/歌词文字补上
        pushDashboardText();
    }

    private void hideSecondaryScreen() {
        SecondaryScreenOverlay current = secondaryScreen;
        if (current != null && current.isShowing()) {
            current.hide();
        }
    }


    /** 设置页切换副屏开关后调用。 */
    void refreshSecondaryScreen() {
        updateSecondaryScreen();
    }

    /** 设置页切换副屏大小档位后调用；手动拖动缩放过的宽度会被预设覆盖。 */
    void applySecondaryScreenScale() {
        updateSecondaryScreen();
        SecondaryScreenOverlay current = secondaryScreen;
        if (current != null && current.isShowing()) {
            current.applyScale(prefs().getInt(SecondaryScreenOverlay.PREF_SCALE, 1));
        }
    }

    void syncCarLogo() {
        BoxProtocolSession current = session;
        if (current == null) return;
        new Thread(() -> {
            try {
                CarLogoUpload.send(this, current, EditionPreferences.carLogo(prefs()));
            } catch (IOException | org.json.JSONException exception) {
                Log.e(TAG, "Cannot upload car logo", exception);
                Log.e(TAG, "读取或上传汽车图标失败", exception);
                handler.post(() -> {
                    if (session == current) setBoxStatus("盒子：读取汽车图标失败：" + exception.getMessage());
                });
            }
        }, "autoplay-car-logo-prepare").start();
    }

    private void applyAudioGains(SharedPreferences prefs) {
        playback.setOutputGain(prefs.getInt("audio_output_gain", 100) / 100f);
        int navigationGain = prefs.getInt("navigation_media_gain", 100);
        playback.setNavigationMediaGain(Math.max(0, Math.min(100, navigationGain)) / 100f);
        capture.setGainDb(prefs.getInt("mic_gain_db", 0));
    }

    void refreshSettings() {
        SharedPreferences prefs = prefs();
        refreshGpsSharing();
        setAlbumCoverEnabled(prefs.getBoolean(S111AlbumCover.PREF_ENABLED, true));
        fullCluster.setEnabled(prefs.getBoolean(FullClusterNavigation.PREF_ENABLED, false));
        boolean headlightLinked = prefs.getInt("night_mode", 2) == 3;
        if (headlightLinked) headlightNightMode.start(vehicleWorker);
        else headlightNightMode.stop();
        applyAudioGains(prefs);
        updateMediaSession();
        BoxProtocolSession current = session;
        if (current == null) return;
        // 连接模式固定自动；麦克风固定使用汽车麦克风；驾驶方向固定左舵。
        current.setAutoConnectEnabled(true);
        current.setNightMode(currentNightSetting());
        current.setMicSource(0);
        current.setAutoPlayMusic(prefs.getBoolean(PREF_AUTO_PLAY_MUSIC, true));
        current.setRebootAfterUpgrade(EditionPreferences.rebootAfterUpgrade(prefs));
        // 副屏窗口与协议无关，连接建立后按开关恢复。
        updateSecondaryScreen();
        // 调试日志窗口同样按开关恢复，不依赖连接状态
        updateBoxLogOverlay();
        List<BoxSetting> settings = new ArrayList<>();
        settings.add(BoxSetting.dashboardInfo());
        settings.add(BoxSetting.integer("drivePosition", 0));
        if (prefs.contains("media_delay")) settings.add(BoxSetting.integer("mediaDelay", prefs.getInt("media_delay", 0)));
        if (prefs.contains("dock_position")) settings.add(BoxSetting.integer("DockPosition", prefs.getInt("dock_position", 0)));
        current.setScreenDpi(VideoPreferences.dpi(prefs, width, height));
        if (prefs.contains("box_bt_name")) settings.add(BoxSetting.name(true, prefs.getString("box_bt_name", "")));
        if (prefs.contains("box_wifi_name")) settings.add(BoxSetting.name(false, prefs.getString("box_wifi_name", "")));
        if (prefs.contains("wifi_band")) settings.add(BoxSetting.wifiBand(prefs.getInt("wifi_band", 1) == 1));
        settings.add(BoxSetting.audioTransfer(false));
        settings.add(BoxSetting.integer("UseBTPhone", 0));
        current.setBoxSettings(settings);
    }

    private final CarGps carGps = new CarGps(this, handler, this::onGpsStatusChanged);
    private final BroadcastReceiver gpsProviderReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (prefs().getBoolean(CarGps.PREF_ENABLED, false)) refreshGpsSharing();
        }
    };

    private void onGpsStatusChanged() {
        if (client != null && clientVisible) client.onGpsStatusChanged();
    }

    SettingsScreens.CheckResult gpsStatus() {
        return new SettingsScreens.CheckResult(carGps.fixed(), carGps.status());
    }

    void refreshGpsSharing() {
        boolean enabled = prefs().getBoolean(CarGps.PREF_ENABLED, false);
        String unavailable = !enabled ? "未开启共享"
                : !CarGps.permitted(this) ? "未授予精确定位权限"
                : !carGps.providerEnabled() ? "请开启车机 GPS 定位" : null;
        BoxProtocolSession current = session;
        if (current != null) current.setGpsEnabled(unavailable == null);
        if (unavailable == null && (current == null || !current.carPlayConnected())) {
            unavailable = "等待 CarPlay 连接";
        }
        if (unavailable != null) {
            carGps.stop(unavailable);
            if (gpsForeground && !destroyed) promoteToForeground(false);
            return;
        }
        if (Build.VERSION.SDK_INT >= 29 && !gpsForeground) {
            if (clientVisible && foreground) promoteToForeground(true);
            if (!gpsForeground) {
                carGps.stop("请在前台打开应用以启用定位");
                return;
            }
        }
        carGps.start(current);
    }

    private int currentNightSetting() {
        int mode = prefs().getInt("night_mode", 2);
        if (mode == 3) return headlightNightMode.currentSetting();
        // 设置页只保留「跟随手机」与「大灯联动」；历史值 0/1（开/关）统一按跟随手机处理。
        return -1;
    }

    private void onHeadlightEvent(String message) {
        recordDiagnostic(message);
        if (client != null && clientVisible) client.onHeadlightStatusChanged();
    }

    private void onHeadlightChanged() {
        if (destroyed || prefs().getInt("night_mode", 2) != 3) return;
        BoxProtocolSession current = session;
        if (current != null) current.setNightMode(headlightNightMode.currentSetting());
    }

    void retryMicrophone() {
        if (microphoneDecodeType > 0) startMicrophone(microphoneDecodeType);
    }

    private void startMicrophone(int decodeType) {
        microphoneDecodeType = decodeType;
        if (session == null || decodeType < 1) return;
        if (!prefs().getBoolean("microphone_enabled", true)) {
            setPhoneStatus("手机：麦克风回传已关闭");
            return;
        }
        if (capturingDecodeType == decodeType) return;
        if (!AndroidCompat.hasMicrophone(this)) {
            setPhoneStatus("手机：等待麦克风权限，请返回 PlayAuto 授权");
            if (client != null && clientVisible) client.onMicrophonePermissionNeeded();
            return;
        }
        if (foreground && clientVisible && !microphoneForeground) promoteToForeground();
        if (!clientVisible && Build.VERSION.SDK_INT >= 30 && !microphoneForeground) {
            setPhoneStatus("手机：后台麦克风不可用，请返回 PlayAuto");
            return;
        }
        try {
            BoxProtocolSession microphoneSession = session;
            capture.start(decodeType, (format, data) -> {
                BoxProtocolSession current = session;
                if (current != null && current == microphoneSession) current.sendMicrophonePcm(format, data);
            });
            capturingDecodeType = decodeType;
            setPhoneStatus("手机：麦克风正在向盒子传输");
        } catch (IOException | IllegalArgumentException | IllegalStateException | SecurityException exception) {
            capturingDecodeType = -1;
            Log.e(TAG, "Cannot start microphone", exception);
            setPhoneStatus("手机：无法启动麦克风：" + exception.getMessage());
        }
    }

    boolean sendMediaCommand(int command) {
        BoxProtocolSession current = session;
        return current != null && current.sendMediaCommand(SteeringProtocol.playbackAction(command));
    }

    private int lastSteeringCommand = -1;
    private String lastSteeringSource = "";
    private long lastSteeringTime;

    synchronized boolean sendSteeringCommand(int command, String source) {
        long now = android.os.SystemClock.elapsedRealtime();
        int canonical = command == 204 ? 10002 : command == 205 ? 10001 : command;
        if (canonical == lastSteeringCommand && !source.equals(lastSteeringSource)
                && now - lastSteeringTime < 350) {
            Log.i("AutoPlayKeys", "Duplicate steering event suppressed: " + source);
            return true;
        }
        Log.i(TAG, "方控来源=" + source + "，原始动作=" + command
                + "，分发动作=" + canonical + "，长安协议=true");
        if (!sendMediaCommand(canonical)) {
            Log.w("AutoPlayKeys", "Steering command rejected: " + source + " action=" + command);
            return false;
        }
        lastSteeringCommand = canonical;
        lastSteeringSource = source;
        lastSteeringTime = now;
        return true;
    }

    int mediaCommand(int keyCode) {
        return mediaCommand(keyCode, false);
    }

    /**
     * 查询按键对应的功能号。
     *
     * @param longPress {@code true} 查询长按绑定；内置默认行为只提供单击
     * @return 功能号；无对应行为时为 -1
     */
    int mediaCommand(int keyCode, boolean longPress) {
        int learned = SteeringProtocol.androidCommand(prefs(), keyCode, longPress);
        if (learned >= 0) return learned;
        // 内置默认只定义单击语义，长按必须由用户显式学习。
        if (longPress) return -1;
        // 音量键不再默认映射到上一曲/下一曲；如需该行为，请在「方控学习」中显式绑定。
        switch (keyCode) {
            case KeyEvent.KEYCODE_MEDIA_PLAY: return 201;
            case KeyEvent.KEYCODE_MEDIA_PAUSE: return 202;
            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE: return 203;
            case KeyEvent.KEYCODE_MEDIA_NEXT: return 204;
            case KeyEvent.KEYCODE_MEDIA_PREVIOUS: return 205;
            default: return -1;
        }
    }

    void updateMediaSession() {
        if (mediaSession != null) mediaSession.setActive(phonePlugged);
    }

    private void setBoxStatus(String status) {
        boxStatus = status;
        notifyClient();
    }

    private final java.util.ArrayDeque<String> diagnosticLog = new java.util.ArrayDeque<>();
    /** 连接与原车状态留档，供连接详情和诊断日志使用。 */
    void recordDiagnostic(String message) {
        String line = new java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US)
                .format(new java.util.Date()) + "  " + message;
        diagnosticLog.addLast(line);
        while (diagnosticLog.size() > 20) diagnosticLog.removeFirst();
        Log.i(TAG, "诊断：" + message);
    }

    // ---- 盒子指令日志（调试窗口） ----

    /** 日志保留条数，与导航日志一致量级，避免长时间运行吃内存。 */
    private static final int MAX_BOX_COMMAND_LOG = 200;
    /** 最新一条在最前。只在主线程读写。 */
    private final java.util.ArrayDeque<String> boxCommandLog = new java.util.ArrayDeque<>();
    /** 高频帧计数：视频 6 / 音频 7 / 副屏 44，每秒汇总一行。 */
    private final java.util.concurrent.atomic.AtomicInteger videoFrameCount =
            new java.util.concurrent.atomic.AtomicInteger();
    private final java.util.concurrent.atomic.AtomicInteger audioFrameCount =
            new java.util.concurrent.atomic.AtomicInteger();
    private final java.util.concurrent.atomic.AtomicInteger dashboardFrameCount =
            new java.util.concurrent.atomic.AtomicInteger();
    private final java.text.SimpleDateFormat boxLogTime =
            new java.text.SimpleDateFormat("HH:mm:ss.SSS", java.util.Locale.ROOT);
    private final Runnable boxFrameFlush = this::flushBoxFrameCounts;
    /**
     * 记录一条盒子→主机命令。
     *
     * <p>在协议线程调用。视频/音频/副屏帧只累加计数，由
     * {@link #flushBoxFrameCounts()} 每秒汇总成一行，避免日志刷屏。
     */
    private void recordBoxCommand(int command, int payloadLength, int value) {
        switch (command) {
            case 6:
                videoFrameCount.incrementAndGet();
                return;
            case 7:
                audioFrameCount.incrementAndGet();
                return;
            case 44:
                dashboardFrameCount.incrementAndGet();
                return;
            default:
                break;
        }
        // 时间格式化与环形缓冲都只在主线程做（SimpleDateFormat 非线程安全）
        handler.post(() -> appendBoxCommandLine(formatBoxCommand(command, payloadLength, value)));
    }

    private String formatBoxCommand(int command, int payloadLength, int value) {
        String name = BoxProtocolSession.describeCommand(command);
        StringBuilder line = new StringBuilder().append(boxLogTime.format(new java.util.Date()))
                .append("  ").append(command);
        if (name == null) {
            line.append("  未知命令");
        } else {
            line.append("  ").append(name);
        }
        line.append("  ").append(payloadLength).append(" B");
        if (value >= 0) line.append("  值=").append(value);
        return line.toString();
    }

    /** 每秒把三类高频帧的计数写成一行；无计数时跳过。 */
    private void flushBoxFrameCounts() {
        if (destroyed) return;
        int video = videoFrameCount.getAndSet(0);
        int audio = audioFrameCount.getAndSet(0);
        int dashboard = dashboardFrameCount.getAndSet(0);
        StringBuilder line = new StringBuilder();
        if (video > 0) line.append("6 CMD_VIDEO_FRAME ×").append(video).append(" 帧");
        if (audio > 0) {
            if (line.length() > 0) line.append("；");
            line.append("7 CMD_AUDIO_FRAME ×").append(audio).append(" 帧");
        }
        if (dashboard > 0) {
            if (line.length() > 0) line.append("；");
            line.append("44 CMD_DASHBOARD_FRAME ×").append(dashboard).append(" 帧");
        }
        if (line.length() > 0) {
            String text = boxLogTime.format(new java.util.Date()) + "  " + line;
            appendBoxCommandLine(text);
        }
        // 只在会话存活时继续排下一次汇总
        if (!destroyed && session != null) handler.postDelayed(boxFrameFlush, 1000);
    }

    /** 追加一行并刷新日志窗口/界面。必须在主线程调用。 */
    private void appendBoxCommandLine(String line) {
        boxCommandLog.addFirst(line);
        while (boxCommandLog.size() > MAX_BOX_COMMAND_LOG) boxCommandLog.removeLast();
        BoxLogOverlay overlay = boxLogOverlay;
        if (overlay != null && overlay.isShowing()) {
            overlay.setText(boxCommandLogText());
        }
        if (client != null) client.onBoxCommandLogChanged();
    }

    /** 日志文本，最新在前；日志窗口和设置页共用。 */
    String boxCommandLogText() {
        if (boxCommandLog.isEmpty()) return "等待盒子上报指令…";
        StringBuilder text = new StringBuilder();
        for (String line : boxCommandLog) {
            if (text.length() > 0) text.append('\n');
            text.append(line);
        }
        return text.toString();
    }

    void clearBoxCommandLog() {
        handler.post(() -> {
            boxCommandLog.clear();
            videoFrameCount.set(0);
            audioFrameCount.set(0);
            dashboardFrameCount.set(0);
            BoxLogOverlay overlay = boxLogOverlay;
            if (overlay != null && overlay.isShowing()) overlay.setText(boxCommandLogText());
            if (client != null) client.onBoxCommandLogChanged();
        });
    }

    // ---- 盒子指令日志悬浮窗 ----

    private void updateBoxLogOverlay() {
        if (destroyed) {
            return;
        }
        if (!prefs().getBoolean(BoxLogOverlay.PREF_ENABLED, false)) {
            hideBoxLogOverlay();
            return;
        }
        if (!AndroidCompat.canDrawOverlays(this)) {
            Log.w(TAG, "盒子指令日志已开启，但缺少「显示在其他应用上层」权限");
            hideBoxLogOverlay();
            return;
        }
        showBoxLogOverlay();
    }

    private void showBoxLogOverlay() {
        if (destroyed) {
            return;
        }
        if (boxLogOverlay == null) {
            boxLogOverlay = new BoxLogOverlay(this, new BoxLogOverlay.WindowListener() {
                @Override public void onCloseRequested() {
                    prefs().edit().putBoolean(BoxLogOverlay.PREF_ENABLED, false).apply();
                    hideBoxLogOverlay();
                    notifyClient();
                }

                @Override public void onClearRequested() {
                    clearBoxCommandLog();
                }
            });
        }
        if (!boxLogOverlay.isShowing()) {
            boxLogOverlay.show();
        }
        boxLogOverlay.setText(boxCommandLogText());
    }

    private void hideBoxLogOverlay() {
        BoxLogOverlay current = boxLogOverlay;
        if (current != null && current.isShowing()) {
            current.hide();
        }
    }

    /** 设置页切换「盒子指令日志」开关后调用。 */
    void refreshBoxLogOverlay() {
        updateBoxLogOverlay();
    }

    /** 最近一次 MCU 采集是否取得了有效灯光值。 */
    boolean mcuReadingValid() {
        return headlightNightMode.mcuAvailable();
    }

    /** 当前 MCU 绑定或读数失败的原因。 */
    String mcuError() {
        return headlightNightMode.bindError();
    }

    /** 最近一次读到的灯光原始值，供环境检测显示。 */
    String mcuRawStatus() {
        return headlightNightMode.lastRawStatus();
    }

    private void setPhoneStatus(String status) {
        phoneStatus = status;
        notifyClient();
    }

    private final java.util.ArrayDeque<String> navigationLog = new java.util.ArrayDeque<>();
    private final NavigationText navigationText = new NavigationText();
    private final MediaText mediaText = new MediaText();
    /**
     * 盒子导航数据 → 原车仪表广播的自动桥接。
     *
     * <p>与设置页手工调试共用同一份 {@link ClusterNavi} 状态机，所以在调试页
     * 手动发过 ① 之后，自动逻辑会直接续着发 ②③ 而不会重复发 ①。
     */
    private final ClusterNavi clusterNavi = new ClusterNavi();
    private final ClusterNaviBridge clusterNaviBridge = new ClusterNaviBridge(clusterNavi);
    private final ExecutorService vehicleWorker = Executors.newSingleThreadExecutor();
    private final FullClusterNavigation fullCluster = new FullClusterNavigation(handler, vehicleWorker,
            new FullClusterNavigation.Mcu(), this::onFullClusterResult);
    private final Object clusterBroadcastToken = new Object();
    private long clusterMergeDeadline;
    /** 只保留末包用于日志，发送时从 navigationText 读取合并后的最新状态。 */
    private String pendingClusterJson;
    private final Runnable clusterRefresh = () ->
            publishToCluster(SystemClock.uptimeMillis(), pendingClusterJson);

    // ---- 导航对照日志（盒子原始 JSON ↔ 实际发往仪表的报文） ----

    /** 对照日志保留条数；每个条目已包含盒子 JSON + 仪表报文，够排查一个完整路口。 */
    private static final int MAX_NAV_CAPTURE_LOG = 200;
    /** 最新一条在最前。只在主线程读写。 */
    private final java.util.ArrayDeque<String> navCaptureLog = new java.util.ArrayDeque<>();
    /** 从首次检测到手机连接或回连请求起记录，直到手机链路结束。 */
    private boolean navCaptureArmed;
    /** 对照条目序号，便于把盒子包与仪表报文配对。 */
    private long navCaptureSeq;
    private final java.text.SimpleDateFormat navCaptureTime =
            new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", java.util.Locale.ROOT);

    /**
     * 导航结束防抖后的统一刷新：副屏文字 + 仪表收尾。
     *
     * <p>盒子经常不发 507，{@code NaviStatus=0} 也可能被防抖吞掉，所以「确认结束」
     * 要落在这个防抖回调上，光靠新数据包到达是等不到的（盒子停了就再也没有包）。
     */
    private final Runnable dashboardTextRefresh = () -> {
        long now = SystemClock.uptimeMillis();
        publishToCluster(now, null);
        pushDashboardText();
        scheduleNavigationClear(now);
    };

    private void scheduleNavigationClear(long now) {
        handler.removeCallbacks(dashboardTextRefresh);
        if (navigationText.endPending()) {
            handler.postDelayed(dashboardTextRefresh, navigationText.endClearDelay(now));
        }
    }
    /** 上一次推送到副屏的文字摘要，只在变化时记日志。 */
    private String lastDashboardTextLog = "";

    private void clearNavigationState(String message) {
        // 盒子断开或换了一轮手机会话：先把仪表上的导航收掉，避免永远停在最后一个图标
        finishClusterNavi();
        navigationText.clear(message);
        pushDashboardText();
    }

    /**
     * ④ 结束仪表导航（幂等，未开始时是空操作）。
     *
     * <p>盒子断开（拔线、USB 抖动、会话异常结束）时必须调用：仪表那边没人告诉它
     * 导航结束了，会永远停在最后一个图标和距离上。
     *
     * <p>留下一个假图标比多发一条广播更糟，而且这条广播只在确实处于导航中
     *（{@link ClusterNaviBridge#isActive()}）时才真正发出。
     */
    void finishClusterNavi() {
        handler.removeCallbacks(dashboardTextRefresh);
        cancelClusterRefresh();
        fullCluster.end();
        List<ClusterNavi.Message> messages = clusterNaviBridge.onNavigationEnded();
        sendClusterMessages(messages, "结束导航（会话结束）");
        if (!messages.isEmpty()) recordNavCapture(null, messages);
    }

    // ---- 导航对照日志 ----

    private void startNavCapture() {
        if (navCaptureArmed) return;
        navCaptureArmed = true;
        appendNavigationLog("连接", "开始连接手机"
                + (boxVersion == null ? "" : "，盒子固件 " + boxVersion));
    }

    private void stopNavCapture(String reason) {
        if (!navCaptureArmed) return;
        finishClusterNavi();
        appendNavigationLog("连接", reason);
        navCaptureArmed = false;
    }

    private void appendNavigationLog(String label, String text) {
        String entry = navCaptureTime.format(new java.util.Date()) + " [" + label + "]\n" + text;
        NavigationLogFile file = new NavigationLogFile(getFilesDir());
        NavigationLogFile.IO.execute(() -> {
            try {
                file.append(entry);
            } catch (java.io.IOException exception) {
                Log.e(TAG, "无法保存导航日志", exception);
            }
        });
    }

    /** 记录盒子 JSON 和仪表报文的对照，供诊断和导出。 */
    private void recordNavCapture(String boxJson, java.util.List<ClusterNavi.Message> messages) {
        if (!navCaptureArmed || (boxJson == null && (messages == null || messages.isEmpty()))) return;
        StringBuilder text = new StringBuilder();
        text.append('[').append(++navCaptureSeq).append("] ")
                .append(navCaptureTime.format(new java.util.Date()));
        text.append("\n盒子：").append(boxJson == null ? "（本包未带导航字段）" : boxJson);
        if (messages == null || messages.isEmpty()) {
            text.append("\n仪表：（本拍无广播）");
        } else {
            text.append("\n仪表：");
            for (ClusterNavi.Message message : messages) {
                Object icon = message.extras.get("navigation_id");
                if (icon != null) {
                    text.append(icon).append(" ← ");
                    break;
                }
            }
            text.append(maneuverSummary());
            for (ClusterNavi.Message message : messages) {
                text.append("\n    ").append(ClusterNavi.summary(message));
            }
        }
        navCaptureLog.addFirst(text.toString());
        if (messages != null && !messages.isEmpty()) {
            appendNavigationLog("仪表报文", text.toString());
        }
        while (navCaptureLog.size() > MAX_NAV_CAPTURE_LOG) navCaptureLog.removeLast();
    }

    /** 当前解析出的转向 + 图标，带进对照日志，便于和盒子原始字段比对。 */
    private String maneuverSummary() {
        return navigationText.debugLine();
    }

    private BoxModel boxModel() {
        return BoxModel.fromFirmwareVersion(boxVersion);
    }

    /** 导航对照日志文本（最新在前）；开始导航后才有内容。 */
    String navCaptureLogText() {
        if (navCaptureLog.isEmpty()) {
            return navCaptureArmed
                    ? "正在记录，等待盒子下发导航数据（CMD 42 / 200）…"
                    : "等待手机连接。连接开始后自动记录导航数据和仪表报文。";
        }
        StringBuilder text = new StringBuilder();
        for (String entry : navCaptureLog) {
            if (text.length() > 0) text.append("\n\n");
            text.append(entry);
        }
        return text.toString();
    }

    private void updateNavigationText(org.json.JSONObject data) {
        long now = SystemClock.uptimeMillis();
        startNavCapture();
        navigationText.update(data, now);
        pushDashboardText();
        if (!navigationText.shouldShow(now) || navigationText.endPending()
                || navigationText.destinationReached() || navigationText.isReplanning()) {
            publishToCluster(now, data.toString());
        } else {
            // 等同一个路口的增量包到齐。连续来包时最多等两个窗口，避免一直推迟。
            if (clusterMergeDeadline == 0L) clusterMergeDeadline = now + 2 * CLUSTER_MERGE_MS;
            handler.removeCallbacks(clusterRefresh);
            pendingClusterJson = data.toString();
            handler.postAtTime(clusterRefresh, Math.min(now + CLUSTER_MERGE_MS, clusterMergeDeadline));
        }
        scheduleNavigationClear(now);
    }

    private void cancelClusterRefresh() {
        handler.removeCallbacks(clusterRefresh);
        clusterMergeDeadline = 0L;
        pendingClusterJson = null;
    }

    /** 把当前导航状态同步给原车仪表（①②③④ 由 {@link ClusterNaviBridge} 决定）。 */
    private void publishToCluster(long now, String source) {
        cancelClusterRefresh();
        // 先判「确认结束」：否则下面的 update 会先补一条 ①，紧接着又被 ④ 收掉，
        // 形成 ①→④ 抖动。
        navigationText.expireEnd(now);
        if (!navigationText.shouldShow(now)) {
            fullCluster.end();
            java.util.List<ClusterNavi.Message> messages = clusterNaviBridge.onNavigationEnded();
            sendClusterMessages(messages, "导航结束");
            recordNavCapture(source, messages);
            return;
        }
        // 结束防抖期间保留已显示的转向，不能将队列中旧路线的更新重新发出。
        if (navigationText.endPending() && !navigationText.isArrivalInstruction()) {
            fullCluster.cancelPending();
            recordNavCapture(source, java.util.Collections.emptyList());
            return;
        }
        java.util.List<ClusterNavi.Message> messages =
                clusterNaviBridge.onNavigationUpdate(navigationText, boxModel(), now);
        if (clusterNaviBridge.retryAt() > now) {
            // 无需等下一包唤醒。若期间又有变化，合并定时器会替换本次补发。
            pendingClusterJson = source;
            handler.postAtTime(clusterRefresh, clusterNaviBridge.retryAt());
            return;
        }
        sendClusterMessages(messages, "自动同步");
        if (fullCluster.enabled() && !messages.isEmpty()) {
            // 等待 ①、②、③ 按原有间隔发出。即使 MCU 不可用也不改变普通广播。
            clusterNaviBridge.sendFullUpdate(fullCluster, navigationText, 3 * CLUSTER_BROADCAST_GAP_MS);
        }
        recordNavCapture(source, messages);
    }

    void setFullClusterEnabled(boolean enabled) {
        fullCluster.setEnabled(enabled);
    }

    void testFullCluster(int iconId, int distance, int meters, int seconds) {
        fullCluster.update(iconId, distance, meters, seconds, false, true, CLUSTER_BROADCAST_GAP_MS);
    }

    void endFullClusterTest() {
        fullCluster.end();
    }

    private void onFullClusterResult(String message, boolean manual, boolean diagnostic) {
        if (destroyed) return;
        if (diagnostic) recordDiagnostic("完整仪表导航 · " + message);
        if (!manual && navCaptureArmed) appendNavigationLog("完整仪表导航", message);
        if (manual) android.widget.Toast.makeText(this, message, android.widget.Toast.LENGTH_LONG).show();
    }

    /**
     * 发送一批仪表广播。
     *
     * <p>{@code putExtra} 必须传<b>基本类型 int</b>：传装箱的 {@code Integer} 会走
     * {@code Serializable} 重载，原车用 {@code getIntExtra} 读会拿到默认值，
     * 表现为「发出去了但没反应」（规范 §2.2）。
     */
    private void sendClusterMessages(List<ClusterNavi.Message> messages, String reason) {
        if (messages.isEmpty()) {
            return;
        }
        // 断开时取消尚未发出的 ②③，避免在 ④ 之后又写回旧转向。
        boolean stopping = ClusterNavi.ACT_STOPPED.equals(messages.get(0).action);
        if (stopping) handler.removeCallbacksAndMessages(clusterBroadcastToken);
        StringBuilder text = new StringBuilder();
        String previousAction = null;
        long delay = 0L;
        for (ClusterNavi.Message message : messages) {
            // 不同 Action 会进入**不同的**原车接收器（① ③ → DualScreenService/TDualService，
            // ② → TDualService），而 Android 不保证跨接收器的分发顺序。
            // 若 ① 被排到 ③ 之后处理，原车会把刚提交的箭头重置成默认值，
            // 现象就是「图标一直显示直行」。用一个很小的间隔把顺序钉住。
            if (previousAction != null && !previousAction.equals(message.action)) {
                delay += CLUSTER_BROADCAST_GAP_MS;
            }
            previousAction = message.action;
            text.append(message).append('\n');

            android.content.Intent intent = new android.content.Intent(message.action);
            for (java.util.Map.Entry<String, Object> entry : message.extras.entrySet()) {
                Object value = entry.getValue();
                if (value instanceof Integer) {
                    intent.putExtra(entry.getKey(), ((Integer) value).intValue());
                } else {
                    intent.putExtra(entry.getKey(), String.valueOf(value));
                }
            }
            if (delay == 0L) {
                sendOneClusterBroadcast(intent, message.action);
            } else {
                handler.postAtTime(() -> sendOneClusterBroadcast(intent, message.action),
                        stopping ? null : clusterBroadcastToken, SystemClock.uptimeMillis() + delay);
            }
        }
        Log.i("AutoPlayClusterNavi", reason + " → " + text);
    }

    /** 发送一条仪表广播；同时写 logcat，便于单独看跨接收器的先后。 */
    private void sendOneClusterBroadcast(android.content.Intent intent, String action) {
        try {
            sendBroadcast(intent);
        } catch (RuntimeException exception) {
            Log.e(TAG, "仪表导航广播失败：" + action, exception);
        }
    }

    /**
     * 共享的仪表导航状态机。
     *
     * <p>设置页的「仪表导航调试」用它发手工报文，自动桥接用同一实例，
     * 避免手工点过 ① 之后自动逻辑又重复发一次 ①。
     */
    ClusterNavi clusterNavi() {
        return clusterNavi;
    }

    private void updateMediaText(org.json.JSONObject data) {
        String previous = mediaText.song();
        mediaText.update(data);
        // 初次接收时图片有可能先于歌名抵达。歌词、进度、暂停更新都保留当前封面。
        if (!previous.isEmpty() && !previous.equals(mediaText.song())) albumCover.clear();
        pushDashboardText();
    }

    private static final String S111_MUSIC_REQUEST = "cn.autoplay.replacement.s111.MUSIC_REQUEST";
    private final S111HomeState homeState = new S111HomeState();
    private final S111AlbumCover albumCover = new S111AlbumCover(handler, this::publishS111Music);
    private final Runnable s111MusicHeartbeat = this::publishS111Music;
    private boolean homeUpdateQueued;
    private final Runnable homeUpdate = this::publishS111Music;
    private final BroadcastReceiver s111MusicReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (!S111_MUSIC_REQUEST.equals(intent.getAction())) return;
            String command = intent.getStringExtra("command");
            if (command == null) {
                publishS111Music(intent.getBooleanExtra("requestCover", false));
                return;
            }
            if (!phonePlugged) return;
            switch (command) {
                case "com.incall.apps.music.action.play": sendMediaCommand(201); break;
                case "com.incall.apps.music.action.pause": sendMediaCommand(202); break;
                case "com.incall.apps.music.action.next": sendMediaCommand(204); break;
                case "com.incall.apps.music.action.pre": sendMediaCommand(205); break;
            }
        }
    };

    void setAlbumCoverEnabled(boolean enabled) {
        albumCover.setEnabled(enabled);
    }

    private void publishS111Music() {
        publishS111Music(false);
    }

    private void publishS111Music(boolean requestCover) {
        handler.removeCallbacks(s111MusicHeartbeat);
        handler.removeCallbacks(homeUpdate);
        homeUpdateQueued = false;
        Intent snapshot = homeState.snapshot(phonePlugged, mediaText, navigationText,
                SystemClock.uptimeMillis(), System.currentTimeMillis());
        sendBroadcast(snapshot);
        Intent tech = homeState.forTech(snapshot);
        if (phonePlugged) albumCover.attach(tech, requestCover);
        sendBroadcast(tech);
        if (phonePlugged) handler.postDelayed(s111MusicHeartbeat, 5000);
    }

    /**
     * 把当前导航/歌词文字推到副屏悬浮窗。
     *
     * <p>盒子自己会在 44 流里画 HUD，这里只做叠加；悬浮窗没开时直接跳过。
     */
    private void pushDashboardText() {
        // 同一路口的距离、方向、路名分包抵达。合并短时间内的变化，持续来包也不会推迟刷新。
        // 主页联动独立于副屏开关，连接变化和桌面主动查询仍立即发送完整状态。
        if (phonePlugged && !destroyed && !homeUpdateQueued) {
            homeUpdateQueued = handler.postDelayed(homeUpdate, 180L);
        }
        SecondaryScreenOverlay overlay = secondaryScreen;
        if (overlay == null || !overlay.isShowing()) {
            return;
        }
        long now = SystemClock.uptimeMillis();
        boolean showNav = navigationText.shouldShow(now);
        String primary = showNav ? navigationText.primaryLine() : "";
        String secondary = showNav ? navigationText.secondaryLine() : "";
        Maneuver maneuver = showNav ? navigationText.maneuver() : Maneuver.STRAIGHT;
        String lyric = mediaText.lyricLine();
        overlay.setDashboardText(primary, secondary, maneuver, showNav, lyric);
        logDashboardText(primary, secondary, maneuver, showNav, lyric);
    }

    /** 副屏文字只在内容变化时记一条日志，便于不截图也能确认上屏内容。 */
    private void logDashboardText(String primary, String secondary, Maneuver maneuver,
            boolean showNav, String lyric) {
        String snapshot = (showNav ? primary + " | " + secondary + " | 图标 "
                + maneuver.label() : "<无导航>") + " ｜ 歌词："
                + (lyric.isEmpty() ? "<无>" : lyric);
        if (snapshot.equals(lastDashboardTextLog)) {
            return;
        }
        lastDashboardTextLog = snapshot;
        Log.i("AutoPlaySecondary", "副屏文字：" + snapshot);
    }

    String navigationLogText() {
        if (navigationLog.isEmpty()) return "等待盒子上报导航数据（命令 42 / 子类型 200）…";
        StringBuilder text = new StringBuilder();
        for (String entry : navigationLog) {
            if (text.length() > 0) text.append("\n\n");
            text.append(entry);
        }
        return text.toString();
    }

    private void recordNavigationData(String data) {
        if (navCaptureArmed) appendNavigationLog("盒子", data);
        String time = new java.text.SimpleDateFormat("HH:mm:ss.SSS", java.util.Locale.ROOT)
                .format(new java.util.Date());
        navigationLog.addFirst(time + "\n" + data);
        while (navigationLog.size() > 50) navigationLog.removeLast();
    }

    private void notifyClient() {
        updateMediaSession();
        if (client != null) client.onConnectionState();
    }

    private void closeConnection() {
        incomingCallOverlay.close();
        cancelPendingUsbCheck();
        handler.removeCallbacks(boxFrameFlush);
        handler.removeCallbacks(dashboardTextRefresh);
        mediaText.clear();
        albumCover.clear();
        stopNavCapture("盒子连接已结束");
        clearNavigationState("盒子未连接，等待导航数据");
        generation++;
        BoxProtocolSession old = session;
        session = null;
        if (old != null) old.close();
        refreshGpsSharing();
        UsbTransport oldConnection = connection;
        connection = null;
        deviceName = null;
        openedProductId = 0;
        if (oldConnection != null) {
            try {
                oldConnection.close();
            } catch (RuntimeException | LinkageError failure) {
                Log.w(TAG, "USB 通道释放异常，继续清理会话", failure);
            }
        }
        microphoneDecodeType = -1;
        capturingDecodeType = -1;
        capture.stop();
        playback.close();
        // 断开后副屏会停在最后一帧，先收起；重连时按开关自动恢复。
        hideSecondaryScreen();
        if (wakeLock.isHeld()) wakeLock.release();
        resetVendorKeys();
        boolean wasPlugged = phonePlugged;
        phonePlugged = bluetoothLinked = wifiLinked = false;
        if (wasPlugged) publishS111Music();
        boxVersion = null;
        boxUuid = null;
        boxManufacturer = null;
        boxProductType = null;
        boxFirmwareName = null;
        firmwareProgress = -1;
        firmwareStatus = 0;
        boxBluetoothName = boxWifiName = null;
        boxStatus = "盒子：未连接";
        phoneStatus = "手机：未连接";
        notifyClient();
    }

    @Override public void onDestroy() {
        destroyed = true;
        client = null;
        headlightNightMode.stop();
        handler.removeCallbacksAndMessages(null);
        unregisterReceiver(vendorKeyReceiver);
        unregisterReceiver(s111MusicReceiver);
        unregisterReceiver(gpsProviderReceiver);
        unregisterReceiver(usbReceiver);
        closeConnection();
        albumCover.close();
        vehicleWorker.shutdown();
        SecondaryScreenOverlay overlay = secondaryScreen;
        secondaryScreen = null;
        if (overlay != null) {
            overlay.close();
        }
        BoxLogOverlay logOverlay = boxLogOverlay;
        boxLogOverlay = null;
        if (logOverlay != null) {
            logOverlay.close();
        }
        capture.close();
        mediaSession.release();
        stopForeground(true);
        Log.i(TAG, "Connection service destroyed");
        super.onDestroy();
    }
}
