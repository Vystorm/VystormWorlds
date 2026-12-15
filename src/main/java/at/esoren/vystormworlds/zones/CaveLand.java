package at.esoren.vystormworlds.zones;

import static at.esoren.vystormworlds.zones.ZoneNoise.at;
import static at.esoren.vystormworlds.zones.ZoneNoise.clamp;
import static at.esoren.vystormworlds.zones.ZoneNoise.hash;
import static at.esoren.vystormworlds.zones.ZoneNoise.smooth;
import static at.esoren.vystormworlds.zones.ZoneNoise.unit;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import org.bukkit.HeightMap;
import org.bukkit.Material;
import org.bukkit.block.Biome;
import org.bukkit.block.data.BlockData;
import org.bukkit.generator.BiomeProvider;
import org.bukkit.generator.ChunkGenerator;
import org.bukkit.generator.WorldInfo;

/**
 * The cave world: one huge cavern under a lid of rock that reaches almost to the build limit. The cavern floor has hills,
 * underground lakes and moss, stone pillars carry the ceiling, rock hangs from it with glowing vines, and a few sky holes
 * let daylight in. The top of the lid is soil with forest (the server's own forest decoration grows there). Made for
 * generator zones, where its edge becomes a mountain flank with gates into the cavern; it also makes a whole world.
 */
public final class CaveLand extends ChunkGenerator implements Roofed.Maker {
    /** Registered as a generator preset of Vystorm Worlds. */
    public static final String ID = "vystormworlds:caves";

    private final Function<Material, BlockData> data;
    private final Function<String, BlockData> parsed;
    private final Map<String, Land> lands = new ConcurrentHashMap<>();

    public CaveLand() { this(cached(Material::createBlockData), org.bukkit.Bukkit::createBlockData); }

    CaveLand(Function<Material, BlockData> data, Function<String, BlockData> parsed) {
        this.data = data;
        this.parsed = parsed;
    }

    private static Function<Material, BlockData> cached(Function<Material, BlockData> create) {
        Map<Material, BlockData> known = new ConcurrentHashMap<>();
        return material -> known.computeIfAbsent(material, create);
    }

    Land land(WorldInfo info) {
        return lands.computeIfAbsent(info.getSeed() + "/" + info.getMinHeight() + "/" + info.getMaxHeight(), key -> new Land(info.getSeed(), info.getMinHeight(), info.getMaxHeight()));
    }

    @Override public Roofed roofed(WorldInfo info) { return land(info); }

    // ------------------------------------------------------------------ the shape, pure functions of the place

    /** The land of one seed and build height. */
    static final class Land implements Roofed {
        static final int PILLAR = 100, HOLE = 160, HANG = 26, RISE = 19;
        static final double MASSIF = -0.7;
        static final int PEAK = 90;
        final long seed;
        final int min, max, top, ceilingBase, floorBase, water;

        Land(long seed, int min, int max) {
            this.seed = hash(seed, 0xCA7E, 0, 0);
            this.min = min;
            this.max = max;
            this.top = max - 22;
            this.ceilingBase = max - 40;
            this.floorBase = (int) clamp(66, min + 40, ceilingBase - 100);
            this.water = floorBase - 12;
        }

        @Override public int roofTop(int x, int z) { return top + (int) Math.round(1.6 * at(seed + 1, x / 37.0, z / 37.0) + 0.9 * at(seed + 2, x / 11.0, z / 11.0)); }

        /** Underside of the lid itself, high above everything. */
        double lid(int x, int z) {
            return Math.min(ceilingBase + 6 * at(seed + 3, x / 110.0, z / 110.0) + 3 * at(seed + 4, x / 29.0, z / 29.0), roofTop(x, z) - 8);
        }

        /** 0..1: how much of a hanging massif is above a place; most of the cavern lies under one, with gaps between. */
        double massif(int x, int z) {
            double n = 0.62 * at(seed + 11, x / 180.0, z / 180.0) + 0.38 * at(seed + 12, x / 75.0, z / 75.0) + 0.08 * at(seed + 16, x / 19.0, z / 19.0);
            return smooth(MASSIF, MASSIF + 0.32, n);
        }

