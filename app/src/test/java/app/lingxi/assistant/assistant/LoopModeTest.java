package app.lingxi.assistant.assistant;

import org.junit.Test;

import static org.junit.Assert.*;

public final class LoopModeTest {
    @Test public void onlyEngineDiagnosticsRemainAndUnknownModeFailsClosed() {
        assertEquals(LoopMode.BASELINE, LoopMode.parse(null));
        assertEquals(LoopMode.BASELINE, LoopMode.parse("invalid"));
        assertFalse(LoopMode.SHADOW.guardsActions());
        assertEquals(LoopMode.BASELINE, LoopMode.parse("VIDEO"));
        assertTrue(LoopMode.GUARDED.guardsActions());
        assertEquals(3, LoopMode.values().length);
    }
}
