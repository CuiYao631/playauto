package cn.autoplay.replacement;

import android.app.AlertDialog;
import android.content.ComponentName;
import android.content.Intent;
import android.graphics.BitmapFactory;
import android.os.AsyncTask;
import android.os.Looper;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.android.controller.ServiceController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowAlertDialog;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;
import static org.robolectric.util.ReflectionHelpers.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 19, qualifiers = "w1920dp-h720dp-land-mdpi")
public class PhoneAndKeyTest {
    private static final boolean S111 = "s111".equals(BuildConfig.FLAVOR);

    private interface PayloadHook { void run() throws IOException; }
    private PayloadHook beforePayload;
    private final BlockingQueue<byte[]> writes = new LinkedBlockingQueue<>();
    private final UsbTransport usb = new UsbTransport() {
        public String name() { return "mock"; }
        public int bulkRead(byte[] b, int off, int n, int timeout) { return -1; }
        public int bulkWrite(byte[] b, int off, int n, int timeout) throws IOException {
            if (off == ProtocolFrame.HEADER_SIZE && beforePayload != null) beforePayload.run();
            writes.add(Arrays.copyOfRange(b, off, off + n));
            return n;
        }
        public void close() {}
    };
    private BoxProtocolSession session;
    private ServiceController<ConnectionService> controller;
    private ConnectionService service;

    @Before public void setUp() {
        controller = Robolectric.buildService(ConnectionService.class).create();
        service = controller.get();
        session = new BoxProtocolSession(usb, 1920, 720, 30, callInstanceMethod(service, "createProtocolListener"));
        setField(session, "protocolReady", true);
        setField(session, "pairedDevices", BoxProtocolSession.parseBluetoothPairList(
                "00:11:22:33:44:55Phone\naa:bb:cc:dd:ee:ffPhone\n"));
    }

    @After public void tearDown() {
        controller.destroy();
        session.close();
    }

    private ActivityController<MainActivity> startActivity() {
        var app = RuntimeEnvironment.getApplication();
        shadowOf(app).setComponentNameAndServiceForBindService(
                new ComponentName(app, ConnectionService.class), service.onBind(new Intent()));
        return Robolectric.buildActivity(MainActivity.class).setup();
    }

    @Test public void settingsMatchEditionAndExposePhonePicker() throws Exception {
        var activity = startActivity();
        try {
            MainActivity main = activity.get();
            main.showSettings();
            var info = main.getPackageManager().getApplicationInfo(main.getPackageName(),
                    android.content.pm.PackageManager.GET_META_DATA);
            assertEquals(BuildConfig.FLAVOR, UpdateChecker.Variant.fromPackage(info).marker);
            if (!S111) {
                assertTrue(find(main, "关于软件").isShown());
                ((View) find(main, "关于盒子").getParent()).performClick();
                assertTrue(find(main, "指定回连手机").isShown());
                assertTrue(find(main, "升级成功后重启盒子").isShown());
                assertTrue(find(main, "立即重启盒子").isShown());
                return;
            }
            View software = find(main, "关于软件");
            ViewGroup menu = (ViewGroup) software.getParent();
            assertSame(software, menu.getChildAt(menu.getChildCount() - 1));
            View box = find(main, "盒子配置");
            assertSame(box, menu.getChildAt(menu.getChildCount() - 2));
            box.performClick();
            assertTrue(find(main, "指定回连手机").isShown());
            ArrayList<View> switches = new ArrayList<>();
            main.findViewById(android.R.id.content).findViewsWithText(switches,
                    "升级成功后重启盒子", View.FIND_VIEWS_WITH_TEXT);
            assertTrue(switches.isEmpty());
            assertTrue(find(main, "立即重启盒子").isShown());
            software.performClick();
            assertTrue(find(main, "检查更新").isShown());
        } finally {
            activity.pause().stop().destroy();
        }
    }

    @Test public void nightModeDefaultsByEditionAndKeepsManualChoices() {
        var prefs = service.getSharedPreferences("MainActivity", 0);
        var activity = startActivity();
        try {
            MainActivity main = activity.get();
            main.showSettings();
            assertFalse(prefs.contains("night_mode"));
            assertEquals(S111, find(main, "大灯联动").isSelected());
            assertEquals(!S111, find(main, "跟随手机").isSelected());

            find(main, "跟随手机").performClick();
            assertEquals(2, prefs.getInt("night_mode", -1));
            assertTrue(main.checkMcu().text.contains("当前跟随手机"));
            main.showSettings();
            assertTrue(find(main, "跟随手机").isSelected());

            find(main, "大灯联动").performClick();
            assertEquals(3, prefs.getInt("night_mode", -1));
            assertFalse(main.checkMcu().text.contains("当前跟随手机"));
            main.showSettings();
            assertTrue(find(main, "大灯联动").isSelected());
        } finally {
            activity.pause().stop().destroy();
            prefs.edit().remove("night_mode").commit();
        }
    }

    @Test public void albumCoverToggleHidesRequestsAndRestoresCurrentSong() {
        var activity = startActivity();
        try {
            MainActivity main = activity.get();
            main.showSettings();
            if (S111) find(main, "导航设置").performClick();
            var row = (ViewGroup) find(main, "歌曲封面显示").getParent();
            var toggle = (android.widget.Switch) row.getChildAt(row.getChildCount() - 1);
            assertTrue(toggle.isChecked());

            service.phonePlugged = true;
            S111AlbumCover cover = getField(service, "albumCover");
            byte[] image = {1, 2, 3};
            setField(cover, "jpeg", image);
            setField(cover, "id", 42L);
            var prefs = service.getSharedPreferences("MainActivity", 0);
            row.performClick();
            assertFalse(prefs.getBoolean(S111AlbumCover.PREF_ENABLED, true));
            assertEquals(0L, lastTechState().getLongExtra("coverId", -1));
            assertFalse(lastTechState().hasExtra("coverJpeg"));

            service.refreshSettings();
            callInstanceMethod(service, "publishS111Music", ClassParameter.from(boolean.class, true));
            assertTrue(lastTechState().getBooleanExtra("connected", false));
            assertEquals(0L, lastTechState().getLongExtra("coverId", -1));
            assertFalse(lastTechState().hasExtra("coverJpeg"));

            toggle.performClick();
            assertTrue(prefs.getBoolean(S111AlbumCover.PREF_ENABLED, false));
            assertEquals(42L, lastTechState().getLongExtra("coverId", -1));
            assertArrayEquals(image, lastTechState().getByteArrayExtra("coverJpeg"));
            callInstanceMethod(service, "publishS111Music");
            assertFalse(lastTechState().hasExtra("coverJpeg"));
        } finally {
            activity.pause().stop().destroy();
        }
    }

