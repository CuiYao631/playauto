package cn.autoplay.replacement;

import android.content.Intent;
import android.os.Handler;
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
        // 右转先发，随后剩余时间由 540 变为 600，转向与新摘要需再成对发送一次。
        assertEquals(Arrays.asList("27@43,m", "22@168,m", "22@168,m", "27@38,m", "27@34,m",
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
        distance(0, 180);
        distance(162, 166);
        distance(61, 159);
        distance(200, 151);
        advance(700);
        assertEquals(Arrays.asList("27@180,m"), turns());
        advance(40);
        assertEquals(Arrays.asList("27@180,m", "27@151,m"), turns());
        distance(0, 151);
        advance(2000);
        assertEquals(2, turns().size());
    }

    @Test public void rapidLegacyTurnsAndStartReplacePriorOrderAfterMerge() throws Exception {
        packet(0, "{\"NaviOrderTypeNew\":3,\"NaviManeuverType\":2,\"NaviRemainDistance\":14}");
        distance(200, 26);
        turn(61, 1);
        advance(160);
        assertEquals(Arrays.asList("22@14,m", "27@26,m"), turns());
        // 12 月 19 日 08:30:48 盒子发起步，不能继承前一个动作的新版编号。
        packet(0, "{\"NaviOrderTypeNew\":3,\"NaviManeuverType\":21,\"NaviRemainDistance\":184}");
        distance(200, 22);
        packet(4, "{\"NaviOrderType\":1,\"NaviManeuverType\":11,\"NaviRoadName\":\"前往这条路线\"}");
        advance(160);
        assertEquals(Arrays.asList("22@14,m", "27@26,m", "22@184,m", "17@22,m"), turns());
    }

    @Test public void consecutiveLeftTurnsNeedNewActionToBypassDistanceThrottle() throws Exception {
        turn(0, 1);
        distance(0, 3);
        distance(200, 335);
        turn(30, 1);
        advance(160);
        assertEquals(Arrays.asList("27@3,m", "27@335,m"), turns());
        distance(0, 343);
        advance(250);
        assertEquals(2, turns().size());
        advance(1000);
        assertEquals(Arrays.asList("27@3,m", "27@335,m", "27@343,m"), turns());
    }

    @Test public void replanCancelsOldTurnAndPublishesOnlyCompleteNextStep() throws Exception {
        packet(0, "{\"NaviOrderTypeNew\":3,\"NaviRemainDistance\":12}");
        // 旧方向的 ② 尚未发出就重新规划。
        packet(110, "{\"NaviManeuverType\":0,\"NaviRoadName\":\"重新规划路线\"}");
        turn(450, 1);
        advance(160);
        assertEquals(Arrays.asList("0@1,m"), turns());
        distance(0, 28);
        advance(160);
        assertEquals(Arrays.asList("0@1,m", "27@28,m"), turns());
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
        distance(200, 20);
        distance(61, 18);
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

    private final List<String> mcu = new ArrayList<>();
    private final List<String> reports = new ArrayList<>();
    private int mcuResult;

    private FullClusterNavigation installMcu() {
        FullClusterNavigation output = new FullClusterNavigation(new Handler(Looper.getMainLooper()),
                Runnable::run, (distance, steer2, steer1, progress, meters, seconds, road, status) -> {
                    mcu.add(distance + "/" + steer2 + "/" + steer1 + "/" + meters + "/" + seconds + "/" + status);
                    return mcuResult;
                }, (text, manual, diagnostic) -> reports.add(text));
        ReflectionHelpers.setField(service, "fullCluster", output);
        service.refreshSettings();
        return output;
    }

    @Test public void fullNavigationOptInKeepsTotalsSeparateFromCcpwTurn() throws Exception {
        FullClusterNavigation output = installMcu();
        assertFalse(output.enabled());
        packet(0, "{\"NaviDistanceToDestination\":3500,\"NaviTimeToDestination\":600}");
        turn(10, 1);
        distance(10, 43);
        advance(1200);
        assertTrue(mcu.isEmpty());
        assertEquals(Arrays.asList("27@43,m"), turns());

        service.setFullClusterEnabled(true);
        distance(0, 38);
        advance(200);
        assertEquals(Arrays.asList("27@43,m", "27@38,m"), turns());
        assertTrue(mcu.isEmpty()); // 先等普通 ②③
        advance(40);
        assertEquals(Arrays.asList("38/0/19/3500/600/1"), mcu);
        packet(50, "{\"NaviTimeToDestination\":540}");
        advance(1100);
        assertEquals("38/0/19/3500/540/1", mcu.get(1));
        service.finishClusterNavi();
        service.finishClusterNavi();
        assertEquals("38/0/0/0/0/2", mcu.get(2));
        assertEquals(3, mcu.size());
    }

    @Test public void ccpaLastTurnUsesLiveStepDistanceInsteadOfStaleRouteTotal() throws Exception {
        service.boxVersion = "2026.07.31.1733CAY";
        // 12 月 22 日 15:39:43 起，最后一次右转完成后先发新距离，再发终点动作。
        packet(0, "{\"NaviDistanceToDestination\":860,\"NaviOrderType\":6,\"NaviManeuverType\":2,"
                + "\"NaviOrderTypeNew\":3,\"NaviRemainDistance\":4}");
        distance(1013, 506);
        packet(3, "{\"NaviOrderType\":2,\"NaviManeuverType\":12,\"NaviOrderTypeNew\":15}");
        distance(1000, 490);
        packet(970, "{\"NaviDistanceToDestination\":402}");
        distance(30, 296);
        distance(1000, 99);
        packet(500, "{\"NaviDistanceToDestination\":94}");
        distance(300, 27);
        advance(1200);
        assertEquals(Arrays.asList("22@4,m", "332@506,m", "332@490,m",
                "333@296,m", "333@99,m", "6@27,m"), turns());
    }

    @Test public void finalStepWaitsForDistanceWhenOnlyPreviousTurnIsKnown() throws Exception {
        turn(0, 2);
        distance(10, 4);
        packet(1100, "{\"NaviOrderType\":2,\"NaviManeuverType\":12,\"NaviOrderTypeNew\":15}");
        advance(300);
        assertEquals(Arrays.asList("22@4,m"), turns());
        distance(0, 201);
        advance(300);
        assertEquals(Arrays.asList("22@4,m", "333@201,m"), turns());
    }

    @Test public void onlyDestinationStepUsesLiveDistanceForSummary() throws Exception {
        packet(0, "{\"NaviOrderTypeNew\":3,\"NaviRemainDistance\":4,\"NaviDistanceToDestination\":860}");
        distance(1000, 506);
        packet(3, "{\"NaviOrderType\":2,\"NaviManeuverType\":12,\"NaviOrderTypeNew\":15}");
        packet(1000, "{\"NaviDistanceToDestination\":402,\"NaviRemainDistance\":99}");
        packet(1000, "{\"NaviRemainDistance\":94}");
        packet(200, "{\"NaviOrderType\":6,\"NaviManeuverType\":1,\"NaviRemainDistance\":24,"
                + "\"NaviDistanceToDestination\":350}");
        advance(1200);
        List<Integer> summaries = new ArrayList<>();
        for (Intent intent : shadowOf(RuntimeEnvironment.getApplication()).getBroadcastIntents()) {
            if (intent.hasExtra("ROUTE_REMAIN_DIS")) summaries.add(intent.getIntExtra("ROUTE_REMAIN_DIS", -1));
        }
        assertEquals(Arrays.asList("22@4,m", "332@506,m", "333@99,m", "333@94,m", "27@24,m"), turns());
        assertEquals(Arrays.asList(860, 506, 99, 94, 350), summaries);
    }

    @Test public void partialDataAndCcpaFlagDoNotFakeArrival() throws Exception {
        installMcu().setEnabled(true);
        service.boxVersion = "2025.10.15.1127";
        packet(0, "{\"NaviDistanceToDestination\":301,\"NaviOrderTypeNew\":3,\"NaviRemainDistance\":42}");
        advance(1200);
        assertTrue(mcu.isEmpty());
        packet(0, "{\"NaviTimeToDestination\":60}");
        advance(300);
        assertEquals(Arrays.asList("42/0/20/301/60/1"), mcu);
        packet(0, "{\"NaviOrderType\":2,\"NaviManeuverType\":12,\"NaviOrderTypeNew\":15}");
        distance(10, 100);
        advance(300);
        assertEquals("100/15/255/100/60/1", mcu.get(1));
        distance(0, 30);
        advance(300);
        assertEquals("30/0/3/30/60/1", mcu.get(2));
        distance(0, 0);
        advance(300);
        assertEquals("1/0/3/0/0/3", mcu.get(3));
        packet(0, "{\"NaviStatus\":0}");
        advance(4000);
        assertEquals("1/0/0/0/0/2", mcu.get(4));
    }

    @Test public void rejectedFullPacketLeavesBothTurnsAndStopsRetrying() throws Exception {
        installMcu().setEnabled(true);
        mcuResult = -99;
        packet(0, "{\"NaviDistanceToDestination\":381,\"NaviTimeToDestination\":120}");
        turn(10, 1);
        distance(10, 25);
        turn(1300, 2);
        distance(10, 166);
        advance(500);
        service.finishClusterNavi();
        assertEquals(Arrays.asList("27@25,m", "22@166,m"), turns());
        assertEquals(Arrays.asList("25/0/19/381/120/1"), mcu);
        assertTrue(reports.get(0).contains("-99"));
    }

    @Test public void manualTestHandlesAlternateSteerAndPendingCancellation() {
        FullClusterNavigation output = installMcu();
        output.setEnabled(true);
        service.testFullCluster(332, 300, 3500, 600);
        output.setEnabled(false);
        advance(200);
        assertTrue(mcu.isEmpty());
        output.setEnabled(true);
        service.testFullCluster(332, 300, 3500, 600);
        advance(200);
        assertEquals(Arrays.asList("300/3/16/3500/600/1"), mcu);
        service.testFullCluster(22, 80, 3400, 590);
        service.endFullClusterTest();
        advance(200);
        assertEquals(Arrays.asList("300/3/16/3500/600/1", "300/0/0/0/0/2"), mcu);
    }

    @Test public void disablingMidRouteKeepsBroadcastAndEndsOnlyAtDisconnect() throws Exception {
        FullClusterNavigation output = installMcu();
        output.setEnabled(true);
        packet(0, "{\"NaviTimeToDestination\":600,\"NaviDistanceToDestination\":3500}");
        turn(10, 1);
        distance(10, 43);
        advance(300);
        output.setEnabled(false);
        turn(1100, 2);
        distance(10, 168);
        advance(300);
        assertEquals(Arrays.asList("27@43,m", "22@168,m"), turns());
        assertEquals(Arrays.asList("43/0/19/3500/600/1"), mcu);
        ReflectionHelpers.callInstanceMethod(service, "closeConnection");
        assertEquals(Arrays.asList("43/0/19/3500/600/1", "43/0/0/0/0/2"), mcu);
    }

    @Test public void missingOemServiceOnKitKatKeepsBroadcast() throws Exception {
        FullClusterNavigation output = new FullClusterNavigation(new Handler(Looper.getMainLooper()),
                Runnable::run, new FullClusterNavigation.Mcu(), (text, manual, diagnostic) -> reports.add(text));
        ReflectionHelpers.setField(service, "fullCluster", output);
        output.setEnabled(true);
        packet(0, "{\"NaviTimeToDestination\":600,\"NaviDistanceToDestination\":3500}");
        turn(10, 1);
        distance(10, 43);
        advance(300);
        assertEquals(Arrays.asList("27@43,m"), turns());
        assertTrue(reports.get(0).contains("保留原有广播"));
    }

    @Test public void slowWorkerCannotReplayQueuedTurnsAfterEnd() {
        List<Runnable> tasks = new ArrayList<>();
        FullClusterNavigation output = new FullClusterNavigation(new Handler(Looper.getMainLooper()),
                tasks::add, (d, s2, s1, p, m, s, road, status) -> {
                    fail("Pending navigation must not outlive the trip");
                    return 0;
                }, (text, manual, diagnostic) -> reports.add(text));
        output.setEnabled(true);
        output.update(27, 25, 381, 120, false, false, 120);
        advance(200);
        output.end();
        assertEquals(2, tasks.size());
        for (Runnable task : tasks) task.run();
        assertTrue(reports.isEmpty());
    }

    @Test public void navigationParsingAndSpecialIcons() throws Exception {
        NavigationTextSelfTest.main(new String[0]);
    }
}
