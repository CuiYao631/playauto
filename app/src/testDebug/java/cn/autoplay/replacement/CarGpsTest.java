package cn.autoplay.replacement;

import android.Manifest;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Bundle;
import android.os.Looper;
import android.os.SystemClock;
import android.view.View;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.android.controller.ServiceController;
import org.robolectric.annotation.Config;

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
public class CarGpsTest {
    private final BlockingQueue<byte[]> writes = new LinkedBlockingQueue<>();
    private final BoxProtocolSession session = new BoxProtocolSession(new UsbTransport() {
        public String name() { return "gps-test"; }
        public int bulkRead(byte[] b, int off, int n, int timeout) { return -1; }
        public int bulkWrite(byte[] b, int off, int n, int timeout) {
            writes.add(Arrays.copyOfRange(b, off, off + n));
            return n;
        }
        public void close() {}
    }, 1920, 720, 30, null);
    private ServiceController<ConnectionService> controller;
    private ConnectionService service;
    private LocationManager manager;
    private ExecutorService executor;

    @Before public void setUp() {
        shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(
                Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION);
        controller = Robolectric.buildService(ConnectionService.class).create();
        service = controller.get();
        manager = (LocationManager) service.getSystemService(Context.LOCATION_SERVICE);
        shadowOf(manager).setProviderEnabled(LocationManager.GPS_PROVIDER, true);
        setField(session, "protocolReady", true);
        setField(session, "phonePlugged", true);
        setField(session, "phoneType", 3);
        setField(service, "session", session);
        executor = getField(session, "controlExecutor");
        advance(5000);
    }

    @After public void tearDown() {
        controller.destroy();
        session.close();
    }

    private void advance(long ms) {
        shadowOf(Looper.getMainLooper()).idleFor(ms, TimeUnit.MILLISECONDS);
    }

    private void drain() throws Exception {
        executor.submit(() -> {}).get(2, TimeUnit.SECONDS);
        shadowOf(Looper.getMainLooper()).idle();
    }

    private LocationListener receiver() {
        return getField(getField(service, "carGps"), "receiver");
    }

    private void toggle(boolean enabled) throws Exception {
        service.getSharedPreferences("MainActivity", 0).edit()
                .putBoolean(CarGps.PREF_ENABLED, enabled).commit();
        service.refreshGpsSharing();
        drain();
    }

    private byte[] payload(int cmd) throws Exception {
        var frame = ProtocolFrame.decodeHeader(writes.remove(), 0, 1024);
        assertEquals(cmd, frame.getCommand());
        byte[] data = writes.remove();
        assertEquals(frame.getPayloadLength(), data.length);
        return ProtocolFrame.decodePayload(frame, data, 0);
    }

    private void command(int subcommand) throws Exception {
        assertEquals(subcommand, ByteBuffer.wrap(payload(8)).order(ByteOrder.LITTLE_ENDIAN).getInt());
    }

    private Location fix() {
        Location l = new Location("gps");
        l.setElapsedRealtimeNanos(SystemClock.elapsedRealtime() * 1000000L);
        l.setTime(1704067200123L);
        l.setLatitude(-12.5);
        l.setLongitude(-123.25);
        l.setAccuracy(8);
        l.setSpeed(1.852f);
        l.setBearing(42);
        Bundle b = new Bundle();
        b.putInt("satellites", 8);
        l.setExtras(b);
        return l;
    }

