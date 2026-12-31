package cn.autoplay.replacement;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.drawable.ShapeDrawable;
import android.graphics.drawable.shapes.PathShape;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

/** 环境检测的概览和结果分组。原车版保留透明面板，标准版跟随主题。 */
final class EnvironmentPanel {
    private enum Icon { MIC, USB, VIDEO }

    private final MainActivity host;
    private final boolean vehicle = Ui.USE_WALLPAPER;
    private final boolean wide;
    private final int rowHeight;
    private final TextView[] microphoneChecks = new TextView[MicrophoneEffects.Feature.values().length];
    private final TextView hint;
    private final Score score;
    private final Button retry;
    private final Row microphone, usb, video;

    EnvironmentPanel(MainActivity host, LinearLayout parent, Runnable onRetry) {
        this.host = host;
        android.content.res.Configuration screen = host.getResources().getConfiguration();
        wide = screen.screenWidthDp >= (vehicle ? 1360 : 1120);
        boolean spacious = wide && screen.screenHeightDp >= 600;
        rowHeight = dp(spacious ? 144 : wide ? 106 : 80);
        int margin = dp(wide ? (vehicle ? 20 : 32) : 16);
        LinearLayout basic = Ui.card(host);
        basic.setPadding(margin, 0, margin, dp(wide ? 12 : 6));
        parent.addView(basic, -1, -2);

        LinearLayout summary = new LinearLayout(host);
        summary.setGravity(Gravity.CENTER_VERTICAL);
        summary.setMinimumHeight(dp(spacious ? 126 : wide ? 96 : 82));
        int size = dp(wide ? 80 : 56);
        score = new Score(host);
        score.setTextSize(wide ? 23 : 17);
        summary.addView(score, size, size);
        LinearLayout labels = new LinearLayout(host);
        labels.setOrientation(LinearLayout.VERTICAL);
        labels.setPadding(dp(wide ? 20 : 12), 0, dp(12), 0);
        labels.addView(Ui.text(host, "基础功能", wide ? (vehicle ? 30 : 26) : 21, Ui.TEXT, true));
        hint = Ui.text(host, "", wide ? (vehicle ? 20 : 17) : 15, Ui.TEXT_SECONDARY, false);
        hint.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        hint.setPadding(0, dp(4), 0, 0);
        labels.addView(hint);
        summary.addView(labels, new LinearLayout.LayoutParams(0, -2, 1));
        retry = Ui.button(host, "重新检测", false);
        retry.setTextSize(wide ? (vehicle ? 20 : 17) : 15);
        retry.setMinHeight(dp(wide ? 60 : 48));
        int buttonInset = dp(wide ? 30 : 14);
        retry.setPadding(buttonInset, dp(8), buttonInset, dp(8));
        retry.setCompoundDrawables(refreshIcon(), null, null, null);
        retry.setCompoundDrawablePadding(dp(wide ? 10 : 6));
        retry.setOnClickListener(view -> onRetry.run());
        summary.addView(retry);
        basic.addView(summary, -1, -2);
        divider(basic);

        // 麦克风和三项音效共用左栏。窄屏按阅读顺序排成一列。
        LinearLayout left = basic;
        LinearLayout right = basic;
        if (wide) {
            LinearLayout columns = new LinearLayout(host);
            basic.addView(columns, -1, -2);
            left = column(columns);
            verticalRule(columns, dp(26));
            right = column(columns);
        }
        microphone = primary(left, "麦克风", Icon.MIC);
        left.addView(microphoneSupport(), -1, -2);
        if (!wide) divider(basic);
        usb = primary(right, "USB 连接", Icon.USB);
        divider(right);
        video = primary(right, "视频解码", Icon.VIDEO);
    }

    private LinearLayout column(LinearLayout parent) {
        LinearLayout column = new LinearLayout(host);
        column.setOrientation(LinearLayout.VERTICAL);
        int gap = dp(vehicle ? 42 : 32);
        boolean first = parent.getChildCount() == 0;
        column.setPadding(first ? 0 : gap, 0, first ? gap : 0, 0);
        parent.addView(column, new LinearLayout.LayoutParams(0, -2, 1));
        return column;
    }

