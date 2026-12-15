package at.esoren.vystormworlds.zones;

import org.bukkit.generator.WorldInfo;

/**
 * A land under a roof: a huge hollow between a cavern floor and a ceiling, with a lid of rock and soil on top. Seen
 * from above (as the edges see every land) it is a high plateau; an edge next to it keeps the plateau as a mountain
 * flank and only opens the hollow behind a wall of rock, with gates from the foot of the flank into it. All values are
 * pure functions of the place, the same for every chunk.
 */
public interface Roofed {
    /** First free y above the lid, as if it had no sky holes. */
    int roofTop(int x, int z);

    /** Smooth underside of the lid (without hanging rock). */
    double ceiling(int x, int z);

    /** Smooth cavern floor, or the surface of the water standing on it: where one walks in. */
    double walkFloor(int x, int z);

    /** A generator that makes such a land. */
    interface Maker {
        Roofed roofed(WorldInfo info);
    }
}
