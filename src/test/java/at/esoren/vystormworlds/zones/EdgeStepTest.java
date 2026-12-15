package at.esoren.vystormworlds.zones;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import org.junit.jupiter.api.Test;

/**
 * How walkable a zone edge is: the step between neighbouring columns (top solid ground, 4-neighbours) inside the
 * transition strip, on made-up landscapes over a straight and a curved edge. With the environment variable EDGESTUDY
 * set, every case is printed as a table (share of steps over 3 blocks, p99, max).
 */
class EdgeStepTest {
    static final int FROM = -60, TO = 320, SEA = 63;

    record Flat(int floor, int water) implements Heights {
        @Override public int floor(int x, int z) { return floor; }
        @Override public int water(int x, int z) { return Math.max(floor, water); }
    }

    record Hills(long seed, double base, double amount) implements Heights {
        @Override public int floor(int x, int z) {
            return (int) Math.round(base + amount * ZoneNoise.at(seed, x / 90.0, z / 90.0) + 0.4 * amount * ZoneNoise.at(seed + 1, x / 28.0, z / 28.0) + 1.5 * ZoneNoise.at(seed + 2, x / 9.0, z / 9.0));
        }
        @Override public int water(int x, int z) { return Math.max(floor(x, z), SEA); }
    }

    record Case(String name, Heights below, Heights above) {}

    static List<Case> cases() {
        return List.of(
                new Case("land 70 | roof 200", new Flat(70, 0), new Flat(200, 0)),
                new Case("sea (floor 40) | land 140", new Flat(40, SEA), new Flat(140, 0)),
                new Case("hills | plateau 180", new Hills(5, 80, 25), new Flat(180, 0)),
                new Case("land 140 | sea (zone low)", new Flat(140, 0), new Flat(40, SEA)),
                new Case("sea (floor 50) | hills 110", new Flat(50, SEA), new Hills(77, 110, 20)),
                new Case("gentle 70 | 90", new Hills(5, 70, 4), new Hills(77, 90, 4)),
                new Case("steep 66 | 290", new Flat(66, 0), new Flat(290, 0)));
    }

    /** {share of steps > 3, p99, max, pairs} over the area x0..x0+size, z0..z0+size */
    static double[] steps(EdgeShape edge, int x0, int z0, int size) {
        int[][] top = new int[size][size];
        boolean[][] strip = new boolean[size][size];
        for (int cx = x0 >> 4; cx < (x0 + size) >> 4; cx++) for (int cz = z0 >> 4; cz < (z0 + size) >> 4; cz++) {
            int bx = cx << 4, bz = cz << 4;
            boolean touched = edge.touches(cx, cz) == 1;
            EdgeShape.Pieces pieces = touched && System.getenv("EDGENOPIECES") == null ? edge.new Pieces(bx, bz, bx + 15, bz + 15) : null;
            EdgeShape.Column[] columns = new EdgeShape.Column[256];
            for (int x = bx; x < bx + 16 && touched; x++) for (int z = bz; z < bz + 16; z++) {
                EdgeShape.Column c = new EdgeShape.Column();
                if (edge.column(pieces, x, z, edge.below.floor(x, z), edge.below.water(x, z), edge.above.floor(x, z), edge.above.water(x, z), FROM, TO, c)) columns[(z & 15) << 4 | x & 15] = c;
            }
            if (touched) EdgeShape.tidy(columns, (lx, lz) -> {
                int x = bx + lx, z = bz + lz;
                EdgeShape.Column c = new EdgeShape.Column();
                return edge.column(pieces, x, z, edge.below.floor(x, z), edge.below.water(x, z), edge.above.floor(x, z), edge.above.water(x, z), FROM, TO, c) ? c : null;
            });
            for (int x = bx; x < bx + 16; x++) for (int z = bz; z < bz + 16; z++) {
                EdgeShape.Column c = columns[(z & 15) << 4 | x & 15];
                int t;
                if (c == null) t = edge.s(x, z) > 0 ? edge.above.floor(x, z) : edge.below.floor(x, z);
                else { t = FROM; for (int y = TO - 1; y >= FROM; y--) if (c.get(y) == EdgeShape.ROCK) { t = y + 1; break; } }
                top[x - x0][z - z0] = t;
                strip[x - x0][z - z0] = c != null;
            }
        }
        List<Integer> list = new ArrayList<>();
        for (int x = 0; x < size; x++) for (int z = 0; z < size; z++) {
            if (x + 1 < size && (strip[x][z] || strip[x + 1][z])) list.add(Math.abs(top[x][z] - top[x + 1][z]));
            if (z + 1 < size && (strip[x][z] || strip[x][z + 1])) list.add(Math.abs(top[x][z] - top[x][z + 1]));
        }
        if (System.getenv("EDGEMAP") != null && edge.below instanceof Flat bf && bf.floor() == 70) try {
            java.awt.image.BufferedImage img = new java.awt.image.BufferedImage(size, size, java.awt.image.BufferedImage.TYPE_INT_RGB);
            for (int x = 0; x + 1 < size; x++) for (int z = 0; z + 1 < size; z++) {
                int st = Math.max(Math.abs(top[x][z] - top[x + 1][z]), Math.abs(top[x][z] - top[x][z + 1]));
                int g = Math.max(0, Math.min(255, (top[x][z] - 60) * 255 / 150));
                img.setRGB(x, z, st > 3 ? 0xff2020 : strip[x][z] ? g << 8 | g : g << 16 | g << 8 | g);
            }
            javax.imageio.ImageIO.write(img, "png", new java.io.File(System.getenv("EDGEMAP") + "-" + size + ".png"));
        } catch (java.io.IOException e) { throw new java.io.UncheckedIOException(e); }
        int[] all = list.stream().mapToInt(Integer::intValue).toArray();
        Arrays.sort(all);
        long over = Arrays.stream(all).filter(v -> v > 3).count();
        return new double[] {all.length == 0 ? 0 : over / (double) all.length, all.length == 0 ? 0 : all[(int) (0.99 * (all.length - 1))], all.length == 0 ? 0 : all[all.length - 1], all.length};
    }

