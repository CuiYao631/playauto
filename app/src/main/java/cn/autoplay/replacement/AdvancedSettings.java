package cn.autoplay.replacement;

import android.app.AlertDialog;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.drawable.ShapeDrawable;
import android.graphics.drawable.shapes.PathShape;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.TextView;

import static android.view.ViewGroup.LayoutParams.MATCH_PARENT;
import static android.view.ViewGroup.LayoutParams.WRAP_CONTENT;

/** Shared advanced page. USB callbacks only update the two live connection fields. */
final class AdvancedSettings {
    private final MainActivity host;
    private final boolean paired;
    private final int gap;
    private final int inset;
    private final int titleSize;
    private final int bodySize;
    private final TextView rootStatus, usbPermission, channel;
    private final java.util.List<Runnable> voiceChecks = new java.util.ArrayList<>(2);

    AdvancedSettings(SharedSettings settings) {
        host = settings.host;
        Configuration config = host.getResources().getConfiguration();
        paired = config.screenWidthDp >= (Ui.USE_WALLPAPER ? 780 : 700)
                && config.fontScale <= 1.3f;
        boolean spacious = paired && config.screenHeightDp >= 620 && config.screenWidthDp >= 1120;
        boolean compact = config.screenHeightDp < 520;
        gap = dp(spacious ? 22 : compact ? 8 : 14);
        inset = dp(spacious ? 24 : compact ? 12 : 16);
        titleSize = spacious ? (Ui.USE_WALLPAPER ? 26 : 22) : 20;
        bodySize = spacious ? (Ui.USE_WALLPAPER ? 22 : 18) : (Ui.USE_WALLPAPER ? 18 : 16);

        LinearLayout root = panel("Root 授权状态", Icon.SHIELD);
        rootStatus = field(root, "本次运行");
        boolean system = (host.getApplicationInfo().flags
                & (ApplicationInfo.FLAG_SYSTEM | ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0;
        field(root, "系统应用身份").setText(system ? "是" : "否");
        action(root, "申请 Root 权限", host::showRootPermissionRequest);

        LinearLayout usb = panel("USB 权限状态", Icon.USB);
        usbPermission = field(usb, "USB 管理权限");
        channel = field(usb, "当前通道");
        action(usb, "连接详情", host::showConnectionDetails);

        LinearLayout list = settings.list;
        list.setPadding(0, gap, 0, 0);
        addPair(list, root, usb);
        LinearLayout heading = horizontal();
        heading.setPadding(0, gap, 0, gap / 2);
        heading.addView(heading("原车语音", Icon.MIC), settings.grow());
        heading.addView(Ui.text(host, "更改需 Root 权限", bodySize - 2, Ui.TEXT_SECONDARY, false));
        list.addView(heading);
        addPair(list,
                voiceRow(settings, "禁用语音按键唤醒", VehicleVoiceControl.KEY_PACKAGE,
                        "禁用后，原车语音按键广播不再通过此应用拉起语音助理。"
                                + "不会自动将语音按键绑定到 PlayAuto；语音助理的唤醒词可能仍可使用。"),
                voiceRow(settings, "禁用原车语音助理", VehicleVoiceControl.ASSISTANT_PACKAGE,
                        "禁用后，原车语音助理及其唤醒引擎不可用，语音按键和唤醒词均无法使用该助理。"
                                + "其他原车语音功能也可能受到影响。"));
        refresh();
    }

    private int dp(int value) {
        return Ui.dp(host, value);
    }

    private LinearLayout horizontal() {
        LinearLayout row = new LinearLayout(host);
        row.setGravity(Gravity.CENTER_VERTICAL);
        return row;
    }

    private void addPair(LinearLayout list, View left, View right) {
        if (paired) {
            LinearLayout row = horizontal();
            row.addView(left, new LinearLayout.LayoutParams(0, MATCH_PARENT, 1));
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, MATCH_PARENT, 1);
            params.leftMargin = gap;
            row.addView(right, params);
            list.addView(row);
        } else {
            list.addView(left);
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT);
            params.topMargin = gap;
            list.addView(right, params);
        }
    }

