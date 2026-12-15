package at.esoren.vystormworlds.zones;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;
import org.bukkit.HeightMap;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.data.BlockData;
import org.bukkit.generator.BiomeProvider;
import org.bukkit.generator.BlockPopulator;
import org.bukkit.generator.ChunkGenerator;
import org.bukkit.generator.WorldInfo;

/**
 * Several generators in one world. A chunk far from every edge is handed to its generator unchanged (or left to the
 * server for vanilla terrain). A chunk that touches a transition strip is built by every generator involved, each on
 * its own, and then joined by {@link EdgePainter}. That happens in the last terrain step (caves), when the server's
 * own terrain, surface and carvers are already in the chunk data.
 */
public final class ZoneGenerator extends ChunkGenerator {
    /** A generator taking part: {@code generator} null = the server's own terrain, {@code biomes} null = its own or vanilla. */
    public record Source(ChunkGenerator generator, BiomeProvider biomes) {
        boolean vanilla() { return generator == null; }
    }

    /** What one chunk is made of: the source at the bottom, then the edges that touch it, lowest zone first. */
    record Plan(int bottom, int[] edges) {
        boolean joined() { return edges.length > 0; }
    }

    private static final int WORLD = -1;

    private final ZoneSet set;
    private final Source world;
    private final List<Source> sources;
    private final ZoneBiomes biomes;
    private final Function<Material, BlockData> data;
    private final Function<String, BlockData> parsed;
    private volatile State state;
    /** Vanilla ground of chunks between their noise and their caves step. */
    private final Map<Long, EdgePainter.Ground> vanillaGround = new ConcurrentHashMap<>();
    private final AtomicLong joinedChunks = new AtomicLong(), joinedNanos = new AtomicLong();
    private final Map<ChunkGenerator, SlowTerrain> slow = new java.util.LinkedHashMap<>();
    private volatile Wait wait = Wait.NONE;

    /** @param sources one per zone of {@code set}, in its order */
    public ZoneGenerator(ZoneSet set, Source world, List<Source> sources) {
        this(set, world, sources, cached(Material::createBlockData), org.bukkit.Bukkit::createBlockData);
    }

    ZoneGenerator(ZoneSet set, Source world, List<Source> sources, Function<Material, BlockData> data, Function<String, BlockData> parsed) {
        if (sources.size() != set.zones().size()) throw new IllegalArgumentException("one generator per zone");
        this.set = set;
        this.world = world;
        this.sources = List.copyOf(sources);
        this.data = data;
        this.parsed = parsed;
        this.biomes = new ZoneBiomes(this);
        for (int i = WORLD; i < sources.size(); i++) {
            SlowTerrain terrain = SlowTerrain.of(source(i).generator());
            if (terrain != null) slow.put(source(i).generator(), terrain);
        }
    }

    /** Called in a chunk generation thread that has to wait for slow land. */
    public interface Wait {
        Wait NONE = (x, z, millis) -> true;

        /** @return false to stop waiting: the chunk then keeps the land of one side, without a joined edge */
        boolean on(int chunkX, int chunkZ, long millis);
    }

    public void onWait(Wait wait) { this.wait = wait; }

    /** Told (any thread) about a chunk that had to be made without its joined edge; {@link #rejoin} finishes it later. */
    public interface Unjoined { void made(int chunkX, int chunkZ); }

    private volatile Unjoined unjoined = (x, z) -> { };

    public void onUnjoined(Unjoined unjoined) { this.unjoined = unjoined; }

    private static Function<Material, BlockData> cached(Function<Material, BlockData> create) {
        Map<Material, BlockData> known = new ConcurrentHashMap<>();
        return material -> known.computeIfAbsent(material, create);
    }

    /** Whether this server has the calls needed for zones next to its own terrain. */
    public static boolean supported() { return VanillaTerrain.supported(); }

    public ZoneSet zones() { return set; }

    /** Edge chunks joined since the start, and milliseconds per chunk. */
    public long joined() { return joinedChunks.get(); }

    public double millisEach() { return joinedChunks.get() == 0 ? 0 : joinedNanos.get() / 1e6 / joinedChunks.get(); }

    Source source(int index) { return index == WORLD ? world : sources.get(index); }

    BlockData block(Material material) { return data.apply(material); }

    // ------------------------------------------------------------------ state per world

    /** Everything that needs the seed and the server's terrain, made on first use. */
    private final class State {
        final EdgeShape[] edges;
        final EdgePainter[] painters;
        final Heights[] heights;
        final Heights worldHeights;

        State(WorldInfo info) {
            boolean needsVanilla = world.vanilla() || sources.stream().anyMatch(Source::vanilla);
            VanillaTerrain vanilla = needsVanilla ? new VanillaTerrain(info) : null;
            int sea = vanilla != null ? vanilla.sea() : 63, n = sources.size();
            worldHeights = world.vanilla() ? vanilla : plugin(info, world.generator());
            heights = new Heights[n];
            edges = new EdgeShape[n];
            painters = new EdgePainter[n];
            BlockData fall = parsed.apply("minecraft:water[level=8]");
            for (int i = n - 1; i >= 0; i--) {
                heights[i] = source(i).vanilla() ? vanilla : plugin(info, source(i).generator());
                edges[i] = new EdgeShape(i, set, info.getSeed(), sea, i == n - 1 ? worldHeights : new Joined(this, i + 1), heights[i]);
                painters[i] = new EdgePainter(edges[i], ZoneNoise.hash(info.getSeed(), set.outline(i, info.getSeed()).id(), 0xB10C, 0), data, fall);
            }
        }

