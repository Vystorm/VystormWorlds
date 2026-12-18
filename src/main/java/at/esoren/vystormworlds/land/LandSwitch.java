package at.esoren.vystormworlds.land;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.world.ChunkLoadEvent;
import org.bukkit.event.world.WorldLoadEvent;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitTask;

/**
 * Changing the generator of an existing world (1.25.0): plans, the step at server start that happens before the world
 * is loaded, the pregeneration of "from N blocks" and the join of the new land to the old.
 *
 * <p>What already exists is never touched: the region files are only read. At the start after the change, the chunks
 * that exist are written down as the old land, and the vanilla terrain setting of the world is changed if asked
 * ({@code world_gen_settings.dat}, with a backup). New land then comes from the new generator (vanilla, Large Biomes
 * or a plugin) as the server makes it; chunks next to the old land are moved to a natural transition right after they
 * are generated, and a background job generates that band first so the join is finished soon. After that the world
 * needs nothing of this plugin.
 */
public final class LandSwitch implements Listener {
    /** chunks the background jobs ask the server for at the same time */
    static final int IN_FLIGHT = 6;

    private final Plugin plugin;
    private Vystorm.vystorm_core.schedule.TaskGroup tasks;

    /** Core's task group of this part (1.26.0: no Bukkit scheduler); made on first use. */
    private Vystorm.vystorm_core.schedule.TaskGroup tasks() {
        if (tasks == null) tasks = Vystorm.vystorm_core.schedule.TaskGroup.of(plugin, "land-switch");
        return tasks;
    }
    private final File root;
    private final Consumer<SwitchPlan> applyGenerator;
    private final NamespacedKey mark;
    private final Map<String, LandJoin> joins = new HashMap<>();
    private final Map<String, Job> jobs = new HashMap<>();

    /** loads (and generates) a chunk asynchronously where the server can (Paper), else on the main thread */
    public interface Loader { java.util.concurrent.CompletableFuture<Chunk> load(World world, int cx, int cz); }

    private final Loader loader;

    /**
     * 1.26.0: whether the new land of a world in {@link SwitchPlan.Stage#CHECK} must be joined (game version changed).
     * {@link #sampler} gives the heights of the land the server makes now, null if it cannot tell them.
     */
    public interface Checker {
        VersionCheck.Sampler sampler(World world);
        /** middle difference in blocks from which the land counts as changed */
        double threshold();
        /** 1.28.0: how much of the land at a place is vanilla terrain (taller-terrain joins touch only that share) */
        default java.util.function.DoubleBinaryOperator vanillaShare(World world) { return (x, z) -> 1; }
        /** 1.28.0: blocks to the nearest zone edge with a plugin generator's land where taller terrain fades, or null */
        default java.util.function.DoubleBinaryOperator zoneFade(World world) { return null; }
    }

    private final Checker checker;

    public LandSwitch(Plugin plugin, Consumer<SwitchPlan> applyGenerator, Loader loader) { this(plugin, "switch", applyGenerator, loader, null); }

    /**
     * @param folder  the folder in the plugin's data folder that keeps the plans ("switch" for generator changes,
     *                "existing-land" for the joins after zone and version changes)
     * @param checker decides {@link SwitchPlan.Stage#CHECK} plans; null if there are none
     */
    public LandSwitch(Plugin plugin, String folder, Consumer<SwitchPlan> applyGenerator, Loader loader, Checker checker) {
        this.plugin = plugin;
        this.loader = loader;
        this.root = new File(plugin.getDataFolder(), folder);
        this.applyGenerator = applyGenerator;
        this.mark = new NamespacedKey(plugin, "land-join");
        this.checker = checker;
    }

    public File root() { return root; }

    // ------------------------------------------------------------------------------------------ plans

    public SwitchPlan plan(String world) {
        File f = SwitchPlan.file(root, world);
        if (!f.isFile()) return null;
        try { return SwitchPlan.read(f); }
        catch (IOException bad) { plugin.getLogger().warning("Cannot read " + f + ": " + bad.getMessage()); return null; }
    }

