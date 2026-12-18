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

    static final int WORLD = -1;

    final ZoneSet set;
    final Source world;
    final List<Source> sources;
    final ZoneBiomes biomes;
    final Function<Material, BlockData> data;
    final Function<String, BlockData> parsed;
    volatile State state;
    /** Vanilla ground of chunks between their noise and their caves step. */
    final Map<Long, EdgePainter.Ground> vanillaGround = new ConcurrentHashMap<>();
    final AtomicLong joinedChunks = new AtomicLong(), joinedNanos = new AtomicLong();
    final Map<ChunkGenerator, SlowTerrain> slow = new java.util.LinkedHashMap<>();
    volatile Wait wait = Wait.NONE;

    final ZoneReadiness readiness = new ZoneReadiness(this);
    final ZoneTrial trials = new ZoneTrial(this);
    final ZoneJoin joins = new ZoneJoin(this);

    /** @param sources one per zone of {@code set}, in its order */
    public ZoneGenerator(ZoneSet set, Source world, List<Source> sources) {
        this(set, world, sources, cached(Material::createBlockData), org.bukkit.Bukkit::createBlockData);
    }

    /**
     * For {@link #trial} of the world's own generator alone, before a world that has none gets its first zones: a
     * generator that makes no ground (a void generator) cannot be joined to the land of the zones.
     */
    public static ZoneGenerator ownTrial(ZoneSet set, Source world) {
        return ownTrial(set, world, cached(Material::createBlockData), org.bukkit.Bukkit::createBlockData);
    }

    static ZoneGenerator ownTrial(ZoneSet set, Source world, Function<Material, BlockData> data, Function<String, BlockData> parsed) {
        if (set.zones().isEmpty()) throw new IllegalArgumentException("no zones");
        return new ZoneGenerator(set.withZones(List.of(set.zones().getFirst())), world, List.of(new Source(null, null)), data, parsed);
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

    volatile Unjoined unjoined = (x, z) -> { };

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
    final class State {
        final EdgeShape[] edges;
        final EdgePainter[] painters;
        final Heights[] heights;
        final Heights worldHeights;

        State(WorldInfo info) {
            boolean needsVanilla = world.vanilla() || sources.stream().anyMatch(Source::vanilla);
            VanillaTerrain vanilla = needsVanilla ? new VanillaTerrain(info) : null;
            at.esoren.vystormworlds.land.TallFade fade = needsVanilla ? fade(info) : null;
            if (fade != null) {
                OldTerrain old = OldTerrain.of(vanilla, info);
                if (old != null) fade.old(old::ground);
                vanilla.fade((x, z, ground, water) -> {
                    double d = pluginDistance(info, x + 0.5, z + 0.5);
                    return d >= fade.band() ? water : fade.water(x, z, ground, water, d);
                });
            }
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
    record RoofHeights(Roofed roof) implements Heights {
        @Override public int floor(int x, int z) { return roof.roofTop(x, z); }
        @Override public int water(int x, int z) { return roof.roofTop(x, z); }
        @Override public Roofed roofed(int x, int z) { return roof; }
        @Override public boolean roofs() { return true; }
    }

    /** The world joined with the zones from {@code first} on, as the zones above them see it. */
    final class Joined implements Heights {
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
    final class PluginHeights implements Heights {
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

    State state(WorldInfo info) {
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
    volatile EdgeShape[] lines;

    /** The world this generator works for, once the server has named it. */
    volatile WorldInfo named;

    EdgeShape[] lines(WorldInfo info) {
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

    /** Whether vanilla terrain makes land somewhere in this world (the world itself or a zone without a plugin generator). */
    public boolean hasVanilla() { return world.vanilla() || sources.stream().anyMatch(Source::vanilla); }

    /**
     * How much of the land at a place is vanilla terrain (1.28.0, joins of taller terrain): 1 where vanilla terrain alone
     * makes it, 0 where a plugin generator does, in between across a transition strip (smoothly from one side to the other).
     */
    public double vanillaShare(WorldInfo info, double x, double z) { return vanillaShare(lines(info), 0, x, z); }

    private double vanillaShare(EdgeShape[] lines, int from, double x, double z) {
        for (int i = from; i < lines.length; i++) {
            double s = lines[i].s(x, z);
            if (s >= lines[i].half) return source(i).vanilla() ? 1 : 0;
            if (s > -lines[i].half) {
                double t = (s + lines[i].half) / (2 * lines[i].half);
                t = t * t * (3 - 2 * t);
                return t * (source(i).vanilla() ? 1 : 0) + (1 - t) * vanillaShare(lines, i + 1, x, z);
            }
        }
        return world.vanilla() ? 1 : 0;
    }

    /**
     * 1.28.0: blocks from a place of vanilla land to the nearest edge with the land of a generator plugin (its strip
     * included); 0 inside such a strip and on a plugin generator's land, {@link Double#MAX_VALUE} without such an edge.
     */
    public double pluginDistance(WorldInfo info, double x, double z) {
        EdgeShape[] lines = lines(info);
        double best = Double.MAX_VALUE;
        for (int i = 0; i < lines.length; i++) {
            double s = lines[i].s(x, z), half = lines[i].half;
            boolean inside = source(i).vanilla();
            if (s >= half) { // the zone owns the place
                if (!inside) return 0;
                if (vanillaShare(lines, i + 1, x, z) < 0.5) best = Math.min(best, s - half);
                return best;
            }
            if (s > -half) { // its strip
                if (!inside || vanillaShare(lines, i + 1, x, z) < 0.5) return 0;
                continue;
            }
            if (!inside) best = Math.min(best, -s - half);
        }
        return world.vanilla() ? best : 0;
    }

    /** whether taller vanilla terrain fades at this world's zone edges */
    public boolean fades(WorldInfo info) { return fade(info) != null; }

    /** 1.28.0: the fade of taller vanilla terrain at zone edges, or null (not taller, or no plugin generator in the zones) */
    at.esoren.vystormworlds.land.TallFade fade(WorldInfo info) {
        if (!hasVanilla() || world.vanilla() && sources.stream().allMatch(Source::vanilla)) return null;
        return at.esoren.vystormworlds.land.TallFade.of(info.getName());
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

    static final int[] NOTHING = new int[0];
    final Map<ChunkGenerator, Map<Long, int[]>> boxes = new ConcurrentHashMap<>();

    // slow land: what is ready, preparing it, edge chunks: ZoneReadiness
    public boolean ready(WorldInfo info, int chunkX, int chunkZ) { return readiness.ready(info, chunkX, chunkZ); }
    public boolean readyAround(WorldInfo info, double x, double z, int reach) { return readiness.readyAround(info, x, z, reach); }
    public void prepare(WorldInfo info, int chunkX, int chunkZ, int rank) { readiness.prepare(info, chunkX, chunkZ, rank); }
    void biomesOf(WorldInfo info, int x, int z) { readiness.biomesOf(info, x, z); }
    boolean await(WorldInfo info, int x, int z) { return readiness.await(info, x, z); }
    public List<int[]> edgeChunks(WorldInfo info, double x, double z, int step, int limit) { return readiness.edgeChunks(info, x, z, step, limit); }

    public boolean hasSlowTerrain() { return !slow.isEmpty(); }

    /** The server's step that writes the biomes of a chunk: up to 26.3, and since 26.4. */
    static final java.util.Set<String> BIOME_STEP = java.util.Set.of("fillBiomesFromNoise", "fillNoiseBiomesFromNoise");
    static final StackWalker WALKER = StackWalker.getInstance();
    final ThreadLocal<Long> asked = ThreadLocal.withInitial(() -> Long.MIN_VALUE);

    // ------------------------------------------------------------------ can a generator take part at all

    /** Why a generator cannot share a world; {@code detail} is its own error text or "". */
    public record Problem(int zone, Reason reason, String detail) {
        public enum Reason { FAILS, NO_GROUND, TOO_HIGH }
    }

    // trying the zones' generators before the first chunk: ZoneTrial
    public Problem trial(WorldInfo info) { return trials.trial(info); }
    public int lowestGround(WorldInfo info, int x, int z) { return trials.lowestGround(info, x, z); }

    // ------------------------------------------------------------------ what the server does itself

    interface Ask { boolean of(ChunkGenerator generator); }

    private boolean ask(WorldInfo info, int x, int z, boolean terrain, Ask ask) {
        Plan plan = plan(info, x, z);
        if (!plan.joined()) return source(plan.bottom).vanilla() || ask.of(source(plan.bottom).generator());
        if (usesVanilla(plan)) return true;
        if (terrain) return false;
        if (ask.of(source(plan.bottom).generator())) return true;
        for (int edge : plan.edges) if (ask.of(source(edge).generator())) return true;
        return false;
    }

    boolean usesVanilla(Plan plan) {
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
        if (plan.joined() ? usesVanilla(plan) : source(plan.bottom).vanilla()) fadeTall(info, x, z, chunk);
        if (plan.joined() && usesVanilla(plan)) vanillaGround.put(key(x, z), uncarved(info, ground(chunk), x, z));
        ChunkGenerator alone = alone(plan);
        if (alone != null) alone.generateNoise(info, random, x, z, chunk);
    }

    /** 1.28.0: taller vanilla land near the land of a generator plugin is brought down (before anything reads its ground) */
    private void fadeTall(WorldInfo info, int x, int z, ChunkData chunk) {
        at.esoren.vystormworlds.land.TallFade fade = fade(info);
        if (fade == null || !nearEdge(info, x, z, fade.band() + 8)) return;
        fade.apply(chunk, x, z, (bx, bz) -> pluginDistance(info, bx, bz));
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

    // joining the land of two sides at an edge: ZoneJoin
    boolean oneSide(WorldInfo info, Plan plan, int x, int z, ChunkData chunk) { return joins.oneSide(info, plan, x, z, chunk); }
    public int rejoin(World world, int x, int z) { return joins.rejoin(world, x, z); }
    EdgePainter.Ground uncarved(WorldInfo info, EdgePainter.Ground seen, int x, int z) { return joins.uncarved(info, seen, x, z); }
    static EdgePainter.Ground uncarved(EdgePainter.Ground seen, Asked server) { return ZoneJoin.uncarved(seen, server); }
    static EdgePainter.Ground ground(ChunkData chunk) { return ZoneJoin.ground(chunk); }
    ChunkBuffer build(WorldInfo info, ChunkGenerator generator, int x, int z) { return joins.build(info, generator, x, z); }
    void join(WorldInfo info, Plan plan, int x, int z, ChunkData chunk) { joins.join(info, plan, x, z, chunk); }

    /** The server's own height at a place of one chunk. */
    interface Asked { int height(int x, int z, boolean ground); }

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
