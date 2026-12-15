package at.esoren.vystormworlds;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Decides whether a pregeneration may work right now and how much (1.25.0). Pure logic, no server: it gets what the
 * server looks like ({@link Load}) and answers with a {@link Decision}. Pausing has a hysteresis: a job that paused
 * because the server was busy or low on memory goes on only when the value is clearly back (so it does not flicker).
 * <ul>
 *   <li>players: pause above {@code maxPlayers} online (-1 = no limit), or only while nobody is online</li>
 *   <li>busy server: pause above {@code pauseMspt}, go on below {@code pauseMspt - mspt hysteresis}; slow down above {@code targetMspt}</li>
 *   <li>memory brake: pause when free heap is below {@code minFreeHeapPercent}; fewer chunks at once while memory or
 *   loaded chunks run high</li>
 *   <li>time windows: only in the given hours of the day ("22-6,12-13"; empty = always)</li>
 * </ul>
 */
final class PregenGovernor {
    /** the settings ({@code pregen.governor.*} and friends) */
    record Settings(int maxPlayers, boolean onlyWhenEmpty, double targetMspt, double pauseMspt, double msptHysteresis,
                    double minFreeHeapPercent, double heapHysteresis, int maxLoadedChunks, int maxInFlight, Window window) {
        static Settings defaults() { return new Settings(-1, false, 40, 55, 10, 10, 10, 30_000, 32, Window.ALWAYS); }
    }

    /** what the server looks like now */
    record Load(int playersOnline, double mspt, double freeHeapPercent, int loadedChunks, int hourOfDay) {}

    enum State { RUN, SLOW, PAUSE }

    /** {@code reason}: a language key suffix ("players", "empty", "busy", "memory", "chunks", "hours") or "" */
    record Decision(State state, String reason, int inFlight) {
        boolean pause() { return state == State.PAUSE; }
    }

    private final Settings s;
    private boolean pausedBusy, pausedMemory;

    PregenGovernor(Settings settings) { this.s = settings; }

    Settings settings() { return s; }

    Decision decide(Load load) {
        if (s.onlyWhenEmpty() && load.playersOnline() > 0) return new Decision(State.PAUSE, "empty", 0);
        if (s.maxPlayers() >= 0 && load.playersOnline() > s.maxPlayers()) return new Decision(State.PAUSE, "players", 0);
        if (!s.window().allows(load.hourOfDay())) return new Decision(State.PAUSE, "hours", 0);
        // hysteresis: once paused, the value must be clearly back before it goes on
        pausedMemory = pausedMemory ? load.freeHeapPercent() < s.minFreeHeapPercent() + s.heapHysteresis()
                : load.freeHeapPercent() < s.minFreeHeapPercent();
        if (pausedMemory) return new Decision(State.PAUSE, "memory", 0);
        pausedBusy = pausedBusy ? load.mspt() > s.pauseMspt() - s.msptHysteresis() : load.mspt() > s.pauseMspt();
        if (pausedBusy) return new Decision(State.PAUSE, "busy", 0);
        int limit = Math.max(1, s.maxInFlight());
        String reason = "";
        State state = State.RUN;
        if (load.mspt() > s.targetMspt()) { limit = Math.max(1, limit / 8); state = State.SLOW; reason = "busy"; }
        // memory brake: fewer chunks at once while the heap fills up or many chunks are loaded
        double used = 100 - load.freeHeapPercent();
        if (used > 85) { limit = Math.max(1, limit / 4); state = State.SLOW; reason = "memory"; }
        else if (used > 70) { limit = Math.max(1, limit / 2); if (state == State.RUN) { state = State.SLOW; reason = "memory"; } }
        if (s.maxLoadedChunks() > 0 && load.loadedChunks() > s.maxLoadedChunks()) {
            limit = 1; state = State.SLOW; reason = "chunks";
        } else if (s.maxLoadedChunks() > 0 && load.loadedChunks() > s.maxLoadedChunks() * 3 / 4) {
            limit = Math.max(1, limit / 2); if (state == State.RUN) { state = State.SLOW; reason = "chunks"; }
        }
        return new Decision(state, reason, limit);
    }

    /** Hours of the day in which a job may run, e.g. "22-6" (over midnight) or "1-5,13-14"; empty = always. */
    record Window(boolean[] hours, String text) {
        static final Window ALWAYS = new Window(null, "");

        boolean allows(int hour) { return hours == null || hours[Math.floorMod(hour, 24)]; }

        /** throws {@link IllegalArgumentException} on a broken text */
        static Window parse(String text) {
            if (text == null || text.isBlank() || text.strip().equalsIgnoreCase("always")) return ALWAYS;
            boolean[] h = new boolean[24];
            List<String> parts = new ArrayList<>();
            for (String part : text.split(",")) {
                String p = part.strip().toLowerCase(Locale.ROOT);
                if (p.isEmpty()) continue;
                String[] ab = p.split("-");
                try {
                    int from = Integer.parseInt(ab[0].strip()), to = ab.length > 1 ? Integer.parseInt(ab[1].strip()) : (from + 1) % 24;
                    if (ab.length > 2 || from < 0 || from > 24 || to < 0 || to > 24) throw new IllegalArgumentException("hours are 0-24: " + p);
                    from %= 24; to %= 24;
                    // from inclusive, to exclusive; from == to = the whole day
                    int n = from == to ? 24 : Math.floorMod(to - from, 24);
                    for (int i = 0; i < n; i++) h[(from + i) % 24] = true;
                    parts.add(from + "-" + to);
                } catch (NumberFormatException bad) {
                    throw new IllegalArgumentException("not an hour range: " + p, bad);
                }
            }
            return parts.isEmpty() ? ALWAYS : new Window(h, String.join(",", parts));
        }
    }

    /**
     * Speed cap for new chunks: at most {@code perSecond} chunks handed out per second, smoothed over one second
     * (token bucket); 0 = no cap. Pure; the time comes from outside.
     */
    static final class SpeedCap {
        private double perSecond;
        private double tokens;
        private long last = Long.MIN_VALUE;

        SpeedCap(double perSecond) { this.perSecond = Math.max(0, perSecond); }

        double perSecond() { return perSecond; }

        void set(double perSecond) { this.perSecond = Math.max(0, perSecond); }

        /** whether the cap allows one more chunk now, without taking it (nanos = a monotonic clock) */
        boolean ready(long nanos) {
            if (perSecond <= 0) return true;
            if (last == Long.MIN_VALUE) { last = nanos; tokens = Math.min(1, perSecond); }
            tokens = Math.min(Math.max(1, perSecond), tokens + (nanos - last) / 1e9 * perSecond);
            last = nanos;
            return tokens >= 1;
        }

        /** takes one chunk if the cap allows it now */
        boolean take(long nanos) {
            if (!ready(nanos)) return false;
            if (perSecond > 0) tokens -= 1;
            return true;
        }
    }
}
