package at.esoren.vystormworlds.land;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import java.io.IOException;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/**
 * The data pack files that make the overworld deeper (1.26.0, "extend down"): the vanilla overworld dimension type with
 * a lower {@code min_y}, and the vanilla terrain settings (normal, Large Biomes, amplified) with their noise range and
 * their bottom slide moved down, so new land gets vanilla caves, aquifers and lava down to the new bottom and a bedrock
 * floor there. Everything is derived from the running server's own vanilla files, so the data format always matches.
 *
 * <p>Pure JSON work, no server: the files are read through {@code lookup} (path inside the server jar -> text).</p>
 */
public final class DeepPack {
    /** the vanilla terrain settings that are moved down (the world types of the overworld) */
    public static final List<String> SETTINGS = List.of("overworld", "large_biomes", "amplified");
    /** how far above the bottom vanilla ends its bottom slide, and where noodle caves begin */
    static final int SLIDE = 24, NOODLE = 4;

    private DeepPack() {}

    static String pretty(JsonElement json) { return new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create().toJson(json); }

    /** The dimension type with a new bottom; the top stays. */
    public static String dimensionType(String vanillaJson, int newMinY) {
        JsonObject json = JsonParser.parseString(vanillaJson).getAsJsonObject();
        return dimensionType(vanillaJson, newMinY, json.get("min_y").getAsInt() + json.get("height").getAsInt());
    }

    /**
     * The dimension type with a new bottom and a new top ({@code newTop}: the first y above the world). A higher top
     * changes nothing in the terrain settings: vanilla land stays as it was, only the build limit and the room above
     * grow (1.27.0, "extend up").
     */
    public static String dimensionType(String vanillaJson, int newMinY, int newTop) {
        JsonObject json = JsonParser.parseString(vanillaJson).getAsJsonObject();
        int height = json.get("height").getAsInt(), newHeight = newTop - newMinY;
        int logical = json.has("logical_height") ? json.get("logical_height").getAsInt() : height;
        json.addProperty("min_y", newMinY);
        json.addProperty("height", newHeight);
        json.addProperty("logical_height", logical >= height ? newHeight : logical);
        return pretty(json);
    }

    /** {min_y, height} of a vanilla dimension type file */
    public static int[] range(String typeJson) {
        JsonObject json = JsonParser.parseString(typeJson).getAsJsonObject();
        return new int[] {json.get("min_y").getAsInt(), json.get("height").getAsInt()};
    }

    /**
     * Terrain settings moved down from {@code oldMinY} to {@code newMinY}: the noise range, and inside the density
     * functions the bottom slide (a y gradient that starts at the old bottom) and the y ranges that start right above
     * the old bottom and reach the top (noodle caves). Density functions that hold such a part are written inline (the
     * named vanilla ones stay untouched, other worlds may use them); all others stay references.
     *
     * @param lookup reads {@code data/minecraft/worldgen/density_function/<path>.json} for a reference
     *               {@code minecraft:<path>}; null when there is none
     */
    public static String noiseSettings(String settingsJson, Function<String, String> lookup, int oldMinY, int newMinY) {
        JsonObject json = JsonParser.parseString(settingsJson).getAsJsonObject();
        JsonObject noise = json.getAsJsonObject("noise");
        int min = noise.get("min_y").getAsInt(), height = noise.get("height").getAsInt();
        if (min != oldMinY) throw new IllegalArgumentException("terrain settings start at " + min + ", not at " + oldMinY);
        noise.addProperty("min_y", newMinY);
        noise.addProperty("height", min + height - newMinY);
        Mover mover = new Mover(lookup, oldMinY, newMinY - oldMinY);
        JsonObject router = json.getAsJsonObject("noise_router");
        for (Map.Entry<String, JsonElement> e : router.entrySet()) e.setValue(mover.move(e.getValue()));
        if (json.has("aquifers") && json.get("aquifers").isJsonObject()) {
            JsonObject aquifers = json.getAsJsonObject("aquifers");
            for (Map.Entry<String, JsonElement> e : aquifers.entrySet()) e.setValue(mover.move(e.getValue()));
        }
        if (json.has("debug_functions")) json.remove("debug_functions"); // only for the debug screen, and full of references
        return pretty(json);
    }

    /** Walks density functions; resolves references only where something must move. */
    static final class Mover {
        private final Function<String, String> lookup;
        private final int oldMin, delta;
        private final java.util.Map<String, JsonElement> resolved = new java.util.HashMap<>();
        private final Set<String> busy = new HashSet<>();

