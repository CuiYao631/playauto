package cn.autoplay.replacement;

import android.Manifest;
import android.content.ComponentName;
import android.content.Intent;
import android.view.View;
import android.widget.TextView;
import java.util.ArrayList;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.android.controller.ServiceController;
import org.robolectric.annotation.Config;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;
import static org.robolectric.util.ReflectionHelpers.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 19, qualifiers = "w1920dp-h720dp-land-mdpi")
public class NavigationDataOverlayTest {
    private ServiceController<ConnectionService> service;
    private ActivityController<MainActivity> activity;

    @Before public void setUp() {
        var app = RuntimeEnvironment.getApplication();
        shadowOf(app).grantPermissions(Manifest.permission.SYSTEM_ALERT_WINDOW);
        service = Robolectric.buildService(ConnectionService.class).create();
        shadowOf(app).setComponentNameAndServiceForBindService(
                new ComponentName(app, ConnectionService.class), service.get().onBind(new Intent()));
        activity = Robolectric.buildActivity(MainActivity.class).setup();
        MainActivity main = activity.get();
        main.showSettings();
        View content = main.findViewById(android.R.id.content);
        var menu = new ArrayList<View>();
        content.findViewsWithText(menu, "导航设置", View.FIND_VIEWS_WITH_TEXT);
        assertEquals(1, menu.size());
        if ("s111".equals(BuildConfig.FLAVOR)) assertTrue(menu.get(0).performClick());
        assertTrue(main.screens.navigationOverlayToggle.isShown());
    }

    @After public void tearDown() {
        activity.pause().stop().destroy();
        service.destroy();
    }

    private void send(String method, JSONObject data) {
        callInstanceMethod(service.get(), method, ClassParameter.from(JSONObject.class, data));
    }

    private static void assertNoMusic(View root) {
        var matches = new ArrayList<View>();
        for (String word : new String[]{"歌词", "歌手", "歌曲"}) {
            root.findViewsWithText(matches, word, View.FIND_VIEWS_WITH_TEXT);
        }
        assertTrue(matches.isEmpty());
    }

    @Test public void connectionDetailsHideOnlyIdleOverlayAndPreservePreference() throws Exception {
        MainActivity main = activity.get();
        main.screens.navigationOverlayToggle.performClick();
        NavigationDataOverlay window = getField(service.get(), "navigationOverlay");
        View root = getField(window, "root");
        main.showConnectionDetails();
        assertEquals(View.INVISIBLE, root.getVisibility());
        var dialog = org.robolectric.shadows.ShadowDialog.getLatestDialog();
        dialog.dismiss();
        shadowOf(android.os.Looper.getMainLooper()).idle();
        assertEquals(View.VISIBLE, root.getVisibility());
        main.showConnectionDetails();
        assertEquals(View.INVISIBLE, root.getVisibility());
        send("updateNavigationText", new JSONObject().put("NaviStatus", 2)
                .put("NaviRoadName", "人民大道").put("NaviRemainDistance", 300));
        assertEquals(View.VISIBLE, root.getVisibility());
        assertSame(window, getField(service.get(), "navigationOverlay"));
        assertTrue(main.screens.navigationOverlayToggle.isChecked());
    }

