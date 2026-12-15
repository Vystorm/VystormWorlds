package at.esoren.vystormworlds;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

/**
 * Reads what Multiverse (Core, NetherPortals, Inventories) and PerWorldInventory left in the plugins folder and turns it
 * into Vystorm Worlds settings (1.25.0). Pure: it only reads files and never changes anything; {@link MigrationRunner}
 * applies the plan on the server.
 *
 * <p>Formats read: Multiverse-Core 4 ({@code worlds:} with {@code ==: MVWorld} entries and text values) and 5 (one
 * section per world with kebab-case keys, environment and seed under {@code read-only}, checked against the public
 * Multiverse sources 2026-12-14), Multiverse-NetherPortals {@code links.yml} (5.1+) and {@code worlds.<w>.portalgoesto.NETHER|ENDER},
 * Multiverse-Inventories and PerWorldInventory {@code groups.<g>.worlds}. Worlds that an inventory plugin left without a
 * group kept their own inventory there, so they get a group of their own here too.</p>
 */
final class MultiverseImport {
    /** Path separator for the files read here: world names may contain dots, never slashes. */
    static final char SEP = '/';
    static final String CORE = "Multiverse-Core", PORTALS = "Multiverse-NetherPortals", INVENTORIES = "Multiverse-Inventories", PWI = "PerWorldInventory";

    /** Something that does not carry over: a language key ({@code mv-note-*}) and its values {@code {a} {b} {c}}. */
    record Note(String key, List<String> args) {
        Object[] placeholders() {
            List<Object> out = new ArrayList<>();
            String[] names = {"a", "b", "c"};
            for (int i = 0; i < args.size() && i < names.length; i++) { out.add(names[i]); out.add(args.get(i)); }
            return out.toArray();
        }
    }

    static Note note(String key, Object... args) {
        List<String> values = new ArrayList<>();
        for (Object a : args) values.add(String.valueOf(a));
        return new Note(key, List.copyOf(values));
    }

    /** One world of the Multiverse list. {@code fields} names the Worlds properties that came from Multiverse. */
    record WorldPlan(String name, WorldSettings settings, Set<String> fields, List<Note> notes) {}

    /**
     * An inventory profile file of Multiverse-Inventories: group (as in Worlds), the file name without .json (Multiverse
     * names the files by player name), the file, and the world when it came from {@code worlds/<world>/} (null for
     * {@code groups/<group>/}).
     */
    record ProfileFile(String group, String owner, Path file, String world) {
        ProfileFile(String group, String owner, Path file) { this(group, owner, file, null); }
    }

    /**
     * @param groupOf  world name (lower case) to its inventory group in Worlds; empty when no inventory plugin was found
     * @param sources  the files that were read
     * @param notes    things that do not carry over, one line each
     */
    record Plan(List<WorldPlan> worlds, Map<String, String> groupOf, List<ProfileFile> profiles, List<String> sources, List<Note> notes) {
        boolean empty() { return worlds.isEmpty() && groupOf.isEmpty() && profiles.isEmpty(); }

        WorldPlan world(String name) {
            for (WorldPlan w : worlds) if (w.name().equalsIgnoreCase(name)) return w;
            return null;
        }

        List<String> groups() { return groupOf.values().stream().distinct().sorted().toList(); }
    }

    private MultiverseImport() {}

    /** Whether any of the known plugin folders holds something to import. */
    static boolean present(Path plugins) {
        return Files.isRegularFile(plugins.resolve(CORE).resolve("worlds.yml")) || Files.isRegularFile(plugins.resolve(INVENTORIES).resolve("groups.yml"))
                || Files.isRegularFile(plugins.resolve(PORTALS).resolve("links.yml"))
                || Files.isRegularFile(plugins.resolve(PWI).resolve("worlds.yml"));
    }

    static Plan read(Path plugins) { return read(plugins, "world"); }