    static EdgeShape straight(Case c) {
        return new EdgeShape(0, new ZoneSet(List.of(Zone.area(0, Zone.OPEN, -Zone.OPEN, Zone.OPEN, "x")), 96, ZoneSet.Style.ROCKS, System.getenv("EDGENOPASS") != null ? 0 : 384), 4242, SEA, c.below(), c.above());
    }

    static EdgeShape curved(Case c) {
        return new EdgeShape(0, new ZoneSet(List.of(Zone.around(220, Zone.OPEN, "x")), 96, ZoneSet.Style.ROCKS, System.getenv("EDGENOPASS") != null ? 0 : 384), 4242, SEA, c.below(), c.above());
    }

    /** the measured values: share > 3 must stay small enough to walk, for every made-up landscape */
    @Test void givenLargeDifferencesAcrossAnEdge_whenBuilt_thenFewStepsAreTooHighToWalk() {
        StringBuilder table = new StringBuilder(String.format(Locale.ROOT, "%-28s %-8s %8s %5s %5s%n", "case", "edge", ">3", "p99", "max"));
        for (Case c : cases()) {
            for (String kind : new String[] {"straight", "curved"}) {
                double[] r = kind.equals("straight") ? steps(straight(c), -256, 0, 512) : steps(curved(c), -320, -320, 640);
                table.append(String.format(Locale.ROOT, "%-28s %-8s %7.1f%% %5.0f %5.0f%n", c.name(), kind, 100 * r[0], r[1], r[2]));
                if (System.getenv("EDGESTUDY") == null) assertTrue(r[0] < limit(c), c.name() + " " + kind + ": " + 100 * r[0] + " % of the steps are higher than 3 blocks");
            }
        }
        if (System.getenv("EDGESTUDY") != null) try { java.nio.file.Files.writeString(java.nio.file.Path.of(System.getenv("EDGESTUDY")), table.toString()); } catch (java.io.IOException e) { throw new java.io.UncheckedIOException(e); }
    }

    /** up to about 150 blocks over a 96-block strip is an even slope (only rock joints and the sides of the ways step more); far more is a slope of ledges */
    private static double limit(Case c) { return c.name().startsWith("gentle") ? 0.01 : c.name().startsWith("steep") ? 0.3 : 0.06; }
}
