package at.esoren.vystormworlds.land;

import static org.junit.jupiter.api.Assertions.*;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.File;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The deeper overworld (1.25.0 extend down): data pack files, the column join, the lava rule, our own underground, the plan. */
class DeepTest {
    @TempDir Path dir;

    // ------------------------------------------------------------------ data pack

    @Test void givenTheVanillaType_whenMadeDeeper_thenTheBottomMovesAndTheTopStays() {
        String vanilla = "{\"min_y\": -64, \"height\": 384, \"logical_height\": 384, \"has_skylight\": true}";
        JsonObject out = JsonParser.parseString(DeepPack.dimensionType(vanilla, -256)).getAsJsonObject();
        assertEquals(-256, out.get("min_y").getAsInt());
        assertEquals(576, out.get("height").getAsInt());
        assertEquals(576, out.get("logical_height").getAsInt());
        assertTrue(out.get("has_skylight").getAsBoolean(), "everything else stays");
        assertArrayEquals(new int[] {-64, 384}, DeepPack.range(vanilla));
    }

    /** a 26.4 style router: the slide inside a referenced function, a depth gradient, noodle and iron vein y ranges */
    private static final String SETTINGS = """
            {"noise": {"min_y": -64, "height": 384}, "sea_level": 63, "material_rule": "minecraft:overworld",
             "aquifers": {"lava": {"type": "minecraft:noise", "noise": "minecraft:aquifer_lava"}, "surface_level": "minecraft:overworld/prelim"},
             "debug_functions": [{"function": "minecraft:overworld/final_density"}],
             "noise_router": {"final_density": "minecraft:overworld/final_density", "depth": "minecraft:overworld/depth",
               "vein_toggle": "minecraft:overworld/vein", "temperature": "minecraft:overworld/temperature"}}""";
    private static final Map<String, String> FUNCTIONS = Map.of(
            "overworld/final_density", """
                {"type": "minecraft:add", "left": {"type": "minecraft:lerp",
                  "alpha": {"type": "minecraft:gradient", "axis": "y", "from_coordinate": -64, "from_value": 0.0, "to_coordinate": -40, "to_value": 1.0},
                  "first": 0.1171875, "second": "minecraft:overworld/caves/noodle"}, "right": "minecraft:overworld/depth"}""",
            "overworld/caves/noodle", """
                {"type": "minecraft:range_choice", "input": "minecraft:y", "min_inclusive": -60.0, "max_exclusive": 321.0, "when_in_range": 1.0, "when_out_of_range": 64.0}""",
            "overworld/depth", """
                {"type": "minecraft:add", "argument1": "minecraft:overworld/offset",
                 "argument2": {"type": "minecraft:gradient", "axis": "y", "from_coordinate": -64, "from_value": 1.5, "to_coordinate": 320, "to_value": -1.5}}""",
            "overworld/vein", """
                {"type": "minecraft:range_choice", "input": "minecraft:y", "min_inclusive": -60.0, "max_exclusive": -7.0, "when_in_range": 1.0, "when_out_of_range": 0.0}""",
            "overworld/prelim", """
                {"type": "minecraft:y_clamped_gradient", "from_y": -64, "to_y": -40, "from_value": 0.0, "to_value": 1.0}""");

