package at.esoren.vystormworlds;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

class DeepHeightTest {
    private static DeepHeight.Request parse(String line) { return DeepHeight.Request.parse(line.split(" "), 2); }

    @Test void givenExtendDown_whenParsed_thenTheNewBottomAndConfirm() {
        var r = parse("height world extend-down -256 confirm");
        assertNull(r.error());
        assertEquals("extend-down", r.op());
        assertEquals(-256, r.newMin());
        assertTrue(r.confirmed());
        assertFalse(parse("height world extend-down -1_024").confirmed());
        assertEquals(-1024, parse("height world extend-down -1_024").newMin());
    }

    @Test void givenNoWords_whenParsed_thenStatus() { assertEquals("status", parse("height world").op()); }

    @Test void givenRaisingOrShrinking_whenParsed_thenRefusedWithAClearMessage() {
        assertEquals("deep-only-down", parse("height world extend-up 400").error());
        assertEquals("deep-only-down", parse("height world shrink").error());
        assertEquals("deep-only-down", parse("height world lower-top 256").error());
    }

    @Test void givenWrongWords_whenParsed_thenUsageOrNumber() {
        assertEquals("deep-usage", parse("height world extend-down").error());
        assertEquals("deep-bad-number", parse("height world extend-down deep").error());
        assertEquals("deep-usage", parse("height world extend-down -256 now").error());
        assertEquals("deep-usage", parse("height world sideways").error());
    }

    @Test void givenTabCompletion_whenAsked_thenTheSteps() {
        assertTrue(DeepHeight.complete(new String[] {"height", "world", ""}).contains("extend-down"));
        assertTrue(DeepHeight.complete(new String[] {"height", "world", "extend-down", ""}).contains("-256"));
        assertEquals(java.util.List.of("confirm"), DeepHeight.complete(new String[] {"height", "world", "extend-down", "-256", ""}));
    }
}
