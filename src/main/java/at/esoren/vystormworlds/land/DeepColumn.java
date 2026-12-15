package at.esoren.vystormworlds.land;

import java.util.SplittableRandom;
import org.bukkit.util.noise.SimplexNoiseGenerator;

/**
 * The block work of a deeper overworld, without a server: how the new underground below an old chunk is joined to its
 * old bottom, the lava rule, and Worlds' own underground for worlds whose generator cannot be asked.
 *
 * <p>Rows are world y from {@code newMin} up to {@code oldMin + OLD_ROWS} (exclusive). Vanilla fills every open space
 * below y -54 with lava; in a deeper world that would drown all deep caves, so open lava above the lowest
 * {@link DeepPlan#LAVA_ROWS} rows becomes air, as in vanilla's own last rows above the bottom.</p>
 */
public final class DeepColumn {
    /** the old bottom rows that hold the old bedrock floor */
    public static final int OLD_ROWS = 5;

    public enum Kind { AIR, LAVA, WATER, BEDROCK, SOLID }

    /** block ids of one job: what each is, and the few blocks the rules need */
    public interface Blocks {
        Kind kind(short id);
        short air();
        short deepslate();
    }

    private DeepColumn() {}

    /** Whether the old column has anything at its old bottom (void worlds and void columns stay empty below). */
    public static boolean grounded(short[] old, Blocks b) {
        for (short id : old) if (b.kind(id) != Kind.AIR) return true;
        return false;
    }

    /**
     * The joined column.
     *
     * @param fresh rows newMin .. oldMin + OLD_ROWS of the new underground (the generator's column or our own)
     * @param old   rows oldMin .. oldMin + OLD_ROWS of the old chunk
     * @return rows newMin .. oldMin + OLD_ROWS; old blocks stay except the old bedrock, which becomes the new
     *         underground's rock there (deepslate where that is open, so nothing opens into the old land)
     */
    public static short[] join(short[] fresh, short[] old, int newMin, int oldMin, Blocks b) {
        int below = oldMin - newMin, n = below + OLD_ROWS;
        if (fresh.length != n || old.length != OLD_ROWS) throw new IllegalArgumentException("rows " + fresh.length + "/" + old.length + " for " + n);
        short[] out = fresh.clone();
        for (int i = 0; i < OLD_ROWS; i++) {
            short o = old[i];
            if (b.kind(o) != Kind.BEDROCK) { out[below + i] = o; continue; }
            short f = fresh[below + i];
            out[below + i] = b.kind(f) == Kind.SOLID ? f : b.deepslate();
        }
        drain(out, newMin, newMin, oldMin, b);
        return out;
    }

    /**
     * The lava rule on a column whose row 0 is world y {@code firstY}: open lava between {@code newMin + LAVA_ROWS} and
     * {@code oldMin} becomes air; where lava or water of the old height then stands right above air at
     * {@code oldMin - 1}, that block becomes deepslate (a floor, so nothing pours down). Returns the changed rows.
     */
    public static int drain(short[] col, int firstY, int newMin, int oldMin, Blocks b) {
        int changed = 0;
        int from = Math.max(newMin + DeepPlan.LAVA_ROWS, firstY), to = Math.min(oldMin, firstY + col.length);
        for (int y = from; y < to; y++) if (b.kind(col[y - firstY]) == Kind.LAVA) { col[y - firstY] = b.air(); changed++; }
        int floor = oldMin - 1 - firstY;
        if (floor >= 0 && floor + 1 < col.length) {
            Kind above = b.kind(col[floor + 1]);
            if ((above == Kind.LAVA || above == Kind.WATER) && b.kind(col[floor]) == Kind.AIR) { col[floor] = b.deepslate(); changed++; }
        }
        return changed;
    }

    // ------------------------------------------------------------------------------------------ own underground

    /** Ids of the blocks of our own underground. */
    public interface Rock extends Blocks {
        short bedrock();
        short lava();
        short tuff();
        /** deepslate ores: iron, gold, redstone, diamond, lapis, copper */
        short ore(int which);
    }

    /** ore kinds, vanilla-like counts per chunk and per 64 rows of deepslate, blob size */
    static final int IRON = 0, GOLD = 1, REDSTONE = 2, DIAMOND = 3, LAPIS = 4, COPPER = 5;
    static final double[] PER_64_ROWS = {6, 2, 4, 1, 1.2, 1};
    static final int[] SIZE = {9, 9, 8, 6, 7, 8};

