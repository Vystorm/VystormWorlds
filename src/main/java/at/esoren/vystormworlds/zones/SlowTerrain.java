package at.esoren.vystormworlds.zones;

import java.lang.reflect.Method;
import java.util.List;
import java.util.function.Function;
import org.bukkit.generator.ChunkGenerator;

/**
 * A generator that has to work out its land for a long time before it can make chunks (Vystorm Strata simulates
 * erosion, half a minute and more per tile). A chunk at an edge needs land hundreds of blocks around it; waiting for
 * that inside chunk generation would stop new chunks in every world of the server. Such a generator tells what is
 * ready and works ahead instead. The methods are looked up by name, so neither plugin needs the other to run:
 *
 * <ul>
 *   <li>{@code ChunkGenerator forZones(Function<int[], int[]> use, List<ChunkGenerator> others)}: the generator to use in
 *       a world with zones. {@code use} gets {chunkX, chunkZ} and answers null (no land of this generator), an empty
 *       array (the chunk is its own) or {x1, z1, x2, z2} (a chunk at an edge, which needs the true land of these blocks).
 *       Throws {@link IllegalArgumentException} with a reason when it cannot take part next to {@code others}.</li>
 *   <li>{@code boolean terrainReady(int x1, int z1, int x2, int z2)}: never waits.</li>
 *   <li>{@code void prepareTerrain(int x1, int z1, int x2, int z2, int rank)}: works ahead, small ranks first, 0 = somebody waits.</li>
 * </ul>
 */
public final class SlowTerrain {
    private final ChunkGenerator generator;
    private final Method ready, prepare;

    private SlowTerrain(ChunkGenerator generator, Method ready, Method prepare) { this.generator = generator; this.ready = ready; this.prepare = prepare; }

    /** Null for an ordinary generator. */
    static SlowTerrain of(ChunkGenerator generator) {
        if (generator == null) return null;
        try {
            Class<?> type = generator.getClass();
            return new SlowTerrain(generator, open(type.getMethod("terrainReady", int.class, int.class, int.class, int.class)),
                    open(type.getMethod("prepareTerrain", int.class, int.class, int.class, int.class, int.class)));
        } catch (NoSuchMethodException ordinary) { return null; }
    }

    private static Method open(Method method) { method.setAccessible(true); return method; }

    /** The generator that takes part in zones: {@code generator} itself unless it names another one. */
    public static ChunkGenerator forZones(ChunkGenerator generator, Function<int[], int[]> use, List<ChunkGenerator> others) {
        Method method;
        try { method = open(generator.getClass().getMethod("forZones", Function.class, List.class)); }
        catch (NoSuchMethodException ordinary) { return generator; }
        return (ChunkGenerator) call(method, generator, use, others);
    }

    /** Whether a generator knows about zones at all. */
    public static boolean takesPart(ChunkGenerator generator) {
        try { generator.getClass().getMethod("forZones", Function.class, List.class); return true; }
        catch (NoSuchMethodException ordinary) { return false; }
    }

    boolean ready(int[] box) { return (boolean) call(ready, generator, box[0], box[1], box[2], box[3]); }

    void prepare(int[] box, int rank) { call(prepare, generator, box[0], box[1], box[2], box[3], rank); }

    private static Object call(Method method, Object on, Object... args) {
        try { return method.invoke(on, args); }
        catch (java.lang.reflect.InvocationTargetException failure) {
            if (failure.getCause() instanceof RuntimeException cause) throw cause;
            if (failure.getCause() instanceof Error cause) throw cause;
            throw new IllegalStateException(failure.getCause());
        } catch (IllegalAccessException failure) { throw new IllegalStateException(failure); }
    }
}
