package fi.alavesa.superbvehicles.pack;

import fi.alavesa.superbvehicles.bbmodel.BbModel;
import fi.alavesa.superbvehicles.bbmodel.BbParser;
import fi.alavesa.superbvehicles.bbmodel.BoneRole;
import fi.alavesa.superbvehicles.bbmodel.Rig;
import fi.alavesa.superbvehicles.core.VehicleType;
import org.bukkit.configuration.MemoryConfiguration;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** 0.9.0 pack output: panel boxes per bone, hinged doors and a hood in the wheeled placeholder, cracked-glass variants of the window parts, the decal art. */
class PanelsAndCrackedGlassTest {
    static BbModel pickup() throws Exception {
        MemoryConfiguration c = new MemoryConfiguration();
        c.set("class", "wheeled");
        c.set("seats", List.of(Map.of("name", "driver", "locator", "seat_driver", "role", "driver"), Map.of("name", "passenger", "locator", "seat_2", "role", "passenger")));
        VehicleType t = new VehicleType("pickup", c, null);
        return BbParser.parse(PlaceholderModels.forType(t), "pickup");
    }

    @Test void wheeledPlaceholderHasDoorsWindowsAndAHoodByConvention() throws Exception {
        BbModel m = pickup();
        for (String n : new String[]{"door_l", "door_r", "hood", "windshield", "window_fl", "window_fr"}) assertNotNull(m.bone(n), n);
        assertEquals(BoneRole.DOOR, BoneRole.of("door_l")); assertEquals(BoneRole.HOOD, BoneRole.of("hood")); assertEquals(BoneRole.TRUNK, BoneRole.of("trunk"));
        assertEquals(BoneRole.WINDOW, BoneRole.of("windshield")); assertEquals(BoneRole.WINDOW, BoneRole.of("window_rr")); assertEquals(BoneRole.WINDOW, BoneRole.of("rear_window"));
        assertEquals(BoneRole.BODY, BoneRole.of("body"), "'boot' must not steal 'body'");
        assertTrue(BoneRole.DOOR.hinged() && BoneRole.HOOD.hinged() && BoneRole.TRUNK.hinged() && !BoneRole.WINDOW.hinged());
        assertEquals(m.bone("door_l"), m.bone("window_fl").parent, "the door window rides the door");
    }

    @Test void panelsAreBoxesOfEachBonesOwnCubesInTheOwnersFrame() throws Exception {
        BbModel m = pickup();
        CompositeBuilder.Output out = CompositeBuilder.build(m, "sbv", "pickup", Map.of(), List.of(), Map.of(), false, List.copyOf(m.animations.keySet()));
        Rig rig = out.rig();
        Rig.Panel door = rig.panel(m.bone("door_l"));
        assertNotNull(door);
        assertSame(m.bone("door_l"), door.owner, "a door is animatable: it owns its own panel");
        assertEquals(BoneRole.DOOR, door.role);
        assertEquals(1.2, door.max[0] - door.min[0], 1e-6, "a thin panel");
        assertEquals(14, door.max[1] - door.min[1], 1e-6);
        assertEquals(14, door.max[2] - door.min[2], 1e-6);
        assertEquals(m.bone("door_l").origin[2], door.min[2], 1e-6, "the hinge is at the panel's front edge");
        Rig.Panel wheel = rig.panel(m.bone("wheel_fl"));
        assertNotNull(wheel, "a wheel has a panel even though it is folded into the hull");
        assertNull(wheel.owner, "folded into the static root: the root matrix moves it");
        assertEquals(BoneRole.WHEEL, wheel.role);
        assertNull(rig.panel(m.bone("hitbox_hull")), "hitbox marker cubes are not panels");
        Rig.Panel ws = rig.panel(m.bone("windshield"));
        assertNotNull(ws); assertEquals(BoneRole.WINDOW, ws.role);
        for (Rig.Panel p : rig.panels) for (int i = 0; i < 3; i++) assertTrue(p.max[i] >= p.min[i], p.name());
    }

    @Test void windowPartsGetACrackedVariantWithCrackedTextures() throws Exception {
        BbModel m = pickup();
        CompositeBuilder.Output out = CompositeBuilder.build(m, "sbv", "pickup", Map.of(), List.of(), Map.of(), false, List.copyOf(m.animations.keySet()));
        Rig rig = out.rig();
        Rig.Part ws = rig.partsByBone.get(m.bone("windshield").uuid);
        assertNotNull(ws);
        assertEquals("sbv:pickup/default/p" + ws.index + "_cracked", ws.crackedModel.get("default"));
        assertTrue(out.files().containsKey("assets/sbv/items/pickup/default/p" + ws.index + "_cracked.json"));
        String model = new String(out.files().get("assets/sbv/models/item/pickup/default/p" + ws.index + "_cracked.json"));
        assertTrue(model.contains("/cracked/"), "points at the cracked atlas: " + model);
        byte[] plain = out.files().get("assets/sbv/textures/item/pickup/default/pickup.png"), cracked = out.files().get("assets/sbv/textures/item/pickup/default/cracked/pickup.png");
        assertNotNull(plain); assertNotNull(cracked);
        assertFalse(java.util.Arrays.equals(plain, cracked), "cracks were drawn");
        BufferedImage a = ImageIO.read(new ByteArrayInputStream(plain)), b = ImageIO.read(new ByteArrayInputStream(cracked));
        assertEquals(a.getWidth(), b.getWidth()); assertEquals(a.getHeight(), b.getHeight());
        int changed = 0;
        for (int y = 0; y < a.getHeight(); y++) for (int x = 0; x < a.getWidth(); x++) if (a.getRGB(x, y) != b.getRGB(x, y)) changed++;
        assertTrue(changed > a.getWidth() * a.getHeight() / 40 && changed < a.getWidth() * a.getHeight() / 2, "cracks, not a repaint: " + changed + " px changed");
        Rig.Part body = rig.partsByBone.get(m.bone("body").uuid);
        assertTrue(body.crackedModel.isEmpty(), "only glass cracks");
        // deterministic: the same bytes every build (same pack sha1)
        assertArrayEquals(cracked, DamageTextures.crackOverlay(plain));
    }

    @Test void decalArtIsAFlatQuadWithATransparentRim() throws Exception {
        byte[] png = DamageTextures.bulletHole();
        BufferedImage img = ImageIO.read(new ByteArrayInputStream(png));
        assertEquals(16, img.getWidth());
        assertEquals(0, (img.getRGB(0, 0) >>> 24), "corners transparent");
        assertEquals(0xFF, (img.getRGB(7, 7) >>> 24), "the hole is opaque");
        assertArrayEquals(png, DamageTextures.bulletHole(), "deterministic");
        String model = DamageTextures.decalModel("sbv:item/decals/bullet_hole");
        assertTrue(model.contains("\"north\"") && model.contains("\"south\"") && !model.contains("\"up\""), "two-sided quad, no edges");
        assertFalse(model.contains("shade"), "26.3 dropped the shade key");
    }
}
