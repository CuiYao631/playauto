package cn.autoplay.replacement;

import org.json.JSONObject;

/**
 * 导航文字合并、格式化与结束防抖的自检。
 *
 * <p>注意：本类不参与 {@code build-apk.sh} 的自动执行（脚本只跑
 * {@link ProtocolFrameSelfTest}），因为纯 JVM 下的 {@code android.jar} 里
 * {@code org.json} 是抛 {@code Stub!} 的桩实现。需要在设备/带真实 json 库的
 * 环境里手动运行。
 */
public final class NavigationTextSelfTest {
    public static void main(String[] args) throws Exception {
        NavigationText state = new NavigationText();
        check(state.text().contains("等待盒子上报导航数据"), "Initial waiting state");

        state.update(new JSONObject("{\"NaviStatus\":2,\"NaviRoadName\":\"Road A\","
                + "\"NaviRemainDistance\":100,\"NaviDestinationName\":\"Destination\","
                + "\"NaviDistanceToDestination\":2000,\"NaviTimeToDestination\":125}"), 1000);
        check("100m Road A".equals(state.primaryLine()), "Primary line formats distance");
        check("2分钟5秒 | 2km".equals(state.secondaryLine()), "Secondary line formats time/distance");

        state.update(new JSONObject("{\"NaviRemainDistance\":50}"), 2000);
        check("50m Road A".equals(state.primaryLine()), "Partial update preserves road");

        String previous = state.primaryLine();
        state.update(new JSONObject("{\"NaviRemainDistance\":-1}"), 3000);
        check(previous.equals(state.primaryLine()), "Unavailable value preserves state");

        // 容错解析：非法字段只跳过该字段，不清空其它字段
        state.update(new JSONObject("{\"NaviRemainDistance\":\"bad\","
                + "\"NaviRoadName\":\"Road B\"}"), 4000);
        check("Road B".equals(state.primaryLine()) || state.primaryLine().endsWith("Road B"),
                "Malformed field skipped without dropping others");

        state.update(new JSONObject("{\"NaviTimeToDestination\":\"1320\"}"), 5000);
        check(state.secondaryLine().startsWith("22分钟"), "Numeric string accepted");
        check(state.secondaryLine().endsWith("2km"), "Distance preserved alongside");

        // NaviStatus=0 防抖：3 秒内仍显示，之后隐藏
        state.update(new JSONObject("{\"NaviStatus\":0}"), 6000);
        check(state.shouldShow(6000 + 100), "End is debounced for 3s");
        check(!state.shouldShow(6000 + NavigationText.CLEAR_DEBOUNCE_MS + 100),
                "End clears after debounce window");

        // 导航重新开始会取消结束标记并清掉上一条路线。
        state.markStarted(20000);
        check(!state.shouldShow(20000), "Restart waits for the new route");
        check(!state.endPending(), "Restart clears end flag");

        // 回归：建链瞬间盒子会连发 NaviStatus 0/2 交替，若最后落地的是 0，
        // 后续只要还有道路/距离增量，导航区就必须继续显示，不能永久隐藏。
        NavigationText flap = new NavigationText();
        long t = 1000;
        for (int status : new int[]{0, 2, 0, 2, 0}) {
            flap.update(new JSONObject("{\"NaviStatus\":" + status + "}"), t += 10);
        }
        check(flap.endPending(), "Trailing NaviStatus=0 leaves end pending");
        flap.update(new JSONObject("{\"NaviRoadName\":\"进入 中贸街\"}"), t += 1000);
        check(!flap.endPending(), "Content packet clears pending end");
        check(flap.shouldShow(t + 5000), "Nav area stays visible while content flows");
        flap.update(new JSONObject("{\"NaviRemainDistance\":45}"), t += 10000);
        check(flap.shouldShow(t + 60000), "Long standstill keeps last value, no data for 60s");
        check("45m 进入 中贸街".equals(flap.primaryLine()), "Standstill keeps last distance");
        // 真正结束仍然生效：只有 NaviStatus=0 且没有后续内容时才隐藏
        NavigationText stopped = new NavigationText();
        stopped.update(new JSONObject("{\"NaviRoadName\":\"Road A\","
                + "\"NaviRemainDistance\":100}"), 1000);
        stopped.update(new JSONObject("{\"NaviStatus\":0}"), 2000);
        check(!stopped.shouldShow(2000 + NavigationText.CLEAR_DEBOUNCE_MS + 100),
                "Genuine end still hides after debounce");

        testTurnAfterRouteEnd();
        testArrivalOnDestinationSide();
        testArrivalAfterLastTurn();
        testTurnOverridesDestination();
        testPreviewThresholds();
        testNavigationEndedBeforeArrival();
        testReplanningClearsManeuver();
        testExplicitRoundaboutExit();
        testStraightAfterPreviousTurn();
        testRightTurnFollowedByUTurn();
        testLeftForwardManeuver();
        testDirectionalRamp();

        check(NavigationText.hasNavigationContent(new JSONObject("{\"NaviRemainDistance\":1}")),
                "content detector sees distance");
        check(!NavigationText.hasNavigationContent(new JSONObject("{\"NaviStatus\":0}")),
                "content detector ignores bare status");

        // 真机回归：2026-11-24 实抓原样数据。旧的 CarPlay 编码会把三者全画错方向。
        NavigationText sampled = new NavigationText();
        sampled.update(new JSONObject("{\"NaviRoadName\":\"进入 长安北路辅路\","
                + "\"NaviOrderType\":6,\"NaviTurnAngle\":3,\"NaviTurnSide\":2,"
                + "\"NaviManeuverType\":48,\"NaviOrderTypeNew\":7}"), 1000);
        check(sampled.maneuver() == Maneuver.SHARP_RIGHT, "实抓 7 → 右后");
        check(sampled.primaryLine().equals("进入 长安北路辅路"), "路名进入主行");

        sampled.update(new JSONObject("{\"NaviRoadName\":\"进入 中贸街\","
                + "\"NaviOrderType\":6,\"NaviTurnAngle\":4,"
                + "\"NaviManeuverType\":4,\"NaviOrderTypeNew\":8}"), 2000);
        check(sampled.isUTurnInstruction(), "完整字段组合解析为掉头");
        check(sampled.maneuver() == Maneuver.STRAIGHT, "掉头距离未知时保持直行");

        sampled.update(new JSONObject("{\"NaviRoadName\":\"中贸街\","
                + "\"NaviOrderType\":6,\"NaviTurnAngle\":2,\"NaviTurnSide\":1,"
                + "\"NaviManeuverType\":1,\"NaviOrderTypeNew\":2}"), 3000);
        check(sampled.maneuver() == Maneuver.LEFT, "实抓 2 → 左转");
        check("左转".equals(sampled.maneuver().label()), "转向标签可用于排查");

        // 降级链：OrderTypeNew 缺失时用 NaviManeuverType，TurnSide 只做最后兜底
        NavigationText degraded = new NavigationText();
        degraded.update(new JSONObject("{\"NaviManeuverType\":48,\"NaviTurnSide\":1}"), 1000);
        check(degraded.maneuver() == Maneuver.SHARP_RIGHT,
                "无 OrderTypeNew 时用 ManeuverType 48 → 急右转");
        degraded.update(new JSONObject("{\"NaviOrderTypeNew\":2,\"NaviManeuverType\":48}"), 2000);
        check(degraded.maneuver() == Maneuver.LEFT, "OrderTypeNew 优先于 ManeuverType");
        degraded.update(new JSONObject("{\"NaviOrderTypeNew\":19,\"NaviTurnSide\":1,\"NaviRemainDistance\":50}"), 3000);
        check(degraded.maneuver() == Maneuver.UTURN, "掉头场景忽略 TurnSide");
        degraded.update(new JSONObject("{\"NaviOrderTypeNew\":13,\"NaviTurnSide\":2}"), 4000);
        check(degraded.maneuver() == Maneuver.ROUNDABOUT, "环岛场景忽略 TurnSide");

        // 自动同步对调基础左右转；手动图标 ID 和其他方向不受影响。
        NavigationText turn = new NavigationText();
        ClusterNaviBridge bridge = new ClusterNaviBridge(new ClusterNavi());
        turn.update(new JSONObject("{\"NaviRemainDistance\":100,\"NaviOrderTypeNew\":2}"), 1000);
        checkClusterTurn(bridge, turn, 1000, 27);
        turn.update(new JSONObject("{\"NaviOrderTypeNew\":3}"), 2000);
        checkClusterTurn(bridge, turn, 2000, 22);
        turn.update(new JSONObject("{\"NaviOrderTypeNew\":1}"), 3000);
        checkClusterTurn(bridge, turn, 3000, 17);
        NavigationText fallback = new NavigationText();
        ClusterNaviBridge fallbackBridge = new ClusterNaviBridge(new ClusterNavi());
        fallback.update(new JSONObject("{\"NaviRemainDistance\":100,\"NaviTurnSide\":2}"), 1000);
        checkClusterTurn(fallbackBridge, fallback, 1000, 27);
        fallback.update(new JSONObject("{\"NaviTurnSide\":1}"), 2000);
        checkClusterTurn(fallbackBridge, fallback, 2000, 22);

        BoxModel ccpa = BoxModel.fromFirmwareVersion("2026.07.31.1733OHY");
        NavigationText ccpaTurn = new NavigationText();
        ClusterNaviBridge ccpaBridge = new ClusterNaviBridge(new ClusterNavi());
        ccpaTurn.update(new JSONObject("{\"NaviRemainDistance\":100,\"NaviOrderTypeNew\":2}"), 1000);
        checkClusterTurn(ccpaBridge, ccpaTurn, ccpa, 1000, 27);
        ccpaTurn.update(new JSONObject("{\"NaviOrderTypeNew\":3}"), 2000);
        checkClusterTurn(ccpaBridge, ccpaTurn, ccpa, 2000, 22);
        ccpaTurn.update(new JSONObject("{\"NaviOrderTypeNew\":13}"), 3000);
        checkClusterTurn(ccpaBridge, ccpaTurn, ccpa, 3000, 243);
        ccpaTurn.update(new JSONObject("{\"NaviOrderTypeNew\":60,\"NaviManeuverType\":48}"), 4000);
        checkClusterTurn(ccpaBridge, ccpaTurn, ccpa, 4000, 22);
        check(ClusterNaviBridge.iconIdFor(fallback, ccpa) == 22, "CCPA right turn from turn side");

        BoxModel ccpw = BoxModel.fromFirmwareVersion("2025.04.17.1054CMP");
        check(ccpw == BoxModel.CCPW, "Firmware from the CCPW navigation log");
        NavigationText ccpwTurn = new NavigationText();
        ClusterNaviBridge ccpwBridge = new ClusterNaviBridge(new ClusterNavi());
        ccpwTurn.update(new JSONObject("{\"NaviOrderType\":6,\"NaviManeuverType\":1,"
                + "\"NaviTurnAngle\":2,\"NaviTurnSide\":1}"), 1000);
        ccpwTurn.update(new JSONObject("{\"NaviRemainDistance\":42}"), 1100);
        checkClusterTurn(ccpwBridge, ccpwTurn, ccpw, 1100, 27);
        ccpwTurn.update(new JSONObject("{\"NaviOrderType\":6,\"NaviManeuverType\":2,"
                + "\"NaviTurnAngle\":2,\"NaviTurnSide\":2,\"NaviRemainDistance\":37}"), 2100);
        checkClusterTurn(ccpwBridge, ccpwTurn, ccpw, 2100, 22);
        ccpwTurn.update(new JSONObject("{\"NaviOrderType\":6,\"NaviManeuverType\":4,\"NaviTurnAngle\":4}"), 2200);
        ccpwTurn.update(new JSONObject("{\"NaviRemainDistance\":105}"), 2300);
        check(ccpwTurn.debugLine().contains("TurnSide=-1"), "CCPW U-turn discards previous right side");
        checkClusterTurn(ccpwBridge, ccpwTurn, ccpw, 2300, 25);


        state.clear("Disconnected");
        check(state.text().equals("导航\nDisconnected"), "Disconnect clears all navigation data");

        // 格式化表
        check("53m".equals(NavigationText.distance(53)), "distance 53m");
        check("350m".equals(NavigationText.distance(350)), "distance 350m");
        check("5.6km".equals(NavigationText.distance(5600)), "distance 5.6km");
        check("8km".equals(NavigationText.distance(8000)), "distance 8km");
        check("45秒".equals(NavigationText.duration(45)), "duration 45s");
        check("22分钟".equals(NavigationText.duration(1320)), "duration 22min");
        check("1小时30分钟".equals(NavigationText.duration(5400)), "duration 1h30m");

        // 媒体/歌词增量合并
        MediaText media = new MediaText();
        media.update(new JSONObject("{\"MediaSongName\":\"Song\",\"MediaArtistName\":\"Artist\","
                + "\"MediaLyrics\":\"line one\"}"));
        check("line one".equals(media.lyricLine()), "Lyrics shown when present");
        media.update(new JSONObject("{\"MediaSongPlayTime\":210534}"));
        check("line one".equals(media.lyricLine()), "Progress packet keeps lyrics");
        media.update(new JSONObject("{\"MediaLyrics\":\"\"}"));
        check("Song · Artist".equals(media.lyricLine()), "Empty lyrics falls back to song");
        media.clear();
        check(media.lyricLine().isEmpty(), "Clear drops media state");

        System.out.println("NavigationTextSelfTest passed");
    }

