package at.esoren.vystormworlds;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * An extra area filter of a pregeneration (1.25.0): only the chunks of the ring plan that lie in a rectangle, a polygon
 * or the transition bands of generator zones. The plan still hands chunks out nearest first; the area only skips
 * those outside. Text form ({@link #spec}) is saved with the job. Pure logic, except {@link Zones}, whose test is
 * bound to the world's zone generator when the job runs.
 */
sealed interface PregenArea permits PregenArea.Rect, PregenArea.Polygon, PregenArea.Zones {
    /** whether a chunk belongs to the area */
    boolean contains(int chunkX, int chunkZ);

    /** the text form, read back by {@link #parse} */
    String spec();

    /** A rectangle in chunk coordinates, both corners included. */
    record Rect(int minX, int minZ, int maxX, int maxZ) implements PregenArea {
        public Rect {
            if (minX > maxX) { int t = minX; minX = maxX; maxX = t; }
            if (minZ > maxZ) { int t = minZ; minZ = maxZ; maxZ = t; }
        }

        /** from two block corners */
        static Rect ofBlocks(double x1, double z1, double x2, double z2) {
            return new Rect((int) Math.floor(x1) >> 4, (int) Math.floor(z1) >> 4, (int) Math.floor(x2) >> 4, (int) Math.floor(z2) >> 4);
        }

        @Override public boolean contains(int x, int z) { return x >= minX && x <= maxX && z >= minZ && z <= maxZ; }

        @Override public String spec() { return "rect " + minX + " " + minZ + " " + maxX + " " + maxZ; }
    }

    /** A polygon in block coordinates (at least three corners); a chunk belongs when its centre lies inside. */
    record Polygon(double[] xs, double[] zs) implements PregenArea {
        public Polygon {
            if (xs.length != zs.length || xs.length < 3) throw new IllegalArgumentException("a polygon needs at least 3 corners");
            xs = xs.clone();
            zs = zs.clone();
        }

        @Override public boolean contains(int chunkX, int chunkZ) {
            double x = chunkX * 16 + 8, z = chunkZ * 16 + 8;
            boolean in = false;
            for (int i = 0, j = xs.length - 1; i < xs.length; j = i++) {
                if ((zs[i] > z) != (zs[j] > z) && x < (xs[j] - xs[i]) * (z - zs[i]) / (zs[j] - zs[i]) + xs[i]) in = !in;
            }
            return in;
        }

        double minX() { double m = xs[0]; for (double v : xs) m = Math.min(m, v); return m; }
        double maxX() { double m = xs[0]; for (double v : xs) m = Math.max(m, v); return m; }
        double minZ() { double m = zs[0]; for (double v : zs) m = Math.min(m, v); return m; }
        double maxZ() { double m = zs[0]; for (double v : zs) m = Math.max(m, v); return m; }

        @Override public String spec() {
            StringBuilder out = new StringBuilder("polygon");
            for (int i = 0; i < xs.length; i++) out.append(' ').append(num(xs[i])).append(' ').append(num(zs[i]));
            return out.toString();
        }

        @Override public boolean equals(Object o) {
            return o instanceof Polygon p && java.util.Arrays.equals(xs, p.xs) && java.util.Arrays.equals(zs, p.zs);
        }

        @Override public int hashCode() { return 31 * java.util.Arrays.hashCode(xs) + java.util.Arrays.hashCode(zs); }

        @Override public String toString() { return spec(); }
    }

    /** Only the chunks within {@code band} blocks of a generator zone edge; the test comes from the running world. */
    final class Zones implements PregenArea {
        /** the test of one chunk, bound by the server side; null = nothing bound yet (then every chunk counts) */
        interface Test { boolean nearEdge(int chunkX, int chunkZ, double band); }

        final int band;
        private volatile Test test;

        Zones(int band) { this.band = Math.max(0, Math.min(512, band)); }

        void bind(Test test) { this.test = test; }

        boolean bound() { return test != null; }

        @Override public boolean contains(int x, int z) {
            Test t = test;
            return t == null || t.nearEdge(x, z, band);
        }

        @Override public String spec() { return "zones " + band; }

        @Override public boolean equals(Object o) { return o instanceof Zones z && z.band == band; }

        @Override public int hashCode() { return band; }
    }

    private static String num(double v) { return v == Math.rint(v) ? Long.toString((long) v) : Double.toString(v); }

    /** Reads {@link #spec}; null for "" or "none"; throws {@link IllegalArgumentException} on a broken text. */
    static PregenArea parse(String text) {
        if (text == null) return null;
        String t = text.strip();
        if (t.isEmpty() || t.equalsIgnoreCase("none")) return null;
        String[] p = t.split("\\s+");
        try {
            switch (p[0].toLowerCase(Locale.ROOT)) {
                case "rect" -> {
                    if (p.length != 5) throw new IllegalArgumentException("rect needs 4 numbers");
                    return new Rect(Integer.parseInt(p[1]), Integer.parseInt(p[2]), Integer.parseInt(p[3]), Integer.parseInt(p[4]));
                }
                case "polygon" -> {
                    if (p.length < 7 || (p.length - 1) % 2 != 0) throw new IllegalArgumentException("polygon needs pairs of numbers, at least 3");
                    List<double[]> pts = new ArrayList<>();
                    for (int i = 1; i < p.length; i += 2) pts.add(new double[] {Double.parseDouble(p[i]), Double.parseDouble(p[i + 1])});
                    return polygon(pts);
                }
                case "zones" -> { return new Zones(p.length > 1 ? Integer.parseInt(p[1]) : 64); }
                default -> throw new IllegalArgumentException("unknown area " + p[0]);
            }
        } catch (NumberFormatException bad) {
            throw new IllegalArgumentException("bad number in area: " + bad.getMessage(), bad);
        }
    }

    static Polygon polygon(List<double[]> points) {
        double[] xs = new double[points.size()], zs = new double[points.size()];
        for (int i = 0; i < xs.length; i++) { xs[i] = points.get(i)[0]; zs[i] = points.get(i)[1]; }
        return new Polygon(xs, zs);
    }
}
