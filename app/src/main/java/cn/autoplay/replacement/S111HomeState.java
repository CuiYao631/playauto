package cn.autoplay.replacement;

import android.content.Intent;

/** 同一次更新只计算一次到达时间，两个桌面各自接收定向广播。 */
final class S111HomeState {
    private static final String ACTION = "cn.autoplay.replacement.s111.MUSIC_STATE";
    private int lastRemaining = -1;
    private long arrivalAt;

    Intent forTech(Intent snapshot) {
        return new Intent(snapshot).setPackage("com.incall.apps.launchertechnology");
    }

    private Intent music(boolean connected, MediaText media) {
        Intent state = new Intent(ACTION).putExtra("connected", connected);
        if (!connected) return state;
        return state.putExtra("musicName", media.song().isEmpty() ? "CarPlay" : media.song())
                .putExtra("artist", media.artist())
                .putExtra("playState", media.playStatus() == 1 ? 1 : 2)
                .putExtra("lyric", media.lyrics())
                .putExtra("positionMs", media.positionMs())
                .putExtra("durationMs", media.durationMs());
    }

    Intent snapshot(boolean connected, MediaText media, NavigationText nav, long now, long wallClock) {
        Intent state = music(connected, media).setPackage("com.incall.apps.launcher");
        if (!connected) {
            lastRemaining = -1;
            return state;
        }

        boolean active = nav.shouldShow(now) || nav.isReplanning();
        state.putExtra("navigating", active);
        if (!active || nav.isReplanning()) {
            lastRemaining = -1;
            if (active) state.putExtra("maneuver", "REPLAN").putExtra("guidance", "重新规划路线");
            return state;
        }

        // 只在剩余时间有变化时重新估算，避免用反复发送的同一条数据推迟到达时间。
        int remaining = nav.destinationSeconds();
        if (remaining != lastRemaining) {
            lastRemaining = remaining;
            arrivalAt = wallClock + 1000L * remaining;
        }
        if (remaining >= 0) state.putExtra("arrivalAt", arrivalAt);
        NavigationText.Guidance step = nav.guidance();
        return state.putExtra("maneuver", step.turn.name())
                .putExtra("guidance", step.instruction)
                .putExtra("turnMeters", step.meters)
                .putExtra("road", nav.roadName())
                .putExtra("destination", nav.destinationName())
                .putExtra("remainingMeters", nav.destinationDistance())
                .putExtra("remainingSeconds", remaining);
    }
}