        /** Inverted mountains under the massifs: cones of rock that hang 25 to 65 blocks deeper. */
        double peaks(int x, int z) {
            double most = 0;
            int ix = Math.floorDiv(x, PEAK), iz = Math.floorDiv(z, PEAK);
            for (int i = ix - 1; i <= ix + 1; i++) for (int k = iz - 1; k <= iz + 1; k++) {
                if (unit(seed, i, k, 100) > 0.6) continue;
                double r = 25 + 22 * unit(seed, i, k, 101), d = Math.hypot(x + 0.5 - cell(i, k, PEAK, 102, false), z + 0.5 - cell(i, k, PEAK, 103, true));
                d += 6 * at(seed + 104, x / 11.0, z / 11.0);
                if (d >= r) continue;
                most = Math.max(most, (25 + 40 * unit(seed, i, k, 105)) * Math.pow(1 - Math.max(0, d) / r, 1.5));
            }
            return most;
        }

        /**
         * The ceiling as one sees it from the floor: the lid, or the underside of a massif of rock that hangs from it
         * down to about y 150..190 (relative to the build height), never closer than 35 blocks to the floor.
         */
        @Override public double ceiling(int x, int z) {
            double lid = lid(x, z), cover = massif(x, z);
            if (cover <= 0) return lid;
            double low = ceilingBase - 105 - peaks(x, z) + 22 * at(seed + 13, x / 95.0, z / 95.0) + 10 * at(seed + 14, x / 33.0, z / 33.0) - 35 * smooth(0.4, 0.8, at(seed + 15, x / 55.0, z / 55.0));
            return Math.min(lid, Math.max(ZoneNoise.lerp(lid, low, Math.pow(cover, 0.7)), walkFloor(x, z) + 35));
        }

        /** The floor without stalagmites: hills and hollows, and now and then a mountain inside the cavern. */
        double ground(int x, int z) {
            double hills = floorBase + 30 * at(seed + 5, x / 300.0, z / 300.0) + 12 * at(seed + 6, x / 80.0, z / 80.0) + 4 * at(seed + 7, x / 21.0, z / 21.0);
            double mountain = smooth(0.3, 0.9, at(seed + 8, x / 260.0, z / 260.0)) * (70 + 30 * at(seed + 9, x / 45.0, z / 45.0) + 8 * at(seed + 10, x / 13.0, z / 13.0));
            return Math.max(min + 6, Math.min(hills + mountain, ceilingBase - 70));
        }

        @Override public double walkFloor(int x, int z) { return Math.max(ground(x, z), water); }

        /** Where the feature of a cell stands: {@code z} false = its x, true = its z. */
        private double cell(int ix, int iz, int size, int salt, boolean z) { return ((z ? iz : ix) + 0.15 + 0.7 * unit(seed, ix, iz, salt)) * size; }

        /** How far rock hangs down from the ceiling here. */
        double hanging(int x, int z) {
            double most = 0;
            int ix = Math.floorDiv(x, HANG), iz = Math.floorDiv(z, HANG);
            for (int i = ix - 1; i <= ix + 1; i++) for (int k = iz - 1; k <= iz + 1; k++) {
                if (unit(seed, i, k, 40) > 0.6) continue;
                double r = 2 + 5 * unit(seed, i, k, 41), d = Math.hypot(x + 0.5 - cell(i, k, HANG, 42, false), z + 0.5 - cell(i, k, HANG, 43, true));
                if (d >= r) continue;
                double length = 6 + 34 * Math.pow(unit(seed, i, k, 44), 1.5) * (0.5 + r / 10);
                most = Math.max(most, length * Math.pow(1 - d / r, 1.8));
            }
            return most;
        }

