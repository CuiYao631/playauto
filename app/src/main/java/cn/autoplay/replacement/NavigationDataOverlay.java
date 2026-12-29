package cn.autoplay.replacement;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.PixelFormat;
import android.os.Build;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.TextView;

/** 可拖动的导航指引。路口距离与整段路线的剩余里程分别显示。 */
final class NavigationDataOverlay implements AutoCloseable {
    static final String PREF_ENABLED = "navigation_data_overlay";
    private static final String X = "nav_data_x", Y = "nav_data_y";
    private final SharedPreferences prefs;
    private final Runnable dismiss;
    private final WindowManager wm;
    private final WindowManager.LayoutParams params;
    private final LinearLayout root;
    private final TurnIconView arrow;
    private final TextView headline, road, remaining;
    private String lastSnapshot = "";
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
        params = new WindowManager.LayoutParams(-2,
                -2, Build.VERSION.SDK_INT >= 26 ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                        : WindowManager.LayoutParams.TYPE_PHONE,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT);
        params.gravity = Gravity.TOP | Gravity.LEFT;
        params.x = prefs.getInt(X, pad);
        params.y = prefs.getInt(Y, Ui.dp(c, 92));
        root = new LinearLayout(c);
        root.setGravity(Gravity.CENTER_VERTICAL);
        root.setBackground(Ui.outlined(c, 0xf5101c2b, 18, 0x505f85ac));
        root.setPadding(Ui.dp(c, 12), pad, 0, pad);
        root.setOnTouchListener(this::drag);
        arrow = new TurnIconView(c);
        int tile = Ui.dp(c, 72);
        root.addView(arrow, new LinearLayout.LayoutParams(tile, tile));
        LinearLayout lines = new LinearLayout(c);
        lines.setOrientation(LinearLayout.VERTICAL);
        lines.setPadding(Ui.dp(c, 14), 0, 0, 0);
        root.addView(lines, new LinearLayout.LayoutParams(0, -2, 1));
        headline = line(lines, 19, 0xffffffff, true);
        road = line(lines, 18, 0xffeef5ff, false);
        road.setPadding(0, Ui.dp(c, 2), 0, 0);
        remaining = line(lines, 14, 0xffafc6de, false);
        remaining.setPadding(0, Ui.dp(c, 4), 0, 0);
        // 大字体只扩展文字列，保持转向图和关闭按钮尺寸不变。
        int textWidth = Math.round(headline.getTextSize() * 206 / 19);
        params.width = Math.min(screenWidth - pad, Ui.dp(c, 146) + textWidth);
        TextView close = Ui.text(c, "×", 25, 0xffa8bbcf, false);
        close.setGravity(Gravity.CENTER);
        close.setContentDescription("关闭导航数据悬浮窗");
        close.setOnClickListener(v -> dismiss.run());
        root.addView(close, new LinearLayout.LayoutParams(Ui.dp(c, 48), Ui.dp(c, 48)));
        showStatus("等待导航数据");
    }

    private TextView line(LinearLayout parent, int size, int color, boolean bold) {
        TextView text = Ui.text(parent.getContext(), "", size, color, bold);
        text.setSingleLine(true);
        text.setIncludeFontPadding(false);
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

    void setContentVisible(boolean visible) {
        root.setVisibility(visible ? View.VISIBLE : View.INVISIBLE);
    }

    void setNavigation(NavigationText nav, long now) {
        if (!nav.shouldShow(now)) {
            showStatus("等待导航数据");
            return;
        }
        if (nav.isReplanning()) {
            showStatus("重新规划路线");
            return;
        }
        NavigationText.Guidance step = nav.guidance();
        String name = nav.roadName();
        if (nav.destinationReached() || name.isEmpty()) name = nav.destinationName();
        String summary = nav.destinationReached() ? "" : routeSummary(nav);
        if (step.meters < 0 && step.instruction.isEmpty()) {
            // 路名、里程、转向可能分包到达，不用直行代替尚未收到的方向。
            render(step.turn, name.isEmpty() ? "导航中" : name, "", summary);
        } else {
            render(step.turn, formatStep(step), name, summary);
        }
    }

    private void showStatus(String message) {
        render(Maneuver.UNKNOWN, message, "", "");
    }

    private static CharSequence formatStep(NavigationText.Guidance step) {
        if (step.meters < 0) return step.instruction;
        String number = NavigationText.distanceValue(step.meters);
        String amount = number + (step.meters < 1000 ? " 米" : " 公里");
        SpannableString title = new SpannableString(step.instruction.isEmpty()
                ? amount : amount + "  " + step.instruction);
        title.setSpan(new RelativeSizeSpan(1.6f), 0, number.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        title.setSpan(new RelativeSizeSpan(0.84f), number.length(), amount.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        if (!step.instruction.isEmpty()) {
            title.setSpan(new ForegroundColorSpan(0xff77c6ff), amount.length(), title.length(),
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        return title;
    }

    private static String routeSummary(NavigationText nav) {
        String distance = NavigationText.distance(nav.destinationDistance());
        int seconds = nav.destinationSeconds();
        // 长途行程省略秒数，避免小时、分钟和里程挤在一起被截断。
        String time = NavigationText.duration(seconds < 3600 ? seconds : seconds / 60 * 60);
        if (distance.isEmpty()) return time.isEmpty() ? "" : "剩余 " + time;
        return "剩余 " + distance + (time.isEmpty() ? "" : "  ·  " + time);
    }

    private void render(Maneuver turn, CharSequence title, String name, String summary) {
        String snapshot = turn.name() + " | " + title + " | " + name + " | " + summary;
        if (lastSnapshot.equals(snapshot)) return;
        lastSnapshot = snapshot;
        arrow.setManeuver(turn);
        headline.setText(title);
        road.setText(name);
        road.setVisibility(name.isEmpty() ? View.GONE : View.VISIBLE);
        remaining.setText(summary);
        remaining.setVisibility(summary.isEmpty() ? View.GONE : View.VISIBLE);
        Log.i("AutoPlayNavigation", "导航悬浮窗文字：" + snapshot);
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
