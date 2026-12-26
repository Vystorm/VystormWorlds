package at.esoren.vystormworlds;

import Vystorm.vystorm_core._coreMethods.dataStorage.AtomicFiles;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

/**
 * Saved group states as {@code <dir>/<uuid>/<group>.yml}. Writes are atomic (temp file, fsync, rename through Core's
 * AtomicFiles), so a crash leaves either the old or the new file. Unreadable files are moved aside as
 * {@code .broken-<millis>} and never deleted; files from a newer plugin version are left alone and refused.
 *
 * <p>With a writer (the plugin's own store, 1.29.1) the file work runs there, one write after the other: snapshot
 * rotation, fsync and rename never block the server thread. Until a write is done its state is kept in memory and
 * {@link #load} returns it, so a swap back right away still gets the newest state (the player's lock in
 * {@link GroupSwitcher} keeps two swaps of one player apart). If a write fails, its state stays in memory and every
 * later save first writes the kept states on the calling thread: while the disk fails, swaps are refused
 * ({@code FAILED_SAVE}) instead of losing a state. Without a writer everything is written on the calling thread.</p>
 */
final class StateStore {
    static final int FORMAT = 1;

    /** Result of a load: the state (null = never saved), whether a broken file was set aside, or a refusal. */
    record Loaded(PlayerState state, boolean setAside, String refused) {}

    private final Path dir;
    /** 1.26.0: how many earlier states per player and group are kept (groups.snapshots, 0 = none). */
    private volatile int keep = 5;

    /** An earlier state of a player's group, kept when the group file was rewritten. */
    record Snapshot(String group, long savedAt, Path file) {
        /** Id for menus and commands: {@code group/millis}. */
        String id() { return group + "/" + savedAt; }
    }

    void keep(int snapshots) { keep = Math.clamp(snapshots, 0, 50); }

    private final Vystorm.vystorm_core._coreMethods.dataStorage.AtomicFilesInterface files;

    /** Null: written on the calling thread. */
    private final java.util.concurrent.Executor writer;
    private final java.util.function.Consumer<String> failures;
    /** Contents waiting for (or kept after a failed) write, by file; read by {@link #load} before the disk. */
    private final Map<Path, String> pending = new java.util.concurrent.ConcurrentHashMap<>();
    /** A queued write failed: later saves write the kept states first, on the calling thread. */
    private volatile boolean failing;

    /** Writes on the calling thread. @param files Core's file part, {@code api.data().files()} */
    StateStore(Path dir, Vystorm.vystorm_core._coreMethods.dataStorage.AtomicFilesInterface files) { this(dir, files, null, message -> {}); }

    /**
     * Writes on {@code writer} (one thread: writes stay in order); {@code failures} gets a line for every failed write.
     * Call {@link #close} when the plugin stops.
     */
    StateStore(Path dir, Vystorm.vystorm_core._coreMethods.dataStorage.AtomicFilesInterface files, java.util.concurrent.Executor writer,
               java.util.function.Consumer<String> failures) {
        this.dir = dir;
        this.files = files;
        this.writer = writer;
        this.failures = failures;
    }

    Path file(UUID player, String group) { return dir.resolve(player.toString()).resolve(group + ".yml"); }

    synchronized void save(UUID player, PlayerState state) throws IOException {
        if (state.parts().size() < PlayerState.Part.values().length) {
            Loaded previous = load(player, state.group());
            if (previous.refused() != null) throw new IOException(previous.refused());
            if (previous.setAside()) throw new IOException("Cannot merge inactive fields of the damaged " + state.group() + " snapshot");
            if (previous.state() != null) state = state.retainInactive(previous.state());
        }
        Path target = file(player, state.group());
        String content = serialize(state);
        if (writer == null) { writeNow(player, state.group(), target, content); return; }
        if (failing) {
            drain();
            writeKept();
            writeNow(player, state.group(), target, content);
            failing = false;
            return;
        }
        pending.put(target, content);
        String group = state.group();
        writer.execute(() -> writeQueued(player, group, target, content));
    }

    private void writeNow(UUID player, String group, Path target, String content) throws IOException {
        snapshot(player, group, target);
        files.write(target, content.getBytes(StandardCharsets.UTF_8));
    }

    /** On the writer: the file work, then the memory copy is dropped unless a newer one is waiting. */
    private void writeQueued(UUID player, String group, Path target, String content) {
        try {
            writeNow(player, group, target, content);
            pending.remove(target, content);
        } catch (IOException | RuntimeException failure) {
            failing = true;
            failures.accept("Could not save " + dir.relativize(target) + " (kept in memory, written again with the next save or at shutdown): " + failure);
        }
    }

    /** Writes the states kept after failed writes, on the calling thread; throws at the first one that still fails. */
    private void writeKept() throws IOException {
        for (var entry : List.copyOf(pending.entrySet())) {
            Path path = entry.getKey();
            String group = path.getFileName().toString().replaceFirst("\\.yml$", "");
            UUID player = UUID.fromString(path.getParent().getFileName().toString());
            writeNow(player, group, path, entry.getValue());
            pending.remove(path, entry.getValue());
        }
    }

