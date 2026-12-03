package cn.autoplay.replacement;

final class VideoDisplayUpdate {
    static final long SETTLE_DELAY_MS = 500L;

    interface Scheduler {
        void postDelayed(Runnable task, long delayMs);
        void remove(Runnable task);
    }

    interface Eligibility {
        boolean allowed();
    }

    private final Scheduler scheduler;
    private final Eligibility eligibility;
    private final Runnable update;
    private final Runnable pending = this::runIfAllowed;

    VideoDisplayUpdate(Scheduler scheduler, Eligibility eligibility, Runnable update) {
        this.scheduler = scheduler;
        this.eligibility = eligibility;
        this.update = update;
    }

    void schedule() {
        cancel();
        if (eligibility.allowed()) {
            scheduler.postDelayed(pending, SETTLE_DELAY_MS);
        }
    }

    void cancel() {
        scheduler.remove(pending);
    }

    private void runIfAllowed() {
        if (eligibility.allowed()) {
            update.run();
        }
    }
}
