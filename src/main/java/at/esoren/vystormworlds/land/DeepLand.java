package at.esoren.vystormworlds.land;

import java.io.File;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.ChunkSnapshot;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.block.data.BlockData;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.world.ChunkLoadEvent;
import org.bukkit.event.world.WorldLoadEvent;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitTask;

/**
 * A deeper overworld at run time (1.25.0, "extend down"): fills the chunks that existed before the change below their
 * old bottom, and keeps the deep caves of new chunks open.
 *
 * <p>The chunks that existed are read once from the region files at the start that applies the new height (before the
 * worlds load, so they are exactly the old chunks). Each one is filled once: when it loads, and by a background job
 * nearest the spawn first. A chunk PDC mark ({@code vystormworlds:deep-fill} = the new bottom) keeps anything from
 * running twice. The underground comes from the world's own generator where it can be asked: a hidden copy of the world
 * (same seed, same vanilla terrain, the same new height) generates the chunk, and its rows below the old bottom are
 * copied with their biomes, ores, caves and spawners. Otherwise Worlds makes its own (see {@link DeepColumn#own}).</p>
 *
 * <p>A higher top (1.27.0, "extend up") needs no blocks: the server keeps every saved section where it was and the new
 * rows above the old top are open sky. Only their biome is wrong, because the server gives sections that were never
 * saved the plains biome; the same job copies the biome of each column's old top upward (as vanilla did when 1.18 raised
 * the top of old worlds). Its chunk mark is {@code vystormworlds:deep-top} = the new top.</p>
 */
public final class DeepLand implements Listener {
    /** names of the hidden copies start with this; Worlds never lists or adopts such worlds */
    public static final String TWIN_PREFIX = "vwdeep_";
    static final String LAND_FILE = "old-land.bin.gz";
    /** chunks the background job asks for at the same time */
    static final int IN_FLIGHT = 8;
    /** main thread time the job may use per tick */
    static final long TICK_BUDGET_NANOS = 15_000_000L;

    /** How the plugin side loads chunks (asynchronously where the server can) and makes the hidden copies. */
    public interface Host {
        CompletableFuture<Chunk> chunk(World world, int cx, int cz);
        /** the hidden copy of a world for the GENERATOR way, created if needed; null if it cannot be made */
        World twin(DeepPlan.Entry entry);
        /** unloads and deletes a hidden copy */
        void dropTwin(World twin);
    }

    private final Plugin plugin;
    private Vystorm.vystorm_core.schedule.TaskGroup tasks;

    /** Core's task group of this part (1.26.0: no Bukkit scheduler); made on first use. */
    private Vystorm.vystorm_core.schedule.TaskGroup tasks() {
        if (tasks == null) tasks = Vystorm.vystorm_core.schedule.TaskGroup.of(plugin, "deep-land");
        return tasks;
    }
    private final Host host;
    private final File root;
    private final NamespacedKey mark, markTop;
    private final Map<String, OldLand> lands = new HashMap<>();
    private final Map<String, Job> jobs = new HashMap<>();
    private DeepPlan plan;
    public final AtomicLong filled = new AtomicLong(), fillNanos = new AtomicLong(), drained = new AtomicLong(), drainNanos = new AtomicLong();

    public DeepLand(Plugin plugin, Host host) {
        this.plugin = plugin;
        this.host = host;
        this.root = new File(plugin.getDataFolder(), "deep");
        this.mark = new NamespacedKey(plugin, "deep-fill");
        this.markTop = new NamespacedKey(plugin, "deep-top");
    }

    public static boolean twin(String worldName) { return worldName != null && worldName.toLowerCase(Locale.ROOT).startsWith(TWIN_PREFIX); }

    public File root() { return root; }

    public DeepPlan plan() {
        if (plan != null) return plan;
        File f = DeepPlan.file(root);
        if (!f.isFile()) return null;
        try { plan = DeepPlan.read(f); }
        catch (IOException bad) { plugin.getLogger().warning("Cannot read " + f + ": " + bad.getMessage()); }
        return plan;
    }

    /** Stores a new plan (an older one is moved aside first). */
    public void save(DeepPlan p, boolean fresh) throws IOException {
        File file = DeepPlan.file(root);
        if (fresh && file.isFile()) {
            File old = new File(root, ".old/plan-" + System.currentTimeMillis() + ".yml");
            old.getParentFile().mkdirs();
            java.nio.file.Files.move(file.toPath(), old.toPath());
        }
        p.write(file);
        plan = p;
    }