        /** How high rock rises from the floor here. */
        double rising(int x, int z) {
            double most = 0;
            int ix = Math.floorDiv(x, RISE), iz = Math.floorDiv(z, RISE);
            for (int i = ix - 1; i <= ix + 1; i++) for (int k = iz - 1; k <= iz + 1; k++) {
                if (unit(seed, i, k, 50) > 0.45) continue;
                double r = 1.5 + 3 * unit(seed, i, k, 51), d = Math.hypot(x + 0.5 - cell(i, k, RISE, 52, false), z + 0.5 - cell(i, k, RISE, 53, true));
                if (d >= r) continue;
                most = Math.max(most, (3 + 14 * unit(seed, i, k, 54)) * Math.pow(1 - d / r, 1.6));
            }
            return most;
        }

        /** A sky hole through the lid. */
        boolean hole(int x, int z) {
            int ix = Math.floorDiv(x, HOLE), iz = Math.floorDiv(z, HOLE);
            for (int i = ix - 1; i <= ix + 1; i++) for (int k = iz - 1; k <= iz + 1; k++) {
                if (unit(seed, i, k, 60) > 0.4) continue;
                double r = 5 + 6 * unit(seed, i, k, 61), d = Math.hypot(x + 0.5 - cell(i, k, HOLE, 62, false), z + 0.5 - cell(i, k, HOLE, 63, true));
                if (d < r + 1.5 * at(seed + 64, x / 4.0, z / 4.0)) return true;
            }
            return false;
        }

        /** A pillar from the floor to the ceiling, wider at both ends. */
        record Pillar(double x, double z, double radius, double floor, double ceiling) {
            double reach() { return radius * 3.4 + 2; }
        }

        List<Pillar> pillars(int x0, int z0, int x1, int z1) {
            List<Pillar> list = new ArrayList<>();
            int margin = 45;
            for (int i = Math.floorDiv(x0 - margin, PILLAR); i <= Math.floorDiv(x1 + margin, PILLAR); i++)
                for (int k = Math.floorDiv(z0 - margin, PILLAR); k <= Math.floorDiv(z1 + margin, PILLAR); k++) {
                    if (unit(seed, i, k, 70) > 0.6) continue;
                    double x = cell(i, k, PILLAR, 71, false), z = cell(i, k, PILLAR, 72, true);
                    list.add(new Pillar(x, z, 5 + 6 * unit(seed, i, k, 73), ground((int) x, (int) z), ceiling((int) x, (int) z)));
                }
            return list;
        }

        boolean pillar(List<Pillar> pillars, int x, int y, int z) {
            for (Pillar p : pillars) {
                double d = Math.hypot(x + 0.5 - p.x, z + 0.5 - p.z);
                if (d > p.reach()) continue;
                double r = p.radius * (1 + 1.1 * (1 - smooth(0, 40, y - p.floor)) + 1.3 * (1 - smooth(0, 45, p.ceiling - y))) + 1.6 * at(seed + 74, x / 7.0, y / 9.0, z / 7.0);
                if (d < r) return true;
            }
            return false;
        }

        /** One column: floor (first free y), lowest block of the lid, first free y above it, and whether the sky shows. */
        record Column(int floor, int under, int top, boolean hole) {}

        Column column(int x, int z) {
            int floor = (int) Math.round(ground(x, z) + rising(x, z)), top = roofTop(x, z);
            int under = (int) Math.round(ceiling(x, z) - hanging(x, z));
            return new Column(floor, Math.max(floor + 8, under), top, hole(x, z));
        }

        /** The first free y of a column seen from above, as the chunk has it: {@code ground} false = water counts. */
        int height(int x, int z, boolean ground) {
            Column c = column(x, z);
            if (!c.hole) return c.top;
            List<Pillar> near = pillars(x, z, x, z);
            for (int y = c.under - 1; y >= c.floor; y--) if (pillar(near, x, y, z)) return y + 1;
            return ground ? c.floor : Math.max(c.floor, water);
        }
    }

