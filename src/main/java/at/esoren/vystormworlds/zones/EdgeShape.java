package at.esoren.vystormworlds.zones;

import static at.esoren.vystormworlds.zones.ZoneNoise.at;
import static at.esoren.vystormworlds.zones.ZoneNoise.clamp;
import static at.esoren.vystormworlds.zones.ZoneNoise.lerp;
import static at.esoren.vystormworlds.zones.ZoneNoise.smooth;
import static at.esoren.vystormworlds.zones.ZoneNoise.unit;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The snap system for one zone edge: which voxels of the transition strip are rock, air or water. Pure geometry
 * without Bukkit. Every answer depends only on the seed, the place and the two terrains, never on neighbour chunks or
 * on the order of generation, so the pieces meet at chunk borders by construction.
 *
 * <p>The height difference picks the piece: a gentle slope of rock pieces with boulders, rock steps with ledges, or a
 * cliff with talus, overhangs, pillars, arches and cave mouths. Overhangs come from pushing the face outward by a
 * noise that changes more slowly than the place, so they stay attached to the high side; pillars stand on the ground;
 * arches are anchored in a pillar and in the wall. Nothing floats.
 */
final class EdgeShape {
    static final byte AIR = 0, ROCK = 1, WATER = 2, FALL = 3;
    /** y of the first block above the sea */
    final int sea;

    final Outline zone;
    final double width, half;
    final boolean channel;
    /** how far the edge swings in long curves; less for small zones */
    private final double sweep;
    private final int passEvery;
    private final long seed;
    final Heights below, above;
    final Heights.Coarse low, high;

    /**
     * @param below what is outside the zone (the world, or the world joined with the zones under this one)
     * @param above the zone's own terrain
     */
    EdgeShape(int index, ZoneSet set, long worldSeed, int sea, Heights below, Heights above) {
        this.zone = set.outline(index, worldSeed);
        this.width = set.width();
        this.half = width / 2;
        this.sweep = Math.min(width, 0.06 * zone.zone.narrowest());
        this.channel = set.style() == ZoneSet.Style.SEA;
        this.passEvery = set.passEvery();
        // from the zone itself, not its place in the list: adding, removing or moving another zone leaves this edge as it is
        this.seed = ZoneNoise.hash(worldSeed, zone.id(), 0x5AFE, 0);
        this.sea = sea;
        this.below = below;
        this.above = above;
        this.low = new Heights.Coarse(below);
        this.high = new Heights.Coarse(above);
        this.roofs = below != null && below.roofs() || above != null && above.roofs();
    }

    // ------------------------------------------------------------------ the curved edge

    /** Signed distance to the curved edge line: positive inside the zone. The strip is where it is within half the width. */
    double s(double x, double z) {
        double d = zone.distance(x, z);
        if (Math.abs(d) > half + wobble() + 30) return d;
        return d + sweep * at(seed + 2, x / (7 * width), z / (7 * width)) + 0.34 * width * at(seed, x / (2.3 * width), z / (2.3 * width)) + 0.11 * width * at(seed + 1, x / (0.6 * width), z / (0.6 * width));
    }

    /** How much {@link #s} can differ from the straight distance, and how fast it can change per block. */
    double wobble() { return 0.45 * width + sweep; }

    static final double STEEPEST = 2.5;

    /** 0 = the chunk is entirely outside the strip on the far side, 1 = touches the strip, 2 = entirely inside the zone. */
    int touches(int chunkX, int chunkZ) {
        double x = (chunkX << 4) + 7.5, z = (chunkZ << 4) + 7.5, d = zone.distance(x, z), reach = half + wobble() + 12;
        if (d > reach) return 2;
        if (d < -reach) return 0;
        double s = s(x, z), margin = half + 11 * STEEPEST;
        return s > margin ? 2 : s < -margin ? 0 : 1;
    }

    /** Widens {@code box} {x1, z1, x2, z2} to all land that can decide about a chunk: the ways across the edge near it. */
    void reach(int chunkX, int chunkZ, int[] box) {
        if (channel || passEvery <= 0) return;
        double across = half + wobble() + 70, along = 1.5 * width + 70 + (roofs ? 300 : 0); // a way is at most three widths long, up a roof 600 blocks
        for (Outline.EdgePoint p : zone.edgePoints((chunkX << 4) + 7.5, (chunkZ << 4) + 7.5, passEvery, passReach())) {
            double dx = Math.abs(p.nx()) * across + Math.abs(p.nz()) * along, dz = Math.abs(p.nz()) * across + Math.abs(p.nx()) * along;
            box[0] = Math.min(box[0], (int) Math.floor(p.x() - dx));
            box[1] = Math.min(box[1], (int) Math.floor(p.z() - dz));
            box[2] = Math.max(box[2], (int) Math.ceil(p.x() + dx));
            box[3] = Math.max(box[3], (int) Math.ceil(p.z() + dz));
        }
    }

    /** Direction (unit vector) in which the distance grows. */
    private double[] inward(double x, double z) {
        double gx = s(x + 2, z) - s(x - 2, z), gz = s(x, z + 2) - s(x, z - 2), length = Math.hypot(gx, gz);
        return length < 1e-6 ? new double[] {1, 0} : new double[] {gx / length, gz / length};
    }

    // ------------------------------------------------------------------ profile

    /** Land height difference across the edge, seen over a wide area: positive if the zone is higher. */
    double difference(double x, double z) { return high.wide(x, z) - low.wide(x, z); }