        Mover(Function<String, String> lookup, int oldMin, int delta) { this.lookup = lookup; this.oldMin = oldMin; this.delta = delta; }

        /** the element with every moved part; the same instance when nothing moved */
        JsonElement move(JsonElement e) {
            if (e == null || e.isJsonNull()) return e;
            if (e.isJsonPrimitive() && e.getAsJsonPrimitive().isString()) {
                String ref = e.getAsString();
                JsonElement inner = resolve(ref);
                if (inner == null) return e;
                JsonElement moved = move(inner);
                return moved == inner ? e : moved;
            }
            if (e.isJsonArray()) {
                JsonArray copy = null;
                JsonArray a = e.getAsJsonArray();
                for (int i = 0; i < a.size(); i++) {
                    JsonElement m = move(a.get(i));
                    if (m != a.get(i)) { if (copy == null) copy = a.deepCopy(); copy.set(i, m); }
                }
                return copy == null ? e : copy;
            }
            if (!e.isJsonObject()) return e;
            JsonObject o = e.getAsJsonObject();
            JsonObject copy = null;
            if (slide(o)) { copy = o.deepCopy(); shiftSlide(copy); }
            else if (yRange(o)) { copy = o.deepCopy(); copy.addProperty("min_inclusive", copy.get("min_inclusive").getAsDouble() + delta); }
            for (Map.Entry<String, JsonElement> f : o.entrySet()) {
                if (f.getKey().equals("type") || f.getKey().equals("noise")) continue; // names of types and noises, not functions
                JsonElement m = move(f.getValue());
                if (m != f.getValue()) { if (copy == null) copy = o.deepCopy(); copy.add(f.getKey(), m); }
            }
            return copy == null ? e : copy;
        }

        private JsonElement resolve(String ref) {
            if (!ref.contains(":") && !ref.contains("/")) return null;
            String path = ref.contains(":") ? ref.substring(ref.indexOf(':') + 1) : ref;
            String ns = ref.contains(":") ? ref.substring(0, ref.indexOf(':')) : "minecraft";
            if (!ns.equals("minecraft") || busy.contains(path)) return null;
            if (resolved.containsKey(path)) return resolved.get(path);
            String text = lookup.apply(path);
            JsonElement json = text == null ? null : JsonParser.parseString(text);
            resolved.put(path, json);
            return json;
        }

        /** the bottom slide: a y gradient from the old bottom to a little above it (26.4 "gradient", older "y_clamped_gradient") */
        boolean slide(JsonObject o) {
            String type = type(o);
            if (type.equals("minecraft:y_clamped_gradient")) return near(o, "from_y", "to_y");
            if (type.equals("minecraft:gradient") && (!o.has("axis") || o.get("axis").getAsString().equals("y"))) return near(o, "from_coordinate", "to_coordinate");
            return false;
        }

        private boolean near(JsonObject o, String from, String to) {
            if (!o.has(from) || !o.has(to)) return false;
            double f = o.get(from).getAsDouble(), t = o.get(to).getAsDouble();
            return f == oldMin && t > f && t <= oldMin + 64;
        }

        private void shiftSlide(JsonObject o) {
            for (String k : new String[] {"from_y", "to_y", "from_coordinate", "to_coordinate"})
                if (o.has(k)) o.add(k, new JsonPrimitive(o.get(k).getAsInt() + delta));
        }

        /** a range over y that starts just above the old bottom and reaches the top: noodle caves */
        boolean yRange(JsonObject o) {
            if (!type(o).equals("minecraft:range_choice")) return false;
            JsonElement input = o.get("input");
            if (input == null || !input.isJsonPrimitive() || !input.getAsString().equals("minecraft:y")) return false;
            if (!o.has("min_inclusive") || !o.has("max_exclusive")) return false;
            double lo = o.get("min_inclusive").getAsDouble(), hi = o.get("max_exclusive").getAsDouble();
            return lo >= oldMin && lo <= oldMin + 8 && hi >= oldMin + 300;
        }

        private static String type(JsonObject o) { return o.has("type") && o.get("type").isJsonPrimitive() ? o.get("type").getAsString() : ""; }
    }

    // ------------------------------------------------------------------------------------------ taller terrain (1.28.0)