    /** Waits until every queued write ran (used when writes failed, at shutdown and in tests). */
    void drain() {
        if (writer == null) return;
        try { java.util.concurrent.CompletableFuture.runAsync(() -> {}, writer).get(60, java.util.concurrent.TimeUnit.SECONDS); }
        catch (java.util.concurrent.RejectedExecutionException closed) { /* nothing more can be queued */ }
        catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
        catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException stuck) {
            failures.accept("Group state writes did not finish: " + stuck);
        }
    }

    /** Plugin stop: finishes the queued writes, then writes what is still kept in memory. */
    synchronized void close() {
        if (writer instanceof java.util.concurrent.ExecutorService service) {
            service.shutdown();
            try {
                if (!service.awaitTermination(60, java.util.concurrent.TimeUnit.SECONDS))
                    failures.accept("Group state writes did not finish within 60 seconds");
            } catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
        } else drain();
        try { writeKept(); }
        catch (IOException | RuntimeException failure) {
            failures.accept("Could not save group states at shutdown, " + pending.size() + " player state(s) are lost: " + failure);
        }
    }

    /** Keeps the file about to be replaced as a snapshot (best effort: a failure never stops the save). */
    private void snapshot(UUID player, String group, Path current) {
        if (keep <= 0 || !Files.isRegularFile(current)) return;
        try {
            Path folder = dir.resolve(player.toString()).resolve("snapshots").resolve(group);
            Files.createDirectories(folder);
            long stamp = Math.max(System.currentTimeMillis(), Files.getLastModifiedTime(current).toMillis());
            Path copy = folder.resolve(stamp + ".yml");
            while (Files.exists(copy)) copy = folder.resolve(++stamp + ".yml");
            Files.copy(current, copy);
            List<Snapshot> all = snapshots(player, group);
            for (int i = keep; i < all.size(); i++) Files.deleteIfExists(all.get(i).file());
        } catch (IOException | RuntimeException failure) { /* snapshots are a convenience; the save itself goes on */ }
    }

    /** Snapshots of one group of a player, newest first. */
    List<Snapshot> snapshots(UUID player, String group) {
        Path folder = dir.resolve(player.toString()).resolve("snapshots").resolve(group);
        if (!Files.isDirectory(folder)) return List.of();
        try (Stream<Path> list = Files.list(folder)) {
            return list.map(p -> {
                String name = p.getFileName().toString();
                if (!name.endsWith(".yml")) return null;
                try { return new Snapshot(group, Long.parseLong(name.substring(0, name.length() - 4)), p); }
                catch (NumberFormatException other) { return null; }
            }).filter(java.util.Objects::nonNull).sorted(java.util.Comparator.comparingLong(Snapshot::savedAt).reversed()).toList();
        } catch (IOException failure) { return List.of(); }
    }

    /** Snapshots of all groups of a player, newest first. */
    List<Snapshot> snapshots(UUID player) {
        Path folder = dir.resolve(player.toString()).resolve("snapshots");
        if (!Files.isDirectory(folder)) return List.of();
        List<Snapshot> all = new ArrayList<>();
        try (Stream<Path> groups = Files.list(folder)) {
            for (Path g : groups.toList()) if (Files.isDirectory(g)) all.addAll(snapshots(player, g.getFileName().toString()));
        } catch (IOException failure) { return List.of(); }
        all.sort(java.util.Comparator.comparingLong(Snapshot::savedAt).reversed());
        return all;
    }

    /** Reads a snapshot; null when it is unreadable. */
    PlayerState read(Snapshot snapshot) {
        try {
            YamlConfiguration yaml = new YamlConfiguration();
            yaml.loadFromString(Files.readString(snapshot.file(), StandardCharsets.UTF_8));
            if (yaml.getInt("format", 0) > FORMAT) return null;
            return deserialize(yaml, snapshot.group());
        } catch (IOException | InvalidConfigurationException | RuntimeException broken) { return null; }
    }

    synchronized Loaded load(UUID player, String group) {
        Path path = file(player, group);
        String waiting = pending.get(path);
        if (waiting == null && !Files.isRegularFile(path)) return new Loaded(null, false, null);
        YamlConfiguration yaml = new YamlConfiguration();
        try {
            yaml.loadFromString(waiting != null ? waiting : Files.readString(path, StandardCharsets.UTF_8));
        } catch (IOException | InvalidConfigurationException broken) {
            if (waiting != null) throw new IllegalStateException("Unreadable state in memory for " + path, broken);
            return unreadable(path);
        }
        int format = yaml.getInt("format", 0);
        if (format > FORMAT) return new Loaded(null, false, "format " + format + " is newer than " + FORMAT);
        try {
            return new Loaded(deserialize(yaml, group), false, null);
        } catch (RuntimeException broken) {
            return unreadable(path);
        }
    }

    /** Groups with a saved state for this player. */
    List<String> groups(UUID player) {
        Path folder = dir.resolve(player.toString());
        java.util.TreeSet<String> names = new java.util.TreeSet<>();
        for (Path waiting : pending.keySet()) if (waiting.getParent().equals(folder)) names.add(waiting.getFileName().toString().replaceFirst("\\.yml$", ""));
        if (Files.isDirectory(folder)) try (Stream<Path> files = Files.list(folder)) {
            files.filter(Files::isRegularFile).map(p -> p.getFileName().toString()).filter(n -> n.endsWith(".yml")).map(n -> n.substring(0, n.length() - 4)).forEach(names::add);
        } catch (IOException failure) { return List.copyOf(names); }
        return List.copyOf(names);
    }

    /** A broken file is set aside; if that fails the swap is refused, so the fresh state is never saved over it. */
    private static Loaded unreadable(Path path) {
        if (setAside(path)) return new Loaded(null, true, null);
        return new Loaded(null, false, path.getFileName() + " is unreadable and could not be set aside (fix or remove it)");
    }

    private static boolean setAside(Path path) {
        try {
            Files.move(path, path.resolveSibling(path.getFileName() + ".broken-" + System.currentTimeMillis()));
            return true;
        } catch (IOException failure) { return false; }
    }

    static String serialize(PlayerState s) {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("format", FORMAT);
        yaml.set("group", s.group());
        yaml.set("saved-at", s.savedAt());
        List<String> parts = new ArrayList<>();
        for (PlayerState.Part part : s.parts()) parts.add(part.id());
        yaml.set("parts", parts);
        if (s.has(PlayerState.Part.INVENTORY)) { yaml.set("inventory", s.inventory()); yaml.set("held-slot", s.heldSlot()); }
        if (s.has(PlayerState.Part.ENDER_CHEST)) yaml.set("ender-chest", s.enderChest());
        if (s.has(PlayerState.Part.EXPERIENCE)) {
            yaml.set("experience.level", s.level());
            yaml.set("experience.progress", (double) s.progress());
            yaml.set("experience.total", s.totalExperience());
        }
        if (s.has(PlayerState.Part.HEALTH)) yaml.set("health", s.health());
        if (s.has(PlayerState.Part.MAX_HEALTH) && s.maxHealth() > 0) yaml.set("max-health", s.maxHealth());
        if (s.has(PlayerState.Part.HUNGER)) {
            yaml.set("food.level", s.food());
            yaml.set("food.saturation", (double) s.saturation());
            yaml.set("food.exhaustion", (double) s.exhaustion());
        }
        if (s.has(PlayerState.Part.EFFECTS)) {
            List<Map<String, Object>> effects = new ArrayList<>();
            for (PlayerState.Effect e : s.effects()) {
                Map<String, Object> map = new LinkedHashMap<>();
                map.put("type", e.type()); map.put("duration", e.duration()); map.put("amplifier", e.amplifier());
                map.put("ambient", e.ambient()); map.put("particles", e.particles()); map.put("icon", e.icon());
                effects.add(map);
            }
            yaml.set("effects", effects);
        }
        return yaml.saveToString();
    }

    static PlayerState deserialize(YamlConfiguration yaml, String group) {
        if (!yaml.contains("format") || !group.equals(yaml.getString("group"))) throw new IllegalArgumentException("not a state file of " + group);
        Set<PlayerState.Part> parts = EnumSet.noneOf(PlayerState.Part.class);
        for (String raw : yaml.getStringList("parts")) {
            PlayerState.Part part = PlayerState.Part.parse(raw);
            if (part != null) parts.add(part);
        }
        if (parts.contains(PlayerState.Part.INVENTORY) && !yaml.isString("inventory")) throw new IllegalArgumentException("inventory missing");
        if (parts.contains(PlayerState.Part.ENDER_CHEST) && !yaml.isString("ender-chest")) throw new IllegalArgumentException("ender chest missing");
        List<PlayerState.Effect> effects = new ArrayList<>();
        for (Map<?, ?> m : yaml.getMapList("effects")) {
            effects.add(new PlayerState.Effect(String.valueOf(m.get("type")), ((Number) m.get("duration")).intValue(), ((Number) m.get("amplifier")).intValue(),
                    Boolean.TRUE.equals(m.get("ambient")), Boolean.TRUE.equals(m.get("particles")), Boolean.TRUE.equals(m.get("icon"))));
        }
        return new PlayerState(group, yaml.getLong("saved-at"), parts, yaml.getString("inventory", ""), yaml.getInt("held-slot"),
                yaml.getString("ender-chest", ""), yaml.getInt("experience.level"), (float) yaml.getDouble("experience.progress"),
                yaml.getInt("experience.total"), yaml.getDouble("health", 20), yaml.getInt("food.level", 20),
                (float) yaml.getDouble("food.saturation", 5), (float) yaml.getDouble("food.exhaustion", 0), effects, yaml.getDouble("max-health", 0));
    }
}
