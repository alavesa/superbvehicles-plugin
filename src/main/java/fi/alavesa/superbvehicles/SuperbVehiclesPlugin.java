package fi.alavesa.superbvehicles;

import fi.alavesa.superbvehicles.core.Keys;
import fi.alavesa.superbvehicles.core.Messages;
import fi.alavesa.superbvehicles.core.Sched;
import fi.alavesa.superbvehicles.core.TypeRegistry;
import fi.alavesa.superbvehicles.pack.PackBuilder;
import fi.alavesa.superbvehicles.pack.PackHost;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.io.InputStream;
import java.nio.file.Files;
import java.util.List;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.logging.Logger;

/** SuperbVehicles: data-driven Blockbench vehicles. Boot order: config -> types -> pack build (async) -> host -> managers. */
public final class SuperbVehiclesPlugin extends JavaPlugin {
    private static SuperbVehiclesPlugin instance;
    private Keys keys;
    private Sched sched;
    private Messages messages;
    private TypeRegistry types;
    private PackHost host;
    private volatile boolean packBuilding;
    private PackBuilder.Result lastPack;
    private fi.alavesa.superbvehicles.core.VehicleManager vehicles;
    private fi.alavesa.superbvehicles.seat.SeatManager seats;
    private fi.alavesa.superbvehicles.weapon.ProjectileManager projectiles;
    private fi.alavesa.superbvehicles.hud.HudManager hud;
    private fi.alavesa.superbvehicles.seat.ChaseCamera camera;
    private fi.alavesa.superbvehicles.damage.DamageModel damage;
    private fi.alavesa.superbvehicles.core.Persistence persistence;
    private fi.alavesa.superbvehicles.core.Items items;
    private fi.alavesa.superbvehicles.net.VehicleNetworkAndSleepManager network;
    private fi.alavesa.superbvehicles.seat.PassengerAndSafeDismountController passengers;
    private Object firearmsBridge;   // SBVBallisticDamageBridge, held as Object: the class refers to Firearms' API and is loaded only when Firearms is there

    public static SuperbVehiclesPlugin get() { return instance; }

    @Override public void onEnable() {
        instance = this;
        saveDefaultConfig();
        keys = new Keys(this);
        sched = new Sched(this);
        messages = new Messages(new Messages.SuperbVehiclesPluginRef() {
            public File dataFolder() { return getDataFolder(); }
            public InputStream resource(String name) { return getResource(name); }
            public Logger logger() { return getLogger(); }
        });
        messages.load();
        extractDefaults();
        applyPhysicsDefaults();
        types = new TypeRegistry();
        types.load(new File(getDataFolder(), "vehicles"));
        for (String e : types.errors) getLogger().warning("vehicles/: " + e);
        getLogger().info(types.all().size() + " vehicle type(s): " + types.ids());
        selfCheck();
        items = new fi.alavesa.superbvehicles.core.Items(this);
        damage = new fi.alavesa.superbvehicles.damage.DamageModel(this);
        projectiles = new fi.alavesa.superbvehicles.weapon.ProjectileManager(this);
        vehicles = new fi.alavesa.superbvehicles.core.VehicleManager(this);
        network = new fi.alavesa.superbvehicles.net.VehicleNetworkAndSleepManager(this);
        passengers = new fi.alavesa.superbvehicles.seat.PassengerAndSafeDismountController(this);
        seats = new fi.alavesa.superbvehicles.seat.SeatManager(this);
        hud = new fi.alavesa.superbvehicles.hud.HudManager(this);
        camera = new fi.alavesa.superbvehicles.seat.ChaseCamera(this);
        persistence = new fi.alavesa.superbvehicles.core.Persistence(this);
        host = new PackHost(this);
        step("pack host", () -> host.start());
        getServer().getPluginManager().registerEvents(seats, this);
        getServer().getPluginManager().registerEvents(new fi.alavesa.superbvehicles.seat.InputListener(this), this);
        getServer().getPluginManager().registerEvents(new fi.alavesa.superbvehicles.damage.DamageListener(this), this);
        getServer().getPluginManager().registerEvents(vehicles, this);
        getServer().getPluginManager().registerEvents(network, this);
        step("Firearms hook", this::hookFirearms);
        step("vehicle network", () -> network.start());
        getLogger().info(network.bundling() ? "Vehicle packets are sent as one bundle per tick." : "Vehicle packets are sent unbundled.");
        new fi.alavesa.superbvehicles.command.SbvCommand(this).register();
        fi.alavesa.superbvehicles.api.SuperbVehiclesAPI.init(this);
        step("vehicle manager", () -> vehicles.start());
        step("pack build", () -> rebuildPack(null));
        step("saved vehicles", () -> persistence.load());
        getLogger().info("SuperbVehicles " + getPluginMeta().getVersion() + " enabled.");
    }