    private static Intent lastTechState() {
        var broadcasts = shadowOf(RuntimeEnvironment.getApplication()).getBroadcastIntents();
        for (int i = broadcasts.size() - 1; i >= 0; --i) {
            Intent intent = broadcasts.get(i);
            if ("com.incall.apps.launchertechnology".equals(intent.getPackage())
                    && "cn.autoplay.replacement.s111.MUSIC_STATE".equals(intent.getAction())) return intent;
        }
        throw new AssertionError("Missing Tech music state");
    }

    @Test public void oemIconAndLabelMatchEditionAfterSwitchingFromStandard() throws Exception {
        var prefs = service.getSharedPreferences("MainActivity", 0);
        assertEquals("CarLogo/Changan.png", EditionPreferences.carLogo(prefs));
        prefs.edit().putString("CarPlayOEMIconPath", "CarLogo/Audi.png")
                .putString("CarPlayOEMIconName", "奥迪").commit();
        setField(service, "session", session);
        service.syncCarLogo();

        assertArrayEquals(BoxProtocolSession.createCarBrandPayload(S111 ? 0 : 1), readPayload(20));
        for (int size : new int[]{120, 180, 256}) {
            byte[] image = readBoxFile("/etc/icon_" + size + "x" + size + ".png");
            var icon = BitmapFactory.decodeByteArray(image, 0, image.length);
            assertEquals(size, icon.getWidth());
            assertEquals(size, icon.getHeight());
            if (size == 180) {
                try (var source = service.getAssets().open(S111 ? "CarLogo/Changan.png" : "CarLogo/Audi.png")) {
                    assertTrue(icon.sameAs(BitmapFactory.decodeStream(source)));
                }
            }
        }
        assertArrayEquals(new byte[]{1, 0, 0, 0}, readPayload(9));
        String config = new String(readBoxFile("/etc/airplay.conf"), StandardCharsets.UTF_8);
        assertTrue(config.contains("oemIconVisible = 1\n"));
        assertTrue(config.contains("oemIconLabel = " + (S111 ? "长安" : "奥迪") + "\n"));
        assertEquals("CarLogo/Audi.png", prefs.getString("CarPlayOEMIconPath", ""));
    }

    @Test public void firmwareProgressBlocksExitAndWaitsForRebootOnBothEditions() {
        var activity = startActivity();
        try {
            MainActivity main = activity.get();
            main.showSettings();
            if (S111) find(main, "盒子配置").performClick();
            service.firmwareStatus = 1;
            service.firmwareProgress = 68;
            callInstanceMethod(main, "syncFirmwareState", ClassParameter.from(ConnectionService.class, service));
            CarPlayActivity.FirmwarePage page = getField(main, "firmwarePage");
            assertEquals(!S111, page instanceof UpgradeProgressPage);
            if (S111) {
                assertTrue(find(main, "盒子配置").isSelected());
                assertFalse(find(main, "导航设置").isClickable());
                for (String control : new String[]{"返回车机主页", "用户中心", "原车语音"}) {
                    assertFalse(find(main, control).isEnabled());
                }
                assertTrue(find(main, "返回").performClick());
                assertTrue(page.root().isShown());
            }
            assertTrue(find(main, "68%").isShown());
            assertTrue(find(main, "升级过程中请勿拔出盒子或断开电源").isShown());
            var exits = new ArrayList<View>();
            page.root().findViewsWithText(exits, "退出升级页", View.FIND_VIEWS_WITH_TEXT);
            assertTrue(exits.stream().noneMatch(View::isShown));
            main.onBackPressed();
            assertTrue(page.root().isShown());

            service.firmwareStatus = 2;
            service.firmwareProgress = 100;
            callInstanceMethod(main, "syncFirmwareState", ClassParameter.from(ConnectionService.class, service));
            assertTrue(find(main, "100%").isShown());
            assertTrue(find(main, "升级成功，正在重启盒子…").isShown());
            assertTrue(find(main, "退出升级页").performClick());
            assertFalse(page.root().isShown());
            if (S111) assertTrue(find(main, "盒子配置").isSelected());
            assertTrue(writes.isEmpty());
        } finally {
            activity.pause().stop().destroy();
        }
    }

    @Test public void failedFirmwareUpgradeShowsReasonAndAllowsBack() {
        var activity = startActivity();
        try {
            MainActivity main = activity.get();
            if (S111) {
                main.showSettings();
                find(main, "导航设置").performClick();
            }
            service.firmwareStatus = 7;
            service.firmwareProgress = -1;
            callInstanceMethod(main, "syncFirmwareState", ClassParameter.from(ConnectionService.class, service));
            assertTrue(find(main, "升级失败").isShown());
            assertTrue(find(main, "盒子报告升级失败，请稍后重试或使用 U 盘升级").isShown());
            assertTrue(find(main, "退出升级页").isShown());
            main.onBackPressed();
            assertFalse((boolean) getField(main, "firmwarePageVisible"));
            if (S111) assertTrue(find(main, "导航设置").isSelected());
            assertTrue(writes.isEmpty());
        } finally {
            activity.pause().stop().destroy();
        }
    }

