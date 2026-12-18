package at.esoren.vystormworlds.land;

import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

/**
 * A change of the generator of an existing world, as the admin confirmed it ({@code plugins/VystormWorlds/switch/<world>/plan.yml}).
 * Stages: {@link Stage#PREGEN} (the land up to {@link #from} blocks is generated first, with the old generator),
 * {@link Stage#RESTART} (applied at the next server start, before the world loads), {@link Stage#JOIN} (the band
 * around the old land is generated and joined), {@link Stage#DONE}. {@link Stage#CHECK} (1.26.0): the game version
 * changed; when the world loads, the new vanilla land at the border is compared with the old land and the plan goes on
 * to {@link Stage#JOIN} only if it differs.
 *
 * <p>The same plan joins the old land after a change of the generator zones of an existing world and after a change of
 * the game version (1.26.0, {@link #kind}); those plans are kept apart from the generator changes.
 */
public final class SwitchPlan {
    public enum Stage { PREGEN, RESTART, JOIN, DONE, CHECK }

    /** What vanilla terrain new land gets: unchanged, normal or Large Biomes. */
    public enum Vanilla {
        KEEP(null), NORMAL(GenSettings.NORMAL), LARGE(GenSettings.LARGE);

        public final String settings;

        Vanilla(String settings) { this.settings = settings; }

        public static Vanilla parse(String text) {
            return switch (text == null ? "" : text.toLowerCase(Locale.ROOT)) {
                case "normal", "default", "overworld" -> NORMAL;
                case "large", "large-biomes", "large_biomes", "largebiomes" -> LARGE;
                default -> KEEP;
            };
        }

        public String id() { return this == LARGE ? "large" : this == NORMAL ? "normal" : "keep"; }
    }

    public static final int DEFAULT_BAND = 64, MIN_BAND = 16, MAX_BAND = 256;
    /** the kind of the join after taller terrain was switched on (1.28.0) */
    public static final String TALL = "tall";

    public final String world;
    /** the dimension folder of the world (with region/ and data/) */
    public final Path folder;
    public Stage stage = Stage.RESTART;
    public Vanilla vanilla = Vanilla.KEEP;
    /** the plugin generator new land gets ("" = vanilla), or null to leave the generator as it is */
    public String generator;
    /** the generator the world had before (for the report and the way back) */
    public String before = "";
    /**
     * the server's main world: its terrain setting is read before any plugin starts, so it is written while the server
     * runs (after a save) and takes effect at the next start
     */
    public boolean main;
    public int band = DEFAULT_BAND;
    /** the old land reaches at least this far from the center (0 = the land that exists) */
    public int from;
    public int centerX, centerZ;
    /** pregeneration: the next ring index; join: the next band index */
    public long progress;
    public String by = "", created = "";
    public List<String> log = new ArrayList<>();
    /** what the join is for (1.26.0): "switch" (generator change), "zones" (zone change), "version" (game version change) */
    public String kind = "switch";
    /** what the world loads with after this change (its zones or the game version); the same target is not read twice */
    public String target = "";
    /** the game versions before and after (version joins) */
    public String versionFrom = "", versionTo = "";
    /** the version check found nothing to join: the world keeps its land without a join */
    public boolean nothing;
    /** 1.28.0, kind "tall": land below this y is as before; above it the new land is {@link #tallStretch} times taller */
    public int tallFrom;
    public double tallStretch = 1;

    public SwitchPlan(String world, Path folder) { this.world = world; this.folder = folder; }

    public static File file(File root, String world) { return new File(new File(root, world.toLowerCase(Locale.ROOT)), "plan.yml"); }

    public static SwitchPlan read(File file) throws IOException {
        YamlConfiguration y = new YamlConfiguration();
        try { y.load(file); } catch (InvalidConfigurationException bad) { throw new IOException(file + ": " + bad.getMessage()); }
        SwitchPlan p = new SwitchPlan(y.getString("world", ""), Path.of(y.getString("folder", ".")));
        try { p.stage = Stage.valueOf(y.getString("stage", "RESTART").toUpperCase(Locale.ROOT)); } catch (IllegalArgumentException bad) { p.stage = Stage.DONE; }
        p.vanilla = Vanilla.parse(y.getString("vanilla", "keep"));
        p.generator = y.isSet("generator") ? y.getString("generator", "") : null;
        p.before = y.getString("before", "");
        p.main = y.getBoolean("main", false);
        p.band = clampBand(y.getInt("band", DEFAULT_BAND));
        p.from = Math.max(0, y.getInt("from", 0));
        p.centerX = y.getInt("center-x", 0);
        p.centerZ = y.getInt("center-z", 0);
        p.progress = y.getLong("progress", 0);
        p.by = y.getString("by", "");
        p.created = y.getString("created", "");
        p.log = new ArrayList<>(y.getStringList("log"));
        p.kind = y.getString("kind", "switch");
        p.target = y.getString("target", "");
        p.versionFrom = y.getString("version-from", "");
        p.versionTo = y.getString("version-to", "");
        p.nothing = y.getBoolean("nothing", false);
        p.tallFrom = y.getInt("tall-from", 0);
        p.tallStretch = y.getDouble("tall-stretch", 1);
        return p;
    }

    public void write(File file) throws IOException { DeepPlan.writeText(file, text()); }

    /** The plan as YAML (cheap, no file access). */
    public String text() {
        YamlConfiguration y = new YamlConfiguration();
        y.options().setHeader(List.of("Vystorm Worlds: a change of the generator of " + world + ". Written by the plugin; /worlds generator " + world + " status shows it."));
        y.set("world", world);
        y.set("folder", folder.toString());
        y.set("stage", stage.name().toLowerCase(Locale.ROOT));
        y.set("vanilla", vanilla.id());
        if (generator != null) y.set("generator", generator);
        y.set("before", before);
        y.set("main", main);
        y.set("band", band);
        y.set("from", from);
        y.set("center-x", centerX);
        y.set("center-z", centerZ);
        y.set("progress", progress);
        y.set("by", by);
        y.set("created", created);
        y.set("log", log);
        if (!kind.equals("switch")) {
            y.set("kind", kind);
            y.set("target", target);
            if (!versionFrom.isEmpty() || !versionTo.isEmpty()) { y.set("version-from", versionFrom); y.set("version-to", versionTo); }
            if (nothing) y.set("nothing", true);
            if (kind.equals(TALL)) { y.set("tall-from", tallFrom); y.set("tall-stretch", tallStretch); }
        }
        return y.saveToString();
    }

    public static int clampBand(int band) { return Math.max(MIN_BAND, Math.min(MAX_BAND, band)); }

    /** chunks of the pregeneration, in rings around the center: ring r has the chunks at Chebyshev distance r */
    public int rings() { return from <= 0 ? 0 : (from >> 4) + 1; }

    /** whether a chunk (by its center) lies within {@link #from} blocks of the center */
    public boolean inside(int cx, int cz) {
        double dx = (cx << 4) + 8 - centerX, dz = (cz << 4) + 8 - centerZ;
        return dx * dx + dz * dz <= (double) from * from;
    }
}