    // ------------------------------------------------------------------ the chunk

    private BlockData block(Material material) { return data.apply(material); }

    @Override public void generateNoise(WorldInfo info, Random random, int chunkX, int chunkZ, ChunkData chunk) {
        Land land = land(info);
        int x0 = chunkX << 4, z0 = chunkZ << 4, min = chunk.getMinHeight(), max = chunk.getMaxHeight();
        List<Land.Pillar> pillars = land.pillars(x0, z0, x0 + 15, z0 + 15);
        double[] ground = new double[18 * 18];
        for (int z = -1; z <= 16; z++) for (int x = -1; x <= 16; x++) ground[(z + 1) * 18 + x + 1] = land.ground(x0 + x, z0 + z);
        BlockData vine = parsed.apply("minecraft:cave_vines_plant[berries=false]"), vineLit = parsed.apply("minecraft:cave_vines_plant[berries=true]");
        BlockData tip = parsed.apply("minecraft:cave_vines[age=25,berries=false]"), tipLit = parsed.apply("minecraft:cave_vines[age=25,berries=true]");
        BlockData lichen = parsed.apply("minecraft:glow_lichen[up=true]");
        for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) {
            int wx = x0 + x, wz = z0 + z;
            Land.Column c = land.column(wx, wz);
            int floor = Math.max(min + 6, Math.min(c.floor(), max - 30)), under = Math.min(c.under(), max - 10), top = Math.min(c.top(), max - 1);
            // bedrock, deepslate, stone
            chunk.setBlock(x, min, z, block(Material.BEDROCK));
            for (int y = min + 1; y < min + 5; y++) chunk.setBlock(x, y, z, unit(hash(land.seed, wx, y, wz)) < (min + 5 - y) / 5.0 ? block(Material.BEDROCK) : block(Material.DEEPSLATE));
            int deep = Math.min(floor - 4, (int) Math.floor(7 * unit(hash(land.seed, wx, 1, wz))));
            if (deep > min + 5) chunk.setRegion(x, min + 5, z, x + 1, deep, z + 1, block(Material.DEEPSLATE));
            if (floor - 4 > Math.max(deep, min + 5)) chunk.setRegion(x, Math.max(deep, min + 5), z, x + 1, floor - 4, z + 1, block(Material.STONE));
            surface(land, chunk, ground, x, z, wx, wz, floor, c.hole());
            if (floor < land.water) chunk.setRegion(x, floor, z, x + 1, land.water, z + 1, block(Material.WATER));
            // pillars through the cavern
            for (int y = floor; y < under; y++) if (land.pillar(pillars, wx, y, wz)) chunk.setBlock(x, y, z, block(rock(land, wx, y, wz, false)));
            if (c.hole()) continue;
            // the lid: rock (hanging rock below the smooth ceiling is dripstone), soil and grass on top
            double smoothUnder = land.ceiling(wx, wz);
            for (int y = under; y < top - 4; y++) chunk.setBlock(x, y, z, block(y < smoothUnder - 1 ? Material.DRIPSTONE_BLOCK : rock(land, wx, y, wz, true)));
            if (top - 4 > under) chunk.setRegion(x, Math.max(under, top - 4), z, x + 1, top - 1, z + 1, block(Material.DIRT));
            chunk.setBlock(x, top - 1, z, block(Material.GRASS_BLOCK));
            // light under the ceiling: glow lichen in patches, cave vines with berries now and then
            if (land.pillar(pillars, wx, under - 1, wz) || under - 1 <= floor) continue;
            double pick = unit(hash(land.seed, wx, 90, wz));
            if (pick < 0.035 && under - floor > 30) {
                int length = 2 + (int) (14 * unit(hash(land.seed, wx, 91, wz)));
                boolean lit = unit(hash(land.seed, wx, 92, wz)) < 0.5;
                for (int y = under - 1; y > under - length; y--) chunk.setBlock(x, y, z, lit ? vineLit : vine);
                chunk.setBlock(x, under - length, z, lit ? tipLit : tip);
            } else if (at(land.seed + 93, wx / 6.0, wz / 6.0) > 0.45) chunk.setBlock(x, under - 1, z, lichen);
        }
    }

    /** The top layers of the cavern floor. */
    private void surface(Land land, ChunkData chunk, double[] ground, int x, int z, int wx, int wz, int floor, boolean sky) {
        int i = (z + 1) * 18 + x + 1;
        double steep = Math.max(Math.abs(ground[i + 1] - ground[i - 1]), Math.abs(ground[i + 18] - ground[i - 18])) / 2;
        double patch = at(land.seed + 30, wx / 9.0, wz / 9.0), grain = unit(hash(land.seed, wx, 31, wz));
        Material top, under;
        if (floor < land.water) { top = patch > 0.25 ? Material.GRAVEL : patch > -0.3 ? Material.SAND : Material.CLAY; under = top == Material.SAND ? Material.SANDSTONE : top; }
        else if (floor < land.water + 2) { top = Material.SAND; under = Material.SANDSTONE; }
        else if (steep > 1.3 + 0.4 * grain) { top = rock(land, wx, floor - 1, wz, false); under = top; }
        else if (sky) { top = Material.GRASS_BLOCK; under = Material.DIRT; }
        else if (patch > -0.35) { top = Material.MOSS_BLOCK; under = Material.DIRT; }
        else if (patch > -0.6) { top = grain < 0.5 ? Material.COARSE_DIRT : Material.ROOTED_DIRT; under = Material.DIRT; }
        else { top = Material.GRAVEL; under = Material.STONE; }
        chunk.setRegion(x, floor - 4, z, x + 1, floor - 1, z + 1, block(under));
        chunk.setBlock(x, floor - 1, z, block(top));
    }

    /** Stone with bands of andesite and tuff, as in a cliff. */
    private static Material rock(Land land, int x, int y, int z, boolean lid) {
        double band = at(land.seed + (lid ? 20 : 21), x / 60.0, y / 5.0, z / 60.0);
        return band > 0.42 ? Material.ANDESITE : band < -0.48 ? Material.TUFF : Material.STONE;
    }

    // ------------------------------------------------------------------ what the server does itself

    @Override public boolean shouldGenerateNoise() { return false; }
    @Override public boolean shouldGenerateSurface() { return false; }
    @Override public boolean shouldGenerateCaves() { return false; }
    @Override public boolean shouldGenerateDecorations() { return true; }
    @Override public boolean shouldGenerateMobs() { return true; }
    @Override public boolean shouldGenerateStructures() { return true; }
    @Override public boolean isParallelCapable() { return true; }

    @Override public int getBaseHeight(WorldInfo info, Random random, int x, int z, HeightMap map) {
        return land(info).height(x, z, map == HeightMap.OCEAN_FLOOR || map == HeightMap.OCEAN_FLOOR_WG);
    }

    @Override public BiomeProvider getDefaultBiomeProvider(WorldInfo info) { return new Biomes(land(info)); }

    /** Forest on the lid (the server grows its trees there), lush caves below with some dripstone regions. */
    static final class Biomes extends BiomeProvider {
        private final Land land;

        Biomes(Land land) { this.land = land; }

        @Override public Biome getBiome(WorldInfo info, int x, int y, int z) {
            if (y >= land.top - 14) return at(land.seed + 80, x / 400.0, z / 400.0) > 0.3 ? Biome.BIRCH_FOREST : Biome.FOREST;
            return at(land.seed + 81, x / 600.0, z / 600.0) > 0.4 ? Biome.DRIPSTONE_CAVES : Biome.LUSH_CAVES;
        }

        @Override public List<Biome> getBiomes(WorldInfo info) { return List.of(Biome.FOREST, Biome.BIRCH_FOREST, Biome.LUSH_CAVES, Biome.DRIPSTONE_CAVES); }
    }
}