    /**
     * Firearms 0.38+ fires FirearmsVehicleHitEvent before damaging a vehicle; our bridge takes the hit over (decals,
     * windows, tyres, engine, armour). The bridge class is only touched when the plugin is present: it names the Firearms
     * API class in a handler signature, which without the Firearms jar is a NoClassDefFoundError at class load.
     */
    private void hookFirearms() {
        org.bukkit.plugin.Plugin fa = getServer().getPluginManager().getPlugin("Firearms");
        if (fa == null) { getLogger().info("Firearms not installed - bullets damage vehicles through its own fallback only (no bullet holes, windows, tyres)."); return; }
        if (!getConfig().getBoolean("damage.firearms.enabled", true)) { getLogger().info("Firearms found but damage.firearms.enabled is false - not hooked."); return; }
        try {
            Class.forName("fi.alavesa.firearms.api.FirearmsVehicleHitEvent", false, fa.getClass().getClassLoader());
            fi.alavesa.superbvehicles.damage.SBVBallisticDamageBridge bridge = new fi.alavesa.superbvehicles.damage.SBVBallisticDamageBridge(this);
            getServer().getPluginManager().registerEvents(bridge, this);
            firearmsBridge = bridge;
            getLogger().info("Firearms " + fa.getPluginMeta().getVersion() + " hooked: bullets that strike a vehicle go through the ballistic bridge (bullet holes, windows, tyres, engine, armour).");
        } catch (ClassNotFoundException | NoClassDefFoundError e) {
            getLogger().warning("Firearms " + fa.getPluginMeta().getVersion() + " has no FirearmsVehicleHitEvent (needs Firearms 0.38+) - bullets use its plain vehicle damage.");
        }
    }

    public boolean firearmsHooked() { return firearmsBridge != null; }

    /** Static physics settings read by the pure models (call before vehicle types / physics are created). */
    public void applyPhysicsDefaults() {
        fi.alavesa.superbvehicles.physics.WheeledVehicleController.Params.minStepHeight = Math.max(0, getConfig().getDouble("physics.min-step-height", 1.05));
    }

    /** A start-up step that must not take the commands down with it: failure is logged with its stack trace, the plugin stays up. */
    private void step(String what, Runnable r) {
        try { r.run(); } catch (Throwable t) { getLogger().log(Level.SEVERE, "Start-up step '" + what + "' failed - SuperbVehicles keeps running without it", t); }
    }

    @Override public void onDisable() {
        try { if (persistence != null) persistence.save(); } catch (Exception e) { getLogger().warning("save failed: " + e); }
        if (camera != null) camera.shutdown();
        if (vehicles != null) vehicles.shutdown();
        if (network != null) network.shutdown();
        if (passengers != null) passengers.clear();
        if (projectiles != null) projectiles.clear();
        if (host != null) host.stop();
        instance = null;
    }

