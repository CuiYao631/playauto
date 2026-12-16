package cn.autoplay.replacement;

import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;

/** Built-in CarPlay home artwork used when a connection state has no custom photo. */
final class DefaultHomeArtwork {
    private static final int TITLE_COLOR = 0xFFF1F7FF;
    private static final int GLYPH_COLOR = 0xFF0663AF;
    private static final Typeface TITLE_FONT = Typeface.create("sans-serif", Typeface.BOLD);
    private static final Typeface SUBTITLE_FONT = Typeface.create("sans-serif", Typeface.NORMAL);

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
    private final Paint texturePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Shader ribbonTint = new LinearGradient(728, 700, 940, 990,
            new int[]{0x18141619, 0xC022262C, 0x00141619},
            new float[]{0, 0.46f, 1}, Shader.TileMode.CLAMP);
    private final Shader edgeTint = new LinearGradient(0, 160, 0, 1000,
            new int[]{0x003B4148, 0x703B4148, 0x003B4148}, null, Shader.TileMode.CLAMP);
    private final Shader tileGradient = new LinearGradient(0, 0, 0, 184,
            0xFFF5FBFF, 0xFFD1E7FA, Shader.TileMode.CLAMP);
    private final Path ribbon = new Path();
    private final Path ribbonEdge = new Path();
    private final Path play = new Path();
    private final Path apple = new Path();
    private final RectF tile = new RectF(0, 0, 184, 184);
    private final RectF playRing = new RectF(42, 42, 142, 142);

    DefaultHomeArtwork() {
        ribbonEdge.moveTo(1042, -32);
        ribbonEdge.cubicTo(953, 177, 963, 658, 581, 1034);
        ribbon.addPath(ribbonEdge);
        ribbon.lineTo(792, 1034);
        ribbon.cubicTo(1052, 771, 1028, 265, 1100, -32);
        ribbon.close();

        play.moveTo(79, 71);
        play.lineTo(79, 113);
        play.lineTo(115, 92);
        play.close();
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
        drawTexture(canvas, width, height);

        float scale = tileScale(width, height, contentHeight);
        canvas.save();
        canvas.translate(width * 0.10f, (contentHeight - tile.height() * scale) / 2);
        canvas.scale(scale, scale);

        paint.setShader(tileGradient);
        canvas.drawRoundRect(tile, 41, 41, paint);
        paint.setShader(null);
        paint.setStyle(Paint.Style.STROKE);
        paint.setColor(0xBFFFFFFF);
        paint.setStrokeWidth(2);
        canvas.drawRoundRect(tile, 41, 41, paint);
        paint.setColor(GLYPH_COLOR);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeWidth(10);
        canvas.drawArc(playRing, 40, 280, false, paint);
        paint.setStyle(Paint.Style.FILL);
        canvas.drawPath(play, paint);

        paint.setColor(TITLE_COLOR);
        canvas.save();
        canvas.translate(220, 51);
        canvas.scale(0.046f, 0.046f);
        canvas.drawPath(apple, paint);
        canvas.restore();

        paint.setTypeface(TITLE_FONT);
        paint.setTextSize(62);
        canvas.drawText("CarPlay", 274, 100, paint);
        paint.setColor(0xFF8A9AAD);
        paint.setTypeface(SUBTITLE_FONT);
        paint.setTextSize(22);
        canvas.drawText(statusText, 220, 146, paint);
        canvas.restore();
    }

    private void drawTexture(Canvas canvas, int width, int height) {
        int saved = canvas.save();
        canvas.scale(width / 1000f, height / 1000f);
        texturePaint.setStyle(Paint.Style.FILL);
        texturePaint.setShader(ribbonTint);
        canvas.drawPath(ribbon, texturePaint);
        texturePaint.setStyle(Paint.Style.STROKE);
        texturePaint.setStrokeWidth(1.1f);
        texturePaint.setShader(edgeTint);
        canvas.drawPath(ribbonEdge, texturePaint);
        canvas.restoreToCount(saved);
    }
}
