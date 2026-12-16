package cn.autoplay.replacement;

import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbManager;
import android.os.Parcelable;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.SeekBar;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.util.ReflectionHelpers;

import static org.junit.Assert.*;
import static org.robolectric.util.ReflectionHelpers.ClassParameter.from;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 19, qualifiers = "w1920dp-h720dp-land-mdpi")
public class KitKatStabilityTest {
    private static final boolean S111 = "s111".equals(BuildConfig.FLAVOR);

    @Test public void unavailableUsbServiceDoesNotPreventStartup() {
        assertTrue(UsbConnection.devices(null).isEmpty());
        assertFalse(UsbConnection.hasPermission(null, null));
        assertFalse(ConnectionService.isTarget(null));
    }

    @Test public void unplugAndLatePermissionDoNotReviveOldConnection() {
        var controller = Robolectric.buildService(ConnectionService.class).create();
        ConnectionService service = controller.get();
        try {
            BroadcastReceiver usb = ReflectionHelpers.getField(service, "usbReceiver");
            String action = ReflectionHelpers.getStaticField(ConnectionService.class, "USB_PERMISSION");
            String status = service.boxStatus;
            usb.onReceive(service, new Intent(action).putExtra(UsbManager.EXTRA_DEVICE, "invalid"));
            usb.onReceive(service, new Intent(UsbManager.ACTION_USB_DEVICE_DETACHED));
            assertEquals(status, service.boxStatus);

            UsbDevice device = ReflectionHelpers.callConstructor(UsbDevice.class,
                    from(String.class, "/dev/bus/usb/001/008"),
                    from(int.class, 0x1314), from(int.class, 0x1520),
                    from(int.class, 0), from(int.class, 0), from(int.class, 0),
                    from(Parcelable[].class, new Parcelable[0]));
            ReflectionHelpers.setField(service, "deviceName", device.getDeviceName());
            ReflectionHelpers.setField(service, "connection", new UsbTransport() {
                public String name() { return "mock"; }
                public int bulkRead(byte[] b, int off, int n, int timeout) { return -1; }
                public int bulkWrite(byte[] b, int off, int n, int timeout) { return -1; }
                public void close() { throw new IllegalStateException("device already gone"); }
            });
            service.phonePlugged = true;
            usb.onReceive(service, new Intent(UsbManager.ACTION_USB_DEVICE_DETACHED)
                    .putExtra(UsbManager.EXTRA_DEVICE, device));
            assertNull(ReflectionHelpers.getField(service, "connection"));
            assertFalse(service.phonePlugged);
            String disconnected = service.boxStatus;
            usb.onReceive(service, new Intent(action).putExtra(UsbManager.EXTRA_PERMISSION_GRANTED, true)
                    .putExtra(UsbManager.EXTRA_DEVICE, device));
            assertNull(service.getSession());
            assertEquals(disconnected, service.boxStatus);
        } finally {
            controller.destroy();
        }
    }

    @Test public void cleanupDoesNotResetHandshakeRetryBudget() {
        var controller = Robolectric.buildService(ConnectionService.class).create();
        ConnectionService service = controller.get();
        try {
            for (int i = 0; i < 12; i++) {
                ReflectionHelpers.callInstanceMethod(service, "closeConnection");
                ReflectionHelpers.callInstanceMethod(service, "scheduleReconnect");
            }
            assertEquals(10, (int) ReflectionHelpers.getField(service, "reconnectAttempt"));
            ReflectionHelpers.callInstanceMethod(service, "cancelReconnect");
            assertEquals(0, (int) ReflectionHelpers.getField(service, "reconnectAttempt"));
        } finally {
            controller.destroy();
        }
    }