    /**
     * Share of the zone's height at a distance (0 = the land outside, 1 = the zone). {@code push} moves the face of steep
     * edges toward the low side; {@code crag} does the same for the wall under a lake or a fall ({@link #crag}).
     */
    double share(double s, double d, double river, boolean falls, double push, double crag) {
        double t = (d < 0 ? -s : s), m = Math.abs(d);
        double gentle = smooth(-half, half, t);
        double cliff = smooth(26, 44, m);
        // the drop is spread over the whole strip: an even slope with eased ends, a little uneven from the rock pushes
        double slope = ramp((t + 0.25 * push + half) / width);
        double w = lerp(gentle, slope, smooth(4, 14, m));
        double k = steep(m);
        if (k > 0) { // too high to walk on this width: a steep slope of ledges, each a short rock face, never one wall
            double p = t + push, x = clamp((p + half) / width, 0, 1), n = Math.max(2, Math.round(m / 12.0)), q = x * n;
            double ledges = (Math.floor(q) + smooth(0.5, 0.92, q - Math.floor(q))) / n;
            w = lerp(w, ledges, k);
        }
        if (river > 0) w = lerp(w, falls ? t + crag > 1 ? 1 : 0 : Math.max(w, smooth(lerp(-0.8 * half, -9, cliff), -1.5, t + crag)), river); // beside a lake the land stays up to its rim
        w = clamp(w, 0, 1);
        return d < 0 ? 1 - w : w;
    }

    /** 0 where the height difference can be walked as an even slope over the strip, 1 where it is far too high */
    /** the highest a way across is carried over the land beside it */
    static final double MAX_BANK = 10;

    double steep(double m) { return smooth(1.6, 2.4, m / width); }

    /** 0..1 over 0..1: straight in the middle, eased at both ends (no kink where the strip meets the land) */
    static double ramp(double x) {
        x = clamp(x, 0, 1);
        double e = 0.18;
        if (x < e) return x * x / (2 * e * (1 - e));
        if (x > 1 - e) return 1 - (1 - x) * (1 - x) / (2 * e * (1 - e));
        return (x - e / 2) / (1 - e);
    }

    /**
     * A slope down into the sea gets a shore: land falls to a beach just above the water, then a shelf goes down to the
     * sea floor. {@code h} is a height on the slope between the low (wet) side {@code lo} and the high side {@code hi}.
     */
    double shore(double h, double lo, double hi) {
        if (hi - lo < 6 || lo >= sea - 1 || hi <= sea + 2) return h;
        double u = (h - lo) / (hi - lo), under = sea - 1 - lo, over = hi - sea - 1;
        double p = clamp(under / (under + over), 0.15, 0.5), q = Math.min(0.14, 11 / width);
        if (u < p) return lo + under * (u / p);
        if (u < p + q) return sea - 1 + 2 * (u - p) / q;
        return sea + 1 + over * ((u - p - q) / (1 - p - q));
    }

    /** whether the lower side of a column is under the sea (and the higher one dry above it) */
    private boolean shoreAt(int a, int wa, int b, int wb) {
        if (channel) return false;
        boolean lowA = a <= b;
        int lo = lowA ? a : b, wlo = lowA ? wa : wb, hi = lowA ? b : a;
        return lo < sea && wlo >= sea && hi > sea + 2;
    }

    /**
     * How far a very high wall, or the one under a lake or a fall, stands out here: rock steps that grow toward the foot, with buttresses and
     * gullies. Never negative and nothing at the top, so the rim stays where it holds the water.
     */
    private double crag(int x, int y, int z, double foot, double lip) {
        double drop = lip - foot, under = lip - y;
        if (drop < 6 || under < 2) return 0;
        double scale = clamp(drop / 80, 1, 2.2), size = (5.5 + 2 * at(seed + 60, x / 40.0, z / 40.0)) * Math.max(1, drop / 50), reach = Math.min((0.28 + 0.12 * scale) * half, 0.42 * drop);
        double step = Math.floor((under + 0.45 * size * at(seed + 61, x / (12 * scale), z / (12 * scale))) / size) * size / drop;
        double out = reach * Math.pow(clamp(step, 0, 1), 1.25) * (0.75 + 0.5 * at(seed + 62, x / 21.0, z / 21.0));
        double buttress = 4.5 * scale * at(seed + 63, x / (10 * scale), y / (26 * scale), z / (10 * scale)) + 1.4 * at(seed + 64, x / 4.0, y / 3.5, z / 4.0);
        return Math.max(0.6 * out, out + buttress * smooth(2, 9, under)) * smooth(0, 10, half - Math.abs(s(x, z)));
    }

    /** 0..1: water above the sea runs on the higher side within a few blocks. */
    double river(double x, double z, double d) { return Math.abs(d) < 3 ? 0 : water(d > 0 ? high : low, x, z).near; }

    /** Water above the sea: how near (0..1) and how high it stands. */
    private record Water(double near, int level) {
        static final Water NONE = new Water(0, 0);
    }

    private Water water(Heights.Coarse up, double x, double z) {
        int step = Heights.Coarse.STEP, ix = (int) Math.floor(x / step), iz = (int) Math.floor(z / step);
        double best = 0;
        int level = 0;
        for (int i = ix - 1; i <= ix + 2; i++) for (int k = iz - 1; k <= iz + 2; k++) {
            int water = up.nodeWater(i, k);
            if (water <= sea || water <= up.nodeFloor(i, k)) continue;
            best = Math.max(best, 1 - smooth(8, 15, Math.hypot(i * step - x, k * step - z)));
            level = Math.max(level, water);
        }
        return best == 0 ? Water.NONE : new Water(best, level);
    }

    /**
     * Whether water near the edge may fall over it here. A river always does; a wide lake is held by a rock rim and
     * spills over in a few places only. The place on the edge line decides for all land before and behind it, so a fall
     * runs over every rock step below its lip.
     */
    boolean falls(double x, double z, double d) {
        double s = s(x, z);
        double[] n = inward(x, z);
        x -= n[0] * s;
        z -= n[1] * s;
        Heights.Coarse up = d > 0 ? high : low;
        int step = Heights.Coarse.STEP, ix = (int) Math.round(x / step), iz = (int) Math.round(z / step), wet = 0;
        for (int i = ix - 4; i <= ix + 4; i++) for (int k = iz - 4; k <= iz + 4; k++) {
            int water = up.nodeWater(i, k);
            if (water > sea && water > up.nodeFloor(i, k)) wet++;
        }
        return wet < 34 || at(seed + 50, x / 24, z / 24) > 0.5;
    }

