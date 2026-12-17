package at.esoren.vystormworlds;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.GameRule;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.WorldCreator;
import org.bukkit.generator.ChunkGenerator;

/** Finds and prepares world spawns and holds arrival chunks. Server thread only. */
final class SpawnSearch {
    private final FullMode plugin;
    private final WorldProperties properties;
    private final Set<java.util.UUID> spawnPending = new HashSet<>();

    SpawnSearch(FullMode plugin, WorldProperties properties) {
        this.plugin = plugin;
        this.properties = properties;
    }

    void markPending(World world) { spawnPending.add(world.getUID()); }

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

    /** The server's own land, with a fixed spawn at 0 64 0 so the server does not search (and build) one. Any thread. */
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

    /**
     * Gives a new world a provisional spawn (Paper 26.x {@code WorldCreator#forcedSpawnPosition}), so the server does
     * not search one itself: that search generates chunk after chunk on the server thread and froze the server for
     * a minute and more. False on servers without the method (they keep the vanilla search).
     */
    static boolean forceSpawn(WorldCreator creator, int x, int y, int z) {
        return WorldCompat.INSTANCE.forceSpawn(creator, x, y, z);
    }

    /** Whether the world still waits for {@link #findSpawn}. */
    boolean spawnPending(World world) { return world != null && spawnPending.contains(world.getUID()); }

    /**
     * Searches land for the spawn of a new world, one chunk at a time with asynchronous chunk loading, so the server
     * never waits for terrain generation. {@code progress} gets the number of checked areas now and then,
     * {@code done} the spawn (or the provisional spawn when only water was found, null when the world is gone).
     */
    void findSpawn(World world, java.util.function.IntConsumer progress, Consumer<Location> done) {
        findSpawn(world.getUID(), SpawnRules.spawnChunks(32, 4), 0, progress, done);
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
            return !SpawnRules.wetBiome(((org.bukkit.Keyed) plugin.core().compat().world().computedBiome(world, x, world.getSeaLevel(), z)).getKey().getKey());
        } catch (RuntimeException | LinkageError unknown) {
            return true;
        }
    }

    /** Keep-spawn-loaded tickets follow the new spawn. */
    private void spawnSet(World world) {
        WorldSettings w = plugin.settings(world);
        if (w != null) properties.apply(world, w);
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
}
