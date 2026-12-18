package at.esoren.vystormworlds.land;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * How new land is joined to the land a world already had, after the world's generator was changed. Pure, no server.
 * Within {@code band} blocks of the old land the new ground runs from the old surface heights to the new generator's
 * ({@link #target}); the band edge wanders with a slow noise, high differences get a few broad rock steps (as the
 * edges of generator zones have), steep joined slopes show rock instead of grass, seas meet at sea level and old lakes
 * reach a little way in. {@link #column} then moves one column of the new land to its joined height: deep rock stays,
 * the middle is stretched or pressed, the surface with everything on it (plants, trees, snow) moves as a whole.
 * Every answer depends only on the place, the seed and the old land, so the pieces meet at chunk borders.
 */
final class JoinShape {
    /** what a block is for the join (by name, so it works without a server) */
    enum Kind { AIR, WATER, THING, SOIL, ROCK }

    /** first y above the sea (water fills up to SEA - 1), as in vanilla */
    final int sea;
    final OldLand land;
    final int band, minY, maxY;
    private final long seed;
    /** taller terrain (1.28.0): null for an ordinary join */
    final Tall tall;

    /**
     * Taller vanilla terrain: the land below {@code from} is exactly as before, above it the new land is {@code stretch}
     * times as tall. Near the old land the peaks are brought down to the height the old terrain had there.
     */
    record Tall(int from, double stretch) {
        /** the old top slide of vanilla terrain (normal 240, amplified 304 = its {@code from}): nothing grew above it */
        static final int OLD_SLIDE = 240, OLD_SLIDE_SIZE = 16;

        /** the ground the land had before taller terrain, worked out from the new ground */
        double before(int newGround) {
            if (newGround <= from) return newGround;
            double was = from + (newGround - from) / Math.max(1, stretch);
            int slide = Math.max(from, OLD_SLIDE);
            return was <= slide ? was : slide + OLD_SLIDE_SIZE * (1 - Math.exp(-(was - slide) / OLD_SLIDE_SIZE));
        }
    }

    JoinShape(OldLand land, long seed, int band, int minY, int maxY, int sea) { this(land, seed, band, minY, maxY, sea, null); }

    JoinShape(OldLand land, long seed, int band, int minY, int maxY, int sea, Tall tall) {
        this.tall = tall;
        this.land = land;
        this.seed = seed;
        this.band = Math.max(16, band);
        this.minY = minY;
        this.maxY = maxY;
        this.sea = sea;
    }

    /** blocks around a chunk whose outline columns can matter */
    int reach() { return band + (int) Math.ceil(0.2 * band) + 4; }

    /** whether a chunk is far from the old land (nothing to join anywhere in it) */
    boolean far(int cx, int cz) {
        long key = OldLand.key(cx, cz);
        Boolean known = farCache.get(key);
        if (known != null) return known;
        int r = (reach() >> 4) + 1;
        boolean far = true;
        for (int dz = -r; dz <= r && far; dz++) for (int dx = -r; dx <= r; dx++) if (land.isOld(cx + dx, cz + dz)) { far = false; break; }
        if (farCache.size() > 65_536) farCache.clear();
        farCache.put(key, far);
        return far;
    }

    private final Map<Long, Boolean> farCache = new ConcurrentHashMap<>();

    // ------------------------------------------------------------------------------------------ blend

    /**
     * The joined surface of one column.
     *
     * @param ground first free y above the ground
     * @param water  first free y above the water (== ground if dry)
     * @param share  0 = the old land's height, 1 = the new land's own
     * @param own    true where the column keeps the new land untouched
     */
    record Target(int ground, int water, double share, boolean own) {}

    /** @param newGround first free y above the new land's ground, {@code newWater} its water top */
    Target target(OldLand.Field f, int x, int z, int newGround, int newWater) {
        int ownWater = Math.max(newGround, newWater);
        if (tall != null) return tallTarget(f, newGround, ownWater);
        if (f == null || !f.known() || f.distance() >= reach()) return new Target(newGround, ownWater, 1, true);
        double d = f.distance();
        double wobble = 0.18 * band * Noise.at(seed, x / (0.8 * band), z / (0.8 * band)) * Math.min(1, d / 16);
        double t = clamp((d + wobble) / band, 0, 1);
        double delta = newGround - f.ground();
        double w = share(t, Math.abs(delta), x, z);
        if (w >= 0.999) return new Target(newGround, ownWater, 1, true);
        int tg = (int) Math.round(f.ground() + delta * w);
        boolean newWet = newWater > newGround;
        double wetness = f.wet() * (1 - w) + (newWet ? w : 0);
        int water = tg;
        if (wetness >= 0.5) {
            if (tg < sea) water = sea;
            else if (w < 0.3 && !Double.isNaN(f.waterLevel()) && f.waterLevel() > tg + 0.5) water = (int) Math.round(f.waterLevel());
        } else if (tg < sea && f.wet() > 0 && newWet) water = sea; // two seas meet
        return new Target(tg, water, w, false);
    }

    /**
     * Taller terrain: only land that rises above {@link Tall#from} differs from the old land. Near the old land it is
     * brought down to the height it had before, rising smoothly to its full height at the end of the band. Land below
     * {@code from} is never touched (there old and new land are the same).
     */
    Target tallTarget(OldLand.Field f, int newGround, int ownWater) {
        if (f == null || !f.known()) return new Target(newGround, ownWater, 1, true);
        return fadeTarget(newGround, ownWater, f.distance());
    }

    /** taller land {@code distance} blocks from where it must have its old height (existing land, a zone edge) */
    Target fadeTarget(int newGround, int ownWater, double distance) {
        if (newGround <= tall.from() || distance >= band) return new Target(newGround, ownWater, 1, true);
        double w = smooth(0, 1, Math.max(0, distance) / band);
        double before = tall.before(newGround);
        int tg = (int) Math.round(before + (newGround - before) * w);
        if (tg >= newGround) return new Target(newGround, ownWater, 1, true);
        int water = ownWater > newGround ? tg + (ownWater - newGround) : tg; // a mountain lake moves down with its ground
        return new Target(tg, water, w, false);
    }

    /**
     * A taller-terrain target applied only to the vanilla share of a place (1.28.0, worlds with generator zones): land of a
     * plugin generator (share 0) keeps its height, a transition strip is moved by its vanilla part.
     */
    Target share(Target t, int newGround, int newWater, double vanillaShare) {
        int ownWater = Math.max(newGround, newWater);
        if (vanillaShare >= 0.999) return t;
        if (vanillaShare <= 0.001) return new Target(newGround, ownWater, 1, true);
        int tg = (int) Math.round(newGround + (t.ground() - newGround) * vanillaShare);
        if (tg >= newGround) return new Target(newGround, ownWater, 1, true);
        return new Target(tg, ownWater > newGround ? tg + (ownWater - newGround) : tg, t.share(), false);
    }

    /** share of the new height at relative band position t (0 = at the old land): a smooth rise with broad steps where the difference is high */
    double share(double t, double difference, int x, int z) {
        double gentle = smooth(0, 1, t);
        double steps = 0.55 * smooth(14, 48, difference);
        if (steps <= 0) return gentle;
        double q = t * 3, i = Math.floor(q), frac = q - i;
        double lip = 0.5 + 0.12 * Noise.at(seed + 7, x / 23.0, z / 23.0);
        double stair = Math.min(1, (i + smooth(lip, 1, frac)) / 3);
        return lerp(gentle, smooth(0, 1, stair), steps);
    }

    // ------------------------------------------------------------------------------------------ one column

    /** block ids of a column job: what each is, and the ids of the few blocks the join places itself */
    interface Blocks {
        Kind kind(short id);
        /** clay or mud: the floor of a pond that lies dry now grows over */
        boolean wetFloor(short id);
        short air();
        short water();
        short grass();
        short dirt();
        short stone();
        short andesite();
    }

    /**
     * The joined column: for every world row from {@link #minY} up to {@link #maxY}, the block id.
     *
     * @param rows      the new land's column, rows minY..maxY
     * @param newGround its first free y above the ground
     * @param steep     largest difference of the joined ground to a neighbouring column (bare rock on steep slopes)
     */
    short[] column(short[] rows, int newGround, Target target, int steep, Blocks ids) {
        int h = maxY - minY;
        short[] out = new short[h];
        int shift = target.ground() - newGround;
        if (shift == 0) System.arraycopy(rows, 0, out, 0, h);
        else {
            int anchor = Math.max(minY + 1, Math.min(target.ground(), newGround) - 20);
            for (int y = minY; y < maxY; y++) {
                double s0 = source(y, target.ground(), newGround, anchor), s1 = source(y + 1, target.ground(), newGround, anchor);
                out[y - minY] = pick(rows, ids, s0, s1);
            }
        }
        if (target.own()) return out;
        boolean dried = false;
        for (int y = Math.max(minY, target.ground()); y < maxY; y++) {
            short b = out[y - minY];
            Kind kind = ids.kind(b);
            if (y < target.water()) { if (kind != Kind.WATER) out[y - minY] = ids.water(); }
            else if (kind == Kind.WATER) { out[y - minY] = ids.air(); dried = true; }
        }
        int top = target.ground() - 1;
        if (dried && target.water() == target.ground() && top > minY && ids.wetFloor(out[top - minY])) {
            out[top - minY] = ids.grass();
            if (ids.wetFloor(out[top - 1 - minY])) out[top - 1 - minY] = ids.dirt();
        }
        // a hollow under the sea next to the old land is not left as a dry pit
        if (target.water() == target.ground()) for (int y = top; y >= Math.max(minY, target.ground() - 3); y--)
            if (ids.kind(out[y - minY]) == Kind.WATER) out[y - minY] = ids.stone();
        if (steep >= 3 && target.share() > 0.02) {
            short rock = steep >= 6 ? ids.stone() : ids.andesite();
            for (int y = top; y >= Math.max(minY, target.ground() - 3); y--)
                if (ids.kind(out[y - minY]) == Kind.SOIL) out[y - minY] = rock;
        }
        return out;
    }

    /** the row of the new column a world row shows: identity deep down, stretched or pressed in between, moved near the top */
    static double source(double y, int ground, int newGround, int anchor) {
        int shift = ground - newGround;
        if (shift == 0 || y <= anchor) return y;
        int coverTop = ground - 4, newCover = newGround - 4;
        if (y >= coverTop) return y - shift;
        return anchor + (y - anchor) * (double) (newCover - anchor) / (coverTop - anchor);
    }

    /** the block a world row shows: the highest solid one of the rows it covers (so a pressed column keeps its cover) */
    private short pick(short[] rows, Blocks ids, double s0, double s1) {
        int n = rows.length;
        double top = minY + n;
        if (s0 >= top) return ids.air();
        if (s1 > top) s1 = top;
        if (s1 - s0 < 1.5) {
            int row = (int) Math.floor((s0 + s1) / 2) - minY;
            return row < 0 ? rows[0] : row >= n ? ids.air() : rows[row];
        }
        int lo = Math.max(0, (int) Math.floor(s0) - minY), hi = Math.min(n, (int) Math.ceil(s1) - minY);
        for (int r = hi - 1; r >= lo; r--) { Kind k = ids.kind(rows[r]); if (k == Kind.SOIL || k == Kind.ROCK) return rows[r]; }
        return rows[Math.max(0, Math.min(n - 1, (int) Math.floor(s0) - minY))];
    }

    // ------------------------------------------------------------------------------------------ helpers

    static double clamp(double v, double lo, double hi) { return v < lo ? lo : v > hi ? hi : v; }
    static double lerp(double a, double b, double t) { return a + (b - a) * t; }
    static double smooth(double a, double b, double v) { double t = clamp((v - a) / (b - a), 0, 1); return t * t * (3 - 2 * t); }

    /** smooth value noise in [-1, 1], deterministic by seed and place */
    static final class Noise {
        private Noise() {}

        static double at(long seed, double x, double z) {
            int ix = (int) Math.floor(x), iz = (int) Math.floor(z);
            double fx = x - ix, fz = z - iz, sx = fx * fx * (3 - 2 * fx), sz = fz * fz * (3 - 2 * fz);
            double a = corner(seed, ix, iz), b = corner(seed, ix + 1, iz), c = corner(seed, ix, iz + 1), d = corner(seed, ix + 1, iz + 1);
            return lerp(lerp(a, b, sx), lerp(c, d, sx), sz);
        }

        private static double corner(long seed, int x, int z) {
            long h = seed ^ 0x9E3779B97F4A7C15L * x ^ 0xC2B2AE3D27D4EB4FL * z;
            h ^= h >>> 31; h *= 0x7FB5D329728EA185L; h ^= h >>> 27; h *= 0x81DADEF4BC2DD44DL; h ^= h >>> 33;
            return (h >>> 11) * 0x1.0p-53 * 2 - 1;
        }
    }
}
