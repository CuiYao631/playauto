package cn.autoplay.replacement;

import android.app.Application;
import android.content.ComponentName;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.View;
import android.widget.TextView;

import com.chinatsp.mcumanager.McuDataChangedListener;
import com.chinatsp.mcumanager.McuManager;
import com.incall.proxy.can.CanManager;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.util.ReflectionHelpers;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static com.chinatsp.mcumanager.Config.WidthLightStatus.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 19)
public class HeadlightNightModeTest {
    private final List<String> events = new ArrayList<>();
    private final List<Integer> changes = new ArrayList<>();
    private final McuManager mcu = new McuManager();
    private HeadlightNightMode lights;

    @Before public void setup() {
        McuManager.instance = mcu;
        Application app = RuntimeEnvironment.getApplication();
        CanManager.navigation = "GaoDe";
        Settings.System.putInt(app.getContentResolver(), "car_mode", 1);
        lights = new HeadlightNightMode(app, new Handler(Looper.getMainLooper()),
                () -> changes.add(lights.currentSetting()), events::add);
    }

    @After public void cleanup() {
        lights.stop();
        McuManager.instance = null;
        CanManager.navigation = null;
    }

    private static void advance(int seconds) {
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(seconds, TimeUnit.SECONDS);
    }

    @Test public void startupModeDoesNotMakeMcuHealthyAndRebindDiscardsOldCallbacks() {
        lights.start(Runnable::run);
        advance(1);
        assertEquals(0, lights.currentSetting());
        assertFalse(lights.mcuAvailable());
        assertTrue(events.toString().contains("GaoDe car_mode=1"));
        McuDataChangedListener stale = mcu.listener;
        mcu.reading = LIGHT_INVALID;
        advance(13);
        assertEquals(1, mcu.registrations);
        McuManager replacement = new McuManager();
        replacement.reading = LIGHT_OPEN;
        McuManager.instance = replacement;
        advance(2);
        assertNull(mcu.listener);
        assertEquals(1, replacement.registrations);
        assertTrue(lights.mcuAvailable());
        assertEquals(1, lights.currentSetting());
        assertTrue(events.toString().contains("重新绑定"));
        assertTrue(events.toString().contains("已恢复"));
        stale.onWidthLightStatusChanged(LIGHT_CLOSE);
        int logged = events.size();
        advance(30);
        assertEquals(logged, events.size());
        assertEquals(1, replacement.registrations);
        assertEquals(2, changes.size());
        assertEquals(1, lights.currentSetting());
        lights.stop();
        assertNull(replacement.listener);
    }

    @Test public void validMcuWinsOverLateStartupModeAndSurvivesTransientFailure() {
        mcu.reading = LIGHT_OPEN;
        lights.start(Runnable::run);
        advance(1);
        assertEquals(1, lights.currentSetting());
        assertEquals(1, changes.size());
        mcu.failRead = true;
        advance(2);
        assertFalse(lights.mcuAvailable());
        assertTrue(lights.bindError().contains("IllegalStateException"));
        assertEquals(1, lights.currentSetting());
        mcu.failRead = false;
        advance(2);
        assertTrue(lights.mcuAvailable());
        assertEquals(1, changes.size());
        mcu.listener.onWidthLightStatusChanged(LIGHT_CLOSE);
        advance(0);
        assertEquals(0, lights.currentSetting());
        assertEquals(2, changes.size());
        assertTrue(events.toString().contains("关灯"));
        assertEquals(1, mcu.registrations);
    }

    @Test public void noGuessForUnknownNavigationAndNoLateResultsAfterStop() {
        CanManager.navigation = null;
        lights.start(Runnable::run);
        advance(1);
        assertEquals(-1, lights.currentSetting());
        assertFalse(lights.mcuAvailable());
        lights.stop();
        CanManager.navigation = "Tencent";
        lights.start(Runnable::run);
        mcu.listener.onWidthLightStatusChanged(LIGHT_OPEN);
        lights.stop();
        advance(30);
        assertTrue(changes.isEmpty());
        assertNull(mcu.listener);
        assertEquals(-1, lights.currentSetting());
    }

