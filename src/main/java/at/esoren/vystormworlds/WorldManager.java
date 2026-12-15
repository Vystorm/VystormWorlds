package at.esoren.vystormworlds;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Consumer;
import java.util.logging.Level;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.Difficulty;
import org.bukkit.GameRule;
import org.bukkit.Location;
import org.bukkit.Material;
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
    private final Set<java.util.UUID> spawnPending = new HashSet<>();

    WorldManager(FullMode plugin, WorldPaths paths, Generators generators) {
        this.plugin = plugin;
        this.paths = paths;
        this.generators = generators;
    }

    WorldPaths paths() { return paths; }

    Generators generators() { return generators; }

    /** Why a world could not be loaded (generator missing, ...), or null. */
    String loadError(String name) { return loadErrors.get(WorldRegistry.key(name)); }

    void clearLoadError(String name) { loadErrors.remove(WorldRegistry.key(name)); }

    boolean holdBackups(String name) { return busy.add(WorldRegistry.key(name)); }

    void releaseBackups(String name) { busy.remove(WorldRegistry.key(name)); }

    boolean busy(String name) { return busy.contains(WorldRegistry.key(name)); }

    /**
     * The name the server gives a world of the Vystorm Worlds data pack ({@code <level>_vystormworlds_<name>}), where
     * bukkit.yml (paper-global.yml) names its generator; every other world keeps its own name.
     */
    static String serverName(WorldSettings w) {
        if (!w.packWorld() || Bukkit.getWorlds().isEmpty()) return w.name;
        return packName(Bukkit.getWorlds().getFirst().getName(), w.name);
    }

    static String packName(String level, String name) { return level + "_" + DimensionPack.NAMESPACE + "_" + name.toLowerCase(Locale.ROOT); }

    /**
     * The entry of a data pack world by the name the server gives it while it starts ({@code <level>_vystormworlds_<name>}
     * or {@code vystormworlds:<name>}); null for any other name. The longest matching name wins.
     */
    static WorldSettings packEntry(java.util.Collection<WorldSettings> all, String serverName) {
        if (serverName == null) return null;
        String lower = serverName.toLowerCase(Locale.ROOT);
        WorldSettings best = null;
        for (WorldSettings w : all) {
            if (!w.packWorld()) continue;
            String own = w.name.toLowerCase(Locale.ROOT);
            if ((lower.endsWith("_" + DimensionPack.NAMESPACE + "_" + own) || lower.equals(DimensionPack.NAMESPACE + ":" + own))
                    && (best == null || own.length() > best.name.length())) best = w;
        }
        return best;
    }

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

    /** A dimension of a datapack that the server loads at start as {@code <level>_<namespace>_<id>} (not Worlds' own height pack). */
    static boolean datapackDimension(World world) {
        if (world == null || Bukkit.getWorlds().isEmpty()) return false;
        org.bukkit.NamespacedKey key = world.getKey();
        if (key.getNamespace().equals("minecraft") || key.getNamespace().equals(DimensionPack.NAMESPACE)) return false;
        String main = Bukkit.getWorlds().getFirst().getName();
        return world.getName().equals(main + "_" + key.getNamespace() + "_" + key.getKey().replace('/', '_'));
    }

    Path folder(String name) {
        World world = loaded(name);
        if (world != null) return world.getWorldFolder().toPath();
        WorldSettings w = plugin.registry().get(name);
        return w != null && w.packWorld() ? paths.folder(DimensionPack.NAMESPACE, name) : paths.folder(name);
    }

    /** Folders that must never be removed: every other loaded world and the main world. */
    private List<Path> protectedFolders(String except) {
        List<Path> list = new ArrayList<>();
        for (World world : Bukkit.getWorlds()) if (!world.getName().equalsIgnoreCase(except)) list.add(world.getWorldFolder().toPath());
        return list;
    }

    // ------------------------------------------------------------------ load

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
                && w.spawn == null && forceSpawn(creator, 0, 64, 0);
        // Before 26.x the server looks for a spawn itself when it creates a world and builds up to 11 x 11 full chunks
        // for it (all of them over the sea). Land made before zones are added could never become zone land. For this
        // first load only, the vanilla land comes through a generator that names a fixed spawn; the plugin's own search
        // (findSpawn) then finds the dry spot. From the next load on the world has no generator at all.
        if (!provisionalSpawn && creating && vanilla && w.kind.environment == World.Environment.NORMAL && w.spawn == null) {
            creator.generator(new FixedSpawnVanilla());
            provisionalSpawn = true;
        }
        // the spawn area of a new world is not built and kept by the server; the plugin keeps it loaded where wanted (keep-spawn-loaded)
        if (creating) noSpawnArea(creator);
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
        if (creating) noSpawnChunks(world);
        if (world.getGenerator() instanceof at.esoren.vystormworlds.zones.ZoneGenerator zones) {
            String refused = plugin.zones().start(world, zones);
            if (refused != null) {
                if (!Bukkit.unloadWorld(world, false)) plugin.owner().getLogger().severe("World " + w.name + " could not be unloaded again. Stop the server and change its zones before players go there.");
                loadErrors.put(WorldRegistry.key(w.name), refused);
                plugin.owner().getLogger().warning("World " + w.name + " not loaded: " + refused + ". It stays unloaded so it is not generated with the wrong terrain.");
                return Outcome.fail(refused);
            }
        }
        if (provisionalSpawn) spawnPending.add(world.getUID());
        loadErrors.remove(WorldRegistry.key(w.name));
        if (w.seed == null) w.seed = world.getSeed();
        apply(world, w);
        return new Outcome(world, null);
    }

    // ------------------------------------------------------------------ properties

    @SuppressWarnings({"deprecation", "removal", "unchecked"})
    private static GameRule<Boolean> booleanRule(String modern, String legacy) {
        GameRule<?> rule = GameRule.getByName(modern);
        if (rule == null) rule = GameRule.getByName(legacy);
        if (rule == null || rule.getType() != Boolean.class) throw new IllegalStateException("Missing gamerule " + legacy);
        return (GameRule<Boolean>) rule;
    }

    static GameRule<Boolean> advanceTime() {
        return booleanRule("advance_time", "doDaylightCycle");
    }

    static GameRule<Boolean> advanceWeather() {
        return booleanRule("advance_weather", "doWeatherCycle");
    }

    /** Applies the stored properties to a loaded world. */
    void apply(World world, WorldSettings w) {
        try {
            if (plugin.borders() != null) plugin.borders().apply(world, w);
            // world-rules.enabled false (1.17.0): the world keeps what it has; nothing of worlds.yml is applied to it
            // 1.26.0: a read-only template is not saved by the server (edit mode turns saving on again)
            if (plugin.instances() != null) {
                // saved once when it becomes a template, so its folder (the master for instances) is current
                if (plugin.instances().noSave(world)) { if (noSave.add(world.getUID())) world.save(); world.setAutoSave(false); }
                else if (noSave.remove(world.getUID())) world.setAutoSave(true);
            }
            if (!Features.on(plugin.owner().getConfig(), Features.WORLD_RULES)) return;
            if (!w.difficulty.isEmpty()) world.setDifficulty(Difficulty.valueOf(w.difficulty.toUpperCase(Locale.ROOT)));
            world.setPVP(w.pvp);
            world.setSpawnFlags(w.monsters, w.animals);
            if (w.spawn != null) world.setSpawnLocation(new Location(world, w.spawn.x(), w.spawn.y(), w.spawn.z(), w.spawn.yaw(), w.spawn.pitch()));
            applyLocks(world, w);
            world.removePluginChunkTickets(plugin.owner());
            if (w.keepSpawnLoaded) {
                Location spawn = world.getSpawnLocation();
                int cx = spawn.getBlockX() >> 4, cz = spawn.getBlockZ() >> 4;
                for (int x = -1; x <= 1; x++) for (int z = -1; z <= 1; z++) world.addPluginChunkTicket(cx + x, cz + z, plugin.owner());
            }
        } catch (RuntimeException failure) {
            plugin.owner().getLogger().log(Level.WARNING, "Could not apply all properties to " + world.getName(), failure);
        }
    }

    /** Worlds whose saving this manager switched off (templates); only those get it back. */
    private final Set<java.util.UUID> noSave = new HashSet<>();

    /** Only release a cycle this manager previously locked. */
    private final Set<java.util.UUID> timeLocks = new HashSet<>(), weatherLocks = new HashSet<>();

    void applyLocks(World world, WorldSettings w) {
        long ticks = WorldSettings.lockTicks(w.timeLock);
        if (ticks >= 0) {
            timeLocks.add(world.getUID());
            world.setGameRule(advanceTime(), false);
            if (Math.floorMod(world.getTime() - ticks, 24000L) > 40) world.setTime(ticks);
        } else if (timeLocks.remove(world.getUID())) world.setGameRule(advanceTime(), true);
        if (!w.weatherLock.equals("off")) weatherLocks.add(world.getUID());
        switch (w.weatherLock) {
            case "clear" -> { world.setGameRule(advanceWeather(), false); if (world.hasStorm()) world.setStorm(false); world.setThundering(false); }
            case "rain" -> { world.setGameRule(advanceWeather(), false); if (!world.hasStorm()) world.setStorm(true); world.setThundering(false); }
            case "thunder" -> { world.setGameRule(advanceWeather(), false); if (!world.hasStorm()) world.setStorm(true); if (!world.isThundering()) world.setThundering(true); }
            default -> { if (weatherLocks.remove(world.getUID())) world.setGameRule(advanceWeather(), true); }
        }
    }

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
        if (w.kind == WorldKind.VOID && w.generator.none()) platform(world, w);
        plugin.registry().put(w);
        return plugin.saveRegistry() ? outcome : new Outcome(world, "save-retry");
    }

    // ------------------------------------------------------------------ spawn of a new world

    /**
     * Gives a new world a provisional spawn (Paper 26.x {@code WorldCreator#forcedSpawnPosition}), so the server does
     * not search one itself: that search generates chunk after chunk on the server thread and froze the server for
     * a minute and more. False on servers without the method (they keep the vanilla search).
     */
    /**
     * Minecraft 1.20.5 to 1.21 keep 11 x 11 chunks around the spawn loaded (game rule spawnChunkRadius); moving the spawn
     * to the dry spot builds them at once, before zones can be added. A new world gets 0, as on 26.x, which has no
     * spawn chunks; {@code keep-spawn-loaded} keeps the spawn loaded where wanted.
     */
    @SuppressWarnings("unchecked")
    static boolean noSpawnChunks(World world) {
        GameRule<?> rule = GameRule.getByName("spawnChunkRadius");
        if (rule == null || rule.getType() != Integer.class) return false;
        try { return world.setGameRule((GameRule<Integer>) rule, 0); }
        catch (RuntimeException | LinkageError refused) { return false; }
    }

    /** The server's own land, with a fixed spawn at 0 64 0 so the server does not search (and build) one. */
    static final class FixedSpawnVanilla extends org.bukkit.generator.ChunkGenerator {
        @Override public boolean shouldGenerateNoise() { return true; }
        @Override public boolean shouldGenerateSurface() { return true; }
        @Override public boolean shouldGenerateCaves() { return true; }
        @Override public boolean shouldGenerateDecorations() { return true; }
        @Override public boolean shouldGenerateMobs() { return true; }
        @Override public boolean shouldGenerateStructures() { return true; }
        @Override public Location getFixedSpawnLocation(World world, java.util.Random random) { return new Location(world, 0.5, 64, 0.5); }
    }

    /** Asks Paper not to build and keep the spawn area of a world it creates; false where the server has no such switch. */
    static boolean noSpawnArea(WorldCreator creator) {
        try {
            Class<?> tri = Class.forName("net.kyori.adventure.util.TriState");
            Object off = tri.getField("FALSE").get(null);
            WorldCreator.class.getMethod("keepSpawnLoaded", tri).invoke(creator, off);
            return true;
        } catch (ReflectiveOperationException | LinkageError | RuntimeException absent) {
            return false;
        }
    }

    static boolean forceSpawn(WorldCreator creator, int x, int y, int z) {
        return WorldCompat.INSTANCE.forceSpawn(creator, x, y, z);
    }

    /** Whether the world still waits for {@link #findSpawn}. */
    boolean spawnPending(World world) { return world != null && spawnPending.contains(world.getUID()); }

    /** Chunks checked for a spawn, nearest first: rings around 0,0 every {@code step} chunks up to {@code radius} chunks. */
    static List<int[]> spawnChunks(int radius, int step) {
        List<int[]> list = new ArrayList<>();
        for (int r = 0; r <= radius; r += step)
            for (int x = -r; x <= r; x += step)
                for (int z = -r; z <= r; z += step)
                    if (Math.max(Math.abs(x), Math.abs(z)) == r) list.add(new int[] {x, z});
        return list;
    }

    /**
     * Searches land for the spawn of a new world, one chunk at a time with asynchronous chunk loading, so the server
     * never waits for terrain generation. {@code progress} gets the number of checked areas now and then,
     * {@code done} the spawn (or the provisional spawn when only water was found, null when the world is gone).
     */
    void findSpawn(World world, java.util.function.IntConsumer progress, Consumer<Location> done) {
        findSpawn(world.getUID(), spawnChunks(32, 4), 0, progress, done);
    }

    private void findSpawn(java.util.UUID id, List<int[]> chunks, int index, java.util.function.IntConsumer progress, Consumer<Location> done) {
        World world = Bukkit.getWorld(id);
        if (world == null) { spawnPending.remove(id); done.accept(null); return; }
        if (index >= chunks.size()) {
            spawnPending.remove(id);
            Location fallback = world.getSpawnLocation();
            plugin.core().compat().platform().getChunkAtAsync(world, fallback.getBlockX() >> 4, fallback.getBlockZ() >> 4).whenComplete((chunk, failure) -> plugin.tasks().now(() -> {
                World still = Bukkit.getWorld(id);
                if (still == null) { done.accept(null); return; }
                Location top = still.getHighestBlockAt(fallback.getBlockX(), fallback.getBlockZ()).getLocation().add(0.5, 1, 0.5);
                still.setSpawnLocation(top);
                spawnSet(still);
                plugin.owner().getLogger().info("No dry spawn found near 0,0 in " + still.getName() + "; spawn set to " + top.getBlockX() + " " + top.getBlockY() + " " + top.getBlockZ());
                done.accept(top);
            }));
            return;
        }
        if (index > 0 && index % 32 == 0) progress.accept(index);
        int[] chunk = chunks.get(index);
        if (!dryBiome(world, (chunk[0] << 4) + 8, (chunk[1] << 4) + 8)) { findSpawn(id, chunks, index + 1, progress, done); return; } // no chunk generated for open sea
        plugin.core().compat().platform().getChunkAtAsync(world, chunk[0], chunk[1]).whenComplete((loaded, failure) -> onMain(() -> {
            World still = Bukkit.getWorld(id);
            Location spot = still == null || failure != null || !still.isChunkLoaded(chunk[0], chunk[1]) ? null : land(still, chunk[0], chunk[1]);
            if (spot == null) { plugin.tasks().later(2L, () -> findSpawn(id, chunks, index + 1, progress, done)); return; } // spread the generation load
            spawnPending.remove(id);
            still.setSpawnLocation(spot);
            spawnSet(still);
            plugin.owner().getLogger().info("Spawn of " + still.getName() + " set to " + spot.getBlockX() + " " + spot.getBlockY() + " " + spot.getBlockZ() + " (" + (index + 1) + " areas checked)");
            done.accept(spot);
        }));
    }

    /** Right away on the server thread (Paper completes chunk futures there, while the chunk is surely loaded), else next tick. */
    private void onMain(Runnable task) {
        if (Bukkit.isPrimaryThread()) task.run(); else plugin.tasks().now(task);
    }

    /** The biome the generator will place there (computed without generating the chunk) is no ocean or river. */
    boolean dryBiome(World world, int x, int z) {
        try {
            return !wetBiome(((org.bukkit.Keyed) plugin.core().compat().world().computedBiome(world, x, world.getSeaLevel(), z)).getKey().getKey());
        } catch (RuntimeException | LinkageError unknown) {
            return true;
        }
    }

    static boolean wetBiome(String key) { return key.contains("ocean") || key.contains("river"); }

    /** Keep-spawn-loaded tickets follow the new spawn. */
    private void spawnSet(World world) {
        WorldSettings w = plugin.settings(world);
        if (w != null) apply(world, w);
    }

    /** A dry, safe place to stand in a loaded chunk (columns nearest the chunk centre first), or null. */
    static Location land(World world, int chunkX, int chunkZ) {
        SafeSpot.Blocks blocks = (x, y, z) -> y < world.getMinHeight() ? SafeSpot.Kind.DANGER
                : y >= world.getMaxHeight() ? SafeSpot.Kind.FREE : SafeSpot.classify(world.getBlockAt(x, y, z).getType());
        for (int[] offset : new int[][] {{8, 8}, {4, 4}, {12, 4}, {4, 12}, {12, 12}, {8, 0}, {0, 8}, {8, 15}, {15, 8}}) {
            int x = (chunkX << 4) + offset[0], z = (chunkZ << 4) + offset[1];
            int y = world.getHighestBlockYAt(x, z, org.bukkit.HeightMap.MOTION_BLOCKING_NO_LEAVES) + 1;
            if (y + 1 < world.getMaxHeight() && SafeSpot.safe(blocks, x, y, z)) return new Location(world, x + 0.5, y, z + 0.5);
        }
        return null;
    }

    /** A 5x5 stone platform as spawn of a void world. */
    static int platformY(World world) { return Math.max(world.getMinHeight() + 1, Math.min(64, world.getMaxHeight() - 4)); }

    static void platform(World world, WorldSettings w) {
        int y = platformY(world);
        for (int x = -2; x <= 2; x++) for (int z = -2; z <= 2; z++) world.getBlockAt(x, y - 1, z).setType(Material.STONE, false);
        w.spawn = new WorldSettings.Spawn(0.5, y, 0.5, 0f, 0f);
        world.setSpawnLocation(new Location(world, 0.5, y, 0.5));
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

    private Path backupTarget(String name, String what) {
        String stamp = new SimpleDateFormat("yyyy-MM-dd_HHmmss", Locale.ROOT).format(new Date());
        return plugin.owner().getDataFolder().toPath().resolve("backups").resolve(name + "-" + what + "-" + stamp + "-" + ThreadLocalRandom.current().nextInt(1000, 9999));
    }

    /** Deletes a world: unload, then move its folder to backups (or erase it), then forget it. */
    void delete(String name, Consumer<String> done) { delete(name, null, done); }

    /** As {@link #delete(String, Consumer)}; {@code keepBackup} null = as delete.backup says (instances: false). */
    void delete(String name, Boolean keepBackup, Consumer<String> done) {
        WorldSettings w = plugin.registry().get(name);
        World world = loaded(name);
        if (world != null && serverWorld(world) || w != null && w.serverWorld) { done.accept("server-world"); return; }
        if (busy(name)) { done.accept("busy"); return; }
        Path folder = folder(name);
        if (world != null) {
            String problem = unload(name);
            if (problem != null) { done.accept(problem); return; }
        }
        try { paths.checkDestructible(folder, protectedFolders(name)); }
        catch (IOException refused) {
            if (Files.exists(folder)) { plugin.owner().getLogger().warning(refused.getMessage()); done.accept("refused"); return; }
        }
        boolean backup = keepBackup != null ? keepBackup : plugin.owner().getConfig().getBoolean("delete.backup", true);
        busy.add(WorldRegistry.key(name));
        Path target = backupTarget(name, "deleted");
        org.bukkit.configuration.file.YamlConfiguration metadata = new org.bukkit.configuration.file.YamlConfiguration();
        if (backup && w != null) {
            metadata.set("format", 1);
            metadata.set("name", name);
            w.write(metadata.createSection("settings"));
            for (WorldSettings other : plugin.registry().all()) {
                String prefix = "references." + other.name + ".";
                if (other.nether.equalsIgnoreCase(name)) metadata.set(prefix + "nether", name);
                if (other.end.equalsIgnoreCase(name)) metadata.set(prefix + "end", name);
                if (other.respawnWorld.equalsIgnoreCase(name)) metadata.set(prefix + "respawn-world", name);
            }
        }
        if (backup && w != null && w.packWorld() && paths.customHeights()) {
            Path data = DimensionPack.folder(paths.datapackLevel()).resolve("data").resolve(DimensionPack.NAMESPACE);
            try {
                for (String part : w.customHeight() ? List.of("dimension", "dimension_type") : List.of("dimension"))
                    metadata.set("datapack." + part, Files.readString(data.resolve(part).resolve(name.toLowerCase(Locale.ROOT) + ".json")));
            } catch (IOException failure) {
                busy.remove(WorldRegistry.key(name));
                plugin.owner().getLogger().log(Level.WARNING, "Could not back up dimension metadata for " + name, failure);
                done.accept("delete-failed");
                return;
            }
        }
        String definition = metadata.saveToString();
        plugin.tasks().async(() -> {
            String error = null;
            try {
                if (Files.exists(folder)) {
                    if (backup) {
                        Files.createDirectories(target.getParent());
                        Files.writeString(target.resolveSibling(target.getFileName() + ".yml"), definition, java.nio.file.StandardOpenOption.CREATE_NEW);
                        Path pending = target.resolveSibling(target.getFileName() + ".pending");
                        WorldPaths.moveTree(folder, pending);
                        Files.move(pending, target);
                    }
                    else WorldPaths.deleteTree(folder);
                }
            } catch (IOException failure) {
                error = failure.toString();
                plugin.owner().getLogger().log(Level.WARNING, "Deleting world folder " + folder + " failed", failure);
            }
            String result = error;
            plugin.tasks().now(() -> {
                busy.remove(WorldRegistry.key(name));
                if (result != null) { done.accept("delete-failed"); return; }
                if (w != null && w.packWorld() && paths.customHeights()) {
                    try { DimensionPack.remove(paths.datapackLevel(), name); }
                    catch (IOException failure) { plugin.owner().getLogger().log(Level.WARNING, "Could not remove the data pack files of " + name, failure); }
                    if (w.generator.type() == GeneratorSpec.Type.PLUGIN || w.datapack) {
                        String bukkitName = Bukkit.getWorlds().getFirst().getName() + "_" + DimensionPack.NAMESPACE + "_" + name.toLowerCase(Locale.ROOT);
                        try { Generators.configure(plugin.core().data().files(), Generators.PAPER_GLOBAL, Generators.BUKKIT_YML, bukkitName, ""); }
                        catch (IOException failure) { plugin.owner().getLogger().log(Level.WARNING, "Could not remove " + bukkitName + " from the server's list of generators", failure); }
                    }
                }
                plugin.registry().remove(name);
                for (WorldSettings other : plugin.registry().all()) {
                    if (other.nether.equalsIgnoreCase(name)) other.nether = "";
                    if (other.end.equalsIgnoreCase(name)) other.end = "";
                    if (other.respawnWorld.equalsIgnoreCase(name)) other.respawnWorld = "";
                }
                loadErrors.remove(WorldRegistry.key(name));
                boolean saved = plugin.saveRegistry();
                plugin.links().sync();
                done.accept(saved ? null : "save-retry");
            });
        });
    }

    /** Restores an ordinary world into an unused name. The archive is kept until the owner removes it. */
    void restore(String name, String stamp, Consumer<String> done) {
        if (!WorldSettings.validName(name) || !stamp.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}_[0-9]{6}-[0-9]{4}")) {
            done.accept("restore-refused");
            return;
        }
        String problem = checkNewName(name);
        if (problem != null) { done.accept(problem); return; }
        Path base = plugin.owner().getDataFolder().toPath().resolve("backups");
        Path archive = base.resolve(name + "-deleted-" + stamp);
        Path manifest = archive.resolveSibling(archive.getFileName() + ".yml");
        Path destination = paths.folder(name);
        try {
            paths.checkDestructible(destination, protectedFolders(name));
            if (!Files.isDirectory(archive, java.nio.file.LinkOption.NOFOLLOW_LINKS) || !WorldPaths.hasWorldData(archive) && WorldPaths.legacyKind(archive) == null
                    || !Files.isRegularFile(manifest, java.nio.file.LinkOption.NOFOLLOW_LINKS) || Files.exists(archive.resolve(WorldPaths.RESET_MARKER))
                    || WorldPaths.coreWorld(archive)) { done.accept("restore-refused"); return; }
            var yaml = new org.bukkit.configuration.file.YamlConfiguration();
            yaml.load(manifest.toFile());
            if (yaml.getInt("format") != 1 || !name.equals(yaml.getString("name")) || !yaml.isConfigurationSection("settings")) {
                done.accept("restore-refused"); return;
            }
            WorldSettings settings = WorldSettings.read(name, yaml.getConfigurationSection("settings"));
            if (settings.serverWorld || settings.packWorld() || !settings.problems.isEmpty()) { done.accept("restore-refused"); return; }
            busy.add(WorldRegistry.key(name));
            plugin.tasks().async(() -> {
                Path stage = null;
                try {
                    Files.createDirectories(destination.getParent());
                    stage = Files.createTempDirectory(destination.getParent(), ".restore-");
                    WorldPaths.copyTree(archive, stage, false);
                    Path prepared = stage;
                    plugin.tasks().now(() -> {
                        try {
                            if (plugin.registry().error() != null || plugin.registry().contains(name) || loaded(name) != null || Files.exists(destination))
                                throw new IOException("World name or registry changed during restore");
                            Files.move(prepared, destination);
                            plugin.registry().put(settings);
                            var references = yaml.getConfigurationSection("references");
                            if (references != null) for (String origin : references.getKeys(false)) {
                                WorldSettings other = plugin.registry().get(origin);
                                if (other == null) continue;
                                if (other.nether.isEmpty() && !other.netherDisabled && name.equals(references.getString(origin + ".nether"))) other.nether = name;
                                if (other.end.isEmpty() && !other.endDisabled && name.equals(references.getString(origin + ".end"))) other.end = name;
                                if (other.respawnWorld.isEmpty() && name.equals(references.getString(origin + ".respawn-world"))) other.respawnWorld = name;
                            }
                            done.accept(plugin.saveRegistry() ? null : "save-retry");
                        } catch (IOException failure) {
                            plugin.owner().getLogger().log(Level.WARNING, "Restore failed for " + name, failure);
                            done.accept("restore-refused");
                        } finally {
                            busy.remove(WorldRegistry.key(name));
                            plugin.tasks().async(() -> discardStage(prepared));
                        }
                    });
                } catch (IOException failure) {
                    if (stage != null) discardStage(stage);
                    plugin.owner().getLogger().log(Level.WARNING, "Restore failed for " + name, failure);
                    plugin.tasks().now(() -> { busy.remove(WorldRegistry.key(name)); done.accept("restore-refused"); });
                }
            });
        } catch (IOException | org.bukkit.configuration.InvalidConfigurationException failure) {
            plugin.owner().getLogger().log(Level.WARNING, "Backup validation failed for " + name, failure);
            done.accept("restore-refused");
        }
    }

    private void discardStage(Path stage) {
        try { WorldPaths.deleteTree(stage); }
        catch (IOException failure) { plugin.owner().getLogger().log(Level.WARNING, "Restore staging cleanup failed for " + stage, failure); }
    }

    /**
     * Regenerates a world: unload, move its chunk data to backups, load again with {@code seed} (null = keep the seed,
     * "random" handled by the caller). The world entry and its properties stay.
     */
    void regenerate(String name, Long seed, Consumer<String> done) {
        regenerate(name, seed, false, done);
    }

    void regenerate(String name, Long seed, boolean scheduled, Consumer<String> done) {
        WorldSettings w = plugin.registry().get(name);
        if (w == null) { done.accept("unknown-world"); return; }
        World world = loaded(name);
        if (world != null && serverWorld(world) || w.serverWorld) { done.accept("server-world"); return; }
        if (busy(name)) { done.accept("busy"); return; }
        if (!w.generator.none() && generators.resolve(w.generator, w.biomeProvider, w.name).failed()) { done.accept("generator-missing"); return; }
        Path folder = folder(name);
        if (world != null) {
            String problem = unload(name);
            if (problem != null) { done.accept(problem); return; }
        }
        try { paths.checkDestructible(folder, protectedFolders(name)); }
        catch (IOException refused) { if (Files.exists(folder)) { plugin.owner().getLogger().warning(refused.getMessage()); done.accept("refused"); return; } }
        busy.add(WorldRegistry.key(name));
        Path target = backupTarget(name, scheduled ? "scheduled" : "regenerated");
        boolean backup = plugin.owner().getConfig().getBoolean("delete.backup", true);
        boolean wasLoaded = world != null;
        plugin.tasks().async(() -> {
            String error = null;
            boolean intact = false;
            try {
                WorldPaths.archiveTerrain(folder, w.kind, target);
                if (!backup) {
                    try { WorldPaths.deleteTree(target); }
                    catch (IOException cleanup) { plugin.owner().getLogger().log(Level.WARNING, "Could not remove temporary backup " + target, cleanup); }
                }
            } catch (IOException failure) {
                error = failure.toString();
                intact = failure.getSuppressed().length == 0 && Files.notExists(folder.resolve(WorldPaths.RESET_MARKER));
                plugin.owner().getLogger().log(Level.WARNING, "Regenerating " + name + " failed. Check " + folder.resolve(WorldPaths.RESET_MARKER) + " and " + target, failure);
            }
            String result = error;
            boolean reopenOriginal = wasLoaded && intact;
            plugin.tasks().now(() -> {
                busy.remove(WorldRegistry.key(name));
                if (result != null) {
                    if (reopenOriginal) load(w);
                    done.accept("regen-failed");
                    return;
                }
                if (seed != null) w.seed = seed;
                w.generation = java.util.UUID.randomUUID().toString();
                w.spawn = null;
                Outcome outcome = w.kind == WorldKind.VOID && w.generator.none() ? recreateVoid(w) : load(w);
                if (!plugin.saveRegistry()) { done.accept("save-retry"); return; }
                done.accept(outcome.world() == null ? (w.customHeight() ? "regenerated-restart" : "load-failed") : null);
            });
        });
    }

    private Outcome recreateVoid(WorldSettings w) {
        plugin.registry().remove(w.name);
        return create(w);
    }

    /** How a world is copied: not loaded (plain copy), unloaded for the copy and loaded again, or copied while loaded. */
    enum CloneMode { OFFLINE, RELOAD, LIVE }

    /**
     * A loaded world is unloaded for the copy (all chunks saved and the region files closed, so the copy can never be
     * torn) and loaded again afterwards. Worlds that cannot be unloaded and loaded by us (server worlds, custom build
     * heights, worlds of other plugins) are copied live after a flushed save with auto-save off.
     */
    static CloneMode cloneMode(boolean loaded, boolean serverWorld, WorldSettings from) {
        if (!loaded) return CloneMode.OFFLINE;
        if (serverWorld || from == null || from.serverWorld || from.packWorld() || from.hidden && !from.autoload) return CloneMode.LIVE;
        return CloneMode.RELOAD;
    }

    /** Players in the source world: the admin must confirm (they are moved out, or their latest changes may be missing). */
    static String clonePlayersProblem(CloneMode mode, int players, boolean confirmed) {
        if (mode == CloneMode.OFFLINE || players == 0 || confirmed) return null;
        return mode == CloneMode.RELOAD ? "clone-confirm-evacuate" : "clone-confirm-live";
    }

    /**
     * Copies a world's folder to a new world name and loads it with the same properties. See {@link #cloneMode} for
     * how a loaded source is kept consistent; {@code confirmed}: go on although players are in the source world.
     */
    void cloneWorld(String source, String targetName, boolean confirmed, Consumer<String> done) {
        WorldSettings from = plugin.registry().get(source);
        World world = loaded(source);
        if (from != null && from.packWorld()) { done.accept("clone-height"); return; }
        if (from == null && world == null) { done.accept("unknown-world"); return; }
        String problem = checkNewName(targetName);
        if (problem != null) { done.accept(problem); return; }
        if (busy(source)) { done.accept("busy"); return; }
        Path sourceFolder = folder(source), targetFolder = paths.folder(targetName);
        if (!WorldPaths.strictlyInside(paths.root(), targetFolder)) { done.accept("refused"); return; }
        CloneMode mode = cloneMode(world != null, world != null && serverWorld(world), from);
        String players = clonePlayersProblem(mode, world == null ? 0 : world.getPlayers().size(), confirmed);
        if (players != null) { done.accept(players); return; }
        if (mode == CloneMode.LIVE && !WorldCompat.INSTANCE.canFlush()) { done.accept("clone-live-unsupported"); return; }
        Map<java.util.UUID, Location> displaced = new HashMap<>();
        if (mode == CloneMode.RELOAD) for (Player player : world.getPlayers()) displaced.put(player.getUniqueId(), player.getLocation());
        boolean autoSave = world != null && world.isAutoSave();
        if (mode == CloneMode.RELOAD) {
            String unloaded = unload(source); // saves every chunk and closes the region files
            if (unloaded != null) { done.accept(unloaded); return; }
        } else if (mode == CloneMode.LIVE) {
            WorldCompat.INSTANCE.flush(world); // flush: written to disk before the copy starts, not only queued
            world.setAutoSave(false);
        }
        World live = mode == CloneMode.LIVE ? world : null;
        busy.add(WorldRegistry.key(source));
        busy.add(WorldRegistry.key(targetName));
        plugin.tasks().async(() -> {
            String error = null;
            try { WorldPaths.copyTree(sourceFolder, targetFolder); }
            catch (IOException failure) {
                error = failure.toString();
                plugin.owner().getLogger().log(Level.WARNING, "Cloning " + source + " failed", failure);
                try { WorldPaths.deleteTree(targetFolder); } catch (IOException ignored) { }
            }
            String result = error;
            plugin.tasks().now(() -> {
                busy.remove(WorldRegistry.key(source));
                busy.remove(WorldRegistry.key(targetName));
                if (live != null && Bukkit.getWorld(live.getUID()) != null) live.setAutoSave(autoSave);
                if (mode == CloneMode.RELOAD && load(from).world() == null)
                    plugin.owner().getLogger().warning("World " + source + " could not be loaded again after copying it; load it with /worlds load " + source);
                World reopened = loaded(source);
                if (reopened != null) displaced.forEach((id, previous) -> {
                    Player player = Bukkit.getPlayer(id);
                    if (player == null || !player.getWorld().equals(fallback().getWorld())) return;
                    plugin.dialogs().confirm(plugin.owner(), player, source, plugin.lang().plain(player, "return-copy", "world", source), () -> {
                        if (loaded(source) != reopened) return;
                        previous.setWorld(reopened);
                        plugin.teleports().send(player, previous, ok -> {});
                    }, () -> {}, Player::isOnline);
                });
                if (result != null) { done.accept("clone-failed"); return; }
                WorldSettings copy = copyOf(from, world, targetName);
                Outcome outcome = load(copy);
                if (outcome.world() == null) { done.accept("load-failed"); return; }
                plugin.registry().put(copy);
                done.accept(plugin.saveRegistry() ? null : "save-retry");
            });
        });
    }

    /**
     * Settings of a clone: the source's properties under the new name. A copy of a server world or of an adopted world of
     * another plugin (both registered with autoload off, the latter hidden) is an ordinary world of this plugin, so it
     * loads on start and shows in the selector; without that it was gone after the next restart.
     */
    static WorldSettings copyOf(WorldSettings from, World world, String name) {
        WorldSettings copy = new WorldSettings(name);
        boolean adopted = from != null && (from.serverWorld || from.hidden && !from.autoload);
        if (from != null) {
            org.bukkit.configuration.file.YamlConfiguration yaml = new org.bukkit.configuration.file.YamlConfiguration();
            from.write(yaml);
            copy = WorldSettings.read(name, yaml);
        } else {
            copy.kind = WorldKind.of(world.getEnvironment());
            copy.seed = world.getSeed();
        }
        copy.serverWorld = false;
        copy.reset = "off";
        copy.resetMaintenance = false;
        copy.nether = "";
        copy.end = "";
        copy.netherDisabled = false;
        copy.endDisabled = false;
        copy.displayName = "";
        copy.template = false;
        copy.temporary = false;
        copy.instanceOf = "";
        copy.managedBy = "";
        if (adopted) {
            copy.autoload = true;
            copy.hidden = false;
        }
        return copy;
    }

    /** Loads chunks around a location asynchronously; {@code then} runs on the server thread. */
    void loadAround(World world, int x, int z, int radius, Runnable then) {
        int r = Math.max(0, (radius + 15) >> 4);
        List<java.util.concurrent.CompletableFuture<Chunk>> futures = new ArrayList<>();
        for (int cx = (x >> 4) - r; cx <= (x >> 4) + r; cx++)
            for (int cz = (z >> 4) - r; cz <= (z >> 4) + r; cz++) futures.add(plugin.core().compat().platform().getChunkAtAsync(world, cx, cz));
        // 1.25.0: in a world without players the server unloads chunks without a ticket at once, so the safe-spot search
        // found them unloaded and refused ("No safe spot found") on the first visit of an empty world. A plugin ticket
        // holds them until the teleport is done.
        java.util.concurrent.CompletableFuture.allOf(futures.toArray(java.util.concurrent.CompletableFuture[]::new))
                .whenComplete((ok, failure) -> plugin.tasks().now(() -> {
                    List<long[]> held = new ArrayList<>();
                    for (int cx = (x >> 4) - r; cx <= (x >> 4) + r; cx++)
                        for (int cz = (z >> 4) - r; cz <= (z >> 4) + r; cz++)
                            if (world.addPluginChunkTicket(cx, cz, plugin.owner())) held.add(new long[] {cx, cz});
                    try {
                        then.run();
                    } finally {
                        if (!held.isEmpty()) plugin.tasks().later(100L, () -> {
                            if (WorldManager.loaded(world.getName()) != world) return;
                            for (long[] c : held) world.removePluginChunkTicket((int) c[0], (int) c[1], plugin.owner());
                        });
                    }
                }));
    }

    Collection<String> loadErrorNames() { return loadErrors.keySet(); }
}
