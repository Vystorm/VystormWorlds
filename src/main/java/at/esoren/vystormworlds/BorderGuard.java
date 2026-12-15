package at.esoren.vystormworlds;

import Vystorm.vystorm_core._coreMethods.eventRegulator.EventStage;
import Vystorm.vystorm_core._coreMethods.eventRegulator.EventStages;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.WorldBorder;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerPortalEvent;
import org.bukkit.event.player.PlayerTeleportEvent;

/**
 * Keeps players inside the border of worlds with a {@code border} size (1.26.0). The vanilla border draws the line and
 * stops walking; this closes the ways around it: teleports of other plugins, commands, end gateways and portal exits
 * that end outside are moved inside, ender pearls and chorus fruit that would land outside do nothing, and a check twice
 * a second catches everyone who still got out (elytra, boats, riding incl. striders, riptide, sit plugins): they are
 * taken off their mount and brought back as the world's {@code border-mode} says. {@code push}: just inside where they
 * crossed; {@code mirror}: as far inside as they were outside; {@code wrap}: in at the opposite side. The landing is a
 * safe spot found after its chunks are loaded. Players with {@code vystormworlds.border.bypass} are left alone. During
 * a border event the shrinking vanilla border counts.
 */
final class BorderGuard {
    static final String BYPASS = "vystormworlds.border.bypass";
    static final List<String> MODES = List.of("push", "mirror", "wrap");
    /** How far inside a player is put (blocks). */
    static final double INSET = 1.5;

    /** The inside of a border: x and z from min to max. */
    record Box(double minX, double minZ, double maxX, double maxZ) {
        boolean inside(double x, double z, double tolerance) {
            return x >= minX - tolerance && x <= maxX + tolerance && z >= minZ - tolerance && z <= maxZ + tolerance;
        }

        /** Distance to the nearest edge from inside (negative outside). */
        double edgeDistance(double x, double z) {
            return Math.min(Math.min(x - minX, maxX - x), Math.min(z - minZ, maxZ - z));
        }
    }

    private final FullMode plugin;
    private final Set<UUID> pending = new HashSet<>();

    BorderGuard(FullMode plugin) { this.plugin = plugin; }

    static Box box(double centerX, double centerZ, double size) {
        double half = size / 2;
        return new Box(centerX - half, centerZ - half, centerX + half, centerZ + half);
    }

    /**
     * Where a player outside {@code b} goes back in. {@code mode}: push, mirror or wrap; the result is always at least
     * {@code inset} inside (a border smaller than twice the inset: its middle).
     */
    static double[] target(String mode, Box b, double x, double z, double inset) {
        double nx = x, nz = z;
        switch (mode == null ? "push" : mode) {
            case "mirror" -> {
                if (x > b.maxX()) nx = 2 * b.maxX() - x; else if (x < b.minX()) nx = 2 * b.minX() - x;
                if (z > b.maxZ()) nz = 2 * b.maxZ() - z; else if (z < b.minZ()) nz = 2 * b.minZ() - z;
            }
            case "wrap" -> {
                if (x > b.maxX()) nx = b.minX() + inset; else if (x < b.minX()) nx = b.maxX() - inset;
                if (z > b.maxZ()) nz = b.minZ() + inset; else if (z < b.minZ()) nz = b.maxZ() - inset;
            }
            default -> { }
        }
        return new double[] {clampInside(nx, b.minX(), b.maxX(), inset), clampInside(nz, b.minZ(), b.maxZ(), inset)};
    }

    private static double clampInside(double v, double min, double max, double inset) {
        if (max - min <= 2 * inset) return (min + max) / 2;
        return Math.clamp(v, min + inset, max - inset);
    }

    /** The border that counts now: the shrinking vanilla one during an event, else the configured one; null = none. */
    Box boxOf(World world) {
        if (world == null || !on()) return null;
        WorldSettings w = plugin.settings(world);
        if (w == null || w.border <= 0) return null;
        if (plugin.borders() != null && plugin.borders().active(world.getName())) {
            WorldBorder border = world.getWorldBorder();
            return box(border.getCenter().getX(), border.getCenter().getZ(), border.getSize());
        }
        double[] c = BorderEvents.center(w.borderCenter, world.getSpawnLocation(), w.border);
        return c == null ? null : box(c[0], c[1], w.border);
    }

    static String mode(WorldSettings w) { return w == null || !MODES.contains(w.borderMode) ? "push" : w.borderMode; }

    // ------------------------------------------------------------------ teleports (stage ADJUST)

    /** Stage ACT: after the portal links (ADJUST) chose the target world. */
    void handleSharedEvents(EventStages stages) {
        stages.handle(plugin.owner(), PlayerTeleportEvent.class, EventStage.ACT, this::teleport);
        stages.handle(plugin.owner(), PlayerPortalEvent.class, EventStage.ACT, this::teleport);
    }

    boolean on() { return Features.on(plugin.owner().getConfig(), Features.BORDER) && Features.on(plugin.owner().getConfig(), Features.BORDER_GUARD); }

