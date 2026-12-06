package fi.alavesa.superbvehicles.damage;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** Punctures, steer pull, grip loss, engine damage and torque. Contacts: 0 FL, 1 FR, 2 RL, 3 RR. */
class TyreEngineStateTest {
    static final float[] RIGHT = {-0.8f, 0.8f, -0.8f, 0.8f}, FORWARD = {1.25f, 1.25f, -1.25f, -1.25f};

    @Test void hitsPunctureAfterTheConfiguredCount() {
        TyreEngineState t = new TyreEngineState(4, 2);
        assertFalse(t.hitWheel(1)); assertFalse(t.punctured(1));
        assertTrue(t.hitWheel(1), "second hit punctures");
        assertTrue(t.punctured(1));
        assertFalse(t.hitWheel(1), "an already flat tyre is not punctured again");
        assertEquals(1, t.puncturedCount());
        assertFalse(t.hitWheel(9), "no such wheel");
    }

    @Test void flatsPullTowardTheirSideFrontMoreThanRear() {
        TyreEngineState t = new TyreEngineState(4, 1);
        assertEquals(0, t.steerPull(RIGHT, FORWARD, 8), 1e-9);
        t.hitWheel(1);                                   // front right
        assertEquals(8, t.steerPull(RIGHT, FORWARD, 8), 1e-9, "a right flat pulls to +yaw (right)");
        t.hitWheel(2);                                   // rear left
        assertEquals(8 - 4, t.steerPull(RIGHT, FORWARD, 8), 1e-9, "a rear flat pulls at half strength");
        t.hitWheel(0);                                   // front left: the two fronts cancel
        assertEquals(-4, t.steerPull(RIGHT, FORWARD, 8), 1e-9);
    }

    @Test void gripFallsPerFlatWithAFloor() {
        TyreEngineState t = new TyreEngineState(4, 1);
        assertEquals(1, t.gripFactor(0.3), 1e-9);
        t.hitWheel(0); assertEquals(0.7, t.gripFactor(0.3), 1e-9);
        t.hitWheel(1); t.hitWheel(2); t.hitWheel(3);
        assertEquals(0.25, t.gripFactor(0.3), 1e-9, "never below a quarter");
    }

    @Test void engineDamageAccumulatesAndCutsTorque() {
        TyreEngineState t = new TyreEngineState(4, 1);
        assertEquals(1, t.torqueFactor(0.35), 1e-9);
        t.hitEngine(0.12); t.hitEngine(0.12);
        assertEquals(0.24, t.engine(), 1e-9);
        assertFalse(t.engineSmoking());
        t.hitEngine(0.12);
        assertTrue(t.engineSmoking()); assertFalse(t.engineHeavySmoke());
        assertEquals(1 - 0.36 * 0.65, t.torqueFactor(0.35), 1e-9);
        for (int i = 0; i < 20; i++) t.hitEngine(0.12);
        assertEquals(1, t.engine(), 1e-9, "capped");
        assertEquals(0.35, t.torqueFactor(0.35), 1e-9, "the configured minimum");
        assertTrue(t.engineHeavySmoke());
        t.repair();
        assertEquals(0, t.engine(), 1e-9); assertEquals(0, t.puncturedCount());
    }
}