        Heights heights(int source) { return source == WORLD ? worldHeights : heights[source]; }

        private Heights plugin(WorldInfo info, ChunkGenerator generator) {
            return generator instanceof Roofed.Maker maker ? new RoofHeights(maker.roofed(info)) : new PluginHeights(info, generator);
        }
    }

    /** A land under a roof as the edges see it: the top of its lid, without the sky holes. */
    private record RoofHeights(Roofed roof) implements Heights {
        @Override public int floor(int x, int z) { return roof.roofTop(x, z); }
        @Override public int water(int x, int z) { return roof.roofTop(x, z); }
        @Override public Roofed roofed(int x, int z) { return roof; }
        @Override public boolean roofs() { return true; }
    }

    /** The world joined with the zones from {@code first} on, as the zones above them see it. */
    private final class Joined implements Heights {
        private final State state;
        private final int first;

        Joined(State state, int first) { this.state = state; this.first = first; }

        @Override public int floor(int x, int z) { return value(x, z, true); }
        @Override public int water(int x, int z) { return value(x, z, false); }

        @Override public Roofed roofed(int x, int z) {
            for (int i = first; i < state.edges.length; i++) {
                double s = state.edges[i].s(x, z);
                if (s <= -state.edges[i].half) continue;
                return s >= state.edges[i].half ? state.heights[i].roofed(x, z) : null;
            }
            return state.worldHeights.roofed(x, z);
        }

        @Override public boolean roofs() {
            for (int i = first; i < state.edges.length; i++) if (state.heights[i].roofs()) return true;
            return state.worldHeights.roofs();
        }

        /** only the land that {@link #value} reads here counts: a slow zone elsewhere must not keep the world's own land from being kept */
        @Override public boolean settled(int x, int z) {
            for (int i = first; i < state.edges.length; i++) {
                double s = state.edges[i].s(x, z);
                if (s <= -state.edges[i].half) continue;
                if (s >= state.edges[i].half) return state.heights[i].settled(x, z);
                if (!state.heights[i].settled(x, z)) return false; // the strip: this zone and the land below it
            }
            return state.worldHeights.settled(x, z);
        }

        private int value(int x, int z, boolean floor) {
            for (int i = first; i < state.edges.length; i++) {
                EdgeShape edge = state.edges[i];
                double s = edge.s(x, z);
                if (s <= -edge.half) continue;
                if (s >= edge.half) return floor ? state.heights[i].floor(x, z) : state.heights[i].water(x, z);
                int ground = (int) Math.round(edge.ground(x, z));
                boolean wet = edge.low.water(x, z) > edge.low.floor(x, z) || edge.high.water(x, z) > edge.high.floor(x, z);
                return floor || !wet ? ground : Math.max(ground, edge.sea);
            }
            return floor ? state.worldHeights.floor(x, z) : state.worldHeights.water(x, z);
        }
    }

    /** Heights of a plugin generator: its own answer, or (if it has none) read from its chunks. */
    private final class PluginHeights implements Heights {
        private final WorldInfo info;
        private final ChunkGenerator generator;
        private volatile boolean silent, checked;
        private final Map<Long, EdgePainter.Ground> chunks = java.util.Collections.synchronizedMap(new LinkedHashMap<>(64, 0.75f, true) {
            @Override protected boolean removeEldestEntry(Map.Entry<Long, EdgePainter.Ground> eldest) { return size() > 1024; }
        });

        PluginHeights(WorldInfo info, ChunkGenerator generator) { this.info = info; this.generator = generator; }

        @Override public int floor(int x, int z) { return value(x, z, HeightMap.OCEAN_FLOOR_WG); }
        @Override public int water(int x, int z) { return value(x, z, HeightMap.WORLD_SURFACE_WG); }

        @Override public boolean settled(int x, int z) {
            SlowTerrain terrain = slow.get(generator);
            return terrain == null || terrain.ready(new int[] {x, z, x, z});
        }

        private int value(int x, int z, HeightMap map) {
            if (!silent && !checked) check(x, z);
            if (!silent) {
                try { return generator.getBaseHeight(info, new Random(ZoneNoise.hash(info.getSeed(), x, 0, z)), x, z, map); }
                catch (UnsupportedOperationException none) { silent = true; }
            }
            EdgePainter.Ground ground = chunk(x >> 4, z >> 4);
            int i = (z & 15) << 4 | x & 15;
            return map == HeightMap.OCEAN_FLOOR_WG ? ground.floor()[i] : ground.water()[i];
        }

        private EdgePainter.Ground chunk(int x, int z) {
            EdgePainter.Ground ground = chunks.get(key(x, z));
            if (ground == null) chunks.put(key(x, z), ground = EdgePainter.Ground.of(build(info, generator, x, z)));
            return ground;
        }

