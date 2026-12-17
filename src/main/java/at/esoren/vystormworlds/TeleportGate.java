package at.esoren.vystormworlds;

import Vystorm.vystorm_core._coreMethods.eventRegulator.EventStage;
import Vystorm.vystorm_core._coreMethods.eventRegulator.EventStages;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.player.PlayerQuitEvent;

/**
 * Warmup, cooldown and combat block for the teleports players start themselves (1.26.0): selector, {@code /worlds tp},
 * {@code /worlds spawn}. Per world (the world the player is in): {@code teleport-warmup} seconds standing still (moving
 * or taking damage cancels) and {@code teleport-cooldown} seconds between two teleports. Server-wide
 * {@code teleport.combat-block-seconds} (10): after hitting or being hit by another player no teleport. Portals, admins
 * sending players and other plugins are not slowed. {@code vystormworlds.bypass.teleport-delay} skips all three.
 */
final class TeleportGate implements Listener {
    static final String BYPASS = "vystormworlds.bypass.teleport-delay";

    private record Pending(Location at, long due, Runnable go) {}

    private final FullMode plugin;
    private final Map<UUID, Long> combat = new HashMap<>();
    private final Map<UUID, Long> lastTeleport = new HashMap<>();
    private final Map<UUID, Pending> pending = new HashMap<>();

    TeleportGate(FullMode plugin) { this.plugin = plugin; }

    int combatSeconds() { return Math.clamp(plugin.owner().getConfig().getInt("teleport.combat-block-seconds", 10), 0, 600); }

    /** Seconds left before a teleport is allowed (pure, for tests); 0 = now. */
    static long wait(long now, Long since, int seconds) {
        if (since == null || seconds <= 0) return 0;
        long left = since + seconds * 1000L - now;
        return left <= 0 ? 0 : (left + 999) / 1000;
    }

    /** Runs {@code go} now, after the warmup, or not at all (the player is told why). */
    void start(Player player, Runnable go) {
        if (player.hasPermission(BYPASS)) { go.run(); return; }
        long now = System.currentTimeMillis();
        long fight = wait(now, combat.get(player.getUniqueId()), combatSeconds());
        if (fight > 0) { plugin.lang().actionBar(player, "teleport-combat", "seconds", fight); return; }
        WorldSettings here = plugin.settings(player.getWorld());
        int cooldown = here == null ? 0 : here.teleportCooldown;
        long cool = wait(now, lastTeleport.get(player.getUniqueId()), cooldown);
        if (cool > 0) { plugin.lang().actionBar(player, "teleport-cooldown", "seconds", cool); return; }
        int warmup = here == null ? 0 : here.teleportWarmup;
        Runnable counted = () -> { lastTeleport.put(player.getUniqueId(), System.currentTimeMillis()); go.run(); };
        if (warmup <= 0) { counted.run(); return; }
        pending.put(player.getUniqueId(), new Pending(player.getLocation(), now + warmup * 1000L, counted));
        plugin.lang().actionBar(player, "teleport-warmup", "seconds", warmup);
    }

    /** Every 5 ticks: warmups that ran out go, players who moved lose theirs. */
    void tick() {
        if (pending.isEmpty()) return;
        long now = System.currentTimeMillis();
        for (var entry : Map.copyOf(pending).entrySet()) {
            Player player = plugin.owner().getServer().getPlayer(entry.getKey());
            Pending p = entry.getValue();
            if (player == null) { pending.remove(entry.getKey()); continue; }
            Location at = player.getLocation();
            if (!at.getWorld().equals(p.at().getWorld()) || at.distanceSquared(p.at()) > 0.25) {
                pending.remove(entry.getKey());
                plugin.lang().actionBar(player, "teleport-moved");
                continue;
            }
            if (now >= p.due()) { pending.remove(entry.getKey()); p.go().run(); }
        }
    }

    void handleSharedEvents(EventStages stages) {
        stages.handle(plugin.owner(), EntityDamageEvent.class, EventStage.OBSERVE, this::damaged);
    }

    private void damaged(EntityDamageEvent event) {
        if (event.getEntity() instanceof Player victim && pending.remove(victim.getUniqueId()) != null) plugin.lang().actionBar(victim, "teleport-moved");
        if (!(event instanceof EntityDamageByEntityEvent byEntity) || !(event.getEntity() instanceof Player victim)) return;
        Player attacker = byEntity.getDamager() instanceof Player p ? p
                : byEntity.getDamager() instanceof Projectile projectile && projectile.getShooter() instanceof Player p ? p : null;
        if (attacker == null || attacker.equals(victim)) return;
        long now = System.currentTimeMillis();
        combat.put(victim.getUniqueId(), now);
        combat.put(attacker.getUniqueId(), now);
        pending.remove(attacker.getUniqueId());
    }

    @EventHandler
    public void quit(PlayerQuitEvent event) {
        UUID id = event.getPlayer().getUniqueId();
        pending.remove(id);
        combat.remove(id);
    }
}
