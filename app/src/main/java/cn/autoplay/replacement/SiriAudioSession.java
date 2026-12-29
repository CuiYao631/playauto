package cn.autoplay.replacement;

/**
 * 部分盒子只用 CMD 7/8、7/9 标记整段 Siri 会话，且聆听时也有连续的静音下行帧。
 * 仅统计该会话的语音播放流，不读取麦克风数据，不保存音频。
 */
final class SiriAudioSession {
    private static final long CHIME_MS = 900;
    private static final long STALE_MS = 8000;
    // 这是专用数字播放通道，静音一般是全零。低音量回答的电平可能远低于正常音乐。
    private static final int VOICED_MS = 60;
    private static final int MIN_MEAN_AMPLITUDE = 4; // 16 位有符号 PCM

    final int decodeType;
    private final long startedAt;
    private long lastFrameAt;
    private int voicedSamples;
    private boolean speaking;
    private int frameCount;
    private int maxMean;
    private int peak;

    SiriAudioSession(int decodeType, long now) {
        this.decodeType = decodeType;
        startedAt = lastFrameAt = now;
    }

    static boolean isVoice(int decodeType, int audioType) {
        return audioType == 1 && (decodeType == 3 || decodeType == 5 || decodeType == 6 || decodeType == 7);
    }

    boolean matches(int decodeType, int audioType) {
        return audioType == 1 && this.decodeType == decodeType;
    }

    boolean expired(long now) {
        return now - lastFrameAt >= STALE_MS;
    }

    String detectionSummary() {
        return "Siri 播报检测：跳过提示音后检查 " + frameCount + " 帧，最高平均振幅=" + maxMean + "，峰值=" + peak;
    }

    // 返回 true 仅表示刚检测到持续输出。句间停顿不来回切换，结束以盒子通知为准。
    boolean beginsSpeaking(AudioFrame frame, long now) {
        if (!matches(frame.getDecodeType(), frame.getAudioType())) return false;
        if (now - lastFrameAt > 200) voicedSamples = 0;
        lastFrameAt = now;
        if (speaking || now - startedAt < CHIME_MS) return false;

        byte[] pcm = frame.getPcmData();
        frameCount++;
        long total = 0;
        for (int i = 0; i < pcm.length; i += 2) {
            int value = (pcm[i] & 0xff) | (pcm[i + 1] << 8);
            int amplitude = Math.abs(value);
            total += amplitude;
            peak = Math.max(peak, amplitude);
        }
        int samples = pcm.length / 2;
        maxMean = Math.max(maxMean, (int) (total / samples));
        if (total >= (long) samples * MIN_MEAN_AMPLITUDE) voicedSamples += samples;
        else voicedSamples = Math.max(0, voicedSamples - samples);
        speaking = voicedSamples >= frame.getSampleRate() * frame.getChannelCount() * VOICED_MS / 1000;
        return speaking;
    }
}