    @Test public void settingsAndDelayedUpdatesAfterExit() {
        var service = Robolectric.buildService(ConnectionService.class).create();
        var app = RuntimeEnvironment.getApplication();
        Shadows.shadowOf(app).setComponentNameAndServiceForBindService(
                new ComponentName(app, ConnectionService.class), service.get().onBind(new Intent()));
        try {
            var controller = Robolectric.buildActivity(MainActivity.class).setup();
            MainActivity activity = controller.get();
            SettingsScreens screens = ReflectionHelpers.getField(activity, "screens");
            for (int i = 0; i < 4; i++) {
                activity.showSettings();
                assertNotNull(ReflectionHelpers.getField(screens, "list"));
                activity.showMain();
                assertNull(ReflectionHelpers.getField(screens, "list"));
                assertNull(ReflectionHelpers.getField(screens, "refreshChecks"));
                screens.refreshEnvironmentCheck();
                screens.updateBoxFirmwareInfo();
            }
            activity.finish();
            controller.pause().stop().destroy();
            ReflectionHelpers.callInstanceMethod(activity, "showUpdateDialog",
                    from(UpdateChecker.UpdateInfo.class, null));
            ReflectionHelpers.callInstanceMethod(activity, "showBoxFirmwareDialog",
                    from(BoxFirmwareChecker.Info.class, null), from(String.class, ""));
        } finally {
            service.destroy();
        }
    }

    @Test public void firstFrameInSettingsWaitsForReturnAndDisconnectCancelsReturn() throws Exception {
        var service = Robolectric.buildService(ConnectionService.class).create();
        var app = RuntimeEnvironment.getApplication();
        Shadows.shadowOf(app).setComponentNameAndServiceForBindService(
                new ComponentName(app, ConnectionService.class), service.get().onBind(new Intent()));
        var controller = Robolectric.buildActivity(MainActivity.class).setup();
        try {
            MainActivity activity = controller.get();
            var client = ReflectionHelpers.<ConnectionService.Client>getField(activity, "connectionClient");
            View root = ReflectionHelpers.getField(activity, "rootPage");
            View video = ReflectionHelpers.getField(activity, "videoRenderer");
            VideoFrameQueue queue = ReflectionHelpers.getField(video, "frameQueue");
            activity.showSettings();
            service.get().phonePlugged = true;
            client.onConnectionState();
            client.onVideoFrame(testFrame());
            assertNull(video.getParent());
            assertNull(queue.poll());
            assertNull(root.getParent());
            assertEquals(S111, showsWallpaper(activity));
            activity.onBackPressed();
            assertSame(root, video.getParent());
            assertFalse(showsWallpaper(activity));
            assertEquals(1f, root.getAlpha(), 0f);
            assertEquals(Color.BLACK, ((ColorDrawable) root.getBackground()).getColor());
            assertTrue((boolean) ReflectionHelpers.getField(activity, "waitingForProjectionFrame"));

            for (int i = 0; i < 3; i++) {
                activity.showSettings();
                assertNull(video.getParent());
                assertEquals(S111, showsWallpaper(activity));
                assertFalse((boolean) ReflectionHelpers.getField(activity, "waitingForProjectionFrame"));
                client.onVideoFrame(testFrame());
                assertNull(queue.poll());
                activity.showMain();
                assertSame(root, video.getParent());
                assertFalse(showsWallpaper(activity));
            }
            activity.showSettings();
            service.get().phonePlugged = false;
            client.onConnectionState();
            client.onVideoFrame(testFrame());
            activity.onBackPressed();
            assertNull(video.getParent());
            assertEquals(S111, showsWallpaper(activity));
            assertEquals(S111 ? Color.TRANSPARENT : Color.BLACK, ((ColorDrawable) root.getBackground()).getColor());
        } finally {
            controller.pause().stop().destroy();
            service.destroy();
        }
    }

