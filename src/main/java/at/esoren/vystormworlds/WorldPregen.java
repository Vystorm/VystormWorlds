package at.esoren.vystormworlds;

import at.esoren.vystormworlds.zones.ZoneGenerator;
import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.logging.Level;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.boss.BarColor;
import org.bukkit.boss.BarStyle;
import org.bukkit.boss.BossBar;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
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
 */
final class WorldPregen implements Listener {
    /** above this many chunks the command asks for {@code confirm} */
    static final long CONFIRM_ABOVE = 40_000;
    private static final long RATE_WINDOW_MS = 60_000;

    private final FullMode plugin;
    /** every job in the order it runs */
    private final List<PregenJob> jobs = new ArrayList<>();
    private final boolean async = asyncChunks();
    private int inFlight, nextId = 1;
    private long lastConsole, lastSave, lastBar, lastTickNanos, lastLoadCheck, lastTickMillis;
    private double tickMsAverage;
    private boolean started;
    /** the job that ran last (for the status line) */
    private PregenJob current;
    private PregenGovernor governor;
    private PregenGovernor.SpeedCap cap;
    private PregenGovernor.Decision decision = new PregenGovernor.Decision(PregenGovernor.State.RUN, "", 1);
    private int loadedChunks;
    /** Spigot: quiet ticks still to wait after a chunk that took longer than the budget */
    private int syncCooldown, slowTicks;
    /** chunks being loaded by the job (world name + key) and those of them the server made new (written by region threads on Folia) */
    private final Set<String> pending = java.util.concurrent.ConcurrentHashMap.newKeySet(), madeNew = java.util.concurrent.ConcurrentHashMap.newKeySet();
    /** chunks that failed once (tried again once, then counted as failed) */
    private final Set<String> retried = new HashSet<>();
    /** players who asked for the boss bar ({@code /worlds pregen bar on}) and those who turned it off */
    private final Set<UUID> barOn = new LinkedHashSet<>(), barOff = new HashSet<>();
    private BossBar bossBar;

    WorldPregen(FullMode plugin) { this.plugin = plugin; }

    /** Paper's asynchronous chunk loading (Paper 1.20.6 and newer); Spigot has none. */
    static boolean asyncChunks() {
        try { World.class.getMethod("getChunkAtAsync", int.class, int.class, boolean.class); return true; }
        catch (NoSuchMethodException absent) { return false; }
    }

    private static final Method CHUNK_COUNT = chunkCount();

    /** Paper's {@code World#getChunkCount()} (cheap); null on Spigot */
    private static Method chunkCount() {
        try { return World.class.getMethod("getChunkCount"); }
        catch (NoSuchMethodException absent) { return null; }
    }

    private Path folder() { return plugin.owner().getDataFolder().toPath().resolve("pregen"); }

    private Path file(PregenJob job) { return folder().resolve("job-" + job.id + "-" + safe(job.world) + ".yml"); }

    private static String safe(String world) { return world.replaceAll("[^A-Za-z0-9_.-]", "_"); }

    private static String key(String world) { return world.toLowerCase(Locale.ROOT); }

    /** Whether a job for this world is queued or running (1.26.0: such worlds are not unloaded for being idle). */
    boolean busyWith(String world) {
        for (PregenJob job : jobs) if (job.world.equalsIgnoreCase(world) && !job.finished()) return true;
        return false;
    }

    private static String chunkKey(String world, int x, int z) { return key(world) + ' ' + x + ' ' + z; }

    // ------------------------------------------------------------------ settings

    private FileConfiguration config() { return plugin.owner().getConfig(); }

    private int consoleSeconds() { return Math.max(5, config().getInt("pregen.console-every-seconds", 30)); }

    /** milliseconds of chunk loading per tick on the server thread (Spigot) */
    private int syncBudgetMs() { return Math.max(1, Math.min(25, config().getInt("pregen.sync-ms-per-tick", 8))); }

    private boolean bossBarOn() { return config().getBoolean("pregen.bossbar", true); }

    private int settleSeconds() { return Math.max(0, Math.min(30, config().getInt("pregen.settle-seconds", 0))); }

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

    /** reads the settings again (start and {@code /worlds reload}) */
    void reload() {
        governor = new PregenGovernor(settings(config(), plugin.owner().getLogger()));
        cap = new PregenGovernor.SpeedCap(Math.max(0, config().getDouble("pregen.max-chunks-per-second", 0)));
    }

    // ------------------------------------------------------------------ life

