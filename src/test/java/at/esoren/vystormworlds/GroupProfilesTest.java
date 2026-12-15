package at.esoren.vystormworlds;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.EnumSet;
import java.util.List;
import java.util.UUID;
import org.bukkit.GameMode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** 1.26.0: game mode profiles, snapshots of group states. */
class GroupProfilesTest {
    @TempDir Path dir;

    @Test
    void gameModeProfilesKeepSurvivalInTheGroup() {
        assertEquals("main", PlayerRules.profile("main", GameMode.SURVIVAL, true));
        assertEquals("main@creative", PlayerRules.profile("main", GameMode.CREATIVE, true));
        assertEquals("main@spectator", PlayerRules.profile("main", GameMode.SPECTATOR, true));
        assertEquals("main", PlayerRules.profile("main", GameMode.CREATIVE, false));
        assertEquals("main", PlayerRules.baseGroup("main@adventure"));
        assertEquals("main", PlayerRules.baseGroup("main"));
        // a profile can never be mistaken for a group: groups have no @
        assertFalse(WorldSettings.validGroup("main@creative"));
    }

    @Test
    void profilesAreOnForNewServersButNotForOldConfigs() throws Exception {
        org.bukkit.configuration.file.YamlConfiguration shipped = new org.bukkit.configuration.file.YamlConfiguration();
        try (var in = GroupProfilesTest.class.getResourceAsStream("/config.yml")) {
            shipped.loadFromString(new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
        }
        assertTrue(PlayerRules.gameModeProfiles(shipped), "a new server gets the shipped config.yml");
        org.bukkit.configuration.file.YamlConfiguration old = new org.bukkit.configuration.file.YamlConfiguration();
        old.loadFromString("groups:\n  enabled: true\n  separate: [inventory]\n");
        old.setDefaults(shipped);
        assertFalse(PlayerRules.gameModeProfiles(old), "a 1.25.0 config without the line keeps one state per group");
        old.loadFromString("groups:\n  game-mode-profiles: true\n");
        assertTrue(PlayerRules.gameModeProfiles(old));
    }

    private static PlayerState state(String group, String inventory, long at) {
        return new PlayerState(group, at, EnumSet.allOf(PlayerState.Part.class), inventory, 0, "", 1, 0f, 0, 20, 20, 5f, 0f, List.of(), 20);
    }

    @Test
    void everyRewriteKeepsTheLastStatesNewestFirst() throws Exception {
        StateStore store = new StateStore(dir, Vystorm.vystorm_core._coreMethods.dataStorage.AtomicFilesInterface.DEFAULT);
        store.keep(2);
        UUID id = UUID.randomUUID();
        store.save(id, state("a", "first", 1));
        assertTrue(store.snapshots(id).isEmpty(), "the first file has nothing before it");
        store.save(id, state("a", "second", 2));
        Thread.sleep(5);
        store.save(id, state("a", "third", 3));
        Thread.sleep(5);
        store.save(id, state("a", "fourth", 4));
        List<StateStore.Snapshot> kept = store.snapshots(id, "a");
        assertEquals(2, kept.size(), "only groups.snapshots are kept");
        assertEquals("third", store.read(kept.get(0)).inventory());
        assertEquals("second", store.read(kept.get(1)).inventory());
        assertEquals(List.of("a"), store.groups(id), "the snapshots folder is no group");
        assertEquals(kept.get(0), WorldsCommand.pickSnapshot(kept, "1"));
        assertEquals(kept.get(1), WorldsCommand.pickSnapshot(kept, kept.get(1).id()));
        assertNull(WorldsCommand.pickSnapshot(kept, "3"));
        assertNull(WorldsCommand.pickSnapshot(kept, "b/1"));
    }

    @Test
    void noSnapshotsWhenSwitchedOff() throws Exception {
        StateStore store = new StateStore(dir, Vystorm.vystorm_core._coreMethods.dataStorage.AtomicFilesInterface.DEFAULT);
        store.keep(0);
        UUID id = UUID.randomUUID();
        store.save(id, state("a", "first", 1));
        store.save(id, state("a", "second", 2));
        assertTrue(store.snapshots(id).isEmpty());
        assertFalse(Files.exists(dir.resolve(id.toString()).resolve("snapshots")));
    }

    @Test
    void aSnapshotThatCannotBeReadGivesNull() throws Exception {
        StateStore store = new StateStore(dir, Vystorm.vystorm_core._coreMethods.dataStorage.AtomicFilesInterface.DEFAULT);
        Path broken = dir.resolve("x.yml");
        Files.writeString(broken, "format: 1\ngroup: other\n");
        assertNull(store.read(new StateStore.Snapshot("a", 1, broken)));
        assertNotNull(store);
    }
}