    public List<SwitchPlan> plans() { return plans(root, plugin.getLogger()); }

    static List<SwitchPlan> plans(File root, Logger log) {
        List<SwitchPlan> out = new ArrayList<>();
        File[] dirs = root.listFiles(File::isDirectory);
        if (dirs == null) return out;
        for (File d : dirs) {
            File f = new File(d, "plan.yml");
            if (!f.isFile()) continue;
            try { out.add(SwitchPlan.read(f)); } catch (IOException bad) { log.warning("Cannot read " + f + ": " + bad.getMessage()); }
        }
        return out;
    }

    /** Stores a new plan; an earlier plan of the world and its old land are moved to a backup folder first. */
    public void save(SwitchPlan plan, boolean fresh) throws IOException {
        File file = SwitchPlan.file(root, plan.world);
        if (fresh && file.getParentFile().isDirectory()) {
            File old = new File(root, ".old/" + plan.world.toLowerCase(Locale.ROOT) + "-" + System.currentTimeMillis());
            old.getParentFile().mkdirs();
            Files.move(file.getParentFile().toPath(), old.toPath(), StandardCopyOption.ATOMIC_MOVE);
            joins.remove(key(plan.world));
        }
        plan.write(file);
    }

    private static String key(String world) { return world.toLowerCase(Locale.ROOT); }

    // ------------------------------------------------------------------------------------------ at server start

    /**
     * Applies every plan waiting for a restart: reads the old land from the region files and changes the vanilla terrain
     * setting. Runs in {@code onLoad}, before the server loads its worlds, so nothing writes the files at the same time.
     */
    public static void atStart(File dataFolder, Logger log) {
        File root = new File(dataFolder, "switch");
        for (SwitchPlan plan : plans(root, log)) {
            if (plan.stage != SwitchPlan.Stage.RESTART) continue;
            try { apply(root, plan, log); }
            catch (IOException | RuntimeException failure) {
                log.log(Level.SEVERE, "Vystorm Worlds: the generator change of " + plan.world + " could not be applied; the world stays as it was", failure);
            }
        }
    }

    static void apply(File root, SwitchPlan plan, Logger log) throws IOException {
        File dir = SwitchPlan.file(root, plan.world).getParentFile();
        if (plan.main && plan.vanilla != SwitchPlan.Vanilla.KEEP) {
            Path file = GenSettings.file(plan.folder);
            String now = file == null ? null : GenSettings.read(file);
            if (file != null && !plan.vanilla.settings.equals(now)) {
                // the server has read the main world's setting already and wrote the old one back: written again after this start
                log.warning("Vystorm Worlds: the terrain setting of " + plan.world + " is still " + now + "; it is written again in a moment and applies at the next restart.");
                return;
            }
        }
        File region = plan.folder.resolve("region").toFile();
        long start = System.nanoTime();
        OldLand.Builder builder = new OldLand.Builder();
        int seen = region.isDirectory() ? RegionScan.scan(region, builder) : 0;
        OldLand land = builder.build();
        land.write(new File(dir, LandJoin.LAND_FILE));
        plan.log.add(java.time.Instant.now() + " old land: " + land.chunkCount() + " chunks with terrain (" + seen + " in the region files)");
        String note = "";
        if (plan.vanilla != SwitchPlan.Vanilla.KEEP) {
            Path file = GenSettings.file(plan.folder);
            if (file == null) note = " (no terrain settings file in the world folder: the world type in worlds.yml decides)";
            else {
                String was = GenSettings.read(file);
                boolean changed = GenSettings.write(file, plan.vanilla.settings);
                note = changed ? " terrain " + was + " -> " + plan.vanilla.settings + " (backup " + file.getFileName() + ".vystormworlds-backup)" : " terrain already " + was;
            }
            plan.log.add(java.time.Instant.now() + note.trim());
        }
        plan.stage = SwitchPlan.Stage.JOIN;
        plan.progress = 0;
        plan.write(SwitchPlan.file(root, plan.world));
        log.info("Vystorm Worlds: " + plan.world + " keeps its " + land.chunkCount() + " existing chunks (read in " + (System.nanoTime() - start) / 1_000_000
                + " ms);" + note + "; new land next to them is joined over " + plan.band + " blocks.");
    }

