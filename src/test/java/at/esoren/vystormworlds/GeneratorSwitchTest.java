package at.esoren.vystormworlds;

import static org.junit.jupiter.api.Assertions.*;

import at.esoren.vystormworlds.land.SwitchPlan;
import java.util.List;
import org.junit.jupiter.api.Test;

class GeneratorSwitchTest {
    private static GeneratorSwitch.Request parse(String line) { return GeneratorSwitch.Request.parse(line.split(" "), 2); }

    @Test void givenSwitchLargeFrom3000_whenParsed_thenLargeBiomesBeyond3000() {
        var r = parse("generator world switch large from 3_000");
        assertNull(r.error());
        assertEquals("switch", r.op());
        assertEquals(SwitchPlan.Vanilla.LARGE, r.vanilla());
        assertNull(r.generator(), "the generator stays");
        assertEquals(3000, r.from());
        assertEquals(SwitchPlan.DEFAULT_BAND, r.band());
        assertFalse(r.confirmed());
    }

    @Test void givenRemoveWithoutType_whenParsed_thenLargeBiomesIsTheRecommendedDefault() {
        var r = parse("generator world remove confirm");
        assertEquals("remove", r.op());
        assertEquals(SwitchPlan.Vanilla.LARGE, r.vanilla());
        assertEquals("", r.generator());
        assertTrue(r.confirmed());
    }

    @Test void givenRemoveNormalWithBand_whenParsed_thenNormalAndTheBandIsKeptInRange() {
        var r = parse("generator world remove normal band 9999");
        assertEquals(SwitchPlan.Vanilla.NORMAL, r.vanilla());
        assertEquals(SwitchPlan.MAX_BAND, r.band());
    }

    @Test void givenAddLargeBiomes_whenParsed_thenItIsAVanillaSwitch() {
        var r = parse("generator world add large-biomes");
        assertEquals("switch", r.op());
        assertEquals(SwitchPlan.Vanilla.LARGE, r.vanilla());
    }

    @Test void givenAddAPluginGenerator_whenParsed_thenTheGeneratorIsSet() {
        var r = parse("generator world add VystormStrata:alps:7");
        assertEquals("add", r.op());
        assertEquals("VystormStrata:alps:7", r.generator());
        assertEquals(SwitchPlan.Vanilla.KEEP, r.vanilla());
    }

    @Test void givenNoWords_whenParsed_thenStatus() {
        assertEquals("status", parse("generator world").op());
    }

    @Test void givenWrongWords_whenParsed_thenUsageOrNumberError() {
        assertEquals("gen-usage", parse("generator world switch sideways").error());
        assertEquals("gen-usage", parse("generator world add").error());
        assertEquals("gen-bad-number", parse("generator world switch large from far").error());
        assertEquals("gen-usage", parse("generator world remove large extra").error());
    }

    @Test void givenTabCompletion_whenAfterTheWorld_thenTheChoicesAreOffered() {
        assertEquals(List.of("status", "switch", "remove", "add", "cancel"), GeneratorSwitch.complete(new String[] {"generator", "w", ""}, List.of()));
        assertEquals(List.of("large", "normal"), GeneratorSwitch.complete(new String[] {"generator", "w", "switch", ""}, List.of()));
        assertTrue(GeneratorSwitch.complete(new String[] {"generator", "w", "add", ""}, List.of("CaveLand")).contains("CaveLand"));
    }
}
