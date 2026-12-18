package cn.autoplay.replacement;

import android.content.Intent;
import org.json.JSONObject;

/** Run on Android with app_process alongside NavigationTextSelfTest (uses real Intent and JSON). */
public final class S111HomeStateSelfTest {
    public static void main(String[] args) throws Exception {
        MediaText media = new MediaText();
        NavigationText nav = new NavigationText();
        S111HomeState home = new S111HomeState();
        long wall = 1700000000000L;
        Intent state = home.snapshot(true, media, nav, 50, wall);
        check("com.incall.apps.launcher".equals(state.getPackage()), "targeted to launcher");
        check("cn.autoplay.replacement.s111.MUSIC_STATE".equals(state.getAction()), "compatible action");
        check(!state.getBooleanExtra("navigating", true), "no guidance for idle connection");

        media.update(new JSONObject().put("MediaSongName", "track").put("MediaArtistName", "artist")
                .put("MediaLyrics", "verse").put("MediaPlayStatus", 1).put("MediaSongDuration", 220000));
        media.update(new JSONObject().put("MediaSongPlayTime", 4000));
        nav.update(new JSONObject().put("NaviStatus", 2).put("NaviRoadName", "人民大道")
                .put("NaviDestinationName", "音乐厅").put("NaviOrderTypeNew", 3), 1000);
        nav.update(new JSONObject().put("NaviRemainDistance", 300).put("NaviTimeToDestination", 1080)
                .put("NaviDistanceToDestination", 12600), 1100);
        state = home.snapshot(true, media, nav, 1200, wall);
        check(state.getBooleanExtra("navigating", false), "navigation present");
        check("RIGHT".equals(state.getStringExtra("maneuver"))
                && "右转".equals(state.getStringExtra("guidance")), "resolved turn");
        check("人民大道".equals(state.getStringExtra("road"))
                && "音乐厅".equals(state.getStringExtra("destination")), "merge names");
        check(state.getIntExtra("turnMeters", -1) == 300
                && state.getIntExtra("remainingMeters", -1) == 12600, "distinct distances");
        check(state.getIntExtra("remainingSeconds", -1) == 1080, "remaining duration");
        check(state.getIntExtra("playState", 0) == 1 && state.getIntExtra("durationMs", -1) == 220000
                && state.getIntExtra("positionMs", -1) == 4000
                && "verse".equals(state.getStringExtra("lyric")), "media remains in navigation snapshot");
        Intent tech = home.forTech(state);
        check("com.incall.apps.launchertechnology".equals(tech.getPackage())
                && state.getAction().equals(tech.getAction()), "Tech destination");
        check(tech.getBooleanExtra("connected", false)
                && "track".equals(tech.getStringExtra("musicName"))
                && "artist".equals(tech.getStringExtra("artist"))
                && "verse".equals(tech.getStringExtra("lyric"))
                && tech.getIntExtra("playState", 0) == 1
                && tech.getIntExtra("durationMs", 0) == 220000
                && tech.getIntExtra("positionMs", 0) == 4000, "Tech music snapshot");
        check(tech.getBooleanExtra("navigating", false)
                && "人民大道".equals(tech.getStringExtra("road"))
                && "音乐厅".equals(tech.getStringExtra("destination"))
                && "RIGHT".equals(tech.getStringExtra("maneuver"))
                && "右转".equals(tech.getStringExtra("guidance"))
                && tech.getIntExtra("turnMeters",-1) == 300
                && tech.getIntExtra("remainingMeters",-1) == 12600
                && tech.getIntExtra("remainingSeconds",-1) == 1080
                && tech.getLongExtra("arrivalAt",0) == wall + 1080000L, "Tech route snapshot");
        tech.removeExtra("road");
        check("com.incall.apps.launcher".equals(state.getPackage())
                && state.hasExtra("road"), "red snapshot retained");
        media.update(new JSONObject().put("MediaPlayStatus", 2));
        check(home.forTech(home.snapshot(true, media, nav, 1200, wall)).getIntExtra("playState", 0) == 2, "Tech pause");
        nav.update(new JSONObject().put("NaviRemainDistance", 150), 2500);
        state = home.snapshot(true, media, nav, 2700, wall + 1500);
        check(state.getLongExtra("arrivalAt", -1) == wall + 1080000L, "ETA stable on heartbeats");
        nav.update(new JSONObject().put("NaviRoadName", "重新规划路线").put("NaviManeuverType", 0), 3100);
        state = home.snapshot(true, media, nav, 3200, wall + 2000);
        check("REPLAN".equals(state.getStringExtra("maneuver")) && !state.hasExtra("turnMeters"),
                "no previous turn when replanning");
        nav.update(new JSONObject().put("NaviOrderTypeNew", 2).put("NaviRoadName", "中山路"), 4000);
        nav.markEnded(4100);
        check(home.snapshot(true, media, nav, 4200, wall).getBooleanExtra("navigating", false),
                "ignore short navigation end glitches");
        nav.expireEnd(7600);
        state = home.snapshot(true, media, nav, 7600, wall);
        check(!state.getBooleanExtra("navigating", true) && !state.hasExtra("road")
                && "verse".equals(state.getStringExtra("lyric")), "return to music");
        media.update(new JSONObject().put("MediaSongName", "new track"));
        state = home.snapshot(true, media, nav, 7700, wall);
        check(state.getStringExtra("lyric").isEmpty() && state.getIntExtra("positionMs", 0) == -1
                && state.getIntExtra("durationMs", 0) == -1, "no old media on track change");
        state = home.snapshot(false, media, nav, 7800, wall);
        check(!state.getBooleanExtra("connected", true)
                && !state.hasExtra("musicName") && !state.hasExtra("road"), "disconnect reset");
        Intent disconnected = home.forTech(state);
        check(!disconnected.getBooleanExtra("connected", true)
                && !disconnected.hasExtra("musicName") && !disconnected.hasExtra("lyric")
                && !disconnected.hasExtra("positionMs") && !disconnected.hasExtra("road")
                && !disconnected.hasExtra("arrivalAt"), "Tech clears on disconnect");
        System.out.println("S111HomeStateSelfTest passed");
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
