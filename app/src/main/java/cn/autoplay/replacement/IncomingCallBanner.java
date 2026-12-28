package cn.autoplay.replacement;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.text.TextUtils;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/** 顶部来电横幅。按车机可用像素缩放，兼容 Android 4.4 的绘图接口。 */
final class IncomingCallBanner extends LinearLayout {
    private static final int WIDTH = 1104;
    private final float scale;
    private final TextView caller, number, status;
    private boolean connected;
    private final View divider;
    final Button answer, reject;

    IncomingCallBanner(Context context) {
        super(context);
        DisplayMetrics screen = getResources().getDisplayMetrics();
        scale = Math.min(1f, Math.min((screen.widthPixels - 24f) / WIDTH,
                Math.max(screen.widthPixels / 1600f, screen.heightPixels / 800f)));
        setOrientation(HORIZONTAL);
        setGravity(Gravity.CENTER_VERTICAL);
        GradientDrawable card = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{0xff202d43, 0xff141c2a, 0xff101621});
        card.setCornerRadius(px(34));
        card.setStroke(1, 0x547e97b6);
        setBackground(card);
        setPadding(px(28), 0, px(30), 0);

        ImageView avatar = new ImageView(context);
        avatar.setImageBitmap(avatar());
        addView(avatar, px(100), px(100));

