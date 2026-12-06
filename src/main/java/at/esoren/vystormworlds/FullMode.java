package at.esoren.vystormworlds;

import Vystorm.vystorm_core.CoreApi;
import Vystorm.vystorm_core._uiMethods.settings.ConfigEditor;
import Vystorm.vystorm_core.commands.CoreCommands;
import Vystorm.vystorm_core.lang.Lang;
import Vystorm.vystorm_core.schedule.TaskGroup;
import java.io.IOException;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.logging.Level;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.server.PluginDisableEvent;
import org.bukkit.event.world.WorldLoadEvent;
import org.bukkit.generator.ChunkGenerator;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Vystorm Worlds: create, import, load and manage worlds, world groups with separate inventories, linked nether and
 * end, safe teleports and a world selector - on top of Vystorm Core (lang, menus, dialogs, config editor, tasks).
 */
final class FullMode implements Listener {
    private Lang lang;
    private TaskGroup tasks;
    /** The Core hub; set first thing in onEnable. */
    private Vystorm.vystorm_core.API core;
    private WorldRegistry registry;
    private WorldManager manager;
    private Teleports teleports;
    private PlayerRules rules;
    private PortalLinks links;
    private GroupSwitcher switcher;
    private Menus menus;
    private TemplateVisits templates;
    private ChunkGenerator voidGenerator;
    private boolean started;
    private boolean startupApplied;

    private final JavaPlugin owner;

    FullMode(JavaPlugin owner) { this.owner = owner; }
    JavaPlugin owner() { return owner; }

    void onEnable() {
        core = CoreApi.api().orElseThrow();
        registerUpdateCheck(owner, core);
        owner.saveDefaultConfig();
        readConfig(); // a broken config.yml is named with line and column and never written
        lang = core.lang().register(owner);
        updateTutorial();
        tasks = core.tasks().of(owner, "worlds");
        registry = new WorldRegistry(owner.getDataFolder().toPath().resolve("worlds.yml"), core.data().files(), true);
        loadRegistry();
        explored = new ExploredWorlds(owner.getDataFolder().toPath().resolve("explored.yml"), core.data().files());
        if (explored.problem() != null) owner.getLogger().severe(explored.problem());
        manager = new WorldManager(this, WorldPaths.detect(owner.getServer()), new Generators(owner.getServer().getPluginManager(), owner));
        if (!manager.paths().customHeights()) owner.getLogger().info("Custom build heights unavailable: this server has no supported custom-dimension loader.");
        if (!WorldCompat.INSTANCE.canFlush()) owner.getLogger().info("Live world cloning unavailable: this server has no flush-save API; own worlds can still be unloaded and cloned.");
        teleports = new Teleports(this);
        switcher = new GroupSwitcher(new StateStore(owner.getDataFolder().toPath().resolve("groups"), core.data().files()));
        rules = new PlayerRules(this);
        links = new PortalLinks(this);
        menus = new Menus(this);
        try { templates = new TemplateVisits(this); }
        catch (Exception failure) { owner.getLogger().severe("Visit templates unavailable; preserving templates.yml: " + failure); }
        VystormWorldsApi.attach(this);
        var pm = owner.getServer().getPluginManager();
        pm.registerEvents(this, owner);
        pm.registerEvents(rules, owner);
        rules.handleSharedEvents(core.priority().stages());
        links.handleSharedEvents(core.priority().stages());
        pm.registerEvents(menus, owner);
        commands = new WorldsCommand(this);
        core.command().register(owner, lang, WorldsCommand.commandSpec(commands));
        registerCore();
        // after every plugin is enabled, so generator plugins and presets are ready
        tasks.later(1L, this::startup);
        tasks.timer(200L, 200L, this::enforceLocks);
        resets = new WorldResets(this);
        tasks.timer(1L, 400L, resets::tick);
        borders = new BorderEvents(this);
        tasks.timer(400L, 400L, borders::tick);
        for (WorldSettings w : registry().all()) { org.bukkit.World loaded = WorldManager.loaded(w.name); if (loaded != null) borders.apply(loaded, w); }
        tasks.timer(20L, 20L, () -> { if (templates != null) templates.tick(); });
        tasks.timer(1200L, 1200L, this::saveExplored);
    }

