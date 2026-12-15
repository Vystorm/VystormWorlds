package at.esoren.vystormworlds.zones;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.List;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

class ZoneSetTest {
    private static Zone zone(String words) { return Zone.parse(List.of(words.split(" "))); }

    private static Outline outline(String words) { return new Outline(zone(words), 0, 0, List.of()); }

    @Test void givenAnArea_whenWrittenInEitherOrder_thenItIsTheSameZone() {
        assertEquals(zone("area x -20000 -10000 a:b"), zone("area x -10k -20k a:b"));
        assertTrue(outline("area x -10k -20k a:b").distance(-15000, 1e6) > 0);
        assertTrue(outline("area x -10k -20k a:b").distance(-9000, 0) < 0);
        assertTrue(outline("area x -10k -20k a:b").distance(-21000, 0) < 0);
        assertEquals(1000, outline("area x 0 10k z 0 10k a:b").distance(1000, 5000), 1e-6);
    }

    @Test void givenARing_whenAsked_thenOnlyThePlaceBetweenBothDistancesIsInside() {
        Outline ring = outline("around 1500 3500 a:b"), open = outline("around 100k a:b");
        assertTrue(ring.distance(1400, 0) < 0 && ring.distance(0, -2000) > 0 && ring.distance(3600, 0) < 0);
        assertTrue(open.distance(99_000, 0) < 0 && open.distance(0, 5_000_000) > 0);
    }

    @Test void givenAnyZone_whenWrittenAsText_thenReadingItGivesTheSameZone() {
        for (String words : List.of("around 1500 3500 a:b", "around 100k x:y::unbounded", "area x -10k -20k a:b", "area z 5 900 a:b", "area x 1 500 z -3 900 vanilla", "north 30k a:b", "off west 0 vanilla", "off area z 5 900 a:b"))
            assertEquals(zone(words), Zone.parse(List.of(zone(words).toString().split(" "))), words);
    }

    @Test void givenNonsense_whenParsed_thenItIsRefused() {
        for (String words : List.of("around a:b", "circle 1 2 a:b", "area x 1 a:b", "area x 5 5 a:b", "around 5 9", "north a:b", "north -5 a:b", "north 5 9 a:b", "off", "up 5 a:b"))
            assertThrows(IllegalArgumentException.class, () -> zone(words), words);
    }

    @Test void givenAWorldWithoutZones_whenWritten_thenNotOneKeyAppears() {
        YamlConfiguration yaml = new YamlConfiguration();
        ZoneSet.NONE.write(yaml);
        assertEquals("", yaml.saveToString());
        List<String> problems = new ArrayList<>();
        assertTrue(ZoneSet.read(yaml, problems).isEmpty());
        assertTrue(problems.isEmpty());
    }

    @Test void givenZones_whenWrittenAndRead_thenEverythingIsKept() {
        ZoneSet set = new ZoneSet(List.of(zone("around 1500 3500 a:b"), zone("area x -10k -20k c:d"), zone("off south 5k e:f")), 128, ZoneSet.Style.SEA, 1000, 40, -70);
        YamlConfiguration yaml = new YamlConfiguration();
        set.write(yaml);
        assertEquals(set, ZoneSet.read(yaml, new ArrayList<>()));
    }

    @Test void givenFourDirections_whenAsked_thenEachHasItsSideAndCornersSplitAlongTheDiagonal() {
        List<Zone> sides = List.of(zone("north 1000 n:n"), zone("east 2000 e:e"), zone("south 500 s:s"), zone("west 3000 w:w"));
        for (List<Zone> list : List.of(sides, sides.reversed())) {
            ZoneSet set = new ZoneSet(list, 96, ZoneSet.Style.ROCKS, 0);
            assertEquals("", at(set, 0, 0));
            assertEquals("", at(set, 1999, -999));
            assertEquals("n:n", at(set, 0, -1001));
            assertEquals("e:e", at(set, 2001, 0));
            assertEquals("s:s", at(set, 0, 501));
            assertEquals("w:w", at(set, -3001, 0));
            // north-east: 5000 beyond the north start, 4900 beyond the east start
            assertEquals("n:n", at(set, 6900, -6000));
            assertEquals("e:e", at(set, 7100, -6000));
            assertEquals("s:s", at(set, 6000, 4600));
            assertEquals("w:w", at(set, -9000, 6400));
            assertTrue(set.overlaps().isEmpty(), "corners are shared on purpose");
        }
    }