    void start() {
        if (started) return;
        started = true;
        reload();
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
        for (PregenJob job : found) nextId = Math.max(nextId, job.id + 1);
        for (PregenJob job : found) {
            if (job.id <= 0) { job.id = nextId++; save(job, false); }
            jobs.add(job);
        }
        if (!jobs.isEmpty()) plugin.owner().getLogger().info("Pregeneration: " + jobs.size() + " job(s) go on where they stopped: " + String.join(", ", jobs.stream().map(j -> j.world + " #" + j.id).toList()));
        Bukkit.getPluginManager().registerEvents(this, plugin.owner());
        plugin.tasks().timer(1L, 1L, this::tick);
    }

    void stop() {
        for (PregenJob job : jobs) save(job, true);
        HandlerList.unregisterAll(this);
        if (bossBar != null) bossBar.removeAll();
    }

    // ------------------------------------------------------------------ events

    /** the server made a chunk new (not read from disk): counted as new when the job asked for it */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onChunkLoad(ChunkLoadEvent event) {
        if (!event.isNewChunk() || pending.isEmpty()) return;
        String k = chunkKey(event.getWorld().getName(), event.getChunk().getX(), event.getChunk().getZ());
        if (pending.contains(k)) madeNew.add(k);
    }

    /** joins and quits decide at once whether the job pauses or goes on (players rule of the governor) */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) { plugin.sched().global(() -> govern(Bukkit.getOnlinePlayers().size())); }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) { plugin.sched().global(() -> govern(Math.max(0, Bukkit.getOnlinePlayers().size() - 1))); }

    // ------------------------------------------------------------------ commands

    /**
     * {@code /worlds pregen} | {@code status} | {@code history [N]} | {@code bar [on|off]} | {@code speed N} |
     * {@code all [options]} | {@code trim WORLD ...} | {@code WORLD [options]} | {@code WORLD status|pause|continue|cancel [#ID]}
     */
    void command(CommandSender sender, String label, String[] args) {
        if (args.length < 2 || args[1].equalsIgnoreCase("status") || args[1].equalsIgnoreCase("list")) { status(sender, label); return; }
        String first = args[1].toLowerCase(Locale.ROOT);
        switch (first) {
            case "history" -> { history(sender, args.length > 2 ? parseInt(args[2], 10) : 10); return; }
            case "bar", "bossbar" -> { bar(sender, args.length > 2 ? args[2] : "toggle"); return; }
            case "speed" -> { speed(sender, label, args.length > 2 ? args[2] : null); return; }
            case "all" -> { startAll(sender, label, args); return; }
            case "trim" -> { trim(sender, label, args); return; }
            default -> { }
        }
        String op = args.length > 2 ? args[2].toLowerCase(Locale.ROOT) : "";
        World loaded = world(args[1]);
        String name = loaded != null ? loaded.getName() : args[1];
        List<PregenJob> mine = jobsOf(name, args.length > 3 ? args[3] : null);
        switch (op) {
            case "status" -> {
                if (mine.isEmpty()) { send(sender, "pregen-none", "world", name, "label", label); return; }
                for (PregenJob j : mine) status(sender, j);
            }
            case "pause" -> {
                if (mine.isEmpty()) { send(sender, "pregen-none", "world", name, "label", label); return; }
                for (PregenJob j : mine) { j.paused = true; j.clearSamples(); save(j, false); }
                send(sender, "pregen-paused", "world", name, "label", label);
            }
            case "continue", "resume" -> {
                if (mine.isEmpty()) { send(sender, "pregen-none", "world", name, "label", label); return; }
                for (PregenJob j : mine) {
                    j.paused = false;
                    if (sender instanceof Player p) j.starter = p.getUniqueId().toString();
                    save(j, false);
                }
                send(sender, "pregen-continued", "world", name);
            }
            case "cancel", "stop" -> {
                if (mine.isEmpty()) { send(sender, "pregen-none", "world", name, "label", label); return; }
                long done = 0;
                for (PregenJob j : mine) { done += j.done; end(j, "cancelled"); }
                send(sender, "pregen-cancelled", "world", name, "done", done);
            }
            default -> start(sender, label, args);
        }
    }

    /** the jobs of a world, or the one with {@code #ID} */
    private List<PregenJob> jobsOf(String world, String idArg) {
        List<PregenJob> out = new ArrayList<>();
        Integer id = idArg != null && idArg.startsWith("#") ? parseInt(idArg.substring(1), -1) : null;
        for (PregenJob j : jobs) if (key(j.world).equals(key(world)) && (id == null || j.id == id)) out.add(j);
        return out;
    }

    private static int parseInt(String s, int fallback) {
        try { return Integer.parseInt(s.trim()); } catch (NumberFormatException bad) { return fallback; }
    }

    /** A loaded world by its Bukkit name or a namespaced key ({@code minecraft:overworld}, {@code minecraft:the_nether}). */
    static World world(String name) {
        World w = WorldManager.loaded(name);
        if (w != null) return w;
        w = Bukkit.getWorld(name);
        if (w != null || name == null || !name.contains(":")) return w;
        String lower = name.toLowerCase(Locale.ROOT);
        List<World> all = Bukkit.getWorlds();
        if (!all.isEmpty()) {
            World main = all.getFirst();
            switch (lower) {
                case "minecraft:overworld" -> { return main; }
                case "minecraft:the_nether" -> { for (World x : all) if (x.getEnvironment() == World.Environment.NETHER) return x; }
                case "minecraft:the_end" -> { for (World x : all) if (x.getEnvironment() == World.Environment.THE_END) return x; }
                default -> { }
            }
        }
        // Bukkit.getWorld(NamespacedKey) is Paper only: looked up by reflection so Spigot loads this class unchanged
        try {
            NamespacedKey k = NamespacedKey.fromString(lower);
            if (k != null) w = (World) Bukkit.class.getMethod("getWorld", NamespacedKey.class).invoke(null, k);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError old) { w = null; }
        if (w == null && lower.startsWith("minecraft:")) w = WorldManager.loaded(lower.substring("minecraft:".length()));
        return w;
    }

    /** The request of a start command, parsed; {@code error} is a language key. */
    record Request(int radius, Double x, Double z, PregenPlan.Shape shape, PregenArea area, boolean confirmed, String error) {
        Request(int radius, Double x, Double z, PregenPlan.Shape shape, boolean confirmed, String error) { this(radius, x, z, shape, null, confirmed, error); }

        private static Request bad(String key) { return new Request(0, null, null, PregenPlan.Shape.SQUARE, null, false, key); }

        /** {@code console}: whether {@code --yes} may stand for {@code confirm} */
        static Request parse(String[] args, int from, int defaultRadius) { return parse(args, from, defaultRadius, false); }

        static Request parse(String[] args, int from, int defaultRadius, boolean console) {
            int radius = defaultRadius;
            Double x = null, z = null;
            PregenPlan.Shape shape = PregenPlan.Shape.SQUARE;
            PregenArea area = null;
            boolean confirmed = false;
            for (int i = from; i < args.length; i++) {
                String a = args[i].toLowerCase(Locale.ROOT);
                try {
                    switch (a) {
                        case "confirm" -> confirmed = true;
                        case "--yes", "-y" -> { if (console) confirmed = true; }
                        case "square", "circle" -> shape = PregenPlan.Shape.parse(a);
                        case "spawn" -> { x = null; z = null; }
                        case "center" -> {
                            if (i + 2 >= args.length) return bad("pregen-usage");
                            x = Double.parseDouble(args[++i]);
                            z = Double.parseDouble(args[++i]);
                        }
                        case "rect", "rectangle" -> {
                            if (i + 4 >= args.length) return bad("pregen-usage");
                            area = PregenArea.Rect.ofBlocks(Double.parseDouble(args[++i]), Double.parseDouble(args[++i]), Double.parseDouble(args[++i]), Double.parseDouble(args[++i]));
                        }
                        case "polygon", "poly" -> {
                            List<double[]> pts = new ArrayList<>();
                            while (i + 2 < args.length && number(args[i + 1]) && number(args[i + 2]))
                                pts.add(new double[] {Double.parseDouble(args[++i]), Double.parseDouble(args[++i])});
                            if (pts.size() < 3) return bad("pregen-polygon");
                            area = PregenArea.polygon(pts);
                        }
                        case "zones", "edges" -> {
                            int band = 64;
                            if (i + 1 < args.length && number(args[i + 1])) band = (int) Double.parseDouble(args[++i]);
                            area = new PregenArea.Zones(band);
                        }
                        default -> radius = Integer.parseInt(a.replace("_", "").replace("k", "000"));
                    }
                } catch (NumberFormatException bad) {
                    return bad("pregen-usage");
                }
            }
            if (radius < 0 || radius > 30_000) return bad("pregen-radius");
            return new Request(radius, x, z, shape, area, confirmed, null);
        }

        private static boolean number(String s) {
            try { Double.parseDouble(s); return true; } catch (NumberFormatException no) { return false; }
        }

        /** the plan of this request around a spawn */
        PregenPlan plan(double spawnX, double spawnZ) {
            if (area instanceof PregenArea.Rect r) return PregenPlan.around(r);
            if (area instanceof PregenArea.Polygon p) return PregenPlan.around(p);
            PregenPlan plan = PregenPlan.ofBlocks(x != null ? x : spawnX, z != null ? z : spawnZ, radius, shape);
            return area == null ? plan : plan.with(area);
        }
    }

    private void start(CommandSender sender, String label, String[] args) {
        World world = world(args[1]);
        if (world == null) { send(sender, "pregen-not-loaded", "world", args[1]); return; }
        Request r = Request.parse(args, 2, config().getInt("pregen.default-radius", 1000), !(sender instanceof Player));
        if (r.error() != null) { send(sender, r.error(), "label", label); return; }
        PregenJob job = job(sender, world, r);
        if (job == null) { send(sender, "pregen-no-zones", "world", world.getName()); return; }
        long chunks = job.total();
        if (chunks > CONFIRM_ABOVE && !r.confirmed()) {
            StringBuilder again = new StringBuilder("/" + label);
            for (String a : args) again.append(' ').append(a);
            send(sender, "pregen-confirm", "world", world.getName(), "chunks", chunks, "command", again + " confirm");
            return;
        }
        queue(sender, label, job, r.radius(), args);
    }

    /** a job for a world; null when a zones area was asked for a world without zones */
    private PregenJob job(CommandSender sender, World world, Request r) {
        Location spawn = world.getSpawnLocation();
        PregenPlan plan = r.plan(spawn.getX(), spawn.getZ());
        if (plan.area() instanceof PregenArea.Zones zones) {
            if (!(world.getGenerator() instanceof ZoneGenerator)) return null;
            bind(zones, world);
            plan.recount();
        }
        PregenJob job = new PregenJob(world.getName(), plan);
        if (sender instanceof Player p) job.starter = p.getUniqueId().toString();
        return job;
    }

    private void bind(PregenArea.Zones zones, World world) {
        if (world.getGenerator() instanceof ZoneGenerator gen) zones.bind((x, z, band) -> gen.nearEdge(world, x, z, band));
    }

    private void queue(CommandSender sender, String label, PregenJob job, int radius, String[] args) {
        job.id = nextId++;
        jobs.add(job);
        save(job, false);
        plugin.audit(sender, job.world, "/worlds pregen " + String.join(" ", java.util.Arrays.copyOfRange(args, 1, args.length)));
        boolean first = runnable().orElse(null) == job;
        PregenPlan plan = job.plan;
        send(sender, first ? "pregen-started" : "pregen-queued", "world", job.world, "chunks", job.total(), "radius", radius,
                "x", plan.centerX() * 16 + 8, "z", plan.centerZ() * 16 + 8, "shape", plan.area() == null ? plan.shape().id() : plan.area().spec(),
                "label", label, "id", job.id, "place", jobs.indexOf(job) + 1);
    }

    /** {@code /worlds pregen all [options]}: one job for every loaded world (other dimensions and plugin worlds too) */
    private void startAll(CommandSender sender, String label, String[] args) {
        Request r = Request.parse(args, 2, config().getInt("pregen.default-radius", 1000), !(sender instanceof Player));
        if (r.error() != null) { send(sender, r.error(), "label", label); return; }
        List<PregenJob> made = new ArrayList<>();
        long total = 0;
        for (World w : Bukkit.getWorlds()) {
            PregenJob job = job(sender, w, r);
            if (job == null) continue; // zones asked, world has none
            made.add(job);
            total += job.total();
        }
        if (made.isEmpty()) { send(sender, "pregen-idle", "label", label); return; }
        if (total > CONFIRM_ABOVE && !r.confirmed()) {
            StringBuilder again = new StringBuilder("/" + label);
            for (String a : args) again.append(' ').append(a);
            send(sender, "pregen-confirm", "world", made.size() + " worlds", "chunks", total, "command", again + " confirm");
            return;
        }
        for (PregenJob job : made) queue(sender, label, job, r.radius(), args);
        send(sender, "pregen-all", "count", made.size(), "chunks", total);
    }

    private void status(CommandSender sender, String label) {
        if (jobs.isEmpty()) { send(sender, "pregen-idle", "label", label); return; }
        for (PregenJob j : jobs) status(sender, j);
        if (decision.pause() || cap.perSecond() > 0)
            send(sender, "pregen-governor", "state", stateText(sender), "cap", cap.perSecond() > 0 ? fmt(cap.perSecond()) : "-");
    }

    private void status(CommandSender sender, PregenJob job) {
        send(sender, "pregen-status", "world", job.world + " #" + job.id, "done", job.done, "total", job.total(), "percent", fmt(job.percent()),
                "rate", fmt(job.rate()), "eta", PregenJob.duration(job.etaSeconds()),
                "state", plugin.lang().plain(sender, job.paused || job == current && decision.pause() ? "pregen-state-paused" : job == current ? "pregen-state-running" : "pregen-state-waiting"),
                "later", job.later.size());
    }

    /** "running", "paused: 3 players online" ... in the language of {@code sender} */
    private String stateText(CommandSender sender) {
        if (!decision.pause()) return plugin.lang().plain(sender, "pregen-state-running");
        return plugin.lang().plain(sender, "pregen-state-paused") + ": " + plugin.lang().plain(sender, "pregen-why-" + decision.reason());
    }

    private static String fmt(double v) { return String.format(Locale.ROOT, "%.1f", v); }

    /** The first job of a world, or null (menu). */
    PregenJob job(String world) {
        for (PregenJob j : jobs) if (key(j.world).equals(key(world))) return j;
        return null;
    }

    /** read right here: the log is small (one line per job) and an answer later would not reach RCON */
    private void history(CommandSender sender, int n) {
        List<String> out;
        try { out = PregenHistory.last(folder(), Math.max(1, Math.min(50, n))); }
        catch (IOException failure) { out = List.of(); }
        if (out.isEmpty()) { send(sender, "pregen-history-none"); return; }
        send(sender, "pregen-history-head", "count", out.size());
        for (String l : out) sender.sendMessage(" " + l);
    }

    private void bar(CommandSender sender, String what) {
        if (!(sender instanceof Player p)) { send(sender, "player-only"); return; }
        boolean on = switch (what.toLowerCase(Locale.ROOT)) {
            case "on", "true", "show" -> true;
            case "off", "false", "hide" -> false;
            default -> !barOn.contains(p.getUniqueId());
        };
        if (on) { barOn.add(p.getUniqueId()); barOff.remove(p.getUniqueId()); }
        else { barOn.remove(p.getUniqueId()); barOff.add(p.getUniqueId()); if (bossBar != null) bossBar.removePlayer(p); }
        send(sender, on ? "pregen-bar-on" : "pregen-bar-off");
    }

    /** {@code /worlds pregen speed N}: the speed cap in chunks per second (0 = none), saved in config.yml */
    private void speed(CommandSender sender, String label, String value) {
        if (value == null) { send(sender, "pregen-speed-now", "cap", cap.perSecond() > 0 ? fmt(cap.perSecond()) : "-", "label", label); return; }
        double v;
        try { v = Math.max(0, Math.min(10_000, Double.parseDouble(value))); }
        catch (NumberFormatException bad) { send(sender, "pregen-usage", "label", label); return; }
        config().set("pregen.max-chunks-per-second", v);
        plugin.owner().saveConfig();
        cap.set(v);
        send(sender, "pregen-speed-set", "cap", v > 0 ? fmt(v) : "-");
    }

    // ------------------------------------------------------------------ trim

    /**
     * {@code /worlds pregen trim WORLD [RADIUS] [center X Z] [square|circle] [rect ..] [polygon ..] [inhabited SECONDS] [confirm|--yes]}:
     * always counts first; with confirm the plan is saved and applied at the next server start (backup first).
     */
    private void trim(CommandSender sender, String label, String[] args) {
        if (args.length < 3) { send(sender, "pregen-trim-usage", "label", label); return; }
        World world = world(args[2]);
        String name = world != null ? world.getName() : args[2];
        long inhabited = -1;
        List<String> rest = new ArrayList<>();
        for (int i = 3; i < args.length; i++) {
            if (args[i].equalsIgnoreCase("inhabited") && i + 1 < args.length) {
                try { inhabited = Math.max(0, Math.round(Double.parseDouble(args[++i]) * 20)); }
                catch (NumberFormatException bad) { send(sender, "pregen-trim-usage", "label", label); return; }
            } else rest.add(args[i]);
        }
        boolean hasArea = rest.stream().anyMatch(a -> !a.equalsIgnoreCase("confirm") && !a.equalsIgnoreCase("--yes") && !a.equalsIgnoreCase("-y"));
        String[] reqArgs = new String[rest.size() + 2];
        reqArgs[0] = "pregen";
        reqArgs[1] = name;
        for (int i = 0; i < rest.size(); i++) reqArgs[i + 2] = rest.get(i);
        Request r = Request.parse(reqArgs, 2, 0, !(sender instanceof Player));
        if (r.error() != null || r.area() instanceof PregenArea.Zones) { send(sender, "pregen-trim-usage", "label", label); return; }
        if (!hasArea && inhabited < 0) { send(sender, "pregen-trim-usage", "label", label); return; }
        PregenArea keep = null;
        if (hasArea) {
            Location spawn = world != null ? world.getSpawnLocation() : new Location(null, 0, 0, 0);
            PregenPlan plan = r.plan(spawn.getX(), spawn.getZ());
            PregenArea shape = plan.area();
            if (shape == null) {
                // the square or circle of the plan as an area to keep
                int cx = plan.centerX(), cz = plan.centerZ(), rad = plan.radius();
                shape = plan.shape() == PregenPlan.Shape.SQUARE ? new PregenArea.Rect(cx - rad, cz - rad, cx + rad, cz + rad)
                        : circle(cx, cz, rad);
            }
            keep = shape;
        }
        PregenTrim.Rule rule = new PregenTrim.Rule(keep, inhabited);
        Path dir = world != null ? folderOf(world) : plugin.generatorSwitch().folder(name, null);
        boolean confirmed = r.confirmed();
        StringBuilder again = new StringBuilder("/" + label);
        for (String a : args) again.append(' ').append(a);
        send(sender, "pregen-trim-counting", "world", name);
        plugin.tasks().async(() -> {
            PregenTrim.Counts c;
            try { c = PregenTrim.scan(dir, rule); }
            catch (IOException | RuntimeException failure) {
                plugin.tasks().now(() -> send(sender, "pregen-trim-failed", "world", name, "error", String.valueOf(failure.getMessage())));
                return;
            }
            PregenTrim.Counts counts = c;
            String saved = null;
            if (confirmed && counts.delete() > 0) {
                try { PregenTrim.savePlan(plugin.owner().getDataFolder(), name, dir, rule); saved = "ok"; }
                catch (IOException failure) { saved = null; }
            }
            String done = saved;
            plugin.owner().getLogger().info("Trim " + name + " (counted, nothing deleted): " + counts.chunks() + " chunks in the region files, "
                    + counts.delete() + " would go in " + counts.files() + " region files" + (confirmed && done != null ? "; planned for the next server start" : ""));
            plugin.tasks().now(() -> {
                send(sender, "pregen-trim-count", "world", name, "chunks", counts.chunks(), "delete", counts.delete(), "files", counts.files());
                if (counts.delete() == 0) return;
                if (!confirmed) { send(sender, "pregen-trim-confirm", "command", again + " confirm"); return; }
                if (done == null) { send(sender, "pregen-trim-failed", "world", name, "error", "plan not saved"); return; }
                plugin.audit(sender, name, "/worlds pregen trim " + String.join(" ", java.util.Arrays.copyOfRange(args, 2, args.length)));
                send(sender, "pregen-trim-planned", "world", name);
            });
        });
    }

    /** a circle of chunks as a polygon (64 corners, in blocks) */
    private static PregenArea circle(int cx, int cz, int radius) {
        List<double[]> pts = new ArrayList<>();
        double bx = cx * 16 + 8, bz = cz * 16 + 8, r = radius * 16 + 8;
        for (int i = 0; i < 64; i++) { double a = Math.PI * 2 * i / 64; pts.add(new double[] {bx + Math.cos(a) * r, bz + Math.sin(a) * r}); }
        return PregenArea.polygon(pts);
    }

    /** the folder of a world's chunk data (with region/), also for nether and end of the old folder layout */
    private Path folderOf(World world) {
        Path f = plugin.generatorSwitch().folder(world.getName(), world);
        if (Files.isDirectory(f.resolve("region"))) return f;
        for (String dim : List.of("DIM-1", "DIM1")) if (Files.isDirectory(f.resolve(dim).resolve("region"))) return f.resolve(dim);
        return f;
    }

    // ------------------------------------------------------------------ work

    private java.util.Optional<PregenJob> runnable() {
        for (PregenJob j : jobs) if (!j.paused && Bukkit.getWorld(j.world) != null) return java.util.Optional.of(j);
        return java.util.Optional.empty();
    }

    /** what the server looks like now, for the governor */
    private PregenGovernor.Load load(int players) {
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

    /** asks the governor; logs when the job pauses or goes on */
    private void govern(int players) {
        if (governor == null || jobs.isEmpty()) return;
        PregenGovernor.Decision was = decision;
        decision = governor.decide(load(players));
        if (was.pause() != decision.pause() || (decision.pause() && !was.reason().equals(decision.reason()))) {
            plugin.owner().getLogger().info(decision.pause()
                    ? "Pregeneration pauses: " + plugin.lang().plain(Bukkit.getConsoleSender(), "pregen-why-" + decision.reason())
                    : "Pregeneration goes on.");
            lastBar = 0;
        }
    }

    private void tick() {
        long now = System.nanoTime();
        if (lastTickNanos != 0) tickMsAverage = tickMsAverage * 0.95 + (now - lastTickNanos) / 1_000_000.0 * 0.05;
        lastTickNanos = now;
        long ms = System.currentTimeMillis();
        PregenJob job = runnable().orElse(null);
        if (job == null) {
            current = null;
            if (bossBar != null && ms - lastBar >= 1000) { lastBar = ms; bossBar.removeAll(); }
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
                long budget = syncBudgetMs() * 1_000_000L, start = System.nanoTime(), until = start + budget;
                while (System.nanoTime() < until) {
                    long t0 = System.nanoTime();
                    if (!handOut(job, world)) break;
                    long took = System.nanoTime() - t0;
                    // one chunk took longer than the whole budget: while the server's average comes near the target,
                    // quiet ticks pay it back (fully above the target, a quarter above half of it), so the average stays low
                    if (took > budget) {
                        double mspt = mspt(), target = governor.settings().targetMspt();
                        long ticks = mspt > target ? took / budget : mspt > target / 2 ? took / budget / 4 : 0;
                        syncCooldown = (int) Math.min(40, ticks);
                        break;
                    }
                }
            }
        }
        lastTickMillis = ms;
        job.sample(ms, RATE_WINDOW_MS);
        if (ms - lastBar >= 1000) { lastBar = ms; bar(job); }
        if (ms - lastConsole >= consoleSeconds() * 1000L) {
            lastConsole = ms;
            plugin.owner().getLogger().info("Pregeneration " + job.world + " #" + job.id + ": " + job.done + "/" + job.total() + " chunks (" + fmt(job.percent())
                    + " %), " + fmt(job.rate()) + " chunks/s, " + PregenJob.duration(job.etaSeconds()) + " left, MSPT " + fmt(mspt())
                    + (decision.pause() ? ", paused: " + plugin.lang().plain(Bukkit.getConsoleSender(), "pregen-why-" + decision.reason()) : "")
                    + (job.later.isEmpty() ? "" : ", " + job.later.size() + " at zone edges wait for their land"));
        }
        if (ms - lastSave >= 15_000) { lastSave = ms; save(job, false); }
    }

    /** The server's milliseconds per tick (Paper), else measured from the time between ticks. */
    private double mspt() {
        try {
            double v = plugin.core().compat().platform().getAverageTickTime();
            if (v > 0 && v < 10_000) return v;
        } catch (RuntimeException | LinkageError ignored) { }
        return Math.max(0, tickMsAverage);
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
        int settle = settleSeconds();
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
    private void end(PregenJob job, String result) {
        jobs.remove(job);
        if (current == job) current = null;
        if (config().getBoolean("pregen.history", true)) {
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

    private void finish(PregenJob job) {
        end(job, "done");
        plugin.owner().getLogger().info("Pregeneration " + job.world + " #" + job.id + " is done: " + job.done + " chunks, " + job.made + " of them new"
                + (job.failed > 0 ? ", " + job.failed + " failed" : "") + ".");
        Player starter = starter(job);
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

    private Player starter(PregenJob job) {
        try { return Bukkit.getPlayer(UUID.fromString(job.starter)); }
        catch (IllegalArgumentException console) { return null; }
    }

    /** progress: a boss bar for the starter and admins who asked for it (or the action bar when the boss bar is off) */
    private void bar(PregenJob job) {
        Player starter = starter(job);
        String text = plugin.lang().plain(Bukkit.getConsoleSender(), "pregen-bar-text", "world", job.world, "done", job.done, "total", job.total(),
                "percent", fmt(job.percent()), "rate", fmt(job.rate()), "eta", PregenJob.duration(job.etaSeconds()))
                + (decision.pause() ? " · " + plugin.lang().plain(Bukkit.getConsoleSender(), "pregen-why-" + decision.reason()) : "");
        if (!bossBarOn()) {
            if (bossBar != null) bossBar.removeAll();
            if (starter != null && starter.isOnline())
                plugin.core().compat().platform().sendActionBar(starter, plugin.lang().component(starter, "pregen-bar", "world", job.world, "done", job.done, "total", job.total(),
                        "percent", fmt(job.percent()), "rate", fmt(job.rate()), "eta", PregenJob.duration(job.etaSeconds())));
            return;
        }
        try {
            if (bossBar == null) bossBar = Bukkit.createBossBar(text, BarColor.GREEN, BarStyle.SEGMENTED_10);
            bossBar.setTitle(text);
            bossBar.setColor(decision.pause() ? BarColor.YELLOW : BarColor.GREEN);
            bossBar.setProgress(Math.max(0, Math.min(1, job.percent() / 100)));
            Set<Player> want = new HashSet<>();
            if (starter != null && starter.isOnline() && !barOff.contains(starter.getUniqueId())) want.add(starter);
            for (UUID id : barOn) {
                Player p = Bukkit.getPlayer(id);
                if (p != null && p.hasPermission(WorldsCommand.ADMIN_NODE)) want.add(p);
            }
            for (Player p : new ArrayList<>(bossBar.getPlayers())) if (!want.contains(p)) bossBar.removePlayer(p);
            for (Player p : want) if (!bossBar.getPlayers().contains(p)) bossBar.addPlayer(p);
        } catch (RuntimeException | LinkageError noBar) {
            if (starter != null) plugin.core().compat().platform().sendActionBar(starter, net.kyori.adventure.text.Component.text(text));
        }
    }

    /** Writes the job off the server thread ({@code now}: right here, when the plugin stops). */
    private void save(PregenJob job, boolean now) {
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

    // ------------------------------------------------------------------ menu

    /** Radii the menu offers, in blocks. */
    static final int[] MENU_RADII = {1000, 2000, 5000};

    /** The pregeneration dialog of a world: start with a radius (chunk count shown; big ones ask again), or the running job. */
    void menu(Player player, String name) {
        player.closeInventory();
        World world = world(name);
        if (world == null) { send(player, "pregen-not-loaded", "world", name); return; }
        List<Vystorm.vystorm_core.compat.dialog.DialogButton> buttons = new ArrayList<>();
        PregenJob job = job(world.getName());
        String body;
        String capText = cap.perSecond() > 0 ? fmt(cap.perSecond()) : "-";
        if (job == null) {
            Location spawn = world.getSpawnLocation();
            for (int radius : MENU_RADII) {
                long chunks = PregenPlan.ofBlocks(spawn.getX(), spawn.getZ(), radius, PregenPlan.Shape.SQUARE).chunks();
                buttons.add(button(player, "pregen-button-start", new String[] {"pregen", world.getName(), Integer.toString(radius)}, "radius", radius, "chunks", chunks));
            }
            if (world.getGenerator() instanceof ZoneGenerator)
                buttons.add(button(player, "pregen-button-edges", new String[] {"pregen", world.getName(), "3000", "zones", "64", "confirm"}));
            body = plugin.lang().plain(player, "pregen-menu-body", "world", world.getName());
        } else {
            body = plugin.lang().plain(player, "pregen-menu-running", "world", job.world, "done", job.done, "total", job.total(),
                    "percent", fmt(job.percent()), "eta", PregenJob.duration(job.etaSeconds()));
            buttons.add(button(player, job.paused ? "pregen-button-continue" : "pregen-button-pause", new String[] {"pregen", job.world, job.paused ? "continue" : "pause"}));
            buttons.add(button(player, "pregen-button-cancel", new String[] {"pregen", job.world, "cancel"}));
        }
        String state = jobs.isEmpty() ? plugin.lang().plain(player, "pregen-state-idle") : stateText(player);
        body += "\n" + plugin.lang().plain(player, cap.perSecond() > 0 ? "pregen-menu-governor" : "pregen-menu-governor-free",
                "state", state, "cap", capText, "jobs", jobs.size());
        buttons.add(button(player, "pregen-button-bar", new String[] {"pregen", "bar"}));
        buttons.add(button(player, "pregen-button-status", new String[] {"pregen", world.getName(), "status"}));
        buttons.add(button(player, "pregen-button-history", new String[] {"pregen", "history"}));
        plugin.dialogs().open(plugin.owner(), player, new Vystorm.vystorm_core.compat.dialog.DialogRequest(plugin.lang().component(player, "pregen-menu-title", "world", world.getName()),
                List.of(Vystorm.vystorm_core.compat.dialog.DialogBody.plainMessage(net.kyori.adventure.text.Component.text(body))), List.of(), buttons,
                p -> p.hasPermission(WorldsCommand.ADMIN_NODE), () -> {}));
    }

    private Vystorm.vystorm_core.compat.dialog.DialogButton button(Player player, String key, String[] args, Object... values) {
        return new Vystorm.vystorm_core.compat.dialog.DialogButton(plugin.lang().component(player, key, values), plugin.lang().component(player, key + "-desc", values),
                (p, response) -> plugin.tasks().later(1L, () -> { if (p.isOnline() && p.hasPermission(WorldsCommand.ADMIN_NODE)) command(p, "worlds", args); }));
    }

    // ------------------------------------------------------------------ completion

    static List<String> complete(String[] args, List<String> worlds) {
        List<String> out = new ArrayList<>();
        if (args.length == 2) {
            out.addAll(worlds);
            out.addAll(List.of("status", "history", "bar", "speed", "all", "trim"));
            return out;
        }
        String first = args[1].toLowerCase(Locale.ROOT);
        if (first.equals("trim") && args.length == 3) return worlds;
        if (first.equals("bar") && args.length == 3) return List.of("on", "off");
        if (first.equals("speed") && args.length == 3) return List.of("0", "50", "100", "200");
        if (args.length == 3 && !first.equals("trim") && !first.equals("all"))
            out.addAll(List.of("1000", "2000", "5000", "status", "pause", "continue", "cancel"));
        else if (args.length >= 3) {
            String prev = args[args.length - 2].toLowerCase(Locale.ROOT);
            if (prev.equals("center")) out.add("0");
            else if (prev.equals("inhabited")) out.add("60");
            else {
                out.addAll(List.of("center", "spawn", "square", "circle", "rect", "polygon", "zones", "confirm"));
                if (first.equals("trim")) out.add("inhabited");
            }
        }
        return out;
    }
}