    private static void testDirectionalRamp() throws Exception {
        NavigationText state = new NavigationText();
        ClusterNaviBridge bridge = new ClusterNaviBridge(new ClusterNavi());
        state.update(new JSONObject("{\"NaviRoadName\":\"江滨大道\",\"NaviOrderType\":7,"
                + "\"NaviManeuverType\":13,\"NaviOrderTypeNew\":22,\"NaviTurnSide\":2,"
                + "\"NaviRemainDistance\":301}"), 1000);
        check(state.maneuver() == Maneuver.KEEP_LEFT, "Explicit keep-left resolves ramp direction");
        checkClusterTurn(bridge, state, BoxModel.CCPA, 1000, ClusterNaviIcons.ID_KEEP_LEFT);
        state.update(new JSONObject("{\"NaviRemainDistance\":281}"), 2000);
        checkClusterTurn(bridge, state, BoxModel.CCPA, 2000, ClusterNaviIcons.ID_KEEP_LEFT);
        state.update(new JSONObject("{\"NaviOrderType\":8,\"NaviManeuverType\":14,"
                + "\"NaviOrderTypeNew\":21,\"NaviRemainDistance\":113}"), 3000);
        check(state.maneuver() == Maneuver.KEEP_RIGHT, "Explicit keep-right resolves ramp direction");
        checkClusterTurn(bridge, state, BoxModel.CCPA, 3000, ClusterNaviIcons.ID_KEEP_RIGHT);
        check(ClusterNaviBridge.iconIdFor(22, -1) == ClusterNaviIcons.ID_KEEP_RIGHT,
                "Ramp without explicit direction keeps its fallback");
    }

