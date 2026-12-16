package cn.autoplay.replacement;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.drawable.ShapeDrawable;
import android.graphics.drawable.StateListDrawable;
import android.graphics.drawable.shapes.PathShape;
import android.view.View;
import android.widget.ProgressBar;

/** Custom-drawn widgets for the connection and settings screens. */
final class Widgets {
    private Widgets() {
    }

    // PathShape also works on the S111's Android 4.4 framework.
    static StateListDrawable steeringIcon(int size) {
        Path wheel = new Path();
        wheel.addCircle(17, 17, 16, Path.Direction.CW);
        wheel.addCircle(17, 17, 13, Path.Direction.CCW);
        wheel.moveTo(4, 14);
        wheel.quadTo(17, 11, 30, 14);
        wheel.lineTo(30, 17);
        wheel.quadTo(19, 18, 19, 30);
        wheel.lineTo(15, 30);
        wheel.quadTo(15, 18, 4, 17);
        wheel.close();
        wheel.addCircle(17, 17, 2, Path.Direction.CCW);
        StateListDrawable icon = new StateListDrawable();
        for (boolean selected : new boolean[]{true, false}) {
            ShapeDrawable state = new ShapeDrawable(new PathShape(wheel, 34, 34));
            state.getPaint().setColor(selected ? 0xFFFFFFFF : 0xFF96999D);
            icon.addState(selected ? new int[]{android.R.attr.state_selected} : new int[0], state);
        }
        icon.setBounds(0, 0, size, size);
        return icon;
    }

    static final class Spinner extends ProgressBar {
        Spinner(Context context, int color, int backgroundColor) {
            super(context, null, android.R.attr.progressBarStyleSmall);
            AndroidCompat.tintSpinner(this, color);
            setBackground(Ui.oval(backgroundColor, Ui.dp(context, 18)));
            int padding = Ui.dp(context, 3);
            setPadding(padding, padding, padding, padding);
        }
    }

    /** Radio button circle used by the inline option rows. */
    static final class RadioDot extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private boolean checked;

        RadioDot(Context context) {
            super(context);
        }

        void setChecked(boolean checked) {
            if (this.checked != checked) {
                this.checked = checked;
                invalidate();
            }
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float size = Math.min(getWidth(), getHeight());
            float cx = getWidth() / 2f;
            float cy = getHeight() / 2f;
            float stroke = size * 0.1f;
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(stroke);
            paint.setColor(checked ? Ui.ACCENT : Ui.TEXT_DISABLED);
            canvas.drawCircle(cx, cy, size / 2f - stroke, paint);
            if (checked) {
                paint.setStyle(Paint.Style.FILL);
                canvas.drawCircle(cx, cy, size * 0.2f, paint);
            }
        }
    }

    /** Navigation glyphs. */
    static final class LinkIcon extends View {
        static final int GEAR = 2;
        static final int BACK = 3;
        static final int RESTART = 4;

        private final int kind;
        private final int fixedColor;
        private final float density;
        private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();
        private final RectF rect = new RectF();

        LinkIcon(Context context, int kind) {
            this(context, kind, 0);
        }

        LinkIcon(Context context, int kind, int fixedColor) {
            super(context);
            this.kind = kind;
            this.fixedColor = fixedColor;
            this.density = context.getResources().getDisplayMetrics().density;
            stroke.setStyle(Paint.Style.STROKE);
            stroke.setStrokeCap(Paint.Cap.ROUND);
            stroke.setStrokeJoin(Paint.Join.ROUND);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float d = density;
            float cx = getWidth() / 2f;
            float cy = getHeight() / 2f;
            stroke.setColor(fixedColor != 0 ? fixedColor : Ui.TEXT_SECONDARY);
            if (kind == BACK) {
                stroke.setStrokeWidth(1.8f * d);
                path.reset();
                path.moveTo(cx - d, cy - 7 * d);
                path.lineTo(cx - 8 * d, cy);
                path.lineTo(cx - d, cy + 7 * d);
                path.moveTo(cx - 8 * d, cy);
                path.lineTo(cx + 8 * d, cy);
                canvas.drawPath(path, stroke);
            } else if (kind == RESTART) {
                stroke.setStrokeWidth(1.8f * d);
                rect.set(cx - 8 * d, cy - 8 * d, cx + 8 * d, cy + 8 * d);
                canvas.drawArc(rect, 0, 315, false, stroke);
                path.reset();
                path.moveTo(cx + 6.5f * d, cy - 10 * d);
                path.lineTo(cx + 6.5f * d, cy - 5 * d);
                path.lineTo(cx + 1.5f * d, cy - 5 * d);
                canvas.drawPath(path, stroke);
            } else {
                d = Math.min(getWidth(), getHeight()) / 54f;
                stroke.setStrokeWidth(1.6f * d);
                path.reset();
                for (int i = 0; i < 32; i++) {
                    double angle = Math.toRadians(i * 11.25 - 5.625);
                    float radius = (i % 4 < 2 ? 10f : 8f) * d;
                    float x = cx + (float) Math.cos(angle) * radius;
                    float y = cy + (float) Math.sin(angle) * radius;
                    if (i == 0) {
                        path.moveTo(x, y);
                    } else {
                        path.lineTo(x, y);
                    }
                }
                path.close();
                canvas.drawPath(path, stroke);
                canvas.drawCircle(cx, cy, 3.2f * d, stroke);
            }
        }
    }
}
