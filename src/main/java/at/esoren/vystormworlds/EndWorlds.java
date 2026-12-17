package at.esoren.vystormworlds;

import Vystorm.vystorm_core._coreMethods.eventRegulator.EventStage;
import Vystorm.vystorm_core._coreMethods.eventRegulator.EventStages;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.boss.DragonBattle;
import org.bukkit.entity.EnderCrystal;
import org.bukkit.entity.EnderDragon;
import org.bukkit.event.entity.EntityDeathEvent;

/**
 * The end per world (1.26.0). {@code dragon-respawn} (minutes, 0 = never): after the dragon died, the end calls it
 * back by itself once that time is up and a player is in the end - four crystals appear on the exit portal and the
 * vanilla respawn plays. {@code end-exit} (a world name, empty = as before): where the exit portal of this end leads.
 */
final class EndWorlds {
    private final FullMode plugin;
    /** World key -> when the dragon comes back. */
    private final Map<String, Long> due = new HashMap<>();

    EndWorlds(FullMode plugin) { this.plugin = plugin; }

    void handleSharedEvents(EventStages stages) {
        stages.handle(plugin.owner(), EntityDeathEvent.class, EventStage.OBSERVE, true, this::dragonDied);
    }

    private void dragonDied(EntityDeathEvent event) {
        if (!(event.getEntity() instanceof EnderDragon)) return;
        World world = event.getEntity().getWorld();
        WorldSettings w = plugin.settings(world);
        if (w == null || w.dragonRespawn <= 0) return;
        due.put(WorldRegistry.key(world.getName()), System.currentTimeMillis() + w.dragonRespawn * 60_000L);
    }

    /** When the dragon of a world that was killed comes back (pure, for tests): null = not now. */
    static boolean time(long now, Long when, boolean killed, boolean dragonAlive, boolean respawning, boolean playersThere) {
        return killed && !dragonAlive && !respawning && playersThere && when != null && now >= when;
    }

    /** Every 20 seconds. */
    void tick() {
        long now = System.currentTimeMillis();
        for (WorldSettings w : plugin.registry().all()) {
            if (w.dragonRespawn <= 0) { due.remove(WorldRegistry.key(w.name)); continue; }
            World world = WorldManager.loaded(w.name);
            if (world == null || world.getEnvironment() != World.Environment.THE_END) continue;
            DragonBattle battle = world.getEnderDragonBattle();
            if (battle == null) continue;
            boolean killed = battle.hasBeenPreviouslyKilled();
            boolean alive = battle.getEnderDragon() != null && !battle.getEnderDragon().isDead();
            boolean respawning = battle.getRespawnPhase() != DragonBattle.RespawnPhase.NONE;
            String key = WorldRegistry.key(w.name);
            // killed before this run (or while the timer was off): the time counts from now
            if (killed && !alive && !respawning) due.putIfAbsent(key, now + w.dragonRespawn * 60_000L);
            if (alive || respawning) { due.remove(key); continue; }
            if (!time(now, due.get(key), killed, alive, respawning, !world.getPlayers().isEmpty())) continue;
            if (respawn(world, battle)) {
                due.remove(key);
                plugin.owner().getLogger().info("The ender dragon of " + w.name + " is coming back (dragon-respawn " + w.dragonRespawn + " min).");
            }
        }
    }

    private boolean respawn(World world, DragonBattle battle) {
        Location portal = battle.getEndPortalLocation();
        if (portal == null) { battle.generateEndPortal(false); portal = battle.getEndPortalLocation(); }
        if (portal == null) return false;
        List<EnderCrystal> crystals = new ArrayList<>();
        int[][] sides = {{3, 0}, {-3, 0}, {0, 3}, {0, -3}};
        try {
            for (int[] s : sides)
                crystals.add(world.spawn(portal.clone().add(s[0] + 0.5, 1, s[1] + 0.5), EnderCrystal.class, c -> c.setShowingBottom(true)));
            if (battle.initiateRespawn(crystals)) return true;
        } catch (RuntimeException | LinkageError failure) {
            plugin.owner().getLogger().warning("The ender dragon of " + world.getName() + " could not be called back: " + failure);
        }
        for (EnderCrystal c : crystals) c.remove();
        return false;
    }

    /** Where a player leaving this end goes (1.26.0 {@code end-exit}): that world's spawn, or null = as before. */
    Location exit(World end) {
        WorldSettings w = plugin.settings(end);
        if (w == null || w.endExit.isEmpty()) return null;
        World target = WorldManager.ensureLoaded(plugin, w.endExit);
        return target == null ? null : Teleports.spawn(target, plugin.settings(target));
    }
}
