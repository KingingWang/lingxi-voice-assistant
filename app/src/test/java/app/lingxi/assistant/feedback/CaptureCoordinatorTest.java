package app.lingxi.assistant.feedback;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

public final class CaptureCoordinatorTest {
    private static class Host implements CaptureCoordinator.Host {
        final CaptureCoordinator coordinator;
        final List<String> events = new ArrayList<>();
        boolean confirm = true;

        Host(CaptureCoordinator coordinator) {
            this.coordinator = coordinator;
        }

        @Override public void requestHide(long captureId) {
            events.add("hide" + captureId);
            if (confirm) coordinator.confirmHidden(this, captureId);
        }

        @Override public void requestRestore(long captureId) {
            events.add("restore" + captureId);
        }
    }

    @Test public void captureOwnsOneIdAndBlocksNewFeedbackUntilReleased() {
        CaptureCoordinator coordinator = new CaptureCoordinator();
        Host host = new Host(coordinator);
        coordinator.setHost(host);
        CaptureCoordinator.Lease lease = coordinator.acquire(150L);
        assertTrue(coordinator.isActive(lease.captureId()));
        assertFalse(coordinator.canShow());
        lease.close();
        lease.close();
        assertTrue(coordinator.canShow());
        assertEquals(1, count(host.events, "restore"));
        coordinator.clearHost(host);
    }

    @Test public void unconfirmedHideFailsClosedAndLateConfirmationIsIgnored() {
        CaptureCoordinator coordinator = new CaptureCoordinator();
        Host host = new Host(coordinator);
        host.confirm = false;
        coordinator.setHost(host);
        assertThrows(CaptureCoordinator.IsolationException.class,
                () -> coordinator.acquire(10L));
        assertFalse(coordinator.isQuarantined());
        assertTrue(coordinator.canShow());
        coordinator.confirmHidden(host, 1L);
        assertTrue(coordinator.canShow());
        coordinator.clearHost(host);
    }

    @Test public void oldHostCannotDetachANewerHost() {
        CaptureCoordinator coordinator = new CaptureCoordinator();
        Host first = new Host(coordinator);
        Host second = new Host(coordinator);
        coordinator.setHost(first);
        coordinator.setHost(second);
        coordinator.clearHost(first);
        CaptureCoordinator.Lease lease = coordinator.acquire(150L);
        assertEquals(1, count(second.events, "hide"));
        lease.close();
        coordinator.clearHost(second);
    }

    @Test public void losingOrReplacingTheHostDoesNotConfirmAnOutstandingHide() {
        for (boolean replace : new boolean[]{false, true}) {
            CaptureCoordinator gate = new CaptureCoordinator();
            Host next = new Host(gate);
            Host first = new Host(gate) {
                @Override public void requestHide(long id) {
                    if (replace) gate.setHost(next);
                    else gate.clearHost(this);
                    gate.confirmHidden(this, id);
                }
            };
            gate.setHost(first);
            assertThrows(CaptureCoordinator.IsolationException.class, () -> gate.acquire(50));
            assertTrue(gate.canShow());
            gate.acquire(50).close();
        }
    }

    @Test public void failedWindowRemovalBlocksEvenAfterTheHostHasGone() {
        CaptureCoordinator gate = new CaptureCoordinator();
        Host host = new Host(gate) {
            @Override public void requestHide(long id) {
                gate.removalFailed();
                gate.confirmHidden(this, id);
            }
        };
        gate.setHost(host);
        assertThrows(CaptureCoordinator.IsolationException.class, () -> gate.acquire(50));
        gate.clearHost(host);
        assertThrows(CaptureCoordinator.IsolationException.class, () -> gate.acquire(50));
        gate.setHost(new Host(gate));
        assertTrue(gate.isQuarantined());
        assertFalse(gate.canShow());
        assertThrows(CaptureCoordinator.IsolationException.class, () -> gate.acquire(50));
        assertFalse(gate.isActive(1));
    }

    @Test public void throwingHostCannotStrandIsolationOrBreakRelease() {
        CaptureCoordinator gate = new CaptureCoordinator();
        gate.setHost(new Host(gate) {
            @Override public void requestHide(long id) { throw new IllegalStateException(); }
            @Override public void requestRestore(long id) { throw new IllegalStateException(); }
        });
        assertThrows(CaptureCoordinator.IsolationException.class, () -> gate.acquire(50));
        assertTrue(gate.canShow());
    }

    @Test public void nestedLeasesRestoreOnceAndDoNotLetAStaleHostConfirm() {
        CaptureCoordinator gate = new CaptureCoordinator();
        Host host = new Host(gate);
        gate.setHost(host);
        CaptureCoordinator.Lease first = gate.acquire(50);
        CaptureCoordinator.Lease second = gate.acquire(50);
        first.close();
        assertFalse(gate.canShow());
        second.close();
        assertEquals(1, count(host.events, "restore"));
    }

    private static int count(List<String> values, String prefix) {
        int count = 0;
        for (String value : values) {
            if (value.startsWith(prefix)) count++;
        }
        return count;
    }
}
