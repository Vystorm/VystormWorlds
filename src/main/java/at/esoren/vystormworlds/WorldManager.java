package at.esoren.vystormworlds;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.logging.Level;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.WorldCreator;
import org.bukkit.WorldType;
import org.bukkit.entity.Player;
import org.bukkit.generator.ChunkGenerator;

/**
 * Loads, creates, imports, unloads, clones, regenerates and deletes worlds, and applies the world properties. Server
 * thread; file copies and deletions run asynchronously while the world is unloaded and marked busy.
 */
final class WorldManager {
    private final FullMode plugin;
    private final WorldPaths paths;
    private final Generators generators;
    private final Map<String, String> loadErrors = new HashMap<>();
    private final Set<String> busy = new HashSet<>();
    private final WorldProperties properties;
    private final SpawnSearch spawn;
    private final WorldMaintenance maintenance;

    WorldManager(FullMode plugin, WorldPaths paths, Generators generators) {
        this.plugin = plugin;
        this.paths = paths;
        this.generators = generators;
        properties = new WorldProperties(plugin);
        spawn = new SpawnSearch(plugin, properties);
        maintenance = new WorldMaintenance(plugin, this);
    }

    WorldPaths paths() { return paths; }

    Generators generators() { return generators; }

    /** Why a world could not be loaded (generator missing, ...), or null. */
    String loadError(String name) { return loadErrors.get(WorldRegistry.key(name)); }

    void clearLoadError(String name) { loadErrors.remove(WorldRegistry.key(name)); }

    boolean holdBackups(String name) { return busy.add(WorldRegistry.key(name)); }

    void releaseBackups(String name) { busy.remove(WorldRegistry.key(name)); }

    boolean busy(String name) { return busy.contains(WorldRegistry.key(name)); }

    // static on purpose: used from every class and from tests, so the Core call stays the static one
    static World loaded(String name) {
        if (name == null || name.isBlank()) return null;
        World world = Bukkit.getWorld(name);
        if (world != null) return world;
        try {
            String key = name.toLowerCase(Locale.ROOT);
            if (key.matches("[a-z0-9_./-]+")) {
                World custom = Vystorm.vystorm_core.compat.WorldCompat.getWorld(new NamespacedKey(DimensionPack.NAMESPACE, key));
                if (custom != null) return custom;
                if (name.equals(key)) return Vystorm.vystorm_core.compat.WorldCompat.getWorld(NamespacedKey.minecraft(name));
            }
        } catch (RuntimeException | LinkageError ignored) { }
        return null;
    }

    /** Server worlds (main level and its nether and end) are never unloaded, deleted or regenerated. */
    static boolean serverWorld(World world) {
        if (world == null) return false;
        World main = Bukkit.getWorlds().getFirst();
        if (world.equals(main)) return true;
        String key = world.getKey().toString();
        if (key.equals("minecraft:overworld") || key.equals("minecraft:the_nether") || key.equals("minecraft:the_end")) return true;
        return world.getName().equals(main.getName() + "_nether") || world.getName().equals(main.getName() + "_the_end");
    }

    Path folder(String name) {
        World world = loaded(name);
        if (world != null) return world.getWorldFolder().toPath();
        WorldSettings w = plugin.registry().get(name);
        return w != null && w.packWorld() ? paths.folder(DimensionPack.NAMESPACE, name) : paths.folder(name);
    }

    // ------------------------------------------------------------------ load

    /** Result of a server thread world operation. Server thread only. */
    record Outcome(World world, String error) {
        static Outcome fail(String error) {
            java.util.logging.Logger.getLogger("VystormWorlds").warning("World operation failed: " + error);
            return new Outcome(null, error);
        }
    }

    /**
     * 1.25.0: a world that was loaded before (its seed is known) but whose folder is gone (moved, deleted, a drive that
     * is not mounted) is not loaded at start: the server would make new land under the old name and players would land
     * there. It stays in worlds.yml with a load error; {@code /worlds load NAME} makes it new on purpose.
     */
    boolean folderGone(WorldSettings w) {
        if (w.serverWorld || w.packWorld() || w.seed == null) return false;
        Path folder = folder(w.name);
        if (Files.isDirectory(folder)) return false;
        String reason = "world folder missing (" + folder + "); /worlds load " + w.name + " makes new land";
        loadErrors.put(WorldRegistry.key(w.name), reason);
        plugin.owner().getLogger().severe("World " + w.name + " is not loaded: its folder " + folder + " is gone. Put the folder back and run /worlds load "
                + w.name + ", or run it without the folder to make new land under that name.");
        return true;
    }

    /** Loads the world (or returns it if loaded) and applies its properties. Never falls back to vanilla terrain. */
    Outcome load(WorldSettings w) { return load(w, false); }

