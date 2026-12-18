package at.esoren.vystormworlds.land;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.DoubleBinaryOperator;

import org.bukkit.generator.ChunkGenerator;

/**
 * 1.28.0: taller vanilla terrain fades out near the land of a generator plugin in a world with generator zones. The
 * zone edges keep each side at its own height, so tall vanilla mountains next to a low zone would stand there as rock
 * walls. Within {@link #BAND} blocks of such an edge the vanilla land is brought down to the height it had before
 * taller terrain: the exact one where the server can tell it ({@link #old}, the land of the settings without taller
 * terrain), else worked out from the taller ground ({@link JoinShape.Tall#before}). Pure apart from {@link #apply},
 * which works on a freshly generated chunk (generation threads).
 */
public final class TallFade {
    /** blocks over which the vanilla land rises from its old height at a zone edge to its full taller height */
    public static final int BAND = 128;
    /** {@link Old#ground} for a place whose old ground is not known */
    public static final int UNKNOWN = Integer.MIN_VALUE;

    /** worlds whose vanilla terrain is taller in this run (set before the worlds load), with the shape of their land */
    private static final Map<String, TallFade> WORLDS = new ConcurrentHashMap<>();
    private static volatile Shape others;
    private static volatile java.io.File beforeTall;

    record Shape(int from, double stretch, int minY, int maxY) {}

    /** the ground of the vanilla land before taller terrain at a place, or {@link #UNKNOWN} */
    public interface Old { int ground(int x, int z); }

    final JoinShape shape;
    private final JoinShape.Tall tall;
    private volatile Old old;

    public TallFade(int from, double stretch, int minY, int maxY, int sea) {
        this.tall = new JoinShape.Tall(from, stretch);
        this.shape = new JoinShape(null, 0, BAND, minY, maxY, sea, tall);
    }

    /**
     * Taller terrain is active in this run: {@code worlds} names the known worlds with their noise settings ("overworld",
     * "large_biomes", "amplified"; null = normal); worlds made later get the normal shape. {@code beforeTall} holds the
     * terrain settings without taller terrain ({@link #beforeTall}).
     */
    public static void activate(int newMin, int newTop, Map<String, String> worlds, java.io.File beforeTall) {
        WORLDS.clear();
        for (Map.Entry<String, String> e : worlds.entrySet()) WORLDS.put(e.getKey(), make(shape(e.getValue(), newMin, newTop)));
        others = shape(null, newMin, newTop);
        TallFade.beforeTall = beforeTall;
    }

    /** for tests and a server reload: no taller terrain */
    public static void deactivate() { WORLDS.clear(); others = null; beforeTall = null; }

    private static Shape shape(String settings, int newMin, int newTop) {
        DeepPack.TallShape s = DeepPack.tallShape(settings, newTop);
        return new Shape(s.from(), s.stretch(), newMin, newTop);
    }

    private static TallFade make(Shape s) { return new TallFade(s.from(), s.stretch(), s.minY(), s.maxY(), 63); }

    /** the fade of a world with taller vanilla terrain, or null when its terrain is not taller in this run */
    public static TallFade of(String world) {
        TallFade known = WORLDS.get(world);
        if (known != null) return known;
        Shape s = others;
        return s == null ? null : WORLDS.computeIfAbsent(world, w -> make(s));
    }

    /** the terrain settings ("overworld", "large_biomes", "amplified") as they were without taller terrain, or null */
    public static String beforeTall(String settings) {
        java.io.File dir = beforeTall;
        if (dir == null || settings == null) return null;
        java.io.File f = new java.io.File(dir, settings + ".json");
        try { return f.isFile() ? java.nio.file.Files.readString(f.toPath()) : null; } catch (java.io.IOException unreadable) { return null; }
    }

    /** where the settings without taller terrain are kept (DeepHeight writes them with the pack) */
    public static java.io.File beforeTallFolder(java.io.File dataFolder) { return new java.io.File(new java.io.File(dataFolder, "deep"), "before-tall"); }

    /** the exact old ground, once the server can tell it for this world */
    public void old(Old old) { this.old = old; }

    public boolean exact() { return old != null; }

    public int from() { return tall.from(); }

    /** blocks of new land from a zone edge (0 in the edge strip) at which the fade has ended */
    public int band() { return BAND; }

    private int oldAt(int x, int z) {
        Old o = old;
        return o == null ? UNKNOWN : o.ground(x, z);
    }

    /** the faded ground of a vanilla column at x, z whose taller ground is {@code newGround}, {@code distance} blocks from a zone edge */
    public int ground(int x, int z, int newGround, double distance) {
        return target(newGround, newGround, distance, newGround > tall.from() && distance < BAND ? oldAt(x, z) : UNKNOWN).ground();
    }

    /** the same with the old ground given ({@link #UNKNOWN}: worked out from the taller ground) */
    int ground(int newGround, double distance, int oldGround) { return target(newGround, newGround, distance, oldGround).ground(); }