    // ------------------------------------------------------------------ ranking worlds:explored (1.19.0)

    private ExploredWorlds explored;

    /** Counts the player's current world for worlds:explored: worlds of worlds.yml that are not hidden, no visit worlds. */
    void explored(org.bukkit.entity.Player player) {
        if (explored == null || player == null || !Features.on(owner.getConfig(), Features.RANKINGS)) return;
        WorldSettings w = settings(player.getWorld());
        if (w == null || w.hidden || rules == null || rules.coreWorld(player.getWorld()) || rules.inVisit(player)) return;
        explored.record(player.getUniqueId(), player.getName(), w.name);
    }

    /** At most once a minute: writes explored.yml off the server thread when a count changed. */
    private void saveExplored() {
        ExploredWorlds store = explored;
        ExploredWorlds.Snapshot changes = store == null ? null : store.takeChanges();
        if (changes == null) return;
        tasks.async(() -> {
            try { store.write(changes); }
            catch (IOException failure) {
                owner.getLogger().warning("Could not save explored.yml: " + failure.getMessage());
                tasks.later(1L, store::failed);
            }
        });
    }

    /**
     * {@code worlds:explored} for Vystorm Boards and placeholders, only on a Core with the capability
     * {@code placeholder-rankings} (0.67.0); on an older Core nothing happens. At start and after every reload, so
     * {@code rankings.enabled} applies without a restart.
     */
    private void applyRankings() {
        if (core == null) return;
        boolean has;
        try { has = CoreApi.has("placeholder-rankings"); } catch (RuntimeException | LinkageError old) { has = false; }
        WorldsPlaceholders.rankings(core.placeholders(), owner, has, Features.on(owner.getConfig(), Features.RANKINGS), explored, lang, owner.getLogger());
    }

    /** The Core hub for the classes of this plugin (they get the plugin in their constructor). */
    Vystorm.vystorm_core.API core() { return core; }

    void onDisable() {
        if (templates != null) templates.close();
        if (borders != null) borders.close();
        if (links != null) links.sync(false);
        VystormWorldsApi.detach();
        if (tasks != null) tasks.close();
        if (explored != null) {
            try { explored.write(explored.takeChanges()); }
            catch (IOException failure) { owner.getLogger().warning("Could not save explored.yml: " + failure.getMessage()); }
        }
        for (World world : owner.getServer().getWorlds()) world.removePluginChunkTickets(owner);
    }

    private void registerCore() {
        var api = core;
        try {
            api.settings().config().register(owner, "config.yml", this::reload);
            describeSwitches(api.settings().config(), owner, lang);
        } catch (RuntimeException failure) { owner.getLogger().log(Level.FINE, "No config editor", failure); }
        try {
            WorldsPlaceholders.register(api.placeholders(), owner, lang, placeholderSource());
        } catch (RuntimeException failure) { owner.getLogger().warning("Placeholders not registered: " + failure); }
        applyRankings();
        try {
            if (!menus.registerPanels()) {
                api.gui().registerMenu(owner, "worlds", lang.ref("vmenu-worlds"), Material.FILLED_MAP,
                        p -> p.hasPermission("vystormworlds.use") && Features.on(owner.getConfig(), Features.SELECTOR), p -> menus.selector(p, 0),
                        Vystorm.vystorm_core._uiMethods.menu.MenuCategory.WORLD.group(), lang.ref("vmenu-worlds-desc"));
                api.gui().registerMenu(owner, "worlds-admin", lang.ref("vmenu-admin"), Material.COMPASS,
                        p -> p.hasPermission("vystormworlds.admin") && Features.on(owner.getConfig(), Features.ADMIN_MENU), p -> menus.admin(p, 0),
                        Vystorm.vystorm_core._uiMethods.menu.MenuCategory.ADMIN.group(), lang.ref("vmenu-admin-desc"));
            }
        } catch (RuntimeException failure) { owner.getLogger().log(Level.FINE, "No Core main menu entry", failure); }
        try {
            AdminEntries.register(this);
        } catch (RuntimeException failure) { owner.getLogger().log(Level.FINE, "No admin module", failure); }
        try {
            WorldSection.register(this);
        } catch (RuntimeException failure) { owner.getLogger().log(Level.FINE, "No settings section", failure); }
    }