    private LinearLayout card() {
        LinearLayout card = Ui.card(host);
        if (Ui.USE_WALLPAPER) {
            card.setBackground(Ui.outlined(host, 0xDE101F31, 8, Ui.DIVIDER));
        }
        card.setPadding(inset, gap, inset, gap);
        return card;
    }

    // PathShape also works on the Android 4.4 head unit, before framework vector drawables.
    private enum Icon { SHIELD, USB, MIC }

    private TextView heading(String title, Icon icon) {
        Path path = new Path();
        if (icon == Icon.SHIELD) {
            path.moveTo(12, 2);
            path.lineTo(20, 5);
            path.lineTo(20, 11);
            path.quadTo(20, 18, 12, 22);
            path.quadTo(4, 18, 4, 11);
            path.lineTo(4, 5);
            path.close();
            path.addCircle(12, 10, 1.6f, Path.Direction.CW);
            path.moveTo(12, 12);
            path.lineTo(12, 15);
        } else if (icon == Icon.USB) {
            path.moveTo(12, 20);
            path.lineTo(12, 3);
            path.moveTo(9, 6);
            path.lineTo(12, 2);
            path.lineTo(15, 6);
            path.moveTo(5, 10);
            path.lineTo(5, 13);
            path.lineTo(12, 17);
            path.moveTo(19, 8);
            path.lineTo(19, 11);
            path.lineTo(12, 15);
            path.addCircle(5, 9, 1.5f, Path.Direction.CW);
            path.addRect(17.5f, 5, 20.5f, 8, Path.Direction.CW);
            path.addCircle(12, 21, 1.5f, Path.Direction.CW);
        } else {
            path.addRoundRect(new android.graphics.RectF(9, 2, 15, 14), 3, 3, Path.Direction.CW);
            path.moveTo(5, 11);
            path.cubicTo(5, 20, 19, 20, 19, 11);
            path.moveTo(12, 18);
            path.lineTo(12, 22);
            path.moveTo(9, 22);
            path.lineTo(15, 22);
        }
        ShapeDrawable glyph = new ShapeDrawable(new PathShape(path, 24, 24));
        Paint stroke = glyph.getPaint();
        stroke.setColor(Ui.USE_WALLPAPER ? Ui.HIGHLIGHT : Ui.ACCENT);
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeWidth(1.9f);
        stroke.setStrokeCap(Paint.Cap.ROUND);
        stroke.setStrokeJoin(Paint.Join.ROUND);
        glyph.setBounds(0, 0, dp(titleSize + 2), dp(titleSize + 2));
        TextView header = Ui.text(host, title, titleSize, Ui.TEXT, true);
        header.setCompoundDrawablePadding(dp(10));
        header.setCompoundDrawables(glyph, null, null, null);
        return header;
    }

    private LinearLayout panel(String title, Icon icon) {
        LinearLayout panel = card();
        TextView header = heading(title, icon);
        header.setPadding(0, 0, 0, gap / 2);
        panel.addView(header);
        View line = new View(host);
        line.setBackgroundColor(Ui.DIVIDER);
        panel.addView(line, new LinearLayout.LayoutParams(MATCH_PARENT, Math.max(1, dp(1))));
        return panel;
    }

