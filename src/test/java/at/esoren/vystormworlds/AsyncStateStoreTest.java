package at.esoren.vystormworlds;

import static org.junit.jupiter.api.Assertions.*;

import Vystorm.vystorm_core._coreMethods.dataStorage.AtomicFilesInterface;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Group files are written (with snapshot rotation and fsync) off the server thread. The swap still sees the newest
 * state at once, writes keep their order, and a broken disk makes later swaps fail safely instead of losing a state.
 */
class AsyncStateStoreTest {
    @TempDir Path dir;

    /** Runs nothing until the test says so: the "file thread". */
    static final class Queue implements Executor {
        final ArrayDeque<Runnable> tasks = new ArrayDeque<>();
        @Override public void execute(Runnable task) { tasks.add(task); }
        void runAll() { while (!tasks.isEmpty()) tasks.poll().run(); }
    }

    private static PlayerState state(String group, String inventory, long at) {
        return new PlayerState(group, at, GroupSwitchTest.ALL, inventory, 0, "", 0, 0f, 0, 20, 20, 5f, 0f, List.of());
    }

    @Test
    void theSwapDoesNotWaitForTheDiskAndStillReadsTheNewestState() throws Exception {
        Queue writer = new Queue();
        List<String> failures = new ArrayList<>();
        StateStore store = new StateStore(dir, AtomicFilesInterface.DEFAULT, writer, failures::add);
        store.keep(5);
        GroupSwitchTest.FakePlayer p = new GroupSwitchTest.FakePlayer();
        GroupSwitcher switcher = new GroupSwitcher(store);
        p.stamp = "a";
        p.inventory = "sword";
        assertEquals(GroupSwitcher.Outcome.SWITCHED_FIRST_VISIT, switcher.switchTo(p, "b", GroupSwitchTest.ALL, 1).outcome());
        assertFalse(Files.exists(store.file(p.id, "a")), "nothing is written on the server thread");
        p.inventory = "pickaxe";
        assertEquals(GroupSwitcher.Outcome.SWITCHED, switcher.switchTo(p, "a", GroupSwitchTest.ALL, 2).outcome());
        assertEquals("sword", p.inventory, "the state saved a moment ago comes back before it reached the disk");
        assertEquals(List.of("a", "b"), store.groups(p.id));

        writer.runAll();
        assertEquals("sword", new StateStore(dir, AtomicFilesInterface.DEFAULT).load(p.id, "a").state().inventory());
        assertEquals("pickaxe", new StateStore(dir, AtomicFilesInterface.DEFAULT).load(p.id, "b").state().inventory());
        assertEquals(List.of(), failures);
    }

    @Test
    void writesKeepTheirOrderAndRotateSnapshotsOnTheFileThread() throws Exception {
        Queue writer = new Queue();
        StateStore store = new StateStore(dir, AtomicFilesInterface.DEFAULT, writer, message -> fail(message));
        store.keep(5);
        java.util.UUID id = java.util.UUID.randomUUID();
        store.save(id, state("a", "one", 1));
        store.save(id, state("a", "two", 2));
        store.save(id, state("a", "three", 3));
        assertTrue(store.snapshots(id).isEmpty(), "no rotation on the server thread");
        assertEquals("three", store.load(id, "a").state().inventory());
        writer.runAll();
        assertEquals("three", new StateStore(dir, AtomicFilesInterface.DEFAULT).load(id, "a").state().inventory());
        assertEquals(2, store.snapshots(id, "a").size(), "each earlier version was kept as a snapshot");
    }

    @Test
    void aFailedWriteKeepsTheStateAndLaterSwapsWaitForTheDisk() throws Exception {
        AtomicBoolean broken = new AtomicBoolean(true);
        AtomicFilesInterface flaky = new AtomicFilesInterface() {
            @Override public void write(Path path, byte[] bytes) throws IOException {
                if (broken.get()) throw new IOException("disk full");
                AtomicFilesInterface.DEFAULT.write(path, bytes);
            }
        };
        var writer = Executors.newSingleThreadExecutor();
        List<String> failures = java.util.Collections.synchronizedList(new ArrayList<>());
        StateStore store = new StateStore(dir, flaky, writer, failures::add);
        java.util.UUID id = java.util.UUID.randomUUID();
        store.save(id, state("a", "sword", 1));
        store.drain();
        assertEquals(1, failures.size(), failures.toString());
        assertEquals("sword", store.load(id, "a").state().inventory(), "the state stays in memory");
        assertThrows(IOException.class, () -> store.save(id, state("b", "pickaxe", 2)), "while the disk fails, a swap is refused");
        broken.set(false);
        store.save(id, state("b", "pickaxe", 3));
        store.close();
        assertEquals("sword", new StateStore(dir, AtomicFilesInterface.DEFAULT).load(id, "a").state().inventory(), "the kept state was written once the disk worked");
        assertEquals("pickaxe", new StateStore(dir, AtomicFilesInterface.DEFAULT).load(id, "b").state().inventory());
    }

    @Test
    void closeWritesEverythingThatIsStillQueued() throws Exception {
        var writer = Executors.newSingleThreadExecutor();
        StateStore store = new StateStore(dir, AtomicFilesInterface.DEFAULT, writer, message -> fail(message));
        java.util.UUID id = java.util.UUID.randomUUID();
        for (int i = 0; i < 20; i++) store.save(id, state("g" + (i % 3), "item" + i, i));
        store.close();
        assertTrue(writer.isShutdown());
        assertEquals("item18", new StateStore(dir, AtomicFilesInterface.DEFAULT).load(id, "g0").state().inventory());
        assertEquals("item19", new StateStore(dir, AtomicFilesInterface.DEFAULT).load(id, "g1").state().inventory());
    }
}
