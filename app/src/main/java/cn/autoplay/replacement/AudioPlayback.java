package cn.autoplay.replacement;

import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;

import java.io.IOException;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

public final class AudioPlayback implements AutoCloseable {
    public interface Listener {
        void onAudioError(String error);
    }

    private static final class Output {
        final AudioTrack track;
        final BoxVolume channel;

        Output(AudioTrack track, BoxVolume channel) {
            this.track = track;
            this.channel = channel;
        }
    }

    interface TrackFactory {
        AudioTrack create(int stream, int rate, int mask, int format, int buffer, int mode);
    }

    private final Map<Integer, Output> tracks = new HashMap<>();
    private final boolean vehicle;
    private final TrackFactory factory;
    // 仅在播放队列访问。原厂 4.4.3 有 STREAM_TTS 常量，但有的 AudioTrack 不接受 9。
    private final EnumSet<BoxVolume> fallback = EnumSet.noneOf(BoxVolume.class);
    private final EnumMap<BoxVolume, Integer> opened = new EnumMap<>(BoxVolume.class);
    private volatile String routeSummary = "";
    private final Listener listener;
    private volatile float outputGain = 1.0f;
    private volatile float navigationMediaGain = 1.0f;
    private final ThreadPoolExecutor audioExecutor = new ThreadPoolExecutor(
            1, 1, 0L, TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(12),
            runnable -> {
                Thread thread = new Thread(runnable, "autoplay-audio-playback");
                thread.setDaemon(true);
                return thread;
            },
            new ThreadPoolExecutor.DiscardOldestPolicy());
    private volatile boolean closed;

    public AudioPlayback(Listener listener) {
        this(listener, S111Volumes.SUPPORTED, AudioTrack::new);
    }

    AudioPlayback(Listener listener, boolean vehicle, TrackFactory factory) {
        this.listener = listener;
        this.vehicle = vehicle;
        this.factory = factory;
    }

    public void submit(AudioFrame frame) {
        submit(frame, frame != null && frame.getAudioType() == 2 ? BoxVolume.NAVIGATION : BoxVolume.MEDIA);
    }

    void submit(AudioFrame frame, BoxVolume channel) {
        if (closed || frame == null) {
            return;
        }
        // 普通 Android 上 6 是蓝牙 SCO，10 的含义也不同，继续使用原有媒体通道。
        BoxVolume route = vehicle ? channel
                : frame.getAudioType() == 2 ? BoxVolume.NAVIGATION : BoxVolume.MEDIA;
        try {
            audioExecutor.execute(() -> play(frame, route));
        } catch (java.util.concurrent.RejectedExecutionException ignored) {
        }
    }

    public void setOutputGain(float gain) {
        outputGain = Math.max(0.0f, Math.min(gain, 1.0f));
        if (closed) {
            return;
        }
        try {
            audioExecutor.execute(() -> {
                updateTrackVolumes();
            });
        } catch (java.util.concurrent.RejectedExecutionException ignored) {
        }
    }

    public void setNavigationMediaGain(float gain) {
        if (Float.isNaN(gain) || Float.isInfinite(gain) || gain < 0 || gain > 1) {
            throw new IllegalArgumentException("Navigation media gain must be between 0 and 1");
        }
        navigationMediaGain = gain;
        if (!closed) {
            try {
                audioExecutor.execute(this::updateTrackVolumes);
            } catch (java.util.concurrent.RejectedExecutionException exception) {
                if (listener != null) {
                    listener.onAudioError("无法更新导航混音：" + exception.getMessage());
                }
            }
        }
    }

    private void updateTrackVolumes() {
        boolean alternateActive = false;
        for (Output output : tracks.values()) {
            if (output.channel == BoxVolume.NAVIGATION) {
                alternateActive = true;
                break;
            }
        }
        for (Output output : tracks.values()) {
            boolean duck = alternateActive && output.channel == BoxVolume.MEDIA;
            setVolume(output.track, outputGain * (duck ? navigationMediaGain : 1f));
        }
    }

    public void stopStream(int decodeType, int audioType) {
        if (closed) {
            return;
        }
        int key = (decodeType << 16) | (audioType & 0xFFFF);
        try {
            audioExecutor.execute(() -> releaseTrack(key));
        } catch (java.util.concurrent.RejectedExecutionException ignored) {
        }
    }

    void stopNavigationPrompt() {
        if (closed || !vehicle) return;
        audioExecutor.execute(() -> {
            for (Integer key : tracks.keySet().toArray(new Integer[0])) {
                if (tracks.get(key).channel == BoxVolume.NAVIGATION) releaseTrack(key);
            }
        });
    }