    /**
     * @param levelName the server's main world (level-name): Multiverse 5.7+ writes the vanilla worlds as
     *                  {@code minecraft:overworld}, {@code minecraft:the_nether} and {@code minecraft:the_end}
     */
    static Plan read(Path plugins, String levelName) {
        List<WorldPlan> worlds = new ArrayList<>();
        List<String> sources = new ArrayList<>();
        List<Note> notes = new ArrayList<>();
        Path coreWorlds = plugins.resolve(CORE).resolve("worlds.yml");
        YamlConfiguration core = yaml(coreWorlds, notes);
        if (core != null) {
            sources.add(CORE + "/worlds.yml");
            boolean access = enforceAccess(yaml(plugins.resolve(CORE).resolve("config.yml"), notes));
            for (Map.Entry<String, ConfigurationSection> entry : worldSections(core, levelName).entrySet()) {
                String name = entry.getKey();
                if (!WorldSettings.validName(name)) { notes.add(note("mv-note-name", name)); continue; }
                worlds.add(world(name, entry.getValue(), access));
            }
        }
        // NetherPortals 5.1+ keeps the links in links.yml (one section per world, keys nether/end); older ones in config.yml
        Map<String, String[]> portalLinks = new LinkedHashMap<>();
        YamlConfiguration portals = yaml(plugins.resolve(PORTALS).resolve("config.yml"), notes);
        if (portals != null && portals.isConfigurationSection("worlds")) {
            sources.add(PORTALS + "/config.yml");
            legacyLinks(portals.getConfigurationSection("worlds"), "", levelName, portalLinks);
        }
        YamlConfiguration linksFile = yaml(plugins.resolve(PORTALS).resolve("links.yml"), notes);
        if (linksFile != null) {
            sources.add(PORTALS + "/links.yml");
            for (String key : linksFile.getKeys(false)) {
                ConfigurationSection s = linksFile.getConfigurationSection(key);
                if (s == null) continue;
                String nether = worldName(text(s.get("nether")), levelName), end = worldName(text(s.get("end")), levelName);
                if (!nether.isEmpty() || !end.isEmpty()) portalLinks.put(worldName(key, levelName), new String[] {nether, end});
            }
        }
        if (!portalLinks.isEmpty()) links(portalLinks, worlds, notes);
        Map<String, String> groupOf = new LinkedHashMap<>();
        YamlConfiguration inventories = yaml(plugins.resolve(INVENTORIES).resolve("groups.yml"), notes);
        if (inventories != null) {
            sources.add(INVENTORIES + "/groups.yml");
            groups(inventories, INVENTORIES, groupOf, notes, levelName);
        } else {
            // very old Multiverse-Inventories kept the groups in its config.yml (moved to groups.yml on its next start)
            YamlConfiguration oldConfig = yaml(plugins.resolve(INVENTORIES).resolve("config.yml"), notes);
            if (oldConfig != null && oldConfig.isConfigurationSection("groups")) {
                sources.add(INVENTORIES + "/config.yml");
                groups(oldConfig, INVENTORIES, groupOf, notes, levelName);
            }
        }
        YamlConfiguration pwi = yaml(plugins.resolve(PWI).resolve("worlds.yml"), notes);
        if (pwi != null) {
            sources.add(PWI + "/worlds.yml");
            if (!groupOf.isEmpty()) notes.add(note("mv-note-pwi-ignored"));
            else groups(pwi, PWI, groupOf, notes, levelName);
        }
        if (!groupOf.isEmpty()) {
            // a world an inventory plugin left without a group kept its own inventory: give it a group of its own
            for (WorldPlan w : worlds) groupOf.computeIfAbsent(w.name().toLowerCase(Locale.ROOT), n -> group(w.name()));
            for (WorldPlan w : worlds) {
                w.settings().group = groupOf.get(w.name().toLowerCase(Locale.ROOT));
                w.fields().add("group");
            }
        }
        List<ProfileFile> profiles = new ArrayList<>(profiles(plugins.resolve(INVENTORIES).resolve("groups"), Map.of(), false));
        // a world outside every group kept its profiles under worlds/<world>/ and has a group of its own now
        profiles.addAll(profiles(plugins.resolve(INVENTORIES).resolve("worlds"), groupOf, true));
        if (!profiles.isEmpty()) sources.add(INVENTORIES + " player profiles (" + profiles.size() + ")");
        if (Files.isDirectory(plugins.resolve(PWI).resolve("data"))) notes.add(note("mv-note-pwi-data"));
        return new Plan(List.copyOf(worlds), Map.copyOf(groupOf), List.copyOf(profiles), List.copyOf(sources), List.copyOf(notes));
    }

    // ------------------------------------------------------------------ Multiverse-Core

