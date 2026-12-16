package cn.autoplay.replacement;

import android.os.Handler;
import android.os.IBinder;
import android.os.SystemClock;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.concurrent.Executor;

/** S111 可选的完整导航包。普通仪表广播始终独立发送。 */
final class FullClusterNavigation {
    static final String PREF_ENABLED = "full_cluster_navigation";
    static final int MAX_METERS = 0xfffffe;
    static final int MAX_SECONDS = 0x7ffe;
    // 原车 Config.NaviStatus，不能使用枚举的 ordinal 或仪表工作状态。
    private static final int NAVIGATING = 1, END = 2, ARRIVED = 3;

    interface Transport {
        int send(int crossLength, int steer2, int steer1, int rateDistance,
                int remainingMeters, int remainingSeconds, String nextRoad, int status) throws Exception;
    }

    interface Listener {
        void onResult(String message, boolean manual, boolean diagnostic);
    }

    /** 只调用固件自带的同名 AIDL 方法，不在普通安卓设备加载厂商类。 */
    static final class Mcu implements Transport {
        private static final String INTERFACE = "com.chinatsp.mcumanager.IMcuService";
        private IBinder binder;
        private Object service;
        private Method send;

        @Override public int send(int distance, int steer2, int steer1, int rate,
                int meters, int seconds, String road, int status) throws Exception {
            if (binder == null || !binder.isBinderAlive()) {
                IBinder candidate = (IBinder) Class.forName("android.os.ServiceManager")
                        .getMethod("getService", String.class).invoke(null, "mcu_service");
                if (candidate == null || !INTERFACE.equals(candidate.getInterfaceDescriptor())) {
                    throw new IllegalStateException("未找到兼容的 mcu_service");
                }
                send = Class.forName(INTERFACE).getMethod("mpuNaviTInfo", int.class, int.class,
                        int.class, int.class, int.class, int.class, String.class, int.class);
                service = Class.forName(INTERFACE + "$Stub").getMethod("asInterface", IBinder.class)
                        .invoke(null, candidate);
                binder = candidate;
            }
            return (Integer) send.invoke(service, distance, steer2, steer1, rate,
                    meters, seconds, road, status);
        }
    }

    private final Handler main;
    private final Executor serial;
    private final Transport transport;
    private final Listener listener;
    private final Object pending = new Object();
    private boolean enabled;
    private boolean started;
    private volatile int revision;
    // 以下状态只在串行工作线程访问，Binder 调用不占用 UI 和 USB 线程。
    private int lastAcceptedDistance;
    private boolean failed;

    FullClusterNavigation(Handler main, Executor serial, Transport transport, Listener listener) {
        this.main = main;
        this.serial = serial;
        this.transport = transport;
        this.listener = listener;
    }

    void setEnabled(boolean value) {
        if (enabled == value) return;
        enabled = value;
        // 中途关闭不能给仍在导航的仪表发「结束」。已发过完整包时随真正的 ④ 收尾。
        if (!enabled) cancelPending();
        else if (started) serial.execute(() -> failed = false);
    }

    boolean enabled() {
        return enabled;
    }

    void cancelPending() {
        ++revision;
        main.removeCallbacksAndMessages(pending);
    }

    /** 放在本组 ②③ 之后。新指引、结束或关闭开关都使尚未发出的旧包失效。 */
    void update(int iconId, int distance, int meters, int seconds, boolean arrived,
            boolean manual, long delayMs) {
        if (!enabled) return;
        cancelPending();
        int current = revision;
        ClusterNaviIcons.Icon icon = ClusterNaviIcons.find(iconId);
        if (icon == null || distance < ClusterNavi.MIN_DISTANCE || distance > ClusterNavi.MAX_DISTANCE
                || (!arrived && (meters < 0 || seconds < 0))) return;
        int remainMeters = arrived ? 0 : Math.min(MAX_METERS, meters);
        int remainSeconds = arrived ? 0 : Math.min(MAX_SECONDS, seconds);
        started = true;
        main.postAtTime(() -> serial.execute(() -> {
            if (revision != current || (failed && !manual)) return;
            transmit(distance, icon, remainMeters, remainSeconds, arrived ? ARRIVED : NAVIGATING, manual);
        }), pending, SystemClock.uptimeMillis() + delayMs);
    }

    void end() {
        if (!started) return;
        started = false;
        cancelPending();
        serial.execute(() -> {
            if (lastAcceptedDistance > 0) {
                transmit(lastAcceptedDistance, ClusterNaviIcons.find(ClusterNaviIcons.ID_CLEAR),
                        0, 0, END, false);
            }
            lastAcceptedDistance = 0;
            failed = false;
        });
    }

    private void transmit(int distance, ClusterNaviIcons.Icon icon, int meters, int seconds,
            int status, boolean manual) {
        try {
            // 此接口 steer2 在前。盒子没有全程进度及可靠的「下一道路名」，保留空值。
            int result = transport.send(distance, icon.steer2, icon.steer1, 0, meters, seconds, "", status);
            if (result != 0) throw new IllegalStateException("MCU 返回 " + result);
            boolean first = lastAcceptedDistance == 0 || failed;
            lastAcceptedDistance = distance;
            failed = false;
            String message = status == END ? "MCU 已接收结束请求"
                    : "MCU 已接收请求，路口 " + distance + " m，剩余 " + meters + " m / " + seconds + " s"
                    + "，图标 " + icon.id + "，状态 " + status;
            main.post(() -> listener.onResult(message, manual, first));
        } catch (Exception | LinkageError error) {
            // 同一导航会话仅尝试一次失败的接口。手动测试、下一行程或重新开关可重试。
            failed = true;
            Throwable reason = error instanceof InvocationTargetException && error.getCause() != null
                    ? error.getCause() : error;
            String message = "完整包发送失败，保留原有广播（" + reason + "）";
            main.post(() -> listener.onResult(message, manual, true));
        }
    }
}