    /** the faded water top: a mountain lake moves down with its ground */
    public int water(int x, int z, int newGround, int newWater, double distance) {
        int g = ground(x, z, newGround, distance);
        return newWater > newGround ? g + (newWater - newGround) : g;
    }

    JoinShape.Target target(int newGround, int ownWater, double distance, int oldGround) {
        if (oldGround == UNKNOWN) return shape.fadeTarget(newGround, ownWater, distance);
        if (newGround <= tall.from() || distance >= BAND || oldGround >= newGround) return new JoinShape.Target(newGround, ownWater, 1, true);
        double w = JoinShape.smooth(0, 1, Math.max(0, distance) / BAND);
        int tg = (int) Math.round(oldGround + (newGround - oldGround) * w);
        if (tg >= newGround) return new JoinShape.Target(newGround, ownWater, 1, true);
        int water = ownWater > newGround ? tg + (ownWater - newGround) : tg;
        return new JoinShape.Target(tg, water, w, false);
    }

    /**
     * The taller ground a column had before it was faded: the join next to existing land works from it, so both fades
     * together bring the land down by the larger of the two. -1: the column is at its old height already (nothing to join).
     */
    public int original(int x, int z, int faded, double distance) {
        if (distance >= BAND) return faded;
        int o = oldAt(x, z);
        if (o != UNKNOWN) {
            if (faded <= o) return faded <= tall.from() ? faded : -1;
            double w = JoinShape.smooth(0, 1, Math.max(0, distance) / BAND);
            return w < 0.02 ? -1 : (int) Math.round(o + (faded - o) / w);
        }
        if (faded <= tall.from()) return faded;
        int lo = faded, hi = shape.maxY;
        if (ground(hi, distance, UNKNOWN) < faded) return faded; // nothing that tall fades to it: it is not faded vanilla land
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            if (ground(mid, distance, UNKNOWN) >= faded) hi = mid;
            else lo = mid + 1;
        }
        return lo;
    }

    /**
     * Brings the vanilla land of a freshly generated chunk down near zone edges.
     *
     * @param distance blocks from a place to the nearest edge with a generator plugin's land (0 inside the strip)
     * @return blocks changed
     */
    public long apply(ChunkGenerator.ChunkData chunk, int cx, int cz, DoubleBinaryOperator distance) {
        int minY = Math.max(shape.minY, chunk.getMinHeight()), maxY = Math.min(shape.maxY, chunk.getMaxHeight());
        int[] ground = new int[256], water = new int[256];
        JoinShape.Target[] targets = new JoinShape.Target[256];
        boolean any = false;
        for (int i = 0; i < 256; i++) {
            int lx = i & 15, lz = i >> 4, g = Integer.MIN_VALUE, w = Integer.MIN_VALUE;
            for (int y = maxY - 1; y > tall.from() - 1; y--) { // only land above from can change
                JoinShape.Kind kind = LandJoin.Palette.kindOf(chunk.getType(lx, y, lz));
                if (kind == JoinShape.Kind.SOIL || kind == JoinShape.Kind.ROCK) { g = y + 1; break; }
                if (w == Integer.MIN_VALUE && kind == JoinShape.Kind.WATER) w = y + 1;
            }
            if (g == Integer.MIN_VALUE) g = tall.from(); // at or below from: stays
            ground[i] = g;
            water[i] = w == Integer.MIN_VALUE ? g : Math.max(g, w);
            int wx = (cx << 4) + lx, wz = (cz << 4) + lz;
            double d = g <= tall.from() ? BAND : distance.applyAsDouble(wx + 0.5, wz + 0.5);
            targets[i] = d >= BAND ? new JoinShape.Target(g, water[i], 1, true) : target(g, water[i], d, oldAt(wx, wz));
            any |= !targets[i].own();
        }
        if (!any) return 0;
        LandJoin.Palette ids = new LandJoin.Palette();
        int h = shape.maxY - shape.minY;
        long changed = 0;
        for (int i = 0; i < 256; i++) {
            JoinShape.Target t = targets[i];
            if (t.own()) continue;
            int lx = i & 15, lz = i >> 4, steep = 0;
            if (lx > 0) steep = Math.max(steep, Math.abs(targets[i - 1].ground() - t.ground()));
            if (lx < 15) steep = Math.max(steep, Math.abs(targets[i + 1].ground() - t.ground()));
            if (lz > 0) steep = Math.max(steep, Math.abs(targets[i - 16].ground() - t.ground()));
            if (lz < 15) steep = Math.max(steep, Math.abs(targets[i + 16].ground() - t.ground()));
            short[] rows = new short[h];
            for (int y = minY; y < maxY; y++) rows[y - shape.minY] = ids.id(chunk.getBlockData(lx, y, lz));
            for (int y = shape.minY; y < minY; y++) rows[y - shape.minY] = ids.air();
            short[] out = shape.column(rows, ground[i], t, steep, ids);
            for (int y = minY; y < maxY; y++) {
                if (out[y - shape.minY] == rows[y - shape.minY]) continue;
                chunk.setBlock(lx, y, lz, ids.data(out[y - shape.minY]));
                changed++;
            }
        }
        return changed;
    }
}
