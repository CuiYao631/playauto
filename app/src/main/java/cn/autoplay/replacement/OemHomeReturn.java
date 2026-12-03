package cn.autoplay.replacement;

final class OemHomeReturn {
    private boolean pending;

    void requested(boolean carHome) {
        pending = carHome;
    }

    void cancel() {
        pending = false;
    }

    boolean isPending() {
        return pending;
    }

    boolean consume() {
        boolean result = pending;
        pending = false;
        return result;
    }
}
