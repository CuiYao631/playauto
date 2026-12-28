package cn.autoplay.replacement;

import android.os.Handler;
import android.os.IBinder;
import android.os.SystemClock;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.concurrent.Executor;

/** 数据齐全时自动向兼容的 S111 仪表补发完整导航包。普通仪表广播始终独立发送。 */
final class FullClusterNavigation {
    static final int MAX_METERS = 0xfffffe;
    static final int MAX_SECONDS = 0x7ffe;
    // 原车 Config.NaviStatus，不能使用枚举的 ordinal 或仪表工作状态。
    private static final int NAVIGATING = 1, END = 2, ARRIVED = 3;

    interface Transport {
        int send(int crossLength, int steer2, int steer1, int rateDistance,
                int remainingMeters, int remainingSeconds, String nextRoad, int status) throws Exception;
    }

    interface Listener {
        void onResult(String message, boolean diagnostic);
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

    void cancelPending() {
        ++revision;
        main.removeCallbacksAndMessages(pending);
    }

    /** 放在本组 ②③ 之后。新指引或导航结束会使尚未发出的旧包失效。 */
    void update(int iconId, int distance, int meters, int seconds, boolean arrived, long delayMs) {
        cancelPending();
        int current = revision;
        ClusterNaviIcons.Icon icon = ClusterNaviIcons.find(iconId);
        if (icon == null || distance < ClusterNavi.MIN_DISTANCE || distance > ClusterNavi.MAX_DISTANCE
                || (!arrived && (meters < 0 || seconds < 0))) return;
        int remainMeters = arrived ? 0 : Math.min(MAX_METERS, meters);
        int remainSeconds = arrived ? 0 : Math.min(MAX_SECONDS, seconds);
        started = true;
        main.postAtTime(() -> serial.execute(() -> {
            if (revision != current || failed) return;
            transmit(distance, icon, remainMeters, remainSeconds, arrived ? ARRIVED : NAVIGATING);
        }), pending, SystemClock.uptimeMillis() + delayMs);
    }

    void end() {
        if (!started) return;
        started = false;
        cancelPending();
        serial.execute(() -> {
            if (lastAcceptedDistance > 0) {
                transmit(lastAcceptedDistance, ClusterNaviIcons.find(ClusterNaviIcons.ID_CLEAR),
                        0, 0, END);
            }
            lastAcceptedDistance = 0;
            failed = false;
        });
    }

    private void transmit(int distance, ClusterNaviIcons.Icon icon, int meters, int seconds,
            int status) {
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
            main.post(() -> listener.onResult(message, first));
        } catch (Exception | LinkageError error) {
            // 本次导航不重复调用失败的接口。下一行程可重试。
            failed = true;
            Throwable reason = error instanceof InvocationTargetException && error.getCause() != null
                    ? error.getCause() : error;
            String message = "完整包发送失败，保留原有广播（" + reason + "）";
            main.post(() -> listener.onResult(message, true));
        }
    }
}
