package fi.alavesa.superbvehicles.pack;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.FileTime;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/**
 * Makes the HUD pack that is actually SENT to players safe to be the top resource pack.
 * <p>
 * Minecraft runs only one copy of {@code core/text}: the one in the topmost pack. Radio, IdCards, SCP079 and
 * Intercom each build their text shader on top of the previous plugin's - starting from this plugin's HUD pack
 * ({@code SuperbVehicles-hud.zip}) - so the last of them carries everybody's hooks, and they take care to end up
 * on top. But this plugin sends its HUD pack again later (a player switching the HUD mode, a pack rebuild), and
 * then ITS shader, which knows only the vehicle HUD and CCTV, is on top: the other plugins' HUD text is no longer
 * moved into place and piles up at the top of the screen.
 * <p>
 * So the pack that is sent ({@code SuperbVehicles-hud-served.zip}) is the HUD pack with the text shader of the
 * most complete sibling pack found on disk, plus that pack's shader include files. Whichever of the two packs
 * ends up on top, the same shader runs. The sibling's shader is only taken when it contains this plugin's own
 * hook - that is, when it really was built on top of ours. {@code SuperbVehicles-hud.zip} itself is left as
 * built: the siblings read it, and they must keep finding the plain shader there.
 */
public final class HudAdopt {

    private static final String VERTEX = "assets/minecraft/shaders/core/text.vsh", FRAGMENT = "assets/minecraft/shaders/core/text.fsh";
    /** Present in every text shader that carries the vehicle HUD (see HudShaders). */
    private static final String OWN_HOOK = "sbvHud(";
    private static final FileTime FIXED_TIME = FileTime.fromMillis(1_700_000_000_000L);

    /** @param from name of the plugin whose shader was adopted, or null when the HUD pack is served as built */
    public record Result(String from, String problem) { }

    private HudAdopt() { }

    /**
     * @param base       the HUD pack as built
     * @param candidates sibling pack zips, most complete first (name -> file); missing files are skipped
     * @param out        where the served pack is written
     */
    public static Result build(File base, List<Map.Entry<String, File>> candidates, File out) {
        Map<String, byte[]> files = new TreeMap<>();
        try {
            readAll(base, files);
        } catch (IOException e) {
            return new Result(null, "could not read " + base.getName() + ": " + e.getMessage());
        }
        String from = null;
        for (Map.Entry<String, File> candidate : candidates) {
            File zip = candidate.getValue();
            if (!zip.isFile()) continue;
            try (ZipFile z = new ZipFile(zip)) {
                ZipEntry v = z.getEntry(VERTEX), f = z.getEntry(FRAGMENT);
                if (v == null || f == null) continue;
                byte[] vertex = read(z, v), fragment = read(z, f);
                // only a shader that was built on top of ours draws the vehicle HUD as well
                if (!new String(vertex, StandardCharsets.UTF_8).contains(OWN_HOOK)) continue;
                for (ZipEntry e : java.util.Collections.list(z.entries())) {
                    String name = e.getName();
                    // the sibling's copies of OUR files may be older than the ones just built: ours win
                    if (e.isDirectory() || !name.matches("assets/[a-z0-9_.-]+/shaders/include/.+") || name.startsWith("assets/minecraft/") || files.containsKey(name)) continue;
                    files.put(name, read(z, e));
                }
                files.put(VERTEX, vertex);
                files.put(FRAGMENT, fragment);
                from = candidate.getKey();
                break;
            } catch (IOException e) {
                // an unreadable sibling (being rewritten right now): try the next one, and again on the next check
            }
        }
        try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream(256 * 1024);
            try (ZipOutputStream z = new ZipOutputStream(bytes)) {
                for (Map.Entry<String, byte[]> file : files.entrySet()) {
                    ZipEntry e = new ZipEntry(file.getKey());
                    e.setLastModifiedTime(FIXED_TIME); // same content, same bytes, same sha1: clients keep their copy
                    z.putNextEntry(e);
                    z.write(file.getValue());
                    z.closeEntry();
                }
            }
            byte[] data = bytes.toByteArray();
            if (out.isFile() && java.util.Arrays.equals(Files.readAllBytes(out.toPath()), data)) return new Result(from, null);
            File tmp = new File(out.getParentFile(), out.getName() + ".tmp");
            Files.write(tmp.toPath(), data);
            Files.move(tmp.toPath(), out.toPath(), StandardCopyOption.REPLACE_EXISTING);
            return new Result(from, null);
        } catch (IOException e) {
            return new Result(null, "could not write " + out.getName() + ": " + e.getMessage());
        }
    }

    /** Size and time of the files {@link #build} reads: changes when one of them is rebuilt. */
    public static String signature(File base, List<Map.Entry<String, File>> candidates) {
        StringBuilder sb = new StringBuilder().append(base.length()).append(':').append(base.lastModified()).append(';');
        for (Map.Entry<String, File> c : candidates) sb.append(c.getValue().length()).append(':').append(c.getValue().lastModified()).append(';');
        return sb.toString();
    }

    private static void readAll(File zip, Map<String, byte[]> into) throws IOException {
        try (ZipFile z = new ZipFile(zip)) {
            for (ZipEntry e : java.util.Collections.list(z.entries())) if (!e.isDirectory()) into.put(e.getName(), read(z, e));
        }
    }

    private static byte[] read(ZipFile z, ZipEntry e) throws IOException {
        try (InputStream in = z.getInputStream(e)) {
            return in.readAllBytes();
        }
    }
}