        /** Some generators answer a fixed number instead of their real height: compare once with a chunk of theirs. */
        private void check(int x, int z) {
            int wrong = 0;
            if (!slow.containsKey(generator)) {
                EdgePainter.Ground ground = chunk(x >> 4, z >> 4);
                try {
                    for (int i = 0; i < 256; i += 17) {
                        int told = generator.getBaseHeight(info, new Random(i), (x & ~15) + (i & 15), (z & ~15) + (i >> 4), HeightMap.OCEAN_FLOOR_WG);
                        if (Math.abs(told - ground.floor()[i]) > 3) wrong++;
                    }
                } catch (UnsupportedOperationException none) { wrong = 16; }
            }
            if (wrong > 4) silent = true;
            checked = true;
        }
    }

    private State state(WorldInfo info) {
        State known = state;
        if (known != null) return known;
        synchronized (this) {
            if (state == null) state = new State(info);
            return state;
        }
    }

    Heights heights(WorldInfo info, int source) { return state(info).heights(source); }

    static long key(int x, int z) { return (long) x << 32 | z & 0xffffffffL; }

    // ------------------------------------------------------------------ who owns what

    /** Edge lines need only the seed, not the heights, so biomes can ask before the world is ready. */
    private volatile EdgeShape[] lines;

    /** The world this generator works for, once the server has named it. */
    private volatile WorldInfo named;

    private EdgeShape[] lines(WorldInfo info) {
        EdgeShape[] known = lines;
        if (known != null) return known;
        named = info;
        EdgeShape[] made = new EdgeShape[set.zones().size()];
        for (int i = 0; i < made.length; i++) made[i] = new EdgeShape(i, set, info.getSeed(), 63, null, null);
        return lines = made;
    }

    Plan plan(WorldInfo info, int chunkX, int chunkZ) {
        EdgeShape[] lines = lines(info);
        int bottom = WORLD;
        List<Integer> edges = new ArrayList<>(2);
        for (int i = lines.length - 1; i >= 0; i--) {
            switch (lines[i].touches(chunkX, chunkZ)) {
                case 1 -> edges.add(i);
                case 2 -> { bottom = i; edges.clear(); }
                default -> { }
            }
        }
        return new Plan(bottom, edges.stream().mapToInt(Integer::intValue).toArray());
    }

    /** The first zone whose curved edge (moved outward by {@code shift} blocks) encloses a place, else the world ({@code -1}). */
    int owner(WorldInfo info, double x, double z, double shift) {
        EdgeShape[] lines = lines(info);
        for (int i = 0; i < lines.length; i++) if (lines[i].s(x, z) + shift > 0) return i;
        return WORLD;
    }

    /** The owner of a place outside every transition strip, or {@link Integer#MIN_VALUE} within one. */
    int pureOwner(WorldInfo info, double x, double z) {
        EdgeShape[] lines = lines(info);
        for (int i = 0; i < lines.length; i++) {
            double s = lines[i].s(x, z);
            if (s >= lines[i].half) return i;
            if (s > -lines[i].half) return Integer.MIN_VALUE;
        }
        return WORLD;
    }

    /** Whether a place lies in a transition strip. */
    public boolean inStrip(WorldInfo info, double x, double z) { return pureOwner(info, x, z) == Integer.MIN_VALUE; }

    /**
     * Whether a chunk lies within {@code band} blocks of a zone edge (its transition strip included): the owner of its
     * centre or a corner changes when every edge moves {@code band} blocks out or in (pregeneration of the edges only).
     */
    public boolean nearEdge(WorldInfo info, int chunkX, int chunkZ, double band) {
        double shift = Math.max(0, band);
        for (int k = 0; k < 5; k++) {
            double x = (chunkX << 4) + (k == 0 ? 8 : (k & 1) == 0 ? 0 : 16), z = (chunkZ << 4) + (k == 0 ? 8 : k < 3 ? 0 : 16);
            if (inStrip(info, x, z) || owner(info, x, z, shift) != owner(info, x, z, -shift)) return true;
        }
        return false;
    }

    /** Number of the zone (0 = first) that owns a place, or -1 for the world's own generator. */
    public int zoneAt(WorldInfo info, double x, double z) { return owner(info, x, z, 0); }

    /** The plugin generator that alone made the terrain at a place; null for vanilla terrain and in transition strips. */
    public ChunkGenerator generatorAt(WorldInfo info, double x, double z) {
        int owner = pureOwner(info, x, z);
        return owner == Integer.MIN_VALUE ? null : source(owner).generator();
    }

