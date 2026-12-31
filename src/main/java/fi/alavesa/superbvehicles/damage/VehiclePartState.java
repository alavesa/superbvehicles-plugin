package fi.alavesa.superbvehicles.damage;

import fi.alavesa.superbvehicles.bbmodel.BbModel;
import fi.alavesa.superbvehicles.bbmodel.BoneRole;
import fi.alavesa.superbvehicles.bbmodel.Rig;
import fi.alavesa.superbvehicles.core.Keys;
import fi.alavesa.superbvehicles.core.Messages;
import fi.alavesa.superbvehicles.core.Vehicle;
import fi.alavesa.superbvehicles.pack.Mat;
import fi.alavesa.superbvehicles.pack.PackBuilder;
import fi.alavesa.superbvehicles.physics.Obb;
import fi.alavesa.superbvehicles.physics.Units;
import fi.alavesa.superbvehicles.physics.VehicleRigidBodyPhysics;
import fi.alavesa.superbvehicles.physics.VoxelCollisionAndStepSolver.BoxBuffer;
import fi.alavesa.superbvehicles.physics.VoxelCollisionAndStepSolver.VoxelSource;
import fi.alavesa.superbvehicles.physics.WheeledPhysics;
import fi.alavesa.superbvehicles.render.Pose;
import fi.alavesa.superbvehicles.render.VehicleRenderer;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Particle;
import org.bukkit.SoundCategory;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Interaction;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.util.RayTraceResult;
import org.bukkit.util.Transformation;
import org.bukkit.util.Vector;
import org.joml.Matrix3d;
import org.joml.Quaternionf;
import org.joml.Vector3d;
import org.joml.Vector3f;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;

/**
 * Everything that can happen to the PARTS of one vehicle (0.9.0), beside the hull health in {@link DamageModel}:
 * <ul>
 *   <li><b>Hinged parts</b> - every {@code door_*}, {@code hood} and {@code trunk} bone gets a {@link HingedPart} and
 *       an {@link Interaction} click box that is kept on the part each tick; right-clicking it swings the part about
 *       its bone pivot ({@code doors.open-angle} outward / up over {@code doors.swing-ticks}). Open above
 *       {@code doors.break-off.min-speed}, the part's protruding geometry is swept against the blocks and the other
 *       vehicles every tick; on contact it tears off into a {@link Debris} that tumbles under gravity, bounces and
 *       then vanishes or drops as a salvage item. The slot is BROKEN_OFF until a repair.</li>
 *   <li><b>Windows</b> - {@code windshield}, {@code window_*}, {@code rear_window} bones with their own health:
 *       the first bullet swaps the part to its cracked model, at zero it shatters (hidden, glass particles, glass
 *       sound) and its box no longer catches bullets, so the ray goes on into the cabin.</li>
 *   <li><b>Tyres and engine</b> - {@link TyreEngineState}, pushed into the rigid body every tick (ride drop, steer
 *       pull, grip) and shown as rim sparks and hood smoke.</li>
 *   <li><b>Decals</b> - bullet holes stored in the struck bone's frame and re-placed every tick at
 *       {@code boneMatrix * local}, so they ride the car, tilt with it, swing with a door and fly off with it. One
 *       pool per vehicle ({@code damage.decals.max-per-vehicle}); the oldest display is reused.</li>
 * </ul>
 * Why the hit is re-cast against our own boxes: Firearms stops its ray at the first entity, which for a vehicle is
 * the hull {@link Interaction} - an axis-aligned box as wide as the hull is long - so the event point is on that box,
 * not on the car. The bridge hands us the point and the direction; the ray is cast again from well before the point
 * against every panel's oriented box ({@link Rig.Panel}, carried through the live bone matrices), and the nearest
 * face is where the bullet really struck.
 */
public final class VehiclePartState {
    public static final String TAG_DOOR = "sbv_door", TAG_DECAL = "sbv_decal", TAG_DEBRIS = "sbv_debris";

    /** A door, hood or trunk lid of this vehicle. */
    public static final class Hinge {
        public BbModel.Bone bone; public Rig.Panel panel; public BoneRole role;
        public HingedPart part; public Interaction click;
        public int axis; public double sign;
        List<double[]> sweep;
        public String name() { return bone.name; }
    }

    /** A pane of glass with its own health: 0 intact, 1 cracked, 2 shattered. */
    public static final class Window {
        public BbModel.Bone bone; public Rig.Panel panel; public double health; public int stage;
    }

    /** One bullet hole: where it is in the frame of the bone that draws the panel it struck. */
    public static final class Decal {
        ItemDisplay display; BbModel.Bone owner; double[] local, normal; double spin; Debris debris;
    }

    /** A hinged part that tore off: free item displays tumbling under gravity, carrying the decals that were on it. */
    public static final class Debris {
        Hinge hinge; final List<ItemDisplay> displays = new ArrayList<>(); final List<Rig.Part> parts = new ArrayList<>();
        double[] center;                     // bone-frame px the displays are placed around
        final Vector3d pos = new Vector3d(), vel = new Vector3d();
        final Quaternionf rot = new Quaternionf(); final Vector3f angVel = new Vector3f();
        int age, bounces, restTicks; boolean resting;
        final List<Decal> decals = new ArrayList<>();
    }

    /** What one bullet did, for the bridge's debug line. */
    public record BulletResult(String panel, String effect, double vehicleDamage) { }

    private final Vehicle v;
    private Rig rig;
    private final Map<String, Hinge> hinges = new LinkedHashMap<>();
    private final Map<String, Window> windows = new LinkedHashMap<>();
    private final Map<String, Integer> wheelContact = new HashMap<>();   // wheel bone uuid -> rigid-body contact index
    public TyreEngineState tyres = new TyreEngineState(0, 1);
    private final ArrayDeque<Decal> decals = new ArrayDeque<>();
    private final List<Debris> debris = new ArrayList<>();
    private final Random random = new Random();
    private final BoxBuffer boxes = new BoxBuffer();
    private final Location scratch = new Location(null, 0, 0, 0);
    private boolean passengers = true;
    private int sparkTick;

    /** Must NOT read v.plugin here: Vehicle builds this object in a field initializer, before its constructor has assigned the plugin (0.9.0 NPE on every spawn). */
    public VehiclePartState(Vehicle v) { this.v = v; }

    public Map<String, Hinge> hinges() { return hinges; }
    public Map<String, Window> windows() { return windows; }
    public int decalCount() { return decals.size(); }
    public int debrisCount() { return debris.size(); }

    // ------------------------------------------------------------------ rig