    /**
     * 1.26.0: the land that exists in a world is written down now, before the world loads with other zones or under
     * another game version; new land next to it is then joined like after a generator change. The world must not be
     * loaded (its region files must not change while they are read). An earlier plan of the world goes to a backup.
     *
     * @param folderName the plans' folder in the data folder ("existing-land")
     * @param stage      {@link SwitchPlan.Stage#JOIN} (zones changed) or {@link SwitchPlan.Stage#CHECK} (version changed)
     * @return the plan, or null when the world has no land yet
     */
    public static SwitchPlan prepareJoin(File dataFolder, String folderName, String world, Path folder, int band, String kind, String target,
                                         SwitchPlan.Stage stage, String note, Logger log) throws IOException {
        File root = new File(dataFolder, folderName);
        File region = folder.resolve("region").toFile();
        long start = System.nanoTime();
        OldLand.Builder builder = new OldLand.Builder();
        int seen = region.isDirectory() ? RegionScan.scan(region, builder) : 0;
        OldLand land = builder.build();
        if (land.isEmpty()) return null;
        File dir = SwitchPlan.file(root, world).getParentFile();
        if (dir.isDirectory()) {
            File old = new File(root, ".old/" + world.toLowerCase(Locale.ROOT) + "-" + System.currentTimeMillis());
            old.getParentFile().mkdirs();
            Files.move(dir.toPath(), old.toPath(), StandardCopyOption.ATOMIC_MOVE);
        }
        land.write(new File(dir, LandJoin.LAND_FILE));
        SwitchPlan plan = new SwitchPlan(world, folder);
        plan.kind = kind;
        plan.target = target;
        plan.band = SwitchPlan.clampBand(band);
        plan.stage = stage;
        plan.by = "server";
        plan.created = java.time.Instant.now().toString();
        plan.log.add(plan.created + " " + note);
        plan.log.add(plan.created + " old land: " + land.chunkCount() + " chunks with terrain (" + seen + " in the region files), read in "
                + (System.nanoTime() - start) / 1_000_000 + " ms");
        plan.write(SwitchPlan.file(root, world));
        return plan;
    }

    // ------------------------------------------------------------------------------------------ while running

    /** Starts the jobs of loaded worlds (call once after startup) and listens for worlds that load later. */
    public void start() {
        Bukkit.getPluginManager().registerEvents(this, plugin);
        for (SwitchPlan plan : plans())
            if (plan.stage == SwitchPlan.Stage.RESTART && plan.main && plan.vanilla != SwitchPlan.Vanilla.KEEP) writeMain(plan);
        for (World w : Bukkit.getWorlds()) attach(w);
    }

    public void stop() {
        for (Job j : new ArrayList<>(jobs.values())) j.cancel();
        jobs.clear();
        writer.shutdown();
        try { writer.awaitTermination(20, java.util.concurrent.TimeUnit.SECONDS); } catch (InterruptedException stop) { Thread.currentThread().interrupt(); }
    }

    @EventHandler
    public void worldLoad(WorldLoadEvent event) { attach(event.getWorld()); }

    /** A world that is unloaded stops its job and forgets its old land; a later plan of it is read again. */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void worldUnload(org.bukkit.event.world.WorldUnloadEvent event) { forget(event.getWorld().getName()); }

    /** Stops the job of a world and forgets its old land (its plan file stays). */
    public void forget(String world) {
        Job j = jobs.get(key(world));
        if (j != null) j.cancel(); // its progress is not saved here: a new plan may be written right after; the job skips made chunks quickly
        joins.remove(key(world));
    }

    /**
     * A chunk of the band that another part rewrote after it was joined (a zone edge finished later) is joined again
     * (server thread). False if the world has no join or the chunk lies outside the band.
     */
    public boolean reshape(Chunk chunk) {
        LandJoin join = joins.get(key(chunk.getWorld().getName()));
        if (join == null || !join.inBand(chunk.getX(), chunk.getZ())) return false;
        join.forget(chunk);
        return join.shape(chunk);
    }

