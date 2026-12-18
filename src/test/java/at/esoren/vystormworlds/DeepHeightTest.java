package at.esoren.vystormworlds;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

class DeepHeightTest {
    private static DeepHeight.Request parse(String line) { return DeepHeight.Request.parse(line.split(" "), 2); }

    @Test void givenExtendDown_whenParsed_thenTheNewBottomAndConfirm() {
        var r = parse("height world extend-down -256 confirm");
        assertNull(r.error());
        assertEquals("extend", r.op());
        assertEquals(-256, r.newMin());
        assertNull(r.newTop(), "the top stays");
        assertTrue(r.confirmed());
        assertFalse(parse("height world extend-down -1_024").confirmed());
        assertEquals(-1024, parse("height world extend-down -1_024").newMin());
    }

    @Test void givenExtendUp_whenParsed_thenTheNewTop() {
        var r = parse("height world extend-up 512");
        assertNull(r.error());
        assertEquals("extend", r.op());
        assertEquals(512, r.newTop());
        assertNull(r.newMin(), "the bottom stays");
        assertFalse(r.confirmed());
    }

    @Test void givenBothDirections_whenParsed_thenOneChangeInEitherOrder() {
        var r = parse("height world extend-down -256 extend-up 512 confirm");
        assertNull(r.error());
        assertEquals(-256, r.newMin());
        assertEquals(512, r.newTop());
        assertTrue(r.confirmed());
        var s = parse("height world extend-up 512 extend-down -256");
        assertEquals(-256, s.newMin());
        assertEquals(512, s.newTop());
        assertEquals("deep-usage", parse("height world extend-up 512 extend-up 640").error(), "one value per side");
        assertEquals("deep-usage", parse("height world extend-up 512 confirm extend-down -256").error(), "confirm comes last");
    }

    /** 1.28.0 */
    @Test void givenTerrainTall_whenParsed_thenTallerTerrainWithOrWithoutANewTop() {
        var r = parse("height world extend-down -256 extend-up 512 terrain tall confirm");
        assertNull(r.error());
        assertTrue(r.tall());
        assertEquals(512, r.newTop());
        assertTrue(r.confirmed());
        var alone = parse("height world terrain tall");
        assertNull(alone.error());
        assertEquals("extend", alone.op());
        assertTrue(alone.tall());
        assertNull(alone.newTop());
        assertFalse(parse("height world extend-up 512").tall(), "off unless asked for");
        assertEquals("deep-tall-keep", parse("height world terrain normal").error(), "there is no way back");
        assertEquals("deep-usage", parse("height world terrain").error());
        assertEquals("deep-usage", parse("height world terrain flat").error());
        assertEquals("deep-usage", parse("height world terrain tall terrain tall").error());
    }

    @Test void givenNoWords_whenParsed_thenStatus() { assertEquals("status", parse("height world").op()); }

    @Test void givenShrinking_whenParsed_thenRefusedWithAClearMessage() {
        assertEquals("deep-only-grow", parse("height world shrink").error());
        assertEquals("deep-only-grow", parse("height world lower-top 256").error());
        assertEquals("deep-only-grow", parse("height world raise 0").error());
    }

    @Test void givenWrongWords_whenParsed_thenUsageOrNumber() {
        assertEquals("deep-usage", parse("height world extend-down").error());
        assertEquals("deep-usage", parse("height world extend-up").error());
        assertEquals("deep-bad-number", parse("height world extend-down deep").error());
        assertEquals("deep-bad-number", parse("height world extend-up high").error());
        assertEquals("deep-usage", parse("height world extend-down -256 now").error());
        assertEquals("deep-usage", parse("height world sideways").error());
    }

    @Test void givenTabCompletion_whenAsked_thenTheSteps() {
        assertTrue(DeepHeight.complete(new String[] {"height", "world", ""}).contains("extend-down"));
        assertTrue(DeepHeight.complete(new String[] {"height", "world", ""}).contains("extend-up"));
        assertTrue(DeepHeight.complete(new String[] {"height", "world", "extend-down", ""}).contains("-256"));
        assertTrue(DeepHeight.complete(new String[] {"height", "world", "extend-up", ""}).contains("512"));
        assertEquals(java.util.List.of("extend-up", "terrain", "confirm"), DeepHeight.complete(new String[] {"height", "world", "extend-down", "-256", ""}));
        assertEquals(java.util.List.of("extend-down", "terrain", "confirm"), DeepHeight.complete(new String[] {"height", "world", "extend-up", "512", ""}));
        assertEquals(java.util.List.of("terrain", "confirm"), DeepHeight.complete(new String[] {"height", "world", "extend-down", "-256", "extend-up", "512", ""}));
        assertEquals(java.util.List.of("tall"), DeepHeight.complete(new String[] {"height", "world", "extend-up", "512", "terrain", ""}));
        assertEquals(java.util.List.of("confirm"), DeepHeight.complete(new String[] {"height", "world", "extend-down", "-256", "extend-up", "512", "terrain", "tall", ""}));
        assertTrue(DeepHeight.complete(new String[] {"height", "world", ""}).contains("terrain"));
        assertEquals(java.util.List.of(), DeepHeight.complete(new String[] {"height", "world", "status", ""}));
    }
}