    @Test public void nmeaUsesUtcDegreesMinutesKnotsChecksumsAndLengthPrefix() {
        byte[] data = GpsNmea.payload(fix(), 8);
        assertEquals(data.length - 4, ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN).getInt());
        String[] lines = new String(data, 4, data.length - 4, StandardCharsets.US_ASCII).split("\r\n", -1);
        assertEquals(3, lines.length);
        assertTrue(lines[2].isEmpty());
        assertEquals("$GPGGA,000000.123,1230.0000,S,12315.0000,W,1,08,,,,,,,", lines[0].split("\\*")[0]);
        assertEquals("$GPRMC,000000.123,A,1230.0000,S,12315.0000,W,3.60,42.00,010124,,,A", lines[1].split("\\*")[0]);
        for (int i = 0; i < 2; i++) {
            int sum = 0;
            for (int j = 1; j < lines[i].indexOf('*'); j++) sum ^= lines[i].charAt(j);
            assertEquals(sum, Integer.parseInt(lines[i].split("\\*")[1], 16));
        }
        assertEquals(8, GpsNmea.satellites("$GPGGA,123519,4807.038,N,01131.000,E,1,08,0.9,545.4,M,46.9,M,,*47\r\n"));
        assertEquals(-1, GpsNmea.satellites(lines[0].replace(",08,", ",05,")));
        Location rounded = fix();
        rounded.setLatitude(29.99999999);
        rounded.setLongitude(9.99999999);
        assertTrue(new String(GpsNmea.payload(rounded, -1), StandardCharsets.US_ASCII)
                .contains(",3000.0000,N,01000.0000,E,1,,"));
    }

    @Test public void offDeniedProviderDisabledAndOtherPhonesNeverReadGps() throws Exception {
        service.refreshGpsSharing();
        assertNull(receiver());
        shadowOf(RuntimeEnvironment.getApplication()).denyPermissions(Manifest.permission.ACCESS_FINE_LOCATION);
        toggle(true);
        assertNull(receiver());
        assertTrue(service.gpsStatus().text.contains("权限"));
        shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION);
        shadowOf(manager).setProviderEnabled("gps", false);
        toggle(true);
        assertNull(receiver());
        assertTrue(writes.isEmpty());
        setField(session, "phoneType", 5);
        shadowOf(manager).setProviderEnabled("gps", true);
        toggle(true);
        assertNull(receiver());
        assertArrayEquals(BoxSetting.gpsCapability(true).payload(), payload(25));
        assertTrue(writes.isEmpty());
    }

    @Test public void signalLossRestartsReportingAndDisableReleasesGps() throws Exception {
        setField(session, "cryptEnabled", true);
        toggle(true);
        assertEquals("{\"GNSSCapability\":3}", new String(payload(25), StandardCharsets.UTF_8));
        var listener = receiver();
        assertNotNull(listener);
        listener.onLocationChanged(fix());
        listener.onLocationChanged(fix());
        drain();
        command(18);
        assertArrayEquals(GpsNmea.payload(fix(), 8), payload(41));
        assertTrue(service.gpsStatus().text.contains("8 颗卫星"));
        assertTrue(service.gpsStatus().text.contains("已发往盒子"));
        advance(1000);
        listener.onLocationChanged(fix());
        drain();
        payload(41);
        advance(GpsNmea.MAX_AGE_MS + 1);
        drain();
        assertFalse(service.gpsStatus().ok);
        command(19);
        listener.onLocationChanged(fix());
        drain();
        command(18);
        payload(41);
        toggle(false);
        command(19);
        assertEquals("{\"GNSSCapability\":0}", new String(payload(25), StandardCharsets.UTF_8));
        assertNull(receiver());
        listener.onLocationChanged(fix());
        drain();
        assertTrue(writes.isEmpty());
    }

    @Test public void driverZeroCountIsUnknownButNoFixSentenceStopsEvenWithPositiveExtras() throws Exception {
        toggle(true);
        payload(25);
        var listener = receiver();
        Location unknown = fix();
        unknown.getExtras().putInt("satellites", 0);
        listener.onLocationChanged(unknown);
        drain();
        command(18);
        assertArrayEquals(GpsNmea.payload(unknown, -1), payload(41));
        assertTrue(service.gpsStatus().text.contains("卫星数未知"));
        callInstanceMethod(listener, "onSentence",
                ClassParameter.from(String.class, "$GPGGA,123519,,,,,0,00,,,,,,,*6B"));
        advance(1000);
        listener.onLocationChanged(fix());
        drain();
        command(19);
        assertTrue(writes.isEmpty());
        assertFalse(service.gpsStatus().ok);
        callInstanceMethod(listener, "onSentence", ClassParameter.from(String.class,
                "$GPGGA,123519,4807.038,N,01131.000,E,1,08,0.9,545.4,M,46.9,M,,*47"));
        Location next = fix();
        next.setExtras(null);
        listener.onLocationChanged(next);
        drain();
        command(18);
        assertArrayEquals(GpsNmea.payload(next, 8), payload(41));
        assertTrue(service.gpsStatus().text.contains("8 颗卫星"));
    }

    @Test @Config(sdk = 34)
    public void modernAndroidRequiresVisibleClientToStartLocationForegroundService() throws Exception {
        setField(service, "foreground", true);
        toggle(true);
        payload(25);
        assertNull(receiver());
        assertTrue(service.gpsStatus().text.contains("前台"));
        setField(service, "clientVisible", true);
        service.refreshGpsSharing();
        assertNotNull(receiver());
        assertTrue((boolean) getField(service, "gpsForeground"));
        setField(service, "clientVisible", false);
        service.refreshGpsSharing();
        assertNotNull(receiver());
        toggle(false);
        assertNull(receiver());
        assertFalse((boolean) getField(service, "gpsForeground"));
    }

    @Test public void invalidOrOldFixCannotBeForwarded() throws Exception {
        toggle(true);
        payload(25);
        Location l = fix();
        l.setProvider("network");
        receiver().onLocationChanged(l);
        l = fix();
        l.setLatitude(Double.NaN);
        receiver().onLocationChanged(l);
        l = fix();
        l.setAccuracy(120);
        receiver().onLocationChanged(l);
        l = fix();
        advance(GpsNmea.MAX_AGE_MS + 1);
        receiver().onLocationChanged(l);
        drain();
        assertFalse(service.gpsStatus().ok);
        assertTrue(writes.isEmpty());
    }

    @Test public void blockedUsbDropsExpiredFixAndFixFromPreviousSession() throws Exception {
        toggle(true);
        payload(25);
        for (boolean unplug : new boolean[] {false, true}) {
            CountDownLatch gate = new CountDownLatch(1);
            executor.submit(() -> gate.await(3, TimeUnit.SECONDS));
            try {
                var listener = receiver();
                listener.onLocationChanged(fix());
                if (unplug) {
                    setField(session, "phonePlugged", false);
                    service.refreshGpsSharing();
                    assertNull(receiver());
                    setField(session, "phonePlugged", true);
                    service.refreshGpsSharing();
                    assertNotSame(listener, receiver());
                    listener.onLocationChanged(fix());
                } else {
                    advance(GpsNmea.MAX_AGE_MS + 1);
                }
            } finally {
                gate.countDown();
            }
            drain();
            assertTrue(writes.isEmpty());
        }
        receiver().onLocationChanged(fix());
        drain();
        command(18);
        payload(41);
    }

    @Test public void bothEditionsExposeOptInAndRollBackWhenPermissionMissing() throws Exception {
        setField(service, "session", null);
        var app = RuntimeEnvironment.getApplication();
        shadowOf(app).denyPermissions(Manifest.permission.ACCESS_FINE_LOCATION);
        shadowOf(app).setComponentNameAndServiceForBindService(
                new ComponentName(app, ConnectionService.class), service.onBind(new Intent()));
        var activity = Robolectric.buildActivity(MainActivity.class).setup();
        try {
            MainActivity main = activity.get();
            main.showSettings();
            if ("s111".equals(BuildConfig.FLAVOR)) {
                ArrayList<View> matches = new ArrayList<>();
                main.findViewById(android.R.id.content).findViewsWithText(matches, "仪表投射", View.FIND_VIEWS_WITH_TEXT);
                matches.get(0).performClick();
            }
            var toggle = main.screens.gpsToggle;
            assertFalse(toggle.isChecked());
            toggle.performClick();
            assertFalse(toggle.isChecked());
            assertFalse(main.getPreferences(0).getBoolean(CarGps.PREF_ENABLED, false));
            shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION);
            toggle.performClick();
            assertTrue(toggle.isChecked());
            assertTrue(main.getPreferences(0).getBoolean(CarGps.PREF_ENABLED, false));
        } finally {
            activity.pause().stop().destroy();
        }
    }
}
