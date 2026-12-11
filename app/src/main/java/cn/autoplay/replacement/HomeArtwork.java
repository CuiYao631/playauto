package cn.autoplay.replacement;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.widget.ImageView;

/** Home artwork for the two device connection states. */
final class HomeArtwork extends ImageView {
    private final DefaultHomeArtwork defaults = new DefaultHomeArtwork();
    private HomeImageStore.Slot slot;
    private int contentBottom;
    private String statusText = "设备未连接";

    HomeArtwork(Context context) {
        super(context);
        setScaleType(ScaleType.FIT_CENTER);
        setBackgroundColor(Color.BLACK);
        setBoxConnected(false);
    }

    void setBoxConnected(boolean connected) {
        HomeImageStore.Slot next = connected ? HomeImageStore.Slot.CONNECTED : HomeImageStore.Slot.DISCONNECTED;
        if (slot != next) {
            slot = next;
            replaceImage(slot, HomeImageStore.loadCustom(getContext(), slot));
        }
    }

    void replaceImage(HomeImageStore.Slot changedSlot, Bitmap custom) {
        if (slot != changedSlot) return;
        if (custom == null) {
            setImageDrawable(null);
        } else {
            setImageBitmap(custom);
        }
        invalidate();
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
        if (getDrawable() == null && event.getActionMasked() == android.view.MotionEvent.ACTION_DOWN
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
        if (getDrawable() == null) {
            defaults.draw(canvas, getWidth(), getHeight(), artworkHeight(), statusText);
        } else {
            super.onDraw(canvas);
        }
    }
}
