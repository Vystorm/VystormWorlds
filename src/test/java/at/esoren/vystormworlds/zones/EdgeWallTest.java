package at.esoren.vystormworlds.zones;

import java.awt.image.BufferedImage;
import java.io.File;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Walls at zone edges that drop from a lake shore into the sea: they must not be one even face. The full study over
 * many heights writes face maps and cuts when the environment variable WALLSTUDY names an output folder.
 */
class EdgeWallTest {
    static final int FROM = 20, TO = 280, SEA = 63;

    /** a lake that starts {@code start} blocks inside the zone (x > start), with gently rolling shores */
    record Lake(int floor, int water, int start, int land) implements Heights {
        boolean wet(int x, int z) { return x > start + 3 * ZoneNoise.at(91, x / 30.0, z / 30.0); }
        @Override public int floor(int x, int z) { return wet(x, z) ? floor + (int) Math.round(1.5 * ZoneNoise.at(92, x / 9.0, z / 9.0)) : land + (int) Math.round(3 * ZoneNoise.at(93, x / 20.0, z / 20.0)); }
        @Override public int water(int x, int z) { return wet(x, z) ? water : floor(x, z); }
    }

    record Sea(int floor) implements Heights {
        @Override public int floor(int x, int z) { return floor + (int) Math.round(3 * ZoneNoise.at(94, x / 25.0, z / 25.0)); }
        @Override public int water(int x, int z) { return Math.max(floor(x, z), SEA); }
    }

    static final Zone EAST = Zone.area(0, Zone.OPEN, -Zone.OPEN, Zone.OPEN, "x");

    /** voxels [x+160][z][y-FROM] for chunks x -10..9, z 0..depth */
    static byte[][][] build(EdgeShape edge, int depth) {
        byte[][][] v = new byte[320][depth * 16][];
        for (int cx = -10; cx < 10; cx++) for (int cz = 0; cz < depth; cz++) {
            EdgeShape.Column[] columns = new EdgeShape.Column[256];
            int x0 = cx << 4, z0 = cz << 4;
            boolean touched = edge.touches(cx, cz) == 1;
            EdgeShape.Pieces pieces = touched ? edge.new Pieces(x0, z0, x0 + 15, z0 + 15) : null;
            for (int x = x0; x < x0 + 16 && touched; x++) for (int z = z0; z < z0 + 16; z++) {
                EdgeShape.Column c = new EdgeShape.Column();
                if (edge.column(pieces, x, z, edge.below.floor(x, z), edge.below.water(x, z), edge.above.floor(x, z), edge.above.water(x, z), FROM, TO, c)) columns[(z & 15) << 4 | x & 15] = c;
            }
            EdgeShape.tidy(columns, (bx, bz) -> {
                int x = x0 + bx, z = z0 + bz;
                EdgeShape.Column c = new EdgeShape.Column();
                return edge.column(pieces, x, z, edge.below.floor(x, z), edge.below.water(x, z), edge.above.floor(x, z), edge.above.water(x, z), FROM, TO, c) ? c : null;
            });
            for (int x = x0; x < x0 + 16; x++) for (int z = z0; z < z0 + 16; z++) {
                int a = edge.below.floor(x, z), wa = edge.below.water(x, z), b = edge.above.floor(x, z), wb = edge.above.water(x, z);
                EdgeShape.Column c = columns[(z & 15) << 4 | x & 15];
                boolean zone = edge.s(x, z) > 0;
                byte[] col = new byte[TO - FROM];
                for (int y = FROM; y < TO; y++) col[y - FROM] = c != null ? c.get(y) : y < (zone ? b : a) ? EdgeShape.ROCK : y < (zone ? wb : wa) ? EdgeShape.WATER : EdgeShape.AIR;
                v[x + 160][z] = col;
            }
        }
        return v;
    }

    /** first rock seen from the low side (x = 0 upward) in row y; 320 if none */
    static int face(byte[][][] v, int z, int y) {
        for (int x = 0; x < 320; x++) if (v[x][z][y - FROM] == EdgeShape.ROCK) return x;
        return 320;
    }

