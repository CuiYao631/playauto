package cn.autoplay.replacement;

import android.media.AudioRecord;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;

import java.io.IOException;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 19, shadows = MicrophoneTest.FakeRecorder.class)
public class MicrophoneTest {
    @Implements(AudioRecord.class)
    public static class FakeRecorder {
        static boolean failStart;
        static int sessionId = 42;
        static boolean failRead;
        static final AtomicInteger releases = new AtomicInteger();

        @Implementation protected void __constructor__(int source, int rate, int mask, int format, int size) {}
        @Implementation protected static int getMinBufferSize(int rate, int mask, int format) { return 1024; }
        @Implementation protected int getAudioSessionId() { return sessionId; }
        @Implementation protected int getState() { return AudioRecord.STATE_INITIALIZED; }
        @Implementation protected int getRecordingState() { return AudioRecord.RECORDSTATE_RECORDING; }
        @Implementation protected void startRecording() {
            if (failStart) throw new IllegalStateException("busy");
        }
        @Implementation protected void stop() {}
        @Implementation protected void release() { releases.incrementAndGet(); }
        @Implementation protected int read(byte[] data, int offset, int length) {
            if (failRead) throw new IllegalStateException("disconnected");
            return length;
        }
    }

    @Test public void badRecorderAndBrokenTransportCanBeReopened() throws Exception {
        BlockingQueue<String> errors = new LinkedBlockingQueue<>();
        FakeRecorder.releases.set(0);
        try (AudioCapture mic = new AudioCapture(errors::add)) {
            FakeRecorder.failStart = true;
            assertThrows(IOException.class, () -> mic.start(5, (type, data) -> fail()));
            FakeRecorder.failStart = false;

            FakeRecorder.failRead = true;
            mic.start(5, (type, data) -> fail());
            checkError(errors, "disconnected");
            FakeRecorder.failRead = false;

            mic.start(5, (type, data) -> { throw new IllegalStateException("USB closed"); });
            checkError(errors, "USB closed");

            CountDownLatch received = new CountDownLatch(1);
            mic.start(5, (type, data) -> received.countDown());
            assertTrue(received.await(2, TimeUnit.SECONDS));
        }
        assertEquals(4, FakeRecorder.releases.get());
        assertTrue(errors.isEmpty());
    }

    private static void checkError(BlockingQueue<String> errors, String expected) throws Exception {
        String error = errors.poll(2, TimeUnit.SECONDS);
        assertNotNull("Missing microphone error: " + expected, error);
        assertTrue(error, error.contains(expected));
    }
}
