package cn.autoplay.replacement;

import android.os.Looper;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ServiceController;
import org.robolectric.annotation.Config;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;
import static org.robolectric.util.ReflectionHelpers.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 19, qualifiers = "w1920dp-h720dp-land-mdpi")
public class BoxDiagnosticsTest {
    private ServiceController<ConnectionService> controller;
    private ConnectionService service;
    private BoxProtocolSession session;
    private ByteArrayInputStream input;
    private final ByteArrayOutputStream sent = new ByteArrayOutputStream();
    private final java.util.List<String> activities = new java.util.ArrayList<>();

    @Before public void setUp() {
        controller = Robolectric.buildService(ConnectionService.class).create();
        service = controller.get();
        session = new BoxProtocolSession(new UsbTransport() {
            public String name() { return "test"; }
            public int bulkRead(byte[] b, int offset, int length, int timeout) {
                String activity = session.carPlayActivityLabel();
                if (activities.isEmpty() || !activities.get(activities.size() - 1).equals(activity)) {
                    activities.add(activity);
                }
                if (input.available() == 0) {
                    // 模拟 USB 停止之前，等待最后一帧触发的异步写入。
                    try {
                        flushControl();
                    } catch (Exception failure) {
                        throw new AssertionError(failure);
                    }
                    setField(session, "closed", true);
                    return -1;
                }
                return input.read(b, offset, Math.min(length, 512));
            }
            public int bulkWrite(byte[] b, int offset, int length, int timeout) {
                sent.write(b, offset, length);
                return length;
            }
            public void close() {}
        }, 1920, 720, 30, callInstanceMethod(service, "createProtocolListener"));
        setField(session, "openReplyReceived", true);
        setField(session, "protocolReady", true);
        setField(service, "session", session);
    }

    @After public void tearDown() {
        controller.destroy();
        session.close();
    }

    private static byte[] ints(int... values) {
        ByteBuffer result = ByteBuffer.allocate(4 * values.length).order(ByteOrder.LITTLE_ENDIAN);
        for (int value : values) result.putInt(value);
        return result.array();
    }

    private void receive(String method, byte[] bytes) {
        callInstanceMethod(session, method, ClassParameter.from(byte[].class, bytes));
        shadowOf(Looper.getMainLooper()).idle();
    }

    private void mode(int navigation) {
        receive("handleCarPlayMode", ints(0, 0, 1, 1, -1, -1, navigation));
    }

    private void guidance() throws Exception {
        BoxProtocolSession.Listener listener = getField(session, "listener");
        listener.onNavigationUpdate(new org.json.JSONObject()
                .put("NaviRemainDistance", 125).put("NaviOrderTypeNew", 3));
        shadowOf(Looper.getMainLooper()).idleFor(250, TimeUnit.MILLISECONDS);
    }

    @Test public void modeAloneWarnsOnceAndNeverInventsDirectionsOrWritesUsb() throws Exception {
        receive("handlePhonePlug", ints(3));
        mode(1);
        BoxProtocolSession.Listener listener = getField(session, "listener");
        listener.onNavigationUpdate(new org.json.JSONObject().put("NaviStatus", 0));
        listener.onNavigationUpdate(new org.json.JSONObject().put("NaviStatus", 2));
        var main = shadowOf(Looper.getMainLooper());
        main.idleFor(6, TimeUnit.SECONDS);
        mode(0);
        mode(42);
        mode(1);
        main.idleFor(3, TimeUnit.SECONDS);
        ClusterNaviBridge bridge = getField(service, "clusterNaviBridge");
        assertFalse(bridge.isActive());
        assertTrue(service.usbDiagnostics().contains("8 秒内未收到"));
        guidance();
        assertTrue(service.usbDiagnostics().contains("路线数据已恢复"));
        assertTrue(bridge.isActive());
        assertEquals(0, sent.size());
    }

