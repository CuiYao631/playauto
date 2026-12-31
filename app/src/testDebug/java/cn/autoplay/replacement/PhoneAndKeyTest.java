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
import org.robolectric.shadows.ShadowDialog;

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
            assertEquals(BuildConfig.FLAVOR, info.metaData.getString("cn.autoplay.replacement.update_variant"));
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
        } finally {
            activity.pause().stop().destroy();
        }
    }

    @Test public void aboutShowsVersionWithoutOnlineUpdate() {
        var activity = startActivity();
        try {
            MainActivity main = activity.get();
            main.showSettings();
            View about = find(main, "关于软件");
            (S111 ? about : (View) about.getParent()).performClick();
            assertTrue(find(main, "软件版本").isShown());
            assertTrue(find(main, "赞助一下").isShown());
            ArrayList<String> labels = new ArrayList<>();
            collectLabels(main.findViewById(android.R.id.content), labels);
            assertFalse(labels.contains("检查更新"));
        } finally {
            activity.pause().stop().destroy();
        }
    }

    @Test public void manifestKeepsLogSharingWithoutApkInstaller() throws Exception {
        var pm = service.getPackageManager();
        var info = pm.getPackageInfo(service.getPackageName(), android.content.pm.PackageManager.GET_PERMISSIONS);
        assertFalse(Arrays.asList(info.requestedPermissions).contains("android.permission.REQUEST_INSTALL_PACKAGES"));
        assertNull(pm.resolveContentProvider("cn.autoplay.replacement.update", 0));
        assertNotNull(pm.resolveContentProvider(LogShareProvider.AUTHORITY, 0));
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
            assertFalse(HeadlightNightMode.isEnabled(prefs));
            main.showSettings();
            assertTrue(find(main, "跟随手机").isSelected());

            find(main, "大灯联动").performClick();
            assertEquals(3, prefs.getInt("night_mode", -1));
            assertTrue(HeadlightNightMode.isEnabled(prefs));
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

    private void attachFirmwareBox() {
        setField(service, "session", session);
        service.boxProductType = "A15W";
        service.boxUuid = "test-box";
        service.boxVersion = "2024.09.03.1028OHY";
    }

    private void drainFirmwareWork() throws Exception {
        shadowOf(Looper.getMainLooper()).idle();
        CountDownLatch done = new CountDownLatch(1);
        AsyncTask.execute(done::countDown);
        assertTrue(done.await(4, TimeUnit.SECONDS));
        shadowOf(Looper.getMainLooper()).idle();
    }

    private static byte[] firmwareBytes() {
        byte[] bytes = new byte[3 * 16384 + 79];
        new java.util.Random(21).nextBytes(bytes);
        return bytes;
    }

    private android.net.Uri firmwareUri() throws Exception {
        java.io.File file = new java.io.File(service.getCacheDir(), "A15W_Update_2025.02.25.1521.img");
        java.nio.file.Files.write(file.toPath(), firmwareBytes());
        return android.net.Uri.fromFile(file);
    }

    private AlertDialog selectFirmware(MainActivity main) throws Exception {
        assertTrue(((View) find(main, "固件更新").getParent()).performClick());
        var picker = shadowOf(main).getNextStartedActivityForResult();
        assertEquals(Intent.ACTION_GET_CONTENT, picker.intent.getAction());
        assertEquals(CarPlayActivity.ROOT_EXPLORER_PACKAGE, picker.intent.getPackage());
        assertTrue(picker.intent.getBooleanExtra(Intent.EXTRA_LOCAL_ONLY, false));
        main.onActivityResult(picker.requestCode, android.app.Activity.RESULT_OK, new Intent().setData(firmwareUri()));
        drainFirmwareWork();
        AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
        assertTrue(dialog.isShowing());
        assertTrue(dialogText(dialog).toString().contains("2025.02.25.1521"));
        assertTrue(writes.isEmpty());
        return dialog;
    }

    @Test public void localFirmwareDocumentPickerIgnoresLateCancellationFromMissingRe() throws Exception {
        var activity = startActivity();
        var app = shadowOf(RuntimeEnvironment.getApplication());
        try {
            MainActivity main = activity.get();
            attachFirmwareBox();
            main.chooseBoxFirmware();
            int reRequest = shadowOf(main).getNextStartedActivityForResult().requestCode;
            main.onActivityResult(reRequest, android.app.Activity.RESULT_CANCELED, null);

            Intent open = new Intent(Intent.ACTION_OPEN_DOCUMENT)
                    .addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");
            var resolver = new android.content.pm.ResolveInfo();
            resolver.activityInfo = new android.content.pm.ActivityInfo();
            resolver.activityInfo.packageName = "com.android.documentsui";
            resolver.activityInfo.name = "DocumentsActivity";
            shadowOf(main.getPackageManager()).addResolveInfoForIntent(open, resolver);
            app.checkActivities(true);
            main.chooseBoxFirmware();
            var docs = shadowOf(main).getNextStartedActivityForResult();
            assertEquals(Intent.ACTION_OPEN_DOCUMENT, docs.intent.getAction());
            assertNotEquals(reRequest, docs.requestCode);
            main.onActivityResult(reRequest, android.app.Activity.RESULT_CANCELED, null);
            main.onActivityResult(docs.requestCode, android.app.Activity.RESULT_OK,
                    new Intent().setData(firmwareUri()));
            drainFirmwareWork();
            AlertDialog confirm = ShadowAlertDialog.getLatestAlertDialog();
            assertTrue(confirm.isShowing());
            assertTrue(dialogText(confirm).toString().contains("2025.02.25.1521"));
            confirm.getButton(AlertDialog.BUTTON_NEGATIVE).performClick();
            drainFirmwareWork();
            assertNull(getField(main, "selectedFirmware"));
            assertTrue(writes.isEmpty());
        } finally {
            app.checkActivities(false);
            activity.pause().stop().destroy();
        }
    }

    @Test public void localFirmwareCancelAndBoxChangeNeverSendData() throws Exception {
        var activity = startActivity();
        try {
            MainActivity main = activity.get();
            attachFirmwareBox();
            main.showSettings();
            if (S111) find(main, "盒子配置").performClick();
            else ((View) find(main, "关于盒子").getParent()).performClick();
            selectFirmware(main).getButton(AlertDialog.BUTTON_NEGATIVE).performClick();
            drainFirmwareWork();
            assertNull(getField(main, "selectedFirmware"));
            AlertDialog confirm = selectFirmware(main);
            service.boxUuid = "replacement";
            confirm.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            drainFirmwareWork();
            assertFalse(service.firmwareBusy());
            assertTrue(writes.isEmpty());
        } finally {
            activity.pause().stop().destroy();
        }
    }

    @Test public void localFirmwareConfirmationStartsExactlyOneTransferAndWaitsForBox() throws Exception {
        var activity = startActivity();
        try {
            MainActivity main = activity.get();
            attachFirmwareBox();
            main.showSettings();
            if (S111) find(main, "盒子配置").performClick();
            else ((View) find(main, "关于盒子").getParent()).performClick();
            AlertDialog confirm = selectFirmware(main);
            confirm.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            drainFirmwareWork();
            assertTrue(service.firmwareBusy());
            assertFalse(service.rebootBox());
            assertEquals(100, service.firmwareTransfer);
            assertEquals(-1, service.firmwareProgress);
            assertTrue(find(main, "固件已发送，等待盒子确认").isShown());
            assertWrite(153, BoxProtocolSession.createBoxFilePayload(
                    BoxProtocolSession.FIRMWARE_BOX_PATH, firmwareBytes()));
            BoxProtocolSession.Listener listener = getField(session, "listener");
            listener.onFirmwareStatus(1);
            listener.onFirmwareProgress(37);
            shadowOf(Looper.getMainLooper()).idle();
            assertEquals(-1, service.firmwareTransfer);
            assertTrue(find(main, "37%").isShown());
            listener.onFirmwareStatus(2);
            shadowOf(Looper.getMainLooper()).idle();
            assertTrue(find(main, "升级成功，正在重启盒子…").isShown());
        } finally {
            activity.pause().stop().destroy();
        }
    }

    @Test public void localFirmwareStreamsEncryptedFrameWithoutReopeningSource() throws Exception {
        attachFirmwareBox();
        var uri = firmwareUri();
        try (var image = LocalFirmware.open(service, uri, new LocalFirmware.Target(service))) {
            java.nio.file.Files.write(new java.io.File(uri.getPath()).toPath(), new byte[]{0});
            setField(session, "cryptEnabled", true);
            setField(session, "nonce", 173);
            session.sendFirmwareImage(image, percent -> {});
        }
        byte[] expected = ProtocolFrame.encode(153, BoxProtocolSession.createBoxFilePayload(
                BoxProtocolSession.FIRMWARE_BOX_PATH, firmwareBytes()), true, 173);
        assertArrayEquals(Arrays.copyOf(expected, 16), writes.remove());
        for (int i = 16; i < expected.length; i += 16384) {
            assertArrayEquals(Arrays.copyOfRange(expected, i, Math.min(i + 16384, expected.length)), writes.remove());
        }
        assertTrue(writes.isEmpty());
    }

    @Test public void localFirmwareContentUriUsesReportedNameAndUnknownLength() throws Exception {
        attachFirmwareBox();
        service.boxProductType = "Auto_Box";
        var uri = android.net.Uri.parse("content://local.firmware/123");
        var provider = new android.content.ContentProvider() {
            public boolean onCreate() { return true; }
            public String getType(android.net.Uri u) { return "application/octet-stream"; }
            public android.net.Uri insert(android.net.Uri u, android.content.ContentValues values) { return null; }
            public int update(android.net.Uri u, android.content.ContentValues values, String s, String[] args) { return 0; }
            public int delete(android.net.Uri u, String s, String[] args) { return 0; }
            public android.database.Cursor query(android.net.Uri u, String[] projection, String s,
                    String[] args, String order) {
                var cursor = new android.database.MatrixCursor(projection);
                cursor.addRow(new Object[]{"Auto_Box_Update.img", null});
                return cursor;
            }
        };
        org.robolectric.shadows.ShadowContentResolver.registerProviderInternal("local.firmware", provider);
        shadowOf(service.getContentResolver()).registerInputStream(uri, new java.io.ByteArrayInputStream(firmwareBytes()));
        try (LocalFirmware image = LocalFirmware.open(service, uri, new LocalFirmware.Target(service))) {
            assertEquals("Auto_Box_Update.img", image.name);
            assertEquals(firmwareBytes().length, image.size);
            assertEquals(BoxModel.CCPW, image.target.model);
        }
        assertTrue(writes.isEmpty());
    }

    @Test public void localFirmwareMissingAckNeverClaimsSuccessOrResends() throws Exception {
        attachFirmwareBox();
        LocalFirmware image = LocalFirmware.open(service, firmwareUri(), new LocalFirmware.Target(service));
        assertTrue(service.startFirmwareUpdate(image));
        assertFalse(service.startFirmwareUpdate(image));
        drainFirmwareWork();
        assertWrite(153, BoxProtocolSession.createBoxFilePayload(
                BoxProtocolSession.FIRMWARE_BOX_PATH, firmwareBytes()));
        shadowOf(Looper.getMainLooper()).idleFor(61, TimeUnit.SECONDS);
        assertNotNull(service.firmwareError);
        assertEquals(-1, service.firmwareTransfer);
        assertEquals(0, service.firmwareStatus);
        assertFalse(service.rebootBox());
        assertTrue(writes.isEmpty());
        BoxProtocolSession.Listener listener = getField(session, "listener");
        listener.onFirmwareStatus(5);
        shadowOf(Looper.getMainLooper()).idle();
        assertNull(service.firmwareError);
        assertTrue(service.firmwareBusy());
    }

    @Test public void localFirmwareBrokenUsbClosesIncompleteFrameWithoutRetrying() throws Exception {
        UsbTransport failing = new UsbTransport() {
            public String name() { return "fault"; }
            public int bulkRead(byte[] b, int off, int n, int timeout) { return -1; }
            public int bulkWrite(byte[] b, int off, int n, int timeout) throws IOException {
                if (n != ProtocolFrame.HEADER_SIZE) throw new IOException("unplugged");
                writes.add(Arrays.copyOfRange(b, off, off + n));
                return n;
            }
            public void close() {}
        };
        session.close();
        session = new BoxProtocolSession(failing, 1920, 720, 30, callInstanceMethod(service, "createProtocolListener"));
        setField(session, "protocolReady", true);
        attachFirmwareBox();
        assertTrue(service.startFirmwareUpdate(LocalFirmware.open(service, firmwareUri(), new LocalFirmware.Target(service))));
        drainFirmwareWork();
        assertNull(service.getSession());
        assertFalse(service.firmwareBusy());
        assertEquals(1, writes.size());
        assertEquals(153, ProtocolFrame.decodeHeader(writes.remove(), 0, 1024 * 1024).getCommand());
    }

    @Test public void localFirmwareValidationRejectsWrongModelAndBadData() throws Exception {
        assertNull(LocalFirmware.checkName("Auto_Box_Update.img", BoxModel.CCPW));
        assertEquals("2025.04.17.1054", LocalFirmware.checkName("Auto_Box_Update_2025.04.17.1054.img", BoxModel.CCPW));
        for (String name : new String[]{"A15W_Update.img", "Auto_Box_Update_2025.02.25.1521.img",
                "other.img", "Auto_Box_Update.img.zip", "../Auto_Box_Update.img"}) {
            assertThrows(IOException.class, () -> LocalFirmware.checkName(name, BoxModel.CCPW));
        }
        java.io.OutputStream sink = new java.io.ByteArrayOutputStream();
        for (byte[] bytes : new byte[][]{new byte[0], new byte[2], new byte[4096],
                new byte[]{0x50, 0x4b, 3, 4}}) {
            assertThrows(IOException.class, () -> LocalFirmware.copy(new java.io.ByteArrayInputStream(bytes), sink, -1));
        }
        assertThrows(IOException.class, () -> LocalFirmware.copy(
                new java.io.ByteArrayInputStream(firmwareBytes()), sink, firmwareBytes().length + 1));
        java.io.InputStream oversized = new java.io.InputStream() {
            int left = BoxProtocolSession.MAX_FIRMWARE_SIZE + 1;
            public int read() { throw new AssertionError("expected block read"); }
            public int read(byte[] b, int offset, int length) {
                if (left == 0) return -1;
                int n = Math.min(length, left);
                b[offset] = (byte) 0xa1;
                left -= n;
                return n;
            }
        };
        assertThrows(IOException.class, () -> LocalFirmware.copy(oversized, java.io.OutputStream.nullOutputStream(), -1));
        assertTrue(writes.isEmpty());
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
            for (String label : new String[]{"仪表数据", "完整仪表导航", "盒子指令日志",
                    "盒子内部日志", "开启记录", "获取日志", "导出文件"}) {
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
            var dialog = ShadowDialog.getLatestDialog();
            assertTrue(dialog.isShowing());
            assertFalse(dialogText(dialog).contains("USB 设备"));
            dialog.dismiss();
            String report = callInstanceMethod(main, "diagnosticReport");
            assertTrue(report.contains("USB 设备："));
            assertTrue(report.contains("当前通道：未连接"));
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
            var dialog = ShadowDialog.getLatestDialog();
            assertTrue(dialog.isShowing());
            var labels = dialogText(dialog);
            for (String label : new String[]{"盒子", "手机", "Wi-Fi 传输", "通话", "Siri"}) {
                assertEquals(label, 1, java.util.Collections.frequency(labels, label));
            }
            assertEquals(2, java.util.Collections.frequency(labels, "未连接"));
            for (String label : new String[]{"USB 设备", "当前通道", "MANAGE_USB", "最近诊断记录", "手机工作阶段"}) {
                assertFalse(label, labels.toString().contains(label));
            }
            String report = callInstanceMethod(main, "diagnosticReport");
            assertTrue(report.contains("USB 设备："));
            assertTrue(report.contains("当前通道：未连接"));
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

    @Test public void failedSearchAndFailedConnectionWaitEightSecondsBeforeRetry() throws Exception {
        setField(session, "boxSupportsAutoConnect", true);
        setField(session, "firmwareReported", true);
        // Simulate an already queued sender and drive it with the Robolectric clock.
        java.util.concurrent.atomic.AtomicBoolean pending = getField(session, "autoConnectPending");
        pending.set(true);
        byte[] connect = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(1002).array();
        callInstanceMethod(session, "dispatchPendingAutoConnect");
        assertWrite(8, connect);
        for (int result : new int[]{1005, 1006}) {
            boxInt("handleCarPlayStatus", 1003);
            boxInt("handleCarPlayStatus", result);
            shadowOf(Looper.getMainLooper()).idleFor(7999, TimeUnit.MILLISECONDS);
            callInstanceMethod(session, "tickAutoConnect");
            callInstanceMethod(session, "dispatchPendingAutoConnect");
            assertTrue(writes.isEmpty());
            shadowOf(Looper.getMainLooper()).idleFor(1, TimeUnit.MILLISECONDS);
            callInstanceMethod(session, "dispatchPendingAutoConnect");
            assertWrite(8, connect);
            callInstanceMethod(session, "dispatchPendingAutoConnect");
            assertTrue(writes.isEmpty());
        }
    }

    @Test public void selectedPhonePreventsQueuedAutoConnectFromSendingAnotherCommand() throws Exception {
        setField(session, "boxSupportsAutoConnect", true);
        setField(session, "firmwareReported", true);
        assertTrue(callInstanceMethod(session, "canAutoConnect"));
        java.util.concurrent.atomic.AtomicBoolean pending = getField(session, "autoConnectPending");
        pending.set(true);
        boxInt("handleCarPlayStatus", 1005);
        assertTrue(session.connectPairedPhone("aa:bb:cc:dd:ee:ff"));
        assertWrite(17, "AA:BB:CC:DD:EE:FF".getBytes(StandardCharsets.US_ASCII));
        // A delayed CMD 1002 task may already be queued when a phone is selected.
        shadowOf(Looper.getMainLooper()).idleFor(8, TimeUnit.SECONDS);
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

    private static View visibleEnvironmentLabel(MainActivity main, String label) {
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
        return match;
    }

    private static View environmentLabel(MainActivity main, String label) {
        View match = visibleEnvironmentLabel(main, label);
        assertNotNull(label, match);
        return match;
    }

    private static void assertNoVehicleChecks(MainActivity main) {
        for (String label : new String[]{"原车组件", "仪表导航", "大灯联动", "车机 GPS", "可选功能", "麦克风处理"}) {
            assertNull(label, visibleEnvironmentLabel(main, label));
        }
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
            assertTrue(mic[0] < usb[0]);
            assertEquals(usb[0], video[0]);
            assertEquals(mic[1], usb[1]);
            assertTrue(usb[1] < video[1]);

            int previous = -1;
            for (MicrophoneEffects.Feature feature : MicrophoneEffects.Feature.values()) {
                View name = environmentLabel(main, feature.title);
                int[] position = new int[2];
                name.getLocationInWindow(position);
                assertTrue(feature.title, position[1] > mic[1]);
                assertTrue(feature.title, Math.abs(position[1] - video[1]) < 30);
                assertTrue(feature.title, position[0] + name.getWidth() / 2 > mic[0] && position[0] > previous);
                ViewGroup cell = (ViewGroup) name.getParent();
                View state = cell.getChildAt(1);
                assertEquals(feature.title, cell.getWidth() / 2, name.getLeft() + name.getWidth() / 2, 1);
                assertEquals(feature.title, cell.getWidth() / 2, state.getLeft() + state.getWidth() / 2, 1);
                assertTrue(feature.title, position[0] + name.getWidth() < usb[0]);
                previous = position[0];
            }
            assertNoVehicleChecks(main);
            for (String label : new String[]{"视频解码", "麦克风降噪", "回声消除", "自动增益"}) {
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
            assertNoVehicleChecks(main);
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
            assertNoVehicleChecks(main);
            for (MicrophoneEffects.Feature feature : MicrophoneEffects.Feature.values()) {
                panel.showMicrophoneSupport(feature, false);
            }
            shadowOf(Looper.getMainLooper()).idle();
            assertTrue(environmentLabel(main, "全部通过").isShown());
            assertTrue(environmentLabel(main, "3/3").isShown());
            int previous = -1;
            for (String label : new String[]{"麦克风", "麦克风降噪", "USB 连接", "视频解码"}) {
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

    @Test public void volumeSyncWaitsForCarPlayAndWritesOnlyChangedFieldsOnce() throws Exception {
        setField(service, "session", session);
        setField(session, "phonePlugged", true);
        setField(session, "phoneType", 3);
        setField(session, "phoneWorking", true);
        android.content.SharedPreferences prefs = callInstanceMethod(service, "prefs");
        var levels = BoxVolume.read(prefs);
        assertTrue(levels.isEmpty());
        service.syncBoxVolumes();
        awaitCommands();
        assertTrue(writes.isEmpty());

        levels.put(BoxVolume.MEDIA, 72);
        levels.put(BoxVolume.CALL, 100);
        levels.put(BoxVolume.RING, 0);
        levels.put(BoxVolume.NAVIGATION, 5);
        levels.put(BoxVolume.SIRI, 90);
        BoxVolume.save(prefs, levels);
        setField(session, "phoneWorking", false);
        service.syncBoxVolumes();
        setField(session, "phoneType", 5);
        setField(session, "phoneWorking", true);
        service.syncBoxVolumes();
        awaitCommands();
        assertTrue(writes.isEmpty());

        setField(session, "phoneType", 3);
        callInstanceMethod(session, "publishLinkState");
        shadowOf(Looper.getMainLooper()).idle();
        service.syncBoxVolumes();
        awaitCommands();
        assertWrite(25, ("{\"mediaVol\":0.72,\"callVol\":1.0,\"ringVol\":0.0,"
                + "\"navVol\":0.05,\"speechVol\":0.9}").getBytes(StandardCharsets.UTF_8));

        levels.put(BoxVolume.SIRI, 48);
        levels.remove(BoxVolume.CALL);
        BoxVolume.save(prefs, levels);
        service.syncBoxVolumes();
        awaitCommands();
        assertWrite(25, "{\"speechVol\":0.48}".getBytes(StandardCharsets.UTF_8));
        callInstanceMethod(session, "resetPhoneActivity");
        service.syncBoxVolumes();
        awaitCommands();
        assertWrite(25, ("{\"mediaVol\":0.72,\"ringVol\":0.0,\"navVol\":0.05,"
                + "\"speechVol\":0.48}").getBytes(StandardCharsets.UTF_8));
        levels.clear();
        BoxVolume.save(prefs, levels);
        service.syncBoxVolumes();
        awaitCommands();
        assertTrue(writes.isEmpty());
    }

    public static class S111AudioApi {
        public static final int STREAM_NAVI = 10, STREAM_TTS = 9, STREAM_PHONE_4G = 14;
    }

    @Test public void vehicleVolumeIdentificationAndPartialReadsAreConservative() {
        assertFalse(S111Volumes.SUPPORTED);
        assertTrue(S111Volumes.supports(S111AudioApi.class));
        var levels = S111Volumes.read(stream -> {
            if (stream == 6) throw new IllegalStateException("MCU offline");
            if (stream == 10) return -1;
            if (stream == 9) return 41;
            return 0;
        }, stream -> stream == 10 ? 10 : 40);
        assertEquals(1, levels.size());
        assertEquals(Float.valueOf(0), levels.get(BoxVolume.MEDIA));
        assertTrue(S111Volumes.read(stream -> 0, stream -> 0).isEmpty());
    }

    private void attachVehicleVolumes(int[] levels) {
        var volumes = new S111Volumes(service, new android.os.Handler(Looper.getMainLooper()),
                Runnable::run, index -> levels[index], index -> index == 10 ? 10 : 40);
        setField(service, "vehicleVolumes", volumes);
        volumes.start();
    }

    @Test public void vehicleVolumeBroadcastReadsRealLevelsAndKeepsRingtoneSeparate() throws Exception {
        int[] levels = new int[11];
        levels[3] = 17;
        levels[6] = 30;
        levels[9] = 20;
        levels[10] = 8;
        attachVehicleVolumes(levels);
        setField(service, "session", session);
        setField(session, "phonePlugged", true);
        setField(session, "phoneType", 3);
        setField(session, "phoneWorking", true);
        android.content.SharedPreferences prefs = callInstanceMethod(service, "prefs");
        var manual = BoxVolume.read(prefs);
        manual.put(BoxVolume.MEDIA, 99);
        manual.put(BoxVolume.RING, 35);
        BoxVolume.save(prefs, manual);
        callInstanceMethod(session, "publishLinkState");
        var loop = shadowOf(Looper.getMainLooper());
        loop.idle();
        awaitCommands();
        assertWrite(25, ("{\"mediaVol\":0.425,\"callVol\":0.75,\"ringVol\":0.35,"
                + "\"navVol\":0.8,\"speechVol\":0.5}").getBytes(StandardCharsets.UTF_8));
        Intent change = new Intent(S111Volumes.ACTION)
                .putExtra("android.media.EXTRA_VOLUME_STREAM_TYPE", 6)
                .putExtra("android.media.EXTRA_VOLUME_STREAM_VALUE", 40);
        for (int value = 7; value >= 0; value--) {
            levels[10] = value;
            service.sendBroadcast(change);
        }
        loop.idleFor(150, TimeUnit.MILLISECONDS);
        awaitCommands();
        assertWrite(25, "{\"navVol\":0.0}".getBytes(StandardCharsets.UTF_8));
        service.sendBroadcast(change);
        loop.idleFor(150, TimeUnit.MILLISECONDS);
        awaitCommands();
        assertTrue(writes.isEmpty());
        levels[3] = -1;
        levels[9] = 25;
        service.sendBroadcast(change);
        loop.idleFor(150, TimeUnit.MILLISECONDS);
        awaitCommands();
        assertWrite(25, "{\"speechVol\":0.625}".getBytes(StandardCharsets.UTF_8));
        levels[3] = 26;
        loop.idleFor(1, TimeUnit.SECONDS);
        awaitCommands();
        assertWrite(25, "{\"mediaVol\":0.65}".getBytes(StandardCharsets.UTF_8));
        // 持续拖动超过采样间隔，松手前也应同步。
        for (int i = 1; i <= 4; i++) {
            levels[10] = i;
            service.sendBroadcast(change);
            loop.idleFor(40, TimeUnit.MILLISECONDS);
        }
        awaitCommands();
        assertWrite(25, "{\"navVol\":0.3}".getBytes(StandardCharsets.UTF_8));
        loop.idleFor(150, TimeUnit.MILLISECONDS);
        awaitCommands();
        assertWrite(25, "{\"navVol\":0.4}".getBytes(StandardCharsets.UTF_8));
        setField(session, "phonePlugged", false);
        callInstanceMethod(session, "resetPhoneActivity");
        levels[6] = 22;
        service.sendBroadcast(change);
        loop.idleFor(150, TimeUnit.MILLISECONDS);
        awaitCommands();
        assertTrue(writes.isEmpty());
        setField(session, "phonePlugged", true);
        callInstanceMethod(session, "publishLinkState");
        loop.idle();
        awaitCommands();
        assertWrite(25, ("{\"mediaVol\":0.65,\"callVol\":0.55,\"ringVol\":0.35,"
                + "\"navVol\":0.4,\"speechVol\":0.625}").getBytes(StandardCharsets.UTF_8));
        assertEquals(manual, BoxVolume.read(prefs));
    }

    @Test public void vehicleDialogShowsFourSourcesAndOnlyRingtoneIsAdjustable() {
        attachVehicleVolumes(new int[11]);
        var activity = startActivity();
        try {
            MainActivity main = activity.get();
            main.showMore();
            assertTrue(find(main, "跟随原车").isShown());
            assertTrue(((View) find(main, "独立音量").getParent()).performClick());
            AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
            View root = dialog.getWindow().getDecorView();
            for (String label : new String[]{"多媒体音量", "导航音量", "语音提示音量", "电话音量"}) {
                ArrayList<View> matches = new ArrayList<>();
                root.findViewsWithText(matches, label, View.FIND_VIEWS_WITH_TEXT);
                assertEquals(1, matches.size());
            }
            ArrayList<View> sliders = new ArrayList<>();
            root.findViewsWithText(sliders, "音量", View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION);
            int count = 0;
            for (View view : sliders) {
                if (view instanceof android.widget.SeekBar) {
                    count++;
                    assertEquals("铃声音量", view.getContentDescription());
                }
            }
            assertEquals(1, count);
            dialog.dismiss();
        } finally {
            activity.pause().stop().destroy();
        }
    }

    @Test public void queuedPhoneVolumeAndClockCommandsNeverCrossPhoneSessions() throws Exception {
        setField(session, "phonePlugged", true);
        setField(session, "phoneType", 3);
        setField(session, "phoneWorking", true);
        var levels = new java.util.EnumMap<BoxVolume, Float>(BoxVolume.class);
        levels.put(BoxVolume.CALL, 0.42f);
        ExecutorService sender = getField(session, "controlExecutor");
        CountDownLatch release = new CountDownLatch(1);
        sender.submit(() -> release.await(2, TimeUnit.SECONDS));
        try {
            session.requestPhonePage();
            session.syncBoxVolumes(levels);
            Object phone = getField(session, "phoneControls");
            setField(phone, "receivedVideo", true);
            session.syncClock();
            callInstanceMethod(session, "resetPhoneActivity");
        } finally {
            release.countDown();
        }
        awaitCommands();
        assertTrue(writes.isEmpty());
        session.requestPhonePage();
        awaitCommands();
        assertWrite(8, ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(401).array());
    }

    @Test public void volumeDialogStagesOnlyUserEditsAndSupportsClearing() {
        var activity = startActivity();
        try {
            MainActivity main = activity.get();
            main.showMore();
            var prefs = main.getPreferences(MainActivity.MODE_PRIVATE);
            View row = (View) find(main, "独立音量").getParent();
            assertTrue(row.performClick());
            AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
            View root = dialog.getWindow().getDecorView();
            ArrayList<View> sliders = new ArrayList<>();
            root.findViewsWithText(sliders, "音量", View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION);
            int count = 0;
            for (View view : sliders) {
                if (!(view instanceof android.widget.SeekBar)) continue;
                count++;
                android.widget.SeekBar.OnSeekBarChangeListener listener = getField(view, "mOnSeekBarChangeListener");
                listener.onProgressChanged((android.widget.SeekBar) view, 25, true);
            }
            assertEquals(5, count);
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE).performClick();
            shadowOf(Looper.getMainLooper()).idle();
            assertTrue(BoxVolume.read(prefs).isEmpty());
            assertTrue(row.performClick());
            dialog = ShadowAlertDialog.getLatestAlertDialog();
            sliders.clear();
            dialog.getWindow().getDecorView().findViewsWithText(sliders, "导航音量",
                    View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION);
            for (View view : sliders) {
                if (!(view instanceof android.widget.SeekBar)) continue;
                android.widget.SeekBar.OnSeekBarChangeListener listener = getField(view, "mOnSeekBarChangeListener");
                listener.onProgressChanged((android.widget.SeekBar) view, 60, true);
            }
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            shadowOf(Looper.getMainLooper()).idle();
            assertEquals(1, BoxVolume.read(prefs).size());
            assertEquals(Integer.valueOf(60), BoxVolume.read(prefs).get(BoxVolume.NAVIGATION));
            assertTrue(row.performClick());
            dialog = ShadowAlertDialog.getLatestAlertDialog();
            sliders.clear();
            dialog.getWindow().getDecorView().findViewsWithText(sliders, "清除导航音量",
                    View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION);
            assertTrue(sliders.get(0).performClick());
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            shadowOf(Looper.getMainLooper()).idle();
            assertTrue(BoxVolume.read(prefs).isEmpty());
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

    private void callReport(String json) {
        byte[] text = json.getBytes(StandardCharsets.UTF_8);
        byte[] data = ByteBuffer.allocate(4 + text.length + 1).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(100).put(text).put((byte) 0).array();
        callInstanceMethod(session, "handleDashboardData", ClassParameter.from(byte[].class, data));
        shadowOf(Looper.getMainLooper()).idle();
    }

    @Test public void remoteCancelWithoutAudioStopClearsBannerAndSteering() throws Exception {
        IncomingCallOverlay overlay = startSteeringCall();
        IncomingCallBanner banner = getField(overlay, "window");
        callReport("{\"CallStatus\":2,\"CallID\":\"private-id\",\"CallName\":\"测试联系人\"}");
        callReport("{\"CallNumber\":\"55512345678\"}");
        assertSame(banner, getField(overlay, "window"));
        assertEquals("来电响铃", session.carPlayActivityLabel());
        callReport("{\"CallStatus\":0}");
        assertNull(getField(overlay, "window"));
        assertFalse(session.hasActiveCall());
        assertEquals("", session.carPlayActivityLabel());
        banner.reject.performClick();
        awaitCommands();
        assertTrue(writes.isEmpty());
        String log = service.usbDiagnostics();
        assertTrue(log.contains("CMD 42/100 CallStatus=0"));
        assertFalse(log.contains("private-id"));
        assertFalse(log.contains("测试联系人"));
        assertFalse(log.contains("55512345678"));
        assertTrue(session.sendMediaCommand(10001));
        awaitCommands();
        assertWrite(8, new byte[]{(byte) 205, 0, 0, 0});
    }

    @Test public void answeredCallRemainsUntilMatchingRemoteEndAndOldReportsCannotCloseNextCall() {
        IncomingCallOverlay overlay = startSteeringCall();
        IncomingCallBanner first = getField(overlay, "window");
        callReport("{\"CallStatus\":2,\"CallID\":\"A\"}");
        callReport("{\"CallStatus\":3,\"CallID\":\"A\"}");
        assertFalse(first.isConnected());
        callReport("{\"CallStatus\":4,\"CallID\":\"A\"}");
        assertSame(first, getField(overlay, "window"));
        assertConnectedBanner(first);
        shadowOf(Looper.getMainLooper()).idleFor(150, TimeUnit.SECONDS);
        callInstanceMethod(session, "expireStaleRing");
        callReport("{\"CallStatus\":null}");
        callReport("{\"CallStatus\":\"invalid\"}");
        callReport("{\"CallStatus\":0,\"CallID\":\"other\"}");
        assertSame(first, getField(overlay, "window"));
        callReport("{\"CallStatus\":\"0\",\"CallID\":\"A\"}");
        assertNull(getField(overlay, "window"));
        phoneAudioControl(14);
        callReport("{\"CallStatus\":0,\"CallID\":\"A\"}");
        callReport("{\"CallStatus\":2,\"CallID\":\"B\"}");
        assertEquals("来电响铃", session.carPlayActivityLabel());
        phoneAudioControl(4);
        overlay.setProjectionVisible(true);
        callReport("{\"CallStatus\":0,\"CallID\":\"B\"}");
        overlay.setProjectionVisible(false);
        assertNull(getField(overlay, "window"));
        assertFalse(session.hasActiveCall());
        assertTrue(writes.isEmpty());
    }

    @Test public void silentRingExpiresLocallyOnlyAfterLastRingingReport() {
        IncomingCallOverlay overlay = startSteeringCall();
        shadowOf(Looper.getMainLooper()).idleFor(70, TimeUnit.SECONDS);
        callReport("{\"CallStatus\":2}");
        shadowOf(Looper.getMainLooper()).idleFor(30, TimeUnit.SECONDS);
        callInstanceMethod(session, "expireStaleRing");
        assertNotNull(getField(overlay, "window"));
        shadowOf(Looper.getMainLooper()).idleFor(61, TimeUnit.SECONDS);
        callInstanceMethod(session, "expireStaleRing");
        shadowOf(Looper.getMainLooper()).idle();
        assertNull(getField(overlay, "window"));
        assertFalse(session.hasActiveCall());
        assertTrue(writes.isEmpty());
    }

    private void carPlayMode(int phone, int speech) {
        byte[] frame = ByteBuffer.allocate(28).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(0).putInt(1).putInt(1).putInt(2).putInt(phone).putInt(speech).putInt(1).array();
        callInstanceMethod(session, "handleCarPlayMode", ClassParameter.from(byte[].class, frame));
        shadowOf(Looper.getMainLooper()).idle();
    }

    @Test public void phoneModeSupplementsMissingEndWithoutAnsweringOrHangingUp() {
        IncomingCallOverlay overlay = startSteeringCall();
        IncomingCallBanner banner = getField(overlay, "window");
        BoxProtocolSession.IncomingCall call = getField(session, "incomingCall");
        carPlayMode(-1, -1); // Initial idle report must not dismiss a new ring.
        carPlayMode(1, -1);
        carPlayMode(1, -1);
        assertTrue(call.ringing());
        assertFalse(banner.isConnected());
        assertEquals("来电响铃", session.carPlayActivityLabel());
        phoneAudioControl(4);
        carPlayMode(0, 2);
        carPlayMode(99, 0);
        assertSame(banner, getField(overlay, "window"));
        assertConnectedBanner(banner);
        assertEquals("通话中", session.carPlayActivityLabel());
        assertTrue(service.usbDiagnostics().contains("Siri：正在聆听"));
        carPlayMode(-1, 1); // No CMD 7/5.
        assertFalse(session.hasActiveCall());
        assertFalse(call.hangUp());
        assertNull(getField(overlay, "window"));
        assertEquals("Siri 正在播报", session.carPlayActivityLabel());
        assertTrue(writes.isEmpty());
    }

    @Test public void explicitEndWinsOverRepeatedPhoneModeAndNextRingIsIndependent() {
        IncomingCallOverlay overlay = startSteeringCall();
        carPlayMode(1, -1);
        phoneAudioControl(4);
        phoneAudioControl(5);
        carPlayMode(1, 2);
        assertFalse(session.hasActiveCall());
        assertNull(getField(overlay, "window"));
        assertEquals("Siri 正在聆听", session.carPlayActivityLabel());
        phoneAudioControl(14);
        carPlayMode(-1, -1);
        assertNotNull(getField(overlay, "window"));
        assertEquals("来电响铃", session.carPlayActivityLabel());
        assertTrue(writes.isEmpty());
    }

    @Test public void modeOnlyCallHasNoIncomingActionsOrSteeringRemap() throws Exception {
        setField(session, "phonePlugged", true);
        setField(session, "phoneType", 3);
        carPlayMode(1, 0);
        assertTrue(session.hasActiveCall());
        assertEquals("电话使用中", session.carPlayActivityLabel());
        assertNull(getField(session, "incomingCall"));
        assertTrue(writes.isEmpty());
        assertTrue(session.sendMediaCommand(10001));
        awaitCommands();
        assertWrite(8, new byte[]{(byte) 205, 0, 0, 0});
        carPlayMode(-1, -1);
        assertFalse(session.hasActiveCall());
        assertTrue(writes.isEmpty());
    }

    private static java.util.List<String> dialogText(android.app.Dialog dialog) {
        var labels = new ArrayList<String>();
        collectLabels(dialog.findViewById(android.R.id.content), labels);
        return labels;
    }

    private static void collectLabels(View view, ArrayList<String> labels) {
        if (view.getVisibility() != View.VISIBLE) return;
        if (view instanceof android.widget.TextView) {
            labels.add(((android.widget.TextView) view).getText().toString());
        } else if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); ++i) collectLabels(group.getChildAt(i), labels);
        }
    }

    @Test public void productTypeTakesPriorityOverFirmwareVersion() {
        assertEquals(BoxModel.CCPA, BoxModel.resolve(" A15W ", "2025.04.17.1054CAY"));
        assertEquals(BoxModel.CCPW, BoxModel.resolve("Auto_Box", "2026.07.31.1733OAY"));
        assertEquals(BoxModel.CCPW, BoxModel.resolve("auto_box", "2099.01.01.0000"));
        assertEquals(BoxModel.UNKNOWN, BoxModel.resolve("Other", "2026.07.31.1733OAY"));
        assertEquals(BoxModel.CCPA, BoxModel.resolve(null, "2026.07.31.1733OAY"));
        assertEquals(BoxModel.CCPW, BoxModel.resolve(" ", "2025.04.17.1054CAY"));
        assertEquals(BoxModel.UNKNOWN, BoxModel.resolve(null, null));
    }

    private void boxInfo(String json) {
        callInstanceMethod(session, "handleBoxInfo",
                ClassParameter.from(byte[].class, json.getBytes(StandardCharsets.UTF_8)));
        shadowOf(Looper.getMainLooper()).idle();
    }

    @Test public void boxDetailsRefreshInSettingsAndDiagnosticExportWithoutUsbWrites() {
        var activity = startActivity();
        try {
            MainActivity main = activity.get();
            setField(service, "session", session);
            service.boxVersion = "2026.07.31.1733OAY";
            boxInfo("{\"uuid\":\"first\",\"productType\":\"A15W\","
                    + "\"hwVersion\":\"YMA0-WN16-0003\",\"WiFiChannel\":36}");
            main.showSettings();
            if (S111) find(main, "盒子配置").performClick();
            else ((View) find(main, "关于盒子").getParent()).performClick();
            boxInfo("{\"MDLinkType\":\"CarPlay\",\"cpuTemp\":64,\"MDModel\":\"\"}");
            assertTrue(find(main, "64 °C").isShown());
            boxInfo("{\"MDLinkType\":\"CarPlay\",\"MDModel\":\"iPhone18,3\","
                    + "\"MDOSVersion\":\"24D5036h\",\"MDLinkVersion\":\"1025.2.1\",\"cpuTemp\":63}");
            boxInfo("{\"MDLinkType\":\"CarPlay\",\"MDOSVersion\":null,\"MDModel\":\" \",\"cpuTemp\":\"\"}");
            String report = callInstanceMethod(main, "diagnosticReport");
            for (String line : new String[]{"硬件版本：YMA0-WN16-0003", "CPU 温度：63 °C",
                    "Wi-Fi 信道：36", "手机型号：iPhone18,3", "手机系统版本：24D5036h",
                    "CarPlay 协议版本：1025.2.1"}) {
                assertTrue(line, report.contains(line));
                for (String part : line.split("：")) assertTrue(find(main, part).isShown());
            }
            shadowOf(Looper.getMainLooper()).idleFor(100, TimeUnit.MILLISECONDS);
            for (String label : new String[]{service.boxVersion, "YMA0-WN16-0003", "CarPlay 协议版本",
                    "1025.2.1", "固件更新", "删除已配对手机", "立即重启盒子"}) {
                View value = find(main, label);
                android.graphics.Rect visible = new android.graphics.Rect();
                assertTrue(label, value.getGlobalVisibleRect(visible));
                assertEquals(label, value.getHeight(), visible.height());
                assertEquals(label, value.getWidth(), visible.width());
            }
            assertTrue(writes.isEmpty());

            BoxProtocolSession.Listener listener = getField(session, "listener");
            listener.onPhoneDisconnected();
            shadowOf(Looper.getMainLooper()).idle();
            var labels = new ArrayList<String>();
            collectLabels(main.findViewById(android.R.id.content), labels);
            assertFalse(labels.contains("iPhone18,3"));
            assertFalse(labels.contains("24D5036h"));
            assertFalse(labels.contains("1025.2.1"));
            assertTrue(labels.contains("63 °C"));
            assertTrue(service.usbDiagnostics().contains("手机系统版本：未上报"));
            boxInfo("{\"uuid\":\"second\",\"productType\":\"Auto_Box\",\"hwVersion\":\"YMA0-WR2C-0001\"}");
            assertTrue(find(main, "YMA0-WR2C-0001").isShown());
            assertTrue(service.usbDiagnostics().contains("Wi-Fi 信道：未上报"));
            assertTrue(service.usbDiagnostics().contains("CPU 温度：未上报"));
            callInstanceMethod(service, "closeConnection");
            assertTrue(service.usbDiagnostics().contains("硬件版本：未上报"));
        } finally {
            activity.pause().stop().destroy();
        }
    }

    @Test public void productTypeSurvivesPartialReportsAndClearsOnDisconnect() {
        var activity = startActivity();
        try {
            MainActivity main = activity.get();
            setField(service, "session", session);
            boxInfo("{\"uuid\":\"first\",\"productType\":\"Auto_Box\"}");
            assertEquals(BoxModel.CCPW, service.boxModel());
            assertNull(service.boxVersion);
            main.showSettings();
            if (S111) find(main, "盒子配置").performClick();
            else ((View) find(main, "关于盒子").getParent()).performClick();
            assertTrue(find(main, "CPC200-CCPW").isShown());
            main.showConnectionDetails();
            var dialog = ShadowDialog.getLatestDialog();
            assertTrue(dialogText(dialog).contains("CPC200-CCPW"));

            service.boxVersion = "2026.07.31.1733OAY";
            boxInfo("{\"MFD\":\"20231011\"}");
            boxInfo("{\"productType\":null}");
            assertEquals(BoxModel.CCPW, main.boxModel());
            assertEquals("first", service.boxUuid);
            assertEquals("Auto_Box_Update.img", service.boxFirmwareName);
            assertTrue(dialogText(dialog).contains("CPC200-CCPW"));
            callInstanceMethod(service, "closeConnection");
            assertEquals(BoxModel.UNKNOWN, main.boxModel());
            assertFalse(dialogText(dialog).contains("CPC200-CCPW"));
        } finally {
            activity.pause().stop().destroy();
        }
    }

    @Test public void connectionDetailsFollowSessionAcrossBluetoothHandoverAndDisconnect() {
        var activity = startActivity();
        try {
            MainActivity main = activity.get();
            setField(service, "session", session);
            service.boxVersion = "2026.07.31.1733OAY";
            setField(session, "lastNaviScreenInfoSentAt", android.os.SystemClock.elapsedRealtime());
            setField(session, "autoPlayMusic", false);
            ConnectionService.Client client = getField(main, "connectionClient");
            client.onConnectionState();
            main.showConnectionDetails();
            var dialog = ShadowDialog.getLatestDialog();
            boxInt("handleCarPlayStatus", 1011);
            assertTrue(dialogText(dialog).contains("蓝牙配对中"));
            boxInt("handleCarPlayStatus", 1007);
            assertTrue(dialogText(dialog).contains("连接中"));
            boxInt("handlePhonePlug", 3);
            setField(session, "phoneName", "CuiPhone");
            boxInt("handleCarPlayStatus", 1009);
            boxInt("handlePhonePhase", 8);
            boxInt("handleCarPlayStatus", 1008);
            var labels = dialogText(dialog);
            assertEquals(2, java.util.Collections.frequency(labels, "已连接"));
            assertTrue(labels.contains("CPC200-CCPA"));
            assertTrue(labels.contains("固件版本  2026.07.31.1733OAY"));
            assertTrue(labels.contains("CuiPhone"));
            assertTrue(labels.contains("Wi-Fi 已连接"));
            assertTrue(labels.contains("蓝牙未连接"));
            assertFalse(labels.contains("未连接"));
            String report = callInstanceMethod(main, "diagnosticReport");
            assertTrue(report.contains("盒子：已连接；手机：已连接"));
            assertTrue(report.contains("手机工作阶段：8"));
            boxInt("handlePhonePhase", 1003);
            assertTrue(dialogText(dialog).contains("异常"));
            boxInt("handlePhonePhase", 1004);
            assertTrue(dialogText(dialog).contains("正常"));
            carPlayMode(-1, 2);
            assertTrue(dialogText(dialog).contains("正在聆听"));
            phoneAudioControl(4);
            shadowOf(Looper.getMainLooper()).idle();
            assertTrue(dialogText(dialog).contains("通话中"));
            phoneAudioControl(5);
            carPlayMode(-1, -1);
            assertEquals(2, java.util.Collections.frequency(dialogText(dialog), "空闲"));
            service.phonePlugged = service.wifiLinked = false;
            service.phoneStatus = "手机：手机已断开";
            setField(session, "phonePlugged", false);
            client.onConnectionState();
            assertTrue(dialogText(dialog).contains("未连接"));
            assertFalse(dialogText(dialog).contains("CuiPhone"));
            assertFalse(dialogText(dialog).contains("正常"));
            dialog.dismiss();
            assertTrue(writes.isEmpty());
        } finally {
            activity.pause().stop().destroy();
        }
    }

    private void boxInt(String method, int value) {
        byte[] bytes = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(value).array();
        callInstanceMethod(session, method, ClassParameter.from(byte[].class, bytes));
        shadowOf(Looper.getMainLooper()).idle();
    }

    @Test public void retriesWithoutPhoneStayQuietUntilPlug() {
        var activity = startActivity();
        try {
            MainActivity main = activity.get();
            setField(service, "session", session);
            ConnectionService.Client client = getField(main, "connectionClient");
            client.onConnectionState();
            View mask = S111 ? getField(main, "connectionMask") : null;
            android.widget.TextView prompt = getField(main, "stagePrompt");
            View spinner = getField(main, "stageSpinner");
            for (int status : new int[]{1003, 1005, 1003, 1006, 1003, 1011, 1007, 1009, 1008}) {
                boxInt("handleCarPlayStatus", status);
                assertEquals("等待手机连接", prompt.getText().toString());
                assertEquals(View.GONE, spinner.getVisibility());
                if (S111) assertEquals(View.GONE, mask.getVisibility());
            }
            boxInt("handlePhonePlug", 3);
            assertEquals("正在连接手机", prompt.getText().toString());
            assertEquals(View.VISIBLE, spinner.getVisibility());
            if (!S111) return;
            assertTrue(mask.isShown());
            assertEquals("正在连接手机", mask.getContentDescription());
            assertTrue(mask.performClick());
            client.onConnectionState();
            shadowOf(Looper.getMainLooper()).idleFor(300, TimeUnit.MILLISECONDS);
            assertEquals(View.GONE, mask.getVisibility());
            assertTrue(service.phonePlugged);
        } finally {
            activity.pause().stop().destroy();
        }
    }

    @Test public void bluetoothPairingIsTemporaryAndCannotConnectByItself() throws Exception {
        var activity = startActivity();
        try {
            MainActivity main = activity.get();
            setField(service, "session", session);
            ConnectionService.Client client = getField(main, "connectionClient");
            client.onConnectionState();
            android.widget.TextView prompt = getField(main, "stagePrompt");
            View spinner = getField(main, "stageSpinner");
            String waiting = prompt.getText().toString();
            boxInt("handleCarPlayStatus", 1011);
            assertEquals("等待手机连接", prompt.getText().toString());
            assertEquals(View.GONE, spinner.getVisibility());
            assertTrue(service.usbDiagnostics().contains("蓝牙配对：进行中"));
            assertFalse(service.bluetoothLinked || service.phonePlugged || session.isPhoneWorking());
            shadowOf(Looper.getMainLooper()).idleFor(29, TimeUnit.SECONDS);
            boxInt("handleCarPlayStatus", 1011);
            callInstanceMethod(session, "expireBluetoothPairing");
            assertTrue(session.isBluetoothPairing());
            shadowOf(Looper.getMainLooper()).idleFor(2, TimeUnit.SECONDS);
            callInstanceMethod(session, "expireBluetoothPairing");
            shadowOf(Looper.getMainLooper()).idle();
            assertEquals(waiting, prompt.getText().toString());
            assertFalse(session.isBluetoothPairing());
            assertFalse((boolean) getField(session, "autoConnectRequested"));
            awaitCommands();
            assertTrue(writes.isEmpty());
            boxInt("handleCarPlayStatus", 1011);
            boxInt("handleCarPlayStatus", 1006);
            assertTrue(service.phoneStatus.contains("手机连接失败"));
            assertEquals(waiting, prompt.getText().toString());
            boxInt("handleCarPlayStatus", 1011);
            assertTrue(session.isBluetoothPairing());
            assertEquals(waiting, prompt.getText().toString());
            boxInt("handleCarPlayStatus", 1007);
            assertTrue(service.bluetoothLinked);
            assertFalse(session.isBluetoothPairing());
            assertEquals(waiting, prompt.getText().toString());
        } finally {
            activity.pause().stop().destroy();
        }
    }

    @Test public void phaseTenRequiresPhoneAndWifiDoesNotOverwritePhoneOrSiri() throws Exception {
        var activity = startActivity();
        try {
            MainActivity main = activity.get();
            setField(service, "session", session);
            setField(session, "phoneName", "CuiPhone");
            setField(session, "lastNaviScreenInfoSentAt", android.os.SystemClock.elapsedRealtime());
            setField(session, "autoPlayMusic", false);
            ConnectionService.Client client = getField(main, "connectionClient");
            client.onConnectionState();
            android.widget.TextView prompt = getField(main, "stagePrompt");
            boxInt("handlePhonePhase", 10);
            assertFalse(session.isPhoneWorking());
            assertEquals(-1, (int) getField(session, "phonePhase"));
            boxInt("handleCarPlayStatus", 1011);
            boxInt("handlePhonePlug", 3);
            assertFalse(session.isBluetoothPairing());
            assertTrue(session.carPlayConnected());
            boxInt("handlePhonePhase", 1004);
            assertTrue(session.carPlayConnected());
            assertEquals(-1, (int) getField(session, "phonePhase"));
            boxInt("handlePhonePhase", 10);
            assertTrue(session.isPhoneWorking());
            assertTrue(service.phoneStatus.contains("已连接并工作"));
            assertEquals("手机已连接 · CuiPhone", prompt.getText().toString());
            String connected = service.phoneStatus;
            boxInt("handleCarPlayStatus", 1011);
            boxInt("handlePhonePhase", 1003);
            assertEquals("Wi-Fi 传输异常 · CuiPhone", prompt.getText().toString());
            assertTrue(session.isPhoneWorking());
            assertTrue(service.usbDiagnostics().contains("手机工作阶段：10"));
            assertEquals(connected, service.phoneStatus);
            carPlayMode(-1, 2);
            assertEquals("Siri 正在聆听 · CuiPhone", prompt.getText().toString());
            shadowOf(Looper.getMainLooper()).idleFor(1500, TimeUnit.MILLISECONDS);
            boxInt("handlePhonePhase", 10);
            boxInt("handlePhonePhase", 1003);
            carPlayMode(-1, -1);
            assertEquals("Wi-Fi 传输异常 · CuiPhone", prompt.getText().toString());
            boxInt("handlePhonePhase", 1004);
            assertEquals("手机已连接 · CuiPhone", prompt.getText().toString());
            assertEquals(connected, service.phoneStatus);
            assertTrue(service.usbDiagnostics().contains("Wi-Fi 传输：正常，异常 1 次，最近一次持续 1500 ms"));
            assertFalse((boolean) getField(main, "projectionMode"));
            awaitCommands();
            assertTrue(writes.isEmpty());
        } finally {
            activity.pause().stop().destroy();
        }
    }

    @Test public void siriStatusUpdatesHomeAndRestoresPhoneName() {
        var activity = startActivity();
        try {
            MainActivity main = activity.get();
            setField(service, "session", session);
            service.phonePlugged = true;
            setField(session, "phonePlugged", true);
            setField(session, "phoneType", 3);
            setField(session, "phoneWorking", true);
            setField(session, "phoneName", "CuiPhone");
            ConnectionService.Client client = getField(main, "connectionClient");
            client.onConnectionState();
            android.widget.TextView prompt = getField(main, "stagePrompt");
            assertEquals("手机已连接 · CuiPhone", prompt.getText().toString());
            carPlayMode(-1, 2);
            assertEquals("Siri 正在聆听 · CuiPhone", prompt.getText().toString());
            carPlayMode(0, 0);
            carPlayMode(0, 88);
            assertEquals("Siri 正在聆听 · CuiPhone", prompt.getText().toString());
            carPlayMode(-1, 1);
            assertEquals("Siri 正在播报 · CuiPhone", prompt.getText().toString());
            phoneAudioControl(4);
            shadowOf(Looper.getMainLooper()).idle();
            assertEquals("通话中 · CuiPhone", prompt.getText().toString());
            phoneAudioControl(5);
            carPlayMode(-1, -1);
            assertEquals("手机已连接 · CuiPhone", prompt.getText().toString());
            assertTrue(service.usbDiagnostics().contains("Siri：空闲"));
            assertTrue(writes.isEmpty());
        } finally {
            activity.pause().stop().destroy();
        }
    }

    @Test public void modesAreBoundToCurrentCarPlayPhoneOnly() {
        carPlayMode(1, 2); // no phone
        setField(session, "phonePlugged", true);
        setField(session, "phoneType", 5);
        carPlayMode(1, 2);
        setField(session, "phoneType", 3);
        assertFalse(session.hasActiveCall());
        assertEquals("", session.carPlayActivityLabel());
        carPlayMode(1, 2);
        assertTrue(session.hasActiveCall());
        callInstanceMethod(session, "handleCarPlayMode", ClassParameter.from(byte[].class, new byte[44]));
        assertTrue(session.hasActiveCall());
        callInstanceMethod(session, "handlePhonePlug", ClassParameter.from(byte[].class, new byte[]{3, 0, 0, 0}));
        assertFalse(session.hasActiveCall());
        assertEquals("", session.carPlayActivityLabel());
        assertTrue(session.carPlayActivityDiagnostics().contains("Siri：未上报"));
        carPlayMode(1, 2);
        assertTrue(session.hasActiveCall());
        session.close();
        assertFalse(session.hasActiveCall());
        assertEquals("", session.carPlayActivityDiagnostics());
        assertTrue(writes.isEmpty());
    }

    @Test public void siriUsesAudioEventsWhenBoxOmitsModeReports() {
        var activity = startActivity();
        try {
            MainActivity main = activity.get();
            setField(service, "session", session);
            service.phonePlugged = true;
            setField(session, "phonePlugged", true);
            setField(session, "phoneType", 3);
            setField(session, "phoneWorking", true);
            setField(session, "phoneName", "CuiPhone");
            ConnectionService.Client client = getField(main, "connectionClient");
            client.onConnectionState();
            client.onHostUiRequested();
            android.widget.TextView prompt = getField(main, "stagePrompt");
            // 实机顺序：Siri 先激活，音乐再停，随后语音流全程输出（包括静音）。
            phoneAudioControl(8);
            audioControl(4, 1, 11);
            audioControl(4, 1, 2);
            phoneAudioControl(3);
            phoneAudioControl(1);
            voiceFrames(5, 1, 1200, 6); // 唤醒提示音
            assertEquals("Siri 正在聆听 · CuiPhone", prompt.getText().toString());
            shadowOf(Looper.getMainLooper()).idleFor(1, TimeUnit.SECONDS);
            voiceFrames(5, 1, 0, 12);
            voiceFrames(5, 1, 1, 8); // 接近零的量化噪声
            voiceFrames(4, 1, 3000, 20);
            voiceFrames(5, 2, 3000, 10);
            voiceFrames(5, 1, 500, 1);
            assertEquals("Siri 正在聆听 · CuiPhone", prompt.getText().toString());
            voiceFrames(5, 1, 0, 2);
            voiceFrames(5, 1, 8, 2); // 两帧 30 ms 低音量语音
            assertEquals("Siri 正在播报 · CuiPhone", prompt.getText().toString());
            phoneAudioControl(8);
            voiceFrames(5, 1, 0, 6);
            assertEquals("Siri 正在播报 · CuiPhone", prompt.getText().toString());
            phoneAudioControl(9);
            phoneAudioControl(2);
            shadowOf(Looper.getMainLooper()).idle();
            assertEquals("手机已连接 · CuiPhone", prompt.getText().toString());
            assertTrue(service.usbDiagnostics().contains("语音播放推断"));
            assertTrue(writes.isEmpty());
        } finally {
            activity.pause().stop().destroy();
        }
    }

    @Test public void voiceStreamAloneCannotTriggerSiriAndStopsAreScoped() {
        setField(session, "phonePlugged", true);
        setField(session, "phoneType", 3);
        phoneAudioControl(3);
        audioControl(5, 2, 8);
        voiceFrames(5, 1, 1000, 10);
        assertEquals("", session.carPlayActivityLabel());
        phoneAudioControl(8);
        audioControl(5, 2, 2);
        assertEquals("Siri 正在聆听", session.carPlayActivityLabel());
        phoneAudioControl(2);
        assertEquals("", session.carPlayActivityLabel());
        phoneAudioControl(8);
        phoneAudioControl(14);
        phoneAudioControl(8);
        assertEquals("来电响铃", session.carPlayActivityLabel());
        phoneAudioControl(5);
        assertEquals("", session.carPlayActivityLabel());
        phoneAudioControl(8);
        shadowOf(Looper.getMainLooper()).idleFor(9, TimeUnit.SECONDS);
        callInstanceMethod(session, "expireSiriAudio");
        assertEquals("", session.carPlayActivityLabel());
        assertTrue(writes.isEmpty());
    }

    @Test public void reportedSpeechTakesPriorityOverInferredAudio() {
        setField(session, "phonePlugged", true);
        setField(session, "phoneType", 3);
        phoneAudioControl(8);
        carPlayMode(-1, 2);
        shadowOf(Looper.getMainLooper()).idleFor(1, TimeUnit.SECONDS);
        voiceFrames(5, 1, 1000, 12);
        assertEquals("Siri 正在聆听", session.carPlayActivityLabel());
        carPlayMode(-1, 1);
        phoneAudioControl(8);
        phoneAudioControl(2);
        assertEquals("Siri 正在播报", session.carPlayActivityLabel());
        carPlayMode(-1, -1);
        assertEquals("", session.carPlayActivityLabel());
        assertTrue(writes.isEmpty());
    }

    private void voiceFrames(int decode, int type, int level, int count) {
        ByteBuffer data = ByteBuffer.allocate(972).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(decode).putFloat(1f).putInt(type);
        while (data.hasRemaining()) data.putShort((short) level).putShort((short) -level);
        for (int i = 0; i < count; i++) {
            callInstanceMethod(session, "handleAudioPacket", ClassParameter.from(byte[].class, data.array()));
        }
        shadowOf(Looper.getMainLooper()).idle();
    }

    private void phoneAudioControl(int control) {
        audioControl(5, 1, control);
    }

    private void audioControl(int decode, int type, int control) {
        byte[] frame = ByteBuffer.allocate(AudioFrame.HEADER_SIZE + 1).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(decode).putFloat(1f).putInt(type).put((byte) control).array();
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