    /** Copy the shipped vehicles/*.yml and models/*.bbmodel once (never overwriting edited files). */
    private void extractDefaults() {
        File vehicles = new File(getDataFolder(), "vehicles"), models = new File(getDataFolder(), "models");
        vehicles.mkdirs(); models.mkdirs(); new File(models, "skins").mkdirs(); new File(models, "sounds").mkdirs();
        File marker = new File(getDataFolder(), ".defaults-extracted");
        boolean first = !marker.exists();
        try (InputStream in = getResource("defaults-index.txt")) {
            if (in == null) return;
            for (String line : new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8).split("\n")) {
                line = line.trim();
                if (line.isEmpty()) continue;
                File out = new File(getDataFolder(), line);
                if (out.exists() || (!first && !getConfig().getBoolean("extract-new-defaults", true))) continue;
                try (InputStream r = getResource(line)) { if (r != null) { out.getParentFile().mkdirs(); Files.copy(r, out.toPath()); } }
            }
            Files.writeString(marker.toPath(), String.valueOf(System.currentTimeMillis()));
        } catch (Exception e) { getLogger().warning("could not extract defaults: " + e); }
    }

    /** Build the pack off the main thread, then swap rigs in, refresh live vehicles and re-send. */
    public void rebuildPack(Consumer<PackBuilder.Result> then) {
        if (packBuilding) { if (then != null) then.accept(null); return; }
        packBuilding = true;
        PackBuilder builder = new PackBuilder(getDataFolder(), List.copyOf(types.all()), getConfig(), getLogger());
        final PackBuilder.Result[] box = new PackBuilder.Result[1];
        final fi.alavesa.superbvehicles.pack.HudPackBuilder.Result[] hudBox = new fi.alavesa.superbvehicles.pack.HudPackBuilder.Result[1];
        boolean buildHud = hud == null || hud.shaderSupported();
        java.util.List<Integer> colours = pluginColours();
        fi.alavesa.superbvehicles.hud.HudLayout layout = fi.alavesa.superbvehicles.hud.HudLayout.of(getConfig().getConfigurationSection("hud"));
        File hudZip = new File(new File(getDataFolder(), "pack"), "SuperbVehicles-hud.zip");
        // CCTV replaces the same vanilla text shader: merge its hooks in (see HudShaders.vertex(layout, cctv))
        java.util.Map<String, byte[]> cctv = null;
        org.bukkit.plugin.Plugin cctvPlugin = getServer().getPluginManager().getPlugin("CCTV");
        if (cctvPlugin != null && getConfig().getBoolean("hud.merge-cctv", true)) {
            cctv = fi.alavesa.superbvehicles.pack.HudPackBuilder.cctvIncludes(new File(cctvPlugin.getDataFolder(), "cctv-pack.zip"));
            getLogger().info(cctv != null ? "Shader HUD: CCTV found - the HUD text shader carries CCTV's hooks too, so both plugins' shaders work together"
                : "Shader HUD: CCTV found but plugins/CCTV/cctv-pack.zip has no text-shader includes - not merged (one of the two HUDs may not show)");
        }
        final java.util.Map<String, byte[]> cctvIncludes = cctv;
        sched.asyncThen(() -> {
            try { box[0] = builder.build(); } catch (Exception e) { throw new RuntimeException(e); }
            if (buildHud) { try { hudBox[0] = new fi.alavesa.superbvehicles.pack.HudPackBuilder(hudZip, layout, colours, cctvIncludes).build(); } catch (Exception e) { getLogger().warning("Shader HUD pack build failed: " + e + " - players get the text HUD"); } }
            else hudZip.delete();
        }, err -> {
            packBuilding = false;
            if (err != null) { getLogger().severe("Pack build failed: " + err.getCause()); if (then != null) then.accept(null); return; }
            PackBuilder.Result r = box[0];
            lastPack = r;
            types.setRigs(r.rigs());
            getLogger().info("Pack built: " + r.files() + " files, " + (r.bytes() / 1024) + " KB in " + r.millis() + " ms, " + r.rigs().size() + " model(s)" + (r.warnings().isEmpty() ? "" : ", " + r.warnings().size() + " warning(s) - see pack-report.txt"));
            for (String w : r.warnings()) getLogger().warning("pack: " + w);
            if (vehicles != null) vehicles.rigsChanged();
            var hr = hudBox[0];
            if (hr != null) {
                if (hr.problems().isEmpty()) { hud.setAdvances(hr.advances()); getLogger().info("Shader HUD pack built: " + (hr.bytes() / 1024) + " KB (sent as a second pack; clients that cannot load it fall back to the text HUD)."); }
                else for (String pr : hr.problems()) getLogger().warning("Shader HUD pack NOT built: " + pr);
            } else if (!buildHud) getLogger().info("Shader HUD disabled (hud.shader.enabled false, or this server is not Minecraft " + getConfig().getString("hud.shader.minecraft-version", "26.3") + ") - text HUD only.");
            host.packChanged();
            if (then != null) then.accept(r);
        });
    }

    /** Simulate every vehicle type briefly on a flat floor and warn about types that would barely move. */
    public void selfCheck() {
        for (fi.alavesa.superbvehicles.core.VehicleType t : types.all()) {
            try { String w = fi.alavesa.superbvehicles.physics.PhysicsSelfCheck.any(t); if (w != null) getLogger().warning("self-check: " + w); }
            catch (Exception e) { getLogger().warning("self-check of " + t.id + " failed: " + e); }
        }
    }

    /** Colours this plugin itself sends (messages.yml, named colours): none may fall in the HUD marker range. */
    private java.util.List<Integer> pluginColours() {
        java.util.List<Integer> out = new java.util.ArrayList<>();
        for (net.kyori.adventure.text.format.NamedTextColor c : net.kyori.adventure.text.format.NamedTextColor.NAMES.values()) out.add(c.value());
        for (String s : messages.rawAll()) out.addAll(fi.alavesa.superbvehicles.pack.HudPackBuilder.colorsIn(s));
        return out;
    }

    public Keys keys() { return keys; }
    public Sched sched() { return sched; }
    public Messages messages() { return messages; }
    public TypeRegistry types() { return types; }
    public PackHost host() { return host; }
    public PackBuilder.Result lastPack() { return lastPack; }
    public boolean packBuilding() { return packBuilding; }
    public fi.alavesa.superbvehicles.core.VehicleManager vehicles() { return vehicles; }
    public fi.alavesa.superbvehicles.seat.SeatManager seats() { return seats; }
    public fi.alavesa.superbvehicles.weapon.ProjectileManager projectiles() { return projectiles; }
    public fi.alavesa.superbvehicles.hud.HudManager hud() { return hud; }
    public fi.alavesa.superbvehicles.seat.ChaseCamera camera() { return camera; }
    public fi.alavesa.superbvehicles.damage.DamageModel damage() { return damage; }
    public fi.alavesa.superbvehicles.core.Persistence persistence() { return persistence; }
    public fi.alavesa.superbvehicles.core.Items items() { return items; }
    public fi.alavesa.superbvehicles.net.VehicleNetworkAndSleepManager network() { return network; }
    public fi.alavesa.superbvehicles.seat.PassengerAndSafeDismountController passengers() { return passengers; }
    public double cfg(String key, double def) { return getConfig().getDouble(key, def); }
    public boolean flag(String key, boolean def) { return getConfig().getBoolean(key, def); }
}
