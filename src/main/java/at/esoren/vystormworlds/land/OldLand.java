package at.esoren.vystormworlds.land;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * The land a world had before its generator was changed: which chunks already have terrain (they are never generated
 * again) and, along the outline of that land, the surface height and water of every outermost column. Fixed when the
 * generator changed; the new land is blended towards these heights. Immutable after building, thread-safe.
 */
final class OldLand {
    static final int FORMAT = 1;
    /** marks an outline column whose height is not known (unreadable chunk) */
    static final short UNKNOWN = Short.MIN_VALUE;

    private final Set<Long> chunks;
    /** per old chunk at the outline: {index (z << 4 | x), ground, water} triples of its outermost columns */
    private final Map<Long, short[]> edges;

    private OldLand(Set<Long> chunks, Map<Long, short[]> edges) { this.chunks = chunks; this.edges = edges; }

    /** a chunk key (same layout as the zones code) */
    static long key(int x, int z) { return (long) x << 32 | z & 0xffffffffL; }
    static int keyX(long key) { return (int) (key >> 32); }
    static int keyZ(long key) { return (int) key; }

    static OldLand empty() { return new OldLand(Set.of(), Map.of()); }

    int chunkCount() { return chunks.size(); }
    int edgeChunks() { return edges.size(); }

    boolean isOld(int cx, int cz) { return chunks.contains(OldLand.key(cx, cz)); }

    boolean isEmpty() { return chunks.isEmpty(); }

    /** every old chunk (keys as {@link #key}) */
    Set<Long> keys() { return java.util.Collections.unmodifiableSet(chunks); }

    /** the old chunks at the outline (the ones next to land that is not old) */
    Set<Long> outlineChunks() { return java.util.Collections.unmodifiableSet(edges.keySet()); }

    /** the box of all old chunks {minX, minZ, maxX, maxZ} (chunk coordinates), null if there are none */
    int[] bounds() {
        if (chunks.isEmpty()) return null;
        int[] b = {Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE};
        for (long k : chunks) {
            int x = OldLand.keyX(k), z = OldLand.keyZ(k);
            b[0] = Math.min(b[0], x); b[1] = Math.min(b[1], z); b[2] = Math.max(b[2], x); b[3] = Math.max(b[3], z);
        }
        return b;
    }

    // ------------------------------------------------------------------------------------------ building

    /** collects scanned chunks; {@link #build} works out the outline */
    static final class Builder implements RegionScan.Sink {
        private final Map<Long, RegionScan.Chunk> found = new HashMap<>();
        private int without;

        @Override public synchronized void chunk(RegionScan.Chunk c) {
            if (c.terrain()) found.put(OldLand.key(c.x(), c.z()), c); else without++;
        }

        int skipped() { return without; }

        /** marks a chunk as old land with the given heights (tests and loaded chunks) */
        Builder add(int cx, int cz, short[] ground, short[] water) { chunk(new RegionScan.Chunk(cx, cz, true, ground, water)); return this; }

        OldLand build() {
            Set<Long> keys = new HashSet<>(found.keySet());
            Map<Long, short[]> edges = new HashMap<>();
            for (RegionScan.Chunk c : found.values()) {
                boolean outline = false;
                for (int dz = -1; dz <= 1 && !outline; dz++) for (int dx = -1; dx <= 1; dx++)
                    if (!keys.contains(OldLand.key(c.x() + dx, c.z() + dz))) { outline = true; break; }
                if (!outline) continue;
                List<Short> out = new ArrayList<>();
                for (int lz = 0; lz < 16; lz++) for (int lx = 0; lx < 16; lx++) {
                    if (lx > 0 && lx < 15 && lz > 0 && lz < 15) continue;
                    if (!touchesNew(keys, (c.x() << 4) + lx, (c.z() << 4) + lz)) continue;
                    int i = lz << 4 | lx;
                    out.add((short) i);
                    out.add(c.ground() == null ? UNKNOWN : c.ground()[i]);
                    out.add(c.water() == null ? UNKNOWN : c.water()[i]);
                }
                short[] a = new short[out.size()];
                for (int i = 0; i < a.length; i++) a[i] = out.get(i);
                if (a.length > 0) edges.put(OldLand.key(c.x(), c.z()), a);
            }
            return new OldLand(keys, edges);
        }

        private static boolean touchesNew(Set<Long> keys, int x, int z) {
            for (int dz = -1; dz <= 1; dz++) for (int dx = -1; dx <= 1; dx++)
                if (!keys.contains(OldLand.key((x + dx) >> 4, (z + dz) >> 4))) return true;
            return false;
        }
    }

    // ------------------------------------------------------------------------------------------ the field

    /** one outline column near a place */
    record Edge(int x, int z, int ground, int water) {
        boolean known() { return ground != UNKNOWN; }
        boolean wet() { return water > ground; }
    }

