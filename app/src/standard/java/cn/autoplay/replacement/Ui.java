package cn.autoplay.replacement;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Build;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

final class Ui {
    static final boolean USE_WALLPAPER = false;
    static final String BOX_SETTINGS = "关于盒子";
    static final String BOX_ERROR = "设备连接失败";
    static final String BOX_WAIT = "正在连接设备";
    static final String BOX_IDLE = "设备未连接";
    static final int BAR_TEXT = 0xFFF5F5F6, BAR_IDLE = 0xFF999CA2, BAR_HIGHLIGHT = 0xFF9AC8FF,
            BAR_CONTROL = 0xFF131416, BAR_SUCCESS = 0xFF73DB98, BAR_WARNING = 0xFFF5C371, BAR_ERROR = 0xFFFF929B;
    static int promptSize(boolean wide) { return wide ? 17 : 14; }

    // Palette is swapped by applyTheme(); views read it when they are built.
    static int BACKGROUND;
    static int CARD;
    static int TEXT;
    static int TEXT_SECONDARY;
    static int TEXT_DISABLED;
    static int ACCENT;
    static int ACCENT_SOFT;
    static int CONTROL;
    static int CONTROL_BORDER;
    static int ON_ACCENT;
    static int DIVIDER;
    static int WARNING;
    static int ERROR;
    static int IDLE;
    static int HIGHLIGHT;
    static int SUCCESS;
    static int RIPPLE;
    static int BG_TOP;
    static int BG_BOTTOM;

    static {
        applyTheme(false);
    }

    private Ui() {
    }

    static void applyTheme(boolean dark) {
        if (dark) {
            BACKGROUND = 0xFF080808;
            CARD = 0xFF131417;
            TEXT = 0xFFF5F5F5;
            TEXT_SECONDARY = 0xFFB3B3B3;
            ACCENT = 0xFF80B8FF;
            ACCENT_SOFT = 0xFF242424;
            CONTROL = 0xFF202226;
            CONTROL_BORDER = 0xFF3D3D3D;
            ON_ACCENT = 0xFF080808;
            DIVIDER = 0xFF2B2D32;
            WARNING = 0xFFFBC471;
            ERROR = 0xFFFF929E;
            IDLE = 0xFF909090;
            TEXT_DISABLED = 0xFF909090;
            SUCCESS = 0xFF67DCB2;
            HIGHLIGHT = 0xFF68DAFE;
            RIPPLE = 0x22FFFFFF;
            BG_TOP = 0xFF000000;
            BG_BOTTOM = 0xFF000000;
        } else {
            BACKGROUND = 0xFFEDF3FA;
            CARD = 0xFFFFFFFF;
            TEXT = 0xFF10223A;
            TEXT_SECONDARY = 0xFF53637B;
            TEXT_DISABLED = 0xFF637792;
            ACCENT = 0xFF175ABA;
            ACCENT_SOFT = 0xFFE3EEFF;
            CONTROL = 0xFFE5EFFC;
            CONTROL_BORDER = 0xFFAFC6E6;
            ON_ACCENT = 0xFFFFFFFF;
            DIVIDER = 0xFFDDE6F1;
            WARNING = 0xFFB45309;
            ERROR = 0xFFB42318;
            IDLE = 0xFF637792;
            SUCCESS = 0xFF13785D;
            HIGHLIGHT = 0xFF176B9D;
            RIPPLE = 0x14000000;
            BG_TOP = 0xFFF5F9FE;
            BG_BOTTOM = 0xFFE7EFF9;
        }
    }

