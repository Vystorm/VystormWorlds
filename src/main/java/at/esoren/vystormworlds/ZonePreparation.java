package at.esoren.vystormworlds;

import at.esoren.vystormworlds.zones.ZoneGenerator;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.logging.Level;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;

/**
 * Has generators that need long for their land ({@link at.esoren.vystormworlds.zones.SlowTerrain}) work out the edges of
 * their zones ahead, in the background: first the parts nearest to the spawn, later those players come near to. The
 * generator keeps players away from edges that are not ready, so chunk generation never has to wait. Whatever still
 * loads such a chunk (another plugin) is named in the log. Global thread (the main thread off Folia), except
 * {@link #waiting}; block work runs on the chunk's region, work on a player on the player's thread (1.26.0).
 */
final class ZonePreparation {
    /** {@code STEP}: blocks between two edge places that are prepared, near the spawn ({@code SPAWN_STEP}) and around players */
    private static final int PERIOD = 40, STEP = 128, SPAWN_STEP = 48, NEAR = 1200;
    static final int DEFAULT_DISTANCE = 1500;
    /** the server kills itself when its main thread stands still for a minute */
    private static final long MAIN_STUCK_NANOS = 30_000_000_000L;

    private final FullMode plugin;
    private final Map<UUID, Progress> worlds = new java.util.concurrent.ConcurrentHashMap<>();
    private volatile long lastTick;
    private volatile boolean closing;
    private final java.util.concurrent.atomic.AtomicLong lastLog = new java.util.concurrent.atomic.AtomicLong();

    /** A joining player was sent to the spawn ({@link ZoneJoins}): tell him why, once he can read it. Any thread. */
    void moved(UUID id, String world) {
        plugin.tasks().later(5, () -> land(id, 40));
        plugin.tasks().later(60, () -> {
            Player player = Bukkit.getPlayer(id);
            if (player != null) plugin.lang().send(player, "zones-join", "world", world);
        });
    }

    /** The spawn of a world can lie in the ground (zones were added since): up to the surface once the player is there. */
    private void land(UUID id, int tries) {
        Player player = Bukkit.getPlayer(id);
        if (player == null) { if (tries > 0) plugin.tasks().later(5, () -> land(id, tries - 1)); return; }
        // on the player's thread: the blocks around him belong to his region (1.26.0)
        plugin.sched().entity(player, () -> {
            Location at = player.getLocation();
            if (player.getGameMode() == org.bukkit.GameMode.SPECTATOR || at.equals(Teleports.safe(at, 0))) return;
            Location top = WorldManager.land(at.getWorld(), at.getBlockX() >> 4, at.getBlockZ() >> 4);
            if (!plugin.folia()) { plugin.teleports().send(player, top == null ? at : top, moved -> {}); return; }
            if (top != null) plugin.core().compat().platform().teleportAsync(player, top, org.bukkit.event.player.PlayerTeleportEvent.TeleportCause.PLUGIN);
        });
    }

    /** The edges of one world near its spawn. */
    private static final class Progress {
        final List<int[]> open = new ArrayList<>();
        int total, told = -1;
        boolean announced;
        final long started = System.nanoTime();
    }

    ZonePreparation(FullMode plugin) { this.plugin = plugin; }

    void start() {
        if (!ZoneGenerator.supported()) {
            plugin.owner().getLogger().info("Generator zones (other generators in parts of a world) are off: they need Paper 1.20.6 or newer, on 26.4 with Vystorm Core 0.85.4 or newer and its switch plugin-land-fix on. Everything else works.");
            return;
        }
        plugin.owner().getServer().getPluginManager().registerEvents(ZoneJoins.of(this), plugin.owner());
        plugin.tasks().timer(1, 1, () -> lastTick = System.nanoTime());
        plugin.tasks().timer(PERIOD, PERIOD, this::tick);
    }

    void close() { closing = true; }

    void forget(World world) { worlds.remove(world.getUID()); }

    // ------------------------------------------------------------------ chunks made without their edge

    /** chunks made without their joined edge, per world: {@link ZoneGenerator#rejoin} finishes them (kept on disk) */
    private final Map<String, java.util.Set<Long>> unjoined = new java.util.concurrent.ConcurrentHashMap<>();
    private final Map<String, java.util.Set<Long>> held = new java.util.concurrent.ConcurrentHashMap<>();
    /** chunks whose repair is handed to their region and not back yet */
    private final java.util.Set<String> repairing = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private final java.util.Set<String> dirty = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /** Any thread: a chunk of a world was made without its joined edge. */
    void unjoined(String world, int x, int z) {
        open(world).add(key(x, z));
        dirty.add(world);
    }

