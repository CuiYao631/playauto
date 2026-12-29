package cn.autoplay.replacement;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Typeface;
import android.os.SystemClock;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.View;

/** S111-only overlay. The video renderer and the home page remain independent. */
final class ConnectionMask extends View {
    private static final String TITLE = "CarPlay";
    private static final int STEP_MS = 95;
    private final Paint title = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
    private final TextPaint status = new TextPaint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
    private final Paint spinner = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path apple;
    private final int[] location = new int[2];
    private final float titleX;
    private String prompt;
    private String caption;
    private float captionWidth;
    private long started;
    private boolean dismissed;
    private boolean openingVideo;

    ConnectionMask(Context context) {
        super(context);
        setVisibility(GONE);
        setBackgroundColor(Color.BLACK);
        setSystemUiVisibility(SYSTEM_UI_FLAG_FULLSCREEN | SYSTEM_UI_FLAG_HIDE_NAVIGATION
                | SYSTEM_UI_FLAG_IMMERSIVE_STICKY);

        title.setColor(Color.WHITE);
        title.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        title.setTextSize(108);
        // Leave room for the 77-unit mark and the space before the C.
        titleX = (90 - title.measureText(TITLE)) / 2f;
        apple = DefaultHomeArtwork.appleMark(.11f, titleX - 108, -106);
        status.setColor(0xffbcbcc2);
        status.setTextSize(28);
        spinner.setColor(Color.WHITE);
        spinner.setStrokeWidth(4);
        spinner.setStrokeCap(Paint.Cap.ROUND);

        setOnClickListener(v -> {
            if (!openingVideo && prompt != null) {
                dismissed = true;
                hide();
            }
        });
    }

    void update(String message, boolean opening) {
        openingVideo = opening;
        if (message == null) {
            dismissed = false;
            if (prompt != null) hide();
            return;
        }
        if ((dismissed && !opening) || message.equals(prompt)) return;
        if (prompt == null) {
            animate().cancel();
            started = SystemClock.uptimeMillis();
            if (getVisibility() != VISIBLE) setAlpha(opening ? 1f : 0f);
            setVisibility(VISIBLE);
            animate().alpha(1f).setDuration(200).start();
        }
        prompt = message;
        caption = TextUtils.ellipsize(message, status, 810, TextUtils.TruncateAt.END).toString();
        captionWidth = status.measureText(caption);
        setContentDescription(message);
        invalidate();
    }

    private void hide() {
        prompt = null;
        animate().cancel();
        if (!isShown()) {
            setVisibility(GONE);
            return;
        }
        // Fade the mask alone. Never animate the parent of a KitKat SurfaceView.
        animate().alpha(0f).setDuration(160).withEndAction(() -> {
            if (prompt == null) setVisibility(GONE);
        }).start();
    }

    @Override protected void onDetachedFromWindow() {
        animate().cancel();
        if (prompt == null) setVisibility(GONE);
        else setAlpha(1f);
        super.onDetachedFromWindow();
    }

    @Override protected void onDraw(Canvas canvas) {
        long elapsed = SystemClock.uptimeMillis() - started;
        // The status bar finishes sliding out after the fade-in. Keep the mark
        // centered in the window while the content insets are still changing.
        View window = getRootView();
        getLocationInWindow(location);
        float scale = Math.min(window.getWidth() / 1040f, window.getHeight() / 720f);
        canvas.save();
        canvas.translate(window.getWidth() * .5f - location[0], window.getHeight() * .5f - location[1]);
        canvas.scale(scale, scale);
        canvas.drawPath(apple, title);
        canvas.drawText(TITLE, titleX, -4, title);

        // Center the spinner and status as a single line, including long phone names.
        float left = -(captionWidth + 46) / 2f;
        canvas.translate(left + 15, 88);
        canvas.drawText(caption, 31, -(status.ascent() + status.descent()) / 2f, status);
        canvas.rotate((elapsed / STEP_MS % 8) * 45);
        for (int i = 0; i < 8; i++) {
            spinner.setAlpha(242 - 27 * i);
            canvas.drawLine(0, -8, 0, -14, spinner);
            canvas.rotate(-45);
        }
        canvas.restore();

        // Redraw only on the 8 discrete ticks, never while hidden or detached.
        if (prompt != null && isShown() && getWindowVisibility() == VISIBLE) {
            postInvalidateDelayed(STEP_MS - elapsed % STEP_MS);
        }
    }
}