    /** Coarse joined ground without pieces, for places outside the own chunk. */
    double ground(double x, double z) {
        double s = s(x, z);
        if (s <= -half) return low.floor(x, z);
        if (s >= half) return high.floor(x, z);
        double d = difference(x, z);
        double river = river(x, z, d);
        double a = low.floor(x, z), b = high.floor(x, z), h = lerp(a, b, share(s, d, river, river > 0 && falls(x, z, d), 0, 0));
        if (river == 0 && shoreAt((int) Math.round(a), (int) Math.round(low.water(x, z)), (int) Math.round(b), (int) Math.round(high.water(x, z)))) h = shore(h, Math.min(a, b), Math.max(a, b));
        return channel(h, s);
    }

    private double channel(double ground, double s) {
        if (!channel) return ground;
        double depth = 1 - smooth(0.30 * half, 0.92 * half, Math.abs(s));
        return lerp(ground, Math.min(ground, sea - 4 - 14 * depth), depth);
    }

    // ------------------------------------------------------------------ pieces

    private record Rock(double x, double z, double lift, double tiltX, double tiltZ, double ground, boolean loose) {}

    private record Pillar(double x, double z, double radius, double top, double ax, double az, double archTop) {}

    /** A cave mouth in a high flank, or ({@code gate}) a gate through the wall of a land under a roof, rising from {@code y} to {@code y2}. */
    private record Cave(double x1, double z1, double x2, double z2, double y, double radius, double y2, boolean gate) {}

    /** A walkable way across the edge: a straight line at an even gradient, as an open cut or (where deep enough) a tunnel. */
    private record Pass(double x1, double z1, double y1, double x2, double z2, double y2, boolean tunnel, boolean roofed) {}

    /** Whether a land under a roof takes part in this edge: its ways up are longer. */
    private final boolean roofs;

    /** How far from an edge place a way across can reach along the edge. */
    private double passReach() { return 2.2 * width + wobble() + 40 + (roofs ? 300 : 0); }

    /** The pieces near one chunk, computed once per chunk. Not thread-safe; one per chunk job. */
    final class Pieces {
        private final Map<Long, Rock> rocks = new HashMap<>();
        private final List<Pillar> pillars = new ArrayList<>();
        private final List<Cave> caves = new ArrayList<>();
        private final List<Pass> passes = new ArrayList<>();
        private static final int ROCK = 9, PILLAR = 34, CAVE = 46, GATE = 120;

        Pieces(int x0, int z0, int x1, int z1) {
            if (channel) return;
            cells(x0 - 30, z0 - 30, x1 + 30, z1 + 30, PILLAR, this::pillar);
            cells(x0 - 50, z0 - 50, x1 + 50, z1 + 50, CAVE, this::cave);
            int gates = (int) (half + wobble() + GATE * 0.6 + 12);
            if (above != null && below != null) cells(x0 - gates, z0 - gates, x1 + gates, z1 + gates, GATE, this::gate);
            double cx = (x0 + x1) / 2.0, cz = (z0 + z1) / 2.0;
            if (passEvery > 0) for (Outline.EdgePoint point : zone.edgePoints(cx, cz, passEvery, passReach())) pass(point);
        }

        /** The gates near the chunk as {x1, z1, y1, x2, z2, y2} (floor heights), for tests and probes. */
        List<double[]> gates() {
            List<double[]> list = new ArrayList<>();
            for (Cave c : caves) if (c.gate) list.add(new double[] {c.x1, c.z1, c.y - 0.7 * c.radius, c.x2, c.z2, c.y2 - 0.7 * c.radius});
            return list;
        }

        private interface Cell { void at(int ix, int iz, double x, double z); }

        private void cells(int x0, int z0, int x1, int z1, int size, Cell cell) {
            for (int ix = Math.floorDiv(x0, size); ix <= Math.floorDiv(x1, size); ix++)
                for (int iz = Math.floorDiv(z0, size); iz <= Math.floorDiv(z1, size); iz++)
                    cell.at(ix, iz, (ix + 0.15 + 0.7 * unit(seed, ix, iz, size)) * size, (iz + 0.15 + 0.7 * unit(seed, ix, iz, size + 1)) * size);
        }

        private void pillar(int ix, int iz, double x, double z) {
            double d = difference(x, z), m = Math.abs(d), t = (d < 0 ? -1 : 1) * s(x, z);
            if (m < 34 || steep(m) < 0.5 || t > -11 || t < -30 || unit(seed, ix, iz, 70) > 0.62 || river(x, z, d) > 0) return;
            double foot = ground(x, z), radius = 3.6 + 4 * unit(seed, ix, iz, 71);
            double[] n = inward(x, z);
            double sign = d < 0 ? -1 : 1, reach = -t + 13, ax = x + n[0] * sign * reach, az = z + n[1] * sign * reach;
            double wall = ground(ax, az), drop = wall - foot;
            if (drop < 20) return;
            double top = foot + drop * (0.45 + 0.45 * unit(seed, ix, iz, 72));
            boolean arch = unit(seed, ix, iz, 73) < 0.6 && drop > 26;
            if (arch) top = foot + drop * (0.62 + 0.25 * unit(seed, ix, iz, 72));
            pillars.add(new Pillar(x, z, radius, top, ax, az, arch ? top - 1 : Double.NEGATIVE_INFINITY));
        }

