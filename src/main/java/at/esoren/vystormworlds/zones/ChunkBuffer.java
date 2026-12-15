package at.esoren.vystormworlds.zones;

import java.util.function.Function;
import org.bukkit.HeightMap;
import org.bukkit.Material;
import org.bukkit.block.Biome;
import org.bukkit.block.data.BlockData;
import org.bukkit.generator.ChunkGenerator.ChunkData;

/** One chunk in memory: a generator writes into it as into the real chunk, then two of them are joined. */
@SuppressWarnings({"deprecation", "removal"})
final class ChunkBuffer implements ChunkData {
    private final int min, max;
    private final BlockData[] blocks;
    private final BlockData air;
    private final Function<Material, BlockData> data;
    private final BiomeAt biomes;

    interface BiomeAt { Biome at(int x, int y, int z); }

    ChunkBuffer(int min, int max, Function<Material, BlockData> data, BiomeAt biomes) {
        this.min = min;
        this.max = max;
        this.data = data;
        this.biomes = biomes;
        this.air = data.apply(Material.AIR);
        this.blocks = new BlockData[256 * (max - min)];
    }

    static ChunkBuffer copy(ChunkData source, Function<Material, BlockData> data) {
        ChunkBuffer buffer = new ChunkBuffer(source.getMinHeight(), source.getMaxHeight(), data, source::getBiome);
        for (int y = source.getMinHeight(); y < source.getMaxHeight(); y++)
            for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) {
                BlockData block = source.getBlockData(x, y, z);
                if (!Terrain.air(block.getMaterial())) buffer.blocks[buffer.index(x, y, z)] = block;
            }
        return buffer;
    }

    private int index(int x, int y, int z) { return (y - min) << 8 | z << 4 | x; }

    BlockData block(int x, int y, int z) {
        BlockData block = y < min || y >= max ? null : blocks[index(x, y, z)];
        return block == null ? air : block;
    }

    void put(int x, int y, int z, BlockData block) {
        if (x < 0 || z < 0 || x > 15 || z > 15 || y < min || y >= max) return; // as the server's chunk data does
        blocks[index(x, y, z)] = block;
    }

    /** First free y above the ground; trees and plants are no ground. */
    int floor(int x, int z) {
        for (int y = max - 1; y >= min; y--) {
            BlockData block = blocks[index(x, y, z)];
            if (block != null && Terrain.ground(block.getMaterial())) return y + 1;
        }
        return min;
    }

    /** Top of the water standing on the ground, or the ground itself. */
    int water(int x, int z, int floor) {
        int y = floor;
        while (y < max && blocks[index(x, y, z)] != null && Terrain.watery(blocks[index(x, y, z)].getMaterial())) y++;
        return y;
    }

    // ------------------------------------------------------------------ ChunkData

    @Override public int getMinHeight() { return min; }
    @Override public int getMaxHeight() { return max; }
    @Override public Biome getBiome(int x, int y, int z) { return biomes.at(x, y, z); }
    @Override public void setBlock(int x, int y, int z, Material material) { put(x, y, z, data.apply(material)); }
    @Override public void setBlock(int x, int y, int z, org.bukkit.material.MaterialData material) { setBlock(x, y, z, org.bukkit.Bukkit.getUnsafe().fromLegacy(material)); }
    @Override public void setBlock(int x, int y, int z, BlockData block) { put(x, y, z, block); }
    @Override public void setRegion(int x0, int y0, int z0, int x1, int y1, int z1, Material material) { setRegion(x0, y0, z0, x1, y1, z1, data.apply(material)); }
    @Override public void setRegion(int x0, int y0, int z0, int x1, int y1, int z1, org.bukkit.material.MaterialData material) { setRegion(x0, y0, z0, x1, y1, z1, org.bukkit.Bukkit.getUnsafe().fromLegacy(material)); }
    @Override public void setRegion(int x0, int y0, int z0, int x1, int y1, int z1, BlockData block) {
        for (int y = Math.max(min, y0); y < Math.min(max, y1); y++)
            for (int z = Math.max(0, z0); z < Math.min(16, z1); z++)
                for (int x = Math.max(0, x0); x < Math.min(16, x1); x++) blocks[index(x, y, z)] = block;
    }
    @Override public Material getType(int x, int y, int z) { return block(x, y, z).getMaterial(); }
    @Override public org.bukkit.material.MaterialData getTypeAndData(int x, int y, int z) { return new org.bukkit.material.MaterialData(getType(x, y, z)); }
    @Override public BlockData getBlockData(int x, int y, int z) { return block(x, y, z); }
    @Override public byte getData(int x, int y, int z) { return 0; }

    /** Part of the interface on newer servers only. */
    public int getHeight(HeightMap map, int x, int z) {
        int floor = floor(x, z);
        return switch (map) {
            case OCEAN_FLOOR, OCEAN_FLOOR_WG -> floor;
            default -> water(x, z, floor);
        };
    }
}
