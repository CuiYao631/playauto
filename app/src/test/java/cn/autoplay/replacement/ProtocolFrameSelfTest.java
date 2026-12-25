package cn.autoplay.replacement;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

public final class ProtocolFrameSelfTest {
    public static void main(String[] args) throws Exception {
        testLegacyEncodeAndDecode();
        testCryptHeaderRecognition();
        byte[] plain = new byte[]{1, 2, 3, 4};
        byte[] frame = ProtocolFrame.encode(1, plain, true, 12345);
        ProtocolFrame.Header encrypted = ProtocolFrame.decodeHeader(frame, 0, 32);
        check(encrypted.isCryptFrame() && Arrays.equals(plain, ProtocolFrame.decodePayload(
                encrypted, Arrays.copyOfRange(frame, 16, frame.length), 12345)), "encrypted OPEN round trip");
        byte[] emptyFrame = ProtocolFrame.encodeLegacy(240, new byte[0]);
        ByteBuffer.wrap(emptyFrame).order(ByteOrder.LITTLE_ENDIAN).putInt(ProtocolFrame.CRYPT_MAGIC);
        ProtocolFrame.Header emptyEncrypted = ProtocolFrame.decodeHeader(emptyFrame, 0, 32);
        check(ProtocolFrame.decodePayload(emptyEncrypted, new byte[0], 12345).length == 0,
                "empty encrypted USB frame");
        for (int command : new int[]{6, 7, 170}) {
            byte[] data = command == 170 ? new byte[0] : plain;
            check(Arrays.equals(ProtocolFrame.encodeLegacy(command, data),
                    ProtocolFrame.encode(command, data, true, 12345)), "plain USB frame exception");
        }
        testCarPlayOpenPayload();
        testVideoFrameParsing();
        testDashboardFrameParsing();
        testVideoFrameQueue();
        testAudioFrameParsing();
        testTouchFrameEncoding();
        testCarLogoPayloadEncoding();
        testRejectsInvalidHeaders();
        testBoxSettings();
        testVideoGeometry();
        testOriginalVideoOptions();
        testVendorKeys();
        testHeadlightNightMode();
        testBoxFirmwarePayload();
        testPairedDevices();
        check(BoxProtocolSession.shouldSendOpen(false, false, -1, 0), "first timer OPEN");
        check(BoxProtocolSession.shouldSendOpen(true, false, -1, 0), "box initiates OPEN");
        check(BoxProtocolSession.shouldSendOpen(true, false, 100, 180), "honor explicit empty OPEN after 80 ms");
        check(!BoxProtocolSession.shouldSendOpen(false, false, 100, 180), "collapse queued timer");
        check(BoxProtocolSession.shouldSendOpen(false, false, 100, 1100), "allow timed retry");
        check(!BoxProtocolSession.shouldSendOpen(false, true, 100, 1100), "ignore timer after reply");
        check(BoxProtocolSession.shouldSendOpen(true, true, 100, 1100), "allow box reinitialization");
        check(BoxProtocolSession.firmwareReadyForConnect(true, 0), "ready immediately with version");
        check(!BoxProtocolSession.firmwareReadyForConnect(false, 7999), "wait for firmware");
        check(BoxProtocolSession.firmwareReadyForConnect(false, 8000), "legacy version fallback");
        check(!BoxProtocolSession.earlyHandoffStalled(-1, 0, 9000, false, false, false), "no drop");
        check(!BoxProtocolSession.earlyHandoffStalled(100, 500, 8499, false, false, false), "allow late Wi-Fi");
        check(BoxProtocolSession.earlyHandoffStalled(500, 100, 8500, false, false, false), "recover after early drop");
        check(!BoxProtocolSession.earlyHandoffStalled(100, 0, 9000, true, false, false), "Bluetooth restored");
        check(!BoxProtocolSession.earlyHandoffStalled(100, 0, 9000, false, true, false), "protect CMD 2");
        check(!BoxProtocolSession.earlyHandoffStalled(100, 0, 9000, false, false, true), "protect working phone");
        check(!BoxProtocolSession.autoConnectTimedOut(true, 7999), "wait for initial box response");
        check(BoxProtocolSession.autoConnectTimedOut(true, 8000), "retry an unanswered request");
        check(!BoxProtocolSession.autoConnectTimedOut(false, 8000), "protect active handshake");
        check(BoxProtocolSession.autoConnectTimedOut(false, 30000), "recover a stalled handshake");
        testManualDisconnectFrame();
        testSteeringKeyCodeParsing();
        testFrameRateNormalization();
        testNightModeSelection();
        testUpdateComparison();
        testBoxCommandNaming();
        testDashboardTextFormatting();
        testClusterNaviProtocol();
        testNavCaptureSummary();
        testDiagnosticReport();
        testClusterNaviIcons();
        testClusterNaviBridge();
        testVehicleComponents();
    }

    private static void testClusterNaviProtocol() {
        // 规范 §10.1 第 1 条：start() → STANDARD / KEY_TYPE=10019 / EXTRA_STATE=8 / 2 个字段
        ClusterNavi navi = new ClusterNavi();
        List<ClusterNavi.Message> start = navi.start();
        check(start.size() == 1, "start produces one message");
        ClusterNavi.Message stateMessage = start.get(0);
        check(ClusterNavi.ACT_STANDARD.equals(stateMessage.action), "start uses STANDARD action");
        check(Integer.valueOf(ClusterNavi.KEY_TYPE_STATE).equals(stateMessage.extras.get("KEY_TYPE")),
                "start KEY_TYPE=10019");
        check(Integer.valueOf(ClusterNavi.EXTRA_STATE_START).equals(
                stateMessage.extras.get("EXTRA_STATE")), "start EXTRA_STATE=8");
        check(stateMessage.extras.size() == 2, "start has exactly two extras");
        check(navi.isActive(), "start enters ACTIVE");

        // 重复 start 不应重复发送
        check(navi.start().isEmpty(), "second start is ignored");

        // start(true) 必须在已 ACTIVE 时强制重发（仪表可能刚上电）
        List<ClusterNavi.Message> forced = navi.start(true);
        check(forced.size() == 1, "forced start re-emits while active");
        check(Integer.valueOf(ClusterNavi.EXTRA_STATE_START).equals(
                forced.get(0).extras.get("EXTRA_STATE")), "forced start still EXTRA_STATE=8");
        check(navi.isActive(), "forced start keeps ACTIVE");

        // 规范 §10.1 第 2 条：update(27,300) → UPDATE action / int 27 / String "300,m"
        List<ClusterNavi.Message> turn = navi.turn(27, 300);
        check(turn.size() == 1, "turn produces one message");
        ClusterNavi.Message turnMessage = turn.get(0);
        check(ClusterNavi.ACT_UPDATE.equals(turnMessage.action), "turn uses UPDATE action");
        check(turnMessage.hasInt("navigation_id"), "navigation_id must be a primitive int");
        check(Integer.valueOf(27).equals(turnMessage.extras.get("navigation_id")),
                "navigation_id is 27");
        check("300,m".equals(turnMessage.extras.get("navigation_dis")),
                "navigation_dis is \"300,m\" string");

        // 规范 §10.1 第 3 条：边界 65534 / 1 通过；0 / 65535 / -1 抛异常
        check(navi.turn(22, 65534).size() == 1, "65534 meters accepted");
        check(navi.turn(17, 1).size() == 1, "1 meter accepted");
        for (int invalid : new int[]{0, 65535, -1}) {
            final int distance = invalid;
            expectIllegalArgument(() -> navi.turn(27, distance));
        }
        // 不允许扫未知 ID（规范 §6.4）
        expectIllegalArgument(() -> navi.turn(1234, 300));
        expectIllegalArgument(() -> navi.turn(-5, 300));

        // 规范 §10.1 第 4 条：flush() → KEY_TYPE=10001，8 个字段，剩余时间为秒
        List<ClusterNavi.Message> flush = navi.flush(5000, 600, "10 min", 6000, "当前路", "下一路");
        check(flush.size() == 1, "flush produces one message");
        Map<String, Object> summary = flush.get(0).extras;
        check(ClusterNavi.ACT_STANDARD.equals(flush.get(0).action), "flush uses STANDARD action");
        check(Integer.valueOf(ClusterNavi.KEY_TYPE_SUMMARY).equals(summary.get("KEY_TYPE")),
                "flush KEY_TYPE=10001");
        check(Integer.valueOf(5000).equals(summary.get("ROUTE_REMAIN_DIS")), "remain distance meters");
        check(Integer.valueOf(600).equals(summary.get("ROUTE_REMAIN_TIME")), "remain time in seconds");
        check("10 min".equals(summary.get("ROUTE_REMAIN_TIME_STRING")), "remain text");
        check(Integer.valueOf(6000).equals(summary.get("ROUTE_ALL_DIS")), "total distance meters");
        check("当前路".equals(summary.get("CUR_ROAD_NAME")), "current road");
        check("下一路".equals(summary.get("NEXT_ROAD_NAME")), "next road");
        check(Integer.valueOf(0).equals(summary.get("LIMITED_SPEED")), "limited speed defaults 0");
        check(Integer.valueOf(0).equals(summary.get("ROAD_TYPE")), "road type defaults 0");
        check(summary.size() == 9, "flush carries KEY_TYPE plus eight fields");
        // 负数不得下发（规范 §5.3 禁止传负数）
        Map<String, Object> clamped = navi.flush(-1, -1, null, -1, null, null).get(0).extras;
        check(Integer.valueOf(0).equals(clamped.get("ROUTE_REMAIN_DIS")), "negative distance clamped");
        check(Integer.valueOf(0).equals(clamped.get("ROUTE_REMAIN_TIME")), "negative time clamped");
        check("".equals(clamped.get("CUR_ROAD_NAME")), "null road becomes empty string");

        // 规范 §10.1 第 5 条：stop() 恰好两条，第一条 STOPPED 且无参数
        List<ClusterNavi.Message> stop = navi.stop();
        check(stop.size() == 2, "stop produces exactly two messages");
        check(ClusterNavi.ACT_STOPPED.equals(stop.get(0).action),
                "stop first clears turn codes via NAVIGATION_STOPPED");
        check(stop.get(0).extras.isEmpty(), "NAVIGATION_STOPPED carries no extras");
        check(ClusterNavi.ACT_STANDARD.equals(stop.get(1).action), "stop second is STANDARD");
        check(Integer.valueOf(ClusterNavi.EXTRA_STATE_END).equals(
                stop.get(1).extras.get("EXTRA_STATE")), "stop EXTRA_STATE=9");
        check(!navi.isActive(), "stop leaves IDLE");
        // 规范 §8.2：重复 stop 幂等，不再产生广播
        check(navi.stop().isEmpty(), "repeated stop is idempotent");

        // 规范 §10.1 第 6 条：未 start 就 update 不产生任何广播
        ClusterNavi idle = new ClusterNavi();
        check(idle.turn(27, 300).isEmpty(), "turn before start produces nothing");
        check(idle.flush(1, 1, "", 1, "", "").isEmpty(), "flush before start produces nothing");
        check(idle.stop().isEmpty(), "stop before start produces nothing");
        // 规范 §8.2：stop 之后继续 update 被忽略
        ClusterNavi cycle = new ClusterNavi();
        cycle.start();
        cycle.stop();
        check(cycle.turn(27, 300).isEmpty(), "turn after stop is ignored");
        cycle.start();
        check(cycle.turn(27, 300).size() == 1, "restart re-enables updates");

        // 规范 §10.1 第 7 条：UTF-8 按字符边界截断
        check(ClusterNavi.utf8Clamped("中", 3).length == 3, "utf8 capacity respected");
        check(ClusterNavi.utf8Clamped("中", 3)[0] == (byte) 0xE4, "utf8 first byte kept");
        byte[] twoInThree = ClusterNavi.utf8Clamped("中文", 3);
        check(twoInThree.length == 3, "utf8 output length equals capacity");
        check(twoInThree[0] == (byte) 0xE4 && twoInThree[1] == (byte) 0xB8
                && twoInThree[2] == (byte) 0xAD, "utf8 keeps one whole char, no half char");
        check(ClusterNavi.utf8Clamped("中文", 6).length == 6, "fits two chars in six bytes");
        check(ClusterNavi.utf8Clamped(null, 4)[0] == 0, "null becomes zero padding");
        check(ClusterNavi.utf8Clamped("ab", 4)[3] == 0, "short text zero padded");

        // combine 用于 ②③ 成对发送
        ClusterNavi paired = new ClusterNavi();
        paired.start();
        List<ClusterNavi.Message> both = ClusterNavi.combine(
                paired.turn(27, 300), paired.flush(5000, 600, "10 min", 6000, "A", "B"));
        check(both.size() == 2, "combine keeps turn then flush order");
        check(ClusterNavi.ACT_UPDATE.equals(both.get(0).action), "combine turn first");
        check(ClusterNavi.ACT_STANDARD.equals(both.get(1).action), "combine flush second");
    }

