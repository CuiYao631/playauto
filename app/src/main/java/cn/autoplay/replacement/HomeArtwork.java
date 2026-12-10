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

    void setContentBottom(int bottom) {
        if (contentBottom != bottom) {
            contentBottom = bottom;
            invalidate();
        }
    }

    @Override
    protected void onDraw(Canvas canvas) {
        if (getDrawable() == null) {
            int contentHeight = contentBottom > 0 ? Math.min(contentBottom, getHeight()) : getHeight();
            defaults.draw(canvas, getWidth(), getHeight(), contentHeight,
                    slot == HomeImageStore.Slot.CONNECTED);
        } else {
            super.onDraw(canvas);
        }
    }
}
