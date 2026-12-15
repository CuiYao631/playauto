package cn.autoplay.replacement;

import android.app.Activity;
import android.app.Dialog;
import android.app.DialogFragment;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.BitmapRegionDecoder;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.drawable.ColorDrawable;
import android.os.Bundle;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.Window;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.IOException;
import java.io.InputStream;

/** Show the original payment codes locally, only when the user opens the dialog. */
public final class SponsorDialog extends DialogFragment {
    @Override public Dialog onCreateDialog(Bundle state) {
        Activity host = getActivity();
        Dialog dialog = new Dialog(host);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setCanceledOnTouchOutside(true);
        Window window = dialog.getWindow();
        window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        window.setDimAmount(0.65f);

        DisplayMetrics screen = host.getResources().getDisplayMetrics();
        int gap = Ui.dp(host, 24);
        int size = Math.max(1, Math.min(Ui.dp(host, 320), (screen.widthPixels - 4 * gap) / 2));
        size = Math.min(size, Math.max(Ui.dp(host, 160), screen.heightPixels - Ui.dp(host, 236)));
        ScrollView scroll = new ScrollView(host);
        scroll.setBackground(Ui.outlined(host, Ui.BACKGROUND, 12, Ui.CONTROL_BORDER));
        LinearLayout body = new LinearLayout(host);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(gap, Ui.dp(host, 8), gap, gap);
        scroll.addView(body);

        FrameLayout header = new FrameLayout(host);
        TextView title = Ui.text(host, "感谢每一位车友", 24, Ui.TEXT, true);
        title.setGravity(Gravity.CENTER);
        int touch = Ui.dp(host, 48);
        title.setPadding(touch, 0, touch, 0);
        header.addView(title, new FrameLayout.LayoutParams(-1, touch));
        TextView close = Ui.text(host, "×", 30, Ui.TEXT_SECONDARY, false);
        close.setGravity(Gravity.CENTER);
        close.setContentDescription("关闭");
        close.setFocusable(true);
        close.setBackground(Ui.ripple(Ui.RIPPLE, Ui.rounded(Ui.CONTROL, touch / 2f), null));
        close.setOnClickListener(view -> dismiss());
        header.addView(close, new FrameLayout.LayoutParams(touch, touch, Gravity.RIGHT));
        body.addView(header);

        TextView thanks = Ui.text(host, "你们的反馈和支持，让我能继续改进 CarPlay。祝大家一路平安！",
                17, Ui.TEXT_SECONDARY, false);
        thanks.setGravity(Gravity.CENTER);
        thanks.setPadding(0, 0, 0, Ui.dp(host, 20));
        body.addView(thanks);

        LinearLayout codes = new LinearLayout(host);
        // Source pixel bounds include a white margin and exclude the surrounding poster text.
        codes.addView(card("支付宝", 0xFF1766D4, "alipay.jpg", new Rect(262, 886, 1446, 2070), size),
                new LinearLayout.LayoutParams(size, -2));
        LinearLayout.LayoutParams right = new LinearLayout.LayoutParams(size, -2);
        right.leftMargin = gap;
        codes.addView(card("微信支付", 0xFF078450, "wechat.jpg", new Rect(221, 275, 607, 661), size), right);
        body.addView(codes);
        dialog.setContentView(scroll);
        window.setLayout(2 * size + 3 * gap, -2);
        return dialog;
    }

    private LinearLayout card(String label, int color, String asset, Rect region, int size) {
        Activity host = getActivity();
        LinearLayout card = new LinearLayout(host);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(Ui.rounded(Color.WHITE, Ui.dp(host, 8)));
        ImageView image = new ImageView(host);
        image.setScaleType(ImageView.ScaleType.FIT_CENTER);
        image.setContentDescription(label + "收款码");
        int inset = size / 32;
        image.setPadding(inset, inset, inset, inset);
        card.addView(image, new LinearLayout.LayoutParams(size, size));
        TextView caption = Ui.text(host, label, 19, color, true);
        caption.setGravity(Gravity.CENTER);
        caption.setPadding(0, 0, 0, Ui.dp(host, 14));
        card.addView(caption, new LinearLayout.LayoutParams(size, -2));

        // On KitKat, decoding the full Alipay poster alone would allocate about 17 MiB.
        try (InputStream input = host.getAssets().open("sponsor/" + asset)) {
            BitmapRegionDecoder decoder = BitmapRegionDecoder.newInstance(input, false);
            try {
                BitmapFactory.Options options = new BitmapFactory.Options();
                options.inSampleSize = 1;
                while (region.width() / (2 * options.inSampleSize) >= size) options.inSampleSize *= 2;
                Bitmap code = decoder.decodeRegion(region, options);
                if (code == null) throw new IOException("Cannot decode " + asset);
                image.setImageBitmap(code);
            } finally {
                decoder.recycle();
            }
        } catch (IOException | IllegalArgumentException error) {
            android.util.Log.w("SponsorDialog", "Payment code unavailable: " + asset, error);
            caption.setText(label + "收款码加载失败");
        }
        return card;
    }
}
