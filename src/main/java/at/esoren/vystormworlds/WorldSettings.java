package at.esoren.vystormworlds;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import org.bukkit.configuration.ConfigurationSection;

/**
 * Everything Vystorm Worlds knows about one world; one entry in worlds.yml. Mutable, server thread only. Invalid values
 * in the file fall back to defaults and are reported through {@link #problems}.
 */
final class WorldSettings {
    static final Pattern NAME = Pattern.compile("[A-Za-z0-9_\\-]{1,40}");
    static final Pattern GROUP = Pattern.compile("[a-z0-9_\\-]{1,32}");
    static final List<String> GAME_MODES = List.of("", "survival", "creative", "adventure", "spectator");
    static final List<String> DIFFICULTIES = List.of("", "peaceful", "easy", "normal", "hard");
    static final List<String> TIME_LOCKS = List.of("off", "day", "noon", "sunset", "night", "midnight");
    static final List<String> WEATHER_LOCKS = List.of("off", "clear", "rain", "thunder");
    static final List<String> PRICE_MODES = List.of("once", "every-visit");

    record Spawn(double x, double y, double z, float yaw, float pitch) {
        String text() { return String.format(Locale.ROOT, "%.2f %.2f %.2f %.1f %.1f", x, y, z, yaw, pitch); }

