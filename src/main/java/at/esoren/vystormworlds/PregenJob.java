package at.esoren.vystormworlds;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The state of one pregeneration (1.25.0): plan, the next index, chunks done, chunks put back because their land was
 * not ready yet, and the speed. Saved as a small YAML file and read back after a restart. Pure logic, no server.
 */
final class PregenJob {
    /** number in the line of jobs (several jobs per world are allowed); 0 = not given yet */
    int id;
    final String world;
    final PregenPlan plan;
    /** chunks that failed to load (counted, not retried more than once) */
    long failed;
    /** when the job was started (epoch millis) and how long it has worked (millis, pauses not counted) */
    long startedAt = System.currentTimeMillis();
    long activeMillis;
    /** next index of {@link PregenPlan#at} to hand out */
    long next;
    /** chunks of the shape that are finished (made now, or there already) */
    long done;
    /** chunks made by this job (not counting those that existed) */
    long made;
    boolean paused;
    /** who started it (player uuid or "console"), for the progress bar */
    String starter = "console";
    /** chunks whose land was not ready yet ({@code {x, z}}): asked again later */
    final Deque<int[]> later = new ArrayDeque<>();

    /** speed: samples of (millis, done) for the chunks/s over the last minute */
    private final Deque<long[]> samples = new ArrayDeque<>();

    PregenJob(String world, PregenPlan plan) {
        this.world = world;
        this.plan = plan;
    }

    long total() { return plan.chunks(); }

    boolean handedOut() { return next >= plan.indices(); }

    boolean finished() { return handedOut() && later.isEmpty() && done >= total(); }

    double percent() { return total() == 0 ? 100 : Math.min(100, 100.0 * done / total()); }

    /** Notes the progress at a moment (millis); keeps the last {@code window} millis. */
    void sample(long now, long window) {
        samples.addLast(new long[] {now, done});
        while (samples.size() > 2 && now - samples.peekFirst()[0] > window) samples.pollFirst();
    }

    /** Chunks per second over the sampled window, 0 when unknown. */
    double rate() {
        if (samples.size() < 2) return 0;
        long[] a = samples.peekFirst(), b = samples.peekLast();
        long ms = b[0] - a[0];
        return ms <= 0 ? 0 : (b[1] - a[1]) * 1000.0 / ms;
    }

    /** Chunks per second over the whole job (worked time only), 0 when unknown. */
    double overallRate() { return activeMillis <= 0 ? 0 : done * 1000.0 / activeMillis; }

    /**
     * Seconds still needed, -1 when unknown. Adaptive: mostly the speed of the last minute, partly the speed of the
     * whole job, so one slow or fast minute (Strata tiles, a busy server) does not throw the estimate around.
     */
    long etaSeconds() { return eta(total() - done, rate(), overallRate()); }

    static long eta(long left, double recent, double overall) {
        if (left <= 0) return 0;
        double rate = recent > 0 && overall > 0 ? 0.7 * recent + 0.3 * overall : Math.max(recent, overall);
        if (rate <= 0) return -1;
        return (long) Math.ceil(left / rate);
    }

    void clearSamples() { samples.clear(); }

    /** {@code 1:02:03} or {@code 4:05}; "?" when unknown. */
    static String duration(long seconds) {
        if (seconds < 0) return "?";
        long h = seconds / 3600, m = seconds / 60 % 60, s = seconds % 60;
        return h > 0 ? String.format("%d:%02d:%02d", h, m, s) : String.format("%d:%02d", m, s);
    }

    // ------------------------------------------------------------------ file

