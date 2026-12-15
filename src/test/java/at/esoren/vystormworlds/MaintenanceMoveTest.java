package at.esoren.vystormworlds;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

/** 1.25.0: the maintenance lock as a world property and /worlds move as a command. */
class MaintenanceMoveTest {
    @Test
    void maintenanceIsAPropertyThatIsSavedOnlyWhenOn() {
        WorldSettings w = new WorldSettings("farm");
        assertEquals("false", Properties.get(w, "maintenance"));
        assertNull(Properties.set(w, "maintenance", "on", n -> true));
        assertTrue(w.maintenance);
        YamlConfiguration yaml = new YamlConfiguration();
        w.write(yaml.createSection("farm"));
        assertTrue(yaml.getBoolean("farm.maintenance"));
        assertTrue(WorldSettings.read("farm", yaml.getConfigurationSection("farm")).maintenance);
        assertNull(Properties.set(w, "maintenance", "false", n -> true));
        YamlConfiguration off = new YamlConfiguration();
        w.write(off.createSection("farm"));
        assertFalse(off.contains("farm.maintenance"), "worlds.yml stays as it was for worlds that are open");
        assertEquals("bad-value", Properties.set(w, "maintenance", "maybe", n -> true));
    }

    @Test
    void maintenanceIsOnTheAccessTabAsAToggle() {
        assertTrue(WorldPage.ACCESS.contains("maintenance"));
        assertTrue(WorldsPanel.TOGGLES.contains("maintenance"));
        assertTrue(Properties.KEYS.contains("maintenance"));
    }

    @Test
    void moveIsAnAuditedManagementCommand() {
        assertEquals(WorldsCommand.ADMIN_NODE, WorldsCommand.nodeOf("move"));
        assertTrue(WorldsCommand.switchesOf("move", new String[] {"move", "a", "b"}).contains(Features.MANAGEMENT));
        assertTrue(WorldsCommand.audited("move", new String[] {"move", "a", "b"}));
        assertFalse(WorldsCommand.audited("move", new String[] {"move"}));
    }
}
