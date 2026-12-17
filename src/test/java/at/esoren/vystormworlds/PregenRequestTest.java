package at.esoren.vystormworlds;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** Checks command parsing and trim geometry without server registries. Any thread. */
class PregenRequestTest {
    @Test
    void givenExplicitCenter_whenSpawnFollows_thenCenterIsReset() {
        var request = PregenRequest.parse(new String[] {"center", "42", "16", "spawn"}, 0, 1000);
        assertNull(request.error());
        assertNull(request.x());
        assertNull(request.z());
    }

    @Test
    void givenMaximumRadius_whenParsing_thenLimitIsInclusive() {
        var request = PregenRequest.parse(new String[] {"30k"}, 0, 0);
        assertNull(request.error());
        assertEquals(30_000, request.radius());
    }

    @Test
    void givenCircularTrim_whenTestingChunks_thenCenterIsKeptAndCornerIsOutside() {
        var circle = PregenRequest.circle(-4, 8, 10);
        assertTrue(circle.contains(-4, 8));
        assertFalse(circle.contains(6, 18));
    }
}
