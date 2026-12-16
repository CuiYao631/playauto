package cn.autoplay.replacement;

import android.content.Context;
import android.graphics.Canvas;
import android.view.View;

/** Home artwork for the two device connection states. */
final class HomeArtwork extends View {
    private final DefaultHomeArtwork defaults;
    private int contentBottom;
    private String statusText = "CarPlay未初始化";

    HomeArtwork(Context context) {
        super(context);
        defaults = new DefaultHomeArtwork();
    }

    void setStatusText(String text) {
        if (!statusText.equals(text)) {
            statusText = text;
            invalidate();
        }
    }

    void setContentBottom(int bottom) {
        if (contentBottom != bottom) {
            contentBottom = bottom;
            invalidate();
        }
    }

    @Override
    public boolean onTouchEvent(android.view.MotionEvent event) {
        if (event.getActionMasked() == android.view.MotionEvent.ACTION_DOWN
                && !defaults.containsIcon(event.getX(), event.getY(), getWidth(), getHeight(), artworkHeight())) {
            return false;
        }
        return super.onTouchEvent(event);
    }

    private int artworkHeight() {
        return contentBottom > 0 ? Math.min(contentBottom, getHeight()) : getHeight();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        defaults.draw(canvas, getWidth(), getHeight(), artworkHeight(), statusText);
    }
}
