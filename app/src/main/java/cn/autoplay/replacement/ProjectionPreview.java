package cn.autoplay.replacement;

import android.content.Context;
import android.graphics.Bitmap;
import android.os.AsyncTask;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.TextureView;
import android.widget.ImageView;

import java.nio.ByteBuffer;

/** 只在离开投屏时抓取一次。静帧不参与解码，也不能当作本轮首帧。 */
final class ProjectionPreview extends ImageView {
    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile int revision;
    private boolean projecting;

    ProjectionPreview(Context context) {
        super(context);
        setScaleType(ScaleType.FIT_XY);
        setClickable(true); // 旧画面上的操作不可转发到手机。
        setVisibility(GONE);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    void setProjecting(boolean value) {
        projecting = value;
        setVisibility(value && getDrawable() != null ? VISIBLE : GONE);
    }

    void clear() {
        revision++;
        setVisibility(GONE);
        setImageDrawable(null);
    }

    void revealLiveVideo() {
        // 等下一次合成再移除遮盖，期间再次切到后台则保留新抓取的静帧。
        int ticket = ++revision;
        if (getDrawable() != null) postOnAnimation(() -> {
            if (ticket != revision) return;
            clear();
            Log.d("AutoPlayVideo", "首帧已显示，移除投屏静帧");
        });
    }

    private void display(int ticket, Bitmap bitmap) {
        if (ticket != revision || bitmap == null) return;
        setImageBitmap(bitmap);
        setProjecting(projecting);
        Log.d("AutoPlayVideo", "已保留投屏画面 " + bitmap.getWidth() + "x" + bitmap.getHeight());
    }

    void capture(TextureView view) {
        if (!view.isAvailable() || view.getWidth() == 0 || view.getHeight() == 0) return;
        int w = view.getWidth(), h = view.getHeight();
        int step = sampleStep(w, h);
        display(++revision, view.getBitmap(w / step, h / step));
    }

    void capture(ByteBuffer[] planes, int width, int height) {
        // 渲染线程会复用这些平面，只在锁内拷贝，颜色转换留给后台线程。
        int ticket = ++revision;
        byte[] frame = new byte[width * height * 3 / 2];
        int offset = 0;
        for (ByteBuffer plane : planes) {
            ByteBuffer copy = plane.duplicate();
            copy.position(0);
            copy.get(frame, offset, copy.capacity());
            offset += copy.capacity();
        }
        AsyncTask.THREAD_POOL_EXECUTOR.execute(() -> {
            if (ticket != revision) return;
            try {
                Bitmap bitmap = fromI420(frame, width, height);
                main.post(() -> display(ticket, bitmap));
            } catch (RuntimeException | OutOfMemoryError error) {
                Log.w("AutoPlayVideo", "无法生成投屏预览", error);
            }
        });
    }

    private static int sampleStep(int width, int height) {
        int step = 1;
        while ((long) width * height / (step * step) > 1920 * 720) step++;
        return step;
    }

    // 与 OpenH264GlView 一致的 limited-range BT.601。只分配一行临时像素。
    static Bitmap fromI420(byte[] data, int width, int height) {
        int step = sampleStep(width, height);
        int w = width / step, h = height / step;
        Bitmap result = Bitmap.createBitmap(w, h, Bitmap.Config.RGB_565);
        int[] row = new int[w];
        int size = width * height;
        for (int y = 0; y < h; y++) {
            int luma = y * step * width;
            int chroma = size + (y * step / 2) * (width / 2);
            for (int x = 0; x < w; x++) {
                int uv = chroma + x * step / 2;
                int c = 298 * ((data[luma + x * step] & 255) - 16) + 128;
                int u = (data[uv] & 255) - 128;
                int v = (data[uv + size / 4] & 255) - 128;
                row[x] = 0xff000000 | (channel(c + 409 * v) << 16)
                        | (channel(c - 100 * u - 208 * v) << 8) | channel(c + 516 * u);
            }
            result.setPixels(row, 0, w, 0, y, w, 1);
        }
        return result;
    }

    private static int channel(int value) {
        return Math.max(0, Math.min(255, value >> 8));
    }
}
