package cn.autoplay.replacement;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** 每个 USB 会话独立观察。只解释上报，不修改连接状态，也不向盒子应答。 */
final class BoxStatusMonitor {
    private static final String[] RESOURCE = {"未知", "占用", "释放", "借用", "归还"};
    private static final String[] DRIVING = {"左舵", "右舵"};
    private static final String[] LIGHT = {"日间", "夜间"};
    private static final String[] ACTIVITY = {"否", "未知", "是"};
    private static final String[] SPEECH = {"空闲", "未知", "播报", "识别"};
    private static final long PAIRING_TIMEOUT_MS = 30_000L;

    private String lastMode;
    private int lastControl;
    private long pairingStarted = -1;
    private int wifiReport;
    private int wifiFaults;
    private long wifiFaultStarted;
    private long lastFaultDuration = -1;

    // 顶层 CMD 11 还有其他长度的工作模式报文，只有 28 字节是七个有符号小端整数。
    static final class Mode {
        final int phone, speech, navigation;
        final String description;

        private Mode(ByteBuffer data) {
            int driving = data.getInt(), night = data.getInt();
            int screen = data.getInt(), audio = data.getInt();
            phone = data.getInt();
            speech = data.getInt();
            navigation = data.getInt();
            description = "驾驶位=" + label(driving, DRIVING, 0)
                    + " 日夜=" + label(night, LIGHT, 0)
                    + " 屏幕=" + label(screen, RESOURCE, 0)
                    + " 音频=" + label(audio, RESOURCE, 0)
                    + " 通话=" + label(phone, ACTIVITY, -1)
                    + " 语音=" + label(speech, SPEECH, -1)
                    + " 导航=" + label(navigation, ACTIVITY, -1);
        }

        static Mode parse(byte[] payload) {
            return payload.length == 28 ? new Mode(littleEndian(payload)) : null;
        }
    }

    synchronized void resetPhone() {
        lastMode = null;
        lastControl = 0;
        pairingStarted = -1;
        wifiReport = wifiFaults = 0;
        lastFaultDuration = -1;
    }

    String observeMode(Mode mode, int length) {
        String text = mode == null ? "未解析的模式报文（" + length + " 字节）" : mode.description;
        if (text.equals(lastMode)) return null;
        lastMode = text;
        return "CMD 11  " + text;
    }

    // CMD 3/1003、1004 只反映传输质量，与 CMD 8/1003、1004 的扫描事件无关。
    synchronized String observeWifi(int phase, long now) {
        if (wifiReport == phase) return null;
        if (phase == 1003) {
            wifiReport = phase;
            wifiFaultStarted = now;
            wifiFaults++;
            return "CMD 3/1003  Wi-Fi 传输异常（第 " + wifiFaults + " 次）";
        }
        if (phase != 1004) return null;
        boolean recovered = wifiReport == 1003;
        if (recovered) lastFaultDuration = now - wifiFaultStarted;
        wifiReport = phase;
        return "CMD 3/1004  Wi-Fi 传输正常" + (recovered ? "，本次异常持续 " + lastFaultDuration + " ms" : "");
    }

    synchronized boolean wifiDegraded() {
        return wifiReport == 1003;
    }

    synchronized String transferLabel() {
        return wifiReport == 0 ? "未上报" : wifiDegraded() ? "异常" : "正常";
    }

    synchronized boolean startPairing(long now) {
        if (pairingStarted >= 0) return false;
        pairingStarted = now;
        return true;
    }

    synchronized boolean pairing() {
        return pairingStarted >= 0;
    }

    synchronized void finishPairing() {
        pairingStarted = -1;
    }

    synchronized boolean expirePairing(long now) {
        if (pairingStarted < 0 || now - pairingStarted < PAIRING_TIMEOUT_MS) return false;
        finishPairing();
        return true;
    }

    synchronized String wirelessDiagnostics(long now) {
        return (pairingStarted >= 0 ? "\n蓝牙配对：进行中" : "") + "\nWi-Fi 传输：" + wifiSummary(now);
    }

    synchronized String wifiSummary(long now) {
        String status = transferLabel();
        if (wifiReport == 0) return status;
        status += "，异常 " + wifiFaults + " 次";
        if (wifiDegraded()) return status + "，已持续 " + (now - wifiFaultStarted) + " ms";
        return status + (lastFaultDuration < 0 ? "" : "，最近一次持续 " + lastFaultDuration + " ms");
    }

    String observeControl(int value) {
        if (lastControl == value) return null;
        lastControl = value;
        String event;
        switch (value) {
            case 7: event = "已选择车机麦克风"; break;
            case 8: event = "检测到盒子麦克风"; break;
            case 9: event = "盒子麦克风已连接"; break;
            case 10: event = "盒子麦克风已断开"; break;
            case 15: event = "盒子麦克风反馈"; break;
            case 500: event = "请求视频焦点"; break;
            case 501: event = "释放视频焦点"; break;
            case 1000: event = "支持 Wi-Fi"; break;
            case 1012: event = "无线驱动需求提示"; break;
            default: return null;
        }
        return "CMD 8/" + value + "  " + event;
    }

    private static ByteBuffer littleEndian(byte[] payload) {
        return ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN);
    }

    private static String label(int value, String[] labels, int first) {
        if (value < first || value >= first + labels.length) return String.valueOf(value);
        return labels[value - first] + "(" + value + ")";
    }
}
