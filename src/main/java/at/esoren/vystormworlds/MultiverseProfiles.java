package at.esoren.vystormworlds;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;

/**
 * One inventory profile of Multiverse-Inventories (a {@code groups/<group>/<player>.json} file) read into a
 * {@link PlayerState} (1.25.0). The JSON is parsed here; turning an item entry into a real item needs the server and is
 * done by the {@code items} function the caller passes (Bukkit's serialized item maps, see {@link MigrationRunner}).
 *
 * <p>Read: {@code inventoryContents} (slot to item; slots 0-40 like the player's inventory), {@code armorContents}
 * (boots, leggings, chestplate, helmet), {@code offHandItem}, {@code enderChestContents}, {@code stats} (hp, el, xp,
 * txp, fl, sa, ex, mhp; as an object or as {@code "hp:20.0;el:3"}) and {@code potions}. Items are Bukkit item maps or, with
 * Multiverse-Inventories 5's byte serialization, Base64 text of Paper's item bytes. Layout checked against the public
 * Multiverse-Inventories 4.2.6 and 5.3 sources (2026-12-14). The profile used is SURVIVAL, else
 * the first one in the file.</p>
 */
final class MultiverseProfiles {
    /** A profile as read: raw item entries by slot, stats and effects; {@code problem} says why it cannot be used. */
    record Profile(Map<Integer, Object> inventory, Map<Integer, Object> enderChest, Map<String, String> stats, List<PlayerState.Effect> effects, String problem) {}

    private MultiverseProfiles() {}

    static Profile parse(String json) {
        JsonElement root;
        try { root = JsonParser.parseString(json); } catch (RuntimeException broken) { return failed("not JSON: " + broken.getMessage()); }
        if (!root.isJsonObject()) return failed("not a profile");
        JsonObject all = root.getAsJsonObject();
        JsonObject profile = null;
        if (all.has("SURVIVAL") && all.get("SURVIVAL").isJsonObject()) profile = all.getAsJsonObject("SURVIVAL");
        else for (String key : all.keySet()) {
            if (all.get(key).isJsonObject() && (all.getAsJsonObject(key).has("inventoryContents") || all.getAsJsonObject(key).has("stats"))) { profile = all.getAsJsonObject(key); break; }
        }
        if (profile == null && (all.has("inventoryContents") || all.has("stats"))) profile = all;
        if (profile == null) return failed("no inventory profile in the file");
        return profile(profile);
    }

    /** The game modes Multiverse-Inventories keeps apart, as Worlds names their profiles ({@code group@creative}). */
    static final List<String> MODES = List.of("CREATIVE", "ADVENTURE", "SPECTATOR");

    /**
     * Every profile of a file (1.26.0): "" is the one for the group itself (SURVIVAL, else the first one, as
     * {@link #parse}), "creative", "adventure" and "spectator" the game mode profiles Multiverse-Inventories keeps when it
     * separates game modes. Empty game mode profiles are left out.
     */
    static Map<String, Profile> parseAll(String json) {
        Map<String, Profile> out = new LinkedHashMap<>();
        Profile main = parse(json);
        out.put("", main);
        if (main.problem() != null) return out;
        JsonObject all = JsonParser.parseString(json).getAsJsonObject();
        for (String mode : MODES) {
            if (!all.has(mode) || !all.get(mode).isJsonObject()) continue;
            Profile p = profile(all.getAsJsonObject(mode));
            if (p.inventory().isEmpty() && p.enderChest().isEmpty() && p.stats().isEmpty() && p.effects().isEmpty()) continue;
            out.put(mode.toLowerCase(Locale.ROOT), p);
        }
        return out;
    }

    private static Profile profile(JsonObject profile) {
        Map<Integer, Object> inventory = new LinkedHashMap<>();
        slots(profile.get("inventoryContents"), 0, 41, inventory);
        slots(profile.get("armorContents"), 36, 4, inventory);
        if (profile.has("offHandItem") && !profile.get("offHandItem").isJsonNull()) inventory.put(40, plain(profile.get("offHandItem")));
        Map<Integer, Object> ender = new LinkedHashMap<>();
        slots(profile.get("enderChestContents"), 0, 27, ender);
        return new Profile(inventory, ender, stats(profile.get("stats")), effects(profile.get("potions")), null);
    }

