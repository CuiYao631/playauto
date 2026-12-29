package cn.autoplay.replacement;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.media.AudioManager;
import android.os.Handler;
import android.util.Log;

import java.util.EnumMap;
import java.util.concurrent.Executor;

/** 只读原车音量。下拉菜单和方控都通过 AudioService 更新 MCU 后发出同一广播。 */
final class S111Volumes extends BroadcastReceiver {
    static final String ACTION = "android.media.VOLUME_CHANGED_ACTION";
    static final boolean SUPPORTED = supports(AudioManager.class);
    private static final int DELAY_MS = 120;
    private static final int MAX_RETRIES = 3;

    // 两个 APK 都能装在普通 Android 上。以原厂框架特有的通道为准，不能按桌面包名判断。
    static boolean supports(Class<?> api) {
        try {
            return api.getField("STREAM_NAVI").getInt(null) == 10
                    && api.getField("STREAM_TTS").getInt(null) == 9
                    && api.getField("STREAM_PHONE_4G").getInt(null) == 14;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            return false;
        }
    }

    interface ReadVolume { int get(int stream); }

    private final ConnectionService service;
    private final Handler handler;
    private final Executor worker;
    private final ReadVolume level;
    private final ReadVolume maximum;
    private final Runnable refresh;
    private boolean registered;
    private boolean scheduled;
    private boolean reading;
    private boolean pending;
    private boolean closed;
    private int retries;

    S111Volumes(ConnectionService service, Handler handler, Executor worker,
            ReadVolume level, ReadVolume maximum) {
        this.service = service;
        this.handler = handler;
        this.worker = worker;
        this.level = level;
        this.maximum = maximum;
        refresh = () -> {
            scheduled = false;
            service.syncBoxVolumes();
        };
    }

    void start() {
        try {
            AndroidCompat.registerReceiver(service, this, new IntentFilter(ACTION), false);
            registered = true;
            service.recordDiagnostic("已启用 S111 原车音量联动：媒体、通话、导航、Siri");
        } catch (RuntimeException unavailable) {
            service.recordDiagnostic("无法监听原车音量变化，连接时仍会读取音量");
        }
    }

    @Override public void onReceive(Context context, Intent intent) {
        if (closed || !ACTION.equals(intent.getAction())) return;
        // 连续拖动也每隔一小段时间采样一次，不必等到松手。只认系统的实际读数。
        retries = 0;
        if (scheduled) return;
        scheduled = true;
        handler.removeCallbacks(refresh);
        handler.postDelayed(refresh, DELAY_MS);
    }

    void sync(BoxProtocolSession target) {
        if (closed) return;
        handler.removeCallbacks(refresh);
        scheduled = false;
        if (reading) {
            pending = true;
            return;
        }
        reading = true;
        worker.execute(() -> {
            EnumMap<BoxVolume, Float> levels = read(level, maximum);
            handler.post(() -> {
                reading = false;
                if (closed) return;
                if (target == service.getSession() && target.carPlayConnected()) {
                    service.applyBoxVolumes(target, levels);
                    if (levels.size() == 4) {
                        retries = 0;
                    } else if (!scheduled && !pending && retries <= MAX_RETRIES) {
                        // 开机时 MCU 可能还未就绪。无效读数不按 0 处理。
                        if (retries < MAX_RETRIES) handler.postDelayed(refresh, 1000);
                        else service.recordDiagnostic("原车音量读取不完整，已跳过无效通道");
                        retries++;
                    }
                }
                if (pending) {
                    pending = false;
                    refresh.run();
                }
            });
        });
    }

    static EnumMap<BoxVolume, Float> read(ReadVolume level, ReadVolume maximum) {
        EnumMap<BoxVolume, Float> result = new EnumMap<>(BoxVolume.class);
        for (BoxVolume channel : BoxVolume.values()) {
            int stream = channel.vehicleStream;
            if (stream < 0) continue;
            try {
                // S111 导航为 0～10，其余为 0～40。按实测上限归一化，保留半个百分点。
                int max = maximum.get(stream);
                int value = level.get(stream);
                if (max > 0 && value >= 0 && value <= max) result.put(channel, (float) value / max);
            } catch (RuntimeException unavailable) {
                Log.w("AutoPlayAudio", "暂时无法读取" + channel.vehicleLabel, unavailable);
            }
        }
        return result;
    }

    void close() {
        closed = true;
        handler.removeCallbacks(refresh);
        if (registered) service.unregisterReceiver(this);
    }
}
