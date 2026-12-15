package at.esoren.vystormworlds;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;

/**
 * {@code /worlds groups selftest} (1.25.0): checks on this server, with its disk and its item format, that a group swap
 * keeps everything. Works in {@code groups/.selftest-<time>} with a made-up player and removes the folder afterwards;
 * real players and their files are never touched.
 *
 * <ol>
 *   <li>items: the server's item format reads back what it wrote</li>
 *   <li>disk: a state is written atomically and read back the same</li>
 *   <li>swap: A to B and back, nothing lost and nothing doubled</li>
 *   <li>failed save: when the group file cannot be written, the player keeps everything and the stamp stays</li>
 *   <li>lock: a second swap while one runs is refused (BUSY) and changes nothing</li>
 * </ol>
 */
final class GroupSelfTest {
    record Check(String name, boolean ok, String detail) {}

    /** Encodes and decodes item lists (the server's own format through Core); {@code sample} is a list of test items. */
    interface Items {
        String sample();
        /** Whether the decoded text equals the sample (same items, same amounts). */
        boolean sameAsSample(String encoded);
    }

    private GroupSelfTest() {}

    static List<Check> run(Path groupsFolder, Vystorm.vystorm_core._coreMethods.dataStorage.AtomicFilesInterface files, Items items) {
        List<Check> checks = new ArrayList<>();
        Path dir = groupsFolder.resolve(".selftest-" + System.currentTimeMillis());
        try {
            String sample = null;
            try {
                sample = items.sample();
                checks.add(new Check("items", items.sameAsSample(sample), "encode/decode"));
            } catch (RuntimeException | LinkageError failure) { checks.add(new Check("items", false, failure.toString())); }
            if (sample == null) sample = "";
            StateStore store = new StateStore(dir, files);
            UUID id = new UUID(0x5e1f, System.nanoTime());
            PlayerState written = new PlayerState("a", 1, EnumSet.allOf(PlayerState.Part.class), sample, 3, sample, 7, 0.5f, 120, 13.0, 9, 2f, 1f,
                    List.of(new PlayerState.Effect("minecraft:speed", 200, 1, false, true, true)), 26.0);
            try {
                store.save(id, written);
                StateStore.Loaded read = store.load(id, "a");
                checks.add(new Check("disk", written.equals(read.state()), read.state() == null ? "nothing read back" : "write/read"));
            } catch (IOException | RuntimeException failure) { checks.add(new Check("disk", false, failure.toString())); }
            checks.add(swap(new GroupSwitcher(new StateStore(dir.resolve("swap"), files)), sample));
            checks.add(failedSave(sample, dir.resolve("blocked"), files));
            checks.add(lock(new GroupSwitcher(new StateStore(dir.resolve("lock"), files)), sample));
        } finally {
            try { if (Files.exists(dir)) WorldPaths.deleteTree(dir); } catch (IOException ignored) { /* a leftover test folder is harmless */ }
        }
        return checks;
    }

    /** A player held in memory: what it carries, under which stamp. */
    static final class MemoryPlayer implements GroupSwitcher.LivePlayer {
        final UUID id = new UUID(0x5e1f, System.nanoTime());
        String stamp;
        PlayerState carried;
        Runnable duringApply = () -> { };

        MemoryPlayer(String stamp, PlayerState carried) { this.stamp = stamp; this.carried = carried; }

        @Override public UUID id() { return id; }
        @Override public String stamp() { return stamp; }
        @Override public void stamp(String group) { stamp = group; }
        @Override public PlayerState capture(String group, Set<PlayerState.Part> parts) { return carried; }
        @Override public void apply(PlayerState state, Set<PlayerState.Part> parts) { duringApply.run(); carried = state; }
        @Override public void persist() { }
    }

    private static PlayerState carrying(String group, String items) {
        return new PlayerState(group, 0, EnumSet.allOf(PlayerState.Part.class), items, 0, "", 1, 0f, 0, 20, 20, 5f, 0f, List.of(), 20);
    }

    static Check swap(GroupSwitcher switcher, String items) {
        MemoryPlayer player = new MemoryPlayer("a", carrying("a", items));
        Set<PlayerState.Part> all = EnumSet.allOf(PlayerState.Part.class);
        GroupSwitcher.Result toB = switcher.switchTo(player, "b", all, 1);
        boolean emptyInB = player.carried.inventory().isEmpty() && "b".equals(player.stamp);
        GroupSwitcher.Result back = switcher.switchTo(player, "a", all, 2);
        boolean ok = toB.outcome() == GroupSwitcher.Outcome.SWITCHED_FIRST_VISIT && emptyInB && back.outcome() == GroupSwitcher.Outcome.SWITCHED
                && items.equals(player.carried.inventory()) && "a".equals(player.stamp);
        return new Check("swap", ok, toB.outcome() + " / " + back.outcome());
    }

    static Check failedSave(String items, Path dir, Vystorm.vystorm_core._coreMethods.dataStorage.AtomicFilesInterface files) {
        // a regular file where the player's folder should be: every write fails
        try {
            Files.createDirectories(dir);
        } catch (IOException failure) { return new Check("failed-save", false, failure.toString()); }
        MemoryPlayer player = new MemoryPlayer("a", carrying("a", items));
        try { Files.writeString(dir.resolve(player.id().toString()), "blocked"); }
        catch (IOException failure) { return new Check("failed-save", false, failure.toString()); }
        GroupSwitcher.Result result = new GroupSwitcher(new StateStore(dir, files)).switchTo(player, "b", EnumSet.allOf(PlayerState.Part.class), 1);
        boolean ok = result.failed() && "a".equals(player.stamp) && items.equals(player.carried.inventory());
        return new Check("failed-save", ok, String.valueOf(result.outcome()));
    }

    static Check lock(GroupSwitcher switcher, String items) {
        MemoryPlayer player = new MemoryPlayer("a", carrying("a", items));
        GroupSwitcher.Result[] inner = new GroupSwitcher.Result[1];
        player.duringApply = () -> { if (inner[0] == null) inner[0] = switcher.switchTo(player, "c", EnumSet.allOf(PlayerState.Part.class), 3); };
        GroupSwitcher.Result outer = switcher.switchTo(player, "b", EnumSet.allOf(PlayerState.Part.class), 2);
        boolean ok = inner[0] != null && inner[0].outcome() == GroupSwitcher.Outcome.BUSY && outer.outcome() == GroupSwitcher.Outcome.SWITCHED_FIRST_VISIT
                && "b".equals(player.stamp) && !switcher.locked(player.id());
        return new Check("lock", ok, (inner[0] == null ? "-" : inner[0].outcome()) + " / " + outer.outcome());
    }

    /** {@link Items} on top of an encode and a decode function and a list of sample items (server side). */
    static <T> Items items(Function<T[], String> encode, Function<String, T[]> decode, T[] sample, java.util.function.BiPredicate<T, T> same) {
        return new Items() {
            @Override public String sample() { return encode.apply(sample); }
            @Override public boolean sameAsSample(String encoded) {
                T[] back = decode.apply(encoded);
                if (back.length < sample.length) return false;
                for (int i = 0; i < sample.length; i++) if (!same.test(sample[i], back[i])) return false;
                return true;
            }
        };
    }
}
