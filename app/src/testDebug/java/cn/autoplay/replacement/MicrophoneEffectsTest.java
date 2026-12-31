package cn.autoplay.replacement;

import android.app.AlertDialog;
import android.content.ComponentName;
import android.content.Intent;
import android.content.SharedPreferences;
import android.media.audiofx.AudioEffect;
import android.media.audiofx.AutomaticGainControl;
import android.media.audiofx.NoiseSuppressor;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import android.widget.Switch;

import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.shadow.api.Shadow;
import org.robolectric.shadows.ShadowAlertDialog;
import org.robolectric.shadows.ShadowAudioEffect;

import java.util.ArrayList;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static cn.autoplay.replacement.MicrophoneEffects.Feature.*;
import static cn.autoplay.replacement.MicrophoneEffects.Status.*;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;
import static org.robolectric.util.ReflectionHelpers.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 19, qualifiers = "w1920dp-h720dp-land-mdpi", shadows = MicrophoneTest.FakeRecorder.class)
public class MicrophoneEffectsTest {
    private static void support(UUID type) {
        ShadowAudioEffect.addEffect(new AudioEffect.Descriptor(type.toString(), type.toString(),
                "Pre Processing", "Test", "Test"));
    }

    private static AudioEffect effect(Class<?> type) {
        for (AudioEffect effect : ShadowAudioEffect.getAudioEffects()) {
            if (type.isInstance(effect)) return effect;
        }
        throw new AssertionError("Missing effect " + type);
    }

    @After public void reset() {
        ShadowAudioEffect.reset();
    }

    private static View visible(MainActivity main, String text) {
        ArrayList<View> matches = new ArrayList<>();
        main.findViewById(android.R.id.content).findViewsWithText(matches, text,
                View.FIND_VIEWS_WITH_TEXT | View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION);
        for (View item : matches) if (item.isShown()) return item;
        throw new AssertionError("Missing " + text);
    }

    private static Switch toggle(MainActivity main, String description) {
        ArrayList<View> matches = new ArrayList<>();
        main.findViewById(android.R.id.content).findViewsWithText(matches, description,
                View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION);
        for (View item : matches) if (item instanceof Switch && item.isShown()) return (Switch) item;
        throw new AssertionError("Missing switch " + description);
    }

    private static void assertSupportOnly(MainActivity main) {
        for (MicrophoneEffects.Feature feature : MicrophoneEffects.Feature.values()) {
            ViewGroup row = (ViewGroup) visible(main, feature.title).getParent();
            assertEquals(feature.title, 2, row.getChildCount());
            TextView badge = (TextView) row.getChildAt(1);
            assertEquals(feature.title, feature == AEC ? "不支持" : "支持", badge.getText().toString());
        }
    }

    @Test public void checksShowOnlySystemSupportRegardlessOfRecordingAndPreferences() throws Exception {
        support(AudioEffect.EFFECT_TYPE_NS);
        support(AudioEffect.EFFECT_TYPE_AGC);
        var service = Robolectric.buildService(ConnectionService.class).create();
        var app = RuntimeEnvironment.getApplication();
        shadowOf(app).setComponentNameAndServiceForBindService(
                new ComponentName(app, ConnectionService.class), service.get().onBind(new Intent()));
        var activity = Robolectric.buildActivity(MainActivity.class).setup();
        try {
            MainActivity main = activity.get();
            main.showSettings();
            if ("s111".equals(BuildConfig.FLAVOR)) visible(main, "更多设置").performClick();
            else main.showMore();
            assertTrue(toggle(main, NS.title).isChecked());
            assertTrue(toggle(main, AEC.title).isChecked());
            assertTrue(visible(main, "跟随系统").isShown());
            toggle(main, NS.title).performClick();
            assertFalse(main.getPreferences(0).getBoolean(NS.key, true));
            View agcRow = (View) visible(main, AGC.title).getParent();
            assertTrue(agcRow.performClick());
            AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
            shadowOf(dialog).clickOnItem(MicrophoneEffects.ON);
            assertEquals(MicrophoneEffects.ON, main.getPreferences(0).getInt(AGC.key, -1));

            main.showSettings();
            assertTrue(visible(main, "环境检测").performClick());
            shadowOf(Looper.getMainLooper()).idleFor(1, TimeUnit.SECONDS);
            assertSupportOnly(main);
            assertTrue(ShadowAudioEffect.getAudioEffects().isEmpty());

            AudioCapture mic = getField(service.get(), "capture");
            mic.start(5, (format, data) -> Thread.yield());
            callInstanceMethod(service.get(), "notifyClient");
            assertSupportOnly(main);
            assertTrue(visible(main, "重新检测").performClick());
            shadowOf(Looper.getMainLooper()).idleFor(1, TimeUnit.SECONDS);
            assertSupportOnly(main);
            assertEquals(ENABLED, service.get().microphoneEffectStatus(AGC));
            assertEquals(DISABLED, service.get().microphoneEffectStatus(NS));
            mic.stop();
            callInstanceMethod(service.get(), "notifyClient");
            assertSupportOnly(main);
        } finally {
            activity.pause().stop().destroy();
            service.destroy();
        }
    }