        static Spawn parse(String raw) {
            if (raw == null || raw.isBlank()) return null;
            String[] p = raw.strip().split("[ ,;]+");
            if (p.length < 3) throw new IllegalArgumentException("spawn needs x y z");
            double x = Double.parseDouble(p[0]), y = Double.parseDouble(p[1]), z = Double.parseDouble(p[2]);
            if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)) throw new IllegalArgumentException("spawn not finite");
            return new Spawn(x, y, z, p.length > 3 ? Float.parseFloat(p[3]) : 0f, p.length > 4 ? Float.parseFloat(p[4]) : 0f);
        }
    }

    final String name;
    String displayName = "";
    String description = "";
    String icon = "";
    WorldKind kind = WorldKind.NORMAL;
    Long seed;
    String generation = "";
    GeneratorSpec generator = GeneratorSpec.NONE;
    String biomeProvider = "";
    boolean structures = true;
    boolean autoload = true;
    boolean serverWorld;
    boolean hidden;
    Spawn spawn;
    String gameMode = "";
    String difficulty = "";
    boolean pvp = true, monsters = true, animals = true, hunger = true, fly, keepSpawnLoaded;
    /**
     * 1.26.0: teleports into this world search a safe spot (false = exactly on the target, e.g. the stored spawn);
     * seconds of warmup and cooldown for teleports players start here; which mobs may spawn ("" = all) and for which
     * spawn reasons the mob rules count ("" = natural spawning as before).
     */
    boolean safeTeleport = true;
    int teleportWarmup, teleportCooldown;
    String mobAllow = "", spawnReasons = "";
    String timeLock = "off";
    String weatherLock = "off";
    String respawnWorld = "";
    boolean permission;
    double price;
    String priceMode = "once";
    int playerLimit;
    String group = "default";
    String nether = "", end = "";
    boolean netherDisabled, endDisabled;
    boolean rememberPosition = true;
    /** Automatic reset schedule ({@link ResetSchedule}), "off" = none; seed for it: "same" or "random". */
    String reset = "off", resetSeed = "same";
    boolean resetMaintenance;
    /** Locked for maintenance (1.25.0): only players with vystormworlds.maintenance may enter or stay. */
    boolean maintenance;
    /**
     * 1.26.0 template worlds: a read-only master (no saving, no block changes outside admin edit mode) that instances
     * and resets are copied from. {@code instanceOf}: the template a world was copied from ({@code /worlds reset} goes
     * back to it); {@code temporary}: an instance that is deleted when it is empty or its time is up.
     */
    boolean template, temporary;
    String instanceOf = "";
    /** 1.26.0: the plugin that manages this world (instances of Arena/Minigames); Worlds leaves its life cycle to it. */
    String managedBy = "";
    /** World border size in blocks (0 = leave the border alone), its centre ("spawn" or "x z") and the shrinking event schedule. */
    int border;
    String borderCenter = "spawn", borderEvent = "off";
    /**
     * 1.26.0, on an overworld: blocks in it per block of its nether (vanilla 8) and how far the server looks for an
     * existing exit portal (0 = vanilla). Several overworlds may share one nether or end; each keeps its own ratio.
     */
    double portalRatio = 8;
    /** 1.26.0, on an end: minutes until a killed dragon comes back (0 = never) and where the exit portal leads ("" = as before). */
    int dragonRespawn;
    String endExit = "";
    int portalSearch;
    /** 1.26.0: how players who got outside the border come back: push, mirror or wrap ({@link BorderGuard}). */
    String borderMode = "push";
    /** Custom build height (data pack dimension type); null = vanilla height. Only set when the world is created. */
    Integer minY, height;
    /** Other generators in parts of this world; empty for almost every world. */
    at.esoren.vystormworlds.zones.ZoneSet zones = at.esoren.vystormworlds.zones.ZoneSet.NONE;
    final List<String> problems = new ArrayList<>();

    WorldSettings(String name) {
        if (name == null || !NAME.matcher(name).matches()) throw new IllegalArgumentException("invalid world name: " + name);
        this.name = name;
    }

    /** Worlds with a custom build height are created by the server from the Vystorm Worlds data pack. */
    boolean customHeight() { return minY != null && height != null; }

    /**
     * 1.25.0 (Folia): a world with the vanilla height that the server makes from the Vystorm Worlds data pack while it
     * starts ({@code vystormworlds:<name>}), because Folia cannot create worlds while it runs.
     */
    boolean datapack;

    /** Whether the server makes this world from the Vystorm Worlds data pack (custom height or {@link #datapack}). */
    boolean packWorld() { return customHeight() || datapack; }

    static boolean validName(String name) { return name != null && NAME.matcher(name).matches(); }

    static boolean validGroup(String group) { return group != null && GROUP.matcher(group).matches(); }

    /** The configured display name (MiniMessage) or the world name. */
    String title() { return displayName.isBlank() ? name : displayName; }

    // ------------------------------------------------------------------ yaml

    void write(ConfigurationSection s) {
        s.set("display-name", displayName);
        s.set("description", description);
        s.set("icon", icon);
        s.set("type", kind.id());
        s.set("generation", generation.isEmpty() ? null : generation);
        s.set("seed", seed == null ? "" : seed.toString());
        s.set("generator", generator.toString());
        s.set("biome-provider", biomeProvider);
        s.set("structures", structures);
        s.set("autoload", autoload);
        s.set("server-world", serverWorld);
        s.set("hidden", hidden);
        s.set("spawn", spawn == null ? "" : spawn.text());
        s.set("game-mode", gameMode);
        s.set("difficulty", difficulty);
        s.set("pvp", pvp);
        s.set("monsters", monsters);
        s.set("animals", animals);
        s.set("hunger", hunger);
        s.set("fly", fly);
        s.set("keep-spawn-loaded", keepSpawnLoaded);
        s.set("teleport.safe", safeTeleport ? null : false);
        s.set("teleport.warmup", teleportWarmup > 0 ? teleportWarmup : null);
        s.set("teleport.cooldown", teleportCooldown > 0 ? teleportCooldown : null);
        s.set("mobs.allow", mobAllow.isEmpty() ? null : mobAllow);
        s.set("mobs.spawn-reasons", spawnReasons.isEmpty() ? null : spawnReasons);
        s.set("time-lock", timeLock);
        s.set("weather-lock", weatherLock);
        s.set("respawn-world", respawnWorld);
        s.set("entry.permission", permission);
        s.set("entry.price", price);
        s.set("entry.price-mode", priceMode);
        s.set("entry.player-limit", playerLimit);
        s.set("group", group);
        s.set("links.nether-disabled", netherDisabled ? true : null);
        s.set("links.end-disabled", endDisabled ? true : null);
        s.set("links.nether", nether);
        s.set("links.end", end);
        s.set("links.ratio", portalRatio == 8 ? null : portalRatio);
        s.set("links.search-radius", portalSearch > 0 ? portalSearch : null);
        s.set("end.dragon-respawn", dragonRespawn > 0 ? dragonRespawn : null);
        s.set("end.exit", endExit.isEmpty() ? null : endExit);
        s.set("remember-position", rememberPosition);
        s.set("maintenance", maintenance ? true : null);
        s.set("template", template ? true : null);
        s.set("instance.of", instanceOf.isEmpty() ? null : instanceOf);
        s.set("instance.temporary", temporary ? true : null);
        s.set("managed-by", managedBy.isEmpty() ? null : managedBy);
        s.set("reset.maintenance-window", resetMaintenance ? true : null);
        s.set("reset.schedule", reset.equals("off") ? null : reset);
        s.set("reset.seed", reset.equals("off") ? null : resetSeed);
        s.set("border.size", border > 0 ? border : null);
        s.set("border.center", border > 0 && !borderCenter.equals("spawn") ? borderCenter : null);
        s.set("border.event", border > 0 && !borderEvent.equals("off") ? borderEvent : null);
        s.set("border.mode", border > 0 && !borderMode.equals("push") ? borderMode : null);
        s.set("build-height", null);
        s.set("datapack", datapack ? true : null);
        zones.write(s);
        if (customHeight()) { s.set("build-height.min-y", minY); s.set("build-height.height", height); }
    }

    static WorldSettings read(String name, ConfigurationSection s) {
        WorldSettings w = new WorldSettings(name);
        if (s == null) return w;
        for (String key : List.of("entry", "links", "border", "build-height", "reset"))
            if (s.contains(key) && !s.isConfigurationSection(key)) w.problems.add(key + ": expected a mapping");
        for (String key : List.of("structures", "autoload", "server-world", "hidden", "pvp", "monsters", "animals",
                "hunger", "fly", "keep-spawn-loaded", "entry.permission", "remember-position", "links.nether-disabled", "links.end-disabled", "reset.maintenance-window", "maintenance", "template", "instance.temporary", "datapack"))
            if (s.contains(key) && !s.isBoolean(key)) w.problems.add(key + ": expected true or false");
        for (String key : List.of("entry.player-limit", "border.size"))
            if (s.contains(key) && !s.isInt(key)) w.problems.add(key + ": expected an integer");
        if (s.contains("entry.price") && !(s.get("entry.price") instanceof Number)) w.problems.add("entry.price: expected a number");
        w.displayName = s.getString("display-name", "");
        w.description = s.getString("description", "");
        w.icon = s.getString("icon", "");
        WorldKind kind = WorldKind.parse(s.getString("type", "normal"));
        if (kind == null) w.problems.add("type: " + s.getString("type"));
        else w.kind = kind;
        w.generation = s.getString("generation", "");
        String seed = s.getString("seed", "");
        if (seed != null && !seed.isBlank()) {
            try { w.seed = Long.parseLong(seed.strip()); } catch (NumberFormatException bad) { w.problems.add("seed: " + seed); }
        }
        try { w.generator = GeneratorSpec.parse(s.getString("generator", "")); }
        catch (IllegalArgumentException bad) {
            // never drop a generator silently: keep the raw text so the world is refused instead of loaded as vanilla
            w.generator = new GeneratorSpec(GeneratorSpec.Type.PLUGIN, "<invalid>", s.getString("generator", ""));
            w.problems.add("generator: " + bad.getMessage());
        }
        w.biomeProvider = s.getString("biome-provider", "");
        w.zones = at.esoren.vystormworlds.zones.ZoneSet.read(s, w.problems);
        w.structures = s.getBoolean("structures", true);
        w.autoload = s.getBoolean("autoload", true);
        w.serverWorld = s.getBoolean("server-world", false);
        w.hidden = s.getBoolean("hidden", false);
        w.datapack = s.getBoolean("datapack", false);
        try { w.spawn = Spawn.parse(s.getString("spawn", "")); } catch (RuntimeException bad) { w.problems.add("spawn: " + s.getString("spawn")); }
        w.gameMode = choice(w, "game-mode", s.getString("game-mode", ""), GAME_MODES, "");
        w.difficulty = choice(w, "difficulty", s.getString("difficulty", ""), DIFFICULTIES, "");
        w.pvp = s.getBoolean("pvp", true);
        w.monsters = s.getBoolean("monsters", true);
        w.animals = s.getBoolean("animals", true);
        w.hunger = s.getBoolean("hunger", true);
        w.fly = s.getBoolean("fly", false);
        w.keepSpawnLoaded = s.getBoolean("keep-spawn-loaded", false);
        w.safeTeleport = s.getBoolean("teleport.safe", true);
        int warmup = s.getInt("teleport.warmup", 0), cooldown = s.getInt("teleport.cooldown", 0);
        if (warmup < 0 || warmup > 600) w.problems.add("teleport.warmup: " + warmup); else w.teleportWarmup = warmup;
        if (cooldown < 0 || cooldown > 86400) w.problems.add("teleport.cooldown: " + cooldown); else w.teleportCooldown = cooldown;
        String allow = Properties.mobList(s.getString("mobs.allow", ""));
        if (allow == null) w.problems.add("mobs.allow: " + s.getString("mobs.allow")); else w.mobAllow = allow;
        String reasons = Properties.reasonList(s.getString("mobs.spawn-reasons", ""));
        if (reasons == null) w.problems.add("mobs.spawn-reasons: " + s.getString("mobs.spawn-reasons")); else w.spawnReasons = reasons;
        w.timeLock = timeLock(w, s.getString("time-lock", "off"));
        w.weatherLock = choice(w, "weather-lock", s.getString("weather-lock", "off"), WEATHER_LOCKS, "off");
        w.respawnWorld = s.getString("respawn-world", "");
        w.permission = s.getBoolean("entry.permission", false);
        double price = s.getDouble("entry.price", 0);
        if (!Double.isFinite(price) || price < 0) { w.problems.add("entry.price: " + price); price = 0; }
        w.price = price;
        w.priceMode = choice(w, "entry.price-mode", s.getString("entry.price-mode", "once"), PRICE_MODES, "once");
        w.playerLimit = Math.max(0, s.getInt("entry.player-limit", 0));
        if (s.getInt("entry.player-limit") < 0) w.problems.add("entry.player-limit: expected a nonnegative limit");
        String group = s.getString("group", "default");
        if (validGroup(group)) w.group = group;
        else w.problems.add("group: " + group);
        w.netherDisabled = s.getBoolean("links.nether-disabled");
        w.endDisabled = s.getBoolean("links.end-disabled");
        w.nether = s.getString("links.nether", "");
        w.end = s.getString("links.end", "");
        double ratio = s.getDouble("links.ratio", 8);
        if (!(ratio >= Properties.MIN_RATIO && ratio <= Properties.MAX_RATIO)) w.problems.add("links.ratio: " + s.get("links.ratio")); else w.portalRatio = ratio;
        int dragon = s.getInt("end.dragon-respawn", 0);
        if (dragon < 0 || dragon > 10080) w.problems.add("end.dragon-respawn: " + dragon); else w.dragonRespawn = dragon;
        w.endExit = s.getString("end.exit", "");
        int search = s.getInt("links.search-radius", 0);
        if (search < 0 || search > 128) w.problems.add("links.search-radius: " + search); else w.portalSearch = search;
        w.rememberPosition = s.getBoolean("remember-position", true);
        w.maintenance = s.getBoolean("maintenance", false);
        w.template = s.getBoolean("template", false);
        w.temporary = s.getBoolean("instance.temporary", false);
        String of = s.getString("instance.of", "");
        if (of.isEmpty() || validName(of)) w.instanceOf = of; else w.problems.add("instance.of: " + of);
        w.managedBy = s.getString("managed-by", "");
        w.resetMaintenance = s.getBoolean("reset.maintenance-window");
        ResetSchedule schedule = ResetSchedule.parse(s.getString("reset.schedule", "off"));
        if (schedule == null) w.problems.add("reset.schedule: " + s.getString("reset.schedule"));
        else w.reset = schedule.text();
        String resetSeedText = s.getString("reset.seed", "same");
        if (!"random".equalsIgnoreCase(resetSeedText) && !"same".equalsIgnoreCase(resetSeedText)) w.problems.add("reset.seed: " + resetSeedText);
        w.resetSeed = "random".equalsIgnoreCase(resetSeedText) ? "random" : "same";
        int borderSize = s.getInt("border.size", 0);
        if (borderSize != 0 && (borderSize < 16 || borderSize > 59_999_968)) w.problems.add("border.size: " + borderSize); else w.border = borderSize;
        String center = s.getString("border.center", "spawn");
        if (BorderEvents.center(center, null) == null) w.problems.add("border.center: " + center); else w.borderCenter = center.strip().equalsIgnoreCase("spawn") ? "spawn" : center.strip();
        ResetSchedule borderSchedule = ResetSchedule.parse(s.getString("border.event", "off"));
        if (borderSchedule == null) w.problems.add("border.event: " + s.getString("border.event")); else w.borderEvent = borderSchedule.text();
        String borderMode = s.getString("border.mode", "push").strip().toLowerCase(Locale.ROOT);
        if (!BorderGuard.MODES.contains(borderMode)) w.problems.add("border.mode: " + borderMode); else w.borderMode = borderMode;
        if (s.isInt("build-height.min-y") && s.isInt("build-height.height")) { w.minY = s.getInt("build-height.min-y"); w.height = s.getInt("build-height.height"); }
        else if (s.contains("build-height")) w.problems.add("build-height: needs min-y and height");
        return w;
    }

    private static String choice(WorldSettings w, String key, String value, List<String> allowed, String fallback) {
        String v = value == null ? "" : value.strip().toLowerCase(Locale.ROOT);
        if (allowed.contains(v)) return v;
        w.problems.add(key + ": " + value);
        return fallback;
    }

    private static String timeLock(WorldSettings w, String value) {
        String v = value == null ? "off" : value.strip().toLowerCase(Locale.ROOT);
        if (TIME_LOCKS.contains(v) || lockTicks(v) >= 0) return v;
        w.problems.add("time-lock: " + value);
        return "off";
    }

    /** Ticks for a time lock ({@code day}, {@code night}, ... or a number 0-23999); -1 = no lock / invalid. */
    static long lockTicks(String lock) {
        if (lock == null) return -1;
        return switch (lock) {
            case "day" -> 1000;
            case "noon" -> 6000;
            case "sunset" -> 12000;
            case "night" -> 13000;
            case "midnight" -> 18000;
            case "off", "" -> -1;
            default -> {
                try {
                    long t = Long.parseLong(lock);
                    yield t >= 0 && t < 24000 ? t : -1;
                } catch (NumberFormatException bad) { yield -1; }
            }
        };
    }

    /** Next value in a list of options (for menu buttons that cycle). */
    static String next(List<String> options, String current) {
        int index = options.indexOf(current);
        return options.get((index + 1) % options.size());
    }
}
