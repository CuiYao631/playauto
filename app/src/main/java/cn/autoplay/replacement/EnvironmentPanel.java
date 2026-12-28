package cn.autoplay.replacement;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

/** 环境检测的概览和结果分组。原车版保留透明面板，标准版跟随主题。 */
final class EnvironmentPanel {
    enum Icon { MIC, USB, VIDEO, CAR, AUDIO }

    private final MainActivity host;
    private final boolean vehicle = Ui.USE_WALLPAPER;
    private final boolean wide;
    private final LinearLayout extras;
    private final TextView hint;
    private final Score score;
    private final Button retry;
    private final Row microphone, usb, video;

    EnvironmentPanel(MainActivity host, LinearLayout parent, Runnable onRetry) {
        this.host = host;
        wide = host.getResources().getConfiguration().screenWidthDp >= (vehicle ? 1360 : 1120);
        int margin = dp(vehicle ? 12 : 24);
        LinearLayout basic = Ui.card(host);
        basic.setPadding(margin, 0, margin, 0);
        parent.addView(basic, -1, -2);

        LinearLayout summary = new LinearLayout(host);
        summary.setGravity(Gravity.CENTER_VERTICAL);
        summary.setMinimumHeight(dp(wide ? (vehicle ? 94 : 112) : 82));
        int size = dp(wide ? 70 : 56);
        score = new Score(host);
        summary.addView(score, size, size);
        LinearLayout labels = new LinearLayout(host);
        labels.setOrientation(LinearLayout.VERTICAL);
        labels.setPadding(dp(wide ? 20 : 12), 0, dp(12), 0);
        TextView title = Ui.text(host, "基础功能", wide ? (vehicle ? 30 : 26) : 21, Ui.TEXT, true);
        labels.addView(title);
        hint = Ui.text(host, "", wide ? (vehicle ? 19 : 17) : 15, Ui.TEXT_SECONDARY, false);
        hint.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        hint.setPadding(0, dp(3), 0, 0);
        labels.addView(hint);
        summary.addView(labels, new LinearLayout.LayoutParams(0, -2, 1));
        retry = Ui.button(host, "重新检测", false);
        retry.setMinWidth(dp(wide ? 144 : 96));
        retry.setMinHeight(dp(vehicle && wide ? 58 : 48));
        retry.setOnClickListener(view -> onRetry.run());
        summary.addView(retry);
        basic.addView(summary, -1, -2);
        divider(basic);

        LinearLayout essentials = new LinearLayout(host);
        essentials.setOrientation(wide ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        essentials.setGravity(Gravity.CENTER_VERTICAL);
        basic.addView(essentials, -1, -2);
        microphone = primary(essentials, "麦克风", Icon.MIC);
        usb = primary(essentials, "USB 连接", Icon.USB);
        video = primary(essentials, "视频解码", Icon.VIDEO);

        LinearLayout caption = new LinearLayout(host);
        caption.setGravity(Gravity.CENTER_VERTICAL);
        caption.setMinimumHeight(dp(wide && !vehicle ? 66 : 48));
        caption.setPadding(dp(vehicle ? 12 : 4), 0, 0, 0);
        TextView optional = Ui.text(host, "可选功能", vehicle && wide ? 19 : 16, Ui.TEXT_SECONDARY, true);
        optional.setPadding(0, 0, dp(16), 0);
        caption.addView(optional, -2, -2);
        divider(caption);
        parent.addView(caption, -1, -2);
        extras = new LinearLayout(host);
        extras.setOrientation(wide ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        parent.addView(extras, -1, -2);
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
        boolean first = parent.getChildCount() == 0;
        if (!first) {
            if (wide) {
                View rule = new View(host);
                rule.setBackgroundColor(Ui.DIVIDER);
                parent.addView(rule, dp(1), dp(62));
            } else {
                divider(parent);
            }
        }
        LinearLayout item = new LinearLayout(host);
        item.setGravity(Gravity.CENTER_VERTICAL);
        item.setMinimumHeight(dp(wide ? (vehicle ? 116 : 134) : 78));
        item.setPadding(!first && wide ? dp(24) : 0, dp(8), wide ? dp(12) : 0, dp(8));
        int size = dp(wide ? 56 : 44);
        CheckIcon glyph = new CheckIcon(host, icon);
        glyph.setStatus(Ui.TEXT_SECONDARY);
        item.addView(glyph, size, size);
        LinearLayout labels = new LinearLayout(host);
        labels.setOrientation(LinearLayout.VERTICAL);
        labels.setPadding(dp(wide ? 16 : 12), 0, 0, 0);
        item.addView(labels, new LinearLayout.LayoutParams(0, -2, 1));
        LinearLayout line = new LinearLayout(host);
        line.setGravity(Gravity.CENTER_VERTICAL);
        TextView name = Ui.text(host, label, wide ? (vehicle ? 24 : 21) : 18, Ui.TEXT, true);
        name.setPadding(0, 0, dp(14), 0);
        line.addView(name, -2, -2);
        Row row = new Row(glyph);
        line.addView(row.badge, -2, -2);
        labels.addView(line, -1, -2);
        row.detail.setPadding(0, dp(6), 0, 0);
        labels.addView(row.detail, -1, -2);
        parent.addView(item, wide ? new LinearLayout.LayoutParams(0, -2, 1)
                : new LinearLayout.LayoutParams(-1, -2));
        return row;
    }

    LinearLayout optionalGroup(Icon icon, String name) {
        LinearLayout group = Ui.card(host);
        int margin = dp(vehicle ? 12 : 22);
        group.setPadding(margin, 0, margin, 0);
        LinearLayout.LayoutParams params = wide
                ? new LinearLayout.LayoutParams(0, -2, 1)
                : new LinearLayout.LayoutParams(-1, -2);
        if (extras.getChildCount() > 0) {
            if (wide) params.leftMargin = dp(24);
            else params.topMargin = dp(12);
        }
        extras.addView(group, params);
        LinearLayout header = new LinearLayout(host);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setMinimumHeight(dp(vehicle ? 48 : 58));
        int size = dp(vehicle && wide ? 23 : 21);
        header.addView(new CheckIcon(host, icon), size, size);
        TextView heading = Ui.text(host, name, vehicle && wide ? 20 : 17, Ui.TEXT, true);
        heading.setPadding(dp(10), 0, 0, 0);
        header.addView(heading);
        group.addView(header, -1, -2);
        return group;
    }

    Row optionalRow(LinearLayout group, String label) {
        divider(group);
        LinearLayout line = new LinearLayout(host);
        line.setGravity(Gravity.CENTER_VERTICAL);
        line.setMinimumHeight(dp(vehicle ? 54 : 62));
        line.setPadding(0, dp(7), 0, dp(7));
        TextView name = Ui.text(host, label, vehicle && wide ? 18 : 16, Ui.TEXT, false);
        Row row = new Row(null);
        if (wide) {
            line.addView(name, dp(vehicle ? 142 : 126), -2);
            row.detail.setPadding(0, 0, dp(10), 0);
            line.addView(row.detail, new LinearLayout.LayoutParams(0, -2, 1));
        } else {
            LinearLayout labels = new LinearLayout(host);
            labels.setOrientation(LinearLayout.VERTICAL);
            labels.addView(name);
            labels.addView(row.detail);
            line.addView(labels, new LinearLayout.LayoutParams(0, -2, 1));
        }
        line.addView(row.badge, -2, -2);
        group.addView(line, -1, -2);
        return row;
    }

    private int dp(int value) { return Ui.dp(host, value); }

    private void divider(LinearLayout parent) {
        View rule = new View(host);
        rule.setBackgroundColor(Ui.DIVIDER);
        parent.addView(rule, -1, Math.max(1, dp(1)));
    }

    final class Row {
        final TextView badge;
        final TextView detail;
        private final CheckIcon glyph;

        private Row(CheckIcon glyph) {
            this.glyph = glyph;
            boolean primary = glyph != null;
            int size = vehicle && wide ? 17 : 15;
            badge = Ui.text(host, "检测中", primary ? size + 2 : size, Ui.TEXT_SECONDARY, primary);
            detail = Ui.text(host, "", primary ? size + 1 : size, Ui.TEXT_SECONDARY, false);
        }

        private void show(SharedSettings.CheckResult result) {
            show(result.label, result.ok ? Ui.SUCCESS : Ui.WARNING, result.text);
        }

        void show(String state, int color, String description) {
            if (!state.contentEquals(badge.getText()) || badge.getCurrentTextColor() != color) {
                badge.setText(state);
                badge.setTextColor(color);
                if (glyph != null) glyph.setStatus(color);
            }
            if (!description.contentEquals(detail.getText())) detail.setText(description);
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
            setTextSize(17);
            setTextColor(Ui.TEXT);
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

        CheckIcon(Context context, Icon icon) {
            super(context);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(1.8f);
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
                case CAR:
                    path.moveTo(3, 11); path.lineTo(6, 5); path.lineTo(18, 5); path.lineTo(21, 11);
                    path.addRoundRect(new RectF(2, 11, 22, 18), 2, 2, Path.Direction.CW);
                    path.moveTo(5, 18); path.lineTo(5, 20);
                    path.moveTo(19, 18); path.lineTo(19, 20);
                    path.moveTo(6, 14.5f); path.lineTo(8, 14.5f);
                    path.moveTo(16, 14.5f); path.lineTo(18, 14.5f);
                    break;
                case AUDIO:
                    int[] heights = {3, 7, 4, 10, 6, 3};
                    for (int i = 0; i < heights.length; i++) {
                        path.moveTo(2 + i * 4, 12 - heights[i]);
                        path.lineTo(2 + i * 4, 12 + heights[i]);
                    }
                    break;
            }
        }

        void setStatus(int color) {
            paint.setColor(color);
            setBackground(Ui.rounded((color & 0x00FFFFFF) | 0x20000000, Ui.dp(getContext(), 32)));
            invalidate();
        }

        @Override protected void onDraw(Canvas canvas) {
            canvas.save();
            float inset = getBackground() == null ? 0 : getWidth() * 0.21f;
            canvas.translate(inset, inset);
            canvas.scale((getWidth() - inset * 2) / 24f, (getHeight() - inset * 2) / 24f);
            canvas.drawPath(path, paint);
            canvas.restore();
        }
    }
}