    @Test public void upgradeRebootHonorsEditionPreference() throws Exception {
        service.getSharedPreferences("MainActivity", 0).edit().putBoolean("reboot_after_upgrade", false).commit();
        setField(session, "protocolReady", false);
        setField(service, "session", session);
        service.refreshSettings();
        setField(session, "protocolReady", true);
        assertTrue(writes.isEmpty());
        callInstanceMethod(session, "scheduleRebootAfterUpgrade");
        callInstanceMethod(session, "scheduleRebootAfterUpgrade");
        if (!S111) {
            assertFalse(getField(session, "rebootRequested"));
            assertTrue(writes.isEmpty());
            return;
        }
        assertArrayEquals(BoxProtocolSession.createRebootFrame(), writes.poll(4, TimeUnit.SECONDS));
        assertNull(writes.poll(150, TimeUnit.MILLISECONDS));
    }

    @Test public void advancedSettingsShowPermissionsAndVoiceWithoutRemovedControls() {
        var activity = startActivity();
        try {
            MainActivity main = activity.get();
            main.showSettings();
            for (int i = 0; i < 6; i++) main.onVersionTapped();
            assertTrue(main.advancedFeaturesUnlocked());
            for (String label : new String[]{"Root 授权状态", "申请 Root 权限", "系统应用身份",
                    "USB 权限状态", "USB 管理权限", "当前通道", "禁用语音按键唤醒", "禁用原车语音助理"}) {
                assertTrue(label, find(main, label).isShown());
            }
            for (String label : new String[]{"仪表数据", "完整仪表导航", "盒子指令日志"}) {
                ArrayList<View> matches = new ArrayList<>();
                main.findViewById(android.R.id.content).findViewsWithText(matches, label,
                        View.FIND_VIEWS_WITH_TEXT | View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION);
                assertTrue(label, matches.isEmpty());
            }
            setField(service, "connection", usb);
            main.screens.updateAdvancedUsb();
            assertTrue(find(main, usb.name()).isShown());
            setField(service, "connection", null);
            main.screens.updateAdvancedUsb();
            assertTrue(find(main, "未连接").isShown());
            assertTrue(find(main, "连接详情").performClick());
            AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
            assertTrue(dialog.isShowing());
            assertTrue(shadowOf(dialog).getMessage().toString().contains("USB 设备："));
            dialog.dismiss();
            String report = callInstanceMethod(main, "diagnosticReport");
            assertFalse(report.contains("盒子指令日志"));
            assertTrue(report.contains("连接状态"));
            assertTrue(report.contains("导航原始 JSON"));
            assertTrue(report.contains("导航对照日志"));
            assertTrue(find(main, "申请 Root 权限").performClick());
            AlertDialog request = ShadowAlertDialog.getLatestAlertDialog();
            assertTrue(request.isShowing());
            request.getButton(AlertDialog.BUTTON_NEGATIVE).performClick();
            main.onBackPressed();
            assertNull(main.screens.advanced);
            assertTrue(writes.isEmpty());
        } finally {
            setStaticField(CarPlayActivity.class, "advancedUnlocked", false);
            activity.pause().stop().destroy();
        }
    }

    @Test public void boxSettingsShowConnectionDetailsWithoutUnlockOrConnectedBox() {
        var activity = startActivity();
        try {
            MainActivity main = activity.get();
            main.showSettings();
            assertFalse(main.advancedFeaturesUnlocked());
            if (S111) {
                find(main, "盒子配置").performClick();
                View row = (View) find(main, "连接详情").getParent();
                assertTrue(row.performClick());
            } else {
                assertTrue(find(main, "查看连接详情").performClick());
            }
            AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
            assertTrue(dialog.isShowing());
            String message = shadowOf(dialog).getMessage().toString();
            assertTrue(message.contains("盒子："));
            assertTrue(message.contains("手机："));
            assertEquals(message.indexOf("盒子："), message.lastIndexOf("盒子："));
            assertEquals(message.indexOf("手机："), message.lastIndexOf("手机："));
            assertTrue(message.contains("USB 设备："));
            assertTrue(message.contains("当前通道：未连接"));
            dialog.dismiss();
            if (S111) assertTrue(find(main, "盒子配置").isSelected());
            assertTrue(writes.isEmpty());
        } finally {
            activity.pause().stop().destroy();
        }
    }

    @Test public void pickerOnlyConnectsSelectedAddressAndKeepsPairList() throws Exception {
        var activity = startActivity();
        try {
            setField(service, "session", session);
            setField(session, "autoConnectSuppressedUntil", Long.MAX_VALUE);
            ConnectionService.Client client = getField(activity.get(), "connectionClient");
            client.onConnectionState();
            activity.get().showAutoConnectDevicePicker();
            AlertDialog picker = ShadowAlertDialog.getLatestAlertDialog();
            assertEquals(2, picker.getListView().getCount());
            assertTrue(writes.isEmpty());
            shadowOf(picker).clickOnItem(1);
            shadowOf(Looper.getMainLooper()).idle();
            CountDownLatch finished = new CountDownLatch(1);
            AsyncTask.execute(finished::countDown);
            assertTrue(finished.await(2, TimeUnit.SECONDS));
            assertWrite(17, "AA:BB:CC:DD:EE:FF".getBytes(StandardCharsets.US_ASCII));
            assertEquals(2, session.getPairedDevices().size());
            assertFalse(callInstanceMethod(session, "autoConnectSuppressed"));
            assertNull(session.manualReconnectTarget());
        } finally {
            activity.pause().stop().destroy();
        }
    }

    @Test public void selectedPhonePreventsQueuedAutoConnectFromSendingAnotherCommand() throws Exception {
        setField(session, "boxSupportsAutoConnect", true);
        setField(session, "firmwareReported", true);
        assertTrue(callInstanceMethod(session, "canAutoConnect"));
        assertTrue(session.connectPairedPhone("aa:bb:cc:dd:ee:ff"));
        assertWrite(17, "AA:BB:CC:DD:EE:FF".getBytes(StandardCharsets.US_ASCII));
        // A delayed CMD 1002 task may already be queued when a phone is selected.
        assertTrue(callInstanceMethod(session, "dispatchPendingAutoConnect"));
        assertTrue(writes.isEmpty());
    }

