package at.esoren.vystormworlds.zones;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.block.Biome;
import org.bukkit.generator.BiomeParameterPoint;
import org.bukkit.generator.BiomeProvider;
import org.bukkit.generator.ChunkGenerator;
import org.bukkit.generator.WorldInfo;

/** Biomes of every zone in its own area, vanilla biomes (exactly the ones the world would have anyway) in the rest. */
final class ZoneBiomes extends BiomeProvider {
    private final ZoneGenerator generator;
    private volatile BiomeProvider vanilla;
    private final Map<ChunkGenerator, BiomeProvider> providers = new ConcurrentHashMap<>();

    ZoneBiomes(ZoneGenerator generator) { this.generator = generator; }

    void prepare(WorldInfo info) { vanilla = new VanillaBiomes(info.vanillaBiomeProvider()); }

    private BiomeProvider vanilla(WorldInfo info) {
        BiomeProvider known = vanilla;
        return known != null ? known : (vanilla = new VanillaBiomes(info.vanillaBiomeProvider())); // builds a noise sampler, once is enough
    }

    /** The biomes that belong to one of the plugin generators taking part. */
    BiomeProvider of(WorldInfo info, ChunkGenerator own) {
        for (int i = -1; i < generator.zones().zones().size(); i++) if (generator.source(i).generator() == own) return of(info, i);
        return vanilla(info);
    }

    private BiomeProvider of(WorldInfo info, int source) {
        ZoneGenerator.Source from = generator.source(source);
        if (from.biomes() != null) return from.biomes();
        if (from.vanilla()) return vanilla(info);
        return providers.computeIfAbsent(from.generator(), g -> {
            BiomeProvider own = g.getDefaultBiomeProvider(info);
            return own == null ? vanilla(info) : own;
        });
    }

    /** The last columns a thread asked about: the server asks for every height of a column, the owner is the same. */
    private static final class Columns {
        final long[] keys = new long[256];
        final int[] owners = new int[256];
        Columns() { java.util.Arrays.fill(keys, Long.MIN_VALUE); }
    }

    private final ThreadLocal<Columns> columns = ThreadLocal.withInitial(Columns::new);

    private BiomeProvider at(WorldInfo info, int x, int z) {
        Columns last = columns.get();
        long key = ZoneGenerator.key(x, z);
        int slot = (x >> 2 & 15) << 4 | z >> 2 & 15;
        if (last.keys[slot] != key) {
            generator.biomesOf(info, x >> 4, z >> 4);
            last.owners[slot] = generator.owner(info, x, z, 7 * ZoneNoise.at(info.getSeed() ^ 0x810E, x / 13.0, z / 13.0));
            last.keys[slot] = key;
        }
        return of(info, last.owners[slot]);
    }

    @Override public Biome getBiome(WorldInfo info, int x, int y, int z) { return at(info, x, z).getBiome(info, x, y, z); }

    @Override public Biome getBiome(WorldInfo info, int x, int y, int z, BiomeParameterPoint point) { return at(info, x, z).getBiome(info, x, y, z, point); }

    /** Vanilla's list first and in its own order: the order decides the random numbers of vanilla decorations. */
    @Override public List<Biome> getBiomes(WorldInfo info) {
        Set<Biome> all = new LinkedHashSet<>(vanilla(info).getBiomes(info));
        for (int i = -1; i < generator.zones().zones().size(); i++) all.addAll(of(info, i).getBiomes(info));
        return new ArrayList<>(all);
    }
}