    /** The rig changed (first bind or a pack rebuild): find the hinged parts, windows and wheels again; states survive by bone name. */
    public void rigBound(Rig rig) {
        this.rig = rig;
        Map<String, HingedPart> oldHinges = new HashMap<>(); for (Hinge h : hinges.values()) oldHinges.put(h.bone.name.toLowerCase(Locale.ROOT), h.part);
        Map<String, Window> oldWindows = new HashMap<>(); for (Window w : windows.values()) oldWindows.put(w.bone.name.toLowerCase(Locale.ROOT), w);
        for (Hinge h : hinges.values()) if (h.click != null) { h.click.remove(); h.click = null; }
        hinges.clear(); windows.clear(); wheelContact.clear();
        clearDecals(); clearDebris(false);
        if (rig == null) return;
        double openDoor = v.plugin.cfg("doors.open-angle", 65), openLid = v.plugin.cfg("doors.lid-angle", 45);
        int swing = (int) v.plugin.cfg("doors.swing-ticks", 10);
        double[] hullCenter = v.hitboxCenterPx;
        for (Rig.Panel pn : rig.panels) {
            if (pn.bone == null) continue;
            BoneRole role = v.type.boneRoles.getOrDefault(pn.bone.name.toLowerCase(Locale.ROOT), BoneRole.of(pn.bone.name));
            if (role.hinged() && v.plugin.flag("doors.enabled", true)) {
                Hinge h = new Hinge();
                h.bone = pn.bone; h.panel = pn; h.role = role;
                h.axis = PartMath.hingeAxis(role);
                int side = pn.bone.origin[0] > hullCenter[0] + 0.5 ? 1 : pn.bone.origin[0] < hullCenter[0] - 0.5 ? -1 : BoneRole.side(pn.bone.name);
                h.sign = PartMath.hingeSign(role, pn.bone.origin, pn.center(), side);
                h.part = oldHinges.getOrDefault(pn.bone.name.toLowerCase(Locale.ROOT), new HingedPart(role == BoneRole.DOOR ? openDoor : openLid, swing));
                h.sweep = PartMath.sweepPoints(pn.min, pn.max, pn.bone.origin, h.axis);
                hinges.put(pn.bone.uuid, h);
            } else if (role == BoneRole.WINDOW) {
                Window w = oldWindows.get(pn.bone.name.toLowerCase(Locale.ROOT));
                if (w == null) { w = new Window(); w.health = v.plugin.cfg("damage.windows.health", 12); }
                w.bone = pn.bone; w.panel = pn;
                windows.put(pn.bone.uuid, w);
            }
        }
        // wheels -> rigid-body contact points (the nearest one in the chassis frame, like WheeledPhysics.rigGeometry turns the model)
        VehicleRigidBodyPhysics rigid = rigid();
        int contacts = rigid != null ? rigid.contactCount() : Math.max(4, v.wheelLocators.size());
        TyreEngineState old = tyres;
        tyres = new TyreEngineState(contacts, (int) v.plugin.cfg("damage.tyres.hits-to-puncture", 1));
        for (int i = 0; i < Math.min(old.wheels, contacts); i++) if (old.punctured(i)) tyres.hitWheel(i);
        tyres.hitEngine(old.engine());
        if (rigid != null) {
            double a = Math.toRadians(180 - v.type.modelYaw), ca = Math.cos(a), sa = Math.sin(a), k = v.type.scale / 16.0;
            for (BbModel.Bone b : rig.model.bones.values()) {
                if (BoneRole.of(b.name) != BoneRole.WHEEL) continue;
                double right = (b.origin[0] * ca + b.origin[2] * sa) * k, fwd = -(-b.origin[0] * sa + b.origin[2] * ca) * k;
                int best = -1; double bestD = Double.MAX_VALUE;
                for (int i = 0; i < contacts; i++) { double d = Math.hypot(rigid.contactRight(i) - right, rigid.contactForward(i) - fwd); if (d < bestD) { bestD = d; best = i; } }
                if (best >= 0) wheelContact.put(b.uuid, best);
            }
        }
        if (v.spawned()) spawnEntities();
    }

    private VehicleRigidBodyPhysics rigid() { return v.physics() instanceof WheeledPhysics wp ? wp.rigid() : null; }

    // ------------------------------------------------------------------ entities

    public void spawnEntities() {
        passengers = !v.plugin.getConfig().getString("render.mode", "passengers").equalsIgnoreCase("teleport");
        for (Hinge h : hinges.values()) {
            if (h.click != null && h.click.isValid()) continue;
            if (h.part.broken()) continue;
            Location at = v.location();
            h.click = at.getWorld().spawn(at, Interaction.class, c -> {
                c.setResponsive(true); c.setPersistent(false);
                c.addScoreboardTag(Keys.TAG_ENTITY); c.addScoreboardTag(TAG_DOOR);
                c.getPersistentDataContainer().set(v.plugin.keys().vehicleId, PersistentDataType.STRING, v.id.toString());
            });
        }
        v.plugin.network().membershipChanged();
    }

    public void despawnEntities() {
        for (Hinge h : hinges.values()) if (h.click != null) { h.click.remove(); h.click = null; }
        clearDecals();
        clearDebris(false);
    }

    /** Every entity of this state (door boxes, decals, debris) - part of {@link Vehicle#entities()}. */
    public List<Entity> entities() {
        List<Entity> out = new ArrayList<>();
        for (Hinge h : hinges.values()) if (h.click != null) out.add(h.click);
        for (Decal d : decals) if (d.display != null) out.add(d.display);
        for (Debris d : debris) out.addAll(d.displays);
        return out;
    }

    /** Doors moving or debris in the air: the vehicle must stay awake to show it. */
    public boolean busy() {
        for (Hinge h : hinges.values()) if (h.part.moving()) return true;
        return !debris.isEmpty();
    }

    // ------------------------------------------------------------------ doors

    /** Right-click on one of our entities: a door box toggles its part. Returns false when the entity is not a door. */
    public boolean onClick(Player p, Entity clicked) {
        for (Hinge h : hinges.values()) {
            if (h.click != clicked) continue;
            if (h.part.broken()) return true;
            boolean opening = h.part.state() == HingedPart.State.CLOSED || h.part.state() == HingedPart.State.CLOSING;
            h.part.toggle();
            v.plugin.network().wake(v);
            String key = h.role == BoneRole.DOOR ? (opening ? "door-open" : "door-close") : (opening ? "lid-open" : "lid-close");
            v.playSound(v.type.sound(key, h.role == BoneRole.DOOR ? (opening ? "minecraft:block.iron_door.open" : "minecraft:block.iron_door.close") : (opening ? "minecraft:block.iron_trapdoor.open" : "minecraft:block.iron_trapdoor.close")), 0.8f, h.role == BoneRole.DOOR ? 1.1f : 0.9f);
            return true;
        }
        return false;
    }