    @Test public void pickerOpenedBeforeUsbDisconnectCannotWriteToOldDevice() {
        var activity = startActivity();
        try {
            setField(service, "session", session);
            ConnectionService.Client client = getField(activity.get(), "connectionClient");
            client.onConnectionState();
            activity.get().showAutoConnectDevicePicker();
            AlertDialog picker = ShadowAlertDialog.getLatestAlertDialog();
            setField(service, "session", null);
            shadowOf(picker).clickOnItem(0);
            shadowOf(Looper.getMainLooper()).idle();
            assertEquals("盒子连接已变化，请重新选择",
                    org.robolectric.shadows.ShadowToast.getTextOfLatestToast());
            assertTrue(writes.isEmpty());
        } finally {
            activity.pause().stop().destroy();
        }
    }

    @Test public void staleSelectionAndActivePhoneCannotBeOverridden() {
        assertFalse(session.connectPairedPhone("11:11:11:11:11:11"));
        setField(session, "phonePlugged", true);
        assertFalse(session.connectPairedPhone("00:11:22:33:44:55"));
        setField(session, "phonePlugged", false);
        session.close();
        assertFalse(session.connectPairedPhone("00:11:22:33:44:55"));
        assertTrue(writes.isEmpty());
    }

    @Test public void srcHonorsExistingBindingInForegroundAndBackground() throws Exception {
        setField(service, "session", session);
        setField(session, "phonePlugged", true);
        service.phonePlugged = true;
        var prefs = service.getSharedPreferences("MainActivity", 0);
        prefs.edit().putInt("steering_protocol", 0).commit();
        assertEquals(-1, SteeringProtocol.vendorCommand(prefs, "SRC"));
        pressVendorKey("SRC");
        assertTrue(writes.isEmpty());
        prefs.edit().putInt("steering_cs35plus_vendor_SRC", 203).commit();
        for (boolean visible : new boolean[]{true, false}) {
            setField(service, "clientVisible", visible);
            pressVendorKey("SRC");
            assertWrite(8, new byte[]{(byte) 203, 0, 0, 0});
        }
    }

    @Test public void sidebarLearnsSrcAndOnlyCapturesWhileLearning() throws Exception {
        var activity = startActivity();
        try {
            MainActivity main = activity.get();
            var prefs = main.getPreferences(0);
            main.showSettings();
            if (S111) find(main, "方控学习").performClick();
            else main.showSteeringLearning();
            assertTrue(main.isSteeringPage());
            assertTrue(find(main, "学习上一曲 / 挂断").isShown());
            assertTrue(find(main, "学习下一曲 / 接听").isShown());
            assertEquals(10001, SteeringProtocol.vendorCommand(prefs, "PRE"));
            find(main, "学习播放 / 暂停").performClick();
            assertTrue(find(main, "学习播放 / 暂停").isSelected());
            pressVendorKey("SRC");
            assertEquals(203, SteeringProtocol.vendorCommand(prefs, "SRC"));
            assertFalse(find(main, "学习播放 / 暂停").isSelected());
            assertTrue(find(main, "单击：厂家 SRC").isShown());
            assertTrue(writes.isEmpty());

            find(main, "学习返回").performClick();
            find(main, "取消学习").performClick();
            pressVendorKey("SRC");
            assertEquals(203, SteeringProtocol.vendorCommand(prefs, "SRC"));
            find(main, "学习返回").performClick();
            if (S111) find(main, "导航设置").performClick();
            else main.showSettings();
            if (S111) find(main, "方控学习").performClick();
            else main.showSteeringLearning();
            setField(service, "session", session);
            setField(session, "phonePlugged", true);
            service.phonePlugged = true;
            pressVendorKey("SRC");
            assertWrite(8, new byte[]{(byte) 203, 0, 0, 0});
            assertEquals(203, SteeringProtocol.vendorCommand(prefs, "SRC"));
        } finally {
            activity.pause().stop().destroy();
        }
    }

    @Test public void oldGenericSelectionCannotOverrideCs35PlusOrItsLearnedKeys() {
        var prefs = service.getSharedPreferences("MainActivity", 0);
        String genericKey = "steering_key_" + KeyEvent.KEYCODE_F8;
        prefs.edit().putInt("steering_protocol", 0).putBoolean("steering_protocol_migrated", true)
                .putInt(genericKey, 106).putInt("steering_cs35plus_key_" + KeyEvent.KEYCODE_F8, 200)
                .putInt("steering_cs35plus_vendor_SRC", 203).commit();
        var activity = startActivity();
        try {
            MainActivity main = activity.get();
            main.showSteeringLearning();
            assertTrue(main.isSteeringPage());
            for (String label : new String[]{"方控协议", "通用", "长安 CS35Plus"}) {
                ArrayList<View> matches = new ArrayList<>();
                main.findViewById(android.R.id.content).findViewsWithText(matches, label, View.FIND_VIEWS_WITH_TEXT);
                assertTrue(label, matches.isEmpty());
            }
            assertEquals(200, service.mediaCommand(KeyEvent.KEYCODE_F8));
            assertTrue(find(main, "单击：厂家 SRC").isShown());
            assertEquals(10001, SteeringProtocol.vendorCommand(prefs, "PRE"));
            assertEquals(200, SteeringProtocol.vendorCommand(prefs, "VR"));
            assertEquals(10003, SteeringProtocol.vendorCommand(prefs, "VR", true));
            find(main, "学习播放 / 暂停").performClick();
            pressF8(main);
            assertEquals(203, SteeringProtocol.androidCommand(prefs, KeyEvent.KEYCODE_F8));
            find(main, "清除已学习按键").performClick();
            ShadowAlertDialog.getLatestAlertDialog().getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            shadowOf(Looper.getMainLooper()).idle();
            assertEquals(-1, SteeringProtocol.androidCommand(prefs, KeyEvent.KEYCODE_F8));
            assertEquals(10002, SteeringProtocol.vendorCommand(prefs, "NEXT"));
            assertEquals(-1, SteeringProtocol.vendorCommand(prefs, "SRC"));
            assertEquals(106, prefs.getInt(genericKey, -1));
            main.onBackPressed();
            if (!S111) main.onBackPressed();
            assertFalse(getField(main, "settingsVisible"));
        } finally {
            activity.pause().stop().destroy();
        }
    }