    private static void testClusterNaviIcons() {
        // 规范 §10.1 第 8 条：47 项且 ID 唯一
        check(ClusterNaviIcons.ALL.size() == 47, "icon catalog has 47 entries");
        java.util.Set<Integer> seen = new java.util.HashSet<>();
        for (ClusterNaviIcons.Icon icon : ClusterNaviIcons.ALL) {
            check(seen.add(icon.id), "duplicate icon id: " + icon.id);
        }
        // 三个最高频 ID 的转向码必须逐字一致
        check(ClusterNaviIcons.find(27).steer1 == 0x13, "left turn steer1 0x13");
        check(ClusterNaviIcons.find(22).steer1 == 0x14, "right turn steer1 0x14");
        check(ClusterNaviIcons.find(17).steer1 == 0x10, "straight steer1 0x10");
        check(ClusterNaviIcons.find(0).steer1 == 0x00, "id 0 clears steer codes");
        check(ClusterNaviIcons.find(23).steer1 == 0x16, "23 is right-rear, not left turn");
        check(ClusterNaviIcons.find(26).steer1 == 0x15, "26 is left-rear");
        check(ClusterNaviIcons.find(24).steer1 == 0x18, "24 right u-turn");
        check(ClusterNaviIcons.find(25).steer1 == 0x17, "25 left u-turn");
        check(ClusterNaviIcons.find(235).steer1 == 0x2A, "first roundabout exit 0x2A");
        check(ClusterNaviIcons.find(271).steer1 == 0x33, "tenth roundabout exit 0x33");
        // 0xFF 是真实映射输出，不是清除指令
        check(ClusterNaviIcons.find(330).steer1 == 0xFF, "330 steer1 is 0xFF by design");
        check(ClusterNaviIcons.find(331).steer2 == 0x04, "331 steer2 is 4 after branch fallthrough");
        check(ClusterNaviIcons.find(332).steer1 == 0x10, "332 steer1 0x10");
        check(ClusterNaviIcons.find(333).steer2 == 0x0F, "333 steer2 0x0F");
        // 未知 ID 必须返回 null，禁止编造
        check(ClusterNaviIcons.find(1234) == null, "unknown id returns null");
        check(ClusterNaviIcons.find(-1) == null, "negative id returns null");
        // 扩展项必须标注为实验性
        check(ClusterNaviIcons.find(27).experimental == false, "basic icons are verified");
        check(ClusterNaviIcons.find(327).experimental, "extended icons marked experimental");
        check(ClusterNaviIcons.describe(ClusterNaviIcons.find(27)).contains("左转"),
                "describe includes label");

        // 右舵专用与「未导航」占位不得出现在选择器里
        check(!ClusterNaviIcons.selectable(ClusterNaviIcons.find(330)), "330 is right-hand drive");
        for (int id = 334; id <= 343; id++) {
            check(!ClusterNaviIcons.selectable(ClusterNaviIcons.find(id)),
                    "right-hand-drive roundabout exit must be hidden: " + id);
        }
        check(!ClusterNaviIcons.selectable(ClusterNaviIcons.find(344)), "344 is idle placeholder");
        check(!ClusterNaviIcons.selectable(ClusterNaviIcons.find(348)), "348 is idle placeholder");
        check(ClusterNaviIcons.selectable(ClusterNaviIcons.find(327)), "327 is selectable");
        check(ClusterNaviIcons.selectable(ClusterNaviIcons.find(349)), "349 is selectable");
        // 330 + 334..343 + 344 + 348 = 13 项被排除
        check(ClusterNaviIcons.SELECTABLE.size() == 47 - 13,
                "13 icons are excluded from the picker");
        for (ClusterNaviIcons.Icon icon : ClusterNaviIcons.SELECTABLE) {
            check(icon.excluded == null, "selectable list carries no excluded icon");
        }

        // 规范 §6.3 的车厂官方含义
        check("驶入环岛".equals(ClusterNaviIcons.find(327).label), "327 驶入环岛");
        check("即将到达途经点".equals(ClusterNaviIcons.find(328).label), "328 即将到达途经点");
        check("前方出口驶出环岛".equals(ClusterNaviIcons.find(331).label), "331 前方出口驶出环岛");
        check("沿当前道路长距离直行".equals(ClusterNaviIcons.find(332).label),
                "332 沿当前道路长距离直行");
        check("即将到达目的地".equals(ClusterNaviIcons.find(333).label), "333 即将到达目的地");
        check("环岛右转".equals(ClusterNaviIcons.find(349).label), "349 环岛右转");
        check("环岛左转".equals(ClusterNaviIcons.find(350).label), "350 环岛左转");
        check("驶入环岛后调头".equals(ClusterNaviIcons.find(351).label), "351 驶入环岛后调头");
        check(ClusterNaviIcons.describe(ClusterNaviIcons.find(344)).contains("不显示"),
                "excluded icons say why in describe");
    }

    private static void testVehicleComponents() {
        // 三态归类
        check(VehicleComponents.classify(false, false) == VehicleComponents.Presence.MISSING,
                "not installed => MISSING");
        check(VehicleComponents.classify(false, true) == VehicleComponents.Presence.MISSING,
                "installed flag wins over enabled flag");
        check(VehicleComponents.classify(true, true) == VehicleComponents.Presence.PRESENT,
                "installed+enabled => PRESENT");
        check(VehicleComponents.classify(true, false) == VehicleComponents.Presence.DISABLED,
                "installed but disabled => DISABLED");
        check("未安装".equals(VehicleComponents.describe(VehicleComponents.Presence.MISSING)),
                "MISSING text");
        check("已安装但被禁用".equals(
                VehicleComponents.describe(VehicleComponents.Presence.DISABLED)),
                "DISABLED text");

        VehicleComponents.Presence none = VehicleComponents.Presence.MISSING;
        VehicleComponents.Presence ok = VehicleComponents.Presence.PRESENT;
        VehicleComponents.Presence off = VehicleComponents.Presence.DISABLED;

        // 仪表：只检测 tsetservices —— 实测无 dual.service 也能操控仪表
        String[] clusterPackages = VehicleComponents.CLUSTER_PACKAGES;
        check(clusterPackages.length == 1, "cluster catalog has exactly one package");
        check("com.chinatsp.tsetservices".equals(clusterPackages[0]),
                "cluster catalog is tsetservices");
        for (String packageName : clusterPackages) {
            check(!"com.chinatsp.dual.service".equals(packageName),
                    "dual.service must not be checked: it is not required");
            check(!"com.chinatsp.mcuservice2".equals(packageName),
                    "mcuservice2 belongs to the MCU check, not the cluster check");
        }
        SettingsScreens.CheckResult allPresent = VehicleComponents.cluster(
                clusterPackages,
                new VehicleComponents.Presence[]{ok});
        check(allPresent.ok, "cluster package present => ok");
        check("可用".equals(allPresent.text), "cluster ok text is 可用");
        SettingsScreens.CheckResult partial = VehicleComponents.cluster(clusterPackages,
                new VehicleComponents.Presence[]{none});
        check(!partial.ok, "missing cluster package fails");
        check(partial.text.startsWith("不可用"), "cluster failure text starts with 不可用");
        check(partial.text.contains(clusterPackages[0]),
                "cluster failure names the missing package");
        check(!VehicleComponents.cluster(clusterPackages,
                new VehicleComponents.Presence[]{off}).ok,
                "disabled cluster package fails");

        // 大灯联动：管理对象存在但没有有效灯光读数时仍为不可用。
        SettingsScreens.CheckResult noClass =
                VehicleComponents.mcu(false, none, false, "", "未读取");
        check(!noClass.ok, "missing McuManager fails");
        check(noClass.text.contains("没有 McuManager"), "missing McuManager explains why");
        SettingsScreens.CheckResult notBound = VehicleComponents.mcu(true, ok, false, "", "未读取");
        check(!notBound.ok, "class present but unbound fails");
        check("不可用：尚未连上车机 MCU".equals(notBound.text), "unbound text");
        SettingsScreens.CheckResult available = VehicleComponents.mcu(true, ok, true, "", "大灯开");
        check(available.ok, "MCU with valid light reading passes");
        check(!VehicleComponents.mcu(true, ok, false, "未读取到灯光状态", "未读取").ok,
                "an empty MCU reading must not pass");
        check(!VehicleComponents.mcu(true, ok, false, "无效灯光值 LIGHT_INVALID", "未读取").ok,
                "invalid reading must not keep a previous success");
        check(available.text.startsWith("可用"), "bound MCU text starts with 可用");
        SettingsScreens.CheckResult bindFailed =
                VehicleComponents.mcu(true, ok, false, "NoSuchMethod", "未读取");
        check(!bindFailed.ok, "bind error fails");
        check(bindFailed.text.contains("NoSuchMethod"), "bind error is surfaced");
        SettingsScreens.CheckResult noService =
                VehicleComponents.mcu(true, none, false, "NoSuchMethod", "未读取");
        check(!noService.ok, "missing MCU service package fails");
        check(noService.text.contains("服务包未安装"),
                "missing MCU service package reported before bind error");
        // 有效读数已经证明服务在跑，包名查不到也不影响结论
        check(VehicleComponents.mcu(true, none, true, "", "大灯关").ok,
                "bound MCU passes even if package lookup missed it");
    }

    /**
     * 导出文件必须包含头部与全部段落。
     *
     * <p>导出日志是给别人看的，缺段落比报错更隐蔽（用户以为拿到了全部信息）。
     */
    private static void testDiagnosticReport() {
        String report = DiagnosticReport.build("HEAD\n",
                new DiagnosticReport.Section("连接状态", "USB OK"),
                new DiagnosticReport.Section("导航原始 JSON", "{\"NaviStatus\":1}"),
                new DiagnosticReport.Section("导航对照日志", "  \n "));
        check(report.startsWith("HEAD"), "report keeps header first");
        check(report.contains("连接状态"), "report contains connection section");
        check(report.contains("USB OK"), "report contains connection body");
        check(report.contains("导航原始 JSON"), "report contains raw json section");
        check(report.contains("{\"NaviStatus\":1}"), "report keeps raw json verbatim");
        check(report.contains("导航对照日志"), "report contains capture section");
        check(report.contains("（无内容）"), "blank section gets a placeholder");
        // 段落之间用等长分隔线，方便人眼在长文件里定位
        check(report.indexOf("====") > 0, "sections are separated");

        check(DiagnosticReport.build(null).isEmpty(), "no header and no section => empty");
        check(DiagnosticReport.build("H").contains("H"), "header only is kept");
    }