    /**
     * Bone deltas of this tick, after the clips and the procedural motion: the hinge angles, broken-off and shattered
     * parts hidden, and the hood knocked crooked by engine damage.
     */
    public void applyDeltas(Map<String, Rig.BoneDelta> deltas) {
        double dent = tyres.engine() > 0.3 ? v.plugin.cfg("damage.engine.hood-dent-degrees", 5) * (tyres.engine() - 0.3) / 0.7 : 0;
        for (Hinge h : hinges.values()) {
            Rig.BoneDelta d = deltas.computeIfAbsent(h.bone.uuid, k -> new Rig.BoneDelta());
            if (h.part.broken()) { d.hidden = true; continue; }
            double angle = h.sign * h.part.angle();
            if (h.role == BoneRole.HOOD && dent > 0) angle += h.sign * dent;   // the lid sits crooked on a damaged engine
            d.rot[h.axis] += angle;
        }
        for (Window w : windows.values()) if (w.stage >= 2) deltas.computeIfAbsent(w.bone.uuid, k -> new Rig.BoneDelta()).hidden = true;
    }

    // ------------------------------------------------------------------ tick

    /** After the renderer placed the parts: hinges, door boxes, break-off sweep, debris, decals, tyre and engine effects. */
    public void tick() {
        if (rig == null) return;
        Map<String, double[][]> cache = new HashMap<>();
        for (Hinge h : hinges.values()) h.part.tick();
        syncDoorBoxes(cache);
        if (v.plugin.flag("doors.break-off.enabled", true)) sweepOpenParts(cache);
        tickDebris();
        updateDecals(cache);
        tyreAndEngineEffects(cache);
    }

    private void syncDoorBoxes(Map<String, double[][]> cache) {
        for (Hinge h : hinges.values()) {
            if (h.click == null || !h.click.isValid()) continue;
            if (h.part.broken()) { h.click.remove(); h.click = null; v.plugin.network().membershipChanged(); continue; }
            double[][] M = rig.world(h.bone, v.deltas, cache);
            double[] c = Mat.apply(M, h.panel.center()), half = h.panel.half();
            Vector3d w = v.pose.toWorld(c, v.type.scale);
            w.y += v.phys.visualYOffset;
            float width = (float) Pose.clamp(Math.max(half[0], half[2]) * 2 / 16 * v.type.scale, 0.25, 3), height = (float) Pose.clamp(half[1] * 2 / 16 * v.type.scale, 0.25, 3);
            if (Math.abs(h.click.getInteractionWidth() - width) > 1e-3) h.click.setInteractionWidth(width);
            if (Math.abs(h.click.getInteractionHeight() - height) > 1e-3) h.click.setInteractionHeight(height);
            scratch.setWorld(v.world); scratch.set(w.x, w.y - height / 2.0, w.z);
            if (h.click.getLocation().distanceSquared(scratch) > 1e-6 || h.click.getWorld() != v.world) h.click.teleport(scratch);
        }
    }

    /**
     * An open door, hood or trunk on a vehicle moving faster than doors.break-off.min-speed: its sample points
     * ({@link PartMath#sweepPoints}), carried through the live bone matrix (the swing is in there), against the
     * collision boxes of the blocks around them and the hulls of other vehicles. One touch tears it off.
     */
    private void sweepOpenParts(Map<String, double[][]> cache) {
        double speed = v.phys.horizontalSpeed();
        if (speed < v.plugin.cfg("doors.break-off.min-speed", 8.0)) return;
        VoxelSource src = v.plugin.vehicles().voxels(v.world);
        for (Hinge h : new ArrayList<>(hinges.values())) {
            if (!h.part.ajar()) continue;
            double[][] M = rig.world(h.bone, v.deltas, cache);
            List<Vector3d> pts = new ArrayList<>(h.sweep.size());
            double minX = 1e18, minY = 1e18, minZ = 1e18, maxX = -1e18, maxY = -1e18, maxZ = -1e18;
            for (double[] p : h.sweep) {
                Vector3d w = v.pose.toWorld(Mat.apply(M, p), v.type.scale);
                pts.add(w);
                minX = Math.min(minX, w.x); minY = Math.min(minY, w.y); minZ = Math.min(minZ, w.z); maxX = Math.max(maxX, w.x); maxY = Math.max(maxY, w.y); maxZ = Math.max(maxZ, w.z);
            }
            boxes.clear();
            src.collect(floor(minX - 0.1), floor(minY - 0.1), floor(minZ - 0.1), floor(maxX + 0.1), floor(maxY + 0.1), floor(maxZ + 0.1), boxes);
            Vector3d hit = null;
            for (Vector3d w : pts) if (PartMath.insideAnyBox(boxes, w.x, w.y, w.z)) { hit = w; break; }
            if (hit == null) {
                List<Vehicle> near = v.plugin.vehicles().nearby(v.location(), v.reach() + 8);
                outer:
                for (Vehicle o : near) {
                    if (o == v || !o.spawned()) continue;
                    Obb oh = o.hull();
                    for (Vector3d w : pts) if (oh.contains(w)) { hit = w; break outer; }
                }
            }
            if (hit != null) breakOff(h, hit, M);
        }
    }

    private static int floor(double d) { int i = (int) d; return d < i ? i - 1 : i; }

