package at.esoren.vystormworlds;

import at.esoren.vystormworlds.zones.ZoneGenerator;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.spigotmc.event.player.PlayerSpawnLocationEvent;

/**
 * Who left the game near a place that is a zone edge now (zones were changed since) comes back at the spawn while the
 * land of that edge is worked out: the chunks around a joining player are generated before any plugin could hold him
 * back, and generation would wait for them.
 */
abstract class ZoneJoins implements Listener {
    private final ZonePreparation preparation;

    ZoneJoins(ZonePreparation preparation) { this.preparation = preparation; }

    /** Another place to join at, or null when the own one is fine. Any thread. */
    final Location elsewhere(UUID player, Location at) {
        World world = at == null ? null : at.getWorld();
        if (world == null || !(world.getGenerator() instanceof ZoneGenerator zones)) return null;
        int reach = (world.getViewDistance() + 8) * 16;
        if (zones.readyAround(world, at.getX(), at.getZ(), reach)) return null;
        preparation.moved(player, world.getName());
        Location spawn = world.getSpawnLocation();
        return zones.readyAround(world, spawn.getX(), spawn.getZ(), reach) ? spawn : Bukkit.getWorlds().getFirst().getSpawnLocation();
    }

    static Listener of(ZonePreparation preparation) {
        try {
            Class.forName("io.papermc.paper.event.player.AsyncPlayerSpawnLocationEvent");
            return (Listener) Class.forName("at.esoren.vystormworlds.ModernJoins").getDeclaredConstructor(ZonePreparation.class).newInstance(preparation);
        } catch (ReflectiveOperationException | LinkageError older) { return new Older(preparation); }
    }

    private static final class Older extends ZoneJoins {
        Older(ZonePreparation preparation) { super(preparation); }

        @EventHandler
        @SuppressWarnings("removal")
        public void joins(PlayerSpawnLocationEvent event) {
            Player player = event.getPlayer();
            Location other = elsewhere(player.getUniqueId(), event.getSpawnLocation());
            if (other != null) event.setSpawnLocation(other);
        }
    }
}