        private void cave(int ix, int iz, double x, double z) {
            double s = s(x, z);
            if (Math.abs(s) > CAVE * 0.6 || unit(seed, ix, iz, 80) > 0.5) return;
            double[] n = inward(x, z);
            double ex = x - n[0] * s, ez = z - n[1] * s, d = difference(ex, ez);
            if (Math.abs(d) < 36 || steep(Math.abs(d)) < 0.3 || Math.abs(s(ex, ez)) > 6 || river(ex, ez, d) > 0) return;
            double sign = d < 0 ? -1 : 1, depth = 16 + 12 * unit(seed, ix, iz, 81);
            double foot = ground(ex - n[0] * sign * 5, ez - n[1] * sign * 5), radius = 2.6 + 2 * unit(seed, ix, iz, 82);
            if (foot < sea + 1) foot = sea + 1;
            if (ground(ex + n[0] * sign * depth, ez + n[1] * sign * depth) < foot + 3 * radius + 6) return;
            double turn = (unit(seed, ix, iz, 83) - 0.5) * 1.1, c = Math.cos(turn), si = Math.sin(turn);
            double dx = (n[0] * c - n[1] * si) * sign, dz = (n[0] * si + n[1] * c) * sign;
            caves.add(new Cave(ex - dx * 9, ez - dz * 9, ex + dx * depth, ez + dz * depth, foot + radius * 0.75, radius, foot + radius * 0.75, false));
        }

        /**
         * A gate into a land under a roof: a wide tunnel from the ground on the other side of the strip, through the
         * flank, to where the cavern opens behind its wall. It rises or falls evenly; where the cavern floor lies deep
         * it ends high in the cave wall, where it lies too high there is no gate.
         */
        private void gate(int ix, int iz, double x, double z) {
            if (unit(seed, ix, iz, 85) > 0.75) return;
            double s = s(x, z);
            if (Math.abs(s) > GATE * 0.6) return;
            double ex = x, ez = z, deep = half + 4;
            double[] n = inward(x, z);
            for (int step = 0; step < 4 && Math.abs(s) > 1; step++) { // onto the curved edge line
                n = inward(ex, ez);
                ex -= n[0] * s;
                ez -= n[1] * s;
                s = s(ex, ez);
            }
            if (Math.abs(s) > 6 || Math.floorDiv((int) Math.floor(ex), GATE) != ix || Math.floorDiv((int) Math.floor(ez), GATE) != iz) return; // one gate per cell, where its edge runs
            Roofed inner = above.roofed((int) Math.floor(ex + n[0] * deep), (int) Math.floor(ez + n[1] * deep));
            Roofed outer = below.roofed((int) Math.floor(ex - n[0] * deep), (int) Math.floor(ez - n[1] * deep));
            if ((inner == null) == (outer == null)) return;
            Roofed roof = inner != null ? inner : outer;
            double sign = inner != null ? 1 : -1, radius = 3.6 + 2 * unit(seed, ix, iz, 86);
            double turn = (unit(seed, ix, iz, 87) - 0.5) * 0.6, c = Math.cos(turn), si = Math.sin(turn);
            double dx = (n[0] * c - n[1] * si) * sign, dz = (n[0] * si + n[1] * c) * sign;
            double[] a = along(ex, ez, -dx, -dz, sign, -(half - 1)), b = along(ex, ez, dx, dz, sign, half - 1.5);
            if (a == null || b == null) return;
            double length = Math.hypot(b[0] - a[0], b[1] - a[1]), foot = Math.max(sea + 1, ground(a[0], a[1]));
            double end = Math.max(roof.walkFloor((int) Math.floor(b[0]), (int) Math.floor(b[1])), foot - 0.7 * length);
            if (end - foot > 0.7 * length || end + 2 * radius > roof.ceiling((int) Math.floor(b[0]), (int) Math.floor(b[1])) - 10) return;
            caves.add(new Cave(a[0], a[1], b[0], b[1], foot + radius * 0.7, radius, end + radius * 0.7, true));
        }

        /** Walks from a place on the edge line until the distance (seen from the roofed side) reaches {@code target}. */
        private double[] along(double x, double z, double dx, double dz, double sign, double target) {
            for (int i = 0; i < 3 * half + 30; i++) {
                double px = x + dx * i, pz = z + dz * i, inside = sign * s(px, pz);
                if (target < 0 ? inside <= target : inside >= target) return new double[] {px, pz};
            }
            return null;
        }

        private void pass(Outline.EdgePoint p) {
            double[] edge = onStrip(p.x(), p.z(), p.nx(), p.nz(), 0);
            if (roofs && roof(p, edge)) return;
            double d = difference(edge[0], edge[1]), length = 0;
            // even gradient of at most one block in two: the higher the edge, the longer the way along it
            double need = Math.abs(d) / 0.5, across = width;
            if (Math.min(low.floor(edge[0], edge[1]), high.floor(edge[0], edge[1])) < sea) across = 0.45 * width; // only from the shore on
            if (need > across) length = Math.min(3 * width, Math.sqrt(need * need - across * across));
            double side = (ZoneNoise.hash(seed, p.id(), 90, 0) & 1) == 0 ? 0.5 : -0.5, tx = -p.nz() * length * side, tz = p.nx() * length * side;
            double[] a = onStrip(edge[0] - tx, edge[1] - tz, p.nx(), p.nz(), -half), b = onStrip(edge[0] + tx, edge[1] + tz, p.nx(), p.nz(), half);
            double ya = low.floor(a[0], a[1]), yb = high.floor(b[0], b[1]);
            if (ya < sea && yb < sea) return;
            if (ya < sea) { a = shore(a, b); ya = sea + 1; }
            if (yb < sea) { b = shore(b, a); yb = sea + 1; }
            if (Math.abs(yb - ya) > 0.8 * Math.hypot(b[0] - a[0], b[1] - a[1])) return; // too steep to walk
            for (int i = 1; i < 24; i++) {
                double x = lerp(a[0], b[0], i / 24.0), z = lerp(a[1], b[1], i / 24.0);
                if (river(x, z, difference(x, z)) > 0) return; // the river has this place, the next way is not far
            }
            passes.add(new Pass(a[0], a[1], Math.max(ya, sea + 1), b[0], b[1], Math.max(yb, sea + 1), Math.abs(yb - ya) > 34 && ZoneNoise.hash(seed, p.id(), 91, 0) % 5 < 2, false));
        }

