package cn.autoplay.replacement;

import android.content.Context;
import android.graphics.PixelFormat;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.TextUtils;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;
import android.widget.Toast;

/** Service-owned S111 call banner. All view and caller updates run on the main thread. */
final class IncomingCallOverlay {
    private static final int WIDTH = 1300;
    private static final int HEIGHT = 180;
    private static final long CALLER_LEAD_MS = 10000;
    private final Context context;
    private final WindowManager windows;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private BoxProtocolSession.IncomingCall current;
    private String name = "";
    private String number = "";
    private long callerUpdated;
    private View window;
    private TextView nameView;
    private TextView numberView;
    private float scale;

    IncomingCallOverlay(Context context) {
        this.context = context.getApplicationContext();
        windows = (WindowManager) this.context.getSystemService(Context.WINDOW_SERVICE);
    }

    void updateCaller(String newName, String newNumber) {
        long now = SystemClock.elapsedRealtime();
        if (current == null && now - callerUpdated > CALLER_LEAD_MS) clearCaller();
        if (!newNumber.isEmpty() && !number.isEmpty() && !newNumber.equals(number)) name = "";
        if (!newName.isEmpty()) name = newName;
        if (!newNumber.isEmpty()) number = newNumber;
        callerUpdated = now;
        if (current != null && nameView != null) displayCaller();
    }

    private void clearCaller() {
        name = "";
        number = "";
        callerUpdated = 0;
    }

    private void displayCaller() {
        nameView.setText(name.isEmpty() ? "CarPlay" : name);
        numberView.setText(number.isEmpty() ? "未提供号码" : number);
    }

    void onCallChanged(BoxProtocolSession.IncomingCall call) {
        if (call == null) {
            close();
            return;
        }
        dismiss();
        if (current != call && SystemClock.elapsedRealtime() - callerUpdated > CALLER_LEAD_MS) {
            clearCaller();
        }
        current = call;
        if (call.ringing()) {
            showBanner(call);
        } else if (call.isMuted()) {
            // The full incoming banner closes on answer. Keep a way to restore the microphone.
            TextView restore = new TextView(context);
            restore.setGravity(Gravity.CENTER);
            restore.setTextColor(0xffffffff);
            restore.setTextSize(TypedValue.COMPLEX_UNIT_PX, px(30));
            restore.setText("车机麦克风已静音 · 点击恢复");
            restore.setBackgroundResource(drawable("iphone_window_big_bg"));
            restore.setOnClickListener(v -> {
                call.setMuted(false);
                dismiss();
            });
            if (!attach(restore, 470, 76)) call.setMuted(false);
        }
    }

    void preview() {
        // Preview buttons capture a null call, never a live USB session.
        close();
        showBanner(null);
    }

    private void showBanner(BoxProtocolSession.IncomingCall call) {
        scale = Math.min(1f, context.getResources().getDisplayMetrics().widthPixels / (float) WIDTH);
        FrameLayout root = new FrameLayout(context);
        root.setBackgroundResource(drawable("iphone_window_big_bg"));
        ImageView answer = button(root, 26, "pick_up", "接听");
        ImageView reject = button(root, 201, "hung_up", "拒接");
        ImageView phone = button(root, 376, "voice_to_shouji", "在手机上接听");
        ImageView mute = button(root, 551, "mic_off", "静音车机麦克风");
        nameView = label(root, 12, 40, 0xffffffff);
        numberView = label(root, 65, 38, 0xb2ffffff);
        TextView status = label(root, 115, 38, 0xb2ffffff);
        ImageView avatar = new ImageView(context);
        avatar.setImageResource(drawable("iphone_user"));
        root.addView(avatar, bounds(1100, 14, 166, 166));

        if (call == null) {
            nameView.setText("测试联系人");
            numberView.setText("138 0000 0000");
            status.setText("模拟来电");
        } else {
            displayCaller();
            status.setText("来电");
        }
        answer.setOnClickListener(v -> respond(call, true, answer, reject));
        reject.setOnClickListener(v -> respond(call, false, answer, reject));
        phone.setOnClickListener(v -> {
            if (call == null) {
                dismiss();
                toast("已模拟手机接听");
            } else {
                toast("请在 iPhone 上接听，并在音频中选择 iPhone");
            }
        });
        mute.setOnClickListener(v -> {
            boolean muted = !mute.isSelected();
            mute.setSelected(muted);
            mute.setImageResource(drawable(muted ? "bluetooth_dial_mic_on" : "bluetooth_dial_mic_off"));
            mute.setContentDescription(muted ? "恢复车机麦克风" : "静音车机麦克风");
            if (call != null) call.setMuted(muted);
            toast((call == null ? "模拟 · " : "") + (muted ? "车机麦克风已静音" : "车机麦克风已恢复"));
        });
        if (!attach(root, WIDTH, HEIGHT)) {
            dismiss();
        } else if (call == null) {
            handler.postDelayed(this::dismiss, 30000);
        }
    }

