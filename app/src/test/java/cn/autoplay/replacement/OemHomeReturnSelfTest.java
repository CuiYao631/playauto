package cn.autoplay.replacement;

public final class OemHomeReturnSelfTest {
    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    public static void main(String[] args) {
        OemHomeReturn state = new OemHomeReturn();
        check(!state.consume(), "ordinary app resume must not request projection");

        state.requested(false);
        check(!state.consume(), "OEM software action must remain on the app home page");

        state.requested(true);
        check(state.isPending(), "pending OEM return can survive Activity recreation");
        OemHomeReturn recreated = new OemHomeReturn();
        recreated.requested(state.isPending());
        check(recreated.consume(), "restored Activity preserves the pending home return");
        check(state.consume(), "OEM car home action must resume projection on return");
        check(!state.isPending(), "consuming the return clears saved state");
        check(!state.consume(), "return request must be consumed only once");

        state.requested(true);
        state.cancel();
        check(!state.consume(), "phone disconnect or manual return cancels automatic return");

        state.requested(true);
        state.requested(false);
        check(!state.consume(), "a subsequent software action replaces an earlier home action");
        System.out.println("OemHomeReturnSelfTest passed");
    }
}
