package cn.autoplay.replacement;

import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbDeviceConnection;
import android.hardware.usb.UsbEndpoint;
import android.hardware.usb.UsbInterface;
import android.hardware.usb.UsbManager;
import android.os.Looper;
import android.os.Parcelable;
import android.os.SystemClock;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ServiceController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.shadow.api.Shadow;
import org.robolectric.util.ReflectionHelpers;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.robolectric.util.ReflectionHelpers.ClassParameter.from;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 19, shadows = {UsbDiscoveryTest.TestUsbManager.class, UsbDiscoveryTest.Channel.class})
public class UsbDiscoveryTest {
    @Implements(UsbManager.class)
    public static class TestUsbManager {
        final HashMap<String, UsbDevice> devices = new HashMap<>();
        final List<Long> scans = new ArrayList<>();
        final List<UsbDevice> requests = new ArrayList<>();
        final List<Channel> opened = new ArrayList<>();
        boolean granted;
        long start;

        @Implementation public UsbDeviceConnection openDevice(UsbDevice device) {
            UsbDeviceConnection handle = ReflectionHelpers.callConstructor(UsbDeviceConnection.class,
                    from(UsbDevice.class, device));
            opened.add(Shadow.extract(handle));
            return handle;
        }

        @Implementation public HashMap<String, UsbDevice> getDeviceList() {
            scans.add(SystemClock.uptimeMillis() - start);
            return new HashMap<>(devices);
        }

        @Implementation public boolean hasPermission(UsbDevice device) { return granted; }

        @Implementation public void requestPermission(UsbDevice device, PendingIntent intent) {
            requests.add(device);
        }
    }

    @Implements(UsbDeviceConnection.class)
    public static class Channel {
        final CountDownLatch closed = new CountDownLatch(1);
        final CountDownLatch firstWrite = new CountDownLatch(1);
        final CountDownLatch readFailure = new CountDownLatch(1);

        @Implementation public boolean claimInterface(UsbInterface iface, boolean force) { return true; }
        @Implementation public boolean releaseInterface(UsbInterface iface) { return true; }
        @Implementation public void close() {
            closed.countDown();
            readFailure.countDown();
        }

        @Implementation public int bulkTransfer(UsbEndpoint endpoint, byte[] bytes, int offset,
                                                int length, int timeout) {
            if (endpoint.getDirection() == 0) {
                firstWrite.countDown();
                return length;
            }
            try {
                readFailure.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
            return -1;
        }
    }

    private ServiceController<ConnectionService> controller;
    private ConnectionService service;
    private TestUsbManager usb;
    private UsbDevice box;

    @Before public void setUp() {
        controller = Robolectric.buildService(ConnectionService.class).create();
        service = controller.get();
        usb = Shadow.extract(service.getSystemService(Context.USB_SERVICE));
        box = device("/dev/bus/usb/001/011", 0x1314, 0x1520);
        usb.scans.clear();
        usb.start = SystemClock.uptimeMillis();
    }

    @After public void tearDown() {
        if (controller != null) controller.destroy();
    }

    private static UsbDevice device(String name, int vendor, int product) {
        UsbEndpoint[] endpoints = new UsbEndpoint[2];
        for (int i = 0; i < 2; i++) {
            endpoints[i] = ReflectionHelpers.callConstructor(UsbEndpoint.class,
                    from(int.class, i == 0 ? 129 : 1), from(int.class, 2),
                    from(int.class, 512), from(int.class, 0));
        }
        UsbInterface iface = ReflectionHelpers.callConstructor(UsbInterface.class,
                from(int.class, 0), from(int.class, 255), from(int.class, 255),
                from(int.class, 0), from(Parcelable[].class, endpoints));
        return ReflectionHelpers.callConstructor(UsbDevice.class,
                from(String.class, name), from(int.class, vendor), from(int.class, product),
                from(int.class, 0), from(int.class, 0), from(int.class, 0),
                from(Parcelable[].class, new UsbInterface[]{iface}));
    }

    private static void advance(long ms) {
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(ms, TimeUnit.MILLISECONDS);
    }

    private void attachBox() {
        usb.devices.put(box.getDeviceName(), box);
        BroadcastReceiver receiver = ReflectionHelpers.getField(service, "usbReceiver");
        receiver.onReceive(service, new Intent(UsbManager.ACTION_USB_DEVICE_ATTACHED)
                .putExtra(UsbManager.EXTRA_DEVICE, box));
    }

    private void detachBox() {
        usb.devices.remove(box.getDeviceName());
        BroadcastReceiver receiver = ReflectionHelpers.getField(service, "usbReceiver");
        receiver.onReceive(service, new Intent(UsbManager.ACTION_USB_DEVICE_DETACHED)
                .putExtra(UsbManager.EXTRA_DEVICE, box));
    }

