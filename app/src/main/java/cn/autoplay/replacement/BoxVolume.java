package cn.autoplay.replacement;

import android.content.SharedPreferences;

import java.nio.charset.StandardCharsets;
import java.util.EnumMap;
import java.util.Map;

/** 盒子 CMD 25 的独立音量。未设置的通道保留固件原值，0 则表示主动静音。 */
enum BoxVolume {
    // S111 TSetServices 的音量编号。播放通道由 AudioPlayback 单独判断框架支持情况。
    MEDIA("媒体", "mediaVol", 3, "多媒体音量"),
    CALL("通话", "callVol", 6, "电话音量"),
    RING("铃声", "ringVol", -1, null),
    NAVIGATION("导航", "navVol", 10, "导航音量"),
    SIRI("Siri", "speechVol", 9, "语音提示音量");

    final String label;
    final int vehicleStream;
    final String vehicleLabel;
    private final String field;
    private final String preference;

    BoxVolume(String label, String field, int vehicleStream, String vehicleLabel) {
        this.label = label;
        this.field = field;
        this.vehicleStream = vehicleStream;
        this.vehicleLabel = vehicleLabel;
        preference = "box_volume_" + field;
    }

    static EnumMap<BoxVolume, Integer> read(SharedPreferences prefs) {
        EnumMap<BoxVolume, Integer> result = new EnumMap<>(BoxVolume.class);
        for (BoxVolume channel : values()) {
            int value = prefs.getInt(channel.preference, -1);
            if (value >= 0 && value <= 100) result.put(channel, value);
        }
        return result;
    }

    static void save(SharedPreferences prefs, EnumMap<BoxVolume, Integer> levels) {
        SharedPreferences.Editor editor = prefs.edit();
        for (BoxVolume channel : values()) {
            Integer value = levels.get(channel);
            if (value == null) editor.remove(channel.preference);
            else editor.putInt(channel.preference, value);
        }
        editor.apply();
    }

    /** 仅非原车模式允许手动设置四路。原车读数暂不可用时，不用旧的手动值覆盖盒子。 */
    static EnumMap<BoxVolume, Float> output(SharedPreferences prefs, EnumMap<BoxVolume, Float> vehicle) {
        EnumMap<BoxVolume, Float> levels = new EnumMap<>(BoxVolume.class);
        if (vehicle != null) levels.putAll(vehicle);
        for (Map.Entry<BoxVolume, Integer> entry : read(prefs).entrySet()) {
            if (vehicle == null || entry.getKey().vehicleStream < 0) {
                levels.put(entry.getKey(), entry.getValue() / 100f);
            }
        }
        return levels;
    }

    static byte[] payload(EnumMap<BoxVolume, Float> changes) {
        StringBuilder json = new StringBuilder("{");
        for (Map.Entry<BoxVolume, Float> entry : changes.entrySet()) {
            if (json.length() > 1) json.append(',');
            json.append('"').append(entry.getKey().field).append("\":")
                    .append(entry.getValue());
        }
        return json.append('}').toString().getBytes(StandardCharsets.UTF_8);
    }
}
