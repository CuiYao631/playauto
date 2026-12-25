package cn.autoplay.replacement;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.drawable.GradientDrawable;
import android.view.View;

/** 以 64 × 64 为画布绘制转向。左右动作共用同一路径，按方向镜像。 */
final class TurnIconView extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final RectF circle = new RectF(12, 12, 52, 52);
    private final GradientDrawable active, neutral;
    private Maneuver maneuver;

    TurnIconView(Context context) {
        super(context);
        paint.setStrokeJoin(Paint.Join.ROUND);
        paint.setStrokeCap(Paint.Cap.ROUND);
        active = tile(context, 0xff278aff, 0xff1654ca);
        neutral = tile(context, 0xff2e4966, 0xff20354f);
        setManeuver(Maneuver.UNKNOWN);
    }

    private static GradientDrawable tile(Context context, int top, int bottom) {
        GradientDrawable drawable = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{top, bottom});
        drawable.setCornerRadius(Ui.dp(context, 14));
        return drawable;
    }

    void setManeuver(Maneuver next) {
        if (next == maneuver) return;
        maneuver = next;
        setBackground(next == Maneuver.UNKNOWN ? neutral : active);
        invalidate();
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        canvas.save();
        float scale = Math.min(getWidth(), getHeight()) / 78f;
        canvas.translate(getWidth() / 2f, getHeight() / 2f);
        boolean left = maneuver == Maneuver.LEFT || maneuver == Maneuver.SLIGHT_LEFT
                || maneuver == Maneuver.SHARP_LEFT || maneuver == Maneuver.KEEP_LEFT;
        canvas.scale(left ? -scale : scale, scale);
        canvas.translate(-32, -32);
        paint.setColor(0xffffffff);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(8);
        path.rewind();
        switch (maneuver) {
            case START:
            case STRAIGHT:
                if (maneuver == Maneuver.START) {
                    paint.setStrokeWidth(5);
                    canvas.drawCircle(32, 51, 7, paint);
                    paint.setStrokeWidth(8);
                }
                canvas.drawLine(32, maneuver == Maneuver.START ? 42 : 55, 32, 20, paint);
                head(canvas, 32, 4, 0);
                break;
            case LEFT:
            case RIGHT:
                path.moveTo(13, 54);
                path.lineTo(13, 35);
                path.quadTo(13, 21, 27, 21);
                path.lineTo(44, 21);
                canvas.drawPath(path, paint);
                head(canvas, 60, 21, 90);
                break;
            case SLIGHT_LEFT:
            case SLIGHT_RIGHT:
                path.moveTo(17, 55);
                path.lineTo(17, 44);
                path.quadTo(17, 36, 23, 30);
                path.lineTo(37, 16);
                canvas.drawPath(path, paint);
                head(canvas, 49, 4, 45);
                break;
            case KEEP_LEFT:
            case KEEP_RIGHT:
            case RAMP:
                // 灰色支路表示分岔，明亮的主线给出需要保持的方向。
                paint.setColor(0x70ffffff);
                paint.setStrokeWidth(6);
                canvas.drawLine(21, 46, maneuver == Maneuver.RAMP ? 21 : 8, 12, paint);
                paint.setColor(0xffffffff);
                paint.setStrokeWidth(8);
                path.moveTo(21, 55);
                path.lineTo(21, 46);
                path.quadTo(21, 39, 27, 33);
                path.lineTo(40, 20);
                canvas.drawPath(path, paint);
                head(canvas, 52, 8, 45);
                break;
            case SHARP_LEFT:
            case SHARP_RIGHT:
                path.moveTo(12, 54);
                path.lineTo(12, 23);
                path.cubicTo(12, 11, 22, 10, 30, 18);
                path.lineTo(45, 33);
                canvas.drawPath(path, paint);
                head(canvas, 57, 45, 135);
                break;
            case UTURN:
                path.moveTo(49, 54);
                path.lineTo(49, 26);
                path.cubicTo(49, 4, 16, 4, 16, 26);
                path.lineTo(16, 38);
                canvas.drawPath(path, paint);
                head(canvas, 16, 54, 180);
                break;
            case ROUNDABOUT:
                // 三段逆时针箭头表达环岛，具体出口编号由指引文字给出。
                paint.setStrokeWidth(6);
                for (int i = 0; i < 3; i++) {
                    paint.setStyle(Paint.Style.STROKE);
                    canvas.drawArc(circle, 157, -68, false, paint);
                    canvas.save();
                    canvas.scale(0.56f, 0.56f, 42, 49);
                    head(canvas, 42, 49, 75);
                    canvas.restore();
                    canvas.rotate(-120, 32, 32);
                }
                break;
            case ARRIVE:
                paint.setStrokeWidth(5);
                canvas.drawLine(13, 9, 13, 56, paint);
                paint.setStrokeWidth(3);
                canvas.drawRect(13, 9, 53, 39, paint);
                paint.setStyle(Paint.Style.FILL);
                for (int row = 0; row < 3; row++) {
                    for (int col = row % 2; col < 4; col += 2) {
                        int x = 13 + col * 10, y = 9 + row * 10;
                        canvas.drawRect(x, y, x + 10, y + 10, paint);
                    }
                }
                break;
            case UNKNOWN:
                // 还未收到方向时仅画定位点，避免误导为直行。
                paint.setStrokeWidth(5);
                path.moveTo(32, 56);
                path.cubicTo(28, 52, 14, 38, 14, 26);
                path.cubicTo(14, 2, 50, 2, 50, 26);
                path.cubicTo(50, 38, 36, 52, 32, 56);
                path.close();
                canvas.drawPath(path, paint);
                paint.setStyle(Paint.Style.FILL);
                canvas.drawCircle(32, 26, 6, paint);
                break;
        }
        canvas.restore();
    }

    /** 实心箭头，尖端和两翼用短曲线收角。 */
    private void head(Canvas canvas, float x, float y, float degrees) {
        canvas.save();
        canvas.translate(x, y);
        canvas.rotate(degrees);
        path.rewind();
        path.moveTo(-1.5f, 1);
        path.quadTo(0, -1, 1.5f, 1);
        path.lineTo(14, 18);
        path.quadTo(16, 21, 12, 20);
        path.lineTo(0, 17);
        path.lineTo(-12, 20);
        path.quadTo(-16, 21, -14, 18);
        path.close();
        paint.setStyle(Paint.Style.FILL);
        canvas.drawPath(path, paint);
        canvas.restore();
    }
}
