package fi.alavesa.superbvehicles.damage;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** The door state machine: open, close, turn around in mid-swing, break off, repair. */
class HingedPartTest {
    @Test void opensAndClosesSmoothlyOverTheSwingTicks() {
        HingedPart d = new HingedPart(-65, 10);
        assertEquals(HingedPart.State.CLOSED, d.state());
        assertEquals(0, d.angle(), 1e-9);
        d.toggle();
        assertEquals(HingedPart.State.OPENING, d.state());
        double prev = 0, maxStep = 0;
        for (int i = 0; i < 10; i++) {
            d.tick();
            double a = d.progress();
            assertTrue(a >= prev - 1e-12, "monotone: " + prev + " -> " + a);
            maxStep = Math.max(maxStep, a - prev);
            prev = a;
        }
        assertEquals(HingedPart.State.OPEN, d.state());
        assertEquals(1, d.progress(), 1e-9);
        assertEquals(-65, d.angle(), 1e-9, "the angle carries the hinge sign");
        assertTrue(maxStep < 0.2, "eased, no 1/10 jumps at the ends: largest step " + maxStep);
        assertFalse(d.moving()); assertTrue(d.ajar());
        d.toggle();
        for (int i = 0; i < 10; i++) d.tick();
        assertEquals(HingedPart.State.CLOSED, d.state());
        assertEquals(0, d.angle(), 1e-9);
        assertFalse(d.ajar());
    }

    @Test void aToggleInMidSwingTurnsAroundWithoutAJump() {
        HingedPart d = new HingedPart(65, 10);
        d.toggle();
        for (int i = 0; i < 4; i++) d.tick();
        double at = d.progress();
        d.toggle();
        assertEquals(HingedPart.State.CLOSING, d.state());
        assertEquals(at, d.progress(), 1e-9, "no snap at the turn-around");
        d.tick();
        assertTrue(d.progress() < at);
        for (int i = 0; i < 10; i++) d.tick();
        assertEquals(HingedPart.State.CLOSED, d.state());
    }

    @Test void smoothstepEndsAreFlat() {
        assertEquals(0, HingedPart.smoothstep(0), 1e-12);
        assertEquals(1, HingedPart.smoothstep(1), 1e-12);
        assertEquals(0.5, HingedPart.smoothstep(0.5), 1e-12);
        assertEquals(0, HingedPart.smoothstep(-3), 1e-12);
        assertEquals(1, HingedPart.smoothstep(7), 1e-12);
        assertTrue(HingedPart.smoothstep(0.1) < 0.1 && HingedPart.smoothstep(0.9) > 0.9, "slow at both ends");
    }

    @Test void brokenOffIsAnOpenSlotUntilRepaired() {
        HingedPart d = new HingedPart(65, 10);
        d.toggle(); for (int i = 0; i < 10; i++) d.tick();
        d.breakOff();
        assertTrue(d.broken()); assertFalse(d.ajar()); assertFalse(d.moving());
        assertEquals(0, d.angle(), 1e-9, "nothing on the hinge to turn");
        d.toggle(); d.tick();
        assertEquals(HingedPart.State.BROKEN_OFF, d.state(), "clicks do nothing");
        d.repair();
        assertEquals(HingedPart.State.CLOSED, d.state());
        d.toggle(); assertEquals(HingedPart.State.OPENING, d.state());
    }
}
