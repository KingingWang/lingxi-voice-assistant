package app.lingxi.assistant.assistant;

import org.junit.Test;

import static org.junit.Assert.*;

public final class LoopModeTest {
    @Test public void releaseDefaultsToBaselineAndUnknownModeFailsClosed() {
        assertEquals(LoopMode.BASELINE, LoopMode.parse(null));
        assertEquals(LoopMode.BASELINE, LoopMode.parse("invalid"));
        assertFalse(LoopMode.SHADOW.guardsActions());
        assertFalse(LoopMode.GUARDED.offersVideoGoal());
        assertTrue(LoopMode.VIDEO.offersVideoGoal());
        assertNull("no unverified production adapter", VideoProfiles.production());
    }
}
