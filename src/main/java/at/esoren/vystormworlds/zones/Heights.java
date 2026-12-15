package at.esoren.vystormworlds.zones;

/**
 * Terrain of one generator as two numbers per column: the first free y above the ground (trees and plants do not
 * count) and the top of the water on it (equal to the ground where it is dry). Must be a pure function of x and z.
 */
interface Heights {
    int floor(int x, int z);

    int water(int x, int z);

    /** The land under a roof that owns this place, or null for open land. */
    default Roofed roofed(int x, int z) { return null; }

    /** Whether a land under a roof can be found here at all. */
    default boolean roofs() { return false; }

    /**
     * Whether the answer here is final. A slow generator ({@link SlowTerrain}) answers roughly while its land is still
     * being worked out; such an answer must never be kept, or the same seed would give other edges in another run.
     */
    default boolean settled(int x, int z) { return true; }

    /** Every eighth column of another source, the rest in between: smooth, cheap, the same for every chunk. */
    final class Coarse {
        static final int STEP = 8;
        private static final int CAPACITY = 1 << 17;
        private final Heights source;
        private final java.util.concurrent.ConcurrentHashMap<Long, Long> nodes = new java.util.concurrent.ConcurrentHashMap<>();

        Coarse(Heights source) { this.source = source; }

        private long node(int ix, int iz) {
            long key = (long) ix << 32 | iz & 0xffffffffL;
            Long known = nodes.get(key);
            if (known != null) return known;
            int x = ix * STEP, z = iz * STEP;
            boolean settled = source.settled(x, z); // asked first: the land may become ready while it is read
            int floor = source.floor(x, z);
            long value = (long) floor << 32 | Math.max(floor, source.water(x, z)) & 0xffffffffL;
            if (!settled) return value; // a rough answer of land that is not worked out yet: asked again next time
            if (nodes.size() > CAPACITY) nodes.clear(); // the values can be computed again at any time
            nodes.put(key, value);
            return value;
        }

        int nodeFloor(int ix, int iz) { return (int) (node(ix, iz) >> 32); }

        int nodeWater(int ix, int iz) { return (int) node(ix, iz); }

        double floor(double x, double z) { return between(x, z, STEP, true); }

        double water(double x, double z) { return between(x, z, STEP, false); }

        private double between(double x, double z, int step, boolean floor) {
            int ix = (int) Math.floor(x / step), iz = (int) Math.floor(z / step);
            double fx = x / step - ix, fz = z / step - iz;
            return ZoneNoise.lerp(ZoneNoise.lerp(value(ix, iz, floor), value(ix + 1, iz, floor), fx),
                    ZoneNoise.lerp(value(ix, iz + 1, floor), value(ix + 1, iz + 1, floor), fx), fz);
        }

        private int value(int ix, int iz, boolean floor) { return floor ? nodeFloor(ix, iz) : nodeWater(ix, iz); }

        /** The land as seen from afar (water counts as its surface), averaged over about 48 blocks. */
        double wide(double x, double z) {
            int ix = (int) Math.floor(x / 24), iz = (int) Math.floor(z / 24);
            double fx = x / 24 - ix, fz = z / 24 - iz;
            return ZoneNoise.lerp(ZoneNoise.lerp(mean(ix, iz), mean(ix + 1, iz), fx), ZoneNoise.lerp(mean(ix, iz + 1), mean(ix + 1, iz + 1), fx), fz);
        }

        private double mean(int ix, int iz) {
            int x = ix * 3, z = iz * 3;
            return (2 * nodeWater(x, z) + nodeWater(x - 2, z) + nodeWater(x + 2, z) + nodeWater(x, z - 2) + nodeWater(x, z + 2)) / 6.0;
        }
    }
}
