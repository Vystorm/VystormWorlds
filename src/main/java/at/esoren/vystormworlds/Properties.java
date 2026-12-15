package at.esoren.vystormworlds;

import java.util.List;
import java.util.Locale;
import java.util.function.Predicate;
import org.bukkit.Material;

/**
 * The editable world properties by name, shared by {@code /worlds set}, the world menu and the settings dialog.
 * {@link #set} validates and changes the settings object only; the caller saves and applies.
 */
final class Properties {
    static final List<String> KEYS = List.of("display-name", "description", "icon", "game-mode", "difficulty", "pvp", "monsters", "animals",
            "hunger", "fly", "keep-spawn-loaded", "autoload", "hidden", "time-lock", "weather-lock", "respawn-world", "permission", "price",
            "price-mode", "player-limit", "group", "nether", "end", "remember-position", "reset", "reset-seed", "border", "border-center", "border-event", "border-mode", "maintenance", "template", "portal-ratio", "portal-search", "end-exit", "dragon-respawn",
            "safe-teleport", "teleport-warmup", "teleport-cooldown", "mob-allow", "spawn-reasons");

    /** 1.26.0: the permission that lets an admin change one world setting (checked when it is changed). */
    static String node(String key) { return "vystormworlds.set." + key; }

    /** A mob list ("zombie, minecraft:cow"), normalised to "zombie,cow"; "" for all/none; null when malformed. */
    static String mobList(String raw) {
        String text = raw == null ? "" : raw.strip().toLowerCase(Locale.ROOT);
        if (text.isEmpty() || text.equals("all") || text.equals("none") || text.equals("off")) return "";
        List<String> out = new java.util.ArrayList<>();
        for (String part : text.split("[\\s,;]+")) {
            String name = part.startsWith("minecraft:") ? part.substring(10) : part;
            if (!name.matches("[a-z0-9_]{1,64}")) return null;
            if (!out.contains(name)) out.add(name);
        }
        return String.join(",", out);
    }

    /** A spawn reason list ("natural, spawner"), "" for the default (natural); null when a reason is unknown. */
    static String reasonList(String raw) {
        String text = raw == null ? "" : raw.strip().toLowerCase(Locale.ROOT);
        if (text.isEmpty() || text.equals("natural") || text.equals("default")) return "";
        List<String> out = new java.util.ArrayList<>();
        for (String part : text.split("[\\s,;]+")) {
            if (!part.equals("natural") && !part.equals("all")) {
                boolean known = false;
                for (org.bukkit.event.entity.CreatureSpawnEvent.SpawnReason r : org.bukkit.event.entity.CreatureSpawnEvent.SpawnReason.values())
                    if (r.name().equalsIgnoreCase(part)) { known = true; break; }
                if (!known) return null;
            }
            if (!out.contains(part)) out.add(part);
        }
        return String.join(",", out);
    }
    /** 1.26.0: allowed blocks per nether block of a link. */
    static final double MIN_RATIO = 0.125, MAX_RATIO = 128;

    /** Values offered by tab completion. */
    static List<String> suggestions(String key) {
        return switch (key) {
            case "game-mode" -> List.of("none", "survival", "creative", "adventure", "spectator");
            case "difficulty" -> List.of("none", "peaceful", "easy", "normal", "hard");
            case "time-lock" -> List.of("off", "day", "noon", "sunset", "night", "midnight", "6000");
            case "weather-lock" -> WorldSettings.WEATHER_LOCKS;
            case "price-mode" -> WorldSettings.PRICE_MODES;
            case "pvp", "monsters", "animals", "hunger", "fly", "keep-spawn-loaded", "autoload", "hidden", "permission", "remember-position", "maintenance", "template" -> List.of("true", "false");
            case "respawn-world" -> List.of("none");
            case "nether", "end" -> List.of("none", "auto");
            case "reset" -> List.of("off", "daily 04:00", "weekly mon 04:00", "every 3 days 04:00");
            case "reset-seed" -> List.of("same", "random");
            case "border" -> List.of("off", "1000", "2000", "5000");
            case "border-center" -> List.of("spawn", "0 0");
            case "border-event" -> List.of("off", "daily 20:00", "weekly sat 18:00");
            case "border-mode" -> BorderGuard.MODES;
            case "portal-ratio" -> List.of("8", "1", "16");
            case "portal-search" -> List.of("vanilla", "16", "64");
            case "end-exit" -> List.of("none");
            case "safe-teleport" -> List.of("true", "false");
            case "teleport-warmup", "teleport-cooldown" -> List.of("0", "3", "10", "60");
            case "mob-allow" -> List.of("all", "zombie,skeleton", "cow,sheep,pig");
            case "spawn-reasons" -> List.of("natural", "natural,spawner", "all");
            case "dragon-respawn" -> List.of("off", "30", "120", "1440");
            case "icon" -> List.of("grass_block", "netherrack", "end_stone", "diamond_pickaxe", "map");
            default -> List.of();
        };
    }

