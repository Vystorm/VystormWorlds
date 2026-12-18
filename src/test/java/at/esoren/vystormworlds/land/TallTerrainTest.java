package at.esoren.vystormworlds.land;

import static org.junit.jupiter.api.Assertions.*;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Taller vanilla terrain (1.28.0, {@code terrain tall}): the terrain settings, the pinned features, the join, the plans. */
class TallTerrainTest {
    @TempDir Path dir;

    /** like vanilla 26.2: the slides inline in final_density, the height gradient inside sloped_cheese -> depth */
    static final String SETTINGS = """
            {"noise": {"min_y": -64, "height": 384}, "sea_level": 63,
             "noise_router": {"depth": "minecraft:overworld/depth",
               "preliminary_surface_level": {"type": "minecraft:y_clamped_gradient", "from_y": 240, "to_y": 256, "from_value": 1, "to_value": 0},
               "final_density": {"type": "minecraft:add",
                 "argument1": {"type": "minecraft:y_clamped_gradient", "from_y": -64, "to_y": -40, "from_value": 0, "to_value": 1},
                 "argument2": {"type": "minecraft:mul",
                   "argument1": {"type": "minecraft:y_clamped_gradient", "from_y": 240, "to_y": 256, "from_value": 1, "to_value": 0},
                   "argument2": {"type": "minecraft:cache_once", "argument": "minecraft:overworld/sloped_cheese"}}}}}""";
    static final Map<String, String> FUNCTIONS = Map.of(
            "overworld/sloped_cheese", """
                {"type": "minecraft:add", "argument1": "minecraft:overworld/depth", "argument2": "minecraft:overworld/base_3d_noise"}""",
            "overworld/depth", """
                {"type": "minecraft:add", "argument1": {"type": "minecraft:y_clamped_gradient", "from_value": 1.5, "from_y": -64, "to_value": -1.5, "to_y": 320},
                 "argument2": "minecraft:overworld/offset"}""",
            "overworld/caves/spaghetti_2d", """
                {"type": "minecraft:y_clamped_gradient", "from_value": 8.0, "from_y": -64, "to_value": -40.0, "to_y": 320}""");

    /** value of a sum of y gradients (all this test's height functions are made of them) */
    static double eval(JsonElement e, double y) {
        if (e.isJsonPrimitive()) return e.getAsJsonPrimitive().isNumber() ? e.getAsDouble() : 0; // other references: 0
        JsonObject o = e.getAsJsonObject();
        String type = o.get("type").getAsString();
        if (type.equals("minecraft:y_clamped_gradient")) {
            double f = o.get("from_y").getAsDouble(), t = o.get("to_y").getAsDouble(), a = o.get("from_value").getAsDouble(), b = o.get("to_value").getAsDouble();
            double s = Math.max(0, Math.min(1, (y - f) / (t - f)));
            return a + (b - a) * s;
        }
        if (type.equals("minecraft:add")) return eval(o.get("argument1"), y) + eval(o.get("argument2"), y);
        throw new IllegalArgumentException(type);
    }

    static JsonObject depthOf(JsonObject settings) {
        JsonObject cache = settings.getAsJsonObject("noise_router").getAsJsonObject("final_density").getAsJsonObject("argument2").getAsJsonObject("argument2");
        return cache.getAsJsonObject("argument").getAsJsonObject("argument1");
    }

    @Test void givenVanillaSettings_whenMadeTall_thenTheSlideMovesUpAndOnlyTheHeightAbove128Stretches() {
        JsonObject out = JsonParser.parseString(DeepPack.tallSettings(SETTINGS, FUNCTIONS::get, 512)).getAsJsonObject();
        assertEquals(576, out.getAsJsonObject("noise").get("height").getAsInt(), "the terrain is worked out up to the new top");
        assertEquals(-64, out.getAsJsonObject("noise").get("min_y").getAsInt());
        JsonObject slide = out.getAsJsonObject("noise_router").getAsJsonObject("final_density").getAsJsonObject("argument2").getAsJsonObject("argument1");
        assertEquals(432, slide.get("from_y").getAsInt());
        assertEquals(448, slide.get("to_y").getAsInt(), "64 blocks of room for trees under the top");
        JsonObject vanillaDepth = JsonParser.parseString(FUNCTIONS.get("overworld/depth")).getAsJsonObject().getAsJsonObject("argument1");
        JsonObject depth = depthOf(out).getAsJsonObject("argument1");
        for (int y = -64; y <= DeepPack.TALL_FROM; y += 8) assertEquals(eval(vanillaDepth, y), eval(depth, y), 1e-9, "exactly vanilla at y " + y);
        double k = DeepPack.stretch(512), slope = -3.0 / 384;
        for (int y = 136; y <= 512; y += 8)
            assertEquals(eval(vanillaDepth, DeepPack.TALL_FROM) + slope * (y - DeepPack.TALL_FROM) / k, eval(depth, y), 1e-9, "stretched at y " + y);
        assertEquals("minecraft:overworld/depth", out.getAsJsonObject("noise_router").get("depth").getAsString(), "biomes keep the vanilla depth");
        assertEquals(240, out.getAsJsonObject("noise_router").getAsJsonObject("preliminary_surface_level").get("from_y").getAsInt(),
                "the preliminary surface (aquifers, surface rules) stays vanilla");
    }

