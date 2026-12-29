package cn.autoplay.replacement;

import android.app.Dialog;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.drawable.ColorDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** 只显示当前连接，系统信息和报文历史保留在诊断日志中。 */
final class ConnectionDetailsDialog extends Dialog {
    private final boolean compact;
    private final Device box, phone;
    private final TextView firmware, wifi, bluetooth, transfer, call, siri;

    ConnectionDetailsDialog(CarPlayActivity host) {
        super(host);
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        setCanceledOnTouchOutside(true);
        Window window = getWindow();
        window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        window.setDimAmount(0.62f);
        int width = Math.min(dp(Ui.USE_WALLPAPER ? 980 : 900),
                host.getResources().getDisplayMetrics().widthPixels - dp(32));
        compact = width < dp(680);
        int gap = dp(compact ? 14 : 24);

        LinearLayout panel = layout(true);
        panel.setBackground(Ui.outlined(host, Ui.USE_WALLPAPER ? Ui.BACKGROUND : Ui.CARD,
                Ui.USE_WALLPAPER ? 5 : 22, Ui.DIVIDER));
        panel.setPadding(gap, dp(12), gap, gap);
        LinearLayout header = layout(false);
        header.addView(Ui.text(host, "连接详情", compact ? 21 : 25, Ui.TEXT, true), grow());
        TextView close = Ui.text(host, "×", 28, Ui.TEXT_SECONDARY, false);
        close.setGravity(Gravity.CENTER);
        close.setContentDescription("关闭");
        close.setFocusable(true);
        close.setBackground(Ui.ripple(Ui.RIPPLE, Ui.rounded(Ui.CONTROL, dp(Ui.USE_WALLPAPER ? 4 : 24)), null));
        close.setOnClickListener(v -> dismiss());
        header.addView(close, dp(48), dp(48));
        panel.addView(header, -1, -2);

        ScrollView scroll = new ScrollView(host);
        LinearLayout body = layout(true);
        body.setPadding(0, dp(16), 0, 0);
        scroll.addView(body);
        panel.addView(scroll, -1, -2);
        LinearLayout devices = layout(compact);
        body.addView(devices, -1, -2);
        box = new Device(devices, true);
        phone = new Device(devices, false);
        firmware = value(box.detail);
        wifi = value(phone.detail);
        rule(phone.detail, 18, 12);
        bluetooth = value(phone.detail);

        LinearLayout activity = layout(false);
        activity.setPadding(0, gap, 0, 0);
        body.addView(activity, -1, -2);
        transfer = metric(activity, "Wi-Fi 传输");
        rule(activity, 40, 0);
        call = metric(activity, "通话");
        rule(activity, 40, 0);
        siri = metric(activity, "Siri");
        setContentView(panel);
        window.setLayout(width, -2);
    }

    void update(BoxProtocolSession session, String version, int boxState, int phoneState,
            boolean wifiLinked, boolean bluetoothLinked) {
        boolean ready = boxState == ConnectionStatus.STATE_OK;
        boolean connected = phoneState == ConnectionStatus.STATE_OK;
        boolean pairing = session != null && session.isBluetoothPairing();
        boolean hasVersion = ready && !TextUtils.isEmpty(version);
        box.show(hasVersion ? BoxModel.fromFirmwareVersion(version).label : "—", boxState);
        firmware.setText(hasVersion ? "固件版本  " + version : "固件版本  —");
        String name = session == null ? "" : session.connectedPhoneName();
        phone.show(name.isEmpty() ? (connected ? "未获取名称" : "—") : name, phoneState);
        wifi.setText(wifiLinked ? "Wi-Fi 已连接" : "Wi-Fi 未连接");
        bluetooth.setText(pairing ? "蓝牙配对中" : bluetoothLinked ? "蓝牙已连接" : "蓝牙未连接");
        bluetooth.setTextColor(pairing ? Ui.ACCENT : Ui.TEXT_SECONDARY);
        boolean active = connected && session != null;
        transfer.setText(active ? session.wifiTransferLabel() : "—");
        transfer.setTextColor(active && session.wifiTransferDegraded() ? Ui.WARNING : Ui.TEXT);
        call.setText(active ? session.callStatusLabel() : "—");
        siri.setText(active ? session.siriStatusLabel() : "—");
    }

    private final class Device {
        final LinearLayout detail = layout(false);
        final TextView name, status;

