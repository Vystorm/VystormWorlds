package at.esoren.vystormworlds.land;

import static org.junit.jupiter.api.Assertions.*;

import java.util.Arrays;
import org.junit.jupiter.api.Test;

class VersionCheckTest {
    /** 4 x 4 old chunks, flat ground at 70 */
    private static OldLand flat() {
        OldLand.Builder b = new OldLand.Builder();
        short[] g = new short[256], w = new short[256];
        Arrays.fill(g, (short) 70);
        Arrays.fill(w, (short) 70);
        for (int x = 0; x < 4; x++) for (int z = 0; z < 4; z++) b.add(x, z, g, w);
        return b.build();
    }

    private static VersionCheck.Sampler land(int height, boolean vanilla) {
        return new VersionCheck.Sampler() {
            @Override public boolean vanilla(int x, int z) { return vanilla; }
            @Override public int ground(int x, int z) { return height; }
        };
    }

    @Test void givenTheSameHeights_whenCompared_thenNothingIsJoined() {
        VersionCheck.Result r = VersionCheck.compare(flat(), land(71, true), 3);
        assertTrue(r.compared() >= VersionCheck.MIN_SAMPLES, "compared " + r.compared());
        assertEquals(1, r.median());
        assertFalse(r.changed());
    }

    @Test void givenHigherLand_whenCompared_thenItIsJoined() {
        VersionCheck.Result r = VersionCheck.compare(flat(), land(90, true), 3);
        assertTrue(r.changed());
        assertEquals(1.0, r.farShare());
        assertTrue(r.describe().contains("middle difference 20.0 blocks"), r.describe());
    }

    @Test void givenSomeColumnsFarOff_whenTheMiddleFits_thenAQuarterFarOffStillCounts() {
        VersionCheck.Sampler third = new VersionCheck.Sampler() {
            @Override public boolean vanilla(int x, int z) { return true; }
            @Override public int ground(int x, int z) { return Math.floorMod(x + z, 3) == 0 ? 95 : 70; }
        };
        VersionCheck.Result r = VersionCheck.compare(flat(), third, 3);
        assertEquals(0, r.median());
        assertTrue(r.farShare() >= 0.25, "share " + r.farShare());
        assertTrue(r.changed());
    }

    @Test void givenNoVanillaLandAtTheBorder_whenCompared_thenThereIsNothingToTell() {
        VersionCheck.Result r = VersionCheck.compare(flat(), land(90, false), 3);
        assertEquals(0, r.compared());
        assertFalse(r.changed());
    }

    @Test void givenAHugeOutline_whenSpread_thenEveryPartIsPicked() {
        OldLand.Builder b = new OldLand.Builder();
        short[] g = new short[256];
        Arrays.fill(g, (short) 64);
        for (int x = 0; x < 60; x++) for (int z = 0; z < 60; z++) b.add(x, z, g, g);
        OldLand land = b.build();
        var picked = VersionCheck.spread(land, 200);
        assertEquals(200, picked.size());
        int minX = picked.stream().mapToInt(OldLand.Edge::x).min().orElseThrow(), maxX = picked.stream().mapToInt(OldLand.Edge::x).max().orElseThrow();
        assertTrue(minX < 16 && maxX > 59 * 16 - 16, minX + ".." + maxX);
    }
}