    @Test void givenSettingsMovedDown_whenMadeTall_thenBothChangesHold() {
        String deep = DeepPack.noiseSettings(SETTINGS, FUNCTIONS::get, -64, -256);
        JsonObject out = JsonParser.parseString(DeepPack.tallSettings(deep, FUNCTIONS::get, 512)).getAsJsonObject();
        assertEquals(-256, out.getAsJsonObject("noise").get("min_y").getAsInt());
        assertEquals(768, out.getAsJsonObject("noise").get("height").getAsInt());
        JsonObject bottom = out.getAsJsonObject("noise_router").getAsJsonObject("final_density").getAsJsonObject("argument1");
        assertEquals(-256, bottom.get("from_y").getAsInt(), "the bottom slide stays moved down");
    }

    @Test void givenAmplifiedSettings_whenMadeTall_thenOnlyTheSlideGoesAndTheLineContinues() {
        String amplified = SETTINGS.replace("\"from_y\": 240, \"to_y\": 256", "\"from_y\": 304, \"to_y\": 320");
        JsonObject out = JsonParser.parseString(DeepPack.tallSettings(amplified, FUNCTIONS::get, 512)).getAsJsonObject();
        JsonObject depth = depthOf(out).getAsJsonObject("argument1");
        for (int y = 304; y <= 512; y += 16) assertEquals(1.5 - 3.0 * (y + 64) / 384, eval(depth, y), 1e-9, "the vanilla line goes on at y " + y);
        assertEquals(new DeepPack.TallShape(304, 1), DeepPack.tallShape("minecraft:amplified", 512));
    }

    @Test void givenOddSettings_whenMadeTall_thenRefused() {
        assertThrows(IllegalArgumentException.class, () -> DeepPack.tallSettings(SETTINGS.replace("\"from_y\": 240, \"to_y\": 256", "\"from_y\": 20, \"to_y\": 36"), FUNCTIONS::get, 512),
                "no top slide");
        assertThrows(IllegalArgumentException.class, () -> DeepPack.tallSettings(SETTINGS, FUNCTIONS::get, 304), "no room above the slide");
    }

    @Test void givenTheVanillaFunctions_whenMadeTall_thenTheirSourcesAndOtherGradientsStay() {
        String before = FUNCTIONS.get("overworld/depth");
        String out = DeepPack.tallSettings(SETTINGS, FUNCTIONS::get, 512);
        assertEquals(before, FUNCTIONS.get("overworld/depth"));
        assertFalse(out.contains("-40.0"), "spaghetti caves are not part of this router and are not pulled in");
    }

    @Test void givenTops_whenTheStretchIsWorkedOut_thenThePeaksFitUnderTheSlide() {
        assertEquals(2.49, DeepPack.stretch(512), 1e-9);
        assertEquals(1.44, DeepPack.stretch(384), 1e-9, "a low top: less growth");
        assertEquals(1.25, DeepPack.stretch(352), 1e-9, "never less than 1.25");
        assertEquals(2.5, DeepPack.stretch(1024), 1e-9, "never more than 2.5 times");
        double k = DeepPack.stretch(512);
        assertTrue(DeepPack.TALL_FROM + (DeepPack.VANILLA_PEAKS - DeepPack.TALL_FROM) * k <= 512 - DeepPack.TALL_HEADROOM - 16 + 1e-9);
    }

    @Test void givenFeaturesAnchoredToTheTop_whenPinned_thenTheyKeepTheirVanillaHeights() {
        String gravel = """
                {"feature": "minecraft:ore_gravel", "placement": [{"type": "minecraft:height_range", "height": {"type": "minecraft:uniform",
                  "max_inclusive": {"below_top": 0}, "min_inclusive": {"above_bottom": 0}}}]}""";
        String out = DeepPack.anchorToVanillaTop(gravel, 320);
        JsonObject height = JsonParser.parseString(out).getAsJsonObject().getAsJsonArray("placement").get(0).getAsJsonObject().getAsJsonObject("height");
        assertEquals(319, height.getAsJsonObject("max_inclusive").get("absolute").getAsInt());
        assertEquals(0, height.getAsJsonObject("min_inclusive").get("above_bottom").getAsInt(), "the bottom anchor stays");
        assertTrue(DeepPack.anchorToVanillaTop(gravel.replace("\"below_top\": 0", "\"below_top\": 8"), 320).contains("311"));
        assertNull(DeepPack.anchorToVanillaTop("{\"placement\": [{\"absolute\": 5}]}", 320), "nothing to pin");
        assertFalse(DeepPack.TALL_FEATURES.contains("spring_lava"), "the Nether uses it too");
    }

