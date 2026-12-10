package cn.autoplay.replacement;

import android.content.SharedPreferences;
import android.util.Log;

import java.util.Map;

final class VideoPreferences {
    private VideoPreferences() { }

    static synchronized void migrate(SharedPreferences prefs) {
        Map<String, ?> saved = prefs.getAll();
        boolean legacyDpi = !Boolean.TRUE.equals(saved.get("original_video_options_v1"));
        SharedPreferences.Editor editor = prefs.edit();
        Object decoder = saved.get("decoder_mode");
        if (decoder != null) {
            int previous = decoder instanceof Integer ? (Integer) decoder : VideoOptions.HARDWARE;
            int selected = previous >= 0 && previous <= 3
                    ? VideoOptions.migrateDecoder(previous) : VideoOptions.HARDWARE;
            if (!Integer.valueOf(selected).equals(decoder)) editor.putInt("decoder_mode", selected);
        }
        Object dpi = saved.get("screen_dpi");
        if (dpi != null) {
            int previous = dpi instanceof Integer ? (Integer) dpi : -1;
            int selected = normalizeSavedDpi(previous, legacyDpi);
            if (!Integer.valueOf(selected).equals(dpi)) editor.putInt("screen_dpi", selected);
        }
        Object frameRate = saved.get("frame_rate");
        if (frameRate != null) {
            int previous = frameRate instanceof Integer ? (Integer) frameRate : VideoOptions.DEFAULT_FPS;
            int selected = VideoOptions.normalizeFrameRate(previous);
            if (!Integer.valueOf(selected).equals(frameRate)) editor.putInt("frame_rate", selected);
        }
        Object size = saved.get("video_size");
        if (size != null) {
            try {
                VideoOptions.parseSize(size instanceof String ? (String) size : null);
            } catch (IllegalArgumentException invalidSize) {
                Log.w("AutoPlayVideo", "Discarding an invalid saved video resolution");
                editor.remove("video_size");
            }
        }
        editor.putBoolean("original_video_options_v1", true);
        editor.putBoolean("original_video_options_v2", true).apply();
    }

    private static int normalizeSavedDpi(int value, boolean legacy) {
        if (legacy && value >= 0 && value <= 3) {
            return new int[]{120, 160, 240, 320}[value];
        }
        switch (value) {
            case 120:
            case 160:
            case 240:
            case 320:
                return value;
            default:
                return 0;
        }
    }

    static int frameRate(SharedPreferences prefs) {
        return VideoOptions.effectiveFrameRate(prefs.getInt("decoder_mode", VideoOptions.HARDWARE),
                VideoOptions.normalizeFrameRate(
                        prefs.getInt("frame_rate", defaultFrameRate())));
    }

    static int defaultFrameRate() {
        String device = android.os.Build.MANUFACTURER + "-" + android.os.Build.MODEL + "-"
                + android.os.Build.VERSION.RELEASE + "(" + android.os.Build.VERSION.SDK_INT + ")";
        String product = android.os.Build.MANUFACTURER + "-" + android.os.Build.MODEL + "-"
                + android.os.Build.PRODUCT + "-" + android.os.Build.VERSION.RELEASE
                + "(" + android.os.Build.VERSION.SDK_INT + ")";
        return VideoOptions.defaultFrameRate(device, product);
    }

    static int dpi(SharedPreferences prefs, int width, int height) {
        if (prefs.getInt("decoder_mode", VideoOptions.HARDWARE) == VideoOptions.SOFTWARE) return 160;
        int selected = prefs.getInt("screen_dpi", 0);
        return selected == 0 ? VideoOptions.automaticDpi(width, height) : selected;
    }
}
