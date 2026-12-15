package at.esoren.vystormworlds.zones;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import org.junit.jupiter.api.Test;

/** The snap system on made-up landscapes: pieces fit across chunk borders, nothing floats, ways can be walked. */
class EdgeShapeTest {
    private static final int FROM = 20, TO = 280, SEA = 63;

    /** Rolling hills, optionally with a river 7 blocks wide at a height above the sea. */
    private record Hills(long seed, double base, double amount, boolean river) implements Heights {
        private boolean bed(int z) { return river && Math.abs(z - 130) < 7; }
        @Override public int floor(int x, int z) {
            if (bed(z)) return (int) base - 6;
            return (int) Math.round(base + amount * ZoneNoise.at(seed, x / 90.0, z / 90.0) + 0.4 * amount * ZoneNoise.at(seed + 1, x / 28.0, z / 28.0) + 1.5 * ZoneNoise.at(seed + 2, x / 9.0, z / 9.0));
        }
        @Override public int water(int x, int z) { return bed(z) ? (int) base - 2 : Math.max(floor(x, z), SEA); }
    }

    private static final Zone EAST = Zone.area(0, Zone.OPEN, -Zone.OPEN, Zone.OPEN, "x");

    private static EdgeShape edge(Zone zone, ZoneSet.Style style, double low, double high, boolean river) {
        return new EdgeShape(0, new ZoneSet(List.of(zone), 96, style, 256), 4242, SEA, new Hills(5, low, 6, false), new Hills(77, high, 8, river));
    }

    private static final class Area {
        final byte[][][] voxels;
        final boolean[][] path;
        Area(int width, int depth) { voxels = new byte[width][depth][]; path = new boolean[width][depth]; }
    }

    /** Chunks x -10..9, z 0..depth, in the given order. */
    private static Area build(EdgeShape edge, int depth, long order) {
        Area area = new Area(320, depth * 16);
        List<int[]> chunks = new ArrayList<>();
        for (int x = -10; x < 10; x++) for (int z = 0; z < depth; z++) chunks.add(new int[] {x, z});
        Collections.shuffle(chunks, new Random(order));
        for (int[] chunk : chunks) {
            EdgeShape.Column[] columns = new EdgeShape.Column[256];
            int x0 = chunk[0] << 4, z0 = chunk[1] << 4;
            boolean touched = edge.touches(chunk[0], chunk[1]) == 1;
            EdgeShape.Pieces pieces = touched ? edge.new Pieces(x0, z0, x0 + 15, z0 + 15) : null;
            for (int x = x0; x < x0 + 16 && touched; x++) for (int z = z0; z < z0 + 16; z++) {
                EdgeShape.Column column = new EdgeShape.Column();
                if (edge.column(pieces, x, z, edge.below.floor(x, z), edge.below.water(x, z), edge.above.floor(x, z), edge.above.water(x, z), FROM, TO, column)) columns[(z & 15) << 4 | x & 15] = column;
            }
            EdgeShape.tidy(columns, (bx, bz) -> {
                int x = x0 + bx, z = z0 + bz;
                EdgeShape.Column column = new EdgeShape.Column();
                return edge.column(pieces, x, z, edge.below.floor(x, z), edge.below.water(x, z), edge.above.floor(x, z), edge.above.water(x, z), FROM, TO, column) ? column : null;
            });
            for (int x = x0; x < x0 + 16; x++) for (int z = z0; z < z0 + 16; z++) {
                int a = edge.below.floor(x, z), wa = edge.below.water(x, z), b = edge.above.floor(x, z), wb = edge.above.water(x, z);
                EdgeShape.Column column = columns[(z & 15) << 4 | x & 15];
                boolean strip = column != null, zone = edge.s(x, z) > 0;
                if (!touched) assertTrue(Math.abs(edge.s(x, z)) >= edge.half, "a chunk outside the strip has a strip column");
                byte[] voxels = new byte[TO - FROM];
                for (int y = FROM; y < TO; y++)
                    voxels[y - FROM] = strip ? column.get(y) : y < (zone ? b : a) ? EdgeShape.ROCK : y < (zone ? wb : wa) ? EdgeShape.WATER : EdgeShape.AIR;
                area.voxels[x + 160][z] = voxels;
                area.path[x + 160][z] = strip && column.path;
            }
        }
        return area;
    }