    @Test public void navigationWindowIgnoresMusicAndClearsOnDisconnect() throws Exception {
        var toggle = activity.get().screens.navigationOverlayToggle;
        var removed = new ArrayList<View>();
        for (String label : new String[]{"仪表导航调试", "① 开始导航", "②③ 发送"}) {
            activity.get().findViewById(android.R.id.content).findViewsWithText(removed, label, View.FIND_VIEWS_WITH_TEXT);
        }
        assertTrue(removed.isEmpty());
        assertFalse(toggle.isChecked());
        toggle.performClick();
        NavigationDataOverlay window = getField(service.get(), "navigationOverlay");
        assertTrue(window.isShowing());
        View root = getField(window, "root");
        TextView title = getField(window, "headline");
        TextView road = getField(window, "road");
        TextView remaining = getField(window, "remaining");
        TurnIconView arrow = getField(window, "arrow");
        send("updateMediaText", new JSONObject().put("MediaSongName", "歌曲")
                .put("MediaArtistName", "歌手").put("MediaLyrics", "第一行歌词"));
        assertEquals("等待导航数据", title.getText().toString());
        assertNoMusic(root);
        MediaText media = getField(service.get(), "mediaText");
        assertEquals("第一行歌词", media.lyrics());
        send("updateNavigationText", new JSONObject().put("NaviStatus", 2)
                .put("NaviRoadName", "人民大道").put("NaviRemainDistance", 300)
                .put("NaviTimeToDestination", 1080).put("NaviDistanceToDestination", 12600));
        assertEquals(Maneuver.UNKNOWN, getField(arrow, "maneuver"));
        assertEquals("300 米", title.getText().toString());
        send("updateNavigationText", new JSONObject().put("NaviOrderTypeNew", 3));
        send("updateMediaText", new JSONObject().put("MediaLyrics", "第二行歌词"));
        assertEquals(Maneuver.RIGHT, getField(arrow, "maneuver"));
        assertEquals("300 米  右转", title.getText().toString());
        assertEquals("人民大道", road.getText().toString());
        assertEquals("剩余 12.6km  ·  18分钟", remaining.getText().toString());
        assertNoMusic(root);
        send("updateMediaText", new JSONObject().put("MediaLyrics", ""));
        assertNoMusic(root);
        assertEquals("歌曲", media.song());
        callInstanceMethod(service.get(), "closeConnection");
        assertEquals("等待导航数据", title.getText().toString());
        assertEquals(Maneuver.UNKNOWN, getField(arrow, "maneuver"));
        assertEquals(View.GONE, road.getVisibility());
        assertEquals(View.GONE, remaining.getVisibility());
        var buttons = new ArrayList<View>();
        root.findViewsWithText(buttons, "关闭导航数据悬浮窗", View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION);
        assertTrue(buttons.get(0).performClick());
        assertFalse(window.isShowing());
        assertFalse(toggle.isChecked());
        assertNull(getField(service.get(), "navigationOverlay"));
    }

    @Test public void exitReplanningAndArrivalClearStaleDirections() throws Exception {
        activity.get().screens.navigationOverlayToggle.performClick();
        NavigationDataOverlay window = getField(service.get(), "navigationOverlay");
        TurnIconView arrow = getField(window, "arrow");
        TextView title = getField(window, "headline");
        TextView road = getField(window, "road");
        TextView remaining = getField(window, "remaining");
        NavigationText nav = new NavigationText();
        nav.update(new JSONObject().put("NaviOrderType", 16).put("NaviRoundaboutExit", 3)
                .put("NaviRemainDistance", 40).put("NaviTimeToDestination", 6252), 1000);
        window.setNavigation(nav, 1000);
        assertEquals(Maneuver.ROUNDABOUT, getField(arrow, "maneuver"));
        assertEquals("40 米  第3出口", title.getText().toString());
        assertEquals("剩余 1小时44分钟", remaining.getText().toString());
        nav.update(new JSONObject().put("NaviManeuverType", 0).put("NaviRoadName", "重新规划路线"), 1100);
        window.setNavigation(nav, 1100);
        assertEquals("重新规划路线", title.getText().toString());
        assertEquals(Maneuver.UNKNOWN, getField(arrow, "maneuver"));
        assertEquals(View.GONE, remaining.getVisibility());
        nav.update(new JSONObject().put("NaviOrderType", 2).put("NaviManeuverType", 12)
                .put("NaviOrderTypeNew", 15).put("NaviDestinationName", "湖滨公园")
                .put("NaviRemainDistance", 0), 1200);
        window.setNavigation(nav, 1200);
        assertEquals("已到达", title.getText().toString());
        assertEquals(Maneuver.ARRIVE, getField(arrow, "maneuver"));
        assertEquals("湖滨公园", road.getText().toString());
        assertEquals(View.GONE, remaining.getVisibility());
        nav.markEnded(1300);
        window.setNavigation(nav, 1300 + NavigationText.CLEAR_DEBOUNCE_MS);
        assertEquals("等待导航数据", title.getText().toString());
        assertEquals(View.GONE, road.getVisibility());
    }

    @Test public void deniedPermissionDoesNotLeaveToggleOn() {
        shadowOf(RuntimeEnvironment.getApplication()).denyPermissions(Manifest.permission.SYSTEM_ALERT_WINDOW);
        var toggle = activity.get().screens.navigationOverlayToggle;
        toggle.performClick();
        activity.pause().resume();
        assertFalse(toggle.isChecked());
        assertNull(getField(service.get(), "navigationOverlay"));
    }
}
