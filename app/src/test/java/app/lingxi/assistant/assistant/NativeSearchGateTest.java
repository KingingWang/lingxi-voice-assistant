package app.lingxi.assistant.assistant;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

public final class NativeSearchGateTest {
    private static final String SEARCH = "我想看电视剧西游记";
    private long now;
    private final NativeSearchGate gate = new NativeSearchGate(() -> now);

    @Test public void repeatedWakeSharesOnePendingSearchAndOneColdStartRetry() {
        assertEquals(NativeSearchGate.Decision.SEND,
                gate.authorize(SEARCH, 1, NativeSearchGate.Phase.INITIAL));
        assertEquals(NativeSearchGate.Decision.ALREADY_PENDING,
                gate.authorize(SEARCH, 1, NativeSearchGate.Phase.INITIAL));
        assertEquals(NativeSearchGate.Decision.ALREADY_PENDING,
                gate.authorize(SEARCH, 2, NativeSearchGate.Phase.INITIAL));
        assertEquals(NativeSearchGate.Decision.SEND,
                gate.authorize(SEARCH, 1, NativeSearchGate.Phase.HOME_RETRY));
        assertEquals(NativeSearchGate.Decision.ALREADY_PENDING,
                gate.authorize(SEARCH, 1, NativeSearchGate.Phase.HOME_RETRY));
        assertEquals(NativeSearchGate.Decision.ALREADY_PENDING,
                gate.authorize(SEARCH, 2, NativeSearchGate.Phase.HOME_RETRY));
        assertEquals(NativeSearchGate.Decision.ALREADY_PENDING,
                gate.authorize(SEARCH, 3, NativeSearchGate.Phase.INITIAL));
    }

    @Test public void cancelledOwnerCannotRetryButAttachedWakeCanFinishColdStart() {
        gate.authorize(SEARCH, 1, NativeSearchGate.Phase.INITIAL);
        gate.cancel(1);
        assertEquals(NativeSearchGate.Decision.ALREADY_PENDING,
                gate.authorize(SEARCH, 1, NativeSearchGate.Phase.HOME_RETRY));
        assertEquals(NativeSearchGate.Decision.ALREADY_PENDING,
                gate.authorize(SEARCH, 2, NativeSearchGate.Phase.INITIAL));
        assertEquals(NativeSearchGate.Decision.SEND,
                gate.authorize(SEARCH, 2, NativeSearchGate.Phase.HOME_RETRY));
        assertEquals(NativeSearchGate.Decision.ALREADY_PENDING,
                gate.authorize(SEARCH, 3, NativeSearchGate.Phase.HOME_RETRY));
    }

    @Test public void observedSearchStillCannotReplayInsideTheProtectionWindow() {
        gate.authorize(SEARCH, 1, NativeSearchGate.Phase.INITIAL);
        gate.observe(SEARCH);
        assertEquals(NativeSearchGate.Decision.ALREADY_PENDING,
                gate.authorize(SEARCH, 2, NativeSearchGate.Phase.INITIAL));
        assertEquals(NativeSearchGate.Decision.ALREADY_PENDING,
                gate.authorize(SEARCH, 1, NativeSearchGate.Phase.HOME_RETRY));
        now = NativeSearchGate.PENDING_WINDOW_MS;
        assertEquals(NativeSearchGate.Decision.SEND,
                gate.authorize(SEARCH, 3, NativeSearchGate.Phase.INITIAL));
    }

    @Test public void otherNativeCommandsAndTitlesAreNotCollapsed() {
        assertEquals(NativeSearchGate.Decision.SEND,
                gate.authorize(SEARCH, 1, NativeSearchGate.Phase.INITIAL));
        assertEquals(NativeSearchGate.Decision.SEND,
                gate.authorize("我想看电视剧红楼梦", 2, NativeSearchGate.Phase.INITIAL));
        assertEquals(NativeSearchGate.Decision.SEND,
                gate.authorize("我想听周杰伦的晴天", 3, NativeSearchGate.Phase.INITIAL));
        assertEquals(NativeSearchGate.Decision.SEND,
                gate.authorize("暂停", 4, NativeSearchGate.Phase.INITIAL));
    }

    @Test public void stalePendingSearchExpiresAndFailedDeliveryReleasesReservation() {
        gate.authorize(SEARCH, 1, NativeSearchGate.Phase.INITIAL);
        gate.abort(SEARCH, 1, NativeSearchGate.Phase.INITIAL);
        assertEquals(NativeSearchGate.Decision.SEND,
                gate.authorize(SEARCH, 2, NativeSearchGate.Phase.INITIAL));
        now = NativeSearchGate.PENDING_WINDOW_MS;
        assertEquals(NativeSearchGate.Decision.SEND,
                gate.authorize(SEARCH, 3, NativeSearchGate.Phase.INITIAL));
    }

    @Test public void punctuationCannotBypassDedupAndUnknownDeliveryCannotRetry() {
        gate.authorize("我想看电视剧《西游记》", 1, NativeSearchGate.Phase.INITIAL);
        assertEquals(NativeSearchGate.Decision.ALREADY_PENDING,
                gate.authorize(" 我想看电视剧 西游记 ", 2, NativeSearchGate.Phase.INITIAL));
        gate.unknown(SEARCH, 1, NativeSearchGate.Phase.INITIAL);
        assertEquals(NativeSearchGate.Decision.ALREADY_PENDING,
                gate.authorize(SEARCH, 2, NativeSearchGate.Phase.HOME_RETRY));
    }
}
