package at.esoren.vystormworlds.zones;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

/** Rough answers of land that is still being worked out must not stay in the cache: the edges would differ per run. */
class SettledHeightsTest {
    /** answers 40 until it is ready, then 120 */
    static final class Slow implements Heights {
        boolean ready;
        @Override public int floor(int x, int z) { return ready ? 120 : 40; }
        @Override public int water(int x, int z) { return floor(x, z); }
        @Override public boolean settled(int x, int z) { return ready; }
    }

    @Test
    void roughAnswersAreAskedAgain() {
        Slow slow = new Slow();
        Heights.Coarse coarse = new Heights.Coarse(slow);
        assertEquals(40, coarse.nodeFloor(3, 4));
        slow.ready = true;
        assertEquals(120, coarse.nodeFloor(3, 4), "the land is ready now, the rough value must not be kept");
        slow.ready = false; // a settled value stays (it cannot change any more)
        assertEquals(120, coarse.nodeFloor(3, 4));
    }

    @Test
    void settledByDefault() {
        Heights flat = new Heights() {
            @Override public int floor(int x, int z) { return 70; }
            @Override public int water(int x, int z) { return 70; }
        };
        assertEquals(true, flat.settled(0, 0));
        assertEquals(70, new Heights.Coarse(flat).nodeFloor(0, 0));
    }
}