    /** outline columns within {@code reach} blocks of a block box (chunk coordinates of the box corners) */
    List<Edge> edgesNear(int x0, int z0, int x1, int z1, int reach) {
        List<Edge> out = new ArrayList<>();
        if (edges.isEmpty()) return out;
        for (int cz = (z0 - reach) >> 4; cz <= (z1 + reach) >> 4; cz++) for (int cx = (x0 - reach) >> 4; cx <= (x1 + reach) >> 4; cx++) {
            short[] a = edges.get(OldLand.key(cx, cz));
            if (a == null) continue;
            for (int i = 0; i < a.length; i += 3) out.add(new Edge((cx << 4) + (a[i] & 15), (cz << 4) + (a[i] >> 4 & 15), a[i + 1], a[i + 2]));
        }
        return out;
    }

    /** every outline column, chunk by chunk in a fixed order (1.26.0: the version check picks from these) */
    List<Edge> allEdges() {
        List<Long> keys = new ArrayList<>(edges.keySet());
        keys.sort(null);
        List<Edge> out = new ArrayList<>();
        for (long k : keys) {
            short[] a = edges.get(k);
            int cx = OldLand.keyX(k), cz = OldLand.keyZ(k);
            for (int i = 0; i < a.length; i += 3) out.add(new Edge((cx << 4) + (a[i] & 15), (cz << 4) + (a[i] >> 4 & 15), a[i + 1], a[i + 2]));
        }
        return out;
    }

    /**
     * What the old land says about a column: the distance to it (blocks, 0 inside) and its smoothed ground and water
     * heights, weighted by nearness (inverse distance, power 3, so the nearest columns decide close to the land).
     *
     * @param near the outline columns of {@link #edgesNear} around the place
     */
    static Field field(List<Edge> near, double x, double z) {
        double best = Double.MAX_VALUE, sw = 0, sg = 0, sl = 0, swet = 0, wl = 0, slevel = 0;
        for (Edge e : near) {
            double dx = e.x - x, dz = e.z - z, d2 = dx * dx + dz * dz;
            if (d2 < best) best = d2;
            if (!e.known()) continue;
            double w = 1 / Math.pow(d2 + 0.25, 1.5);
            sw += w;
            sg += w * e.ground;
            sl += w * Math.max(e.ground, e.water);
            if (e.wet()) { swet += w; wl += w; slevel += w * e.water; }
        }
        if (near.isEmpty()) return Field.FAR;
        double d = Math.sqrt(best);
        if (sw == 0) return new Field(d, Double.NaN, Double.NaN, 0, Double.NaN);
        return new Field(d, sg / sw, sl / sw, swet / sw, wl > 0 ? slevel / wl : Double.NaN);
    }

    /**
     * @param distance  blocks to the nearest old column
     * @param ground    smoothed old ground (NaN if unknown)
     * @param surface   smoothed old ground or water top
     * @param wet       share of water in the old columns nearby (0..1)
     * @param waterLevel smoothed water top of the wet old columns (NaN if none)
     */
    record Field(double distance, double ground, double surface, double wet, double waterLevel) {
        static final Field FAR = new Field(Double.POSITIVE_INFINITY, Double.NaN, Double.NaN, 0, Double.NaN);
        boolean known() { return !Double.isNaN(ground); }
    }

    // ------------------------------------------------------------------------------------------ storage

    void write(File file) throws IOException {
        java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(new GZIPOutputStream(bytes))) {
            out.writeInt(FORMAT);
            out.writeInt(chunks.size());
            for (long k : chunks) out.writeLong(k);
            out.writeInt(edges.size());
            for (Map.Entry<Long, short[]> e : edges.entrySet()) {
                out.writeLong(e.getKey());
                out.writeInt(e.getValue().length);
                for (short s : e.getValue()) out.writeShort(s);
            }
        }
        file.getParentFile().mkdirs();
        java.nio.file.Path temp = file.toPath().resolveSibling(file.getName() + ".new");
        java.nio.file.Files.write(temp, bytes.toByteArray());
        java.nio.file.Files.move(temp, file.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE);
    }

    static OldLand read(File file) throws IOException {
        try (DataInputStream in = new DataInputStream(new java.io.BufferedInputStream(new GZIPInputStream(new java.io.FileInputStream(file))))) {
            int format = in.readInt();
            if (format != FORMAT) throw new IOException(file + ": unknown format " + format);
            int n = in.readInt();
            Set<Long> chunks = new HashSet<>(Math.max(16, n * 2));
            for (int i = 0; i < n; i++) chunks.add(in.readLong());
            int m = in.readInt();
            Map<Long, short[]> edges = new HashMap<>(Math.max(16, m * 2));
            for (int i = 0; i < m; i++) {
                long k = in.readLong();
                short[] a = new short[in.readInt()];
                for (int j = 0; j < a.length; j++) a[j] = in.readShort();
                edges.put(k, a);
            }
            return new OldLand(chunks, edges);
        }
    }
}
