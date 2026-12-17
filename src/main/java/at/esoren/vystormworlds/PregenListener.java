package at.esoren.vystormworlds;

import org.bukkit.Bukkit;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.world.ChunkLoadEvent;

/** Observes new chunks on their region thread and schedules player count checks on the server thread. */
final class PregenListener implements Listener {
    private final FullMode plugin;
    private final WorldPregen runtime;

    PregenListener(FullMode plugin, WorldPregen runtime) {
        this.plugin = plugin;
        this.runtime = runtime;
    }

    /** the server made a chunk new (not read from disk): counted as new when the job asked for it */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onChunkLoad(ChunkLoadEvent event) {
        if (event.isNewChunk()) runtime.recordChunk(event);
    }

    /** joins and quits decide at once whether the job pauses or goes on (players rule of the governor) */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) { plugin.sched().global(() -> runtime.govern(Bukkit.getOnlinePlayers().size())); }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) { plugin.sched().global(() -> runtime.govern(Math.max(0, Bukkit.getOnlinePlayers().size() - 1))); }
}