    /**
     * One-line descriptions in the admin's language for every switch in {@code /vadmin features}, and the older
     * booleans with other names declared as switches (their keys stay as they are).
     */
    /** SpigotMC resource of this plugin; Core's update check tells admins about a newer version, as for the other plugins. */
    static final int SPIGOT_RESOURCE = 140132;

    static void registerUpdateCheck(org.bukkit.plugin.Plugin plugin, Vystorm.vystorm_core.API core) {
        core.admin().updates().spigot(plugin, SPIGOT_RESOURCE);
    }

    static void describeSwitches(Vystorm.vystorm_core._uiMethods.settings.ConfigEditorInterface config, org.bukkit.plugin.Plugin plugin, Lang lang) {
        for (String path : Features.SWITCHES) config.label(plugin, path, lang.ref(Features.labelKey(path)), lang.ref(Features.descriptionKey(path)));
        for (String path : Features.TOP_LEVEL) config.label(plugin, path, lang.ref(Features.labelKey(path)), lang.ref(Features.descriptionKey(path)));
        for (String path : Features.DECLARED) config.feature(plugin, path, lang.ref(Features.labelKey(path)), lang.ref(Features.descriptionKey(path)));
        config.activation(plugin, Features.TUTORIAL, Vystorm.vystorm_core._uiMethods.settings.SettingPolicy.Activation.RELOAD);
    }

    /** What the {@code worlds} placeholders read, looked up at call time. */
    WorldsPlaceholders.Source placeholderSource() {
        return new WorldsPlaceholders.Source() {
            public WorldSettings settings(World world) { return FullMode.this.settings(world); }
            public String group(World world) { return rules == null ? defaultGroup() : rules.groupOf(world); }
            public boolean groupsOn() { return owner.getConfig().getBoolean("groups.enabled", true); }
            public boolean resetsOn() { return Features.on(owner.getConfig(), Features.RESETS); }
            public boolean templatesOn() { return Features.on(owner.getConfig(), Features.TEMPLATES); }
            public boolean entryRulesOn() { return Features.on(owner.getConfig(), Features.ENTRY_RULES); }
            public java.time.ZonedDateTime nextReset(String world) { return resets == null ? null : resets.nextReset(world); }
            public java.util.Collection<WorldSettings> all() { return registry == null ? java.util.List.of() : registry.all(); }
            public World loaded(String name) { return WorldManager.loaded(name); }
            public boolean inVisit(org.bukkit.entity.Player player) { return rules != null && rules.inVisit(player); }
        };
    }

    /** First tick: adopt loaded worlds, auto-load the rest, apply properties, check online players. */
    private void startup() {
        started = true;
        if (registry.error() != null) {
            owner.getLogger().severe("worlds.yml could not be read (" + registry.error() + "). No world is loaded or changed until it is fixed and /worlds reload is run.");
            return;
        }
        startupApplied = true;
        adoptLoaded();
        if (owner.getConfig().getBoolean("autoload", true)) {
            for (WorldSettings w : registry.all()) {
                if (!w.autoload || WorldManager.loaded(w.name) != null) continue;
                var outcome = manager.load(w);
                if (outcome.world() != null) owner.getLogger().info("Loaded world " + w.name);
            }
        }
        for (WorldSettings w : registry.all()) {
            World world = WorldManager.loaded(w.name);
            if (world == null) continue;
            if (w.customHeight()) manager.clearLoadError(w.name);
            if (w.seed == null) w.seed = world.getSeed();
            if (w.customHeight() && w.kind == WorldKind.VOID && w.spawn == null && w.generator.none()) WorldManager.platform(world, w);
            manager.apply(world, w);
        }
        for (String problem : registry.problems()) owner.getLogger().warning("worlds.yml: " + problem);
        saveRegistry();
        links.sync();
        rules.recheckAll();
        for (org.bukkit.entity.Player online : owner.getServer().getOnlinePlayers()) explored(online);
    }