    private static void testLeftForwardManeuver() throws Exception {
        NavigationText state = new NavigationText();
        ClusterNaviBridge bridge = new ClusterNaviBridge(new ClusterNavi());
        state.update(new JSONObject("{\"NaviOrderType\":6,\"NaviManeuverType\":2,"
                + "\"NaviOrderTypeNew\":3,\"NaviTurnSide\":2,\"NaviRemainDistance\":548}"), 1000);
        state.update(new JSONObject("{\"NaviRoadName\":\"海江路\",\"NaviOrderType\":7,"
                + "\"NaviManeuverType\":20,\"NaviOrderTypeNew\":2}"), 1004);
        checkClusterTurn(bridge, state, BoxModel.CCPA, 1004, ClusterNaviIcons.ID_KEEP_STRAIGHT);
        state.update(new JSONObject("{\"NaviRemainDistance\":450}"), 2004);
        check(state.maneuver() == Maneuver.SLIGHT_LEFT, "Recorded left-forward maneuver");
        checkClusterTurn(bridge, state, BoxModel.CCPA, 2004, ClusterNaviIcons.ID_KEEP_LEFT);
        state.update(new JSONObject("{\"NaviOrderType\":8,\"NaviManeuverType\":21,"
                + "\"NaviOrderTypeNew\":3,\"NaviRemainDistance\":148}"), 3004);
        checkClusterTurn(bridge, state, BoxModel.CCPA, 3004, ClusterNaviIcons.ID_RIGHT);
        state.update(new JSONObject("{\"NaviOrderType\":6,\"NaviManeuverType\":1,"
                + "\"NaviOrderTypeNew\":2,\"NaviRemainDistance\":82}"), 4004);
        checkClusterTurn(bridge, state, BoxModel.CCPA, 4004, ClusterNaviIcons.ID_LEFT);
    }