    /** {done, total, chunks joined} of a world's running join, or null */
    public long[] progress(String world) {
        Job j = jobs.get(key(world));
        LandJoin join = joins.get(key(world));
        if (j == null && join == null) return null;
        return new long[] {j == null ? -1 : j.done, j == null ? -1 : j.total, join == null ? 0 : join.shaped.get()};
    }

    private void attach(World world) {
        SwitchPlan plan = plan(world.getName());
        if (plan == null || jobs.containsKey(key(world.getName()))) return;
        if (plan.stage == SwitchPlan.Stage.CHECK) check(world, plan);
        if (plan.stage == SwitchPlan.Stage.PREGEN) startPregen(world, plan);
        else if ((plan.stage == SwitchPlan.Stage.JOIN || plan.stage == SwitchPlan.Stage.DONE) && !plan.nothing) {
            LandJoin join = join(world, plan);
            if (join != null && plan.stage == SwitchPlan.Stage.JOIN) startBand(world, plan, join);
        }
    }

    LandJoin join(World world, SwitchPlan plan) {
        LandJoin join = joins.get(key(world.getName()));
        if (join != null) return join;
        File dir = SwitchPlan.file(root, plan.world).getParentFile();
        if (!new File(dir, LandJoin.LAND_FILE).isFile()) return null;
        boolean tall = SwitchPlan.TALL.equals(plan.kind);
        try { join = LandJoin.open(world, null, dir, plan.band, mark, plugin.getLogger(), tall ? new JoinShape.Tall(plan.tallFrom, plan.tallStretch) : null); }
        catch (IOException bad) { plugin.getLogger().warning("Vystorm Worlds: old land of " + world.getName() + " unreadable: " + bad.getMessage()); return null; }
        if (tall && checker != null) {
            join.vanillaShare(checker.vanillaShare(world));
            java.util.function.DoubleBinaryOperator distance = checker.zoneFade(world);
            TallFade fade = TallFade.of(world.getName());
            if (distance != null && fade != null) join.zoneFade(fade, distance);
        }
        joins.put(key(world.getName()), join);
        return join;
    }

    /** New chunks next to the old land are joined as soon as the server has generated them. */
    @EventHandler(priority = EventPriority.LOWEST)
    public void chunkLoad(ChunkLoadEvent event) {
        if (!event.isNewChunk()) return;
        LandJoin join = joins.get(key(event.getWorld().getName()));
        if (join == null) return;
        Chunk chunk = event.getChunk();
        if (!join.inBand(chunk.getX(), chunk.getZ())) return;
        // one tick later: then the chunk's block entities are in place and move with their blocks
        chunk.addPluginChunkTicket(plugin); // kept loaded until it is joined
        tasks().now(() -> {
            try { join.shape(chunk); }
            catch (RuntimeException failure) { plugin.getLogger().log(Level.WARNING, "Vystorm Worlds: joining chunk " + chunk.getX() + " " + chunk.getZ() + " failed", failure); }
            finally { chunk.removePluginChunkTicket(plugin); }
        });
    }

    /** What a world's job is doing, for status. */
    public String status(String world) {
        Job j = jobs.get(key(world));
        LandJoin join = joins.get(key(world));
        String s = j == null ? "" : j.kind + " " + j.done + "/" + j.total;
        if (join != null) s += (s.isEmpty() ? "" : ", ") + "joined " + join.shaped.get() + " chunks";
        return s;
    }

    public long oldChunks(String world) { LandJoin j = joins.get(key(world)); return j == null ? -1 : j.oldChunks(); }

    // ------------------------------------------------------------------------------------------ jobs

    /**
     * Whether a job can skip a chunk because it exists. Only a loaded chunk is asked: for any other chunk the server
     * reads the disk on the main thread and waits behind the chunk generation, which stopped the server for 20 to 30
     * seconds while a slow generator plugin (TerraformGenerator) was making land. A chunk that is not loaded goes to the
     * async loader instead; if it exists it is only loaded, never changed, because only new chunks are joined.
     */
    static boolean existing(World world, int cx, int cz) {
        return world.isChunkLoaded(cx, cz) && world.isChunkGenerated(cx, cz);
    }

