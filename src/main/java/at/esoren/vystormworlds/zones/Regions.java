package at.esoren.vystormworlds.zones;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The regions of a mix: an endless pattern of large cells with bent borders, each drawn for one of the generators or for
 * the world's own land. All generators of the mix see the same pattern. Seen by one of them, the cells of those above it
 * in the list are taken out and their neighbours grow into the room: the upper one covers that place anyway and carries
 * the border there, so every border is made once and nothing changes where the lower ones meet.
 */
final class Regions {
    /** how far borders bend, and how long the curves are, in cells */
    private static final double BEND = 0.1, CURVE = 0.9, RIPPLE = 0.025, SHORT = 0.27;
    /** bending makes distances grow this much faster per block at most places */
    private static final double STRETCH = 1.3;
    private static final int AROUND = 2, KNOWN = 8192;

    private final double size;
    /** upper end of each generator's share, 0..1; above the last one lies the world's own land */
    private final double[] shares;
    private final int own;
    private final long seed;
    private final Map<Long, double[][][]> cells = new ConcurrentHashMap<>();
    private final Map<Long, Map<Long, Object>> points = new ConcurrentHashMap<>();

    Regions(double size, double[] shares, int own, long worldSeed) {
        this.size = size;
        this.shares = shares;
        this.own = own;
        this.seed = ZoneNoise.hash(worldSeed, (long) size, 0x3E610, 0);
    }

    /** Cumulated shares. Generators without a number get as much as the world's own land: what is left, evenly. */
    static double[] shares(List<Zone> mixes) {
        double given = 0;
        int open = 1;
        for (Zone mix : mixes) if (mix.percent() > 0) given += mix.percent(); else open++;
        double total = Math.max(100, given), each = Math.max(0, total - given) / open, sum = 0;
        double[] ends = new double[mixes.size()];
        for (int i = 0; i < ends.length; i++) ends[i] = (sum += mixes.get(i).percent() > 0 ? mixes.get(i).percent() : each) / total;
        return ends;
    }

    long id() { return ZoneNoise.hash(seed, own, 0x1D, 0); }

    /** Generator of a cell: its place in the mix, or -1 for the world's own land. */
    private int drawn(long cx, long cz) {
        double value = ZoneNoise.unit(seed + 7, cx, cz, 1);
        for (int i = 0; i < shares.length; i++) if (value < shares[i]) return i;
        return -1;
    }

    /**
     * The cell borders near one cell as planes: {@code [other][mine] = {nx, nz, offset}}, the distance to the border of
     * one foreign and one own cell. Null = only own cells, an empty array = none.
     */
    private double[][][] planes(long cx, long cz) {
        List<double[]> mine = new ArrayList<>(), others = new ArrayList<>();
        for (long x = cx - AROUND; x <= cx + AROUND; x++) for (long z = cz - AROUND; z <= cz + AROUND; z++) {
            int drawn = drawn(x, z);
            if (drawn >= 0 && drawn < own) continue;
            double[] place = {x - cx + 0.2 + 0.6 * ZoneNoise.unit(seed, x, z, 2), z - cz + 0.2 + 0.6 * ZoneNoise.unit(seed, x, z, 3)};
            (drawn == own ? mine : others).add(place);
        }
        if (mine.isEmpty()) return new double[0][][];
        if (others.isEmpty()) return new double[][][] {{}};
        double[][][] planes = new double[others.size()][mine.size()][];
        for (int i = 0; i < planes.length; i++) for (int k = 0; k < planes[i].length; k++) {
            double[] a = mine.get(k), b = others.get(i);
            double dx = a[0] - b[0], dz = a[1] - b[1], length = Math.hypot(dx, dz);
            planes[i][k] = new double[] {dx / length, dz / length, (b[0] * b[0] + b[1] * b[1] - a[0] * a[0] - a[1] * a[1]) / (2 * length)};
        }
        return planes;
    }

