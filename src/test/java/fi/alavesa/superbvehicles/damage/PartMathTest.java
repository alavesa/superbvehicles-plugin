package fi.alavesa.superbvehicles.damage;

import fi.alavesa.superbvehicles.bbmodel.BoneRole;
import fi.alavesa.superbvehicles.pack.Mat;
import fi.alavesa.superbvehicles.physics.VoxelCollisionAndStepSolver.BoxBuffer;
import fi.alavesa.superbvehicles.physics.VoxelCollisionAndStepSolver.Surface;
import fi.alavesa.superbvehicles.render.Pose;
import org.joml.Vector3d;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** The pure geometry of bullet holes, hinges and the break-off sweep. */
class PartMathTest {
    static Pose pose() { Pose p = new Pose(); p.x = 100.3; p.y = 65.2; p.z = -40.7; p.yaw = 37; p.pitch = 5; p.roll = -3; p.modelYaw = 180; return p; }
    /** A door bone: pivot at (18, 10, -6) px, swung {@code angle} degrees about Y. */
    static double[][] door(double angle) {
        double[] o = {18, 10, -6};
        return Mat.mul(Mat.mul(Mat.translate(o[0], o[1], o[2]), Mat.rotZYX(new double[]{0, angle, 0})), Mat.translate(-o[0], -o[1], -o[2]));
    }

    @Test void decalLocalFrameRoundTrip() {
        Pose p = pose();
        double scale = 0.8;
        double[][] M = door(20);
        Vector3d world = new Vector3d(101.1, 66.0, -39.9);
        double[] local = PartMath.toLocal(M, PartMath.worldToModelPx(p, world, scale));
        Vector3d back = p.toWorld(Mat.apply(M, local), scale);
        assertEquals(0, back.distance(world), 1e-9, "world -> bone-local -> world is the identity");
        // the car drives on and the door swings: the hole stays at the same place ON THE DOOR (same distance from the hinge)
        double[] hinge = {18, 10, -6};
        double before = Math.hypot(Mat.apply(M, local)[0] - hinge[0], Mat.apply(M, local)[2] - hinge[2]);
        double[][] M2 = door(65);
        double after = Math.hypot(Mat.apply(M2, local)[0] - hinge[0], Mat.apply(M2, local)[2] - hinge[2]);
        assertEquals(before, after, 1e-9);
        Pose moved = pose(); moved.x += 12; moved.yaw += 90; moved.roll = 6;
        Vector3d w2 = moved.toWorld(Mat.apply(M2, local), scale);
        assertTrue(w2.distance(world) > 10, "the hole went with the car");
        double boneDist = Math.sqrt(Math.pow(local[0] - hinge[0], 2) + Math.pow(local[1] - hinge[1], 2) + Math.pow(local[2] - hinge[2], 2)) / 16 * scale;
        assertEquals(boneDist, w2.distance(moved.toWorld(hinge, scale)), 1e-9, "rigid motion: the hole keeps its distance from the hinge in the world");
    }

    @Test void decalNormalIsCarriedAsAUnitDirection() {
        Pose p = pose();
        double[][] M = door(20);
        Vector3d n = new Vector3d(0.3, 0.1, -0.9).normalize();
        double[] local = PartMath.toLocalDir(M, PartMath.worldDirToModel(p, n));
        assertEquals(1, Math.sqrt(local[0] * local[0] + local[1] * local[1] + local[2] * local[2]), 1e-9);
        Vector3d back = p.dirToWorld(PartMath.toModelDir(M, local));
        assertEquals(0, back.distance(n), 1e-9);
    }

    @Test void alignZPutsTheQuadOnTheSurface() {
        double[] n = {0.6, 0.0, 0.8};
        for (double spin : new double[]{0, 1.1, 3.0}) {
            double[][] R = PartMath.alignZ(n, spin);
            assertEquals(n[0], R[0][2], 1e-9); assertEquals(n[1], R[1][2], 1e-9); assertEquals(n[2], R[2][2], 1e-9);
            // orthonormal, right-handed
            double[][] RtR = Mat.mul3(Mat.transpose3(R), R);
            for (int i = 0; i < 3; i++) for (int j = 0; j < 3; j++) assertEquals(i == j ? 1 : 0, RtR[i][j], 1e-9);
            double det = R[0][0] * (R[1][1] * R[2][2] - R[1][2] * R[2][1]) - R[0][1] * (R[1][0] * R[2][2] - R[1][2] * R[2][0]) + R[0][2] * (R[1][0] * R[2][1] - R[1][1] * R[2][0]);
            assertEquals(1, det, 1e-9);
        }
        // a vertical normal (roof hit) has a fallback tangent
        double[][] R = PartMath.alignZ(new double[]{0, 1, 0}, 0.4);
        assertEquals(1, R[1][2], 1e-9);
        assertTrue(Double.isFinite(R[0][0]) && Math.abs(R[0][0]) + Math.abs(R[2][0]) > 0.5);
    }