    private void permission(boolean allowed) {
        BroadcastReceiver receiver = ReflectionHelpers.getField(service, "usbReceiver");
        String action = ReflectionHelpers.getStaticField(ConnectionService.class, "USB_PERMISSION");
        receiver.onReceive(service, new Intent(action).putExtra(UsbManager.EXTRA_DEVICE, box)
                .putExtra(UsbManager.EXTRA_PERMISSION_GRANTED, allowed));
    }

    @Test public void legacyBootStartsServiceAndHomeOnlyWhenEnabled() {
        var app = service.getApplication();
        var shadow = Shadows.shadowOf(app);
        var receiver = new BootStartReceiver();
        var intent = new Intent(Intent.ACTION_BOOT_COMPLETED);
        var prefs = app.getSharedPreferences("MainActivity", 0);
        prefs.edit().putBoolean(BootStartReceiver.PREFERENCE, false).commit();
        receiver.onReceive(app, intent);
        assertNull(shadow.getNextStartedService());
        assertNull(shadow.getNextStartedActivity());
        prefs.edit().putBoolean(BootStartReceiver.PREFERENCE, true).commit();
        receiver.onReceive(app, intent);
        Intent start = shadow.getNextStartedService();
        assertEquals(ConnectionService.class.getName(), start.getComponent().getClassName());
        assertEquals(Intent.ACTION_BOOT_COMPLETED, start.getAction());
        assertEquals(MainActivity.class.getName(), shadow.getNextStartedActivity().getComponent().getClassName());
    }

    @Test public void bootAndRepeatedWakeupsCannotBypassOrExtendSettleTime() throws Exception {
        usb.granted = true;
        usb.devices.put(box.getDeviceName(), box);
        service.onStartCommand(new Intent(Intent.ACTION_BOOT_COMPLETED), 0, 1);
        assertEquals(1, usb.opened.size());
        Channel channel = usb.opened.get(0);
        advance(1000);
        service.setClientVisible(true);
        attachBox();
        service.onStartCommand(new Intent(Intent.ACTION_BOOT_COMPLETED), 0, 2);
        service.connectAttached();
        advance(999);
        assertNull(service.getSession());
        assertEquals(1L, channel.firstWrite.getCount());
        advance(1);
        BoxProtocolSession session = service.getSession();
        assertNotNull(session);
        assertTrue(channel.firstWrite.await(3, TimeUnit.SECONDS));
        advance(10000);
        assertSame(session, service.getSession());
        assertEquals(1, usb.opened.size());
        assertEquals(List.of(0L, 2000L), usb.scans);
    }

    @Test public void insertedBeforeBootIsRecheckedAfterFullIntervalFromOpen() {
        service.setClientVisible(true);
        advance(1900);
        usb.granted = true;
        attachBox();
        advance(100);
        service.onStartCommand(new Intent(Intent.ACTION_BOOT_COMPLETED), 0, 1);
        advance(1899);
        assertNull(service.getSession());
        advance(1);
        assertNotNull(service.getSession());
        assertEquals(List.of(0L, 1900L, 3900L), usb.scans);
    }

    @Test public void missingBoxIsPolledEveryTwoSecondsEvenAfterFiveMinutes() {
        UsbDevice modem = device("/dev/bus/usb/001/004", 0x2c7c, 0x0125);
        usb.devices.put(modem.getDeviceName(), modem);
        service.setClientVisible(true);
        advance(300000);
        assertEquals(151, usb.scans.size());
        for (int i = 0; i < usb.scans.size(); i++) assertEquals(i * 2000L, (long) usb.scans.get(i));
        assertTrue(usb.requests.isEmpty());
        usb.devices.put(box.getDeviceName(), box);
        advance(2000);
        assertEquals(List.of(box), usb.requests);
    }

    @Test public void foregroundScansDoNotPostponeOrDuplicateFirstRetry() {
        service.setClientVisible(true);
        advance(500);
        service.setClientVisible(true);
        advance(500);
        service.connectAttached();
        advance(500);
        usb.devices.put(box.getDeviceName(), box);
        advance(500);
        assertEquals(List.of(box), usb.requests);
        advance(4000);
        assertEquals(List.of(0L, 500L, 1000L, 2000L, 4000L, 6000L), usb.scans);
        assertEquals(1, usb.requests.size());
    }

    @Test public void denialDoesNotPromptAgainButExternalGrantIsDetected() {
        service.setClientVisible(true);
        attachBox();
        permission(false);
        advance(60000);
        service.setClientVisible(true);
        assertEquals(List.of(box), usb.requests);
        assertTrue(usb.opened.isEmpty());
        usb.granted = true;
        advance(2000);
        assertEquals(1, usb.opened.size());
        assertNull(service.getSession());
    }

    @Test public void lostGrantCallbackAndBackgroundDiscovery() {
        service.setClientVisible(true);
        service.setClientVisible(false);
        usb.devices.put(box.getDeviceName(), box);
        advance(10000);
        assertTrue(usb.requests.isEmpty());
        service.setClientVisible(true);
        assertEquals(List.of(box), usb.requests);
        usb.granted = true;
        advance(2000);
        assertEquals(1, usb.opened.size());
        advance(2000);
        assertNotNull(service.getSession());
    }