    private static void testRightTurnFollowedByUTurn() throws Exception {
        NavigationText state = new NavigationText();
        ClusterNaviBridge bridge = new ClusterNaviBridge(new ClusterNavi());
        state.update(new JSONObject("{\"NaviOrderType\":8,\"NaviManeuverType\":21,"
                + "\"NaviOrderTypeNew\":3,\"NaviRemainDistance\":583}"), 1000);
        checkClusterTurn(bridge, state, BoxModel.CCPA, 1000, ClusterNaviIcons.ID_KEEP_STRAIGHT);
        state.update(new JSONObject("{\"NaviOrderType\":6,\"NaviTurnAngle\":4,"
                + "\"NaviManeuverType\":4,\"NaviOrderTypeNew\":8}"), 1100);
        check(state.isUTurnInstruction(), "Recorded Apple Maps U-turn");
        state.update(new JSONObject("{\"NaviRemainDistance\":501}"), 2000);
        check(state.maneuver() == Maneuver.STRAIGHT, "U-turn outside 500 metres keeps straight");
        checkClusterTurn(bridge, state, BoxModel.CCPA, 2000, ClusterNaviIcons.ID_KEEP_STRAIGHT);
        state.update(new JSONObject("{\"NaviRemainDistance\":500}"), 2050);
        check(state.maneuver() == Maneuver.UTURN, "U-turn starts at 500 metres");
        checkClusterTurn(bridge, state, BoxModel.CCPA, 2050, ClusterNaviIcons.ID_UTURN_LEFT);
        state.update(new JSONObject("{\"NaviRemainDistance\":26}"), 3000);
        checkClusterTurn(bridge, state, BoxModel.CCPA, 3050, ClusterNaviIcons.ID_UTURN_LEFT);
        state.update(new JSONObject("{\"NaviManeuverType\":3}"), 4000);
        checkClusterTurn(bridge, state, BoxModel.CCPA, 4050, 17);

        state.update(new JSONObject("{\"NaviOrderTypeNew\":19,\"NaviRemainDistance\":501}"), 5050);
        checkClusterTurn(bridge, state, BoxModel.CCPW, 5050, ClusterNaviIcons.ID_KEEP_STRAIGHT);
        state.update(new JSONObject("{\"NaviRemainDistance\":500}"), 5100);
        checkClusterTurn(bridge, state, BoxModel.CCPW, 5100, ClusterNaviIcons.ID_UTURN_LEFT);
    }

    private static void checkClusterTurn(ClusterNaviBridge bridge, NavigationText state,
            long now, int expectedId) {
        checkClusterTurn(bridge, state, BoxModel.CCPW, now, expectedId);
    }

    private static void testTurnAfterRouteEnd() throws Exception {
        NavigationText state = new NavigationText();
        ClusterNaviBridge bridge = new ClusterNaviBridge(new ClusterNavi());
        state.update(new JSONObject("{\"NaviRemainDistance\":2358,\"NaviOrderTypeNew\":15}"), 1000);
        checkClusterTurn(bridge, state, BoxModel.CCPA, 1000, 251);
        state.markStarted(1250);
        check(state.turnDistance() == 2358, "Repeated start during the same route preserves distance");

        state.markEnded(2000);
        state.update(new JSONObject("{\"NaviStatus\":0}"), 2050);
        check(bridge.onNavigationEnded().size() == 2, "Route end clears the cluster");
        check(bridge.onNavigationUpdate(state, BoxModel.CCPA, 5250).isEmpty(),
                "Delayed refresh cannot resend the old roundabout");
        state.update(new JSONObject("{\"NaviStatus\":2}"), 5300);
        check(state.turnDistance() == -1 && state.orderTypeNew() == -1,
                "A status-only packet after the end cannot revive the old route");
        check(bridge.onNavigationUpdate(state, BoxModel.CCPA, 5300).isEmpty(),
                "Wait for data from the new route");

        state.update(new JSONObject("{\"NaviRemainDistance\":146}"), 5400);
        java.util.List<ClusterNavi.Message> overview = bridge.onNavigationUpdate(state, BoxModel.CCPA, 5400);
        check(overview.size() == 2 && !overview.get(1).extras.containsKey("navigation_id"),
                "Distance alone does not create a straight-ahead icon");
        state.update(new JSONObject("{\"NaviOrderTypeNew\":2}"), 6500);
        checkClusterTurn(bridge, state, BoxModel.CCPA, 6500, 27);
    }

