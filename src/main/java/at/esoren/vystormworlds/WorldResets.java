package at.esoren.vystormworlds;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.ZonedDateTime;
import java.util.*;
import java.util.stream.Stream;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.entity.Player;

/**
 * Scheduled world resets: worlds with a {@code reset} schedule are regenerated at that time (same or a new random
 * seed, {@code reset-seed}), with a warning to everyone in the world ten minutes and one minute before. The old chunk
 * data goes to backups like a manual {@code /worlds regen}; only the newest {@code reset.keep-backups} of a world are
 * kept. Checked every 20 seconds on the server thread.
 */
final class WorldResets {
    private final FullMode plugin;
    private final Map<String, ZonedDateTime> next = new HashMap<>();
    private final Map<String, String> seen = new HashMap<>();
    private final Map<String, Integer> warned = new HashMap<>();

    WorldResets(FullMode plugin) { this.plugin = plugin; }

    void tick() {
        // switched off: forget the schedule state, so nothing that came due meanwhile runs when it is switched on again
        if (!Features.on(plugin.owner().getConfig(), Features.RESETS)) { next.clear(); seen.clear(); warned.clear(); return; }
        ZonedDateTime now = ZonedDateTime.now();
        Set<String> present = new HashSet<>();
        for (WorldSettings w : plugin.registry().all()) {
            String key = WorldRegistry.key(w.name);
            present.add(key);
            ResetSchedule schedule = ResetSchedule.parse(w.reset);
            if (schedule == null || schedule.kind() == ResetSchedule.Kind.OFF || w.serverWorld) { next.remove(key); seen.remove(key); warned.remove(key); continue; }
            if (!schedule.text().equals(seen.get(key))) { seen.put(key, schedule.text()); next.put(key, schedule.next(now)); warned.remove(key); }
            ZonedDateTime due = next.get(key);
            if (due == null) continue;
            long seconds = java.time.Duration.between(now, due).getSeconds();
            int stage = warned.getOrDefault(key, 0);
            if (seconds <= 600 && seconds > 60 && stage < 1) { warn(w.name, (int) Math.ceilDiv(seconds, 60L)); warned.put(key, 1); }
            else if (seconds <= 60 && seconds > 0 && stage < 2) { warn(w.name, 1); warned.put(key, 2); }
            if (!now.isBefore(due)) {
                next.put(key, schedule.next(now.plusSeconds(1)));
                warned.remove(key);
                reset(w);
            }
        }
        next.keySet().retainAll(present);
        seen.keySet().retainAll(present);
        warned.keySet().retainAll(present);
    }

    /** When the next automatic reset of a world runs, or null. */
    ZonedDateTime nextReset(String name) {
        WorldSettings w = plugin.registry().get(name);
        ResetSchedule schedule = w == null ? null : ResetSchedule.parse(w.reset);
        return schedule != null && schedule.text().equals(seen.get(WorldRegistry.key(name))) && Features.on(plugin.owner().getConfig(), Features.RESETS)
                ? next.get(WorldRegistry.key(name)) : null;
    }

    void onEntry(Player player) {
        String name = player.getWorld().getName();
        ZonedDateTime due = nextReset(name);
        if (due == null) return;
        long seconds = java.time.Duration.between(ZonedDateTime.now(), due).getSeconds();
        if (seconds > 0 && seconds <= 600) warning(player, name, Math.ceilDiv(seconds, 60L));
    }

    private void warn(String name, int minutes) {
        World world = Bukkit.getWorld(name);
        if (world == null) return;
        for (Player player : world.getPlayers()) warning(player, name, minutes);
    }

    /** Countdown in the action bar with a bell; the old chat line only with {@code reset.chat-warnings: true}. */
    private void warning(Player player, String name, long minutes) {
        try { player.playSound(player.getLocation(), "minecraft:block.bell.use", 0.8f, 0.6f); }
        catch (RuntimeException | LinkageError noSound) { /* cue is optional */ }
        if (plugin.owner().getConfig().getBoolean("reset.chat-warnings", false)) plugin.lang().send(player, "reset-warning", "world", name, "minutes", minutes);
        else plugin.lang().actionBar(player, "reset-warning", "world", name, "minutes", minutes);
    }

    void alerts(Player player, String value) {
        var key = new org.bukkit.NamespacedKey(plugin.owner(), "reset_alerts");
        if (value.equals("all")) player.getPersistentDataContainer().remove(key);
        else player.getPersistentDataContainer().set(key, org.bukkit.persistence.PersistentDataType.STRING, value);
    }

    private boolean subscribed(Player player, boolean success) {
        if (!player.hasPermission("vystormworlds.admin")) return false;
        String setting = player.getPersistentDataContainer().get(new org.bukkit.NamespacedKey(plugin.owner(), "reset_alerts"), org.bukkit.persistence.PersistentDataType.STRING);
        return !"off".equals(setting) && !(success && "failures".equals(setting));
    }

