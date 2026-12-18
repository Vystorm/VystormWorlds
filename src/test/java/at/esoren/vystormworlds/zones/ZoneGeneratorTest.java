package at.esoren.vystormworlds.zones;

import static org.junit.jupiter.api.Assertions.*;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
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
import org.junit.jupiter.api.Test;

/** Dispatch and joining with two small plugin generators; the server's own terrain is proven on a real server. */
class ZoneGeneratorTest {
    private static final Map<Material, BlockData> DATA = new ConcurrentHashMap<>();

    static BlockData data(Material material) {
        return DATA.computeIfAbsent(material, m -> (BlockData) Proxy.newProxyInstance(ZoneGeneratorTest.class.getClassLoader(), new Class<?>[] {BlockData.class}, (self, method, args) -> switch (method.getName()) {
            case "getMaterial" -> m;
            case "equals" -> self == args[0];
            case "hashCode" -> m.ordinal();
            case "toString" -> m.name();
            default -> throw new UnsupportedOperationException(method.getName());
        }));
    }

    private static final WorldInfo INFO = (WorldInfo) Proxy.newProxyInstance(ZoneGeneratorTest.class.getClassLoader(), new Class<?>[] {WorldInfo.class}, (self, method, args) -> switch (method.getName()) {
        case "getSeed" -> 99L;
        case "getMinHeight" -> 0;
        case "getMaxHeight" -> 256;
        case "getName" -> "test";
        default -> throw new UnsupportedOperationException(method.getName());
    });

    private static final BiomeProvider BIOMES = new BiomeProvider() {
        @Override public Biome getBiome(WorldInfo info, int x, int y, int z) { return null; }
        @Override public List<Biome> getBiomes(WorldInfo info) { return List.of(); }
    };

    /** Flat ground of one rock at one height; counts its chunks. */
    private static class Flat extends ChunkGenerator {
        final int height;
        final Material rock;
        final boolean silent;
        final List<Long> made = Collections.synchronizedList(new ArrayList<>());

        Flat(int height, Material rock, boolean silent) { this.height = height; this.rock = rock; this.silent = silent; }

        @Override public void generateNoise(WorldInfo info, Random random, int x, int z, ChunkData chunk) {
            made.add(ZoneGenerator.key(x, z));
            chunk.setRegion(0, 0, 0, 16, height, 16, rock);
        }
        @Override public int getBaseHeight(WorldInfo info, Random random, int x, int z, HeightMap map) {
            if (silent) throw new UnsupportedOperationException();
            return height;
        }
    }

    private static final Function<Material, BlockData> MATERIALS = ZoneGeneratorTest::data;

    private static ZoneGenerator zoned(Flat world, Flat... zones) {
        List<Zone> list = new ArrayList<>();
        List<ZoneGenerator.Source> sources = new ArrayList<>();
        for (int i = 0; i < zones.length; i++) {
            list.add(i == 0 ? Zone.area(1000, Zone.OPEN, -Zone.OPEN, Zone.OPEN, "a") : Zone.area(500, 2000, -Zone.OPEN, Zone.OPEN, "b"));
            sources.add(new ZoneGenerator.Source(zones[i], BIOMES));
        }
        return new ZoneGenerator(new ZoneSet(list, 96, ZoneSet.Style.ROCKS, 256), new ZoneGenerator.Source(world, BIOMES), sources, MATERIALS, text -> data(Material.WATER));
    }

    private static ChunkBuffer chunk(ZoneGenerator generator, int x, int z) {
        ChunkBuffer chunk = new ChunkBuffer(0, 256, MATERIALS, (bx, y, bz) -> null);
        generator.generateNoise(INFO, new Random(1), x, z, chunk);
        generator.generateSurface(INFO, new Random(1), x, z, chunk);
        generator.generateBedrock(INFO, new Random(1), x, z, chunk);
        generator.generateCaves(INFO, new Random(1), x, z, chunk);
        return chunk;
    }

