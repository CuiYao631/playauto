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
        activity.get().showNavigationTest();
    }

    @After public void tearDown() {
        activity.pause().stop().destroy();
        service.destroy();
    }

    @Test public void navigationAndLyricsShareOneWindowWithoutVideo() throws Exception {
        var toggle = activity.get().screens.navigationOverlayToggle;
        assertFalse(toggle.isChecked());
        toggle.performClick();
        NavigationDataOverlay window = getField(service.get(), "navigationOverlay");
        assertTrue(window.isShowing());
        TextView waiting = getField(window, "waiting");
        TextView primary = getField(window, "primary");
        TextView secondary = getField(window, "secondary");
        TextView lyric = getField(window, "lyric");
        assertEquals(View.VISIBLE, waiting.getVisibility());
        callInstanceMethod(service.get(), "updateNavigationText", ClassParameter.from(JSONObject.class,
                new JSONObject().put("NaviStatus", 2).put("NaviRoadName", "人民大道")
                        .put("NaviRemainDistance", 300).put("NaviTimeToDestination", 1080)
                        .put("NaviDistanceToDestination", 12600)));
        callInstanceMethod(service.get(), "updateMediaText", ClassParameter.from(JSONObject.class,
                new JSONObject().put("MediaSongName", "歌曲").put("MediaArtistName", "歌手")
                        .put("MediaLyrics", "第一行歌词")));
        assertEquals(View.GONE, waiting.getVisibility());
        assertEquals("300m 人民大道", primary.getText().toString());
        assertEquals("18分钟 | 12.6km", secondary.getText().toString());
        assertEquals("第一行歌词", lyric.getText().toString());
        callInstanceMethod(service.get(), "updateMediaText", ClassParameter.from(JSONObject.class,
                new JSONObject().put("MediaLyrics", "")));
        assertEquals("歌曲 · 歌手", lyric.getText().toString());
        callInstanceMethod(service.get(), "closeConnection");
        assertEquals(View.VISIBLE, waiting.getVisibility());
        assertEquals(View.GONE, lyric.getVisibility());
        assertEquals(View.GONE, primary.getVisibility());
        var buttons = new ArrayList<View>();
        View root = getField(window, "root");
        root.findViewsWithText(buttons, "关闭导航数据悬浮窗", View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION);
        assertTrue(buttons.get(0).performClick());
        assertFalse(window.isShowing());
        assertFalse(toggle.isChecked());
        assertNull(getField(service.get(), "navigationOverlay"));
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
