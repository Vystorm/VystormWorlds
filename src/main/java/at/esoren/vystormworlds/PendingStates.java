package at.esoren.vystormworlds;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.stream.Stream;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

/**
 * Group states that wait for a player's next join (1.26.0):
 * <ul>
 * <li>a snapshot an admin put back while the player was offline ({@code groups/<uuid>/restore-on-join.txt} holds its id);</li>
 * <li>Multiverse-Inventories profiles of players this server has never seen ({@code pending-profiles/<name>/<profile>.yml},
 * by the lower-case player name, as Multiverse names them): they become the player's group files at the first join.</li>
 * </ul>
 * Plain files, no server calls: the join handler hands them to {@link StateStore} and {@link PlayerRules#restore}.
 */
final class PendingStates {
    static final String RESTORE_FILE = "restore-on-join.txt";

    private final Path groups, profiles;

    PendingStates(Path groups, Path profiles) { this.groups = groups; this.profiles = profiles; }

    // ------------------------------------------------------------------ restore on join

    /** Remembers a snapshot to put back at the player's next join (replaces an earlier one). */
    void restoreOnJoin(UUID player, StateStore.Snapshot snapshot) throws IOException {
        Path file = groups.resolve(player.toString()).resolve(RESTORE_FILE);
        Files.createDirectories(file.getParent());
        Path temp = file.resolveSibling(RESTORE_FILE + ".tmp");
        Files.writeString(temp, snapshot.id() + "\n", StandardCharsets.UTF_8);
        Files.move(temp, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE);
    }

    /** The id ({@code group/millis}) of the snapshot waiting for this player, or null. */
    String restoreWaiting(UUID player) {
        Path file = groups.resolve(player.toString()).resolve(RESTORE_FILE);
        try { return Files.isRegularFile(file) ? Files.readString(file, StandardCharsets.UTF_8).strip() : null; }
        catch (IOException unreadable) { return null; }
    }

    void restoreDone(UUID player) {
        try { Files.deleteIfExists(groups.resolve(player.toString()).resolve(RESTORE_FILE)); } catch (IOException ignored) { }
    }

    // ------------------------------------------------------------------ profiles of unknown players

    private Path folder(String name) { return profiles.resolve(name.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_.-]", "_")); }

    /** Keeps an imported state for a player the server does not know yet; false if one for that profile is kept already. */
    boolean keep(String name, PlayerState state) throws IOException {
        Path file = folder(name).resolve(state.group() + ".yml");
        if (Files.exists(file)) return false;
        Files.createDirectories(file.getParent());
        Path temp = file.resolveSibling(state.group() + ".yml.tmp");
        Files.writeString(temp, StateStore.serialize(state), StandardCharsets.UTF_8);
        Files.move(temp, file, java.nio.file.StandardCopyOption.ATOMIC_MOVE);
        return true;
    }

    /** How many players have imported states waiting. */
    int waitingPlayers() {
        if (!Files.isDirectory(profiles)) return 0;
        try (Stream<Path> list = Files.list(profiles)) { return (int) list.filter(Files::isDirectory).count(); }
        catch (IOException failure) { return 0; }
    }

    /** What happened with the states kept for a joining player. */
    record Claimed(List<String> taken, List<String> kept, List<String> broken) {
        boolean any() { return !taken.isEmpty() || !kept.isEmpty() || !broken.isEmpty(); }
    }

    /**
     * Moves the states kept under the player's name into their group files. A group the player already has a file
     * for keeps it (the kept state is dropped, never written over). Unreadable files stay for the admin.
     */
    Claimed claim(String name, UUID player, StateStore store) {
        Path folder = folder(name);
        List<String> taken = new ArrayList<>(), kept = new ArrayList<>(), broken = new ArrayList<>();
        if (!Files.isDirectory(folder)) return new Claimed(taken, kept, broken);
        List<Path> files;
        try (Stream<Path> list = Files.list(folder)) { files = list.filter(p -> p.getFileName().toString().endsWith(".yml")).sorted().toList(); }
        catch (IOException failure) { return new Claimed(taken, kept, List.of(folder.getFileName().toString())); }
        List<String> have = store.groups(player);
        for (Path file : files) {
            String profile = file.getFileName().toString();
            profile = profile.substring(0, profile.length() - 4);
            try {
                if (have.contains(profile)) { kept.add(profile); Files.delete(file); continue; }
                YamlConfiguration yaml = new YamlConfiguration();
                yaml.loadFromString(Files.readString(file, StandardCharsets.UTF_8));
                PlayerState state = StateStore.deserialize(yaml, profile);
                store.save(player, state);
                Files.delete(file);
                taken.add(profile);
            } catch (IOException | InvalidConfigurationException | RuntimeException failure) {
                broken.add(profile);
            }
        }
        if (broken.isEmpty()) {
            try { Files.deleteIfExists(folder); } catch (IOException ignored) { /* a stray file: left for the admin */ }
        }
        return new Claimed(taken, kept, broken);
    }
}
