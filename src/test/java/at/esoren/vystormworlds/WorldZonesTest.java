package at.esoren.vystormworlds;

import static org.junit.jupiter.api.Assertions.*;

import at.esoren.vystormworlds.zones.Zone;
import at.esoren.vystormworlds.zones.ZoneSet;
import java.util.List;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

class WorldZonesTest {
    private static ZoneSet change(ZoneSet set, String words) { return WorldZones.change(set, List.of(words.split(" "))); }

    @Test void givenTheCommandWords_whenApplied_thenTheListChanges() {
        ZoneSet set = change(ZoneSet.NONE, "add around 100k a:b");
        set = change(set, "add area x -10k -20k c:d");
        set = change(set, "insert 1 area z 5 900 vanilla");
        assertEquals(3, set.zones().size());
        assertEquals("", set.zones().get(0).generator());
        assertEquals(2, change(set, "remove 1").zones().size());
        assertEquals(160, change(set, "width 160").width());
        assertEquals(0, change(set, "pass 0").passEvery());
        assertEquals(ZoneSet.Style.SEA, change(set, "style sea").style());
        assertTrue(change(set, "clear").isEmpty());
        ZoneSet now = set;
        for (String bad : List.of("remove 4", "remove", "width 5", "style lava", "pass 3", "fly", "insert 9 around 5 a:b"))
            assertThrows(IllegalArgumentException.class, () -> change(now, bad), bad);
    }

    @Test void givenDirectionsAndSwitches_whenApplied_thenTheListChanges() {
        ZoneSet set = change(change(ZoneSet.NONE, "add north 30k a:b"), "add south 20k c:d");
        ZoneSet both = set;
        assertThrows(IllegalArgumentException.class, () -> change(both, "set 2 north 5 a:b"));
        assertEquals(5, change(set, "set 1 north 5 a:b").zones().get(0).x1());
        set = change(set, "off 1");
        assertFalse(set.zones().get(0).on());
        assertEquals(1, set.active().zones().size());
        assertTrue(change(set, "on 1").zones().get(0).on());
        assertEquals("c:d", change(set, "up 2").zones().get(0).generator());
        assertEquals(-200, change(set, "center 100 -200").centerZ());
        for (String bad : List.of("center 5", "center a b", "on 3", "up 0")) assertThrows(IllegalArgumentException.class, () -> change(both, bad), bad);
        assertThrows(IllegalArgumentException.class, () -> WorldZones.change(both, List.of("add", "west", "5", "Iris:two words")));
    }

    @Test void givenTheMenuForm_whenSaved_thenTheCommandWordsMeanTheSameZone() {
        for (String words : List.of("add area x -10k -20k VystormStrata:alps::unbounded", "add area z 5 900 vanilla", "add around 100 900 a:b", "add around 100 a", "add west 7k preset:a:b")) {
            Zone zone = change(ZoneSet.NONE, words).zones().get(0);
            ZoneForm form = ZoneForm.of(1, zone);
            assertNull(form.problem(), words);
            assertEquals(zone, WorldZones.change(change(ZoneSet.NONE, words), form.words()).zones().get(0), words);
        }
        ZoneForm fresh = ZoneForm.fresh("area");
        assertEquals("zone-bad-open", fresh.problem());
        assertEquals("zone-bad-number", fresh.with(java.util.Map.of("x1", "abc")).problem());
        assertEquals("zone-bad-same", fresh.with(java.util.Map.of("x1", "5", "x2", "5")).problem());
        assertNull(fresh.with(java.util.Map.of("x1", "5")).problem());
        assertEquals("zone-bad-number", ZoneForm.fresh("north").with(java.util.Map.of("x1", "-5")).problem());
        assertEquals("zone-bad-same", ZoneForm.fresh("around").with(java.util.Map.of("x1", "10k", "x2", "10000")).problem());
        assertEquals("zone-bad-id", ZoneForm.fresh("north").with(java.util.Map.of("source", "Iris", "id", "a b")).problem());
        assertEquals(List.of("add", "north", "10000", "vanilla"), ZoneForm.fresh("north").with(java.util.Map.of("id", "left over")).words());
    }

    @Test void givenAWorldWithoutZones_whenSaved_thenTheFileDoesNotKnowThem() {
        WorldSettings world = new WorldSettings("plain");
        YamlConfiguration yaml = new YamlConfiguration();
        world.write(yaml);
        assertFalse(yaml.saveToString().contains("zone"));
        assertSame(ZoneSet.NONE, WorldSettings.read("plain", yaml).zones);
    }

    @Test void givenWorldsThatCannotHaveZones_whenAsked_thenTheReasonIsTold() {
        WorldSettings world = new WorldSettings("w");
        WorldZones.check(world, true, false);
        assertEquals("zones-no-paper", refused(world, false));
        world.kind = WorldKind.VOID;
        assertEquals("zones-no-kind", refused(world, true));
        world.kind = WorldKind.NORMAL;
        world.serverWorld = true;
        assertEquals("zones-no-server-world", refused(world, true));
        // 1.26.0: a server world gets zones through "generator: VystormWorlds" in the server's configuration
        WorldZones.check(world, true, true);
    }

    private static String refused(WorldSettings world, boolean supported) {
        return assertThrows(WorldZones.Refused.class, () -> WorldZones.check(world, supported, false)).key;
    }

    @Test void givenPartsOfTheCommand_whenCompleted_thenTheNextWordIsOffered() {
        List<String> generators = List.of("a:b");
        assertTrue(WorldZones.complete(new String[] {"zones", "w", ""}, generators).contains("add"));
        assertEquals(List.of("around", "north", "east", "south", "west", "area", "mix"), WorldZones.complete(new String[] {"zones", "w", "add", ""}, generators));
        assertTrue(WorldZones.complete(new String[] {"zones", "w", "add", "around", "10k", ""}, generators).contains("a:b"));
        assertEquals(List.of("x", "z"), WorldZones.complete(new String[] {"zones", "w", "add", "area", ""}, generators));
        assertTrue(WorldZones.complete(new String[] {"zones", "w", "add", "area", "x", "1", "2", ""}, generators).containsAll(List.of("z", "a:b")));
    }

    @Test
    void severalStrataLandscapesNeedStrata183() {
        for (String version : new String[] {"1.8.3-26.2", "1.8.3", "1.9.0-26.2", "2.0", "1.10"}) org.junit.jupiter.api.Assertions.assertTrue(WorldZones.severalLandscapes(version), version);
        for (String version : new String[] {"1.8.2-26.2", "1.8", "0.9.9", "", "dev"}) org.junit.jupiter.api.Assertions.assertFalse(WorldZones.severalLandscapes(version), version);
    }
}
