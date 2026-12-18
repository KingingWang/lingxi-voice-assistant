package app.lingxi.assistant.assistant;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public final class NativeSearchGateTest {
    private static final String SEARCH = "我想看电视剧西游记";
    private long now;
    private final NativeSearchGate gate = new NativeSearchGate(() -> now);

    @Test public void repeatedWakesShareOnePendingSearchAcrossGenerations() {
        assertEquals(NativeSearchGate.Decision.SEND, gate.authorize(SEARCH, 1));
        assertEquals(NativeSearchGate.Decision.ALREADY_PENDING, gate.authorize(SEARCH, 1));
        assertEquals(NativeSearchGate.Decision.ALREADY_PENDING, gate.authorize(SEARCH, 2));
        assertEquals(NativeSearchGate.Decision.ALREADY_PENDING, gate.authorize(SEARCH, 3));
    }

    @Test public void cancelledWakeCannotReleaseTheReservation() {
        gate.authorize(SEARCH, 1);
        // Cancellation no longer touches the gate: the accepted Intent stays protected for
        // every later generation until the window expires.
        assertEquals(NativeSearchGate.Decision.ALREADY_PENDING, gate.authorize(SEARCH, 2));
        assertEquals(NativeSearchGate.Decision.ALREADY_PENDING, gate.authorize(SEARCH, 1));
        now = NativeSearchGate.PENDING_WINDOW_MS - 1;
        assertEquals(NativeSearchGate.Decision.ALREADY_PENDING, gate.authorize(SEARCH, 3));
        now = NativeSearchGate.PENDING_WINDOW_MS;
        assertEquals(NativeSearchGate.Decision.SEND, gate.authorize(SEARCH, 3));
    }

    @Test public void unknownDeliveryStaysProtectedBecauseOnlyUndeliveredAbortReleases() {
        gate.authorize(SEARCH, 1);
        // An interrupted dispatch has an unknown outcome: the caller must not abort, so the
        // reservation keeps blocking every generation inside the window.
        assertEquals(NativeSearchGate.Decision.ALREADY_PENDING, gate.authorize(SEARCH, 1));
        assertEquals(NativeSearchGate.Decision.ALREADY_PENDING, gate.authorize(SEARCH, 2));
    }

    @Test public void abortReleasesOnlyTheOwningGenerationsUndeliveredReservation() {
        gate.authorize(SEARCH, 1);
        gate.abort(SEARCH, 2);
        assertEquals(NativeSearchGate.Decision.ALREADY_PENDING, gate.authorize(SEARCH, 2));
        gate.abort(SEARCH, 1);
        assertEquals(NativeSearchGate.Decision.SEND, gate.authorize(SEARCH, 2));
        gate.abort(SEARCH, 1); // The new reservation belongs to generation 2: old owner is a no-op.
        assertEquals(NativeSearchGate.Decision.ALREADY_PENDING, gate.authorize(SEARCH, 3));
    }

    @Test public void punctuationAndWhitespaceCannotBypassDedup() {
        gate.authorize("我想看电视剧《西游记》", 1);
        assertEquals(NativeSearchGate.Decision.ALREADY_PENDING,
                gate.authorize(" 我想看电视剧 西游记 ", 2));
        assertEquals(NativeSearchGate.Decision.ALREADY_PENDING,
                gate.authorize("我想看电视剧「西游记」", 3));
    }

    @Test public void otherCommandsAndTitlesAreNotCollapsedOrReserved() {
        assertEquals(NativeSearchGate.Decision.SEND, gate.authorize(SEARCH, 1));
        assertEquals(NativeSearchGate.Decision.SEND, gate.authorize("我想看电视剧红楼梦", 2));
        assertEquals(NativeSearchGate.Decision.SEND, gate.authorize("我想看电影西游记", 3));
        assertEquals(NativeSearchGate.Decision.SEND, gate.authorize("我想听周杰伦的晴天", 4));
        assertEquals(NativeSearchGate.Decision.SEND, gate.authorize("暂停", 5));
        assertEquals(NativeSearchGate.Decision.SEND, gate.authorize("暂停", 6));
        gate.abort("暂停", 5); // Non-search abort is a no-op.
        assertEquals(NativeSearchGate.Decision.ALREADY_PENDING, gate.authorize(SEARCH, 7));
    }

    @Test public void pendingHitsDoNotExtendTheProtectionWindow() {
        gate.authorize(SEARCH, 1);
        now = 30_000L;
        assertEquals(NativeSearchGate.Decision.ALREADY_PENDING, gate.authorize(SEARCH, 2));
        now = NativeSearchGate.PENDING_WINDOW_MS;
        assertEquals(NativeSearchGate.Decision.SEND, gate.authorize(SEARCH, 3));
    }

    @Test public void clockRegressionNeverReleasesEarly() {
        now = 10_000L;
        gate.authorize(SEARCH, 1);
        now = 5_000L;
        assertEquals(NativeSearchGate.Decision.ALREADY_PENDING, gate.authorize(SEARCH, 2));
    }

    @Test public void registryStaysBoundedAndEvictsTheOldestSearch() {
        gate.authorize("我想看电视剧甲", 1);
        gate.authorize("我想看电视剧乙", 2);
        gate.authorize("我想看电视剧丙", 3);
        gate.authorize("我想看电视剧丁", 4);
        gate.authorize("我想看电视剧戊", 5);
        assertEquals(NativeSearchGate.Decision.SEND, gate.authorize("我想看电视剧甲", 6));
        assertEquals(NativeSearchGate.Decision.ALREADY_PENDING, gate.authorize("我想看电视剧戊", 6));
    }

    @Test public void canonicalSearchDetectionAndNormalization() {
        assertTrue(NativeSearchGate.isVideoSearch(SEARCH));
        assertTrue(NativeSearchGate.isVideoSearch(" 我想看电影红楼梦 "));
        assertFalse(NativeSearchGate.isVideoSearch(null));
        assertFalse(NativeSearchGate.isVideoSearch("我想看电视剧"));
        assertFalse(NativeSearchGate.isVideoSearch("我想听西游记"));
        assertEquals("", NativeSearchGate.normalize(null));
        assertEquals("我想看电视剧西游记", NativeSearchGate.normalize(" 我想看电视剧《西游记》 "));
        assertEquals("abc", NativeSearchGate.normalize("ＡＢＣ"));
    }
}