    private static int floating(Area area) {
        int w = area.voxels.length, d = area.voxels[0].length, h = TO - FROM, count = 0;
        boolean[][][] seen = new boolean[w][d][h];
        ArrayDeque<int[]> open = new ArrayDeque<>();
        for (int x = 0; x < w; x++) for (int z = 0; z < d; z++) { seen[x][z][0] = true; open.add(new int[] {x, z, 0}); }
        int[][] steps = {{1, 0, 0}, {-1, 0, 0}, {0, 1, 0}, {0, -1, 0}, {0, 0, 1}, {0, 0, -1}};
        while (!open.isEmpty()) {
            int[] p = open.poll();
            for (int[] s : steps) {
                int x = p[0] + s[0], z = p[1] + s[1], y = p[2] + s[2];
                if (x < 0 || z < 0 || y < 0 || x >= w || z >= d || y >= h || seen[x][z][y] || area.voxels[x][z][y] != EdgeShape.ROCK) continue;
                seen[x][z][y] = true;
                open.add(new int[] {x, z, y});
            }
        }
        // what hangs on rock just outside the area does not float: the outermost 12 rows do not count
        for (int x = 0; x < w; x++) for (int z = 12; z < d - 12; z++) for (int y = 0; y < h; y++) if (area.voxels[x][z][y] == EdgeShape.ROCK && !seen[x][z][y]) count++;
        return count;
    }

    private static int undersides(Area area) {
        int count = 0;
        for (byte[][] row : area.voxels) for (byte[] column : row) for (int y = 1; y < column.length; y++) if (column[y] == EdgeShape.ROCK && column[y - 1] == EdgeShape.AIR) count++;
        return count;
    }

    @Test void givenAnyOrderOfGeneration_whenAFreshInstanceBuildsTheEdge_thenEveryVoxelIsTheSame() {
        Area first = build(edge(EAST, ZoneSet.Style.ROCKS, 70, 140, true), 14, 1), second = build(edge(EAST, ZoneSet.Style.ROCKS, 70, 140, true), 14, 99);
        assertTrue(Arrays.deepEquals(first.voxels, second.voxels));
        assertTrue(Arrays.deepEquals(first.path, second.path));
    }

    /**
     * Two neighbour chunks see the same pieces: a column asked by the pieces of the chunk next door gives the same voxels.
     * That is what makes rocks, arches and ways fit across the border.
     */
    @Test void givenAColumnAtAChunkBorder_whenAskedWithTheNeighboursPieces_thenNothingChanges() {
        EdgeShape edge = edge(EAST, ZoneSet.Style.ROCKS, 70, 150, false);
        int checked = 0;
        for (int cx = -5; cx < 5; cx++) for (int cz = 0; cz < 30; cz++) {
            int x0 = cx << 4, z0 = cz << 4;
            EdgeShape.Pieces own = edge.new Pieces(x0, z0, x0 + 15, z0 + 15), next = edge.new Pieces(x0 + 16, z0, x0 + 31, z0 + 15);
            for (int z = z0; z < z0 + 16; z += 3) {
                int x = x0 + 15, a = edge.below.floor(x, z), b = edge.above.floor(x, z);
                EdgeShape.Column c = new EdgeShape.Column(), d = new EdgeShape.Column();
                boolean inOwn = edge.column(own, x, z, a, a, b, b, FROM, TO, c), inNext = edge.column(next, x, z, a, a, b, b, FROM, TO, d);
                assertEquals(inOwn, inNext);
                if (!inOwn) continue;
                for (int y = FROM; y < TO; y++) assertEquals(c.get(y), d.get(y), x + " " + y + " " + z);
                checked++;
            }
        }
        assertTrue(checked > 300, "columns checked: " + checked);
    }