        /**
         * The way up the flank of a land under a roof: a long ramp along the flank, from the ground on the other side to
         * the top of the face, cut into the rock as a gallery or running inside it as a tunnel. It ends right behind the
         * face, where the wall in front of the cavern is solid, so it never opens the cavern.
         *
         * @return whether this edge place belongs to such a land (then no ordinary way is made here)
         */
        private boolean roof(Outline.EdgePoint p, double[] edge) {
            double deep = half + 4;
            Roofed inner = above.roofed((int) Math.floor(edge[0] + p.nx() * deep), (int) Math.floor(edge[1] + p.nz() * deep));
            Roofed outer = below.roofed((int) Math.floor(edge[0] - p.nx() * deep), (int) Math.floor(edge[1] - p.nz() * deep));
            if (inner == null && outer == null) return false;
            if (inner != null && outer != null) return true;
            double d = difference(edge[0], edge[1]), need = Math.abs(d) / 0.5, across = half + 4;
            double length = Math.min(600, Math.sqrt(Math.max(0, need * need - across * across)));
            double side = (ZoneNoise.hash(seed, p.id(), 90, 0) & 1) == 0 ? 0.5 : -0.5, tx = -p.nz() * length * side, tz = p.nx() * length * side;
            // where the flank is a slope (not a face) the ramp runs over the whole strip, so it stays on the slope instead of
            // standing on a thin ridge of rock high over the low side
            boolean slope = steep(Math.abs(d)) < 0.999;
            double from = inner != null || slope ? -half : -4, to = inner == null || slope ? half : 4;
            double[] a = onStrip(edge[0] - tx, edge[1] - tz, p.nx(), p.nz(), from), b = onStrip(edge[0] + tx, edge[1] + tz, p.nx(), p.nz(), to);
            double ya = Math.max(sea + 1, low.floor(a[0], a[1])), yb = Math.max(sea + 1, high.floor(b[0], b[1]));
            if (Math.abs(yb - ya) > 0.8 * Math.hypot(b[0] - a[0], b[1] - a[1])) return true;
            passes.add(new Pass(a[0], a[1], ya, b[0], b[1], yb, true, true));
            return true;
        }

        /** Where the way from the water to {@code land} leaves the water for good. */
        private double[] shore(double[] water, double[] land) {
            for (int i = 47; i >= 0; i--) {
                double x = lerp(water[0], land[0], i / 48.0), z = lerp(water[1], land[1], i / 48.0);
                if (ground(x, z) < sea) return new double[] {lerp(water[0], land[0], (i + 1) / 48.0), lerp(water[1], land[1], (i + 1) / 48.0)};
            }
            return water;
        }

        /** The place on the line through (x, z) along the normal where the curved distance is {@code target}. */
        private double[] onStrip(double x, double z, double nx, double nz, double target) {
            double from = target - 2 * wobble() - 4, to = target + 2 * wobble() + 4;
            for (int i = 0; i < 13; i++) {
                double middle = (from + to) / 2;
                if (s(x + nx * middle, z + nz * middle) < target) from = middle; else to = middle;
            }
            return new double[] {x + nx * from, z + nz * from};
        }

        private Rock rock(int ix, int iz) {
            return rocks.computeIfAbsent((long) ix << 32 | iz & 0xffffffffL, key -> {
                double x = (ix + 0.1 + 0.8 * unit(seed, ix, iz, 1)) * ROCK, z = (iz + 0.1 + 0.8 * unit(seed, ix, iz, 2)) * ROCK;
                double ground = ground(x, z), gx = (ground(x + 5, z) - ground(x - 5, z)) / 10, gz = (ground(x, z + 5) - ground(x, z - 5)) / 10;
                double slope = Math.hypot(gx, gz);
                boolean stands = slope > 0.22 + 0.25 * unit(seed, ix, iz, 3);
                boolean loose = !stands && unit(seed, ix, iz, 4) < 0.05 + 0.5 * slope;
                double lift = stands ? (unit(seed, ix, iz, 5) - 0.4) * 2.6 : loose ? 1.4 + 2.4 * unit(seed, ix, iz, 5) : 0;
                return new Rock(x, z, lift, clamp(gx, -2.2, 2.2) * 0.9, clamp(gz, -2.2, 2.2) * 0.9, ground, loose);
            });
        }
    }

    // ------------------------------------------------------------------ one column

    /** The result for one column; y runs from {@link #from} (below it the owner's own ground stays untouched). */
    static final class Column {
        int from, to;
        byte[] voxels = new byte[64];
        /** true: the zone owns the ground under this column */
        boolean inZone;
        /** the column lies on a way across the edge */
        boolean path;
        /** a loose boulder or a standing piece covers it */
        boolean rocky;
        /** the ground here without rock pieces and boulders; under the sea it is sea floor, whatever stands on it */
        double bed;
        /** 0..1 mixing share of the zone's materials */
        double share;
        double s;
        /** floor of a canyon dug here before the land was joined, and how high rubble fills it; MIN_VALUE: none */
        int dug = Integer.MIN_VALUE, filled = Integer.MIN_VALUE;

        byte get(int y) { return y < from ? ROCK : y >= to ? AIR : voxels[y - from]; }

        private void range(int low, int high) {
            from = low;
            to = high;
            if (voxels.length < high - low) voxels = new byte[high - low + 32];
        }
    }

