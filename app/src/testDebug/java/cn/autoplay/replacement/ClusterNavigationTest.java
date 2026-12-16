package cn.autoplay.replacement;

import android.content.Intent;
import android.os.Looper;

import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.android.controller.ServiceController;
import org.robolectric.annotation.Config;
import org.robolectric.util.ReflectionHelpers;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;
import static org.robolectric.util.ReflectionHelpers.ClassParameter.from;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 19)
public class ClusterNavigationTest {
    private ServiceController<ConnectionService> controller;
    private ConnectionService service;

    @Before public void createService() {
        controller = Robolectric.buildService(ConnectionService.class).create();
        service = controller.get();
        service.boxVersion = "2025.04.17.1054CAP";
    }

    @After public void destroyService() {
        controller.destroy();
    }

    private void advance(long ms) {
        shadowOf(Looper.getMainLooper()).idleFor(ms, TimeUnit.MILLISECONDS);
    }

    private void packet(long afterMs, String json) throws Exception {
        advance(afterMs);
        ReflectionHelpers.callInstanceMethod(service, "updateNavigationText",
                from(JSONObject.class, new JSONObject(json)));
    }

    private void distance(long afterMs, int meters) throws Exception {
        packet(afterMs, "{\"NaviRemainDistance\":" + meters + "}");
    }

    private void turn(long afterMs, int direction) throws Exception {
        packet(afterMs, "{\"NaviOrderType\":6,\"NaviTurnAngle\":2,\"NaviTurnSide\":"
                + direction + ",\"NaviManeuverType\":" + direction + "}");
    }

    private List<String> turns() {
        List<String> result = new ArrayList<>();
        for (Intent intent : shadowOf(RuntimeEnvironment.getApplication()).getBroadcastIntents()) {
            if (ClusterNavi.ACT_UPDATE.equals(intent.getAction())) {
                result.add(intent.getIntExtra("navigation_id", -1) + "@"
                        + intent.getStringExtra("navigation_dis"));
            }
        }
        return result;
    }

    @Test public void ccpwSplitPacketsNeverPairNewDistanceWithPreviousDirection() throws Exception {
        // 12 月 15 日 23:14:44 起的两组起步指引及随后四个方向切换，保留包间时间。
        packet(0, "{\"NaviDistanceToDestination\":3500,\"NaviTimeToDestination\":600}");
        turn(10, 1);
        distance(21, 43);
        distance(107, 168);
        packet(10, "{\"NaviTimeToDestination\":540}");
        turn(27, 2);
        packet(774, "{\"NaviTimeToDestination\":600}");
        distance(5119, 38);
        turn(66, 1);
        distance(913, 34);
        distance(969, 168);
        turn(21, 2);
        distance(35980, 39);
        turn(17, 1);
        distance(2018, 168);
        turn(18, 2);
        advance(2000);
        assertEquals(Arrays.asList("27@43,m", "22@168,m", "27@38,m", "27@34,m",
                "22@168,m", "27@39,m", "22@168,m"), turns());
    }

    @Test public void firstCompleteTurnDoesNotWaitForSummaryThrottle() throws Exception {
        service.boxVersion = "2025.10.15.1127";
        packet(0, "{\"NaviDistanceToDestination\":381}");
        advance(150);
        assertTrue(service.clusterNavi().isActive());
        assertTrue(turns().isEmpty());
        distance(0, 25);
        packet(40, "{\"NaviOrderTypeNew\":2}");
        advance(150);
        assertEquals(Arrays.asList("27@25,m"), turns());
    }

    @Test public void retryPublishesOnlyLatestChangeWithoutAnotherPacket() throws Exception {
        turn(0, 1);
        distance(0, 25);
        distance(162, 166);
        turn(61, 2);
        distance(200, 151);
        advance(700);
        assertEquals(Arrays.asList("27@25,m"), turns());
        advance(40);
        assertEquals(Arrays.asList("27@25,m", "22@151,m"), turns());
        distance(0, 151);
        advance(2000);
        assertEquals(2, turns().size());
    }

    @Test public void splitUpdateAcrossRetryDeadlineReplacesPendingTurn() throws Exception {
        turn(0, 1);
        distance(0, 25);
        distance(250, 20);
        distance(830, 168); // 补发前 20 ms，只有距离到达
        turn(66, 2);
        advance(2000);
        assertEquals(Arrays.asList("27@25,m", "22@168,m"), turns());
    }

    @Test public void continuousPacketsDoNotStarveFirstTurn() throws Exception {
        turn(0, 1);
        for (int meters = 50; meters >= 46; meters--) {
            distance(50, meters);
        }
        // 从第一条距离开始计 200 ms 发送 ①，原车要求再隔 40 ms 才发 ②。
        assertTrue(service.clusterNavi().isActive());
        advance(40);
        assertEquals(Arrays.asList("27@47,m"), turns());
        advance(1200);
        assertEquals(Arrays.asList("27@47,m", "27@46,m"), turns());
    }

    @Test public void urgentUTurnSupersedesPendingDistance() throws Exception {
        turn(0, 1);
        distance(0, 150);
        distance(200, 148);
        packet(150, "{\"NaviOrderType\":6,\"NaviTurnAngle\":4,\"NaviManeuverType\":4}");
        advance(200);
        assertEquals(Arrays.asList("27@150,m", "25@148,m"), turns());
        advance(2000);
        assertEquals(2, turns().size());
    }

    @Test public void endCancelsRetryAndNewRouteStartsClean() throws Exception {
        turn(0, 1);
        distance(0, 25);
        distance(200, 166);
        turn(61, 2);
        packet(200, "{\"NaviStatus\":0}");
        advance(4000);
        assertFalse(service.clusterNavi().isActive());
        distance(0, 101);
        advance(200);
        assertEquals(Arrays.asList("27@25,m"), turns());
    }

    @Test public void disconnectCancelsMergeAndInFlightTurn() throws Exception {
        turn(0, 1);
        distance(0, 25);
        advance(110); // ① 已发，②③ 正在等待原车广播间隔
        assertTrue(service.clusterNavi().isActive());
        distance(0, 24);
        ReflectionHelpers.callInstanceMethod(service, "closeConnection");
        advance(2000);
        assertFalse(service.clusterNavi().isActive());
        assertTrue(turns().isEmpty());
    }

    @Test public void navigationParsingAndSpecialIcons() throws Exception {
        NavigationTextSelfTest.main(new String[0]);
    }
}
