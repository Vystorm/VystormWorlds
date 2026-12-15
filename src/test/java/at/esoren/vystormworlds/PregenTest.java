package at.esoren.vystormworlds;

import static org.junit.jupiter.api.Assertions.*;

import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** Order, shape, progress and the saved state of /worlds pregen. */
class PregenTest {
    @Test
    void ringsCoverTheSquareOnceNearestFirst() {
        PregenPlan plan = new PregenPlan(5, -3, 4, PregenPlan.Shape.SQUARE);
        assertEquals(81, plan.indices());
        assertEquals(81, plan.chunks());
        Set<Long> seen = new HashSet<>();
        int lastRing = 0;
        for (long i = 0; i < plan.indices(); i++) {
            int[] c = plan.at(i);
            int ring = Math.max(Math.abs(c[0] - 5), Math.abs(c[1] + 3));
            assertTrue(ring >= lastRing, "ring order at " + i);
            assertTrue(ring <= 4);
            lastRing = ring;
            assertTrue(seen.add((long) c[0] << 32 | c[1] & 0xffffffffL), "twice at " + i);
        }
        assertArrayEquals(new int[] {5, -3}, plan.at(0));
        assertThrows(IndexOutOfBoundsException.class, () -> plan.at(81));
    }

    @Test
    void neighboursFollowEachOtherInARing() {
        PregenPlan plan = new PregenPlan(0, 0, 6, PregenPlan.Shape.SQUARE);
        for (long i = 2; i < plan.indices(); i++) {
            int[] a = plan.at(i - 1), b = plan.at(i);
            int ringA = Math.max(Math.abs(a[0]), Math.abs(a[1])), ringB = Math.max(Math.abs(b[0]), Math.abs(b[1]));
            if (ringA == ringB) assertEquals(1, Math.abs(a[0] - b[0]) + Math.abs(a[1] - b[1]), "step at " + i);
        }
    }

    @Test
    void circleKeepsTheChunksInside() {
        PregenPlan plan = new PregenPlan(0, 0, 10, PregenPlan.Shape.CIRCLE);
        long counted = 0;
        for (long i = 0; i < plan.indices(); i++) if (plan.contains(i)) {
            counted++;
            int[] c = plan.at(i);
            assertTrue(c[0] * c[0] + c[1] * c[1] <= 100);
        }
        assertEquals(counted, plan.chunks());
        assertEquals(counted, plan.chunksBefore(plan.indices()));
        assertTrue(plan.chunks() < new PregenPlan(0, 0, 10, PregenPlan.Shape.SQUARE).chunks());
        assertEquals(317, plan.chunks()); // lattice points in a circle of radius 10
    }

    @Test
    void blocksBecomeChunks() {
        PregenPlan plan = PregenPlan.ofBlocks(-1, 17, 1000, PregenPlan.Shape.SQUARE);
        assertEquals(-1, plan.centerX());
        assertEquals(1, plan.centerZ());
        assertEquals(63, plan.radius());
        assertEquals(127L * 127, plan.chunks());
        assertEquals(PregenPlan.Shape.CIRCLE, PregenPlan.Shape.parse("Circle"));
        assertEquals(PregenPlan.Shape.SQUARE, PregenPlan.Shape.parse("x"));
    }

    @Test
    void rateAndEta() {
        PregenJob job = new PregenJob("w", new PregenPlan(0, 0, 10, PregenPlan.Shape.SQUARE)); // 441
        assertEquals(-1, job.etaSeconds());
        job.sample(0, 60_000);
        job.done = 100;
        job.sample(10_000, 60_000);
        assertEquals(10.0, job.rate(), 1e-9);
        assertEquals(35, job.etaSeconds());
        job.done = 441;
        job.next = job.plan.indices();
        assertTrue(job.finished());
        job.later.add(new int[] {1, 2});
        assertFalse(job.finished(), "chunks put back keep the job open");
        assertEquals("1:01:01", PregenJob.duration(3661));
        assertEquals("0:05", PregenJob.duration(5));
        assertEquals("?", PregenJob.duration(-1));
    }

    @Test
    void savedJobReadsBack() {
        PregenJob job = new PregenJob("it's world", new PregenPlan(-4, 7, 30, PregenPlan.Shape.CIRCLE));
        job.next = 1234;
        job.done = 1000;
        job.made = 900;
        job.paused = true;
        job.starter = "b1c2";
        job.later.add(new int[] {3, -9});
        job.later.add(new int[] {-12, 40});
        PregenJob back = PregenJob.parse(job.toYaml());
        assertEquals("it's world", back.world);
        assertEquals(job.plan, back.plan);
        assertEquals(1234, back.next);
        assertEquals(1000, back.done);
        assertEquals(900, back.made);
        assertTrue(back.paused);
        assertEquals("b1c2", back.starter);
        assertEquals(2, back.later.size());
        assertArrayEquals(new int[] {-12, 40}, back.later.peekLast());
        assertThrows(IllegalArgumentException.class, () -> PregenJob.parse("world: x\nradius: abc\ncenter-x: 0\ncenter-z: 0"));
        assertThrows(IllegalArgumentException.class, () -> PregenJob.parse("radius: 3"));
    }

    @Test
    void commandWords() {
        WorldPregen.Request r = WorldPregen.Request.parse(new String[] {"pregen", "w", "2000", "center", "100", "-50", "circle", "confirm"}, 2, 1000);
        assertNull(r.error());
        assertEquals(2000, r.radius());
        assertEquals(100.0, r.x());
        assertEquals(-50.0, r.z());
        assertEquals(PregenPlan.Shape.CIRCLE, r.shape());
        assertTrue(r.confirmed());
        WorldPregen.Request d = WorldPregen.Request.parse(new String[] {"pregen", "w"}, 2, 1000);
        assertEquals(1000, d.radius());
        assertNull(d.x());
        assertEquals("pregen-usage", WorldPregen.Request.parse(new String[] {"pregen", "w", "center", "1"}, 2, 1000).error());
        assertEquals("pregen-radius", WorldPregen.Request.parse(new String[] {"pregen", "w", "99999"}, 2, 1000).error());
        assertEquals(3000, WorldPregen.Request.parse(new String[] {"pregen", "w", "3k"}, 2, 1000).radius());
    }
}
