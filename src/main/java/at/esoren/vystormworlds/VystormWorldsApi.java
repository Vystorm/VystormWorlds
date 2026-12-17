package at.esoren.vystormworlds;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;
import org.bukkit.World;
import org.bukkit.generator.BiomeProvider;
import org.bukkit.generator.ChunkGenerator;
import org.bukkit.plugin.Plugin;

/**
 * Public API of Vystorm Worlds. Add {@code softdepend: [VystormWorlds]} to your plugin.yml and call it from
 * {@code onEnable} (server thread).
 *
 * <pre>{@code
 * if (getServer().getPluginManager().isPluginEnabled("VystormWorlds"))
 *     VystormWorldsApi.registerGenerator(this, "myplugin:islands", "Floating islands",
 *             worldName -> new IslandGenerator(), worldName -> new IslandBiomes());
 * }</pre>
 *
 * Registered presets appear in the generator picker of the create-world dialog, in tab completion and can be typed as
 * {@code preset:myplugin:islands}. Worlds created with a preset store that name in worlds.yml; if the preset is missing
 * when the world should load (plugin removed), the world is not loaded instead of being generated as vanilla terrain.
 * Presets of a plugin are removed automatically when it is disabled.
 */
public final class VystormWorldsApi {
    /** A registered generator preset. {@code biomes} may return null. */
    public record GeneratorPreset(Plugin owner, String id, String label, Function<String, ChunkGenerator> generator,
                                  Function<String, BiomeProvider> biomes) {}

    private static final Map<String, GeneratorPreset> PRESETS = Collections.synchronizedMap(new LinkedHashMap<>());
    /** The sole static plugin reference bridges the public API used by other plugins. Cleared on disable. */
    private static volatile FullMode plugin;

    private VystormWorldsApi() {}

    static void attach(FullMode instance) { plugin = instance; }

    static void detach() { plugin = null; }

    /**
     * Registers (or replaces, for the same owner) a named generator preset.
     *
     * @param id        lower case {@code namespace:name}, e.g. {@code worldforge:fantasy}
     * @param label     name shown in the picker (plain text)
     * @param generator creates the generator for a world name; called for every load of such a world
     * @param biomes    optional biome provider per world name, or null
     * @throws IllegalArgumentException for a malformed id or an id owned by another plugin
     */
    public static void registerGenerator(Plugin owner, String id, String label, Function<String, ChunkGenerator> generator,
                                         Function<String, BiomeProvider> biomes) {
        Objects.requireNonNull(owner, "owner");
        Objects.requireNonNull(generator, "generator");
        String key = id == null ? "" : id.toLowerCase(Locale.ROOT);
        if (!GeneratorSpec.PRESET_ID.matcher(key).matches()) throw new IllegalArgumentException("preset id must look like plugin:name: " + id);
        synchronized (PRESETS) {
            GeneratorPreset existing = PRESETS.get(key);
            if (existing != null && existing.owner() != owner) throw new IllegalArgumentException("preset " + key + " belongs to " + existing.owner().getName());
            PRESETS.put(key, new GeneratorPreset(owner, key, label == null || label.isBlank() ? key : label, generator, biomes));
        }
    }

    public static boolean unregisterGenerator(Plugin owner, String id) {
        synchronized (PRESETS) {
            GeneratorPreset existing = PRESETS.get(id == null ? "" : id.toLowerCase(Locale.ROOT));
            if (existing == null || existing.owner() != owner) return false;
            PRESETS.remove(existing.id());
            return true;
        }
    }

    public static List<GeneratorPreset> generators() {
        synchronized (PRESETS) { return List.copyOf(PRESETS.values()); }
    }

    public static Optional<GeneratorPreset> generator(String id) {
        return Optional.ofNullable(PRESETS.get(id == null ? "" : id.toLowerCase(Locale.ROOT)));
    }

    /** Removes every preset of a plugin (called when it is disabled). */
    static void release(Plugin owner) {
        synchronized (PRESETS) { PRESETS.values().removeIf(p -> p.owner() == owner); }
        synchronized (SUBCOMMANDS) { SUBCOMMANDS.values().removeIf(s -> s.owner() == owner); }
        RESOLVERS.removeIf(r -> r.owner() == owner);
        MENU_ENTRIES.removeIf(e -> e.owner() == owner);
    }

    /** Whether Vystorm Worlds manages this world (it has an entry in worlds.yml). */
    public static boolean managed(World world) {
        FullMode p = plugin;
        return p != null && world != null && p.settings(world) != null;
    }

    /** The inventory group of a world, or empty if it is not managed. */
    public static Optional<String> group(World world) {
        FullMode p = plugin;
        if (p == null || world == null) return Optional.empty();
        WorldSettings settings = p.settings(world);
        return settings == null ? Optional.empty() : Optional.of(settings.group);
    }