    @Test void givenVanillaTerrainSettings_whenMovedDown_thenTheSlideAndNoodlesMoveAndTheRestStaysAReference() {
        JsonObject out = JsonParser.parseString(DeepPack.noiseSettings(SETTINGS, FUNCTIONS::get, -64, -256)).getAsJsonObject();
        assertEquals(-256, out.getAsJsonObject("noise").get("min_y").getAsInt());
        assertEquals(576, out.getAsJsonObject("noise").get("height").getAsInt(), "the top stays at 320");
        JsonObject router = out.getAsJsonObject("noise_router");
        JsonObject finalDensity = router.getAsJsonObject("final_density");
        JsonObject slide = finalDensity.getAsJsonObject("left").getAsJsonObject("alpha");
        assertEquals(-256, slide.get("from_coordinate").getAsInt());
        assertEquals(-232, slide.get("to_coordinate").getAsInt(), "the slide keeps its 24 blocks");
        JsonObject noodle = finalDensity.getAsJsonObject("left").getAsJsonObject("second");
        assertEquals(-252, noodle.get("min_inclusive").getAsInt(), "noodle caves reach the new bottom");
        assertEquals("minecraft:overworld/depth", finalDensity.get("right").getAsString(), "the depth gradient (-64..320) is terrain height: kept as it is");
        assertEquals("minecraft:overworld/depth", router.get("depth").getAsString());
        assertEquals("minecraft:overworld/vein", router.get("vein_toggle").getAsString(), "iron veins keep their y range");
        assertEquals("minecraft:overworld/temperature", router.get("temperature").getAsString(), "unknown references stay");
        assertEquals(-256, out.getAsJsonObject("aquifers").getAsJsonObject("surface_level").get("from_y").getAsInt(), "older y_clamped_gradient moves too");
        assertEquals("minecraft:aquifer_lava", out.getAsJsonObject("aquifers").getAsJsonObject("lava").get("noise").getAsString(), "noise names are never resolved");
        assertFalse(out.has("debug_functions"));
        assertEquals("minecraft:overworld", out.get("material_rule").getAsString(), "the surface rules work above the bottom (bedrock follows it)");
    }

    @Test void givenSettingsOfAnotherHeight_whenMoved_thenRefused() {
        assertThrows(IllegalArgumentException.class, () -> DeepPack.noiseSettings(SETTINGS, FUNCTIONS::get, 0, -256));
    }

    @Test void givenTheVanillaFunctionsUnchanged_whenMoved_thenTheirSourcesAreNotTouched() {
        String before = FUNCTIONS.get("overworld/final_density");
        DeepPack.noiseSettings(SETTINGS, FUNCTIONS::get, -64, -512);
        assertEquals(before, FUNCTIONS.get("overworld/final_density"));
    }

    // ------------------------------------------------------------------ column join

    /** 0 air, 1 lava, 2 water, 3 bedrock, 4 deepslate, 5 stone, 6 ore */
    static final DeepColumn.Rock IDS = new DeepColumn.Rock() {
        public DeepColumn.Kind kind(short id) {
            return switch (id) { case 0 -> DeepColumn.Kind.AIR; case 1 -> DeepColumn.Kind.LAVA; case 2 -> DeepColumn.Kind.WATER; case 3 -> DeepColumn.Kind.BEDROCK; default -> DeepColumn.Kind.SOLID; };
        }
        public short air() { return 0; }
        public short deepslate() { return 4; }
        public short bedrock() { return 3; }
        public short lava() { return 1; }
        public short tuff() { return 7; }
        public short ore(int which) { return (short) (10 + which); }
    };

    private static short[] rows(int n, int fill) { short[] a = new short[n]; Arrays.fill(a, (short) fill); return a; }

    @Test void givenAnOldBedrockFloor_whenJoined_thenTheBedrockIsGoneAndTheOldRockStays() {
        int newMin = -128, oldMin = -64, n = oldMin - newMin + DeepColumn.OLD_ROWS;
        short[] fresh = rows(n, 4);
        fresh[n - 5] = 0; // the new underground is open at the old bottom row: that must not open into the old land
        short[] old = {3, 3, 4, 3, 5};
        short[] out = DeepColumn.join(fresh, old, newMin, oldMin, IDS);
        assertEquals(4, out[n - 5], "old bedrock over a new cave becomes deepslate");
        assertEquals(4, out[n - 4], "old bedrock becomes the new rock");
        assertEquals(4, out[n - 3], "old deepslate stays");
        assertEquals(4, out[n - 2]);
        assertEquals(5, out[n - 1], "old stone stays");
        for (int i = 0; i < n; i++) assertNotEquals(3, out[i], "no bedrock left, row " + i);
    }

