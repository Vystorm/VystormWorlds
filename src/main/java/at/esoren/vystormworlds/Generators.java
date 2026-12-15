package at.esoren.vystormworlds;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.generator.BiomeProvider;
import org.bukkit.generator.ChunkGenerator;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.PluginManager;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Turns a {@link GeneratorSpec} into a generator: presets registered through {@link VystormWorldsApi}, or any
 * installed generator plugin ({@code Plugin[:id]}). A spec that cannot be resolved is an error, never vanilla terrain.
 */
final class Generators {
    /** The resolved generator and biome provider, or an error text (then both are null). */
    record Resolved(ChunkGenerator generator, BiomeProvider biomes, String error) {
        boolean failed() { return error != null; }
    }

    /**
     * A generator offered in the picker: {@code value} is what gets stored, {@code label} what is shown; {@code key} (or
     * null) a language key for generators of this plugin, whose names are shown in the reader's language.
     */
    record Choice(String value, String label, boolean preset, String key) {
        Choice(String value, String label, boolean preset) { this(value, label, preset, null); }

        String label(java.util.function.Function<String, String> text) { return key == null ? label : text.apply(key); }
    }

    /** Language keys of the generators this plugin brings itself. */
    static final java.util.Map<String, String> OWN = java.util.Map.of(at.esoren.vystormworlds.zones.CaveLand.ID, "generator-name-caves");

    /**
     * The preset a plugin-style name of this plugin means ({@code vystormworlds:caves}): this plugin makes its land only
     * through presets. Names of other plugins stay theirs. Otherwise null.
     */
    GeneratorSpec presetOf(GeneratorSpec spec) {
        return presetOf(spec, self == null ? "VystormWorlds" : self.getName(), id -> VystormWorldsApi.generator(id).isPresent());
    }

    static GeneratorSpec presetOf(GeneratorSpec spec, String self, java.util.function.Predicate<String> registered) {
        if (spec.type() != GeneratorSpec.Type.PLUGIN || spec.id().isEmpty() || !spec.plugin().equalsIgnoreCase(self)) return null;
        String id = (spec.plugin() + ":" + spec.id()).toLowerCase(java.util.Locale.ROOT);
        if (!registered.test(id)) return null;
        try { return GeneratorSpec.preset(id); } catch (IllegalArgumentException bad) { return null; }
    }

    private final PluginManager plugins;
    private final Plugin self;

    Generators(PluginManager plugins, Plugin self) { this.plugins = plugins; this.self = self; }

    Resolved resolve(GeneratorSpec spec, String biomeProvider, String world) {
        // "vystormworlds:caves" names the preset "preset:vystormworlds:caves" when the plugin has no own generator of that id
        GeneratorSpec asPreset = presetOf(spec);
        if (asPreset != null) spec = asPreset;
        ChunkGenerator generator = null;
        BiomeProvider biomes = null;
        switch (spec.type()) {
            case NONE -> { }
            case PRESET -> {
                var preset = VystormWorldsApi.generator(spec.id()).orElse(null);
                if (preset == null || !preset.owner().isEnabled()) return new Resolved(null, null, "generator preset " + spec.id() + " is not registered (plugin missing?)");
                try {
                    generator = preset.generator().apply(world);
                    biomes = preset.biomes() == null ? null : preset.biomes().apply(world);
                } catch (RuntimeException | LinkageError failure) {
                    return new Resolved(null, null, "generator preset " + spec.id() + " failed: " + failure);
                }
                if (generator == null) return new Resolved(null, null, "generator preset " + spec.id() + " returned no generator");
            }
            case PLUGIN -> {
                Plugin plugin = plugin(spec.plugin());
                if (plugin == null) return new Resolved(null, null, "generator plugin " + spec.plugin() + " is not installed or not enabled");
                try {
                    generator = plugin.getDefaultWorldGenerator(world, spec.idOrNull());
                } catch (RuntimeException | LinkageError failure) {
                    return new Resolved(null, null, "generator plugin " + plugin.getName() + " failed: " + failure);
                }
                if (generator == null) return new Resolved(null, null, plugin.getName() + " has no world generator" + (spec.id().isEmpty() ? "" : " for id " + spec.id()));
                try { biomes = plugin.getDefaultBiomeProvider(world, spec.idOrNull()); } catch (RuntimeException | LinkageError ignored) { biomes = null; }
            }
        }
        if (biomeProvider != null && !biomeProvider.isBlank()) {
            GeneratorSpec biomeSpec;
            try { biomeSpec = GeneratorSpec.parse(biomeProvider); } catch (IllegalArgumentException bad) { return new Resolved(null, null, "biome provider: " + bad.getMessage()); }
            if (biomeSpec.type() == GeneratorSpec.Type.PLUGIN) {
                Plugin plugin = plugin(biomeSpec.plugin());
                if (plugin == null) return new Resolved(null, null, "biome provider plugin " + biomeSpec.plugin() + " is not installed or not enabled");
                try { biomes = plugin.getDefaultBiomeProvider(world, biomeSpec.idOrNull()); }
                catch (RuntimeException | LinkageError failure) { return new Resolved(null, null, "biome provider " + biomeSpec + " failed: " + failure); }
                if (biomes == null) return new Resolved(null, null, plugin.getName() + " has no biome provider");
            }
        }
        return new Resolved(generator, biomes, null);
    }