    private ShapeDrawable refreshIcon() {
        Path arrow = new Path();
        arrow.addArc(new RectF(3, 3, 21, 21), 10, 312);
        arrow.moveTo(19.5f, 1.75f);
        arrow.lineTo(19.5f, 7);
        arrow.lineTo(14, 7);
        ShapeDrawable icon = new ShapeDrawable(new PathShape(arrow, 24, 24));
        Paint paint = icon.getPaint();
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(2);
        paint.setStrokeJoin(Paint.Join.ROUND);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setColor(Ui.ACCENT);
        int size = dp(wide ? 24 : 18);
        icon.setBounds(0, 0, size, size);
        return icon;
    }

    boolean isShown() { return score.isShown(); }

    void checking() {
        score.show(-1);
        hint.setTextColor(Ui.TEXT_SECONDARY);
        hint.setText("正在检测麦克风、USB 连接和视频解码");
        retry.setEnabled(false);
    }

    void showBasicResults(SharedSettings.CheckResult mic, SharedSettings.CheckResult connection,
            SharedSettings.CheckResult decoder) {
        microphone.show(mic);
        usb.show(connection);
        video.show(decoder);
        int passed = (mic.ok ? 1 : 0) + (connection.ok ? 1 : 0) + (decoder.ok ? 1 : 0);
        score.show(passed);
        hint.setTextColor(passed == 3 ? Ui.SUCCESS : Ui.WARNING);
        hint.setText(passed == 3 ? "全部通过" : (3 - passed) + " 项待处理");
        retry.setEnabled(true);
    }

    private Row primary(LinearLayout parent, String label, Icon icon) {
        LinearLayout item = new LinearLayout(host);
        item.setGravity(Gravity.CENTER_VERTICAL);
        item.setMinimumHeight(rowHeight);
        item.setPadding(0, dp(10), 0, dp(10));
        int size = dp(wide ? 68 : 46);
        CheckIcon glyph = new CheckIcon(host, icon, size);
        item.addView(glyph, size, size);
        LinearLayout labels = new LinearLayout(host);
        labels.setOrientation(LinearLayout.VERTICAL);
        labels.setPadding(dp(wide ? 20 : 12), 0, dp(8), 0);
        item.addView(labels, new LinearLayout.LayoutParams(0, -2, 1));
        labels.addView(Ui.text(host, label, wide ? (vehicle ? 26 : 22) : 18, Ui.TEXT, true));
        Row row = new Row(glyph);
        row.detail.setPadding(0, dp(wide ? 8 : 4), 0, 0);
        labels.addView(row.detail, -1, -2);
        item.addView(row.badge, -2, -2);
        parent.addView(item, -1, -2);
        return row;
    }

    private LinearLayout microphoneSupport() {
        LinearLayout strip = new LinearLayout(host);
        strip.setGravity(Gravity.CENTER_VERTICAL);
        strip.setMinimumHeight(wide ? rowHeight : dp(72));
        strip.setPadding(0, 0, 0, wide ? 0 : dp(10));
        int size = wide ? (vehicle ? 19 : 17) : 14;
        for (MicrophoneEffects.Feature feature : MicrophoneEffects.Feature.values()) {
            if (strip.getChildCount() > 0) verticalRule(strip, wide ? rowHeight / 4 : dp(10));
            LinearLayout cell = new LinearLayout(host);
            cell.setOrientation(LinearLayout.VERTICAL);
            cell.setGravity(Gravity.CENTER_HORIZONTAL);
            cell.addView(Ui.text(host, feature.title, size, Ui.TEXT, false), -2, -2);
            TextView state = Ui.text(host, "", size, Ui.TEXT_SECONDARY, false);
            state.setPadding(0, dp(wide ? 8 : 3), 0, 0);
            cell.addView(state, -2, -2);
            strip.addView(cell, new LinearLayout.LayoutParams(0, -2, 1));
            microphoneChecks[feature.ordinal()] = state;
        }
        return strip;
    }

    void showMicrophoneSupport(MicrophoneEffects.Feature feature, boolean supported) {
        TextView state = microphoneChecks[feature.ordinal()];
        state.setText(supported ? "支持" : "不支持");
        state.setTextColor(supported ? Ui.SUCCESS : Ui.TEXT_SECONDARY);
    }

    private int dp(int value) { return Ui.dp(host, value); }

    private void divider(LinearLayout parent) {
        View rule = new View(host);
        rule.setBackgroundColor(Ui.DIVIDER);
        parent.addView(rule, -1, Math.max(1, dp(1)));
    }

    private void verticalRule(LinearLayout parent, int inset) {
        View rule = new View(host);
        rule.setBackgroundColor(Ui.DIVIDER);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(dp(1), -1);
        params.topMargin = params.bottomMargin = inset;
        parent.addView(rule, params);
    }