    private static void testArrivalOnDestinationSide() throws Exception {
        NavigationText state = new NavigationText();
        ClusterNaviBridge bridge = new ClusterNaviBridge(new ClusterNavi());
        state.update(new JSONObject("{\"NaviRemainDistance\":93,\"NaviDistanceToDestination\":94}"), 1000);
        state.update(new JSONObject("{\"NaviOrderType\":2,\"NaviManeuverType\":24,"
                + "\"NaviOrderTypeNew\":15,\"NaviRoadName\":\"目的地在你左侧：珠山\"}"), 1004);
        check(state.maneuver() == Maneuver.ARRIVE, "Recognize the recorded left-side destination");
        checkClusterTurn(bridge, state, BoxModel.CCPA, 1004, ClusterNaviIcons.ID_APPROACH_DESTINATION);
        state.update(new JSONObject("{\"NaviRemainDistance\":96}"), 2004);
        checkClusterTurn(bridge, state, BoxModel.CCPA, 2004, ClusterNaviIcons.ID_APPROACH_DESTINATION);
        state.update(new JSONObject("{\"NaviRemainDistance\":0}"), 2100);
        checkClusterTurn(bridge, state, BoxModel.CCPA, 2100, ClusterNaviIcons.ID_ARRIVE);

        state.markStarted(2200);
        bridge.reset();
        state.update(new JSONObject("{\"NaviOrderTypeNew\":15,\"NaviManeuverType\":25,"
                + "\"NaviRoadName\":\"目的地在你右侧：站点\",\"NaviRemainDistance\":250}"), 2200);
        checkClusterTurn(bridge, state, BoxModel.CCPA, 2200, ClusterNaviIcons.ID_APPROACH_DESTINATION);
        state.update(new JSONObject("{\"NaviManeuverType\":12,\"NaviRoadName\":\"驶出环岛\"}"), 3000);
        checkClusterTurn(bridge, state, BoxModel.CCPA, 3200, 251);
    }

    private static void testArrivalAfterLastTurn() throws Exception {
        NavigationText state = new NavigationText();
        ClusterNaviBridge bridge = new ClusterNaviBridge(new ClusterNavi());
        state.update(new JSONObject("{\"NaviRoadName\":\"右转\",\"NaviOrderType\":6,"
                + "\"NaviTurnAngle\":2,\"NaviTurnSide\":2,\"NaviManeuverType\":2,"
                + "\"NaviOrderTypeNew\":3,\"NaviRemainDistance\":0,"
                + "\"NaviDistanceToDestination\":301,\"NaviTimeToDestination\":0}"), 1000);
        checkClusterTurn(bridge, state, BoxModel.CCPA, 1000, 22);

        state.update(new JSONObject("{\"NaviOrderType\":2,\"NaviManeuverType\":12,"
                + "\"NaviOrderTypeNew\":15}"), 1016);
        check(state.maneuver() == Maneuver.ARRIVE, "Arrival packet needs no new road name");
        check(state.approachingDestinationDistance() == 301,
                "Arrival approach ignores the zero distance from the completed turn");
        checkClusterTurn(bridge, state, BoxModel.CCPA, 1016, ClusterNaviIcons.ID_KEEP_STRAIGHT);

        state.update(new JSONObject("{\"NaviRemainDistance\":300}"), 1100);
        checkClusterTurn(bridge, state, BoxModel.CCPA, 1100, ClusterNaviIcons.ID_APPROACH_DESTINATION);
        state.update(new JSONObject("{\"NaviRemainDistance\":31}"), 2100);
        checkClusterTurn(bridge, state, BoxModel.CCPA, 2100, ClusterNaviIcons.ID_APPROACH_DESTINATION);
        state.update(new JSONObject("{\"NaviRemainDistance\":30}"), 2200);
        checkClusterTurn(bridge, state, BoxModel.CCPA, 2200, ClusterNaviIcons.ID_ARRIVE);
        check(!state.destinationReached() && !state.endPending(), "Showing the icon does not end navigation");

        state.update(new JSONObject("{\"NaviRemainDistance\":0}"), 2300);
        check(state.destinationReached() && !state.endPending(), "Zero distance confirms arrival without timing a clear");
        checkClusterTurn(bridge, state, BoxModel.CCPA, 2300, ClusterNaviIcons.ID_ARRIVE);
        state.expireEnd(10_000);
        check(state.shouldShow(10_000) && !state.endPending(), "Keep arrival visible without an end signal");
        state.update(new JSONObject("{\"NaviRemainDistance\":0,\"NaviStatus\":0}"), 10_100);
        state.markEnded(10_600);
        check(state.endClearDelay(10_600) == 2500, "A repeated end signal cannot postpone the clear");
        check(state.shouldShow(13_099), "Arrival remains visible during the end debounce");
        state.expireEnd(13_100);
        check(!state.shouldShow(13_100) && !state.endPending(), "Only an end signal starts the clear");
        check(bridge.onNavigationEnded().size() == 2, "Ending clears the arrival icon");
        state.update(new JSONObject("{\"NaviRemainDistance\":0}"), 14_000);
        check(!state.shouldShow(14_000), "A trailing distance packet cannot restart navigation");
        state.update(new JSONObject("{\"NaviStatus\":1,\"NaviRemainDistance\":260,"
                + "\"NaviOrderTypeNew\":2}"), 15_000);
        checkClusterTurn(bridge, state, BoxModel.CCPA, 15_000, 27);
    }

