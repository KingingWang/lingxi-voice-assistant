package app.lingxi.assistant.screen;

import app.lingxi.assistant.llm.CancelToken;

/** Bounded event wait. It never captures a frame, chooses an action or declares success. */
public final class ConditionWaiter {
    public enum ProbeResult { READY, LOADING, ERROR, UNKNOWN, BLOCKED }
    public enum Reason { QUIET, READY, ERROR, BLOCKED, TIMEOUT }

    public interface Clock { long now(); }
    public interface Events { long sequence(); }
    public interface Sleeper { void sleep(long millis) throws InterruptedException; }
    public interface Probe { ProbeResult probe(); }

    public static final class Result {
        private final Reason reason;
        private final int probes;
        private final boolean eventSeen;

        Result(Reason reason, int probes, boolean eventSeen) {
            this.reason = reason;
            this.probes = probes;
            this.eventSeen = eventSeen;
        }

        public Reason getReason() { return reason; }
        public int getProbes() { return probes; }
        public boolean isEventSeen() { return eventSeen; }
    }

    private static final long POLL_MS = 25L;
    private static final long QUIET_MS = 250L;
    private static final long MAX_SETTLE_MS = 600L;
    private static final int MAX_PROBES = 2;

    private ConditionWaiter() { }

    public static Result await(long beforeSequence, long maxMs, long remainingMs,
                               Clock clock, Events events, Sleeper sleeper,
                               CancelToken token, Probe probe) {
        return await(beforeSequence, maxMs, remainingMs, clock, events, sleeper,
                token, probe, null);
    }

    /** A checkpoint can revoke permission without conflating revocation with a wait timeout. */
    public static Result await(long beforeSequence, long maxMs, long remainingMs,
                               Clock clock, Events events, Sleeper sleeper,
                               CancelToken token, Probe probe, Runnable checkpoint) {
        long limit = Math.max(0L, Math.min(maxMs, Math.max(0L, remainingMs)));
        long started = clock.now();
        long deadline = started + limit;
        long observed = beforeSequence;
        long quietDeadline = Long.MAX_VALUE;
        long nextProbe = started + QUIET_MS;
        int probes = 0;
        boolean seen = events.sequence() != beforeSequence;
        if (seen) {
            observed = events.sequence();
            deadline = Math.min(deadline, started + MAX_SETTLE_MS);
            quietDeadline = Math.min(deadline, started + QUIET_MS);
        }
        while (clock.now() < deadline) {
            if (token != null) token.check();
            if (checkpoint != null) checkpoint.run();
            long sequence = events.sequence();
            if (sequence != observed) {
                if (!seen) deadline = Math.min(deadline, clock.now() + MAX_SETTLE_MS);
                seen = true;
                observed = sequence;
                quietDeadline = Math.min(deadline, clock.now() + QUIET_MS);
            }
            if (clock.now() >= quietDeadline) {
                return new Result(Reason.QUIET, probes, true);
            }
            if (seen && clock.now() >= started + MAX_SETTLE_MS) {
                // Continuous refresh must not hold the task for the full search timeout.
                return new Result(Reason.TIMEOUT, probes, true);
            }
            if (probe != null && probes < MAX_PROBES && clock.now() >= nextProbe
                    && deadline - clock.now() >= POLL_MS) {
                ProbeResult value = probe.probe();
                probes++;
                nextProbe = clock.now() + QUIET_MS;
                if (value == ProbeResult.READY || value == ProbeResult.ERROR
                        || value == ProbeResult.BLOCKED) {
                    return new Result(value == ProbeResult.READY ? Reason.READY
                            : value == ProbeResult.ERROR ? Reason.ERROR : Reason.BLOCKED,
                            probes, seen);
                }
            }
            long pause = Math.min(POLL_MS, Math.max(0L, deadline - clock.now()));
            if (pause == 0L) break;
            try {
                sleeper.sleep(pause);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new CancelToken.CancelledException();
            }
        }
        if (token != null) token.check();
        if (checkpoint != null) checkpoint.run();
        return new Result(Reason.TIMEOUT, probes, seen);
    }
}
