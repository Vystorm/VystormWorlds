package at.esoren.vystormworlds;

import at.esoren.vystormworlds.zones.ZoneGenerator;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.logging.Level;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.HandlerList;
import org.bukkit.event.world.ChunkLoadEvent;

/**
 * {@code /worlds pregen} (1.25.0): Worlds' own pregenerator, so a server needs no Chunky. Jobs run one after another
 * (several per world and across worlds); each job is saved off the server thread and goes on after a restart.
 * <ul>
 *   <li>Paper (also 1.20.6): chunks load asynchronously, a bounded number at a time. Spigot: a few milliseconds of
 *   chunk loading per tick on the server thread; a chunk that took longer is paid back with quiet ticks.</li>
 *   <li>{@link PregenGovernor}: pauses for players online, a busy server, low memory or outside the allowed hours,
 *   with a hysteresis; joins and quits are checked at once. Memory brake: fewer chunks at once when the heap or the
 *   number of loaded chunks runs high. Speed cap in chunks per second.</li>
 *   <li>Shapes: square, circle, rectangle, polygon, and the edge bands of generator zones.</li>
 *   <li>A chunk at a zone edge whose land (or a neighbour's) is not worked out yet is put back and asked again later,
 *   so it is never made without its joined edge, and a slow generator (Vystorm Strata) gives its real land.</li>
 *   <li>Progress: boss bar, status, placeholders; a run log ({@code history.log}); console commands when a job ends.</li>
 * </ul>
 * Server thread only except for concurrent chunk notifications and scheduled callbacks.
 */
final class WorldPregen {
    private static final long RATE_WINDOW_MS = 60_000;

    private final FullMode plugin;
    /** every job in the order it runs */
    private final List<PregenJob> jobs = new ArrayList<>();
    private final boolean async = asyncChunks();
    private int inFlight, nextId = 1;
    private long lastConsole, lastSave, lastBar, lastTickMillis;
    private final PregenLoad load;
    private boolean started;
    /** the job that ran last (for the status line) */
    private PregenJob current;
    private PregenGovernor governor;
    private PregenGovernor.SpeedCap cap;
    private PregenGovernor.Decision decision = new PregenGovernor.Decision(PregenGovernor.State.RUN, "", 1);
    /** Spigot: quiet ticks still to wait after a chunk that took longer than the budget */
    private int syncCooldown, slowTicks;
    /** chunks being loaded by the job (world name + key) and those of them the server made new (written by region threads on Folia) */
    private final Set<String> pending = java.util.concurrent.ConcurrentHashMap.newKeySet(), madeNew = java.util.concurrent.ConcurrentHashMap.newKeySet();
    /** chunks that failed once (tried again once, then counted as failed) */
    private final Set<String> retried = new HashSet<>();
    private final PregenListener listener;
    private final PregenStore store;
    private final PregenProgress progress;
    private final PregenCommand commands;
    private final PregenMenu menu;

    WorldPregen(FullMode plugin) {
        this.plugin = plugin;
        load = new PregenLoad(plugin);
        listener = new PregenListener(plugin, this);
        store = new PregenStore(plugin);
        progress = new PregenProgress(plugin);
        commands = new PregenCommand(plugin, this);
        menu = new PregenMenu(plugin, this);
    }

    void command(CommandSender sender, String label, String[] args) { commands.command(sender, label, args); }

    void menu(Player player, String name) { menu.menu(player, name); }

    PregenStore store() { return store; }
    PregenProgress progress() { return progress; }
    List<PregenJob> jobs() { return java.util.Collections.unmodifiableList(jobs); }
    PregenJob current() { return current; }
    PregenGovernor.Decision decision() { return decision; }
    PregenGovernor.SpeedCap cap() { return cap; }

    void enqueue(PregenJob job) {
        job.id = nextId++;
        jobs.add(job);
        store.save(job, false);
    }

    /** Paper's asynchronous chunk loading (Paper 1.20.6 and newer); Spigot has none. */
    static boolean asyncChunks() {
        try { World.class.getMethod("getChunkAtAsync", int.class, int.class, boolean.class); return true; }
        catch (NoSuchMethodException absent) { return false; }
    }

    static String key(String world) { return world.toLowerCase(Locale.ROOT); }

    /** Whether a job for this world is queued or running (1.26.0: such worlds are not unloaded for being idle). */
    boolean busyWith(String world) {
        for (PregenJob job : jobs) if (job.world.equalsIgnoreCase(world) && !job.finished()) return true;
        return false;
    }

    private static String chunkKey(String world, int x, int z) { return key(world) + ' ' + x + ' ' + z; }

    // ------------------------------------------------------------------ settings

    private FileConfiguration config() { return plugin.owner().getConfig(); }

