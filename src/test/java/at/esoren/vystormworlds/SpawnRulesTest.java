package at.esoren.vystormworlds;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** Checks spawn search boundaries without a running server. Any thread. */
class SpawnRulesTest {
    @Test
    void givenRadiusBelowStep_whenSearching_thenOnlyOriginIsVisited() {
        var chunks = SpawnRules.spawnChunks(3, 4);
        org.junit.jupiter.api.Assertions.assertEquals(1, chunks.size());
        assertArrayEquals(new int[] {0, 0}, chunks.getFirst());
    }

    @Test
    void givenBiomeNames_whenFiltering_thenOnlyOceanAndRiverNamesAreWet() {
        assertTrue(SpawnRules.wetBiome("cold_ocean"));
        assertTrue(SpawnRules.wetBiome("river"));
        assertFalse(SpawnRules.wetBiome("swamp"));
    }
}
