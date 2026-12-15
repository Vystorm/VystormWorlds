package at.esoren.vystormworlds;

import io.papermc.paper.event.player.AsyncPlayerSpawnLocationEvent;
import java.util.UUID;
import org.bukkit.Location;
import org.bukkit.event.EventHandler;

/** Paper 1.21.9 and newer choose the place of a joining player before the player exists. */
final class ModernJoins extends ZoneJoins {
    ModernJoins(ZonePreparation preparation) { super(preparation); }

    @EventHandler
    public void joins(AsyncPlayerSpawnLocationEvent event) {
        UUID id = event.getConnection().getProfile().getId();
        Location other = elsewhere(id, event.getSpawnLocation());
        if (other != null) event.setSpawnLocation(other);
    }
}
