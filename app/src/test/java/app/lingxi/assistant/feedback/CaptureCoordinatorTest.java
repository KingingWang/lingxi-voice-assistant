package app.lingxi.assistant.feedback;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

public final class CaptureCoordinatorTest {
    private static final class Host implements CaptureCoordinator.Host {
        final CaptureCoordinator coordinator;
        final List<String> events = new ArrayList<>();
        boolean confirm = true;

        Host(CaptureCoordinator coordinator) {
            this.coordinator = coordinator;
        }

        @Override public void requestHide(long captureId) {
            events.add("hide" + captureId);
            if (confirm) coordinator.confirmHidden(captureId);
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
        assertTrue(coordinator.canShow());
        coordinator.confirmHidden(1L);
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

    private static int count(List<String> values, String prefix) {
        int count = 0;
        for (String value : values) {
            if (value.startsWith(prefix)) count++;
        }
        return count;
    }
}