    /** the top slide of taller terrain ends this far below the top of the world: room for trees on the highest peaks */
    public static final int TALL_HEADROOM = 64;
    /** at most this many times taller (a top of y 512 and more); a lower top gets less, so the peaks fit under it */
    public static final double TALL_STRETCH = 2.5;
    /** the highest vanilla peaks (just under the old slide) */
    static final int VANILLA_PEAKS = 250;
    /** the lowest top (first y above the world) taller terrain is made for */
    public static final int TALL_MIN_TOP = 384;
    /** below this y taller normal and Large Biomes terrain is exactly vanilla; above it the land grows up to {@link #TALL_STRETCH} times */
    public static final int TALL_FROM = 128;
    /** amplified terrain is tall already: it only loses its top slide (no stretch) above it */
    static final int AMPLIFIED_SLIDE = 304;

    /** where taller terrain starts and how much it stretches */
    public record TallShape(int from, double stretch) {}

    /** the shape for the terrain settings of a world ({@code minecraft:amplified}, other = normal / Large Biomes) */
    public static TallShape tallShape(String settings, int newTop) {
        return settings != null && settings.endsWith("amplified") ? new TallShape(AMPLIFIED_SLIDE, 1) : new TallShape(TALL_FROM, stretch(newTop));
    }

    /** about how high the highest vanilla peaks reach with taller terrain (normal terrain) */
    public static int tallPeak(int newTop) {
        return Math.min(newTop - TALL_HEADROOM - 16, (int) Math.round(TALL_FROM + (VANILLA_PEAKS - TALL_FROM) * stretch(newTop)));
    }

    /** the stretch that brings the highest vanilla peaks right under the moved slide, between 1.25 and {@link #TALL_STRETCH} */
    static double stretch(int newTop) {
        double room = newTop - TALL_HEADROOM - 16 - TALL_FROM;
        double k = room / (VANILLA_PEAKS - TALL_FROM);
        return Math.round(Math.max(1.25, Math.min(TALL_STRETCH, k)) * 100) / 100.0;
    }

    /**
     * Taller vanilla terrain for a raised top ({@code terrain tall}, 1.28.0). Vanilla land ends in a top slide (normal and
     * Large Biomes y 240..256, amplified y 304..320) that presses every peak under it. Here the slide moves up to
     * {@link #TALL_HEADROOM} below the new top, and the height gradient of the terrain (vanilla: one straight line from
     * the vanilla bottom to y 320, flat above) is stretched (up to {@link #TALL_STRETCH} times, {@link #stretch}) above {@link #TALL_FROM}.
     * Below that y every density value is exactly the vanilla one (same cells, same functions): new land is shaped as
     * before there, only land that rises above it grows. Land that grows is joined to the existing land by
     * {@link DeepLand#prepareTallJoin}. The taller generation range also changes where ravines run (the canyon carver
     * draws one random number per block of height, like after {@code extend-down}) and where features anchored to the
     * top land; the features are pinned again ({@link #TALL_FEATURES}).
     *
     * <p>Only {@code final_density} changes (written inline, the named vanilla functions stay); biomes, aquifers and the
     * preliminary surface stay vanilla. The settings may already be moved down by {@link #noiseSettings}.</p>
     *
     * @return the new settings; throws {@link IllegalArgumentException} when the terrain settings are not as expected
     */
    public static String tallSettings(String settingsJson, Function<String, String> lookup, int newTop) {
        JsonObject router = JsonParser.parseString(settingsJson).getAsJsonObject().getAsJsonObject("noise_router");
        int slide = tallFrom(router.get("final_density"), lookup);
        // amplified (slide above 256) keeps its shape and only loses the slide; normal and Large Biomes stretch
        return slide > 256 ? tallSettings(settingsJson, lookup, newTop, slide, 1) : tallSettings(settingsJson, lookup, newTop, TALL_FROM, stretch(newTop));
    }

    /** @param stretchFrom the stretch starts at this y or at the old slide, whichever is lower */
    static String tallSettings(String settingsJson, Function<String, String> lookup, int newTop, int stretchFrom, double stretch) {
        JsonObject json = JsonParser.parseString(settingsJson).getAsJsonObject();
        JsonObject noise = json.getAsJsonObject("noise");
        int min = noise.get("min_y").getAsInt(), height = noise.get("height").getAsInt();
        if (newTop > min + height) noise.addProperty("height", newTop - min);
        JsonObject router = json.getAsJsonObject("noise_router");
        Tall tall = new Tall(lookup, newTop, stretch);
        tall.slideFrom = tallFrom(router.get("final_density"), lookup);
        tall.stretchFrom = Math.min(stretchFrom, tall.slideFrom);
        if (tall.slideFrom == Integer.MIN_VALUE) throw new IllegalArgumentException("no top slide found in the terrain settings");
        if (tall.slideFrom + 16 + TALL_HEADROOM > newTop) throw new IllegalArgumentException("the top " + newTop + " is too low for taller terrain");
        router.add("final_density", tall.walk(router.get("final_density")));
        if (tall.slides != 1 || tall.heights == 0)
            throw new IllegalArgumentException("unexpected terrain settings (" + tall.slides + " top slides, " + tall.heights + " height gradients)");
        return pretty(json);
    }

