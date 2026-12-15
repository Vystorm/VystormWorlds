package at.esoren.vystormworlds;

import static org.junit.jupiter.api.Assertions.*;

import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.event.entity.CreatureSpawnEvent.SpawnReason;
import org.junit.jupiter.api.Test;

/** 1.26.0: teleport warmup/cooldown/combat, safe teleport per world, mob allow list and spawn reasons. */
class TeleportRulesTest {
    @Test
    void waitCountsWholeSecondsUp() {
        assertEquals(0, TeleportGate.wait(1000, null, 10));
        assertEquals(0, TeleportGate.wait(1000, 0L, 0), "off");
        assertEquals(10, TeleportGate.wait(0, 0L, 10));
        assertEquals(1, TeleportGate.wait(9001, 0L, 10));
        assertEquals(0, TeleportGate.wait(10000, 0L, 10));
    }

    @Test
    void mobListsAndReasons() {
        assertEquals("zombie,cow", Properties.mobList("Zombie, minecraft:cow zombie"));
        assertEquals("", Properties.mobList("all"));
        assertNull(Properties.mobList("zom bie!"));
        assertEquals("", Properties.reasonList("natural"));
        assertEquals("natural,spawner", Properties.reasonList("natural, SPAWNER"));
        assertNull(Properties.reasonList("teleporter"));
        assertTrue(PlayerRules.counts("", SpawnReason.NATURAL));
        assertFalse(PlayerRules.counts("", SpawnReason.SPAWNER));
        assertTrue(PlayerRules.counts("natural,spawner", SpawnReason.SPAWNER));
        assertTrue(PlayerRules.counts("all", SpawnReason.BREEDING));
        assertTrue(PlayerRules.allowed("", "ZOMBIE"));
        assertTrue(PlayerRules.allowed("zombie,cow", "COW"));
        assertFalse(PlayerRules.allowed("zombie,cow", "CREEPER"));
    }

    @Test
    void propertiesSurviveTheFile() {
        WorldSettings w = new WorldSettings("arena");
        assertNull(Properties.set(w, "safe-teleport", "false", n -> true));
        assertNull(Properties.set(w, "teleport-warmup", "3", n -> true));
        assertNull(Properties.set(w, "teleport-cooldown", "60", n -> true));
        assertNull(Properties.set(w, "mob-allow", "zombie", n -> true));
        assertNull(Properties.set(w, "spawn-reasons", "natural,spawner", n -> true));
        assertEquals("bad-value", Properties.set(w, "teleport-warmup", "999", n -> true));
        YamlConfiguration yaml = new YamlConfiguration();
        w.write(yaml);
        WorldSettings back = WorldSettings.read("arena", yaml);
        assertFalse(back.safeTeleport);
        assertEquals(3, back.teleportWarmup);
        assertEquals(60, back.teleportCooldown);
        assertEquals("zombie", back.mobAllow);
        assertEquals("natural,spawner", back.spawnReasons);
        assertTrue(back.problems.isEmpty(), back.problems.toString());
    }
}