    /** Multiverse 4 writes {@code ==: MVWorld} type tags that only Multiverse can read: they are dropped before parsing. */
    static YamlConfiguration yaml(Path file, List<Note> notes) {
        if (!Files.isRegularFile(file)) return null;
        try {
            StringBuilder text = new StringBuilder();
            for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) if (!line.strip().startsWith("==:")) text.append(line).append('\n');
            YamlConfiguration yaml = new YamlConfiguration();
            yaml.options().pathSeparator(SEP);   // world names may contain dots
            yaml.loadFromString(text.toString());
            return yaml;
        } catch (IOException | InvalidConfigurationException | RuntimeException broken) {
            notes.add(note("mv-note-unreadable", file.getParent().getFileName() + "/" + file.getFileName(), String.valueOf(broken.getMessage())));
            return null;
        }
    }

    /**
     * World name to its section. Multiverse 4: {@code worlds.<name>}, where a name with dots was written as nested
     * sections ({@code worlds.my.world}). Multiverse 5: one section per world at the top, dots written as {@code [dot]};
     * 5.7+ may use world keys ({@code minecraft:overworld}, {@code myplugin:arena}) instead of names.
     */
    static Map<String, ConfigurationSection> worldSections(YamlConfiguration yaml, String levelName) {
        Map<String, ConfigurationSection> out = new LinkedHashMap<>();
        if (yaml.isConfigurationSection("worlds") && !isWorld(yaml.getConfigurationSection("worlds"))) {
            nested(yaml.getConfigurationSection("worlds"), "", out);
            if (!out.isEmpty()) return out;
        }
        for (String key : yaml.getKeys(false)) {
            ConfigurationSection s = yaml.getConfigurationSection(key);
            if (s != null && isWorld(s)) out.put(worldName(key, levelName), s);
        }
        return out;
    }

    static Map<String, ConfigurationSection> worldSections(YamlConfiguration yaml) { return worldSections(yaml, "world"); }

    /** Multiverse 4 world sections, following nested sections of names with dots. */
    private static void nested(ConfigurationSection section, String prefix, Map<String, ConfigurationSection> out) {
        for (String key : section.getKeys(false)) {
            ConfigurationSection child = section.getConfigurationSection(key);
            if (child == null) continue;
            if (isWorld(child)) out.put(prefix + key, child);
            else if (prefix.length() < 200) nested(child, prefix + key + ".", out);
        }
    }

    private static boolean isWorld(ConfigurationSection s) {
        return s.contains("environment") || s.contains("seed") || s.contains("generator") || s.isConfigurationSection("read-only");
    }

    /**
     * The world (folder) name Multiverse means by a key in its files: {@code [dot]} is a dot, {@code minecraft:overworld}
     * / {@code the_nether} / {@code the_end} are the level-name worlds, {@code minecraft:x} is {@code x} and
     * {@code ns:x} is {@code ns_x} (as Multiverse-Core 5.7 maps them).
     */
    static String worldName(String key, String levelName) {
        if (key == null) return "";
        String name = key.strip().replace("[dot]", ".");
        int colon = name.indexOf(':');
        if (colon <= 0) return name;
        String namespace = name.substring(0, colon), path = name.substring(colon + 1);
        if (!namespace.equals("minecraft")) return namespace + "_" + path;
        return switch (path) {
            case "overworld" -> levelName;
            case "the_nether" -> levelName + "_nether";
            case "the_end" -> levelName + "_the_end";
            default -> path;
        };
    }

    static boolean enforceAccess(YamlConfiguration config) {
        if (config == null) return false;
        for (String key : config.getKeys(true)) {
            String last = key.substring(key.lastIndexOf(SEP) + 1).toLowerCase(Locale.ROOT);
            if ((last.equals("enforceaccess") || last.equals("enforce-access")) && bool(config.get(key), false)) return true;
        }
        return false;
    }

    /** The value of the first key that exists (Multiverse 4 camelCase or 5 kebab-case). */
    private static Object value(ConfigurationSection s, String... keys) {
        for (String key : keys) if (s.contains(key)) return s.get(key);
        return null;
    }

    static boolean bool(Object raw, boolean fallback) {
        if (raw instanceof Boolean b) return b;
        if (raw == null) return fallback;
        String text = raw.toString().strip().toLowerCase(Locale.ROOT);
        return text.equals("true") ? true : text.equals("false") ? false : fallback;
    }

    static double number(Object raw, double fallback) {
        if (raw instanceof Number n) return n.doubleValue();
        if (raw == null) return fallback;
        try { return Double.parseDouble(raw.toString().strip()); } catch (NumberFormatException bad) { return fallback; }
    }

    private static String text(Object raw) {
        if (raw == null) return "";
        String text = raw.toString().strip();
        return text.equalsIgnoreCase("null") ? "" : text;
    }

    static WorldPlan world(String name, ConfigurationSection s, boolean enforceAccess) {
        WorldSettings w = new WorldSettings(name);
        Set<String> fields = new LinkedHashSet<>();
        List<Note> notes = new ArrayList<>();
        String environment = text(value(s, "environment", "read-only/environment")).toUpperCase(Locale.ROOT);
        w.kind = switch (environment) {
            case "NETHER" -> WorldKind.NETHER;
            case "THE_END", "END" -> WorldKind.END;
            default -> WorldKind.NORMAL;
        };
        String seed = text(value(s, "seed", "read-only/seed"));
        if (seed.equals(String.valueOf(Long.MIN_VALUE))) seed = "";   // Multiverse 5: "no seed known"
        if (!seed.isEmpty()) {
            try { w.seed = Long.parseLong(seed); fields.add("seed"); } catch (NumberFormatException bad) { notes.add(note("mv-note-seed", name, seed)); }
        }
        String generator = text(value(s, "generator"));
        if (!generator.isEmpty()) {
            try { w.generator = GeneratorSpec.parse(generator); fields.add("generator"); }
            catch (IllegalArgumentException bad) { notes.add(note("mv-note-generator", name, generator)); }
        }
        String alias = text(value(s, "alias"));
        String color = text(value(s, "color")).toUpperCase(Locale.ROOT);
        String shown = legacyToMini((color.isEmpty() || color.equals("WHITE") ? "" : "<" + color.toLowerCase(Locale.ROOT) + ">") + (alias.isEmpty() ? (color.isEmpty() || color.equals("WHITE") ? "" : name) : alias));
        if (!shown.isEmpty() && shown.length() <= 64) { w.displayName = shown; fields.add("display-name"); }
        else if (shown.length() > 64) notes.add(note("mv-note-alias", name));
        flag(s, fields, "hidden", v -> w.hidden = v, "hidden");
        flag(s, fields, "pvp", v -> w.pvp = v, "pvp");
        flag(s, fields, "hunger", v -> w.hunger = v, "hunger");
        flag(s, fields, "keep-spawn-loaded", v -> w.keepSpawnLoaded = v, "keepSpawnInMemory", "keep-spawn-in-memory");
        flag(s, fields, "autoload", v -> w.autoload = v, "autoLoad", "auto-load");
        flag(s, fields, "animals", v -> w.animals = v, "spawning/animals/spawn", "spawning/animal/spawn");
        flag(s, fields, "monsters", v -> w.monsters = v, "spawning/monsters/spawn", "spawning/monster/spawn");
        String difficulty = text(value(s, "difficulty")).toLowerCase(Locale.ROOT);
        if (WorldSettings.DIFFICULTIES.contains(difficulty) && !difficulty.isEmpty()) { w.difficulty = difficulty; fields.add("difficulty"); }
        String mode = text(value(s, "gameMode", "gamemode", "game-mode")).toLowerCase(Locale.ROOT);
        if (WorldSettings.GAME_MODES.contains(mode) && !mode.isEmpty()) { w.gameMode = mode; fields.add("game-mode"); }
        String respawn = text(value(s, "respawnWorld", "respawn-world"));
        if (!respawn.isEmpty() && !respawn.equalsIgnoreCase(name)) { w.respawnWorld = respawn; fields.add("respawn-world"); }
        int limit = (int) number(value(s, "playerLimit", "player-limit"), -1);
        if (limit > 0) { w.playerLimit = Math.min(limit, 10000); fields.add("player-limit"); }
        if (!bool(value(s, "allowWeather", "allow-weather"), true)) { w.weatherLock = "clear"; fields.add("weather-lock"); }
        fee(s, w, fields, notes);
        spawn(s, w, fields);
        if (enforceAccess) { w.permission = true; fields.add("permission"); }
        double scale = number(value(s, "scale"), w.kind == WorldKind.NETHER ? 8 : 1);
        if (scale != (w.kind == WorldKind.NETHER ? 8 : 1)) notes.add(note("mv-note-scale", name, scale));
        String portalForm = text(value(s, "portalForm", "portal-form")).toUpperCase(Locale.ROOT);
        if (!portalForm.isEmpty() && !portalForm.equals("ALL")) notes.add(note("mv-note-portal-form", name, portalForm));
        if (!bool(value(s, "bedRespawn", "bed-respawn"), true)) notes.add(note("mv-note-bed", name));
        if (!bool(value(s, "allowFlight", "allow-flight"), true)) notes.add(note("mv-note-flight", name));
        Object blacklist = value(s, "worldBlacklist", "world-blacklist");
        if (blacklist instanceof List<?> list && !list.isEmpty()) notes.add(note("mv-note-blacklist", name, list));
        if (!bool(value(s, "autoHeal", "auto-heal"), true)) notes.add(note("mv-note-heal", name));
        return new WorldPlan(name, w, fields, notes);
    }

    private interface Flag { void set(boolean value); }

    private static void flag(ConfigurationSection s, Set<String> fields, String property, Flag flag, String... keys) {
        Object raw = value(s, keys);
        if (raw == null) return;
        String text = raw.toString().strip().toLowerCase(Locale.ROOT);
        if (!text.equals("true") && !text.equals("false")) return;
        flag.set(text.equals("true"));
        fields.add(property);
    }

    /** Multiverse charges on every entry; only money (Vault) carries over, item fees are noted. */
    private static void fee(ConfigurationSection s, WorldSettings w, Set<String> fields, List<Note> notes) {
        ConfigurationSection fee = s.getConfigurationSection("entryfee");
        if (fee == null) fee = s.getConfigurationSection("entry-fee");
        if (fee == null) return;
        double amount = number(fee.get("amount"), 0);
        // Multiverse 5: entry-fee.enabled (default false); 4: active when the amount is above 0
        if (amount <= 0 || fee.contains("allow") && !bool(fee.get("allow"), true) || fee.contains("enabled") && !bool(fee.get("enabled"), false)) return;
        String currency = text(fee.get("currency")).toUpperCase(Locale.ROOT);
        boolean money = currency.isEmpty() || currency.equals("-1") || currency.equals("AIR") || currency.startsWith("@");
        if (!money) { notes.add(note("mv-note-fee", w.name, amount + " " + currency)); return; }
        if (amount > 1e12) return;
        w.price = amount;
        w.priceMode = "every-visit";
        fields.add("price");
        fields.add("price-mode");
    }

    private static void spawn(ConfigurationSection s, WorldSettings w, Set<String> fields) {
        ConfigurationSection at = s.getConfigurationSection("spawnLocation");
        if (at == null) at = s.getConfigurationSection("spawn-location");
        if (at == null || !at.contains("x") || !at.contains("y") || !at.contains("z")) return;
        double x = number(at.get("x"), Double.NaN), y = number(at.get("y"), Double.NaN), z = number(at.get("z"), Double.NaN);
        if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)) return;
        w.spawn = new WorldSettings.Spawn(x, y, z, (float) number(at.get("yaw"), 0), (float) number(at.get("pitch"), 0));
        fields.add("spawn");
    }

    private static final Map<Character, String> LEGACY = Map.ofEntries(Map.entry('0', "black"), Map.entry('1', "dark_blue"), Map.entry('2', "dark_green"),
            Map.entry('3', "dark_aqua"), Map.entry('4', "dark_red"), Map.entry('5', "dark_purple"), Map.entry('6', "gold"), Map.entry('7', "gray"),
            Map.entry('8', "dark_gray"), Map.entry('9', "blue"), Map.entry('a', "green"), Map.entry('b', "aqua"), Map.entry('c', "red"),
            Map.entry('d', "light_purple"), Map.entry('e', "yellow"), Map.entry('f', "white"), Map.entry('k', "obfuscated"), Map.entry('l', "bold"),
            Map.entry('m', "strikethrough"), Map.entry('n', "underlined"), Map.entry('o', "italic"), Map.entry('r', "reset"));

    /** {@code &6Gold &lworld} to MiniMessage ({@code <gold>Gold <bold>world}); other text stays as it is. */
    static String legacyToMini(String text) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if ((c == '&' || c == '§') && i + 1 < text.length() && LEGACY.containsKey(Character.toLowerCase(text.charAt(i + 1)))) {
                out.append('<').append(LEGACY.get(Character.toLowerCase(text.charAt(i + 1)))).append('>');
                i++;
            } else out.append(c);
        }
        return out.toString();
    }

    // ------------------------------------------------------------------ NetherPortals

    /**
     * NetherPortals before 5.1: {@code worlds.<w>.portalgoesto.NETHER|ENDER|END}; a world name with dots was written as
     * nested sections, so sections without {@code portalgoesto} are followed (as NetherPortals' own migration does).
     */
    static void legacyLinks(ConfigurationSection section, String prefix, String levelName, Map<String, String[]> out) {
        for (String key : section.getKeys(false)) {
            ConfigurationSection child = section.getConfigurationSection(key);
            if (child == null) continue;
            ConfigurationSection goesTo = child.getConfigurationSection("portalgoesto");
            if (goesTo == null) {
                if (prefix.length() < 200) legacyLinks(child, prefix + key + ".", levelName, out);
                continue;
            }
            String nether = worldName(text(goesTo.get("NETHER")), levelName), end = worldName(text(goesTo.get("ENDER")), levelName);
            if (end.isEmpty()) end = worldName(text(goesTo.get("END")), levelName);
            if (!nether.isEmpty() || !end.isEmpty()) out.put(worldName(prefix + key, levelName), new String[] {nether, end});
        }
    }

    /** Links of an overworld to its nether and end; links between other kinds of worlds are found by Worlds itself. */
    static void links(Map<String, String[]> links, List<WorldPlan> plans, List<Note> notes) {
        for (Map.Entry<String, String[]> link : links.entrySet()) {
            String source = link.getKey(), nether = link.getValue()[0], end = link.getValue()[1];
            WorldPlan plan = null;
            for (WorldPlan p : plans) if (p.name().equalsIgnoreCase(source)) plan = p;
            if (plan == null) { if (!nether.isEmpty() || !end.isEmpty()) notes.add(note("mv-note-link", source)); continue; }
            if (plan.settings().kind == WorldKind.NETHER || plan.settings().kind == WorldKind.END) continue;   // the way back follows the family
            if (!nether.isEmpty() && !nether.equalsIgnoreCase(source)) { plan.settings().nether = nether; plan.fields().add("nether"); }
            if (!end.isEmpty() && !end.equalsIgnoreCase(source)) { plan.settings().end = end; plan.fields().add("end"); }
        }
    }

    // ------------------------------------------------------------------ inventory groups

    /** A Worlds group name for a Multiverse group or world name: lower case, letters, digits, - and _ only, at most 32. */
    static String group(String raw) {
        String g = raw.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_\\-]", "-");
        if (g.length() > 32) g = g.substring(0, 32);
        return g.isEmpty() ? "imported" : g;
    }

    static void groups(YamlConfiguration yaml, String plugin, Map<String, String> groupOf, List<Note> notes, String levelName) {
        ConfigurationSection groups = yaml.getConfigurationSection("groups");
        if (groups == null) return;
        for (String name : groups.getKeys(false)) {
            String group = group(name);
            List<String> members = groups.getStringList(name + "/worlds");
            for (String member : members) {
                String world = worldName(member, levelName);
                String previous = groupOf.putIfAbsent(world.toLowerCase(Locale.ROOT), group);
                if (previous != null && !previous.equals(group)) notes.add(note("mv-note-group-twice", world, previous, group));
            }
            List<String> shares = groups.getStringList(name + "/shares");
            if (!shares.isEmpty() && shares.stream().noneMatch(sh -> sh.equalsIgnoreCase("all")))
                notes.add(note("mv-note-shares", name, shares));
        }
    }

    /**
     * Profile files of Multiverse-Inventories: {@code groups/<group>/<player>.json}, or {@code worlds/<world>/<player>.json}
     * with {@code worldGroups} naming the group each world has now (a folder not in it becomes a group of its own).
     */
    static List<ProfileFile> profiles(Path dir, Map<String, String> worldGroups, boolean perWorld) {
        if (!Files.isDirectory(dir)) return List.of();
        List<ProfileFile> out = new ArrayList<>();
        try (Stream<Path> groups = Files.list(dir)) {
            for (Path folder : groups.filter(Files::isDirectory).sorted().toList()) {
                String folderName = folder.getFileName().toString();
                String group = worldGroups.getOrDefault(folderName.toLowerCase(Locale.ROOT), group(folderName));
                try (Stream<Path> files = Files.list(folder)) {
                    for (Path file : files.filter(f -> f.getFileName().toString().endsWith(".json")).sorted().toList()) {
                        String stem = file.getFileName().toString();
                        out.add(new ProfileFile(group, stem.substring(0, stem.length() - 5), file, perWorld ? folderName : null));
                    }
                }
            }
        } catch (IOException unreadable) { return List.copyOf(out); }
        return out;
    }
}
