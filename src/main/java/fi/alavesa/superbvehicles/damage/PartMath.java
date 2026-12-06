package fi.alavesa.superbvehicles.damage;

import fi.alavesa.superbvehicles.bbmodel.BoneRole;
import fi.alavesa.superbvehicles.pack.Mat;
import fi.alavesa.superbvehicles.physics.VoxelCollisionAndStepSolver.BoxBuffer;
import fi.alavesa.superbvehicles.render.Pose;
import org.joml.Vector3d;

import java.util.ArrayList;
import java.util.List;

/**
 * The pure geometry of part damage (0.9.0), shared by the runtime and the unit tests:
 * <ul>
 *   <li><b>Decals in a part's local frame.</b> A bullet hole must ride its panel through every motion - the car
 *       driving off, the body tilting over a bump, a door swinging, a door flying off. So the hit is stored once in the
 *       frame of the bone that draws the panel: world -> model px ({@link #worldToModelPx}) -> bone-local px
 *       ({@link #toLocal}, the inverse of the bone's LIVE matrix at the moment of the hit). Every tick the renderer
 *       puts it back at {@code boneMatrix * local} with the same formula the parts use; the normal is carried the same
 *       way and the quad is lifted {@link #DECAL_LIFT} blocks along it so it never z-fights with the panel.</li>
 *   <li><b>Hinges.</b> Doors turn about their bone pivot on the vertical (Y) axis, hoods and trunk lids on the lateral
 *       (X) axis; the sign that swings the free edge OUTWARD / UP follows from where the panel's centre is relative to
 *       the pivot ({@link #hingeSign}).</li>
 *   <li><b>Break-off sweep.</b> The points of an open part that stick out of the body: three along the line from the
 *       hinge to the outer edge at three heights ({@link #sweepPoints}), in the bone frame; the caller carries them
 *       through the live bone matrix (which holds the door angle) into the world and tests them against block boxes
 *       ({@link #insideAnyBox}) and other hulls.</li>
 * </ul>
 */
public final class PartMath {
    /** Blocks the decal quad floats above the panel surface (0.003: invisible as an offset, enough against z-fighting). */
    public static final double DECAL_LIFT = 0.003;

    private PartMath() { }

    // ------------------------------------------------------------------ frames

    /** World point -> model px (the vehicle frame, before any bone). */
    public static double[] worldToModelPx(Pose pose, Vector3d world, double scale) {
        Vector3d l = pose.toLocal(world);
        double k = 16.0 / Math.max(1e-6, scale);
        return new double[]{l.x * k, l.y * k, l.z * k};
    }

    /** World direction -> model frame (unit). */
    public static double[] worldDirToModel(Pose pose, Vector3d dir) {
        Vector3d l = pose.rotation().transpose().transform(new Vector3d(dir));
        if (l.lengthSquared() < 1e-12) return new double[]{0, 0, 1};
        l.normalize();
        return new double[]{l.x, l.y, l.z};
    }

    /** Model px -> the frame of a bone whose live matrix (px, 4x4) is {@code boneWorld}. */
    public static double[] toLocal(double[][] boneWorld, double[] modelPx) { return Mat.apply(Mat.invertAffine(boneWorld), modelPx); }

    /** Model-frame direction -> bone frame (unit; scale in the matrix is divided out). */
    public static double[] toLocalDir(double[][] boneWorld, double[] dir) {
        double[] d = Mat.apply3(Mat.upper3(Mat.invertAffine(boneWorld)), dir);
        return unit(d, new double[]{0, 0, 1});
    }

    /** Bone-frame direction -> model frame (unit). */
    public static double[] toModelDir(double[][] boneWorld, double[] local) { return unit(Mat.apply3(Mat.upper3(boneWorld), local), new double[]{0, 0, 1}); }