    /** How many chunks of a world still wait for their joined edge. */
    int unjoined(String world) { return open(world).size(); }

    private static long key(int x, int z) { return (long) x << 32 | z & 0xffffffffL; }

    private java.nio.file.Path file(String world) {
        return plugin.owner().getDataFolder().toPath().resolve("zones").resolve("unjoined-" + world.replaceAll("[^A-Za-z0-9_.-]", "_") + ".txt");
    }

    private java.util.Set<Long> open(String world) {
        return unjoined.computeIfAbsent(world, name -> {
            java.util.Set<Long> set = java.util.concurrent.ConcurrentHashMap.newKeySet();
            try {
                java.nio.file.Path f = file(name);
                if (java.nio.file.Files.isRegularFile(f)) for (String line : java.nio.file.Files.readAllLines(f)) {
                    String[] p = line.trim().split("\\s+");
                    if (p.length == 2) set.add(key(Integer.parseInt(p[0]), Integer.parseInt(p[1])));
                }
            } catch (java.io.IOException | NumberFormatException broken) {
                plugin.owner().getLogger().warning("World " + name + ": the list of chunks without a joined zone edge cannot be read: " + broken);
            }
            return set;
        });
    }

    private void save(String world) {
        List<String> lines = new ArrayList<>();
        for (long k : open(world)) lines.add((int) (k >> 32) + " " + (int) k);
        java.nio.file.Path f = file(world);
        plugin.tasks().async(() -> {
            try {
                java.nio.file.Files.createDirectories(f.getParent());
                if (lines.isEmpty()) java.nio.file.Files.deleteIfExists(f);
                else java.nio.file.Files.write(f, lines);
            } catch (java.io.IOException failure) {
                plugin.owner().getLogger().warning("World " + world + ": the list of chunks without a joined zone edge cannot be saved: " + failure);
            }
        });
    }

    /**
     * A few chunks without their edge get it, once the land is ready (loaded for that if needed). The chunk itself is
     * read and written on its region's thread (1.26.0); the lists here are safe for that.
     */
    private void repair(World world, ZoneGenerator zones) {
        String name = world.getName();
        java.util.Set<Long> open = open(name);
        if (dirty.remove(name)) save(name);
        java.util.Set<Long> tickets = held.computeIfAbsent(name, k -> java.util.concurrent.ConcurrentHashMap.newKeySet());
        int handed = 0;
        for (long k : List.copyOf(open)) {
            if (handed >= 2) break;
            int x = (int) (k >> 32), z = (int) k;
            if (!zones.ready(world, x, z)) { zones.prepare(world, x, z, 2); continue; }
            String id = name + ' ' + k;
            if (!repairing.add(id)) continue;
            handed++;
            plugin.sched().region(world, x, z, () -> {
                try {
                    if (!world.isChunkLoaded(x, z)) { if (tickets.add(k)) world.addPluginChunkTicket(x, z, plugin.owner()); return; }
                    int written = zones.rejoin(world, x, z);
                    if (written < 0) return;
                    // 1.26.0: a chunk next to the land the world had before its zones changed is joined to it again
                    if (written > 0 && plugin.existingLand() != null) plugin.existingLand().reshape(world.getChunkAt(x, z));
                    open.remove(k);
                    if (tickets.remove(k)) world.removePluginChunkTicket(x, z, plugin.owner());
                    dirty.add(name);
                    plugin.owner().getLogger().info("World " + name + ": chunk " + x + " " + z + " got its joined zone edge now that the land is ready (" + written + " blocks).");
                } catch (RuntimeException | LinkageError failure) {
                    plugin.owner().getLogger().log(Level.WARNING, "World " + name + ": the zone edge of chunk " + x + " " + z + " cannot be joined now", failure);
                } finally { repairing.remove(id); }
            });
        }
    }

    /** Percent of the edges near the spawn that are worked out, or -1 when the world has nothing to prepare. */
    int percent(World world) {
        Progress progress = world == null ? null : worlds.get(world.getUID());
        return progress == null || progress.total == 0 ? -1 : 100 * (progress.total - progress.open.size()) / progress.total;
    }

    /** {@code zones.prepare-distance}: how far from the spawn the edges are worked out ahead */
    int distance() { return Math.max(0, Math.min(20_000, plugin.owner().getConfig().getInt("zones.prepare-distance", DEFAULT_DISTANCE))); }