    /**
     * What a generator has to do for a chunk: null = nothing, empty = the chunk is its own, {x1, z1, x2, z2} = the chunk is
     * built from several terrains and needs the true land of these blocks.
     */
    public int[] use(WorldInfo info, ChunkGenerator generator, int chunkX, int chunkZ) {
        Plan plan = plan(info, chunkX, chunkZ);
        EdgeShape[] lines = lines(info);
        if (!plan.joined()) {
            if (source(plan.bottom).generator() != generator) return null;
            double x = (chunkX << 4) + 7.5, z = (chunkZ << 4) + 7.5;
            boolean near = false;
            for (EdgeShape line : lines) near |= Math.abs(line.zone.distance(x, z)) < line.half + line.wobble() + 70;
            if (near) for (int dx = -2; dx <= 2; dx++) for (int dz = -2; dz <= 2; dz++) { // plants at the edge look two chunks around
                Plan next = plan(info, chunkX + dx, chunkZ + dz);
                if (next.joined() || source(next.bottom).generator() != generator) return box(chunkX, chunkZ, 80);
            }
            return new int[0];
        }
        int[] box = box(chunkX, chunkZ, 128);
        for (int edge : plan.edges) lines[edge].reach(chunkX, chunkZ, box);
        // the ways across the edge can lead over the land of a generator that has nothing in the chunk itself
        for (int x = box[0]; x < box[2] + 48; x += 48) for (int z = box[1]; z < box[3] + 48; z += 48)
            for (int shift = -1; shift <= 1; shift++) if (source(owner(info, Math.min(x, box[2]), Math.min(z, box[3]), shift * lines[plan.edges[0]].half)).generator() == generator) return box;
        return null;
    }

    /** As {@link #use(WorldInfo, ChunkGenerator, int, int)} for {@link SlowTerrain}. */
    public int[] use(ChunkGenerator generator, int[] chunk) {
        WorldInfo info = named;
        if (info == null) throw new IllegalStateException("the world is not there yet");
        return use(info, generator, chunk[0], chunk[1]);
    }

    private static int[] box(int chunkX, int chunkZ, int around) {
        return new int[] {(chunkX << 4) - around, (chunkZ << 4) - around, (chunkX << 4) + 15 + around, (chunkZ << 4) + 15 + around};
    }

    private static final int[] NOTHING = new int[0];
    private final Map<ChunkGenerator, Map<Long, int[]>> boxes = new ConcurrentHashMap<>();

    /** The blocks a slow generator has to have ready for a chunk, empty if none; remembered, it is asked again and again. */
    private int[] needed(WorldInfo info, ChunkGenerator generator, int chunkX, int chunkZ) {
        Map<Long, int[]> known = boxes.computeIfAbsent(generator, g -> new ConcurrentHashMap<>());
        int[] box = known.get(key(chunkX, chunkZ));
        if (box != null) return box;
        if (known.size() > 20_000) known.clear();
        box = use(info, generator, chunkX, chunkZ);
        known.put(key(chunkX, chunkZ), box = box == null ? NOTHING : box);
        return box;
    }

    /** Slow land of one chunk at an edge: true when nothing has to be waited for. */
    public boolean ready(WorldInfo info, int chunkX, int chunkZ) {
        for (var entry : slow.entrySet()) {
            int[] box = needed(info, entry.getKey(), chunkX, chunkZ);
            if (box.length == 4 && !entry.getValue().ready(box)) return false;
        }
        return true;
    }

    /** Whether every edge within {@code reach} blocks of a place can be generated without waiting. */
    public boolean readyAround(WorldInfo info, double x, double z, int reach) {
        if (slow.isEmpty()) return true;
        for (int[] chunk : edgeChunks(info, x, z, 128, 2 * reach / 128 + 1))
            if (Math.hypot((chunk[0] << 4) - x, (chunk[1] << 4) - z) < reach + 64 && !ready(info, chunk[0], chunk[1])) return false;
        return true;
    }

    /** Has the slow land of one chunk at an edge worked out ahead. */
    public void prepare(WorldInfo info, int chunkX, int chunkZ, int rank) {
        for (var entry : slow.entrySet()) {
            int[] box = needed(info, entry.getKey(), chunkX, chunkZ);
            if (box.length == 4 && !entry.getValue().ready(box)) entry.getValue().prepare(box, rank);
        }
    }

    public boolean hasSlowTerrain() { return !slow.isEmpty(); }

    /** The server's step that writes the biomes of a chunk: up to 26.3, and since 26.4. */
    private static final java.util.Set<String> BIOME_STEP = java.util.Set.of("fillBiomesFromNoise", "fillNoiseBiomesFromNoise");
    private static final StackWalker WALKER = StackWalker.getInstance();
    private final ThreadLocal<Long> asked = ThreadLocal.withInitial(() -> Long.MIN_VALUE);

    /** Biomes are the first step in which a joined chunk needs its true land: wait here, but only when this very step asks. */
    void biomesOf(WorldInfo info, int x, int z) {
        if (slow.isEmpty() || asked.get() == key(x, z)) return;
        asked.set(key(x, z));
        if (!plan(info, x, z).joined() || ready(info, x, z)) return;
        if (WALKER.walk(s -> s.limit(64).anyMatch(f -> BIOME_STEP.contains(f.getMethodName())))) await(info, x, z);
        else asked.remove(); // a search for structures or biomes: a rough answer is enough, ask again next time
    }

    /** Waits for the slow land of a chunk; false if it was given up. */
    private boolean await(WorldInfo info, int x, int z) {
        if (slow.isEmpty() || ready(info, x, z)) return true;
        long start = System.nanoTime();
        prepare(info, x, z, 0);
        while (!ready(info, x, z)) {
            if (!wait.on(x, z, (System.nanoTime() - start) / 1_000_000)) return false;
            try { Thread.sleep(50); }
            catch (InterruptedException stop) { Thread.currentThread().interrupt(); throw new IllegalStateException("stopped while waiting for land", stop); }
        }
        return true;
    }

