package cn.autoplay.replacement;

import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.SystemClock;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.util.Arrays;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** 科技桌面的当前曲目封面。状态由服务主线程管理，USB 和主线程均不解码图片。 */
final class S111AlbumCover {
    static final String PREF_ENABLED = "s111_album_cover_enabled";

    // 原车音乐卡片为 490 × 520。限制压缩包大小，避免把全尺寸位图放进广播。
    private static final int EDGE = 520;
    private static final int LIMIT = 128 * 1024;
    private final Handler handler;
    private final Runnable publish;
    // 连续切歌只等待最后一张，避免在旧车机上排队保存多份原图。
    private final ThreadPoolExecutor worker = new ThreadPoolExecutor(0, 1, 10, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(1), r -> new Thread(r, "s111-cover"),
            new ThreadPoolExecutor.DiscardOldestPolicy());
    private int generation;
    private byte[] jpeg;
    private long id;
    private boolean changed;
    private boolean enabled = true;

    S111AlbumCover(Handler handler, Runnable publish) {
        this.handler = handler;
        this.publish = publish;
    }

    void setEnabled(boolean enabled) {
        if (this.enabled == enabled) return;
        this.enabled = enabled;
        // 隐藏时保留当前曲目的缩略图，重新开启无需等下一次切歌。
        if (jpeg != null) {
            changed = true;
            publish.run();
        }
    }

    void receive(byte[] packet) {
        if (packet == null) {
            clear();
            if (enabled) publish.run();
            return;
        }
        int ticket = ++generation;
        worker.execute(() -> {
            byte[] result = cardImage(packet);
            handler.post(() -> {
                if (ticket != generation || Arrays.equals(jpeg, result)) return;
                jpeg = result;
                id = jpeg == null ? 0 : SystemClock.elapsedRealtimeNanos();
                changed = true;
                if (enabled) publish.run();
            });
        });
    }

    void clear() {
        generation++;
        worker.getQueue().clear();
        jpeg = null;
        id = 0;
        changed = false;
    }

    void close() {
        clear();
        worker.shutdownNow();
    }

    void attach(Intent tech, boolean requestCover) {
        if (!enabled) {
            tech.putExtra("coverId", 0L);
            return;
        }
        // 进度和歌词包只带版本号。桌面重新注册后可按需补取一次。
        tech.putExtra("coverId", id);
        if (jpeg != null && (changed || requestCover)) tech.putExtra("coverJpeg", jpeg);
        changed = false;
    }

    private static byte[] cardImage(byte[] packet) {
        Bitmap source = null;
        Bitmap scaled = null;
        try {
            BitmapFactory.Options options = new BitmapFactory.Options();
            options.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(packet, 4, packet.length - 4, options);
            int edge = Math.max(options.outWidth, options.outHeight);
            if (edge > 8192 || Math.min(options.outWidth, options.outHeight) <= 0) return null;
            options.inJustDecodeBounds = false;
            options.inSampleSize = 1;
            while (edge / options.inSampleSize > 2 * EDGE) options.inSampleSize *= 2;
            source = BitmapFactory.decodeByteArray(packet, 4, packet.length - 4, options);
            if (source == null) return null;
            float scale = Math.min(1f, (float) EDGE / Math.max(source.getWidth(), source.getHeight()));
            scaled = Bitmap.createScaledBitmap(source, Math.max(1, Math.round(source.getWidth() * scale)),
                    Math.max(1, Math.round(source.getHeight() * scale)), true);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            for (int quality : new int[]{92, 78, 60, 40}) {
                out.reset();
                if (!scaled.compress(Bitmap.CompressFormat.JPEG, quality, out)) return null;
                if (out.size() <= LIMIT) return out.toByteArray();
            }
            return null;
        } catch (RuntimeException | OutOfMemoryError failure) {
            Log.w("S111AlbumCover", "无法处理专辑封面", failure);
            return null;
        } finally {
            if (scaled != null && scaled != source) scaled.recycle();
            if (source != null) source.recycle();
        }
    }
}
