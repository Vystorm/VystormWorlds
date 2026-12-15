package at.esoren.vystormworlds.zones;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class RegionsTest {
    private static final double[] SHARES = {0.3, 0.6};

    private static List<Zone> mixes(String... words) {
        List<Zone> list = new ArrayList<>();
        for (String word : words) list.add(Zone.parse(List.of(word.split(" "))));
        return list;
    }

    @Test void givenSharesWithAndWithoutNumbers_thenTheRestIsSplitEvenlyWithTheWorld() {
        assertArrayEquals(new double[] {1 / 3.0, 2 / 3.0}, Regions.shares(mixes("mix 3k a:b", "mix 3k c:d")), 1e-9);
        assertArrayEquals(new double[] {0.5, 0.75}, Regions.shares(mixes("mix 3k 50 a:b", "mix 3k c:d")), 1e-9);
        assertArrayEquals(new double[] {0.5, 1}, Regions.shares(mixes("mix 3k 80 a:b", "mix 3k 80 c:d")), 1e-9);
    }

    @Test void givenALargeArea_thenEveryGeneratorGetsAboutItsShare() {
        Regions first = new Regions(1000, SHARES, 0, 5), second = new Regions(1000, SHARES, 1, 5);
        int a = 0, b = 0, all = 0;
        for (int x = -60_000; x < 60_000; x += 400) for (int z = -60_000; z < 60_000; z += 400) {
            all++;
            if (first.distance(x, z) > 0) a++; else if (second.distance(x, z) > 0) b++;
        }
        assertEquals(0.3, a / (double) all, 0.03);
        assertEquals(0.3, b / (double) all, 0.03);
    }

    @Test void givenNeighbouringPlaces_thenTheDistanceNearABorderHasNoJumps() {
        for (int own = 0; own < 2; own++) {
            Regions regions = new Regions(2000, SHARES, own, 77);
            for (int z = -9000; z < 9000; z += 611) {
                double before = regions.distance(-30_000, z);
                for (int x = -29_999; x < 30_000; x++) {
                    double now = regions.distance(x, z);
                    if (Math.min(Math.abs(now), Math.abs(before)) < 500) assertTrue(Math.abs(now - before) < 1.35, x + " " + z + ": " + before + " " + now);
                    before = now;
                }
            }
        }
    }

    /** The upper generator may take its place away without moving a border between the lower ones. */
    @Test void givenABorderBetweenTheSecondAndTheWorld_thenTheFirstOneDoesNotMoveIt() {
        Regions first = new Regions(1500, SHARES, 0, 9), second = new Regions(1500, SHARES, 1, 9), alone = new Regions(1500, new double[] {0.6}, 0, 9);
        int seen = 0;
        for (int x = -30_000; x < 30_000; x += 37) for (int z = -3000; z < 3000; z += 41) {
            if (first.distance(x, z) > -60 || Math.abs(second.distance(x, z)) > 20) continue;
            seen++;
            // the two generators of the list together fill exactly the cells one generator with both shares would have
            assertEquals(Math.signum(alone.distance(x, z)), Math.signum(Math.max(first.distance(x, z), second.distance(x, z))));
        }
        assertTrue(seen > 100);
    }

    @Test void givenPointsOnABorder_thenTheyLieOnItAndAreTheSameForEveryCaller() {
        Regions regions = new Regions(2000, SHARES, 0, 3), again = new Regions(2000, SHARES, 0, 3);
        List<Outline.EdgePoint> all = regions.edgePoints(0, 0, 384, 9000);
        assertTrue(all.size() > 40, "" + all.size());
        int inward = 0;
        for (Outline.EdgePoint p : all) {
            assertEquals(0, regions.distance(p.x(), p.z()), 0.3);
            if (regions.distance(p.x() + 10 * p.nx(), p.z() + 10 * p.nz()) > 5) inward++;
            if (Math.hypot(p.x(), p.z()) < 8000) assertTrue(again.edgePoints(p.x() + 170, p.z() - 90, 384, 300).contains(p));
        }
        assertTrue(inward >= all.size() * 0.95, inward + " of " + all.size()); // not in the tip of a region
    }

    @Test void givenRegionsOfDifferentSizesInOneList_thenTheLastTypedSizeCounts() {
        ZoneSet set = ZoneSet.NONE.plus(Zone.parse(List.of("mix", "2k", "a:b"))).plus(Zone.parse(List.of("north", "10k", "c:d"))).plus(Zone.parse(List.of("mix", "4k", "25%", "e:f")));
        assertEquals(List.of("north 10000 c:d", "mix 4000 a:b", "mix 4000 25 e:f"), set.zones().stream().map(Zone::toString).toList());
        assertTrue(set.overlaps().isEmpty());
        assertEquals(set.zones(), set.zones().stream().map(z -> Zone.parse(List.of(z.toString().split(" ")))).toList());
        assertThrows(IllegalArgumentException.class, () -> Zone.parse(List.of("mix", "100", "a:b")));
        assertThrows(IllegalArgumentException.class, () -> Zone.parse(List.of("mix", "3k")));
    }

    /** What a chunk is told must be true for every one of its columns. */
    @Test void givenAMix_thenChunksFarFromBordersReallyBelongToOneGenerator() {
        ZoneSet set = ZoneSet.NONE.withZones(mixes("mix 1500 a:b", "mix 1500 c:d"));
        for (int i = 0; i < 2; i++) {
            EdgeShape edge = new EdgeShape(i, set, 1234, 63, null, null);
            int inside = 0, strip = 0;
            for (int cx = -300; cx < 300; cx += 3) for (int cz = -40; cz < 40; cz += 3) {
                int touches = edge.touches(cx, cz);
                if (touches == 1) { strip++; continue; }
                if (touches == 2) inside++;
                for (int n = 0; n < 16; n += 5) for (int m = 0; m < 16; m += 5) {
                    double s = edge.s((cx << 4) + n, (cz << 4) + m);
                    assertTrue(touches == 2 ? s >= edge.half : s <= -edge.half, cx + " " + cz + " " + touches + " " + s);
                }
            }
            assertTrue(inside > 300 && strip > 100, inside + " " + strip);
        }
    }
}
