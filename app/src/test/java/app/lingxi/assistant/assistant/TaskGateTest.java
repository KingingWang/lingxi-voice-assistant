package app.lingxi.assistant.assistant;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class TaskGateTest {
    @Test public void newWakeImmediatelyInvalidatesOldTask() {
        TaskGate gate = new TaskGate();
        long first = gate.begin();
        assertTrue(gate.isActive(first));
        long second = gate.begin();
        assertFalse(gate.isActive(first));
        assertTrue(gate.isActive(second));
    }

    @Test public void oldFinishCannotFinishNewTask() {
        TaskGate gate = new TaskGate();
        long first = gate.begin();
        long second = gate.begin();
        gate.finish(first);
        assertTrue(gate.isActive(second));
    }

    @Test public void finishRejectsLateSideEffects() {
        TaskGate gate = new TaskGate();
        long generation = gate.begin();
        gate.finish(generation);
        assertFalse(gate.isActive(generation));
    }
}