    private void reset(WorldSettings w) {
        Long seed = "random".equals(w.resetSeed) ? java.util.concurrent.ThreadLocalRandom.current().nextLong() : null;
        plugin.owner().getLogger().info("Scheduled reset of " + w.name + " starting.");
        boolean retainBackup = plugin.owner().getConfig().getBoolean("delete.backup", true);
        plugin.manager().regenerate(w.name, seed, true, problem -> {
            if (problem == null || "regenerated-restart".equals(problem)) {
                plugin.owner().getLogger().info("Scheduled reset of " + w.name + " finished.");
                for (Player player : Bukkit.getOnlinePlayers()) if (subscribed(player, problem == null) && (problem != null || plugin.owner().getConfig().getBoolean("reset.notify-success", true))) plugin.lang().send(player, problem == null ? "reset-done" : problem, "world", w.name);
                if (!retainBackup) return;
                int keep = Math.clamp(plugin.owner().getConfig().getInt("reset.keep-backups", 3), 0, 100);
                Path backups = plugin.owner().getDataFolder().toPath().resolve("backups");
                plugin.tasks().async(() -> {
                    try { prune(backups, w.name + "-scheduled-", keep); }
                    catch (IOException failure) { plugin.owner().getLogger().log(java.util.logging.Level.WARNING, "Scheduled backup cleanup failed for " + w.name, failure); }
                });
            } else {
                plugin.owner().getLogger().warning("Scheduled reset of " + w.name + " failed: " + problem);
                for (Player player : Bukkit.getOnlinePlayers()) if (subscribed(player, false)) plugin.lang().send(player, problem, "world", w.name);
            }
        });
    }

    /** What the backups folder holds for one world: copies left by regenerating and by deleting, and their size on disk. */
    record Backups(int regenerated, int deleted, long bytes) {
        int count() { return regenerated + deleted; }

        /** "512 KB", "3.4 MB", "14.2 GB". */
        String size() {
            if (bytes < 1024L * 1024) return Math.max(0, (bytes + 1023) / 1024) + " KB";
            if (bytes < 1024L * 1024 * 1024) return String.format(Locale.ROOT, "%.1f MB", bytes / (1024.0 * 1024));
            return String.format(Locale.ROOT, "%.1f GB", bytes / (1024.0 * 1024 * 1024));
        }
    }

    /** Counts a world's backup folders and adds up their size; reads the disk, so call it off the server thread. */
    static Backups backups(Path backups, String world) {
        if (!Files.isDirectory(backups)) return new Backups(0, 0, 0);
        int regenerated = 0, deleted = 0;
        long bytes = 0;
        List<Path> mine = new ArrayList<>();
        try (Stream<Path> list = Files.list(backups)) {
            list.filter(Files::isDirectory).forEach(mine::add);
        } catch (IOException failure) { return new Backups(0, 0, 0); }
        for (Path folder : mine) {
            String name = folder.getFileName().toString();
            if (name.startsWith(world + "-regenerated-") || name.startsWith(world + "-scheduled-")) regenerated++;
            else if (name.startsWith(world + "-deleted-")) deleted++;
            else continue;
            try (Stream<Path> files = Files.walk(folder)) {
                bytes += files.filter(Files::isRegularFile).mapToLong(file -> {
                    try { return Files.size(file); } catch (IOException gone) { return 0; }
                }).sum();
            } catch (IOException | java.io.UncheckedIOException unreadable) { /* count the folder, size unknown */ }
        }
        return new Backups(regenerated, deleted, bytes);
    }

    record Retention(long bytes, List<Path> selected) {}

    static Retention deletionPreview(Path backups, String name, int keep) throws IOException {
        if (!WorldSettings.validName(name) || keep < 0) throw new IllegalArgumentException("Invalid retention request");
        if (Files.notExists(backups)) return new Retention(0, List.of());
        long bytes = 0;
        try (Stream<Path> files = Files.walk(backups)) {
            for (var it = files.iterator(); it.hasNext();) {
                Path file = it.next();
                if (Files.isRegularFile(file, java.nio.file.LinkOption.NOFOLLOW_LINKS)) bytes += Files.size(file);
            }
        }
        try (Stream<Path> dirs = Files.list(backups)) {
            var pattern = java.util.regex.Pattern.compile(java.util.regex.Pattern.quote(name + "-deleted-") + "[0-9]{4}-[0-9]{2}-[0-9]{2}_[0-9]{6}-[0-9]{4}");
            return new Retention(bytes, dirs.filter(p -> Files.isDirectory(p, java.nio.file.LinkOption.NOFOLLOW_LINKS))
                    .filter(p -> pattern.matcher(p.getFileName().toString()).matches()).sorted(Comparator.reverseOrder()).skip(keep).toList());
        }
    }

    /** Deletes all but the newest {@code keep} "regenerated" backups of a world (folder names sort by time). */
    static int pruneBackups(Path backups, String world, int keep) throws IOException {
        return prune(backups, world + "-regenerated-", keep);
    }

    static int prune(Path backups, String prefix, int keep) throws IOException {
        if (!Files.isDirectory(backups)) return 0;
        List<Path> mine = new ArrayList<>();
        try (Stream<Path> list = Files.list(backups)) {
            list.filter(Files::isDirectory).filter(p -> p.getFileName().toString().matches(java.util.regex.Pattern.quote(prefix) + "[0-9]{4}-[0-9]{2}-[0-9]{2}_[0-9]{6}-[0-9]{4}")).forEach(mine::add);
        }
        mine.sort(Comparator.comparing((Path p) -> p.getFileName().toString()).reversed());
        int removed = 0;
        for (Path old : mine.subList(Math.min(keep, mine.size()), mine.size())) {
            WorldPaths.deleteTree(old);
            removed++;
        }
        return removed;
    }
}