    /** reads the settings again (start and {@code /worlds reload}) */
    void reload() {
        governor = new PregenGovernor(PregenLoad.settings(config(), plugin.owner().getLogger()));
        cap = new PregenGovernor.SpeedCap(Math.max(0, config().getDouble("pregen.max-chunks-per-second", 0)));
    }

    // ------------------------------------------------------------------ life

    void start() {
        if (started) return;
        started = true;
        reload();
        List<PregenJob> found = store.load();
        for (PregenJob job : found) nextId = Math.max(nextId, job.id + 1);
        for (PregenJob job : found) {
            if (job.id <= 0) { job.id = nextId++; store.save(job, false); }
            jobs.add(job);
        }
        if (!jobs.isEmpty()) plugin.owner().getLogger().info("Pregeneration: " + jobs.size() + " job(s) go on where they stopped: " + String.join(", ", jobs.stream().map(j -> j.world + " #" + j.id).toList()));
        Bukkit.getPluginManager().registerEvents(listener, plugin.owner());
        plugin.tasks().timer(1L, 1L, this::tick);
    }

    void stop() {
        for (PregenJob job : jobs) store.save(job, true);
        HandlerList.unregisterAll(listener);
        progress.clear();
    }

    void recordChunk(ChunkLoadEvent event) {
        if (pending.isEmpty()) return;
        String k = chunkKey(event.getWorld().getName(), event.getChunk().getX(), event.getChunk().getZ());
        if (pending.contains(k)) madeNew.add(k);
    }

    static void bind(PregenArea.Zones zones, World world) {
        if (world.getGenerator() instanceof ZoneGenerator gen) zones.bind((x, z, band) -> gen.nearEdge(world, x, z, band));
    }

    /** "running", "paused: 3 players online" ... in the language of {@code sender} */
    String stateText(CommandSender sender) {
        if (!decision.pause()) return plugin.lang().plain(sender, "pregen-state-running");
        return plugin.lang().plain(sender, "pregen-state-paused") + ": " + plugin.lang().plain(sender, "pregen-why-" + decision.reason());
    }

    static String fmt(double v) { return String.format(Locale.ROOT, "%.1f", v); }

    /** The first job of a world, or null (menu). */
    PregenJob job(String world) {
        for (PregenJob j : jobs) if (key(j.world).equals(key(world))) return j;
        return null;
    }

    // ------------------------------------------------------------------ work

    java.util.Optional<PregenJob> runnable() {
        for (PregenJob j : jobs) if (!j.paused && Bukkit.getWorld(j.world) != null) return java.util.Optional.of(j);
        return java.util.Optional.empty();
    }

    /** asks the governor; logs when the job pauses or goes on */
    void govern(int players) {
        if (governor == null || jobs.isEmpty()) return;
        PregenGovernor.Decision was = decision;
        decision = governor.decide(load.sample(players));
        if (was.pause() != decision.pause() || (decision.pause() && !was.reason().equals(decision.reason()))) {
            plugin.owner().getLogger().info(decision.pause()
                    ? "Pregeneration pauses: " + plugin.lang().plain(Bukkit.getConsoleSender(), "pregen-why-" + decision.reason())
                    : "Pregeneration goes on.");
            lastBar = 0;
        }
    }

    private void tick() {
        load.tick();
        long ms = System.currentTimeMillis();
        PregenJob job = runnable().orElse(null);
        if (job == null) {
            current = null;
            if (progress.visible() && ms - lastBar >= 1000) { lastBar = ms; progress.clear(); }
            return;
        }
        World world = Bukkit.getWorld(job.world);
        if (job.plan.area() instanceof PregenArea.Zones zones && !zones.bound()) { bind(zones, world); job.plan.recount(); }
        if (current != job) { current = job; job.clearSamples(); lastTickMillis = ms; }
        if (job.finished() && inFlight == 0) { finish(job); return; }
        govern(Bukkit.getOnlinePlayers().size());
        if (!decision.pause()) {
            job.activeMillis += Math.min(1000, Math.max(0, ms - lastTickMillis));
            if (async) {
                int limit = decision.inFlight(), hand = 0;
                while (inFlight < limit && hand++ < limit) if (!handOut(job, world)) break;
            } else if (syncCooldown > 0) {
                syncCooldown--;
            } else if (decision.state() == PregenGovernor.State.RUN || ++slowTicks % 4 == 0) {
                // a busy server (SLOW) gets chunks only every 4th tick
                long budget = load.syncBudgetMs() * 1_000_000L, start = System.nanoTime(), until = start + budget;
                while (System.nanoTime() < until) {
                    long t0 = System.nanoTime();
                    if (!handOut(job, world)) break;
                    long took = System.nanoTime() - t0;
                    // one chunk took longer than the whole budget: while the server's average comes near the target,
                    // quiet ticks pay it back (fully above the target, a quarter above half of it), so the average stays low
                    if (took > budget) {
                        double mspt = load.mspt(), target = governor.settings().targetMspt();
                        long ticks = mspt > target ? took / budget : mspt > target / 2 ? took / budget / 4 : 0;
                        syncCooldown = (int) Math.min(40, ticks);
                        break;
                    }
                }
            }
        }
        lastTickMillis = ms;
        job.sample(ms, RATE_WINDOW_MS);
        if (ms - lastBar >= 1000) { lastBar = ms; progress.show(job, decision); }
        if (ms - lastConsole >= load.consoleSeconds() * 1000L) {
            lastConsole = ms;
            plugin.owner().getLogger().info("Pregeneration " + job.world + " #" + job.id + ": " + job.done + "/" + job.total() + " chunks (" + fmt(job.percent())
                    + " %), " + fmt(job.rate()) + " chunks/s, " + PregenJob.duration(job.etaSeconds()) + " left, MSPT " + fmt(load.mspt())
                    + (decision.pause() ? ", paused: " + plugin.lang().plain(Bukkit.getConsoleSender(), "pregen-why-" + decision.reason()) : "")
                    + (job.later.isEmpty() ? "" : ", " + job.later.size() + " at zone edges wait for their land"));
        }
        if (ms - lastSave >= 15_000) { lastSave = ms; store.save(job, false); }
    }

