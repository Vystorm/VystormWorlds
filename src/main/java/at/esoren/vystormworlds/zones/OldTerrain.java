package at.esoren.vystormworlds.zones;

import java.lang.reflect.Method;
import java.util.Optional;
import java.util.logging.Level;

import org.bukkit.Bukkit;
import org.bukkit.generator.WorldInfo;

import at.esoren.vystormworlds.land.TallFade;

/**
 * 1.28.0: the ground the server's vanilla terrain had before taller terrain (the terrain settings without it, kept by
 * {@link TallFade#beforeTall}), asked without generating a chunk. With it the fade at the edges of generator zones
 * brings the land down to exactly the height it would have had. Paper 26.x and its forks (Mojang names, by
 * reflection); null where the server cannot do it, then the fade works the old height out from the taller one.
 */
final class OldTerrain {
    private final Object generator, level, random, oceanFloor;
    private final Method baseHeight;

    private OldTerrain(Object generator, Object level, Object random, Object oceanFloor, Method baseHeight) {
        this.generator = generator;
        this.level = level;
        this.random = random;
        this.oceanFloor = oceanFloor;
        this.baseHeight = baseHeight;
    }

    /** the old terrain of a world's vanilla land, or null (not taller, no settings kept, or the server cannot) */
    static OldTerrain of(VanillaTerrain current, WorldInfo info) {
        try {
            Object now = current.generator();
            Method settingsOf = now.getClass().getMethod("generatorSettings");
            Object holder = settingsOf.invoke(now);
            Optional<?> key = (Optional<?>) holder.getClass().getMethod("unwrapKey").invoke(holder);
            String name = key.isPresent() ? key.get().toString() : "";
            int colon = name.lastIndexOf(':');
            String settings = colon < 0 ? "overworld" : name.substring(colon + 1).replace("]", "").trim();
            String json = TallFade.beforeTall(settings);
            if (json == null) return null;
            ClassLoader server = now.getClass().getClassLoader();
            Class<?> dynamicOps = Class.forName("com.mojang.serialization.DynamicOps", true, server);
            Object jsonOps = Class.forName("com.mojang.serialization.JsonOps", true, server).getField("INSTANCE").get(null);
            Object access = current.level().getClass().getMethod("registryAccess").invoke(current.level());
            Class<?> provider = Class.forName("net.minecraft.core.HolderLookup$Provider", true, server);
            Object ops = Class.forName("net.minecraft.resources.RegistryOps", true, server).getMethod("create", dynamicOps, provider).invoke(null, jsonOps, access);
            Object element = Class.forName("com.google.gson.JsonParser", true, server).getMethod("parseString", String.class).invoke(null, json);
            Class<?> settingsType = Class.forName("net.minecraft.world.level.levelgen.NoiseGeneratorSettings", true, server);
            Object codec = settingsType.getField("DIRECT_CODEC").get(null);
            Object result = Class.forName("com.mojang.serialization.Decoder", true, server).getMethod("parse", dynamicOps, Object.class).invoke(codec, ops, element);
            Object parsed = result.getClass().getMethod("getOrThrow").invoke(result);
            Object direct = Class.forName("net.minecraft.core.Holder", true, server).getMethod("direct", Object.class).invoke(null, parsed);
            Object biomes = now.getClass().getMethod("getBiomeSource").invoke(now);
            Class<?> biomeSource = Class.forName("net.minecraft.world.level.biome.BiomeSource", true, server);
            Class<?> noiseGen = Class.forName("net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator", true, server);
            Object old = noiseGen.getConstructor(biomeSource, Class.forName("net.minecraft.core.Holder", true, server)).newInstance(biomes, direct);
            Object noiseKey = Class.forName("net.minecraft.core.registries.Registries", true, server).getField("NOISE").get(null);
            Object noises = null;
            for (Method m : access.getClass().getMethods())
                if (m.getName().equals("lookupOrThrow") && m.getParameterCount() == 1) { noises = m.invoke(access, noiseKey); break; }
            Class<?> getter = Class.forName("net.minecraft.core.HolderGetter", true, server);
            Object random = Class.forName("net.minecraft.world.level.levelgen.RandomState", true, server)
                    .getMethod("create", settingsType, getter, long.class).invoke(null, parsed, noises, info.getSeed());
            Method height = null;
            for (Method m : noiseGen.getMethods()) if (m.getName().equals(current.heightName()) && m.getParameterCount() == 5 && !m.isBridge()) height = m;
            if (height == null) return null;
            OldTerrain terrain = new OldTerrain(old, current.level(), random, current.oceanFloor(), height);
            terrain.ground(0, 0); // fails here, not while chunks are made
            return terrain;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unsupported) {
            Bukkit.getLogger().log(Level.WARNING, "[VystormWorlds] taller terrain: the old height of the vanilla land is worked out instead of asked ("
                    + unsupported + ")");
            return null;
        }
    }

    /** first free y above the old ground (below water) */
    int ground(int x, int z) {
        try { return (int) baseHeight.invoke(generator, x, z, oceanFloor, level, random); }
        catch (ReflectiveOperationException failure) { throw new IllegalStateException(failure); }
    }
}