    @Test public void returningToHostHomeNeverShowsOldVideoBehindWallpaper() throws Exception {
        var controller = Robolectric.buildActivity(MainActivity.class).setup();
        try {
            MainActivity activity = controller.get();
            ReflectionHelpers.setField(activity, "phonePlugged", true);
            var client = ReflectionHelpers.<ConnectionService.Client>getField(activity, "connectionClient");
            View root = ReflectionHelpers.getField(activity, "rootPage");
            View video = ReflectionHelpers.getField(activity, "videoRenderer");
            VideoFrameQueue queue = ReflectionHelpers.getField(video, "frameQueue");
            client.onVideoFrame(testFrame());
            assertSame(root, video.getParent());
            client.onHostUiRequested();
            assertNull(video.getParent());
            activity.showSettings();
            client.onVideoFrame(testFrame());
            activity.showMain();
            client.onVideoFrame(testFrame());
            assertNull(queue.poll());
            assertNull(video.getParent());
            assertEquals(S111, showsWallpaper(activity));
            assertEquals(S111 ? Color.TRANSPARENT : Color.BLACK, ((ColorDrawable) root.getBackground()).getColor());
            View artwork = ReflectionHelpers.getField(activity, "stagePicture");
            assertTrue(artwork.performClick());
            assertSame(root, video.getParent());
            assertFalse(showsWallpaper(activity));
            assertEquals(Color.BLACK, ((ColorDrawable) root.getBackground()).getColor());
            assertEquals(1f, root.getAlpha(), 0f);

            Runnable timeout = ReflectionHelpers.getField(activity, "projectionFrameTimeout");
            timeout.run();
            client.onVideoFrame(testFrame());
            assertEquals(S111, showsWallpaper(activity));
            assertNull(video.getParent());
            assertNull(queue.poll());
            assertEquals(S111 ? Color.TRANSPARENT : Color.BLACK, ((ColorDrawable) root.getBackground()).getColor());
        } finally {
            controller.pause().stop().destroy();
        }
    }

    private static boolean showsWallpaper(MainActivity activity) {
        return (activity.getWindow().getAttributes().flags
                & WindowManager.LayoutParams.FLAG_SHOW_WALLPAPER) != 0;
    }

    private static VideoFrame testFrame() throws java.io.IOException {
        byte[] payload = ByteBuffer.allocate(VideoFrame.METADATA_SIZE + 5)
                .order(ByteOrder.LITTLE_ENDIAN).putInt(1920).putInt(720)
                .putInt(0).putLong(0).put(new byte[]{0, 0, 0, 1, 9}).array();
        return VideoFrame.parse(payload, false);
    }

    @Test public void audioSliderCentersThumbAndAcceptsTapsAtBothEnds() {
        var controller = Robolectric.buildActivity(MainActivity.class).setup();
        try {
            MainActivity activity = controller.get();
            activity.showMore();
            ArrayList<View> matches = new ArrayList<>();
            activity.findViewById(android.R.id.content).findViewsWithText(
                    matches, "媒体播放增益", View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION);
            assertEquals(1, matches.size());
            SeekBar bar = (SeekBar) matches.get(0);
            bar.measure(View.MeasureSpec.makeMeasureSpec(540, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
            bar.layout(0, 0, bar.getMeasuredWidth(), bar.getMeasuredHeight());
            if (S111) {
                assertEquals(bar.getProgressDrawable().getBounds().centerY(),
                        bar.getThumb().getBounds().centerY());
            }
            for (int percent : new int[]{0, 50, 100}) {
                float x = 1 + (bar.getWidth() - 2) * percent / 100f;
                for (int action : new int[]{MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP}) {
                    MotionEvent event = MotionEvent.obtain(0, 0, action, x, bar.getHeight() / 2f, 0);
                    bar.onTouchEvent(event);
                    event.recycle();
                }
                assertEquals(percent, bar.getProgress());
                assertEquals(percent, activity.getPreferences(0).getInt("audio_output_gain", -1));
            }
        } finally {
            controller.pause().stop().destroy();
        }
    }

    @Test public void deniedServiceBindingLeavesSettingsUsable() {
        Shadows.shadowOf(RuntimeEnvironment.getApplication())
                .setThrowInBindService(new SecurityException("denied"));
        openSettingsWithoutService();
    }

    @Test public void missingBinderLeavesSettingsUsable() {
        openSettingsWithoutService();
    }

    private void openSettingsWithoutService() {
        var controller = Robolectric.buildActivity(MainActivity.class).setup();
        controller.get().showSettings();
        controller.get().showMain();
        controller.pause().stop().destroy();
    }

    @Test public void outOfRangeSavedVolumeDoesNotAbortServiceCreation() {
        RuntimeEnvironment.getApplication().getSharedPreferences("MainActivity", 0)
                .edit().putInt("navigation_media_gain", 999).commit();
        Robolectric.buildService(ConnectionService.class).create().destroy();
    }
}
