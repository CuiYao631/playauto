package cn.autoplay.replacement;

import android.location.Location;
import android.location.LocationManager;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Calendar;
import java.util.Locale;
import java.util.TimeZone;

/** 两条语句使用同一次 GPS 定位。坐标、时间和速度均取自 GPS_PROVIDER。 */
final class GpsNmea {
    private GpsNmea() {}

    static final long MAX_AGE_MS = 3000;

    static boolean fresh(long fixMs, long nowMs) {
        return fixMs > 0 && nowMs >= fixMs && nowMs - fixMs <= MAX_AGE_MS;
    }

    static boolean valid(Location fix, long nowMs) {
        if (fix == null || !LocationManager.GPS_PROVIDER.equals(fix.getProvider())) return false;
        return fresh(fix.getElapsedRealtimeNanos() / 1000000L, nowMs)
                && fix.getTime() > 0 && Math.abs(fix.getLatitude()) <= 90
                && Math.abs(fix.getLongitude()) <= 180
                && (!fix.hasAccuracy() || (fix.getAccuracy() >= 0 && fix.getAccuracy() <= 100));
    }

    /** 只取接收机的卫星数，不转发厂商私有字段。0 表示未定位，-1 表示无有效 GGA。 */
    static int satellites(String raw) {
        if (raw == null || raw.length() > 128
                || !(raw.startsWith("$GPGGA,") || raw.startsWith("$GNGGA,"))) return -1;
        int end = raw.indexOf('*');
        if (end < 0 || end + 3 > raw.length()) return -1;
        int sum = 0;
        for (int i = 1; i < end; i++) sum ^= raw.charAt(i);
        int high = Character.digit(raw.charAt(end + 1), 16);
        int low = Character.digit(raw.charAt(end + 2), 16);
        if (high < 0 || low < 0 || sum != high * 16 + low) return -1;
        String[] fields = raw.substring(0, end).split(",", -1);
        if (fields.length < 8) return -1;
        if ("0".equals(fields[6])) return 0;
        if (fields[6].length() != 1 || "12345".indexOf(fields[6]) < 0) return -1;
        try {
            int count = Integer.parseInt(fields[7]);
            return count >= 0 && count <= 99 ? count : -1;
        } catch (NumberFormatException ignored) {
            return -1;
        }
    }

    // 用整数万分之一分拆分度分，处理分钟四舍五入到 60 的进位。
    private static String coordinate(double value, boolean latitude) {
        long units = Math.round(Math.abs(value) * 600000);
        return String.format(Locale.US, latitude ? "%02d%02d.%04d" : "%03d%02d.%04d",
                units / 600000, (units / 10000) % 60, units % 10000);
    }

    private static String sentence(String body) {
        int sum = 0;
        for (int i = 0; i < body.length(); i++) sum ^= body.charAt(i);
        return "$" + body + String.format(Locale.US, "*%02X\r\n", sum);
    }

    static byte[] payload(Location fix, int satellites) {
        Calendar utc = Calendar.getInstance(TimeZone.getTimeZone("UTC"), Locale.US);
        utc.setTimeInMillis(fix.getTime());
        String time = String.format(Locale.US, "%1$tH%1$tM%1$tS.%1$tL", utc);
        String date = String.format(Locale.US, "%1$td%1$tm%1$ty", utc);
        double lat = fix.getLatitude(), lon = fix.getLongitude();
        String point = coordinate(lat, true) + (lat < 0 ? ",S," : ",N,")
                + coordinate(lon, false) + (lon < 0 ? ",W" : ",E");
        String count = satellites > 0 && satellites <= 99 ? String.format(Locale.US, "%02d", satellites) : "";
        String speed = fix.hasSpeed() && fix.getSpeed() >= 0 && fix.getSpeed() < 1000
                ? String.format(Locale.US, "%.2f", fix.getSpeed() * 3600.0 / 1852) : "";
        String course = fix.hasBearing() && fix.getBearing() >= 0 && fix.getBearing() < 360
                ? String.format(Locale.US, "%.2f", fix.getBearing()) : "";
        // Android 海拔以椭球面为基准。没有海平面高度或 HDOP 时保留空字段。
        String gga = sentence("GPGGA," + time + "," + point + ",1," + count + ",,,,,,,");
        String rmc = sentence("GPRMC," + time + ",A," + point + "," + speed + "," + course
                + "," + date + ",,,A");
        byte[] data = (gga + rmc).getBytes(StandardCharsets.US_ASCII);
        return ByteBuffer.allocate(4 + data.length).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(data.length).put(data).array();
    }
}
