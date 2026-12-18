package at.esoren.vystormworlds.zones;

import java.lang.reflect.Method;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.generator.WorldInfo;

/**
 * Height of the server's own terrain at a place without generating its chunk. Bukkit has no call for that, so the
 * server's generator is asked by reflection (Paper and its forks, 1.20.6 and newer, Mojang names).
 * Minecraft 26.4 renamed the call and digs caves and canyons in the same step that makes the land.
 */
final class VanillaTerrain implements Heights {
    private final Object generator, level, random, oceanFloor, surface;
    private final Method baseHeight;
    private final int sea;
    private final boolean carvesAtOnce;

    VanillaTerrain(WorldInfo info) {
        World world = info instanceof World w ? w : Bukkit.getWorld(info.getUID());
        if (world == null) throw new IllegalStateException("world " + info.getName() + " is not there yet");
        try {
            level = world.getClass().getMethod("getHandle").invoke(world);
            Object source = null;
            for (Method method : level.getClass().getMethods())
                if (method.getName().equals("getChunkSource") && method.getParameterCount() == 0 && !method.isBridge()) source = method.invoke(level);
            Object custom = source.getClass().getMethod("getGenerator").invoke(source);
            random = source.getClass().getMethod("randomState").invoke(source);
            Object vanilla = custom;
            try { vanilla = custom.getClass().getMethod("getDelegate").invoke(custom); }
            catch (NoSuchMethodException plain) { /* a world without a plugin generator */ }
            generator = vanilla;
            Method found = heightCall(generator.getClass());
            if (found == null) throw new NoSuchMethodException("getBaseHeight");
            baseHeight = found;
            carvesAtOnce = !found.getName().equals("getBaseHeight");
            Object ocean = null, top = null;
            for (Object type : found.getParameterTypes()[2].getEnumConstants()) {
                if (((Enum<?>) type).name().equals("OCEAN_FLOOR_WG")) ocean = type;
                if (((Enum<?>) type).name().equals("WORLD_SURFACE_WG")) top = type;
            }
            oceanFloor = ocean;
            surface = top;
            sea = (int) generator.getClass().getMethod("getSeaLevel").invoke(generator);
        } catch (ReflectiveOperationException | RuntimeException missing) {
            throw new IllegalStateException("this server does not tell the height of its own terrain (generator zones need Paper 1.20.6 or newer)", missing);
        }
    }

    /** Both take x, z, height map type, level and random state. */
    private static Method heightCall(Class<?> generator) {
        for (String name : new String[] {"getBaseHeight", "getFirstFreeHeight"})
            for (Method method : generator.getMethods()) if (method.getName().equals(name) && method.getParameterCount() == 5 && !method.isBridge()) return method;
        return null;
    }

    /**
     * Whether this server has what is needed (asked before a world gets zones). Paper 26.4 ignores plugin generators, so
     * a zone would silently get vanilla land there, unless Vystorm Core (0.85.4 or newer) corrects that.
     */
    static boolean supported() {
        try {
            Class<?> type = Class.forName("net.minecraft.world.level.chunk.ChunkGenerator");
            type.getMethod("getSeaLevel");
            Method height = heightCall(type);
            if (height == null) return false;
            WorldInfo.class.getMethod("vanillaBiomeProvider");
            return height.getName().equals("getBaseHeight") || Vystorm.vystorm_core.compat.PluginLand.works();
        } catch (ReflectiveOperationException | LinkageError other) { return false; } // LinkageError: an older Core
    }

    /** Whether caves and canyons are already in the chunk when a plugin generator first sees it (26.4). */
    boolean carvesAtOnce() { return carvesAtOnce; }

    int sea() { return sea; }

    // what OldTerrain (1.28.0) needs to ask the old terrain the same way
    Object generator() { return generator; }
    Object level() { return level; }
    Object oceanFloor() { return oceanFloor; }
    String heightName() { return baseHeight.getName(); }

    /** 1.28.0: taller vanilla terrain brought down near zone edges; answers the faded height of a column */
    interface Fade { int height(int x, int z, int ground, int water); }

    private volatile Fade fade;

    void fade(Fade fade) { this.fade = fade; }

    /** @param ground true: ground below water, false: with water */
    int height(int x, int z, boolean ground) {
        Fade f = fade;
        if (f == null) return raw(x, z, ground);
        int g = raw(x, z, true);
        return ground ? f.height(x, z, g, g) : f.height(x, z, g, Math.max(g, raw(x, z, false)));
    }

    private int raw(int x, int z, boolean ground) {
        try { return (int) baseHeight.invoke(generator, x, z, ground ? oceanFloor : surface, level, random); }
        catch (ReflectiveOperationException failure) { throw new IllegalStateException(failure); }
    }

    @Override public int floor(int x, int z) { return height(x, z, true); }

    /** The sea; lakes of the vanilla terrain above it are left out (the own chunk's blocks show those). */
    @Override public int water(int x, int z) { return Math.max(floor(x, z), sea); }
}