    /** The part tears off at {@code at}: debris with the vehicle's motion plus a kick, noise, sparks, an open slot. */
    public void breakOff(Hinge h, Vector3d at, double[][] boneWorld) {
        if (h.part.broken()) return;
        h.part.breakOff();
        if (h.click != null) { h.click.remove(); h.click = null; }
        Debris d = new Debris();
        d.hinge = h;
        d.center = h.panel.center();
        Vector3d c = v.pose.toWorld(Mat.apply(boneWorld, d.center), v.type.scale);
        d.pos.set(c);
        // orientation: the bone's live rotation in the world; velocity: the car's, plus outward and up, plus a tumble
        Matrix3d R = v.pose.rotation();
        double[][] m3 = Mat.upper3(boneWorld); double[] sc = Mat.columnScale(m3);
        double[][] rot = new double[3][3];
        for (int r = 0; r < 3; r++) for (int cc = 0; cc < 3; cc++) rot[r][cc] = m3[r][cc] / sc[cc];
        double[][] Rv = {{R.m00, R.m10, R.m20}, {R.m01, R.m11, R.m21}, {R.m02, R.m12, R.m22}};
        float[] q = Mat.quaternion(Mat.mul3(Rv, rot));
        d.rot.set(q[0], q[1], q[2], q[3]);
        Vector3d out = new Vector3d(c).sub(v.pose.toWorld(h.bone.origin, v.type.scale)); out.y = 0;
        if (out.lengthSquared() < 1e-6) out.set(v.pose.rightFlat()); else out.normalize();
        d.vel.set(v.phys.vel).mul(0.55).add(out.mul(3.0)).add(0, 2.5 + random.nextDouble(), 0);
        d.angVel.set((float) ((random.nextDouble() - 0.5) * 6), (float) ((random.nextDouble() - 0.5) * 12), (float) ((random.nextDouble() - 0.5) * 6));
        for (Rig.Part part : rig.parts) {
            if (part.owner != h.bone) continue;
            d.parts.add(part);
            Location at0 = new Location(v.world, c.x, c.y, c.z);
            ItemDisplay disp = v.world.spawn(at0, ItemDisplay.class, e -> {
                e.setPersistent(false); e.setBillboard(Display.Billboard.FIXED); e.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.FIXED);
                e.setInterpolationDuration(1); e.setInterpolationDelay(0); e.setTeleportDuration(1);
                e.setViewRange((float) v.plugin.cfg("render.view-range", 2.0));
                e.addScoreboardTag(Keys.TAG_ENTITY); e.addScoreboardTag(TAG_DEBRIS);
                e.getPersistentDataContainer().set(v.plugin.keys().vehicleId, PersistentDataType.STRING, v.id.toString());
                e.setItemStack(item(part.itemModel.getOrDefault(v.skin, part.itemModel.get("default"))));
            });
            d.displays.add(disp);
        }
        // the holes in the door go with it
        for (Iterator<Decal> it = decals.iterator(); it.hasNext(); ) {
            Decal dc = it.next();
            if (dc.owner != h.bone) continue;
            it.remove();
            dc.debris = d;
            if (dc.display != null && dc.display.isValid()) { if (dc.display.getVehicle() != null) dc.display.leaveVehicle(); dc.display.setTeleportDuration(1); }
            d.decals.add(dc);
        }
        debris.add(d);
        placeDebris(d);
        Location l = new Location(v.world, at.x, at.y, at.z);
        v.world.playSound(l, v.type.sound("part-break", "minecraft:block.anvil.land"), SoundCategory.NEUTRAL, 1.2f, 0.75f);
        v.world.playSound(l, "minecraft:entity.item.break", SoundCategory.NEUTRAL, 1.0f, 0.6f);
        v.world.spawnParticle(Particle.CRIT, l, 24, 0.3, 0.3, 0.3, 0.3);
        v.world.spawnParticle(Particle.LAVA, l, 4, 0.2, 0.2, 0.2, 0.0);
        v.plugin.network().wake(v);
        v.plugin.network().membershipChanged();
        for (Player p : v.occupants()) v.plugin.messages().actionBar(p, "part-torn-off", Messages.str("part", h.name().replace('_', ' ')));
    }

    /** Debris: gravity, a bounce or two on the blocks below, then it comes to rest and is gone (or becomes an item). */
    private void tickDebris() {
        if (debris.isEmpty()) return;
        VoxelSource src = v.plugin.vehicles().voxels(v.world);
        int lifetime = (int) (v.plugin.cfg("doors.break-off.debris-seconds", 6) * Units.TPS);
        for (Iterator<Debris> it = debris.iterator(); it.hasNext(); ) {
            Debris d = it.next();
            d.age++;
            if (!d.resting) {
                d.vel.y -= 16.0 * Units.DT;                                 // snappier than 9.81: a door is not a feather, and it should land within the shot
                d.pos.add(d.vel.x * Units.DT, d.vel.y * Units.DT, d.vel.z * Units.DT);
                float wl = d.angVel.length();
                if (wl > 1e-4f) { Quaternionf step = new Quaternionf().setAngleAxis(wl * (float) Units.DT, d.angVel.x / wl, d.angVel.y / wl, d.angVel.z / wl); d.rot.premul(step).normalize(); }
                // the ground: the highest box top under the centre within half a block
                boxes.clear();
                src.collect(floor(d.pos.x - 0.4), floor(d.pos.y - 0.6), floor(d.pos.z - 0.4), floor(d.pos.x + 0.4), floor(d.pos.y + 0.6), floor(d.pos.z + 0.4), boxes);
                double top = Double.NaN;
                for (int i = 0, n = boxes.size(); i < n; i++) {
                    if (d.pos.x < boxes.minX(i) - 0.3 || d.pos.x > boxes.maxX(i) + 0.3 || d.pos.z < boxes.minZ(i) - 0.3 || d.pos.z > boxes.maxZ(i) + 0.3) continue;
                    double t = boxes.maxY(i);
                    if (t <= d.pos.y + 0.25 && (Double.isNaN(top) || t > top)) top = t;
                }
                if (!Double.isNaN(top) && d.pos.y < top + 0.15) {
                    d.pos.y = top + 0.15;
                    if (d.vel.y < -1.5 && d.bounces < 2) {
                        d.vel.y = -d.vel.y * 0.35; d.vel.x *= 0.6; d.vel.z *= 0.6; d.angVel.mul(0.5f); d.bounces++;
                        v.world.playSound(new Location(v.world, d.pos.x, d.pos.y, d.pos.z), "minecraft:block.anvil.land", SoundCategory.NEUTRAL, 0.5f, 1.2f + 0.2f * d.bounces);
                        v.world.spawnParticle(Particle.CRIT, d.pos.x, d.pos.y, d.pos.z, 6, 0.2, 0.1, 0.2, 0.15);
                    } else { d.resting = true; d.vel.zero(); d.angVel.zero(); }
                }
                if (d.pos.y < v.world.getMinHeight() - 8) { finish(d, false); it.remove(); continue; }
            } else d.restTicks++;
            placeDebris(d);
            if (d.age > lifetime || d.restTicks > 30) { finish(d, true); it.remove(); }
        }
    }

    /** Put the debris displays and their decals where the debris body is now. */
    private void placeDebris(Debris d) {
        Matrix3d Rd = new Matrix3d().set(d.rot);
        double scale = v.type.scale;
        for (int i = 0; i < d.parts.size() && i < d.displays.size(); i++) {
            Rig.Part part = d.parts.get(i); ItemDisplay disp = d.displays.get(i);
            if (!disp.isValid()) continue;
            double[] pb = Mat.apply(part.extra, part.pivot);                                   // the part's pivot in the bone frame
            Vector3d tr = Rd.transform(new Vector3d((pb[0] - d.center[0]) / 16 * scale, (pb[1] - d.center[1]) / 16 * scale, (pb[2] - d.center[2]) / 16 * scale));
            double[][] e3 = Mat.upper3(part.extra); double[] sc = Mat.columnScale(e3);
            double[][] rot = new double[3][3];
            for (int r = 0; r < 3; r++) for (int c = 0; c < 3; c++) rot[r][c] = e3[r][c] / sc[c];
            double[][] Rm = {{Rd.m00, Rd.m10, Rd.m20}, {Rd.m01, Rd.m11, Rd.m21}, {Rd.m02, Rd.m12, Rd.m22}};
            float[] q = Mat.quaternion(Mat.mul3(Rm, rot));
            scratch.setWorld(v.world); scratch.set(d.pos.x, d.pos.y, d.pos.z);
            disp.teleport(scratch);
            disp.setInterpolationDelay(0);
            disp.setTransformation(new Transformation(new Vector3f((float) tr.x, (float) tr.y, (float) tr.z), new Quaternionf(q[0], q[1], q[2], q[3]),
                new Vector3f((float) (sc[0] * scale / part.k), (float) (sc[1] * scale / part.k), (float) (sc[2] * scale / part.k)), new Quaternionf(VehicleRenderer.ITEM_FLIP)));
        }
        double size = v.plugin.cfg("damage.decals.size", 0.14);
        for (Decal dc : d.decals) {
            if (dc.display == null || !dc.display.isValid()) continue;
            Vector3d w = Rd.transform(new Vector3d((dc.local[0] - d.center[0]) / 16 * scale, (dc.local[1] - d.center[1]) / 16 * scale, (dc.local[2] - d.center[2]) / 16 * scale)).add(d.pos);
            Vector3d n = Rd.transform(new Vector3d(dc.normal[0], dc.normal[1], dc.normal[2])).normalize();
            w.add(n.x * PartMath.DECAL_LIFT, n.y * PartMath.DECAL_LIFT, n.z * PartMath.DECAL_LIFT);
            scratch.setWorld(v.world); scratch.set(w.x, w.y, w.z);
            dc.display.teleport(scratch);
            float[] q = Mat.quaternion(PartMath.alignZ(new double[]{n.x, n.y, n.z}, dc.spin));
            dc.display.setInterpolationDelay(0);
            dc.display.setTransformation(new Transformation(new Vector3f(), new Quaternionf(q[0], q[1], q[2], q[3]), new Vector3f((float) size, (float) size, (float) size), new Quaternionf(VehicleRenderer.ITEM_FLIP)));
        }
    }

    /** Debris is done: optionally an item that looks like the part, then the displays and decals go. */
    private void finish(Debris d, boolean drop) {
        if (drop && v.plugin.flag("doors.break-off.drop-item", true) && !d.parts.isEmpty()) {
            Rig.Part part = d.parts.get(0);
            ItemStack it = item(part.itemModel.getOrDefault(v.skin, part.itemModel.get("default")));
            ItemMeta meta = it.getItemMeta();
            meta.displayName(v.plugin.messages().get("salvage-item", Messages.str("name", v.displayName()), Messages.str("part", d.hinge.name().replace('_', ' '))).decoration(net.kyori.adventure.text.format.TextDecoration.ITALIC, false));
            meta.getPersistentDataContainer().set(v.plugin.keys().itemKind, PersistentDataType.STRING, "salvage");
            meta.getPersistentDataContainer().set(v.plugin.keys().itemType, PersistentDataType.STRING, v.type.id);
            it.setItemMeta(meta);
            Location at = new Location(v.world, d.pos.x, d.pos.y + 0.2, d.pos.z);
            org.bukkit.entity.Item dropped = v.world.dropItem(at, it);
            dropped.setVelocity(new Vector(0, 0.1, 0));
        }
        for (ItemDisplay disp : d.displays) if (disp.isValid()) disp.remove();
        for (Decal dc : d.decals) if (dc.display != null && dc.display.isValid()) dc.display.remove();
        d.displays.clear(); d.decals.clear();
        v.plugin.network().membershipChanged();
    }

    private void clearDebris(boolean drop) { for (Debris d : new ArrayList<>(debris)) finish(d, drop); debris.clear(); }

    private ItemStack item(String modelKey) {
        ItemStack it = new ItemStack(Material.STICK);
        ItemMeta meta = it.getItemMeta();
        if (modelKey != null) meta.setItemModel(NamespacedKey.fromString(modelKey));
        it.setItemMeta(meta);
        return it;
    }

    // ------------------------------------------------------------------ bullets

    /** One panel struck by a re-cast ray: which, where, with what surface normal. */
    public record PanelHit(Rig.Panel panel, Vector3d point, Vector3d normal, double distance) { }

    /**
     * Cast the bullet's ray against every panel's oriented box in the current pose; the nearest face wins. Shattered
     * windows, broken-off parts and panels hidden by the damage states are not there to be hit.
     */
    public PanelHit raycast(Vector3d origin, Vector3d dir, double maxDist) {
        if (rig == null) return null;
        Map<String, double[][]> cache = new HashMap<>();
        Matrix3d R = v.pose.rotation();
        PanelHit best = null;
        for (Rig.Panel pn : rig.panels) {
            if (!panelAlive(pn)) continue;
            if (pn.owner != null && rig.hidden(pn.owner, v.deltas)) continue;
            Obb box = panelBox(pn, cache, R);
            if (box == null) continue;
            double[] r = box.rayHit(origin, dir, maxDist);
            if (r == null || (best != null && r[0] >= best.distance)) continue;
            Vector3d point = new Vector3d(origin).add(new Vector3d(dir).mul(r[0]));
            Vector3d normal = box.axis((int) r[1]).mul(r[2]);
            best = new PanelHit(pn, point, normal, r[0]);
        }
        return best;
    }

    private boolean panelAlive(Rig.Panel pn) {
        if (pn.bone == null) return true;
        Hinge h = hinges.get(pn.bone.uuid);
        if (h != null && h.part.broken()) return false;
        Window w = windows.get(pn.bone.uuid);
        return w == null || w.stage < 2;
    }

    /** The panel's box in the world for the current pose and deltas. */
    public Obb panelBox(Rig.Panel pn, Map<String, double[][]> cache, Matrix3d R) {
        double[][] M = pn.owner == null ? Mat.identity() : rig.world(pn.owner, v.deltas, cache);
        double[] c = Mat.apply(M, pn.center()), half = pn.half();
        double[][] m3 = Mat.upper3(M); double[] sc = Mat.columnScale(m3);
        if (sc[0] < 1e-6 || sc[1] < 1e-6 || sc[2] < 1e-6) return null;
        double[][] rot = new double[3][3];
        for (int r = 0; r < 3; r++) for (int cc = 0; cc < 3; cc++) rot[r][cc] = m3[r][cc] / sc[cc];
        Matrix3d boxRot = new Matrix3d(R).mul(new Matrix3d(rot[0][0], rot[1][0], rot[2][0], rot[0][1], rot[1][1], rot[2][1], rot[0][2], rot[1][2], rot[2][2]));   // JOML takes columns
        double k = v.type.scale / 16.0;
        Vector3d center = v.pose.toWorld(c, v.type.scale);
        Vector3d h = new Vector3d(Math.max(0.02, half[0] * sc[0] * k), Math.max(0.02, half[1] * sc[1] * k), Math.max(0.02, half[2] * sc[2] * k));
        return new Obb(center, h, boxRot);
    }

    /**
     * A Firearms bullet (via the bridge): find the panel, put a hole on it, and let the panel react - windows crack
     * and shatter, wheels go flat, the engine bay takes engine damage - then the hull takes the round through the
     * normal armour model. Through a shattered window the ray goes on into the cabin and may hit a rider.
     */
    public BulletResult bullet(Player shooter, Vector3d point, Vector3d dir, double damage, double ap) {
        if (rig == null || !v.spawned()) return new BulletResult("-", "no rig", 0);
        v.plugin.network().wake(v);
        Vector3d d = new Vector3d(dir);
        if (d.lengthSquared() < 1e-9) d.set(v.pose.forward().negate()); else d.normalize();
        double back = v.reach() + 2;
        Vector3d origin = new Vector3d(point).sub(new Vector3d(d).mul(back));
        PanelHit hit = raycast(origin, d, back * 2 + 2);
        String effect = "hull";
        double factor = 1;
        Rig.Panel panel;
        Vector3d at, normal;
        if (hit == null) {
            // the ray grazed the Interaction box beside the body (or went through an open window slot): the nearest panel takes it
            panel = nearestPanel(point);
            at = new Vector3d(point); normal = new Vector3d(d).negate();
            // ... unless a rider sits in its path: a shattered window or an open door lets the round into the cabin
            Player rider = riderOnRay(origin, d, back * 2 + 2, Double.MAX_VALUE);
            if (rider != null) { rider.damage(damage); riderHitEffects(rider, shooter); return new BulletResult(panel == null ? "-" : panel.name(), "rider " + rider.getName(), 0); }
            if (panel == null) return new BulletResult("-", "miss", 0);
            effect = "near " + panel.name();
        } else {
            panel = hit.panel; at = hit.point; normal = hit.normal;
            Player rider = riderOnRay(origin, d, back * 2 + 2, hit.distance);
            if (rider != null) { rider.damage(damage); riderHitEffects(rider, shooter); return new BulletResult(panel.name(), "rider " + rider.getName() + " through an opening", 0); }
        }
        BoneRole role = panel.bone == null ? BoneRole.NONE : v.type.boneRoles.getOrDefault(panel.bone.name.toLowerCase(Locale.ROOT), BoneRole.of(panel.bone.name));
        Window w = panel.bone == null ? null : windows.get(panel.bone.uuid);
        if (w != null) {
            effect = windowHit(w, damage, at);
            factor = v.plugin.cfg("damage.windows.pass-through", 0.5);
            if (w.stage < 2) addDecal(panel, at, normal);
        } else {
            addDecal(panel, at, normal);
            if (role == BoneRole.WHEEL && v.plugin.flag("damage.tyres.enabled", true)) effect = wheelHit(panel, at);
            else if (v.plugin.flag("damage.engine.enabled", true) && engineBay(panel, role, at)) effect = engineHit(damage, at);
            else effect = panel.name();
        }
        double pen = ap * v.plugin.cfg("damage.firearms.ap-penetration-scale", 10);
        double taken = v.plugin.damage().apply(v, damage * factor, DamageType.KINETIC, shooter, at, d, pen);
        return new BulletResult(panel.name(), effect, taken);
    }

    private Rig.Panel nearestPanel(Vector3d point) {
        Map<String, double[][]> cache = new HashMap<>();
        Matrix3d R = v.pose.rotation();
        Rig.Panel best = null; double bestD = Double.MAX_VALUE;
        for (Rig.Panel pn : rig.panels) {
            if (!panelAlive(pn)) continue;
            Obb box = panelBox(pn, cache, R);
            if (box == null) continue;
            double dd = box.center.distanceSquared(point);
            if (dd < bestD) { bestD = dd; best = pn; }
        }
        return best;
    }

    /** The first rider whose body the ray crosses before {@code beforeDistance} (closed seats shield riders; open ones do not). */
    private Player riderOnRay(Vector3d origin, Vector3d dir, double maxDist, double beforeDistance) {
        Player best = null; double bestD = beforeDistance;
        Vector o = new Vector(origin.x, origin.y, origin.z), dv = new Vector(dir.x, dir.y, dir.z);
        for (Player p : v.occupants()) {
            if (p.getGameMode() == org.bukkit.GameMode.CREATIVE || p.getGameMode() == org.bukkit.GameMode.SPECTATOR) continue;
            if (v.plugin.camera().active(p)) continue;                     // chase view: the body floats behind the vehicle
            RayTraceResult r = p.getBoundingBox().rayTrace(o, dv, maxDist);
            if (r == null) continue;
            double dist = r.getHitPosition().distance(o);
            if (dist < bestD) { bestD = dist; best = p; }
        }
        return best;
    }

    private void riderHitEffects(Player rider, Player shooter) {
        Location l = rider.getLocation();
        v.world.spawnParticle(Particle.DAMAGE_INDICATOR, l.getX(), l.getY() + 1.2, l.getZ(), 4, 0.2, 0.2, 0.2, 0.1);
        if (shooter != null && shooter.isOnline()) shooter.playSound(shooter.getLocation(), "minecraft:entity.arrow.hit_player", SoundCategory.PLAYERS, 0.6f, 1.0f);
    }

    /** True when the struck panel is the engine bay: the hood itself, a bone named after the engine, or the front third of the hull. */
    private boolean engineBay(Rig.Panel panel, BoneRole role, Vector3d at) {
        if (role == BoneRole.HOOD) return true;
        if (panel.bone != null) { String n = panel.bone.name.toLowerCase(Locale.ROOT); if (n.contains("engine") || n.contains("motor") || n.contains("bonnet")) return true; }
        if (role != BoneRole.NONE && role != BoneRole.BODY) return false;
        double[] local = PartMath.worldToModelPx(v.pose, at, v.type.scale);          // model frame: forward = -Z
        double front = v.hitboxCenterPx[2] - v.hitboxHalfPx[2];
        return local[2] < front + 2 * v.hitboxHalfPx[2] * v.plugin.cfg("damage.engine.front-share", 0.35) && local[1] > v.hitboxCenterPx[1] - v.hitboxHalfPx[1] * 0.2;
    }

    private String engineHit(double damage, Vector3d at) {
        double share = v.plugin.cfg("damage.engine.damage-per-hit", 0.12) * Math.min(3, Math.max(0.3, damage / 10.0));
        tyres.hitEngine(share);
        v.world.spawnParticle(Particle.LARGE_SMOKE, at.x, at.y, at.z, 3, 0.1, 0.1, 0.1, 0.02);
        if (tyres.engine() >= 1) { Player drv = v.driver(); if (drv != null) v.plugin.messages().actionBar(drv, "engine-damaged"); }
        return String.format(Locale.ROOT, "engine %.0f%%", tyres.engine() * 100);
    }

    private String wheelHit(Rig.Panel panel, Vector3d at) {
        Integer idx = wheelContact.get(panel.bone.uuid);
        if (idx == null) return panel.name();
        if (tyres.hitWheel(idx)) {
            Location l = new Location(v.world, at.x, at.y, at.z);
            v.world.playSound(l, v.type.sound("tyre-burst", "minecraft:entity.generic.explode"), SoundCategory.NEUTRAL, 0.5f, 1.8f);
            v.world.playSound(l, "minecraft:block.fire.extinguish", SoundCategory.NEUTRAL, 0.8f, 0.8f);
            v.world.spawnParticle(Particle.CLOUD, l, 10, 0.2, 0.1, 0.2, 0.05);
            Player drv = v.driver(); if (drv != null) v.plugin.messages().actionBar(drv, "tyre-blown");
            return "tyre " + idx + " punctured";
        }
        return "tyre " + idx + " hit";
    }

    /** Stage 1 on the first hit (cracked model), stage 2 when the health is gone (hidden, glass everywhere). */
    private String windowHit(Window w, double damage, Vector3d at) {
        w.health -= damage;
        Location l = new Location(v.world, at.x, at.y, at.z);
        if (w.health <= 0 && w.stage < 2) {
            w.stage = 2;
            v.world.spawnParticle(Particle.BLOCK, l.getX(), l.getY(), l.getZ(), 30, 0.3, 0.3, 0.3, Material.GLASS.createBlockData());
            v.world.playSound(l, "minecraft:block.glass.break", SoundCategory.NEUTRAL, 1.0f, 1.0f);
            for (Iterator<Decal> it = decals.iterator(); it.hasNext(); ) { Decal dc = it.next(); if (dc.owner == w.bone) { if (dc.display != null) dc.display.remove(); it.remove(); } }
            v.plugin.network().membershipChanged();
            return w.bone.name + " shattered";
        }
        if (w.stage == 0) {
            w.stage = 1;
            for (Rig.Part part : rig.parts) if (part.owner == w.bone && !part.crackedModel.isEmpty()) v.renderer.setPartModel(part.index, part.crackedModel.getOrDefault(v.skin, part.crackedModel.get("default")));
            v.world.playSound(l, "minecraft:block.glass.hit", SoundCategory.NEUTRAL, 1.0f, 0.8f);
            v.world.spawnParticle(Particle.BLOCK, l.getX(), l.getY(), l.getZ(), 8, 0.1, 0.1, 0.1, Material.GLASS.createBlockData());
            return w.bone.name + " cracked";
        }
        v.world.playSound(l, "minecraft:block.glass.hit", SoundCategory.NEUTRAL, 0.8f, 1.0f);
        return w.bone.name + " cracked more";
    }

    // ------------------------------------------------------------------ decals

    /** A bullet hole at {@code at} with surface normal {@code normal}, stored in the frame of the panel's owner bone. */
    public void addDecal(Rig.Panel panel, Vector3d at, Vector3d normal) {
        if (!v.plugin.flag("damage.decals.enabled", true) || rig == null || !v.spawned()) return;
        int max = (int) v.plugin.cfg("damage.decals.max-per-vehicle", 24);
        if (max <= 0) return;
        Map<String, double[][]> cache = new HashMap<>();
        double[][] M = panel.owner == null ? Mat.identity() : rig.world(panel.owner, v.deltas, cache);
        Decal d;
        if (decals.size() >= max) {
            d = decals.pollFirst();                                                  // the oldest hole makes room: its display is reused
            if (d.display == null || !d.display.isValid()) d.display = spawnDecalDisplay();
        } else { d = new Decal(); d.display = spawnDecalDisplay(); }
        d.owner = panel.owner;
        d.local = PartMath.toLocal(M, PartMath.worldToModelPx(v.pose, at, v.type.scale));
        d.normal = PartMath.toLocalDir(M, PartMath.worldDirToModel(v.pose, normal));
        d.spin = random.nextDouble() * Math.PI * 2;
        d.debris = null;
        decals.addLast(d);
        v.plugin.network().membershipChanged();
    }

    private ItemDisplay spawnDecalDisplay() {
        Location at = v.location();
        ItemDisplay disp = v.world.spawn(at, ItemDisplay.class, e -> {
            e.setPersistent(false); e.setBillboard(Display.Billboard.FIXED); e.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.FIXED);
            e.setInterpolationDuration(v.plugin.network().interpolationTicks()); e.setInterpolationDelay(0); e.setTeleportDuration(v.plugin.network().teleportTicks());
            e.setViewRange((float) v.plugin.cfg("render.view-range", 2.0));
            e.setRotation(0f, 0f);
            e.addScoreboardTag(Keys.TAG_ENTITY); e.addScoreboardTag(TAG_DECAL);
            e.getPersistentDataContainer().set(v.plugin.keys().vehicleId, PersistentDataType.STRING, v.id.toString());
            e.setItemStack(item(PackBuilder.DECAL_BULLET_HOLE));
        });
        if (passengers && v.root != null && v.root.isValid()) v.root.addPassenger(disp);
        return disp;
    }

    /**
     * Every tick: each hole at {@code boneMatrix * local} in the vehicle frame, lifted along its carried normal, with the
     * quad turned onto the surface - the same translation convention as the parts (relative to the root stand).
     */
    private void updateDecals(Map<String, double[][]> cache) {
        if (decals.isEmpty() || v.root == null) return;
        Matrix3d R = v.pose.rotation();
        double scale = v.type.scale, size = v.plugin.cfg("damage.decals.size", 0.14);
        float yOff = passengers ? (float) v.plugin.cfg("render.passenger-offset", 0.0) : 0f;
        Location rootLoc = v.root.getLocation();
        for (Decal d : decals) {
            if (d.display == null || !d.display.isValid()) continue;
            boolean hidden = d.owner != null && rig.hidden(d.owner, v.deltas);
            if (hidden) { d.display.setTransformation(new Transformation(new Vector3f(), new Quaternionf(), new Vector3f(), new Quaternionf())); continue; }
            double[][] M = d.owner == null ? Mat.identity() : rig.world(d.owner, v.deltas, cache);
            Vector3d w = v.pose.toWorld(Mat.apply(M, d.local), scale);
            Vector3d n = v.pose.dirToWorld(PartMath.toModelDir(M, d.normal));
            w.add(n.x * PartMath.DECAL_LIFT, n.y * PartMath.DECAL_LIFT, n.z * PartMath.DECAL_LIFT);
            w.y += v.phys.visualYOffset;
            Vector3d tr = passengers ? new Vector3d(w).sub(rootLoc.getX(), rootLoc.getY(), rootLoc.getZ()) : new Vector3d(w).sub(v.pose.x, v.pose.y + v.phys.visualYOffset, v.pose.z);
            if (!passengers) { scratch.setWorld(v.world); scratch.set(v.pose.x, v.pose.y + v.phys.visualYOffset, v.pose.z); d.display.teleport(scratch); }
            float[] q = Mat.quaternion(PartMath.alignZ(new double[]{n.x, n.y, n.z}, d.spin));
            d.display.setInterpolationDelay(0);
            d.display.setTransformation(new Transformation(new Vector3f((float) tr.x, (float) tr.y + yOff, (float) tr.z), new Quaternionf(q[0], q[1], q[2], q[3]), new Vector3f((float) size, (float) size, (float) size), new Quaternionf(VehicleRenderer.ITEM_FLIP)));
        }
    }

    private void clearDecals() {
        for (Decal d : decals) if (d.display != null && d.display.isValid()) d.display.remove();
        decals.clear();
    }

    // ------------------------------------------------------------------ tyres and engine

    /** Push the tyre state into the rigid body, throw sparks from flat rims, smoke from a damaged engine. */
    private void tyreAndEngineEffects(Map<String, double[][]> cache) {
        VehicleRigidBodyPhysics r = rigid();
        if (r != null) {
            float drop = (float) v.plugin.cfg("damage.tyres.ride-drop", 0.18);
            float[] right = new float[r.contactCount()], fwd = new float[r.contactCount()];
            for (int i = 0; i < r.contactCount(); i++) { right[i] = r.contactRight(i); fwd[i] = r.contactForward(i); r.wheelDrop[i] = tyres.punctured(i) ? drop : 0; }
            r.steerPull = (float) tyres.steerPull(right, fwd, v.plugin.cfg("damage.tyres.steer-pull", 8));
            r.gripFactor = (float) tyres.gripFactor(v.plugin.cfg("damage.tyres.grip-loss", 0.3));
            if (tyres.anyPunctured() && Math.abs(v.phys.speed) > 2 && ++sparkTick % 2 == 0) {
                Vector3d c = new Vector3d();
                for (int i = 0; i < r.contactCount(); i++) {
                    if (!tyres.punctured(i) || !r.wheelContact(i)) continue;
                    r.contactWorld(i, c);
                    v.world.spawnParticle(Particle.CRIT, c.x, c.y + 0.1, c.z, 3, 0.1, 0.05, 0.1, 0.25);
                    if (sparkTick % 16 == 0) v.world.playSound(new Location(v.world, c.x, c.y, c.z), "minecraft:block.grindstone.use", SoundCategory.NEUTRAL, 0.35f, 1.6f);
                }
            }
        }
        if (tyres.engineSmoking() && v.plugin.flag("damage.engine.smoke", true) && v.age % 4 == 0) {
            Vector3d at = null;
            for (Hinge h : hinges.values()) if (h.role == BoneRole.HOOD && !h.part.broken()) { at = v.pose.toWorld(Mat.apply(rig.world(h.bone, v.deltas, cache), h.panel.center()), v.type.scale); break; }
            if (at == null) at = v.pose.toWorld(new double[]{v.hitboxCenterPx[0], v.hitboxCenterPx[1] + v.hitboxHalfPx[1], v.hitboxCenterPx[2] - v.hitboxHalfPx[2] * 0.6}, v.type.scale);
            v.world.spawnParticle(tyres.engineHeavySmoke() ? Particle.LARGE_SMOKE : Particle.CAMPFIRE_COSY_SMOKE, at.x, at.y + 0.1, at.z, tyres.engineHeavySmoke() ? 2 : 1, 0.15, 0.05, 0.15, 0.02);
            if (tyres.engine() > 0.85 && v.age % 12 == 0) v.world.spawnParticle(Particle.FLAME, at.x, at.y, at.z, 1, 0.1, 0.05, 0.1, 0.01);
        }
    }

    // ------------------------------------------------------------------ repair

    /** A repair (kit or command) puts everything back: doors on their hinges, windows whole, tyres inflated, engine clean; the holes go when the vehicle is whole again. */
    public void repair() {
        for (Hinge h : hinges.values()) h.part.repair();
        for (Window w : windows.values()) {
            boolean cracked = w.stage >= 1;
            w.stage = 0; w.health = v.plugin.cfg("damage.windows.health", 12);
            if (cracked && rig != null) for (Rig.Part part : rig.parts) if (part.owner == w.bone) v.renderer.setPartModel(part.index, part.itemModel.getOrDefault(v.skin, part.itemModel.get("default")));
        }
        tyres.repair();
        VehicleRigidBodyPhysics r = rigid();
        if (r != null) { java.util.Arrays.fill(r.wheelDrop, 0); r.steerPull = 0; r.gripFactor = 1; }
        if (v.health >= v.maxHealth() - 1e-6) clearDecals();
        if (v.spawned()) spawnEntities();
        v.plugin.network().wake(v);
    }

    /** One line for /sbv info and the debug tools. */
    public String summary() {
        StringBuilder sb = new StringBuilder();
        for (Hinge h : hinges.values()) sb.append(h.name()).append('=').append(h.part.state().name().toLowerCase(Locale.ROOT)).append(' ');
        for (Window w : windows.values()) sb.append(w.bone.name).append('=').append(w.stage == 0 ? "intact" : w.stage == 1 ? "cracked" : "shattered").append(' ');
        sb.append("tyres flat ").append(tyres.puncturedCount()).append('/').append(tyres.wheels).append(" engine ").append(Math.round(tyres.engine() * 100)).append("% decals ").append(decals.size());
        return sb.toString();
    }
}
