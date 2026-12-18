package at.esoren.vystormworlds;

import at.esoren.vystormworlds.land.LandSwitch;
import at.esoren.vystormworlds.land.SwitchPlan;
import at.esoren.vystormworlds.land.VersionCheck;
import at.esoren.vystormworlds.zones.VanillaHeights;
import at.esoren.vystormworlds.zones.ZoneGenerator;
import at.esoren.vystormworlds.zones.ZoneSet;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.IntBinaryOperator;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.World;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.world.WorldLoadEvent;
import org.bukkit.plugin.Plugin;

/**
 * Snap edges to the land a world already has (1.26.0). Vystorm Worlds writes down, per world, with which generator
 * zones and which game version it was last loaded. When a world loads with other zones, or the server runs another
 * game version, the chunks that exist are read from the region files before the world loads, and new land next to
 * them is joined to them over a band, like after a generator change ({@link LandSwitch}): zones added to a world that
 * was already played meet the old land without a wall, and so does the land of a new game version (only where its
 * terrain really differs at the border: {@link VersionCheck}).
 */
final class ExistingLand implements Listener {
    static final String FOLDER = "existing-land";
    static final String RECORDS = "worlds.yml";
    static final String ZONES = "zones", VERSION = "version";

    private final FullMode plugin;
    private final LandSwitch land;

    ExistingLand(FullMode plugin) {
        this.plugin = plugin;
        this.land = new LandSwitch(plugin.owner(), FOLDER, plan -> { }, (w, x, z) -> plugin.core().compat().platform().getChunkAtAsync(w, x, z), new LandSwitch.Checker() {
            @Override public VersionCheck.Sampler sampler(World world) { return ExistingLand.sampler(world); }
            @Override public double threshold() { return ExistingLand.threshold(plugin.owner().getConfig()); }
            @Override public java.util.function.DoubleBinaryOperator vanillaShare(World world) { return ExistingLand.vanillaShare(world); }
            @Override public java.util.function.DoubleBinaryOperator zoneFade(World world) {
                return world.getGenerator() instanceof ZoneGenerator zones && zones.fades(world) ? (x, z) -> zones.pluginDistance(world, x, z) : null;
            }
        });
    }

    LandSwitch land() { return land; }

    // ------------------------------------------------------------------ settings

    static boolean zoneJoin(FileConfiguration c) { return c.getBoolean("zones.join-old-land", true); }
    static int zoneBand(FileConfiguration c) { return SwitchPlan.clampBand(c.getInt("zones.join-band", SwitchPlan.DEFAULT_BAND)); }
    static boolean versionJoin(FileConfiguration c) { return c.getBoolean("version-join.enabled", true); }
    static int versionBand(FileConfiguration c) { return SwitchPlan.clampBand(c.getInt("version-join.band", SwitchPlan.DEFAULT_BAND)); }
    static double threshold(FileConfiguration c) { return Math.max(1, Math.min(64, c.getDouble("version-join.threshold", 3))); }

    // ------------------------------------------------------------------ what a world was loaded with

    /** The game version: data version (0 if the server does not tell it) and the version name. */
    record Version(int data, String game) {
        static Version now() {
            int data = 0;
            try { data = dataVersion(); } catch (RuntimeException | LinkageError unknown) { data = 0; }
            String game = Bukkit.getBukkitVersion();
            return new Version(data, name(game));
        }

        @SuppressWarnings("deprecation")
        private static int dataVersion() { return Bukkit.getUnsafe().getDataVersion(); }

        /** "26.3-R0.1-SNAPSHOT" or "26.3.build.2659-alpha" -> "26.3" */
        static String name(String bukkit) {
            int dash = bukkit.indexOf('-');
            String game = dash > 0 ? bukkit.substring(0, dash) : bukkit;
            int build = game.indexOf(".build");
            return build > 0 ? game.substring(0, build) : game;
        }

        boolean differs(Version other) {
            if (data > 0 && other.data > 0) return data != other.data;
            return !game.equals(other.game);
        }

        String text() { return game + (data > 0 ? " (data " + data + ")" : ""); }
    }

    /** A world as it was loaded last: its dimension folder, zones and game version. */
    record Record(String name, String folder, String zones, Version version) {}

