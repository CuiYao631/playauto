package cn.autoplay.replacement;

import android.app.Activity;
import android.app.AlertDialog;
import android.Manifest;
import android.content.ActivityNotFoundException;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbManager;
import android.net.Uri;
import android.os.AsyncTask;
import android.os.Build;
import android.os.Bundle;
import android.os.IBinder;
import android.util.Log;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/** Both launchers share the service lifecycle, projection, input and device operations. */
public abstract class CarPlayActivity extends Activity {
    abstract SettingsScreens createScreens();
    abstract void configureWindow();
    abstract LinearLayout addConnectionBar(FrameLayout stage, LinearLayout state, boolean wide);
    abstract View createSettingsPage(int page);
    abstract boolean isSteeringPage();
    abstract void refreshEnvironmentPage();

    int backStackPage(int page) { return page; }
    void onConnectionChanged(boolean ready, boolean bluetooth, boolean wifi) { }
    void addConnectionMask(FrameLayout page) { }
    void updateConnectionMask(String prompt, boolean openingVideo) { }

    private static final int REQUEST_RECORD_AUDIO = 701;
    private static final int REQUEST_ENV_MICROPHONE = 702;
    private static final int REQUEST_BOOT_NOTIFICATIONS = 703;
    private static final int REQUEST_INSTALL_PACKAGE = 705;
    private static final int REQUEST_EXPORT_NAVIGATION_LOG = 706;
    private static final int REQUEST_LOG_STORAGE = 709;
    private static final int REQUEST_CAR_GPS = 710;
    static final String ROOT_EXPLORER_PACKAGE = "com.speedsoftware.rootexplorer";
    private static final String NAV_LOG_EXPORT_PREFIX = "Apple Carplay-nav-";
    private static final String DIAGNOSTIC_LOG_EXPORT_PREFIX = "Apple Carplay-diagnostic-";
    private boolean logUploadInProgress;
    private BooleanListener pendingLogStorageResult;
    static final int PAGE_SETTINGS = 0;
    static final int PAGE_MORE = 1;
    static final int PAGE_STEERING = 3;
    static final int PAGE_ADVANCED = 4;
    /** CarPlay 里点 OEM（车标）图标时的动作：回到 PlayAuto 自己的首页。 */
    static final int OEM_ICON_ACTION_APP = 0;
    /** CarPlay 里点 OEM（车标）图标时的动作：收起 PlayAuto，露出车机原来的桌面。 */
    static final int OEM_ICON_ACTION_HOME = 1;
    static final String PREF_OEM_ICON_ACTION = "oem_icon_action";
    private static boolean advancedUnlocked;
    private int versionTapCount;
    private long lastVersionTapMs;
    private UsbManager usbManager;
    private FrameLayout rootPage;
    private FrameLayout homeStage;
    private ConnectionStatus.StatusText connectionStatus;
    private ConnectionStatus.StatusText phoneStatus;
    private ConnectionDetailsDialog connectionDetails;
    HomeArtwork stagePicture;
    private Widgets.Spinner stageSpinner;
    private TextView stagePrompt;
    private View stagePromptDot;
    SettingsScreens screens;
    int settingsPage;
    private boolean phonePlugged;
    private enum LauncherTarget { PROJECTION, NOW_PLAYING, PHONE, VIDEO_FOCUS }
    private LauncherTarget pendingLauncherTarget;
    private boolean bluetoothLinked;
    private boolean wifiLinked;
    private String boxVersion;
    private boolean layoutRefreshPending;
    boolean settingsVisible;
    private int insetTop;
    private int insetBottom;
    private int insetLeft;
    private int insetRight;
    BoxProtocolSession protocolSession;
    private BoxProtocolSession pendingReconnect;
    private H264SurfaceRenderer videoRenderer;
    private ProjectionPreview projectionPreview;
    private boolean videoStarted;
    private boolean projectionMode;
    ConnectionService connectionService;
    private boolean serviceBound;
    private boolean activityVisible;
    private boolean hostPageRequested;
    private boolean requestingMicrophone;
    private final OemHomeReturn oemHomeReturn = new OemHomeReturn();
    private static final String STATE_OEM_HOME_RETURN = "oem_home_return";
    private static final String STATE_PROJECTING = "projecting";
    private static final long PROJECTION_FRAME_TIMEOUT_MS = 10_000L;
    private static final long KEY_FRAME_RETRY_MS = 400L;
    private static final int MAX_KEY_FRAME_REQUESTS = 7;
    private boolean waitingForProjectionFrame;
    private int keyFrameRequests;
    private long frameWaitStartedMs;
    private final Runnable projectionFrameRetry = this::requestProjectionFrame;
    private final VideoDisplayUpdate videoDisplayUpdate = new VideoDisplayUpdate(
            new VideoDisplayUpdate.Scheduler() {
                @Override public void postDelayed(Runnable task, long delayMs) {
                    uiHandler.postDelayed(task, delayMs);
                }

                @Override public void remove(Runnable task) {
                    uiHandler.removeCallbacks(task);
                }
            },
            () -> activityVisible && !hostPageRequested,
            this::updateVideoSettingsFromDisplay);
    /** 最近一次视频解码失败原因；非空时首页给出可操作的提示而不是「连接失败」。 */
    private String videoError;
    /** 已绑定长按的按键状态机：按住满 800ms 立即触发长按，无需等松手。 */
    private final SteeringProtocol.PressState steeringPress = new SteeringProtocol.PressState();
    /** 按住满 800ms 立即触发长按。 */
    private final Runnable steeringLongPressTask = () -> {
        if (!steeringPress.isPressed()) {
            return;
        }
        long now = android.os.SystemClock.elapsedRealtime();
        int action = steeringPress.longActionIfDue(now);
        if (action < 0) {
            return;
        }
        android.util.Log.i("AutoPlayKeys", "long_press_fired action=" + action
                + " held=" + steeringPress.heldMs(now) + "ms");
        if (connectionService != null) {
            connectionService.sendSteeringCommand(action, "android");
        }
    };
    // ---- 盒子固件升级状态，两个版本共用同一套升级流程 ----
    private static final int FIRMWARE_IDLE = 0;
    private static final int FIRMWARE_UPGRADING = 1;
    private static final int FIRMWARE_WAIT_REBOOT = 2;
    private static final int FIRMWARE_FAILED = 3;
    private static final long FIRMWARE_REBOOT_TIMEOUT_MS = 120_000L;
    private boolean firmwarePageVisible;
    private int firmwarePagePhase = FIRMWARE_IDLE;
    private boolean firmwareSawDisconnect;
    private boolean firmwareSuppressed;
    private int firmwareShownProgress = -1;
    private FirmwarePage firmwarePage;
    private final android.os.Handler uiHandler =
            new android.os.Handler(android.os.Looper.getMainLooper());
    private final Runnable projectionFrameTimeout = () -> {
        if (!waitingForProjectionFrame) return;
        cancelProjectionFrameWait();
        hostPageRequested = true;
        videoError = "恢复画面超时";
        clearProjectionPreview();
        String reason = "恢复投屏超时，10 秒内没有输出画面，关键帧请求 " + keyFrameRequests + " 次";
        Log.w("AutoPlayVideo", reason);
        if (connectionService != null) connectionService.recordDiagnostic(reason);
        setProjectionMode(false);
        updateStage();
    };
    private final Runnable firmwareRebootTimeout = () -> {
        if (firmwarePagePhase == FIRMWARE_WAIT_REBOOT) {
            finishFirmwarePage("未检测到盒子重启，请手动确认固件版本");
        }
    };