    /**
     * Where the vanilla top slide of {@code final_density} starts: below this y taller terrain is exactly vanilla.
     * {@link Integer#MIN_VALUE} when there is none.
     */
    public static int tallFrom(JsonElement finalDensity, Function<String, String> lookup) {
        int[] found = {Integer.MIN_VALUE};
        new Walker(lookup) {
            @Override JsonElement change(JsonObject o) {
                double[] g = gradient(o);
                if (g != null && topSlide(g)) found[0] = (int) g[0];
                return null;
            }
        }.walk(finalDensity);
        return found[0];
    }

    /** {@code {from_y, to_y, from_value, to_value}} of a y gradient (26.2 {@code y_clamped_gradient}, 26.4 {@code gradient}), else null */
    static double[] gradient(JsonObject o) {
        String type = Mover.type(o);
        String from, to;
        if (type.equals("minecraft:y_clamped_gradient")) { from = "from_y"; to = "to_y"; }
        else if (type.equals("minecraft:gradient") && (!o.has("axis") || o.get("axis").getAsString().equals("y"))) { from = "from_coordinate"; to = "to_coordinate"; }
        else return null;
        if (!o.has(from) || !o.has(to) || !o.has("from_value") || !o.has("to_value")) return null;
        return new double[] {o.get(from).getAsDouble(), o.get(to).getAsDouble(), o.get("from_value").getAsDouble(), o.get("to_value").getAsDouble()};
    }

    private static JsonObject withGradient(JsonObject like, double fromY, double toY, double fromValue, double toValue) {
        JsonObject o = like.deepCopy();
        boolean modern = Mover.type(o).equals("minecraft:gradient");
        o.addProperty(modern ? "from_coordinate" : "from_y", (int) Math.round(fromY));
        o.addProperty(modern ? "to_coordinate" : "to_y", (int) Math.round(toY));
        o.addProperty("from_value", fromValue);
        o.addProperty("to_value", toValue);
        return o;
    }

    /** the top slide: 1 -> 0 over a few blocks, high up */
    static boolean topSlide(double[] g) { return g[2] == 1 && g[3] == 0 && g[0] >= 128 && g[1] > g[0] && g[1] - g[0] <= 64; }

    /** the height gradient of the terrain: falling, over hundreds of blocks (vanilla 1.5 at the bottom, -1.5 at y 320) */
    static boolean heightGradient(double[] g) {
        return g[1] - g[0] >= 256 && g[2] > 0 && g[3] < 0 && Math.abs(g[2]) <= 4 && Math.abs(g[3]) <= 4;
    }

    /** Rewrites the top slide and the height gradient of {@code final_density} (and of the functions it uses). */
    private static final class Tall extends Walker {
        final int newTop;
        final double stretch;
        int slideFrom, stretchFrom, slides, heights;

        Tall(Function<String, String> lookup, int newTop, double stretch) { super(lookup); this.newTop = newTop; this.stretch = stretch; }

        @Override JsonElement change(JsonObject o) {
            double[] g = gradient(o);
            if (g == null) return null;
            if (topSlide(g)) {
                slides++;
                double to = newTop - TALL_HEADROOM, from = to - (g[1] - g[0]);
                return withGradient(o, from, to, 1, 0);
            }
            if (heightGradient(g) && g[1] >= stretchFrom) {
                heights++;
                double slope = (g[3] - g[2]) / (g[1] - g[0]);
                double at = g[2] + slope * (stretchFrom - g[0]);
                JsonObject below = withGradient(o, g[0], stretchFrom, g[2], at); // the vanilla line up to the stretch start
                JsonObject above = withGradient(o, stretchFrom, newTop, 0, slope * (newTop - stretchFrom) / stretch); // 0 below: adds nothing there
                JsonObject sum = new JsonObject();
                sum.addProperty("type", "minecraft:add");
                sum.add("argument1", below);
                sum.add("argument2", above);
                return sum;
            }
            return null;
        }
    }