    /**
     * Worlds' own underground for one chunk, deterministic from the seed: deepslate with tuff, cheese caves and
     * spaghetti tunnels, lava in the lowest {@link DeepPlan#LAVA_ROWS} rows of open space, a bedrock floor like vanilla
     * (y = newMin always, the four rows above it thinning out) and ore blobs. Caves stay {@code CAVE_GAP} rows below
     * the old bottom so they never open into the old land.
     *
     * @return [z*16 + x][row], rows newMin .. oldMin + OLD_ROWS
     */
    public static short[][] own(long seed, int cx, int cz, int newMin, int oldMin, Rock r) {
        int n = oldMin - newMin + OLD_ROWS;
        short[][] out = new short[256][n];
        SimplexNoiseGenerator cheese = new SimplexNoiseGenerator(seed ^ 0x5EEDCA7EL), tunnelA = new SimplexNoiseGenerator(seed ^ 0x7A11A1L),
                tunnelB = new SimplexNoiseGenerator(seed ^ 0x7A11B2L), tuff = new SimplexNoiseGenerator(seed ^ 0x70FFL);
        SplittableRandom floor = new SplittableRandom(seed ^ (cx * 341873128712L + cz * 132897987541L));
        for (int i = 0; i < 256; i++) {
            int x = (cx << 4) + (i & 15), z = (cz << 4) + (i >> 4);
            short[] col = out[i];
            for (int row = 0; row < n; row++) {
                int y = newMin + row;
                short id = r.deepslate();
                if (y < oldMin - CAVE_GAP && y > newMin + 4 && open(cheese, tunnelA, tunnelB, x, y, z, newMin, oldMin)) id = y < newMin + DeepPlan.LAVA_ROWS ? r.lava() : r.air();
                else if (tuff.noise(x / 24.0, y / 16.0, z / 24.0) > 0.72) id = r.tuff();
                if (y == newMin || y < newMin + 5 && floor.nextInt(5) >= y - newMin) id = r.bedrock();
                col[row] = id;
            }
        }
        ores(seed, cx, cz, newMin, oldMin, r, out);
        return out;
    }

    static final int CAVE_GAP = 3;

    /** cheese caves (big rooms) and spaghetti tunnels; fewer near the very bottom and near the old bottom */
    static boolean open(SimplexNoiseGenerator cheese, SimplexNoiseGenerator a, SimplexNoiseGenerator b, int x, int y, int z, int newMin, int oldMin) {
        double edge = Math.min(Math.min(y - newMin, oldMin - y) / 12.0, 1.0); // 0 at the bottom/old bottom, 1 inside
        double c = cheese.noise(x / 90.0, y / 45.0, z / 90.0) * 0.75 + cheese.noise(x / 30.0, y / 20.0, z / 30.0) * 0.25;
        if (c > 0.62 - 0.12 * edge + (1 - edge) * 0.3) return true;
        double t = 0.07 * edge;
        return Math.abs(a.noise(x / 48.0, y / 32.0, z / 48.0)) < t && Math.abs(b.noise(x / 48.0, y / 32.0, z / 48.0)) < t;
    }

    static void ores(long seed, int cx, int cz, int newMin, int oldMin, Rock r, short[][] out) {
        SplittableRandom rnd = new SplittableRandom(seed * 31 + cx * 1_000_003L + cz);
        int rows = oldMin - newMin;
        for (int kind = 0; kind < PER_64_ROWS.length; kind++) {
            double expected = PER_64_ROWS[kind] * rows / 64.0;
            int count = (int) expected + (rnd.nextDouble() < expected - (int) expected ? 1 : 0);
            for (int k = 0; k < count; k++) {
                // diamonds lean to the bottom like vanilla's trapezoid, the others spread evenly
                int y = kind == DIAMOND ? newMin + (int) (rows * Math.min(rnd.nextDouble(), rnd.nextDouble())) : newMin + rnd.nextInt(rows);
                blob(rnd, r.ore(kind), rnd.nextInt(16), y - newMin, rnd.nextInt(16), SIZE[kind], r, out);
            }
        }
    }

    /** an ore blob of about {@code size} blocks around a point, only in deepslate or tuff, clipped to the chunk */
    static void blob(SplittableRandom rnd, short ore, int x, int row, int z, int size, Rock r, short[][] out) {
        int placed = 0;
        for (int tries = 0; tries < size * 4 && placed < size; tries++) {
            int bx = x + rnd.nextInt(3) - 1 + (tries > size ? rnd.nextInt(3) - 1 : 0);
            int by = row + rnd.nextInt(3) - 1, bz = z + rnd.nextInt(3) - 1;
            if (bx < 0 || bx > 15 || bz < 0 || bz > 15 || by < 0 || by >= out[0].length) continue;
            short at = out[bz << 4 | bx][by];
            if (at == r.deepslate() || at == r.tuff()) { out[bz << 4 | bx][by] = ore; placed++; x = bx; row = by; z = bz; }
        }
    }
}