    /** Chunks at the edges near a place, the nearest first: at most {@code limit} places on each edge, {@code step} blocks apart. */
    public List<int[]> edgeChunks(WorldInfo info, double x, double z, int step, int limit) {
        List<int[]> list = new ArrayList<>();
        EdgeShape[] lines = lines(info);
        for (int i = 0; i < lines.length; i++) {
            double far = Math.abs(lines[i].zone.distance(x, z)) + step * (limit + 1.0);
            List<Outline.EdgePoint> points = new ArrayList<>(lines[i].zone.edgePoints(x, z, step, far));
            points.sort(java.util.Comparator.comparingDouble(p -> Math.hypot(p.x() - x, p.z() - z)));
            for (Outline.EdgePoint p : points.subList(0, Math.min(limit, points.size())))
                for (int side = -1; side <= 1; side++) {
                    double off = side * (lines[i].half + lines[i].wobble() * 0.6);
                    list.add(new int[] {(int) Math.floor(p.x() + p.nx() * off) >> 4, (int) Math.floor(p.z() + p.nz() * off) >> 4});
                }
        }
        list.sort(java.util.Comparator.comparingDouble(c -> Math.hypot((c[0] << 4) - x, (c[1] << 4) - z)));
        return list;
    }

    // ------------------------------------------------------------------ can a generator take part at all

    /** Why a generator cannot share a world; {@code detail} is its own error text or "". */
    public record Problem(int zone, Reason reason, String detail) {
        public enum Reason { FAILS, NO_GROUND, TOO_HIGH }
    }

    /** Lets every ordinary generator build a few chunks of its zone on trial (nothing is written to the world). */
    public Problem trial(WorldInfo info) {
        java.util.Set<ChunkGenerator> known = new java.util.HashSet<>();
        for (int i = WORLD; i < sources.size(); i++) {
            Source source = source(i);
            if (source.vanilla() || slow.containsKey(source.generator()) || !known.add(source.generator())) continue;
            int empty = 0, cut = 0, all = 0;
            for (int[] chunk : trialChunks(info, i)) {
                int cx = chunk[0], cz = chunk[1];
                EdgePainter.Ground ground;
                try { ground = EdgePainter.Ground.of(build(info, source.generator(), cx, cz)); }
                catch (RuntimeException | LinkageError failure) {
                    Throwable root = failure;
                    while (root.getCause() != null && root.getCause() != root) root = root.getCause();
                    return new Problem(i, Problem.Reason.FAILS, root.getMessage() == null ? root.getClass().getSimpleName() : root.getMessage());
                }
                for (int floor : ground.floor()) {
                    all++;
                    if (floor <= info.getMinHeight() + 1) empty++;
                    if (floor >= info.getMaxHeight() - 1) cut++;
                }
            }
            if (empty * 4 > all) return new Problem(i, Problem.Reason.NO_GROUND, "");
            if (cut * 20 > all) return new Problem(i, Problem.Reason.TOO_HIGH, "");
        }
        return null;
    }

    /** A few chunks of a zone, from close to its edge to far inside. */
    private List<int[]> trialChunks(WorldInfo info, int zone) {
        List<int[]> list = new ArrayList<>();
        if (zone != WORLD) for (Outline.EdgePoint p : lines(info)[zone].zone.edgePoints(0, 0, 1024, Math.abs(lines(info)[zone].zone.distance(0, 0)) + 3000)) {
            double in = 2 * set.width() + 150.0 * list.size(), x = p.x() + p.nx() * in, z = p.z() + p.nz() * in;
            if (pureOwner(info, x, z) == zone) list.add(new int[] {(int) Math.floor(x) >> 4, (int) Math.floor(z) >> 4});
            if (list.size() == 6) break;
        }
        for (int n = 0; list.size() < 6; n++) list.add(new int[] {61 * (n - 2) + 7, 43 * (n * n % 5) - 50});
        return list;
    }

    /** Lowest ground of the two sides at a place in a strip, for structures that reach under it. */
    public int lowestGround(WorldInfo info, int x, int z) {
        State state = state(info);
        int lowest = state.worldHeights.floor(x, z);
        for (Heights heights : state.heights) lowest = Math.min(lowest, heights.floor(x, z));
        return lowest;
    }

    // ------------------------------------------------------------------ what the server does itself

    private interface Ask { boolean of(ChunkGenerator generator); }

    private boolean ask(WorldInfo info, int x, int z, boolean terrain, Ask ask) {
        Plan plan = plan(info, x, z);
        if (!plan.joined()) return source(plan.bottom).vanilla() || ask.of(source(plan.bottom).generator());
        if (usesVanilla(plan)) return true;
        if (terrain) return false;
        if (ask.of(source(plan.bottom).generator())) return true;
        for (int edge : plan.edges) if (ask.of(source(edge).generator())) return true;
        return false;
    }

    private boolean usesVanilla(Plan plan) {
        if (source(plan.bottom).vanilla()) return true;
        for (int edge : plan.edges) if (source(edge).vanilla()) return true;
        return false;
    }