    @Test void hingeSignSwingsDoorsOutwardAndLidsUp() {
        // right-hand door: hinge at x = 18, panel reaching back (+Z) from it
        double[] pivotR = {18, 10, -6}, centerR = {18.5, 12, 2};
        double sR = PartMath.hingeSign(BoneRole.DOOR, pivotR, centerR, 1);
        double[] edge = Mat.apply(Mat.mul(Mat.mul(Mat.translate(pivotR[0], pivotR[1], pivotR[2]), Mat.rotZYX(new double[]{0, sR * 65, 0})), Mat.translate(-pivotR[0], -pivotR[1], -pivotR[2])), new double[]{18.5, 12, 10});
        assertTrue(edge[0] > 18.5 + 5, "the right door's free edge moved to +X (outward): " + edge[0]);
        // left-hand door, panel reaching back as well: the opposite sign
        double[] pivotL = {-18, 10, -6}, centerL = {-18.5, 12, 2};
        double sL = PartMath.hingeSign(BoneRole.DOOR, pivotL, centerL, -1);
        assertEquals(-sR, sL, 1e-9);
        double[] edgeL = Mat.apply(Mat.mul(Mat.mul(Mat.translate(pivotL[0], pivotL[1], pivotL[2]), Mat.rotZYX(new double[]{0, sL * 65, 0})), Mat.translate(-pivotL[0], -pivotL[1], -pivotL[2])), new double[]{-18.5, 12, 10});
        assertTrue(edgeL[0] < -18.5 - 5, "the left door's free edge moved to -X: " + edgeL[0]);
        // a door hinged at its REAR edge (panel reaching forward) swings the other way about Y, still outward
        double sRear = PartMath.hingeSign(BoneRole.DOOR, new double[]{18, 10, 10}, new double[]{18.5, 12, 2}, 1);
        assertEquals(-sR, sRear, 1e-9);
        // hood hinged at the windshield, panel reaching forward (-Z): the free edge must rise
        double[] pivotH = {0, 20, -10}, centerH = {0, 20.5, -30};
        double sH = PartMath.hingeSign(BoneRole.HOOD, pivotH, centerH, 0);
        double[] nose = Mat.apply(Mat.mul(Mat.mul(Mat.translate(pivotH[0], pivotH[1], pivotH[2]), Mat.rotZYX(new double[]{sH * 45, 0, 0})), Mat.translate(-pivotH[0], -pivotH[1], -pivotH[2])), new double[]{0, 20.5, -50});
        assertTrue(nose[1] > 20.5 + 20, "the hood's nose went up: " + nose[1]);
        // trunk lid hinged at its front edge, panel reaching back (+Z): also up
        double sT = PartMath.hingeSign(BoneRole.TRUNK, new double[]{0, 20, 20}, new double[]{0, 20.5, 35}, 0);
        double[] tail = Mat.apply(Mat.mul(Mat.mul(Mat.translate(0, 20, 20), Mat.rotZYX(new double[]{sT * 45, 0, 0})), Mat.translate(0, -20, -20)), new double[]{0, 20.5, 50});
        assertTrue(tail[1] > 20.5 + 15, "the trunk lid's edge went up: " + tail[1]);
    }

    @Test void sweepPointsCoverTheProtrudingEdgeAndRotateAboutTheHinge() {
        double[] min = {17.4, 3, -6}, max = {18.6, 17, 8}, pivot = {18, 10, -6};   // a door: thin in X, 14 px tall, 14 px from hinge to edge
        List<double[]> pts = PartMath.sweepPoints(min, max, pivot, 1);
        assertEquals(9, pts.size());
        double farthest = 0;
        for (double[] p : pts) {
            assertTrue(p[0] >= min[0] - 1e-9 && p[0] <= max[0] + 1e-9 && p[1] >= min[1] - 1e-9 && p[1] <= max[1] + 1e-9 && p[2] >= min[2] - 1e-9 && p[2] <= max[2] + 1e-9, "inside the panel box");
            assertEquals(18, p[0], 1e-9, "on the panel's mid-plane");
            farthest = Math.max(farthest, p[2] - pivot[2]);
        }
        assertEquals(14, farthest, 1e-9, "the outer edge is sampled");
        assertEquals(14.0 / 16 * 0.8, PartMath.protrusion(min, max, pivot, 1, 0.8), 1e-9);
        List<double[]> open = PartMath.rotateAboutPivot(pts, pivot, 1, 90);
        for (int i = 0; i < pts.size(); i++) {
            double dz = pts.get(i)[2] - pivot[2];
            assertEquals(pivot[0] + dz, open.get(i)[0], 1e-9, "swung 90 degrees: the edge is as far to +X as it was back");
            assertEquals(pivot[2], open.get(i)[2], 1e-9);
            assertEquals(pts.get(i)[1], open.get(i)[1], 1e-9, "a Y hinge keeps the height");
        }
        // a hood (X hinge at its rear edge) samples along -Z
        List<double[]> hood = PartMath.sweepPoints(new double[]{-14, 20, -40}, new double[]{14, 21.5, -10}, new double[]{0, 20, -10}, 0);
        double nose = 0; for (double[] p : hood) nose = Math.min(nose, p[2]);
        assertEquals(-40, nose, 1e-9);
    }

    @Test void insideAnyBoxHasASkin() {
        BoxBuffer b = new BoxBuffer();
        b.add(0, 64, 0, 1, 65, 1, Surface.DEFAULT);
        assertTrue(PartMath.insideAnyBox(b, 0.5, 64.5, 0.5));
        assertFalse(PartMath.insideAnyBox(b, 0.5, 65.0, 0.5), "touching the top face is not inside");
        assertFalse(PartMath.insideAnyBox(b, 1.2, 64.5, 0.5));
    }
}
