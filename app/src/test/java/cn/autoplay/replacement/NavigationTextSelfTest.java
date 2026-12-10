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
        testExplicitRoundaboutExit();
        testStraightAfterPreviousTurn();
        testRightTurnFollowedByUTurn();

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
        check(sampled.maneuver() == Maneuver.UTURN, "完整字段组合解析为掉头");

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
        degraded.update(new JSONObject("{\"NaviOrderTypeNew\":19,\"NaviTurnSide\":1}"), 3000);
        check(degraded.maneuver() == Maneuver.UTURN, "掉头场景忽略 TurnSide");
        degraded.update(new JSONObject("{\"NaviOrderTypeNew\":13,\"NaviTurnSide\":2}"), 4000);
        check(degraded.maneuver() == Maneuver.ROUNDABOUT, "环岛场景忽略 TurnSide");

        // 自动同步对调基础左右转；手动图标 ID 和其他方向不受影响。
        NavigationText turn = new NavigationText();
        ClusterNaviBridge bridge = new ClusterNaviBridge(new ClusterNavi());
        turn.update(new JSONObject("{\"NaviRemainDistance\":100,\"NaviOrderTypeNew\":2}"), 1000);
        checkClusterTurn(bridge, turn, 1000, 22);
        turn.update(new JSONObject("{\"NaviOrderTypeNew\":3}"), 2000);
        checkClusterTurn(bridge, turn, 2000, 27);
        turn.update(new JSONObject("{\"NaviOrderTypeNew\":1}"), 3000);
        checkClusterTurn(bridge, turn, 3000, 17);
        NavigationText fallback = new NavigationText();
        ClusterNaviBridge fallbackBridge = new ClusterNaviBridge(new ClusterNavi());
        fallback.update(new JSONObject("{\"NaviRemainDistance\":100,\"NaviTurnSide\":2}"), 1000);
        checkClusterTurn(fallbackBridge, fallback, 1000, 22);
        fallback.update(new JSONObject("{\"NaviTurnSide\":1}"), 2000);
        checkClusterTurn(fallbackBridge, fallback, 2000, 27);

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

    private static void testRightTurnFollowedByUTurn() throws Exception {
        NavigationText state = new NavigationText();
        ClusterNaviBridge bridge = new ClusterNaviBridge(new ClusterNavi());
        state.update(new JSONObject("{\"NaviOrderType\":8,\"NaviManeuverType\":21,"
                + "\"NaviOrderTypeNew\":3,\"NaviRemainDistance\":83}"), 1000);
        checkClusterTurn(bridge, state, BoxModel.CCPA, 1000, 22);
        state.update(new JSONObject("{\"NaviOrderType\":6,\"NaviTurnAngle\":4,"
                + "\"NaviManeuverType\":4,\"NaviOrderTypeNew\":8}"), 1100);
        check(state.maneuver() == Maneuver.UTURN, "Recorded Apple Maps U-turn");
        state.update(new JSONObject("{\"NaviRemainDistance\":75}"), 2000);
        checkClusterTurn(bridge, state, BoxModel.CCPA, 2000, 25);
        state.update(new JSONObject("{\"NaviRemainDistance\":26}"), 3000);
        checkClusterTurn(bridge, state, BoxModel.CCPA, 3000, 25);
        state.update(new JSONObject("{\"NaviManeuverType\":3}"), 4000);
        checkClusterTurn(bridge, state, BoxModel.CCPA, 4000, 17);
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
        state.update(new JSONObject("{\"NaviOrderTypeNew\":15,\"NaviManeuverType\":25,"
                + "\"NaviRoadName\":\"目的地在你右侧：站点\",\"NaviRemainDistance\":20}"), 1000);
        check(state.maneuver() == Maneuver.ARRIVE, "Destination wording resolves to arrival");
        checkClusterTurn(bridge, state, BoxModel.CCPA, 1000, 6);
        state.update(new JSONObject("{\"NaviRemainDistance\":10}"), 2000);
        checkClusterTurn(bridge, state, BoxModel.CCPA, 2000, 6);
        state.update(new JSONObject("{\"NaviManeuverType\":12,\"NaviRoadName\":\"驶出环岛\"}"), 3000);
        checkClusterTurn(bridge, state, BoxModel.CCPA, 3000, 251);
    }

    private static void testArrivalAfterLastTurn() throws Exception {
        NavigationText state = new NavigationText();
        ClusterNaviBridge bridge = new ClusterNaviBridge(new ClusterNavi());
        state.update(new JSONObject("{\"NaviRoadName\":\"右转\",\"NaviOrderType\":6,"
                + "\"NaviTurnAngle\":2,\"NaviTurnSide\":2,\"NaviManeuverType\":2,"
                + "\"NaviOrderTypeNew\":3,\"NaviRemainDistance\":0,"
                + "\"NaviDistanceToDestination\":79,\"NaviTimeToDestination\":0}"), 1000);
        checkClusterTurn(bridge, state, BoxModel.CCPA, 1000, 22);

        state.update(new JSONObject("{\"NaviOrderType\":2,\"NaviManeuverType\":12,"
                + "\"NaviOrderTypeNew\":15}"), 1016);
        check(state.maneuver() == Maneuver.ARRIVE, "Arrival packet needs no new road name");
        check(state.approachingDestinationDistance() == 79,
                "Arrival approach ignores the zero distance from the completed turn");
        checkClusterTurn(bridge, state, BoxModel.CCPA, 1016, ClusterNaviIcons.ID_APPROACH_DESTINATION);
        state.update(new JSONObject("{\"NaviRemainDistance\":7}"), 1200);
        check(state.approachingDestinationDistance() == 7, "Arrival stage has its own distance");
        check(bridge.onNavigationUpdate(state, BoxModel.CCPA, 1200).isEmpty(),
                "Repeated arrival still respects the normal throttle");
        checkClusterTurn(bridge, state, BoxModel.CCPA, 6000, ClusterNaviIcons.ID_APPROACH_DESTINATION);

        state.markEnded(6200);
        checkClusterTurn(bridge, state, BoxModel.CCPA, 6200, ClusterNaviIcons.ID_ARRIVE);
        state.expireEnd(6200 + NavigationText.CLEAR_DEBOUNCE_MS + 1);
        check(!state.shouldShow(9400), "Arrival clears after navigation ends");
        check(bridge.onNavigationEnded().size() == 2, "Ending clears the arrival icon");
    }

    private static void testExplicitRoundaboutExit() throws Exception {
        NavigationText state = new NavigationText();
        ClusterNaviBridge bridge = new ClusterNaviBridge(new ClusterNavi());
        state.update(new JSONObject("{\"NaviRemainDistance\":5147}"), 1000);
        state.update(new JSONObject("{\"NaviRoadName\":\"进入环岛\",\"NaviOrderType\":14,"
                + "\"NaviManeuverType\":6,\"NaviOrderTypeNew\":11}"), 1001);
        checkClusterTurn(bridge, state, BoxModel.CCPA, 1001, ClusterNaviIcons.ID_KEEP_STRAIGHT);
        state.update(new JSONObject("{\"NaviRemainDistance\":1400}"), 2001);
        check(state.maneuver() == Maneuver.STRAIGHT, "Long approach uses straight on the overlay");
        checkClusterTurn(bridge, state, BoxModel.CCPA, 2001, ClusterNaviIcons.ID_KEEP_STRAIGHT);
        state.update(new JSONObject("{\"NaviRemainDistance\":1007}"), 3001);
        checkClusterTurn(bridge, state, BoxModel.CCPA, 3001, ClusterNaviIcons.ID_KEEP_STRAIGHT);
        state.update(new JSONObject("{\"NaviRemainDistance\":995}"), 4001);
        check(state.maneuver() == Maneuver.ROUNDABOUT, "Near the entry, show the roundabout");
        checkClusterTurn(bridge, state, BoxModel.CCPA, 4001, ClusterNaviIcons.ID_ROUNDABOUT_ENTRY);

        state.update(new JSONObject("{\"NaviOrderType\":16,\"NaviRoundaboutExit\":2,"
                + "\"NaviManeuverType\":29,\"NaviOrderTypeNew\":37,\"NaviRemainDistance\":51}"), 5001);
        check(state.maneuver() == Maneuver.ROUNDABOUT, "Explicit exit overrides ambiguous turn code");
        checkClusterTurn(bridge, state, BoxModel.CCPA, 5001, 239);
        state.update(new JSONObject("{\"NaviRemainDistance\":41}"), 6001);
        checkClusterTurn(bridge, state, BoxModel.CCPA, 6001, 239);
        state.update(new JSONObject("{\"NaviOrderType\":6,\"NaviOrderTypeNew\":5}"), 7001);
        check(state.roundaboutExit() == -1, "Next turn clears the former exit");
        checkClusterTurn(bridge, state, BoxModel.CCPA, 7001, 21);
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
