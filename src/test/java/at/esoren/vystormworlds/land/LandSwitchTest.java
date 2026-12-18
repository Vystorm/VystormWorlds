package at.esoren.vystormworlds.land;

import static org.junit.jupiter.api.Assertions.*;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.zip.GZIPOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LandSwitchTest {
    @TempDir Path dir;

    // ------------------------------------------------------------------ world_gen_settings.dat

    /** the file as Minecraft 26.x writes it, with a few tags around the terrain */
    private static byte[] settingsFile(String settings) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DataOutputStream o = new DataOutputStream(new GZIPOutputStream(bytes))) {
            o.writeByte(10); o.writeUTF("");
            o.writeByte(10); o.writeUTF("data");
            o.writeByte(4); o.writeUTF("seed"); o.writeLong(-4172144997902289642L);
            o.writeByte(1); o.writeUTF("generate_structures"); o.writeByte(1);
            o.writeByte(10); o.writeUTF("dimensions");
            for (String dim : List.of("minecraft:overworld", "minecraft:the_nether")) {
                o.writeByte(10); o.writeUTF(dim);
                o.writeByte(8); o.writeUTF("type"); o.writeUTF(dim);
                o.writeByte(10); o.writeUTF("generator");
                o.writeByte(8); o.writeUTF("type"); o.writeUTF("minecraft:noise");
                o.writeByte(8); o.writeUTF("settings"); o.writeUTF(dim.endsWith("overworld") ? settings : "minecraft:nether");
                o.writeByte(10); o.writeUTF("biome_source");
                o.writeByte(8); o.writeUTF("preset"); o.writeUTF(dim);
                o.writeByte(8); o.writeUTF("type"); o.writeUTF("minecraft:multi_noise");
                o.writeByte(0);
                o.writeByte(0);
                o.writeByte(9); o.writeUTF("list"); o.writeByte(3); o.writeInt(2); o.writeInt(7); o.writeInt(-1);
                o.writeByte(12); o.writeUTF("longs"); o.writeInt(1); o.writeLong(42);
                o.writeByte(0);
            }
            o.writeByte(0);
            o.writeByte(0);
            o.writeByte(3); o.writeUTF("DataVersion"); o.writeInt(4790);
            o.writeByte(0);
        }
        return bytes.toByteArray();
    }

    private static byte[] unzip(Path p) throws Exception {
        try (var in = new java.util.zip.GZIPInputStream(Files.newInputStream(p))) { return in.readAllBytes(); }
    }

    @Test void givenANormalWorld_whenSwitchedToLargeBiomes_thenOnlyTheOverworldSettingChanges() throws Exception {
        Path file = dir.resolve("data/minecraft/world_gen_settings.dat");
        Files.createDirectories(file.getParent());
        Files.write(file, settingsFile(GenSettings.NORMAL));
        byte[] expected = unzip(writeTemp(settingsFile(GenSettings.LARGE)));

        assertEquals(file, GenSettings.file(dir));
        assertEquals(GenSettings.NORMAL, GenSettings.read(file));
        assertTrue(GenSettings.write(file, GenSettings.LARGE));

        assertEquals(GenSettings.LARGE, GenSettings.read(file));
        assertArrayEquals(expected, unzip(file), "every other tag stays byte for byte, the nether keeps its settings");
        assertTrue(Files.isRegularFile(file.resolveSibling("world_gen_settings.dat.vystormworlds-backup")));
        assertFalse(GenSettings.write(file, GenSettings.LARGE), "a second time changes nothing");
    }

    private Path writeTemp(byte[] data) throws Exception { Path p = Files.createTempFile(dir, "x", ".dat"); Files.write(p, data); return p; }

    @Test void givenAFolderWithoutSettings_whenLookedUp_thenThereIsNone() {
        assertNull(GenSettings.file(dir));
    }

    // ------------------------------------------------------------------ plan

    @Test void givenAPlan_whenWrittenAndRead_thenItIsTheSame() throws Exception {
        SwitchPlan p = new SwitchPlan("World", dir);
        p.stage = SwitchPlan.Stage.PREGEN;
        p.vanilla = SwitchPlan.Vanilla.LARGE;
        p.generator = "";
        p.before = "VystormStrata:alps:1:adopt";
        p.band = 999;
        p.from = 3000;
        p.progress = 12;
        File f = SwitchPlan.file(dir.toFile(), "World");
        p.write(f);

        SwitchPlan r = SwitchPlan.read(f);
        assertEquals("World", r.world);
        assertEquals(SwitchPlan.Stage.PREGEN, r.stage);
        assertEquals(SwitchPlan.Vanilla.LARGE, r.vanilla);
        assertEquals("", r.generator, "an empty generator means vanilla, not unchanged");
        assertEquals(SwitchPlan.MAX_BAND, r.band);
        assertEquals(3000, r.from);
        assertEquals(12, r.progress);
        assertEquals(dir, r.folder);
    }

    @Test void givenAPlanWithoutGenerator_whenRead_thenTheGeneratorStays() throws Exception {
        SwitchPlan p = new SwitchPlan("w", dir);
        File f = SwitchPlan.file(dir.toFile(), "w");
        p.write(f);
        assertNull(SwitchPlan.read(f).generator);
    }

    @Test void givenARestartPlan_whenTheServerStarts_thenOldLandIsReadAndTheTerrainChanges() throws Exception {
        Path world = dir.resolve("world");
        Path file = world.resolve("data/minecraft/world_gen_settings.dat");
        Files.createDirectories(file.getParent());
        Files.write(file, settingsFile(GenSettings.NORMAL));
        File data = dir.resolve("plugin").toFile();
        SwitchPlan p = new SwitchPlan("world", world);
        p.vanilla = SwitchPlan.Vanilla.LARGE;
        p.write(SwitchPlan.file(new File(data, "switch"), "world"));

        LandSwitch.atStart(data, java.util.logging.Logger.getAnonymousLogger());

        SwitchPlan after = SwitchPlan.read(SwitchPlan.file(new File(data, "switch"), "world"));
        assertEquals(SwitchPlan.Stage.JOIN, after.stage);
        assertEquals(GenSettings.LARGE, GenSettings.read(file));
        assertTrue(new File(new File(data, "switch/world"), LandJoin.LAND_FILE).isFile());
        LandSwitch.atStart(data, java.util.logging.Logger.getAnonymousLogger());
        assertEquals(SwitchPlan.Stage.JOIN, SwitchPlan.read(SwitchPlan.file(new File(data, "switch"), "world")).stage, "applied once");
    }

    @Test void givenTheMainWorldWhoseSettingWasWrittenBack_whenTheServerStarts_thenTheChangeWaitsForTheNextStart() throws Exception {
        Path world = dir.resolve("main");
        Path file = world.resolve("data/minecraft/world_gen_settings.dat");
        Files.createDirectories(file.getParent());
        Files.write(file, settingsFile(GenSettings.NORMAL));
        File data = dir.resolve("plugin2").toFile();
        SwitchPlan p = new SwitchPlan("world", world);
        p.main = true;
        p.vanilla = SwitchPlan.Vanilla.LARGE;
        p.write(SwitchPlan.file(new File(data, "switch"), "world"));

        LandSwitch.atStart(data, java.util.logging.Logger.getAnonymousLogger());

        assertEquals(SwitchPlan.Stage.RESTART, SwitchPlan.read(SwitchPlan.file(new File(data, "switch"), "world")).stage);
        assertEquals(GenSettings.NORMAL, GenSettings.read(file), "the main world's file is not written before the server reads it");
        assertFalse(new File(new File(data, "switch/world"), LandJoin.LAND_FILE).isFile(), "the old land is read only when the new setting is in use");

        GenSettings.write(file, GenSettings.LARGE);
        LandSwitch.atStart(data, java.util.logging.Logger.getAnonymousLogger());
        assertEquals(SwitchPlan.Stage.JOIN, SwitchPlan.read(SwitchPlan.file(new File(data, "switch"), "world")).stage);
    }

    /** a world with one loaded chunk (0 0) and one generated chunk on disk that is not loaded (5 5); records disk lookups */
    private static org.bukkit.World world(List<String> asked) {
        return (org.bukkit.World) java.lang.reflect.Proxy.newProxyInstance(LandSwitchTest.class.getClassLoader(), new Class<?>[] {org.bukkit.World.class}, (self, method, args) -> switch (method.getName()) {
            case "isChunkLoaded" -> args.length == 2 && (int) args[0] == 0 && (int) args[1] == 0;
            case "isChunkGenerated" -> { asked.add(args[0] + " " + args[1]); yield (int) args[0] == 0 && (int) args[1] == 0 || (int) args[0] == 5 && (int) args[1] == 5; }
            case "hashCode" -> 1;
            case "equals" -> self == args[0];
            default -> throw new UnsupportedOperationException(method.getName());
        });
    }

    @Test void givenAJobOverChunksThatAreNotLoaded_whenItLooksForExistingOnes_thenTheMainThreadNeverReadsTheDisk() {
        List<String> asked = new java.util.ArrayList<>();
        org.bukkit.World world = world(asked);
        assertTrue(LandSwitch.existing(world, 0, 0), "a loaded chunk that exists is skipped");
        assertFalse(LandSwitch.existing(world, 5, 5), "a chunk on disk that is not loaded goes to the async loader");
        assertFalse(LandSwitch.existing(world, 9, 9), "a new chunk goes to the async loader");
        assertEquals(List.of("0 0"), asked, "only loaded chunks may be asked whether they exist (the disk read stopped the server for 20 s)");
    }

    @Test void givenFromDistance_whenAskedForTheRings_thenOnlyChunksInsideCount() {
        SwitchPlan p = new SwitchPlan("w", dir);
        p.from = 100;
        assertEquals(7, p.rings());
        assertTrue(p.inside(0, 0));
        assertTrue(p.inside(5, 0));
        assertFalse(p.inside(6, 6));
        p.from = 0;
        assertEquals(0, p.rings());
    }

    // ------------------------------------------------------------------ the join

    private static OldLand land() {
        OldLand.Builder b = new OldLand.Builder();
        short[] g = new short[256], w = new short[256];
        Arrays.fill(g, (short) 70);
        Arrays.fill(w, (short) 70);
        for (int x = -4; x < 0; x++) for (int z = -4; z < 4; z++) b.chunk(new RegionScan.Chunk(x, z, true, g, w));
        return b.build();
    }

    @Test void givenOldLandAt70_whenNewLandIs110_thenTheBandRunsFromOldToNew() {
        OldLand old = land();
        JoinShape shape = new JoinShape(old, 1, 64, -64, 320, 63);
        int[] heights = new int[6];
        int[] xs = {0, 8, 24, 40, 60, 120};
        for (int i = 0; i < xs.length; i++) {
            var f = OldLand.field(old.edgesNear(xs[i], 0, xs[i], 0, shape.reach() + 2), xs[i] + 0.5, 0.5);
            heights[i] = shape.target(f, xs[i], 0, 110, 110).ground();
        }
        assertTrue(heights[0] <= 74, "right at the old land the height is the old one: " + Arrays.toString(heights));
        for (int i = 1; i < heights.length; i++) assertTrue(heights[i] >= heights[i - 1] - 1, "it rises: " + Arrays.toString(heights));
        assertEquals(110, heights[5], "past the band the new land is untouched");
        assertTrue(shape.far(10, 0));
        assertFalse(shape.far(1, 0));
    }

    /** 1.27.0: after extend-up the new land may rise far above the old top; the band uses world heights, no old limit */
    @Test void givenATallerWorld_whenNewLandIs480_thenTheBandRampsFromTheOldSurfaceAboveTheOldTop() {
        OldLand old = land();
        JoinShape shape = new JoinShape(old, 1, 128, -256, 512, 63);
        StringBuilder ramp = new StringBuilder();
        int last = Integer.MIN_VALUE, biggestStep = 0;
        for (int x = 0; x <= 192; x += 16) {
            var f = OldLand.field(old.edgesNear(x, 0, x, 0, shape.reach() + 2), x + 0.5, 0.5);
            int h = shape.target(f, x, 0, 480, 480).ground();
            ramp.append(x).append(':').append(h).append(' ');
            if (last != Integer.MIN_VALUE) { assertTrue(h >= last - 1, "it rises: " + ramp); biggestStep = Math.max(biggestStep, h - last); }
            last = h;
        }
        var near = OldLand.field(old.edgesNear(0, 0, 0, 0, shape.reach() + 2), 0.5, 0.5);
        assertTrue(shape.target(near, 0, 0, 480, 480).ground() <= 80, "at the old land the old height: " + ramp);
        System.out.println("tall band ramp (x:ground) " + ramp);
        assertEquals(480, last, "past the band the new land keeps its full height: " + ramp);
        assertTrue(biggestStep < 480 - 70, "no cliff from old to new in one step: " + ramp);
        // a column of the taller world (rows -256..511) moved down by the join keeps its rows up to the new top
        short[] rows = new short[512 + 256];
        for (int y = -256; y < 480; y++) rows[y + 256] = 1;
        short[] out = shape.column(rows, 480, new JoinShape.Target(300, 300, 0.5, false), 0, new JoinShape.Blocks() {
            public JoinShape.Kind kind(short id) { return id == 1 ? JoinShape.Kind.ROCK : JoinShape.Kind.AIR; }
            public boolean wetFloor(short id) { return false; }
            public short air() { return 0; } public short water() { return 2; } public short grass() { return 1; }
            public short dirt() { return 1; } public short stone() { return 1; } public short andesite() { return 1; }
        });
        assertEquals(512 + 256, out.length);
        assertEquals(1, out[299 + 256], "ground up to y 299");
        assertEquals(0, out[300 + 256], "air from y 300");
    }

    @Test void givenAColumn_whenMovedDown_thenTheSurfaceAndItsTreeMoveTogether() {
        JoinShape shape = new JoinShape(OldLand.empty(), 1, 64, 0, 40, 10);
        Ids ids = new Ids();
        short[] col = new short[40];
        for (int y = 0; y < 30; y++) col[y] = y < 27 ? Ids.STONE : Ids.DIRT;
        col[29] = Ids.GRASS;
        col[30] = Ids.LOG; col[31] = Ids.LOG;
        JoinShape.Target t = new JoinShape.Target(20, 20, 0.5, false);

        short[] out = shape.column(col, 30, t, 0, ids);

        assertEquals(Ids.GRASS, out[19], "grass is the new top");
        assertEquals(Ids.LOG, out[20]);
        assertEquals(Ids.LOG, out[21]);
        assertEquals(Ids.AIR, out[25], "nothing is left floating above");
        assertEquals(Ids.STONE, out[2], "deep rock stays");
    }

    @Test void givenADriedSeaFloor_whenJoinedAboveTheSea_thenTheWaterIsGoneAndClayGrowsOver() {
        JoinShape shape = new JoinShape(OldLand.empty(), 1, 64, 0, 40, 10);
        Ids ids = new Ids();
        short[] col = new short[40];
        for (int y = 0; y < 8; y++) col[y] = Ids.STONE;
        col[8] = Ids.CLAY; col[9] = Ids.CLAY;
        for (int y = 10; y < 15; y++) col[y] = Ids.WATER;
        JoinShape.Target t = new JoinShape.Target(18, 18, 0.3, false);

        short[] out = shape.column(col, 10, t, 0, ids);

        for (int y = 18; y < 40; y++) assertNotEquals(Ids.WATER, out[y], "no water above the joined ground at " + y);
        assertEquals(Ids.GRASS, out[17]);
    }

    @Test void givenASteepJoin_whenShaped_thenTheSlopeShowsRock() {
        JoinShape shape = new JoinShape(OldLand.empty(), 1, 64, 0, 40, 10);
        Ids ids = new Ids();
        short[] col = new short[40];
        for (int y = 0; y < 30; y++) col[y] = y < 26 ? Ids.STONE : Ids.DIRT;
        short[] out = shape.column(col, 30, new JoinShape.Target(25, 25, 0.5, false), 7, ids);
        assertEquals(Ids.STONE, out[24]);
    }

    @Test void givenBlocks_whenSortedForTheJoin_thenOnlyNaturalRockIsGround() {
        for (String rock : List.of("STONE", "DEEPSLATE", "IRON_ORE", "DEEPSLATE_DIAMOND_ORE", "RED_TERRACOTTA", "TERRACOTTA", "RAW_IRON_BLOCK", "SANDSTONE"))
            assertTrue(LandJoin.Palette.natural(rock), rock);
        for (String built : List.of("OAK_PLANKS", "COBBLESTONE", "CHEST", "FURNACE", "STONE_BRICKS", "POLISHED_ANDESITE", "WHITE_GLAZED_TERRACOTTA", "GLASS"))
            assertFalse(LandJoin.Palette.natural(built), built + " is built, it moves with the ground");
    }

    /** a tiny block table for the column tests */
    static final class Ids implements JoinShape.Blocks {
        static final short AIR = 0, WATER = 1, GRASS = 2, DIRT = 3, STONE = 4, ANDESITE = 5, CLAY = 6, LOG = 7;

        @Override public JoinShape.Kind kind(short id) {
            return switch (id) {
                case AIR -> JoinShape.Kind.AIR;
                case WATER -> JoinShape.Kind.WATER;
                case GRASS, DIRT, CLAY -> JoinShape.Kind.SOIL;
                case STONE, ANDESITE -> JoinShape.Kind.ROCK;
                default -> JoinShape.Kind.THING;
            };
        }
        @Override public boolean wetFloor(short id) { return id == CLAY; }
        @Override public short air() { return AIR; }
        @Override public short water() { return WATER; }
        @Override public short grass() { return GRASS; }
        @Override public short dirt() { return DIRT; }
        @Override public short stone() { return STONE; }
        @Override public short andesite() { return ANDESITE; }
    }
}