    /** Enabled plugin by name, ignoring case. */
    Plugin plugin(String name) {
        Plugin exact = plugins.getPlugin(name);
        if (exact != null) return exact.isEnabled() ? exact : null;
        for (Plugin plugin : plugins.getPlugins()) if (plugin.getName().equalsIgnoreCase(name)) return plugin.isEnabled() ? plugin : null;
        return null;
    }

    /** True if the plugin overrides {@code getDefaultWorldGenerator} (so it can generate worlds). No generator is created. */
    static boolean providesGenerator(Plugin plugin) {
        try {
            return plugin instanceof JavaPlugin && plugin.getClass().getMethod("getDefaultWorldGenerator", String.class, String.class).getDeclaringClass() != JavaPlugin.class;
        } catch (NoSuchMethodException | RuntimeException | LinkageError unknown) { return false; }
    }

    /** Presets first, then enabled plugins that provide a generator. */
    List<Choice> choices() {
        List<Choice> list = new ArrayList<>();
        for (var preset : VystormWorldsApi.generators()) if (preset.owner().isEnabled()) list.add(new Choice(GeneratorSpec.PRESET_PREFIX + preset.id(), preset.label(), true, preset.owner() == self ? OWN.get(preset.id()) : null));
        for (Plugin plugin : plugins.getPlugins())
            if (plugin != self && plugin.isEnabled() && providesGenerator(plugin)) list.add(new Choice(plugin.getName(), plugin.getName(), false));
        return list;
    }

    /** {@code [generator, biome-provider]} configured for a world in bukkit.yml ({@code worlds.<name>.generator}), empty strings if none. */
    static String[] bukkitYml(Path file, String world) {
        if (!Files.isRegularFile(file)) return new String[] {"", ""};
        YamlConfiguration yaml = new YamlConfiguration();
        try { yaml.loadFromString(Files.readString(file, StandardCharsets.UTF_8)); }
        catch (IOException | InvalidConfigurationException unreadable) { return new String[] {"", ""}; }
        var worlds = yaml.getConfigurationSection("worlds");
        if (worlds == null) return new String[] {"", ""};
        for (String key : worlds.getKeys(false)) {
            if (!key.equalsIgnoreCase(world)) continue;
            return new String[] {worlds.getString(key + ".generator", ""), worlds.getString(key + ".biome-provider", "")};
        }
        return new String[] {"", ""};
    }