    /**
     * The world, loaded first when idle-unload had unloaded it (1.26.0). Every way in (selector, tp, portals, respawn,
     * moving players, the API) asks here. Null when it is not loaded and was not unloaded for being idle (an admin
     * unloaded it, or it failed to load).
     */
    /** {@link #ensureLoaded(String)} for callers that may run before the manager exists (tests, early events). */
    static World ensureLoaded(FullMode plugin, String name) {
        World world = loaded(name);
        if (world != null || plugin == null || plugin.manager() == null) return world;
        return plugin.manager().ensureLoaded(name);
    }

    World ensureLoaded(String name) {
        World world = loaded(name);
        if (world != null) return world;
        IdleWorlds idle = plugin.idle();
        WorldSettings w = plugin.registry().get(name);
        if (idle == null || w == null || !idle.sleeping(name) || busy(name)) return null;
        Outcome outcome = load(w);
        if (outcome.world() == null) return null;
        idle.woke(name);
        plugin.owner().getLogger().info("Loaded idle world " + w.name + " again on demand.");
        return outcome.world();
    }

    /**
     * As {@link #load(WorldSettings)}; {@code creating}: a brand-new world, whose spawn is searched in the background
     * ({@link #spawnPending}) instead of by the server on the main thread.
     */
    Outcome load(WorldSettings w, boolean creating) {
        World existing = loaded(w.name);
        if (existing != null) { apply(existing, w); loadErrors.remove(WorldRegistry.key(w.name)); return new Outcome(existing, null); }
        if (busy(w.name)) return Outcome.fail("busy");
        if (Files.exists(folder(w.name).resolve(WorldPaths.RESET_MARKER))) {
            String reason = "Unfinished terrain archive. Check the reset marker and backup before loading " + w.name;
            loadErrors.put(WorldRegistry.key(w.name), reason);
            return Outcome.fail(reason);
        }
        if (w.packWorld()) {
            // created by the server from the data pack while it starts; never create it here with the vanilla height
            String reason = "custom build height: created by the server on the next restart";
            loadErrors.put(WorldRegistry.key(w.name), reason);
            return Outcome.fail(reason);
        }
        ChunkGenerator generator = null;
        org.bukkit.generator.BiomeProvider biomes = null;
        if (!w.generator.none() || !w.biomeProvider.isBlank()) {
            Generators.Resolved resolved = generators.resolve(w.generator, w.biomeProvider, w.name);
            if (resolved.failed()) {
                loadErrors.put(WorldRegistry.key(w.name), resolved.error());
                plugin.owner().getLogger().warning("World " + w.name + " not loaded: " + resolved.error() + ". It stays unloaded so it is not generated with the wrong terrain.");
                return Outcome.fail(resolved.error());
            }
            generator = resolved.generator();
            biomes = resolved.biomes();
        } else if (w.kind == WorldKind.VOID) {
            generator = plugin.voidGenerator();
        }
        boolean vanilla = generator == null && biomes == null;
        if (!w.zones.active().isEmpty()) {
            Generators.Resolved zoned = WorldZones.wrap(generators, w, generator, biomes, at.esoren.vystormworlds.zones.ZoneGenerator.supported());
            if (zoned.failed()) {
                loadErrors.put(WorldRegistry.key(w.name), zoned.error());
                plugin.owner().getLogger().warning("World " + w.name + " not loaded: " + zoned.error() + ". It stays unloaded so it is not generated with the wrong terrain.");
                return Outcome.fail(zoned.error());
            }
            generator = zoned.generator();
            biomes = zoned.biomes();
        }
        if (w.customHeight() && !paths.customHeights()) return Outcome.fail("custom build heights need Minecraft 26.x");
        WorldCreator creator = paths.modern()
                ? plugin.core().compat().world().worldCreator(new NamespacedKey(w.customHeight() ? DimensionPack.NAMESPACE : NamespacedKey.MINECRAFT, w.name.toLowerCase(Locale.ROOT)))
                : new WorldCreator(w.name);
        creator.environment(w.kind.environment).generateStructures(w.structures);
        if (w.seed != null) creator.seed(w.seed);
        switch (w.kind) {
            case FLAT -> creator.type(WorldType.FLAT);
            case AMPLIFIED -> creator.type(WorldType.AMPLIFIED);
            case LARGE_BIOMES -> creator.type(WorldType.LARGE_BIOMES);
            default -> { }
        }
        if (generator != null) creator.generator(generator);
        if (biomes != null) creator.biomeProvider(biomes);
        boolean provisionalSpawn = creating && vanilla && w.kind.environment == World.Environment.NORMAL
                && w.spawn == null && SpawnSearch.forceSpawn(creator, 0, 64, 0);
        // Before 26.x the server looks for a spawn itself when it creates a world and builds up to 11 x 11 full chunks
        // for it (all of them over the sea). Land made before zones are added could never become zone land. For this
        // first load only, the vanilla land comes through a generator that names a fixed spawn; the plugin's own search
        // (findSpawn) then finds the dry spot. From the next load on the world has no generator at all.
        if (!provisionalSpawn && creating && vanilla && w.kind.environment == World.Environment.NORMAL && w.spawn == null) {
            creator.generator(new SpawnSearch.FixedSpawnVanilla());
            provisionalSpawn = true;
        }
        // the spawn area of a new world is not built and kept by the server; the plugin keeps it loaded where wanted (keep-spawn-loaded)
        if (creating) SpawnSearch.noSpawnArea(creator);
        // 1.26.0: other zones or another game version than at its last load: the land it has is written down first
        if (!creating && plugin.existingLand() != null) {
            try { plugin.existingLand().beforeLoad(w); }
            catch (RuntimeException failure) { plugin.owner().getLogger().log(Level.WARNING, "World " + w.name + ": its old land could not be checked", failure); }
        }
        World world;
        try {
            world = creator.createWorld();
        } catch (RuntimeException failure) {
            plugin.owner().getLogger().log(Level.WARNING, "World " + w.name + " could not be loaded", failure);
            loadErrors.put(WorldRegistry.key(w.name), String.valueOf(failure.getMessage()));
            return Outcome.fail(String.valueOf(failure.getMessage()));
        }
        if (world == null) { loadErrors.put(WorldRegistry.key(w.name), "server refused"); return Outcome.fail("server refused"); }
        if (creating) SpawnSearch.noSpawnChunks(world);
        if (world.getGenerator() instanceof at.esoren.vystormworlds.zones.ZoneGenerator zones) {
            String refused = plugin.zones().start(world, zones);
            if (refused != null) {
                if (!Bukkit.unloadWorld(world, false)) plugin.owner().getLogger().severe("World " + w.name + " could not be unloaded again. Stop the server and change its zones before players go there.");
                loadErrors.put(WorldRegistry.key(w.name), refused);
                plugin.owner().getLogger().warning("World " + w.name + " not loaded: " + refused + ". It stays unloaded so it is not generated with the wrong terrain.");
                return Outcome.fail(refused);
            }
        }
        if (provisionalSpawn) spawn.markPending(world);
        loadErrors.remove(WorldRegistry.key(w.name));
        if (w.seed == null) w.seed = world.getSeed();
        apply(world, w);
        return new Outcome(world, null);
    }