    /** Adds loaded worlds missing in worlds.yml: server worlds visible, worlds of other plugins hidden and not auto-loaded. */
    private void adoptLoaded() {
        if (!owner.getConfig().getBoolean("adopt-loaded-worlds", true)) return;
        var additions = owner.getServer().getWorlds().stream().filter(world ->
                settings(world) == null && !rules.coreWorld(world) && WorldSettings.validName(world.getName())).toList();
        if (!additions.isEmpty()) owner.getLogger().info("Adopting loaded worlds: " + additions.stream().map(World::getName).toList());
        for (World world : additions) {
            WorldSettings w = new WorldSettings(world.getName());
            w.kind = WorldKind.of(world.getEnvironment());
            w.seed = world.getSeed();
            w.serverWorld = WorldManager.serverWorld(world);
            w.autoload = false;
            w.hidden = !w.serverWorld;
            w.group = defaultGroup();
            w.structures = world.canGenerateStructures();
            w.pvp = world.getPVP();
            w.monsters = world.getAllowMonsters();
            w.animals = world.getAllowAnimals();
            String[] bukkit = Generators.bukkitYml(Path.of("bukkit.yml"), world.getName());
            try { w.generator = GeneratorSpec.parse(bukkit[0]); } catch (IllegalArgumentException ignored) { }
            w.biomeProvider = bukkit[1];
            if (world.getKey().getNamespace().equals(DimensionPack.NAMESPACE)) { w.minY = world.getMinHeight(); w.height = world.getMaxHeight() - world.getMinHeight(); }
            owner.getLogger().info("Added loaded world " + world.getName() + " to worlds.yml" + (w.serverWorld ? "" : " (hidden, loaded by another plugin)"));
            registry.put(w);
        }
    }

    /** The YAML error of config.yml found by the last read ("line L, column C: ..."), null when it parsed. */
    private String configProblem;

    String configProblem() { return configProblem; }

    /**
     * Reads config.yml at start and on reload. A file with a YAML error is left byte-identical and the error logged
     * once; false is returned and owner.getConfig() keeps what it had (the last good settings, at start the jar defaults).
     */
    boolean readConfig() {
        configProblem = YamlCheck.problem(new java.io.File(owner.getDataFolder(), "config.yml"));
        if (configProblem != null) {
            owner.getLogger().severe("config.yml has a YAML error at " + configProblem + ". The file was left unchanged and the settings read before stay in use; fix it and run /worlds reload.");
            return false;
        }
        owner.reloadConfig();
        return true;
    }

    private boolean tutorialRegistered;

    private void updateTutorial() {
        boolean enabled = Features.on(owner.getConfig(), Features.TUTORIAL);
        if (enabled == tutorialRegistered) return;
        try {
            if (enabled) core.registerTutorial(owner);
            else if (!core.gui().unregisterMenu(owner, "tutorial")) return;
            tutorialRegistered = enabled;
        } catch (RuntimeException | LinkageError unavailable) {
            owner.getLogger().warning("Tutorial change requires a restart on this Core: " + unavailable);
        }
    }