    private final class Job {
        final String kind;
        final World world;
        final SwitchPlan plan;
        final List<long[]> chunks;
        final Runnable finished;
        long done, total;
        int inFlight;
        BukkitTask task;
        long lastSave = System.currentTimeMillis();

        Job(String kind, World world, SwitchPlan plan, List<long[]> chunks, Runnable finished) {
            this.kind = kind; this.world = world; this.plan = plan; this.chunks = chunks; this.finished = finished;
            this.total = chunks.size();
            this.done = Math.min(plan.progress, total);
        }

        void tick() {
            if (!Bukkit.getWorlds().contains(world)) { cancel(); return; }
            while (inFlight < IN_FLIGHT && done < total) {
                long[] c = chunks.get((int) done++);
                int cx = (int) c[0], cz = (int) c[1];
                if (existing(world, cx, cz)) continue; // existing chunks are never changed
                inFlight++;
                loader.load(world, cx, cz).whenComplete((chunk, failure) -> tasks().now(() -> inFlight--));
            }
            if (System.currentTimeMillis() - lastSave > 15_000 || done >= total && inFlight == 0) {
                lastSave = System.currentTimeMillis();
                plan.progress = done;
                if (done >= total && inFlight == 0) { cancel(); finished.run(); return; }
                saveQuietly(plan);
            }
        }

        void cancel() {
            if (task != null) task.cancel();
            jobs.remove(key(world.getName()), this);
        }
    }

