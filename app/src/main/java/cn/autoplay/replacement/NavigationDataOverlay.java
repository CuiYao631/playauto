package cn.autoplay.replacement;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.PixelFormat;
import android.os.Build;
import android.text.TextUtils;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.TextView;

/** 仪表导航调试窗口，仅显示导航指引和当前歌词。 */
final class NavigationDataOverlay implements AutoCloseable {
    static final String PREF_ENABLED = "navigation_data_overlay";
    private static final String X = "nav_data_x", Y = "nav_data_y";
    private final SharedPreferences prefs;
    private final Runnable dismiss;
    private final WindowManager wm;
    private final WindowManager.LayoutParams params;
    private final LinearLayout root;
    private final TurnIconView arrow;
    private final TextView primary, secondary, lyric, waiting;
    private final int screenWidth, screenHeight;
    private float dx, dy;
    private boolean showing;

    NavigationDataOverlay(Context c, SharedPreferences prefs, Runnable dismiss) {
        this.prefs = prefs;
        this.dismiss = dismiss;
        wm = (WindowManager) c.getSystemService(Context.WINDOW_SERVICE);
        DisplayMetrics m = c.getResources().getDisplayMetrics();
        screenWidth = m.widthPixels;
        screenHeight = m.heightPixels;
        int pad = Ui.dp(c, 10);
        params = new WindowManager.LayoutParams(Math.min(Ui.dp(c, 348), screenWidth - pad),
                -2, Build.VERSION.SDK_INT >= 26 ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                        : WindowManager.LayoutParams.TYPE_PHONE,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT);
        params.gravity = Gravity.TOP | Gravity.LEFT;
        params.x = prefs.getInt(X, pad);
        params.y = prefs.getInt(Y, Ui.dp(c, 92));
        root = new LinearLayout(c);
        root.setGravity(Gravity.CENTER_VERTICAL);
        root.setBackground(Ui.rounded(0xe6151b23, Ui.dp(c, 10)));
        root.setPadding(pad, 0, 0, 0);
        root.setOnTouchListener(this::drag);
        arrow = new TurnIconView(c);
        root.addView(arrow, new LinearLayout.LayoutParams(Ui.dp(c, 42), Ui.dp(c, 42)));
        LinearLayout lines = new LinearLayout(c);
        lines.setOrientation(LinearLayout.VERTICAL);
        lines.setPadding(pad, pad, 0, pad);
        root.addView(lines, new LinearLayout.LayoutParams(0, -2, 1));
        primary = line(lines, 17, 0xffffffff, true);
        secondary = line(lines, 14, 0xffbeccdc, false);
        lyric = line(lines, 15, 0xff94d5ff, false);
        waiting = line(lines, 15, 0xffbeccdc, false);
        waiting.setText("等待导航或歌词数据");
        TextView close = Ui.text(c, "×", 24, 0xffe2eaf5, false);
        close.setGravity(Gravity.CENTER);
        close.setContentDescription("关闭导航数据悬浮窗");
        close.setOnClickListener(v -> dismiss.run());
        root.addView(close, new LinearLayout.LayoutParams(Ui.dp(c, 48), Ui.dp(c, 48)));
        setDashboardText("", "", Maneuver.STRAIGHT, false, "");
    }

    private TextView line(LinearLayout parent, int size, int color, boolean bold) {
        TextView text = Ui.text(parent.getContext(), "", size, color, bold);
        text.setSingleLine(true);
        text.setEllipsize(TextUtils.TruncateAt.END);
        parent.addView(text, new LinearLayout.LayoutParams(-1, -2));
        return text;
    }

    void show() {
        if (showing || wm == null) return;
        clamp();
        try {
            wm.addView(root, params);
            showing = true;
        } catch (RuntimeException unavailable) {
            Log.w("AutoPlayNavigation", "导航数据悬浮窗添加失败", unavailable);
        }
    }

    boolean isShowing() { return showing; }

    void setDashboardText(String first, String second, Maneuver turn, boolean navigating, String lyrics) {
        boolean showNav = navigating && (!first.isEmpty() || !second.isEmpty());
        arrow.setVisibility(showNav ? View.VISIBLE : View.GONE);
        if (showNav) arrow.setManeuver(turn);
        primary.setText(first);
        primary.setVisibility(showNav && !first.isEmpty() ? View.VISIBLE : View.GONE);
        secondary.setText(second);
        secondary.setVisibility(showNav && !second.isEmpty() ? View.VISIBLE : View.GONE);
        lyric.setText(lyrics);
        lyric.setVisibility(lyrics.isEmpty() ? View.GONE : View.VISIBLE);
        waiting.setVisibility(!showNav && lyrics.isEmpty() ? View.VISIBLE : View.GONE);
    }

    private void clamp() {
        params.x = Math.max(0, Math.min(screenWidth - params.width, params.x));
        params.y = Math.max(0, Math.min(screenHeight - Math.max(root.getHeight(),
                Ui.dp(root.getContext(), 100)), params.y));
    }

    private boolean drag(View view, MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                dx = event.getRawX() - params.x;
                dy = event.getRawY() - params.y;
                break;
            case MotionEvent.ACTION_MOVE:
                params.x = Math.round(event.getRawX() - dx);
                params.y = Math.round(event.getRawY() - dy);
                clamp();
                if (showing) {
                    try { wm.updateViewLayout(root, params); }
                    catch (RuntimeException unavailable) { dismiss.run(); }
                }
                break;
            case MotionEvent.ACTION_UP:
                prefs.edit().putInt(X, params.x).putInt(Y, params.y).apply();
                break;
        }
        return true;
    }

    @Override public void close() {
        if (!showing) return;
        showing = false;
        try { wm.removeViewImmediate(root); } catch (RuntimeException ignored) { }
    }
}