    /** one writer for the plan file, so the main thread never waits for the disk and writes stay in order */
    private final java.util.concurrent.ExecutorService writer = java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "VystormWorlds deep plan");
        t.setDaemon(true);
        return t;
    });

    private void saveQuietly() {
        if (plan == null) return;
        String text = plan.text();
        File file = DeepPlan.file(root);
        writer.execute(() -> {
            try { DeepPlan.writeText(file, text); }
            catch (IOException bad) { plugin.getLogger().warning("Vystorm Worlds: cannot save " + file + ": " + bad.getMessage()); }
        });
    }

    private static String key(String world) { return world.toLowerCase(Locale.ROOT); }

    // ------------------------------------------------------------------------------------------ at server start

    /**
     * Before the worlds load: every world waiting for this start gets its old chunks read from the region files. The
     * data pack with the new height was written in the run before, so the server applies it in this start.
     */
    public static void atStart(File dataFolder, Logger log) {
        File root = new File(dataFolder, "deep");
        File file = DeepPlan.file(root);
        if (!file.isFile()) return;
        try {
            DeepPlan p = DeepPlan.read(file);
            boolean changed = false;
            if (p.tall) { // the pack with taller terrain is in effect from this start: it fades out at zone edges
                java.util.Map<String, String> settings = new java.util.HashMap<>();
                for (DeepPlan.Entry e : p.worlds.values()) settings.put(e.world, e.settings);
                TallFade.activate(p.newMin, p.newTop, settings, TallFade.beforeTallFolder(dataFolder));
            }
            if (p.worlds.values().stream().anyMatch(e -> e.stage != DeepPlan.Stage.DONE)) LogQuiet.install(log);
            for (DeepPlan.Entry e : p.worlds.values()) {
                if (e.stage != DeepPlan.Stage.RESTART) continue;
                long start = System.nanoTime();
                File region = e.folder.resolve("region").toFile();
                OldLand.Builder builder = new OldLand.Builder();
                int seen = region.isDirectory() ? RegionScan.scan(region, builder) : 0;
                OldLand land = builder.build();
                File dir = new File(root, key(e.world));
                dir.mkdirs();
                land.write(new File(dir, LAND_FILE));
                e.stage = p.down() || p.up() ? DeepPlan.Stage.FILL : DeepPlan.Stage.DONE; // taller terrain alone fills nothing
                e.total = land.chunkCount();
                e.progress = 0;
                if (p.tall && !p.tallBefore) prepareTallJoin(dataFolder, p, e, log);
                p.log.add(java.time.Instant.now() + " " + e.world + ": " + land.chunkCount() + " old chunks to fill (" + seen + " in the region files)");
                if (!p.down() && !p.up()) log.info("Vystorm Worlds: " + e.world + " keeps its height y " + p.newMin + ".." + p.newTop + "; its " + land.chunkCount()
                        + " existing chunks stay as they are (read in " + (System.nanoTime() - start) / 1_000_000 + " ms).");
                else log.info("Vystorm Worlds: " + e.world + " gets the height y " + p.newMin + ".." + p.newTop + " (was y " + p.oldMin + ".." + p.top + "); its "
                        + land.chunkCount() + " existing chunks are " + (p.down() ? "filled below their old bottom" : "") + (p.down() && p.up() ? " and " : "")
                        + (p.up() ? "given their biome above their old top" : "") + " (read in " + (System.nanoTime() - start) / 1_000_000 + " ms).");
                changed = true;
            }
            if (changed) p.write(file);
        } catch (IOException | RuntimeException failure) {
            log.log(Level.SEVERE, "Vystorm Worlds: the deeper overworld could not be prepared; the old chunks stay as they are for now", failure);
        }
    }

    /** the plans folder of the joins to existing land (ExistingLand.FOLDER): its LandSwitch runs the join */
    static final String JOIN_FOLDER = "existing-land";
    /** blocks over which taller peaks rise from the old land to their full height */
    public static final int TALL_BAND = 128;

    /**
     * 1.28.0: taller terrain is switched on. New vanilla land is the same as before below {@link DeepPack#TALL_FROM};
     * where it rises above, it is brought down to the old height next to the land that exists and grows to its full
     * height over {@link #TALL_BAND} blocks. Only worlds whose land comes from the vanilla generator: a generator plugin
     * makes its own land and is left alone.
     */
    static void prepareTallJoin(File dataFolder, DeepPlan p, DeepPlan.Entry e, Logger log) {
        if (e.way != DeepPlan.Way.GENERATOR && !e.vanillaZones) {
            log.info("Vystorm Worlds: " + e.world + " gets its land from a generator plugin; taller vanilla terrain does not change it, nothing is joined.");
            return;
        }
        DeepPack.TallShape shape = DeepPack.tallShape(e.settings, p.newTop);
        String note = "taller vanilla terrain (top y " + p.newTop + "): land above y " + shape.from() + " grows " + shape.stretch() + " times";
        try {
            SwitchPlan plan = LandSwitch.prepareJoin(dataFolder, JOIN_FOLDER, e.world, e.folder, TALL_BAND, SwitchPlan.TALL, "tall terrain, top " + p.newTop,
                    SwitchPlan.Stage.JOIN, note, log);
            if (plan == null) return;
            plan.tallFrom = shape.from();
            plan.tallStretch = shape.stretch();
            plan.write(SwitchPlan.file(new File(dataFolder, JOIN_FOLDER), e.world));
            log.info("Vystorm Worlds: " + e.world + ": " + note + "; new peaks next to the existing land rise from its height over " + TALL_BAND + " blocks"
                    + (e.vanillaZones ? " (only its vanilla land; zones of generator plugins keep their own)." : "."));
        } catch (IOException | RuntimeException failure) {
            log.log(Level.SEVERE, "Vystorm Worlds: the land of " + e.world + " could not be written down for taller terrain; new peaks next to it may end in a wall", failure);
        }
    }

    // ------------------------------------------------------------------------------------------ while running

    public void start() {
        Bukkit.getPluginManager().registerEvents(this, plugin);
        for (World w : Bukkit.getWorlds()) attach(w);
    }

    public void stop() {
        for (Job j : new ArrayList<>(jobs.values())) { j.entry.progress = j.safeProgress(); j.cancel(); }
        jobs.clear();
        saveQuietly();
        writer.shutdown();
        try { writer.awaitTermination(20, java.util.concurrent.TimeUnit.SECONDS); } catch (InterruptedException stop) { Thread.currentThread().interrupt(); }
    }

    @EventHandler
    public void worldLoad(WorldLoadEvent event) { attach(event.getWorld()); }

    /** the plan entry of a world whose new height is in force, else null */
    DeepPlan.Entry active(World world) {
        DeepPlan p = plan();
        if (p == null || twin(world.getName())) return null;
        DeepPlan.Entry e = p.entry(world.getName());
        if (e == null || e.stage == DeepPlan.Stage.RESTART) return null;
        return inForce(world, p) ? e : null;
    }

    /** whether the world already has the plan's new height */
    static boolean inForce(World world, DeepPlan p) { return world.getMinHeight() == p.newMin && world.getMaxHeight() == p.newTop; }

    private void attach(World world) {
        DeepPlan p = plan();
        if (p == null || twin(world.getName())) return;
        DeepPlan.Entry e = p.entry(world.getName());
        if (e == null || e.stage != DeepPlan.Stage.FILL) return;
        if (!inForce(world, p)) {
            plugin.getLogger().severe("Vystorm Worlds: " + world.getName() + " has the height y " + world.getMinHeight() + ".." + world.getMaxHeight() + ", not y " + p.newMin + ".." + p.newTop
                    + ": the data pack " + "vystormworlds" + " is not active. Its old chunks are not filled; check /datapack list and restart.");
            return;
        }
        OldLand land = land(e);
        if (land == null) return;
        if (!jobs.containsKey(key(world.getName()))) startJob(world, e, land);
    }

    OldLand land(DeepPlan.Entry e) {
        OldLand land = lands.get(key(e.world));
        if (land != null) return land;
        File f = new File(new File(root, key(e.world)), LAND_FILE);
        if (!f.isFile()) return null;
        try { land = OldLand.read(f); }
        catch (IOException bad) { plugin.getLogger().warning("Vystorm Worlds: old chunks of " + e.world + " unreadable: " + bad.getMessage()); return null; }
        lands.put(key(e.world), land);
        return land;
    }

    public boolean done(Chunk chunk) {
        if (plan == null) return false;
        if (plan.down()) {
            Integer v = chunk.getPersistentDataContainer().get(mark, PersistentDataType.INTEGER);
            if (v == null || v > plan.newMin) return false;
        }
        if (plan.up()) {
            Integer v = chunk.getPersistentDataContainer().get(markTop, PersistentDataType.INTEGER);
            if (v == null || v < plan.newTop) return false;
        }
        return plan.down() || plan.up();
    }

    private void markDone(Chunk chunk) {
        if (plan.down()) chunk.getPersistentDataContainer().set(mark, PersistentDataType.INTEGER, plan.newMin);
        if (plan.up()) chunk.getPersistentDataContainer().set(markTop, PersistentDataType.INTEGER, plan.newTop);
    }

    /** Old chunks are filled when they load; new chunks of a vanilla world get their deep caves drained of lava. */
    @EventHandler(priority = EventPriority.LOWEST)
    public void chunkLoad(ChunkLoadEvent event) {
        World world = event.getWorld();
        DeepPlan.Entry e = active(world);
        if (e == null) return;
        Chunk chunk = event.getChunk();
        OldLand land = land(e);
        boolean old = land != null && land.isOld(chunk.getX(), chunk.getZ());
        if (old) {
            if (done(chunk)) return;
            Job job = jobs.get(key(world.getName()));
            if (job != null) job.urgent(chunk.getX(), chunk.getZ());
            return;
        }
        if (!event.isNewChunk() || !plan.down() || done(chunk)) return; // a new chunk is made at the new height from the start
        try {
            if (e.way == DeepPlan.Way.GENERATOR) { if (drainLava()) drainNew(chunk); }
            else if (ownUnderground()) fillNew(chunk);
        }
        catch (RuntimeException failure) { plugin.getLogger().log(Level.WARNING, "Vystorm Worlds: deep caves of chunk " + chunk.getX() + " " + chunk.getZ() + " failed", failure); }
    }

    /** {@code deep-height.drain-lava}: new vanilla chunks get their deep caves open, lava only near the bottom */
    boolean drainLava() { return plugin.getConfig().getBoolean("deep-height.drain-lava", true); }

    /** {@code deep-height.own-underground-new}: new chunks of plugin generators that end at the old bottom get Worlds' underground */
    boolean ownUnderground() { return plugin.getConfig().getBoolean("deep-height.own-underground-new", true); }

    public final AtomicLong filledNew = new AtomicLong();

    /**
     * A new chunk of a generator that still ends at the old bottom (a plugin generator, the cave preset): the columns
     * that stand on the old bottom with nothing below get Worlds' own underground, as old chunks do. Worked out off the
     * main thread; columns the generator filled itself stay as they are.
     */
    void fillNew(Chunk chunk) {
        DeepPlan p = plan;
        World world = chunk.getWorld();
        int cx = chunk.getX(), cz = chunk.getZ(), newMin = p.newMin, oldMin = p.oldMin;
        ChunkSnapshot snap = chunk.getChunkSnapshot(false, true, false);
        long seed = world.getSeed();
        tasks().async(() -> {
            Prepared work;
            try { work = emptyBelowOnly(snap, prepare(snap, null, seed, cx, cz, newMin, oldMin), newMin, oldMin); }
            catch (RuntimeException bad) { plugin.getLogger().log(Level.WARNING, "Vystorm Worlds: deep fill of new chunk " + cx + " " + cz + " failed", bad); return; }
            if (work.at().length == 0) return;
            tasks().now(() -> {
                if (!world.isChunkLoaded(cx, cz)) { // gone meanwhile: loaded once more for the block work
                    host.chunk(world, cx, cz).whenComplete((again, gone) -> tasks().now(() -> {
                        if (again != null && apply(again, work, List.of())) filledNew.incrementAndGet();
                    }));
                    return;
                }
                if (apply(world.getChunkAt(cx, cz), work, List.of())) filledNew.incrementAndGet();
            });
        });
    }

    /** keeps only the work of columns whose rows below the old bottom are all air in {@code snap} */
    static Prepared emptyBelowOnly(ChunkSnapshot snap, Prepared work, int newMin, int oldMin) {
        boolean[] empty = new boolean[256];
        for (int lz = 0; lz < 16; lz++) for (int lx = 0; lx < 16; lx++) {
            boolean e = true;
            for (int y = newMin; y < oldMin && e; y++) e = snap.getBlockType(lx, y, lz).isAir();
            empty[lz << 4 | lx] = e;
        }
        int n = 0;
        int[] at = new int[work.at().length];
        BlockData[] blocks = new BlockData[at.length];
        for (int i = 0; i < at.length; i++) {
            int q = work.at()[i];
            if (!empty[(q >> 4 & 15) << 4 | q & 15]) continue;
            at[n] = q; blocks[n++] = work.blocks()[i];
        }
        List<Integer> biomeAt = new ArrayList<>();
        List<org.bukkit.block.Biome> biomes = new ArrayList<>();
        for (int i = 0; i < work.biomeAt().length; i++) {
            int q = work.biomeAt()[i];
            if (!empty[(q >> 4 & 15) << 4 | q & 15]) continue;
            biomeAt.add(q); biomes.add(work.biomes()[i]);
        }
        return new Prepared(java.util.Arrays.copyOf(at, n), java.util.Arrays.copyOf(blocks, n),
                biomeAt.stream().mapToInt(Integer::intValue).toArray(), biomes.toArray(new org.bukkit.block.Biome[0]));
    }

    /** The lava rule on a new chunk: its deep caves are open like vanilla caves, lava only near the bottom. */
    void drainNew(Chunk chunk) {
        long start = System.nanoTime();
        DeepPlan p = plan;
        int from = p.newMin, to = p.oldMin + 1;
        ChunkSnapshot snap = chunk.getChunkSnapshot(false, false, false);
        Ids ids = new Ids();
        short[] col = new short[to - from];
        for (int lz = 0; lz < 16; lz++) for (int lx = 0; lx < 16; lx++) {
            boolean lava = false;
            for (int y = from; y < to; y++) { short id = ids.id(snap.getBlockData(lx, y, lz)); col[y - from] = id; lava |= ids.kind(id) == DeepColumn.Kind.LAVA; }
            if (!lava) continue;
            short[] before = col.clone();
            if (DeepColumn.drain(col, from, p.newMin, p.oldMin, ids) == 0) continue;
            for (int i = 0; i < col.length; i++) if (col[i] != before[i]) chunk.getBlock(lx, from + i, lz).setBlockData(ids.data(col[i]), false);
        }
        markDone(chunk);
        drained.incrementAndGet();
        drainNanos.addAndGet(System.nanoTime() - start);
    }

    /** The work for one old chunk, worked out off the main thread from snapshots: blocks and biomes to set. */
    record Prepared(int[] at, BlockData[] blocks, int[] biomeAt, org.bukkit.block.Biome[] biomes) {
        static final Prepared NOTHING = new Prepared(new int[0], new BlockData[0], new int[0], new org.bukkit.block.Biome[0]);
    }

    /** packs a position in the chunk: x | z << 4 | (y - newMin) << 8 */
    static int pack(int lx, int row, int lz) { return lx | lz << 4 | row << 8; }

    /**
     * Works out the fill of one old chunk (any thread). {@code fresh} is the same chunk of the hidden copy (GENERATOR
     * way); without it Worlds' own underground is made from {@code seed}.
     */
    static Prepared prepare(ChunkSnapshot old, ChunkSnapshot fresh, long seed, int cx, int cz, int newMin, int oldMin) {
        return prepare(old, fresh, seed, cx, cz, newMin, oldMin, 0, 0, true);
    }

    /**
     * The whole work for one old chunk: the underground below {@code oldMin} (if {@code below} and the bottom went down)
     * and the biomes from {@code oldTop} up to {@code newTop} (if the top went up), both packed from {@code newMin}.
     */
    static Prepared prepare(ChunkSnapshot old, ChunkSnapshot fresh, long seed, int cx, int cz, int newMin, int oldMin, int oldTop, int newTop, boolean below) {
        Prepared down = below && newMin < oldMin ? prepareBelow(old, fresh, seed, cx, cz, newMin, oldMin) : Prepared.NOTHING;
        if (newTop <= oldTop) return down;
        List<Integer> biomeAt = new ArrayList<>();
        List<org.bukkit.block.Biome> biomes = new ArrayList<>();
        for (int i = 0; i < down.biomeAt().length; i++) { biomeAt.add(down.biomeAt()[i]); biomes.add(down.biomes()[i]); }
        sky(newMin, oldTop, newTop, (lx, lz) -> old.getBiome(lx, oldTop - 1, lz), biomeAt, biomes);
        return new Prepared(down.at(), down.blocks(), biomeAt.stream().mapToInt(Integer::intValue).toArray(), biomes.toArray(new org.bukkit.block.Biome[0]));
    }

    /** the biome cells from {@code oldTop} up to {@code newTop}: each 4x4 column gets {@code topOf(lx, lz)}, its biome at the old top */
    static <B> void sky(int newMin, int oldTop, int newTop, java.util.function.BiFunction<Integer, Integer, B> topOf, List<Integer> at, List<B> out) {
        for (int lz = 0; lz < 16; lz += 4) for (int lx = 0; lx < 16; lx += 4) {
            B top = topOf.apply(lx, lz);
            if (top == null) continue;
            for (int y = oldTop; y < newTop; y += 4) {
                at.add(pack(lx, y - newMin, lz));
                out.add(top);
            }
        }
    }

    private static Prepared prepareBelow(ChunkSnapshot old, ChunkSnapshot fresh, long seed, int cx, int cz, int newMin, int oldMin) {
        int n = oldMin - newMin + DeepColumn.OLD_ROWS;
        Ids ids = new Ids();
        short[][] own = fresh == null ? DeepColumn.own(seed, cx, cz, newMin, oldMin, ids) : null;
        short[] oldRows = new short[DeepColumn.OLD_ROWS], freshRows = new short[n];
        int[] at = new int[256 * n];
        short[] put = new short[256 * n];
        int count = 0;
        boolean[] grounded = new boolean[256];
        for (int lz = 0; lz < 16; lz++) for (int lx = 0; lx < 16; lx++) {
            for (int i = 0; i < DeepColumn.OLD_ROWS; i++) oldRows[i] = ids.id(old.getBlockData(lx, oldMin + i, lz));
            if (!DeepColumn.grounded(oldRows, ids)) continue;
            grounded[lz << 4 | lx] = true;
            if (fresh != null) for (int i = 0; i < n; i++) freshRows[i] = ids.id(fresh.getBlockData(lx, newMin + i, lz));
            else System.arraycopy(own[lz << 4 | lx], 0, freshRows, 0, n);
            short[] out = DeepColumn.join(freshRows, oldRows, newMin, oldMin, ids);
            for (int i = 0; i < n; i++) {
                int y = newMin + i;
                short now = y < oldMin ? ids.air() : oldRows[y - oldMin];
                if (out[i] == now) continue;
                at[count] = pack(lx, i, lz);
                put[count++] = out[i];
            }
        }
        BlockData[] blocks = new BlockData[count];
        for (int i = 0; i < count; i++) blocks[i] = ids.data(put[i]);
        // biomes below the old bottom: the hidden copy's (cave biomes), else the biome at the old bottom of the column
        List<Integer> biomeAt = new ArrayList<>();
        List<org.bukkit.block.Biome> biomes = new ArrayList<>();
        for (int lz = 0; lz < 16; lz += 4) for (int lx = 0; lx < 16; lx += 4) {
            if (!grounded[lz << 4 | lx] && !grounded[(lz + 2) << 4 | lx + 2]) continue;
            org.bukkit.block.Biome bottom = old.getBiome(lx, oldMin, lz);
            for (int y = newMin; y < oldMin; y += 4) {
                org.bukkit.block.Biome b = fresh != null ? fresh.getBiome(lx, y, lz) : bottom;
                if (b == null) continue;
                biomeAt.add(pack(lx, y - newMin, lz));
                biomes.add(b);
            }
        }
        return new Prepared(java.util.Arrays.copyOf(at, count), blocks, biomeAt.stream().mapToInt(Integer::intValue).toArray(), biomes.toArray(new org.bukkit.block.Biome[0]));
    }

    /** Sets a prepared fill (main thread); false if the chunk was done already. */
    boolean apply(Chunk chunk, Prepared work, List<Tile> tiles) {
        if (done(chunk)) return false;
        long start = System.nanoTime();
        int newMin = plan.newMin, oldMin = plan.oldMin;
        for (int i = 0; i < work.at().length; i++) {
            int p = work.at()[i];
            chunk.getBlock(p & 15, newMin + (p >> 8), p >> 4 & 15).setBlockData(work.blocks()[i], false);
        }
        World world = chunk.getWorld();
        int bx = chunk.getX() << 4, bz = chunk.getZ() << 4;
        for (int i = 0; i < work.biomeAt().length; i++) {
            int p = work.biomeAt()[i];
            world.setBiome(bx + (p & 15), newMin + (p >> 8), bz + (p >> 4 & 15), work.biomes()[i]);
        }
        copyTiles(chunk, tiles);
        markDone(chunk);
        filled.incrementAndGet();
        fillNanos.addAndGet(System.nanoTime() - start);
        return true;
    }

    /** a spawner or loot container of the copy below the old bottom (mineshafts, dungeons): its mob or loot table */
    record Tile(int x, int y, int z, org.bukkit.Material type, org.bukkit.entity.EntityType mob, org.bukkit.loot.LootTable loot, long seed) {}

    /** reads the tiles of the copied rows while the copy's chunk is loaded (main thread) */
    private static List<Tile> tiles(Chunk twin, int oldMin) {
        List<Tile> out = new ArrayList<>();
        if (twin == null) return out;
        for (BlockState s : twin.getTileEntities()) {
            if (s.getY() >= oldMin) continue;
            org.bukkit.entity.EntityType mob = s instanceof org.bukkit.block.CreatureSpawner from ? from.getSpawnedType() : null;
            org.bukkit.loot.LootTable loot = s instanceof org.bukkit.loot.Lootable from ? from.getLootTable() : null;
            long seed = s instanceof org.bukkit.loot.Lootable from ? from.getSeed() : 0;
            if (mob != null || loot != null) out.add(new Tile(s.getX() & 15, s.getY(), s.getZ() & 15, s.getType(), mob, loot, seed));
        }
        return out;
    }

    private static void copyTiles(Chunk chunk, List<Tile> tiles) {
        for (Tile t : tiles) {
            Block to = chunk.getBlock(t.x(), t.y(), t.z());
            if (to.getType() != t.type()) continue;
            BlockState target = to.getState();
            boolean update = false;
            if (t.mob() != null && target instanceof org.bukkit.block.CreatureSpawner into) { into.setSpawnedType(t.mob()); update = true; }
            if (t.loot() != null && target instanceof org.bukkit.loot.Lootable into) { into.setLootTable(t.loot()); into.setSeed(t.seed()); update = true; }
            if (update) target.update(true, false);
        }
    }

    // ------------------------------------------------------------------------------------------ status

    public String status(String world) {
        Job j = jobs.get(key(world));
        return j == null ? "" : j.done + "/" + j.total;
    }

    // ------------------------------------------------------------------------------------------ the job

    private void startJob(World world, DeepPlan.Entry e, OldLand land) {
        var spawn = world.getSpawnLocation();
        List<long[]> list = new ArrayList<>();
        for (long k : land.keys()) list.add(new long[] {OldLand.keyX(k), OldLand.keyZ(k)});
        int sx = spawn.getBlockX() >> 4, sz = spawn.getBlockZ() >> 4;
        list.sort(java.util.Comparator.comparingLong(c -> (c[0] - sx) * (c[0] - sx) + (c[1] - sz) * (c[1] - sz)));
        World twin = null;
        if (e.way == DeepPlan.Way.GENERATOR && plan.down()) { // a higher top alone needs no copy
            twin = host.twin(e);
            if (twin == null || twin.getMinHeight() != plan.newMin) {
                plugin.getLogger().warning("Vystorm Worlds: the generator of " + world.getName() + " cannot be asked for the deep rows"
                        + (twin == null ? "" : " (its copy starts at y " + twin.getMinHeight() + ")") + "; Worlds fills them with its own underground.");
                if (twin != null) host.dropTwin(twin);
                twin = null;
                e.way = DeepPlan.Way.OWN;
                saveQuietly();
            }
        }
        Job job = new Job(world, twin, e, list);
        jobs.put(key(world.getName()), job);
        String below = !plan.down() ? "" : "below y " + plan.oldMin + " (" + (twin != null ? "from the world's generator" : e.way == DeepPlan.Way.NONE ? "nothing to fill" : "Worlds' own underground") + ")";
        String above = !plan.up() ? "" : "biomes from y " + plan.top + " up to y " + plan.newTop;
        plugin.getLogger().info("Vystorm Worlds: finishing " + list.size() + " old chunks of " + world.getName() + ": " + below + (below.isEmpty() || above.isEmpty() ? "" : ", ")
                + above + "; nearest to the spawn first.");
        job.task = tasks().timer(20L, 1L, job::tick);
    }

    private final class Job {
        final World world, twin;
        final DeepPlan.Entry entry;
        final List<long[]> chunks;
        final Deque<long[]> urgent = new ArrayDeque<>();
        final Set<Long> busy = new HashSet<>();
        final Deque<Runnable> ready = new ArrayDeque<>();
        int next, inFlight;
        long done, total, lastSave = System.currentTimeMillis(), started = System.nanoTime();
        BukkitTask task;

        Job(World world, World twin, DeepPlan.Entry entry, List<long[]> chunks) {
            this.world = world; this.twin = twin; this.entry = entry; this.chunks = chunks;
            this.total = chunks.size();
            this.next = (int) Math.min(entry.progress, total);
            this.done = next;
        }

        /** every chunk of the list before this index is done (the ones in work may still be open) */
        long safeProgress() { return Math.max(0, next - inFlight); }

        /** chunks done in this run (from the list or because they loaded) */
        final Set<Long> handled = new HashSet<>();
        final Set<Long> waiting = new HashSet<>();

        void urgent(int cx, int cz) {
            long k = OldLand.key(cx, cz);
            if (!busy.contains(k) && !handled.contains(k) && waiting.add(k)) urgent.addLast(new long[] {cx, cz});
        }

        void tick() {
            if (!Bukkit.getWorlds().contains(world)) { cancel(); return; }
            long start = System.nanoTime();
            while (!ready.isEmpty() && System.nanoTime() - start < TICK_BUDGET_NANOS) ready.pollFirst().run();
            while (inFlight < IN_FLIGHT && (!urgent.isEmpty() || next < total)) {
                long[] c = !urgent.isEmpty() ? urgent.pollFirst() : chunks.get(next++);
                long k = OldLand.key((int) c[0], (int) c[1]);
                waiting.remove(k);
                if (handled.contains(k)) continue;
                request((int) c[0], (int) c[1]);
            }
            if (next >= total && urgent.isEmpty() && inFlight == 0 && ready.isEmpty()) { finish(); return; }
            if (System.currentTimeMillis() - lastSave > 15_000) {
                lastSave = System.currentTimeMillis();
                entry.progress = safeProgress();
                saveQuietly();
            }
        }

        /**
         * Loads the old chunk (and the copy's chunk), takes snapshots, works out the fill off the main thread and
         * queues the block work for a tick with time left. No chunk is held loaded meanwhile (a plugin ticket would
         * load the chunks around it too); if it was unloaded, it is loaded again for the block work.
         */
        private void request(int cx, int cz) {
            long k = OldLand.key(cx, cz);
            if (!busy.add(k)) return;
            inFlight++;
            CompletableFuture<Chunk> real = host.chunk(world, cx, cz);
            CompletableFuture<Chunk> copy = twin == null ? CompletableFuture.completedFuture(null) : host.chunk(twin, cx, cz);
            real.thenCombine(copy, (a, b) -> new Chunk[] {a, b}).whenComplete((pair, failure) -> tasks().now(() -> {
                if (failure != null || pair == null || pair[0] == null) {
                    finished(k);
                    plugin.getLogger().warning("Vystorm Worlds: chunk " + cx + " " + cz + " of " + world.getName() + " could not be loaded for its deep fill: " + failure);
                    return;
                }
                Chunk chunk = pair[0], other = pair[1];
                if (done(chunk) || entry.way == DeepPlan.Way.NONE && !plan.up()) {
                    if (!done(chunk)) markDone(chunk);
                    finished(k);
                    return;
                }
                ChunkSnapshot old = chunk.getChunkSnapshot(false, true, false), fresh = other == null ? null : other.getChunkSnapshot(false, true, false);
                List<Tile> tiles = tiles(other, plan.oldMin);
                if (other != null) twin.unloadChunkRequest(cx, cz);
                long seed = world.getSeed();
                int newMin = plan.newMin, oldMin = plan.oldMin, oldTop = plan.top, newTop = plan.newTop;
                boolean below = entry.way != DeepPlan.Way.NONE;
                tasks().async(() -> {
                    Prepared work;
                    try { work = prepare(old, fresh, seed, cx, cz, newMin, oldMin, oldTop, newTop, below); }
                    catch (RuntimeException bad) {
                        plugin.getLogger().log(Level.WARNING, "Vystorm Worlds: deep fill of chunk " + cx + " " + cz + " failed", bad);
                        work = null;
                    }
                    Prepared result = work;
                    tasks().now(() -> ready.addLast(() -> {
                        if (result == null) { finished(k); return; }
                        if (world.isChunkLoaded(cx, cz)) { place(k, world.getChunkAt(cx, cz), result, tiles); return; }
                        host.chunk(world, cx, cz).whenComplete((again, gone) -> tasks().now(() -> {
                            if (again == null) { finished(k); return; }
                            place(k, again, result, tiles);
                        }));
                    }));
                });
            }));
        }

        private void place(long k, Chunk chunk, Prepared work, List<Tile> tiles) {
            try { if (apply(chunk, work, tiles)) entry.filled++; }
            catch (RuntimeException bad) { plugin.getLogger().log(Level.WARNING, "Vystorm Worlds: deep fill of chunk " + chunk.getX() + " " + chunk.getZ() + " failed", bad); }
            finally { finished(k); }
        }

        private void finished(long k) {
            inFlight--;
            busy.remove(k);
            if (handled.add(k)) done++;
        }

        void finish() {
            cancel();
            entry.stage = DeepPlan.Stage.DONE;
            entry.progress = total;
            plan.log.add(java.time.Instant.now() + " " + world.getName() + ": " + entry.filled + " old chunks filled (" + entry.way.name().toLowerCase(Locale.ROOT) + ")");
            saveQuietly();
            if (twin != null) host.dropTwin(twin);
            plugin.getLogger().info("Vystorm Worlds: the old chunks of " + world.getName() + " are done for the height y " + plan.newMin + ".." + plan.newTop + " (" + entry.filled + " chunks, "
                    + fillNanos.get() / 1_000_000 + " ms on the main thread, " + (System.nanoTime() - started) / 1_000_000_000 + " s"
                    + (LogQuiet.hidden() > 0 ? ", " + LogQuiet.hidden() + " server notes 'Ignoring heightmap data' hidden: the server rebuilt those height maps" : "") + ").");
        }

        void cancel() {
            if (task != null) task.cancel();
            jobs.remove(key(world.getName()), this);
        }
    }

    // ------------------------------------------------------------------------------------------ block ids

    /** block ids of one chunk job; 0 = air */
    static final class Ids implements DeepColumn.Rock {
        private final List<BlockData> data = new ArrayList<>();
        private final List<DeepColumn.Kind> kinds = new ArrayList<>();
        private final Map<BlockData, Short> index = new HashMap<>();
        private final short air, deepslate, bedrock, lava, tuff;
        private final short[] ores;
        private static final Material[] ORES = {Material.DEEPSLATE_IRON_ORE, Material.DEEPSLATE_GOLD_ORE, Material.DEEPSLATE_REDSTONE_ORE,
                Material.DEEPSLATE_DIAMOND_ORE, Material.DEEPSLATE_LAPIS_ORE, Material.DEEPSLATE_COPPER_ORE};

        Ids() {
            air = id(Material.CAVE_AIR.createBlockData());
            deepslate = id(Material.DEEPSLATE.createBlockData());
            bedrock = id(Material.BEDROCK.createBlockData());
            lava = id(Material.LAVA.createBlockData());
            tuff = id(Material.TUFF.createBlockData());
            ores = new short[ORES.length];
            for (int i = 0; i < ORES.length; i++) ores[i] = id(ORES[i].createBlockData());
        }

        short id(BlockData block) {
            Short known = index.get(block);
            if (known != null) return known;
            short n = (short) data.size();
            data.add(block);
            kinds.add(kindOf(block.getMaterial()));
            index.put(block, n);
            return n;
        }

        BlockData data(short id) { return data.get(id); }

        static DeepColumn.Kind kindOf(Material m) {
            if (m.isAir()) return DeepColumn.Kind.AIR;
            if (m == Material.LAVA) return DeepColumn.Kind.LAVA;
            if (m == Material.WATER) return DeepColumn.Kind.WATER;
            if (m == Material.BEDROCK) return DeepColumn.Kind.BEDROCK;
            return DeepColumn.Kind.SOLID;
        }

        @Override public DeepColumn.Kind kind(short id) { return kinds.get(id); }
        @Override public short air() { return air; }
        @Override public short deepslate() { return deepslate; }
        @Override public short bedrock() { return bedrock; }
        @Override public short lava() { return lava; }
        @Override public short tuff() { return tuff; }
        @Override public short ore(int which) { return ores[which]; }
    }
}