    /** The zones of a world as one line ("" = none); only the zones that are on and the centre change the land. */
    static String fingerprint(ZoneSet zones) {
        ZoneSet active = zones.active();
        if (active.isEmpty()) return "";
        List<String> parts = new ArrayList<>();
        for (var zone : active.zones()) parts.add(zone.toString());
        return String.join("; ", parts) + " @" + active.centerX() + " " + active.centerZ();
    }

    static File records(File dataFolder) { return new File(new File(dataFolder, FOLDER), RECORDS); }

    static Map<String, Record> read(File file, Logger log) {
        Map<String, Record> out = new LinkedHashMap<>();
        if (!file.isFile()) return out;
        YamlConfiguration y = new YamlConfiguration();
        y.options().pathSeparator('/');
        try { y.load(file); }
        catch (IOException | InvalidConfigurationException bad) { log.warning("Vystorm Worlds: " + file + " cannot be read: " + bad.getMessage()); return out; }
        ConfigurationSection worlds = y.getConfigurationSection("worlds");
        if (worlds == null) return out;
        for (String key : worlds.getKeys(false)) {
            ConfigurationSection s = worlds.getConfigurationSection(key);
            if (s == null) continue;
            out.put(key.toLowerCase(Locale.ROOT), new Record(s.getString("name", key), s.getString("folder", ""), s.getString("zones", ""),
                    new Version(s.getInt("data-version", 0), s.getString("game", ""))));
        }
        return out;
    }

    static String text(Map<String, Record> records) {
        YamlConfiguration y = new YamlConfiguration();
        y.options().pathSeparator('/');
        y.options().setHeader(List.of("Vystorm Worlds: with which generator zones and game version each world was loaded last (written by the plugin).",
                "A different value at the next load joins new land to the land that exists then. To pretend an older game version for a test, lower data-version."));
        for (Record r : records.values()) {
            String p = "worlds/" + r.name().toLowerCase(Locale.ROOT) + "/";
            y.set(p + "name", r.name());
            y.set(p + "folder", r.folder());
            y.set(p + "zones", r.zones());
            y.set(p + "data-version", r.version().data());
            y.set(p + "game", r.version().game());
        }
        return y.saveToString();
    }