    /** the server makes the first steps of the neighbours too (up to 2 chunks away): their edge land must be ready as well */
    static final int NEIGHBOURS = 2;

    private static boolean readyNear(ZoneGenerator zones, World world, int x, int z) { return near(zones, world, x, z, true); }

    private static boolean near(ZoneGenerator zones, World world, int x, int z, boolean prepare) {
        boolean ready = true;
        for (int dx = -NEIGHBOURS; dx <= NEIGHBOURS; dx++)
            for (int dz = -NEIGHBOURS; dz <= NEIGHBOURS; dz++)
                if (!zones.ready(world, x + dx, z + dz)) {
                    if (!prepare) return false;
                    zones.prepare(world, x + dx, z + dz, 3);
                    ready = false;
                }
        return ready;
    }

    /** Starts the next chunk; false when there is nothing to start right now (or the speed cap says wait). */
    private boolean handOut(PregenJob job, World world) {
        if (!cap.ready(System.nanoTime())) return false;
        int[] c = nextChunk(job, world);
        if (c == null) return false;
        int x = c[0], z = c[1];
        // Folia (1.26.0): asking for a chunk of another region from here is not allowed; a chunk that exists loads fast anyway
        if (!plugin.folia() && world.isChunkLoaded(x, z) && world.isChunkGenerated(x, z)) { job.done++; return true; }
        if (world.getGenerator() instanceof ZoneGenerator zones && zones.hasSlowTerrain() && !readyNear(zones, world, x, z)) {
            job.later.addLast(c);
            return true;
        }
        cap.take(System.nanoTime());
        String k = chunkKey(world.getName(), x, z);
        pending.add(k);
        if (async) {
            inFlight++;
            CompletableFuture<Chunk> f;
            try { f = plugin.core().compat().platform().getChunkAtAsync(world, x, z); }
            catch (RuntimeException | LinkageError failure) { inFlight--; pending.remove(k); job.later.addLast(c); return false; }
            // the job's own state lives on the global thread; the chunk is let go on its region's thread (1.26.0)
            f.whenComplete((chunk, failure) -> plugin.sched().global(() -> {
                inFlight--;
                pending.remove(k);
                if (failure != null || chunk == null) { failed(job, world, c, k, failure); return; }
                done(job, world, x, z, k);
            }));
        } else {
            try { world.getChunkAt(x, z); }
            catch (RuntimeException failure) {
                pending.remove(k);
                failed(job, world, c, k, failure);
                return true;
            }
            pending.remove(k);
            done(job, world, x, z, k);
        }
        return true;
    }

    private void done(PregenJob job, World world, int x, int z, String k) {
        job.done++;
        if (madeNew.remove(k)) job.made++;
        retried.remove(k);
        int settle = load.settleSeconds();
        if (plugin.folia()) {
            Runnable release = () -> plugin.sched().region(world, x, z, () -> { if (!hasPlayerNear(world, x, z)) world.unloadChunkRequest(x, z); });
            if (settle <= 0) release.run(); else plugin.tasks().later(settle * 20L, release);
            return;
        }
        if (settle <= 0) { if (!hasPlayerNear(world, x, z)) world.unloadChunkRequest(x, z); }
        else plugin.tasks().later(settle * 20L, () -> { if (!hasPlayerNear(world, x, z)) world.unloadChunkRequest(x, z); });
    }

