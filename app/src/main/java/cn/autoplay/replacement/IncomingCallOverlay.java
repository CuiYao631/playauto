package cn.autoplay.replacement;

import android.content.Context;
import android.graphics.PixelFormat;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.Gravity;
import android.view.WindowManager;
import android.widget.Toast;

/** 两个版本共用的来电窗口，所有操作在主线程执行。 */
final class IncomingCallOverlay {
    private static final long CALLER_LEAD_MS = 10000;
    private final Context context;
    private final WindowManager windows;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private BoxProtocolSession.IncomingCall current;
    private String name = "";
    private String number = "";
    private long callerUpdated;
    private IncomingCallBanner window;
    private boolean projectionVisible;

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
        if (current != null && window != null) window.setCaller(name, number);
    }

    private void clearCaller() {
        name = "";
        number = "";
        callerUpdated = 0;
    }

    void setProjectionVisible(boolean visible) {
        if (projectionVisible == visible) return;
        projectionVisible = visible;
        // 投屏页由 CarPlay 自己显示来电。只收起窗口，保留仍在响铃的来电和联系人。
        if (visible) dismiss();
        else if (current != null && current.ringing()) showBanner(current);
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
        if (call.ringing()) showBanner(call);
    }

    void preview() {
        // Preview buttons capture a null call, never a live USB session.
        close();
        showBanner(null);
    }

    private void showBanner(BoxProtocolSession.IncomingCall call) {
        if (projectionVisible) return;
        if (!AndroidCompat.canDrawOverlays(context)) {
            toast("请开启「显示在其他应用上层」权限");
            return;
        }
        IncomingCallBanner banner = new IncomingCallBanner(context, call == null);
        if (call == null) banner.setCaller("测试联系人", "138 0000 0000");
        else banner.setCaller(name, number);
        banner.answer.setOnClickListener(v -> respond(banner, call, true));
        banner.reject.setOnClickListener(v -> respond(banner, call, false));

        WindowManager.LayoutParams params = new WindowManager.LayoutParams(
                banner.bannerWidth(), banner.bannerHeight(),
                Build.VERSION.SDK_INT >= 26 ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                        : WindowManager.LayoutParams.TYPE_PHONE,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT);
        params.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
        params.y = banner.topMargin();
        try {
            windows.addView(banner, params);
            window = banner;
            if (call == null) handler.postDelayed(this::dismiss, 30000);
        } catch (RuntimeException error) {
            Log.w("AutoPlayCall", "无法显示来电弹窗", error);
            toast("无法显示来电弹窗，请检查悬浮窗权限");
        }
    }

    private void respond(IncomingCallBanner banner, BoxProtocolSession.IncomingCall call, boolean answer) {
        if (window != banner || !banner.answer.isEnabled()) return;
        if (call == null) {
            dismiss();
            toast(answer ? "已模拟接听" : "已模拟拒接");
        } else if (!call.respond(answer)) {
            toast("来电状态已改变");
            dismiss();
        } else {
            // Wait for the box to confirm. If it stays ringing, allow another tap.
            banner.setActionsEnabled(false);
            handler.postDelayed(() -> banner.setActionsEnabled(true), 1500);
        }
    }

    private void toast(String message) {
        Toast.makeText(context, message, Toast.LENGTH_SHORT).show();
    }

    private void dismiss() {
        handler.removeCallbacksAndMessages(null);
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
