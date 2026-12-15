package at.esoren.vystormworlds.zones;

import static org.junit.jupiter.api.Assertions.*;

import java.lang.reflect.Proxy;
import java.util.ArrayDeque;
import java.util.BitSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.function.Function;
import org.bukkit.HeightMap;
import org.bukkit.Material;
import org.bukkit.block.Biome;
import org.bukkit.block.data.BlockData;
import org.bukkit.generator.BiomeProvider;
import org.bukkit.generator.ChunkGenerator;
import org.bukkit.generator.WorldInfo;
import org.junit.jupiter.api.Test;

/** The cave world alone and as a zone next to open land: lid, cavern, sky holes, the wall along the flank and its gates. */
class CaveLandTest {
    private static final int MIN = -64, MAX = 320;
    private static final Function<Material, BlockData> MATERIALS = ZoneGeneratorTest::data;
    private static final Function<String, BlockData> PARSED = text -> ZoneGeneratorTest.data(text.contains("lichen") ? Material.GLOW_LICHEN : text.contains("plant") ? Material.CAVE_VINES_PLANT : text.contains("vines") ? Material.CAVE_VINES : Material.WATER);

    private static final WorldInfo INFO = (WorldInfo) Proxy.newProxyInstance(CaveLandTest.class.getClassLoader(), new Class<?>[] {WorldInfo.class}, (self, method, args) -> switch (method.getName()) {
        case "getSeed" -> 99L;
        case "getMinHeight" -> MIN;
        case "getMaxHeight" -> MAX;
        case "getName" -> "test";
        default -> throw new UnsupportedOperationException(method.getName());
    });

    private static final BiomeProvider BIOMES = new BiomeProvider() {
        @Override public Biome getBiome(WorldInfo info, int x, int y, int z) { return null; }
        @Override public List<Biome> getBiomes(WorldInfo info) { return List.of(); }
    };

    /** Open land at one height. */
    private static final class Flat extends ChunkGenerator {
        @Override public void generateNoise(WorldInfo info, Random random, int x, int z, ChunkData chunk) { chunk.setRegion(0, MIN, 0, 16, 70, 16, Material.STONE); }
        @Override public int getBaseHeight(WorldInfo info, Random random, int x, int z, HeightMap map) { return 70; }
    }

    private static ChunkBuffer made(ChunkGenerator generator, int x, int z) {
        ChunkBuffer chunk = new ChunkBuffer(MIN, MAX, MATERIALS, (bx, y, bz) -> null);
        generator.generateNoise(INFO, new Random(1), x, z, chunk);
        generator.generateSurface(INFO, new Random(1), x, z, chunk);
        generator.generateBedrock(INFO, new Random(1), x, z, chunk);
        generator.generateCaves(INFO, new Random(1), x, z, chunk);
        return chunk;
    }

    private static ZoneGenerator zoned(CaveLand caves) {
        return new ZoneGenerator(new ZoneSet(List.of(Zone.side(Zone.Side.EAST, 1000, "preset:vystormworlds:caves")), 96, ZoneSet.Style.ROCKS, 384),
                new ZoneGenerator.Source(new Flat(), BIOMES), List.of(new ZoneGenerator.Source(caves, null)), MATERIALS, PARSED);
    }

    @Test void givenACaveWorld_whenChunksAreMade_thenALidCoversAHugeCavernAndTheHeightsAreTheChunks() {
        CaveLand caves = new CaveLand(MATERIALS, PARSED);
        int tall = 0, columns = 0;
        for (int[] chunk : new int[][] {{0, 0}, {7, -3}, {-20, 11}, {40, 40}}) {
            ChunkBuffer buffer = made(caves, chunk[0], chunk[1]);
            for (int x = 0; x < 16; x++) for (int z = 0; z < 16; z++) {
                int wx = (chunk[0] << 4) + x, wz = (chunk[1] << 4) + z, floor = buffer.floor(x, z);
                assertEquals(floor, caves.getBaseHeight(INFO, new Random(), wx, wz, HeightMap.OCEAN_FLOOR_WG), "ground at " + wx + " " + wz);
                assertEquals(buffer.water(x, z, floor), caves.getBaseHeight(INFO, new Random(), wx, wz, HeightMap.WORLD_SURFACE_WG), "surface at " + wx + " " + wz);
                assertSame(Material.BEDROCK, buffer.block(x, MIN, z).getMaterial());
                columns++;
                if (floor < 280) continue; // a sky hole
                assertTrue(floor >= 294 && floor <= 301, "lid top " + floor);
                assertSame(Material.GRASS_BLOCK, buffer.block(x, floor - 1, z).getMaterial());
                int run = 0, longest = 0;
                for (int y = floor - 1; y > MIN; y--) {
                    run = Terrain.ground(buffer.block(x, y, z).getMaterial()) ? 0 : run + 1;
                    longest = Math.max(longest, run);
                }
                if (longest > 40) tall++;
            }
        }
        assertTrue(tall > columns * 0.75, tall + " of " + columns + " columns have a hollow over 40 blocks high");
    }