    void apply(World world, WorldSettings w) { properties.apply(world, w); }

    void applyLocks(World world, WorldSettings w) { properties.applyLocks(world, w); }

    boolean spawnPending(World world) { return spawn.spawnPending(world); }

    void findSpawn(World world, java.util.function.IntConsumer progress, Consumer<Location> done) {
        spawn.findSpawn(world, progress, done);
    }

    void loadAround(World world, int x, int z, int radius, Runnable then) { spawn.loadAround(world, x, z, radius, then); }

    // ------------------------------------------------------------------ create / import

    /** Checks a new world name; returns a lang key for the problem or null. */
    String checkNewName(String name) {
        if (!WorldSettings.validName(name) || paths.modern() && !name.equals(name.toLowerCase(Locale.ROOT))) return "bad-name";
        if (busy(name)) return "busy";
        if (plugin.registry().contains(name) || loaded(name) != null) return "exists";
        if (Files.exists(paths.folder(name))) return "folder-exists";
        return null;
    }

    Outcome create(WorldSettings w) {
        if (w.customHeight()) {
            if (!paths.customHeights()) return Outcome.fail("custom build heights need Minecraft 26.x");
            if (DimensionPack.exists(paths.datapackLevel(), w.name) || Files.exists(paths.folder(DimensionPack.NAMESPACE, w.name))) return Outcome.fail("a data pack dimension or folder for " + w.name + " already exists");
            String bukkitName = Bukkit.getWorlds().getFirst().getName() + "_" + DimensionPack.NAMESPACE + "_" + w.name.toLowerCase(Locale.ROOT);
            if (w.generator.type() == GeneratorSpec.Type.PLUGIN) {
                org.bukkit.plugin.Plugin owner = generators.plugin(w.generator.plugin());
                if (owner == null) return Outcome.fail("generator plugin " + w.generator.plugin() + " is not installed");
                if (!Generators.loadsAtStartup(owner)) return Outcome.fail(owner.getName() + " must load at server start (load: STARTUP in its plugin.yml) to generate a world with a custom build height; otherwise the server would create it with vanilla terrain");
                try { Generators.configure(plugin.core().data().files(), Generators.PAPER_GLOBAL, Generators.BUKKIT_YML, bukkitName, w.generator.toString()); }
                catch (IOException failure) { return Outcome.fail("the server's list of generators: " + failure.getMessage()); }
            }
            try { DimensionPack.write(plugin.core().data().files(), paths.datapackLevel(), w.name, w.kind, w.minY, w.height, plugin.owner().getServer().getClass().getClassLoader()); }
            catch (IOException | RuntimeException failure) {
                plugin.owner().getLogger().log(Level.WARNING, "Could not write the data pack for " + w.name, failure);
                return Outcome.fail(String.valueOf(failure.getMessage()));
            }
            plugin.registry().put(w);
            if (!plugin.saveRegistry()) return Outcome.fail("save-retry");
            loadErrors.put(WorldRegistry.key(w.name), "custom build height: created by the server on the next restart");
            return new Outcome(null, null);
        }
        Outcome outcome = load(w, true);
        if (outcome.world() == null) return outcome;
        World world = outcome.world();
        if (w.kind == WorldKind.VOID && w.generator.none()) SpawnSearch.platform(world, w);
        plugin.registry().put(w);
        return plugin.saveRegistry() ? outcome : new Outcome(world, "save-retry");
    }

