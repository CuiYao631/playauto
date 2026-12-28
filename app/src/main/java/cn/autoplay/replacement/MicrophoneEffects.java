package cn.autoplay.replacement;

import android.content.SharedPreferences;
import android.media.AudioRecord;
import android.media.audiofx.AcousticEchoCanceler;
import android.media.audiofx.AudioEffect;
import android.media.audiofx.AutomaticGainControl;
import android.media.audiofx.NoiseSuppressor;
import android.util.Log;

/** 仅处理车机的录音会话。厂商音效缺失或拒绝控制时，继续回传原有 PCM。 */
final class MicrophoneEffects {
    private static final String TAG = "AutoPlayAudio";
    static final int SYSTEM = 0, ON = 1, OFF = 2;

    enum Feature {
        NS("麦克风降噪", "mic_noise_suppression"),
        AEC("回声消除", "mic_echo_cancellation"),
        AGC("自动增益", "mic_auto_gain_mode");

        final String title;
        final String key;

        Feature(String title, String key) {
            this.title = title;
            this.key = key;
        }

        int configuredMode(SharedPreferences prefs) {
            if (this != AGC) return prefs.getBoolean(key, true) ? ON : OFF;
            int mode = prefs.getInt(key, SYSTEM);
            return mode == ON || mode == OFF ? mode : SYSTEM;
        }

        Status idleStatus() {
            try {
                boolean supported;
                switch (this) {
                    case NS: supported = NoiseSuppressor.isAvailable(); break;
                    case AEC: supported = AcousticEchoCanceler.isAvailable(); break;
                    case AGC: supported = AutomaticGainControl.isAvailable(); break;
                    default: throw new AssertionError(this);
                }
                return supported ? Status.IDLE : Status.UNSUPPORTED;
            } catch (RuntimeException | LinkageError error) {
                Log.w(TAG, title + "能力检测失败", error);
                return Status.UNKNOWN;
            }
        }

        AudioEffect create(int session) {
            switch (this) {
                case NS: return NoiseSuppressor.create(session);
                case AEC: return AcousticEchoCanceler.create(session);
                case AGC: return AutomaticGainControl.create(session);
                default: throw new AssertionError(this);
            }
        }
    }

    enum Status {
        IDLE("支持 · 等待录音"), ENABLED("支持 · 已启用"), DISABLED("支持 · 未启用"),
        UNAVAILABLE("支持 · 状态未知"), UNSUPPORTED("系统不支持"), UNKNOWN("支持情况未知");

        final String text;
        Status(String text) { this.text = text; }
    }

    private static final class Slot {
        final Feature feature;
        int mode;
        AudioEffect effect;
        Boolean systemGain;
        Status fallback;

        Slot(Feature feature) {
            this.feature = feature;
            mode = feature == Feature.AGC ? SYSTEM : ON;
        }

        void attach(int session) {
            fallback = feature.idleStatus();
            if (fallback != Status.IDLE) return;
            fallback = Status.UNAVAILABLE;
            if (session <= 0) return;
            try {
                effect = feature.create(session);
                if (effect != null && mode != SYSTEM) apply();
            } catch (RuntimeException | LinkageError error) {
                Log.w(TAG, feature.title + "初始化失败", error);
                release();
            }
        }

        void setMode(int next) {
            if (mode == next) return;
            mode = next;
            if (effect != null) apply();
        }

        private void apply() {
            try {
                boolean current = effect.getEnabled();
                // 仅在接管 AGC 时记录系统状态，切回「跟随系统」时还原。
                if (mode == SYSTEM && systemGain == null) return;
                if (feature == Feature.AGC && systemGain == null) systemGain = current;
                boolean enable = mode == SYSTEM ? systemGain : mode == ON;
                if (current != enable) {
                    int result = effect.setEnabled(enable);
                    if (result != AudioEffect.SUCCESS) {
                        Log.w(TAG, feature.title + "设置失败，返回 " + result);
                        return;
                    }
                }
                if (mode == SYSTEM) systemGain = null;
            } catch (RuntimeException | LinkageError error) {
                Log.w(TAG, feature.title + "设置失败", error);
            }
        }

        Status status() {
            if (effect == null) return fallback != null ? fallback : feature.idleStatus();
            try {
                return effect.getEnabled() ? Status.ENABLED : Status.DISABLED;
            } catch (RuntimeException | LinkageError error) {
                Log.w(TAG, feature.title + "状态读取失败", error);
                return Status.UNAVAILABLE;
            }
        }

        void release() {
            if (effect == null) return;
            try {
                effect.release();
            } catch (RuntimeException | LinkageError error) {
                Log.w(TAG, feature.title + "释放失败", error);
            } finally {
                effect = null;
                systemGain = null;
            }
        }
    }

    private final Slot[] slots = new Slot[Feature.values().length];

    MicrophoneEffects() {
        for (Feature feature : Feature.values()) slots[feature.ordinal()] = new Slot(feature);
    }

    synchronized void configure(SharedPreferences prefs) {
        for (Slot slot : slots) {
            slot.setMode(slot.feature.configuredMode(prefs));
        }
    }

    synchronized void attach(AudioRecord recorder) {
        int session = 0;
        try {
            session = recorder.getAudioSessionId();
        } catch (RuntimeException | LinkageError error) {
            Log.w(TAG, "无法获取录音会话", error);
        }
        for (Slot slot : slots) slot.attach(session);
    }

    synchronized Status status(Feature feature) {
        return slots[feature.ordinal()].status();
    }

    synchronized void detach() {
        for (Slot slot : slots) {
            slot.release();
            slot.fallback = null;
        }
    }
}