    /**
     * @param a   ground outside the zone in this column, {@code wa} its water top (equal to a if dry)
     * @param b   the zone's ground in this column, {@code wb} its water top
     * @param min lowest y that may be built or opened, {@code max} the world's top
     * @return false if the column is outside the strip (nothing to do)
     */
    boolean column(Pieces pieces, int x, int z, int a, int wa, int b, int wb, int min, int max, Column out) {
        double s = s(x, z);
        out.s = s;
        out.inZone = s > 0;
        out.path = out.rocky = false;
        if (Math.abs(s) >= half) return false;
        double d = difference(x, z), river = channel ? 0 : river(x, z, d), m = Math.abs(d), sign = d < 0 ? -1 : 1, t = s * sign;
        out.share = smooth(-0.7 * half, 0.7 * half, s + 0.12 * width * at(seed + 5, x / 9.0, z / 9.0));
        double taper = smooth(0, 10, half - Math.abs(s));
        boolean falls = river > 0 && falls(x, z, d);
        Water pool = channel ? Water.NONE : water(d > 0 ? low : high, x, z); // above the sea, on the lower side
        int dryA = a, dryB = b;
        if (river > 0 && !falls) { // the rim that holds a lake
            int level = water(d > 0 ? high : low, x, z).level;
            double rim = level + 1.4 + 1.5 * at(seed + 51, x / 6.0, z / 6.0) - 7 * smooth(7, 13, t);
            if (t < 13 && river > 0.3) { if (d > 0) b = (int) Math.round(Math.max(b, rim)); else a = (int) Math.round(Math.max(a, rim)); }
        }
        boolean wet = channel || a < sea && wa >= sea || b < sea && wb >= sea;

        // rock pieces and boulders: the nearest piece lifts or lowers the ground as a block with its own flat, tilted top
        double lift = 0;
        double steps = smooth(8, 20, m), cliff = smooth(26, 44, m), riser = cliff * (1 - smooth(6, 11, Math.abs(t)));
        double buttress = 0;
        Rock near = null;
        if (pieces != null) {
            int ix = Math.floorDiv(x, Pieces.ROCK), iz = Math.floorDiv(z, Pieces.ROCK);
            near = null;
            double first = 1e9, second = 1e9;
            for (int i = ix - 1; i <= ix + 1; i++) for (int k = iz - 1; k <= iz + 1; k++) {
                Rock rock = pieces.rock(i, k);
                double q = Math.hypot(rock.x - x - 0.5, rock.z - z - 0.5);
                if (q < first) { second = first; first = q; near = rock; } else if (q < second) second = q;
            }
            buttress = near.lift * 0.9;
            if (near.loose && river == 0 && pool.near == 0) {
                double radius = near.lift + 0.8;
                if (first < radius) { lift = Math.sqrt(radius * radius - first * first) * 0.9; out.rocky = true; }
            } else if (near.lift != 0 && river == 0 && pool.near == 0) {
                double top = near.ground + near.lift + near.tiltX * (x - near.x) + near.tiltZ * (z - near.z);
                lift = clamp(top - ground(x, z), -3, 4);
                if (second - first < 1.1) lift -= 1.0; // the joint between two pieces
                out.rocky = true;
            }
            lift *= taper * (1 - riser);
        }

        boolean beach = river == 0 && shoreAt(a, wa, b, wb);
        double k = steep(m);
        double amount = channel ? 0 : taper * (1 - river) * (steps * 4.5 + cliff * (2.5 + clamp((m - 44) * 0.09, 0, 7))) * (0.35 + 0.65 * k);
        double wide = 26 + 1.3 * amount;
        double plain = channel(level(a, b, share(s, d, river, falls, 0, 0), beach), s) + lift;
        out.bed = plain - lift;

        // ways across the edge
        double way = 1e9, wayY = 0;
        boolean tunnel = false, gallery = false;
        if (pieces != null) for (Pass pass : pieces.passes) {
            double dx = pass.x2 - pass.x1, dz = pass.z2 - pass.z1, q = clamp(((x + 0.5 - pass.x1) * dx + (z + 0.5 - pass.z1) * dz) / (dx * dx + dz * dz), 0, 1);
            double bend = 5 * at(seed + 9, (pass.x1 + q * dx) / 30, (pass.z1 + q * dz) / 30) * Math.sin(Math.PI * q);
            double length = Math.hypot(dx, dz), side = Math.hypot(x + 0.5 - pass.x1 - q * dx + dz / length * bend, z + 0.5 - pass.z1 - q * dz - dx / length * bend);
            if (side < way) { way = side; wayY = lerp(pass.y1, pass.y2, clamp((q - 0.08) / 0.84, 0, 1)); tunnel = pass.tunnel; gallery = pass.roofed; }
        }
        double cutTop = Double.POSITIVE_INFINITY, fillTop = Double.NEGATIVE_INFINITY, tubeFrom = 0, tubeTo = 0;
        if (way < 200 && near != null) {
            double beside = Math.max(0, way - 3.2 - 0.8 * at(seed + 10, x / 7.0, z / 7.0));
            double uneven = Math.min(1, beside / 4);
            beside = Math.max(0, beside + uneven * (1.6 * near.lift * (near.loose ? 0 : 1) + 2.2 * at(seed + 12, x / 11.0, z / 11.0)));
            double grow = beside * (1.5 + 0.8 * at(seed + 11, x / 17.0, z / 17.0)) + (beside > 0 ? 0.6 * lift : 0);
            double end = smooth(0, 7, half - Math.abs(s));
            double level = Math.floor(wayY);
            if (tunnel && plain > level + 11) {
                if (way < 3.4) { tubeFrom = level; tubeTo = level + 3 + Math.sqrt(Math.max(0, 3.4 * 3.4 - way * way)); }
            } else cutTop = level + (gallery ? Math.min(grow, 3.5 + 0.4 * beside) : grow) + (1 - end) * 200; // up a roof: a gallery, never a notch through the flank
            // a low way lies on a slope, a high one on a steep ridge of rock, never on a wide heap
            double ridge = smooth(7, 26, level - plain) * k; // on an even slope a way on a bank, not on a ridge
            fillTop = level - beside * lerp(1.35, 7 + 3 * at(seed + 13, x / 8.0, z / 8.0), ridge) - (1 - end) * 200;
            if (wet && plain < sea && fillTop < sea + 1) fillTop = Double.NEGATIVE_INFINITY;
            // the ramp up a roofed flank and a way by the sea never stand on a tall spine of rock: at most a low bank
            // over the land beside them; where they would hang higher they are left out, the next way across is not far
            double bank = gallery || wet ? plain + MAX_BANK : Double.POSITIVE_INFINITY;
            fillTop = Math.min(fillTop, bank);
            out.path = way < 3.2 && end > 0.2 && wayY <= bank + 1 && (wayY >= plain - 1 || cutTop < 1e9 || tubeTo > 0);
        }

        int bottom = (int) Math.floor(Math.min(Math.min(a, b), plain)) - 4, top = (int) Math.ceil(Math.max(Math.max(Math.max(a, b), Math.max(wa, wb)), plain)) + 10;
        if (channel) bottom = Math.min(bottom, sea - 24);
        if (fillTop > top) top = (int) fillTop + 2;
        if (pieces != null) for (Cave c : pieces.caves) if (c.gate) bottom = Math.min(bottom, gateFloor(c, x, z)); // a gate may lead down into a cavern
        bottom = Math.max(min, bottom);
        top = Math.min(max, Math.max(bottom + 1, top));
        out.range(bottom, top);

        double fallTop = !channel && d > 0 && wb > dryB && wb > sea ? wb : !channel && d < 0 && wa > dryA && wa > sea ? wa : Double.NEGATIVE_INFINITY;
        double poolTop = channel || pool.near == 0 || t > 0 ? 0 : d > 0 ? wa > dryA ? wa : 0 : wb > dryB ? wb : 0;
        int surface = bottom;
        double foot = Math.min(a, b), lip = Math.max(a, b);
        // a high face is never one even wall; a lower one that drops into the sea neither (its steps start above the
        // water, so no notch ever opens beside it)
        boolean wetFoot = d > 0 ? a < sea && wa >= sea : b < sea && wb >= sea;
        double high = channel ? 0 : cliff * smooth(45, 80, m) * k, wetWall = channel || !wetFoot || beach ? 0 : cliff * smooth(18, 40, m) * k;
        boolean craggy = (river > 0 || high > 0 || wetWall > 0) && Math.abs(b - a) > 5;
        double[] crags = craggy ? new double[top - bottom] : null;
        for (int y = bottom; y < top; y++) {
            boolean rock;
            if (craggy) crags[y - bottom] = crag(x, y, z, foot, lip);
            double tall = Math.max(high, wetWall * smooth(sea + 1, sea + 5, y));
            if (amount > 0.2 || craggy) {
                double lean = at(seed + 20, x / wide, y / (wide * 0.5), z / wide) + 0.13 * at(seed + 21, x / 9.0, y / 5.0, z / 9.0);
                double upper = smooth(0.35, 0.85, (y - Math.min(a, b)) / Math.max(1.0, Math.abs(b - a)));
                double push = amount * (0.75 * lean + 0.55 * upper * (1 - 0.8 * tall)) + cliff * buttress * (1 - river) + (craggy ? tall * crags[y - bottom] : 0);
                rock = y + 0.5 < channel(level(a, b, share(s, d, river, falls, push, craggy ? crags[y - bottom] : 0), beach), s) + lift;
            } else rock = y + 0.5 < plain;
            if (rock && y >= cutTop) rock = false;
            if (!rock && y < fillTop) rock = true;
            if (pieces != null) {
                if (!rock && y < cutTop) rock = pillar(pieces, x, y, z);
                if (rock && y >= bottom + 2 && river == 0 && cave(pieces, x, y, z)) rock = false;
            }
            if (rock && y >= tubeFrom && y < tubeTo) rock = false;
            out.voxels[y - bottom] = rock ? ROCK : AIR;
            if (rock) surface = y + 1;
        }
        // a dry column never opens below the sea next to a wet one; a hollow of the land itself that is this deep runs into
        // the strip and is filled by a slope, not by a wall at the strip's border
        if (!wet && surface < sea) {
            double inside = half - Math.abs(s), filled = (s > 0 ? b : a) + 1.1 * inside + Math.min(inside, 5) * at(seed + 14, x / 8.0, z / 8.0);
            int pond = s > 0 ? wb : wa;
            for (int y = surface; y < Math.min(sea, top); y++) out.voxels[y - bottom] = y < filled ? ROCK : y < pond ? WATER : AIR;
        }
        if (wet) for (int y = Math.min(top, sea) - 1; y >= bottom; y--) if (out.voxels[y - bottom] != ROCK) out.voxels[y - bottom] = WATER; // also under ledges
        // a river that meets the edge: still water up to the lip, then a fall
        if (fallTop > sea && river > 0.35 && surface < fallTop) {
            if (t > (falls ? 1 : 6)) for (int y = surface; y < Math.min(top, fallTop); y++) out.voxels[y - bottom] = WATER;
            else if (falls) for (int y = (int) Math.min(top, fallTop) - 1; y >= bottom && out.voxels[y - bottom] == AIR; y--) // over every rock step and down again
                if (t + (craggy && y > bottom ? crags[y - bottom - 1] : 0) > -2.6) out.voxels[y - bottom] = FALL;
        }
        // a pond or river of the lower side that reaches into the strip keeps its water
        if (poolTop > sea) for (int y = surface; y < Math.min(top, poolTop); y++) out.voxels[y - bottom] = WATER;
        return true;
    }