    @Test public void callBannerKeepsCallerAndHangsUpOnlyTheCurrentCall() throws Exception {
        shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(android.Manifest.permission.SYSTEM_ALERT_WINDOW);
        IncomingCallOverlay overlay = getField(service, "incomingCallOverlay");
        setField(session, "phonePlugged", true);
        setField(session, "phoneType", 3);
        phoneAudioControl(14);
        shadowOf(Looper.getMainLooper()).idle();
        IncomingCallBanner banner = getField(overlay, "window");
        ArrayList<View> actions = banner.getTouchables();
        assertEquals(2, actions.size());
        assertTrue(actions.contains(banner.answer));
        assertTrue(actions.contains(banner.reject));
        android.widget.TextView caller = getField(banner, "caller");
        android.widget.TextView number = getField(banner, "number");
        assertEquals("未知来电", caller.getText().toString());
        overlay.updateCaller("", "123456");
        assertEquals("123456", caller.getText().toString());
        assertEquals(View.GONE, number.getVisibility());
        overlay.updateCaller("联系人", "");
        assertEquals("联系人", caller.getText().toString());
        assertEquals("123456", number.getText().toString());
        assertEquals(View.VISIBLE, number.getVisibility());
        banner.answer.performClick();
        assertWrite(8, new byte[]{44, 1, 0, 0});
        assertFalse(banner.reject.isEnabled());
        phoneAudioControl(4);
        shadowOf(Looper.getMainLooper()).idle();
        assertSame(banner, getField(overlay, "window"));
        assertConnectedBanner(banner);
        assertEquals("联系人", caller.getText().toString());
        assertEquals("123456", number.getText().toString());
        banner.answer.performClick();
        banner.reject.performClick();
        banner.reject.performClick();
        awaitCommands();
        assertWrite(8, new byte[]{45, 1, 0, 0});
        assertTrue(writes.isEmpty());
        assertSame(banner, getField(overlay, "window"));
        phoneAudioControl(5);
        shadowOf(Looper.getMainLooper()).idle();
        assertNull(getField(overlay, "window"));
        phoneAudioControl(14);
        shadowOf(Looper.getMainLooper()).idle();
        IncomingCallBanner next = getField(overlay, "window");
        banner.reject.performClick();
        assertNotSame(banner, next);
        assertEquals("拒接", next.reject.getText().toString());
        assertSame(next, getField(overlay, "window"));
        next.reject.performClick();
        assertWrite(8, new byte[]{45, 1, 0, 0});
    }

    private static void assertConnectedBanner(IncomingCallBanner banner) {
        assertNotNull(banner);
        android.widget.TextView status = getField(banner, "status");
        assertEquals("通话中", status.getText().toString());
        assertEquals(View.GONE, banner.answer.getVisibility());
        assertFalse(banner.answer.isEnabled());
        assertEquals("挂断", banner.reject.getText().toString());
        assertTrue(banner.reject.isEnabled());
    }

    @Test public void ringingBannerFollowsPageAndForegroundWithoutLosingCaller() throws Exception {
        shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(android.Manifest.permission.SYSTEM_ALERT_WINDOW);
        service.phonePlugged = true;
        setField(session, "phonePlugged", true);
        setField(session, "phoneType", 3);
        IncomingCallOverlay overlay = getField(service, "incomingCallOverlay");
        var activity = startActivity();
        try {
            MainActivity main = activity.get();
            assertTrue(main.stagePicture.performClick());
            phoneAudioControl(14);
            shadowOf(Looper.getMainLooper()).idle();
            overlay.updateCaller("联系人", "123456");
            assertNull(getField(overlay, "window"));

            main.showSettings();
            IncomingCallBanner settings = getField(overlay, "window");
            assertNotNull(settings);
            android.widget.TextView caller = getField(settings, "caller");
            assertEquals("联系人", caller.getText().toString());
            main.showMain();
            assertNull(getField(overlay, "window"));
            settings.reject.performClick();
            assertTrue(writes.isEmpty());

            activity.pause().stop();
            IncomingCallBanner background = getField(overlay, "window");
            assertNotNull(background);
            activity.restart().start().resume().visible();
            assertNull(getField(overlay, "window"));

            ConnectionService.Client client = getField(main, "connectionClient");
            client.onHostUiRequested();
            IncomingCallBanner home = getField(overlay, "window");
            assertNotNull(home);
            home.answer.performClick();
            assertWrite(8, new byte[]{44, 1, 0, 0});
        } finally {
            activity.pause().stop().destroy();
        }
    }

    @Test public void projectionHidesExistingBannerAndNeverRestoresCompletedCall() {
        shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(android.Manifest.permission.SYSTEM_ALERT_WINDOW);
        service.phonePlugged = true;
        setField(session, "phonePlugged", true);
        setField(session, "phoneType", 3);
        IncomingCallOverlay overlay = getField(service, "incomingCallOverlay");
        var activity = startActivity();
        try {
            MainActivity main = activity.get();
            phoneAudioControl(14);
            shadowOf(Looper.getMainLooper()).idle();
            assertNotNull(getField(overlay, "window"));
            assertTrue(main.stagePicture.performClick());
            assertNull(getField(overlay, "window"));
            overlay.updateCaller("联系人", "123456");
            phoneAudioControl(4);
            shadowOf(Looper.getMainLooper()).idle();
            assertNull(getField(overlay, "window"));
            main.showSettings();
            IncomingCallBanner active = getField(overlay, "window");
            assertConnectedBanner(active);
            android.widget.TextView caller = getField(active, "caller");
            assertEquals("联系人", caller.getText().toString());
            main.showMain();
            assertNull(getField(overlay, "window"));
            phoneAudioControl(5);
            shadowOf(Looper.getMainLooper()).idle();
            activity.pause().resume();
            assertNull(getField(overlay, "window"));
            assertTrue(writes.isEmpty());
        } finally {
            activity.pause().stop().destroy();
        }
    }