    private static void testTurnOverridesDestination() throws Exception {
        for (BoxModel model : new BoxModel[]{BoxModel.CCPA, BoxModel.CCPW}) {
            NavigationText state = new NavigationText();
            ClusterNaviBridge bridge = new ClusterNaviBridge(new ClusterNavi());
            state.update(new JSONObject("{\"NaviOrderType\":6,\"NaviManeuverType\":2,\"NaviOrderTypeNew\":3,"
                    + "\"NaviRemainDistance\":8,\"NaviDistanceToDestination\":20}"), 1000);
            checkClusterTurn(bridge, state, model, 1000, ClusterNaviIcons.ID_RIGHT);
            // 旧版终点动作没有新版编号，上一动作的 3 不能残留。
            state.update(new JSONObject("{\"NaviOrderType\":2,\"NaviManeuverType\":12,\"NaviRemainDistance\":12}"), 1100);
            checkClusterTurn(bridge, state, model, 1100, ClusterNaviIcons.ID_ARRIVE);
            state.update(new JSONObject("{\"NaviOrderType\":6,\"NaviManeuverType\":1,"
                    + "\"NaviOrderTypeNew\":2,\"NaviRemainDistance\":5}"), 1200);
            checkClusterTurn(bridge, state, model, 1200, ClusterNaviIcons.ID_LEFT);
            state.update(new JSONObject("{\"NaviOrderType\":2,\"NaviManeuverType\":12,\"NaviOrderTypeNew\":15,"
                    + "\"NaviRemainDistance\":150}"), 1300);
            checkClusterTurn(bridge, state, model, 1300, ClusterNaviIcons.ID_APPROACH_DESTINATION);
            state.update(new JSONObject("{\"NaviOrderType\":6,\"NaviManeuverType\":2,\"NaviRemainDistance\":10}"), 1400);
            checkClusterTurn(bridge, state, model, 1400, ClusterNaviIcons.ID_RIGHT);
        }
    }

    private static void testPreviewThresholds() throws Exception {
        for (BoxModel model : new BoxModel[]{BoxModel.CCPA, BoxModel.CCPW}) {
            NavigationText state = new NavigationText();
            state.update(new JSONObject("{\"NaviOrderType\":6,\"NaviManeuverType\":2,"
                    + "\"NaviOrderTypeNew\":3,\"NaviRemainDistance\":3716}"), 1000);
            check(ClusterNaviBridge.iconIdFor(state, model) == ClusterNaviIcons.ID_KEEP_STRAIGHT,
                    "Long stretches before a regular turn use keep straight");
            checkPreview(state, model, 1100, 501, ClusterNaviIcons.ID_KEEP_STRAIGHT);
            checkPreview(state, model, 1200, 500, ClusterNaviIcons.ID_RIGHT);
            checkPreview(state, model, 1300, 505, ClusterNaviIcons.ID_RIGHT);
            checkPreview(state, model, 1400, 506, ClusterNaviIcons.ID_KEEP_STRAIGHT);
            state.update(new JSONObject("{\"NaviOrderTypeNew\":22,\"NaviManeuverType\":13,"
                    + "\"NaviRemainDistance\":1200}"), 1500);
            check(ClusterNaviBridge.iconIdFor(state, model) == ClusterNaviIcons.ID_KEEP_LEFT,
                    "An early lane choice on a ramp must stay visible");
            state.update(new JSONObject("{\"NaviOrderTypeNew\":3,\"NaviManeuverType\":2,"
                    + "\"NaviRoadName\":\"高速出口\",\"NaviRemainDistance\":800}"), 1600);
            check(ClusterNaviBridge.iconIdFor(state, model) == ClusterNaviIcons.ID_RIGHT,
                    "An exit must not be hidden by an ordinary turn number");
            state.update(new JSONObject("{\"NaviOrderType\":2,\"NaviManeuverType\":12,"
                    + "\"NaviOrderTypeNew\":15,\"NaviRemainDistance\":302}"), 1700);
            checkPreview(state, model, 1800, 300, ClusterNaviIcons.ID_APPROACH_DESTINATION);
            checkPreview(state, model, 1900, 304, ClusterNaviIcons.ID_APPROACH_DESTINATION);
            checkPreview(state, model, 2000, 306, ClusterNaviIcons.ID_KEEP_STRAIGHT);
            checkPreview(state, model, 2100, 30, ClusterNaviIcons.ID_ARRIVE);
            checkPreview(state, model, 2200, 34, ClusterNaviIcons.ID_ARRIVE);
            check(!state.destinationReached(), "A retained flag does not confirm arrival");
            state.update(new JSONObject("{\"NaviManeuverType\":0,\"NaviRoadName\":\"重新规划路线\"}"), 2300);
            state.update(new JSONObject("{\"NaviOrderType\":2,\"NaviManeuverType\":12,"
                    + "\"NaviOrderTypeNew\":15,\"NaviRemainDistance\":34}"), 2400);
            check(ClusterNaviBridge.iconIdFor(state, model) == ClusterNaviIcons.ID_APPROACH_DESTINATION,
                    "Replanning resets the previous flag even within the hysteresis band");
        }
    }