    /**
     * Walks density functions and replaces the objects {@link #change} answers for; references are written inline only
     * where something inside them changes (the named vanilla functions stay untouched).
     */
    abstract static class Walker {
        private final Function<String, String> lookup;
        private final Map<String, JsonElement> resolved = new java.util.HashMap<>();

        Walker(Function<String, String> lookup) { this.lookup = lookup; }

        /** the replacement of {@code o}, or null to keep it and walk into it */
        abstract JsonElement change(JsonObject o);

        JsonElement walk(JsonElement e) {
            if (e == null || e.isJsonNull()) return e;
            if (e.isJsonPrimitive() && e.getAsJsonPrimitive().isString()) {
                JsonElement inner = resolve(e.getAsString());
                if (inner == null) return e;
                JsonElement moved = walk(inner);
                return moved == inner ? e : moved;
            }
            if (e.isJsonArray()) {
                JsonArray copy = null, a = e.getAsJsonArray();
                for (int i = 0; i < a.size(); i++) {
                    JsonElement m = walk(a.get(i));
                    if (m != a.get(i)) { if (copy == null) copy = a.deepCopy(); copy.set(i, m); }
                }
                return copy == null ? e : copy;
            }
            if (!e.isJsonObject()) return e;
            JsonObject o = e.getAsJsonObject();
            JsonElement replaced = change(o);
            if (replaced != null) return replaced;
            JsonObject copy = null;
            for (Map.Entry<String, JsonElement> f : o.entrySet()) {
                if (f.getKey().equals("type") || f.getKey().equals("noise")) continue;
                JsonElement m = walk(f.getValue());
                if (m != f.getValue()) { if (copy == null) copy = o.deepCopy(); copy.add(f.getKey(), m); }
            }
            return copy == null ? e : copy;
        }

        private JsonElement resolve(String ref) {
            if (!ref.contains(":") && !ref.contains("/")) return null;
            String path = ref.contains(":") ? ref.substring(ref.indexOf(':') + 1) : ref;
            String ns = ref.contains(":") ? ref.substring(0, ref.indexOf(':')) : "minecraft";
            if (!ns.equals("minecraft")) return null;
            if (resolved.containsKey(path)) return resolved.get(path);
            String text = lookup.apply(path);
            JsonElement json = text == null ? null : JsonParser.parseString(text);
            resolved.put(path, json);
            return json;
        }
    }

    /**
     * Overworld features placed up to "N below the top of the generation" (vanilla 26.2). Taller terrain raises that top,
     * which would move where these land in new chunks; the pack pins them to the vanilla top again. {@code spring_lava}
     * is left out: the Nether uses it too.
     */
    public static final List<String> TALL_FEATURES = List.of("fossil_upper", "lake_lava_underground", "monster_room", "ore_coal_upper", "ore_gravel",
            "spring_lava_frozen");

    /**
     * A placed feature with every {@code below_top} anchor written as the absolute y it had with the vanilla top
     * ({@code vanillaTop} = first y above the vanilla world); null when it has none.
     */
    public static String anchorToVanillaTop(String featureJson, int vanillaTop) {
        JsonElement json = JsonParser.parseString(featureJson);
        int[] changed = {0};
        pin(json, vanillaTop, changed);
        return changed[0] == 0 ? null : pretty(json);
    }

    private static void pin(JsonElement e, int vanillaTop, int[] changed) {
        if (e.isJsonArray()) { for (JsonElement c : e.getAsJsonArray()) pin(c, vanillaTop, changed); return; }
        if (!e.isJsonObject()) return;
        JsonObject o = e.getAsJsonObject();
        for (Map.Entry<String, JsonElement> f : o.entrySet()) {
            JsonElement v = f.getValue();
            if (v.isJsonObject() && v.getAsJsonObject().size() == 1 && v.getAsJsonObject().has("below_top")) {
                JsonObject anchor = new JsonObject();
                anchor.addProperty("absolute", vanillaTop - 1 - v.getAsJsonObject().get("below_top").getAsInt());
                f.setValue(anchor);
                changed[0]++;
            } else pin(v, vanillaTop, changed);
        }
    }

    /** Reads vanilla files from the server's class loader. */
    public static Function<String, String> densityFunctions(ClassLoader server) {
        return path -> {
            try { return read(server, "data/minecraft/worldgen/density_function/" + path + ".json"); }
            catch (IOException missing) { return null; }
        };
    }

    public static String read(ClassLoader loader, String path) throws IOException {
        try (java.io.InputStream in = loader.getResourceAsStream(path)) {
            if (in == null) throw new IOException("vanilla file " + path + " not found in the server jar");
            return new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        }
    }
}