    static GradientDrawable pageBackground() {
        return new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{BG_TOP, BG_BOTTOM});
    }

    static GradientDrawable glow(int color, int alpha, float radiusPx) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setGradientType(GradientDrawable.RADIAL_GRADIENT);
        drawable.setGradientRadius(radiusPx);
        drawable.setColors(new int[]{(color & 0x00FFFFFF) | (alpha << 24), color & 0x00FFFFFF});
        return drawable;
    }

    static GradientDrawable oval(int color, int sizePx) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setShape(GradientDrawable.OVAL);
        drawable.setColor(color);
        drawable.setSize(sizePx, sizePx);
        return drawable;
    }

    /** A pill used for the floating controls. */
    static void floating(View view, float radiusDp) {
        Context context = view.getContext();
        GradientDrawable background = rounded(CONTROL, dp(context, radiusDp));
        background.setStroke(dp(context, 1), CONTROL_BORDER);
        view.setBackground(background);
        if (Build.VERSION.SDK_INT >= 21) view.setElevation(0);
    }

    static int dp(Context context, float value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }

    static GradientDrawable rounded(int color, float radiusPx) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(color);
        drawable.setCornerRadius(radiusPx);
        return drawable;
    }

    static GradientDrawable outlined(Context context, int color, float radiusDp, int border) {
        GradientDrawable drawable = rounded(color, dp(context, radiusDp));
        drawable.setStroke(dp(context, 1), border);
        return drawable;
    }

    static void surfaceButton(View view) {
        Context context = view.getContext();
        view.setBackground(ripple(RIPPLE, outlined(context, CONTROL, 14, DIVIDER), null));
    }

    static LinearLayout card(Context context) {
        LinearLayout card = new LinearLayout(context);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(outlined(context, CARD, 18, DIVIDER));
        if (Build.VERSION.SDK_INT >= 21) {
            card.setClipToOutline(true);
            card.setElevation(0);
        }
        card.setPadding(dp(context, 1), dp(context, 1), dp(context, 1), dp(context, 1));
        return card;
    }

    static TextView text(Context context, CharSequence value, float sp, int color, boolean bold) {
        TextView view = new TextView(context);
        view.setText(value);
        view.setTextSize(sp * fontScale(context));
        view.setTextColor(color);
        if (bold) {
            view.setTypeface(Typeface.DEFAULT_BOLD);
        }
        return view;
    }

    private static float fontScale(Context context) {
        int size = context.getSharedPreferences("MainActivity", Context.MODE_PRIVATE).getInt("font_size", 0);
        return size == 1 ? 1.15f : size == 2 ? 1.3f : 1f;
    }

    static Button button(Context context, String label, boolean primary) {
        return button(context, label, primary ? ON_ACCENT : ACCENT,
                primary ? ACCENT : ACCENT_SOFT, primary ? 0x330F2138 : RIPPLE);
    }

    static Button button(Context context, String label, int textColor, int fill, int rippleColor) {
        Button button = new Button(context);
        button.setText(label);
        button.setAllCaps(false);
        button.setTextSize(14 * fontScale(context));
        button.setTypeface(Typeface.DEFAULT_BOLD);
        button.setTextColor(textColor);
        if (Build.VERSION.SDK_INT >= 21) button.setStateListAnimator(null);
        button.setMinHeight(dp(context, 48));
        button.setMinimumHeight(dp(context, 48));
        button.setMinWidth(0);
        button.setMinimumWidth(0);
        button.setPadding(dp(context, 16), dp(context, 10), dp(context, 16), dp(context, 10));
        button.setBackground(ripple(rippleColor,
                rounded(fill, dp(context, 12)), null));
        return button;
    }

    static View divider(Context context) {
        View divider = new View(context);
        divider.setBackgroundColor(DIVIDER);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, Math.max(1, dp(context, 0.5f)));
        params.leftMargin = dp(context, 16);
        params.rightMargin = dp(context, 16);
        divider.setLayoutParams(params);
        return divider;
    }

    static void pressable(View row) {
        row.setBackground(ripple(RIPPLE,
                new ColorDrawable(CARD), null));
        row.setClickable(true);
        row.setFocusable(true);
    }

    static Drawable ripple(int color, Drawable content, Drawable mask) {
        if (Build.VERSION.SDK_INT >= 21) {
            return new RippleDrawable(ColorStateList.valueOf(color), content, mask);
        }
        StateListDrawable states = new StateListDrawable();
        states.addState(new int[]{android.R.attr.state_pressed}, new ColorDrawable(color));
        states.addState(new int[]{android.R.attr.state_focused}, new ColorDrawable(color));
        states.addState(new int[0], content == null
                ? new ColorDrawable(android.graphics.Color.TRANSPARENT) : content);
        return states;
    }
}
