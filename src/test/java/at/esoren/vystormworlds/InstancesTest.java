package at.esoren.vystormworlds;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Set;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

/** 1.26.0: template worlds, instances and resets (the parts that need no server). */
class InstancesTest {
    @Test
    void templateAndInstanceFieldsSurviveTheFile() {
        WorldSettings w = new WorldSettings("arena_1");
        w.temporary = true;
        w.instanceOf = "arena";
        w.managedBy = "VystormArena";
        YamlConfiguration yaml = new YamlConfiguration();
        w.write(yaml);
        WorldSettings back = WorldSettings.read("arena_1", yaml);
        assertTrue(back.temporary);
        assertEquals("arena", back.instanceOf);
        assertEquals("VystormArena", back.managedBy);
        assertFalse(back.template);
        assertTrue(back.problems.isEmpty(), back.problems.toString());

        WorldSettings plain = new WorldSettings("plain");
        YamlConfiguration empty = new YamlConfiguration();
        plain.write(empty);
        assertFalse(empty.contains("template"), "nothing is written for ordinary worlds");
        assertFalse(empty.contains("instance"));
    }

    @Test
    void anInstanceCopiesTheRulesButIsHiddenTemporaryAndNoTemplate() {
        WorldSettings template = new WorldSettings("arena");
        template.template = true;
        template.pvp = false;
        template.gameMode = "adventure";
        template.displayName = "<red>Arena";
        template.autoload = true;
        WorldSettings copy = Instances.instanceSettings(template, "arena_3", "VystormArena");
        assertFalse(copy.template);
        assertTrue(copy.temporary);
        assertTrue(copy.hidden);
        assertFalse(copy.autoload, "never loaded on start (leftovers are deleted then)");
        assertEquals("arena", copy.instanceOf);
        assertEquals("VystormArena", copy.managedBy);
        assertFalse(copy.pvp);
        assertEquals("adventure", copy.gameMode);
        assertEquals("<red>Arena", copy.displayName);
        // a plain clone of an instance or template is an ordinary world again
        WorldSettings clone = WorldMaintenance.copyOf(copy, null, "kept");
        assertFalse(clone.temporary);
        assertEquals("", clone.instanceOf);
        assertEquals("", clone.managedBy);
    }

    @Test
    void namesCountUpFromOne() {
        Set<String> taken = Set.of("arena_1", "arena_2");
        assertEquals("arena_3", Instances.nextName("arena", taken::contains));
        assertEquals("a_1", Instances.nextName("a", n -> false));
        String longName = "x".repeat(40);
        assertTrue(WorldSettings.validName(Instances.nextName(longName, n -> false)), "a long template name still gives a valid world name");
    }

    @Test
    void theTemplatePropertyRefusesServerWorldsAndInstances() {
        WorldSettings w = new WorldSettings("lobby");
        assertNull(Properties.set(w, "template", "true", n -> true));
        assertTrue(w.template);
        assertEquals("true", Properties.get(w, "template"));
        WorldSettings server = new WorldSettings("world");
        server.serverWorld = true;
        assertEquals("server-world", Properties.set(server, "template", "true", n -> true));
        WorldSettings instance = new WorldSettings("lobby_1");
        instance.temporary = true;
        assertEquals("template-instance", Properties.set(instance, "template", "on", n -> true));
        assertNull(Properties.set(instance, "template", "false", n -> true), "switching it off is always allowed");
    }

    @Test
    void instanceAndResetNeedManagementAndTheirOwnSwitch() {
        assertEquals(List.of(Features.MANAGEMENT, Features.INSTANCES), WorldsCommand.switchesOf("instance", new String[] {"instance", "arena"}));
        assertEquals(List.of(Features.MANAGEMENT, Features.INSTANCES), WorldsCommand.switchesOf("reset", new String[] {"reset", "arena_1"}));
        assertEquals(WorldsCommand.ADMIN_NODE, WorldsCommand.nodeOf("instance"));
        assertEquals(WorldsCommand.ADMIN_NODE, MenuAccess.node("reset"));
        assertTrue(Features.SWITCHES.contains(Features.INSTANCES));
    }
}