    /** The job as YAML text (written off the server thread). */
    String toYaml() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", id);
        m.put("world", world);
        m.put("center-x", plan.centerX());
        m.put("center-z", plan.centerZ());
        m.put("radius", plan.radius());
        m.put("shape", plan.shape().id());
        m.put("area", plan.area() == null ? "none" : plan.area().spec());
        m.put("next", next);
        m.put("done", done);
        m.put("made", made);
        m.put("paused", paused);
        m.put("starter", starter);
        m.put("failed", failed);
        m.put("started-at", startedAt);
        m.put("active-millis", activeMillis);
        StringBuilder out = new StringBuilder("# Vystorm Worlds pregeneration; radius in chunks. Delete the file to forget the job.\n");
        for (var e : m.entrySet()) {
            Object v = e.getValue();
            out.append(e.getKey()).append(": ").append(v instanceof String s ? quote(s) : v).append('\n');
        }
        out.append("later: [");
        boolean first = true;
        for (int[] c : later) { out.append(first ? "" : ", ").append('"').append(c[0]).append(' ').append(c[1]).append('"'); first = false; }
        return out.append("]\n").toString();
    }

    private static String quote(String s) { return "'" + s.replace("'", "''") + "'"; }

    private static String unquote(String s) {
        s = s.trim();
        if (s.length() >= 2 && s.startsWith("'") && s.endsWith("'")) return s.substring(1, s.length() - 1).replace("''", "'");
        if (s.length() >= 2 && s.startsWith("\"") && s.endsWith("\"")) return s.substring(1, s.length() - 1);
        return s;
    }

    /** Reads {@link #toYaml}; throws {@link IllegalArgumentException} on a broken file. */
    static PregenJob parse(String text) {
        Map<String, String> m = new LinkedHashMap<>();
        for (String line : text.split("\\R")) {
            String t = line.strip();
            if (t.isEmpty() || t.startsWith("#")) continue;
            int colon = t.indexOf(':');
            if (colon < 0) throw new IllegalArgumentException("bad line: " + t);
            m.put(t.substring(0, colon).strip(), t.substring(colon + 1).strip());
        }
        try {
            String world = unquote(require(m, "world"));
            PregenPlan plan = new PregenPlan(Integer.parseInt(require(m, "center-x")), Integer.parseInt(require(m, "center-z")),
                    Integer.parseInt(require(m, "radius")), PregenPlan.Shape.parse(unquote(m.getOrDefault("shape", "square"))),
                    PregenArea.parse(unquote(m.getOrDefault("area", "none"))));
            PregenJob job = new PregenJob(world, plan);
            job.id = Integer.parseInt(m.getOrDefault("id", "0"));
            job.failed = Math.max(0, Long.parseLong(m.getOrDefault("failed", "0")));
            job.startedAt = Long.parseLong(m.getOrDefault("started-at", Long.toString(System.currentTimeMillis())));
            job.activeMillis = Math.max(0, Long.parseLong(m.getOrDefault("active-millis", "0")));
            job.next = Math.max(0, Math.min(plan.indices(), Long.parseLong(m.getOrDefault("next", "0"))));
            job.done = Math.max(0, Long.parseLong(m.getOrDefault("done", "0")));
            job.made = Math.max(0, Long.parseLong(m.getOrDefault("made", "0")));
            job.paused = Boolean.parseBoolean(m.getOrDefault("paused", "false"));
            job.starter = unquote(m.getOrDefault("starter", "console"));
            String later = m.getOrDefault("later", "[]").strip();
            if (later.startsWith("[") && later.endsWith("]")) {
                for (String part : splitList(later.substring(1, later.length() - 1))) {
                    String[] xz = unquote(part).trim().split("\\s+");
                    if (xz.length == 2) job.later.addLast(new int[] {Integer.parseInt(xz[0]), Integer.parseInt(xz[1])});
                }
            }
            return job;
        } catch (NumberFormatException bad) {
            throw new IllegalArgumentException("bad number: " + bad.getMessage(), bad);
        }
    }

    private static String require(Map<String, String> m, String key) {
        String v = m.get(key);
        if (v == null) throw new IllegalArgumentException("missing " + key);
        return v;
    }

    private static List<String> splitList(String inner) {
        List<String> out = new ArrayList<>();
        for (String p : inner.split(",")) if (!p.isBlank()) out.add(p.strip());
        return out;
    }
}