    private static String at(ZoneSet set, double x, double z) {
        for (int i = 0; i < set.zones().size(); i++) if (set.outline(i).distance(x, z) > 0) return set.zones().get(i).generator();
        return "";
    }

    @Test void givenACentre_whenMeasured_thenDirectionsAndRingsMoveWithItAndAreasStay() {
        ZoneSet set = new ZoneSet(List.of(zone("area x 0 10 z 0 10 a:a"), zone("north 1000 n:n"), zone("around 5000 r:r")), 96, ZoneSet.Style.ROCKS, 0).withCenter(10_000, -20_000);
        assertEquals("a:a", at(set, 5, 5));
        assertEquals("n:n", at(set, 10_000, -21_001));
        assertEquals("", at(set, 10_000, -20_999));
        assertEquals("r:r", at(set, 15_001, -20_000));
    }

    @Test void givenDirectionsAboveAreas_whenPutTogether_thenAreasComeFirstAndTheRestKeepsItsOrder() {
        ZoneSet set = new ZoneSet(List.of(zone("north 5 n:n"), zone("around 9000 r:r"), zone("area x 1 99 a:a"), zone("east 5 e:e")), 96, ZoneSet.Style.ROCKS, 0);
        assertEquals(List.of("r:r", "a:a", "n:n", "e:e"), set.zones().stream().map(Zone::generator).toList());
        set = new ZoneSet(List.of(zone("around 9000 r:r")), 96, ZoneSet.Style.ROCKS, 0).plus(zone("north 5 n:n"));
        assertEquals("n:n", set.zones().get(0).generator(), "a ring far out must not hide a new direction");
        set = set.plus(zone("north 7 m:m"));
        assertEquals(2, set.zones().size());
        assertEquals("m:m", set.side(Zone.Side.NORTH).generator());
    }

    @Test void givenZonesOverEachOther_whenAsked_thenTheUpperOneIsNamedAndAHiddenOneToo() {
        ZoneSet set = new ZoneSet(List.of(zone("area x 0 1000 z 0 1000 a:a"), zone("area x 900 2000 z 900 2000 b:b"), zone("area x 100 200 z 100 200 c:c"), zone("area x 5000 6000 d:d")), 96, ZoneSet.Style.ROCKS, 0);
        assertEquals(List.of(new ZoneSet.Overlap(1, 2, false), new ZoneSet.Overlap(1, 3, true)), set.overlaps());
        assertEquals(List.of(), set.withZones(List.of(set.zones().get(0).withOn(false), set.zones().get(1), set.zones().get(3))).overlaps());
    }

    @Test void givenAZoneThatIsOff_whenOthersAreAsked_thenItDoesNotCount() {
        ZoneSet set = new ZoneSet(List.of(zone("north 10 n:n"), zone("off east 10 e:e")), 96, ZoneSet.Style.ROCKS, 0);
        assertEquals(1, set.active().zones().size());
        assertEquals(set.active().outline(0).distance(5000, -100), set.outline(0).distance(5000, -100), 1e-9);
    }

    @Test void givenABrokenZoneInTheFile_whenRead_thenItIsReported() {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("zones", List.of("around x", "around 100 a:b"));
        List<String> problems = new ArrayList<>();
        ZoneSet.read(yaml, problems);
        assertEquals(1, problems.size());
    }
}