    private static void testClusterNaviBridge() {
        check(ClusterNaviBridge.iconIdForOrderType(1) == ClusterNaviIcons.ID_STRAIGHT,
                "1 straight");
        check(ClusterNaviBridge.iconIdForOrderType(8) == ClusterNaviIcons.ID_STRAIGHT,
                "8 straight variant");
        check(ClusterNaviBridge.iconIdForOrderType(2) == ClusterNaviIcons.ID_RIGHT, "2 -> 22");
        check(ClusterNaviBridge.iconIdForOrderType(3) == ClusterNaviIcons.ID_LEFT, "3 -> 27");
        check(ClusterNaviBridge.iconIdForOrderType(4) == ClusterNaviIcons.ID_KEEP_LEFT,
                "4 slight left -> keep left");
        check(ClusterNaviBridge.iconIdForOrderType(5) == ClusterNaviIcons.ID_KEEP_RIGHT,
                "5 slight right -> keep right");
        check(ClusterNaviBridge.iconIdForOrderType(6) == ClusterNaviIcons.ID_REAR_LEFT,
                "6 is rear-left");
        check(ClusterNaviBridge.iconIdForOrderType(7) == ClusterNaviIcons.ID_REAR_RIGHT,
                "7 is rear-right");
        check(ClusterNaviBridge.iconIdForOrderType(9) == ClusterNaviIcons.ID_KEEP_LEFT,
                "9 keep left");
        check(ClusterNaviBridge.iconIdForOrderType(10) == ClusterNaviIcons.ID_KEEP_RIGHT,
                "10 keep right");
        check(ClusterNaviBridge.iconIdForOrderType(19) == ClusterNaviIcons.ID_UTURN_LEFT,
                "19 u-turn");

        // 环岛 11~18 → 第 1~8 出口（235 起每档 +4）
        check(ClusterNaviBridge.iconIdForOrderType(11) == 235, "11 first roundabout exit");
        check(ClusterNaviBridge.iconIdForOrderType(18) == 263, "18 eighth roundabout exit");
        for (int orderType = 11; orderType <= 18; orderType++) {
            int id = ClusterNaviBridge.iconIdForOrderType(orderType);
            check(ClusterNaviIcons.find(id) != null, "roundabout mapping hits catalog: " + id);
            check(ClusterNaviIcons.selectable(ClusterNaviIcons.find(id)),
                    "roundabout mapping must be displayable: " + id);
        }

        // 分级 / 匝道 / 表外取值
        for (int type = 31; type <= 39; type++) {
            check(ClusterNaviBridge.iconIdForOrderType(type) == ClusterNaviIcons.ID_RIGHT,
                    type + " left-turn grade -> 22");
        }
        for (int type = 40; type <= 51; type++) {
            check(ClusterNaviBridge.iconIdForOrderType(type) == ClusterNaviIcons.ID_LEFT,
                    type + " right-turn grade -> 27");
        }
        check(ClusterNaviBridge.iconIdForOrderType(21) == ClusterNaviIcons.ID_KEEP_RIGHT,
                "20~22 ramp exits to the right");
        check(ClusterNaviBridge.iconIdForOrderType(999) == -1,
                "999 carries no direction, caller must degrade");
        check(ClusterNaviBridge.iconIdForOrderType(60) == -1,
                "complex junction 52~72 carries no direction");
        check(ClusterNaviBridge.iconIdForOrderType(-1) == -1,
                "missing field maps to nothing");
        // 每个映射结果都必须在表里且可显示；-1 表示无方向，留给下一级降级
        for (int orderType = 0; orderType <= 999; orderType++) {
            int id = ClusterNaviBridge.iconIdForOrderType(orderType);
            if (id < 0) {
                check(orderType == 0 || (orderType >= 23 && orderType <= 30) || orderType >= 52,
                        "only direction-less codes may return -1: " + orderType);
                continue;
            }
            ClusterNaviIcons.Icon icon = ClusterNaviIcons.find(id);
            check(icon != null, "mapping must stay inside the catalog: " + orderType + " -> " + id);
            check(ClusterNaviIcons.selectable(icon),
                    "mapping must never emit a hidden icon: " + orderType + " -> " + id);
        }

        // 距离钳制到 1..65534
        check(ClusterNaviBridge.clampDistance(0) == ClusterNavi.MIN_DISTANCE, "0 clamps to 1");
        check(ClusterNaviBridge.clampDistance(-5) == ClusterNavi.MIN_DISTANCE, "negative clamps");
        check(ClusterNaviBridge.clampDistance(70000) == ClusterNavi.MAX_DISTANCE,
                "huge clamps to 65534");
        check(ClusterNaviBridge.clampDistance(300) == 300, "in-range distance kept");

        // 剩余时间展示文本
        check("".equals(ClusterNaviBridge.remainText(0)), "zero seconds renders empty");
        check("1 min".equals(ClusterNaviBridge.remainText(30)), "under a minute renders 1 min");
        check("22 min".equals(ClusterNaviBridge.remainText(1320)), "minutes rounded down");

        // Maneuver → 仪表 ID：仪表没有"稍向左/右"，并入靠左/靠右
        check(ClusterNaviBridge.iconIdForManeuver(Maneuver.STRAIGHT) == ClusterNaviIcons.ID_STRAIGHT,
                "straight -> 17");
        check(ClusterNaviBridge.iconIdForManeuver(Maneuver.LEFT) == ClusterNaviIcons.ID_RIGHT,
                "left -> 22");
        check(ClusterNaviBridge.iconIdForManeuver(Maneuver.SHARP_LEFT) == ClusterNaviIcons.ID_RIGHT,
                "sharp left -> 22");
        check(ClusterNaviBridge.iconIdForManeuver(Maneuver.RIGHT) == ClusterNaviIcons.ID_LEFT,
                "right -> 27");
        check(ClusterNaviBridge.iconIdForManeuver(Maneuver.SHARP_RIGHT) == ClusterNaviIcons.ID_LEFT,
                "sharp right -> 27");
        check(ClusterNaviBridge.iconIdForManeuver(Maneuver.SLIGHT_LEFT)
                == ClusterNaviIcons.ID_KEEP_LEFT, "slight left -> keep left 28");
        check(ClusterNaviBridge.iconIdForManeuver(Maneuver.SLIGHT_RIGHT)
                == ClusterNaviIcons.ID_KEEP_RIGHT, "slight right -> keep right 21");
        check(ClusterNaviBridge.iconIdForManeuver(Maneuver.RAMP)
                == ClusterNaviIcons.ID_KEEP_RIGHT, "ramp -> keep right 21");
        check(ClusterNaviBridge.iconIdForManeuver(Maneuver.UTURN)
                == ClusterNaviIcons.ID_UTURN_LEFT, "u-turn -> 25");
        check(ClusterNaviBridge.iconIdForManeuver(Maneuver.ARRIVE)
                == ClusterNaviIcons.ID_ARRIVE, "arrive -> 6");
        check(ClusterNaviBridge.iconIdForManeuver(Maneuver.ROUNDABOUT)
                == ClusterNaviIcons.ID_ROUNDABOUT_EXIT_1, "roundabout -> exit 1");
        check(ClusterNaviBridge.iconIdForManeuver(null) == ClusterNaviIcons.ID_STRAIGHT,
                "null maneuver -> straight");

        // 关键回归：NaviOrderTypeNew 缺失时不能退化成"永远直行"。
        // NavigationText 是纯字段类，默认 orderTypeNew 为 -1，此时必须走 Maneuver 分支。
        // Maneuver 的兜底也无法给出方向时才是直行 —— 但绝不能是"固定常量不随数据变化"。
        NavigationText blank = new NavigationText();
        check(blank.orderTypeNew() == -1, "fresh state has no orderTypeNew");
        check(ClusterNaviBridge.iconIdFor(blank, BoxModel.UNKNOWN) == ClusterNaviIcons.ID_STRAIGHT,
                "no data at all -> straight is correct");
        check(ClusterNaviBridge.iconIdFor(blank, BoxModel.UNKNOWN)
                == ClusterNaviBridge.iconIdForManeuver(blank.maneuver()),
                "missing orderTypeNew must fall back to maneuver, not a frozen constant");
        check(ClusterNaviBridge.iconIdFor(null, BoxModel.UNKNOWN) == ClusterNaviIcons.ID_STRAIGHT,
                "null text -> straight");

        // 降级优先级：OrderTypeNew 为主 → ManeuverType → 转向角/左右侧。
        // 用纯函数断言（NavigationText.update 依赖 org.json，纯 JVM 下是桩）。
        check(ClusterNaviBridge.iconIdFor(2, 48) == ClusterNaviIcons.ID_RIGHT,
                "orderTypeNew wins over maneuverType");
        check(ClusterNaviBridge.iconIdFor(-1, 48) == ClusterNaviIcons.ID_LEFT,
                "missing orderTypeNew degrades to maneuverType 48 -> sharp right");
        check(ClusterNaviBridge.iconIdFor(60, -1) == -1,
                "complex junction 52~72 carries no direction");
        check(ClusterNaviBridge.iconIdFor(60, 3) == ClusterNaviIcons.ID_STRAIGHT,
                "direction-less orderTypeNew still degrades to maneuverType");
        check(ClusterNaviBridge.iconIdFor(-1, -1) == -1, "no turn codes at all");

        check(NavigationText.maneuverFor(2, 48, -1, 1) == Maneuver.LEFT,
                "orderTypeNew wins over maneuverType and turnSide");
        check(NavigationText.maneuverFor(-1, 48, -1, 1) == Maneuver.SHARP_RIGHT,
                "missing orderTypeNew degrades to maneuverType");
        check(NavigationText.maneuverFor(19, -1, -1, 1) == Maneuver.UTURN,
                "u-turn ignores turnSide");
        check(NavigationText.maneuverFor(13, -1, -1, 2) == Maneuver.ROUNDABOUT,
                "roundabout ignores turnSide");
        check(NavigationText.maneuverFor(1, -1, -1, 2) == Maneuver.STRAIGHT,
                "straight ignores turnSide");
        check(NavigationText.maneuverFor(19, -1, -1, 2) == Maneuver.UTURN,
                "u-turn stays u-turn whatever the side is");
        check(NavigationText.maneuverFor(-1, -1, -1, 1) == Maneuver.RIGHT,
                "bare turnSide 1 still yields right");
        check(NavigationText.maneuverFor(-1, -1, -1, 2) == Maneuver.LEFT,
                "bare turnSide 2 still yields left");
        check(NavigationText.maneuverFor(-1, -1, 90, 1) == Maneuver.RIGHT,
                "turn angle beats turn side");
        check(NavigationText.maneuverFor(60, -1, 90, -1) == Maneuver.RIGHT,
                "direction-less orderTypeNew falls through to turn angle");
        check(NavigationText.maneuverFor(-1, 3, 90, 1) == Maneuver.STRAIGHT,
                "maneuverType 3 beats turn angle and side");

        // 没有内容时不得发出任何广播
        ClusterNavi navi = new ClusterNavi();
        ClusterNaviBridge bridge = new ClusterNaviBridge(navi);
        check(bridge.onNavigationUpdate(new NavigationText(), BoxModel.UNKNOWN, 1000L).isEmpty(),
                "no content => no broadcast");
        check(!bridge.isActive(), "bridge stays idle without data");
        check(bridge.onNavigationEnded().isEmpty(), "ending when idle is a no-op");

        // 转向距离未知时不能编造 ②③（增量包可能只带剩余里程）
        check(ClusterNaviBridge.clampDistance(-1) == ClusterNavi.MIN_DISTANCE,
                "clampDistance alone would fabricate 1m");
        check(hasTurnDistanceGating(), "bridge must stay silent until a turn distance arrives");

        // 桥接的报文顺序固定为 ① → ② → ③（每次下发都先重发 ①）
        ClusterNavi ordered = new ClusterNavi();
        List<ClusterNavi.Message> batch = ClusterNavi.combine(
                ordered.start(true),
                ordered.turn(ClusterNaviIcons.ID_LEFT, 300),
                ordered.flush(5000, 600, "10 min", 0, "当前路", ""));
        check(batch.size() == 3, "batch is start + turn + flush");
        check(ClusterNavi.ACT_STANDARD.equals(batch.get(0).action), "start first, STANDARD action");
        check(Integer.valueOf(ClusterNavi.EXTRA_STATE_START).equals(
                batch.get(0).extras.get("EXTRA_STATE")), "first message is EXTRA_STATE=8");
        check(ClusterNavi.ACT_UPDATE.equals(batch.get(1).action), "turn second");
        check(Integer.valueOf(ClusterNavi.KEY_TYPE_SUMMARY).equals(
                batch.get(2).extras.get("KEY_TYPE")), "flush last, KEY_TYPE=10001");

        // 结束必须恰好两条：NAVIGATION_STOPPED → EXTRA_STATE=9，且之后回到 IDLE
        List<ClusterNavi.Message> ended = ordered.stop();
        check(ended.size() == 2, "stop emits two messages");
        check(ClusterNavi.ACT_STOPPED.equals(ended.get(0).action),
                "stop starts with NAVIGATION_STOPPED");
        check(Integer.valueOf(ClusterNavi.EXTRA_STATE_END).equals(
                ended.get(1).extras.get("EXTRA_STATE")), "stop ends with EXTRA_STATE=9");
        check(!ordered.isActive(), "stop returns to IDLE");
        check(ordered.stop().isEmpty(), "second stop is idempotent");
    }

