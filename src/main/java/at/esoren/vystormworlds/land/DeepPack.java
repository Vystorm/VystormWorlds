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
        int min = json.get("min_y").getAsInt(), height = json.get("height").getAsInt();
        int top = min + height, newHeight = top - newMinY;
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
