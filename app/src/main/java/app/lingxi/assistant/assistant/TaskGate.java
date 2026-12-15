package app.lingxi.assistant.assistant;

/** Monotonic generation guard shared by every side-effecting tool. */
final class TaskGate {
    private long generation;
    private boolean active;

    synchronized long begin() {
        generation++;
        active = true;
        return generation;
    }

    synchronized boolean isActive(long expected) {
        return active && generation == expected;
    }

    synchronized void finish(long expected) {
        if (generation == expected) active = false;
    }

    synchronized long current() {
        return generation;
    }
}