    /**
     * Share of the wall (rows foot+2 .. lip-2) that lies in a flat upright plane: the face is the same for 5 rows up
     * and 5 blocks along. Writes a face map: gray = how far in, red = flat plane.
     */
    static double flat(byte[][][] v, int foot, int lip, File png) throws Exception {
        int depth = v[0].length, lo = foot + 2, hi = lip - 2;
        if (hi - lo < 5) return 0;
        int[][] f = new int[depth][hi - lo];
        for (int z = 0; z < depth; z++) for (int y = lo; y < hi; y++) f[z][y - lo] = face(v, z, y);
        int flat = 0, total = 0;
        BufferedImage img = png == null ? null : new BufferedImage(depth, hi - lo, BufferedImage.TYPE_INT_RGB);
        for (int z = 2; z < depth - 2; z++) for (int y = 2; y < hi - lo - 2; y++) {
            total++;
            boolean same = true;
            for (int dz = -2; dz <= 2 && same; dz++) for (int dy = -2; dy <= 2 && same; dy++) same = f[z + dz][y + dy] == f[z][y];
            if (same) flat++;
            if (img != null) {
                int g = Math.max(0, Math.min(255, 255 - (f[z][y] - 100) * 3));
                img.setRGB(z, hi - lo - 1 - y, same ? 0xd02020 : g << 16 | g << 8 | g);
            }
        }
        if (img != null) javax.imageio.ImageIO.write(scale(img, 4), "png", png);
        if (png != null) {
            int best = 2, most = -1;
            String fixed = System.getenv("WALLCUT");
            for (int z = 2; z < depth - 2; z++) { int n = 0; for (int y = 2; y < hi - lo - 2; y++) { boolean same = true; for (int dz = -2; dz <= 2 && same; dz++) for (int dy = -2; dy <= 2 && same; dy++) same = f[z + dz][y + dy] == f[z][y]; if (same) n++; } if (n > most) { most = n; best = z; } }
            if (fixed != null) best = Integer.parseInt(fixed);
            BufferedImage cut = new BufferedImage(160, lip + 12 - (foot - 30), BufferedImage.TYPE_INT_RGB);
            for (int x = 0; x < 160; x++) for (int y = foot - 30; y < lip + 12; y++) { byte b = v[x + 80][best][y - FROM]; cut.setRGB(x, lip + 11 - y, b == EdgeShape.ROCK ? 0x8a8a8a : b == EdgeShape.WATER ? 0x2f5fff : b == EdgeShape.FALL ? 0x80c0ff : 0x101018); }
            javax.imageio.ImageIO.write(scale(cut, 4), "png", new File(png.getParentFile(), png.getName().replace(".png", "-cut-z" + best + ".png")));
        }
        return total == 0 ? 0 : flat / (double) total;
    }

    /** share of places along the edge where the wall runs 16 rows or more without a ledge of 2 blocks (an even face, upright or sloped) */
    static double even(byte[][][] v, int foot, int lip) {
        int depth = v[0].length, lo = foot + 2, hi = lip - 2, plain = 0;
        if (hi - lo < 16) return 0;
        for (int z = 0; z < depth; z++) {
            int run = 0, longest = 0, prev = face(v, z, lo);
            for (int y = lo + 1; y < hi; y++) { int f = face(v, z, y); run = Math.abs(f - prev) >= 2 ? 0 : run + 1; longest = Math.max(longest, run); prev = f; }
            if (longest >= 16) plain++;
        }
        return plain / (double) depth;
    }

    static BufferedImage scale(BufferedImage in, int k) {
        BufferedImage out = new BufferedImage(in.getWidth() * k, in.getHeight() * k, BufferedImage.TYPE_INT_RGB);
        for (int x = 0; x < out.getWidth(); x++) for (int y = 0; y < out.getHeight(); y++) out.setRGB(x, y, in.getRGB(x / k, y / k));
        return out;
    }

    /** a cliff of about 48 blocks from a lake rim down to the sea: was 8 % flat planes (one smooth wall), now about 1.5 % */
    @Test void givenADryCliffFromALakeIntoTheSea_whenBuilt_thenItIsNotOneEvenWall() throws Exception {
        for (int seaFloor : new int[] {40, 55}) {
            int lakeWater = SEA + 45;
            EdgeShape edge = new EdgeShape(0, new ZoneSet(List.of(EAST), 96, ZoneSet.Style.ROCKS, 0), 4242, SEA, new Sea(seaFloor), new Lake(lakeWater - 6, lakeWater, -2, lakeWater + 3));
            double share = flat(build(edge, 24), SEA, lakeWater, null);
            org.junit.jupiter.api.Assertions.assertTrue(share < 0.04, "sea floor " + seaFloor + ": " + share + " of the wall is flat planes");
        }
    }

    @Test void study() throws Exception {
        String out = System.getenv("WALLSTUDY");
        if (out == null) return;
        new File(out).mkdirs();
        StringBuilder report = new StringBuilder();
        for (int seaFloor : new int[] {40, 55}) for (int start : new int[] {-60, -2, 20}) for (int lift : new int[] {12, 20, 30, 45, 58, 70}) {
            int lakeWater = SEA + lift, lakeFloor = lakeWater - 6;
            Lake lake = new Lake(lakeFloor, lakeWater, start, lakeWater + 3);
            for (ZoneSet.Style style : List.of(ZoneSet.Style.ROCKS)) {
                EdgeShape edge = new EdgeShape(0, new ZoneSet(List.of(EAST), 96, style, 0), 4242, SEA, new Sea(seaFloor), lake);
                byte[][][] v = build(edge, 24);
                String name = "s" + seaFloor + "-start" + start + "-lift" + lift;
                if (System.getenv("WALLONLY") != null && !name.equals(System.getenv("WALLONLY"))) continue;
                double share = flat(v, SEA, lakeWater, new File(out, name + ".png"));
                report.append(String.format(java.util.Locale.ROOT, "%-24s flat %.3f even %.3f%n", name, share, even(v, SEA, lakeWater)));
            }
        }
        java.nio.file.Files.writeString(new File(out, "flat.txt").toPath(), report.toString());
        System.out.println(report);
    }
}