    private IncomingCallOverlay startSteeringCall() {
        shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(android.Manifest.permission.SYSTEM_ALERT_WINDOW);
        setField(service, "session", session);
        service.phonePlugged = true;
        setField(session, "phonePlugged", true);
        setField(session, "phoneType", 3);
        phoneAudioControl(14);
        shadowOf(Looper.getMainLooper()).idle();
        IncomingCallOverlay overlay = getField(service, "incomingCallOverlay");
        assertNotNull(getField(overlay, "window"));
        return overlay;
    }

    @Test public void steeringHangupDismissesOnlyAfterUsbWriteWithoutWaitingForEnd() throws Exception {
        IncomingCallOverlay overlay = startSteeringCall();
        IncomingCallBanner banner = getField(overlay, "window");
        synchronized (session) {
            assertTrue(service.sendSteeringCommand(10001, "vendor"));
            shadowOf(Looper.getMainLooper()).idle();
            assertSame(banner, getField(overlay, "window"));
            assertTrue(writes.isEmpty());
        }
        awaitCommands();
        assertWrite(8, new byte[]{45, 1, 0, 0});
        assertNull(getField(overlay, "window"));
        assertTrue(session.hasActiveCall());
        overlay.setProjectionVisible(true);
        overlay.setProjectionVisible(false);
        assertNull(getField(overlay, "window"));
        phoneAudioControl(5);
        phoneAudioControl(14);
        shadowOf(Looper.getMainLooper()).idle();
        assertNotNull(getField(overlay, "window"));
    }

    @Test public void steeringHangupInProjectionPreventsBannerOnExit() throws Exception {
        IncomingCallOverlay overlay = startSteeringCall();
        overlay.setProjectionVisible(true);
        pressVendorKey("PRE");
        assertWrite(8, new byte[]{45, 1, 0, 0});
        overlay.setProjectionVisible(false);
        assertNull(getField(overlay, "window"));
    }

    @Test public void steeringAnswerStillWaitsForBoxAndActiveCallCanHangUp() throws Exception {
        IncomingCallOverlay overlay = startSteeringCall();
        pressVendorKey("NEXT");
        assertWrite(8, new byte[]{44, 1, 0, 0});
        assertNotNull(getField(overlay, "window"));
        phoneAudioControl(4);
        shadowOf(Looper.getMainLooper()).idle();
        IncomingCallBanner active = getField(overlay, "window");
        assertConnectedBanner(active);
        pressVendorKey("PRE");
        assertWrite(8, new byte[]{45, 1, 0, 0});
        assertSame(active, getField(overlay, "window"));
        assertTrue(session.hasActiveCall());
        phoneAudioControl(5);
        shadowOf(Looper.getMainLooper()).idle();
        assertFalse(session.hasActiveCall());
        assertNull(getField(overlay, "window"));
    }

    @Test public void failedSteeringHangupLeavesBannerActionable() throws Exception {
        IncomingCallOverlay overlay = startSteeringCall();
        IncomingCallBanner banner = getField(overlay, "window");
        beforePayload = () -> { throw new IOException("USB write failed"); };
        assertTrue(service.sendSteeringCommand(10001, "vendor"));
        awaitCommands();
        assertEquals(1, writes.size());
        assertEquals(ProtocolFrame.HEADER_SIZE, writes.remove().length);
        assertSame(banner, getField(overlay, "window"));
        beforePayload = null;
        banner.answer.performClick();
        assertWrite(8, new byte[]{44, 1, 0, 0});
    }

    @Test public void delayedSteeringHangupCannotRejectOrHideNewRing() throws Exception {
        IncomingCallOverlay overlay = startSteeringCall();
        synchronized (session) {
            assertTrue(service.sendSteeringCommand(10001, "vendor"));
            phoneAudioControl(5);
            phoneAudioControl(14);
        }
        awaitCommands();
        assertTrue(writes.isEmpty());
        IncomingCallBanner second = getField(overlay, "window");
        assertNotNull(second);

        beforePayload = () -> {
            phoneAudioControl(5);
            phoneAudioControl(14);
        };
        assertTrue(service.sendSteeringCommand(10001, "vendor"));
        awaitCommands();
        assertWrite(8, new byte[]{45, 1, 0, 0});
        assertNotNull(getField(overlay, "window"));
        assertNotSame(second, getField(overlay, "window"));
    }

    @Test public void incomingCallAnsweredOnPhoneStaysUntilRemoteEndOrDisconnect() {
        IncomingCallOverlay overlay = startSteeringCall();
        IncomingCallBanner first = getField(overlay, "window");
        phoneAudioControl(4);
        shadowOf(Looper.getMainLooper()).idleFor(65, TimeUnit.SECONDS);
        assertSame(first, getField(overlay, "window"));
        assertConnectedBanner(first);
        overlay.setProjectionVisible(true);
        shadowOf(Looper.getMainLooper()).idleFor(45, TimeUnit.SECONDS);
        assertNull(getField(overlay, "window"));
        overlay.setProjectionVisible(false);
        assertConnectedBanner(getField(overlay, "window"));
        phoneAudioControl(5);
        shadowOf(Looper.getMainLooper()).idle();
        assertNull(getField(overlay, "window"));
        phoneAudioControl(4); // No preceding ring for an outgoing call.
        shadowOf(Looper.getMainLooper()).idle();
        assertNull(getField(overlay, "window"));
        phoneAudioControl(5);
        phoneAudioControl(14);
        phoneAudioControl(4);
        shadowOf(Looper.getMainLooper()).idle();
        assertConnectedBanner(getField(overlay, "window"));
        callInstanceMethod(service, "closeConnection");
        assertNull(getField(overlay, "window"));
        assertTrue(writes.isEmpty());
    }

