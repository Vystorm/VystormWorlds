package at.esoren.vystormworlds.land;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;
import java.util.zip.InflaterInputStream;

/**
 * Reads which chunks of a world already have terrain, straight from its region files ({@code r.X.Z.mca}), and the
 * surface heights of those chunks from their stored heightmaps. Read only, never writes; needs no server. Chunks whose
 * generation stopped before the terrain step (status below {@code noise}) hold no blocks and do not count.
 */
final class RegionScan {
    private RegionScan() {}

    /** generation steps in order; a chunk with any of these or later has its terrain */
    static final List<String> BEFORE_TERRAIN = List.of("empty", "structure_starts", "structure_references", "biomes");

    /** what the scan found about one chunk */
    record Chunk(int x, int z, boolean terrain, short[] ground, short[] water) {}

    interface Sink { void chunk(Chunk c); }

    private static final Pattern NAME = Pattern.compile("r\\.(-?\\d+)\\.(-?\\d+)\\.mca");

    /** scans every region file of a folder; returns the number of chunks seen (with and without terrain) */
    static int scan(File regionDir, Sink sink) throws IOException {
        File[] files = regionDir.listFiles((d, n) -> NAME.matcher(n).matches());
        if (files == null) return 0;
        java.util.Arrays.sort(files);
        int n = 0;
        for (File f : files) {
            Matcher m = NAME.matcher(f.getName());
            if (!m.matches()) continue;
            n += scanFile(f, Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2)), sink);
        }
        return n;
    }

    static int scanFile(File f, int rx, int rz, Sink sink) throws IOException {
        if (f.length() < 8192) return 0;
        int n = 0;
        try (RandomAccessFile raf = new RandomAccessFile(f, "r")) {
            byte[] header = new byte[4096];
            raf.readFully(header);
            for (int i = 0; i < 1024; i++) {
                int loc = (header[i * 4] & 0xFF) << 16 | (header[i * 4 + 1] & 0xFF) << 8 | header[i * 4 + 2] & 0xFF;
                int sectors = header[i * 4 + 3] & 0xFF;
                if (loc < 2 || sectors == 0) continue;
                int cx = rx * 32 + (i & 31), cz = rz * 32 + (i >> 5);
                n++;
                sink.chunk(read(raf, f, (long) loc * 4096, cx, cz));
            }
        }
        return n;
    }

    /** one chunk; anything unreadable counts as terrain without known heights (it is there, so it stays) */
    private static Chunk read(RandomAccessFile raf, File file, long offset, int cx, int cz) {
        try {
            if (offset + 5 > raf.length()) return new Chunk(cx, cz, true, null, null);
            raf.seek(offset);
            int length = raf.readInt();
            int type = raf.readUnsignedByte();
            if (length <= 1 || length > 64 << 20) return new Chunk(cx, cz, true, null, null);
            InputStream raw;
            if ((type & 0x80) != 0) { // the chunk lives in its own file next to the region file
                File external = new File(file.getParentFile(), "c." + cx + "." + cz + ".mcc");
                if (!external.isFile()) return new Chunk(cx, cz, true, null, null);
                raw = new java.io.FileInputStream(external);
            } else {
                byte[] data = new byte[length - 1];
                raf.readFully(data);
                raw = new ByteArrayInputStream(data);
            }
            try (InputStream in = decompress(type & 0x7F, raw)) {
                if (in == null) return new Chunk(cx, cz, true, null, null);
                return parse(new DataInputStream(new java.io.BufferedInputStream(in, 1 << 15)), cx, cz);
            }
        } catch (IOException | RuntimeException e) {
            return new Chunk(cx, cz, true, null, null);
        }
    }

    private static InputStream decompress(int type, InputStream raw) throws IOException {
        return switch (type) {
            case 1 -> new GZIPInputStream(raw);
            case 2 -> new InflaterInputStream(raw);
            case 3 -> raw;
            default -> { raw.close(); yield null; } // LZ4 or a custom one: heights unknown
        };
    }

    // ------------------------------------------------------------------------------------------ chunk NBT

    /** Reads only what is needed (status, lowest section, heightmaps) and skips the rest of the chunk's NBT. */
    static Chunk parse(DataInputStream in, int cx, int cz) throws IOException {
        int root = in.readUnsignedByte();
        if (root != 10) return new Chunk(cx, cz, true, null, null);
        skipString(in);
        Found f = new Found();
        compound(in, f, 0);
        if (f.level != null) f = f.level;
        // what is in the chunk decides (status names change between versions): any block that is not air
        boolean terrain = f.sections ? f.blocks : f.status == null || !BEFORE_TERRAIN.contains(strip(f.status));
        if (!terrain) return new Chunk(cx, cz, false, null, null);
        int minY = f.yPos != null ? f.yPos * 16 : -64;
        short[][] h = heights(f.maps, minY);
        return new Chunk(cx, cz, true, h == null ? null : h[0], h == null ? null : h[1]);
    }

    private static String strip(String status) {
        String s = status.toLowerCase(java.util.Locale.ROOT);
        return s.startsWith("minecraft:") ? s.substring(10) : s;
    }

    /** ground (no water, no leaves) and water top per column, first free y above each */
    static short[][] heights(Map<String, long[]> maps, int minY) {
        long[] floor = maps.get("OCEAN_FLOOR"), noLeaves = maps.get("MOTION_BLOCKING_NO_LEAVES");
        short[] ground = new short[256], water = new short[256];
        if (floor != null && noLeaves != null) {
            int[] f = unpack(floor), m = unpack(noLeaves);
            if (f == null || m == null) return null;
            for (int i = 0; i < 256; i++) {
                int g = Math.min(f[i], m[i]);
                ground[i] = (short) (minY + g);
                water[i] = (short) (minY + Math.max(g, m[i] > f[i] ? m[i] : g));
            }
            median(ground, water);
            return new short[][]{ground, water};
        }
        long[] floorWg = maps.get("OCEAN_FLOOR_WG"), surfaceWg = maps.get("WORLD_SURFACE_WG");
        if (floorWg == null || surfaceWg == null) return null;
        int[] f = unpack(floorWg), s = unpack(surfaceWg);
        if (f == null || s == null) return null;
        for (int i = 0; i < 256; i++) {
            ground[i] = (short) (minY + f[i]);
            water[i] = (short) (minY + Math.max(f[i], s[i]));
        }
        return new short[][]{ground, water};
    }

    /** trunks and other one-block spikes: a column far above most of its neighbours takes their middle height */
    static void median(short[] ground, short[] water) {
        short[] copy = ground.clone();
        int[] around = new int[9];
        for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) {
            int n = 0;
            for (int dz = -1; dz <= 1; dz++) for (int dx = -1; dx <= 1; dx++) {
                int ax = x + dx, az = z + dz;
                if (ax < 0 || az < 0 || ax > 15 || az > 15) continue;
                around[n++] = copy[az << 4 | ax];
            }
            java.util.Arrays.sort(around, 0, n);
            int mid = around[n / 2], i = z << 4 | x;
            if (copy[i] > mid + 2) {
                if (water[i] == ground[i]) water[i] = (short) mid;
                ground[i] = (short) mid;
            }
        }
    }

    /** 256 heightmap entries; entries never span two longs (since 1.16) */
    static int[] unpack(long[] data) {
        if (data.length == 0) return null;
        int perLong = (256 + data.length - 1) / data.length, bits = 64 / perLong;
        if (bits < 1 || (256 + perLong - 1) / perLong != data.length) return null;
        long mask = (1L << bits) - 1;
        int[] out = new int[256];
        for (int i = 0; i < 256; i++) out[i] = (int) (data[i / perLong] >>> (i % perLong * bits) & mask);
        return out;
    }

    private static final class Found {
        String status;
        Integer yPos;
        Map<String, long[]> maps = new HashMap<>();
        Found level;
        /** the chunk lists its sections, and whether any of them holds a block that is not air */
        boolean sections, blocks;
    }

    private static final java.util.Set<String> AIRS = java.util.Set.of("minecraft:air", "minecraft:cave_air", "minecraft:void_air", "air", "cave_air", "void_air");

    private static void compound(DataInputStream in, Found f, int depth) throws IOException {
        while (true) {
            int type = in.readUnsignedByte();
            if (type == 0) return;
            String name = readString(in);
            if (depth == 0 && type == 9 && name.equalsIgnoreCase("sections")) { f.sections = true; f.blocks |= sections(in); }
            else if (depth == 0 && type == 8 && name.equalsIgnoreCase("Status")) f.status = readString(in);
            else if (depth == 0 && type == 3 && name.equals("yPos")) f.yPos = in.readInt();
            else if (depth == 0 && type == 1 && name.equals("yPos")) f.yPos = (int) in.readByte();
            else if (depth == 0 && type == 10 && name.equals("Heightmaps")) heightmaps(in, f.maps);
            else if (depth == 0 && type == 10 && name.equals("Level")) { f.level = new Found(); compound(in, f.level, 0); }
            else skip(in, type, depth);
        }
    }

    /** a list of sections: true if one has a block that is not air in its palette */
    private static boolean sections(DataInputStream in) throws IOException {
        int inner = in.readUnsignedByte(), n = in.readInt();
        boolean found = false;
        for (int i = 0; i < n; i++) {
            if (inner != 10) { skip(in, inner, 1); continue; }
            while (true) { // one section
                int t = in.readUnsignedByte();
                if (t == 0) break;
                String name = readString(in);
                if (t == 10 && name.equals("block_states")) {
                    while (true) {
                        int u = in.readUnsignedByte();
                        if (u == 0) break;
                        String part = readString(in);
                        if (u == 9 && part.equals("palette")) found |= palette(in); else skip(in, u, 2);
                    }
                } else if (t == 9 && name.equals("Palette")) found |= palette(in); // before 1.18
                else skip(in, t, 1);
            }
        }
        return found;
    }

    private static boolean palette(DataInputStream in) throws IOException {
        int inner = in.readUnsignedByte(), n = in.readInt();
        boolean found = false;
        for (int i = 0; i < n; i++) {
            if (inner == 8) { if (!AIRS.contains(stateName(readString(in)))) found = true; continue; } // 26.x: block states as text
            if (inner != 10) { skip(in, inner, 2); continue; }
            while (true) {
                int t = in.readUnsignedByte();
                if (t == 0) break;
                String name = readString(in);
                // "Name" before 26.x; 26.x writes "id", and a mixed list wraps plain texts as {"": "minecraft:stone"}
                if (t == 8 && (name.equals("Name") || name.equals("id") || name.isEmpty())) { if (!AIRS.contains(stateName(readString(in)))) found = true; }
                else skip(in, t, 3);
            }
        }
        return found;
    }

    /** "minecraft:water[level=0]" -> "minecraft:water" */
    static String stateName(String state) {
        int i = state.indexOf('[');
        return i < 0 ? state : state.substring(0, i);
    }

    private static void heightmaps(DataInputStream in, Map<String, long[]> out) throws IOException {
        while (true) {
            int type = in.readUnsignedByte();
            if (type == 0) return;
            String name = readString(in);
            if (type == 12) {
                int n = in.readInt();
                long[] v = new long[Math.max(0, n)];
                for (int i = 0; i < v.length; i++) v[i] = in.readLong();
                out.put(name, v);
            } else skip(in, type, 1);
        }
    }

    private static void skip(DataInputStream in, int type, int depth) throws IOException {
        if (depth > 64) throw new IOException("NBT too deep");
        switch (type) {
            case 1 -> skipBytes(in, 1);
            case 2 -> skipBytes(in, 2);
            case 3, 5 -> skipBytes(in, 4);
            case 4, 6 -> skipBytes(in, 8);
            case 7 -> skipBytes(in, in.readInt());
            case 8 -> skipString(in);
            case 9 -> {
                int inner = in.readUnsignedByte(), n = in.readInt();
                for (int i = 0; i < n; i++) skip(in, inner, depth + 1);
            }
            case 10 -> {
                while (true) {
                    int t = in.readUnsignedByte();
                    if (t == 0) break;
                    skipString(in);
                    skip(in, t, depth + 1);
                }
            }
            case 11 -> skipBytes(in, 4L * in.readInt());
            case 12 -> skipBytes(in, 8L * in.readInt());
            default -> throw new IOException("bad NBT tag " + type);
        }
    }

    private static void skipBytes(DataInputStream in, long n) throws IOException {
        if (n < 0) throw new IOException("negative NBT length");
        while (n > 0) {
            long s = in.skip(n);
            if (s <= 0) { if (in.read() < 0) throw new EOFException(); s = 1; }
            n -= s;
        }
    }

    private static void skipString(DataInputStream in) throws IOException { skipBytes(in, in.readUnsignedShort()); }

    private static String readString(DataInputStream in) throws IOException {
        byte[] b = new byte[in.readUnsignedShort()];
        in.readFully(b);
        return new String(b, StandardCharsets.UTF_8);
    }
}
