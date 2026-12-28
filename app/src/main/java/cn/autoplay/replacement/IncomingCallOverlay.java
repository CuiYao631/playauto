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
        // 投屏由 CarPlay 展示电话界面，离开投屏时恢复同一通来电或通话。
        if (visible) dismiss();
        else refreshBanner();
    }

    void onCallChanged(BoxProtocolSession.IncomingCall call) {
        if (call == null) {
            close();
            return;
        }
        if (current != call) {
            dismiss();
            if (SystemClock.elapsedRealtime() - callerUpdated > CALLER_LEAD_MS) clearCaller();
            current = call;
        }
        refreshBanner();
    }

    private void refreshBanner() {
        if (projectionVisible || current == null) return;
        boolean ringing = current.ringing();
        if (!ringing && !current.connected()) {
            dismiss();
            return;
        }
        if (window == null) showBanner(current);
        if (!ringing && window != null && !window.isConnected()) {
            // 原地切换，立即允许挂断。取消响铃时的按钮重试定时器。
            handler.removeCallbacksAndMessages(null);
            window.showConnected();
        }
    }

    private void showBanner(BoxProtocolSession.IncomingCall call) {
        if (!AndroidCompat.canDrawOverlays(context)) {
            toast("请开启「显示在其他应用上层」权限");
            return;
        }
        IncomingCallBanner banner = new IncomingCallBanner(context);
        banner.setCaller(name, number);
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
        } catch (RuntimeException error) {
            Log.w("AutoPlayCall", "无法显示来电弹窗", error);
            toast("无法显示来电弹窗，请检查悬浮窗权限");
        }
    }

    private void respond(IncomingCallBanner banner, BoxProtocolSession.IncomingCall call, boolean answer) {
        if (window != banner || !banner.reject.isEnabled() || (answer && banner.isConnected())) return;
        boolean queued = banner.isConnected() ? call.hangUp() : call.respond(answer);
        if (!queued) {
            refreshBanner();
            return;
        }
        // 等盒子确认接听或结束。未收到确认时允许再次操作。
        banner.setActionsEnabled(false);
        handler.postDelayed(() -> banner.setActionsEnabled(true), 1500);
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
