package app.lingxi.assistant.screen;

import org.junit.Test;

import app.lingxi.assistant.llm.CancelToken;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public final class ConditionWaiterTest {
    private static final class Fake {
        long now;
        long sequence;
        int sleeps;
        boolean refreshing;
        final ConditionWaiter.Clock clock = () -> now;
        final ConditionWaiter.Events events = () -> sequence;
        final ConditionWaiter.Sleeper sleeper = millis -> {
            sleeps++;
            now += millis;
            if (refreshing) sequence++;
        };
    }

    @Test public void commandReturnCannotMissAnEarlyEvent() {
        Fake fake = new Fake();
        fake.sequence = 2;
        ConditionWaiter.Result result = ConditionWaiter.await(1, 3_000, 3_000,
                fake.clock, fake.events, fake.sleeper, new CancelToken(), null);
        assertEquals(ConditionWaiter.Reason.QUIET, result.getReason());
        assertEquals(250, fake.now);
        assertTrue(result.isEventSeen());
    }

    @Test public void noChangeUsesOriginalBoundAndCancellationIsImmediate() {
        Fake fake = new Fake();
        ConditionWaiter.Result result = ConditionWaiter.await(0, 450, 3_000,
                fake.clock, fake.events, fake.sleeper, new CancelToken(), null);
        assertEquals(ConditionWaiter.Reason.TIMEOUT, result.getReason());
        assertEquals(450, fake.now);
        CancelToken cancelled = new CancelToken();
        cancelled.cancel();
        try {
            ConditionWaiter.await(0, 3_000, 3_000, fake.clock, fake.events,
                    fake.sleeper, cancelled, null);
            throw new AssertionError("cancelled wait must not continue");
        } catch (CancelToken.CancelledException expected) {
            assertEquals(450, fake.now);
        }
    }

    @Test public void continuousRefreshStopsAtSettleBound() {
        Fake fake = new Fake();
        fake.refreshing = true;
        ConditionWaiter.Result result = ConditionWaiter.await(0, 3_000, 3_000,
                fake.clock, fake.events, fake.sleeper, new CancelToken(), null);
        assertEquals(ConditionWaiter.Reason.TIMEOUT, result.getReason());
        assertEquals(600, fake.now);
        assertTrue(result.isEventSeen());
    }

    @Test public void searchProbesAreBoundedAndReadyCanFinishEarly() {
        Fake fake = new Fake();
        int[] probes = {0};
        ConditionWaiter.Result ready = ConditionWaiter.await(0, 3_000, 3_000,
                fake.clock, fake.events, fake.sleeper, new CancelToken(), () -> {
                    probes[0]++;
                    return ConditionWaiter.ProbeResult.READY;
                });
        assertEquals(ConditionWaiter.Reason.READY, ready.getReason());
        assertEquals(1, ready.getProbes());
        assertEquals(250, fake.now);

        fake.now = 0;
        probes[0] = 0;
        ConditionWaiter.Result timeout = ConditionWaiter.await(0, 3_000, 3_000,
                fake.clock, fake.events, fake.sleeper, new CancelToken(), () -> {
                    probes[0]++;
                    return ConditionWaiter.ProbeResult.LOADING;
                });
        assertEquals(ConditionWaiter.Reason.TIMEOUT, timeout.getReason());
        assertEquals(2, timeout.getProbes());
        assertEquals(3_000, fake.now);
    }

    @Test public void permissionRevocationInterruptsWaitInsteadOfBecomingTimeout() {
        Fake fake = new Fake();
        boolean[] authorized = {true};
        ConditionWaiter.Sleeper sleeper = millis -> {
            fake.sleeper.sleep(millis);
            authorized[0] = false;
        };
        assertThrows(SecurityException.class, () -> ConditionWaiter.await(0, 3_000, 3_000,
                fake.clock, fake.events, sleeper, new CancelToken(), null, () -> {
                    if (!authorized[0]) throw new SecurityException("revoked");
                }));
        assertEquals(25, fake.now);
        assertEquals(1, fake.sleeps);
    }
}