    void reload() {
        var listed = WorldsCommand.listing(owner.getConfig());
        var previousParts = owner.getConfig().getStringList("groups.separate");
        boolean read = readConfig();
        var newParts = owner.getConfig().getStringList("groups.separate");
        if (read && !previousParts.equals(newParts)) owner.getLogger().info("Changing inventory-group separation from " + previousParts + " to " + newParts + ". Inactive fields remain saved.");
        // tab completion asks the switches live; a changed switch only needs the players' command lists sent again
        if (read && core != null && !listed.equals(WorldsCommand.listing(owner.getConfig()))) core.command().refresh();
        if (lang != null) lang.reload();
        if (started && read) updateTutorial();
        if (started && templates == null) {
            try { templates = new TemplateVisits(this); owner.getLogger().info("Visit templates available after reload."); }
            catch (Exception failure) { owner.getLogger().warning("Visit templates still unavailable: " + failure); }
        }
        if (explored != null && explored.problem() != null) {
            explored = new ExploredWorlds(owner.getDataFolder().toPath().resolve("explored.yml"), core.data().files());
            if (explored.problem() == null) owner.getLogger().info("Exploration counting resumed after reload.");
            else owner.getLogger().warning(explored.problem());
        }
        applyRankings();
        if (unsavedRegistry) { owner.getLogger().warning("Pending worlds.yml changes retained. Run /worlds reload retry-save after fixing storage."); return; }
        if (!loadRegistry()) return;
        if (!started) return;
        if (!startupApplied) { startup(); return; }
        for (WorldSettings w : registry.all()) {
            World world = WorldManager.loaded(w.name);
            if (world != null) manager.apply(world, w);
        }
        links.sync();
        rules.recheckAll();
    }

    private boolean loadRegistry() {
        if (registry.load()) return true;
        owner.getLogger().severe("worlds.yml could not be read: " + registry.error() + ". It is left untouched; fix it and run /worlds reload.");
        return false;
    }

    /** Saves worlds.yml; logs instead of throwing. */
    private boolean unsavedRegistry;

    boolean unsavedRegistry() { return unsavedRegistry; }

    boolean saveRegistry() {
        try {
            if (registry.save()) { unsavedRegistry = false; return true; }
            owner.getLogger().warning("worlds.yml is not saved because it could not be read at load (" + registry.error() + ")");
        } catch (IOException failure) {
            owner.getLogger().log(Level.SEVERE, "Could not save worlds.yml", failure);
        }
        unsavedRegistry = registry.error() == null;
        return false;
    }

    private void enforceLocks() {
        if (!Features.on(owner.getConfig(), Features.WORLD_RULES)) return;
        for (WorldSettings w : registry.all()) {
            if ("off".equals(w.timeLock) && "off".equals(w.weatherLock)) continue;
            World world = WorldManager.loaded(w.name);
            if (world != null) manager.applyLocks(world, w);
        }
    }

    @EventHandler
    public void worldLoaded(WorldLoadEvent event) {
        WorldSettings w = settings(event.getWorld());
        if (w != null && started) manager.apply(event.getWorld(), w);
        if (started) tasks.later(1L, links::sync);
    }

    @EventHandler
    public void pluginDisabled(PluginDisableEvent event) { VystormWorldsApi.release(event.getPlugin()); }

    /** Settings of a loaded world (by name, or by key for worlds with a custom build height). */
    WorldSettings settings(World world) {
        if (world == null) return null;
        WorldSettings w = registry.get(world.getName());
        if (w == null && world.getKey().getNamespace().equals(DimensionPack.NAMESPACE)) w = registry.get(world.getKey().getKey());
        return w;
    }

    /** Names already used by loaded or known worlds (lower case). */
    Set<String> usedNames() {
        Set<String> names = new HashSet<>();
        for (World world : owner.getServer().getWorlds()) { names.add(world.getName().toLowerCase(Locale.ROOT)); names.add(world.getKey().getKey()); }
        for (WorldSettings w : registry.all()) names.add(w.name.toLowerCase(Locale.ROOT));
        return names;
    }

