package cn.autoplay.replacement;

import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Shader;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;

/** Built-in CarPlay home artwork. */
final class DefaultHomeArtwork {
    private final RectF ring = new RectF(28, 22, 168, 162);
    private final Shader silver = new LinearGradient(0, 12, 0, 172,
            new int[]{0xFFF1F1F1, 0xFFCACACA, 0xFF898989}, null, Shader.TileMode.CLAMP);
    private final Path play = new Path();
    private static final Typeface TITLE_FONT = Typeface.create("sans-serif", Typeface.BOLD);
    private static final Typeface SUBTITLE_FONT = Typeface.create("sans-serif", Typeface.NORMAL);

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
    private final Path apple = appleMark(0.046f, 220, 51);
    private final RectF tile = new RectF(0, 0, 184, 184);

    DefaultHomeArtwork() {
        play.moveTo(82, 63);
        play.lineTo(132, 92);
        play.lineTo(82, 121);
        play.close();
    }

    static Path appleMark(float scale, float x, float y) {
        Path apple = new Path();
        apple.moveTo(747.4f, 535.7f);
        apple.rCubicTo(-0.4f, -68.2f, 30.5f, -119.6f, 92.9f, -157.5f);
        apple.rCubicTo(-34.9f, -50f, -87.7f, -77.5f, -157.3f, -82.8f);
        apple.rCubicTo(-65.9f, -5.2f, -138f, 38.4f, -164.4f, 38.4f);
        apple.rCubicTo(-27.9f, 0f, -91.7f, -36.6f, -141.9f, -36.6f);
        apple.cubicTo(273.1f, 298.8f, 163f, 379.8f, 163f, 544.6f);
        apple.rCubicTo(0f, 48.7f, 8.9f, 99f, 26.7f, 150.8f);
        apple.rCubicTo(23.8f, 68.2f, 109.6f, 235.3f, 199.1f, 232.6f);
        apple.rCubicTo(46.8f, -1.1f, 79.9f, -33.2f, 140.8f, -33.2f);
        apple.rCubicTo(59.1f, 0f, 89.7f, 33.2f, 141.9f, 33.2f);
        apple.rCubicTo(90.3f, -1.3f, 167.9f, -153.2f, 190.5f, -221.6f);
        apple.rCubicTo(-121.1f, -57.1f, -114.6f, -167.2f, -114.6f, -170.7f);
        apple.close();
        apple.moveTo(642.3f, 230.7f);
        apple.rCubicTo(50.7f, -60.2f, 46.1f, -115f, 44.6f, -134.7f);
        apple.rCubicTo(-44.8f, 2.6f, -96.6f, 30.5f, -126.1f, 64.8f);
        apple.rCubicTo(-32.5f, 36.8f, -51.6f, 82.3f, -47.5f, 133.6f);
        apple.rCubicTo(48.4f, 3.7f, 92.6f, -21.2f, 129f, -63.7f);
        apple.close();

        // Scale the outline before rasterization so older renderers retain antialiased edges.
        Matrix placement = new Matrix();
        placement.setScale(scale, scale);
        placement.postTranslate(x, y);
        apple.transform(placement);
        return apple;
    }

    private float tileScale(int width, int height, int contentHeight) {
        return Math.min(0.90f * Math.min(width / 860f, height / 540f), contentHeight / tile.height());
    }

    boolean containsIcon(float x, float y, int width, int height, int contentHeight) {
        float size = tile.width() * tileScale(width, height, contentHeight);
        float left = width * 0.10f;
        float top = (contentHeight - size) / 2;
        return x >= left && x <= left + size && y >= top && y <= top + size;
    }

    void draw(Canvas canvas, int width, int height, int contentHeight, String statusText) {
        float scale = tileScale(width, height, contentHeight);
        canvas.save();
        canvas.translate(width * 0.10f, (contentHeight - tile.height() * scale) / 2);
        canvas.scale(scale, scale);

        paint.setShader(silver);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeJoin(Paint.Join.ROUND);
        paint.setStrokeWidth(20);
        canvas.drawArc(ring, 36, 288, false, paint);
        paint.setStrokeWidth(6);
        paint.setStyle(Paint.Style.FILL_AND_STROKE);
        canvas.drawPath(play, paint);
        paint.setShader(null);
        paint.setStyle(Paint.Style.FILL);

        paint.setColor(Ui.TEXT);
        canvas.drawPath(apple, paint);

        paint.setTypeface(TITLE_FONT);
        paint.setTextSize(62);
        canvas.drawText("CarPlay", 274, 100, paint);
        paint.setColor(Ui.TEXT_SECONDARY);
        paint.setTypeface(SUBTITLE_FONT);
        paint.setTextSize(22);
        canvas.drawText(statusText, 220, 146, paint);
        canvas.restore();
    }

}