    @Test public void queuedBannerActionsCannotAffectAnAnsweredOrSubsequentCall() throws Exception {
        IncomingCallOverlay overlay = startSteeringCall();
        IncomingCallBanner first = getField(overlay, "window");
        synchronized (session) {
            first.reject.performClick();
            phoneAudioControl(4);
        }
        awaitCommands();
        assertTrue(writes.isEmpty());
        assertConnectedBanner(first);
        synchronized (session) {
            first.reject.performClick();
            phoneAudioControl(5);
            phoneAudioControl(14);
            phoneAudioControl(4);
        }
        awaitCommands();
        assertTrue(writes.isEmpty());
        IncomingCallBanner second = getField(overlay, "window");
        assertNotSame(first, second);
        assertConnectedBanner(second);
    }

    private static View environmentLabel(MainActivity main, String label) {
        ArrayList<View> matches = new ArrayList<>();
        main.findViewById(android.R.id.content).findViewsWithText(matches, label, View.FIND_VIEWS_WITH_TEXT);
        View match = null;
        for (View view : matches) {
            if (view.isShown() && view instanceof android.widget.TextView
                    && label.contentEquals(((android.widget.TextView) view).getText())) {
                assertNull("Duplicate " + label, match);
                match = view;
            }
        }
        assertNotNull(label, match);
        return match;
    }

    @Test public void environmentGroupsFitWideScreenAndRetryDoesNotDuplicateRows() {
        var activity = startActivity();
        try {
            MainActivity main = activity.get();
            main.showSettings();
            assertTrue(environmentLabel(main, "环境检测").performClick());
            shadowOf(Looper.getMainLooper()).idleFor(1, TimeUnit.SECONDS);
            View basic = environmentLabel(main, "基础功能");
            int[] mic = new int[2], usb = new int[2], video = new int[2];
            environmentLabel(main, "麦克风").getLocationInWindow(mic);
            environmentLabel(main, "USB 连接").getLocationInWindow(usb);
            environmentLabel(main, "视频解码").getLocationInWindow(video);
            assertTrue(mic[0] < usb[0] && usb[0] < video[0]);
            assertEquals(mic[1], usb[1]);
            assertEquals(mic[1], video[1]);

            int[] optional = new int[2], car = new int[2], audio = new int[2];
            environmentLabel(main, "可选功能").getLocationInWindow(optional);
            environmentLabel(main, "原车组件").getLocationInWindow(car);
            environmentLabel(main, "麦克风处理").getLocationInWindow(audio);
            assertTrue(video[1] < optional[1] && optional[1] < car[1]);
            assertTrue(car[0] < audio[0]);
            assertEquals(car[1], audio[1]);
            for (String label : new String[]{"视频解码", "车机 GPS", "自动增益"}) {
                View last = environmentLabel(main, label);
                android.graphics.Rect visible = new android.graphics.Rect();
                assertTrue(label, last.getGlobalVisibleRect(visible));
                assertEquals(label, last.getHeight(), visible.height());
            }
            View retry = environmentLabel(main, "重新检测");
            assertTrue(retry.performClick());
            assertFalse(retry.isEnabled());
            shadowOf(Looper.getMainLooper()).idleFor(1, TimeUnit.SECONDS);
            assertTrue(retry.isEnabled());
            assertSame(basic, environmentLabel(main, "基础功能"));
            assertTrue(retry.performClick());
            main.showMain();
            shadowOf(Looper.getMainLooper()).idleFor(1, TimeUnit.SECONDS);
            assertNull(getField(main.screens, "refreshChecks"));
        } finally {
            activity.pause().stop().destroy();
        }
    }

    @Test @Config(qualifiers = "w1024dp-h600dp-land-mdpi")
    public void optionalFeaturesDoNotChangeBasicResultOnCompactScreen() {
        var activity = startActivity();
        try {
            MainActivity main = activity.get();
            main.showSettings();
            assertTrue(environmentLabel(main, "环境检测").performClick());
            shadowOf(Looper.getMainLooper()).idleFor(1, TimeUnit.SECONDS);
            EnvironmentPanel panel = getField(main.screens, "environment");
            var ok = new SharedSettings.CheckResult(true, "检测通过");
            panel.showBasicResults(ok, ok, ok);
            main.screens.refreshMcuCheck();
            main.screens.refreshGpsCheck();
            main.screens.refreshMicrophoneChecks();
            shadowOf(Looper.getMainLooper()).idle();
            assertTrue(environmentLabel(main, "全部通过").isShown());
            assertTrue(environmentLabel(main, "3/3").isShown());
            int previous = -1;
            for (String label : new String[]{"麦克风", "USB 连接", "视频解码", "可选功能"}) {
                View item = environmentLabel(main, label);
                int[] location = new int[2];
                item.getLocationInWindow(location);
                assertTrue(label, location[1] > previous);
                previous = location[1];
            }
        } finally {
            activity.pause().stop().destroy();
        }
    }

