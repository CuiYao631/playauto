package cn.autoplay.replacement;

import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.util.Log;

import java.io.IOException;

public final class AudioCapture implements AutoCloseable {
    public interface FrameSink {
        void onPcmFrame(int decodeType, byte[] pcmData) throws IOException;
    }

    public interface Listener {
        void onCaptureError(String error);
    }

    private final Listener listener;
    final MicrophoneEffects effects = new MicrophoneEffects();
    private final Object recorderLock = new Object();
    private volatile AudioRecord recorder;
    private volatile float gain = 1.0f;
    private Thread captureThread;

    public AudioCapture(Listener listener) {
        this.listener = listener;
    }

    synchronized boolean ownsReader(Thread reader) {
        return captureThread == reader;
    }

    public void setGainDb(int decibels) {
        gain = (float) Math.pow(10.0, decibels / 20.0);
    }

    private void applyGain(byte[] buffer, int count) {
        float factor = gain;
        if (factor == 1.0f) {
            return;
        }
        for (int i = 0; i + 1 < count; i += 2) {
            int sample = (short) ((buffer[i] & 0xFF) | (buffer[i + 1] << 8));
            int amplified = Math.max(Short.MIN_VALUE, Math.min(Short.MAX_VALUE, Math.round(sample * factor)));
            buffer[i] = (byte) amplified;
            buffer[i + 1] = (byte) (amplified >> 8);
        }
    }

    public synchronized void start(int decodeType, FrameSink sink) throws IOException {
        stop();
        int sampleRate = AudioFrame.sampleRateForDecodeType(decodeType);
        int channelCount = AudioFrame.channelCountForDecodeType(decodeType);
        int channelMask = channelCount == 1
                ? AudioFormat.CHANNEL_IN_MONO
                : AudioFormat.CHANNEL_IN_STEREO;
        int minBuffer = AudioRecord.getMinBufferSize(
                sampleRate, channelMask, AudioFormat.ENCODING_PCM_16BIT);
        if (minBuffer <= 0) {
            throw new IOException("Unsupported microphone format: " + sampleRate + "Hz/" + channelCount + "ch");
        }

        int frameBytes = sampleRate * channelCount * 2 / 50;
        int bufferSize = Math.max(minBuffer * 2, frameBytes * 2);
        AudioRecord newRecorder;
        try {
            newRecorder = new AudioRecord(
                    MediaRecorder.AudioSource.MIC,
                    sampleRate,
                    channelMask,
                    AudioFormat.ENCODING_PCM_16BIT,
                    bufferSize);
        } catch (SecurityException denied) {
            throw new IOException("Microphone permission denied", denied);
        } catch (RuntimeException exception) {
            throw new IOException("Microphone initialization failed", exception);
        }
        try {
            if (newRecorder.getState() != AudioRecord.STATE_INITIALIZED) {
                throw new IOException("Android AudioRecord initialization failed");
            }
            newRecorder.startRecording();
            if (newRecorder.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING) {
                throw new IOException("Android microphone did not enter recording state");
            }
        } catch (IOException | RuntimeException failure) {
            release(newRecorder);
            throw new IOException("Microphone start failed", failure);
        }

        effects.attach(newRecorder);
        recorder = newRecorder;
        captureThread = new Thread(() -> captureLoop(newRecorder, decodeType, frameBytes, sink),
                "autoplay-microphone");
        captureThread.start();
    }

    private void captureLoop(AudioRecord active, int decodeType, int frameBytes, FrameSink sink) {
        String error = null;
        try {
            byte[] buffer = new byte[frameBytes];
            while (recorder == active) {
                int count = active.read(buffer, 0, buffer.length);
                if (recorder != active) break;
                if (count < 0) throw new IOException("AudioRecord read failed: " + count);
                if (count == 0) continue;
                if ((count & 1) != 0 || count > buffer.length) {
                    throw new IOException("Invalid PCM16 frame length: " + count);
                }
                applyGain(buffer, count);
                byte[] pcm = new byte[count];
                System.arraycopy(buffer, 0, pcm, 0, count);
                sink.onPcmFrame(decodeType, pcm);
            }
        } catch (IOException | RuntimeException failure) {
            if (recorder == active) error = failure.toString();
        } finally {
            // Only the reader may release the native recorder, even if stop() timed out.
            synchronized (recorderLock) {
                if (recorder == active) {
                    recorder = null;
                    effects.detach();
                }
                release(active);
            }
        }
        // 环境检测在错误回调后刷新，此时必须已经释放本次录音的音效。
        if (error != null && listener != null) listener.onCaptureError(error);
    }

    private static void release(AudioRecord active) {
        try {
            active.release();
        } catch (RuntimeException failure) {
            Log.w("AutoPlayAudio", "释放麦克风失败", failure);
        }
    }

    public synchronized void stop() {
        synchronized (recorderLock) {
            AudioRecord activeRecorder = recorder;
            recorder = null;
            if (activeRecorder != null) {
                effects.detach();
                try {
                    if (activeRecorder.getRecordingState() == AudioRecord.RECORDSTATE_RECORDING) {
                        activeRecorder.stop();
                    }
                } catch (RuntimeException failure) {
                    Log.w("AutoPlayAudio", "停止麦克风失败", failure);
                }
            }
        }
        Thread activeThread = captureThread;
        captureThread = null;
        if (activeThread != null && activeThread != Thread.currentThread()) {
            activeThread.interrupt();
            try {
                activeThread.join(300L);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
            }
        }
    }

    @Override
    public void close() {
        stop();
    }
}
