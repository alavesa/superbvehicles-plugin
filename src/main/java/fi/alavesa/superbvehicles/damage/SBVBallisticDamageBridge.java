package fi.alavesa.superbvehicles.damage;

import fi.alavesa.firearms.api.FirearmsVehicleHitEvent;
import fi.alavesa.superbvehicles.SuperbVehiclesPlugin;
import fi.alavesa.superbvehicles.core.Vehicle;
import org.bukkit.Location;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.util.Vector;
import org.joml.Vector3d;

/**
 * Firearms -> SuperbVehicles (0.9.0). Firearms 0.38 fires {@link FirearmsVehicleHitEvent} BEFORE it applies its own
 * damage whenever a bullet ray strikes an entity that looks like a vehicle - for us that is the hull {@code Interaction},
 * a seat box or a door box (all tagged {@code sbv...}). The event carries the shooter, the struck entity, the world
 * point, the bullet direction, the round's armour-penetration rating and the damage Firearms would deal.
 * <p>
 * This listener maps the entity to the vehicle, hands the hit to {@link VehiclePartState#bullet} (re-cast against the
 * panels: decal, window, tyre, engine, hull armour through {@link DamageModel}) and CANCELS the event, so Firearms
 * deals no plain damage of its own. The class is only loaded when the Firearms plugin is present: it references the
 * Firearms API class in its signature, and without the Firearms jar on the server that reference would fail with a
 * NoClassDefFoundError - {@code SuperbVehiclesPlugin} instantiates it only after finding the plugin.
 * <p>
 * The class must be the one Firearms loads from ITS jar, so this plugin compiles against that jar (pom: system scope)
 * and never carries a copy: a copied class would be a different runtime class and the handler would never fire.
 */
public final class SBVBallisticDamageBridge implements Listener {
    private final SuperbVehiclesPlugin plugin;
    private int hits;

    public SBVBallisticDamageBridge(SuperbVehiclesPlugin plugin) { this.plugin = plugin; }

    public int hits() { return hits; }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onVehicleHit(FirearmsVehicleHitEvent e) {
        Vehicle v = plugin.vehicles().byEntity(e.getHitEntity());
        if (v == null || v.removed || !v.spawned()) return;
        if (!plugin.flag("damage.firearms.enabled", true)) return;
        Location p = e.getPoint();
        Vector d = e.getDirection();
        VehiclePartState.BulletResult r = v.parts.bullet(e.getShooter(), new Vector3d(p.getX(), p.getY(), p.getZ()), new Vector3d(d.getX(), d.getY(), d.getZ()), e.getDamage(), e.getAp());
        hits++;
        e.setCancelled(true);
        if (plugin.flag("damage.firearms.log-hits", false)) plugin.getLogger().info(String.format(java.util.Locale.ROOT, "Firearms hit on %s: %s %s -> %s, %.1f dmg taken (gun %s, ammo %s, ap %.1f)", v, e.getShooter().getName(), r.panel(), r.effect(), r.vehicleDamage(), e.getGunId(), e.getAmmoId(), e.getAp()));
    }
}
