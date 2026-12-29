package cn.autoplay.replacement;

import android.app.AlertDialog;
import android.content.SharedPreferences;
import android.view.Gravity;
import android.view.Window;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;

import java.util.EnumMap;

import static android.view.ViewGroup.LayoutParams.WRAP_CONTENT;

/** 先在对话框中编辑，保存时一次同步，避免拖动过程中连续写入 USB。 */
final class BoxVolumeDialog {
    private static boolean followsVehicle(MainActivity host) {
        return host.connectionService == null ? S111Volumes.SUPPORTED
                : host.connectionService.followsVehicleVolumes();
    }

    static String summary(MainActivity host) {
        if (followsVehicle(host)) return "跟随原车  ›";
        SharedPreferences prefs = host.getPreferences(MainActivity.MODE_PRIVATE);
        int count = BoxVolume.read(prefs).size();
        return (count == 0 ? "跟随盒子" : "已设置 " + count + " 项") + "  ›";
    }

    static void show(MainActivity host, TextView summary) {
        SharedPreferences prefs = host.getPreferences(MainActivity.MODE_PRIVATE);
        EnumMap<BoxVolume, Integer> levels = BoxVolume.read(prefs);
        ScrollView scroll = new ScrollView(host);
        LinearLayout list = new LinearLayout(host);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setBackgroundColor(Ui.BACKGROUND);
        int inset = Ui.dp(host, 20);
        list.setPadding(inset, inset / 2, inset, inset);
        scroll.addView(list);
        boolean vehicle = followsVehicle(host);
        if (vehicle) {
            for (BoxVolume channel : BoxVolume.values()) {
                if (channel.vehicleStream < 0) continue;
                LinearLayout row = new LinearLayout(host);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setMinimumHeight(Ui.dp(host, 48));
                int size = Ui.USE_WALLPAPER ? 20 : 17;
                row.addView(Ui.text(host, channel.label, size, Ui.TEXT, false),
                        new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1));
                row.addView(Ui.text(host, channel.vehicleLabel, size, Ui.TEXT_SECONDARY, false));
                list.addView(row);
            }
            list.addView(Ui.divider(host));
            addChannel(host, list, BoxVolume.RING, levels);
        } else {
            for (BoxVolume channel : BoxVolume.values()) addChannel(host, list, channel, levels);
        }
        TextView hint = Ui.text(host, vehicle
                ? "以上四项跟随原车音量。铃声可单独设置，清除后停止同步铃声。"
                : "只同步已设置的音量。清除后停止同步，盒子保留当前音量。",
                Ui.USE_WALLPAPER ? 16 : 14, Ui.TEXT_SECONDARY, false);
        hint.setPadding(0, inset / 2, 0, 0);
        list.addView(hint);
        AlertDialog dialog = new AlertDialog.Builder(host)
                .setTitle("独立音量")
                .setView(scroll)
                .setNegativeButton("取消", null)
                .setPositiveButton("保存", (ignored, which) -> {
                    if (levels.equals(BoxVolume.read(prefs))) return;
                    BoxVolume.save(prefs, levels);
                    summary.setText(summary(host));
                    if (host.connectionService != null) host.connectionService.syncBoxVolumes();
                }).show();
        Window window = dialog.getWindow();
        if (window != null) {
            window.setLayout(Math.min(Ui.dp(host, 820),
                    host.getResources().getDisplayMetrics().widthPixels - Ui.dp(host, 32)), WRAP_CONTENT);
        }
    }

    private static void addChannel(MainActivity host, LinearLayout list, BoxVolume channel,
            EnumMap<BoxVolume, Integer> levels) {
        LinearLayout row = new LinearLayout(host);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(Ui.dp(host, 62));
        int textSize = Ui.USE_WALLPAPER ? 20 : 17;
        row.addView(Ui.text(host, channel.label, textSize, Ui.TEXT, false), Ui.dp(host, 62), WRAP_CONTENT);
        int layout = host.getResources().getIdentifier("oem_audio_slider", "layout", host.getPackageName());
        SeekBar slider = layout == 0 ? new SeekBar(host)
                : (SeekBar) host.getLayoutInflater().inflate(layout, row, false);
        slider.setContentDescription(channel.label + "音量");
        slider.setMax(100);
        row.addView(slider, new LinearLayout.LayoutParams(0, Ui.dp(host, 52), 1));
        TextView value = Ui.text(host, "", textSize, Ui.ACCENT, false);
        value.setGravity(Gravity.CENTER);
        row.addView(value, Ui.dp(host, 82), WRAP_CONTENT);
        Button clear = Ui.button(host, "清除", false);
        clear.setContentDescription("清除" + channel.label + "音量");
        row.addView(clear);
        Runnable render = () -> {
            Integer percent = levels.get(channel);
            value.setText(percent == null ? "未设置" : percent + "%");
            value.setTextColor(percent == null ? Ui.TEXT_SECONDARY : Ui.ACCENT);
            slider.setAlpha(percent == null ? 0.55f : 1f);
            clear.setEnabled(percent != null);
            clear.setAlpha(percent == null ? 0.4f : 1f);
        };
        slider.setProgress(levels.containsKey(channel) ? levels.get(channel) : 0);
        render.run();
        clear.setOnClickListener(v -> {
            levels.remove(channel);
            slider.setProgress(0);
            render.run();
        });
        slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                if (fromUser) {
                    levels.put(channel, progress);
                    render.run();
                }
            }
            @Override public void onStartTrackingTouch(SeekBar bar) { }
            @Override public void onStopTrackingTouch(SeekBar bar) {
                // 未设置时滑块也在最左端。直接点最左端仍可明确选择 0%。
                if (!levels.containsKey(channel)) onProgressChanged(bar, bar.getProgress(), true);
            }
        });
        list.addView(row);
    }
}