    private static void checkPreview(NavigationText state, BoxModel model, long now, int meters, int icon)
            throws Exception {
        state.update(new JSONObject().put("NaviRemainDistance", meters), now);
        check(ClusterNaviBridge.iconIdFor(state, model) == icon, "Expected " + icon + " at " + meters + " m");
    }

    private static void testNavigationEndedBeforeArrival() throws Exception {
        NavigationText state = new NavigationText();
        ClusterNaviBridge bridge = new ClusterNaviBridge(new ClusterNavi());
        state.update(new JSONObject("{\"NaviOrderType\":2,\"NaviManeuverType\":24,"
                + "\"NaviOrderTypeNew\":15,\"NaviRoadName\":\"目的地在你左侧：珠山\","
                + "\"NaviRemainDistance\":89}"), 1000);
        checkClusterTurn(bridge, state, 1000, ClusterNaviIcons.ID_APPROACH_DESTINATION);
        state.markEnded(1200);
        check(!state.destinationReached(), "A stop event alone does not confirm arrival");
        checkClusterTurn(bridge, state, 1200, ClusterNaviIcons.ID_CLEAR);
        state.expireEnd(4200);
        check(!state.shouldShow(4200) && bridge.onNavigationEnded().size() == 2,
                "Stopping before arrival still clears the cluster");
    }

    private static void testReplanningClearsManeuver() throws Exception {
        NavigationText state = new NavigationText();
        ClusterNaviBridge bridge = new ClusterNaviBridge(new ClusterNavi());
        state.update(new JSONObject("{\"NaviOrderType\":2,\"NaviManeuverType\":12,"
                + "\"NaviOrderTypeNew\":15,\"NaviRemainDistance\":214}"), 1000);
        checkClusterTurn(bridge, state, 1000, ClusterNaviIcons.ID_APPROACH_DESTINATION);
        state.update(new JSONObject("{\"NaviManeuverType\":0,\"NaviRoadName\":\"重新规划路线\"}"), 1100);
        checkClusterTurn(bridge, state, 1100, ClusterNaviIcons.ID_CLEAR);
        state.update(new JSONObject("{\"NaviRemainDistance\":93}"), 1200);
        check(ClusterNaviBridge.iconIdFor(state, BoxModel.CCPA) == ClusterNaviIcons.ID_CLEAR,
                "A distance update during replanning does not revive the old icon");
        state.update(new JSONObject("{\"NaviOrderType\":6,\"NaviManeuverType\":2,"
                + "\"NaviOrderTypeNew\":3,\"NaviRoadName\":\"右转\"}"), 2100);
        checkClusterTurn(bridge, state, BoxModel.CCPA, 2100, ClusterNaviIcons.ID_RIGHT);
    }

