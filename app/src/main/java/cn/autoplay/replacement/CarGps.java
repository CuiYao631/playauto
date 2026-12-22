package cn.autoplay.replacement;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.location.GpsStatus;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.location.LocationProvider;
import android.location.OnNmeaMessageListener;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.SystemClock;

/** 定位监听只在已授权的 CarPlay 会话中存在。状态和监听器均由服务主线程管理。 */
final class CarGps {
    static final String PREF_ENABLED = "car_gps_sharing";
    private final Context context;
    private final Handler handler;
    private final Runnable changed;
    private Receiver receiver;
    private boolean fixed;
    private String status = "未开启共享";

    CarGps(Context context, Handler handler, Runnable changed) {
        this.context = context;
        this.handler = handler;
        this.changed = changed;
    }

    static boolean permitted(Context context) {
        return context.checkCallingOrSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)
                == PackageManager.PERMISSION_GRANTED;
    }

    boolean providerEnabled() {
        try {
            LocationManager manager = (LocationManager) context.getSystemService(Context.LOCATION_SERVICE);
            return manager != null && manager.isProviderEnabled(LocationManager.GPS_PROVIDER);
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    boolean fixed() { return fixed; }
    String status() { return status; }

    private void report(boolean valid, String message) {
        if (fixed == valid && message.equals(status)) return;
        fixed = valid;
        status = message;
        changed.run();
    }

    void stop(String reason) {
        Receiver old = receiver;
        receiver = null;
        if (old != null) old.close();
        report(false, reason);
    }

    void start(BoxProtocolSession session) {
        if (receiver != null && receiver.session == session) return;
        stop("等待卫星定位");
        LocationManager manager = (LocationManager) context.getSystemService(Context.LOCATION_SERVICE);
        if (manager == null) {
            report(false, "车机没有 GPS 服务");
            return;
        }
        receiver = new Receiver(manager, session);
        try {
            manager.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000, 0, receiver, handler.getLooper());
        } catch (RuntimeException failure) {
            stop("无法读取 GPS，请检查定位权限");
            return;
        }
        // 部分车机只提供 Location，不提供原始 NMEA。此时仍可共享定位。
        try {
            receiver.removeNmea = Build.VERSION.SDK_INT >= 24
                    ? ModernNmea.register(manager, receiver, handler) : receiver.registerLegacy();
        } catch (RuntimeException | LinkageError ignored) { }
    }

    // 旧车机不能在加载 Receiver 时解析 API 24 的监听器类型。
    private static final class ModernNmea {
        static Runnable register(LocationManager manager, Receiver receiver, Handler handler) {
            OnNmeaMessageListener listener = (sentence, time) -> receiver.onSentence(sentence);
            return manager.addNmeaListener(listener, handler) ? () -> manager.removeNmeaListener(listener) : null;
        }
    }

    private final class Receiver implements LocationListener {
        private final LocationManager manager;
        private final BoxProtocolSession session;
        private final Runnable expire = () -> lost("信号中断，等待重新定位");
        private Runnable removeNmea;
        private long lastFixMs;
        private long lastWriteMs;
        private long satellitesAt;
        private int satellites = -1;

        Receiver(LocationManager manager, BoxProtocolSession session) {
            this.manager = manager;
            this.session = session;
        }

        @SuppressWarnings("deprecation")
        Runnable registerLegacy() {
            GpsStatus.NmeaListener listener = (time, sentence) -> onSentence(sentence);
            return manager.addNmeaListener(listener) ? () -> manager.removeNmeaListener(listener) : null;
        }

        void onSentence(String sentence) {
            if (receiver != this) return;
            int count = GpsNmea.satellites(sentence);
            if (count < 0) return;
            satellites = count;
            satellitesAt = SystemClock.elapsedRealtime();
            if (count == 0) lost("未定位 · 0 颗卫星");
        }

        @Override public void onLocationChanged(Location location) {
            if (receiver != this || !session.carPlayConnected()) return;
            if (!permitted(context) || !providerEnabled()) {
                lost("请检查 GPS 开关和精确定位权限");
                return;
            }
            long now = SystemClock.elapsedRealtime();
            if (!GpsNmea.valid(location, now)) {
                lost("定位无效，等待更新");
                return;
            }
            long fixMs = location.getElapsedRealtimeNanos() / 1000000L;
            if (lastFixMs != 0 && fixMs - lastFixMs < 900) return;
            Bundle extras = location.getExtras();
            int count = extras == null ? -1 : extras.getInt("satellites", -1);
            // 一些旧驱动即使定位有效也始终在 extras 中填 0。
            // GGA 明确报告无定位时停发，单纯缺少卫星数时保留有效的 GPS 点。
            if (GpsNmea.fresh(satellitesAt, now)) {
                if (satellites == 0) {
                    lost("未定位 · 0 颗卫星");
                    return;
                }
                if (count <= 0 || count > 99) count = satellites;
            }
            lastFixMs = fixMs;
            handler.removeCallbacks(expire);
            handler.postDelayed(expire, GpsNmea.MAX_AGE_MS - (now - fixMs) + 1);
            String detail = count > 0 && count <= 99 ? count + " 颗卫星" : "卫星数未知";
            String message = "已定位 · " + detail;
            if (!GpsNmea.fresh(lastWriteMs, now)) report(true, message + " · 等待发送");
            session.sendGps(GpsNmea.payload(location, count), fixMs, () -> handler.post(() -> {
                if (receiver != this || lastFixMs != fixMs) return;
                lastWriteMs = fixMs;
                report(true, message + " · 已发往盒子");
            }));
        }

        private void lost(String reason) {
            if (receiver != this) return;
            handler.removeCallbacks(expire);
            if (lastFixMs != 0) session.stopGpsReport();
            lastFixMs = lastWriteMs = 0;
            report(false, reason);
        }

        @Override public void onProviderDisabled(String provider) { lost("车机 GPS 已关闭"); }
        @Override public void onProviderEnabled(String provider) { lost("等待卫星定位"); }
        @Override public void onStatusChanged(String provider, int state, Bundle extras) {
            if (state != LocationProvider.AVAILABLE) lost("等待卫星定位");
        }

        void close() {
            handler.removeCallbacks(expire);
            if (lastFixMs != 0) session.stopGpsReport();
            try { manager.removeUpdates(this); } catch (RuntimeException ignored) { }
            try {
                if (removeNmea != null) removeNmea.run();
            } catch (RuntimeException | LinkageError ignored) { }
        }
    }
}