    @Test void givenLavaFloodedDeepCaves_whenJoined_thenOnlyTheLowestRowsKeepLava() {
        int newMin = -256, oldMin = -64, n = oldMin - newMin + DeepColumn.OLD_ROWS;
        short[] fresh = rows(n, 1);
        fresh[0] = 3;
        short[] out = DeepColumn.join(fresh, rows(5, 4), newMin, oldMin, IDS);
        for (int i = 1; i < DeepPlan.LAVA_ROWS; i++) assertEquals(1, out[i], "lava near the bottom, row " + i);
        for (int i = DeepPlan.LAVA_ROWS; i < oldMin - newMin; i++) assertEquals(0, out[i], "open cave, row " + i);
    }

    @Test void givenOldLavaAtTheOldBottomOverANewCave_whenJoined_thenItGetsAFloor() {
        int newMin = -128, oldMin = -64, n = oldMin - newMin + DeepColumn.OLD_ROWS;
        short[] out = DeepColumn.join(rows(n, 0), new short[] {1, 1, 4, 4, 4}, newMin, oldMin, IDS);
        assertEquals(4, out[oldMin - newMin - 1], "deepslate under the old lava");
        assertEquals(1, out[oldMin - newMin], "the old lava stays");
        assertEquals(0, out[oldMin - newMin - 2], "the cave below stays open");
    }

    @Test void givenAVoidColumn_whenChecked_thenItIsNotGrounded() {
        assertFalse(DeepColumn.grounded(rows(5, 0), IDS));
        assertTrue(DeepColumn.grounded(new short[] {0, 0, 0, 0, 2}, IDS));
    }

    @Test void givenANewChunkColumn_whenDrained_thenLavaAboveTheBottomRowsGoesAndTheFloorIsSet() {
        int newMin = -256, oldMin = -64;
        short[] col = rows(oldMin - newMin + 1, 1); // rows newMin .. oldMin, lava everywhere like vanilla below y -54
        col[oldMin - newMin - 1] = 0;
        int changed = DeepColumn.drain(col, newMin, newMin, oldMin, IDS);
        assertEquals(1, col[0]);
        assertEquals(0, col[50]);
        assertEquals(1, col[oldMin - newMin], "lava at the old bottom height is vanilla's own and stays");
        assertEquals(4, col[oldMin - newMin - 1], "a floor below it");
        assertTrue(changed > 100);
    }

    // ------------------------------------------------------------------ own underground

    @Test void givenTheSameSeed_whenOwnUndergroundIsMade_thenItIsTheSameAndLooksLikeTheDeep() {
        int newMin = -256, oldMin = -64, n = oldMin - newMin + DeepColumn.OLD_ROWS;
        short[][] a = DeepColumn.own(42L, 3, -7, newMin, oldMin, IDS), b = DeepColumn.own(42L, 3, -7, newMin, oldMin, IDS);
        for (int i = 0; i < 256; i++) assertArrayEquals(a[i], b[i]);
        int air = 0, ore = 0, lavaHigh = 0, total = 0;
        for (int c = 0; c < 4; c++) {
            short[][] chunk = DeepColumn.own(42L, c * 7, c * 3, newMin, oldMin, IDS);
            for (short[] col : chunk) {
                assertEquals(3, col[0], "bedrock at the new bottom");
                for (int r = 5; r < n; r++) {
                    total++;
                    if (col[r] == 0) air++;
                    if (col[r] >= 10) ore++;
                    if (col[r] == 1 && r >= DeepPlan.LAVA_ROWS) lavaHigh++;
                    if (r >= oldMin - newMin - DeepColumn.CAVE_GAP) assertTrue(col[r] != 0 && col[r] != 1, "no cave right below the old bottom");
                    assertNotEquals(3, col[r], "no bedrock above the floor");
                }
            }
        }
        assertEquals(0, lavaHigh, "lava only near the bottom");
        double share = air / (double) total;
        assertTrue(share > 0.01 && share < 0.25, "caves " + share);
        assertTrue(ore > 100, "ores " + ore);
    }