    private static void testExplicitRoundaboutExit() throws Exception {
        NavigationText state = new NavigationText();
        ClusterNaviBridge bridge = new ClusterNaviBridge(new ClusterNavi());
        state.update(new JSONObject("{\"NaviRoadName\":\"进入环岛\",\"NaviOrderType\":14,"
                + "\"NaviManeuverType\":6,\"NaviOrderTypeNew\":11}"), 1001);
        check(ClusterNaviBridge.iconIdFor(state, BoxModel.CCPA) == ClusterNaviIcons.ID_KEEP_STRAIGHT,
                "Wait for a known distance before showing the entrance");
        state.update(new JSONObject("{\"NaviRemainDistance\":1400}"), 2001);
        check(state.maneuver() == Maneuver.STRAIGHT, "Long approach uses straight on the overlay");
        checkClusterTurn(bridge, state, BoxModel.CCPA, 2001, ClusterNaviIcons.ID_KEEP_STRAIGHT);
        state.update(new JSONObject("{\"NaviRemainDistance\":51}"), 3001);
        checkClusterTurn(bridge, state, BoxModel.CCPA, 3001, ClusterNaviIcons.ID_KEEP_STRAIGHT);
        state.update(new JSONObject("{\"NaviRemainDistance\":50}"), 3051);
        check(state.maneuver() == Maneuver.ROUNDABOUT, "The entry is shown at 50 metres");
        checkClusterTurn(bridge, state, BoxModel.CCPA, 3051, ClusterNaviIcons.ID_ROUNDABOUT_ENTRY);

        state.update(new JSONObject("{\"NaviRemainDistance\":51}"), 5001);
        checkClusterTurn(bridge, state, BoxModel.CCPA, 5001, ClusterNaviIcons.ID_ROUNDABOUT_ENTRY);
        state.update(new JSONObject("{\"NaviOrderType\":16,\"NaviRoundaboutExit\":3,"
                + "\"NaviManeuverType\":30,\"NaviOrderTypeNew\":36}"), 5006);
        check(state.maneuver() == Maneuver.ROUNDABOUT, "Explicit exit overrides ambiguous turn code");
        checkClusterTurn(bridge, state, BoxModel.CCPA, 5006, 243);
        state.update(new JSONObject("{\"NaviRemainDistance\":41}"), 6006);
        checkClusterTurn(bridge, state, BoxModel.CCPA, 6006, 243);
        state.update(new JSONObject("{\"NaviRemainDistance\":32}"), 6106);
        check(bridge.onNavigationUpdate(state, BoxModel.CCPA, 6106).isEmpty(),
                "An unchanged exit icon still respects the normal throttle");
        state.update(new JSONObject("{\"NaviRemainDistance\":1352}"), 7006);
        java.util.List<ClusterNavi.Message> exitMessages = bridge.onNavigationUpdate(state, BoxModel.CCPA, 7006);
        check(exitMessages.size() == 3
                        && Integer.valueOf(ClusterNaviIcons.ID_ROUNDABOUT_EXIT).equals(
                                exitMessages.get(1).extras.get("navigation_id"))
                        && "32,m".equals(exitMessages.get(1).extras.get("navigation_dis")),
                "Use the generic exit icon and retain the exit distance on the split packet");
        state.update(new JSONObject("{\"NaviOrderType\":6,\"NaviOrderTypeNew\":5}"), 7011);
        check(!state.isRoundaboutExitInstruction(), "Next turn clears the former exit");
        check(ClusterNaviBridge.iconIdFor(state, BoxModel.CCPA) == ClusterNaviIcons.ID_ROUNDABOUT_EXIT,
                "Hold the exit icon when the next action first arrives");
        state.update(new JSONObject("{\"NaviRemainDistance\":1343}"), 7106);
        check(ClusterNaviBridge.iconIdFor(state, BoxModel.CCPA) == ClusterNaviIcons.ID_ROUNDABOUT_EXIT,
                "Keep the exit icon after 9 metres");
        state.update(new JSONObject("{\"NaviRemainDistance\":1342}"), 7206);
        checkClusterTurn(bridge, state, BoxModel.CCPA, 7206, ClusterNaviIcons.ID_KEEP_STRAIGHT);
        state.update(new JSONObject("{\"NaviManeuverType\":7,\"NaviRemainDistance\":52}"), 7256);
        checkClusterTurn(bridge, state, BoxModel.CCPW, 7256, ClusterNaviIcons.ID_ROUNDABOUT_EXIT);
        state.update(new JSONObject("{\"NaviManeuverType\":2,\"NaviOrderTypeNew\":3}"), 7306);
        state.update(new JSONObject("{\"NaviRemainDistance\":500}"), 7316);
        state.update(new JSONObject("{\"NaviRemainDistance\":490}"), 7406);
        checkClusterTurn(bridge, state, BoxModel.CCPW, 7406, 22);
    }

    private static void testStraightAfterPreviousTurn() throws Exception {
        for (int straight : new int[]{3, 5}) {
            int expected = straight == 5 ? ClusterNaviIcons.ID_KEEP_STRAIGHT : ClusterNaviIcons.ID_STRAIGHT;
            NavigationText state = new NavigationText();
            ClusterNaviBridge bridge = new ClusterNaviBridge(new ClusterNavi());
            state.update(new JSONObject("{\"NaviOrderTypeNew\":2,\"NaviRemainDistance\":120}"), 1000);
            checkClusterTurn(bridge, state, BoxModel.CCPA, 1000, 27);
            state.update(new JSONObject().put("NaviManeuverType", straight), 2000);
            checkClusterTurn(bridge, state, BoxModel.CCPA, 2000, expected);
            state.update(new JSONObject("{\"NaviRemainDistance\":105}"), 3000);
            checkClusterTurn(bridge, state, BoxModel.CCPA, 3000, expected);
            state.update(new JSONObject().put("NaviOrderTypeNew", 1)
                    .put("NaviRemainDistance", 100), 4000);
            checkClusterTurn(bridge, state, BoxModel.CCPA, 4000, expected);
            state.update(new JSONObject().put("NaviManeuverType", straight)
                    .put("NaviOrderTypeNew", 3), 5000);
            checkClusterTurn(bridge, state, BoxModel.CCPA, 5000, 22);
        }
    }

    private static void checkClusterTurn(ClusterNaviBridge bridge, NavigationText state,
            BoxModel model, long now, int expectedId) {
        java.util.List<ClusterNavi.Message> messages = bridge.onNavigationUpdate(state, model, now);
        check(messages.size() == 3, "automatic navigation sends start, turn and summary");
        check(ClusterNavi.ACT_UPDATE.equals(messages.get(1).action), "turn action");
        check(Integer.valueOf(expectedId).equals(messages.get(1).extras.get("navigation_id")),
                "automatic navigation turn ID: expected " + expectedId);
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