    ChunkGenerator voidGenerator() {
        // own generator, not Core's: without a fixed spawn the server searches the empty world for a spawn point
        // chunk by chunk while creating it and the watchdog stops the server
        if (voidGenerator == null) voidGenerator = new VoidGenerator();
        return voidGenerator;
    }

    /** Void generator with a fixed spawn above the platform {@link WorldManager#platform} builds. */
    static final class VoidGenerator extends ChunkGenerator {
        @Override public org.bukkit.Location getFixedSpawnLocation(World world, java.util.Random random) {
            return new org.bukkit.Location(world, 0.5, WorldManager.platformY(world), 0.5);
        }

        @Override public boolean shouldGenerateNoise() { return false; }
        @Override public boolean shouldGenerateSurface() { return false; }
        @Override public boolean shouldGenerateCaves() { return false; }
        @Override public boolean shouldGenerateDecorations() { return false; }
        @Override public boolean shouldGenerateMobs() { return false; }
        @Override public boolean shouldGenerateStructures() { return false; }
    }

    boolean separateNewFamilies() {
        return owner.getConfig().getBoolean("groups.enabled", true) && owner.getConfig().getBoolean("groups.new-family", false);
    }

    String newGroup(String name) {
        String group = name.toLowerCase(java.util.Locale.ROOT);
        return separateNewFamilies() && WorldSettings.validGroup(group) ? group : defaultGroup();
    }

    String loadDetail(org.bukkit.command.CommandSender sender, String detail) {
        if (!(sender instanceof org.bukkit.entity.Player) || detail == null) return detail;
        String reason = detail.toLowerCase(java.util.Locale.ROOT);
        String key = reason.contains("generator") || reason.contains("biome") || reason.contains("load: startup")
                ? "load-generator-detail" : reason.contains("height") || reason.contains("data pack") ? "load-height-detail" : "load-log-detail";
        return lang.plain(sender, key);
    }

    String backupPolicy() { return owner.getConfig().getBoolean("delete.backup", true) ? "backup-kept" : "backup-skipped"; }

    String defaultGroup() {
        String group = owner.getConfig().getString("default-group", "default");
        return WorldSettings.validGroup(group) ? group : "default";
    }

    Lang lang() { return lang; }
    TemplateVisits templates() { return templates; }

    Vystorm.vystorm_core.compat.dialog.DialogInterface dialogs() { return core.dialogs(); }

    TaskGroup tasks() { return tasks; }

    WorldRegistry registry() { return registry; }
    private WorldResets resets;
    WorldResets resets() { return resets; }
    private BorderEvents borders;
    BorderEvents borders() { return borders; }

    WorldManager manager() { return manager; }

    Teleports teleports() { return teleports; }

    PlayerRules rules() { return rules; }

    PortalLinks links() { return links; }

    GroupSwitcher switcher() { return switcher; }

    Menus menus() { return menus; }

    private WorldsCommand commands;

    // ------------------------------------------------------------------ audit log (1.21.0)

    private AuditLog auditLog;

    AuditLog auditLog() {
        if (auditLog == null) auditLog = AuditLog.of(this);
        return auditLog;
    }

    /** One audit line for an admin action of {@code sender} (switch {@code audit.enabled}); server thread. */
    void audit(org.bukkit.command.CommandSender sender, String world, String action) {
        if (tasks == null) return;
        boolean player = sender instanceof org.bukkit.entity.Player;
        auditLog().record(Features.on(owner.getConfig(), Features.AUDIT), sender == null ? "CONSOLE" : sender.getName(),
                player ? ((org.bukkit.entity.Player) sender).getUniqueId() : null, world,
                action.startsWith("ATTEMPT ") || action.startsWith("FAILED ") ? action : "DONE " + action);
    }

    /** {@code /worlds}: menu buttons for player subcommands (arrival, visit, leave) run this same code (1.20.0). */
    WorldsCommand commands() { return commands; }
}