    /** A teleport that ends outside the border: moved inside (pearls and chorus fruit: nothing happens). */
    public void teleport(PlayerTeleportEvent event) {
        Location to = event.getTo();
        if (to == null || to.getWorld() == null || event.getPlayer().hasPermission(BYPASS)) return;
        Box b = boxOf(to.getWorld());
        if (b == null || b.inside(to.getX(), to.getZ(), 0)) return;
        PlayerTeleportEvent.TeleportCause cause = event.getCause();
        // by name: CHORUS_FRUIT became CONSUMABLE_EFFECT in newer servers
        if (List.of("ENDER_PEARL", "CHORUS_FRUIT", "CONSUMABLE_EFFECT").contains(cause.name()) && to.getWorld().equals(event.getFrom().getWorld())) {
            event.setCancelled(true);
            notice(event.getPlayer());
            return;
        }
        double[] in = target("push", b, to.getX(), to.getZ(), INSET);
        Location moved = to.clone();
        moved.setX(in[0]);
        moved.setZ(in[1]);
        // the exit of a portal is searched by the server around this point; other teleports land on a safe spot when
        // the chunk is there already (no chunk is loaded on the server thread for this)
        if (!(event instanceof PlayerPortalEvent) && to.getWorld().isChunkLoaded(moved.getBlockX() >> 4, moved.getBlockZ() >> 4)) {
            Location safe = Teleports.safe(moved, 4);
            if (safe != null) moved = safe;
        }
        event.setTo(moved);
    }

    // ------------------------------------------------------------------ the check

    /** Twice a second: everyone outside is brought back; particles for those near the edge. */
    void tick() {
        if (!on()) return;
        boolean particles = plugin.owner().getConfig().getBoolean("border-guard.particles", true);
        for (WorldSettings w : plugin.registry().all()) {
            if (w.border <= 0) continue;
            World world = WorldManager.loaded(w.name);
            if (world == null || world.getPlayers().isEmpty()) continue;
            Box b = boxOf(world);
            if (b == null) continue;
            for (Player player : world.getPlayers()) {
                Location at = player.getLocation();
                if (player.hasPermission(BYPASS)) continue;
                if (!b.inside(at.getX(), at.getZ(), 0.5)) bringBack(player, w, b);
                else if (particles && b.edgeDistance(at.getX(), at.getZ()) < 6) particles(player, b, at);
            }
        }
    }

    private void bringBack(Player player, WorldSettings w, Box b) {
        if (!pending.add(player.getUniqueId())) return;
        // off every mount first (boats, horses, striders, minecarts, sit plugins): the mount stays where it is
        Entity vehicle = player.getVehicle();
        if (vehicle != null) player.leaveVehicle();
        if (player.isGliding()) player.setGliding(false);
        player.setVelocity(new org.bukkit.util.Vector(0, 0, 0));
        Location at = player.getLocation();
        String mode = mode(w);
        double[] in = target(mode, b, at.getX(), at.getZ(), INSET);
        World world = at.getWorld();
        int bx = (int) Math.floor(in[0]), bz = (int) Math.floor(in[1]);
        // chunks first (in the background), then a safe spot; wrap and mirror land on the ground at the target
        plugin.manager().loadAround(world, bx, bz, 1, () -> {
            if (!player.isOnline() || !player.getWorld().equals(world)) { pending.remove(player.getUniqueId()); return; }
            double y = at.getY();
            if (!mode.equals("push") && world.getEnvironment() != World.Environment.NETHER) y = world.getHighestBlockYAt(bx, bz) + 1;
            Location spot = Teleports.safe(new Location(world, in[0], y, in[1], at.getYaw(), at.getPitch()), 6);
            if (spot == null) spot = new Location(world, in[0], world.getHighestBlockYAt(bx, bz) + 1, in[1], at.getYaw(), at.getPitch());
            plugin.core().compat().platform().teleportAsync(player, spot, PlayerTeleportEvent.TeleportCause.PLUGIN)
                    .whenComplete((ok, failure) -> plugin.tasks().now(() -> pending.remove(player.getUniqueId())));
            notice(player);
        });
    }

    private long lastNotice;

    private void notice(Player player) {
        long now = System.currentTimeMillis();
        if (now - lastNotice < 1000) return;
        lastNotice = now;
        plugin.lang().actionBar(player, "border-kept-inside");
        try { player.playSound(player.getLocation(), "minecraft:block.amethyst_block.hit", 0.6f, 0.6f); } catch (RuntimeException | LinkageError noSound) { /* cue is optional */ }
    }

    /** A few sparks on the border plane in front of the player, only they see them. */
    private static void particles(Player player, Box b, Location at) {
        double x = at.getX(), z = at.getZ();
        double[][] edges = {
                {b.minX(), Math.clamp(z, b.minZ(), b.maxZ()), x - b.minX()}, {b.maxX(), Math.clamp(z, b.minZ(), b.maxZ()), b.maxX() - x},
                {Math.clamp(x, b.minX(), b.maxX()), b.minZ(), z - b.minZ()}, {Math.clamp(x, b.minX(), b.maxX()), b.maxZ(), b.maxZ() - z}};
        for (double[] e : edges) {
            if (e[2] >= 6) continue;
            boolean alongZ = e[0] == b.minX() || e[0] == b.maxX();
            for (int i = -2; i <= 2; i++) {
                double px = alongZ ? e[0] : e[0] + i, pz = alongZ ? e[1] + i : e[1];
                try { player.spawnParticle(org.bukkit.Particle.END_ROD, px, at.getY() + 1 + (i & 1), pz, 1, 0, 0.3, 0, 0); }
                catch (RuntimeException | LinkageError noParticle) { return; }
            }
        }
    }

}