        LinearLayout info = new LinearLayout(context);
        info.setOrientation(VERTICAL);
        info.setPadding(px(26), 0, px(24), 0);
        addView(info, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1));
        caller = label(41, Color.WHITE);
        caller.setTypeface(Typeface.DEFAULT_BOLD);
        info.addView(caller, LayoutParams.MATCH_PARENT, px(56));

        LinearLayout details = new LinearLayout(context);
        details.setGravity(Gravity.CENTER_VERTICAL);
        info.addView(details, LayoutParams.MATCH_PARENT, px(42));
        number = label(29, 0xffc7d5e9);
        number.setMaxWidth(px(264));
        number.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        details.addView(number);
        divider = new View(context);
        divider.setBackgroundColor(0x556e8fac);
        LayoutParams rule = new LayoutParams(Math.max(1, px(2)), px(24));
        rule.setMargins(px(18), 0, px(18), 0);
        details.addView(divider, rule);
        status = label(24, 0xff81dfc4);
        status.setText("CarPlay 来电");
        status.setCompoundDrawablePadding(px(10));
        status.setCompoundDrawablesWithIntrinsicBounds(new BitmapDrawable(getResources(), waveform()), null, null, null);
        details.addView(status);

        answer = action("接听", true, 0xff10b67d, 0xff068b60, 0xff08784e);
        reject = action("拒接", false, 0xfffc495e, 0xffdb283f, 0xffb32134);
        addView(answer, LayoutParams.WRAP_CONTENT, px(90));
        LayoutParams end = new LayoutParams(LayoutParams.WRAP_CONTENT, px(90));
        end.leftMargin = px(22);
        addView(reject, end);
    }

    int bannerWidth() { return px(WIDTH); }
    int bannerHeight() { return px(156); }
    int topMargin() { return px(18); }

    void setCaller(String name, String phone) {
        caller.setText(!name.isEmpty() ? name : !phone.isEmpty() ? phone : "未知来电");
        boolean both = !name.isEmpty() && !phone.isEmpty() && !name.equals(phone);
        number.setText(both ? phone : "");
        number.setVisibility(both ? VISIBLE : GONE);
        divider.setVisibility(number.getVisibility());
    }

    boolean isConnected() { return connected; }

    void showConnected() {
        connected = true;
        status.setText("通话中");
        answer.setVisibility(GONE);
        reject.setText("挂断");
        setActionsEnabled(true);
    }

    void setActionsEnabled(boolean enabled) {
        answer.setEnabled(enabled && !connected);
        reject.setEnabled(enabled);
        answer.setAlpha(enabled ? 1f : 0.55f);
        reject.setAlpha(enabled ? 1f : 0.55f);
    }

    private int px(int value) { return Math.round(value * scale); }

    private TextView label(int size, int color) {
        TextView view = new TextView(getContext());
        view.setTextColor(color);
        view.setTextSize(TypedValue.COMPLEX_UNIT_PX, px(size));
        view.setSingleLine();
        view.setEllipsize(TextUtils.TruncateAt.END);
        view.setIncludeFontPadding(false);
        view.setGravity(Gravity.CENTER_VERTICAL);
        return view;
    }

    private Button action(String title, boolean accept, int top, int bottom, int pressed) {
        Button button = new Button(getContext());
        button.setText(title);
        button.setTextSize(TypedValue.COMPLEX_UNIT_PX, px(33));
        button.setTypeface(Typeface.DEFAULT_BOLD);
        button.setTextColor(Color.WHITE);
        button.setIncludeFontPadding(false);
        button.setMinWidth(0);
        button.setGravity(Gravity.CENTER);
        button.setCompoundDrawablePadding(px(13));
        button.setCompoundDrawablesWithIntrinsicBounds(
                new BitmapDrawable(getResources(), handset(accept)), null, null, null);
        StateListDrawable states = new StateListDrawable();
        states.addState(new int[]{android.R.attr.state_pressed}, pill(pressed, pressed));
        states.addState(new int[]{android.R.attr.state_focused}, pill(top, pressed));
        states.addState(new int[0], pill(top, bottom));
        button.setBackground(states);
        button.setPadding(px(37), 0, px(37), 0);
        return button;
    }

    private GradientDrawable pill(int top, int bottom) {
        GradientDrawable shape = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{top, bottom});
        shape.setCornerRadius(px(45));
        return shape;
    }

    // Rasterize the small icons at the final size. VectorDrawable is unavailable on API 19.
    private Bitmap avatar() {
        Bitmap bitmap = Bitmap.createBitmap(px(100), px(100), Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bitmap);
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        // Keep the antialiased edge inside the bitmap on older software canvases.
        float size = bitmap.getWidth();
        float center = size / 2f;
        paint.setShader(new LinearGradient(size * .25f, 0, size * .75f, size,
                0xff81b5ff, 0xff3953bc, Shader.TileMode.CLAMP));
        canvas.drawCircle(center, center, center - .5f, paint);
        canvas.scale(size / 100f, size / 100f);
        paint.setShader(new LinearGradient(0, 21, 0, 88, Color.WHITE, 0xffc7d9ff, Shader.TileMode.CLAMP));
        canvas.drawCircle(50, 37, 17, paint);
        Path shoulders = new Path();
        shoulders.moveTo(19, 78);
        shoulders.cubicTo(20, 51, 80, 51, 81, 78);
        shoulders.cubicTo(73, 88, 27, 88, 19, 78);
        canvas.drawPath(shoulders, paint);
        return bitmap;
    }

    private Bitmap handset(boolean accept) {
        Bitmap bitmap = Bitmap.createBitmap(px(42), px(42), Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bitmap);
        canvas.scale(scale, scale);
        if (accept) canvas.rotate(-135, 21, 21);
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        paint.setColor(Color.WHITE);
        Path phone = new Path();
        phone.moveTo(2, 20);
        phone.cubicTo(10, 9, 32, 9, 40, 20);
        phone.quadTo(43, 24, 40, 27);
        phone.lineTo(35, 30);
        phone.quadTo(32, 32, 30, 29);
        phone.lineTo(28, 22);
        phone.quadTo(21, 19, 14, 22);
        phone.lineTo(12, 29);
        phone.quadTo(10, 32, 7, 30);
        phone.lineTo(2, 27);
        phone.quadTo(-1, 24, 2, 20);
        canvas.drawPath(phone, paint);
        return bitmap;
    }

    private Bitmap waveform() {
        Bitmap bitmap = Bitmap.createBitmap(px(26), px(28), Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bitmap);
        canvas.scale(scale, scale);
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        paint.setColor(0xff81dfc4);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeWidth(3);
        int x = 3;
        for (int h : new int[]{3, 8, 12, 6, 3}) {
            canvas.drawLine(x, 14 - h, x, 14 + h, paint);
            x += 5;
        }
        return bitmap;
    }
}