    /**
     * Imports a folder and loads it. On 26.x Paper itself moves an old-layout folder from the server folder into the
     * level when the world is loaded; it refuses (and nothing is lost) if a target file already exists.
     */
    void importWorld(WorldPaths.Candidate candidate, WorldSettings w, Consumer<Outcome> done) {
        if (candidate.legacy() && paths.modern() && !candidate.folder().getFileName().toString().equals(w.name)) {
            done.accept(Outcome.fail("rename the folder " + candidate.folder().getFileName() + " to " + w.name + " (lower case) first"));
            return;
        }
        Outcome outcome = load(w);
        if (outcome.world() != null) {
            plugin.registry().put(w);
            if (!plugin.saveRegistry()) { done.accept(new Outcome(outcome.world(), "save-retry")); return; }
        }
        done.accept(outcome);
    }

    // ------------------------------------------------------------------ unload / delete / regenerate / clone

    /** Where players go when their world closes: the main world's spawn. */
    static Location fallback() { return Bukkit.getWorlds().getFirst().getSpawnLocation(); }

    /**
     * The main world's spawn, moved to a safe spot (1.25.0): the spawn chunk is loaded first, then a spot without lava,
     * void or suffocation is searched around it; if there is none, the highest block of the spawn column.
     */
    static Location safeFallback() {
        Location spawn = fallback().add(0.5, 0, 0.5);
        World world = spawn.getWorld();
        world.getChunkAt(spawn.getBlockX() >> 4, spawn.getBlockZ() >> 4);
        Location safe = Teleports.safe(spawn, 8);
        if (safe != null) return safe;
        return new Location(world, spawn.getX(), world.getHighestBlockYAt(spawn.getBlockX(), spawn.getBlockZ()) + 1, spawn.getZ(), spawn.getYaw(), spawn.getPitch());
    }

    private void evacuate(World world) {
        Location target = safeFallback();
        for (Player player : List.copyOf(world.getPlayers())) {
            boolean moved = player.teleport(target) && !world.equals(player.getWorld());
            plugin.lang().send(player, moved ? "evacuated" : "unload-failed", "world", world.getName());
        }
    }

    /** Unloads a world (saving it); returns a lang key for the problem, or null on success. */
    String unload(String name) {
        World world = loaded(name);
        if (world == null) return "not-loaded";
        if (serverWorld(world)) return "server-world";
        evacuate(world);
        if (!world.getPlayers().isEmpty()) return "unload-failed";
        world.removePluginChunkTickets(plugin.owner());
        // 1.26.0: a read-only template is never saved, also not when it is unloaded
        boolean save = plugin.instances() == null || !plugin.instances().noSave(world);
        return Bukkit.unloadWorld(world, save) ? null : "unload-failed";
    }

    void delete(String name, Consumer<String> done) { maintenance.delete(name, done); }

    void delete(String name, Boolean keepBackup, Consumer<String> done) { maintenance.delete(name, keepBackup, done); }

    void restore(String name, String stamp, Consumer<String> done) { maintenance.restore(name, stamp, done); }

    void regenerate(String name, Long seed, Consumer<String> done) { maintenance.regenerate(name, seed, done); }

    void regenerate(String name, Long seed, boolean scheduled, Consumer<String> done) {
        maintenance.regenerate(name, seed, scheduled, done);
    }

    void cloneWorld(String source, String targetName, boolean confirmed, Consumer<String> done) {
        maintenance.cloneWorld(source, targetName, confirmed, done);
    }

    Collection<String> loadErrorNames() { return loadErrors.keySet(); }
}
