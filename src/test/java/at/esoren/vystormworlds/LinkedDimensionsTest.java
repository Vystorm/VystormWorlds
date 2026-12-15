package at.esoren.vystormworlds;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.bukkit.World;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

/** 1.26.0: several overworlds share one nether, each with its own ratio and portal search radius. */
class LinkedDimensionsTest {
    @Test
    void theRatioScalesBothWays() {
        assertEquals(1 / 8.0, PortalLinks.factor(World.Environment.NORMAL, World.Environment.NETHER, 8), 1e-12);
        assertEquals(8, PortalLinks.factor(World.Environment.NETHER, World.Environment.NORMAL, 8), 1e-12);
        assertEquals(1, PortalLinks.factor(World.Environment.NORMAL, World.Environment.NETHER, 1), 1e-12);
        assertEquals(16, PortalLinks.factor(World.Environment.NETHER, World.Environment.NORMAL, 16), 1e-12);
        assertEquals(1, PortalLinks.factor(World.Environment.NORMAL, World.Environment.THE_END, 8), 1e-12);
        assertEquals(1, PortalLinks.factor(World.Environment.NETHER, World.Environment.NETHER, 8), 1e-12);
    }

    @Test
    void ratioAndSearchRadiusAreProperties() {
        WorldSettings w = new WorldSettings("survival2");
        assertEquals("8", Properties.get(w, "portal-ratio"));
        assertEquals("vanilla", Properties.get(w, "portal-search"));
        assertNull(Properties.set(w, "portal-ratio", "2,5", n -> true));
        assertEquals("2.5", Properties.get(w, "portal-ratio"));
        assertNull(Properties.set(w, "portal-search", "32", n -> true));
        assertEquals("bad-value", Properties.set(w, "portal-ratio", "0", n -> true));
        assertEquals("bad-value", Properties.set(w, "portal-search", "500", n -> true));
        YamlConfiguration yaml = new YamlConfiguration();
        w.write(yaml);
        WorldSettings back = WorldSettings.read("survival2", yaml);
        assertEquals(2.5, back.portalRatio, 1e-12);
        assertEquals(32, back.portalSearch);
        assertTrue(back.problems.isEmpty(), back.problems.toString());
        assertNull(Properties.set(w, "portal-ratio", "vanilla", n -> true));
        YamlConfiguration plain = new YamlConfiguration();
        w.write(plain);
        assertTrue(!plain.contains("links.ratio"), "vanilla ratio is not written");
    }

    @Test
    void twoOverworldsMayNameTheSameNether() {
        WorldSettings a = new WorldSettings("a"), b = new WorldSettings("b");
        assertNull(Properties.set(a, "nether", "hub_nether", n -> true));
        assertNull(Properties.set(b, "nether", "hub_nether", n -> true));
        assertEquals("hub_nether", Properties.get(a, "nether"));
        assertEquals("hub_nether", Properties.get(b, "nether"));
    }
}
