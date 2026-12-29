package cn.autoplay.replacement;

import android.os.Handler;

/** 只在服务主线程运行。CMD 11 只能辅助判断状态，不能生成仪表所需的路线或转向。 */
final class NavigationModeMonitor {
    static final long WAIT_FOR_DATA_MS = 8000;
    static final long IDLE_GRACE_MS = 5000;

    interface Log { void record(String message); }

    private final Handler handler;
    private final Log log;
    private final Runnable finish;
    private boolean active;
    private boolean receivedContent;
    private boolean reportedMissing;
    private boolean pendingEnd;

    NavigationModeMonitor(Handler handler, Log log, Runnable finish) {
        this.handler = handler;
        this.log = log;
        this.finish = finish;
    }

    void changed(boolean navigating) {
        if (navigating) {
            started();
            if (active) return;
            active = true;
            log.record("CMD 11 导航中" + (receivedContent ? "，已有路线数据" : "，等待 CMD 42/200"));
            if (!receivedContent) handler.postDelayed(checkData, WAIT_FOR_DATA_MS);
        } else if (active) {
            active = false;
            handler.removeCallbacks(checkData);
            reportedMissing = false;
            // 只有本轮明确进入过导航、且确实有路线，才允许在缺失 507 时辅助收尾。
            pendingEnd = receivedContent;
            if (pendingEnd) handler.postDelayed(checkEnd, IDLE_GRACE_MS);
            log.record("CMD 11 导航转为空闲" + (pendingEnd ? "，等待确认" : "，未收到路线数据"));
        }
    }

    // 506、正的 NaviStatus 或新的路线包都比模式位优先。
    void started() {
        if (!pendingEnd) return;
        pendingEnd = false;
        handler.removeCallbacks(checkEnd);
        log.record("导航仍在继续，取消 CMD 11 辅助结束");
    }

    void content() {
        started();
        if (receivedContent) return;
        receivedContent = true;
        handler.removeCallbacks(checkData);
        if (reportedMissing) log.record("CMD 42/200 路线数据已恢复");
        reportedMissing = false;
    }

    void reset() {
        handler.removeCallbacks(checkData);
        handler.removeCallbacks(checkEnd);
        active = receivedContent = reportedMissing = pendingEnd = false;
    }

    private final Runnable checkData = this::checkForMissingData;
    private final Runnable checkEnd = this::confirmEnd;

    private void checkForMissingData() {
        if (!active || receivedContent) return;
        reportedMissing = true;
        log.record("CMD 11 导航中，8 秒内未收到 CMD 42/200 路线数据");
    }

    private void confirmEnd() {
        if (!pendingEnd) return;
        reset();
        log.record("CMD 11 转为空闲后 5 秒未收到新导航数据，辅助确认结束");
        finish.run();
    }
}
