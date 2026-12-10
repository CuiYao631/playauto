package cn.autoplay.replacement;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.MotionEvent;
import android.view.View;

final class HomeImageCropView extends View {
    private static final int OUTPUT_WIDTH = 1920;
    private static final int OUTPUT_HEIGHT = 720;
    private static final float ASPECT = OUTPUT_WIDTH / (float) OUTPUT_HEIGHT;

    private final Bitmap image;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final RectF frame = new RectF();
    private final RectF imageBounds = new RectF();
    private float centerX;
    private float centerY;
    private float zoom = 1f;
    private float lastX;
    private float lastY;

    HomeImageCropView(Context context, Bitmap image) {
        super(context);
        this.image = image;
        centerX = image.getWidth() / 2f;
        centerY = image.getHeight() / 2f;
        setContentDescription("裁切预览，拖动图片调整取景");
    }

    void setZoom(float zoom) {
        this.zoom = zoom;
        invalidate();
    }

    @Override
    protected void onMeasure(int widthSpec, int heightSpec) {
        int width = MeasureSpec.getSize(widthSpec);
        int height = Math.min(Math.round(width / ASPECT), Ui.dp(getContext(), 235));
        setMeasuredDimension(resolveSize(width, widthSpec), resolveSize(height, heightSpec));
    }

    @Override
    protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
        float frameWidth = Math.min(width, height * ASPECT);
        float frameHeight = frameWidth / ASPECT;
        float left = (width - frameWidth) / 2;
        float top = (height - frameHeight) / 2;
        frame.set(left, top, left + frameWidth, top + frameHeight);
    }

    private float scale() {
        return zoom * Math.max(frame.width() / image.getWidth(), frame.height() / image.getHeight());
    }

    private RectF imageBounds() {
        float scale = scale();
        float halfWidth = frame.width() / (2 * scale);
        float halfHeight = frame.height() / (2 * scale);
        centerX = Math.max(halfWidth, Math.min(centerX, image.getWidth() - halfWidth));
        centerY = Math.max(halfHeight, Math.min(centerY, image.getHeight() - halfHeight));
        imageBounds.set(frame.centerX() - centerX * scale, frame.centerY() - centerY * scale,
                frame.centerX() + (image.getWidth() - centerX) * scale,
                frame.centerY() + (image.getHeight() - centerY) * scale);
        return imageBounds;
    }

    @Override
    protected void onDraw(Canvas canvas) {
        if (frame.isEmpty()) return;
        int save = canvas.save();
        canvas.clipRect(frame);
        canvas.drawColor(Color.BLACK);
        paint.setColor(Color.WHITE);
        canvas.drawBitmap(image, null, imageBounds(), paint);
        paint.setColor(0x55FFFFFF);
        float thirdWidth = frame.width() / 3;
        float thirdHeight = frame.height() / 3;
        for (int line = 1; line <= 2; line++) {
            float x = frame.left + line * thirdWidth;
            float y = frame.top + line * thirdHeight;
            canvas.drawLine(x, frame.top, x, frame.bottom, paint);
            canvas.drawLine(frame.left, y, frame.right, y, paint);
        }
        canvas.restoreToCount(save);
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (frame.isEmpty()) return false;
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                if (!frame.contains(event.getX(), event.getY())) return false;
                lastX = event.getX();
                lastY = event.getY();
                return true;
            case MotionEvent.ACTION_MOVE:
                float scale = scale();
                centerX -= (event.getX() - lastX) / scale;
                centerY -= (event.getY() - lastY) / scale;
                lastX = event.getX();
                lastY = event.getY();
                imageBounds();
                invalidate();
                return true;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                return true;
            default:
                return super.onTouchEvent(event);
        }
    }

    Bitmap renderCrop() {
        RectF bounds = new RectF(imageBounds());
        float factor = OUTPUT_WIDTH / frame.width();
        bounds.offset(-frame.left, -frame.top);
        bounds.set(bounds.left * factor, bounds.top * factor, bounds.right * factor, bounds.bottom * factor);
        Bitmap cropped = Bitmap.createBitmap(OUTPUT_WIDTH, OUTPUT_HEIGHT, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(cropped);
        canvas.drawColor(Color.BLACK);
        paint.setColor(Color.WHITE);
        canvas.drawBitmap(image, null, bounds, paint);
        return cropped;
    }
}
