package fi.alavesa.superbvehicles.pack;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import javax.imageio.ImageIO;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.Random;

/**
 * Procedural damage art for the generated pack (0.9.0), original like the placeholder textures:
 * <ul>
 *   <li>{@link #crackOverlay}: a copy of a model texture with glass cracks drawn over it. Only WINDOW parts use the
 *       copy (their "cracked" item model points at it), so the cracks may cover the whole atlas - whatever region of
 *       it the glass faces map to, they show cracks. Stars of radiating lines with short cross-links are tiled every
 *       16..64 px so no face region is left blank.</li>
 *   <li>{@link #bulletHole}: a 16x16 decal - a dark hole, a lighter torn rim fading out, a few radial scratches, the
 *       rest transparent. Drawn on a flat quad ({@link #decalModel}) that the renderer lays on the struck panel.</li>
 * </ul>
 * Everything is deterministic (seeded), so a rebuilt pack has the same bytes and the same sha1.
 */
public final class DamageTextures {
    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();

    private DamageTextures() { }

    /** The texture with cracks drawn over it; the input itself when it cannot be decoded. */
    public static byte[] crackOverlay(byte[] png) {
        if (png == null || png.length == 0) return png;
        try {
            BufferedImage src = ImageIO.read(new ByteArrayInputStream(png));
            if (src == null) return png;
            int w = src.getWidth(), h = src.getHeight();
            BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
            Graphics2D g = img.createGraphics();
            g.drawImage(src, 0, 0, null);
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_OFF);   // crisp 1 px lines, pixel-art style
            Random r = new Random(0x5bbc0de ^ ((long) w << 20) ^ h);
            int cell = Math.max(16, Math.min(64, Math.min(w, h) / 2));
            for (int cy = cell / 2; cy < h + cell / 2; cy += cell) for (int cx = cell / 2; cx < w + cell / 2; cx += cell) {
                int ox = cx + r.nextInt(cell / 2) - cell / 4, oy = cy + r.nextInt(cell / 2) - cell / 4;
                star(g, r, ox, oy, cell * 0.55);
            }
            g.dispose();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            ImageIO.write(img, "png", out);
            return out.toByteArray();
        } catch (Exception e) { return png; }
    }

    /** One impact star: 5-8 jagged rays, each with 1-2 short side cracks, bright core and a faint wide halo. */
    private static void star(Graphics2D g, Random r, int ox, int oy, double radius) {
        int rays = 5 + r.nextInt(4);
        double a0 = r.nextDouble() * Math.PI * 2;
        for (int i = 0; i < rays; i++) {
            double a = a0 + i * Math.PI * 2 / rays + (r.nextDouble() - 0.5) * 0.6;
            double len = radius * (0.5 + r.nextDouble() * 0.5);
            double x = ox, y = oy;
            int segs = 3 + r.nextInt(3);
            for (int s = 0; s < segs; s++) {
                double seg = len / segs;
                double na = a + (r.nextDouble() - 0.5) * 0.7;
                double nx = x + Math.cos(na) * seg, ny = y + Math.sin(na) * seg;
                g.setStroke(new BasicStroke(1f));
                g.setColor(new Color(235, 245, 255, 150 - s * 25));
                g.drawLine((int) Math.round(x), (int) Math.round(y), (int) Math.round(nx), (int) Math.round(ny));
                if (r.nextDouble() < 0.5) {
                    double ba = na + (r.nextBoolean() ? 1 : -1) * (0.6 + r.nextDouble() * 0.8), bl = seg * (0.4 + r.nextDouble() * 0.6);
                    g.setColor(new Color(220, 235, 250, 90));
                    g.drawLine((int) Math.round(nx), (int) Math.round(ny), (int) Math.round(nx + Math.cos(ba) * bl), (int) Math.round(ny + Math.sin(ba) * bl));
                }
                x = nx; y = ny;
            }
        }
        g.setColor(new Color(255, 255, 255, 110));
        g.fillRect(ox - 1, oy - 1, 2, 2);
    }

    /** 16x16 bullet-hole decal (ARGB, transparent outside the rim). */
    public static byte[] bulletHole() {
        try {
            int n = 16;
            BufferedImage img = new BufferedImage(n, n, BufferedImage.TYPE_INT_ARGB);
            Random r = new Random(0xb0771e);
            double cx = 7.5, cy = 7.5;
            for (int y = 0; y < n; y++) for (int x = 0; x < n; x++) {
                double d = Math.hypot(x - cx, y - cy);
                int argb = 0;
                if (d < 2.6) argb = 0xFF000000 | (0x0A0A0A + r.nextInt(8));                        // the hole
                else if (d < 4.2) { int v = 0x30 + r.nextInt(0x18); argb = (0xE0 << 24) | (v << 16) | (v << 8) | v; }   // torn, shadowed metal
                else if (d < 6.0) { int v = 0x70 + r.nextInt(0x30); int a = (int) (200 * (6.0 - d) / 1.8); argb = (a << 24) | (v << 16) | (v << 8) | v; }   // bright rim fading out
                img.setRGB(x, y, argb);
            }
            // radial scratches
            for (int i = 0; i < 6; i++) {
                double a = r.nextDouble() * Math.PI * 2, len = 5.5 + r.nextDouble() * 2;
                for (double t = 4; t < len; t += 0.5) {
                    int x = (int) Math.round(cx + Math.cos(a) * t), y = (int) Math.round(cy + Math.sin(a) * t);
                    if (x >= 0 && y >= 0 && x < n && y < n) img.setRGB(x, y, 0x90000000 | 0x404040);
                }
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            ImageIO.write(img, "png", out);
            return out.toByteArray();
        } catch (Exception e) { return CompositeBuilder.placeholderPng(1); }
    }

    /**
     * A 16x16 px quad in the XY plane at the model centre (z = 8), both sides textured: 1 block at scale 1, laid on a
     * panel by the renderer with its +Z pointing along the surface normal. No "shade" key: 26.3 dropped it.
     */
    public static String decalModel(String texture) {
        JsonObject model = new JsonObject();
        JsonObject textures = new JsonObject(); textures.addProperty("0", texture); textures.addProperty("particle", texture);
        model.add("textures", textures);
        JsonArray elements = new JsonArray();
        JsonObject e = new JsonObject();
        e.add("from", CompositeBuilder.arr(0, 0, 7.98)); e.add("to", CompositeBuilder.arr(16, 16, 8.02));
        JsonObject faces = new JsonObject();
        for (String f : new String[]{"north", "south"}) { JsonObject face = new JsonObject(); face.add("uv", CompositeBuilder.arr(0, 0, 16, 16)); face.addProperty("texture", "#0"); faces.add(f, face); }
        e.add("faces", faces);
        elements.add(e);
        model.add("elements", elements);
        return GSON.toJson(model);
    }
}