    /** one writer for the plan files: the main thread never waits for the disk (a slow disk stalled it for 15 s) */
    private final java.util.concurrent.ExecutorService writer = java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "VystormWorlds switch plan");
        t.setDaemon(true);
        return t;
    });

    private void saveQuietly(SwitchPlan plan) {
        String text = plan.text();
        File file = SwitchPlan.file(root, plan.world);
        writer.execute(() -> {
            try {
                // a newer plan of the world (written meanwhile, 1.26.0) is never overwritten by an old one
                if (file.isFile() && !plan.created.isEmpty() && !Files.readString(file.toPath()).contains(plan.created)) return;
                DeepPlan.writeText(file, text);
            }
            catch (IOException bad) { plugin.getLogger().warning("Vystorm Worlds: cannot save the plan of " + plan.world + ": " + bad.getMessage()); }
        });
    }

    private void run(Job job) {
        jobs.put(key(job.world.getName()), job);
        job.task = tasks().timer(20L, 1L, job::tick);
    }

    /**
     * A game version change (1.26.0): compares the new vanilla land at the border of the old land with the old heights.
     * The plan goes on to JOIN when they differ (or cannot be compared), else it is done without touching anything.
     */
    private void check(World world, SwitchPlan plan) {
        File dir = SwitchPlan.file(root, plan.world).getParentFile();
        String what;
        try {
            OldLand land = OldLand.read(new File(dir, LandJoin.LAND_FILE));
            VersionCheck.Sampler sampler = checker == null ? null : checker.sampler(world);
            if (sampler == null) {
                plan.stage = SwitchPlan.Stage.JOIN;
                what = "this server cannot tell the heights of its land without making it, so the new land at the border is joined to be safe";
            } else {
                VersionCheck.Result result = VersionCheck.compare(land, sampler, checker.threshold());
                if (result.compared() < VersionCheck.MIN_SAMPLES) {
                    plan.stage = SwitchPlan.Stage.DONE;
                    plan.nothing = true;
                    what = "too little vanilla land at the border to compare (" + result.compared() + " columns); nothing is joined";
                } else {
                    plan.stage = result.changed() ? SwitchPlan.Stage.JOIN : SwitchPlan.Stage.DONE;
                    plan.nothing = !result.changed();
                    what = result.describe() + (result.changed() ? ": the land changed, new land at the border is joined over " + plan.band + " blocks"
                            : ": the land fits, nothing to join");
                }
            }
        } catch (IOException | RuntimeException failure) {
            plan.stage = SwitchPlan.Stage.JOIN;
            what = "the comparison failed (" + failure + "), so the new land at the border is joined to be safe";
        }
        plan.log.add(java.time.Instant.now() + " " + what);
        try { plan.write(SwitchPlan.file(root, plan.world)); }
        catch (IOException bad) { plugin.getLogger().warning("Vystorm Worlds: cannot save the plan of " + plan.world + ": " + bad.getMessage()); }
        plugin.getLogger().info("Vystorm Worlds: " + world.getName() + " was made by game version " + plan.versionFrom + " and now runs on " + plan.versionTo + ": " + what + ".");
    }

    void startBand(World world, SwitchPlan plan, LandJoin join) {
        var spawn = world.getSpawnLocation();
        List<long[]> band = join.band(spawn.getBlockX(), spawn.getBlockZ());
        plugin.getLogger().info("Vystorm Worlds: generating and joining " + band.size() + " chunks of new land next to the old land of " + world.getName() + ".");
        run(new Job("join", world, plan, band, () -> {
            plan.stage = SwitchPlan.Stage.DONE;
            plan.log.add(java.time.Instant.now() + " band done: " + join.shaped.get() + " chunks joined this run, " + join.blocks.get() + " blocks changed");
            saveQuietly(plan);
            plugin.getLogger().info("Vystorm Worlds: the new land of " + world.getName() + " is joined to the old land (" + join.shaped.get() + " chunks, "
                    + join.nanos.get() / 1_000_000 + " ms on the main thread" + (join.shaped.get() == 0 ? "; its chunks were made before or joined by another change of the same start" : "") + "). The world needs no plugin for this any more.");
        }));
    }

    /** The land within {@link SwitchPlan#from} blocks is generated with the old generator before the change. */
    public void startPregen(World world, SwitchPlan plan) {
        List<long[]> chunks = new ArrayList<>();
        int cx0 = plan.centerX >> 4, cz0 = plan.centerZ >> 4;
        for (int r = 0; r < plan.rings(); r++) {
            for (int dx = -r; dx <= r; dx++) for (int dz = -r; dz <= r; dz++) {
                if (Math.max(Math.abs(dx), Math.abs(dz)) != r) continue;
                if (plan.inside(cx0 + dx, cz0 + dz)) chunks.add(new long[] {cx0 + dx, cz0 + dz});
            }
        }
        plugin.getLogger().info("Vystorm Worlds: generating the land of " + world.getName() + " within " + plan.from + " blocks (" + chunks.size() + " chunks) before its generator changes.");
        run(new Job("pregen", world, plan, chunks, () -> {
            plan.stage = SwitchPlan.Stage.RESTART;
            plan.log.add(java.time.Instant.now() + " land within " + plan.from + " blocks generated");
            applyGenerator.accept(plan);
            saveQuietly(plan);
            plugin.getLogger().info("Vystorm Worlds: the land of " + world.getName() + " within " + plan.from + " blocks is generated. Restart the server to change its generator.");
        }));
    }

    /**
     * The main world's terrain setting while the server runs: everything is saved first, then the file is written. The
     * server marks the setting as changed only when it loads the world, so it keeps the file from then on.
     */
    public void writeMain(SwitchPlan plan) {
        Bukkit.dispatchCommand(Bukkit.getConsoleSender(), "save-all flush");
        tasks().later(40L, () -> {
            try {
                Path file = GenSettings.file(plan.folder);
                if (file == null) { plugin.getLogger().warning("Vystorm Worlds: no terrain settings file in " + plan.folder); return; }
                boolean changed = GenSettings.write(file, plan.vanilla.settings);
                plugin.getLogger().info("Vystorm Worlds: terrain setting of " + plan.world + (changed ? " set to " : " is ") + plan.vanilla.settings + "; it applies at the next restart.");
            } catch (IOException failure) {
                plugin.getLogger().log(Level.SEVERE, "Vystorm Worlds: cannot write the terrain setting of " + plan.world, failure);
            }
        });
    }

    public void cancelJob(String world) { Job j = jobs.get(key(world)); if (j != null) j.cancel(); }
}
