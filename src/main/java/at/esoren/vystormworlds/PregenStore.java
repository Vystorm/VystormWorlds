package at.esoren.vystormworlds;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** Loads jobs, saves progress and archives results. Server thread only, with asynchronous writes during play. */
final class PregenStore {
    private final FullMode plugin;

    PregenStore(FullMode plugin) { this.plugin = plugin; }

    private Path folder() { return plugin.owner().getDataFolder().toPath().resolve("pregen"); }

    private Path file(PregenJob job) { return folder().resolve("job-" + job.id + "-" + safe(job.world) + ".yml"); }

    private static String safe(String world) { return world.replaceAll("[^A-Za-z0-9_.-]", "_"); }

    List<PregenJob> load() {
        List<PregenJob> found = new ArrayList<>();
        try {
            if (Files.isDirectory(folder())) try (var files = Files.list(folder())) {
                for (Path f : files.filter(p -> p.toString().endsWith(".yml")).sorted().toList()) {
                    try {
                        PregenJob job = PregenJob.parse(Files.readString(f, StandardCharsets.UTF_8));
                        if (job.finished()) continue;
                        found.add(job);
                        if (job.id <= 0 || !f.getFileName().toString().startsWith("job-")) {
                            // a file of the first 1.25.0 builds (one job per world, named after the world)
                            job.id = 0;
                            Files.deleteIfExists(f);
                        }
                    } catch (IOException | IllegalArgumentException broken) {
                        plugin.owner().getLogger().warning("Pregeneration file " + f.getFileName() + " cannot be read (" + broken.getMessage() + "); it is left as it is.");
                    }
                }
            }
        } catch (IOException listing) {
            plugin.owner().getLogger().warning("Pregeneration jobs cannot be read: " + listing.getMessage());
        }
        found.sort(java.util.Comparator.comparingInt(j -> j.id <= 0 ? Integer.MAX_VALUE : j.id));
        return found;
    }

    List<String> history(int n) throws IOException {
        return PregenHistory.last(folder(), Math.max(1, Math.min(50, n)));
    }

    void archive(PregenJob job, String result) {
        if (plugin.owner().getConfig().getBoolean("pregen.history", true)) {
            String line = PregenHistory.line(job, result, System.currentTimeMillis());
            Path dir = folder();
            plugin.tasks().async(() -> {
                try { PregenHistory.append(dir, line); }
                catch (IOException failure) { plugin.owner().getLogger().warning("Pregeneration history cannot be written: " + failure.getMessage()); }
            });
        }
        Path f = file(job);
        plugin.tasks().async(() -> { try { Files.deleteIfExists(f); } catch (IOException ignored) { } });
    }

    /** Writes the job off the server thread ({@code now}: right here, when the plugin stops). */
    void save(PregenJob job, boolean now) {
        byte[] bytes = job.toYaml().getBytes(StandardCharsets.UTF_8);
        Path f = file(job);
        Runnable write = () -> {
            try {
                Files.createDirectories(f.getParent());
                plugin.core().data().files().write(f, bytes);
            } catch (IOException | RuntimeException failure) {
                plugin.owner().getLogger().warning("Pregeneration " + job.world + ": progress cannot be saved: " + failure.getMessage());
            }
        };
        if (now) write.run(); else plugin.tasks().async(write);
    }
}
