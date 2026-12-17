package at.esoren.vystormworlds;

import java.util.Collection;
import java.util.Locale;
import org.bukkit.Bukkit;
import org.bukkit.NamespacedKey;
import org.bukkit.World;

/** Resolves data pack dimension names against loaded worlds and registry entries. Server thread only. */
final class WorldDimensions {
    private WorldDimensions() {}

    /**
     * The name the server gives a world of the Vystorm Worlds data pack ({@code <level>_vystormworlds_<name>}), where
     * bukkit.yml (paper-global.yml) names its generator; every other world keeps its own name.
     */
    static String serverName(WorldSettings w) {
        if (!w.packWorld() || Bukkit.getWorlds().isEmpty()) return w.name;
        return packName(Bukkit.getWorlds().getFirst().getName(), w.name);
    }

    static String packName(String level, String name) { return level + "_" + DimensionPack.NAMESPACE + "_" + name.toLowerCase(Locale.ROOT); }

    /**
     * The entry of a data pack world by the name the server gives it while it starts ({@code <level>_vystormworlds_<name>}
     * or {@code vystormworlds:<name>}); null for any other name. The longest matching name wins.
     */
    static WorldSettings packEntry(java.util.Collection<WorldSettings> all, String serverName) {
        if (serverName == null) return null;
        String lower = serverName.toLowerCase(Locale.ROOT);
        WorldSettings best = null;
        for (WorldSettings w : all) {
            if (!w.packWorld()) continue;
            String own = w.name.toLowerCase(Locale.ROOT);
            if ((lower.endsWith("_" + DimensionPack.NAMESPACE + "_" + own) || lower.equals(DimensionPack.NAMESPACE + ":" + own))
                    && (best == null || own.length() > best.name.length())) best = w;
        }
        return best;
    }

    /** A dimension of a datapack that the server loads at start as {@code <level>_<namespace>_<id>} (not Worlds' own height pack). */
    static boolean datapackDimension(World world) {
        if (world == null || Bukkit.getWorlds().isEmpty()) return false;
        org.bukkit.NamespacedKey key = world.getKey();
        if (key.getNamespace().equals("minecraft") || key.getNamespace().equals(DimensionPack.NAMESPACE)) return false;
        String main = Bukkit.getWorlds().getFirst().getName();
        return world.getName().equals(main + "_" + key.getNamespace() + "_" + key.getKey().replace('/', '_'));
    }
}