    /**
     * Whether {@code owner}'s generator made the terrain at a place: always true in a world of its own, and in a world with
     * generator zones only inside the zones that use it (the transition strip at their edges does not count). Generator
     * plugins ask this before they change blocks or show terrain data in a world with several generators.
     */
    public static boolean generates(Plugin owner, World world, int x, int z) {
        if (owner == null || world == null) return false;
        ChunkGenerator generator = world.getGenerator();
        if (generator instanceof at.esoren.vystormworlds.zones.ZoneGenerator zones) {
            generator = zones.generatorAt(world, x, z);
        }
        return generator != null && generator.getClass().getClassLoader() == owner.getClass().getClassLoader();
    }

    // ------------------------------------------------------------------ 1.26.0 templates and instances

    /** The outcome of {@link #createInstance}: the new world, or an error id (e.g. {@code not-template}, {@code instance-limit}). */
    public record InstanceResult(World world, String error) {
        public boolean ok() { return world != null; }
    }

    /** Whether the world is a template (read-only master for instances). */
    public static boolean isTemplate(World world) {
        FullMode p = plugin;
        WorldSettings w = p == null || world == null ? null : p.settings(world);
        return w != null && w.template;
    }

    /** Names of the template worlds. */
    public static List<String> templates() {
        FullMode p = plugin;
        if (p == null) return List.of();
        List<String> out = new ArrayList<>();
        for (WorldSettings w : p.registry().all()) if (w.template) out.add(w.name);
        return out;
    }

    /** Names of the running instances (of every template). */
    public static List<String> instances() {
        FullMode p = plugin;
        if (p == null || p.instances() == null) return List.of();
        List<String> out = new ArrayList<>();
        for (WorldSettings w : p.registry().all()) if (w.temporary && WorldManager.loaded(w.name) != null) out.add(w.name);
        return out;
    }

    /** The template an instance (or reset world) was copied from, or empty. */
    public static Optional<String> templateOf(World world) {
        FullMode p = plugin;
        WorldSettings w = p == null || world == null ? null : p.settings(world);
        return w == null || w.instanceOf.isEmpty() ? Optional.empty() : Optional.of(w.instanceOf);
    }

    /**
     * Copies a template into a new instance world (server thread; the copy itself runs in the background).
     *
     * @param owner      your plugin; the instance is marked as managed by it
     * @param template   name of a template world
     * @param name       name of the new world, or null for {@code TEMPLATE_N}
     * @param autoDelete true: Vystorm Worlds deletes it when it ran empty ({@code instances.empty-delete-seconds}) or its
     *                   time is up; false: your plugin deletes it with {@link #deleteInstance}
     * @param done       called on the server thread with the world or an error id
     */
    public static void createInstance(Plugin owner, String template, String name, boolean autoDelete, java.util.function.Consumer<InstanceResult> done) {
        Objects.requireNonNull(owner, "owner");
        Objects.requireNonNull(done, "done");
        FullMode p = plugin;
        if (p == null || p.instances() == null) { done.accept(new InstanceResult(null, Features.OFF)); return; }
        p.instances().create(template, name, owner.getName(), autoDelete, r -> done.accept(new InstanceResult(r.world(), r.error())));
    }

    /** Called (server thread) each time the last player leaves the instance; false when it is no running instance. */
    public static boolean onInstanceEmpty(String instance, java.util.function.Consumer<World> callback) {
        FullMode p = plugin;
        return p != null && p.instances() != null && p.instances().onEmpty(instance, callback);
    }

    /** Deletes an instance now (players go to the main spawn, no backup); {@code done} gets null or an error id. */
    public static void deleteInstance(String instance, java.util.function.Consumer<String> done) {
        FullMode p = plugin;
        java.util.function.Consumer<String> out = done == null ? e -> { } : done;
        if (p == null || p.instances() == null) { out.accept(Features.OFF); return; }
        p.instances().delete(instance, out);
    }

    /**
     * The world, loaded first when Vystorm Worlds unloaded it for being idle (1.26.0, server thread). Use this before
     * sending players to a managed world; null when the world is not loaded and was not unloaded for being idle.
     */
    public static World ensureLoaded(String world) {
        FullMode p = plugin;
        return world == null ? null : WorldManager.ensureLoaded(p, world);
    }

    /** Names of all managed worlds, loaded or not. */
    public static List<String> worlds() {
        FullMode p = plugin;
        if (p == null) return List.of();
        List<String> names = new ArrayList<>();
        for (WorldSettings w : p.registry().all()) names.add(w.name);
        return names;
    }
    // ------------------------------------------------------------------ 1.26.0 extension hooks (add-ons such as Virtual Worlds)

    /** A subcommand an add-on puts under {@code /worlds} (for example {@code /worlds virtual ...}). */
    public interface Subcommand {
        /** Runs the subcommand; {@code args[0]} is the subcommand name itself. */
        void run(org.bukkit.command.CommandSender sender, String label, String[] args);
    }

    /** Decides the inventory group of a player at a place; empty leaves the decision to the world's own group. */
    public interface GroupResolver {
        Optional<String> group(org.bukkit.entity.Player player, org.bukkit.Location at);
    }

    /** A button an add-on puts into the footer of the world list (admin view, or both views). */
    public record MenuEntry(Plugin owner, String id, String label, org.bukkit.Material icon, String permission, boolean adminOnly,
                            java.util.function.Consumer<org.bukkit.entity.Player> open) {}