    @Test public void permissionCallbackMayPrecedeDeviceListRefresh() {
        service.setClientVisible(true);
        attachBox();
        usb.devices.clear();
        permission(true);
        assertTrue(usb.opened.isEmpty());
        usb.devices.put(box.getDeviceName(), box);
        usb.granted = true;
        advance(2000);
        assertEquals(1, usb.opened.size());
        assertEquals(1, usb.requests.size());
    }

    @Test public void revokedGrantClosesChannelBeforeAnyWrites() {
        usb.granted = true;
        service.setClientVisible(true);
        attachBox();
        usb.granted = false;
        advance(2000);
        assertNull(service.getSession());
        assertEquals(0L, usb.opened.get(0).closed.getCount());
        assertEquals(1L, usb.opened.get(0).firstWrite.getCount());
        assertEquals(List.of(box), usb.requests);
    }

    @Test public void newAddressAndChangedProductEachNeedANewStableInterval() {
        usb.granted = true;
        attachBox();
        usb.devices.clear();
        box = device("/dev/bus/usb/001/012", 0x1314, 0x1520);
        usb.devices.put(box.getDeviceName(), box);
        advance(2000);
        assertNull(service.getSession());
        assertEquals(2, usb.opened.size());
        box = device(box.getDeviceName(), 0x1314, 0x1521);
        usb.devices.put(box.getDeviceName(), box);
        advance(2000);
        assertNull(service.getSession());
        assertEquals(3, usb.opened.size());
        for (Channel old : usb.opened.subList(0, 2)) {
            assertEquals(0L, old.closed.getCount());
            assertEquals(1L, old.firstWrite.getCount());
        }
        advance(2000);
        assertNotNull(service.getSession());
    }

    @Test public void activeDetachAndSilentReappearanceRestoreDiscovery() {
        usb.granted = true;
        attachBox();
        advance(2000);
        assertNotNull(service.getSession());
        detachBox();
        assertNull(service.getSession());
        advance(2000);
        box = device("/dev/bus/usb/001/013", 0x1314, 0x1520);
        usb.devices.put(box.getDeviceName(), box);
        advance(2000);
        assertNull(service.getSession());
        advance(2000);
        assertNotNull(service.getSession());
        assertEquals(2, usb.opened.size());
    }

    @Test public void reenumerationWithoutDetachReleasesOldHandle() {
        usb.granted = true;
        attachBox();
        advance(2000);
        assertNotNull(service.getSession());
        usb.devices.clear();
        box = device("/dev/bus/usb/001/013", 0x1314, 0x1520);
        attachBox();
        assertEquals(0L, usb.opened.get(0).closed.getCount());
        assertNull(service.getSession());
        advance(2000);
        assertNotNull(service.getSession());
        assertEquals(2, usb.opened.size());
    }

    @Test public void repeatedReadFailuresNeverExhaustOrDuplicateTheRetry() throws Exception {
        usb.granted = true;
        attachBox();
        for (int i = 0; i < 12; i++) {
            assertEquals(i + 1, usb.opened.size());
            assertNull(service.getSession());
            advance(2000);
            Thread worker = ReflectionHelpers.getField(service.getSession(), "worker");
            usb.opened.get(i).readFailure.countDown();
            worker.join(3000);
            assertFalse(worker.isAlive());
            advance(1);
            assertNull(service.getSession());
            advance(2000);
        }
        assertEquals(13, usb.opened.size());
        assertNull(service.getSession());
        advance(2000);
        assertNotNull(service.getSession());
        assertEquals(26, usb.scans.size()); // 13 次打开、13 次复查
        // 连接详情还会单独读取一次系统的 USB 设备列表。
        assertTrue(service.usbDiagnostics().contains("USB bulk IN 读取失败"));
    }

    @Test public void lateDetachFromDifferentProductDoesNotCloseReplacement() {
        usb.granted = true;
        attachBox();
        UsbDevice old = box;
        box = device(old.getDeviceName(), 0x1314, 0x1521);
        attachBox();
        BroadcastReceiver receiver = ReflectionHelpers.getField(service, "usbReceiver");
        receiver.onReceive(service, new Intent(UsbManager.ACTION_USB_DEVICE_DETACHED)
                .putExtra(UsbManager.EXTRA_DEVICE, old));
        advance(2000);
        assertNotNull(service.getSession());
        assertEquals(2, usb.opened.size());
        assertEquals(0L, usb.opened.get(0).closed.getCount());
        assertEquals(1L, usb.opened.get(1).closed.getCount());
    }

    @Test public void destroyedServiceStopsPollingAndPendingHandshake() {
        service.setClientVisible(true);
        advance(2000);
        usb.granted = true;
        attachBox();
        controller.destroy();
        controller = null;
        int scans = usb.scans.size();
        advance(60000);
        assertEquals(scans, usb.scans.size());
        assertEquals(0L, usb.opened.get(0).closed.getCount());
        assertEquals(1L, usb.opened.get(0).firstWrite.getCount());
    }
}