    @Test void givenALargeArea_thenAFewSkyHolesOpenTheLidPillarsCarryItAndMountainsRiseInside() {
        CaveLand.Land land = new CaveLand(MATERIALS, PARSED).land(INFO);
        int holes = 0, all = 0;
        for (int x = -2000; x < 2000; x += 4) for (int z = -2000; z < 2000; z += 4) { all++; if (land.hole(x, z)) holes++; }
        assertTrue(holes > all / 1000 && holes < all / 40, holes + " of " + all + " places are sky holes");
        assertTrue(land.pillars(-2000, -2000, 2000, 2000).size() > 300);
        int high = 0, places = 0;
        for (int x = -3000; x < 3000; x += 37) for (int z = -3000; z < 3000; z += 41) {
            double floor = land.walkFloor(x, z), ceiling = land.ceiling(x, z);
            assertTrue(ceiling - floor >= 34, "cavern at " + x + " " + z + " only from " + floor + " to " + ceiling);
            assertTrue(ceiling < 292 && land.lid(x, z) > 268, "ceiling " + ceiling);
            places++;
            if (land.lid(x, z) - floor > 140) high++;
        }
        assertTrue(high > places * 0.7 && high < places, high + " of " + places + " places are over 140 blocks high: mostly a huge hall, with mountains inside");
    }

    /** Seen from the floor the lid is beyond a player's view: massifs of rock hang from it, with gaps, and the sky holes stay open. */
    @Test void givenFloorColumns_whenLookingUp_thenMostHaveRockWithin130BlocksAndSkyHolesStayOpen() {
        CaveLand caves = new CaveLand(MATERIALS, PARSED);
        CaveLand.Land land = caves.land(INFO);
        Random random = new Random(5);
        int columns = 0, near = 0, open = 0;
        for (int i = 0; i < 3000; i++) {
            int x = random.nextInt(8000) - 4000, z = random.nextInt(8000) - 4000;
            CaveLand.Land.Column c = land.column(x, z);
            if (c.hole()) continue;
            columns++;
            if (c.under() - c.floor() <= 130) near++;
            if (c.under() - c.floor() > 160) open++;
            assertTrue(c.under() - c.floor() >= 8, "room under the rock at " + x + " " + z);
        }
        assertTrue(near >= columns * 0.85, near + " of " + columns + " floor columns have rock within 130 blocks above");
        assertTrue(open > columns * 0.03, "gaps between the massifs: " + open);
        int holes = 0;
        for (int x = -1500; x < 1500 && holes < 3; x += 3) for (int z = -1500; z < 1500 && holes < 3; z += 3) {
            if (!land.hole(x, z)) continue;
            holes++;
            ChunkBuffer chunk = made(caves, x >> 4, z >> 4);
            int top = chunk.floor(x & 15, z & 15);
            assertTrue(top < 230, "a sky hole at " + x + " " + z + " is closed at " + top);
            for (int y = top; y < MAX; y++) assertFalse(Terrain.ground(chunk.block(x & 15, y, z & 15).getMaterial()), "rock over a sky hole at " + x + " " + y + " " + z);
        }
        assertEquals(3, holes);
    }

    @Test void givenTheEdgeOfACaveZone_thenTheCavernStaysBehindAWallThatThickensAtFootAndVault() {
        ZoneGenerator zoned = zoned(new CaveLand(MATERIALS, PARSED));
        ZoneSet set = zoned.zones();
        EdgeShape edge = new EdgeShape(0, set, INFO.getSeed(), 63, zoned.heights(INFO, -1), zoned.heights(INFO, 0));
        EdgeShape.Column column = new EdgeShape.Column();
        assertNotNull(edge.roofed(true, 1200, 0));
        assertNull(edge.roofed(false, 800, 0));
        for (int y = 60; y < 280; y += 7) {
            assertFalse(edge.hollow(column, 1000, y, 0, 7.9, 60, 280), "never right behind the face");
            assertTrue(edge.hollow(column, 1000, y, 0, edge.half - 2.9, 60, 280), "always open at the inner end of the strip");
        }
        int open = 0;
        for (int z = 0; z < 400; z++) if (edge.hollow(column, 1000, 160, z, 24, 60, 280)) open++;
        int foot = 0;
        for (int z = 0; z < 400; z++) if (edge.hollow(column, 1000, 64, z, 24, 60, 280)) foot++;
        assertTrue(open > 200 && foot < open / 4, "open in the middle " + open + ", at the foot " + foot);
    }

    /** Passable blocks of a few chunks: everything that is not ground. */
    private static final class Open {
        final Map<Long, BitSet> chunks = new HashMap<>();