    void stopAll() {
        if (!closed) audioExecutor.execute(this::releaseAll);
    }

    private void releaseAll() {
        for (Integer key : tracks.keySet().toArray(new Integer[0])) releaseTrack(key);
    }

    private int streamFor(BoxVolume channel) {
        if (!vehicle || channel.vehicleStream < 0 || fallback.contains(channel)) return AudioManager.STREAM_MUSIC;
        return channel.vehicleStream;
    }

    String routeSummary() { return routeSummary; }

    private void noteRoute(BoxVolume channel, int stream) {
        if (!vehicle || Integer.valueOf(stream).equals(opened.put(channel, stream))) return;
        StringBuilder text = new StringBuilder("\n原车播放通道（最近使用）");
        for (Map.Entry<BoxVolume, Integer> entry : opened.entrySet()) {
            text.append("  ").append(entry.getKey().label).append('=').append(entry.getValue());
            if (fallback.contains(entry.getKey())) text.append("（回退媒体）");
        }
        routeSummary = text.toString();
        android.util.Log.i("AutoPlayAudio", routeSummary);
    }

    private AudioTrack openTrack(int key, AudioFrame frame, BoxVolume channel, int stream) throws IOException {
        int mask = frame.getChannelCount() == 1 ? AudioFormat.CHANNEL_OUT_MONO : AudioFormat.CHANNEL_OUT_STEREO;
        int format = AudioFormat.ENCODING_PCM_16BIT;
        int minimum = AudioTrack.getMinBufferSize(frame.getSampleRate(), mask, format);
        if (minimum <= 0) throw new IOException("Unsupported PCM audio format: " + frame.getSampleRate()
                + "Hz/" + frame.getChannelCount() + "ch");
        int size = Math.max(minimum * 2, frame.getPcmData().length * 2);
        AudioTrack track = factory.create(stream, frame.getSampleRate(), mask, format, size, AudioTrack.MODE_STREAM);
        tracks.put(key, new Output(track, channel));
        if (track.getState() != AudioTrack.STATE_INITIALIZED) {
            throw new IOException("Android AudioTrack initialization failed");
        }
        updateTrackVolumes();
        track.play();
        noteRoute(channel, stream);
        return track;
    }

    private void play(AudioFrame frame, BoxVolume channel) {
        int key = (frame.getDecodeType() << 16) | (frame.getAudioType() & 0xFFFF);
        byte[] data = frame.getPcmData();
        int offset = 0;
        while (offset < data.length && !closed) {
            int stream = streamFor(channel);
            try {
                Output output = tracks.get(key);
                // Siri 和电话可能共用同一对 decodeType / audioType，切换时必须重建音轨。
                if (output != null && (output.channel != channel
                        || output.track.getState() != AudioTrack.STATE_INITIALIZED)) {
                    releaseTrack(key);
                    output = null;
                }
                AudioTrack track = output == null ? openTrack(key, frame, channel, stream) : output.track;
                int written = track.write(data, offset, data.length - offset);
                if (written <= 0) throw new IOException("AudioTrack write failed: " + written);
                offset += written;
            } catch (IOException | RuntimeException | LinkageError failure) {
                releaseTrack(key);
                if (stream != AudioManager.STREAM_MUSIC) {
                    // 保留尚未播放的 PCM，避免每一帧重复尝试不支持的通道。
                    fallback.add(channel);
                    android.util.Log.w("AutoPlayAudio", channel.label + "通道 " + stream + " 不可用，回退媒体", failure);
                    continue;
                }
                if (listener != null) listener.onAudioError(failure.getMessage());
                return;
            }
        }
    }

    private void releaseTrack(int key) {
        Output output = tracks.remove(key);
        if (output != null) {
            AudioTrack track = output.track;
            try {
                track.pause();
                track.flush();
            } catch (RuntimeException | LinkageError failure) {
                android.util.Log.w("AutoPlayAudio", "停止音轨失败", failure);
            }
            try {
                track.release();
            } catch (RuntimeException | LinkageError failure) {
                android.util.Log.w("AutoPlayAudio", "释放音轨失败", failure);
            }
            updateTrackVolumes();
        }
    }

    private static void setVolume(AudioTrack track, float gain) {
        try {
            if (android.os.Build.VERSION.SDK_INT >= 21) track.setVolume(gain);
            else track.setStereoVolume(gain, gain);
        } catch (RuntimeException failure) {
            android.util.Log.w("AutoPlayAudio", "音轨暂时无法调整音量", failure);
        }
    }

    @Override
    public synchronized void close() {
        if (closed) {
            return;
        }
        closed = true;
        audioExecutor.execute(this::releaseAll);
        audioExecutor.shutdown();
    }
}