    // ------------------------------------------------------------------ plan

    @Test void givenRequestedBottoms_whenValidated_thenOnlyLowerMultiplesOf16InRange() {
        assertNull(DeepPlan.validate(-64, 320, -256));
        assertEquals("deep-multiple", DeepPlan.validate(-64, 320, -250));
        assertEquals("deep-not-lower", DeepPlan.validate(-64, 320, -64));
        assertEquals("deep-not-lower", DeepPlan.validate(-64, 320, 0));
        assertEquals("deep-range", DeepPlan.validate(-64, 320, -2048));
        assertEquals("deep-range", DeepPlan.validate(-64, 2048, -2032));
    }

    @Test void givenAPlan_whenWrittenAndRead_thenEverythingIsKept() throws Exception {
        DeepPlan p = new DeepPlan();
        p.oldMin = -64; p.newMin = -256; p.top = 320; p.by = "admin"; p.created = "now";
        DeepPlan.Entry a = new DeepPlan.Entry("world", dir.resolve("w"));
        a.stage = DeepPlan.Stage.FILL; a.way = DeepPlan.Way.GENERATOR; a.settings = "minecraft:large_biomes"; a.seed = -5L; a.progress = 7; a.total = 9; a.filled = 6;
        DeepPlan.Entry b = new DeepPlan.Entry("Other.World", dir.resolve("o"));
        b.stage = DeepPlan.Stage.DONE; b.way = DeepPlan.Way.OWN; b.structures = false;
        p.add(a); p.add(b);
        File f = DeepPlan.file(dir.toFile());
        p.write(f);
        DeepPlan r = DeepPlan.read(f);
        assertEquals(-256, r.newMin);
        assertEquals(DeepPlan.Stage.FILL, r.stage(), "the furthest open stage");
        DeepPlan.Entry ra = r.entry("WORLD");
        assertEquals("minecraft:large_biomes", ra.settings);
        assertEquals(-5L, ra.seed);
        assertEquals(7, ra.progress);
        assertEquals(DeepPlan.Way.OWN, r.entry("other.world").way);
        assertFalse(r.entry("other.world").structures);
        assertEquals(dir.resolve("o"), r.entry("other.world").folder);
    }

    // ------------------------------------------------------------------ extend up (1.27.0)

    @Test void givenTheVanillaType_whenMadeTaller_thenTheTopMovesAndTheBottomStays() {
        String vanilla = "{\"min_y\": -64, \"height\": 384, \"logical_height\": 384, \"has_skylight\": true}";
        JsonObject up = JsonParser.parseString(DeepPack.dimensionType(vanilla, -64, 512)).getAsJsonObject();
        assertEquals(-64, up.get("min_y").getAsInt());
        assertEquals(576, up.get("height").getAsInt());
        assertEquals(576, up.get("logical_height").getAsInt());
        JsonObject both = JsonParser.parseString(DeepPack.dimensionType(vanilla, -256, 512)).getAsJsonObject();
        assertEquals(-256, both.get("min_y").getAsInt());
        assertEquals(768, both.get("height").getAsInt(), "-256..512 in one change");
        assertTrue(both.get("has_skylight").getAsBoolean(), "everything else stays");
        String lowLogical = "{\"min_y\": 0, \"height\": 256, \"logical_height\": 128}";
        assertEquals(128, JsonParser.parseString(DeepPack.dimensionType(lowLogical, 0, 512)).getAsJsonObject().get("logical_height").getAsInt(),
                "a logical height below the top (nether style) is kept");
    }

    @Test void givenRequestedTops_whenValidated_thenOnlyHigherMultiplesOf16InRange() {
        assertNull(DeepPlan.validateTop(-64, 320, 512));
        assertNull(DeepPlan.validateTop(-256, 320, 512));
        assertNull(DeepPlan.validateTop(-64, 320, 2032));
        assertEquals("deep-multiple-top", DeepPlan.validateTop(-64, 320, 500));
        assertEquals("deep-not-higher", DeepPlan.validateTop(-64, 320, 320));
        assertEquals("deep-not-higher", DeepPlan.validateTop(-64, 320, 256));
        assertEquals("deep-range-top", DeepPlan.validateTop(-64, 320, 2048));
        assertEquals("deep-range-top", DeepPlan.validateTop(-2032, 320, 2048));
        assertEquals("deep-range", DeepPlan.validate(-64, 2032, -2048), "the bottom is checked against the new top");
    }

