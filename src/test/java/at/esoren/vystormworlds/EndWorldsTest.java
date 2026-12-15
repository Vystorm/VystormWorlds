package at.esoren.vystormworlds;

import static org.junit.jupiter.api.Assertions.*;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

/** 1.26.0: dragon respawn timer and end exit per world. */
class EndWorldsTest {
    @Test
    void theDragonComesBackOnlyWhenItIsTimeAndSomeoneIsThere() {
        assertTrue(EndWorlds.time(100, 100L, true, false, false, true));
        assertFalse(EndWorlds.time(99, 100L, true, false, false, true), "too early");
        assertFalse(EndWorlds.time(100, 100L, true, false, false, false), "nobody in the end");
        assertFalse(EndWorlds.time(100, 100L, true, true, false, true), "alive");
        assertFalse(EndWorlds.time(100, 100L, true, false, true, true), "already coming back");
        assertFalse(EndWorlds.time(100, 100L, false, false, false, true), "never killed");
        assertFalse(EndWorlds.time(100, null, true, false, false, true), "no timer");
    }

    @Test
    void propertiesSurviveTheFile() {
        WorldSettings w = new WorldSettings("arena_end");
        w.kind = WorldKind.END;
        assertNull(Properties.set(w, "dragon-respawn", "120", n -> true));
        assertNull(Properties.set(w, "end-exit", "lobby", n -> true));
        assertEquals("unknown-world", Properties.set(w, "end-exit", "nowhere", n -> false));
        assertEquals("bad-value", Properties.set(w, "dragon-respawn", "-1", n -> true));
        YamlConfiguration yaml = new YamlConfiguration();
        w.write(yaml);
        WorldSettings back = WorldSettings.read("arena_end", yaml);
        assertEquals(120, back.dragonRespawn);
        assertEquals("lobby", back.endExit);
        assertNull(Properties.set(w, "end-exit", "none", n -> true));
        assertEquals("none", Properties.get(w, "end-exit"));
        assertNull(Properties.set(w, "dragon-respawn", "off", n -> true));
        assertEquals("off", Properties.get(w, "dragon-respawn"));
    }

    @Test
    void endExitIsRefusedOnWorldsThatAreNoEnd() {
        for (WorldKind kind : new WorldKind[] {WorldKind.NORMAL, WorldKind.NETHER, WorldKind.FLAT, WorldKind.VOID}) {
            WorldSettings w = new WorldSettings("farm");
            w.kind = kind;
            assertEquals("end-exit-not-end", Properties.set(w, "end-exit", "lobby", n -> true), kind.id());
            assertEquals("", w.endExit, "nothing stored on " + kind.id());
            assertNull(Properties.set(w, "end-exit", "none", n -> true), "clearing stays possible on " + kind.id());
        }
        WorldSettings end = new WorldSettings("arena_end");
        end.kind = WorldKind.END;
        assertNull(Properties.set(end, "end-exit", "lobby", n -> true));
    }

    @Test
    void endSettingsShowOnlyOnEnds() {
        assertTrue(WorldPage.fits("dragon-respawn", "end"));
        assertFalse(WorldPage.fits("dragon-respawn", "normal"));
        assertFalse(WorldPage.fits("portal-ratio", "end"));
        assertTrue(WorldPage.fits("portal-ratio", "normal"));
    }
}