    private final class Row {
        final TextView badge;
        final TextView detail;
        private final CheckIcon glyph;

        private Row(CheckIcon glyph) {
            this.glyph = glyph;
            int size = wide ? (vehicle ? 20 : 17) : 15;
            badge = Ui.text(host, "", size + 1, Ui.TEXT_SECONDARY, true);
            badge.setCompoundDrawablePadding(dp(9));
            detail = Ui.text(host, "", size, Ui.TEXT_SECONDARY, false);
            status("检测中", Ui.TEXT_SECONDARY);
        }

        private void status(String state, int color) {
            badge.setText(state);
            badge.setTextColor(color);
            badge.setCompoundDrawablesWithIntrinsicBounds(Ui.oval(color, dp(8)), null, null, null);
            glyph.setStatus(color);
        }

        private void show(SharedSettings.CheckResult result) {
            status(result.label, result.ok ? Ui.SUCCESS : Ui.WARNING);
            detail.setText(result.text);
        }
    }

    /** 计数只覆盖基础功能，三个弧段各对应一项。 */
    private static final class Score extends TextView {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF bounds = new RectF();
        private int passed;

        Score(Context context) {
            super(context);
            setGravity(Gravity.CENTER);
            setTextColor(Ui.TEXT);
            setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
            setIncludeFontPadding(false);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeWidth(Ui.dp(context, 4));
        }

        void show(int value) {
            passed = value;
            setText(value < 0 ? "…" : value + "/3");
            setContentDescription(value < 0 ? "检测中" : "基础功能 3 项中通过 " + value + " 项");
            invalidate();
        }

        @Override protected void onDraw(Canvas canvas) {
            float inset = paint.getStrokeWidth();
            bounds.set(inset, inset, getWidth() - inset, getHeight() - inset);
            for (int i = 0; i < 3; i++) {
                paint.setColor(passed < 0 ? Ui.DIVIDER : i < passed ? Ui.SUCCESS : Ui.WARNING);
                canvas.drawArc(bounds, -84 + i * 120, 108, false, paint);
            }
            super.onDraw(canvas);
        }
    }

    private static final class CheckIcon extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();

        CheckIcon(Context context, Icon icon, int size) {
            super(context);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeJoin(Paint.Join.ROUND);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setColor(Ui.TEXT_SECONDARY);
            switch (icon) {
                case MIC:
                    path.addRoundRect(new RectF(9, 2, 15, 14), 3, 3, Path.Direction.CW);
                    path.moveTo(5, 10);
                    path.arcTo(new RectF(5, 4, 19, 18), 180, -180, false);
                    path.moveTo(12, 18); path.lineTo(12, 22);
                    path.moveTo(8, 22); path.lineTo(16, 22);
                    break;
                case USB:
                    path.moveTo(12, 21); path.lineTo(12, 3);
                    path.moveTo(9, 6); path.lineTo(12, 2); path.lineTo(15, 6);
                    path.moveTo(12, 17); path.lineTo(6, 13); path.lineTo(6, 10);
                    path.addCircle(6, 9, 1.5f, Path.Direction.CW);
                    path.moveTo(12, 14); path.lineTo(18, 10); path.lineTo(18, 8);
                    path.addRect(17, 6, 19, 8, Path.Direction.CW);
                    path.addCircle(12, 20, 2, Path.Direction.CW);
                    break;
                case VIDEO:
                    path.addRoundRect(new RectF(2, 3, 22, 18), 2, 2, Path.Direction.CW);
                    path.moveTo(8, 21); path.lineTo(16, 21);
                    path.moveTo(10, 7); path.lineTo(15, 10.5f); path.lineTo(10, 14); path.close();
                    break;
            }
            // 旧版 Android 放大画布会模糊路径，直接按目标像素绘制。
            float inset = size * 0.21f;
            float scale = (size - 2 * inset) / 24f;
            Matrix transform = new Matrix();
            transform.setScale(scale, scale);
            transform.postTranslate(inset, inset);
            path.transform(transform);
            paint.setStrokeWidth(1.65f * scale);
        }

        void setStatus(int color) {
            paint.setColor(color);
            setBackground(Ui.rounded((color & 0x00FFFFFF) | 0x20000000, Ui.dp(getContext(), 36)));
            invalidate();
        }

        @Override protected void onDraw(Canvas canvas) {
            canvas.drawPath(path, paint);
        }
    }
}