    @Test public void missingManagerRetriesAndAcceptsTencentStartupValue() {
        McuManager.instance = null;
        CanManager.navigation = "Tencent";
        lights.start(Runnable::run);
        advance(1);
        assertEquals(1, lights.currentSetting());
        assertFalse(lights.mcuAvailable());
        McuManager.instance = mcu;
        mcu.reading = LIGHT_CLOSE;
        advance(15);
        assertTrue(lights.mcuAvailable());
        assertEquals(0, lights.currentSetting());
    }

    @Test public void environmentRowUpdatesWithoutReopeningSettings() {
        Application app = RuntimeEnvironment.getApplication();
        var prefs = app.getSharedPreferences("MainActivity", 0);
        boolean s111 = "s111".equals(BuildConfig.FLAVOR);
        prefs.edit().remove("night_mode").commit();
        mcu.reading = LIGHT_CLOSE;
        var service = Robolectric.buildService(ConnectionService.class).create();
        Shadows.shadowOf(app).setComponentNameAndServiceForBindService(
                new ComponentName(app, ConnectionService.class), service.get().onBind(new Intent()));
        var controller = Robolectric.buildActivity(MainActivity.class).setup();
        try {
            MainActivity activity = controller.get();
            advance(1);
            assertEquals(s111, service.get().mcuReadingValid());
            assertEquals(s111 ? 0 : -1, (int) ReflectionHelpers.callInstanceMethod(
                    service.get(), "currentNightSetting"));
            assertEquals(s111, activity.checkMcu().ok);
            assertEquals(s111, service.get().usbDiagnostics().contains("大灯联动：MCU LIGHT_CLOSE"));
            if (s111) {
                activity.showSettings();
                View tab = ReflectionHelpers.getField(activity.screens, "environmentTab");
                tab.performClick();
            } else {
                prefs.edit().putInt("night_mode", 3).commit();
                service.get().refreshSettings();
                ReflectionHelpers.callInstanceMethod(activity, "showEnvironmentCheck");
            }
            advance(1);
            Object row = ReflectionHelpers.getField(activity.screens, "mcuRow");
            TextView detail = ReflectionHelpers.getField(row, "detail");
            assertTrue(detail.getText().toString(), detail.getText().toString().contains("LIGHT_CLOSE"));
            mcu.reading = null;
            advance(2);
            assertFalse(detail.getText().toString().contains("LIGHT_CLOSE"));
            mcu.reading = LIGHT_OPEN;
            advance(2);
            assertTrue(detail.getText().toString(), detail.getText().toString().contains("LIGHT_OPEN"));
            assertEquals(1, (int) ReflectionHelpers.callInstanceMethod(service.get(), "currentNightSetting"));
        } finally {
            controller.pause().stop().destroy();
            service.destroy();
            prefs.edit().remove("night_mode").commit();
        }
    }

    @Test public void serviceReportsActualLightChangesInExportedDiagnostics() {
        mcu.reading = LIGHT_CLOSE;
        var controller = Robolectric.buildService(ConnectionService.class).create();
        ConnectionService service = controller.get();
        var prefs = service.getSharedPreferences("MainActivity", 0);
        try {
            prefs.edit().putInt("night_mode", 3).commit();
            service.refreshSettings();
            mcu.reading = LIGHT_OPEN;
            advance(2);
            assertTrue(service.mcuReadingValid());
            String report = service.usbDiagnostics();
            assertTrue(report.contains("关灯（白天）"));
            assertTrue(report.contains("开灯（夜间）"));
            mcu.reading = null;
            advance(2);
            assertFalse(service.mcuReadingValid());
            assertTrue(service.usbDiagnostics().contains("MCU 暂不可用"));
        } finally {
            prefs.edit().remove("night_mode").commit();
            controller.destroy();
        }
    }
}