    @Test public void defaultsReadBackRealSessionAndLiveChangesKeepRecorder() throws Exception {
        support(AudioEffect.EFFECT_TYPE_AEC);
        support(AudioEffect.EFFECT_TYPE_NS);
        support(AudioEffect.EFFECT_TYPE_AGC);
        SharedPreferences prefs = RuntimeEnvironment.getApplication().getSharedPreferences("effects", 0);
        try (AudioCapture mic = new AudioCapture(null)) {
            mic.effects.configure(prefs);
            assertEquals(IDLE, mic.effects.status(NS));
            assertTrue(ShadowAudioEffect.getAudioEffects().isEmpty());
            mic.start(5, (format, data) -> Thread.yield());
            assertEquals(ENABLED, mic.effects.status(NS));
            assertEquals(ENABLED, mic.effects.status(AEC));
            assertEquals(DISABLED, mic.effects.status(AGC));
            AudioEffect agc = effect(AutomaticGainControl.class);
            ShadowAudioEffect shadow = Shadow.extract(agc);
            assertEquals(42, shadow.getAudioSession());
            prefs.edit().putBoolean(NS.key, false).putInt(AGC.key, MicrophoneEffects.ON).apply();
            mic.effects.configure(prefs);
            assertEquals(DISABLED, mic.effects.status(NS));
            assertTrue(agc.getEnabled());
            prefs.edit().putInt(AGC.key, MicrophoneEffects.SYSTEM).apply();
            mic.effects.configure(prefs);
            assertFalse(agc.getEnabled());
            agc.setEnabled(true);
            mic.effects.configure(prefs);
            assertEquals(ENABLED, mic.effects.status(AGC));
            prefs.edit().putInt(AGC.key, MicrophoneEffects.OFF).apply();
            mic.effects.configure(prefs);
            assertFalse(agc.getEnabled());
            prefs.edit().putInt(AGC.key, MicrophoneEffects.SYSTEM).apply();
            mic.effects.configure(prefs);
            assertTrue(agc.getEnabled());
            assertSame(agc, effect(AutomaticGainControl.class));
            mic.stop();
            assertTrue(ShadowAudioEffect.getAudioEffects().isEmpty());
            assertEquals(IDLE, mic.effects.status(NS));
            mic.start(5, (format, data) -> Thread.yield());
            assertEquals(DISABLED, mic.effects.status(NS));
            assertEquals(ENABLED, mic.effects.status(AEC));
        }
        assertTrue(ShadowAudioEffect.getAudioEffects().isEmpty());
    }

    @Test public void unavailableSessionAndReadErrorsDoNotLeaveStaleEffects() throws Exception {
        support(AudioEffect.EFFECT_TYPE_NS);
        var errors = new java.util.concurrent.LinkedBlockingQueue<String>();
        try (AudioCapture mic = new AudioCapture(errors::add)) {
            MicrophoneTest.FakeRecorder.sessionId = 0;
            var pcm = new java.util.concurrent.CountDownLatch(1);
            mic.start(5, (format, data) -> pcm.countDown());
            assertTrue(pcm.await(2, TimeUnit.SECONDS));
            assertEquals(UNAVAILABLE, mic.effects.status(NS));
            assertTrue(ShadowAudioEffect.getAudioEffects().isEmpty());
            mic.stop();
            MicrophoneTest.FakeRecorder.sessionId = 42;
            mic.start(5, (format, data) -> { throw new java.io.IOException("disconnected"); });
            assertNotNull(errors.poll(2, TimeUnit.SECONDS));
            assertEquals(IDLE, mic.effects.status(NS));
            assertTrue(ShadowAudioEffect.getAudioEffects().isEmpty());
        } finally {
            MicrophoneTest.FakeRecorder.sessionId = 42;
        }
    }

    @Test public void unsupportedAndUnavailableEffectsAreIndependentOfTheRequestedValue() throws Exception {
        support(AudioEffect.EFFECT_TYPE_NS);
        try (AudioCapture mic = new AudioCapture(null)) {
            mic.start(5, (format, data) -> Thread.yield());
            assertEquals(UNSUPPORTED, mic.effects.status(AEC));
            assertEquals(UNSUPPORTED, mic.effects.status(AGC));
            AudioEffect noise = effect(NoiseSuppressor.class);
            noise.setEnabled(false);
            assertEquals(DISABLED, mic.effects.status(NS));
            ShadowAudioEffect shadow = Shadow.extract(noise);
            shadow.setInitialized(false);
            assertEquals(UNAVAILABLE, mic.effects.status(NS));
        }
    }
}
