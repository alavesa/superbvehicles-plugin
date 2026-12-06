package fi.alavesa.superbvehicles.physics;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** The rigid body with a punctured tyre (0.9.0): the corner sags, the heading drifts toward the flat; and a slab under one side rolls the body. */
class TyreDamagePhysicsTest {
    static final double G = RigidBodyPhysicsTest.G;

    @Test void aFlatFrontLeftTyreSagsThatCornerNoseDownLeftSideDown() {
        TestVoxels w = new TestVoxels(G);
        VehicleRigidBodyPhysics r = RigidBodyPhysicsTest.car();
        r.input.driver = false;
        for (int i = 0; i < 80; i++) r.step(w);
        double yBefore = r.y;
        assertEquals(0, r.roll, 0.3); assertEquals(0, r.pitch, 0.3);
        r.wheelDrop[0] = 0.18f;                                   // FL
        for (int i = 0; i < 100; i++) { r.step(w); RigidBodyPhysicsTest.sane(r); }
        assertTrue(r.y < yBefore - 0.01, "the body sits lower: " + yBefore + " -> " + r.y);
        assertTrue(r.roll < -1.5, "left side down = negative roll: " + r.roll);
        assertTrue(r.pitch < -1.0, "nose down: " + r.pitch);
        assertTrue(r.roll > -8 && r.pitch > -6, "a lean, not a tip: " + r.roll + " / " + r.pitch);
        assertTrue(r.atRest(), "and it settles again");
    }

    @Test void steerPullDragsTheHeadingTowardTheFlat() {
        TestVoxels w = new TestVoxels(G);
        VehicleRigidBodyPhysics r = RigidBodyPhysicsTest.rolling(w, 10);
        float yaw0 = r.yaw;                                       // -90: facing +X
        r.steerPull = 8;                                          // a right-side flat
        for (int i = 0; i < 40; i++) RigidBodyPhysicsTest.drive(r, w, 1, 0.5f);
        assertTrue(r.yaw > yaw0 + 8, "yaw crept to the right (+): " + yaw0 + " -> " + r.yaw);
        assertTrue(r.z > 0.5, "and the car drifted to its right (facing +X, right is -Z... Minecraft yaw +90 = west = -X; from -90 (+X) toward 0 (+Z)): z " + r.z);
        VehicleRigidBodyPhysics l = RigidBodyPhysicsTest.rolling(w, 10);
        l.steerPull = -8;
        for (int i = 0; i < 40; i++) RigidBodyPhysicsTest.drive(l, w, 1, 0.5f);
        assertTrue(l.yaw < yaw0 - 8, "a left flat pulls the other way: " + l.yaw);
    }

    @Test void gripLossLengthensTheStoppingDistance() {
        double full = RigidBodyPhysicsTest.stopDistance(new TestVoxels(G));
        TestVoxels w = new TestVoxels(G);
        VehicleRigidBodyPhysics r = RigidBodyPhysicsTest.rolling(w, 15);
        r.gripFactor = 0.4f;
        double x0 = r.x;
        for (int i = 0; i < 20 * 60 && (i == 0 || r.speed > 0.01f); i++) RigidBodyPhysicsTest.drive(r, w, 1, -1);
        assertTrue(r.x - x0 > full * 1.5, "three flats: " + (r.x - x0) + " m vs " + full + " m");
    }

    /** Spec 2.2: a sub-block ledge under one side tilts the chassis (roll from the contact points), the body stays on it. */
    @Test void aSlabUnderTheLeftWheelsRollsTheBody() {
        // the car faces +X (yaw -90): Pose.rightFlat = (-cos yaw, 0, -sin yaw) = +Z, so the -Z half is its LEFT side
        TestVoxels w = new TestVoxels(G).box(-50, G, -50, 50, G + 0.5, 0.0);
        VehicleRigidBodyPhysics r = RigidBodyPhysicsTest.car();
        r.input.driver = false;
        for (int i = 0; i < 120; i++) { r.step(w); RigidBodyPhysicsTest.sane(r); }
        assertTrue(r.roll > 8, "left side up = right side down = positive roll: " + r.roll);
        assertEquals(Math.toDegrees(Math.atan2(0.5, 2 * r.p.halfTrack)), r.roll, 2.0, "the plane through the contact points");
        assertEquals(0, r.pitch, 1.0, "no pitch: both axles see the same step");
        assertEquals(4, r.wheelsOnGround);
        assertTrue(r.atRest());
    }
}
