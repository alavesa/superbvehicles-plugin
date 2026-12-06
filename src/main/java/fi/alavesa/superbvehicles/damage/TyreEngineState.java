package fi.alavesa.superbvehicles.damage;

/**
 * Tyre and engine damage of one vehicle (0.9.0), pure bookkeeping the physics adapter reads every tick:
 * <ul>
 *   <li><b>Tyres</b> - one slot per contact point of the rigid body. {@code hitsToPuncture} bullets on a wheel
 *       puncture it: that corner rides lower (the adapter lowers the contact point), the car pulls toward the flat
 *       (a blown tyre drags on its side: {@link #steerPull}), grip drops, and the rim throws sparks while rolling.</li>
 *   <li><b>Engine</b> - 0..1, filled by hits on the hood / engine bay / front. Torque falls linearly to a configured
 *       minimum ({@link #torqueFactor}); above a quarter it smokes, above half it smokes hard.</li>
 * </ul>
 */
public final class TyreEngineState {
    public final int wheels;
    public final int hitsToPuncture;
    private final boolean[] punctured;
    private final int[] hits;
    private double engine;

    public TyreEngineState(int wheels, int hitsToPuncture) {
        this.wheels = Math.max(0, wheels);
        this.hitsToPuncture = Math.max(1, hitsToPuncture);
        punctured = new boolean[this.wheels];
        hits = new int[this.wheels];
    }

    /** A bullet struck wheel {@code i}; true when this hit punctured it (it was intact before). */
    public boolean hitWheel(int i) {
        if (i < 0 || i >= wheels || punctured[i]) return false;
        if (++hits[i] >= hitsToPuncture) { punctured[i] = true; return true; }
        return false;
    }

    public boolean punctured(int i) { return i >= 0 && i < wheels && punctured[i]; }
    public int puncturedCount() { int n = 0; for (boolean b : punctured) if (b) n++; return n; }
    public boolean anyPunctured() { return puncturedCount() > 0; }

    /**
     * Yaw pull in degrees/s toward the flat tyres: {@code perWheel} for each punctured wheel on the side its offset
     * ({@code right[i]}, blocks right of the centre line) names. Minecraft yaw grows clockwise seen from above, so a
     * flat on the right (+) pulls the heading to +yaw, which is to the right. Front wheels (forward > 0) pull fully,
     * rear wheels at half - a rear flat drags, a front flat steers.
     */
    public double steerPull(float[] right, float[] forward, double perWheel) {
        double sum = 0;
        for (int i = 0; i < wheels && i < right.length; i++) {
            if (!punctured[i]) continue;
            double side = right[i] > 0.05f ? 1 : right[i] < -0.05f ? -1 : 0;
            double weight = forward != null && i < forward.length && forward[i] < 0 ? 0.5 : 1.0;
            sum += side * perWheel * weight;
        }
        return sum;
    }

    /** Traction multiplier: each flat loses {@code lossPerWheel} of the grip, never below 25 %. */
    public double gripFactor(double lossPerWheel) { return Math.max(0.25, 1 - puncturedCount() * lossPerWheel); }

    /** Engine damage grows by {@code share} (0..1 of the whole). */
    public void hitEngine(double share) { engine = Math.min(1, Math.max(0, engine + Math.max(0, share))); }
    public double engine() { return engine; }
    /** Peak torque left: 1 undamaged, {@code minTorque} at full engine damage. */
    public double torqueFactor(double minTorque) { double m = Math.max(0, Math.min(1, minTorque)); return 1 - engine * (1 - m); }
    public boolean engineSmoking() { return engine > 0.25; }
    public boolean engineHeavySmoke() { return engine > 0.5; }

    public void repair() { java.util.Arrays.fill(punctured, false); java.util.Arrays.fill(hits, 0); engine = 0; }
}
