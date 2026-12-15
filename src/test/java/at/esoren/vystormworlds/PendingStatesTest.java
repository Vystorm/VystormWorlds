package at.esoren.vystormworlds;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.EnumSet;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** 1.26.0: snapshots put back for offline players, Multiverse profiles of players the server has not seen yet. */
class PendingStatesTest {
    @TempDir Path dir;

    private static PlayerState state(String group, String inventory) {
        return new PlayerState(group, 5, EnumSet.allOf(PlayerState.Part.class), inventory, 0, "", 1, 0f, 0, 20, 20, 5f, 0f, List.of(), 20);
    }

    @Test
    void aSnapshotWaitsForTheNextJoinAndIsDoneOnce() throws Exception {
        PendingStates pending = new PendingStates(dir.resolve("groups"), dir.resolve("pending-profiles"));
        UUID id = UUID.randomUUID();
        assertNull(pending.restoreWaiting(id));
        pending.restoreOnJoin(id, new StateStore.Snapshot("main", 1234L, dir.resolve("x.yml")));
        pending.restoreOnJoin(id, new StateStore.Snapshot("main@creative", 5678L, dir.resolve("y.yml")));
        assertEquals("main@creative/5678", pending.restoreWaiting(id), "the last one an admin chose counts");
        pending.restoreDone(id);
        assertNull(pending.restoreWaiting(id));
        assertTrue(new StateStore(dir.resolve("groups"), Vystorm.vystorm_core._coreMethods.dataStorage.AtomicFilesInterface.DEFAULT).groups(id).isEmpty(),
                "the marker is no group file");
    }

    @Test
    void keptProfilesBecomeGroupFilesAtTheFirstJoinWithoutOverwriting() throws Exception {
        PendingStates pending = new PendingStates(dir.resolve("groups"), dir.resolve("pending-profiles"));
        StateStore store = new StateStore(dir.resolve("groups"), Vystorm.vystorm_core._coreMethods.dataStorage.AtomicFilesInterface.DEFAULT);
        assertTrue(pending.keep("Alex", state("main", "mv-main")));
        assertTrue(pending.keep("alex", state("main@creative", "mv-creative")));
        assertTrue(pending.keep("Alex", state("farm", "mv-farm")));
        assertFalse(pending.keep("ALEX", state("main", "other")), "a second import keeps the first");
        assertEquals(1, pending.waitingPlayers());
        UUID id = UUID.randomUUID();
        store.save(id, state("farm", "already-here"));
        PendingStates.Claimed claimed = pending.claim("Alex", id, store);
        assertEquals(List.of("main", "main@creative"), claimed.taken());
        assertEquals(List.of("farm"), claimed.kept());
        assertTrue(claimed.broken().isEmpty());
        assertEquals("mv-main", store.load(id, "main").state().inventory());
        assertEquals("mv-creative", store.load(id, "main@creative").state().inventory());
        assertEquals("already-here", store.load(id, "farm").state().inventory(), "a group the player has is never written over");
        assertEquals(0, pending.waitingPlayers());
        assertFalse(pending.claim("Alex", id, store).any(), "taken once");
    }

    @Test
    void anUnreadableKeptFileStaysForTheAdmin() throws Exception {
        PendingStates pending = new PendingStates(dir.resolve("groups"), dir.resolve("pending-profiles"));
        StateStore store = new StateStore(dir.resolve("groups"), Vystorm.vystorm_core._coreMethods.dataStorage.AtomicFilesInterface.DEFAULT);
        Files.createDirectories(dir.resolve("pending-profiles").resolve("bob"));
        Files.writeString(dir.resolve("pending-profiles").resolve("bob").resolve("main.yml"), "::: not yaml");
        PendingStates.Claimed claimed = pending.claim("Bob", UUID.randomUUID(), store);
        assertEquals(List.of("main"), claimed.broken());
        assertTrue(Files.exists(dir.resolve("pending-profiles").resolve("bob").resolve("main.yml")));
    }
}
