package at.esoren.vystormworlds;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * The run log of pregenerations (1.25.0): one line per job that ended (done or cancelled) in
 * {@code plugins/VystormWorlds/pregen/history.log}: when, world, area, result, chunks, new chunks, failed chunks,
 * worked time and speed. {@code /worlds pregen history} shows the last lines. Pure text logic plus file helpers.
 */
final class PregenHistory {
    static final String FILE = "history.log";
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneId.systemDefault());

    private PregenHistory() {}

    /** one line for a job that ended; {@code result} is "done" or "cancelled" */
    static String line(PregenJob job, String result, long endMillis) {
        PregenPlan p = job.plan;
        String area = p.shape().id() + " r" + (p.radius() * 16) + " at " + (p.centerX() * 16 + 8) + " " + (p.centerZ() * 16 + 8)
                + (p.area() == null ? "" : " " + p.area().spec());
        double seconds = job.activeMillis / 1000.0;
        return TIME.format(Instant.ofEpochMilli(endMillis)) + " | " + job.world + " | #" + job.id + " | " + area + " | " + result
                + " | " + job.done + "/" + job.total() + " chunks, " + job.made + " new, " + job.failed + " failed | "
                + PregenJob.duration(Math.round(seconds)) + " | " + String.format(Locale.ROOT, "%.1f", seconds <= 0 ? 0 : job.done / seconds) + " chunks/s";
    }

    static void append(Path folder, String line) throws IOException {
        Files.createDirectories(folder);
        Files.writeString(folder.resolve(FILE), line + System.lineSeparator(), StandardCharsets.UTF_8,
                StandardOpenOption.CREATE, StandardOpenOption.APPEND);
    }

    /** the last {@code n} lines (oldest first), empty when there is no log */
    static List<String> last(Path folder, int n) throws IOException {
        Path f = folder.resolve(FILE);
        if (!Files.isRegularFile(f)) return List.of();
        List<String> all = Files.readAllLines(f, StandardCharsets.UTF_8);
        List<String> out = new ArrayList<>();
        for (String s : all.subList(Math.max(0, all.size() - Math.max(1, n)), all.size())) if (!s.isBlank()) out.add(s);
        return out;
    }
}