    /** Up to about 150 blocks the edge is an even slope over the strip (no overhangs); only far higher ones are craggy flanks. */
    @Test void givenLowMiddleAndHighEdges_whenBuilt_thenNothingFloatsAndOnlyHighOnesOverhang() {
        Map<Integer, Integer> overhangs = new HashMap<>();
        for (int high : new int[] {75, 92, 135, 190, 265}) {
            Area area = build(edge(EAST, ZoneSet.Style.ROCKS, 70, high, false), 20, 3);
            assertEquals(0, floating(area), "floating blocks at height " + high);
            overhangs.put(high, undersides(area));
        }
        assertEquals(0, overhangs.get(75));
        assertTrue(overhangs.get(135) < 300 && overhangs.get(265) > 1000, overhangs.toString());
    }

    @Test void givenTheZoneIsLower_whenBuilt_thenTheSamePiecesStandTheOtherWayRound() {
        Area area = build(edge(EAST, ZoneSet.Style.ROCKS, 265, 70, false), 20, 3);
        assertEquals(0, floating(area));
        assertTrue(undersides(area) > 1000, "undersides " + undersides(area));
    }

    @Test void givenTheStripBorder_whenComparedWithUntouchedLand_thenThereIsNoStep() {
        EdgeShape edge = edge(EAST, ZoneSet.Style.ROCKS, 70, 135, false);
        for (int z = 0; z < 400; z++) for (int x = -110; x < 110; x++) {
            double s = edge.s(x, z);
            if (Math.abs(s) >= edge.half || edge.half - Math.abs(s) > 1.2) continue;
            EdgeShape.Column column = new EdgeShape.Column();
            EdgeShape.Pieces pieces = edge.new Pieces(x, z, x, z);
            int a = edge.below.floor(x, z), b = edge.above.floor(x, z);
            edge.column(pieces, x, z, a, a, b, b, FROM, TO, column);
            int top = TO;
            while (column.get(top - 1) != EdgeShape.ROCK) top--;
            assertTrue(Math.abs(top - (s > 0 ? b : a)) <= 1, x + " " + z + ": " + top + " instead of " + (s > 0 ? b : a));
        }
    }

    /** From the land below to the zone on foot: steps of one block, two blocks of headroom, only on the marked way. */
    @Test void givenEveryHeight_whenAWayCrossesTheEdge_thenItCanBeWalked() {
        for (int high : new int[] {92, 135, 190}) {
            EdgeShape edge = edge(EAST, ZoneSet.Style.ROCKS, 70, high, false);
            Area area = build(edge, 64, 3);
            int ways = 0, walked = 0;
            boolean[][] seen = new boolean[320][64 * 16];
            for (int z = 170; z < 64 * 16 - 170; z++) for (int x = 0; x < 320; x++) {
                if (!area.path[x][z] || seen[x][z]) continue;
                List<int[]> way = new ArrayList<>(List.of(new int[] {x, z}));
                seen[x][z] = true;
                double least = 1e9, most = -1e9;
                for (int i = 0; i < way.size(); i++) {
                    int[] p = way.get(i);
                    double s = edge.s(p[0] - 160, p[1]);
                    least = Math.min(least, s);
                    most = Math.max(most, s);
                    for (int[] step : new int[][] {{1, 0}, {-1, 0}, {0, 1}, {0, -1}}) {
                        int nx = p[0] + step[0], nz = p[1] + step[1];
                        if (nx < 0 || nz < 0 || nx >= 320 || nz >= 64 * 16 || seen[nx][nz] || !area.path[nx][nz] || !canStep(area, p[0], p[1], nx, nz)) continue;
                        seen[nx][nz] = true;
                        way.add(new int[] {nx, nz});
                    }
                }
                if (way.size() < 150) continue; // a few blocks beside the way
                ways++;
                if (least < -edge.half + 12 && most > edge.half - 12) walked++;
            }
            assertTrue(ways >= 1 && walked == ways, "height " + high + ": " + walked + " of " + ways + " ways cross the edge");
        }
    }