    private double level(int a, int b, double share, boolean beach) {
        double h = a + (b - a) * share;
        return beach ? shore(h, Math.min(a, b), Math.max(a, b)) : h;
    }

    /** A column just outside a chunk, worked out from the shape alone (no chunk is loaded); null outside the strip. */
    interface Beside { Column at(int x, int z); }

    private static final int BESIDE = 10, LARGEST = 700;

    /**
     * Takes away rock corners that hang on nothing: the noise of two steep pieces can cut one off now and then. Looks a
     * few blocks over the chunk border, so the chunk next door comes to the same answer.
     *
     * @param columns 16 x 16, {@code z << 4 | x}; null = not in the strip
     */
    static void tidy(Column[] columns, Beside beside) {
        Map<Integer, Column> next = new HashMap<>();
        java.util.Set<Integer> known = new java.util.HashSet<>();
        for (int i = 0; i < 256; i++) {
            Column c = columns[i];
            if (c == null) continue;
            for (int y = c.from + 1; y < c.to; y++) {
                int first = spot(i & 15, y, i >> 4);
                if (c.get(y) != ROCK || c.get(y - 1) == ROCK || known.contains(first)) continue;
                List<Integer> part = new ArrayList<>(List.of(first));
                java.util.Set<Integer> seen = new java.util.HashSet<>(part);
                boolean held = false;
                for (int n = 0; n < part.size() && !held; n++) {
                    int at = part.get(n), px = (at & 63) - 16, pz = (at >> 6 & 63) - 16, py = (at >> 12) - 2048;
                    held = part.size() > LARGEST;
                    for (int side = 0; side < 6 && !held; side++) {
                        int nx = px + (side == 0 ? 1 : side == 1 ? -1 : 0), nz = pz + (side == 2 ? 1 : side == 3 ? -1 : 0), ny = py + (side == 4 ? 1 : side == 5 ? -1 : 0);
                        if (nx < -BESIDE || nz < -BESIDE || nx > 15 + BESIDE || nz > 15 + BESIDE) { held = true; break; }
                        Column other = nx >= 0 && nz >= 0 && nx < 16 && nz < 16 ? columns[nz << 4 | nx] : next.computeIfAbsent(spot(nx, 0, nz), key -> beside.at(nx, nz));
                        if (other == null || ny <= other.from) held = true;
                        else if (other.get(ny) == ROCK && seen.add(spot(nx, ny, nz))) part.add(spot(nx, ny, nz));
                    }
                }
                known.addAll(seen);
                if (held) continue;
                for (int at : part) {
                    int px = (at & 63) - 16, pz = (at >> 6 & 63) - 16;
                    if (px < 0 || pz < 0 || px > 15 || pz > 15) continue;
                    Column own = columns[pz << 4 | px];
                    own.voxels[(at >> 12) - 2048 - own.from] = AIR;
                }
            }
        }
    }

