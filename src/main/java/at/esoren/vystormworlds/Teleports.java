package at.esoren.vystormworlds;

import java.util.Locale;
import java.util.function.Consumer;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.persistence.PersistentDataType;

/**
 * Safe teleports: the chunks around the target are loaded asynchronously, then a safe spot is searched near the target
 * and the player is moved there. Remembers the last position per world in the player's persistent data.
 */
final class Teleports {
    private final FullMode plugin;

    Teleports(FullMode plugin) { this.plugin = plugin; }

    void preferSpawn(Player player, boolean spawn) {
        NamespacedKey key = new NamespacedKey(plugin.owner(), "arrival_spawn");
        if (spawn) player.getPersistentDataContainer().set(key, PersistentDataType.BYTE, (byte) 1);
        else player.getPersistentDataContainer().remove(key);
    }

    boolean prefersSpawn(Player player) {
        return player.getPersistentDataContainer().has(new NamespacedKey(plugin.owner(), "arrival_spawn"), PersistentDataType.BYTE);
    }

    private NamespacedKey lastKey(String world) {
        return new NamespacedKey(plugin.owner(), "last/" + world.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_.\\-]", "_"));
    }

    void remember(Player player, Location location) {
        if (location == null || location.getWorld() == null) return;
        player.getPersistentDataContainer().set(lastKey(location.getWorld().getName()), PersistentDataType.STRING,
                String.format(Locale.ROOT, "%.2f;%.2f;%.2f;%.1f;%.1f;%s", location.getX(), location.getY(), location.getZ(), location.getYaw(), location.getPitch(), generation(location.getWorld())));
    }

    private String generation(World world) {
        WorldSettings settings = plugin.settings(world);
        return settings == null ? "" : settings.generation;
    }

    Location last(Player player, World world) {
        String raw = player.getPersistentDataContainer().get(lastKey(world.getName()), PersistentDataType.STRING);
        if (raw == null) return null;
        try {
            String[] p = raw.split(";", -1);
            if (!generation(world).equals(p.length == 6 ? p[5] : "")) return null;
            return new Location(world, Double.parseDouble(p[0]), Double.parseDouble(p[1]), Double.parseDouble(p[2]), Float.parseFloat(p[3]), Float.parseFloat(p[4]));
        } catch (RuntimeException broken) { return null; }
    }

    /** Spawn of a world: the stored spawn, else the world's own. */
    static Location spawn(World world, WorldSettings settings) {
        if (settings != null && settings.spawn != null)
            return new Location(world, settings.spawn.x(), settings.spawn.y(), settings.spawn.z(), settings.spawn.yaw(), settings.spawn.pitch());
        return world.getSpawnLocation().add(0.5, 0, 0.5);
    }

    /** Where a player arrives in a world: last position (if wanted and remembered) or the spawn. */
    Location arrival(Player player, World world, WorldSettings settings, boolean preferLast) {
        if (preferLast && !prefersSpawn(player) && plugin.owner().getConfig().getBoolean("teleport.return-to-last-position", true) && (settings == null || settings.rememberPosition)) {
            Location last = last(player, world);
            if (last != null) return last;
        }
        return spawn(world, settings);
    }

    /** Teleports safely; {@code done} gets true when the player was moved. */
    void send(Player player, Location target, Consumer<Boolean> done) {
        land(player, target, spot -> {
            if (spot == null) { done.accept(false); return; }
            plugin.core().compat().platform().teleportAsync(player, spot, PlayerTeleportEvent.TeleportCause.PLUGIN).whenComplete((ok, failure) ->
                    plugin.tasks().now(() -> done.accept(Boolean.TRUE.equals(ok))));
        });
    }

    void land(Player player, Location target, Consumer<Location> done) {
        World world = target.getWorld();
        int radius = Math.clamp(plugin.owner().getConfig().getInt("teleport.safe-radius", 8), 0, 32);
        Location inside = withinBorder(target);
        plugin.manager().loadAround(world, inside.getBlockX(), inside.getBlockZ(), radius, () -> {
            if (!player.isOnline() || !world.equals(WorldManager.loaded(world.getName()))) { done.accept(null); return; }
            // 1.26.0: per world, safe-teleport false lands exactly on the target (e.g. the stored spawn)
            WorldSettings settings = plugin.settings(world);
            Location spot = landing(withinBorder(inside), radius, Features.on(plugin.owner().getConfig(), Features.SAFE_SPOT) && (settings == null || settings.safeTeleport));
            if (spot == null) plugin.lang().send(player, "no-safe-spot", "world", world.getName());
            done.accept(spot);
        });
    }

    /** Where a teleport lands: a safe spot near the target, or (teleport.safe-spot.enabled false, 1.17.0) the target itself. */
    static Location landing(Location target, int radius, boolean safeSpot) {
        return safeSpot ? safe(target, radius) : target;
    }

    private static Location withinBorder(Location location) {
        var border = location.getWorld().getWorldBorder();
        if (border == null) return location;
        double half = Math.max(0, border.getSize() / 2 - 0.31);
        Location centre = border.getCenter();
        Location inside = location.clone();
        inside.setX(Math.clamp(location.getX(), centre.getX() - half, centre.getX() + half));
        inside.setZ(Math.clamp(location.getZ(), centre.getZ() - half, centre.getZ() + half));
        return inside;
    }

    /** A safe location near the target (keeping its exact position and view when it is already safe), or null. */
    static Location safe(Location target, int radius) {
        World world = target.getWorld();
        int maxY = world.getEnvironment() == World.Environment.NETHER && target.getBlockY() < 127 ? 127 : world.getMaxHeight() - 1;
        var border = world.getWorldBorder();
        Location centre = border == null ? null : border.getCenter();
        double half = border == null ? Double.MAX_VALUE : border.getSize() / 2 - 0.3;
        SafeSpot.Blocks blocks = (x, y, z) -> {
            if (centre != null && (Math.abs(x + 0.5 - centre.getX()) > half || Math.abs(z + 0.5 - centre.getZ()) > half)) return SafeSpot.Kind.DANGER;
            if (y < world.getMinHeight() || y >= world.getMaxHeight()) return y < world.getMinHeight() ? SafeSpot.Kind.DANGER : SafeSpot.Kind.FREE;
            if (!world.isChunkLoaded(x >> 4, z >> 4)) return SafeSpot.Kind.DANGER;
            return SafeSpot.classify(world.getBlockAt(x, y, z).getType());
        };
        int bx = target.getBlockX(), by = target.getBlockY(), bz = target.getBlockZ();
        if ((centre == null || Math.abs(target.getX() - centre.getX()) <= half && Math.abs(target.getZ() - centre.getZ()) <= half)
                && SafeSpot.safe(blocks, bx, by, bz)) return target;
        SafeSpot.Spot spot = SafeSpot.find(blocks, bx, Math.min(by, maxY - 1), bz, radius, 24, world.getMinHeight(), maxY);
        if (spot == null && world.isChunkLoaded(bx >> 4, bz >> 4)) {
            // 1.25.0: straight down the target column (a spawn set high in the air, e.g. from Multiverse, or a snow layer
            // on top, which the highest-block check stood on): the first spot with ground below
            for (int y = Math.min(by, maxY - 1); y > world.getMinHeight() && spot == null; y--)
                if (SafeSpot.safe(blocks, bx, y, bz)) spot = new SafeSpot.Spot(bx, y, bz);
        }
        if (spot == null) return null;
        Location location = new Location(world, spot.x() + 0.5, spot.y(), spot.z() + 0.5, target.getYaw(), target.getPitch());
        return location;
    }
}
