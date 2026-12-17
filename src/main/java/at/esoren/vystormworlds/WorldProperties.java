package at.esoren.vystormworlds;

import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.logging.Level;
import org.bukkit.Difficulty;
import org.bukkit.GameRule;
import org.bukkit.Location;
import org.bukkit.World;

/** Applies world settings and tracks the locks this plugin owns. Server thread only. */
final class WorldProperties {
    private final FullMode plugin;

    WorldProperties(FullMode plugin) { this.plugin = plugin; }

    @SuppressWarnings({"deprecation", "removal", "unchecked"})
    private static GameRule<Boolean> booleanRule(String modern, String legacy) {
        GameRule<?> rule = GameRule.getByName(modern);
        if (rule == null) rule = GameRule.getByName(legacy);
        if (rule == null || rule.getType() != Boolean.class) throw new IllegalStateException("Missing gamerule " + legacy);
        return (GameRule<Boolean>) rule;
    }

    static GameRule<Boolean> advanceTime() {
        return booleanRule("advance_time", "doDaylightCycle");
    }

    static GameRule<Boolean> advanceWeather() {
        return booleanRule("advance_weather", "doWeatherCycle");
    }

    /** Applies the stored properties to a loaded world. */
    void apply(World world, WorldSettings w) {
        try {
            if (plugin.borders() != null) plugin.borders().apply(world, w);
            // world-rules.enabled false (1.17.0): the world keeps what it has; nothing of worlds.yml is applied to it
            // 1.26.0: a read-only template is not saved by the server (edit mode turns saving on again)
            if (plugin.instances() != null) {
                // saved once when it becomes a template, so its folder (the master for instances) is current
                if (plugin.instances().noSave(world)) { if (noSave.add(world.getUID())) world.save(); world.setAutoSave(false); }
                else if (noSave.remove(world.getUID())) world.setAutoSave(true);
            }
            if (!Features.on(plugin.owner().getConfig(), Features.WORLD_RULES)) return;
            if (!w.difficulty.isEmpty()) world.setDifficulty(Difficulty.valueOf(w.difficulty.toUpperCase(Locale.ROOT)));
            world.setPVP(w.pvp);
            world.setSpawnFlags(w.monsters, w.animals);
            if (w.spawn != null) world.setSpawnLocation(new Location(world, w.spawn.x(), w.spawn.y(), w.spawn.z(), w.spawn.yaw(), w.spawn.pitch()));
            applyLocks(world, w);
            world.removePluginChunkTickets(plugin.owner());
            if (w.keepSpawnLoaded) {
                Location spawn = world.getSpawnLocation();
                int cx = spawn.getBlockX() >> 4, cz = spawn.getBlockZ() >> 4;
                for (int x = -1; x <= 1; x++) for (int z = -1; z <= 1; z++) world.addPluginChunkTicket(cx + x, cz + z, plugin.owner());
            }
        } catch (RuntimeException failure) {
            plugin.owner().getLogger().log(Level.WARNING, "Could not apply all properties to " + world.getName(), failure);
        }
    }

    /** Worlds whose saving this manager switched off (templates); only those get it back. */
    private final Set<java.util.UUID> noSave = new HashSet<>();

    /** Only release a cycle this manager previously locked. */
    private final Set<java.util.UUID> timeLocks = new HashSet<>(), weatherLocks = new HashSet<>();

    void applyLocks(World world, WorldSettings w) {
        long ticks = WorldSettings.lockTicks(w.timeLock);
        if (ticks >= 0) {
            timeLocks.add(world.getUID());
            world.setGameRule(advanceTime(), false);
            if (Math.floorMod(world.getTime() - ticks, 24000L) > 40) world.setTime(ticks);
        } else if (timeLocks.remove(world.getUID())) world.setGameRule(advanceTime(), true);
        if (!w.weatherLock.equals("off")) weatherLocks.add(world.getUID());
        switch (w.weatherLock) {
            case "clear" -> { world.setGameRule(advanceWeather(), false); if (world.hasStorm()) world.setStorm(false); world.setThundering(false); }
            case "rain" -> { world.setGameRule(advanceWeather(), false); if (!world.hasStorm()) world.setStorm(true); world.setThundering(false); }
            case "thunder" -> { world.setGameRule(advanceWeather(), false); if (!world.hasStorm()) world.setStorm(true); if (!world.isThundering()) world.setThundering(true); }
            default -> { if (weatherLocks.remove(world.getUID())) world.setGameRule(advanceWeather(), true); }
        }
    }
}