    @Override public boolean shouldGenerateNoise(WorldInfo info, Random random, int x, int z) { return ask(info, x, z, true, g -> g.shouldGenerateNoise(info, random, x, z)); }
    @Override public boolean shouldGenerateSurface(WorldInfo info, Random random, int x, int z) { return ask(info, x, z, true, g -> g.shouldGenerateSurface(info, random, x, z)); }
    @Override public boolean shouldGenerateCaves(WorldInfo info, Random random, int x, int z) { return ask(info, x, z, true, g -> g.shouldGenerateCaves(info, random, x, z)); }
    @Override public boolean shouldGenerateDecorations(WorldInfo info, Random random, int x, int z) { return ask(info, x, z, false, g -> g.shouldGenerateDecorations(info, random, x, z)); }
    @Override public boolean shouldGenerateMobs(WorldInfo info, Random random, int x, int z) { return ask(info, x, z, false, g -> g.shouldGenerateMobs(info, random, x, z)); }
    @Override public boolean shouldGenerateStructures(WorldInfo info, Random random, int x, int z) { return ask(info, x, z, false, g -> g.shouldGenerateStructures(info, random, x, z)); }

    @Override public boolean isParallelCapable() {
        if (!world.vanilla() && !world.generator().isParallelCapable()) return false;
        for (Source source : sources) if (!source.vanilla() && !source.generator().isParallelCapable()) return false;
        return true;
    }

    // ------------------------------------------------------------------ terrain steps

    /** The plugin generator that builds a chunk alone, or null (the server's terrain, or a joined chunk). */
    private ChunkGenerator alone(Plan plan) { return plan.joined() ? null : source(plan.bottom).generator(); }

    @Override public void generateNoise(WorldInfo info, Random random, int x, int z, ChunkData chunk) {
        Plan plan = plan(info, x, z);
        if (plan.joined() && usesVanilla(plan)) vanillaGround.put(key(x, z), uncarved(info, ground(chunk), x, z));
        ChunkGenerator alone = alone(plan);
        if (alone != null) alone.generateNoise(info, random, x, z, chunk);
    }

    @Override public void generateSurface(WorldInfo info, Random random, int x, int z, ChunkData chunk) {
        ChunkGenerator alone = alone(plan(info, x, z));
        if (alone != null) alone.generateSurface(info, random, x, z, chunk);
    }

    @Override public void generateBedrock(WorldInfo info, Random random, int x, int z, ChunkData chunk) {
        ChunkGenerator alone = alone(plan(info, x, z));
        if (alone != null) alone.generateBedrock(info, random, x, z, chunk);
    }

    @Override public void generateCaves(WorldInfo info, Random random, int x, int z, ChunkData chunk) {
        Plan plan = plan(info, x, z);
        ChunkGenerator alone = alone(plan);
        if (alone != null) alone.generateCaves(info, random, x, z, chunk);
        if (!plan.joined()) return;
        if (!await(info, x, z) && oneSide(info, plan, x, z, chunk)) { vanillaGround.remove(key(x, z)); unjoined.made(x, z); return; }
        long start = System.nanoTime();
        join(info, plan, x, z, chunk);
        joinedNanos.addAndGet(System.nanoTime() - start);
        joinedChunks.incrementAndGet();
    }

    /** Emergency: the land of one generator that need not be waited for, without an edge. */
    private boolean oneSide(WorldInfo info, Plan plan, int x, int z, ChunkData chunk) {
        if (usesVanilla(plan)) return true; // it is there already
        ChunkGenerator quick = slow.containsKey(source(plan.bottom).generator()) ? null : source(plan.bottom).generator();
        for (int edge : plan.edges) if (quick == null && !slow.containsKey(source(edge).generator())) quick = source(edge).generator();
        if (quick == null) return false;
        ChunkBuffer land = build(info, quick, x, z);
        for (int bx = 0; bx < 16; bx++) for (int bz = 0; bz < 16; bz++) for (int y = chunk.getMinHeight(); y < chunk.getMaxHeight(); y++) chunk.setBlock(bx, y, bz, land.block(bx, y, bz));
        return true;
    }