    // ------------------------------------------------------------------ join

    private static OldLand land(int ground) {
        OldLand.Builder b = new OldLand.Builder();
        short[] g = new short[256], w = new short[256];
        Arrays.fill(g, (short) ground);
        Arrays.fill(w, (short) ground);
        for (int x = -4; x < 0; x++) for (int z = -4; z < 4; z++) b.chunk(new RegionScan.Chunk(x, z, true, g, w));
        return b.build();
    }

    @Test void givenTallPeaksNextToOldLand_whenJoined_thenTheyStartAtTheOldHeightAndRiseOverTheBand() {
        OldLand old = land(200);
        JoinShape.Tall tall = new JoinShape.Tall(128, 2.49);
        JoinShape shape = new JoinShape(old, 1, 128, -256, 512, 63, tall);
        // a peak that had y 200 before is 128 + 72 * 2.49 = 307 now
        int peak = 307, last = Integer.MIN_VALUE;
        StringBuilder ramp = new StringBuilder();
        for (int x = 0; x <= 160; x += 8) {
            var f = OldLand.field(old.edgesNear(x, 0, x, 0, shape.reach() + 2), x + 0.5, 0.5);
            int h = shape.target(f, x, 0, peak, peak).ground();
            ramp.append(x).append(':').append(h).append(' ');
            if (last != Integer.MIN_VALUE) assertTrue(h >= last && h - last <= 16, "it rises without a cliff: " + ramp);
            last = h;
        }
        var at = OldLand.field(old.edgesNear(0, 0, 0, 0, shape.reach() + 2), 0.5, 0.5);
        assertEquals(200, shape.target(at, 0, 0, peak, peak).ground(), 1, "at the old land: the height it had before: " + ramp);
        assertEquals(peak, last, "past the band the full height: " + ramp);
    }

    @Test void givenLandBelowTheStretch_whenJoined_thenItIsNeverTouched() {
        OldLand old = land(90);
        JoinShape shape = new JoinShape(old, 1, 128, -64, 512, 63, new JoinShape.Tall(128, 2.49));
        var f = OldLand.field(old.edgesNear(0, 0, 0, 0, shape.reach() + 2), 0.5, 0.5);
        for (int g : new int[] {40, 70, 110, 128}) {
            JoinShape.Target t = shape.target(f, 0, 0, g, Math.max(g, 63));
            assertTrue(t.own(), "y " + g + " is the same land as before");
            assertEquals(g, t.ground());
        }
        JoinShape.Target just = shape.target(f, 0, 0, 131, 131);
        assertTrue(Math.abs(just.ground() - 131) <= 2, "just above: almost nothing moves (no step between neighbours): " + just);
    }

    @Test void givenAVeryTallPeak_whenItsOldHeightIsWorkedOut_thenItStaysUnderTheOldSlide() {
        JoinShape.Tall tall = new JoinShape.Tall(128, 2.49);
        assertEquals(100, tall.before(100), 1e-9);
        assertEquals(128 + 72, tall.before(128 + (int) Math.round(72 * 2.49)), 0.5);
        assertTrue(tall.before(440) < 256, "nothing was above the old slide");
        assertTrue(tall.before(440) > 240);
        assertEquals(320, new JoinShape.Tall(304, 1).before(320) + 0.0, 6, "amplified: its own slide at 304");
    }

    @Test void givenAWorldWithAPluginZone_whenJoined_thenOnlyTheVanillaShareMoves() {
        OldLand old = land(200);
        JoinShape shape = new JoinShape(old, 1, 128, -64, 512, 63, new JoinShape.Tall(128, 2.49));
        var f = OldLand.field(old.edgesNear(8, 0, 8, 0, shape.reach() + 2), 8.5, 0.5);
        JoinShape.Target t = shape.target(f, 8, 0, 307, 307);
        assertFalse(t.own());
        assertSame(t, shape.share(t, 307, 307, 1), "vanilla land: the whole join");
        assertTrue(shape.share(t, 307, 307, 0).own(), "land of a plugin generator stays");
        assertEquals(307, shape.share(t, 307, 307, 0).ground());
        int half = shape.share(t, 307, 307, 0.5).ground();
        assertEquals((307 + t.ground()) / 2.0, half, 1, "half way across a strip: half the move");
    }