    private TextView field(LinearLayout panel, String label) {
        LinearLayout row = horizontal();
        row.setPadding(0, gap / 2, 0, 0);
        row.addView(Ui.text(host, label, bodySize, Ui.TEXT_SECONDARY, false),
                new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1));
        TextView value = Ui.text(host, "", bodySize, Ui.TEXT, false);
        value.setGravity(Gravity.END);
        row.addView(value, new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1));
        panel.addView(row);
        return value;
    }

    private void action(LinearLayout panel, String label, Runnable click) {
        Button button = Ui.button(host, label, false);
        button.setTextSize(bodySize);
        button.setOnClickListener(view -> click.run());
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT);
        params.topMargin = gap;
        panel.addView(button, params);
    }

    void refresh() {
        String status = RootUsbAuthorization.rootStatus();
        rootStatus.setText(status);
        rootStatus.setTextColor("已授权".equals(status) ? Ui.SUCCESS : Ui.TEXT);
        refreshUsb();
        for (Runnable check : voiceChecks) check.run();
    }

    void refreshUsb() {
        ConnectionService service = host.connectionService;
        if (service == null) {
            usbPermission.setText("等待服务");
            usbPermission.setTextColor(Ui.TEXT_SECONDARY);
            channel.setText("未连接");
            return;
        }
        boolean granted = service.hasUsbManagementPermission();
        usbPermission.setText(granted ? "已授予" : "未授予");
        usbPermission.setTextColor(granted ? Ui.SUCCESS : Ui.TEXT);
        channel.setText(service.usbChannelName());
    }

    private View voiceRow(SharedSettings settings, String label, String packageName, String warning) {
        LinearLayout row = card();
        row.setBackground(Ui.ripple(Ui.RIPPLE, row.getBackground(), null));
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout text = new LinearLayout(host);
        text.setOrientation(LinearLayout.VERTICAL);
        text.addView(Ui.text(host, label, bodySize, Ui.TEXT, true));
        TextView status = Ui.text(host, "", bodySize - 2, Ui.TEXT_SECONDARY, false);
        status.setPadding(0, dp(4), 0, 0);
        text.addView(status);
        row.addView(text, settings.grow());
        Switch toggle = settings.addSwitch(row, label);
        Runnable refresh = () -> {
            try {
                ApplicationInfo application = VehicleVoiceControl.application(host, packageName);
                toggle.setChecked(!application.enabled);
                status.setText(application.enabled ? "组件已启用" : "组件已禁用");
                toggle.setEnabled(true);
                row.setEnabled(true);
            } catch (PackageManager.NameNotFoundException exception) {
                toggle.setChecked(false);
                toggle.setEnabled(false);
                row.setEnabled(false);
                status.setText("未安装");
            }
            row.setAlpha(row.isEnabled() ? 1f : 0.78f);
        };
        voiceChecks.add(refresh);
        View.OnClickListener change = view -> {
            boolean disable;
            try {
                disable = VehicleVoiceControl.application(host, packageName).enabled;
                toggle.setChecked(!disable);
            } catch (PackageManager.NameNotFoundException exception) {
                refresh.run();
                android.widget.Toast.makeText(host, "应用未安装：" + packageName,
                        android.widget.Toast.LENGTH_LONG).show();
                return;
            }
            new AlertDialog.Builder(host)
                    .setTitle(disable ? label : "恢复原车语音应用")
                    .setMessage((disable ? warning : "将重新启用此应用，恢复其运行资格。"
                            + "若另一个语音组件仍被禁用，完整语音功能可能仍不可用。")
                            + "\n\n" + packageName + "\n\n需要 Root，不卸载应用、不清除数据。"
                            + "禁用状态由系统保存，退出 PlayAuto 或恢复默认设置不会自动恢复。"
                            + "关闭此开关可重新启用，部分车机可能需要重启。")
                    .setNegativeButton("取消", null)
                    .setPositiveButton(disable ? "确认禁用" : "确认恢复", (dialog, which) -> {
                        AlertDialog progress = new AlertDialog.Builder(host)
                                .setTitle("正在修改原车语音状态")
                                .setMessage("请允许 Root 请求，最多等待 30 秒。")
                                .setCancelable(false).show();
                        VehicleVoiceControl.change(host, packageName, disable, result -> {
                            android.util.Log.i("AutoPlayVoice", result);
                            if (progress.isShowing()) progress.dismiss();
                            if (host.isFinishing() || host.isDestroyed()) return;
                            refresh.run();
                            new AlertDialog.Builder(host).setTitle("原车语音操作结果")
                                    .setMessage(result).setPositiveButton("知道了", null).show();
                        });
                    }).show();
        };
        toggle.setOnClickListener(change);
        row.setOnClickListener(change);
        return row;
    }
}