    @Test public void onlyConfirmedModeTransitionCanEndMissing507AndFreshRouteWins() throws Exception {
        receive("handlePhonePlug", ints(3));
        ClusterNaviBridge bridge = getField(service, "clusterNaviBridge");
        var main = shadowOf(Looper.getMainLooper());
        guidance();
        mode(-1); // 初始空闲不清导航
        main.idleFor(6, TimeUnit.SECONDS);
        assertTrue(bridge.isActive());
        mode(1);
        mode(-1);
        main.idleFor(4, TimeUnit.SECONDS);
        assertTrue(bridge.isActive());
        guidance();
        main.idleFor(6, TimeUnit.SECONDS);
        assertTrue(bridge.isActive());
        mode(1);
        mode(-1);
        main.idleFor(4, TimeUnit.SECONDS);
        mode(1);
        main.idleFor(2, TimeUnit.SECONDS);
        assertTrue(bridge.isActive());
        mode(-1);
        main.idleFor(5, TimeUnit.SECONDS);
        assertFalse(bridge.isActive());
        assertTrue(service.usbDiagnostics().contains("辅助确认结束"));
        assertEquals(0, sent.size());
    }

    @Test public void explicitNavigationEndAndDisconnectCancelDelayedModeWork() throws Exception {
        receive("handlePhonePlug", ints(3));
        mode(1);
        guidance();
        mode(-1);
        receive("handleCarPlayStatus", ints(507));
        var main = shadowOf(Looper.getMainLooper());
        main.idleFor(6, TimeUnit.SECONDS);
        ClusterNaviBridge bridge = getField(service, "clusterNaviBridge");
        assertFalse(bridge.isActive());
        assertFalse(service.usbDiagnostics().contains("辅助确认结束"));
        mode(1);
        BoxProtocolSession.Listener listener = getField(session, "listener");
        listener.onLinkState(false, false, false);
        main.idleFor(10, TimeUnit.SECONDS);
        assertFalse(service.usbDiagnostics().contains("8 秒内未收到"));
        assertEquals(0, sent.size());
    }

    private void flushControl() throws Exception {
        ExecutorService control = getField(session, "controlExecutor");
        control.submit(() -> {}).get(3, TimeUnit.SECONDS);
    }

    @Test public void twoFramesFromLegacyCarPlayTriggerOneStandaloneClockMessage() throws Exception {
        ByteArrayOutputStream stream = new ByteArrayOutputStream();
        stream.write(ProtocolFrame.encodeLegacy(2, ints(3)));
        byte[] frame = ProtocolFrame.encodeLegacy(6, ints(1920, 720, 1, 0, 0, 0x01000000));
        stream.write(frame);
        stream.write(frame);
        input = new ByteArrayInputStream(stream.toByteArray());
        callInstanceMethod(session, "runSession");
        byte[] packet = sent.toByteArray();
        ProtocolFrame.Header header = ProtocolFrame.decodeHeader(packet, 0, 512);
        assertEquals(25, header.getCommand());
        assertEquals(ProtocolFrame.HEADER_SIZE + header.getPayloadLength(), packet.length);
        String json = new String(packet, ProtocolFrame.HEADER_SIZE, header.getPayloadLength(), StandardCharsets.UTF_8);
        assertTrue(new org.json.JSONObject(json).has("syncTime"));
    }

    @Test public void clockWaitsForVideoAndOnlyResendsAfterWallClockCorrection() throws Exception {
        receive("handlePhonePlug", ints(3));
        session.syncClock();
        flushControl();
        assertEquals(0, sent.size());
        Object phone = getField(session, "phoneControls");
        setField(phone, "receivedVideo", true);
        setField(session, "phonePhase", 4);
        session.syncClock();
        flushControl();
        assertEquals(0, sent.size());
        setField(session, "phonePhase", -1); // 老固件没有提供工作阶段
        long before = System.currentTimeMillis() / 1000;
        session.syncClock();
        session.syncClock();
        flushControl();
        byte[] packet = sent.toByteArray();
        ProtocolFrame.Header header = ProtocolFrame.decodeHeader(packet, 0, 512);
        assertEquals(25, header.getCommand());
        assertEquals(ProtocolFrame.HEADER_SIZE + header.getPayloadLength(), packet.length);
        var json = new org.json.JSONObject(new String(packet, ProtocolFrame.HEADER_SIZE,
                header.getPayloadLength(), StandardCharsets.UTF_8));
        assertEquals(1, json.length());
        assertTrue(json.getLong("syncTime") >= before);
        assertTrue(json.getLong("syncTime") <= System.currentTimeMillis() / 1000);
        sent.reset();
        setField(phone, "clockOffsetMillis", (long) getField(phone, "clockOffsetMillis") - 60000L);
        service.sendBroadcast(new android.content.Intent(android.content.Intent.ACTION_TIME_CHANGED));
        shadowOf(Looper.getMainLooper()).idle();
        flushControl();
        assertEquals(packet.length, sent.size());
        sent.reset();
        receive("handlePhonePlug", ints(3));
        session.syncClock();
        flushControl();
        assertEquals(0, sent.size());
    }