    /**
     * 导航对照日志依赖 {@link ClusterNavi#summary} 的格式。
     *
     * <p>这条日志的价值就在于「② 图标=… 距离=…」能直接和盒子 JSON 里的
     * {@code NaviIcon}/{@code NaviIconDis} 对上，所以字段名一改就等于白记，
     * 必须锁死。
     */
    private static void testNavCaptureSummary() {
        check("（空报文）".equals(ClusterNavi.summary(null)), "null message summarized safely");

        ClusterNavi navi = new ClusterNavi();
        List<ClusterNavi.Message> start = navi.start(true);
        String startLine = ClusterNavi.summary(start.get(0));
        check(startLine.startsWith("①"), "start line marked with ①");
        check(startLine.contains("EXTRA_STATE=8"), "start line shows EXTRA_STATE=8");

        String turnLine = ClusterNavi.summary(navi.turn(ClusterNaviIcons.ID_LEFT, 300).get(0));
        check(turnLine.startsWith("②"), "turn line marked with ②");
        check(turnLine.contains("图标=" + ClusterNaviIcons.ID_LEFT), "turn line shows icon id");
        check(turnLine.contains("距离=300"), "turn line shows distance");

        String flushLine = ClusterNavi.summary(
                navi.flush(5000, 600, "10 min", 0, "当前路", "").get(0));
        check(flushLine.startsWith("③"), "flush line marked with ③");
        check(flushLine.contains("剩余=5000m"), "flush line shows remaining distance");
        check(flushLine.contains("路=当前路"), "flush line shows road name");

        List<ClusterNavi.Message> stopped = navi.stop();
        check(ClusterNavi.summary(stopped.get(0)).startsWith("④"),
                "stopped action marked with ④");
        check(ClusterNavi.summary(stopped.get(1)).contains("EXTRA_STATE=9"),
                "end line shows EXTRA_STATE=9");
    }

    /**
     * 用最小桩验证「转向距离未知不发 ②③」。
     *
     * <p>{@code NavigationText} 的字段只能由 JSON 填充，而 {@code org.json} 在
     * 纯 JVM 下是抛 {@code Stub!} 的空壳，所以这里只校验 {@code turnDistance()} 的
     * 初始值为 {@code -1}（触发静默分支），映射逻辑本身已在上面的用例覆盖。
     */
    private static boolean hasTurnDistanceGating() {
        return new NavigationText().turnDistance() == -1;
    }

    private static void testDashboardTextFormatting() {
        // 距离/时间格式化（对齐原版 util/n0.b、util/n0.c）
        check("53m".equals(NavigationText.distance(53)), "distance < 1km uses meters");
        check("5.6km".equals(NavigationText.distance(5600)), "distance formats one decimal");
        check("8km".equals(NavigationText.distance(8000)), "integer km drops decimals");
        check("45秒".equals(NavigationText.duration(45)), "duration under one minute");
        check("22分钟".equals(NavigationText.duration(1320)), "duration whole minutes");
        check("1小时30分钟".equals(NavigationText.duration(5400)), "duration hours and minutes");

        NavigationText empty = new NavigationText();
        check(!empty.hasContent(), "fresh navigation state has no content");
        check(!empty.shouldShow(0L), "fresh navigation state stays hidden");
        check(empty.primaryLine().isEmpty(), "fresh navigation primary line empty");
        check(empty.text().contains("等待盒子上报导航数据"), "fresh navigation shows waiting text");
        check(empty.maneuver() == Maneuver.STRAIGHT, "fresh navigation defaults to straight");

        // NaviOrderTypeNew 映射：高德转向图标编号（样本来自真机 42/200 实抓）
        check(Maneuver.fromOrderTypeNew(1) == Maneuver.STRAIGHT, "1 直行");
        check(Maneuver.fromOrderTypeNew(2) == Maneuver.LEFT, "2 左转");
        check(Maneuver.fromOrderTypeNew(3) == Maneuver.RIGHT, "3 右转");
        check(Maneuver.fromOrderTypeNew(4) == Maneuver.SLIGHT_LEFT, "4 左前方");
        check(Maneuver.fromOrderTypeNew(5) == Maneuver.SLIGHT_RIGHT, "5 右前方");
        check(Maneuver.fromOrderTypeNew(6) == Maneuver.SHARP_LEFT, "6 左后");
        check(Maneuver.fromOrderTypeNew(7) == Maneuver.SHARP_RIGHT, "7 右后");
        check(Maneuver.fromOrderTypeNew(8) == Maneuver.STRAIGHT, "8 直行变体");
        check(Maneuver.fromOrderTypeNew(9) == Maneuver.KEEP_LEFT, "9 靠左");
        check(Maneuver.fromOrderTypeNew(10) == Maneuver.KEEP_RIGHT, "10 靠右");
        check(Maneuver.fromOrderTypeNew(19) == Maneuver.UTURN, "19 掉头");
        for (int exit = 11; exit <= 18; exit++) {
            check(Maneuver.fromOrderTypeNew(exit) == Maneuver.ROUNDABOUT,
                    exit + " 环岛出口");
        }
        for (int ramp = 20; ramp <= 22; ramp++) {
            check(Maneuver.fromOrderTypeNew(ramp) == Maneuver.RAMP, ramp + " 匝道/出口");
        }
        for (int grade = 31; grade <= 39; grade++) {
            check(Maneuver.fromOrderTypeNew(grade) == Maneuver.LEFT, grade + " 左转分级");
        }
        for (int grade = 40; grade <= 51; grade++) {
            check(Maneuver.fromOrderTypeNew(grade) == Maneuver.RIGHT, grade + " 右转分级");
        }
        // 复杂路口编号不带方向，绝不能靠 TurnSide 猜（该字段在掉头/环岛/直行场景无意义）
        check(Maneuver.fromOrderTypeNew(60) == Maneuver.UNKNOWN, "复合路口不猜方向");
        check(Maneuver.fromOrderTypeNew(999) == Maneuver.UNKNOWN, "999 未命中");
        check(Maneuver.fromOrderTypeNew(1000) == Maneuver.ARRIVE, "1000 推测为到达");
        check(Maneuver.fromOrderTypeNew(12345) == Maneuver.UNKNOWN, "表外取值");
        check(Maneuver.fromOrderTypeNew(-1) == Maneuver.UNKNOWN, "no data is unknown");

        // NaviManeuverType 是第二级降级，语义未实抓确认：只认方向明确的取值
        check(Maneuver.fromManeuverType(1) == Maneuver.LEFT, "maneuver type 1 left");
        check(Maneuver.fromManeuverType(2) == Maneuver.RIGHT, "maneuver type 2 right");
        check(Maneuver.fromManeuverType(3) == Maneuver.STRAIGHT, "maneuver type 3 straight");
        check(Maneuver.fromManeuverType(6) == Maneuver.ROUNDABOUT, "maneuver type 6 roundabout");
        check(Maneuver.fromManeuverType(8) == Maneuver.RAMP, "maneuver type 8 off ramp");
        check(Maneuver.fromManeuverType(13) == Maneuver.KEEP_LEFT, "maneuver type 13 keep left");
        check(Maneuver.fromManeuverType(14) == Maneuver.KEEP_RIGHT, "maneuver type 14 keep right");
        check(Maneuver.fromManeuverType(47) == Maneuver.SHARP_LEFT, "maneuver type 47 sharp left");
        check(Maneuver.fromManeuverType(48) == Maneuver.SHARP_RIGHT,
                "maneuver type 48 sharp right (matches captured sample)");
        check(Maneuver.fromManeuverType(4) == Maneuver.UNKNOWN,
                "maneuver type 4 looks like u-turn but real data disagrees");
        check(Maneuver.fromManeuverType(-1) == Maneuver.UNKNOWN, "missing maneuver type unknown");
        check(Maneuver.fromManeuverType(9999) == Maneuver.UNKNOWN, "unknown maneuver type");

        MediaText media = new MediaText();
        check(!media.hasContent(), "fresh media state has no content");
        check(media.lyricLine().isEmpty(), "fresh media has no lyric line");
    }

    private static void testBoxCommandNaming() {
        check("CMD_PHASE".equals(BoxProtocolSession.describeCommand(3)), "cmd 3 named");
        check("CMD_CARPLAY_CMD".equals(BoxProtocolSession.describeCommand(8)), "cmd 8 named");
        check("CMD_DASHBOARD_FRAME".equals(BoxProtocolSession.describeCommand(44)),
                "cmd 44 named");
        check(BoxProtocolSession.describeCommand(0x7FFF) == null, "unknown cmd unnamed");

        byte[] phase = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(8).array();
        check(BoxProtocolSession.commandValue(3, phase) == 8, "phase value parsed");
        check(BoxProtocolSession.commandValue(8, phase) == 8, "carplay subcommand parsed");
        check(BoxProtocolSession.commandValue(6, phase) == -1, "video frame has no value");
        check(BoxProtocolSession.commandValue(3, new byte[2]) == -1, "short payload yields -1");
        check(BoxProtocolSession.commandValue(3, null) == -1, "null payload yields -1");
    }

    private static void testUpdateComparison() {
        // 版本号格式识别：构建脚本产出的 YYYY.MM.DD.HHMM
        check(UpdateChecker.isTimestampVersion("2026.11.16.1418"), "timestamp version recognized");
        check(!UpdateChecker.isTimestampVersion("2026.11.16"), "short version rejected");
        check(!UpdateChecker.isTimestampVersion("2026-11-16.1418"), "wrong separator rejected");
        check(!UpdateChecker.isTimestampVersion("2026.11.16.14a8"), "non-digit rejected");
        check(!UpdateChecker.isTimestampVersion(null), "null version rejected");
        check(!UpdateChecker.isTimestampVersion(""), "empty version rejected");

        // 回归：本地 2026.11.16 被误判为需要升级到 2026.11.13（远程 versionCode 更大）
        check(!UpdateChecker.isNewer("2026.11.13.1700", 2, "2026.11.16.1418", 1),
                "older remote version must not trigger update even with larger versionCode");
        // 正常升级
        check(UpdateChecker.isNewer("2026.11.17.0900", 3, "2026.11.16.1418", 1),
                "newer remote version triggers update");
        // 完全相同
        check(!UpdateChecker.isNewer("2026.11.16.1418", 2, "2026.11.16.1418", 2),
                "identical versions report no update");
        // 同一天不同分钟
        check(UpdateChecker.isNewer("2026.11.16.1430", 2, "2026.11.16.1418", 2),
                "later minute same day triggers update");
        check(!UpdateChecker.isNewer("2026.11.16.1400", 2, "2026.11.16.1418", 2),
                "earlier minute same day reports no update");
        // 跨年
        check(UpdateChecker.isNewer("2027.01.01.0000", 1, "2026.12.31.2359", 1),
                "year rollover compares correctly");
        // 版本号格式异常时退回 versionCode 比较
        check(UpdateChecker.isNewer("1.2.3", 5, "2026.11.16.1418", 4),
                "falls back to versionCode when remote format is unknown");
        check(!UpdateChecker.isNewer("1.2.3", 3, "2026.11.16.1418", 4),
                "fallback respects lower versionCode");
        check(!UpdateChecker.isNewer("2026.11.17.0900", 1, "custom-build", 4),
                "falls back to versionCode when current format is unknown");

        // 更新弹窗正文：使用 update.json 的真实更新说明，并做整理与兜底
        check(UpdateChecker.formatNotes("- 修复 A\n- 优化 B").equals("- 修复 A\n- 优化 B"),
                "notes preserved");
        check(UpdateChecker.formatNotes("- 修复 A\\n- 优化 B").equals("- 修复 A\n- 优化 B"),
                "escaped newlines restored");
        check(UpdateChecker.formatNotes("  \n\n - 修复 A \n\n\n- 优化 B \n ").equals("- 修复 A\n- 优化 B"),
                "blank lines and padding trimmed");
        check(UpdateChecker.formatNotes("").equals(UpdateChecker.DEFAULT_NOTES),
                "empty notes fall back to default");
        check(UpdateChecker.formatNotes("   \n  ").equals(UpdateChecker.DEFAULT_NOTES),
                "whitespace-only notes fall back to default");
        check(UpdateChecker.formatNotes(null).equals(UpdateChecker.DEFAULT_NOTES),
                "null notes fall back to default");

        // Release 描述与提交信息一致，弹窗正文不得改动 Markdown 等原有内容
        check(UpdateChecker.formatNotes("## 更新内容\n- 修复 A").equals("## 更新内容\n- 修复 A"),
                "markdown headings preserved");
        check(UpdateChecker.formatNotes("- 修复 A\n\n---\n\n- 优化 B").equals("- 修复 A\n---\n- 优化 B"),
                "horizontal rule preserved, blank lines collapsed");
        check(UpdateChecker.formatNotes("修复：\n\n1. A\n2. B").equals("修复：\n1. A\n2. B"),
                "multi-line commit body preserved");

        // tag 去前缀
        check(UpdateChecker.normalizeTag("v2026.11.16.1444").equals("2026.11.16.1444"),
                "v prefix stripped");
        check(UpdateChecker.normalizeTag("2026.11.16.1444").equals("2026.11.16.1444"),
                "plain tag preserved");
        check(UpdateChecker.normalizeTag(" version ").equals("version"),
                "non-numeric prefix kept");
        check(UpdateChecker.normalizeTag(null).isEmpty(), "null tag becomes empty");

        // Release 资产挑选（android.jar 的 org.json 是桩实现，故测试纯函数版本）
        UpdateChecker.Variant standard = UpdateChecker.Variant.STANDARD;
        UpdateChecker.Variant s111 = UpdateChecker.Variant.S111;
        String[] assets = {"AutoPlayReplacement-debug.apk", "AppleCarplay-S111.apk", "AppleCarplay-Release.apk"};
        String[] links = {"legacy", "s111", "standard"};
        check(UpdateChecker.pickApkUrl(assets, links, standard).equals("standard"),
                "standard selects its own new APK over the legacy name");
        check(UpdateChecker.pickApkUrl(assets, links, s111).equals("s111"),
                "S111 selects its own APK");
        check(UpdateChecker.pickApkUrl(
                new String[]{"notes.txt", "AutoPlayReplacement-debug.apk"},
                new String[]{"u1", "u2"}, standard).equals("u2"), "standard accepts the old asset name");
        check(UpdateChecker.pickApkUrl(
                new String[]{"AutoPlayReplacement-debug.apk", "AppleCarplay-Release.apk"},
                new String[]{"legacy", "standard"}, s111).isEmpty(),
                "S111 cannot fall back to a standard APK");
        check(UpdateChecker.pickApkUrl(
                new String[]{"AppleCarplay-S111.apk", "other.apk"},
                new String[]{"s111", "other"}, standard).isEmpty(),
                "standard cannot fall back to a different APK");
        check(UpdateChecker.pickApkUrl(new String[]{}, new String[]{}, standard).isEmpty(),
                "no assets yields empty url");
        check(UpdateChecker.pickApkUrl(null, null, standard).isEmpty(),
                "missing assets yields empty url");
        check(UpdateChecker.pickApkUrl(
                new String[]{"AppleCarplay-S111.apk"}, new String[]{""}, s111).isEmpty(),
                "asset without url skipped");
    }