    static double[] unit(double[] v, double[] fallback) {
        double n = Math.sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2]);
        return n < 1e-9 ? fallback : new double[]{v[0] / n, v[1] / n, v[2] / n};
    }

    // ------------------------------------------------------------------ decal orientation

    /**
     * Rotation whose third column is {@code n} (unit, world): the decal quad is modelled in the XY plane facing +Z, so
     * this lays it flat on the panel. {@code spin} (rad) turns it about the normal so holes do not all look alike.
     * Returns the 3x3 row-major matrix.
     */
    public static double[][] alignZ(double[] n, double spin) {
        double[] z = unit(n, new double[]{0, 0, 1});
        double[] up = Math.abs(z[1]) < 0.9 ? new double[]{0, 1, 0} : new double[]{1, 0, 0};
        double[] x = unit(cross(up, z), new double[]{1, 0, 0});
        double[] y = cross(z, x);
        double c = Math.cos(spin), s = Math.sin(spin);
        double[] xs = {x[0] * c + y[0] * s, x[1] * c + y[1] * s, x[2] * c + y[2] * s};
        double[] ys = {y[0] * c - x[0] * s, y[1] * c - x[1] * s, y[2] * c - x[2] * s};
        return new double[][]{{xs[0], ys[0], z[0]}, {xs[1], ys[1], z[1]}, {xs[2], ys[2], z[2]}};
    }

    static double[] cross(double[] a, double[] b) { return new double[]{a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0]}; }

    // ------------------------------------------------------------------ hinges

    /** Euler index of the hinge axis in the bone's rotation: doors Y (1), hood and trunk X (0). */
    public static int hingeAxis(BoneRole role) { return role == BoneRole.DOOR ? 1 : 0; }

    /**
     * The sign of the swing that moves the free edge away from the body. Blockbench bone rotation about Y by +a maps
     * (x, z) -> (x cos a + z sin a, -x sin a + z cos a): a door panel reaching dz from its hinge swings its edge to
     * x = dz sin a, so on the +X side of the car the sign is sign(dz), on the -X side -sign(dz). About X by +a,
     * (y, z) -> (y cos a - z sin a, ...): a lid reaching dz from its hinge rises when a has the sign of -dz.
     *
     * @param side +1 when the pivot is on the +X side of the hull centre, -1 on the -X side (doors only)
     */
    public static double hingeSign(BoneRole role, double[] pivot, double[] panelCenter, int side) {
        double dz = panelCenter[2] - pivot[2];
        if (role == BoneRole.DOOR) {
            if (Math.abs(dz) < 0.5) return side == 0 ? 1 : side;          // a door centred on its hinge: just swing outward
            return (side == 0 ? 1 : side) * Math.signum(dz);
        }
        if (Math.abs(dz) < 0.5) return -1;
        return -Math.signum(dz);
    }

    /**
     * Sample points of a hinged panel in its bone frame (px, unrotated): 3 along the line from the hinge toward the far
     * edge (35 %, 70 %, 100 %) at the bottom, middle and top along the hinge axis - the geometry that protrudes when
     * the part is open. Carry them through the live bone matrix to get the open door in the world.
     */
    public static List<double[]> sweepPoints(double[] min, double[] max, double[] pivot, int axis) {
        int p = axis == 0 ? 1 : 0, q = axis == 2 ? 1 : 2;   // the two in-plane axes
        double farP = Math.abs(max[p] - pivot[p]) > Math.abs(min[p] - pivot[p]) ? max[p] : min[p];
        double farQ = Math.abs(max[q] - pivot[q]) > Math.abs(min[q] - pivot[q]) ? max[q] : min[q];
        int s = Math.abs(farP - pivot[p]) >= Math.abs(farQ - pivot[q]) ? p : q, o = s == p ? q : p;   // span axis, thickness axis
        double far = s == p ? farP : farQ, mid = (min[o] + max[o]) / 2;
        List<double[]> out = new ArrayList<>(9);
        for (double u : new double[]{0.35, 0.7, 1.0}) for (double h : new double[]{min[axis], (min[axis] + max[axis]) / 2, max[axis]}) {
            double[] pt = new double[3];
            pt[axis] = h; pt[s] = pivot[s] + u * (far - pivot[s]); pt[o] = mid;
            out.add(pt);
        }
        return out;
    }

    /** Rotate points about a pivot by {@code angleDeg} on one Euler axis (Blockbench convention, as the bone delta does it). */
    public static List<double[]> rotateAboutPivot(List<double[]> points, double[] pivot, int axis, double angleDeg) {
        double[] deg = {0, 0, 0}; deg[axis] = angleDeg;
        double[][] R = Mat.rot3(deg);
        List<double[]> out = new ArrayList<>(points.size());
        for (double[] p : points) {
            double[] d = Mat.apply3(R, new double[]{p[0] - pivot[0], p[1] - pivot[1], p[2] - pivot[2]});
            out.add(new double[]{d[0] + pivot[0], d[1] + pivot[1], d[2] + pivot[2]});
        }
        return out;
    }

    /** How far (blocks) the farthest sweep point is from the hinge axis: the lever arm of a hit. */
    public static double protrusion(double[] min, double[] max, double[] pivot, int axis, double scale) {
        double best = 0;
        for (double[] p : sweepPoints(min, max, pivot, axis)) {
            double d = 0;
            for (int k = 0; k < 3; k++) if (k != axis) d += (p[k] - pivot[k]) * (p[k] - pivot[k]);
            best = Math.max(best, Math.sqrt(d));
        }
        return best / 16 * scale;
    }

    // ------------------------------------------------------------------ world tests

    /** Is the point inside one of the collision boxes (a tiny skin keeps a door brushing a floor from counting)? */
    public static boolean insideAnyBox(BoxBuffer b, double x, double y, double z) {
        final double skin = 0.01;
        for (int i = 0, n = b.size(); i < n; i++)
            if (x > b.minX(i) + skin && x < b.maxX(i) - skin && y > b.minY(i) + skin && y < b.maxY(i) - skin && z > b.minZ(i) + skin && z < b.maxZ(i) - skin) return true;
        return false;
    }
}