    @Test public void fixedDisplaySettingsIgnoreOlderPreferencesAcrossPages() {
        service.getSharedPreferences("MainActivity", 0).edit()
                .putInt("fullscreen", 1).putBoolean("keep_screen_on", false)
                .putBoolean("hide_navigation", false).putInt("font_size", 2).commit();
        service.phonePlugged = true;
        setField(session, "phonePlugged", true);
        setField(session, "phoneType", 3);
        var activity = startActivity();
        try {
            MainActivity main = activity.get();
            View decor = main.getWindow().getDecorView();
            int navigation = View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY;
            int immersive = navigation | View.SYSTEM_UI_FLAG_FULLSCREEN;
            assertTrue((main.getWindow().getAttributes().flags
                    & android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) != 0);
            assertEquals(navigation, decor.getSystemUiVisibility() & immersive);
            assertTrue(main.stagePicture.performClick());
            assertEquals(immersive, decor.getSystemUiVisibility() & immersive);

            main.showMore();
            assertEquals(navigation, decor.getSystemUiVisibility() & immersive);
            assertTrue(find(main, "开机自动启动").isShown());
            for (String label : new String[]{"应用全屏", "保持屏幕常亮", "隐藏系统导航栏", "字体大小"}) {
                ArrayList<View> matches = new ArrayList<>();
                main.findViewById(android.R.id.content).findViewsWithText(matches, label,
                        View.FIND_VIEWS_WITH_TEXT | View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION);
                assertTrue(label, matches.isEmpty());
            }
            assertEquals(16 * main.getResources().getDisplayMetrics().scaledDensity,
                    Ui.text(main, "", 16, 0, false).getTextSize(), 0.01f);
            main.showMain();
            assertEquals(immersive, decor.getSystemUiVisibility() & immersive);
        } finally {
            activity.pause().stop().destroy();
        }
    }

    @Test public void audioSettingsHaveNoCallPreviewButStillShowIncomingCalls() {
        var activity = startActivity();
        try {
            MainActivity main = activity.get();
            main.showMore();
            assertTrue(find(main, "麦克风增益").isShown());
            assertTrue(find(main, "媒体播放增益").isShown());
            ArrayList<View> matches = new ArrayList<>();
            main.findViewById(android.R.id.content).findViewsWithText(matches, "测试来电弹窗",
                    View.FIND_VIEWS_WITH_TEXT | View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION);
            assertTrue(matches.isEmpty());
            IncomingCallOverlay overlay = startSteeringCall();
            phoneAudioControl(4);
            shadowOf(Looper.getMainLooper()).idle();
            assertConnectedBanner(getField(overlay, "window"));
            phoneAudioControl(5);
            shadowOf(Looper.getMainLooper()).idle();
            assertNull(getField(overlay, "window"));
            assertTrue(writes.isEmpty());
        } finally {
            activity.pause().stop().destroy();
        }
    }

    @Test public void incomingCallActionsExpireAndMicMuteEndsWithCall() throws Exception {
        setField(session, "phonePlugged", true);
        setField(session, "phoneType", 3);
        phoneAudioControl(14);
        BoxProtocolSession.IncomingCall first = getField(session, "incomingCall");
        assertTrue(first.respond(true));
        assertWrite(8, new byte[]{44, 1, 0, 0});
        first.setMuted(true);
        phoneAudioControl(4);
        assertFalse(first.respond(false));
        byte[] audio = new byte[]{12, 34};
        session.sendMicrophonePcm(5, audio);
        assertArrayEquals(new byte[]{0, 0}, Arrays.copyOfRange(readPayload(7), 12, 14));
        phoneAudioControl(5);
        session.sendMicrophonePcm(5, audio);
        assertArrayEquals(audio, Arrays.copyOfRange(readPayload(7), 12, 14));

        phoneAudioControl(14);
        BoxProtocolSession.IncomingCall second = getField(session, "incomingCall");
        assertFalse(first.respond(true));
        assertTrue(second.respond(false));
        assertWrite(8, new byte[]{45, 1, 0, 0});
        phoneAudioControl(5);
        assertNull(getField(session, "incomingCall"));
    }

    private void phoneAudioControl(int control) {
        byte[] frame = ByteBuffer.allocate(AudioFrame.HEADER_SIZE + 1).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(5).putFloat(1f).putInt(1).put((byte) control).array();
        callInstanceMethod(session, "handleAudioPacket", ClassParameter.from(byte[].class, frame));
    }

    private static View find(MainActivity main, String label) {
        ArrayList<View> matches = new ArrayList<>();
        main.findViewById(android.R.id.content).findViewsWithText(matches, label,
                View.FIND_VIEWS_WITH_TEXT | View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION);
        for (View view : matches) {
            if (view.isShown()) return view;
        }
        throw new AssertionError("Missing control: " + label);
    }

    private static void pressF8(MainActivity main) {
        main.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_F8));
        main.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_F8));
    }

    private void pressVendorKey(String code) throws Exception {
        for (String phase : new String[]{"DOWN", "DOWN", "UP"}) {
            service.sendBroadcast(new Intent(ConnectionService.VENDOR_KEY_ACTION)
                    .putExtra("Key_code", code).putExtra("Key_state", phase));
            shadowOf(Looper.getMainLooper()).idle();
        }
        awaitCommands();
    }

    private void awaitCommands() throws Exception {
        ExecutorService sender = getField(session, "controlExecutor");
        sender.submit(() -> {}).get(2, TimeUnit.SECONDS);
        shadowOf(Looper.getMainLooper()).idle();
    }

    private byte[] readBoxFile(String path) throws Exception {
        ByteBuffer file = ByteBuffer.wrap(readPayload(153)).order(ByteOrder.LITTLE_ENDIAN);
        byte[] name = new byte[file.getInt()];
        file.get(name);
        assertEquals(path + "\0", new String(name, StandardCharsets.UTF_8));
        byte[] contents = new byte[file.getInt()];
        file.get(contents);
        assertFalse(file.hasRemaining());
        return contents;
    }

    private byte[] readPayload(int command) throws Exception {
        byte[] header = writes.poll(2, TimeUnit.SECONDS);
        assertNotNull(header);
        var frame = ProtocolFrame.decodeHeader(header, 0, 1024 * 1024);
        assertEquals(command, frame.getCommand());
        ByteBuffer payload = ByteBuffer.allocate(frame.getPayloadLength());
        while (payload.hasRemaining()) {
            byte[] chunk = writes.poll(2, TimeUnit.SECONDS);
            assertNotNull(chunk);
            payload.put(chunk);
        }
        return payload.array();
    }

    private void assertWrite(int command, byte[] payload) throws Exception {
        assertArrayEquals(payload, readPayload(command));
        assertTrue(writes.isEmpty());
    }
}
