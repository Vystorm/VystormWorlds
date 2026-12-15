package at.esoren.vystormworlds.land;

import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

/**
 * A deeper overworld as the admin confirmed it ({@code plugins/VystormWorlds/deep/plan.yml}). The overworld height is
 * one setting of the whole server (the dimension type), so the plan covers every overworld that uses it: each gets its
 * own stage, way and progress. Stages: {@link Stage#RESTART} (the data pack is written, the next start applies it),
 * {@link Stage#FILL} (the chunks that existed are filled below their old bottom), {@link Stage#DONE}.
 */
public final class DeepPlan {
    public enum Stage { RESTART, FILL, DONE }

    /**
     * How the new underground below old chunks is made: from the world's own generator (a hidden copy of the world
     * with the same seed and terrain generates the same columns), or by Worlds itself (deepslate, caves, ores, lava
     * near the bottom) where the generator cannot be asked, or not at all (void worlds).
     */
    public enum Way { GENERATOR, OWN, NONE }

    /** One world of the plan. */
    public static final class Entry {
        public final String world;
        public Path folder;
        public Stage stage = Stage.RESTART;
        public Way way = Way.GENERATOR;
        /** vanilla terrain settings of the world (minecraft:overworld, large_biomes, amplified) for the hidden copy */
        public String settings = "";
        public long seed;
        public boolean structures = true;
        public long progress, filled, total;

        public Entry(String world, Path folder) { this.world = world; this.folder = folder; }
    }

    public static final int LAVA_ROWS = 10;

    public int oldMin, newMin, top;
    public String by = "", created = "";
    public final Map<String, Entry> worlds = new LinkedHashMap<>();
    public List<String> log = new ArrayList<>();

    public Entry entry(String world) { return worlds.get(world.toLowerCase(Locale.ROOT)); }

    public void add(Entry e) { worlds.put(e.world.toLowerCase(Locale.ROOT), e); }

    /** the furthest stage still open: RESTART while any world waits for the start, FILL while any fills, else DONE */
    public Stage stage() {
        Stage s = Stage.DONE;
        for (Entry e : worlds.values()) if (e.stage.ordinal() < s.ordinal()) s = e.stage;
        return s;
    }

    public static File file(File root) { return new File(root, "plan.yml"); }

    /** Checks a requested new bottom; returns a lang key for the problem, or null when it is fine. */
    public static String validate(int currentMin, int top, int newMin) {
        if (newMin % 16 != 0) return "deep-multiple";
        if (newMin >= currentMin) return "deep-not-lower";
        if (newMin < -2032 || top - newMin > 4064) return "deep-range";
        return null;
    }

    public static DeepPlan read(File file) throws IOException {
        YamlConfiguration y = new YamlConfiguration();
        try { y.load(file); } catch (InvalidConfigurationException bad) { throw new IOException(file + ": " + bad.getMessage()); }
        DeepPlan p = new DeepPlan();
        p.oldMin = y.getInt("old-min-y", -64);
        p.newMin = y.getInt("new-min-y", -64);
        p.top = y.getInt("top", 320);
        p.by = y.getString("by", "");
        p.created = y.getString("created", "");
        p.log = new ArrayList<>(y.getStringList("log"));
        ConfigurationSection worlds = y.getConfigurationSection("worlds");
        if (worlds != null) for (String key : worlds.getKeys(false)) {
            ConfigurationSection s = worlds.getConfigurationSection(key);
            if (s == null) continue;
            Entry e = new Entry(s.getString("name", key), Path.of(s.getString("folder", ".")));
            try { e.stage = Stage.valueOf(s.getString("stage", "RESTART").toUpperCase(Locale.ROOT)); } catch (IllegalArgumentException bad) { e.stage = Stage.DONE; }
            try { e.way = Way.valueOf(s.getString("way", "GENERATOR").toUpperCase(Locale.ROOT)); } catch (IllegalArgumentException bad) { e.way = Way.OWN; }
            e.settings = s.getString("settings", "");
            e.seed = s.getLong("seed", 0);
            e.structures = s.getBoolean("structures", true);
            e.progress = s.getLong("progress", 0);
            e.filled = s.getLong("filled", 0);
            e.total = s.getLong("total", 0);
            p.add(e);
        }
        return p;
    }

    public void write(File file) throws IOException { writeText(file, text()); }

    /** Writes text made by {@link #text} (any thread): to a temporary file, then moved over the old one. */
    public static void writeText(File file, String text) throws IOException {
        file.getParentFile().mkdirs();
        File temp = new File(file.getParentFile(), file.getName() + ".new");
        java.nio.file.Files.writeString(temp.toPath(), text, java.nio.charset.StandardCharsets.UTF_8);
        java.nio.file.Files.move(temp.toPath(), file.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE);
    }

    /** The plan as YAML (cheap, no file access). */
    public String text() {
        YamlConfiguration y = new YamlConfiguration();
        y.options().setHeader(List.of("Vystorm Worlds: the overworld is made deeper (from y " + oldMin + " down to y " + newMin + "). Written by the plugin; /worlds height WORLD shows it."));
        y.set("old-min-y", oldMin);
        y.set("new-min-y", newMin);
        y.set("top", top);
        y.set("by", by);
        y.set("created", created);
        for (Entry e : worlds.values()) {
            String k = "worlds." + e.world.toLowerCase(Locale.ROOT).replace('.', '_');
            y.set(k + ".name", e.world);
            y.set(k + ".folder", e.folder.toString());
            y.set(k + ".stage", e.stage.name().toLowerCase(Locale.ROOT));
            y.set(k + ".way", e.way.name().toLowerCase(Locale.ROOT));
            y.set(k + ".settings", e.settings);
            y.set(k + ".seed", e.seed);
            y.set(k + ".structures", e.structures);
            y.set(k + ".progress", e.progress);
            y.set(k + ".filled", e.filled);
            y.set(k + ".total", e.total);
        }
        y.set("log", log);
        return y.saveToString();
    }
}