    private static Profile failed(String problem) { return new Profile(Map.of(), Map.of(), Map.of(), List.of(), problem); }

    /** Slot entries from an object ({@code "3": item}) or an array (index = slot), shifted by {@code offset}. */
    private static void slots(JsonElement element, int offset, int size, Map<Integer, Object> out) {
        if (element == null || element.isJsonNull()) return;
        if (element.isJsonPrimitive() && element.getAsJsonPrimitive().isString()) {
            JsonElement inner;
            try { inner = JsonParser.parseString(element.getAsString()); } catch (RuntimeException notJson) { return; }
            slots(inner, offset, size, out);
            return;
        }
        if (element.isJsonArray()) {
            JsonArray array = element.getAsJsonArray();
            for (int i = 0; i < array.size() && i < size; i++) if (!array.get(i).isJsonNull()) out.put(offset + i, plain(array.get(i)));
        } else if (element.isJsonObject()) {
            for (Map.Entry<String, JsonElement> entry : element.getAsJsonObject().entrySet()) {
                int slot;
                try { slot = Integer.parseInt(entry.getKey()); } catch (NumberFormatException notSlot) { continue; }
                if (slot >= 0 && slot < size && !entry.getValue().isJsonNull()) out.put(offset + slot, plain(entry.getValue()));
            }
        }
    }

    private static Map<String, String> stats(JsonElement element) {
        Map<String, String> out = new LinkedHashMap<>();
        if (element == null || element.isJsonNull()) return out;
        if (element.isJsonObject()) {
            for (Map.Entry<String, JsonElement> e : element.getAsJsonObject().entrySet())
                if (e.getValue().isJsonPrimitive()) out.put(e.getKey(), e.getValue().getAsString());
        } else if (element.isJsonPrimitive()) {
            String text = element.getAsString();
            if (text.strip().startsWith("{")) {
                try { return stats(JsonParser.parseString(text)); } catch (RuntimeException notJson) { return out; }
            }
            for (String pair : text.split(";")) {
                int colon = pair.indexOf(':');
                if (colon > 0) out.put(pair.substring(0, colon).strip(), pair.substring(colon + 1).strip());
            }
        }
        return out;
    }

    /** The old numeric potion effect ids (Bukkit's PotionEffectType.getById, used by old files): index = id. */
    private static final String[] LEGACY_EFFECTS = {"", "speed", "slowness", "haste", "mining_fatigue", "strength", "instant_health",
            "instant_damage", "jump_boost", "nausea", "regeneration", "resistance", "fire_resistance", "water_breathing", "invisibility",
            "blindness", "night_vision", "hunger", "weakness", "poison", "wither", "health_boost", "absorption", "saturation", "glowing",
            "levitation", "luck", "unluck", "slow_falling", "conduit_power", "dolphins_grace", "bad_omen", "hero_of_the_village", "darkness"};

    /** An effect type as a key: names and keys as they are, old numeric ids through the table; "" when unknown. */
    static String effectKey(JsonElement raw) {
        if (raw == null || raw.isJsonNull() || !raw.isJsonPrimitive()) return "";
        String type = raw.getAsString().strip();
        if (type.matches("\\d+")) {
            int id = Integer.parseInt(type);
            return id > 0 && id < LEGACY_EFFECTS.length ? "minecraft:" + LEGACY_EFFECTS[id] : "";
        }
        if (type.isBlank()) return "";
        return type.contains(":") ? type.toLowerCase(Locale.ROOT) : "minecraft:" + type.toLowerCase(Locale.ROOT);
    }