    /**
     * Gives a chunk that was made without its joined edge (the server thread itself waited for it, see {@link Wait}) its
     * edge, once the land of every side is ready: the joined chunk is worked out again, exactly as generation would have
     * made it. With vanilla land on one side the chunk itself is that land and every block the join changes is written.
     * Between plugin generators only the blocks where the joined chunk differs from the one-sided chunk made back then are
     * written, so trees and other decorations the chunk got since stay. Server thread; the chunk must be loaded.
     *
     * @return blocks written, or -1 while the land is not ready yet
     */
    public int rejoin(World world, int x, int z) {
        Plan plan = plan(world, x, z);
        if (!plan.joined()) return 0;
        if (!ready(world, x, z)) return -1;
        org.bukkit.Chunk live = world.getChunkAt(x, z);
        org.bukkit.ChunkSnapshot snap = live.getChunkSnapshot(false, false, false);
        int min = world.getMinHeight(), max = world.getMaxHeight();
        ChunkBuffer buffer = new ChunkBuffer(min, max, data, (bx, y, bz) -> snap.getBiome(bx, y, bz));
        boolean vanilla = usesVanilla(plan);
        // the land of a plugin generator is made again; only vanilla land comes from the chunk (it cannot be made twice)
        if (vanilla) for (int bx = 0; bx < 16; bx++) for (int bz = 0; bz < 16; bz++) for (int y = min; y < max; y++) {
            BlockData block = snap.getBlockData(bx, y, bz);
            if (!Terrain.air(block.getMaterial())) buffer.setBlock(bx, y, bz, block);
        }
        vanillaGround.remove(key(x, z));
        ChunkBuffer base = null;
        if (!vanilla) {
            base = new ChunkBuffer(min, max, data, (bx, y, bz) -> snap.getBiome(bx, y, bz));
            if (!oneSide(world, plan, x, z, base)) base = null; // no one-sided land was made back then: the chunk is compared as it is
        }
        join(world, plan, x, z, buffer);
        int written = 0;
        for (int bx = 0; bx < 16; bx++) for (int bz = 0; bz < 16; bz++) for (int y = min; y < max; y++) {
            BlockData want = buffer.block(bx, y, bz), have = base != null ? base.block(bx, y, bz) : snap.getBlockData(bx, y, bz);
            if (want.equals(have) || Terrain.air(want.getMaterial()) && Terrain.air(have.getMaterial())) continue;
            live.getBlock(bx, y, bz).setBlockData(want, false);
            written++;
        }
        return written;
    }

    private VanillaTerrain vanillaTerrain(State state) {
        for (int i = WORLD; i < sources.size(); i++) if (state.heights(i) instanceof VanillaTerrain found) return found;
        return null;
    }

    private EdgePainter.Ground uncarved(WorldInfo info, EdgePainter.Ground seen, int x, int z) {
        VanillaTerrain terrain = vanillaTerrain(state(info));
        if (terrain == null || !terrain.carvesAtOnce()) return seen;
        return uncarved(seen, (bx, bz, ground) -> terrain.height((x << 4) + bx, (z << 4) + bz, ground));
    }

    /** The server's own height at a place of one chunk. */
    interface Asked { int height(int x, int z, boolean ground); }

    /**
     * The ground without caves and canyons that open at the surface. Asking the server for every column would take too
     * long, so 16 places are asked first, and then only the columns that lie clearly below the land between them.
     */
    static EdgePainter.Ground uncarved(EdgePainter.Ground seen, Asked server) {
        int[] real = new int[16];
        for (int i = 0; i < 16; i++) real[i] = server.height((i & 3) * 5, (i >> 2) * 5, true);
        int[] floor = seen.floor().clone(), water = seen.water().clone();
        for (int i = 0; i < 256; i++) {
            int x = i & 15, z = i >> 4, gx = Math.min(x / 5, 2), gz = Math.min(z / 5, 2), at = gz << 2 | gx;
            double fx = (x - gx * 5) / 5.0, fz = (z - gz * 5) / 5.0;
            double land = (real[at] * (1 - fx) + real[at + 1] * fx) * (1 - fz) + (real[at + 4] * (1 - fx) + real[at + 5] * fx) * fz;
            if (floor[i] >= land - 2) continue;
            floor[i] = Math.max(floor[i], server.height(x, z, true));
            water[i] = Math.max(floor[i], server.height(x, z, false));
        }
        return new EdgePainter.Ground(floor, water);
    }