    /** a chunk that failed is tried once more, then counted as failed and skipped */
    private void failed(PregenJob job, World world, int[] c, String k, Throwable failure) {
        madeNew.remove(k);
        if (retried.add(k)) { job.later.addLast(c); return; }
        retried.remove(k);
        job.failed++;
        job.done++;
        plugin.owner().getLogger().log(Level.WARNING, "Pregeneration " + world.getName() + ": chunk " + c[0] + " " + c[1] + " failed twice and is skipped", failure);
    }

    /** The next chunk of the plan, or a chunk put back whose land is ready now; null when there is none right now. */
    private int[] nextChunk(PregenJob job, World world) {
        ZoneGenerator zones = world.getGenerator() instanceof ZoneGenerator z ? z : null;
        // chunks put back by the speed cap or a failed load come first when they are ready
        if (!job.later.isEmpty()) {
            int[] c = job.later.peekFirst();
            if (zones == null || !zones.hasSlowTerrain() || near(zones, world, c[0], c[1], false)) return job.later.pollFirst();
        }
        while (!job.handedOut()) {
            long i = job.next++;
            if (job.plan.contains(i)) return job.plan.at(i);
        }
        // only the chunks put back are left: one round over them at most
        for (int n = job.later.size(); n > 0; n--) {
            int[] c = job.later.pollFirst();
            if (zones == null || !zones.hasSlowTerrain() || near(zones, world, c[0], c[1], false)) return c;
            job.later.addLast(c);
        }
        return null;
    }

    private static boolean hasPlayerNear(World world, int x, int z) {
        int reach = Bukkit.getViewDistance() + 2;
        for (Player p : world.getPlayers()) {
            Location l = p.getLocation();
            if (Math.abs((l.getBlockX() >> 4) - x) <= reach && Math.abs((l.getBlockZ() >> 4) - z) <= reach) return true;
        }
        return false;
    }

    /** removes a job (done or cancelled): history line, file deleted */
    void end(PregenJob job, String result) {
        jobs.remove(job);
        if (current == job) current = null;
        store.archive(job, result);
    }

    private void finish(PregenJob job) {
        end(job, "done");
        plugin.owner().getLogger().info("Pregeneration " + job.world + " #" + job.id + " is done: " + job.done + " chunks, " + job.made + " of them new"
                + (job.failed > 0 ? ", " + job.failed + " failed" : "") + ".");
        Player starter = progress.starter(job);
        if (starter != null && config().getBoolean("pregen.on-done.message", true)) {
            send(starter, "pregen-done", "world", job.world, "chunks", job.done, "made", job.made);
            plugin.core().compat().platform().sendActionBar(starter, plugin.lang().component(starter, "pregen-done-bar", "world", job.world));
        }
        // configured console commands (no outside services): {world} {id} {chunks} {new} {failed} {seconds}
        for (String cmd : config().getStringList("pregen.on-done.commands")) {
            if (cmd == null || cmd.isBlank()) continue;
            String line = cmd.strip().replaceFirst("^/", "").replace("{world}", job.world).replace("{id}", Integer.toString(job.id))
                    .replace("{chunks}", Long.toString(job.done)).replace("{new}", Long.toString(job.made)).replace("{failed}", Long.toString(job.failed))
                    .replace("{seconds}", Long.toString(job.activeMillis / 1000));
            try { plugin.sched().console(line); }
            catch (RuntimeException failure) { plugin.owner().getLogger().warning("pregen.on-done.commands: '" + line + "' failed: " + failure.getMessage()); }
        }
        PregenJob next = runnable().orElse(null);
        if (next != null) plugin.owner().getLogger().info("Pregeneration " + next.world + " #" + next.id + " starts now.");
    }

    private void send(CommandSender s, String key, Object... args) { plugin.lang().send(s, key, args); }

    // ------------------------------------------------------------------ placeholders

    /** values for the {@code worlds:pregen_*} placeholders: state, world, percent, done, total, rate, eta, jobs */
    Map<String, Object> placeholderValues() {
        Map<String, Object> m = new HashMap<>();
        PregenJob job = current != null ? current : jobs.isEmpty() ? null : jobs.getFirst();
        m.put("pregen_jobs", jobs.size());
        m.put("pregen_state", job == null ? "idle" : job.paused ? "paused" : decision.pause() ? "paused:" + decision.reason() : "running");
        m.put("pregen_world", job == null ? "" : job.world);
        m.put("pregen_percent", job == null ? "" : fmt(job.percent()));
        m.put("pregen_done", job == null ? "" : job.done);
        m.put("pregen_total", job == null ? "" : job.total());
        m.put("pregen_rate", job == null ? "" : fmt(job.rate()));
        m.put("pregen_eta", job == null ? "" : PregenJob.duration(job.etaSeconds()));
        return m;
    }
}