    @Test public void callStatusAloneCanEndARingOrAnAnsweredCallOnTheUsbLoop() throws Exception {
        ByteArrayOutputStream stream = new ByteArrayOutputStream();
        stream.write(ProtocolFrame.encodeLegacy(2, ints(3)));
        byte[] ring = ByteBuffer.allocate(13).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(5).putFloat(1).putInt(1).put((byte) 14).array();
        for (int[] states : new int[][]{{2, 0}, {2, 3, 4, 0}}) {
            stream.write(ProtocolFrame.encodeLegacy(7, ring));
            for (int state : states) {
                byte[] text = ("{\"CallStatus\":" + state + "}").getBytes(java.nio.charset.StandardCharsets.UTF_8);
                byte[] data = ByteBuffer.allocate(4 + text.length).order(ByteOrder.LITTLE_ENDIAN)
                        .putInt(100).put(text).array();
                stream.write(ProtocolFrame.encodeLegacy(42, data));
            }
        }
        input = new ByteArrayInputStream(stream.toByteArray());
        callInstanceMethod(session, "runSession");
        shadowOf(Looper.getMainLooper()).idle();
        assertEquals(java.util.Arrays.asList("", "来电响铃", "", "来电响铃", "通话中", ""), activities);
        assertNull(getField(session, "incomingCall"));
        assertEquals(0, sent.size());
    }

    @Test public void replayPhoneAndSiriFramesClearsActivityOnUnplugWithoutWriting() throws Exception {
        ByteArrayOutputStream stream = new ByteArrayOutputStream();
        stream.write(ProtocolFrame.encodeLegacy(2, ints(3)));
        stream.write(ProtocolFrame.encodeLegacy(11, ints(0, 0, 1, 2, -1, 2, 1)));
        for (int control : new int[]{14, 4}) {
            byte[] audio = ByteBuffer.allocate(13).order(ByteOrder.LITTLE_ENDIAN)
                    .putInt(5).putFloat(1).putInt(1).put((byte) control).array();
            stream.write(ProtocolFrame.encodeLegacy(7, audio));
            stream.write(ProtocolFrame.encodeLegacy(11, ints(0, 0, 1, 1, 1, -1, 1)));
        }
        stream.write(ProtocolFrame.encodeLegacy(11, ints(0, 0, 1, 2, -1, 1, 1)));
        stream.write(ProtocolFrame.encodeLegacy(11, ints(0, 0, 1, 1, 1, 2, 1)));
        stream.write(ProtocolFrame.encodeLegacy(4, ints(1)));
        stream.write(ProtocolFrame.encodeLegacy(11, ints(0, 0, 1, 1, 1, 2, 1)));
        input = new ByteArrayInputStream(stream.toByteArray());
        callInstanceMethod(session, "runSession");
        shadowOf(Looper.getMainLooper()).idle();
        assertEquals(java.util.Arrays.asList("", "Siri 正在聆听", "来电响铃", "通话中",
                "Siri 正在播报", "电话使用中", ""), activities);
        assertFalse(service.phonePlugged);
        assertTrue(service.usbDiagnostics().contains("电话由占用转为空闲"));
        assertNull(getField(session, "incomingCall"));
        assertEquals(BoxProtocolSession.SiriState.UNKNOWN, getField(session, "siriState"));
        assertEquals(0, sent.size());
    }