    private record OwnedSubcommand(Plugin owner, String name, String permission, Subcommand handler) {}
    private record OwnedResolver(Plugin owner, GroupResolver resolver) {}

    private static final Map<String, OwnedSubcommand> SUBCOMMANDS = Collections.synchronizedMap(new LinkedHashMap<>());
    private static final List<OwnedResolver> RESOLVERS = new java.util.concurrent.CopyOnWriteArrayList<>();
    private static final List<MenuEntry> MENU_ENTRIES = new java.util.concurrent.CopyOnWriteArrayList<>();

    /**
     * Registers {@code /worlds NAME ...} for an add-on (1.26.0). Built-in subcommands always win; the name may not be one
     * of them. Released when the owner disables.
     *
     * @param permission node the sender needs, or null for none
     */
    public static void registerSubcommand(Plugin owner, String name, String permission, Subcommand handler) {
        Objects.requireNonNull(owner, "owner");
        Objects.requireNonNull(handler, "handler");
        String key = name == null ? "" : name.toLowerCase(Locale.ROOT);
        if (!key.matches("[a-z][a-z0-9-]{1,23}")) throw new IllegalArgumentException("subcommand name must be a short lower case word: " + name);
        if (WorldsCommand.builtIn(key)) throw new IllegalArgumentException("/worlds " + key + " is built in");
        synchronized (SUBCOMMANDS) {
            OwnedSubcommand existing = SUBCOMMANDS.get(key);
            if (existing != null && existing.owner() != owner) throw new IllegalArgumentException("/worlds " + key + " belongs to " + existing.owner().getName());
            SUBCOMMANDS.put(key, new OwnedSubcommand(owner, key, permission, handler));
        }
    }

    /** Runs an add-on subcommand; false when none has this name. */
    static boolean runSubcommand(org.bukkit.command.CommandSender sender, String label, String[] args) {
        if (args.length == 0) return false;
        OwnedSubcommand sub = SUBCOMMANDS.get(args[0].toLowerCase(Locale.ROOT));
        if (sub == null) return false;
        if (sub.permission() != null && !sender.hasPermission(sub.permission())) return false;
        sub.handler().run(sender, label, args);
        return true;
    }

    /** Names of the add-on subcommands this sender may use (for tab completion). */
    static List<String> subcommands(org.bukkit.command.CommandSender sender) {
        List<String> out = new ArrayList<>();
        synchronized (SUBCOMMANDS) {
            for (OwnedSubcommand s : SUBCOMMANDS.values()) if (s.permission() == null || sender.hasPermission(s.permission())) out.add(s.name());
        }
        return out;
    }

    /**
     * Registers a group resolver (1.26.0): Vystorm Worlds asks it first whenever it decides which inventory group a
     * player's state belongs to (world change, join, {@link #reconcileGroup}). The first non-empty answer wins.
     */
    public static void registerGroupResolver(Plugin owner, GroupResolver resolver) {
        RESOLVERS.add(new OwnedResolver(Objects.requireNonNull(owner, "owner"), Objects.requireNonNull(resolver, "resolver")));
    }

    /** The group an add-on decides for this player at this place, or empty. */
    static Optional<String> resolvedGroup(org.bukkit.entity.Player player, org.bukkit.Location at) {
        for (OwnedResolver r : RESOLVERS) {
            try {
                Optional<String> group = r.resolver().group(player, at);
                if (group != null && group.isPresent() && !group.get().isBlank()) return group;
            } catch (RuntimeException failure) {
                r.owner().getLogger().log(java.util.logging.Level.WARNING, "Group resolver failed", failure);
            }
        }
        return Optional.empty();
    }

    /**
     * Makes the player's inventory group match where he is now (1.26.0, on the player's thread): call it after moving a
     * player into or out of a place whose group a {@link GroupResolver} decides. Returns false when the swap failed
     * (inventory unchanged) or Vystorm Worlds is not running.
     */
    public static boolean reconcileGroup(org.bukkit.entity.Player player) {
        FullMode p = plugin;
        return p != null && p.rules() != null && p.rules().reconcile(player);
    }

    /** Adds a footer button to the world list (1.26.0); {@code adminOnly} shows it only in the admin view. */
    public static void registerMenuEntry(MenuEntry entry) {
        Objects.requireNonNull(entry, "entry");
        Objects.requireNonNull(entry.owner(), "owner");
        MENU_ENTRIES.removeIf(e -> e.owner() == entry.owner() && e.id().equals(entry.id()));
        MENU_ENTRIES.add(entry);
    }

    /** The footer buttons this player may see in the admin or the player view. */
    static List<MenuEntry> menuEntries(org.bukkit.entity.Player player, boolean admin) {
        List<MenuEntry> out = new ArrayList<>();
        for (MenuEntry e : MENU_ENTRIES)
            if ((admin || !e.adminOnly()) && (e.permission() == null || player == null || player.hasPermission(e.permission()))) out.add(e);
        return out;
    }
}