    private static void assertFlat(ChunkBuffer chunk, int height, Material rock) {
        for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) for (int y = 0; y < 256; y++) assertSame(y < height ? rock : Material.AIR, chunk.block(x, y, z).getMaterial());
    }

    /** 1.28.0: a vanilla world with a zone of a plugin generator (like a Strata zone): the share of vanilla land per place */
    @Test void givenAVanillaWorldWithAPluginZone_whenAskedForTheVanillaShare_thenOneOutsideZeroInsideSmoothAcrossTheStrip() {
        Flat zone = new Flat(130, Material.BASALT, false);
        ZoneGenerator zoned = new ZoneGenerator(new ZoneSet(List.of(Zone.area(1000, Zone.OPEN, -Zone.OPEN, Zone.OPEN, "a")), 96, ZoneSet.Style.ROCKS, 256),
                new ZoneGenerator.Source(null, null), List.of(new ZoneGenerator.Source(zone, BIOMES)), MATERIALS, text -> data(Material.WATER));
        assertTrue(zoned.hasVanilla());
        assertEquals(1, zoned.vanillaShare(INFO, 0, 0), 1e-9, "the vanilla world");
        assertEquals(0, zoned.vanillaShare(INFO, 1600, 0), 1e-9, "the plugin zone");
        double last = 1;
        for (int x = 800; x <= 1200; x += 4) {
            double v = zoned.vanillaShare(INFO, x, 0);
            assertTrue(v <= last + 1e-9 && v >= 0 && v <= 1, "falls across the strip at x " + x);
            assertEquals(zoned.inStrip(INFO, x, 0), v > 0 && v < 1, "between 0 and 1 only in the strip, x " + x);
            last = v;
        }
        assertFalse(zoned(new Flat(70, Material.STONE, false), zone).hasVanilla(), "only plugin generators");
    }

    /** 1.28.0: where taller vanilla terrain fades: the distance of vanilla land to the edge of a plugin zone */
    @Test void givenAVanillaWorldWithAPluginZone_whenAskedForTheDistanceToPluginLand_thenZeroInTheStripAndGrowingOutside() {
        Flat zone = new Flat(130, Material.BASALT, false);
        ZoneGenerator zoned = new ZoneGenerator(new ZoneSet(List.of(Zone.area(1000, Zone.OPEN, -Zone.OPEN, Zone.OPEN, "a")), 96, ZoneSet.Style.ROCKS, 256),
                new ZoneGenerator.Source(null, null), List.of(new ZoneGenerator.Source(zone, BIOMES)), MATERIALS, text -> data(Material.WATER));
        assertEquals(0, zoned.pluginDistance(INFO, 1600, 0), 1e-9, "plugin land");
        double last = 0;
        for (int x = 1000; x >= 600; x -= 8) {
            double d = zoned.pluginDistance(INFO, x, 0);
            if (zoned.inStrip(INFO, x, 0)) assertEquals(0, d, 1e-9, "strip at x " + x);
            assertTrue(d >= last - 1e-6, "grows away from the zone, x " + x);
            last = d;
        }
        assertTrue(zoned.pluginDistance(INFO, 0, 0) > 500, "far away");
        assertEquals(0, zoned(new Flat(70, Material.STONE, false), zone).pluginDistance(INFO, 0, 0), 1e-9, "a world of plugin generators");
    }

    @Test void givenPlacesFarFromTheEdge_whenGenerated_thenOneGeneratorAloneMadeThem() {
        Flat world = new Flat(70, Material.STONE, false), zone = new Flat(130, Material.BASALT, false);
        ZoneGenerator zoned = zoned(world, zone);
        assertFlat(chunk(zoned, 0, 0), 70, Material.STONE);
        assertTrue(zone.made.isEmpty());
        assertFlat(chunk(zoned, 100, 3), 130, Material.BASALT);
        assertEquals(1, world.made.size());
        assertEquals(-1, zoned.zoneAt(INFO, 0, 0));
        assertEquals(0, zoned.zoneAt(INFO, 1600, 0));
        assertSame(world, zoned.generatorAt(INFO, 0, 0));
        assertSame(zone, zoned.generatorAt(INFO, 1600, 0));
        assertEquals(0, zoned.joined());
    }

    @Test void givenAChunkOnTheEdge_whenGeneratedInAnyOrder_thenItHasBothRocksAndIsAlwaysTheSame() {
        for (boolean silent : new boolean[] {false, true}) {
            Map<Long, ChunkBuffer> first = new HashMap<>();
            ZoneGenerator one = zoned(new Flat(70, Material.STONE, silent), new Flat(130, Material.BASALT, silent));
            for (int z = 0; z < 4; z++) for (int x = 56; x < 69; x++) first.put(ZoneGenerator.key(x, z), chunk(one, x, z));
            assertTrue(one.joined() > 10);
            ZoneGenerator two = zoned(new Flat(70, Material.STONE, silent), new Flat(130, Material.BASALT, silent));
            int stone = 0, basalt = 0;
            for (int z = 3; z >= 0; z--) for (int x = 68; x >= 56; x--) {
                ChunkBuffer again = chunk(two, x, z), before = first.get(ZoneGenerator.key(x, z));
                for (int bx = 0; bx < 16; bx++) for (int bz = 0; bz < 16; bz++) for (int y = 0; y < 256; y++) {
                    assertSame(before.block(bx, y, bz), again.block(bx, y, bz));
                    if (y >= 70 && y < 130 && one.inStrip(INFO, x * 16 + bx, z * 16 + bz)) {
                        Material type = again.block(bx, y, bz).getMaterial();
                        if (type == Material.STONE) stone++; else if (type == Material.BASALT) basalt++;
                    }
                }
            }
            assertTrue(stone > 500 && basalt > 500, stone + " stone, " + basalt + " basalt");
        }
    }

    @Test void givenTwoZonesThatOverlap_whenAsked_thenTheUpperOneWins() {
        Flat world = new Flat(70, Material.STONE, false), upper = new Flat(90, Material.BASALT, false), lower = new Flat(110, Material.TUFF, false);
        ZoneGenerator zoned = zoned(world, upper, lower);
        assertFlat(chunk(zoned, 0, 0), 70, Material.STONE);
        assertFlat(chunk(zoned, 45, 0), 110, Material.TUFF);
        assertFlat(chunk(zoned, 100, 0), 90, Material.BASALT);
        assertEquals(110, zoned.getBaseHeight(INFO, new Random(), 45 * 16, 0, HeightMap.WORLD_SURFACE_WG));
    }

    private static ZoneGenerator sides(Flat world, List<Flat> generators, String... zones) {
        List<Zone> list = new ArrayList<>();
        for (String zone : zones) list.add(Zone.parse(List.of(zone.split(" "))));
        return new ZoneGenerator(new ZoneSet(list, 96, ZoneSet.Style.ROCKS, 256), new ZoneGenerator.Source(world, BIOMES),
                generators.stream().map(g -> new ZoneGenerator.Source(g, BIOMES)).toList(), MATERIALS, text -> data(Material.WATER));
    }

    @Test void givenFourDirections_whenGenerated_thenEachSideHasItsOwnGeneratorAndCornersAreSplit() {
        Flat world = new Flat(70, Material.STONE, false), n = new Flat(90, Material.BASALT, false), e = new Flat(110, Material.TUFF, false), s = new Flat(80, Material.CALCITE, false), w = new Flat(100, Material.DIORITE, false);
        ZoneGenerator zoned = sides(world, List.of(n, e, s, w), "north 1000 n:n", "east 2000 e:e", "south 500 s:s", "west 3000 w:w");
        assertFlat(chunk(zoned, 0, 0), 70, Material.STONE);
        assertFlat(chunk(zoned, 0, -90), 90, Material.BASALT);
        assertFlat(chunk(zoned, 150, 0), 110, Material.TUFF);
        assertFlat(chunk(zoned, 0, 60), 80, Material.CALCITE);
        assertFlat(chunk(zoned, -220, 0), 100, Material.DIORITE);
        // far out in the north-east: the border is the line x - 2000 = -z - 1000
        assertSame(n, zoned.generatorAt(INFO, 5000, -4500));
        assertSame(e, zoned.generatorAt(INFO, 5500, -4000));
        int rocks = 0, tuff = 0;
        for (int shift = -4; shift <= 4; shift++) { ChunkBuffer corner = chunk(zoned, (5000 >> 4) + shift, -4000 >> 4); for (int x = 0; x < 16; x++) for (int z = 0; z < 16; z++) for (int y = 0; y < 110; y++) {
            Material type = corner.block(x, y, z).getMaterial();
            if (type == Material.BASALT) rocks++; else if (type == Material.TUFF) tuff++;
            assertNotSame(Material.STONE, type, "the land in the middle has nothing to do with this corner");
        } }
        assertTrue(rocks > 100 && tuff > 100, rocks + " basalt, " + tuff + " tuff");
    }

    @Test void givenAGeneratorThatCannotShareAWorld_whenTried_thenTheReasonIsKnownBeforeAnyChunk() {
        Flat world = new Flat(70, Material.STONE, false);
        Flat broken = new Flat(90, Material.BASALT, false) {
            @Override public void generateNoise(WorldInfo info, Random random, int x, int z, ChunkData chunk) { throw new IllegalStateException("outer", new IllegalStateException("wrong height range")); }
        };
        ZoneGenerator.Problem problem = sides(world, List.of(broken), "north 1000 a:a").trial(INFO);
        assertEquals(new ZoneGenerator.Problem(0, ZoneGenerator.Problem.Reason.FAILS, "wrong height range"), problem);
        assertEquals(ZoneGenerator.Problem.Reason.NO_GROUND, sides(world, List.of(new Flat(0, Material.BASALT, false)), "north 1000 a:a").trial(INFO).reason());
        assertEquals(ZoneGenerator.Problem.Reason.TOO_HIGH, sides(world, List.of(new Flat(256, Material.BASALT, false)), "north 1000 a:a").trial(INFO).reason());
        assertNull(sides(world, List.of(new Flat(120, Material.BASALT, true)), "north 1000 a:a").trial(INFO));
    }

    @Test void givenAWorldWhoseOwnGeneratorMakesNoGround_whenItGetsItsFirstZone_thenTheTrialRefusesItBeforeTheRestart() {
        ZoneSet set = new ZoneSet(List.of(Zone.area(1000, Zone.OPEN, -Zone.OPEN, Zone.OPEN, "vanilla"), Zone.area(-Zone.OPEN, -1000, -Zone.OPEN, Zone.OPEN, "b:b")), 96, ZoneSet.Style.ROCKS, 256);
        ZoneGenerator.Problem problem = ZoneGenerator.ownTrial(set, new ZoneGenerator.Source(new Flat(0, Material.STONE, false), BIOMES), MATERIALS, text -> data(Material.WATER)).trial(INFO);
        assertEquals(ZoneGenerator.WORLD, problem.zone(), "the world's own generator is the one that cannot join");
        assertEquals(ZoneGenerator.Problem.Reason.NO_GROUND, problem.reason(), "a void generator makes no ground");
        assertNull(ZoneGenerator.ownTrial(set, new ZoneGenerator.Source(new Flat(70, Material.STONE, false), BIOMES), MATERIALS, text -> data(Material.WATER)).trial(INFO), "land of its own is fine");
        assertThrows(IllegalArgumentException.class, () -> ZoneGenerator.ownTrial(set.withZones(List.of()), new ZoneGenerator.Source(null, null)), "nothing to try without zones");
    }

    /** The server's own region class, which some generator plugins cast to (TerraformGenerator casts to CraftLimitedRegion). */
    interface ServerRegion extends org.bukkit.generator.LimitedRegion {}

    @Test void givenAPopulatorThatCastsTheRegionToTheServersClass_whenItRunsAtAnEdge_thenItRunsOnTheRealRegionAndNothingFails() {
        ZoneGenerator zoned = zoned(new Flat(70, Material.STONE, false), new Flat(90, Material.BASALT, false));
        List<String> ran = new ArrayList<>();
        org.bukkit.generator.BlockPopulator casting = new org.bukkit.generator.BlockPopulator() {
            @Override public void populate(WorldInfo info, Random random, int x, int z, org.bukkit.generator.LimitedRegion region) {
                ServerRegion server = (ServerRegion) region; // throws ClassCastException on anything but the server's region
                ran.add(x + " " + z + " " + server.getCenterChunkX());
            }
        };
        ServerRegion real = (ServerRegion) Proxy.newProxyInstance(ZoneGeneratorTest.class.getClassLoader(), new Class<?>[] {ServerRegion.class}, (self, method, args) -> switch (method.getName()) {
            case "getCenterChunkX" -> 0;
            default -> throw new UnsupportedOperationException(method.getName());
        });
        ZonePlants plants = new ZonePlants(zoned, 0, casting);
        int edge = Integer.MIN_VALUE;
        for (int x = 40; x < 90 && edge == Integer.MIN_VALUE; x++) {
            ZoneGenerator.Plan here = zoned.plan(INFO, x, 0), left = zoned.plan(INFO, x - 1, 0);
            if (here.bottom() == 0 && !here.joined() && (left.bottom() != 0 || left.joined())) edge = x;
        }
        assertNotEquals(Integer.MIN_VALUE, edge, "the zone starts somewhere");
        int at = edge;
        assertDoesNotThrow(() -> plants.populate(INFO, new Random(1), at, 0, real), "a failing populator on the record must not stop the chunk system");
        assertEquals(List.of(at + " 0 0"), ran, "the populator ran once, on the server's region");
    }

    /** Land that takes long: only blocks that were asked for and worked out before are known. */
    private static final class Slow extends Flat {
        final List<int[]> ready = Collections.synchronizedList(new ArrayList<>()), asked = Collections.synchronizedList(new ArrayList<>());
        final java.util.concurrent.atomic.AtomicInteger unknown = new java.util.concurrent.atomic.AtomicInteger();
        Slow(int height, Material rock) { super(height, rock, false); }
        public boolean terrainReady(int x1, int z1, int x2, int z2) { return ready.stream().anyMatch(b -> b[0] <= x1 && b[1] <= z1 && b[2] >= x2 && b[3] >= z2); }
        public void prepareTerrain(int x1, int z1, int x2, int z2, int rank) { asked.add(new int[] {x1, z1, x2, z2}); }
        @Override public int getBaseHeight(WorldInfo info, Random random, int x, int z, HeightMap map) {
            if (!terrainReady(x, z, x, z)) unknown.incrementAndGet();
            return super.getBaseHeight(info, random, x, z, map);
        }
    }

    @Test void givenSlowLand_whenAnEdgeChunkIsMade_thenEverythingItAsksWasPreparedBefore() {
        Slow slow = new Slow(130, Material.BASALT);
        ZoneGenerator zoned = sides(new Flat(70, Material.STONE, false), List.of(slow), "east 1000 s:s");
        assertTrue(zoned.hasSlowTerrain());
        assertFalse(zoned.readyAround(INFO, 900, 0, 200));
        assertTrue(zoned.readyAround(INFO, 0, 0, 300), "far from the edge nothing has to be waited for");
        for (int x = 54; x < 72; x++) for (int z = 0; z < 6; z++) if (!zoned.ready(INFO, x, z)) zoned.prepare(INFO, x, z, 3);
        assertFalse(slow.asked.isEmpty());
        for (int[] box : List.copyOf(slow.asked)) slow.ready.add(box);
        slow.unknown.set(0);
        for (int x = 54; x < 72; x++) for (int z = 0; z < 6; z++) { assertTrue(zoned.ready(INFO, x, z)); chunk(zoned, x, z); }
        assertEquals(0, slow.unknown.get(), "heights asked outside of what was prepared");
        assertTrue(zoned.joined() > 10);
    }

    @Test void givenSlowLandThatIsGivenUp_whenAnEdgeChunkIsMade_thenItGetsTheQuickLandInsteadOfWaiting() {
        ZoneGenerator zoned = sides(new Flat(70, Material.STONE, false), List.of(new Slow(130, Material.BASALT)), "east 1000 s:s");
        zoned.onWait((x, z, millis) -> false);
        assertFlat(chunk(zoned, 1000 >> 4, 3), 70, Material.STONE);
        assertEquals(0, zoned.joined());
    }

    @Test void givenATreeAtTheEdge_whenFiltered_thenItIsKeptWholeOrLeftOutWhole() {
        Map<ZonePlants.Pos, BlockData> blocks = new HashMap<>();
        for (int x : new int[] {3, 20}) {
            for (int y = 70; y < 76; y++) blocks.put(new ZonePlants.Pos(x, y, 0), data(Material.OAK_LOG));
            for (int dx = -3; dx <= 3; dx++) for (int dz = -3; dz <= 3; dz++) blocks.put(new ZonePlants.Pos(x + dx, 76, dz), data(Material.OAK_LEAVES));
        }
        List<ZonePlants.Pos> kept = ZonePlants.whole(blocks, pos -> pos.x() < 5); // own ground ends at 5
        assertEquals(6 + 49, kept.size());
        assertTrue(kept.contains(new ZonePlants.Pos(6, 76, 0)), "its crown reaches over the edge");
        assertTrue(kept.stream().noneMatch(pos -> pos.x() > 10));
    }

    /** Rocks that rise out of the sea at an edge are bare: sand of the seabed is never their top. */
    @Test void givenAHighZoneByTheSea_thenRocksInTheWaterHaveNoSandOnTop() {
        Flat sea = new Flat(63, Material.WATER, false) {
            @Override public void generateNoise(WorldInfo info, Random random, int x, int z, ChunkData chunk) {
                chunk.setRegion(0, 0, 0, 16, 40, 16, Material.STONE);
                chunk.setRegion(0, 40, 0, 16, 45, 16, Material.SAND);
                chunk.setRegion(0, 45, 0, 16, 63, 16, Material.WATER);
            }
            @Override public int getBaseHeight(WorldInfo info, Random random, int x, int z, HeightMap map) { return map == HeightMap.OCEAN_FLOOR_WG ? 45 : 63; }
        };
        ZoneGenerator zoned = zoned(sea, new Flat(120, Material.STONE, false));
        ZoneSet set = new ZoneSet(List.of(Zone.area(1000, Zone.OPEN, -Zone.OPEN, Zone.OPEN, "a")), 96, ZoneSet.Style.ROCKS, 256);
        EdgeShape edge = new EdgeShape(0, set, INFO.getSeed(), 63, zoned.heights(INFO, -1), zoned.heights(INFO, 0));
        int rocks = 0;
        for (int x = 56; x < 69; x++) for (int z = 0; z < 120; z++) {
            ChunkBuffer chunk = chunk(zoned, x, z);
            EdgeShape.Pieces pieces = edge.new Pieces(x << 4, z << 4, (x << 4) + 15, (z << 4) + 15);
            for (int i = 0; i < 256; i++) {
                int bx = i & 15, bz = i >> 4, top = 255;
                EdgeShape.Column column = new EdgeShape.Column();
                if (!edge.column(pieces, (x << 4) + bx, (z << 4) + bz, 45, 63, 120, 120, 5, 256, column) || column.path || column.bed >= 61.5) continue;
                while (top > 0 && (chunk.block(bx, top, bz).getMaterial() == Material.AIR || chunk.block(bx, top, bz).getMaterial() == Material.WATER)) top--;
                if (top < 63) continue;
                rocks++;
                assertNotSame(Material.SAND, chunk.block(bx, top, bz).getMaterial(), x + " " + z + " column " + i + " at " + top);
            }
        }
        assertTrue(rocks > 0, "rocks in the sea: " + rocks); // the shore now slopes into the sea: only a few rocks stand in the water
    }

    /** Minecraft 26.4 has dug its canyons before the zones measure the ground. */
    /** A canyon (dug before the land is joined on 26.4) was filled to the top from the strip's border on: an upright wall. */
    @Test void givenACanyonThatRunsIntoTheEdge_whenJoined_thenRubbleSlopesUpInIt() {
        Heights low = new Heights() {
            @Override public int floor(int x, int z) { return 100; }
            @Override public int water(int x, int z) { return 100; }
        }, high = new Heights() {
            @Override public int floor(int x, int z) { return 112; }
            @Override public int water(int x, int z) { return 112; }
        };
        EdgeShape edge = new EdgeShape(0, new ZoneSet(List.of(Zone.area(0, Zone.OPEN, -Zone.OPEN, Zone.OPEN, "a")), 96, ZoneSet.Style.ROCKS, 0), 4242, 62, low, high);
        EdgePainter painter = new EdgePainter(edge, 7, MATERIALS, data(Material.WATER));
        ChunkBuffer below = new ChunkBuffer(0, 256, MATERIALS, (x, y, z) -> null), above = new ChunkBuffer(0, 256, MATERIALS, (x, y, z) -> null);
        below.setRegion(0, 0, 0, 16, 100, 16, Material.STONE);
        below.setRegion(0, 70, 4, 16, 100, 12, Material.AIR);
        above.setRegion(0, 0, 0, 16, 112, 16, Material.STONE);
        int[] lowFloor = new int[256], highFloor = new int[256];
        java.util.Arrays.fill(lowFloor, 100);
        java.util.Arrays.fill(highFloor, 112);
        int borders = 0;
        for (int cz = 0; cz < 12; cz++) {
            int before = 70;
            for (int cx = -9; cx < 0; cx++) {
                if (edge.touches(cx, cz) == 2) break;
                ChunkBuffer out = new ChunkBuffer(0, 256, MATERIALS, (x, y, z) -> null);
                if (edge.touches(cx, cz) == 0) continue;
                painter.join(cx, cz, below, new EdgePainter.Ground(lowFloor, lowFloor), above, new EdgePainter.Ground(highFloor, highFloor), out);
                for (int x = 0; x < 16; x++) {
                    double inside = edge.s((cx << 4) + x, (cz << 4) + 8) + edge.half;
                    int top = out.floor(x, 8);
                    if (inside < 14) assertTrue(Math.abs(top - before) <= 7, "step from " + before + " to " + top + ", " + inside + " blocks inside");
                    if (inside > 0 && inside < 1.5) borders++;
                    if (inside > 0) for (int y = 1; y < top; y++) assertNotSame(Material.AIR, out.block(x, y, 8).getMaterial(), "hollow rubble");
                    before = top;
                }
            }
        }
        assertTrue(borders > 8, "borders seen: " + borders);
    }

    @Test void aCanyonIsNotTakenForTheGround() {
        int[] floor = new int[256], water = new int[256], asked = {0};
        for (int i = 0; i < 256; i++) floor[i] = water[i] = (i & 15) >= 6 && (i & 15) <= 8 ? 20 : 70 + (i >> 4);
        var land = ZoneGenerator.uncarved(new EdgePainter.Ground(floor, water), (x, z, ground) -> { asked[0]++; return 70 + z; });
        for (int i = 0; i < 256; i++) assertEquals(70 + (i >> 4), land.floor()[i], "column " + i);
        assertEquals(20, floor[7], "the measured ground itself stays untouched");
        assertEquals(16 + 2 * 3 * 16, asked[0], "only the dug columns are asked one by one");
    }
}
