package at.esoren.vystormworlds;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

/** 1.26.0: keeping players inside world borders. */
class BorderGuardTest {
    private static final BorderGuard.Box BOX = BorderGuard.box(0, 0, 100);   // -50 .. 50

    @Test
    void pushPutsThePlayerJustInsideWhereTheyCrossed() {
        assertArrayEquals(new double[] {50 - BorderGuard.INSET, 10}, BorderGuard.target("push", BOX, 80, 10, BorderGuard.INSET), 1e-9);
        assertArrayEquals(new double[] {-50 + BorderGuard.INSET, 50 - BorderGuard.INSET}, BorderGuard.target("push", BOX, -70, 200, BorderGuard.INSET), 1e-9);
    }

    @Test
    void mirrorGoesAsFarInsideAsTheyWereOutside() {
        assertArrayEquals(new double[] {40, 0}, BorderGuard.target("mirror", BOX, 60, 0, BorderGuard.INSET), 1e-9);
        assertArrayEquals(new double[] {0, -45}, BorderGuard.target("mirror", BOX, 0, -55, BorderGuard.INSET), 1e-9);
        // further out than the whole width: still inside
        double[] far = BorderGuard.target("mirror", BOX, 500, 0, BorderGuard.INSET);
        assertTrue(BOX.inside(far[0], far[1], 0));
    }

    @Test
    void wrapComesInAtTheOppositeSide() {
        assertArrayEquals(new double[] {-50 + BorderGuard.INSET, 7}, BorderGuard.target("wrap", BOX, 51, 7, BorderGuard.INSET), 1e-9);
        assertArrayEquals(new double[] {3, 50 - BorderGuard.INSET}, BorderGuard.target("wrap", BOX, 3, -52, BorderGuard.INSET), 1e-9);
    }

    @Test
    void aTinyBorderPutsPlayersInTheMiddle() {
        BorderGuard.Box tiny = BorderGuard.box(10, 10, 2);
        assertArrayEquals(new double[] {10, 10}, BorderGuard.target("push", tiny, 30, 30, BorderGuard.INSET), 1e-9);
    }

    @Test
    void insideAndEdgeDistance() {
        assertTrue(BOX.inside(50, -50, 0));
        assertFalse(BOX.inside(50.2, 0, 0));
        assertTrue(BOX.inside(50.2, 0, 0.5));
        assertEquals(5, BOX.edgeDistance(45, 0), 1e-9);
        assertTrue(BOX.edgeDistance(60, 0) < 0);
    }

    @Test
    void theSpawnCentreIsBlockAccurate() {
        org.bukkit.Location spawn = new org.bukkit.Location(null, 10.7, 64, -3.2);
        // even size: the border runs along block edges around the spawn block's corner
        assertArrayEquals(new double[] {10, -4}, BorderEvents.center("spawn", spawn, 1000), 1e-9);
        // odd size: the spawn block is the middle one
        assertArrayEquals(new double[] {10.5, -3.5}, BorderEvents.center("spawn", spawn, 999), 1e-9);
        // an explicit centre stays as typed
        assertArrayEquals(new double[] {3, 4}, BorderEvents.center("3 4", spawn, 1000), 1e-9);
    }

    @Test
    void theModeIsAPropertyThatSurvivesTheFile() {
        WorldSettings w = new WorldSettings("arena");
        assertEquals("bad-value", Properties.set(w, "border-mode", "bounce", n -> true));
        assertEquals(null, Properties.set(w, "border-mode", "WRAP", n -> true));
        assertEquals("wrap", Properties.get(w, "border-mode"));
        w.border = 500;
        YamlConfiguration yaml = new YamlConfiguration();
        w.write(yaml);
        WorldSettings back = WorldSettings.read("arena", yaml);
        assertEquals("wrap", back.borderMode);
        assertEquals("push", BorderGuard.mode(new WorldSettings("x")));
        assertTrue(Features.SWITCHES.contains(Features.BORDER_GUARD));
    }
}
