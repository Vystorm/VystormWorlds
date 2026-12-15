package at.esoren.vystormworlds.zones;

/** Seeded hashing and smooth value noise. Pure functions of their arguments, so every chunk gets the same answer. */
final class ZoneNoise {
    private ZoneNoise() {}

    static long mix(long h) {
        h = (h ^ (h >>> 33)) * 0xff51afd7ed558ccdL;
        h = (h ^ (h >>> 33)) * 0xc4ceb9fe1a85ec53L;
        return h ^ (h >>> 33);
    }

    static long hash(long seed, long x, long y, long z) {
        return mix(mix(mix(seed ^ x * 0x9E3779B97F4A7C15L) ^ y * 0xC2B2AE3D27D4EB4FL) ^ z * 0x165667B19E3779F9L);
    }

    /** 0 (inclusive) to 1 (exclusive) */
    static double unit(long hash) { return (hash >>> 11) * 0x1.0p-53; }

    static double unit(long seed, long x, long z, int salt) { return unit(hash(seed, x, salt, z)); }

    private static double fade(double t) { return t * t * t * (t * (t * 6 - 15) + 10); }

    static double lerp(double a, double b, double t) { return a + (b - a) * t; }

    static double smooth(double from, double to, double v) {
        double t = clamp((v - from) / (to - from), 0, 1);
        return t * t * (3 - 2 * t);
    }

    static double clamp(double v, double lo, double hi) { return v < lo ? lo : Math.min(v, hi); }

    /** -1..1, features about one unit wide */
    static double at(long seed, double x, double z) {
        long ix = (long) Math.floor(x), iz = (long) Math.floor(z);
        double fx = fade(x - ix), fz = fade(z - iz);
        double a = lerp(unit(hash(seed, ix, 0, iz)), unit(hash(seed, ix + 1, 0, iz)), fx);
        double b = lerp(unit(hash(seed, ix, 0, iz + 1)), unit(hash(seed, ix + 1, 0, iz + 1)), fx);
        return lerp(a, b, fz) * 2 - 1;
    }

    /** -1..1 */
    static double at(long seed, double x, double y, double z) {
        long ix = (long) Math.floor(x), iy = (long) Math.floor(y), iz = (long) Math.floor(z);
        double fx = fade(x - ix), fy = fade(y - iy), fz = fade(z - iz);
        double v = 0;
        for (int dy = 0; dy < 2; dy++) {
            double a = lerp(unit(hash(seed, ix, iy + dy, iz)), unit(hash(seed, ix + 1, iy + dy, iz)), fx);
            double b = lerp(unit(hash(seed, ix, iy + dy, iz + 1)), unit(hash(seed, ix + 1, iy + dy, iz + 1)), fx);
            v += lerp(a, b, fz) * (dy == 0 ? 1 - fy : fy);
        }
        return v * 2 - 1;
    }
}
