package at.esoren.vystormworlds;

import java.lang.reflect.Method;
import java.time.LocalTime;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.configuration.file.FileConfiguration;

/** Samples tick duration, heap and chunk counts for the governor. Server thread only. */
final class PregenLoad {
    private final FullMode plugin;
    private long lastLoadCheck, lastTickNanos;
    private double tickMsAverage;
    private int loadedChunks;

    PregenLoad(FullMode plugin) { this.plugin = plugin; }

    private static final Method CHUNK_COUNT = chunkCount();

    /** Paper's {@code World#getChunkCount()} (cheap); null on Spigot */
    private static Method chunkCount() {
        try { return World.class.getMethod("getChunkCount"); }
        catch (NoSuchMethodException absent) { return null; }
    }

    /** reads the governor settings; a broken hours text is logged and means "always" */
    static PregenGovernor.Settings settings(FileConfiguration c, java.util.logging.Logger log) {
        PregenGovernor.Window window;
        try { window = PregenGovernor.Window.parse(c.getString("pregen.governor.hours", "")); }
        catch (IllegalArgumentException bad) {
            if (log != null) log.warning("pregen.governor.hours is not understood (" + bad.getMessage() + "); jobs run at every hour.");
            window = PregenGovernor.Window.ALWAYS;
        }
        double target = Math.max(10, Math.min(50, c.getDouble("pregen.target-mspt", 40)));
        return new PregenGovernor.Settings(c.getInt("pregen.governor.max-players", -1), c.getBoolean("pregen.governor.only-when-empty", false),
                target, Math.max(target, Math.min(200, c.getDouble("pregen.governor.pause-mspt", 55))), Math.max(0, c.getDouble("pregen.governor.mspt-hysteresis", 10)),
                Math.max(0, Math.min(90, c.getDouble("pregen.governor.min-free-heap-percent", 10))), Math.max(0, c.getDouble("pregen.governor.heap-hysteresis", 10)),
                Math.max(0, c.getInt("pregen.governor.max-loaded-chunks", 30_000)), Math.max(1, Math.min(256, c.getInt("pregen.max-in-flight", 32))), window);
    }

    void tick() {
        long now = System.nanoTime();
        if (lastTickNanos != 0) tickMsAverage = tickMsAverage * 0.95 + (now - lastTickNanos) / 1_000_000.0 * 0.05;
        lastTickNanos = now;
    }

    /** what the server looks like now, for the governor */
    PregenGovernor.Load sample(int players) {
        Runtime rt = Runtime.getRuntime();
        long max = rt.maxMemory() == Long.MAX_VALUE ? rt.totalMemory() : rt.maxMemory();
        double free = 100.0 * (max - (rt.totalMemory() - rt.freeMemory())) / Math.max(1, max);
        long now = System.currentTimeMillis();
        if (now - lastLoadCheck >= 2000) {
            lastLoadCheck = now;
            int n = 0;
            for (World w : Bukkit.getWorlds()) {
                try { n += CHUNK_COUNT != null ? (int) CHUNK_COUNT.invoke(w) : plugin.folia() ? 0 : w.getLoadedChunks().length; }
                catch (ReflectiveOperationException | RuntimeException failure) {
                    try { n += plugin.folia() ? 0 : w.getLoadedChunks().length; } catch (RuntimeException unavailable) { /* not counted */ }
                }
            }
            loadedChunks = n;
        }
        return new PregenGovernor.Load(players, mspt(), free, loadedChunks, LocalTime.now().getHour());
    }

    /** The server's milliseconds per tick (Paper), else measured from the time between ticks. */
    double mspt() {
        try {
            double v = plugin.core().compat().platform().getAverageTickTime();
            if (v > 0 && v < 10_000) return v;
        } catch (RuntimeException | LinkageError ignored) { }
        return Math.max(0, tickMsAverage);
    }

    private FileConfiguration config() { return plugin.owner().getConfig(); }

    int consoleSeconds() { return Math.max(5, config().getInt("pregen.console-every-seconds", 30)); }

    /** milliseconds of chunk loading per tick on the server thread (Spigot) */
    int syncBudgetMs() { return Math.max(1, Math.min(25, config().getInt("pregen.sync-ms-per-tick", 8))); }

    int settleSeconds() { return Math.max(0, Math.min(30, config().getInt("pregen.settle-seconds", 0))); }
}
