package at.esoren.vystormworlds.zones;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.block.Biome;
import org.bukkit.generator.BiomeParameterPoint;
import org.bukkit.generator.BiomeProvider;
import org.bukkit.generator.WorldInfo;

/**
 * The server's own biomes at the speed of the server. Its Bukkit provider samples the climate again for every place
 * although the caller has just done that (twice the generation time of a vanilla chunk); this one looks the biome up
 * from the climate it is given. Where the server has no such lookup the Bukkit provider answers.
 */
final class VanillaBiomes extends BiomeProvider {
    private final BiomeProvider bukkit;
    private final Map<Object, Biome> known = new ConcurrentHashMap<>();
    private volatile Lookup lookup;
    private volatile boolean none;

    /** {@code find}: climate point to biome holder; {@code point}: six climate values to a climate point. */
    private record Lookup(MethodHandle find, MethodHandle point, Method biome) {}

    VanillaBiomes(BiomeProvider bukkit) { this.bukkit = bukkit; }

    @Override public List<Biome> getBiomes(WorldInfo info) { return bukkit.getBiomes(info); }
    @Override public Biome getBiome(WorldInfo info, int x, int y, int z) { return bukkit.getBiome(info, x, y, z); }

    @Override public Biome getBiome(WorldInfo info, int x, int y, int z, BiomeParameterPoint p) {
        Lookup ready = none ? null : lookup != null ? lookup : find(info);
        if (ready == null) return bukkit.getBiome(info, x, y, z);
        try {
            Object point = ready.point.invokeExact(exact(p.getTemperature()), exact(p.getHumidity()), exact(p.getContinentalness()), exact(p.getErosion()), exact(p.getDepth()), exact(p.getWeirdness()));
            Object holder = (Object) ready.find.invokeExact(point);
            Biome biome = known.get(holder);
            if (biome == null) known.put(holder, biome = (Biome) ready.biome.invoke(null, holder));
            return biome;
        } catch (Throwable broken) {
            none = true;
            return bukkit.getBiome(info, x, y, z);
        }
    }

    /** The server keeps climate values as whole numbers in steps of 1/10000. */
    private static long exact(double value) { return Math.round(value * 10000); }

    private Lookup find(WorldInfo info) {
        World world = info instanceof World w ? w : Bukkit.getWorld(info.getUID());
        if (world == null) return null; // still being made, ask again later
        try {
            Object level = world.getClass().getMethod("getHandle").invoke(world), source = null;
            for (Method method : level.getClass().getMethods())
                if (method.getName().equals("getChunkSource") && method.getParameterCount() == 0 && !method.isBridge()) source = method.invoke(level);
            if (source == null) return null;
            Object generator = source.getClass().getMethod("getGenerator").invoke(source);
            Object biomes = generator.getClass().getMethod("getBiomeSource").invoke(generator);
            try { biomes = biomes.getClass().getField("vanillaBiomeSource").get(biomes); }
            catch (NoSuchFieldException plain) { /* the vanilla source itself */ }
            MethodHandles.Lookup open = MethodHandles.publicLookup();
            for (Method method : biomes.getClass().getMethods()) {
                if (!method.getName().equals("getNoiseBiome") || method.getParameterCount() != 1) continue;
                MethodHandle find = open.unreflect(method).bindTo(biomes).asType(MethodType.methodType(Object.class, Object.class));
                MethodHandle point = open.findConstructor(method.getParameterTypes()[0], MethodType.methodType(void.class, long.class, long.class, long.class, long.class, long.class, long.class))
                        .asType(MethodType.methodType(Object.class, long.class, long.class, long.class, long.class, long.class, long.class));
                Method biome = null;
                for (Method candidate : Class.forName("org.bukkit.craftbukkit.block.CraftBiome").getMethods())
                    if (candidate.getName().equals("minecraftHolderToBukkit")) biome = candidate;
                if (biome != null) return lookup = new Lookup(find, point, biome);
            }
            none = true; // flat or single-biome world: nothing to look up
        } catch (ReflectiveOperationException | RuntimeException | LinkageError other) { none = true; }
        return null;
    }
}