    private static int spot(int x, int y, int z) { return (y + 2048) << 12 | (z + 16) << 6 | x + 16; }

    private boolean pillar(Pieces pieces, int x, int y, int z) {
        for (Pillar p : pieces.pillars) {
            double dx = x + 0.5 - p.x, dz = z + 0.5 - p.z;
            if (y < p.top) {
                double dist = Math.hypot(dx, dz);
                if (dist < p.radius + 3) {
                    double waist = p.radius * (0.82 + 0.25 * at(seed + 30, p.x / 3, y / 7.0, p.z / 3)) + 1.1 * at(seed + 31, x / 4.0, y / 4.0, z / 4.0);
                    if (dist < Math.max(1.8, waist)) return true;
                }
            }
            if (y <= p.archTop) {
                double lx = p.ax - p.x, lz = p.az - p.z, q = clamp((dx * lx + dz * lz) / (lx * lx + lz * lz), 0, 1);
                double side = Math.hypot(dx - q * lx, dz - q * lz), thick = 3.2 + 7 * Math.pow(Math.abs(2 * q - 1), 2.2);
                if (side < 2.3 + 0.7 * at(seed + 32, x / 5.0, z / 5.0) && y > p.archTop - thick) return true;
            }
        }
        return false;
    }

    /** Lowest y a gate opens in a column, minus a margin; MAX_VALUE where it does not come near. */
    private static int gateFloor(Cave c, int x, int z) {
        double dx = c.x2 - c.x1, dz = c.z2 - c.z1, q = clamp(((x + 0.5 - c.x1) * dx + (z + 0.5 - c.z1) * dz) / (dx * dx + dz * dz), 0, 1);
        if (Math.hypot(x + 0.5 - c.x1 - q * dx, z + 0.5 - c.z1 - q * dz) > c.radius + 2) return Integer.MAX_VALUE;
        return (int) Math.floor(lerp(c.y, c.y2, q) - c.radius) - 2;
    }

    // ------------------------------------------------------------------ land under a roof

    /** The land under a roof on one side of the edge at a place, or null. */
    Roofed roofed(boolean zoneSide, int x, int z) {
        Heights side = zoneSide ? above : below;
        return side == null ? null : side.roofed(x, z);
    }

    /**
     * Whether a land under a roof keeps its own hollow at a voxel of the strip. Only behind a wall of rock along the flank,
     * thicker at the foot (a slope of rubble) and under the ceiling (a vault): the cavern ends in a natural cave wall and
     * never opens toward the other side. The way up ends in front of it.
     *
     * @param inside distance from the edge line into the roofed side; {@code floor} and {@code ceiling} of the cavern there
     */
    boolean hollow(Column c, int x, int y, int z, double inside, double floor, double ceiling) {
        if (inside < 8) return false;
        double wall = 10 + 10 * (0.5 + 0.5 * at(seed + 70, x / 40.0, z / 40.0)) + 16 * (1 - smooth(0, 24, y - floor)) + 14 * (1 - smooth(0, 30, ceiling - y))
                + 2.5 * at(seed + 71, x / 16.0, y / 11.0, z / 16.0);
        return inside > Math.min(half - 3, wall);
    }

    private boolean cave(Pieces pieces, int x, int y, int z) {
        for (Cave c : pieces.caves) {
            double dx = c.x2 - c.x1, dz = c.z2 - c.z1, q = clamp(((x + 0.5 - c.x1) * dx + (z + 0.5 - c.z1) * dz) / (dx * dx + dz * dz), 0, 1);
            double side = Math.hypot(x + 0.5 - c.x1 - q * dx, z + 0.5 - c.z1 - q * dz);
            if (side > c.radius + 2) continue;
            if (c.gate) {
                double middle = lerp(c.y, c.y2, q), radius = c.radius + 0.7 * at(seed + 41, x / 5.0, y / 5.0, z / 5.0);
                if (y + 0.5 > middle - c.radius * 0.7 && Math.hypot(side, (y + 0.5 - middle) * 0.75) < radius) return true;
                continue;
            }
            double radius = c.radius * (1.1 - 0.45 * q) + 0.8 * at(seed + 40, x / 4.0, y / 4.0, z / 4.0);
            if (y + 0.5 > c.y - radius * 0.7 && Math.hypot(side, y + 0.5 - c.y) < radius) return true;
        }
        return false;
    }
}