        Device(LinearLayout parent, boolean isBox) {
            LinearLayout card = layout(true);
            card.setBackground(Ui.rounded(Ui.CONTROL, dp(Ui.USE_WALLPAPER ? 4 : 15)));
            int inset = dp(compact ? 14 : 20);
            card.setPadding(inset, inset, inset, inset);
            LinearLayout.LayoutParams params = compact ? new LinearLayout.LayoutParams(-1, -2) : grow();
            if (!isBox) {
                if (compact) params.topMargin = dp(12);
                else params.leftMargin = dp(16);
            }
            parent.addView(card, params);

            LinearLayout head = layout(false);
            head.addView(new DeviceIcon(getContext(), isBox), dp(28), dp(28));
            TextView label = Ui.text(getContext(), isBox ? "盒子" : "手机", 17, Ui.TEXT_SECONDARY, true);
            label.setPadding(dp(9), 0, 0, 0);
            head.addView(label, grow());
            status = Ui.text(getContext(), "", 16, Ui.TEXT, true);
            status.setCompoundDrawablePadding(dp(7));
            head.addView(status);
            card.addView(head, -1, -2);
            name = Ui.text(getContext(), "", compact ? 22 : 26, Ui.TEXT, true);
            name.setSingleLine();
            name.setEllipsize(TextUtils.TruncateAt.END);
            name.setPadding(0, dp(compact ? 8 : 16), 0, dp(6));
            card.addView(name, -1, -2);
            card.addView(detail, -1, -2);
        }

        void show(String title, int state) {
            name.setText(title);
            int color = state == ConnectionStatus.STATE_OK ? Ui.SUCCESS
                    : state == ConnectionStatus.STATE_ERROR ? Ui.ERROR
                    : state == ConnectionStatus.STATE_WAIT ? Ui.ACCENT : Ui.TEXT_SECONDARY;
            status.setText(CarPlayActivity.connectionStateLabel(state));
            status.setTextColor(color);
            status.setCompoundDrawablesWithIntrinsicBounds(Ui.oval(color, dp(8)), null, null, null);
        }
    }

    private TextView value(LinearLayout parent) {
        TextView value = Ui.text(getContext(), "", compact ? 15 : 16, Ui.TEXT_SECONDARY, false);
        parent.addView(value, -2, -2);
        return value;
    }

    private TextView metric(LinearLayout parent, String label) {
        LinearLayout group = layout(true);
        group.setGravity(Gravity.CENTER_HORIZONTAL);
        group.addView(Ui.text(getContext(), label, compact ? 14 : 16, Ui.TEXT_SECONDARY, false), -2, -2);
        TextView value = Ui.text(getContext(), "", compact ? 17 : 20, Ui.TEXT, true);
        value.setPadding(0, dp(5), 0, 0);
        group.addView(value, -2, -2);
        parent.addView(group, grow());
        return value;
    }

    private void rule(LinearLayout parent, int height, int margin) {
        View rule = new View(getContext());
        rule.setBackgroundColor(margin > 0 ? Ui.CONTROL_BORDER : Ui.DIVIDER);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(Math.max(1, dp(1)), dp(height));
        params.leftMargin = params.rightMargin = dp(margin);
        parent.addView(rule, params);
    }

    private LinearLayout layout(boolean vertical) {
        LinearLayout view = new LinearLayout(getContext());
        view.setOrientation(vertical ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
        if (!vertical) view.setGravity(Gravity.CENTER_VERTICAL);
        return view;
    }

    private int dp(int value) { return Ui.dp(getContext(), value); }
    private static LinearLayout.LayoutParams grow() { return new LinearLayout.LayoutParams(0, -2, 1); }

    private static final class DeviceIcon extends View {
        private final boolean box;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF frame = new RectF();

        DeviceIcon(Context context, boolean box) {
            super(context);
            this.box = box;
            paint.setColor(Ui.ACCENT);
            paint.setStrokeWidth(1.8f);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStyle(Paint.Style.STROKE);
        }

        @Override protected void onDraw(Canvas canvas) {
            canvas.save();
            canvas.scale(getWidth() / 28f, getHeight() / 28f);
            if (box) {
                frame.set(2, 5, 26, 23);
                canvas.drawRoundRect(frame, 4, 4, paint);
                canvas.drawLine(2, 15, 26, 15, paint);
                canvas.drawPoint(7, 19, paint);
                canvas.drawLine(17, 19, 21, 19, paint);
            } else {
                frame.set(6, 2, 22, 26);
                canvas.drawRoundRect(frame, 4, 4, paint);
                canvas.drawLine(12, 5, 16, 5, paint);
                canvas.drawLine(12, 22.5f, 16, 22.5f, paint);
            }
            canvas.restore();
        }
    }
}
