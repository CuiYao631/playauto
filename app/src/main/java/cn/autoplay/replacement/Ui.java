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
    static final int STATE_IDLE = 0;
    static final int STATE_OK = 1;
    static final int STATE_WAIT = 2;
    static final int STATE_ERROR = 3;

    static final int BACKGROUND = 0xFF101B28;
    static final int CARD = android.graphics.Color.TRANSPARENT;
    static final int TEXT = 0xFFEAF3FF;
    static final int TEXT_SECONDARY = 0xFFB0C6DC;
    static final int ACCENT = 0xFFFFA451;
    static final int ACCENT_SOFT = 0x663D5064;
    static final int CONTROL = 0xFF203348;
    static final int CONTROL_BORDER = 0xFF50677B;
    static final int ON_ACCENT = 0xFF101B28;
    static final int DIVIDER = 0x664D708A;
    static final int WARNING = 0xFFFBC471;
    static final int ERROR = 0xFFFF929E;
    static final int IDLE = 0xFF909090;
    static final int TEXT_DISABLED = 0xFF909090;
    static final int SUCCESS = 0xFF67DCB2;
    static final int HIGHLIGHT = 0xFF68DAFE;
    static final int RIPPLE = 0x22FFFFFF;
    static final int BG_TOP = 0xFF101C29;
    static final int BG_BOTTOM = 0xFF101C29;

    private Ui() {
    }

    static Drawable wallpaperTint() {
        return new ColorDrawable(0x3307111D);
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
        view.setBackground(ripple(RIPPLE, outlined(context, CONTROL, 4, DIVIDER), null));
    }

    static LinearLayout card(Context context) {
        LinearLayout card = new LinearLayout(context);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(rounded(CARD, 0));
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
        button.setTextSize(17 * fontScale(context));
        button.setTypeface(Typeface.DEFAULT_BOLD);
        button.setTextColor(textColor);
        if (Build.VERSION.SDK_INT >= 21) button.setStateListAnimator(null);
        button.setMinHeight(dp(context, 48));
        button.setMinimumHeight(dp(context, 48));
        button.setMinWidth(0);
        button.setMinimumWidth(0);
        button.setPadding(dp(context, 16), dp(context, 10), dp(context, 16), dp(context, 10));
        button.setBackground(ripple(rippleColor,
                rounded(fill, dp(context, 4)), null));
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

    /** Maps a free-form status message to the new state; unknown messages keep the current one. */
    interface Classifier {
        int classify(String message, int current);
    }

    static int classifyBox(String message, int current) {
        // 音频、图标、视频解码都是「链路已建立」之后的功能问题，
        // 拔插盒子也无法解决，不能据此把首页判定成「CarPlay初始化失败」。
        if (message.contains("音频") || message.contains("图标") || message.contains("解码")) {
            return current;
        }
        if (containsAny(message, "失败", "未通过", "无效", "异常", "未响应", "未加载", "已中断", "无法绑定")) {
            return STATE_ERROR;
        }
        if (containsAny(message, "未连接", "已断开", "未检测到支持的 USB 设备", "USB 设备已拔出")) {
            return STATE_IDLE;
        }
        if (containsAny(message, "握手完成", "Legacy CMD_OPEN", "视频帧")) {
            return STATE_OK;
        }
        if (containsAny(message, "等待", "USB 通道已建立", "重发", "已发送", "正在")) {
            return STATE_WAIT;
        }
        return current;
    }

    static int classifyPhone(String message, int current) {
        if (message.contains("麦克风") && !message.contains("失败")) {
            return current;
        }
        if (containsAny(message, "失败", "异常")) {
            return STATE_ERROR;
        }
        if (containsAny(message, "未连接", "已断开", "等待手机连接", "等待盒子状态", "没有已配对手机")) {
            return STATE_IDLE;
        }
        if (containsAny(message, "已连接", "工作中")) {
            return STATE_OK;
        }
        if (containsAny(message, "等待", "已检测到", "唤醒", "连接阶段", "正在连接手机")) {
            return STATE_WAIT;
        }
        return current;
    }

    private static boolean containsAny(String message, String... keywords) {
        for (String keyword : keywords) {
            if (message.contains(keyword)) {
                return true;
            }
        }
        return false;
    }

    /** Off-screen holder of the latest status message; the UI only shows its state as an icon. */
    static final class StatusText extends TextView {
        private final Classifier classifier;
        private int state = STATE_IDLE;
        private Runnable onChange;

        StatusText(Context context, Classifier classifier) {
            super(context);
            this.classifier = classifier;
        }

        void setOnChange(Runnable onChange) {
            this.onChange = onChange;
        }

        int getState() {
            return state;
        }

        @Override
        public void setText(CharSequence text, BufferType type) {
            super.setText(text, type);
            if (classifier == null) {
                return;
            }
            state = classifier.classify(text == null ? "" : text.toString(), state);
            if (onChange != null) {
                onChange.run();
            }
        }
    }
}