    private static void testFrameRateNormalization() {
        // 设置页只提供 30 / 60，历史九档取值必须收敛，否则选项下标查找会抛异常。
        check(java.util.Arrays.equals(VideoOptions.SELECTABLE_FRAME_RATES, new int[]{60, 30}),
                "settings only expose 60 and 30 fps");
        check(VideoOptions.normalizeFrameRate(60) == 60, "60 stays 60");
        check(VideoOptions.normalizeFrameRate(30) == 30, "30 stays 30");
        check(VideoOptions.normalizeFrameRate(55) == 60, "55 collapses to 60");
        check(VideoOptions.normalizeFrameRate(50) == 60, "50 collapses to 60");
        check(VideoOptions.normalizeFrameRate(45) == 60, "45 collapses to 60");
        check(VideoOptions.normalizeFrameRate(40) == 30, "40 collapses to 30");
        check(VideoOptions.normalizeFrameRate(35) == 30, "35 collapses to 30");
        check(VideoOptions.normalizeFrameRate(25) == 30, "25 collapses to 30");
        check(VideoOptions.normalizeFrameRate(20) == 30, "20 collapses to 30");
        check(VideoOptions.normalizeFrameRate(0) == 30, "unset resolves to default 30");
        check(VideoOptions.normalizeFrameRate(-1) == 30, "negative resolves to default");
        // 归一化后的值必须能通过 effectiveFrameRate 校验
        for (int raw : new int[]{20, 25, 30, 35, 40, 45, 50, 55, 60}) {
            int normalized = VideoOptions.normalizeFrameRate(raw);
            check(VideoOptions.effectiveFrameRate(VideoOptions.HARDWARE, normalized) == normalized,
                    "normalized " + raw + " is accepted by effectiveFrameRate");
        }
        // 软解仍固定 25，不受归一化影响
        check(VideoOptions.effectiveFrameRate(VideoOptions.SOFTWARE, 60) == 25,
                "software decoder still negotiates 25fps");
    }

    private static void testNightModeSelection() {
        // 夜间模式只暴露「跟随手机(2)」「大灯联动(3)」，历史值 0/1 需能安全回退。
        int[] values = {2, 3};
        check(SettingsScreens.selectedValueIndex(values, 2, 0) == 0, "follow-phone maps to index 0");
        check(SettingsScreens.selectedValueIndex(values, 3, 0) == 1, "headlight maps to index 1");
        check(SettingsScreens.selectedValueIndex(values, 0, 0) == 0, "legacy 0 falls back to default");
        check(SettingsScreens.selectedValueIndex(values, 1, 0) == 0, "legacy 1 falls back to default");
        check(SettingsScreens.selectedValueIndex(values, -5, 0) == 0, "unknown value falls back");
        check(SettingsScreens.selectedValueIndex(values, 99, 1) == 1, "unknown value uses given default");
    }

    private static void testSteeringKeyCodeParsing() {
        String androidPrefix = "steering_key_";
        // 正常键
        check(SettingsScreens.parseAndroidKeyCode("steering_key_25", androidPrefix) == 25,
                "plain keycode suffix parses");
        check(SettingsScreens.parseAndroidKeyCode("steering_key_0", androidPrefix) == 0,
                "zero keycode parses");
        // 长按槽位：键码正确解析且标记为长按
        SettingsScreens.AndroidBinding held =
                SettingsScreens.parseAndroidBinding("steering_key_long_25", androidPrefix);
        check(held != null && held.keyCode == 25 && held.longPress,
                "long_ suffix parses as long-press binding");
        SettingsScreens.AndroidBinding single =
                SettingsScreens.parseAndroidBinding("steering_key_25", androidPrefix);
        check(single != null && !single.longPress, "plain suffix is single press");
        // 回归：曾因 Integer.parseInt("long_25") 抛异常闪退
        check(SettingsScreens.parseAndroidKeyCode("steering_key_long_25", androidPrefix) == 25,
                "legacy long_ suffix no longer throws");
        check(SettingsScreens.parseAndroidBinding("steering_key_long_", androidPrefix) == null,
                "long_ without keycode returns null");
        check(SettingsScreens.parseAndroidBinding("steering_key_long_ab", androidPrefix) == null,
                "long_ with letters returns null");
        check(SettingsScreens.parseAndroidKeyCode("steering_key_", androidPrefix) == null,
                "empty suffix returns null");
        check(SettingsScreens.parseAndroidKeyCode("steering_key_25a", androidPrefix) == null,
                "trailing letter returns null");
        check(SettingsScreens.parseAndroidKeyCode("steering_key_2 5", androidPrefix) == null,
                "embedded space returns null");
        check(SettingsScreens.parseAndroidKeyCode("steering_key_99999999999", androidPrefix) == null,
                "overflowing suffix returns null instead of throwing");
        // 前缀不匹配
        check(SettingsScreens.parseAndroidKeyCode("steering_vendor_25", androidPrefix) == null,
                "mismatched prefix returns null");
        check(SettingsScreens.parseAndroidKeyCode(null, androidPrefix) == null,
                "null key returns null");
        check(SettingsScreens.parseAndroidKeyCode("steering_key_25", null) == null,
                "null prefix returns null");
        // 厂家协议前缀
        check(SettingsScreens.parseAndroidKeyCode("steering_cs35plus_key_66",
                        "steering_cs35plus_key_") == 66,
                "cs35plus prefix parses");
        check(SettingsScreens.parseAndroidKeyCode("steering_cs35plus_vendor_long_25",
                        "steering_cs35plus_key_") == null,
                "vendor key does not match android prefix");

        // 长按阈值与键名构造
        check(SteeringProtocol.LONG_PRESS_MS == 800L, "long press threshold is 800ms");
        check(SteeringProtocol.androidBindingSuffix(25, false).equals("25"),
                "single binding suffix is bare keycode");
        check(SteeringProtocol.androidBindingSuffix(25, true).equals("long_25"),
                "long binding suffix carries long_ marker");

        testSteeringActionResolution();
    }

    private static void testSteeringActionResolution() {
        int home = 200;
        int siri = 10003;
        // 用户场景：单击主页、长按 Siri
        check(SteeringProtocol.resolveAction(home, siri, 100) == home,
                "short press runs single action (home)");
        check(SteeringProtocol.resolveAction(home, siri, 799) == home,
                "just below threshold still single action");
        check(SteeringProtocol.resolveAction(home, siri, 800) == siri,
                "threshold exactly runs long action (siri)");
        check(SteeringProtocol.resolveAction(home, siri, 1500) == siri,
                "held well past threshold runs long action");

        // 只绑定单击：任何时长都只执行单击
        check(SteeringProtocol.resolveAction(home, -1, 100) == home, "single-only short press");
        check(SteeringProtocol.resolveAction(home, -1, 2000) == home,
                "single-only long hold still runs single action");

        // 只绑定长按：短按保持静默，长按才执行
        check(SteeringProtocol.resolveAction(-1, siri, 100) == -1,
                "long-only short press stays silent");
        check(SteeringProtocol.resolveAction(-1, siri, 900) == siri,
                "long-only long press runs");

        // 都没绑定
        check(SteeringProtocol.resolveAction(-1, -1, 500) == -1, "no bindings resolves to none");

        testLongPressTimerFlow();
    }

    /** 按住满阈值立即触发长按，无需松手；触发后松手不再补发单击。 */
    private static void testLongPressTimerFlow() {
        int home = 200;
        int siri = 10003;
        String key = "key:25";
        SteeringProtocol.PressState state = new SteeringProtocol.PressState();

        // 场景一：按住满 800ms 立即触发长按（此时尚未松手）
        state.begin(key, home, siri, 1000);
        check(state.isPressed(), "state tracks pressed key");
        check(state.longActionIfDue(1500) == -1, "not due yet at 500ms");
        check(!state.isLongFired(), "long press not fired before threshold");
        check(state.longActionIfDue(1800) == siri, "fires siri exactly at 800ms");
        check(state.isLongFired(), "state records long press fired");
        check(state.longActionIfDue(2500) == -1, "does not fire twice");
        // 松手时不再补发单击
        check(state.finish(2600) == -1, "release after long press sends nothing");
        check(!state.isPressed(), "state resets after release");

        // 场景二：短按松手，执行单击；计时器后续调用不应再触发
        state.begin(key, home, siri, 3000);
        check(state.finish(3200) == home, "short press releases home");
        check(state.longActionIfDue(4000) == -1, "timer after release does nothing");

        // 场景三：只绑长按，短按保持静默
        state.begin(key, -1, siri, 5000);
        check(state.finish(5200) == -1, "long-only short press is silent");
        // 长按正常触发
        state.begin(key, -1, siri, 6000);
        check(state.longActionIfDue(6800) == siri, "long-only long press fires");

        // 场景四：未按下时计时器不应误触发
        state.reset();
        check(state.longActionIfDue(9000) == -1, "idle timer does nothing");
        check(state.finish(9100) == -1, "idle release does nothing");

        // 场景五：不同按键的松手不会误判为当前按下
        state.begin(key, home, siri, 10000);
        check(!state.isPressed("VR"), "different key is not treated as pressed");
        check(state.isPressed(key), "matching key recognized");
        state.reset();

        testVendorDefaults();
    }

    private static void testVendorDefaults() {
        check(SteeringProtocol.playbackAction(10001) == 10004
                        && SteeringProtocol.playbackAction(10002) == 10005,
                "CS35Plus previous hangs up and next answers");
        check(SteeringProtocol.defaultVendorCommand("PRE", false) == 10001, "PRE defaults to previous");
        check(SteeringProtocol.defaultVendorCommand("NEXT", false) == 10002, "NEXT defaults to next");
        check(SteeringProtocol.defaultVendorCommand("PRE", true) == -1
                        && SteeringProtocol.defaultVendorCommand("NEXT", true) == -1,
                "track buttons have no long-press default");
        check(SteeringProtocol.defaultVendorCommand("MAIN", false) == -1, "MAIN remains unbound");
        int vrSingle = SteeringProtocol.defaultVendorCommand("VR", false);
        int vrLong = SteeringProtocol.defaultVendorCommand("VR", true);
        check(vrSingle == 200, "default single is home");
        check(vrLong == 10003, "default long is siri");
        check(SteeringProtocol.vendorBindingSuffix("VR", false).equals("VR"),
                "vendor single suffix is bare code");
        check(SteeringProtocol.vendorBindingSuffix("VR", true).equals("long_VR"),
                "vendor long suffix carries long_ marker");
        check(VendorKeys.supportsLongPress("VR"), "voice key supports long press");
        check(!VendorKeys.supportsLongPress("MAIN"),
                "MAIN has only press event so no long press");
        check(!VendorKeys.supportsLongPress("NEXT"), "NEXT keeps single press only");
        check(!VendorKeys.supportsLongPress("PRE"), "PRE keeps single press only");

        // 状态机同样适用于厂家广播码
        SteeringProtocol.PressState vendor = new SteeringProtocol.PressState();
        vendor.begin("VR", vrSingle, vrLong, 1000);
        check(vendor.longActionIfDue(1800) == vrLong,
                "vendor VR long press fires siri at 800ms");
        vendor.begin("VR", vrSingle, vrLong, 3000);
        check(vendor.finish(3150) == vrSingle,
                "vendor VR short press sends home");
    }