    @Test void givenAZoneEdge_whenTallLandFades_thenOldHeightAtTheEdgeFullHeightAfterTheBandAndNeverBelowFrom() {
        TallFade fade = new TallFade(128, 2.49, -256, 512, 63);
        JoinShape.Tall tall = new JoinShape.Tall(128, 2.49);
        assertEquals((int) Math.round(tall.before(380)), fade.ground(380, 0, TallFade.UNKNOWN), "in the strip: the height before taller terrain");
        assertEquals(380, fade.ground(380, 128, TallFade.UNKNOWN), "after the band: full height");
        assertEquals(100, fade.ground(100, 0, TallFade.UNKNOWN), "below from: never touched");
        int last = 0;
        for (int d = 0; d <= 128; d += 8) { int g = fade.ground(380, d, TallFade.UNKNOWN); assertTrue(g >= last, "rises with the distance"); last = g; }
        assertEquals(fade.ground(300, 40, TallFade.UNKNOWN) + 5, fade.water(0, 0, 300, 305, 40), "a mountain lake moves with its ground");
    }

    @Test void givenAFadedColumn_whenItsFullHeightIsWorkedOut_thenItFadesBackToTheSameGround() {
        TallFade fade = new TallFade(128, 2.49, -256, 512, 63);
        for (int full = 129; full <= 430; full += 7) for (double d : new double[] {0, 20, 64, 100}) {
            int faded = fade.ground(full, d, TallFade.UNKNOWN), back = fade.original(0, 0, faded, d);
            assertEquals(faded, fade.ground(back, d, TallFade.UNKNOWN), "full " + full + " d " + d);
            assertTrue(back <= full);
        }
        assertEquals(150, fade.original(0, 0, 150, 200), "outside the band nothing was faded");
    }

    @Test void givenTheExactOldGround_whenTallLandFades_thenItReachesThatGroundAtTheEdgeAndTheJoinKnowsTheFullHeight() {
        TallFade fade = new TallFade(128, 2.49, -256, 512, 63);
        fade.old((x, z) -> 112);
        assertTrue(fade.exact());
        assertEquals(112, fade.ground(0, 0, 192, 0), "in the strip: exactly the old ground, also below from");
        assertEquals(192, fade.ground(0, 0, 192, 128));
        int mid = fade.ground(0, 0, 192, 64);
        assertTrue(mid > 112 && mid < 192);
        assertEquals(192, fade.original(0, 0, mid, 64), 1, "the full height back from the faded one");
        assertEquals(112, fade.original(0, 0, 112, 0), "below from: as it is");
        fade.old((x, z) -> 140);
        assertEquals(-1, fade.original(0, 0, 140, 0), "at its old height: nothing to join");
        fade.old((x, z) -> 200);
        assertEquals(190, fade.ground(0, 0, 190, 0), "taller terrain lower than the old one: stays");
    }

    @Test void givenTallerTerrainInThisRun_whenAWorldIsAsked_thenItsShapeOrTheNormalOne() {
        try {
            TallFade.activate(-256, 512, java.util.Map.of("amp", "minecraft:amplified", "winter", "minecraft:large_biomes"), null);
            assertEquals(304, TallFade.of("amp").from());
            assertEquals(128, TallFade.of("winter").from());
            assertEquals(128, TallFade.of("made-later").from());
            TallFade.deactivate();
            assertNull(TallFade.of("winter"));
        } finally { TallFade.deactivate(); }
    }

    // ------------------------------------------------------------------ plans

    @Test void givenTallPlans_whenWrittenAndRead_thenTheyAreKept() throws Exception {
        DeepPlan p = new DeepPlan();
        p.oldMin = -64; p.newMin = -256; p.top = 320; p.newTop = 512; p.tall = true;
        java.io.File f = dir.resolve("deep.yml").toFile();
        p.write(f);
        DeepPlan back = DeepPlan.read(f);
        assertTrue(back.tall);
        assertFalse(back.tallBefore);
        DeepPlan plain = new DeepPlan();
        plain.write(f);
        assertFalse(DeepPlan.read(f).tall, "plans before 1.28.0 have no taller terrain");
        assertFalse(java.nio.file.Files.readString(f.toPath()).contains("tall"), "and are written as before");
        DeepPlan z = new DeepPlan();
        DeepPlan.Entry e = new DeepPlan.Entry("winter", dir);
        e.vanillaZones = true;
        z.add(e);
        z.write(f);
        assertTrue(DeepPlan.read(f).entry("winter").vanillaZones);

        SwitchPlan s = new SwitchPlan("world", dir);
        s.kind = SwitchPlan.TALL;
        s.tallFrom = 128;
        s.tallStretch = 2.49;
        java.io.File sf = dir.resolve("switch.yml").toFile();
        s.write(sf);
        SwitchPlan sb = SwitchPlan.read(sf);
        assertEquals(SwitchPlan.TALL, sb.kind);
        assertEquals(128, sb.tallFrom);
        assertEquals(2.49, sb.tallStretch, 1e-9);
    }
}
