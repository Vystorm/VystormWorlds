package at.esoren.vystormworlds.zones;

import java.util.function.IntBinaryOperator;
import org.bukkit.World;

/**
 * The ground height of the server's own (vanilla) terrain at a place without generating its chunk (1.26.0: the check
 * after a game version change). Paper 1.20.6 and newer and their forks; null where the server cannot tell it.
 */
public final class VanillaHeights {
    private VanillaHeights() {}

    /** first free y above the ground (below water) of the world's vanilla terrain, or null */
    public static IntBinaryOperator ground(World world) {
        try {
            VanillaTerrain terrain = new VanillaTerrain(world);
            return (x, z) -> terrain.height(x, z, true);
        } catch (RuntimeException | LinkageError missing) {
            return null;
        }
    }
}
