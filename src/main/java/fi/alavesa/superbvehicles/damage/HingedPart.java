package fi.alavesa.superbvehicles.damage;

/**
 * One door, hood or trunk lid on its hinge (0.9.0): a four-state machine driven once per tick, no server types.
 * <pre>CLOSED -(toggle)-> OPENING -(swingTicks)-> OPEN -(toggle)-> CLOSING -(swingTicks)-> CLOSED</pre>
 * A toggle in mid-swing turns the swing around from where it is (no snap). The angle follows a smoothstep over the
 * swing - the one-axis equivalent of a slerp between the closed and the open orientation, so the part starts and
 * stops softly and the client's own interpolation has nothing to hide. {@link #breakOff()} puts the slot into
 * BROKEN_OFF: an open doorway with nothing on the hinge until {@link #repair()}.
 */
public final class HingedPart {
    public enum State { CLOSED, OPENING, OPEN, CLOSING, BROKEN_OFF }

    /** Signed swing angle in degrees (sign = outward, see {@link PartMath#hingeSign}). */
    public final double openAngle;
    public final int swingTicks;
    private State state = State.CLOSED;
    private int tick;

    public HingedPart(double openAngle, int swingTicks) { this.openAngle = openAngle; this.swingTicks = Math.max(1, swingTicks); }

    public State state() { return state; }
    public boolean broken() { return state == State.BROKEN_OFF; }
    public boolean closed() { return state == State.CLOSED; }
    public boolean moving() { return state == State.OPENING || state == State.CLOSING; }
    /** Not shut: open, or more than a crack into a swing. Broken-off parts are not ajar - there is nothing to sweep. */
    public boolean ajar() { return !broken() && progress() > 0.05; }

    /** Right-click: open, close, or turn the swing around. Nothing happens to a broken-off part. */
    public void toggle() {
        switch (state) {
            case CLOSED -> { state = State.OPENING; tick = 0; }
            case OPEN -> { state = State.CLOSING; tick = 0; }
            case OPENING -> { state = State.CLOSING; tick = swingTicks - tick; }
            case CLOSING -> { state = State.OPENING; tick = swingTicks - tick; }
            case BROKEN_OFF -> { }
        }
    }

    public void tick() {
        if (state == State.OPENING && ++tick >= swingTicks) { state = State.OPEN; tick = 0; }
        else if (state == State.CLOSING && ++tick >= swingTicks) { state = State.CLOSED; tick = 0; }
    }

    /** 0 = shut, 1 = fully open. */
    public double progress() {
        return switch (state) {
            case CLOSED, BROKEN_OFF -> 0;
            case OPEN -> 1;
            case OPENING -> smoothstep((double) tick / swingTicks);
            case CLOSING -> 1 - smoothstep((double) tick / swingTicks);
        };
    }

    /** The hinge angle now, degrees, signed like {@link #openAngle}. */
    public double angle() { return openAngle * progress(); }

    public void breakOff() { state = State.BROKEN_OFF; tick = 0; }
    public void repair() { state = State.CLOSED; tick = 0; }

    public static double smoothstep(double u) { u = u < 0 ? 0 : u > 1 ? 1 : u; return u * u * (3 - 2 * u); }
}