    private static int stand(byte[] column, int near) {
        for (int y = near + 1; y >= near - 1; y--)
            if (column[y - 1] == EdgeShape.ROCK && column[y] == EdgeShape.AIR && column[y + 1] == EdgeShape.AIR) return y;
        return -1;
    }

    private static boolean canStep(Area area, int x, int z, int nx, int nz) {
        for (int y = 2; y < TO - FROM - 2; y++)
            if (area.voxels[x][z][y - 1] == EdgeShape.ROCK && area.voxels[x][z][y] == EdgeShape.AIR && area.voxels[x][z][y + 1] == EdgeShape.AIR && stand(area.voxels[nx][nz], y) > 0) return true;
        return false;
    }

    @Test void givenSeaOnOneSide_whenBuilt_thenWaterNeverStandsNextToAir() {
        for (int high : new int[] {70, 110}) {
            Area area = build(edge(EAST, ZoneSet.Style.ROCKS, 45, high, false), 16, 3);
            assertNoOpenWater(area, high);
        }
        assertNoOpenWater(build(edge(EAST, ZoneSet.Style.SEA, 72, 100, false), 16, 3), -1);
    }

    private static void assertNoOpenWater(Area area, int high) {
        for (int x = 1; x < 319; x++) for (int z = 1; z < area.voxels[0].length - 1; z++) for (int y = 1; y < TO - FROM; y++) {
            if (area.voxels[x][z][y] != EdgeShape.WATER) continue;
            assertNotEquals(EdgeShape.AIR, area.voxels[x][z][y - 1], "water on air");
            for (byte[] side : new byte[][] {area.voxels[x + 1][z], area.voxels[x - 1][z], area.voxels[x][z + 1], area.voxels[x][z - 1]})
                assertNotEquals(EdgeShape.AIR, side[y], "open water at " + (x - 160) + " " + (y + FROM) + " " + z + " (" + high + ")");
        }
    }

    /** A dry hollow far below the sea was filled up to the sea from the strip's border on: a flat slab with an upright wall. */
    @Test void givenADryHollowBelowTheSea_whenItRunsIntoTheStrip_thenASlopeFillsIt() {
        Heights hollow = new Heights() {
            @Override public int floor(int x, int z) { return SEA - 24; }
            @Override public int water(int x, int z) { return SEA - 20; }
        };
        EdgeShape edge = new EdgeShape(0, new ZoneSet(List.of(EAST), 96, ZoneSet.Style.ROCKS, 0), 4242, SEA, hollow, new Hills(77, 100, 8, false));
        Area area = build(edge, 16, 3);
        for (int z = 0; z < 256; z++) for (int x = 1; x < 320; x++) {
            double inside = edge.s(x - 160, z) + edge.half;
            if (inside < -1 || inside > 10) continue;
            assertTrue(Math.abs(top(area, x, z) - top(area, x - 1, z)) <= 7, "step from " + top(area, x - 1, z) + " to " + top(area, x, z) + " at " + inside);
        }
        assertEquals(0, floating(area));
    }

    private static int top(Area area, int x, int z) {
        for (int y = TO - FROM - 1; y > 0; y--) if (area.voxels[x][z][y] == EdgeShape.ROCK) return y;
        return 0;
    }

    @Test void givenSeaStyle_whenTwoLandsMeet_thenAChannelSeparatesThem() {
        Area area = build(edge(EAST, ZoneSet.Style.SEA, 75, 100, false), 16, 3);
        for (int z = 0; z < 256; z++) {
            boolean water = false;
            for (int x = 60; x < 260; x++) water |= area.voxels[x][z][SEA - 1 - FROM] == EdgeShape.WATER;
            assertTrue(water, "no water at z " + z);
        }
    }