    private static EdgePainter.Ground ground(ChunkData chunk) {
        int[] floor = new int[256], water = new int[256];
        for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) {
            int y = chunk.getMaxHeight() - 1, top = Integer.MIN_VALUE;
            for (; y >= chunk.getMinHeight(); y--) {
                Material type = chunk.getType(x, y, z);
                if (Terrain.ground(type)) break;
                if (top == Integer.MIN_VALUE && Terrain.watery(type)) top = y + 1;
            }
            floor[z << 4 | x] = y + 1;
            water[z << 4 | x] = Math.max(y + 1, top);
        }
        return new EdgePainter.Ground(floor, water);
    }

    /** One generator's own chunk, as if the whole world were its. */
    private ChunkBuffer build(WorldInfo info, ChunkGenerator generator, int x, int z) {
        BiomeProvider provider = biomes.of(info, generator);
        ChunkBuffer buffer = new ChunkBuffer(info.getMinHeight(), info.getMaxHeight(), data, (bx, y, bz) -> provider.getBiome(info, (x << 4) + bx, y, (z << 4) + bz));
        long seed = ZoneNoise.hash(info.getSeed(), x, 1, z);
        generator.generateNoise(info, new Random(seed), x, z, buffer);
        generator.generateSurface(info, new Random(seed + 1), x, z, buffer);
        generator.generateBedrock(info, new Random(seed + 2), x, z, buffer);
        generator.generateCaves(info, new Random(seed + 3), x, z, buffer);
        return buffer;
    }

    private void join(WorldInfo info, Plan plan, int x, int z, ChunkData chunk) {
        State state = state(info);
        ChunkBuffer vanilla = null;
        EdgePainter.Ground vanillaLand = null;
        if (usesVanilla(plan)) {
            vanilla = ChunkBuffer.copy(chunk, data);
            vanillaLand = vanillaLand(state, vanilla, vanillaGround.remove(key(x, z)), x, z);
        }
        ChunkBuffer current = source(plan.bottom).vanilla() ? vanilla : build(info, source(plan.bottom).generator(), x, z);
        EdgePainter.Ground land = current == vanilla ? vanillaLand : lidded(state.heights(plan.bottom), EdgePainter.Ground.of(current), x, z);
        for (int edge : plan.edges) {
            ChunkBuffer above = source(edge).vanilla() ? vanilla : build(info, source(edge).generator(), x, z);
            EdgePainter.Ground aboveLand = above == vanilla ? vanillaLand : lidded(state.heights[edge], EdgePainter.Ground.of(above), x, z);
            ChunkBuffer out = new ChunkBuffer(chunk.getMinHeight(), chunk.getMaxHeight(), data, chunk::getBiome);
            current = state.painters[edge].join(x, z, current, land, above, aboveLand, out);
            land = EdgePainter.Ground.of(current);
        }
        for (int bz = 0; bz < 16; bz++) for (int bx = 0; bx < 16; bx++) {
            for (int y = chunk.getMinHeight(); y < chunk.getMaxHeight(); ) {
                BlockData block = current.block(bx, y, bz);
                int from = y++;
                if (vanilla == null ? Terrain.air(block.getMaterial()) : block == vanilla.block(bx, from, bz)) continue;
                while (y < chunk.getMaxHeight() && current.block(bx, y, bz) == block) y++;
                chunk.setRegion(bx, from, bz, bx + 1, y, bz + 1, block);
            }
        }
    }

    /** The ground of a land under a roof is the top of its lid, also where a sky hole opens it. */
    private static EdgePainter.Ground lidded(Heights heights, EdgePainter.Ground seen, int x, int z) {
        if (!(heights instanceof RoofHeights roof)) return seen;
        for (int i = 0; i < 256; i++) {
            int top = roof.floor((x << 4) + (i & 15), (z << 4) + (i >> 4));
            seen.floor()[i] = Math.max(seen.floor()[i], top);
            seen.water()[i] = Math.max(seen.water()[i], seen.floor()[i]);
        }
        return seen;
    }

    /** The ground before carvers dug into it: measured in the noise step, or asked again if the server stopped in between. */
    private EdgePainter.Ground vanillaLand(State state, ChunkBuffer vanilla, EdgePainter.Ground before, int x, int z) {
        EdgePainter.Ground land = before;
        if (land == null) {
            VanillaTerrain terrain = vanillaTerrain(state);
            land = new EdgePainter.Ground(new int[256], new int[256]);
            for (int i = 0; i < 256; i++) {
                land.floor()[i] = terrain.height((x << 4) + (i & 15), (z << 4) + (i >> 4), true);
                land.water()[i] = terrain.height((x << 4) + (i & 15), (z << 4) + (i >> 4), false);
            }
        }
        for (int i = 0; i < 256; i++) { // surface rules may build higher (badlands spires, icebergs)
            land.floor()[i] = Math.max(land.floor()[i], vanilla.floor(i & 15, i >> 4));
            land.water()[i] = Math.max(land.water()[i], land.floor()[i]);
        }
        return land;
    }

    // ------------------------------------------------------------------ the rest

    /** Never "not supported": the server would then stop asking this generator for good. */
    @Override public int getBaseHeight(WorldInfo info, Random random, int x, int z, HeightMap map) {
        boolean ground = map == HeightMap.OCEAN_FLOOR || map == HeightMap.OCEAN_FLOOR_WG;
        int owner = owner(info, x, z, 0);
        // a land under a roof knows its sky holes, the edges see only its lid
        if (!source(owner).vanilla() && source(owner).generator() instanceof Roofed.Maker && pureOwner(info, x, z) == owner) return source(owner).generator().getBaseHeight(info, random, x, z, map);
        Heights heights = heights(info, owner);
        if (heights instanceof VanillaTerrain vanilla) return vanilla.height(x, z, ground);
        return ground ? heights.floor(x, z) : heights.water(x, z);
    }

    /** Called while the world is being made, with the only world info that can already name the vanilla biomes. */
    @Override public BiomeProvider getDefaultBiomeProvider(WorldInfo info) {
        biomes.prepare(info);
        lines(info);
        return biomes;
    }

    @Override public Location getFixedSpawnLocation(World loaded, Random random) {
        Source source = source(owner(loaded, 0, 0, 0));
        return source.vanilla() ? null : source.generator().getFixedSpawnLocation(loaded, random);
    }

    @Override public boolean canSpawn(World loaded, int x, int z) {
        Source source = source(owner(loaded, x, z, 0));
        return source.vanilla() ? super.canSpawn(loaded, x, z) : source.generator().canSpawn(loaded, x, z);
    }

    @Override public List<BlockPopulator> getDefaultPopulators(World loaded) {
        List<BlockPopulator> list = new ArrayList<>();
        for (int i = WORLD; i < sources.size(); i++) {
            if (source(i).vanilla()) continue;
            for (BlockPopulator populator : source(i).generator().getDefaultPopulators(loaded)) list.add(new ZonePlants(this, i, populator));
        }
        return list;
    }
}