    /**
     * Sets (or with an empty generator removes) {@code worlds.<world>.generator} in bukkit.yml. A copy of the old file
     * is kept as {@code bukkit.yml.vystormworlds-backup}. Paper reads it at the next start for worlds the server creates.
     */
    static void writeBukkitYml(Vystorm.vystorm_core._coreMethods.dataStorage.AtomicFilesInterface files, Path file, String world, String generator) throws IOException {
        YamlConfiguration yaml = new YamlConfiguration();
        if (Files.isRegularFile(file)) {
            try { yaml.loadFromString(Files.readString(file, StandardCharsets.UTF_8)); }
            catch (InvalidConfigurationException broken) { throw new IOException("bukkit.yml is not valid YAML: " + broken.getMessage()); }
            Files.copy(file, file.resolveSibling(file.getFileName() + ".vystormworlds-backup"), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        }
        if (generator == null || generator.isBlank()) {
            yaml.set("worlds." + world + ".generator", null);
            var section = yaml.getConfigurationSection("worlds." + world);
            if (section != null && section.getKeys(false).isEmpty()) yaml.set("worlds." + world, null);
        } else yaml.set("worlds." + world + ".generator", generator);
        files.write(file, yaml.saveToString().getBytes(StandardCharsets.UTF_8));
    }

    /** Since 26.4 Paper no longer reads bukkit.yml: the generators of worlds stand in this file, in the section below. */
    static final Path PAPER_GLOBAL = Path.of("config", "paper-global.yml"), BUKKIT_YML = Path.of("bukkit.yml");
    private static final String PAPER_SECTION = "world-generators";

    /** The generator and biome provider the server has for a world, from wherever this server keeps them. */
    static String[] configured(Path paper, Path bukkit, String world) {
        YamlConfiguration yaml = paperSection(paper);
        if (yaml == null) return bukkitYml(bukkit, world);
        var worlds = yaml.getConfigurationSection(PAPER_SECTION);
        if (worlds != null) for (String key : worlds.getKeys(false)) if (key.equalsIgnoreCase(world)) return new String[] {worlds.getString(key + ".generator", ""), worlds.getString(key + ".biome-provider", "")};
        return new String[] {"", ""};
    }

    /** Sets (or with an empty generator removes) the generator of a world where this server looks for it; the file that was changed. */
    static Path configure(Vystorm.vystorm_core._coreMethods.dataStorage.AtomicFilesInterface files, Path paper, Path bukkit, String world, String generator) throws IOException {
        if (paperSection(paper) == null) { writeBukkitYml(files, bukkit, world, generator); return bukkit; }
        String before = Files.readString(paper, StandardCharsets.UTF_8), after = withGenerator(before, world, generator == null ? "" : generator);
        if (after.equals(before)) return paper;
        Files.copy(paper, paper.resolveSibling(paper.getFileName() + ".vystormworlds-backup"), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        files.write(paper, after.getBytes(StandardCharsets.UTF_8));
        return paper;
    }

    /** paper-global.yml if it has the section for generators, else null (older servers, other folder). */
    private static YamlConfiguration paperSection(Path paper) {
        if (!Files.isRegularFile(paper)) return null;
        YamlConfiguration yaml = new YamlConfiguration();
        try { yaml.loadFromString(Files.readString(paper, StandardCharsets.UTF_8)); }
        catch (IOException | InvalidConfigurationException unreadable) { return null; }
        return yaml.contains(PAPER_SECTION) ? yaml : null;
    }

    /** Only the lines of the section are written anew; every other line of the server's file stays as it is. */
    static String withGenerator(String text, String world, String generator) throws IOException {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.options().pathSeparator('\u0000');
        try { yaml.loadFromString(text); }
        catch (InvalidConfigurationException broken) { throw new IOException("paper-global.yml is not valid YAML: " + broken.getMessage()); }
        java.util.Map<String, java.util.Map<String, Object>> worlds = new java.util.LinkedHashMap<>();
        var section = yaml.getConfigurationSection(PAPER_SECTION);
        if (section != null) for (String key : section.getKeys(false)) {
            var values = section.getConfigurationSection(key);
            worlds.put(key, values == null ? new java.util.LinkedHashMap<>() : new java.util.LinkedHashMap<>(values.getValues(false)));
        }
        java.util.Map<String, Object> own = worlds.computeIfAbsent(world, w -> new java.util.LinkedHashMap<>());
        if (generator.isBlank()) own.remove("generator"); else own.put("generator", generator);
        if (own.isEmpty()) worlds.remove(world);
        String nl = text.contains("\r\n") ? "\r\n" : "\n";
        List<String> lines = new ArrayList<>(text.lines().toList());
        int at = 0;
        while (at < lines.size() && !lines.get(at).startsWith(PAPER_SECTION + ":")) at++;
        if (at == lines.size()) throw new IOException("paper-global.yml has no section " + PAPER_SECTION);
        int end = at + 1;
        while (end < lines.size() && lines.get(end).startsWith(" ")) end++;
        List<String> made = new ArrayList<>(List.of(worlds.isEmpty() ? PAPER_SECTION + ": {}" : PAPER_SECTION + ":"));
        worlds.forEach((name, values) -> {
            made.add("  " + quoted(name) + (values.isEmpty() ? ": {}" : ":"));
            values.forEach((key, value) -> made.add("    " + key + ": " + (value == null ? "null" : quoted(value.toString()))));
        });
        lines.subList(at, end).clear();
        lines.addAll(at, made);
        return String.join(nl, lines) + nl;
    }

    private static String quoted(String text) { return "'" + text.replace("'", "''") + "'"; }

    /** Whether the plugin is enabled before the server creates its worlds ({@code load: STARTUP}). */
    static boolean loadsAtStartup(Plugin plugin) {
        try { return plugin.getDescription().getLoad() == org.bukkit.plugin.PluginLoadOrder.STARTUP; }
        catch (RuntimeException | LinkageError unknown) { return false; }
    }

    static String lower(String s) { return s.toLowerCase(Locale.ROOT); }
}