    @Test public void disconnectRecordsFaultAndNextPhoneStartsWithCleanState() throws Exception {
        ByteArrayOutputStream stream = new ByteArrayOutputStream();
        setField(session, "lastNaviScreenInfoSentAt", android.os.SystemClock.elapsedRealtime());
        stream.write(ProtocolFrame.encodeLegacy(2, ints(3, 1)));
        for (int phase : new int[]{8, 1003, 10, 1003}) {
            stream.write(ProtocolFrame.encodeLegacy(3, ints(phase)));
        }
        stream.write(ProtocolFrame.encodeLegacy(4, ints(0)));
        stream.write(ProtocolFrame.encodeLegacy(3, ints(10)));
        stream.write(ProtocolFrame.encodeLegacy(2, ints(3)));
        stream.write(ProtocolFrame.encodeLegacy(3, ints(10, 99)));
        input = new ByteArrayInputStream(stream.toByteArray());
        callInstanceMethod(session, "runSession");
        shadowOf(Looper.getMainLooper()).idle();
        String report = service.usbDiagnostics();
        assertTrue(report.contains("上一阶段=10，Wi-Fi=true，断开前传输状态=异常，异常 1 次"));
        assertTrue(report.contains("尚未接入，已忽略"));
        assertTrue(report.contains("忽略非标准 CMD 3/10"));
        assertTrue(session.wirelessDiagnostics().contains("Wi-Fi 传输：未上报"));
        assertFalse(session.isPhoneWorking());
        assertEquals(-1, (int) getField(session, "phonePhase"));
        assertEquals(0, sent.size());
    }

    @Test public void passiveBoxReportsMergeWithoutRequestingConnectionOrWritingUsb() throws Exception {
        ByteArrayOutputStream stream = new ByteArrayOutputStream();
        for (String json : new String[]{
                "{\"productType\":\"Auto_Box\",\"hwVersion\":\"YMA0-WR2C-0001\",\"WiFiChannel\":\"36\"}",
                "{\"MDLinkType\":\"CarPlay\",\"MDModel\":\"iPhone18,3\",\"MDOSVersion\":\"24C65\"}",
                "{\"MDLinkVersion\":\"1015.8.1\",\"cpuTemp\":\"55\"}\0",
                "{\"MDLinkType\":\"CarPlay\",\"cpuTemp\":false,\"WiFiChannel\":0}"}) {
            stream.write(ProtocolFrame.encodeLegacy(25, json.getBytes(StandardCharsets.UTF_8)));
        }
        input = new ByteArrayInputStream(stream.toByteArray());
        callInstanceMethod(session, "runSession");
        shadowOf(Looper.getMainLooper()).idle();
        String report = service.usbDiagnostics();
        for (String value : new String[]{"硬件版本：YMA0-WR2C-0001", "CPU 温度：55 °C",
                "Wi-Fi 信道：36", "手机型号：iPhone18,3", "手机系统版本：24C65",
                "CarPlay 协议版本：1015.8.1"}) {
            assertTrue(value, report.contains(value));
        }
        assertEquals(0, sent.size());
        assertFalse((boolean) getField(session, "autoConnectRequested"));
    }

    @Test public void receiveLoopReportsStateWithoutSendingCommands() throws Exception {
        ByteArrayOutputStream stream = new ByteArrayOutputStream();
        for (int phase : new int[]{10, 1003, 1004}) stream.write(ProtocolFrame.encodeLegacy(3, ints(phase)));
        for (int action : new int[]{7, 8, 9, 10, 15, 500, 501, 1000, 1011, 1012}) {
            stream.write(ProtocolFrame.encodeLegacy(8, ints(action)));
        }
        stream.write(ProtocolFrame.encodeLegacy(11, new byte[3]));
        for (int navi : new int[]{1, 1, -1}) {
            stream.write(ProtocolFrame.encodeLegacy(11, ints(0, 1, 3, 2, -1, 2, navi)));
        }
        input = new ByteArrayInputStream(stream.toByteArray());
        callInstanceMethod(session, "runSession");
        shadowOf(Looper.getMainLooper()).idle();
        String report = service.usbDiagnostics();
        for (String event : new String[]{"CMD 3/10 ", "Wi-Fi 传输异常", "Wi-Fi 传输正常",
                "盒子麦克风已断开", "请求视频焦点", "释放视频焦点", "支持 Wi-Fi",
                "开始蓝牙配对", "无线驱动", "3 字节", "语音=识别", "导航=是", "导航=否"}) {
            assertTrue(event, report.contains(event));
        }
        assertEquals(report.indexOf("导航=是"), report.lastIndexOf("导航=是"));
        assertEquals(0, sent.size());
        assertFalse((boolean) getField(session, "phoneWorking"));
        assertFalse((boolean) getField(session, "autoConnectRequested"));
    }
}
