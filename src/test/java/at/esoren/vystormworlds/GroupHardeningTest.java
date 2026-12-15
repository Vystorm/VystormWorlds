package at.esoren.vystormworlds;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import Vystorm.vystorm_core._coreMethods.dataStorage.AtomicFilesInterface;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.EnumSet;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** 1.25.0: max-health as a part of a group state, the swap lock and the self-test. */
class GroupHardeningTest {
    @TempDir Path dir;

    @Test
    void maxHealthIsStoredAndReadBack() throws Exception {
        StateStore store = new StateStore(dir, AtomicFilesInterface.DEFAULT);
        UUID id = UUID.randomUUID();
        PlayerState s = new PlayerState("a", 5, EnumSet.allOf(PlayerState.Part.class), "inv", 1, "ender", 2, 0.25f, 30, 18, 17, 3f, 0.5f, List.of(), 30.0);
        store.save(id, s);
        assertEquals(s, store.load(id, "a").state());
    }

    @Test
    void anOldFileWithoutMaxHealthReadsAsUnknown() throws Exception {
        Path file = dir.resolve(UUID.randomUUID().toString()).resolve("a.yml");
        Files.createDirectories(file.getParent());
        Files.writeString(file, "format: 1\ngroup: a\nsaved-at: 1\nparts: [inventory, health]\ninventory: ''\nheld-slot: 0\nhealth: 12.0\n");
        PlayerState read = new StateStore(dir, AtomicFilesInterface.DEFAULT).load(UUID.fromString(file.getParent().getFileName().toString()), "a").state();
        assertFalse(read.has(PlayerState.Part.MAX_HEALTH));
        assertEquals(0, read.maxHealth());
    }

    @Test
    void savingOnlySomePartsKeepsTheStoredMaxHealth() throws Exception {
        StateStore store = new StateStore(dir, AtomicFilesInterface.DEFAULT);
        UUID id = UUID.randomUUID();
        store.save(id, new PlayerState("a", 1, EnumSet.allOf(PlayerState.Part.class), "x", 0, "", 0, 0f, 0, 20, 20, 5f, 0f, List.of(), 40.0));
        store.save(id, new PlayerState("a", 2, EnumSet.of(PlayerState.Part.INVENTORY), "y", 0, "", 0, 0f, 0, 20, 20, 5f, 0f, List.of()));
        PlayerState read = store.load(id, "a").state();
        assertEquals("y", read.inventory());
        assertEquals(40.0, read.maxHealth());
    }

    @Test
    void maxHealthIsAPartTheConfigCanName() {
        assertEquals(PlayerState.Part.MAX_HEALTH, PlayerState.Part.parse("max-health"));
    }

    @Test
    void aSwapThatStartsDuringASwapIsBusyAndChangesNothing() {
        GroupSelfTest.Check check = GroupSelfTest.lock(new GroupSwitcher(new StateStore(dir, AtomicFilesInterface.DEFAULT)), "items");
        assertTrue(check.ok(), check.detail());
    }

    @Test
    void aHeldLockMakesTheSwapBusy() {
        GroupSwitcher switcher = new GroupSwitcher(new StateStore(dir, AtomicFilesInterface.DEFAULT));
        GroupSelfTest.MemoryPlayer player = new GroupSelfTest.MemoryPlayer("a", PlayerState.fresh("a"));
        assertTrue(switcher.lock(player.id()));
        assertEquals(GroupSwitcher.Outcome.BUSY, switcher.switchTo(player, "b", EnumSet.allOf(PlayerState.Part.class), 1).outcome());
        assertEquals("a", player.stamp());
        switcher.unlock(player.id());
        assertEquals(GroupSwitcher.Outcome.SWITCHED_FIRST_VISIT, switcher.switchTo(player, "b", EnumSet.allOf(PlayerState.Part.class), 2).outcome());
        assertFalse(switcher.locked(player.id()));
    }

    @Test
    void theSelfTestPassesAndCleansUp() throws Exception {
        String[] sample = {"a", "b"};
        GroupSelfTest.Items items = GroupSelfTest.items(s -> String.join(",", s), t -> t.split(","), sample, String::equals);
        List<GroupSelfTest.Check> checks = GroupSelfTest.run(dir, AtomicFilesInterface.DEFAULT, items);
        assertEquals(5, checks.size());
        for (GroupSelfTest.Check c : checks) assertTrue(c.ok(), c.name() + ": " + c.detail());
        try (var left = Files.list(dir)) { assertEquals(0, left.count(), "the test folder is removed"); }
    }

    @Test
    void theSelfTestReportsABrokenItemFormat() {
        String[] sample = {"a", "b"};
        GroupSelfTest.Items items = GroupSelfTest.items(s -> String.join(",", s), t -> new String[] {"a"}, sample, String::equals);
        List<GroupSelfTest.Check> checks = GroupSelfTest.run(dir, AtomicFilesInterface.DEFAULT, items);
        assertFalse(checks.getFirst().ok());
    }
}