    @Test void givenARiverOnTheHighSide_whenItMeetsTheEdge_thenItFalls() {
        Area area = build(edge(EAST, ZoneSet.Style.ROCKS, 70, 140, true), 16, 3);
        int falling = 0;
        for (byte[][] row : area.voxels) for (byte[] column : row) for (byte voxel : column) if (voxel == EdgeShape.FALL) falling++;
        assertTrue(falling > 300, "falling water: " + falling);
    }

    /** A wide lake 60 blocks above the land outside: held by a rim, spilling over in a few places at most. */
    @Test void givenALakeOnTheHighSide_whenItReachesTheEdge_thenARimHoldsIt() {
        Heights lake = new Heights() {
            @Override public int floor(int x, int z) { return 128; }
            @Override public int water(int x, int z) { return 131; }
        };
        EdgeShape edge = new EdgeShape(0, new ZoneSet(List.of(EAST), 96, ZoneSet.Style.ROCKS, 0), 4242, SEA, new Hills(5, 70, 6, false), lake);
        Area area = build(edge, 40, 3);
        int open = 0, falling = 0;
        for (int x = 1; x < 319; x++) for (int z = 1; z < 639; z++) for (int y = 100; y < 116; y++) {
            if (area.voxels[x][z][y] == EdgeShape.FALL) falling++;
            if (area.voxels[x][z][y] != EdgeShape.WATER) continue;
            for (byte[] side : new byte[][] {area.voxels[x + 1][z], area.voxels[x - 1][z], area.voxels[x][z + 1], area.voxels[x][z - 1]}) if (side[y] == EdgeShape.AIR) open++;
        }
        assertEquals(0, open, "lake water standing next to air");
        int places = 0;
        for (int z = 0; z < 640; z++) { boolean fall = false; for (int x = 0; x < 320; x++) for (byte voxel : area.voxels[x][z]) fall |= voxel == EdgeShape.FALL; if (fall) places++; }
        assertTrue(places < 640 * 0.3, "falls along " + places + " of 640 blocks");
    }

    /** The wall under a lake or a fall was a bare upright plane; it stands in rock steps now and still holds the water. */
    @Test void givenWaterHighAboveTheEdge_whenBuilt_thenTheWallBelowHasStepsAndNothingFloats() {
        Heights lake = new Heights() {
            @Override public int floor(int x, int z) { return 128; }
            @Override public int water(int x, int z) { return 131; }
        };
        for (int low : new int[] {45, 70, 100}) {
            EdgeShape edge = new EdgeShape(0, new ZoneSet(List.of(EAST), 96, ZoneSet.Style.ROCKS, 0), 4242, SEA, new Hills(5, low, 6, false), lake);
            Area area = build(edge, 40, 3);
            assertEquals(0, floating(area), "floating rock, low side " + low);
            int stepped = 0, foot = Math.max(low, SEA) + 4, lip = 122;
            for (int z = 0; z < 640; z++) if (face(area, z, lip) - face(area, z, foot) >= 5) stepped++;
            assertTrue(stepped > 640 * 0.75, "stepped wall at " + stepped + " of 640 places, low side " + low);
        }
        assertEquals(0, floating(build(edge(EAST, ZoneSet.Style.ROCKS, 70, 140, true), 16, 3)), "floating rock at the river");
    }

    /** Two lands 100 blocks apart met in one even wall (a foot 8 blocks out at 62 of 640 places); the rest are overhangs and pillars. */
    @Test void givenAVeryHighEdge_whenBuilt_thenTheWallHasSteps() {
        Area area = build(new EdgeShape(0, new ZoneSet(List.of(EAST), 96, ZoneSet.Style.ROCKS, 0), 4242, SEA, new Hills(5, 70, 6, false), new Hills(77, 170, 8, false)), 40, 3);
        assertEquals(0, floating(area));
        int stepped = 0;
        for (int z = 0; z < 640; z++) if (face(area, z, 150) - face(area, z, 95) >= 8) stepped++;
        assertTrue(stepped > 640 * 0.5, "stepped at " + stepped + " of 640 places");
    }