    private Properties() {}

    /**
     * @param worldExists checks other world names (links, respawn world)
     * @return null on success, else a lang key ({@code bad-value}, {@code unknown-property}, {@code unknown-world}, ...)
     */
    static String set(WorldSettings w, String key, String raw, Predicate<String> worldExists) {
        String value = raw == null ? "" : raw.strip();
        String lower = value.toLowerCase(Locale.ROOT);
        boolean none = lower.isEmpty() || lower.equals("none") || lower.equals("off") && !key.endsWith("-lock");
        switch (key) {
            case "display-name" -> { if (value.length() > 64) return "bad-value"; w.displayName = value; }
            case "description" -> { if (value.length() > 120) return "bad-value"; w.description = value; }
            case "icon" -> {
                if (none) { w.icon = ""; return null; }
                Material material = Material.matchMaterial(value);
                if (material == null || !material.isItem() || material.isAir()) return "bad-value";
                w.icon = material.name().toLowerCase(Locale.ROOT);
            }
            case "game-mode" -> { String v = none ? "" : lower; if (!WorldSettings.GAME_MODES.contains(v)) return "bad-value"; w.gameMode = v; }
            case "difficulty" -> { String v = none ? "" : lower; if (!WorldSettings.DIFFICULTIES.contains(v)) return "bad-value"; w.difficulty = v; }
            case "pvp", "monsters", "animals", "hunger", "fly", "keep-spawn-loaded", "autoload", "hidden", "permission", "remember-position", "maintenance" -> {
                Boolean b = bool(lower);
                if (b == null) return "bad-value";
                switch (key) {
                    case "pvp" -> w.pvp = b;
                    case "monsters" -> w.monsters = b;
                    case "animals" -> w.animals = b;
                    case "hunger" -> w.hunger = b;
                    case "fly" -> w.fly = b;
                    case "keep-spawn-loaded" -> w.keepSpawnLoaded = b;
                    case "autoload" -> w.autoload = b;
                    case "hidden" -> w.hidden = b;
                    case "permission" -> w.permission = b;
                    case "maintenance" -> w.maintenance = b;
                    default -> w.rememberPosition = b;
                }
            }
            case "template" -> {
                Boolean b = bool(lower);
                if (b == null) return "bad-value";
                // a server world is never read-only (the server saves it), an instance is a copy, not a master
                if (b && (w.serverWorld || w.temporary)) return w.serverWorld ? "server-world" : "template-instance";
                w.template = b;
            }
            case "time-lock" -> { String v = lower.isEmpty() ? "off" : lower; if (!WorldSettings.TIME_LOCKS.contains(v) && WorldSettings.lockTicks(v) < 0) return "bad-value"; w.timeLock = v; }
            case "weather-lock" -> { String v = lower.isEmpty() ? "off" : lower; if (!WorldSettings.WEATHER_LOCKS.contains(v)) return "bad-value"; w.weatherLock = v; }
            case "respawn-world" -> {
                if (none) { w.respawnWorld = ""; return null; }
                if (lower.equals("vanilla")) { w.respawnWorld = "vanilla"; return null; }
                if (!worldExists.test(value)) return "unknown-world";
                w.respawnWorld = value;
            }
            case "nether", "end" -> {
                if (none || lower.equals("auto") && !worldExists.test(value)) {
                    boolean disabled = none && !lower.isEmpty();
                    if (key.equals("nether")) { w.nether = ""; w.netherDisabled = disabled; }
                    else { w.end = ""; w.endDisabled = disabled; }
                    return null;
                }
                if (value.equalsIgnoreCase(w.name) || !worldExists.test(value)) return "unknown-world";
                if (key.equals("nether")) { w.nether = value; w.netherDisabled = false; } else { w.end = value; w.endDisabled = false; }
            }
            case "price" -> {
                try {
                    double price = Double.parseDouble(value.replace(',', '.'));
                    if (!Double.isFinite(price) || price < 0 || price > 1e12) return "bad-value";
                    w.price = price;
                } catch (NumberFormatException bad) { return "bad-value"; }
            }
            case "price-mode" -> { if (!WorldSettings.PRICE_MODES.contains(lower)) return "bad-value"; w.priceMode = lower; }
            case "player-limit" -> {
                try {
                    int limit = none ? 0 : Integer.parseInt(value);
                    if (limit < 0 || limit > 10000) return "bad-value";
                    w.playerLimit = limit;
                } catch (NumberFormatException bad) { return "bad-value"; }
            }
            case "group" -> { if (!WorldSettings.validGroup(lower)) return "bad-group"; w.group = lower; }
            case "reset" -> { ResetSchedule s = ResetSchedule.parse(value); if (s == null) return "bad-reset"; if (w.customHeight() && s.kind() != ResetSchedule.Kind.OFF && !s.text().equals(w.reset) && !w.resetMaintenance) return "reset-maintenance"; if (w.serverWorld && s.kind() != ResetSchedule.Kind.OFF) return "server-world"; w.reset = s.text(); }
            case "reset-seed" -> { if (!lower.equals("same") && !lower.equals("random")) return "bad-value"; w.resetSeed = lower; }
            case "border" -> {
                if (none) { w.border = 0; return null; }
                try {
                    int size = Integer.parseInt(value.replace("_", ""));
                    if (size < 16 || size > 59_999_968) return "bad-value";
                    w.border = size;
                } catch (NumberFormatException bad) { return "bad-value"; }
            }
            case "border-center" -> {
                if (lower.isEmpty() || lower.equals("spawn")) { w.borderCenter = "spawn"; return null; }
                if (BorderEvents.center(value, null) == null) return "bad-value";
                w.borderCenter = value;
            }
            case "border-event" -> { ResetSchedule s = ResetSchedule.parse(value); if (s == null) return "bad-reset"; w.borderEvent = s.text(); }
            case "border-mode" -> { if (!BorderGuard.MODES.contains(lower)) return "bad-value"; w.borderMode = lower; }
            case "portal-ratio" -> {
                if (none || lower.equals("vanilla")) { w.portalRatio = 8; return null; }
                try {
                    double ratio = Double.parseDouble(value.replace(',', '.'));
                    if (!(ratio >= MIN_RATIO && ratio <= MAX_RATIO)) return "bad-value";
                    w.portalRatio = ratio;
                } catch (NumberFormatException bad) { return "bad-value"; }
            }
            case "safe-teleport" -> { Boolean b = bool(lower); if (b == null) return "bad-value"; w.safeTeleport = b; }
            case "teleport-warmup", "teleport-cooldown" -> {
                try {
                    int seconds = none ? 0 : Integer.parseInt(value);
                    if (seconds < 0 || seconds > (key.equals("teleport-warmup") ? 600 : 86400)) return "bad-value";
                    if (key.equals("teleport-warmup")) w.teleportWarmup = seconds; else w.teleportCooldown = seconds;
                } catch (NumberFormatException bad) { return "bad-value"; }
            }
            case "mob-allow" -> { String list = mobList(value); if (list == null) return "bad-value"; w.mobAllow = list; }
            case "spawn-reasons" -> { String list = reasonList(value); if (list == null) return "bad-value"; w.spawnReasons = list; }
            case "end-exit" -> {
                if (none || lower.equals("auto") || lower.equals("vanilla")) { w.endExit = ""; return null; }
                // only an end has an exit portal: on any other world the setting would never be used
                if (w.kind != WorldKind.END) return "end-exit-not-end";
                if (value.equalsIgnoreCase(w.name) || !worldExists.test(value)) return "unknown-world";
                w.endExit = value;
            }
            case "dragon-respawn" -> {
                if (none) { w.dragonRespawn = 0; return null; }
                try {
                    int minutes = Integer.parseInt(value);
                    if (minutes < 0 || minutes > 10080) return "bad-value";
                    w.dragonRespawn = minutes;
                } catch (NumberFormatException bad) { return "bad-value"; }
            }
            case "portal-search" -> {
                if (none || lower.equals("vanilla")) { w.portalSearch = 0; return null; }
                try {
                    int radius = Integer.parseInt(value);
                    if (radius < 0 || radius > 128) return "bad-value";
                    w.portalSearch = radius;
                } catch (NumberFormatException bad) { return "bad-value"; }
            }
            default -> { return "unknown-property"; }
        }
        return null;
    }