    private void tick() {
        int distance = distance();
        for (World world : Bukkit.getWorlds()) {
            if (!(world.getGenerator() instanceof ZoneGenerator zones) || !zones.hasSlowTerrain()) continue;
            try { tick(world, zones, distance); repair(world, zones); }
            catch (RuntimeException | LinkageError failure) {
                if (worlds.computeIfAbsent(world.getUID(), id -> new Progress()).told != -2)
                    plugin.owner().getLogger().log(Level.WARNING, "The zone edges of " + world.getName() + " cannot be prepared ahead", failure);
                worlds.get(world.getUID()).told = -2;
            }
        }
    }

    private void tick(World world, ZoneGenerator zones, int distance) {
        Progress progress = worlds.get(world.getUID());
        if (progress == null) {
            worlds.put(world.getUID(), progress = new Progress());
            Location spawn = world.getSpawnLocation();
            java.util.Set<Long> seen = new java.util.HashSet<>();
            // every edge place within the distance, close together: the land each edge chunk needs reaches about 200 blocks along the edge
            if (distance > 0) for (int[] chunk : zones.edgeChunks(world, spawn.getX(), spawn.getZ(), SPAWN_STEP, 2 + 2 * distance / SPAWN_STEP)) {
                if (Math.hypot((chunk[0] << 4) - spawn.getX(), (chunk[1] << 4) - spawn.getZ()) > distance + 128) continue;
                if (!seen.add((long) chunk[0] << 32 | chunk[1] & 0xffffffffL)) continue;
                if (zones.ready(world, chunk[0], chunk[1])) continue;
                progress.open.add(chunk);
                zones.prepare(world, chunk[0], chunk[1], progress.open.size());
            }
            progress.total = progress.open.size();
        }
        if (!progress.announced && !progress.open.isEmpty() && System.nanoTime() - progress.started > 6_000_000_000L) { // land of an earlier run is read from disk first
            progress.announced = true;
            plugin.owner().getLogger().info("World " + world.getName() + ": working out the land at the zone edges near the spawn in the background. The server keeps running; players are held back from an edge until it is ready.");
        }
        // where the players are: read on each player's own thread (1.26.0), the land is worked out in the background
        plugin.sched().eachPlayer(player -> {
            Location at = player.getLocation();
            if (!world.equals(at.getWorld())) return;
            for (int[] chunk : zones.edgeChunks(world, at.getX(), at.getZ(), STEP, 10))
                if (Math.hypot((chunk[0] << 4) - at.getX(), (chunk[1] << 4) - at.getZ()) < NEAR) zones.prepare(world, chunk[0], chunk[1], 1);
        });
        if (progress.open.isEmpty()) return;
        progress.open.removeIf(chunk -> zones.ready(world, chunk[0], chunk[1]));
        int step = percent(world) / 10;
        if (!progress.announced || step == progress.told) return;
        progress.told = step;
        if (step < 10) { plugin.owner().getLogger().info("World " + world.getName() + ": zone edges within " + distance + " blocks of the spawn " + percent(world) + " % ready (wait for 100 % before a pre-generator runs)"); return; }
        long seconds = (System.nanoTime() - progress.started) / 1_000_000_000L;
        plugin.owner().getLogger().info("World " + world.getName() + ": the zone edges within " + distance + " blocks of the spawn (zones.prepare-distance) are ready after " + seconds
                + " seconds. Farther out, chunks at an edge wait until its land is worked out; a pre-generator runs slower there.");
        if (seconds > 20) for (Player player : Bukkit.getOnlinePlayers())
            if (player.hasPermission(WorldsCommand.ADMIN_NODE)) plugin.lang().send(player, "zones-ready", "world", world.getName(), "distance", distance);
    }

    /** A chunk generation thread stands at an edge whose land is not ready: something loaded the chunk past the guard. */
    boolean waiting(String world, int chunkX, int chunkZ, long millis) {
        if (closing) throw new IllegalStateException("the server stops, the chunk " + chunkX + " " + chunkZ + " of " + world + " is made another time");
        long now = System.nanoTime(), last = lastLog.get();
        if (millis > 3000 && (last == 0 || now - last > 60_000_000_000L) && lastLog.compareAndSet(last, now))
            plugin.owner().getLogger().warning("World " + world + ": chunk " + chunkX + " " + chunkZ + " lies at a zone edge whose land is not worked out yet, but something loads it already (a pre-generator, a teleport of another plugin). New chunks wait until it is ready. See /worlds zones " + world);
        long tick = lastTick;
        if (tick == 0 || millis < 5000 || now - tick < MAIN_STUCK_NANOS) return true;
        plugin.owner().getLogger().severe("World " + world + ": another plugin made the server itself wait for chunk " + chunkX + " " + chunkZ + " at a zone edge (a forceload or a teleport). To keep the server alive the chunk is made without its joined edge for now; it gets the edge by itself as soon as the land is ready.");
        return false;
    }
}