    private void respond(BoxProtocolSession.IncomingCall call, boolean answer,
                         ImageView acceptButton, ImageView rejectButton) {
        if (call == null) {
            dismiss();
            toast(answer ? "已模拟接听" : "已模拟拒接");
            return;
        }
        if (!call.respond(answer)) {
            toast("来电状态已改变");
            dismiss();
            return;
        }
        // Wait for the box to confirm. If it stays ringing, allow another tap.
        acceptButton.setEnabled(false);
        rejectButton.setEnabled(false);
        handler.postDelayed(() -> {
            acceptButton.setEnabled(true);
            rejectButton.setEnabled(true);
        }, 1500);
    }

    private boolean attach(View view, int width, int height) {
        if (!AndroidCompat.canDrawOverlays(context)) {
            toast("请为 PlayAuto 开启「显示在其他应用上层」");
            return false;
        }
        WindowManager.LayoutParams params = new WindowManager.LayoutParams(
                px(width), px(height),
                Build.VERSION.SDK_INT >= 26 ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                        : WindowManager.LayoutParams.TYPE_PHONE,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT);
        params.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
        params.y = px(6);
        try {
            windows.addView(view, params);
            window = view;
            return true;
        } catch (RuntimeException error) {
            Log.w("AutoPlayCall", "无法显示来电弹窗", error);
            toast("无法显示来电弹窗，请检查悬浮窗权限");
            return false;
        }
    }

    private ImageView button(FrameLayout parent, int left, String icon, String description) {
        ImageView button = new ImageView(context);
        button.setContentDescription(description);
        button.setImageResource(drawable("bluetooth_dial_" + icon));
        button.setPadding(px(15), px(25), px(15), px(25));
        parent.addView(button, bounds(left, 0, 160, HEIGHT));
        return button;
    }

    private TextView label(FrameLayout parent, int top, int size, int color) {
        TextView text = new TextView(context);
        text.setTextColor(color);
        text.setTextSize(TypedValue.COMPLEX_UNIT_PX, px(size));
        text.setSingleLine();
        text.setEllipsize(TextUtils.TruncateAt.END);
        text.setGravity(Gravity.CENTER_VERTICAL);
        text.setIncludeFontPadding(false);
        parent.addView(text, bounds(771, top, 316, 51));
        return text;
    }

    private FrameLayout.LayoutParams bounds(int x, int y, int width, int height) {
        FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(px(width), px(height));
        params.leftMargin = px(x);
        params.topMargin = px(y);
        return params;
    }

    private int px(int value) { return Math.round(value * scale); }

    private int drawable(String name) {
        return context.getResources().getIdentifier("oem_" + name, "drawable", context.getPackageName());
    }

    private void toast(String message) {
        Toast.makeText(context, message, Toast.LENGTH_SHORT).show();
    }

    private void dismiss() {
        handler.removeCallbacksAndMessages(null);
        nameView = numberView = null;
        if (window == null) return;
        try {
            windows.removeViewImmediate(window);
        } catch (IllegalArgumentException alreadyRemoved) {
            Log.d("AutoPlayCall", "系统已移除来电弹窗");
        }
        window = null;
    }

    void close() {
        dismiss();
        current = null;
        clearCaller();
    }
}