    private double bent(double value, double u, double v, int salt) {
        return value + BEND * ZoneNoise.at(seed + salt, u / CURVE, v / CURVE) + RIPPLE * ZoneNoise.at(seed + salt + 4, u / SHORT, v / SHORT);
    }

    /** Signed distance to the border of this generator's regions: positive inside. Right near a border, smaller than true far away. */
    double distance(double x, double z) {
        double u = x / size, v = z / size;
        double bu = bent(u, u, v, 4), bv = bent(v, u, v, 5);
        long cx = (long) Math.floor(bu), cz = (long) Math.floor(bv);
        long key = cx << 32 | cz & 0xffffffffL;
        double[][][] planes = cells.get(key);
        if (planes == null) {
            if (cells.size() > KNOWN) cells.clear();
            cells.put(key, planes = planes(cx, cz));
        }
        if (planes.length == 0) return -size;
        double px = bu - cx, pz = bv - cz, inside = 1;
        for (double[][] other : planes) {
            if (other.length == 0) return size;
            double best = -1;
            for (double[] plane : other) best = Math.max(best, px * plane[0] + pz * plane[1] + plane[2]);
            inside = Math.min(inside, best);
        }
        return inside * size / STRETCH;
    }

    // ------------------------------------------------------------------ points along the borders

    private static final Object NONE = new Object();

    /** Points about {@code spacing} blocks apart on the borders, the same ones whoever asks. */
    List<Outline.EdgePoint> edgePoints(double x, double z, double spacing, double reach) {
        List<Outline.EdgePoint> list = new ArrayList<>();
        for (long i = (long) Math.floor((x - reach) / spacing) - 1; i <= (long) Math.floor((x + reach) / spacing) + 1; i++)
            for (long k = (long) Math.floor((z - reach) / spacing) - 1; k <= (long) Math.floor((z + reach) / spacing) + 1; k++)
                if (candidate(i, k, spacing) instanceof Outline.EdgePoint p && Math.hypot(p.x() - x, p.z() - z) <= reach && chosen(p, i, k, spacing)) list.add(p);
        return list;
    }

    /** Where two points come too close the one with the larger number stays. */
    private boolean chosen(Outline.EdgePoint p, long i, long k, double spacing) {
        for (long a = i - 2; a <= i + 2; a++) for (long b = k - 2; b <= k + 2; b++)
            if (candidate(a, b, spacing) instanceof Outline.EdgePoint o && o.id() > p.id() && Math.hypot(o.x() - p.x(), o.z() - p.z()) < spacing * 0.6) return false;
        return true;
    }

    private Object candidate(long i, long k, double spacing) {
        Map<Long, Object> known = points.computeIfAbsent(Double.doubleToLongBits(spacing), s -> new ConcurrentHashMap<>());
        if (known.size() > KNOWN * 8) known.clear();
        return known.computeIfAbsent(i << 32 | k & 0xffffffffL, key -> {
            double cx = (i + 0.5) * spacing, cz = (k + 0.5) * spacing, x = cx, z = cz, d = distance(x, z);
            if (Math.abs(d) > spacing) return NONE;
            double nx = 0, nz = 0;
            for (int step = 0; step < 12; step++) {
                double gx = (distance(x + 2, z) - distance(x - 2, z)) / 4, gz = (distance(x, z + 2) - distance(x, z - 2)) / 4, g = Math.hypot(gx, gz);
                if (g < 0.2) return NONE; // the middle of a narrow piece: no clear direction
                nx = gx / g;
                nz = gz / g;
                if (Math.abs(d) < 0.25) return new Outline.EdgePoint(x, z, nx, nz, ZoneNoise.hash(seed, i, own, k));
                x -= d / g * nx;
                z -= d / g * nz;
                if (Math.hypot(x - cx, z - cz) > spacing * 0.75) return NONE;
                d = distance(x, z);
            }
            return NONE;
        });
    }
}