    @Test void givenAPlanWithANewTop_whenWrittenAndRead_thenItIsKeptAndOldPlansKeepTheirTop() throws Exception {
        DeepPlan p = new DeepPlan();
        p.oldMin = -64; p.newMin = -256; p.top = 320; p.newTop = 512;
        assertTrue(p.down());
        assertTrue(p.up());
        File f = DeepPlan.file(dir.toFile());
        p.write(f);
        DeepPlan r = DeepPlan.read(f);
        assertEquals(512, r.newTop);
        assertEquals(320, r.top);
        java.nio.file.Files.writeString(f.toPath(), "old-min-y: -64\nnew-min-y: -128\ntop: 320\n");
        DeepPlan old = DeepPlan.read(f);
        assertEquals(320, old.newTop, "plans of 1.25/1.26 kept the top");
        assertFalse(old.up());
        assertTrue(old.down());
    }

    @Test void givenAnOldChunkAndAHigherTop_whenPrepared_thenTheSkyGetsTheBiomeOfTheOldTop() {
        // (Biome needs a running server on 26.x; the cells are worked out by a generic helper, tested with text)
        java.util.List<Integer> at = new java.util.ArrayList<>();
        java.util.List<String> out = new java.util.ArrayList<>();
        DeepLand.sky(-64, 320, 512, (lx, lz) -> "top-" + lx + "-" + lz, at, out);
        assertEquals(16 * (512 - 320) / 4, at.size(), "every 4x4x4 biome cell from y 320 to 511");
        assertTrue(out.contains("top-12-12") && out.contains("top-0-0"));
        for (int i = 0; i < at.size(); i++) assertEquals("top-" + (at.get(i) & 15) + "-" + (at.get(i) >> 4 & 15), out.get(i), "each column its own old top");
        int lowest = at.stream().mapToInt(q -> q >> 8).min().orElseThrow(), highest = at.stream().mapToInt(q -> q >> 8).max().orElseThrow();
        assertEquals(320 - -64, lowest, "rows count from the bottom");
        assertEquals(508 - -64, highest);
        at.clear();
        DeepLand.sky(-256, 320, 320, (lx, lz) -> "x", at, out);
        assertTrue(at.isEmpty(), "no higher top: nothing to do");
        org.bukkit.ChunkSnapshot old = org.mockito.Mockito.mock(org.bukkit.ChunkSnapshot.class); // biomes null: nothing, and no block either
        DeepLand.Prepared work = DeepLand.prepare(old, null, 1L, 0, 0, -64, -64, 320, 512, true);
        assertEquals(0, work.at().length, "no block is set: the new rows are sky");
    }

    @Test void givenTheServerNoteAboutOldHeightMaps_whenChecked_thenOnlyThatNoteIsHidden() {
        assertTrue(LogQuiet.matches("Ignoring heightmap data for chunk [0, 0], size does not match; expected: 43, got: 37"));
        assertTrue(LogQuiet.matches(new org.apache.logging.log4j.message.ParameterizedMessage("Ignoring heightmap data for chunk {}, size does not match", "[1, 2]")));
        assertFalse(LogQuiet.matches("Chunk [0, 0] could not be loaded"));
        assertFalse(LogQuiet.matches(null));
    }

    @Test void givenTwinNames_whenChecked_thenOnlyTheHiddenCopies() {
        assertTrue(DeepLand.twin("vwdeep_world"));
        assertTrue(DeepLand.twin("VWDEEP_x"));
        assertFalse(DeepLand.twin("world"));
        assertFalse(DeepLand.twin(null));
    }
}