    // ---- 软件更新页面状态 ----
    private static final int APP_UPDATE_IDLE = 0;
    private static final int APP_UPDATE_DOWNLOADING = 1;
    private static final int APP_UPDATE_READY = 2;
    private static final int APP_UPDATE_INSTALLING = 3;
    private static final int APP_UPDATE_FAILED = 4;
    private boolean appUpdatePageVisible;
    private int appUpdatePhase = APP_UPDATE_IDLE;
    private UpgradeProgressPage appUpdatePage;
    private String appUpdateFailure = "";
    private final ConnectionService.Client connectionClient = new ConnectionService.Client() {
        @Override public boolean isShowingProjection() {
            return isProjectionVisible() && !hostPageRequested;
        }

        @Override public boolean isShowingConnectionDetails() {
            return connectionDetails != null && connectionDetails.isShowing();
        }

        @Override public void recordVendorKey(String key, String phase, boolean ordered, boolean noAbort) {
            if (steeringTabVisible()) screens.recordVendorKey(key, phase, ordered, noAbort);
        }

        @Override public boolean handleVendorKey(String key, String phase, boolean press, long now) {
            return steeringTabVisible() && screens.handleVendorKey(key, phase, press, now);
        }

        @Override public void onHostUiRequested() {
            leaveProjection(getPreferences(MODE_PRIVATE).getInt(PREF_OEM_ICON_ACTION,
                    OEM_ICON_ACTION_APP) == OEM_ICON_ACTION_HOME);
        }

        @Override public boolean acceptsVideoFocus() {
            return phonePlugged && !settingsVisible && !firmwarePageVisible && !appUpdatePageVisible
                    && !isShowingConnectionDetails() && !isFinishing() && !isDestroyed()
                    && (!hostPageRequested || oemHomeReturn.isPending());
        }

        @Override public void onVideoFocusChanged(boolean requested) {
            if (!activityVisible || !acceptsVideoFocus()) return;
            if (requested) {
                if (!canShowProjection()) resumeProjection();
            } else if (canShowProjection()) {
                leaveProjection(true);
            }
        }

        private void leaveProjection(boolean carHome) {
            oemHomeReturn.requested(carHome);
            hostPageRequested = true;
            cancelProjectionFrameWait();
            videoDisplayUpdate.cancel();
            if (carHome && phonePlugged) {
                if (settingsVisible) {
                    screens.releasePageViews();
                    settingsVisible = false;
                    setContentView(rootPage);
                }
                setProjectionMode(true);
                if (!goToCarHome()) {
                    oemHomeReturn.cancel();
                    setProjectionMode(false);
                    showMain();
                    updateStage();
                    Toast.makeText(CarPlayActivity.this, "无法返回车机主页", Toast.LENGTH_LONG).show();
                }
            } else {
                setProjectionMode(false);
                showMain();
                updateStage();
                if (carHome && !goToCarHome()) {
                    oemHomeReturn.cancel();
                    Toast.makeText(CarPlayActivity.this, "无法返回车机主页", Toast.LENGTH_LONG).show();
                }
            }
        }
        @Override public void onHeadlightStatusChanged() {
            if (settingsVisible && screens != null) screens.refreshMcuCheck();
        }

        @Override public void onGpsStatusChanged() {
            if (settingsVisible && screens != null) screens.refreshGpsCheck();
        }

        @Override public void onCarPlayActivityChanged() {
            // 只刷新主页提示，避免触发投屏恢复、连接流程或媒体按键注册。
            updateStageIndicators();
        }

        @Override public void onConnectionState() {
            if (settingsVisible && screens != null) {
                screens.syncNavigationOverlayToggle();
                screens.refreshMicrophoneChecks();
            }
            screens.updateBoxNames();
            screens.updateAdvancedUsb();
            ConnectionService service = connectionService;
            if (service == null) return;
            BoxProtocolSession nextSession = service.getSession();
            if (protocolSession != nextSession || (phonePlugged && !service.phonePlugged)) {
                clearProjectionPreview();
                videoStarted = false;
            }
            protocolSession = nextSession;
            phonePlugged = service.phonePlugged;
            bluetoothLinked = service.bluetoothLinked;
            wifiLinked = service.wifiLinked;
            boxVersion = service.boxVersion;
            screens.updateBoxFirmwareInfo();
            connectionStatus.setText(service.boxStatus);
            phoneStatus.setText(service.phoneStatus);
            syncFirmwareState(service);
            if (!phonePlugged) {
                cancelProjectionFrameWait();
                oemHomeReturn.cancel();
                hostPageRequested = false;
                videoStarted = false;
                videoError = null;
                setProjectionMode(false);
            }
            updateStage();
        }

        @Override public void onVideoFrame(VideoFrame frame) {
            if (!activityVisible || !phonePlugged || hostPageRequested) return;
            if (!projectionMode) {
                videoError = null;
                connectionStatus.setText("盒子：已收到 CarPlay 视频帧，正在解码");
                setProjectionMode(true);
                startProjectionFrameWait();
            }
            // 设置中收到首帧只记下返回目标，不能让视频穿透透明页面。
            if (isProjectionVisible()) videoRenderer.submitFrame(frame);
        }

        @Override public void onMicrophonePermissionNeeded() {
            if (Build.VERSION.SDK_INT >= 23 && !requestingMicrophone && activityVisible) {
                requestingMicrophone = true;
                requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQUEST_RECORD_AUDIO);
            }
        }
    };
    private final ServiceConnection serviceConnection = new ServiceConnection() {
        @Override public void onServiceConnected(ComponentName name, IBinder binder) {
            if (isFinishing() || isDestroyed()) return;
            if (!(binder instanceof ConnectionService.LocalBinder)) {
                onServiceDisconnected(name);
                return;
            }
            connectionService = ((ConnectionService.LocalBinder) binder).getService();
            int[] size = getRequestedVideoSize();
            connectionService.attach(connectionClient, size[0], size[1]);
            if (settingsVisible) screens.refreshMcuCheck();
            connectionService.setClientVisible(activityVisible);
            restoreVisibleProjection();
            if (settingsVisible) screens.refreshGpsCheck();
            videoDisplayUpdate.schedule();
        }

        @Override public void onServiceDisconnected(ComponentName name) {
            connectionService = null;
            clearProjectionPreview();
            if (settingsVisible) {
                screens.updateAdvancedUsb();
                screens.refreshGpsCheck();
                screens.refreshMicrophoneChecks();
            }
            protocolSession = null;
            boxVersion = null;
            if (settingsVisible) screens.refreshMcuCheck();
            screens.updateBoxFirmwareInfo();
            screens.updateBoxNames();
            phonePlugged = bluetoothLinked = wifiLinked = false;
            cancelProjectionFrameWait();
            videoStarted = false;
            oemHomeReturn.cancel();
            hostPageRequested = false;
            setProjectionMode(false);
            connectionStatus.setText("盒子：连接服务已中断，请重新打开应用");
            phoneStatus.setText("手机：未连接");
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        configureWindow();
        VideoPreferences.migrate(getPreferences(MODE_PRIVATE));
        usbManager = (UsbManager) getSystemService(Context.USB_SERVICE);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        connectionStatus = new ConnectionStatus.StatusText(this, ConnectionStatus::classifyBox);
        phoneStatus = new ConnectionStatus.StatusText(this, ConnectionStatus::classifyPhone);
        connectionStatus.setText("盒子：未连接");
        phoneStatus.setText("手机：未连接");
        screens = createScreens();
        connectionStatus.setOnChange(this::updateStage);
        phoneStatus.setOnChange(this::updateStage);
        createVideoRenderer();
        buildScreen();
        if (savedInstanceState != null && savedInstanceState.getBoolean(STATE_OEM_HOME_RETURN)) {
            oemHomeReturn.requested(true);
            hostPageRequested = true;
            setProjectionMode(true);
        } else if (savedInstanceState != null && savedInstanceState.getBoolean(STATE_PROJECTING)) {
            // 服务仍可能保有正在投屏的手机。重新绑定后再确认连接并启动首帧等待。
            setProjectionMode(true);
        }
        setContentView(rootPage);
        if (savedInstanceState == null) pendingLauncherTarget = launcherTarget(getIntent());
        try {
            serviceBound = bindService(new Intent(this, ConnectionService.class),
                    serviceConnection, Context.BIND_AUTO_CREATE);
        } catch (SecurityException | IllegalStateException failure) {
            Log.e("AutoPlay", "系统拒绝绑定连接服务", failure);
            serviceBound = false;
        }
        if (!serviceBound) {
            oemHomeReturn.cancel();
            hostPageRequested = false;
            setProjectionMode(false);
            connectionStatus.setText("盒子：无法绑定连接服务");
            android.util.Log.e("AutoPlay", "Cannot bind connection service");
        }
        cancelBootNotification();
    }

    @Override
    protected void onResume() {
        super.onResume();
        activityVisible = true;
        if (screens != null) screens.updateOverlayPermissionStatus();
        // 从系统授权页返回时，拒绝授权要同步关掉开关，授权成功则由服务恢复窗口。
        if (getPreferences(MODE_PRIVATE).getBoolean(NavigationDataOverlay.PREF_ENABLED, false)
                && !AndroidCompat.canDrawOverlays(this)) {
            getPreferences(MODE_PRIVATE).edit().putBoolean(NavigationDataOverlay.PREF_ENABLED, false).apply();
            if (screens != null) screens.syncNavigationOverlayToggle();
        }
        if (screens != null) screens.updateAdvancedStatus();
        if (settingsVisible && screens != null) screens.refreshMcuCheck();
        if (connectionService != null) connectionService.setClientVisible(true);
        restoreVisibleProjection();
        if (settingsVisible && screens != null) {
            screens.refreshGpsCheck();
            screens.refreshMicrophoneChecks();
        }
        videoDisplayUpdate.schedule();
    }



    @Override
    protected void onPause() {
        activityVisible = false;
        pendingLauncherTarget = null;
        cancelProjectionFrameWait();
        // 后台期间服务不分发视频，不能继续使用暂停前的参考帧和输出回调。
        if (isProjectionVisible() && !hostPageRequested) pauseProjectionOutput();
        videoDisplayUpdate.cancel();
        uiHandler.removeCallbacks(steeringLongPressTask);
        steeringPress.reset();
        if (screens != null) screens.cancelSteeringLearning();
        if (connectionService != null) connectionService.setClientVisible(false);
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        if (connectionDetails != null) connectionDetails.dismiss();
        if (screens != null) screens.releasePageViews();
        uiHandler.removeCallbacks(firmwareRebootTimeout);
        uiHandler.removeCallbacks(steeringLongPressTask);
        videoDisplayUpdate.cancel();
        cancelProjectionFrameWait();
        steeringPress.reset();
        if (connectionService != null) {
            connectionService.detach(connectionClient);
            connectionService = null;
        }
        protocolSession = null;
        if (serviceBound) {
            unbindService(serviceConnection);
            serviceBound = false;
        }
        if (videoRenderer != null) {
            clearProjectionPreview();
            videoRenderer.close();
        }
        super.onDestroy();
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        outState.putBoolean(STATE_OEM_HOME_RETURN, oemHomeReturn.isPending());
        outState.putBoolean(STATE_PROJECTING, phonePlugged && !hostPageRequested && isProjectionVisible());
        super.onSaveInstanceState(outState);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        cancelBootNotification();
        setIntent(intent);
        pendingLauncherTarget = launcherTarget(intent);
        if (pendingLauncherTarget != null) {
            restoreVisibleProjection();
            return;
        }
        if (connectionService != null) connectionService.connectAttached();
    }

    private static LauncherTarget launcherTarget(Intent intent) {
        if (intent == null || (intent.getFlags() & Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0) return null;
        if (intent.getBooleanExtra("boxVideoFocus", false)) return LauncherTarget.VIDEO_FOCUS;
        if (!intent.getBooleanExtra("s111ReturnToProjection", false)) return null;
        if (intent.getBooleanExtra("s111OpenPhone", false)) return LauncherTarget.PHONE;
        return intent.getBooleanExtra("s111NowPlaying", false)
                ? LauncherTarget.NOW_PLAYING : LauncherTarget.PROJECTION;
    }

    @Override
    public void onBackPressed() {
        if (firmwarePageVisible) {
            if (firmwarePagePhase == FIRMWARE_UPGRADING) {
                Toast.makeText(this, "升级进行中，请勿退出", Toast.LENGTH_SHORT).show();
                return;
            }
            exitFirmwarePage();
            return;
        }
        if (appUpdatePageVisible) {
            if (appUpdatePhase == APP_UPDATE_DOWNLOADING) {
                Toast.makeText(this, "正在下载更新，请稍候", Toast.LENGTH_SHORT).show();
                return;
            }
            exitAppUpdatePage();
            return;
        }
        if (settingsVisible) {
            if (settingsPage == PAGE_SETTINGS) {
                showMain();
            } else if (settingsPage == PAGE_ADVANCED) {
                showMore();
            } else {
                showSettings();
            }
            return;
        }
        super.onBackPressed();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQUEST_CAR_GPS) {
            finishGpsPermission(grantResults.length > 0 && CarGps.permitted(this));
            return;
        }
        if (requestCode == REQUEST_LOG_STORAGE) {
            BooleanListener pending = pendingLogStorageResult;
            pendingLogStorageResult = null;
            if (pending != null) {
                pending.onChanged(grantResults.length > 0
                        && grantResults[0] == PackageManager.PERMISSION_GRANTED);
            }
            return;
        }
        if (requestCode == REQUEST_BOOT_NOTIFICATIONS) {
            if (grantResults.length == 0 || grantResults[0] != PackageManager.PERMISSION_GRANTED) {
                Toast.makeText(this, "通知权限未授予；若系统禁止开机弹出界面，将无法显示启动通知",
                        Toast.LENGTH_LONG).show();
            }
            showBootAutoStartHelp();
            return;
        }
        if (requestCode == REQUEST_ENV_MICROPHONE) {
            if (settingsVisible) refreshEnvironmentPage();
            return;
        }
        if (requestCode != REQUEST_RECORD_AUDIO) {
            return;
        }
        requestingMicrophone = false;
        if (grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            if (connectionService != null) {
                connectionService.updateBackgroundPolicy();
                connectionService.retryMicrophone();
            }
        } else {
            phoneStatus.setText("手机：麦克风权限未授予");
        }
    }

    private void pauseProjectionOutput() {
        if (phonePlugged && videoStarted && videoError == null && !isFinishing()) {
            videoRenderer.freezeLastFrame(projectionPreview);
        }
        videoRenderer.discardPendingFrames();
    }

    private void clearProjectionPreview() {
        projectionPreview.clear();
        videoRenderer.forgetPreview();
    }

    private void createVideoRenderer() {
        projectionPreview = new ProjectionPreview(this);
        videoRenderer = new H264SurfaceRenderer(this, new H264SurfaceRenderer.Listener() {
            @Override
            public void onDecoderError(String error) {
                runOnUiThread(() -> {
                    videoError = error;
                    clearProjectionPreview();
                    if (projectionMode && !hostPageRequested && phonePlugged) {
                        cancelProjectionFrameWait();
                        hostPageRequested = true;
                        setProjectionMode(false);
                    }
                    connectionStatus.setText("盒子：H.264 解码失败：" + error);
                    ConnectionService service = connectionService;
                    if (service != null) service.recordDiagnostic("视频解码失败：" + error);
                    updateStage();
                });
            }

            @Override
            public void onTouchData(byte[] touchData) {
                // 极快切回时 GL 可先于预览图重绘静帧，此时同样不能转发触摸。
                if (waitingForProjectionFrame || !canShowProjection()) return;
                BoxProtocolSession currentSession = protocolSession;
                if (currentSession != null) {
                    currentSession.sendTouchFrame(touchData);
                }
            }

            @Override
            public void onKeyFrameNeeded() {
                if (canShowProjection() && !waitingForProjectionFrame && protocolSession != null) {
                    protocolSession.requestKeyFrame();
                }
            }

            @Override public void onSurfaceReady() {
                if (waitingForProjectionFrame) {
                    uiHandler.removeCallbacks(projectionFrameRetry);
                    requestProjectionFrame();
                } else {
                    startProjectionFrameWait();
                }
            }

            @Override public void onFirstFrameRendered() {
                if (!waitingForProjectionFrame || !canShowProjection()) return;
                videoStarted = true;
                cancelProjectionFrameWait();
                videoRenderer.forgetPreview();
                projectionPreview.revealLiveVideo();
                if (keyFrameRequests > 1 && connectionService != null) {
                    long elapsed = android.os.SystemClock.uptimeMillis() - frameWaitStartedMs;
                    connectionService.recordDiagnostic("投屏首帧已输出，等待 " + elapsed
                            + " ms，关键帧请求 " + keyFrameRequests + " 次");
                }
            }
        });
        videoRenderer.setDecoderMode(getPreferences(MODE_PRIVATE).getInt("decoder_mode", VideoOptions.HARDWARE));
        videoRenderer.setFrameRate(VideoPreferences.frameRate(getPreferences(MODE_PRIVATE)));
    }

    private void buildScreen() {
        boolean landscape = getResources().getConfiguration().orientation
                == Configuration.ORIENTATION_LANDSCAPE;
        Configuration configuration = getResources().getConfiguration();
        boolean wideHero = landscape && configuration.screenWidthDp >= 840;
        FrameLayout page = new FrameLayout(this);
        rootPage = page;
        if (Build.VERSION.SDK_INT >= 21) page.setOnApplyWindowInsetsListener((view, insets) -> {
            insetTop = insets.getSystemWindowInsetTop();
            insetBottom = insets.getSystemWindowInsetBottom();
            insetLeft = insets.getSystemWindowInsetLeft();
            insetRight = insets.getSystemWindowInsetRight();
            updateRootPadding();
            return insets;
        });
        updateRootPadding();

        FrameLayout stage = new FrameLayout(this);
        homeStage = stage;
        page.addView(stage, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        // The last rendered frame takes priority over any connection animation.
        addConnectionMask(page);
        if (projectionPreview.getParent() instanceof ViewGroup) {
            ((ViewGroup) projectionPreview.getParent()).removeView(projectionPreview);
        }
        page.addView(projectionPreview, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        if (stagePicture == null) {
            stagePicture = new HomeArtwork(this);
            stagePicture.setOnClickListener(view -> onCarPlayTapped());
            stagePicture.setOnLongClickListener(view -> {
                if (protocolSession != null && protocolSession.isProtocolReady()) onRebootBoxTapped();
                return true;
            });
            stagePicture.setLongClickable(false);
        } else if (stagePicture.getParent() instanceof ViewGroup) {
            ((ViewGroup) stagePicture.getParent()).removeView(stagePicture);
        }
        stage.addView(stagePicture, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        LinearLayout connectionState = new LinearLayout(this);
        connectionState.setGravity(android.view.Gravity.CENTER_VERTICAL);
        connectionState.setMinimumHeight(dp(48));
        connectionState.setPadding(dp(wideHero ? 18 : 12), 0, dp(12), 0);
        FrameLayout indicator = new FrameLayout(this);
        LinearLayout.LayoutParams indicatorParams = new LinearLayout.LayoutParams(dp(20), dp(20));
        indicatorParams.rightMargin = dp(12);
        connectionState.addView(indicator, indicatorParams);
        stagePromptDot = new View(this);
        stagePromptDot.setBackground(Ui.oval(Ui.BAR_IDLE, dp(14)));
        indicator.addView(stagePromptDot, new FrameLayout.LayoutParams(dp(14), dp(14),
                android.view.Gravity.CENTER));
        stagePrompt = Ui.text(this, "", Ui.promptSize(wideHero), Ui.BAR_TEXT, true);
        stagePrompt.setSingleLine(true);
        stagePrompt.setEllipsize(android.text.TextUtils.TruncateAt.END);
        stagePrompt.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        connectionState.addView(stagePrompt, new LinearLayout.LayoutParams(0, -2, 1));
        stageSpinner = new Widgets.Spinner(this, Ui.BAR_HIGHLIGHT, Ui.BAR_CONTROL);
        stageSpinner.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        indicator.addView(stageSpinner, new FrameLayout.LayoutParams(dp(20), dp(20),
                android.view.Gravity.CENTER));
        LinearLayout connectionBar = addConnectionBar(stage, connectionState, wideHero);
        HomeArtwork artwork = stagePicture;
        connectionBar.addOnLayoutChangeListener((view, left, top, right, bottom,
                oldLeft, oldTop, oldRight, oldBottom) -> artwork.setContentBottom(top));

        applyProjectionLayout();
        page.addOnLayoutChangeListener((view, left, top, right, bottom,
                oldLeft, oldTop, oldRight, oldBottom) -> page.post(this::updateRootPadding));
        updateStage();
    }

    private void updateRootPadding() {
        if (rootPage == null) {
            return;
        }
        View decor = getWindow().getDecorView();
        int[] rootLocation = new int[2];
        int[] decorLocation = new int[2];
        rootPage.getLocationInWindow(rootLocation);
        decor.getLocationInWindow(decorLocation);
        int left = rootLocation[0] - decorLocation[0];
        int top = rootLocation[1] - decorLocation[1];
        // The window may already exclude system bars after leaving immersive mode.
        int safeLeft = Math.max(0, insetLeft - left);
        int safeTop = Math.max(0, insetTop - top);
        int safeRight = Math.max(0, insetRight
                - (decor.getWidth() - left - rootPage.getWidth()));
        int safeBottom = Math.max(0, insetBottom
                - (decor.getHeight() - top - rootPage.getHeight()));
        if (isProjectionVisible()) {
            rootPage.setPadding(0, 0, 0, 0);
        } else {
            rootPage.setPadding(safeLeft, safeTop, safeRight, safeBottom);
        }
    }

    private boolean phoneReady() {
        return phonePlugged && (hostPageRequested || videoStarted
                || (protocolSession != null && protocolSession.isPhoneWorking()));
    }

    private int boxConnectionState() {
        return protocolSession != null && protocolSession.isProtocolReady()
                ? ConnectionStatus.STATE_OK : connectionStatus.getState();
    }

    // 无线投屏建立后蓝牙可能主动释放。首页、详情和日志头都以手机会话为准。
    private int phoneConnectionState(int box) {
        if (phoneReady()) return ConnectionStatus.STATE_OK;
        if (box != ConnectionStatus.STATE_OK) return ConnectionStatus.STATE_IDLE;
        if (protocolSession != null && protocolSession.isBluetoothPairing()) return ConnectionStatus.STATE_WAIT;
        int last = phoneStatus.getState();
        if (last == ConnectionStatus.STATE_ERROR) return ConnectionStatus.STATE_ERROR;
        return phonePlugged || bluetoothLinked || wifiLinked || last == ConnectionStatus.STATE_WAIT
                ? ConnectionStatus.STATE_WAIT : ConnectionStatus.STATE_IDLE;
    }

    final void updateStage() {
        if (stagePicture == null || connectionStatus == null || phoneStatus == null) {
            return;
        }
        boolean boxConnected = protocolSession != null && protocolSession.isProtocolReady();
        onConnectionChanged(boxConnected, bluetoothLinked, wifiLinked);
        boolean actionable = phonePlugged || boxConnected;
        stagePicture.setContentDescription(phonePlugged ? "返回 CarPlay 投屏"
                : boxConnected ? "回连手机" : "CarPlay 主页");
        stagePicture.setClickable(actionable);
        stagePicture.setFocusable(actionable);
        stagePicture.setLongClickable(boxConnected);
        updateStageIndicators();
        if (connectionService != null) connectionService.updateMediaSession();
    }

    private void updateStageIndicators() {
        if (stagePicture == null || stagePrompt == null || connectionStatus == null || phoneStatus == null) return;
        int box = boxConnectionState();
        int phone = phoneConnectionState(box);
        BoxProtocolSession current = protocolSession;
        if (connectionDetails != null) {
            connectionDetails.update(current, boxVersion, box, phone, wifiLinked, bluetoothLinked);
        }
        String prompt;
        int dotColor = Ui.BAR_IDLE;
        boolean connecting = false;
        if (phonePlugged && videoError != null) {
            prompt = "投屏失败";
            dotColor = Ui.BAR_WARNING;
        } else if (phone == ConnectionStatus.STATE_OK) {
            String name = current == null ? "" : current.connectedPhoneName();
            String status = current == null ? "" : current.carPlayActivityLabel();
            boolean warn = status.isEmpty() && current != null && current.wifiTransferDegraded();
            if (status.isEmpty()) status = warn ? "Wi-Fi 传输异常" : "手机已连接";
            prompt = name.isEmpty() ? status : status + " · " + name;
            dotColor = warn ? Ui.BAR_WARNING : Ui.BAR_SUCCESS;
        } else if (box == ConnectionStatus.STATE_ERROR) {
            prompt = Ui.BOX_ERROR;
            dotColor = Ui.BAR_ERROR;
        } else if (box == ConnectionStatus.STATE_OK && !phonePlugged) {
            // 搜索、配对和重试过程只在连接详情中显示，主页等 CMD 2 确认手机接入。
            prompt = "等待手机连接";
        } else if (phone == ConnectionStatus.STATE_ERROR) {
            prompt = "手机连接失败";
            dotColor = Ui.BAR_ERROR;
        } else if (phone == ConnectionStatus.STATE_WAIT) {
            String connectingName = current == null ? "" : current.connectingPhoneName();
            prompt = connectingName.isEmpty() ? "正在连接手机" : "正在连接 " + connectingName;
            dotColor = Ui.BAR_HIGHLIGHT;
            connecting = true;
        } else if (box == ConnectionStatus.STATE_WAIT) {
            prompt = Ui.BOX_WAIT;
            dotColor = Ui.BAR_WARNING;
            connecting = true;
        } else {
            prompt = Ui.BOX_IDLE;
        }
        stagePicture.setStatusText(prompt);
        if (!projectionMode) {
            // Some firmware reports "working" before the first video packet arrives.
            boolean starting = phone == ConnectionStatus.STATE_OK && !hostPageRequested
                    && !videoStarted && videoError == null;
            // 回连重试、蓝牙配对和 Wi-Fi 建链都会触发等待状态。收到 CMD 2 才遮住主页。
            String progress = phonePlugged && phone == ConnectionStatus.STATE_WAIT ? prompt : null;
            updateConnectionMask(starting ? "正在进入 CarPlay" : progress, false);
        }
        stageSpinner.setVisibility(connecting ? View.VISIBLE : View.GONE);
        stagePrompt.setText(prompt);
        stagePromptDot.setVisibility(connecting ? View.INVISIBLE : View.VISIBLE);
        android.graphics.drawable.GradientDrawable lamp =
                (android.graphics.drawable.GradientDrawable) stagePromptDot.getBackground();
        lamp.setColor(dotColor);
        lamp.setStroke(dp(3), android.graphics.Color.rgb(android.graphics.Color.red(dotColor) / 3,
                android.graphics.Color.green(dotColor) / 3, android.graphics.Color.blue(dotColor) / 3));
    }

    void showConnectionDetails() {
        if (isFinishing() || isDestroyed() || connectionDetails != null) return;
        connectionDetails = new ConnectionDetailsDialog(this);
        connectionDetails.setOnDismissListener(dialog -> {
            connectionDetails = null;
            if (connectionService != null) connectionService.refreshNavigationVisibility();
        });
        int box = boxConnectionState();
        connectionDetails.update(protocolSession, boxVersion, box, phoneConnectionState(box),
                wifiLinked, bluetoothLinked);
        connectionDetails.show();
        if (connectionService != null) connectionService.refreshNavigationVisibility();
    }

    static String connectionStateLabel(int state) {
        switch (state) {
            case ConnectionStatus.STATE_OK:
                return "已连接";
            case ConnectionStatus.STATE_WAIT:
                return "连接中";
            case ConnectionStatus.STATE_ERROR:
                return "连接失败";
            default:
                return "未连接";
        }
    }

    void showRootPermissionRequest() {
        new AlertDialog.Builder(this)
                .setTitle("申请 Root 权限")
                .setMessage("立即执行 su -c id，向已有的 root 管理器真实申请权限，无需插入 USB 盒子。"
                        + "\n\n车机必须已经 root；本功能不会自动 root，也不修改系统或 USB 权限。"
                        + "请在 root 管理器中允许请求，最多等待 30 秒。"
                        + "\n\n只有命令成功且返回 UID 0 才确认获得 Root。管理器已记住选择时可能不再弹窗。")
                .setNegativeButton("取消", null)
                .setPositiveButton("立即申请", (dialog, which) -> {
                    AlertDialog progress = new AlertDialog.Builder(this)
                            .setTitle("正在申请 Root 权限")
                            .setMessage("请在 root 管理器中允许请求，最多等待 30 秒。")
                            .setPositiveButton("知道了", (finished, button) -> finished.dismiss())
                            .setCancelable(false).show();
                    progress.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(false);
                    RootUsbAuthorization.requestRoot(result -> {
                        android.util.Log.i("AutoPlayRootUsb", result);
                        screens.updateAdvancedStatus();
                        if (isFinishing() || (Build.VERSION.SDK_INT >= 17 && isDestroyed())) {
                            if (progress.isShowing()) progress.dismiss();
                            return;
                        }
                        progress.setTitle("Root 权限申请结果");
                        progress.setMessage(result + "\n\n本次仅检查 Root 身份，不修改 USB 权限或系统文件。");
                        progress.setCancelable(true);
                        progress.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(true);
                    });
                    screens.updateAdvancedStatus();
                }).show();
    }

    void refreshUiLayout() {
        configureWindow();
        buildScreen();
        if (settingsVisible) {
            showSettingsPageOf(settingsPage);
        } else {
            setContentView(rootPage);
        }
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        videoDisplayUpdate.schedule();
        if (isProjectionVisible()) {
            layoutRefreshPending = true;
            if (canShowProjection() && !waitingForProjectionFrame && protocolSession != null) {
                protocolSession.requestKeyFrame();
            }
        } else {
            refreshUiLayout();
        }
    }

    void showMain() {
        screens.releasePageViews();
        settingsVisible = false;
        if (projectionMode && phonePlugged && !hostPageRequested) {
            resumeProjection();
        }
        // SurfaceView 在独立图层中，不能对承载它的整个页面做透明度动画。
        if (rootPage.getParent() == null) setContentView(rootPage);
    }

    private void onCarPlayTapped() {
        if (phonePlugged) {
            resumeProjection();
            return;
        }
        BoxProtocolSession current = protocolSession;
        if (current == null || !current.isProtocolReady()) return;
        BoxProtocolSession.PairedDevice target = current.manualReconnectTarget();
        if (target == null) {
            Toast.makeText(this, "请在「" + Ui.BOX_SETTINGS + "」中指定回连手机", Toast.LENGTH_SHORT).show();
        } else {
            requestPhoneReconnect(current, target);
        }
    }

    private void requestPhoneReconnect(BoxProtocolSession current, BoxProtocolSession.PairedDevice target) {
        if (pendingReconnect == current) return;
        pendingReconnect = current;
        // USB 写入可能等待数秒，主页和设置页都不能阻塞界面。
        AsyncTask.execute(() -> {
            boolean sent = current.connectPairedPhone(target.getMac());
            uiHandler.post(() -> {
                if (pendingReconnect != current) return;
                pendingReconnect = null;
                if (isFinishing() || isDestroyed() || current != protocolSession || phonePlugged) return;
                Toast.makeText(this, sent ? "已请求连接 " + target : "回连失败，请检查盒子连接和配对状态",
                        Toast.LENGTH_SHORT).show();
            });
        });
    }

    private void resumeProjection() {
        oemHomeReturn.cancel();
        hostPageRequested = false;
        videoError = null;
        setProjectionMode(true);
        startProjectionFrameWait();
        updateStage();
        videoDisplayUpdate.schedule();
    }

    private void restoreVisibleProjection() {
        if (!activityVisible) return;
        // 桌面点击可能先于服务绑定或 onResume。两者都就绪后只消费一次，不能留给下次连接。
        if (connectionService != null && pendingLauncherTarget != null) {
            LauncherTarget target = pendingLauncherTarget;
            pendingLauncherTarget = null;
            if (!phonePlugged || firmwarePageVisible || appUpdatePageVisible) return;
            if (target == LauncherTarget.VIDEO_FOCUS && (!connectionClient.acceptsVideoFocus()
                    || protocolSession == null || !protocolSession.hasVideoFocusRequest(true))) return;
            if (target == LauncherTarget.PHONE && (protocolSession == null
                    || !protocolSession.carPlayConnected())) return;
            if (connectionDetails != null && connectionDetails.isShowing()) connectionDetails.dismiss();
            if (settingsVisible) showMain();
            if (hostPageRequested || !projectionMode) resumeProjection();
            if (target == LauncherTarget.PHONE) {
                protocolSession.requestPhonePage();
            } else if (target == LauncherTarget.NOW_PLAYING && protocolSession != null) {
                protocolSession.requestNowPlaying();
            }
        }
        if (connectionService != null && oemHomeReturn.consume() && hostPageRequested && phonePlugged) {
            resumeProjection();
        } else if (canShowProjection()) {
            startProjectionFrameWait();
        } else if (!projectionMode && !hostPageRequested && phonePlugged && protocolSession != null
                && !settingsVisible && !firmwarePageVisible && !appUpdatePageVisible) {
            // Activity 重建时还没有视频层，先请求一帧以进入投屏。
            protocolSession.requestKeyFrame();
        }
    }

    private boolean canShowProjection() {
        return activityVisible && phonePlugged && !hostPageRequested && isProjectionVisible();
    }

    private void startProjectionFrameWait() {
        if (!canShowProjection() || waitingForProjectionFrame) return;
        waitingForProjectionFrame = true;
        videoStarted = false;
        updateConnectionMask(projectionPreview.getDrawable() == null ? "正在进入 CarPlay" : null, true);
        keyFrameRequests = 0;
        frameWaitStartedMs = android.os.SystemClock.uptimeMillis();
        uiHandler.postDelayed(projectionFrameTimeout, PROJECTION_FRAME_TIMEOUT_MS);
        // onResume 和 Surface 创建顺序不固定。等两者都就绪后才开始请求。
        requestProjectionFrame();
    }

    private void requestProjectionFrame() {
        if (!waitingForProjectionFrame || !canShowProjection() || !videoRenderer.hasValidSurface()
                || protocolSession == null || keyFrameRequests >= MAX_KEY_FRAME_REQUESTS) return;
        protocolSession.requestKeyFrame();
        if (++keyFrameRequests < MAX_KEY_FRAME_REQUESTS) {
            uiHandler.postDelayed(projectionFrameRetry, KEY_FRAME_RETRY_MS);
        }
    }

    private void cancelProjectionFrameWait() {
        if (waitingForProjectionFrame) updateConnectionMask(null, false);
        waitingForProjectionFrame = false;
        uiHandler.removeCallbacks(projectionFrameRetry);
        uiHandler.removeCallbacks(projectionFrameTimeout);
    }

    /**
     * 回到车机自己的桌面。
     *
     * <p>用 {@code ACTION_MAIN + CATEGORY_HOME} 而不是 {@code moveTaskToBack}：
     * 车机上 PlayAuto 之上可能还压着别的 Activity，只"退一层"不一定能露出桌面。
     *
     * <p>若解析不到独立桌面（或解析结果就是自己，例如某些定制系统把 PlayAuto 设成了
     * HOME），退化为最小化，至少不会把用户留在原地什么都不发生。
     */
    boolean goToCarHome() {
        android.content.Intent home = new android.content.Intent(android.content.Intent.ACTION_MAIN)
                .addCategory(android.content.Intent.CATEGORY_HOME)
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
        android.content.pm.ResolveInfo target = getPackageManager().resolveActivity(home, 0);
        boolean independentHome = target != null && target.activityInfo != null
                && !getPackageName().equals(target.activityInfo.packageName);
        if (independentHome) {
            try {
                startActivity(home);
                return true;
            } catch (RuntimeException exception) {
                android.util.Log.w("AutoPlayOem", "启动车机桌面失败，改为最小化", exception);
            }
        } else {
            android.util.Log.w("AutoPlayOem", "没有独立车机桌面，改为最小化");
        }
        return moveTaskToBack(true);
    }

    void showSettings() {
        showSettingsPageOf(PAGE_SETTINGS);
    }

    void showMore() {
        showSettingsPageOf(PAGE_MORE);
    }

    void showAdvanced() {
        showSettingsPageOf(PAGE_ADVANCED);
    }

    boolean advancedFeaturesUnlocked() {
        return advancedUnlocked;
    }

    void onVersionTapped() {
        if (advancedUnlocked) {
            Toast.makeText(this, "高级功能已开启", Toast.LENGTH_SHORT).show();
            return;
        }
        long now = android.os.SystemClock.uptimeMillis();
        if (now - lastVersionTapMs > 3000) versionTapCount = 0;
        lastVersionTapMs = now;
        if (++versionTapCount >= 6) {
            advancedUnlocked = true;
            versionTapCount = 0;
            Toast.makeText(this, "高级功能已开启，本次运行有效", Toast.LENGTH_SHORT).show();
            showAdvanced();
        }
    }

    void onNavigationOverlayChanged(boolean enabled) {
        if (enabled && !AndroidCompat.canDrawOverlays(this)) {
            Toast.makeText(this, "请允许在其他应用上层显示导航数据", Toast.LENGTH_LONG).show();
            openOverlayPermission();
        }
        if (connectionService != null) connectionService.refreshNavigationOverlay();
    }

    void onAlbumCoverChanged(boolean enabled) {
        ConnectionService service = connectionService;
        if (service != null) service.setAlbumCoverEnabled(enabled);
    }

    void onGpsSharingChanged(boolean enabled) {
        if (enabled && !CarGps.permitted(this)) {
            getPreferences(MODE_PRIVATE).edit().putBoolean(CarGps.PREF_ENABLED, false).apply();
            if (Build.VERSION.SDK_INT >= 23) {
                try {
                    requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION,
                            Manifest.permission.ACCESS_COARSE_LOCATION}, REQUEST_CAR_GPS);
                    return;
                } catch (RuntimeException unavailable) {
                    Log.w("AutoPlay", "车机不支持请求定位权限");
                }
            }
            finishGpsPermission(false);
            return;
        }
        if (connectionService != null) connectionService.refreshGpsSharing();
    }

    private void finishGpsPermission(boolean granted) {
        getPreferences(MODE_PRIVATE).edit().putBoolean(CarGps.PREF_ENABLED, granted).apply();
        if (screens != null) screens.syncGpsToggle();
        if (connectionService != null) connectionService.refreshGpsSharing();
        if (!granted) Toast.makeText(this, "共享 GPS 需要精确定位权限，开关已关闭",
                Toast.LENGTH_LONG).show();
    }

    void showGpsSharingHelp() {
        new AlertDialog.Builder(this)
                .setTitle("车机 GPS 定位共享")
                .setMessage("连接 CarPlay 后，应用会通过 USB 设备向 iPhone 提供车机的定位、速度和行驶方向。"
                        + "切到后台也会继续共享，关闭开关、定位失效或断开连接后停止。"
                        + "\n\n请开启车机 GPS 并授予精确定位权限。可在「环境检测」查看定位状态和卫星数。"
                        + "部分设备需要重新连接 CarPlay 才能使用，是否采用车机定位由 iPhone 决定。")
                .setPositiveButton("知道了", null).show();
    }

    SettingsScreens.CheckResult checkGps() {
        if (connectionService != null) return connectionService.gpsStatus();
        return new SettingsScreens.CheckResult(false,
                getPreferences(MODE_PRIVATE).getBoolean(CarGps.PREF_ENABLED, false)
                        ? "等待连接服务" : "未开启共享");
    }

    void showNavigationOverlayHelp() {
        new AlertDialog.Builder(this)
                .setTitle("导航数据悬浮窗")
                .setMessage("显示下一步转向、路口距离和路名，以及全程剩余距离和时间。"
                        + "可拖动调整位置，点 × 关闭。需要「显示在其他应用上层」权限。")
                .setPositiveButton("知道了", null).show();
    }

    void openOverlayPermission() {
        Intent intent = new Intent(Build.VERSION.SDK_INT >= 23
                ? android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION
                : android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                android.net.Uri.parse("package:" + getPackageName()));
        try {
            startActivity(intent);
        } catch (android.content.ActivityNotFoundException exception) {
            android.util.Log.e("AutoPlay", "Overlay permission settings unavailable", exception);
            Toast.makeText(this, "此设备未提供悬浮窗授权页面，请在系统应用设置中查看",
                    Toast.LENGTH_LONG).show();
        }
    }

    void showSteeringLearning() {
        showSettingsPageOf(PAGE_STEERING);
    }

    private boolean steeringTabVisible() {
        return activityVisible && settingsVisible && !firmwarePageVisible
                && !appUpdatePageVisible && isSteeringPage();
    }

    String boxNameText(boolean bluetooth) {
        if (connectionService == null || connectionService.getSession() == null) {
            return "未连接盒子";
        }
        String name = bluetooth ? connectionService.boxBluetoothName : connectionService.boxWifiName;
        return name == null ? "尚未收到盒子上报" : name;
    }

    // ---- 导出日志 ----

    /**
     * 导出目录：优先外部私有目录（{@code Android/data/<包名>/files/logs}）。
     *
     * <p>这个目录用 USB 连电脑就能直接拷走，是目前车机上最可靠的取文件方式；
     * 外部存储不可用时（存储挂载异常）退回内部目录，仍可通过分享面板导出。
     */
    private File exportDirectory() {
        File external = getExternalFilesDir(null);
        if (external != null) {
            File dir = new File(external, "logs");
            if (dir.isDirectory() || dir.mkdirs()) return dir;
        }
        File dir = new File(getFilesDir(), "logs");
        if (!dir.isDirectory()) dir.mkdirs();
        return dir;
    }

    private static String exportStamp() {
        return new java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.US)
                .format(new java.util.Date());
    }

    /** 报告头部：时间、版本、机型、盒子和手机状态。 */
    private String exportHeader(String title) {
        StringBuilder header = new StringBuilder();
        header.append("PlayAuto ").append(title).append('\n')
                .append("导出时间：").append(new java.text.SimpleDateFormat(
                        "yyyy-MM-dd HH:mm:ss", java.util.Locale.US)
                        .format(new java.util.Date())).append('\n')
                .append("应用版本：").append(appVersion())
                .append("（").append(appVersionCode()).append("）\n")
                .append("系统：Android ").append(Build.VERSION.RELEASE)
                .append("（API ").append(Build.VERSION.SDK_INT).append("）\n")
                .append("机型：").append(Build.MANUFACTURER).append(' ').append(Build.MODEL);
        ConnectionService service = connectionService;
        if (service == null) {
            header.append("\n连接服务：尚未就绪");
        } else {
            int box = boxConnectionState();
            header.append("\n盒子：").append(connectionStateLabel(box))
                    .append("；手机：").append(connectionStateLabel(phoneConnectionState(box)));
        }
        return header.toString();
    }

    void exportDiagnosticLog() {
        showLogExportOptions("诊断日志", () -> {
                    String report = diagnosticReport();
                    saveLogForRootExplorer("诊断日志", DIAGNOSTIC_LOG_EXPORT_PREFIX, output -> {
                        output.write(report.getBytes(StandardCharsets.UTF_8));
                        return true;
                    }, () -> writeAndShare(report, DIAGNOSTIC_LOG_EXPORT_PREFIX, "Apple Carplay 诊断日志"));
                },
                () -> {
                    String report = diagnosticReport();
                    startLogUpload("诊断日志", "Diagnostic", output -> {
                        output.write(report.getBytes(StandardCharsets.UTF_8));
                        return true;
                    });
                });
    }

    /** 完整诊断日志：连接状态 + 导航原始 JSON + 导航对照。 */
    private String diagnosticReport() {
        ConnectionService service = connectionService;
        DiagnosticReport.Section link;
        DiagnosticReport.Section raw;
        DiagnosticReport.Section capture;
        if (service == null) {
            link = new DiagnosticReport.Section("连接状态", "连接服务尚未就绪，请返回首页等待连接后重试。");
            raw = new DiagnosticReport.Section("导航原始 JSON", "（无）");
            capture = new DiagnosticReport.Section("导航对照日志", "（无）");
        } else {
            link = new DiagnosticReport.Section("连接状态", service.usbDiagnostics());
            raw = new DiagnosticReport.Section("导航原始 JSON", service.navigationLogText());
            capture = new DiagnosticReport.Section("导航对照日志", service.navCaptureLogText());
        }
        return DiagnosticReport.build(exportHeader("诊断日志"),
                link, raw, capture);
    }

    void exportNavigationLog() {
        showLogExportOptions("导航日志", () -> saveLogForRootExplorer("导航日志", NAV_LOG_EXPORT_PREFIX,
                this::writeNavigationSnapshot, this::saveNavigationLog), this::startNavigationUpload);
    }

    private void showLogExportOptions(String title, Runnable save, Runnable upload) {
        new AlertDialog.Builder(this)
                .setTitle("导出" + title)
                .setItems(new String[]{"保存到文件", "上传日志"}, (dialog, choice) -> {
                    if (choice == 0) {
                        save.run();
                    } else {
                        upload.run();
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void saveLogForRootExplorer(String title, String prefix,
            LogFileExport.Snapshot source, Runnable fallback) {
        Intent explorer = getPackageManager().getLaunchIntentForPackage(ROOT_EXPLORER_PACKAGE);
        if (explorer == null) {
            fallback.run();
            return;
        }
        if (Build.VERSION.SDK_INT >= 23 && Build.VERSION.SDK_INT < 29
                && checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                        != PackageManager.PERMISSION_GRANTED) {
            if (pendingLogStorageResult != null) return;
            pendingLogStorageResult = granted -> {
                if (granted) saveLogAndOpenExplorer(title, prefix, source, explorer);
                else fallback.run();
            };
            requestPermissions(new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE}, REQUEST_LOG_STORAGE);
            return;
        }
        saveLogAndOpenExplorer(title, prefix, source, explorer);
    }

    private void saveLogAndOpenExplorer(String title, String prefix,
            LogFileExport.Snapshot source, Intent explorer) {
        NavigationLogFile.IO.execute(() -> {
            try {
                boolean saved = LogFileExport.save(this, prefix + exportStamp(), source);
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    if (!saved) {
                        Toast.makeText(this, "暂无已保存的" + title, Toast.LENGTH_SHORT).show();
                        return;
                    }
                    try {
                        startActivity(explorer);
                    } catch (ActivityNotFoundException | SecurityException exception) {
                        Log.w("AutoPlay", "无法打开 RE 文件管理器", exception);
                    }
                    Toast.makeText(this, title + "已保存到 " + LogFileExport.DIRECTORY,
                            Toast.LENGTH_LONG).show();
                });
            } catch (IOException | RuntimeException exception) {
                Log.e("AutoPlay", "导出" + title + "失败", exception);
                runOnUiThread(() -> Toast.makeText(this, "导出失败，请检查存储设备后重试",
                        Toast.LENGTH_LONG).show());
            }
        });
    }

    private void saveNavigationLog() {
        NavigationLogFile source = new NavigationLogFile(getFilesDir());
        NavigationLogFile.IO.execute(() -> {
            boolean hasData = source.hasData();
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                if (!hasData) {
                    Toast.makeText(this, "暂无已保存的导航日志", Toast.LENGTH_SHORT).show();
                    return;
                }
                Intent save = new Intent(Intent.ACTION_CREATE_DOCUMENT)
                        .addCategory(Intent.CATEGORY_OPENABLE)
                        .setType("text/plain")
                        .putExtra(Intent.EXTRA_TITLE, NAV_LOG_EXPORT_PREFIX + exportStamp() + ".txt");
                try {
                    startActivityForResult(save, REQUEST_EXPORT_NAVIGATION_LOG);
                } catch (ActivityNotFoundException exception) {
                    copyNavigationLog(null);
                }
            });
        });
    }

    private void startNavigationUpload() {
        startLogUpload("导航日志", "Navigation", this::writeNavigationSnapshot);
    }

    private boolean writeNavigationSnapshot(OutputStream output) throws IOException {
        NavigationLogFile source = new NavigationLogFile(getFilesDir());
        if (!source.hasData()) return false;
        source.copyTo(output);
        return true;
    }

    private void startLogUpload(String title, String logKind, LogFileExport.Snapshot source) {
        if (logUploadInProgress) {
            Toast.makeText(this, "正在上传日志", Toast.LENGTH_SHORT).show();
            return;
        }
        final URL endpoint;
        try {
            int resource = getResources().getIdentifier(
                    "navigation_upload_endpoint", "raw", getPackageName());
            if (resource == 0) throw new IOException("Navigation upload endpoint missing");
            try (java.io.BufferedReader reader = new java.io.BufferedReader(
                    new java.io.InputStreamReader(getResources().openRawResource(resource),
                            StandardCharsets.UTF_8))) {
                endpoint = NavigationLogUpload.tokenEndpoint(reader.readLine());
            }
        } catch (IOException exception) {
            Toast.makeText(this, "当前版本暂未接通日志上传", Toast.LENGTH_LONG).show();
            return;
        }
        BoxModel model = BoxModel.fromFirmwareVersion(boxVersion);
        String filename = "Apple-Carplay-Log-" + logKind + "-"
                + model.name() + "-" + exportStamp() + ".txt";
        logUploadInProgress = true;
        NavigationLogFile.IO.execute(() -> {
            File directory = new File(getCacheDir(), "upload-" + java.util.UUID.randomUUID());
            File snapshot = new File(directory, filename);
            try {
                if (!directory.mkdir()) throw new IOException("无法创建日志上传目录");
                boolean hasData;
                try (OutputStream output = new FileOutputStream(snapshot)) {
                    hasData = source.writeTo(output);
                }
                if (!hasData) {
                    snapshot.delete();
                    directory.delete();
                    finishLogUpload("暂无已保存的" + title);
                    return;
                }
                if (snapshot.length() > NavigationLogUpload.MAX_UPLOAD_BYTES) {
                    snapshot.delete();
                    directory.delete();
                    finishLogUpload(title + "超过上传大小上限，请保存到文件");
                    return;
                }
                AsyncTask.THREAD_POOL_EXECUTOR.execute(() -> {
                    try {
                        String key = NavigationLogUpload.upload(endpoint, snapshot);
                        Log.i("AutoPlay", title + "已上传：" + key);
                        finishLogUpload(title + "已上传到七牛云");
                    } catch (IOException | RuntimeException exception) {
                        Log.w("AutoPlay", title + "上传失败", exception);
                        finishLogUpload("上传失败，请检查网络后重试");
                    } finally {
                        snapshot.delete();
                        directory.delete();
                    }
                });
            } catch (IOException | RuntimeException exception) {
                snapshot.delete();
                directory.delete();
                finishLogUpload("无法打包" + title);
            }
        });
        Toast.makeText(this, "正在准备上传" + title, Toast.LENGTH_SHORT).show();
    }

    private void finishLogUpload(String message) {
        runOnUiThread(() -> {
            logUploadInProgress = false;
            if (!isFinishing() && !isDestroyed()) {
                Toast.makeText(this, message, Toast.LENGTH_LONG).show();
            }
        });
    }

    /** U 盘由系统文件选择器提供 URI，车机缺少选择器时保留本地文件并走分享。 */
    private void copyNavigationLog(Uri destination) {
        NavigationLogFile source = new NavigationLogFile(getFilesDir());
        NavigationLogFile.IO.execute(() -> {
            try {
                File fallback = destination == null
                        ? new File(exportDirectory(), NAV_LOG_EXPORT_PREFIX + exportStamp() + ".txt")
                        : null;
                try (OutputStream output = fallback != null ? new FileOutputStream(fallback)
                        : getContentResolver().openOutputStream(destination, "wt")) {
                    if (output == null) throw new IOException("无法打开目标文件");
                    source.copyTo(output);
                }
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    if (fallback == null) {
                        Toast.makeText(this, "导航日志已保存", Toast.LENGTH_LONG).show();
                    } else {
                        shareExportedFile(fallback, "", "Apple Carplay 导航日志");
                    }
                });
            } catch (IOException | RuntimeException exception) {
                Log.e("AutoPlay", "导出导航日志失败", exception);
                runOnUiThread(() -> Toast.makeText(this, "导出失败，请检查存储设备后重试",
                        Toast.LENGTH_LONG).show());
            }
        });
    }

    /**
     * 写文件并拉起分享面板。
     *
     * <p>分享面板里用户可以选「保存到文件」/微信/邮件；无论选什么，文件都已经落在
     * {@link #exportDirectory()}，所以即使车机上没有可分享的应用，也能用 USB 拷走。
     */
    private void writeAndShare(String content, String namePrefix, String title) {
        if (content == null) content = "";
        File file = new File(exportDirectory(), namePrefix + exportStamp() + ".txt");
        try {
            FileOutputStream out = new FileOutputStream(file);
            try {
                out.write(content.getBytes(StandardCharsets.UTF_8));
                out.flush();
            } finally {
                out.close();
            }
        } catch (IOException exception) {
            Log.e("AutoPlay", "写导出文件失败", exception);
            Toast.makeText(this, "导出失败：" + exception.getMessage(),
                    Toast.LENGTH_LONG).show();
            return;
        }
        Log.i("AutoPlay", "日志已导出：" + file.getAbsolutePath());
        shareExportedFile(file, content, title);
    }

    private void shareExportedFile(File file, String content, String title) {
        Intent send = new Intent(Intent.ACTION_SEND);
        send.setType("text/plain");
        send.putExtra(Intent.EXTRA_SUBJECT, title);
        // 文本也带上：个别车机没有能接收附件的应用时，至少还能直接粘贴
        send.putExtra(Intent.EXTRA_TEXT, content);
        Uri uri = LogShareProvider.uriFor(this, file);
        if (uri != null) {
            send.putExtra(Intent.EXTRA_STREAM, uri);
            send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        }
        Intent chooser = Intent.createChooser(send, "导出 " + title);
        chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            startActivity(chooser);
        } catch (Exception exception) {
            // 没有可分享的应用：退回纯提示 + 复制全文
            Log.w("AutoPlay", "无法拉起分享面板", exception);
            showExportFallback(file, content, title);
        }
    }

    /** 无分享目标时的兵底：显示路径，并提供「复制全文」。 */
    private void showExportFallback(File file, String content, String title) {
        new AlertDialog.Builder(this)
                .setTitle(title + " 已导出")
                .setMessage("文件已保存到：\n" + file.getAbsolutePath()
                        + "\n\n用 USB 连接电脑即可在该目录取走；"
                        + "也可以点「复制全文」后自行粘贴。")
                .setPositiveButton("复制全文", (dialog, which) -> copyToClipboard(content))
                .setNegativeButton("关闭", null)
                .show();
    }

    private void copyToClipboard(String content) {
        android.content.ClipboardManager clipboard =
                (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        if (clipboard == null) return;
        clipboard.setPrimaryClip(android.content.ClipData.newPlainText("PlayAuto 日志", content));
        Toast.makeText(this, "已复制到剪贴板", Toast.LENGTH_SHORT).show();
    }

    void requestEnvironmentMicrophone() {
        if (Build.VERSION.SDK_INT >= 23 && !AndroidCompat.hasMicrophone(this)) {
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQUEST_ENV_MICROPHONE);
        }
    }

    private void showOverlayPage(View view) {
        if (projectionMode) {
            cancelProjectionFrameWait();
            applyProjectionLayout();
        }
        setContentView(view);
        view.animate().cancel();
        if (projectionMode) {
            view.setAlpha(1f);
            return;
        }
        view.setAlpha(0f);
        view.animate().alpha(1f).setDuration(160).start();
    }

    void showSettingsPageOf(int page) {
        if (page == PAGE_ADVANCED && !advancedUnlocked) page = PAGE_MORE;
        settingsVisible = true;
        settingsPage = backStackPage(page);
        View view = createSettingsPage(page);
        showOverlayPage(view);
    }

    interface BooleanListener {
        void onChanged(boolean value);
    }

    interface IntListener {
        void onChanged(int value);
    }

    String[] resolutionChoices() {
        int[] screen = VideoPreferences.physicalSize(this);
        java.util.List<String> choices = VideoOptions.resolutions(screen[0], screen[1]);
        String selected = requestedVideoSizeLabel();
        if (!choices.contains(selected)) choices.add(selected);
        return choices.toArray(new String[0]);
    }

    String requestedVideoSizeLabel() {
        int[] size = getRequestedVideoSize();
        return size[0] + "x" + size[1];
    }

    void onVideoSettingsChanged() {
        videoDisplayUpdate.cancel();
        int[] size = getRequestedVideoSize();
        videoRenderer.setFrameRate(VideoPreferences.frameRate(getPreferences(MODE_PRIVATE)));
        if (connectionService != null) {
            connectionService.updateVideoSettings(size[0], size[1]);
        }
        Toast.makeText(this, "已更新显示参数；盒子或手机可能需要重连后生效",
                Toast.LENGTH_LONG).show();
    }

    String appVersion() {
        try {
            String version = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
            return version == null ? "未知" : version;
        } catch (PackageManager.NameNotFoundException exception) {
            return "未知";
        }
    }

    int appVersionCode() {
        try {
            return getPackageManager().getPackageInfo(getPackageName(), 0).versionCode;
        } catch (PackageManager.NameNotFoundException exception) {
            return 0;
        }
    }

    // ---- 在线更新 ----

    /** 首选通道：GitHub Releases API，弹窗正文直接展示 Release 的描述内容。 */
    private static final String UPDATE_RELEASE_API_URL =
            "https://api.github.com/repos/CuiYao631/playauto/releases/latest";

    /** 备用通道：Release 接口限流或不可用时退回仓库内的版本清单。 */
    private static final String UPDATE_CHECK_URL =
            "https://raw.githubusercontent.com/CuiYao631/playauto/main/update.json";

    void showUpdateCheck() {
        UpdateChecker.Variant variant;
        try {
            variant = UpdateChecker.Variant.fromPackage(getPackageManager().getApplicationInfo(
                    getPackageName(), PackageManager.GET_META_DATA));
        } catch (PackageManager.NameNotFoundException exception) {
            variant = null;
        }
        if (variant == null) {
            Toast.makeText(this, "无法识别当前安装版本", Toast.LENGTH_LONG).show();
            return;
        }
        checkAppUpdate(variant);
    }

    private void checkAppUpdate(UpdateChecker.Variant variant) {
        Toast.makeText(this, "正在检查更新...", Toast.LENGTH_SHORT).show();
        UpdateChecker.checkLatestRelease(UPDATE_RELEASE_API_URL, appVersion(), appVersionCode(), variant,
                new UpdateChecker.Callback() {
                    @Override
                    public void onUpdateAvailable(UpdateChecker.UpdateInfo info) {
                        showUpdateDialog(info);
                    }

                    @Override
                    public void onNoUpdate() {
                        Toast.makeText(CarPlayActivity.this, "已是最新版本", Toast.LENGTH_SHORT).show();
                    }

                    @Override
                    public void onError(String message) {
                        if (isFinishing() || isDestroyed()) return;
                        Log.w("MainActivity", "Release 接口不可用，改用版本清单：" + message);
                        checkUpdateManifest(variant);
                    }
                });
    }

    private void checkUpdateManifest(UpdateChecker.Variant variant) {
        UpdateChecker.check(UPDATE_CHECK_URL, appVersion(), appVersionCode(), variant,
                new UpdateChecker.Callback() {
                    @Override
                    public void onUpdateAvailable(UpdateChecker.UpdateInfo info) {
                        showUpdateDialog(info);
                    }

                    @Override
                    public void onNoUpdate() {
                        Toast.makeText(CarPlayActivity.this, "已是最新版本", Toast.LENGTH_SHORT).show();
                    }

                    @Override
                    public void onError(String message) {
                        Toast.makeText(CarPlayActivity.this, message, Toast.LENGTH_LONG).show();
                    }
                });
    }

    private void showUpdateDialog(UpdateChecker.UpdateInfo info) {
        if (isFinishing() || isDestroyed()) return;
        String message = "发现新版本 " + info.version
                + "\n\n更新内容：\n" + UpdateChecker.formatNotes(info.notes);
        new AlertDialog.Builder(this)
                .setTitle("软件更新")
                .setMessage(message)
                .setPositiveButton("立即更新", (dialog, which) -> downloadAndInstall(info.url, info.variant))
                .setNegativeButton("稍后", null)
                .show();
    }

    // ---- 盒子固件更新 ----

    /** 盒子固件服务端基址，与原版一致。 */
    private static final String BOX_FIRMWARE_BASE_URL = BoxFirmwareChecker.DEFAULT_BASE_URL;

    String boxFirmwareVersion() {
        ConnectionService service = connectionService;
        return service == null ? null : service.boxVersion;
    }

    void showBoxFirmwareCheck() {
        ConnectionService service = connectionService;
        if (service == null) {
            Toast.makeText(this, "请先连接盒子", Toast.LENGTH_SHORT).show();
            return;
        }
        String boxVersion = service.boxVersion;
        if (boxVersion == null || boxVersion.isEmpty()) {
            Toast.makeText(this, "尚未获取盒子固件版本，请稍候重试", Toast.LENGTH_LONG).show();
            return;
        }
        if (service.boxUuid == null || service.boxUuid.isEmpty()) {
            Toast.makeText(this, "尚未获取盒子信息（uuid/型号），请重新插拔盒子",
                    Toast.LENGTH_LONG).show();
            return;
        }

        Toast.makeText(this, "正在检查盒子固件…", Toast.LENGTH_SHORT).show();
        BoxFirmwareChecker.check(
                BOX_FIRMWARE_BASE_URL,
                "",
                appVersion(),
                boxVersion,
                service.boxUuid,
                service.boxManufacturer,
                service.boxProductType,
                service.boxFirmwareName == null || service.boxFirmwareName.isEmpty()
                        ? BoxFirmwareChecker.FIRMWARE_FILE_NAME : service.boxFirmwareName,
                new BoxFirmwareChecker.Callback() {
                    @Override
                    public void onResult(BoxFirmwareChecker.Info info, String token) {
                        if (info == null) {
                            Toast.makeText(CarPlayActivity.this,
                                    "盒子固件已是最新版本（" + boxVersion + "）",
                                    Toast.LENGTH_LONG).show();
                            return;
                        }
                        showBoxFirmwareDialog(info, token);
                    }

                    @Override
                    public void onError(String message) {
                        Toast.makeText(CarPlayActivity.this, message, Toast.LENGTH_LONG).show();
                    }
                });
    }

    private void showBoxFirmwareDialog(BoxFirmwareChecker.Info info, String token) {
        if (isFinishing() || isDestroyed()) return;
        StringBuilder message = new StringBuilder();
        message.append("当前版本：").append(boxFirmwareVersion()).append('\n');
        message.append("最新版本：").append(info.version).append('\n');
        if (info.size > 0) {
            message.append("包大小：")
                    .append(String.format(java.util.Locale.ROOT, "%.1f MB",
                            info.size / 1024.0 / 1024.0))
                    .append('\n');
        }
        if (info.forced) {
            message.append("\n⚠ 该版本为强制升级\n");
        }
        if (info.notes != null && !info.notes.isEmpty()) {
            message.append("\n更新说明：\n").append(info.notes);
        }
        message.append("\n\n升级过程中请勿拔出盒子或断电。");

        AlertDialog.Builder builder = new AlertDialog.Builder(this)
                .setTitle("盒子固件更新")
                .setMessage(message.toString())
                .setPositiveButton("下载并升级", (dialog, which) -> downloadBoxFirmware(info, token));
        if (!info.forced) {
            builder.setNegativeButton("稍后", null);
        }
        builder.show();
    }

    private void downloadBoxFirmware(BoxFirmwareChecker.Info info, String token) {
        BoxProtocolSession target = protocolSession;
        if (target == null || !target.isProtocolReady()) {
            Toast.makeText(this, "设备已断开，请重新检查固件", Toast.LENGTH_LONG).show();
            return;
        }
        ProgressBar progressBar = new ProgressBar(this, null,
                android.R.attr.progressBarStyleHorizontal);
        progressBar.setMax(100);
        progressBar.setProgress(0);

        TextView statusText = Ui.text(this, "正在下载固件…", 14, Ui.TEXT, false);
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setPadding(Ui.dp(this, 32), Ui.dp(this, 24), Ui.dp(this, 32), Ui.dp(this, 24));
        layout.addView(statusText);
        layout.addView(progressBar);

        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("下载盒子固件")
                .setView(layout)
                .setCancelable(false)
                .setNegativeButton("取消", null)
                .create();
        dialog.show();

        BoxFirmwareChecker.download(BOX_FIRMWARE_BASE_URL, token, info,
                getCacheDir(), new BoxFirmwareChecker.DownloadCallback() {
                    @Override
                    public void onProgress(long downloaded, long total) {
                        if (isFinishing() || isDestroyed() || !dialog.isShowing()) return;
                        if (total > 0) {
                            progressBar.setProgress((int) (downloaded * 100 / total));
                        }
                        statusText.setText(String.format(java.util.Locale.ROOT,
                                "已下载 %.1f / %.1f MB",
                                downloaded / 1024.0 / 1024.0, total / 1024.0 / 1024.0));
                    }

                    @Override
                    public void onSuccess(File file) {
                        if (isFinishing() || isDestroyed() || !dialog.isShowing()) return;
                        dialog.dismiss();
                        if (target != protocolSession || !target.isProtocolReady()) {
                            Toast.makeText(CarPlayActivity.this, "设备连接已变化，请重新检查固件",
                                    Toast.LENGTH_LONG).show();
                            return;
                        }
                        applyBoxFirmware(file);
                    }

                    @Override
                    public void onError(String message) {
                        if (isFinishing() || isDestroyed() || !dialog.isShowing()) return;
                        dialog.dismiss();
                        Toast.makeText(CarPlayActivity.this, message, Toast.LENGTH_LONG).show();
                    }
                });
    }

    private void applyBoxFirmware(File file) {
        ConnectionService service = connectionService;
        if (service == null) {
            Toast.makeText(this, "盒子已断开，无法升级", Toast.LENGTH_LONG).show();
            return;
        }
        byte[] image;
        try {
            image = readAllBytes(file);
        } catch (IOException exception) {
            Toast.makeText(this, "读取固件失败：" + exception.getMessage(),
                    Toast.LENGTH_LONG).show();
            return;
        }
        if (image.length > BoxProtocolSession.MAX_FIRMWARE_SIZE) {
            Toast.makeText(this, "固件包超过 50MB 上限", Toast.LENGTH_LONG).show();
            return;
        }
        boolean sent = service.sendFirmwareImage(image);
        if (sent) {
            firmwareSuppressed = false;
            firmwareShownProgress = 0;
            enterFirmwareUpgrading();
        } else {
            Toast.makeText(this, "固件下发失败，请查看连接状态", Toast.LENGTH_LONG).show();
        }
    }

    private static byte[] readAllBytes(File file) throws IOException {
        try (java.io.FileInputStream input = new java.io.FileInputStream(file);
             java.io.ByteArrayOutputStream output = new java.io.ByteArrayOutputStream()) {
            byte[] buffer = new byte[64 * 1024];
            int read;
            while ((read = input.read(buffer)) != -1) {
                output.write(buffer, 0, read);
            }
            return output.toByteArray();
        }
    }

    // ---- 盒子固件升级页面 ----

    interface FirmwarePage {
        View root();
        void setProgress(int percent);
        void setStatus(CharSequence text, int color);
        void setHint(CharSequence text);
        void setExitVisible(boolean visible);
    }

    FirmwarePage createFirmwarePage(String title, String warning, Runnable exit) {
        UpgradeProgressPage page = new UpgradeProgressPage(this, title, warning);
        page.setIndeterminate(false);
        page.setExitText("退出升级页");
        page.setOnExit(exit);
        return page;
    }

    /**
     * 固件升级专用页面：全屏展示进度，升级成功后等待盒子重启再自动退出。
     *
     * <p>进入条件由 {@link #syncFirmwareState} 决定：盒子开始上报 187/177，
     * 或本应用主动下发固件成功后立即进入。
     */
    private void showFirmwarePage() {
        if (firmwarePageVisible) {
            updateFirmwarePageUi();
            return;
        }
        firmwarePageVisible = true;
        if (firmwarePage == null) {
            firmwarePage = createFirmwarePage("盒子固件升级",
                    "升级过程中请勿拔出盒子或断开电源", this::exitFirmwarePage);
        }
        View page = firmwarePage.root();
        showOverlayPage(page);
        updateFirmwarePageUi();
    }

    private void updateFirmwarePageUi() {
        if (!firmwarePageVisible || firmwarePage == null) {
            return;
        }
        firmwarePage.setProgress(firmwareShownProgress < 0 ? 0 : firmwareShownProgress);

        switch (firmwarePagePhase) {
            case FIRMWARE_UPGRADING:
                firmwarePage.setStatus("正在升级盒子固件，请保持连接", Ui.TEXT);
                firmwarePage.setHint("升级完成后盒子会自动重启，请耐心等待");
                firmwarePage.setExitVisible(false);
                break;
            case FIRMWARE_WAIT_REBOOT:
                firmwarePage.setProgress(100);
                firmwarePage.setStatus("升级成功，正在重启盒子…", Ui.ACCENT);
                firmwarePage.setHint("已向盒子下发重启指令，重新连接后会自动退出本页面");
                firmwarePage.setExitVisible(true);
                break;
            case FIRMWARE_FAILED:
                firmwarePage.setStatus("升级失败", Ui.ERROR);
                firmwarePage.setExitVisible(true);
                break;
            default:
                firmwarePage.setStatus("正在准备升级…", Ui.TEXT);
                firmwarePage.setExitVisible(false);
                break;
        }
    }

    private void enterFirmwareUpgrading() {
        firmwarePagePhase = FIRMWARE_UPGRADING;
        if (firmwareShownProgress < 0) firmwareShownProgress = 0;
        uiHandler.removeCallbacks(firmwareRebootTimeout);
        showFirmwarePage();
    }

    private void enterFirmwareWaitReboot() {
        firmwarePagePhase = FIRMWARE_WAIT_REBOOT;
        firmwareShownProgress = 100;
        firmwareSawDisconnect = false;
        showFirmwarePage();
        updateFirmwarePageUi();
        uiHandler.removeCallbacks(firmwareRebootTimeout);
        uiHandler.postDelayed(firmwareRebootTimeout, FIRMWARE_REBOOT_TIMEOUT_MS);
    }

    private void enterFirmwareFailed(String message) {
        firmwarePagePhase = FIRMWARE_FAILED;
        showFirmwarePage();
        if (firmwarePage != null) firmwarePage.setHint(message);
        updateFirmwarePageUi();
        uiHandler.removeCallbacks(firmwareRebootTimeout);
    }

    private void setFirmwareProgress(int progress) {
        firmwareShownProgress = Math.max(0, Math.min(100, progress));
        updateFirmwarePageUi();
    }

    /** 升级流程结束，提示后返回之前的页面。 */
    private void finishFirmwarePage(String message) {
        uiHandler.removeCallbacks(firmwareRebootTimeout);
        firmwarePagePhase = FIRMWARE_IDLE;
        firmwareSawDisconnect = false;
        firmwareShownProgress = -1;
        firmwareSuppressed = true;
        firmwarePageVisible = false;
        if (message != null && !message.isEmpty()) {
            Toast.makeText(this, message, Toast.LENGTH_LONG).show();
        }
        if (settingsVisible) {
            showSettingsPageOf(settingsPage);
        } else {
            showMain();
        }
    }

    private void exitFirmwarePage() {
        if (firmwarePagePhase == FIRMWARE_UPGRADING) {
            Toast.makeText(this, "升级进行中，请勿退出", Toast.LENGTH_SHORT).show();
            return;
        }
        finishFirmwarePage(null);
    }

    /**
     * 根据服务层上报的固件状态推进页面。
     *
     * <p>状态来源：盒子 187 命令（1 开始 / 2 成功 / 3 失败 / 5~7 OTA）与 177 进度命令。
     */
    private void syncFirmwareState(ConnectionService service) {
        if (service == null) {
            return;
        }
        int status = service.firmwareStatus;
        int progress = service.firmwareProgress;
        boolean sessionAlive = service.getSession() != null;

        if (firmwareSuppressed) {
            if (status == 0 && progress < 0) {
                firmwareSuppressed = false;
            } else if (status == 1 || status == 5) {
                firmwareSuppressed = false;
            } else {
                return;
            }
        }

        if (firmwarePagePhase == FIRMWARE_IDLE) {
            if (status == 1 || status == 5 || progress >= 0) {
                enterFirmwareUpgrading();
                if (progress >= 0) setFirmwareProgress(progress);
            } else if (status == 2 || status == 6) {
                enterFirmwareWaitReboot();
            } else if (status == 3 || status == 7) {
                enterFirmwareFailed("盒子报告升级失败，请稍后重试或使用 U 盘升级");
            }
            return;
        }

        if (firmwarePagePhase == FIRMWARE_UPGRADING) {
            if (progress >= 0) setFirmwareProgress(progress);
            if (status == 2 || status == 6) {
                enterFirmwareWaitReboot();
            } else if (status == 3 || status == 7) {
                enterFirmwareFailed("盒子报告升级失败，请稍后重试或使用 U 盘升级");
            } else if (!sessionAlive) {
                enterFirmwareFailed("升级过程中盒子连接中断，请重新插拔盒子后确认固件版本");
            }
            return;
        }

        if (firmwarePagePhase == FIRMWARE_WAIT_REBOOT) {
            if (!sessionAlive) {
                // 盒子重启会先断开 USB。
                firmwareSawDisconnect = true;
            } else if (firmwareSawDisconnect && service.boxVersion != null
                    && !service.boxVersion.isEmpty()) {
                finishFirmwarePage("升级完成，盒子已重启（固件 " + service.boxVersion + "）");
            }
        }
    }

    // ---- 软件更新页面 ----

    /** 进入软件更新进度页。 */
    private void showAppUpdatePage() {
        if (appUpdatePageVisible) {
            updateAppUpdatePageUi();
            return;
        }
        appUpdatePageVisible = true;
        if (appUpdatePage == null) {
            appUpdatePage = new UpgradeProgressPage(this, "软件更新",
                    "下载过程中请保持网络连接，请勿退出");
            appUpdatePage.setExitText("退出更新页");
            appUpdatePage.setOnExit(this::exitAppUpdatePage);
        }
        View page = appUpdatePage.root();
        showOverlayPage(page);
        updateAppUpdatePageUi();
    }

    private void updateAppUpdatePageUi() {
        if (!appUpdatePageVisible || appUpdatePage == null) {
            return;
        }
        switch (appUpdatePhase) {
            case APP_UPDATE_DOWNLOADING:
                appUpdatePage.setIndeterminate(false);
                appUpdatePage.setStatus("正在下载新版本，请保持网络连接", Ui.TEXT);
                appUpdatePage.setHint("下载完成后会自动打开系统安装程序");
                appUpdatePage.setExitVisible(false);
                break;
            case APP_UPDATE_READY:
                appUpdatePage.setIndeterminate(false);
                appUpdatePage.setProgress(100);
                appUpdatePage.setStatus("下载完成，准备安装", Ui.ACCENT);
                appUpdatePage.setHint("即将打开系统安装程序，请按提示完成安装");
                appUpdatePage.setExitVisible(true);
                break;
            case APP_UPDATE_INSTALLING:
                appUpdatePage.setIndeterminate(true);
                appUpdatePage.setPercentText("安装中");
                appUpdatePage.setStatus("已打开系统安装程序", Ui.ACCENT);
                appUpdatePage.setHint("请在弹出的系统界面中确认安装；取消安装会回到本页面");
                appUpdatePage.setExitVisible(true);
                break;
            case APP_UPDATE_FAILED:
                appUpdatePage.setIndeterminate(false);
                appUpdatePage.setStatus("更新失败", Ui.ERROR);
                appUpdatePage.setHint(appUpdateFailure);
                appUpdatePage.setExitVisible(true);
                break;
            default:
                appUpdatePage.setIndeterminate(false);
                appUpdatePage.setProgress(0);
                appUpdatePage.setStatus("正在准备下载…", Ui.TEXT);
                appUpdatePage.setExitVisible(false);
                break;
        }
    }

    private void setAppUpdateProgress(int percent) {
        if (appUpdatePage == null) return;
        appUpdatePage.setIndeterminate(false);
        appUpdatePage.setProgress(percent);
    }

    private void failAppUpdate(String message) {
        appUpdateFailure = message;
        appUpdatePhase = APP_UPDATE_FAILED;
        showAppUpdatePage();
        updateAppUpdatePageUi();
    }

    /** 关闭更新页面，回到进入前的界面。 */
    private void finishAppUpdatePage(String toast) {
        appUpdatePageVisible = false;
        appUpdatePhase = APP_UPDATE_IDLE;
        appUpdateFailure = "";
        if (toast != null && !toast.isEmpty()) {
            Toast.makeText(this, toast, Toast.LENGTH_LONG).show();
        }
        if (settingsVisible) {
            showSettingsPageOf(settingsPage);
        } else {
            showMain();
        }
    }

    private void exitAppUpdatePage() {
        if (appUpdatePhase == APP_UPDATE_DOWNLOADING) {
            Toast.makeText(this, "正在下载更新，请稍候", Toast.LENGTH_SHORT).show();
            return;
        }
        finishAppUpdatePage(null);
    }

    private void downloadAndInstall(String downloadUrl, UpdateChecker.Variant expectedVariant) {
        appUpdatePhase = APP_UPDATE_DOWNLOADING;
        showAppUpdatePage();
        setAppUpdateProgress(0);
        updateAppUpdatePageUi();

        new AsyncTask<Void, Integer, Object>() {
            private String failure;

            @Override
            protected Object doInBackground(Void... params) {
                FileOutputStream fos = null;
                InputStream in = null;
                try {
                    File filesDir = getFilesDir();
                    File apkFile = new File(filesDir, "update.apk");
                    if (apkFile.exists()) apkFile.delete();

                    URL url = new URL(downloadUrl);
                    HttpURLConnection conn = (HttpURLConnection) url.openConnection();
                    conn.setConnectTimeout(15000);
                    conn.setReadTimeout(30000);
                    conn.setRequestMethod("GET");

                    int total = conn.getContentLength();
                    in = conn.getInputStream();
                    fos = new FileOutputStream(apkFile);

                    byte[] buf = new byte[8192];
                    int read;
                    long downloaded = 0;
                    while ((read = in.read(buf)) != -1) {
                        fos.write(buf, 0, read);
                        downloaded += read;
                        if (total > 0) {
                            publishProgress((int) (downloaded * 100 / total));
                        }
                    }
                    fos.close();
                    fos = null;
                    in.close();
                    in = null;
                    conn.disconnect();

                    if (downloaded <= 0) {
                        failure = "下载内容为空，请稍后重试";
                        return null;
                    }
                    android.content.pm.PackageInfo archive = getPackageManager().getPackageArchiveInfo(
                            apkFile.getAbsolutePath(), PackageManager.GET_META_DATA);
                    if (archive == null || !getPackageName().equals(archive.packageName)
                            || UpdateChecker.Variant.fromPackage(archive.applicationInfo) != expectedVariant) {
                        apkFile.delete();
                        failure = "下载的安装包与当前版本类型不匹配";
                        return null;
                    }
                    return apkFile;
                } catch (Exception e) {
                    android.util.Log.e("AutoPlay", "download error", e);
                    failure = "下载失败：" + e.getMessage();
                    return null;
                } finally {
                    try { if (fos != null) fos.close(); } catch (IOException ignored) {}
                    try { if (in != null) in.close(); } catch (IOException ignored) {}
                }
            }

            @Override
            protected void onProgressUpdate(Integer... values) {
                if (isFinishing() || isDestroyed()) return;
                setAppUpdateProgress(values[0]);
            }

            @Override
            protected void onPostExecute(Object result) {
                if (isFinishing() || isDestroyed()) return;
                if (result instanceof File) {
                    appUpdatePhase = APP_UPDATE_READY;
                    updateAppUpdatePageUi();
                    installApk((File) result);
                } else {
                    failAppUpdate(failure == null ? "下载失败，请稍后重试" : failure);
                }
            }
        }.executeOnExecutor(AsyncTask.THREAD_POOL_EXECUTOR);
    }

    private void installApk(File apkFile) {
        Intent intent = new Intent(Intent.ACTION_VIEW);
        intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK);

        if (Build.VERSION.SDK_INT >= 24) {
            Uri uri = UpdateFileProvider.getUriForFile(this,
                    "cn.autoplay.replacement.update", apkFile);
            intent.setDataAndType(uri, "application/vnd.android.package-archive");
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } else {
            intent.setDataAndType(Uri.fromFile(apkFile),
                    "application/vnd.android.package-archive");
        }

        try {
            startActivityForResult(intent, REQUEST_INSTALL_PACKAGE);
            appUpdatePhase = APP_UPDATE_INSTALLING;
            updateAppUpdatePageUi();
        } catch (Exception e) {
            android.util.Log.e("AutoPlay", "install error", e);
            failAppUpdate("无法打开安装程序：" + e.getMessage());
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQUEST_EXPORT_NAVIGATION_LOG && resultCode == RESULT_OK
                && data != null && data.getData() != null) {
            copyNavigationLog(data.getData());
        }
        if (requestCode == REQUEST_INSTALL_PACKAGE) {
            // 安装成功时进程会被替换；能回到这里说明用户取消了安装。
            if (appUpdatePageVisible) {
                finishAppUpdatePage("已取消安装");
            }
        }
    }

    String boxVersion() {
        return boxVersion;
    }

    private void refreshConnectionSettings() {
        if (connectionService != null) connectionService.refreshSettings();
    }

    void onBoxSettingsChanged() {
        if (connectionService != null) connectionService.refreshSettings();
        Toast.makeText(this, protocolSession == null
                ? "已保存，盒子握手成功后发送；部分设置需重连手机" : "已更新配置，部分设置需重连手机生效",
                Toast.LENGTH_LONG).show();
    }

    void onDecoderChanged() {
        int mode = getPreferences(MODE_PRIVATE).getInt("decoder_mode", VideoOptions.HARDWARE);
        videoRenderer.setDecoderMode(mode);
        videoError = null;
        connectionStatus.setText("盒子：已切换解码方式，等待关键帧");
        Toast.makeText(this, mode == 3 ? "已切换原版 OpenH264，固定使用 OpenGL ES 2.0 渲染"
                        : "已切换解码方式；设备不支持时会报告解码错误",
                Toast.LENGTH_LONG).show();
        onVideoSettingsChanged();
        showSettings();
    }

    void onRenderChanged() {
        Toast.makeText(this, getPreferences(MODE_PRIVATE).getInt("decoder_mode", 0) == 3
                        ? "系统解码渲染设置已保存；原版 OpenH264 固定使用 OpenGL ES 2.0"
                        : "已切换渲染方式，等待下一关键帧", Toast.LENGTH_LONG).show();
    }

    void onRebootBoxTapped() {
        ConnectionService service = connectionService;
        if (service == null) {
            Toast.makeText(this, "请先连接盒子", Toast.LENGTH_SHORT).show();
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("立即重启盒子")
                .setMessage("重启会让投屏中断数秒，盒子重新连接后自动恢复。确定重启？")
                .setPositiveButton("重启", (dialog, which) -> {
                    boolean sent = service.rebootBox();
                    Toast.makeText(this, sent
                            ? "已发送重启指令，等待盒子重新连接"
                            : "重启指令未送达，请检查盒子连接",
                            Toast.LENGTH_LONG).show();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    /**
     * 主动断开当前连接的手机（{@code CMD_MANUAL_DISCONNECT} 15）。
     *
     * <p>零负载命令，由盒子执行断开。断开后协议层会压制自动回连一段时间，
     * 避免「刚断开又被自动连接拉回来」。
     */
    void onManualDisconnectTapped() {
        ConnectionService service = connectionService;
        if (service == null) {
            Toast.makeText(this, "请先连接盒子", Toast.LENGTH_SHORT).show();
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("断开当前连接的手机")
                .setMessage("会让盒子立刻断开当前手机，投屏会中断。"
                        + "\n\n断开后 "
                        + (BoxProtocolSession.MANUAL_DISCONNECT_COOLDOWN_MS / 1000)
                        + " 秒内不会自动回连，避免刚断开又被连上。"
                        + "也可以通过「指定回连手机」立即连接。")
                .setPositiveButton("断开", (dialog, which) -> {
                    boolean sent = service.manualDisconnectPhone();
                    Toast.makeText(this, sent
                            ? "已要求盒子断开手机，等待手机退出"
                            : "断开指令未送达，请检查盒子连接",
                            Toast.LENGTH_LONG).show();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    void showAutoConnectDevicePicker() {
        if (phonePlugged) {
            Toast.makeText(this, "请先断开当前连接的手机", Toast.LENGTH_SHORT).show();
            return;
        }
        showPairedDevicePicker("指定回连手机", this::requestPhoneReconnect);
    }

    private interface PairedDeviceSelection {
        void onSelected(BoxProtocolSession session, BoxProtocolSession.PairedDevice device);
    }

    private void showPairedDevicePicker(String title, PairedDeviceSelection selection) {
        ConnectionService service = connectionService;
        BoxProtocolSession current = protocolSession;
        if (service == null || current == null || !current.isProtocolReady()) {
            Toast.makeText(this, "请先连接盒子", Toast.LENGTH_SHORT).show();
            return;
        }
        java.util.List<BoxProtocolSession.PairedDevice> devices = service.pairedDevices();
        if (devices.isEmpty()) {
            new AlertDialog.Builder(this)
                    .setTitle(title)
                    .setMessage("暂时没有已配对手机。请先完成蓝牙配对，或等盒子上报列表后重试。")
                    .setPositiveButton("知道了", null)
                    .show();
            return;
        }
        String[] labels = new String[devices.size()];
        for (int index = 0; index < devices.size(); index++) {
            labels[index] = devices.get(index).toString();
        }
        new AlertDialog.Builder(this)
                .setTitle(title)
                .setItems(labels, (dialog, which) -> {
                    if (service != connectionService || current != service.getSession() || !current.isProtocolReady()) {
                        Toast.makeText(this, "盒子连接已变化，请重新选择", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    selection.onSelected(current, devices.get(which));
                })
                .setNegativeButton("取消", null)
                .show();
    }

    void showPairedDeviceRemoval() {
        showPairedDevicePicker("删除已配对手机", (current, device) ->
                new AlertDialog.Builder(this)
                        .setTitle("删除配对")
                        .setMessage("将从盒子的已配对列表中删除：\n" + device
                                + "\n\n删除后盒子不会再自动回连这台手机，"
                                + "需要时可在手机上重新配对。")
                        .setPositiveButton("删除", (confirm, ignored) -> {
                            boolean sent = connectionService != null && current == connectionService.getSession()
                                    && connectionService.removePairedDevice(device.getMac());
                            Toast.makeText(this, sent
                                    ? "已从盒子删除 " + device
                                    : "删除失败，请检查盒子连接",
                                    Toast.LENGTH_LONG).show();
                        })
                        .setNegativeButton("取消", null)
                        .show());
    }

    void onBootAutoStartChanged(boolean enabled) {
        if (!enabled) {
            cancelBootNotification();
            return;
        }
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQUEST_BOOT_NOTIFICATIONS);
        } else {
            showBootAutoStartHelp();
        }
    }

    void showBootAutoStartHelp() {
        new AlertDialog.Builder(this)
                .setTitle("开机自动启动")
                .setMessage("开启后，在车机开机并解锁后启动 PlayAuto。请在车机系统的自启动/电池管理中允许本应用运行。"
                        + "\n\nAndroid 10 及以上限制后台弹出界面；没有系统允许的悬浮窗权限时，将显示启动通知，点击即可打开。"
                        + "请保持通知权限开启。部分车机还需要厂家提供自启动白名单。"
                        + "\n\n首次安装后需手动打开应用。强行停止应用后，需再次手动打开才能恢复接收开机广播。"
                        + "此功能不包含 USB 插入启动或手机连接后自动回到应用。")
                .setPositiveButton("知道了", null)
                .show();
    }

    /** Android 键码转状态机标识，与厂家广播码（如 {@code "VR"}）共存于同一套字符串键。 */
    private static String androidKeyId(int keyCode) {
        return "key:" + keyCode;
    }

    private void cancelBootNotification() {
        android.app.NotificationManager manager = (android.app.NotificationManager)
                getSystemService(Context.NOTIFICATION_SERVICE);
        if (manager != null) {
            manager.cancel(BootStartReceiver.NOTIFICATION_ID);
        }
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        int command = connectionService == null ? -1
                : connectionService.mediaCommand(event.getKeyCode());
        int longCommand = connectionService == null ? -1
                : connectionService.mediaCommand(event.getKeyCode(), true);
        boolean steeringVisible = steeringTabVisible();
        if (steeringVisible) {
            screens.recordSteeringKey(event, command);
        }
        if (steeringVisible || command >= 0) {
            SettingsScreens.logSteeringKey("activity", event, command);
        }
        if (steeringVisible && screens.handleSteeringKey(event)) {
            return true;
        }
        if ((command >= 0 || longCommand >= 0) && phonePlugged && protocolSession != null) {
            if (event.getAction() == KeyEvent.ACTION_DOWN) {
                if (event.getRepeatCount() == 0) {
                    if (longCommand < 0) {
                        // 只绑定了单击：按下立即执行，保持原有响应速度
                        return connectionService != null
                                && connectionService.sendSteeringCommand(command, "android");
                    }
                    // 已绑定长按：占位后启动计时器，满 800ms 自动触发，无需等松手
                    uiHandler.removeCallbacks(steeringLongPressTask);
                    steeringPress.begin(androidKeyId(event.getKeyCode()), command, longCommand,
                            android.os.SystemClock.elapsedRealtime());
                    uiHandler.postDelayed(steeringLongPressTask, SteeringProtocol.LONG_PRESS_MS);
                }
                return true;
            }
            if (event.getAction() == KeyEvent.ACTION_UP) {
                if (!steeringPress.isPressed(androidKeyId(event.getKeyCode()))) {
                    return super.dispatchKeyEvent(event);
                }
                uiHandler.removeCallbacks(steeringLongPressTask);
                boolean longFired = steeringPress.isLongFired();
                long held = steeringPress.heldMs(android.os.SystemClock.elapsedRealtime());
                int action = steeringPress.finish(android.os.SystemClock.elapsedRealtime());
                if (longFired) {
                    android.util.Log.i("AutoPlayKeys", "dispatch held=" + held
                            + "ms already fired long press, skip single");
                    return true;
                }
                android.util.Log.i("AutoPlayKeys", "dispatch held=" + held + "ms single=" + action);
                if (action >= 0 && connectionService != null) {
                    connectionService.sendSteeringCommand(action, "android");
                }
                return true;
            }
            return true;
        }
        return super.dispatchKeyEvent(event);
    }

    void onNightModeChanged() {
        refreshConnectionSettings();
    }

    void onMicrophoneEffectsChanged() {
        if (connectionService != null) connectionService.refreshMicrophoneEffects();
    }

    void onMicGainChanged(int decibels) {
        refreshConnectionSettings();
    }

    void onOutputGainChanged(int percent) {
        refreshConnectionSettings();
    }

    void onNavigationGainChanged(int percent) {
        refreshConnectionSettings();
    }

    void restoreDefaults() {
        getPreferences(MODE_PRIVATE).edit().clear().apply();
        cancelBootNotification();
        if (connectionService != null) {
            connectionService.refreshSettings();
            connectionService.updateBackgroundPolicy();
            connectionService.syncCarLogo();
        }
        videoRenderer.setDecoderMode(VideoOptions.HARDWARE);
        videoRenderer.setFrameRate(VideoPreferences.frameRate(getPreferences(MODE_PRIVATE)));
        int[] size = getRequestedVideoSize();
        if (connectionService != null) connectionService.updateVideoSettings(size[0], size[1]);
        refreshUiLayout();
    }

    SettingsScreens.CheckResult checkMicrophone() {
        if (!AndroidCompat.hasMicrophone(this)) {
            return new SettingsScreens.CheckResult(false, "待授权", "请授予麦克风权限");
        }
        int minBuffer = android.media.AudioRecord.getMinBufferSize(16000,
                android.media.AudioFormat.CHANNEL_IN_MONO, android.media.AudioFormat.ENCODING_PCM_16BIT);
        return minBuffer > 0
                ? new SettingsScreens.CheckResult(true, "已获录音权限 · 16 kHz 单声道")
                : new SettingsScreens.CheckResult(false, "无法使用麦克风");
    }

    SettingsScreens.CheckResult checkUsb() {
        if (usbManager == null) usbManager = (UsbManager) getSystemService(Context.USB_SERVICE);
        if (usbManager == null) return new SettingsScreens.CheckResult(false, "USB 服务不可用");
        for (UsbDevice device : UsbConnection.devices(usbManager).values()) {
            if (isTarget(device)) {
                return UsbConnection.hasPermission(usbManager, device)
                        ? new SettingsScreens.CheckResult(true, "已识别车机盒")
                        : new SettingsScreens.CheckResult(false, "待授权", "请授予 USB 访问权限");
            }
        }
        return new SettingsScreens.CheckResult(false, "未连接", "请连接 USB 设备");
    }

    /**
     * 环境检测：原车仪表投射组件（只判安装/启用，不代表服务在运行）。
     *
     * <p>只查 {@code tsetservices}：实测没有 {@code com.chinatsp.dual.service}
     * 也能操控仪表导航，检测它只会误报不可用。
     */
    SettingsScreens.CheckResult checkClusterComponents() {
        String[] packages = VehicleComponents.CLUSTER_PACKAGES;
        VehicleComponents.Presence[] states = new VehicleComponents.Presence[packages.length];
        for (int index = 0; index < packages.length; index++) {
            states[index] = VehicleComponents.presence(this, packages[index]);
            android.util.Log.i("AutoPlayClusterNavi",
                    packages[index] + " → " + VehicleComponents.describe(states[index]));
        }
        return VehicleComponents.cluster(packages, states);
    }

    /** 环境检测取最新的 MCU 采集状态。 */
    SettingsScreens.CheckResult checkMcu() {
        boolean classPresent = HeadlightNightMode.managerClassPresent();
        VehicleComponents.Presence servicePackage =
                VehicleComponents.presence(this, VehicleComponents.MCU_SERVICE_PACKAGE);
        ConnectionService service = connectionService;
        if (classPresent && !HeadlightNightMode.isEnabled(getPreferences(MODE_PRIVATE))) {
            return new SettingsScreens.CheckResult(false, "未开启", "夜间模式当前跟随手机");
        }
        SettingsScreens.CheckResult result = VehicleComponents.mcu(classPresent,
                servicePackage, service != null && service.mcuReadingValid(),
                service == null ? "连接服务尚未就绪" : service.mcuError(),
                service == null ? "未读取" : service.mcuRawStatus());
        android.util.Log.i("AutoPlayHeadlights", "环境检测 MCU：" + result.text);
        return classPresent ? result
                : new SettingsScreens.CheckResult(false, "不支持", "未检测到原车灯光接口");
    }

    private int[] getRequestedVideoSize() {
        return VideoPreferences.requestedSize(this, getPreferences(MODE_PRIVATE));
    }

    private void updateVideoSettingsFromDisplay() {
        if (connectionService == null) return;
        int[] size = getRequestedVideoSize();
        connectionService.updateVideoSettingsForDisplay(size[0], size[1]);
    }

    private void applySystemBars(boolean projecting) {
        // 全程隐藏导航栏，只有投屏时才隐藏状态栏并占用整个屏幕。
        int navigation = View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY;
        int fullscreen = View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN;
        View decor = getWindow().getDecorView();
        int flags = decor.getSystemUiVisibility() | navigation;
        decor.setSystemUiVisibility(projecting ? flags | fullscreen : flags & ~fullscreen);
    }

    private void setProjectionMode(boolean enabled) {
        if (!enabled && !projectionMode) return;
        projectionMode = enabled;
        applyProjectionLayout();
        if (!enabled && layoutRefreshPending) {
            layoutRefreshPending = false;
            refreshUiLayout();
        }
    }

    private boolean isProjectionVisible() {
        return projectionMode && !settingsVisible && !firmwarePageVisible && !appUpdatePageVisible;
    }

    private void applyProjectionLayout() {
        boolean projecting = isProjectionVisible();
        boolean showVideo = projecting && !hostPageRequested;
        if (connectionService != null) connectionService.refreshIncomingCallVisibility();
        // 旧车机的 SurfaceView 有独立窗口。先移除视频层，再恢复原车壁纸。
        if (videoRenderer.getParent() instanceof ViewGroup
                && (!showVideo || videoRenderer.getParent() != rootPage)) {
            pauseProjectionOutput();
            ((ViewGroup) videoRenderer.getParent()).removeView(videoRenderer);
        }
        projectionPreview.setProjecting(projecting);
        boolean wallpaperVisible = Ui.USE_WALLPAPER && !projecting;
        int background = wallpaperVisible ? android.graphics.Color.TRANSPARENT : android.graphics.Color.BLACK;
        // SurfaceView 首帧之前会在窗口上留透明区域，单设 View 黑底仍会露出壁纸。
        int wallpaper = WindowManager.LayoutParams.FLAG_SHOW_WALLPAPER;
        if (wallpaperVisible) getWindow().addFlags(wallpaper);
        else getWindow().clearFlags(wallpaper);
        getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(background));
        rootPage.setBackgroundColor(background);
        homeStage.setVisibility(projecting ? View.GONE : View.VISIBLE);
        if (showVideo && videoRenderer.getParent() == null) {
            rootPage.addView(videoRenderer, 0, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        }
        applySystemBars(projecting);
        updateRootPadding();
    }

    private boolean isTarget(UsbDevice device) {
        return ConnectionService.isTarget(device);
    }

    int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