    private static int face(Area area, int z, int y) {
        for (int x = 0; x < 320; x++) if (area.voxels[x][z][y - FROM] == EdgeShape.ROCK) return x;
        return 320;
    }

    @Test void givenSeaOutside_whenAWayGoesDown_thenItEndsAtTheShore() {
        EdgeShape edge = edge(EAST, ZoneSet.Style.ROCKS, 45, 100, false);
        Area area = build(edge, 64, 3);
        int ways = 0, piers = 0;
        for (int x = 0; x < 320; x++) for (int z = 0; z < 64 * 16; z++) if (area.path[x][z]) { ways++; if (edge.ground(x - 160, z) < SEA - 3) piers++; }
        assertTrue(ways > 300, "way columns " + ways);
        assertTrue(piers < ways / 12, piers + " of " + ways + " way columns stand in the water");
    }

    @Test void givenARingAndACorner_whenSearchedForWays_thenTheyStandOnTheEdge() {
        Zone ring = Zone.around(1000, 3000, "x"), area = Zone.area(-500, 500, -800, 800, "x");
        for (Zone zone : List.of(ring, area)) {
            Outline outline = new Outline(zone, 0, 0, List.of());
            List<Outline.EdgePoint> all = outline.edgePoints(0, 0, 256, 1e5);
            assertTrue(all.size() > 10, zone + ": " + all.size());
            for (Outline.EdgePoint p : all) {
                assertEquals(0, outline.distance(p.x(), p.z()), 1e-6);
                assertTrue(outline.distance(p.x() + p.nx() * 5, p.z() + p.nz() * 5) > 4.9, "points into the zone");
                assertTrue(outline.edgePoints(p.x() + 30, p.z() - 20, 256, 60).contains(p), "found from nearby too");
            }
        }
    }

    /** North from 100 and east from 60, the corner itself: both straight edges and the diagonal in one picture. */
    @Test void givenTwoDirectionsThatMeet_whenBuilt_thenNothingFloatsAndTheBorderIsTheDiagonal() {
        Zone south = Zone.side(Zone.Side.SOUTH, 60, "s"), east = Zone.side(Zone.Side.EAST, 20, "e");
        ZoneSet set = new ZoneSet(List.of(south, east), 96, ZoneSet.Style.ROCKS, 256);
        Outline outline = set.outline(0);
        List<Outline.EdgePoint> all = outline.edgePoints(0, 0, 256, 4000);
        assertTrue(all.stream().anyMatch(p -> p.x() > 500 && Math.abs((p.x() - 20) - (p.z() - 60)) < 1e-6), "points along the diagonal");
        for (Outline.EdgePoint p : all) {
            assertEquals(0, outline.distance(p.x(), p.z()), 1e-6);
            assertTrue(outline.distance(p.x() + p.nx() * 5, p.z() + p.nz() * 5) > 4.9, "points into the zone");
        }
        EdgeShape upper = new EdgeShape(0, set, 4242, SEA, new Hills(5, 72, 6, false), new Hills(77, 130, 8, false));
        assertEquals(0, floating(build(upper, 20, 3)));
    }

    /** A second zone far away, above or below in the list, and another centre leave the edge of an area as it was. */
    @Test void givenAnotherZoneInTheList_thenTheEdgeOfThisOneStaysTheSame() {
        Zone far = Zone.area(-9000, -8000, -Zone.OPEN, Zone.OPEN, "y");
        Hills low = new Hills(5, 70, 6, false), high = new Hills(77, 140, 8, false);
        Area alone = build(new EdgeShape(0, new ZoneSet(List.of(EAST), 96, ZoneSet.Style.ROCKS, 256), 4242, SEA, low, high), 14, 1);
        Area second = build(new EdgeShape(1, new ZoneSet(List.of(far, EAST), 96, ZoneSet.Style.ROCKS, 256, 400, -300), 4242, SEA, low, high), 14, 1);
        assertTrue(Arrays.deepEquals(alone.voxels, second.voxels));
        assertTrue(Arrays.deepEquals(alone.path, second.path));
    }
}