    /**
     * Effects: Bukkit's serialized PotionEffect maps ({@code effect} as key or old numeric id, {@code duration},
     * {@code amplifier}, ...) or, in old files, one JSON text with {@code pt}/{@code pd}/{@code pa} (type id, duration,
     * amplifier) as Multiverse-Inventories' LegacyParsers reads it.
     */
    private static List<PlayerState.Effect> effects(JsonElement element) {
        List<PlayerState.Effect> out = new ArrayList<>();
        if (element != null && element.isJsonPrimitive() && element.getAsJsonPrimitive().isString()) {
            try { element = JsonParser.parseString(element.getAsString()); } catch (RuntimeException notJson) { return out; }
        }
        if (element == null || !element.isJsonArray()) return out;
        for (JsonElement e : element.getAsJsonArray()) {
            if (!e.isJsonObject()) continue;
            JsonObject o = e.getAsJsonObject();
            if (o.has("pt")) {
                String key = effectKey(o.get("pt"));
                if (key.isEmpty() || !o.has("pd")) continue;
                try { out.add(new PlayerState.Effect(key, o.get("pd").getAsInt(), o.has("pa") ? o.get("pa").getAsInt() : 0, false, true, true)); }
                catch (RuntimeException broken) { /* left out */ }
                continue;
            }
            String key = effectKey(o.has("effect") ? o.get("effect") : o.get("type"));
            if (key.isEmpty() || !o.has("duration")) continue;
            try {
                out.add(new PlayerState.Effect(key, o.get("duration").getAsInt(), o.has("amplifier") ? o.get("amplifier").getAsInt() : 0,
                        o.has("ambient") && o.get("ambient").getAsBoolean(), !o.has("has-particles") || o.get("has-particles").getAsBoolean(),
                        !o.has("has-icon") || o.get("has-icon").getAsBoolean()));
            } catch (RuntimeException broken) { /* an effect that cannot be read is left out */ }
        }
        return out;
    }

    /** JSON to plain Java: objects to maps, arrays to lists, whole numbers to Integer (or Long), others to Double/String/Boolean. */
    static Object plain(JsonElement element) {
        if (element == null || element.isJsonNull()) return null;
        if (element.isJsonObject()) {
            Map<String, Object> map = new LinkedHashMap<>();
            for (Map.Entry<String, JsonElement> e : element.getAsJsonObject().entrySet()) map.put(e.getKey(), plain(e.getValue()));
            return map;
        }
        if (element.isJsonArray()) {
            List<Object> list = new ArrayList<>();
            for (JsonElement e : element.getAsJsonArray()) list.add(plain(e));
            return list;
        }
        JsonPrimitive p = element.getAsJsonPrimitive();
        if (p.isBoolean()) return p.getAsBoolean();
        if (p.isNumber()) {
            String text = p.getAsString();
            if (!text.contains(".") && !text.contains("e") && !text.contains("E")) {
                long value = p.getAsLong();
                return value >= Integer.MIN_VALUE && value <= Integer.MAX_VALUE ? (Object) (int) value : (Object) value;
            }
            return p.getAsDouble();
        }
        return p.getAsString();
    }

    private static double stat(Map<String, String> stats, String key, double fallback) {
        try { return stats.containsKey(key) ? Double.parseDouble(stats.get(key)) : fallback; } catch (NumberFormatException bad) { return fallback; }
    }

    /**
     * The profile as a Worlds group state. {@code encode} turns the item entries of a container (slot to raw entry,
     * size) into the stored text; it throws when an item cannot be read, so a profile is taken whole or not at all.
     */
    static PlayerState toState(Profile p, String group, long savedAt, Function<Map<Integer, Object>, String> encodeInventory, Function<Map<Integer, Object>, String> encodeEnder) {
        Map<String, String> s = p.stats();
        EnumSet<PlayerState.Part> parts = EnumSet.of(PlayerState.Part.INVENTORY, PlayerState.Part.ENDER_CHEST, PlayerState.Part.EXPERIENCE,
                PlayerState.Part.HEALTH, PlayerState.Part.HUNGER, PlayerState.Part.EFFECTS);
        // "mhp" is the base max health Multiverse-Inventories keeps per profile (its MAX_HEALTH sharable)
        double maxHealth = Math.min(1024, stat(s, "mhp", 0));
        if (maxHealth > 0) parts.add(PlayerState.Part.MAX_HEALTH);
        return new PlayerState(group, savedAt, parts,
                encodeInventory.apply(p.inventory()), 0, encodeEnder.apply(p.enderChest()),
                (int) stat(s, "el", 0), (float) Math.max(0, Math.min(0.9999, stat(s, "xp", 0))), (int) stat(s, "txp", 0),
                Math.max(0.5, stat(s, "hp", 20)), (int) Math.max(0, Math.min(20, stat(s, "fl", 20))), (float) Math.max(0, stat(s, "sa", 5)),
                (float) Math.max(0, stat(s, "ex", 0)), p.effects(), maxHealth);
    }
}