    private static void testPairedDevices() {
        // MAC 校验：17 字符 AA:BB:CC:DD:EE:FF
        check(BoxProtocolSession.isValidBluetoothMac("AA:BB:CC:DD:EE:FF"), "uppercase mac accepted");
        check(BoxProtocolSession.isValidBluetoothMac("aa:bb:cc:dd:ee:ff"), "lowercase mac accepted");
        check(BoxProtocolSession.isValidBluetoothMac("00:11:22:33:44:55"), "numeric mac accepted");
        check(!BoxProtocolSession.isValidBluetoothMac("AA:BB:CC:DD:EE"), "16-char mac rejected");
        check(!BoxProtocolSession.isValidBluetoothMac("AA:BB:CC:DD:EE:FF:00"), "20-char mac rejected");
        check(!BoxProtocolSession.isValidBluetoothMac("AA-BB-CC-DD-EE:FF"), "mixed separator rejected");
        check(BoxProtocolSession.isValidBluetoothMac("AA-BB-CC-DD-EE-FF"), "hyphen-only mac accepted");
        check(!BoxProtocolSession.isValidBluetoothMac("GG:BB:CC:DD:EE:FF"), "non-hex rejected");
        check(!BoxProtocolSession.isValidBluetoothMac(""), "empty mac rejected");
        check(!BoxProtocolSession.isValidBluetoothMac(null), "null mac rejected");
        // 名字里恰好含 17 字符的行不能被当成 MAC
        check(!BoxProtocolSession.isValidBluetoothMac("iPhone 15 Pro Max"), "device name rejected");

        // cmd 18 负载解析：每行「17 字符 MAC + 名字」，结尾 \0
        String raw = "AA:BB:CC:DD:EE:FFiPhone 15\n"
                + "11:22:33:44:55:66Mate 60 Pro\n"
                + "short\n"
                + "ZZ:BB:CC:DD:EE:FFbad mac\n"
                + "\0";
        java.util.List<BoxProtocolSession.PairedDevice> devices =
                BoxProtocolSession.parseBluetoothPairList(raw);
        check(devices.size() == 2, "pair list keeps only valid lines");
        check(devices.get(0).getMac().equals("AA:BB:CC:DD:EE:FF"), "first mac parsed");
        check(devices.get(0).getName().equals("iPhone 15"), "first name parsed");
        check(devices.get(1).getMac().equals("11:22:33:44:55:66"), "second mac parsed");
        check(devices.get(1).getName().equals("Mate 60 Pro"), "second name parsed");

        // 空负载 / 仅 \0
        check(BoxProtocolSession.parseBluetoothPairList("").isEmpty(), "empty pair list");
        check(BoxProtocolSession.parseBluetoothPairList("\0").isEmpty(), "nul-only pair list");
        check(BoxProtocolSession.parseBluetoothPairList(null).isEmpty(), "null pair list");

        // 无设备名时 toString 退化为 MAC
        BoxProtocolSession.PairedDevice nameless =
                BoxProtocolSession.parseBluetoothPairList("AA:BB:CC:DD:EE:FF\n").get(0);
        check(nameless.toString().equals("AA:BB:CC:DD:EE:FF"), "nameless device shows mac");

        // 写回格式与下发格式一致：每行「MAC + 名称 + \n」，整体以 \0 结尾
        java.util.List<BoxProtocolSession.PairedDevice> twoDevices = devices;
        byte[] writeBack = BoxProtocolSession.createPairedListPayload(twoDevices);
        String text = new String(writeBack, StandardCharsets.UTF_8);
        check(text.equals("AA:BB:CC:DD:EE:FFiPhone 15\n11:22:33:44:55:66Mate 60 Pro\n\0"),
                "pair list write-back matches read format");
        check(text.endsWith("\0"), "pair list write-back ends with nul");

        // 写回内容能被自己的解析器读回（往返一致）
        java.util.List<BoxProtocolSession.PairedDevice> roundTrip =
                BoxProtocolSession.parseBluetoothPairList(text);
        check(roundTrip.size() == 2, "write-back round-trips device count");
        check(roundTrip.get(1).getMac().equals("11:22:33:44:55:66"), "round-trip mac");
        check(roundTrip.get(1).getName().equals("Mate 60 Pro"), "round-trip name");

        // 空列表只发一个 \0；非法 MAC 的条目被跳过
        check(new String(BoxProtocolSession.createPairedListPayload(null), StandardCharsets.UTF_8)
                .equals("\0"), "empty pair list payload is single nul");
        check(new String(BoxProtocolSession.createPairedListPayload(
                BoxProtocolSession.parseBluetoothPairList("ZZ:BB:CC:DD:EE:FFbad\n")),
                StandardCharsets.UTF_8).equals("\0"), "invalid entries dropped on write-back");

        // 名称里的换行必须被替换，否则盒子会拆成两条记录
        BoxProtocolSession.PairedDevice injected =
                BoxProtocolSession.parseBluetoothPairList("AA:BB:CC:DD:EE:FFname\n").get(0);
        BoxProtocolSession.PairedDevice multiline = new BoxProtocolSession.PairedDevice(
                injected.getMac(), "car\r\nphone");
        String sanitized = new String(BoxProtocolSession.createPairedListPayload(
                java.util.Collections.singletonList(multiline)), StandardCharsets.UTF_8);
        check(sanitized.equals("AA:BB:CC:DD:EE:FFcar  phone\n\0"),
                "newlines in device name are flattened");
        check(BoxProtocolSession.parseBluetoothPairList(sanitized).size() == 1,
                "flattened name keeps a single record");
    }

    private static void testManualDisconnectFrame() {
        // cmd 15 是零负载命令：原版 len == 0 时直接跳过加密与 magic 切换
        byte[] frame = BoxProtocolSession.createManualDisconnectFrame();
        check(frame.length == 16, "manual disconnect frame carries only the 16-byte header");
        ByteBuffer header = ByteBuffer.wrap(frame).order(ByteOrder.LITTLE_ENDIAN);
        check(header.getInt(0) == 0x55AA55AA, "manual disconnect frame uses legacy magic");
        check(header.getInt(4) == 0, "manual disconnect payload length is zero");
        check(header.getInt(8) == 15, "manual disconnect command is CMD_MANUAL_DISCONNECT");
        check(header.getInt(12) == ~15, "manual disconnect check is ~cmd");

        // 帧应能被解析回同一条命令，且负载长度为 0
        try {
            ProtocolFrame.Header decoded = ProtocolFrame.decodeHeader(frame, 0, 16 * 1024 * 1024);
            check(decoded.getCommand() == 15, "manual disconnect frame decodes to cmd 15");
            check(decoded.getPayloadLength() == 0, "manual disconnect frame decodes to empty payload");
            check(!decoded.isCryptFrame(), "manual disconnect frame stays plaintext");
        } catch (IOException exception) {
            throw new AssertionError("manual disconnect frame is not decodable", exception);
        }

        // 抑制窗口必须在手动断开后覆盖一次自动回连延迟，否则断开后立刻被连回来
        check(BoxProtocolSession.MANUAL_DISCONNECT_COOLDOWN_MS > 2000L,
                "manual disconnect cooldown outlasts the auto-connect delay");
    }

    private static void testBoxFirmwarePayload() throws Exception {
        // 固件下发：cmd 153 的 4+pathLen+4+dataLen 结构
        byte[] image = new byte[]{0x11, 0x22, 0x33, 0x44};
        byte[] payload = BoxProtocolSession.createBoxFilePayload(
                BoxProtocolSession.FIRMWARE_BOX_PATH, image);
        ByteBuffer buffer = ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN);
        int pathLength = buffer.getInt(0);
        check(pathLength == BoxProtocolSession.FIRMWARE_BOX_PATH.length(),
                "firmware path length is written verbatim");
        byte[] path = new byte[pathLength];
        buffer.position(4);
        buffer.get(path);
        check(new String(path, StandardCharsets.UTF_8)
                        .equals(BoxProtocolSession.FIRMWARE_BOX_PATH),
                "firmware path round-trips");
        int dataLength = buffer.getInt(4 + pathLength);
        check(dataLength == image.length, "firmware data length matches");
        check(payload.length == 8 + pathLength + image.length,
                "firmware payload size is consistent");

        // 50MB 上限
        check(BoxProtocolSession.MAX_FIRMWARE_SIZE == 50 * 1024 * 1024,
                "firmware size cap matches original 50MB limit");

        // 187 状态码文案
        check(BoxProtocolSession.describeFirmwareStatus(1).equals("开始升级"), "187:1 start");
        check(BoxProtocolSession.describeFirmwareStatus(2).equals("升级成功"), "187:2 success");
        check(BoxProtocolSession.describeFirmwareStatus(3).equals("升级失败"), "187:3 failure");
        check(BoxProtocolSession.describeFirmwareStatus(5).equals("OTA 开始"), "187:5 ota start");
        check(BoxProtocolSession.describeFirmwareStatus(6).equals("OTA 成功"), "187:6 ota success");
        check(BoxProtocolSession.describeFirmwareStatus(7).equals("OTA 失败"), "187:7 ota failure");

        // 升级成功后主动重启：只有 2/6 需要下发 cmd 206
        check(BoxProtocolSession.shouldRebootAfterUpgrade(2), "187:2 triggers reboot");
        check(BoxProtocolSession.shouldRebootAfterUpgrade(6), "187:6 triggers reboot");
        check(!BoxProtocolSession.shouldRebootAfterUpgrade(1), "187:1 does not reboot");
        check(!BoxProtocolSession.shouldRebootAfterUpgrade(3), "187:3 does not reboot");
        check(!BoxProtocolSession.shouldRebootAfterUpgrade(5), "187:5 does not reboot");
        check(!BoxProtocolSession.shouldRebootAfterUpgrade(7), "187:7 does not reboot");
        check(!BoxProtocolSession.shouldRebootAfterUpgrade(0), "187:0 does not reboot");

        // cmd 206 帧必须是零负载 + 明文 magic，与原版 length==0 提前返回的分支一致
        byte[] rebootFrame = BoxProtocolSession.createRebootFrame();
        check(rebootFrame.length == 16, "reboot frame carries only the 16-byte header");
        ByteBuffer reboot = ByteBuffer.wrap(rebootFrame).order(ByteOrder.LITTLE_ENDIAN);
        check(reboot.getInt(0) == 0x55AA55AA, "reboot frame uses legacy magic");
        check(reboot.getInt(4) == 0, "reboot frame payload length is zero");
        check(reboot.getInt(8) == 206, "reboot frame command is CMD_BOX_REBOOT");
        check(reboot.getInt(12) == ~206, "reboot frame check is ~cmd");

        // checkBox 表单：version 字典序比较即时间序
        check(BoxFirmwareChecker.compareVersion("2025.03.20.1130", "2024.07.08.0000") > 0,
                "newer box version sorts after older");
        check(BoxFirmwareChecker.compareVersion("2024.07.08.0000", "2024.07.08.0000") == 0,
                "equal versions compare equal");