    static void write(File file, String text) throws IOException {
        file.getParentFile().mkdirs();
        Path temp = file.toPath().resolveSibling(file.getName() + ".new");
        Files.writeString(temp, text, StandardCharsets.UTF_8);
        Files.move(temp, file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }

    /**
     * What changed since the world was loaded last: {@link #ZONES}, {@link #VERSION} or null. A zone change wins: its
     * join covers a version change at the same time.
     */
    static String decide(Record last, String zonesNow, Version now, boolean zoneJoin, boolean versionJoin) {
        if (last == null) return null;
        if (zoneJoin && !last.zones().equals(zonesNow)) return ZONES;
        if (versionJoin && !last.version().game().isEmpty() && last.version().differs(now)) return VERSION;
        return null;
    }

    /** What a plan for this change is about; the same one is never prepared twice. */
    static String target(String zonesNow, Version now) { return "zones: " + zonesNow + " | version: " + now.text(); }

    // ------------------------------------------------------------------ before a world loads

    /**
     * Server start, before the server loads its worlds ({@code onLoad}): every world whose zones in worlds.yml or whose
     * game version differ from its last load gets its old land written down now.
     */
    static void atStart(Plugin owner) {
        if (folia()) return;
        FileConfiguration config = owner.getConfig();
        Logger log = owner.getLogger();
        Map<String, Record> records = read(records(owner.getDataFolder()), log);
        if (records.isEmpty()) return;
        Map<String, String> zones = zonesInRegistry(new File(owner.getDataFolder(), "worlds.yml"), log);
        Version now = Version.now();
        for (Record r : records.values()) {
            // worlds.yml unreadable: the zones are not compared (the world does not load like that anyway); a world gone from it loads without zones
            String zonesNow = zones == null ? r.zones() : zones.getOrDefault(r.name().toLowerCase(Locale.ROOT), "");
            prepare(owner.getDataFolder(), r, zonesNow, now, config, log);
        }
    }

    /** {@code name (lower case) -> fingerprint} of every world in worlds.yml; null if it cannot be read */
    static Map<String, String> zonesInRegistry(File file, Logger log) {
        Map<String, String> out = new LinkedHashMap<>();
        if (!file.isFile()) return out;
        YamlConfiguration y = new YamlConfiguration();
        try { y.load(file); }
        catch (IOException | InvalidConfigurationException bad) { log.warning("Vystorm Worlds: worlds.yml cannot be read for the old land check: " + bad.getMessage()); return null; }
        ConfigurationSection worlds = y.getConfigurationSection("worlds");
        if (worlds == null) return out;
        for (String name : worlds.getKeys(false)) {
            ConfigurationSection s = worlds.getConfigurationSection(name);
            if (s == null) continue;
            out.put(name.toLowerCase(Locale.ROOT), fingerprint(ZoneSet.read(s, new ArrayList<>())));
        }
        return out;
    }

    /** A world of Vystorm Worlds is loaded again while the server runs ({@link WorldManager}): same check for it alone. */
    void beforeLoad(WorldSettings w) {
        if (plugin.folia()) return;
        Map<String, Record> records = known();
        Record r = records.get(w.name.toLowerCase(Locale.ROOT));
        if (r == null) return;
        land.forget(w.name);
        prepare(plugin.owner().getDataFolder(), r, fingerprint(w.zones), Version.now(), plugin.owner().getConfig(), plugin.owner().getLogger());
    }

    /** Writes the old land of one world down if its zones or game version changed since its last load. */
    static void prepare(File dataFolder, Record last, String zonesNow, Version now, FileConfiguration config, Logger log) {
        String kind = decide(last, zonesNow, now, zoneJoin(config), versionJoin(config));
        if (kind == null) {
            if (last != null && !versionJoin(config) && !last.version().game().isEmpty() && last.version().differs(now))
                log.info("Vystorm Worlds: " + last.name() + " was made by game version " + last.version().text() + " and now runs on " + now.text() + "; version-join.enabled is off, so new land at its border is not joined.");
            else if (last != null && !zoneJoin(config) && !last.zones().equals(zonesNow))
                log.info("Vystorm Worlds: " + last.name() + ": generator zones changed; zones.join-old-land is off, so new land next to the old land is not joined.");
            return;
        }
        String target = target(zonesNow, now);
        File planFile = SwitchPlan.file(new File(dataFolder, FOLDER), last.name());
        if (planFile.isFile()) {
            try { if (SwitchPlan.read(planFile).target.equals(target)) return; } // written at an earlier start, the world did not load since
            catch (IOException unreadable) { /* written again below */ }
        }
        Path folder = Path.of(last.folder());
        if (last.folder().isEmpty() || !Files.isDirectory(folder)) {
            log.warning("Vystorm Worlds: " + last.name() + " changed (" + kind + "), but its folder " + last.folder() + " is not there; nothing is joined.");
            return;
        }
        boolean zones = kind.equals(ZONES);
        String note = zones ? "generator zones changed from [" + (last.zones().isEmpty() ? "none" : last.zones()) + "] to [" + (zonesNow.isEmpty() ? "none" : zonesNow) + "]"
                : "game version changed from " + last.version().text() + " to " + now.text();
        try {
            SwitchPlan plan = LandSwitch.prepareJoin(dataFolder, FOLDER, last.name(), folder, zones ? zoneBand(config) : versionBand(config), kind, target,
                    zones ? SwitchPlan.Stage.JOIN : SwitchPlan.Stage.CHECK, note, log);
            if (plan == null) { log.info("Vystorm Worlds: " + last.name() + ": " + note + "; the world has no land yet, nothing to join."); return; }
            plan.versionFrom = last.version().text();
            plan.versionTo = now.text();
            plan.write(planFile);
            log.info("Vystorm Worlds: " + last.name() + ": " + note + ". " + plan.log.get(plan.log.size() - 1) .replaceFirst("^\\S+ ", "")
                    + (zones ? "; new land next to it is joined over " + plan.band + " blocks." : "; the land of the new version is compared at the border when the world loads."));
        } catch (IOException | RuntimeException failure) {
            log.log(Level.SEVERE, "Vystorm Worlds: the land of " + last.name() + " could not be written down; new land next to it may end in an edge", failure);
        }
    }

    // ------------------------------------------------------------------ while running

    /** Starts the joins of loaded worlds and writes down the worlds that are loaded now. */
    void start() {
        Bukkit.getPluginManager().registerEvents(this, plugin.owner());
        land.start();
        for (World world : Bukkit.getWorlds()) remember(world);
    }

    void stop() { land.stop(); writer.shutdown(); }

    @EventHandler(priority = EventPriority.MONITOR)
    public void worldLoad(WorldLoadEvent event) { remember(event.getWorld()); }

    /** one writer for the record file: the main thread never waits for the disk */
    private final java.util.concurrent.ExecutorService writer = java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "VystormWorlds existing land");
        t.setDaemon(true);
        return t;
    });

    private final Map<String, Record> known = new LinkedHashMap<>();
    private boolean loaded;

    /** what every world was loaded with last (read from the file once, then kept here and written after each change) */
    private Map<String, Record> known() {
        if (!loaded) {
            known.putAll(read(records(plugin.owner().getDataFolder()), plugin.owner().getLogger()));
            known.values().removeIf(r -> r.folder().isEmpty() || !Files.isDirectory(Path.of(r.folder()))); // deleted worlds, finished instances
            loaded = true;
        }
        return known;
    }

    /** Writes down what a world was loaded with now. */
    void remember(World world) {
        if (world.getEnvironment() != World.Environment.NORMAL || at.esoren.vystormworlds.land.DeepLand.twin(world.getName())) return;
        known();
        Path folder = plugin.generatorSwitch().folder(world.getName(), world);
        String zones = world.getGenerator() instanceof ZoneGenerator zoned ? fingerprint(zoned.zones()) : "";
        Record next = new Record(world.getName(), folder.toString(), zones, Version.now());
        if (next.equals(known.put(world.getName().toLowerCase(Locale.ROOT), next))) return;
        String text = text(known);
        File file = records(plugin.owner().getDataFolder());
        writer.execute(() -> {
            try { write(file, text); }
            catch (IOException bad) { plugin.owner().getLogger().warning("Vystorm Worlds: " + file + " cannot be written: " + bad.getMessage()); }
        });
    }

    /** The heights of the land the server makes now, for the version check; null if it cannot tell them. */
    static VersionCheck.Sampler sampler(World world) {
        IntBinaryOperator ground = VanillaHeights.ground(world);
        if (ground == null) return null;
        org.bukkit.generator.ChunkGenerator generator = world.getGenerator();
        if (generator instanceof ZoneGenerator zones) return new VersionCheck.Sampler() {
            @Override public boolean vanilla(int x, int z) { return !zones.inStrip(world, x, z) && zones.generatorAt(world, x, z) == null; }
            @Override public int ground(int x, int z) { return ground.applyAsInt(x, z); }
        };
        boolean vanilla = generator == null;
        return new VersionCheck.Sampler() {
            @Override public boolean vanilla(int x, int z) { return vanilla; } // a plugin generator: the game version does not make its land
            @Override public int ground(int x, int z) { return ground.applyAsInt(x, z); }
        };
    }

    /**
     * 1.28.0: the share of vanilla terrain per place, for the join of taller terrain: in a world with generator zones only
     * the vanilla land (and its part of a transition strip) is joined, land of a plugin generator stays as it is.
     */
    static java.util.function.DoubleBinaryOperator vanillaShare(World world) {
        org.bukkit.generator.ChunkGenerator generator = world.getGenerator();
        if (generator instanceof ZoneGenerator zones) return (x, z) -> zones.vanillaShare(world, x, z);
        return generator == null ? (x, z) -> 1 : (x, z) -> 0;
    }

    /** A zone edge finished later rewrote a chunk of a band: it is joined to the old land again. */
    boolean reshape(Chunk chunk) {
        try { return land.reshape(chunk); }
        catch (RuntimeException failure) {
            plugin.owner().getLogger().log(Level.WARNING, "Vystorm Worlds: joining chunk " + chunk.getX() + " " + chunk.getZ() + " to the old land again failed", failure);
            return false;
        }
    }

    /** {done, total, joined} of the join of a world, or null */
    long[] progress(String world) {
        SwitchPlan plan = land.plan(world);
        if (plan == null || plan.stage != SwitchPlan.Stage.JOIN) return null;
        return land.progress(world);
    }

    static boolean folia() {
        try { Class.forName("io.papermc.paper.threadedregions.RegionizedServer"); return true; }
        catch (ClassNotFoundException plain) { return false; }
    }
}
