package cn.autoplay.replacement;

import android.content.ComponentName;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.SurfaceTexture;
import android.os.Looper;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.TextureView;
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

import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;
import static org.robolectric.util.ReflectionHelpers.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 19, qualifiers = "w1920dp-h720dp-land-mdpi")
public class ProjectionRecoveryTest {
    private final AtomicInteger requests = new AtomicInteger();
    private final AtomicInteger nowPlaying = new AtomicInteger();
    private final AtomicInteger phonePage = new AtomicInteger();
    private ServiceController<ConnectionService> service;
    private ActivityController<MainActivity> activity;
    private BoxProtocolSession session;
    private ConnectionService.Client client;
    private H264SurfaceRenderer video;
    private VideoFrameQueue queue;
    private SurfaceTexture texture;
    private Surface surface;
    private SurfaceHolder holder;
    private VideoFrame dependentFrame;

    @Before public void startProjection() throws Exception {
        service = Robolectric.buildService(ConnectionService.class).create();
        shadowOf(RuntimeEnvironment.getApplication()).setComponentNameAndServiceForBindService(
                new ComponentName(service.get(), ConnectionService.class), service.get().onBind(new Intent()));
        activity = Robolectric.buildActivity(MainActivity.class).setup();
        advance(1000);
        session = new BoxProtocolSession(new UsbTransport() {
            public String name() { return "test"; }
            public int bulkRead(byte[] b, int off, int n, int timeout) { return -1; }
            public int bulkWrite(byte[] b, int off, int n, int timeout) {
                if (off == ProtocolFrame.HEADER_SIZE && n == 4) {
                    ByteBuffer packet = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN);
                    if (packet.getInt(8) == 8 && packet.getInt(off) == 12) requests.incrementAndGet();
                    if (packet.getInt(8) == 8 && packet.getInt(off) == 403) nowPlaying.incrementAndGet();
                    if (packet.getInt(8) == 8 && packet.getInt(off) == 401) phonePage.incrementAndGet();
                }
                return n;
            }
            public void close() {}
        }, 1920, 720, 30, callInstanceMethod(service.get(), "createProtocolListener"));
        setField(session, "protocolReady", true);
        setField(session, "phonePlugged", true);
        setField(session, "phoneType", 3);
        setField(session, "phoneWorking", true);
        setField(service.get(), "session", session);
        service.get().phonePlugged = true;
        client = getField(activity.get(), "connectionClient");
        client.onConnectionState();
        video = getField(activity.get(), "videoRenderer");
        queue = getField(video, "frameQueue");
        texture = new SurfaceTexture(1);
        surface = new Surface(texture) {
            @Override public boolean isValid() { return true; }
        };
        holder = (SurfaceHolder) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{SurfaceHolder.class}, (proxy, method, args) -> surface);
        dependentFrame = VideoFrame.parse(ByteBuffer.allocate(VideoFrame.METADATA_SIZE + 6)
                .order(ByteOrder.LITTLE_ENDIAN).putInt(1920).putInt(720).putInt(0).putLong(0)
                .put(new byte[]{0, 0, 0, 1, 0x41, (byte) 0xf0}).array(), false);
        client.onVideoFrame(dependentFrame);
        ready();
        assertTrue(waiting());
        // 模拟解码器真正输出，而非仅向 Activity 投递压缩包。
        video.frameRendered(queue.generation());
        advance(0);
        assertFalse(waiting());
        assertEquals(1, countRequests());
        requests.set(0);
    }

    @After public void stopProjection() {
        if (activity != null) activity.pause().stop().destroy();
        if (service != null) service.destroy();
        if (session != null) session.close();
        if (surface != null) surface.release();
        if (texture != null) texture.release();
    }

    private static void advance(long ms) {
        shadowOf(Looper.getMainLooper()).idleFor(ms, TimeUnit.MILLISECONDS);
    }

    private void ready() {
        video.surfaceCreated(holder);
        video.surfaceChanged(holder, 0, 1920, 720);
    }

    private boolean waiting() {
        return getField(activity.get(), "waitingForProjectionFrame");
    }

    private int countRequests() throws Exception {
        ExecutorService sender = getField(session, "touchExecutor");
        sender.submit(() -> {}).get(2, TimeUnit.SECONDS);
        return requests.get();
    }

    private int countNowPlaying() throws Exception {
        ExecutorService sender = getField(session, "controlExecutor");
        sender.submit(() -> {}).get(2, TimeUnit.SECONDS);
        return nowPlaying.get();
    }

    private static Intent musicCard() {
        return new Intent(Intent.ACTION_MAIN).putExtra("s111ReturnToProjection", true)
                .putExtra("s111NowPlaying", true);
    }

    private static Intent phoneCard() {
        return new Intent(Intent.ACTION_MAIN).putExtra("s111ReturnToProjection", true)
                .putExtra("s111OpenPhone", true);
    }

    @Test public void phoneCardLeavesSettingsWithoutDialingOrReplayingOnResume() throws Exception {
        activity.get().showSettings();
        activity.pause().newIntent(phoneCard()).resume();
        assertFalse(activity.get().settingsVisible);
        assertTrue(client.isShowingProjection());
        assertEquals(0, countNowPlaying());
        assertEquals(1, phonePage.get());
        activity.pause().resume();
        activity.recreate();
        advance(100);
        activity.pause().newIntent(phoneCard().addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY)).resume();
        setField(session, "phoneType", 5);
        activity.pause().newIntent(phoneCard()).resume();
        setField(session, "phoneType", 3);
        setField(session, "phonePlugged", false);
        activity.pause().newIntent(phoneCard()).resume();
        setField(session, "phonePlugged", true);
        activity.pause().resume();
        assertEquals(0, countNowPlaying());
        assertEquals(1, phonePage.get());
    }

    private void focus(int code) {
        byte[] data = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(code).array();
        callInstanceMethod(session, "handleCarPlayStatus", ClassParameter.from(byte[].class, data));
        advance(0);
    }

    @Test public void focusRestoresBackgroundOnceAndDoesNotInterruptSettingsOrHostPage() throws Exception {
        activity.pause();
        var app = shadowOf(RuntimeEnvironment.getApplication());
        while (app.getNextStartedActivity() != null) { }
        focus(500);
        Intent intent = app.getNextStartedActivity();
        assertNotNull(intent);
        assertTrue(intent.getBooleanExtra("boxVideoFocus", false));
        focus(500);
        assertNull(app.getNextStartedActivity());
        activity.newIntent(intent).resume();
        assertTrue(client.isShowingProjection());
        client.onHostUiRequested();
        focus(501);
        focus(500);
        assertFalse(client.isShowingProjection());
        activity.get().showSettings();
        focus(501);
        focus(500);
        assertTrue(activity.get().settingsVisible);
        assertSame(session, service.get().getSession());
        assertEquals(0, countNowPlaying());
        assertEquals(0, phonePage.get());
    }

    @Test public void releasingFocusLeavesOnlyVisibleProjectionAndKeepsSession() {
        setField(session, "phoneType", 5);
        focus(501);
        assertTrue(client.isShowingProjection());
        setField(session, "phoneType", 3);
        focus(501);
        assertFalse(client.isShowingProjection());
        client.onVideoFrame(dependentFrame);
        assertFalse(client.isShowingProjection());
        assertTrue(session.carPlayConnected());
        assertSame(session, service.get().getSession());
    }

    @Test public void musicCardLeavesSettingsAndOpensNowPlayingOnlyOnce() throws Exception {
        activity.get().showSettings();
        activity.pause().stop().restart().start().newIntent(musicCard()).resume().visible();
        assertFalse(activity.get().settingsVisible);
        assertTrue(waiting());
        assertEquals(1, countNowPlaying());
        activity.pause().resume();
        activity.recreate();
        advance(100);
        assertEquals(1, countNowPlaying());
    }

    @Test public void musicCardWaitsForExistingServiceOnActivityCreation() throws Exception {
        activity.pause().stop().destroy();
        activity = Robolectric.buildActivity(MainActivity.class, musicCard()).setup();
        advance(100);
        assertSame(session, activity.get().protocolSession);
        assertEquals(1, countNowPlaying());
    }

    @Test public void launchHistoryAndNonCarPlayConnectionsDoNotSendNowPlaying() throws Exception {
        activity.pause().newIntent(musicCard().addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY)).resume();
        setField(session, "phoneType", 5);
        activity.pause().newIntent(musicCard()).resume();
        setField(session, "phoneType", 3);
        setField(session, "phonePlugged", false);
        service.get().phonePlugged = false;
        client.onConnectionState();
        activity.pause().newIntent(musicCard()).resume();
        setField(session, "phonePlugged", true);
        service.get().phonePlugged = true;
        client.onConnectionState();
        activity.pause().resume();
        assertEquals(0, countNowPlaying());
    }

    private ProjectionPreview withTextureFrame() {
        TextureView output = new TextureView(activity.get()) {
            @Override public boolean isAvailable() { return true; }
            @Override public Bitmap getBitmap(int w, int h) {
                Bitmap frame = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
                frame.eraseColor(Color.BLUE);
                return frame;
            }
        };
        output.layout(0, 0, 1920, 720);
        setField(video, "textureView", output);
        return getField(activity.get(), "projectionPreview");
    }

    @Test public void previewCoversRecreatedVideoUntilCurrentOutputAndBlocksTouches() {
        ProjectionPreview preview = withTextureFrame();
        long old = queue.generation();
        activity.pause().stop();
        video.surfaceDestroyed(holder);
        activity.restart().start().resume().visible();
        ready();
        ViewGroup root = (ViewGroup) video.getParent();
        assertSame(root, preview.getParent());
        assertTrue(root.indexOfChild(preview) > root.indexOfChild(video));
        assertTrue(preview.isClickable());
        client.onVideoFrame(dependentFrame);
        video.frameRendered(old);
        advance(100);
        assertTrue(waiting());
        assertNotNull(preview.getDrawable());
        assertEquals(View.VISIBLE, preview.getVisibility());
        if ("s111".equals(BuildConfig.FLAVOR)) {
            View mask = getField(activity.get(), "connectionMask");
            assertEquals(View.GONE, mask.getVisibility());
        }
        video.frameRendered(queue.generation());
        advance(100);
        assertFalse(waiting());
        assertEquals(View.GONE, preview.getVisibility());
        assertNull(preview.getDrawable());
    }

    @Test public void coldConnectionMaskWaitsForDecodedFrameAndResetsOnDisconnect() {
        org.junit.Assume.assumeTrue("s111".equals(BuildConfig.FLAVOR));
        MainActivity main = activity.get();
        View mask = getField(main, "connectionMask");
        service.get().phonePlugged = false;
        client.onConnectionState();
        video.surfaceDestroyed(holder);
        advance(300);
        assertEquals(View.GONE, mask.getVisibility());
        service.get().bluetoothLinked = true;
        client.onConnectionState();
        advance(300);
        assertEquals(View.GONE, mask.getVisibility());
        setField(session, "phoneWorking", false);
        service.get().phonePlugged = true;
        client.onConnectionState();
        advance(300);
        assertTrue(mask.isShown());
        assertEquals("正在连接手机", mask.getContentDescription());
        assertEquals(1f, mask.getAlpha(), 0f);
        // A format switch recreates the window surface on older Android, even
        // if the mask view itself never changes its visibility.
        assertEquals(PixelFormat.TRANSLUCENT, main.getWindow().getAttributes().format);
        service.get().bluetoothLinked = false;
        client.onConnectionState();
        client.onVideoFrame(dependentFrame);
        ready();
        assertEquals(PixelFormat.TRANSLUCENT, main.getWindow().getAttributes().format);
        assertTrue(mask.isShown());
        assertEquals(1f, mask.getAlpha(), 0f);
        advance(300);
        assertTrue(waiting());
        assertTrue(mask.isShown());
        assertEquals("正在进入 CarPlay", mask.getContentDescription());
        assertEquals(main.getWindow().getDecorView().getWidth(), mask.getWidth());
        mask.performClick();
        advance(300);
        assertTrue(mask.isShown());
        video.frameRendered(queue.generation());
        advance(300);
        assertFalse(waiting());
        assertEquals(View.GONE, mask.getVisibility());
        assertTrue(client.isShowingProjection());
        client.onHostUiRequested();
        assertTrue(main.stagePicture.isShown());
        assertEquals(View.GONE, mask.getVisibility());
    }

    @Test public void previewNeverShowsThroughSettingsAndCannotCrossDisconnect() {
        ProjectionPreview preview = withTextureFrame();
        activity.get().showSettings();
        assertEquals(View.GONE, preview.getVisibility());
        assertNotNull(preview.getDrawable());
        activity.get().showMain();
        assertEquals(View.VISIBLE, preview.getVisibility());
        service.get().phonePlugged = false;
        client.onConnectionState();
        assertNull(preview.getDrawable());
        service.get().phonePlugged = true;
        client.onConnectionState();
        client.onVideoFrame(dependentFrame);
        assertEquals(View.GONE, preview.getVisibility());
    }

    @Test public void repeatedPauseDuringRecoveryKeepsFrameButTimeoutDiscardsIt() {
        ProjectionPreview preview = withTextureFrame();
        activity.pause().resume();
        Object still = preview.getDrawable();
        assertNotNull(still);
        activity.pause().resume();
        advance(100);
        assertSame(still, preview.getDrawable());
        advance(10500);
        assertNull(preview.getDrawable());
        assertNull(video.getParent());
    }

    @Test public void anotherPauseBeforeNextVsyncSupersedesOldReveal() {
        ProjectionPreview preview = withTextureFrame();
        activity.pause().resume();
        video.frameRendered(queue.generation());
        advance(0);
        assertFalse(waiting());
        activity.pause().resume();
        advance(100);
        assertTrue(waiting());
        assertEquals(View.VISIBLE, preview.getVisibility());
        video.frameRendered(queue.generation());
        advance(100);
        assertEquals(View.GONE, preview.getVisibility());
    }

    @Test public void softwarePreviewUsesI420PlanesAndCorrectOrientation() {
        // 上排左红右黑，下排左白右蓝。U 和 V 是两个独立的半分辨率平面。
        byte[] pixels = {81,81,16,16, 81,81,16,16, (byte)235,(byte)235,41,41, (byte)235,(byte)235,41,41,
                90,(byte)128,(byte)128,(byte)240, (byte)240,(byte)128,(byte)128,110};
        Bitmap image = ProjectionPreview.fromI420(pixels, 4, 4);
        assertTrue(Color.red(image.getPixel(0,0)) > 245);
        assertTrue(Color.blue(image.getPixel(0,0)) < 10);
        assertEquals(Color.BLACK, image.getPixel(3,0));
        assertEquals(Color.WHITE, image.getPixel(0,3));
        assertTrue(Color.blue(image.getPixel(3,3)) > 245);
        assertTrue(Color.red(image.getPixel(3,3)) < 10);
    }

    @Test public void ordinaryReturnWaitsForSurfaceAndRetriesEvenWhenStreamIsQuiet() throws Exception {
        activity.pause().stop();
        video.surfaceDestroyed(holder);
        advance(1000);
        activity.restart().start().resume().visible();
        advance(500);
        assertTrue(waiting());
        assertEquals(0, countRequests());
        ready();
        assertEquals(1, countRequests());
        advance(400);
        assertEquals(2, countRequests());
        client.onVideoFrame(dependentFrame);
        assertTrue(waiting());
        advance(400);
        assertEquals(3, countRequests());
        video.frameRendered(queue.generation());
        advance(11000);
        assertFalse(waiting());
        assertNotNull(video.getParent());
        assertEquals(3, countRequests());
        assertTrue(service.get().usbDiagnostics().contains("关键帧请求 3 次"));
    }

    @Test public void cardReturnRejectsLateOutputAndCancelsRetriesOnPause() throws Exception {
        activity.pause().stop();
        activity.restart().start().newIntent(new Intent().putExtra("s111ReturnToProjection", true))
                .resume().visible();
        assertTrue(waiting());
        assertEquals(0, countNowPlaying());
        long previous = queue.generation();
        video.frameRendered(previous);
        video.surfaceDestroyed(holder);
        ready();
        advance(0);
        assertTrue(waiting());
        assertNotEquals(previous, queue.generation());
        assertEquals(2, countRequests());
        activity.pause();
        advance(11000);
        assertFalse(waiting());
        assertEquals(2, countRequests());
        activity.resume();
        assertTrue(waiting());
        video.frameRendered(queue.generation());
        advance(0);
        assertFalse(waiting());
    }

    @Test public void logoReturnCannotCancelTimeoutWithDependentPackets() throws Exception {
        client.onHostUiRequested();
        video.surfaceDestroyed(holder);
        assertTrue(activity.get().stagePicture.performClick());
        ready();
        for (int i = 0; i < 9; i++) {
            client.onVideoFrame(dependentFrame);
            advance(1000);
            assertTrue(waiting());
        }
        assertEquals(7, countRequests());
        advance(1100);
        assertFalse(waiting());
        assertNull(video.getParent());
        assertTrue(service.get().phonePlugged);
        assertSame(session, service.get().getSession());
        assertTrue(service.get().usbDiagnostics().contains("恢复投屏超时"));
    }

    @Test public void settingsAndDisconnectCancelPendingRecovery() throws Exception {
        activity.pause().resume();
        assertTrue(waiting());
        activity.get().showSettings();
        int before = countRequests();
        advance(11000);
        assertEquals(before, countRequests());
        assertFalse(waiting());
        activity.get().showMain();
        assertTrue(waiting());
        service.get().phonePlugged = false;
        client.onConnectionState();
        before = countRequests();
        advance(11000);
        assertEquals(before, countRequests());
        assertFalse(waiting());
        assertNull(video.getParent());
    }

    @Test public void recreatedActivityReturnsToLiveSessionWithoutWaitingForInput() throws Exception {
        activity.recreate();
        advance(100);
        assertTrue(waiting());
        assertSame(session, activity.get().protocolSession);
        video = getField(activity.get(), "videoRenderer");
        queue = getField(video, "frameQueue");
        ready();
        assertEquals(1, countRequests());
        video.frameRendered(queue.generation());
        advance(1000);
        assertFalse(waiting());
        assertEquals(1, countRequests());
    }
}