    static Boolean bool(String value) {
        return switch (value) {
            case "true", "yes", "on", "1", "ja", "an" -> true;
            case "false", "no", "off", "0", "nein", "aus" -> false;
            default -> null;
        };
    }

    /** Current value as text (for the property list and the settings dialog). */
    static String get(WorldSettings w, String key) {
        return switch (key) {
            case "display-name" -> w.displayName;
            case "description" -> w.description;
            case "icon" -> w.icon;
            case "game-mode" -> w.gameMode.isEmpty() ? "none" : w.gameMode;
            case "difficulty" -> w.difficulty.isEmpty() ? "none" : w.difficulty;
            case "pvp" -> Boolean.toString(w.pvp);
            case "monsters" -> Boolean.toString(w.monsters);
            case "animals" -> Boolean.toString(w.animals);
            case "hunger" -> Boolean.toString(w.hunger);
            case "fly" -> Boolean.toString(w.fly);
            case "keep-spawn-loaded" -> Boolean.toString(w.keepSpawnLoaded);
            case "autoload" -> Boolean.toString(w.autoload);
            case "hidden" -> Boolean.toString(w.hidden);
            case "time-lock" -> w.timeLock;
            case "weather-lock" -> w.weatherLock;
            case "respawn-world" -> w.respawnWorld.isEmpty() ? "none" : w.respawnWorld;
            case "permission" -> Boolean.toString(w.permission);
            case "price" -> String.format(Locale.ROOT, "%.2f", w.price);
            case "price-mode" -> w.priceMode;
            case "player-limit" -> Integer.toString(w.playerLimit);
            case "group" -> w.group;
            case "nether" -> w.netherDisabled ? "off" : w.nether.isEmpty() ? "none" : w.nether;
            case "end" -> w.endDisabled ? "off" : w.end.isEmpty() ? "none" : w.end;
            case "remember-position" -> Boolean.toString(w.rememberPosition);
            case "reset" -> w.reset;
            case "reset-seed" -> w.resetSeed;
            case "border" -> w.border > 0 ? Integer.toString(w.border) : "off";
            case "border-center" -> w.borderCenter;
            case "border-event" -> w.borderEvent;
            case "border-mode" -> w.borderMode;
            case "portal-ratio" -> w.portalRatio == Math.rint(w.portalRatio) ? Long.toString((long) w.portalRatio) : Double.toString(w.portalRatio);
            case "portal-search" -> w.portalSearch > 0 ? Integer.toString(w.portalSearch) : "vanilla";
            case "end-exit" -> w.endExit.isEmpty() ? "none" : w.endExit;
            case "safe-teleport" -> Boolean.toString(w.safeTeleport);
            case "teleport-warmup" -> Integer.toString(w.teleportWarmup);
            case "teleport-cooldown" -> Integer.toString(w.teleportCooldown);
            case "mob-allow" -> w.mobAllow.isEmpty() ? "all" : w.mobAllow;
            case "spawn-reasons" -> w.spawnReasons.isEmpty() ? "natural" : w.spawnReasons;
            case "dragon-respawn" -> w.dragonRespawn > 0 ? Integer.toString(w.dragonRespawn) : "off";
            case "maintenance" -> Boolean.toString(w.maintenance);
            case "template" -> Boolean.toString(w.template);
            default -> "";
        };
    }
}