        boolean at(int x, int y, int z) {
            BitSet bits = chunks.get(ZoneGenerator.key(x >> 4, z >> 4));
            return bits != null && y >= MIN && y < MAX && bits.get((y - MIN) << 8 | (z & 15) << 4 | x & 15);
        }
    }

    @Test void givenAGateInTheFlank_whenTheChunksAroundItAreMade_thenOneWalksFromTheOpenLandIntoTheCavern() {
        CaveLand caves = new CaveLand(MATERIALS, PARSED);
        ZoneGenerator zoned = zoned(caves);
        EdgeShape edge = new EdgeShape(0, zoned.zones(), INFO.getSeed(), 63, zoned.heights(INFO, -1), zoned.heights(INFO, 0));
        double[] gate = null;
        for (int z = 0; z < 4000 && gate == null; z += 64) {
            List<double[]> near = edge.new Pieces(1000, z, 1015, z + 15).gates();
            if (!near.isEmpty()) gate = near.getFirst();
        }
        assertNotNull(gate, "a gate within 4000 blocks of edge");
        assertTrue(gate[3] > gate[0], "it leads east, into the zone");
        Open open = new Open();
        int cx1 = ((int) Math.min(gate[0], gate[3]) - 40) >> 4, cx2 = ((int) Math.max(gate[0], gate[3]) + 40) >> 4;
        int cz1 = ((int) Math.min(gate[1], gate[4]) - 40) >> 4, cz2 = ((int) Math.max(gate[1], gate[4]) + 40) >> 4;
        for (int cx = cx1; cx <= cx2; cx++) for (int cz = cz1; cz <= cz2; cz++) {
            ChunkBuffer chunk = made(zoned, cx, cz);
            BitSet bits = new BitSet();
            for (int y = MIN; y < MAX; y++) for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++)
                if (!Terrain.ground(chunk.block(x, y, z).getMaterial())) bits.set((y - MIN) << 8 | z << 4 | x);
            open.chunks.put(ZoneGenerator.key(cx, cz), bits);
        }
        // from the open land in front of the gate, below the lid: no way over the top and down a sky hole
        int sx = (int) Math.floor(gate[0] - 6), sz = (int) Math.floor(gate[1]), sy = (int) Math.ceil(gate[2]) + 2;
        assertTrue(open.at(sx, sy, sz), "open air in front of the gate at " + sx + " " + sy + " " + sz);
        ArrayDeque<int[]> todo = new ArrayDeque<>();
        java.util.Set<Long> seen = new java.util.HashSet<>();
        todo.add(new int[] {sx, sy, sz});
        boolean inside = false;
        while (!todo.isEmpty() && !inside) {
            int[] p = todo.poll();
            if (zoned.pureOwner(INFO, p[0], p[2]) == 0 && p[1] > caves.land(INFO).walkFloor(p[0], p[2]) + 3) inside = true;
            for (int[] d : new int[][] {{1, 0, 0}, {-1, 0, 0}, {0, 1, 0}, {0, -1, 0}, {0, 0, 1}, {0, 0, -1}}) {
                int x = p[0] + d[0], y = p[1] + d[1], z = p[2] + d[2];
                if (y > 250 || !open.at(x, y, z) || !seen.add(ZoneGenerator.key(x, z) * 512 + y + 64)) continue;
                todo.add(new int[] {x, y, z});
            }
        }
        assertTrue(inside, "the cavern was not reached through the gate from " + java.util.Arrays.toString(gate) + " (" + seen.size() + " places seen)");
    }

    @Test void givenTheCaveZone_whenItsChunksAreMadeInAnyOrder_thenTheyAreAlwaysTheSame() {
        Map<Long, ChunkBuffer> first = new HashMap<>();
        ZoneGenerator one = zoned(new CaveLand(MATERIALS, PARSED));
        for (int x = 58; x < 66; x++) for (int z = 0; z < 2; z++) first.put(ZoneGenerator.key(x, z), made(one, x, z));
        assertTrue(one.joined() > 4);
        ZoneGenerator two = zoned(new CaveLand(MATERIALS, PARSED));
        for (int z = 1; z >= 0; z--) for (int x = 65; x >= 58; x--) {
            ChunkBuffer again = made(two, x, z), before = first.get(ZoneGenerator.key(x, z));
            for (int bx = 0; bx < 16; bx++) for (int bz = 0; bz < 16; bz++) for (int y = MIN; y < MAX; y++) assertSame(before.block(bx, y, bz), again.block(bx, y, bz));
        }
        // the zone reports its true heights to the server, sky holes included
        CaveLand alone = new CaveLand(MATERIALS, PARSED);
        for (int x = 3000; x < 3200; x += 13) assertEquals(alone.getBaseHeight(INFO, new Random(), x, 77, HeightMap.WORLD_SURFACE_WG), one.getBaseHeight(INFO, new Random(), x, 77, HeightMap.WORLD_SURFACE_WG));
        assertNull(one.trial(INFO), "the lid is not too high for the world");
    }
}
