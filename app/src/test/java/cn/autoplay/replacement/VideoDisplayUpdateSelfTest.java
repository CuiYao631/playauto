package cn.autoplay.replacement;

public final class VideoDisplayUpdateSelfTest {
    private static final class FakeScheduler implements VideoDisplayUpdate.Scheduler {
        long now;
        long due;
        Runnable task;

        @Override public void postDelayed(Runnable task, long delayMs) {
            this.task = task;
            due = now + delayMs;
        }

        @Override public void remove(Runnable task) {
            if (this.task == task) this.task = null;
        }

        void advance(long millis) {
            now += millis;
            if (task != null && now >= due) {
                Runnable current = task;
                task = null;
                current.run();
            }
        }
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    public static void main(String[] args) {
        FakeScheduler scheduler = new FakeScheduler();
        boolean[] visible = {true};
        boolean[] hostPage = {false};
        int[] display = {2340, 1080};
        int[] box = {2340, 1080};
        int[] opens = {0};
        VideoDisplayUpdate update = new VideoDisplayUpdate(scheduler,
                () -> visible[0] && !hostPage[0], () -> {
                    if (box[0] != display[0] || box[1] != display[1]) {
                        box[0] = display[0];
                        box[1] = display[1];
                        opens[0]++;
                    }
                });

        // A pending update must not run when OEM moves the activity to the home screen.
        update.schedule();
        scheduler.advance(200);
        hostPage[0] = true;
        update.cancel();
        display[0] = 1080;
        display[1] = 2340;
        update.schedule();
        scheduler.advance(1000);
        check(opens[0] == 0 && scheduler.task == null, "OEM home must not update display");

        visible[0] = false;
        hostPage[0] = false;
        update.schedule();
        scheduler.advance(1000);
        check(opens[0] == 0, "background rotation must not update display");

        visible[0] = true;
        hostPage[0] = true;
        update.schedule();
        scheduler.advance(1000);
        check(opens[0] == 0, "returning to OEM app page must retain display settings");

        // Returning to projection at the original size must not cause another CMD_OPEN.
        display[0] = 2340;
        display[1] = 1080;
        hostPage[0] = false;
        update.schedule();
        scheduler.advance(VideoDisplayUpdate.SETTLE_DELAY_MS);
        check(opens[0] == 0, "restoring the original size must not reopen");

        // Real foreground changes are coalesced and applied using the latest dimensions.
        display[0] = 1080;
        display[1] = 2340;
        update.schedule();
        scheduler.advance(VideoDisplayUpdate.SETTLE_DELAY_MS - 1);
        check(opens[0] == 0, "foreground change must wait for orientation to settle");
        update.schedule();
        scheduler.advance(VideoDisplayUpdate.SETTLE_DELAY_MS - 1);
        check(opens[0] == 0, "new configuration must reset the settle timer");
        scheduler.advance(1);
        check(opens[0] == 1 && box[0] == 1080 && box[1] == 2340,
                "stable foreground orientation must update exactly once");

        display[0] = 2340;
        display[1] = 1080;
        update.schedule();
        visible[0] = false;
        scheduler.advance(VideoDisplayUpdate.SETTLE_DELAY_MS);
        check(opens[0] == 1, "pending update must recheck visibility before execution");
        visible[0] = true;
        update.schedule();
        scheduler.advance(VideoDisplayUpdate.SETTLE_DELAY_MS);
        check(opens[0] == 2, "returning after background rotation applies the actual size");
        System.out.println("VideoDisplayUpdateSelfTest passed");
    }
}
