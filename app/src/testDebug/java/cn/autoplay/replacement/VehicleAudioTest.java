package cn.autoplay.replacement;

import android.media.AudioTrack;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.*;
import static org.robolectric.util.ReflectionHelpers.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 19)
public class VehicleAudioTest {
    private final List<Integer> streams = new ArrayList<>();
    private final List<String> errors = new ArrayList<>();
    private int bytesWritten;
    private boolean breakNavigationWrite;

    private static byte[] packet(int decode, int type, int control) {
        ByteBuffer raw = ByteBuffer.allocate(12 + (control > 0 ? 1 : 3200)).order(ByteOrder.LITTLE_ENDIAN);
        raw.putInt(decode).putFloat(1f).putInt(type);
        if (control > 0) raw.put((byte) control);
        return raw.array();
    }

    private static AudioFrame pcm(int decode, int type) throws Exception {
        return AudioFrame.parse(packet(decode, type, 0));
    }

    private static void control(BoxProtocolSession session, int command) {
        callInstanceMethod(session, "handleAudioPacket", ClassParameter.from(byte[].class, packet(5, 1, command)));
    }

    @Test public void simultaneousMusicAndNavigationDoNotStealCallsOrSiri() throws Exception {
        BoxProtocolSession session = new BoxProtocolSession(null, 1920, 720, 30, null);
        try {
            setField(session, "protocolReady", true);
            setField(session, "phonePlugged", true);
            setField(session, "phoneType", 3);
            AudioFrame voice = pcm(5, 1), music = pcm(4, 1), prompt = pcm(5, 2);
            assertEquals(BoxVolume.MEDIA, session.playbackChannel(voice));
            control(session, 6);
            assertEquals(BoxVolume.MEDIA, session.playbackChannel(music));
            assertEquals(BoxVolume.NAVIGATION, session.playbackChannel(voice));
            control(session, 7);
            assertEquals(BoxVolume.MEDIA, session.playbackChannel(voice));
            control(session, 8);
            assertEquals(BoxVolume.SIRI, session.playbackChannel(voice));
            assertEquals(BoxVolume.NAVIGATION, session.playbackChannel(prompt));
            control(session, 14);
            assertEquals(BoxVolume.RING, session.playbackChannel(voice));
            control(session, 4);
            assertEquals(BoxVolume.CALL, session.playbackChannel(voice));
            assertEquals(BoxVolume.MEDIA, session.playbackChannel(music));
            assertEquals(BoxVolume.NAVIGATION, session.playbackChannel(prompt));
            control(session, 5);
            assertEquals(BoxVolume.MEDIA, session.playbackChannel(voice));
        } finally {
            session.close();
        }
    }

    private AudioPlayback player(boolean vehicle, int unsupported) {
        return new AudioPlayback(errors::add, vehicle, (stream, rate, mask, format, size, mode) -> {
            streams.add(stream);
            if (stream == unsupported) throw new IllegalArgumentException("Invalid stream type");
            // 模拟原车专有编号及 PCM 设备。Robolectric 的 KitKat 实现没有真实的写入端。
            return new AudioTrack(3, rate, mask, format, size, mode) {
                @Override public int write(byte[] data, int offset, int length) {
                    if (breakNavigationWrite && stream == 10 && offset > 0) return ERROR_INVALID_OPERATION;
                    int written = breakNavigationWrite && stream == 10 ? 320 : length;
                    bytesWritten += written;
                    return written;
                }
            };
        });
    }

    private void drain(AudioPlayback player) throws Exception {
        ExecutorService queue = getField(player, "audioExecutor");
        queue.submit(() -> {}).get(3, TimeUnit.SECONDS);
        assertTrue(errors.toString(), errors.isEmpty());
    }

    @Test public void routesByUsageAndDoesNotReuseSpeechTrackForPhone() throws Exception {
        try (AudioPlayback player = player(true, -1)) {
            AudioFrame voice = pcm(5, 1);
            player.submit(pcm(4, 1));
            player.submit(pcm(5, 2));
            player.submit(voice, BoxVolume.SIRI);
            player.submit(voice, BoxVolume.CALL);
            player.submit(voice, BoxVolume.CALL);
            player.submit(voice, BoxVolume.RING);
            player.stopNavigationPrompt();
            player.submit(pcm(5, 2));
            drain(player);
            assertEquals(Arrays.asList(3, 10, 9, 6, 3, 10), streams);
        }
    }

    @Test public void kitKatTtsRejectionFallsBackOnceWithoutDisablingOtherStreams() throws Exception {
        try (AudioPlayback player = player(true, 9)) {
            AudioFrame voice = pcm(5, 1);
            player.submit(voice, BoxVolume.SIRI);
            player.stopStream(5, 1);
            player.submit(voice, BoxVolume.SIRI);
            player.submit(voice, BoxVolume.CALL);
            player.submit(pcm(6, 2));
            drain(player);
            assertEquals(Arrays.asList(9, 3, 3, 6, 10), streams);
            assertTrue(player.routeSummary().contains("Siri=3（回退媒体）"));
        }
    }

    @Test public void stockAndroidNeverUsesOemStreamIds() throws Exception {
        try (AudioPlayback player = player(false, -1)) {
            player.submit(pcm(5, 1), BoxVolume.CALL);
            player.submit(pcm(5, 1), BoxVolume.SIRI);
            player.submit(pcm(5, 2));
            drain(player);
            assertEquals(Arrays.asList(3, 3), streams);
        }
    }

    @Test public void failedWriteFallsBackWithoutDuplicatingPartialFrame() throws Exception {
        breakNavigationWrite = true;
        try (AudioPlayback player = player(true, -1)) {
            player.submit(pcm(5, 2));
            drain(player);
            assertEquals(Arrays.asList(10, 3), streams);
            assertEquals(3200, bytesWritten);
        }
    }
}