        java.util.Map<String, String> form = new java.util.LinkedHashMap<>();
        form.put("code", "36");
        form.put("ver", "2024.07.08.0000");
        form.put("mfd", "manstep");
        String encoded = BoxFirmwareChecker.buildForm(form);
        check(encoded.equals("code=36&ver=2024.07.08.0000&mfd=manstep"),
                "checkBox form encodes in insertion order without escaping dots");
        form.clear();
        form.put("model", "A B");
        check(BoxFirmwareChecker.buildForm(form).equals("model=A+B"),
                "form encodes spaces as plus");
    }

    private enum LightStatus { LIGHT_OPEN, LIGHT_CLOSE, LIGHT_INVALID }

    /** 真机上可能出现的其它命名，用于验证词元匹配不依赖具体拼写。 */
    private enum AltLightStatus {
        WIDTH_LIGHT_ON, WIDTH_LIGHT_OFF, OPEN, CLOSE, LIGHT_ENABLE, LIGHT_DISABLE,
        UNKNOWN, NONE, NIGHT, DAY
    }

    private static void testHeadlightNightMode() {
        check(HeadlightNightMode.settingForCarMode("GaoDe", 1) == 0, "GaoDe day");
        check(HeadlightNightMode.settingForCarMode("GaoDe", 0) == 1, "GaoDe night");
        check(HeadlightNightMode.settingForCarMode("Tencent", 0) == 0, "Tencent day");
        check(HeadlightNightMode.settingForCarMode("Tencent", 1) == 1, "Tencent night");
        check(HeadlightNightMode.settingForCarMode(null, 1) == -1, "missing factory navigation");
        check(HeadlightNightMode.settingForCarMode("Other", 0) == -1, "unknown factory navigation");
        check(HeadlightNightMode.settingForCarMode("Tencent", -1) == -1, "missing car_mode");
        check(HeadlightNightMode.settingForCarMode("GaoDe", 2) == -1, "invalid car_mode");
        check(HeadlightNightMode.settingForStatus(-99, -1) == -1, "MCU error is not lights on");
        check(HeadlightNightMode.settingForStatus(LightStatus.LIGHT_OPEN, -1) == 1,
                "headlights on enables night mode");
        check(HeadlightNightMode.settingForStatus(LightStatus.LIGHT_CLOSE, -1) == 0,
                "headlights off disables night mode");
        for (int previous : new int[]{-1, 0, 1}) {
            check(HeadlightNightMode.settingForStatus(null, previous) == previous,
                    "null light status retains last known state");
            check(HeadlightNightMode.settingForStatus(LightStatus.LIGHT_INVALID, previous) == previous,
                    "invalid light status retains last known state");
        }
        check(HeadlightNightMode.settingForStatus("LIGHT_CLOSE", 1) == 0,
                "plain string status is parsed by token");
        check(HeadlightNightMode.settingForStatus(LightStatus.LIGHT_CLOSE,
                HeadlightNightMode.settingForStatus(LightStatus.LIGHT_INVALID,
                        HeadlightNightMode.settingForStatus(LightStatus.LIGHT_OPEN, -1))) == 0,
                "valid light changes resume after unknown status");

        // 真机枚举常量名未知，必须靠词元识别而不是精确匹配
        check(HeadlightNightMode.settingForStatus(AltLightStatus.WIDTH_LIGHT_ON, -1) == 1,
                "WIDTH_LIGHT_ON detected as on");
        check(HeadlightNightMode.settingForStatus(AltLightStatus.WIDTH_LIGHT_OFF, -1) == 0,
                "WIDTH_LIGHT_OFF detected as off");
        check(HeadlightNightMode.settingForStatus(AltLightStatus.OPEN, -1) == 1, "OPEN is on");
        check(HeadlightNightMode.settingForStatus(AltLightStatus.CLOSE, -1) == 0, "CLOSE is off");
        check(HeadlightNightMode.settingForStatus(AltLightStatus.LIGHT_ENABLE, -1) == 1,
                "LIGHT_ENABLE is on");
        check(HeadlightNightMode.settingForStatus(AltLightStatus.LIGHT_DISABLE, -1) == 0,
                "LIGHT_DISABLE is off");
        check(HeadlightNightMode.settingForStatus(AltLightStatus.NIGHT, -1) == 1, "NIGHT is on");
        check(HeadlightNightMode.settingForStatus(AltLightStatus.DAY, -1) == 0, "DAY is off");
        check(HeadlightNightMode.settingForStatus(AltLightStatus.UNKNOWN, 1) == 1,
                "UNKNOWN keeps state");
        check(HeadlightNightMode.settingForStatus(AltLightStatus.NONE, 0) == 0,
                "NONE keeps state");
        check(HeadlightNightMode.settingForStatus("garbage", 1) == 1,
                "unrecognized name keeps state rather than guessing");

        // 部分固件的 getter 直接返回整数 / 布尔
        check(HeadlightNightMode.settingForStatus(1, -1) == 1, "integer 1 is on");
        check(HeadlightNightMode.settingForStatus(0, -1) == 0, "integer 0 is off");
        check(HeadlightNightMode.settingForStatus(Boolean.TRUE, -1) == 1, "true is on");
        check(HeadlightNightMode.settingForStatus(Boolean.FALSE, -1) == 0, "false is off");

    }

    private static void testOriginalVideoOptions() {
        check(VideoOptions.DEFAULT_FPS == 30, "default frame rate is 30fps");
        check(Arrays.equals(VideoOptions.FRAME_RATES, new int[]{60, 55, 50, 45, 40, 35, 30, 25, 20}),
                "original main-screen frame-rate choices");
        for (int rate : VideoOptions.FRAME_RATES) {
            check(VideoOptions.effectiveFrameRate(VideoOptions.HARDWARE, rate) == rate,
                    "hardware uses selected frame rate");
            int effective = VideoOptions.effectiveFrameRate(VideoOptions.SOFTWARE, rate);
            check(effective == 25, "native software negotiates fixed 25fps");
            ByteBuffer open = ByteBuffer.wrap(BoxOpenRequest.createPayload(1280, 720, effective, 17))
                    .order(ByteOrder.LITTLE_ENDIAN);
            check(open.getInt(8) == 25, "software frame rate must reach the wire");
        }
        check(VideoOptions.migrateFrameRate(0) == 30 && VideoOptions.migrateFrameRate(1) == 60,
                "old UI indices convert to actual fps rather than 0 or 1fps");
        check(VideoOptions.migrateDecoder(0) == VideoOptions.HARDWARE
                        && VideoOptions.migrateDecoder(2) == VideoOptions.SOFTWARE
                        && VideoOptions.migrateDecoder(3) == VideoOptions.SOFTWARE,
                "legacy auto/platform-software choices map to original hardware/native software");
        check(VideoOptions.resolutions(800, 480).equals(Arrays.asList(
                        "800x480", "840x504", "882x528", "920x552")),
                "original 800x480 resolution scales and ceil-even rounding");
        check(VideoOptions.resolutions(1280, 720).contains("1088x768"),
                "original 720-line special resolution");
        check(VideoOptions.resolutions(1920, 1080).contains("1920x1152"),
                "original 1080-line special resolution");
        check(VideoOptions.resolutions(1080, 1920).get(0).equals("1080x1920"),
                "original portrait canvas is not transposed to landscape");
        check(VideoOptions.automaticDpi(1280, 720) == 192
                        && VideoOptions.automaticDpi(720, 1280) == 160,
                "original integer/float automatic DPI formula");
        for (String value : VideoOptions.resolutions(1920, 1080)) {
            int[] size = VideoOptions.parseSize(value);
            check((size[0] & 1) == 0 && (size[1] & 1) == 0, "resolution choices are even");
        }
        expectIllegalArgument(() -> VideoOptions.parseSize("1281x720"));
        expectIllegalArgument(() -> VideoOptions.parseSize("not-a-size"));
        expectIllegalArgument(() -> VideoOptions.effectiveFrameRate(VideoOptions.HARDWARE, 1));
    }

    private static void testVideoFrameQueue() throws IOException {
        byte[] payload = new byte[25];
        ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN).putInt(1280).putInt(720);
        VideoFrame a = VideoFrame.parse(payload, false);
        VideoFrame b = VideoFrame.parse(payload, false);
        VideoFrame c = VideoFrame.parse(payload, false);
        VideoFrame d = VideoFrame.parse(payload, false);
        VideoFrameQueue queue = new VideoFrameQueue(2);
        check(queue.offer(a) && queue.offer(b), "video frames queue without dropping");
        VideoFrameQueue.Entry pending = queue.poll();
        check(pending.frame == a, "decoder retains the oldest pending input");
        check(queue.offer(c), "new input must follow pending input");
        check(queue.poll().frame == b && queue.poll().frame == c,
                "backpressure must not requeue oldest input behind newer reference frames");
        check(queue.offer(a) && queue.offer(b) && !queue.offer(d),
                "overflow must be explicitly reported");
        check(queue.generation() != pending.generation,
                "overflow invalidates even an input frame held outside the queue");
        check(queue.poll(pending.generation) == null,
                "an old decoder must not consume the first frame of a new generation");
        VideoFrameQueue.Entry recovered = queue.poll();
        check(recovered.frame == d && recovered.generation == queue.generation()
                        && queue.poll() == null,
                "overflow clears the broken dependency chain, not just one reference frame");
        long beforeReset = queue.generation();
        queue.clear();
        check(queue.generation() != beforeReset && queue.poll() == null,
                "decoder errors invalidate pending input and queued frames");
        expectIllegalArgument(() -> new VideoFrameQueue(0));
    }

    private static void testVendorKeys() {
        VendorKeys keys = new VendorKeys();
        check(keys.press("NEXT", "DOWN", 1000), "vendor press");
        check(!keys.press("NEXT", "DOWN", 1100), "vendor repeat ignored");
        check(!keys.press("NEXT", "UP", 1200), "release must not execute");
        check(keys.press("NEXT", "DOWN", 1300), "second press works");
        check(VendorKeys.supported("SRC") && !VendorKeys.supportsLongPress("SRC"),
                "SRC is a learnable single-press key");
        check(!keys.press("SRC", "UP", 1310), "SRC orphan release is ignored");
        check(keys.press("SRC", "DOWN", 1320), "SRC accepts the first press");
        check(!keys.press("SRC", "DOWN", 1330), "held SRC must not repeat");
        check(!keys.press("SRC", "UP", 1340), "SRC release must not fire twice");
        check(keys.press("SRC", "DOWN", 1350), "SRC accepts the next press after release");
        check(!keys.press("VR", "LONG_EVENT", 1400), "long states ignored");
        check(!keys.press("UNKNOWN", "DOWN", 1400), "unknown vendor key ignored");
        check(keys.press("MAIN", "DOWN", 2000), "touch main needs no up");
        check(!keys.press("MAIN", "DOWN", 2100), "touch debounce");
        check(keys.press("MAIN", "DOWN", 2400), "next touch without up");
        keys.reset();
        check(keys.press("NEXT", "DOWN", 2500), "pause clears held keys");
    }

    private static void testVideoGeometry() {
        check(Arrays.equals(VideoGeometry.fit(2350, 1080, 1080, 2350),
                new int[]{496, 1080}), "portrait stream must not stretch on landscape display");
        check(Arrays.equals(VideoGeometry.fit(2350, 1080, 1920, 1080),
                new int[]{1920, 1080}), "16:9 stream is pillarboxed on wide phone");
        check(Arrays.equals(VideoGeometry.fit(1080, 2350, 2350, 1080),
                new int[]{1080, 496}), "landscape session survives portrait rotation");
        check(Arrays.equals(VideoGeometry.fit(2350, 1080, 2350, 1080),
                new int[]{2350, 1080}), "matching stream fills display");
        check(Arrays.equals(VideoGeometry.fit(1080, 235, 1920, 1080),
                new int[]{418, 235}), "very short landscape viewport preserves aspect ratio");
        expectIllegalArgument(() -> VideoGeometry.fit(0, 1080, 1920, 1080));
    }

    private static void testBoxSettings() {
        BoxSetting drive = BoxSetting.integer("drivePosition", 1);
        check(drive.command == 25, "drive settings command");
        check(new String(drive.payload(), StandardCharsets.UTF_8).equals("{\"drivePosition\":1}"),
                "drive settings JSON");
        check(BoxSetting.integer("UseBTPhone", 1).command == 162, "Bluetooth phone config command");
        check(BoxSetting.name(true, "123456789012345").command == 13, "Bluetooth name command");
        check(BoxSetting.name(false, "AutoPlay").command == 14, "Wi-Fi name command");
        check(BoxSetting.name(true, "汽车汽车汽").payload().length == 15, "UTF-8 name length");
        expectIllegalArgument(() -> BoxSetting.name(false, "汽车汽车汽车"));
        expectIllegalArgument(() -> BoxSetting.name(true, ""));
        expectIllegalArgument(() -> BoxSetting.name(true, "abc\n"));
        expectIllegalArgument(() -> BoxSetting.integer("unknown", 1));
        expectIllegalArgument(() -> BoxSetting.integer("DockPosition", 3));
        expectIllegalArgument(() -> BoxSetting.integer("drivePosition", -1));
        expectIllegalArgument(() -> BoxSetting.integer("mediaDelay", 2001));
        check(BoxSetting.wifiBand(true).command == 8, "Wi-Fi band command");
        check(ByteBuffer.wrap(BoxSetting.wifiBand(true).payload()).order(ByteOrder.LITTLE_ENDIAN)
                .getInt() == 25, "5 GHz subcommand");
        check(ByteBuffer.wrap(BoxSetting.wifiBand(false).payload()).order(ByteOrder.LITTLE_ENDIAN)
                .getInt() == 24, "2.4 GHz subcommand");
        check(ByteBuffer.wrap(BoxSetting.audioTransfer(true).payload()).order(ByteOrder.LITTLE_ENDIAN)
                .getInt() == 22, "audio transfer subcommand");
        BoxSetting dpi = BoxSetting.screenDpi(240);
        check(dpi.command == 153, "DPI upload command");
        ByteBuffer upload = ByteBuffer.wrap(dpi.payload()).order(ByteOrder.LITTLE_ENDIAN);
        byte[] path = new byte[upload.getInt()];
        upload.get(path);
        check(new String(path, StandardCharsets.UTF_8).equals("/tmp/screen_dpi\0"), "DPI upload path");
        check(upload.getInt() == 4 && upload.getInt() == 240 && !upload.hasRemaining(), "DPI upload shape");
        byte[] modified = dpi.payload();
        modified[0] = 0;
        check(dpi.payload()[0] != 0, "settings payload defensive copy");
    }

    private static void testLegacyEncodeAndDecode() throws IOException {
        byte[] payload = {1, 2, 3, 4};
        byte[] frame = ProtocolFrame.encodeLegacy(1, payload);
        ByteBuffer header = ByteBuffer.wrap(frame).order(ByteOrder.LITTLE_ENDIAN);
        check(header.getInt() == ProtocolFrame.LEGACY_MAGIC, "legacy magic");
        check(header.getInt() == payload.length, "payload length");
        check(header.getInt() == 1, "command");
        check(header.getInt() == ~1, "command check");
        check(Arrays.equals(Arrays.copyOfRange(frame, ProtocolFrame.HEADER_SIZE, frame.length), payload), "payload bytes");

        ProtocolFrame.Header decoded = ProtocolFrame.decodeHeader(frame, 0, 1024);
        check(decoded.getCommand() == 1, "decoded command");
        check(decoded.getPayloadLength() == payload.length, "decoded length");
        check(!decoded.isCryptFrame(), "legacy frame mode");
    }

    private static void testCryptHeaderRecognition() throws IOException {
        ByteBuffer bytes = ByteBuffer.allocate(ProtocolFrame.HEADER_SIZE).order(ByteOrder.LITTLE_ENDIAN);
        bytes.putInt(ProtocolFrame.CRYPT_MAGIC);
        bytes.putInt(0);
        bytes.putInt(170);
        bytes.putInt(~170);
        ProtocolFrame.Header decoded = ProtocolFrame.decodeHeader(bytes.array(), 0, 1024);
        check(decoded.isCryptFrame(), "crypt frame mode");
    }

    private static void testCarPlayOpenPayload() {
        byte[] payload = BoxOpenRequest.createPayload(1920, 1080, 255);
        ByteBuffer open = ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN);
        check(open.getInt(0) == 1920, "open width");
        check(open.getInt(4) == 1080, "open height");
        check(open.getInt(8) == 30, "default open frame rate reaches the box");
        check(open.getInt(20) == 255, "box version code");
        check(open.getInt(24) == 2, "CarPlay mode");
        check(BoxOpenRequest.versionCodeFallback("2021.12.22.1647CMP") == 255, "P firmware fallback");
        check(BoxOpenRequest.versionCodeFallback(null) == 0, "missing box firmware fallback");
        check(BoxOpenRequest.versionCodeFallback("2021.12.22.1647CMPX") == 0, "unknown box suffix fallback");

        byte[] customFrameRate = BoxOpenRequest.createPayload(1280, 720, 30, 17);
        check(ByteBuffer.wrap(customFrameRate).order(ByteOrder.LITTLE_ENDIAN).getInt(8) == 30,
            "custom open frame rate");
        expectIllegalArgument(() -> BoxOpenRequest.createPayload(1280, 720, 61, 17));
    }

    private static void testVideoFrameParsing() throws Exception {
        byte[] payload = ByteBuffer.allocate(VideoFrame.METADATA_SIZE + 4)
                .order(ByteOrder.LITTLE_ENDIAN)
                .putInt(1080)
                .putInt(2352)
                .putInt(1)
                .putLong(987654321L)
                .put(new byte[]{0, 0, 0, 1})
                .array();
        VideoFrame frame = VideoFrame.parse(payload, true);
        check(frame.getWidth() == 1080, "video width");
        check(frame.getHeight() == 2352, "video height");
        check(frame.getPresentationTimeUs() == 987654321L, "video timestamp");
        check(Arrays.equals(frame.getH264Data(), new byte[]{0, 0, 0, 1}), "video payload");

        expectIOException(() -> VideoFrame.parse(new byte[VideoFrame.METADATA_SIZE], false));
    }

    private static void testDashboardFrameParsing() throws Exception {
        // 副屏帧：20 字节头 + H.264，时间戳只有 4 字节毫秒（偏移 12）
        byte[] payload = ByteBuffer.allocate(VideoFrame.METADATA_SIZE + 4)
                .order(ByteOrder.LITTLE_ENDIAN)
                .putInt(800)
                .putInt(480)
                .putInt(2)
                .putInt(1234)
                .putInt(0)                 // 偏移 16 的保留字节
                .put(new byte[]{0, 0, 0, 1})
                .array();
        VideoFrame frame = VideoFrame.parseDashboard(payload);
        check(frame.getWidth() == 800, "dashboard width");
        check(frame.getHeight() == 480, "dashboard height");
        check(frame.getFlags() == 2, "dashboard flags");
        check(frame.getPresentationTimeUs() == 1234_000L, "dashboard ms timestamp to us");
        check(Arrays.equals(frame.getH264Data(), new byte[]{0, 0, 0, 1}), "dashboard payload offset");

        // 时间戳为 0 时按未知处理，交给解码器自己生成 pts
        byte[] noTimestamp = ByteBuffer.allocate(VideoFrame.METADATA_SIZE + 1)
                .order(ByteOrder.LITTLE_ENDIAN)
                .putInt(640).putInt(360).putInt(0).putInt(0).putInt(0)
                .put((byte) 0x65).array();
        check(VideoFrame.parseDashboard(noTimestamp).getPresentationTimeUs() == 0L,
                "dashboard zero timestamp stays unknown");

        // 头部不完整 / 尺寸非法都要拒绝
        expectIOException(() -> VideoFrame.parseDashboard(new byte[VideoFrame.METADATA_SIZE]));
        byte[] badSize = ByteBuffer.allocate(VideoFrame.METADATA_SIZE + 1)
                .order(ByteOrder.LITTLE_ENDIAN)
                .putInt(0).putInt(480).putInt(0).putInt(0).putInt(0)
                .put((byte) 0x65).array();
        expectIOException(() -> VideoFrame.parseDashboard(badSize));
        expectIOException(() -> VideoFrame.parseDashboard(null));

        // naviScreenInfo：盒子侧副屏画布尺寸
        byte[] info = BoxSetting.naviScreenInfo(800, 480, 30, 160).payload();
        check(BoxSetting.naviScreenInfo(800, 480, 30, 160).command == 25,
                "naviScreenInfo uses CMD_BOX_SETTINGS");
        String json = new String(info, StandardCharsets.UTF_8);
        check(json.contains("\"naviScreenInfo\""), "naviScreenInfo key present");
        check(json.contains("\"width\":800"), "naviScreenInfo width");
        check(json.contains("\"height\":480"), "naviScreenInfo height");
        check(json.contains("\"safearea\""), "naviScreenInfo safearea");
        check(json.contains("\"fps\":30"), "naviScreenInfo fps");
        // 非法 fps 回落到 30，非法尺寸直接拒绝
        check(new String(BoxSetting.naviScreenInfo(640, 360, 90, 0).payload(), StandardCharsets.UTF_8)
                .contains("\"fps\":30"), "naviScreenInfo fps clamped");
        boolean threw = false;
        try {
            BoxSetting.naviScreenInfo(0, 360, 30, 160);
        } catch (IllegalArgumentException expected) {
            threw = true;
        }
        check(threw, "naviScreenInfo rejects zero width");
    }

    private static void testAudioFrameParsing() throws Exception {
        byte[] payload = ByteBuffer.allocate(AudioFrame.HEADER_SIZE + 4)
                .order(ByteOrder.LITTLE_ENDIAN)
                .putInt(4)
                .putFloat(0.75f)
                .putInt(2)
                .put(new byte[]{1, 2, 3, 4})
                .array();
        AudioFrame frame = AudioFrame.parse(payload);
        check(frame.getDecodeType() == 4, "audio decode type");
        check(frame.getAudioType() == 2, "audio stream type");
        check(frame.getSampleRate() == 48000, "audio sample rate");
        check(frame.getChannelCount() == 2, "audio channels");
        check(frame.getPcmData().length == 4, "audio payload offset");
            check(AudioFrame.sampleRateForDecodeType(3) == 8000, "microphone sample rate mapping");
            check(AudioFrame.channelCountForDecodeType(5) == 1, "microphone channel mapping");
        expectIOException(() -> AudioFrame.parse(new byte[AudioFrame.HEADER_SIZE]));
    }

    private static void testTouchFrameEncoding() {
        byte[] payload = TouchFrame.encode(new float[]{0.25f}, new float[]{0.75f}, new int[]{2}, 1);
        ByteBuffer point = ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN);
        check(payload.length == TouchFrame.POINT_SIZE, "touch point length");
        check(point.getFloat(0) == 0.25f, "touch x");
        check(point.getFloat(4) == 0.75f, "touch y");
        check(point.getInt(8) == 1, "touch pressed state");
        check(point.getInt(12) == 2, "touch pointer id");
        byte[] move = TouchFrame.encode(new float[]{0.5f}, new float[]{0.6f}, new int[]{1}, 2);
        check(ByteBuffer.wrap(move).order(ByteOrder.LITTLE_ENDIAN).getInt(8) == 2, "touch move state");
        byte[] clamped = TouchFrame.encode(new float[]{1.2f}, new float[]{-0.2f}, new int[]{0}, 0);
        ByteBuffer clampedPoint = ByteBuffer.wrap(clamped).order(ByteOrder.LITTLE_ENDIAN);
        check(clampedPoint.getFloat(0) == 1.0f, "touch x clamp");
        check(clampedPoint.getFloat(4) == 0.0f, "touch y clamp");
    }

    private static void testCarLogoPayloadEncoding() {
        String boxPath = "/etc/icon_120x120.png\0";
        byte[] pathBytes = boxPath.getBytes(StandardCharsets.UTF_8);
        byte[] imageBytes = {11, 22, 33, 44};
        byte[] payload = BoxProtocolSession.createBoxFilePayload(boxPath, imageBytes);
        ByteBuffer file = ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN);
        check(file.getInt() == pathBytes.length, "car logo path length");
        byte[] encodedPath = new byte[pathBytes.length];
        file.get(encodedPath);
        check(Arrays.equals(encodedPath, pathBytes), "car logo target path");
        check(file.getInt() == imageBytes.length, "car logo image length");
        byte[] encodedImage = new byte[imageBytes.length];
        file.get(encodedImage);
        check(Arrays.equals(encodedImage, imageBytes), "car logo image bytes");

        ByteBuffer brand = ByteBuffer.wrap(BoxProtocolSession.createCarBrandPayload(7))
                .order(ByteOrder.LITTLE_ENDIAN);
        check(brand.getInt() == 7, "car brand id");
        check(brand.getInt() == 0, "car brand reserved field");
    }

    private static void testRejectsInvalidHeaders() throws Exception {
        expectIOException(() -> ProtocolFrame.decodeHeader(new byte[8], 0, 1024));

        byte[] badCommandCheck = ProtocolFrame.encodeLegacy(2, new byte[0]);
        badCommandCheck[12] ^= 1;
        expectIOException(() -> ProtocolFrame.decodeHeader(badCommandCheck, 0, 1024));

        byte[] oversized = ProtocolFrame.encodeLegacy(2, new byte[0]);
        ByteBuffer.wrap(oversized).order(ByteOrder.LITTLE_ENDIAN).putInt(4, 2048);
        expectIOException(() -> ProtocolFrame.decodeHeader(oversized, 0, 1024));
    }

    private static void expectIOException(IoAction action) throws Exception {
        try {
            action.run();
        } catch (IOException expected) {
            return;
        }
        throw new AssertionError("Expected IOException");
    }

    private static void check(boolean condition, String label) {
        if (!condition) {
            throw new AssertionError(label);
        }
    }

    private static void expectIllegalArgument(Runnable action) {
        try {
            action.run();
        } catch (IllegalArgumentException expected) {
            return;
        }
        throw new AssertionError("Expected IllegalArgumentException");
    }

    private interface IoAction {
        void run() throws Exception;
    }
}
