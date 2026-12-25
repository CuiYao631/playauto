package cn.autoplay.replacement;

import android.content.ComponentName;
import android.content.Intent;
import android.graphics.SurfaceTexture;
import android.os.Looper;
import android.view.Surface;
import android.view.SurfaceHolder;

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
                }
                return n;
            }
            public void close() {}
        }, 1920, 720, 30, null);
        setField(session, "protocolReady", true);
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
