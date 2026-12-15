package at.esoren.vystormworlds;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.bukkit.Bukkit;
import org.bukkit.World;

/**
 * Unloads worlds nobody is in (1.26.0, {@code idle-unload}): a managed world that has been empty for
 * {@code idle-unload.minutes} is saved and unloaded, and loads again by itself as soon as someone wants in (selector,
 * {@code /worlds tp}, spawn, portals, respawn, the API) through {@link WorldManager#ensureLoaded}. Never unloaded: the
 * main world and the server's own worlds, worlds with {@code keep-spawn-loaded}, worlds with a running pregeneration,
 * instances, templates in edit mode, worlds another world names as its {@code respawn-world}, and worlds with
 * force-loaded chunks or plugin chunk tickets (farms, chunk loaders, Virtual Worlds host worlds). With
 * {@code idle-unload.max-loaded} above 0 the longest-unused empty worlds are unloaded first once more worlds are loaded.
 */
final class IdleWorlds {
    private final FullMode plugin;
    private final Map<String, Long> emptySince = new HashMap<>();
    private final Map<String, Long> lastUsed = new HashMap<>();
    /** Worlds this unloaded; they come back on demand. */
    private final Set<String> sleeping = new HashSet<>();

    IdleWorlds(FullMode plugin) { this.plugin = plugin; }

    boolean on() { return Features.on(plugin.owner().getConfig(), Features.IDLE_UNLOAD); }

    int minutes() { return Math.clamp(plugin.owner().getConfig().getInt("idle-unload.minutes", 15), 1, 1440); }

    int maxLoaded() { return Math.clamp(plugin.owner().getConfig().getInt("idle-unload.max-loaded", 0), 0, 1000); }

    /** Whether the world was unloaded for being idle (it loads again when someone wants in). */
    boolean sleeping(String name) { return sleeping.contains(WorldRegistry.key(name)); }

    void woke(String name) { sleeping.remove(WorldRegistry.key(name)); touch(name); }

    void touch(String name) { lastUsed.put(WorldRegistry.key(name), System.currentTimeMillis()); }

    /** Reasons a world stays loaded (pure, for tests). */
    static boolean keep(WorldSettings w, boolean mainWorld, boolean serverWorld, boolean pregen, boolean respawnTarget, boolean editing) {
        return w == null || mainWorld || serverWorld || w.serverWorld || w.keepSpawnLoaded || pregen || respawnTarget || w.temporary || editing;
    }

    private boolean keep(WorldSettings w, World world) {
        boolean main = !Bukkit.getWorlds().isEmpty() && Bukkit.getWorlds().get(0).equals(world);
        boolean pregen = plugin.pregen() != null && plugin.pregen().busyWith(world.getName());
        boolean respawn = false;
        for (WorldSettings other : plugin.registry().all()) if (other != w && other.respawnWorld.equalsIgnoreCase(w.name)) { respawn = true; break; }
        boolean editing = plugin.instances() != null && plugin.instances().editing(w.name);
        return keep(w, main, WorldManager.serverWorld(world), pregen, respawn, editing) || plugin.rules().coreWorld(world) || heldLoaded(world, plugin.owner());
    }

    /**
     * Chunks someone holds loaded on purpose: {@code /forceload}, or a plugin chunk ticket (Virtual Worlds host worlds
     * with farms, chunk loaders). Unloading such a world would stop what runs there.
     */
    static boolean heldLoaded(World world, org.bukkit.plugin.Plugin self) {
        try {
            if (!world.getForceLoadedChunks().isEmpty()) return true;
            for (org.bukkit.plugin.Plugin holder : world.getPluginChunkTickets().keySet()) if (holder != self) return true; // our own tickets are short or keep-spawn-loaded
            return false;
        } catch (RuntimeException | LinkageError unsupported) {
            return false;
        }
    }

    /** Every 30 seconds. */
    void tick() {
        if (!on()) { emptySince.clear(); return; }
        long now = System.currentTimeMillis();
        long idleMillis = minutes() * 60_000L;
        List<WorldSettings> candidates = new java.util.ArrayList<>();
        for (WorldSettings w : List.copyOf(plugin.registry().all())) {
            World world = WorldManager.loaded(w.name);
            String key = WorldRegistry.key(w.name);
            if (world == null) { emptySince.remove(key); continue; }
            if (keep(w, world) || plugin.manager().busy(w.name)) { emptySince.remove(key); continue; }
            if (!world.getPlayers().isEmpty()) { emptySince.remove(key); lastUsed.put(key, now); continue; }
            long since = emptySince.computeIfAbsent(key, k -> now);
            if (now - since >= idleMillis) unload(w, (now - since) / 60_000L);
            else candidates.add(w);
        }
        int max = maxLoaded();
        if (max <= 0) return;
        int loaded = 0;
        for (WorldSettings w : plugin.registry().all()) if (WorldManager.loaded(w.name) != null && !w.serverWorld) loaded++;
        candidates.sort(java.util.Comparator.comparingLong(w -> lastUsed.getOrDefault(WorldRegistry.key(w.name), 0L)));
        for (WorldSettings w : candidates) {
            if (loaded <= max) break;
            if (unload(w, -1)) loaded--;
        }
    }

    private boolean unload(WorldSettings w, long minutes) {
        String problem = plugin.manager().unload(w.name);
        if (problem != null) return false;
        String key = WorldRegistry.key(w.name);
        emptySince.remove(key);
        sleeping.add(key);
        plugin.owner().getLogger().info(minutes >= 0 ? "Unloaded idle world " + w.name + " (empty for " + minutes + " min); it loads again when someone travels there."
                : "Unloaded world " + w.name + " (idle-unload.max-loaded reached; it was the longest unused).");
        return true;
    }
}
