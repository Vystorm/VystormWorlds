package at.esoren.vystormworlds;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ThreadLocalRandom;
import java.util.logging.Level;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.inventory.ItemStack;

/**
 * Worlds on Folia (1.25.0). Folia cannot create, load or unload worlds while it runs, so a new world is written into
 * the Vystorm Worlds data pack ({@code vystormworlds:<name>}, vanilla dimension type of its kind) and the server makes it
 * on the next start; {@code /worlds delete} takes it out of the data pack and moves its folder to the backups on the next
 * start. Worlds the server made are listed, reached with {@code teleportAsync} and shown in a small menu.
 *
 * <p>Commands arrive on the global thread (where the plugin's own state lives, see {@link WorldsCommand}); inventories,
 * teleports and a player's location are handed to the player's thread, blocks to the region's thread.</p>
 */
final class FoliaWorlds {
    /** What runs on Folia besides zones and pregen. */
    static final Set<String> SUBS = Set.of("create", "delete", "list", "tp", "spawn", "setspawn", "menu", "admin");
    static final String PENDING_FILE = "pending-deletes.yml";

    enum State { LOADED, AFTER_RESTART, REMOVED_AT_RESTART, NOT_LOADED }

    private final FullMode plugin;

    FoliaWorlds(FullMode plugin) { this.plugin = plugin; }

    private void send(CommandSender sender, String key, Object... values) { plugin.lang().send(sender, key, values); }

    private Path pendingFile() { return plugin.owner().getDataFolder().toPath().resolve(PENDING_FILE); }

    // ------------------------------------------------------------------ commands (global thread)

    void run(CommandSender sender, String label, String sub, String[] args) {
        switch (sub) {
            case "create" -> {
                if (args.length < 2) {
                    if (sender instanceof Player p) plugin.sched().entity(p, () -> plugin.menus().createDialog(p));
                    else send(sender, "usage-create", "label", label);
                    return;
                }
                CreateRequest.Parsed parsed = CreateRequest.parse(args[1], Arrays.asList(args).subList(2, args.length), plugin.newGroup(args[1]));
                if (parsed.error() != null) send(sender, parsed.error(), "token", parsed.token());
                else create(sender, parsed.request(), label);
            }
            case "delete" -> delete(sender, label, args);
            case "list" -> list(sender);
            case "tp" -> tp(sender, args);
            case "spawn" -> {
                if (!(sender instanceof Player p)) { send(sender, "player-only"); return; }
                plugin.sched().entity(p, () -> {
                    World world = p.getWorld();
                    plugin.sched().global(() -> go(p, world, plugin.settings(world), sender));
                });
            }
            case "setspawn" -> setSpawn(sender);
            case "menu", "admin" -> {
                if (sender instanceof Player p) menu(p);
                else list(sender);
            }
            default -> send(sender, "folia-off", "label", label, "sub", sub);
        }
    }

    // ------------------------------------------------------------------ create

    /** Problems of a create request that only Folia has; a lang key or null. */
    static String foliaProblem(CreateRequest request) {
        if (request.seed() != null) return "folia-create-seed";
        if (request.withNether() || request.withEnd()) return "folia-create-companions";
        if (!request.structures()) return "folia-create-structures";
        return null;
    }

    /** Writes the world into the data pack; the server makes it on the next start. Global thread. */
    void create(CommandSender sender, CreateRequest request, String label) {
        if (!Features.on(plugin.owner().getConfig(), Features.MANAGEMENT)) { send(sender, Features.OFF); return; }
        if (request.minY() != null && !Features.on(plugin.owner().getConfig(), Features.BUILD_HEIGHT)) { send(sender, Features.OFF); return; }
        String folia = foliaProblem(request);
        if (folia != null) { send(sender, folia, "label", label, "world", request.name()); return; }
        WorldManager manager = plugin.manager();
        String problem = request.name().length() > 32 ? "bad-name" : manager.checkNewName(request.name());
        if (problem != null) { send(sender, problem, "world", request.name()); return; }
        Path level = manager.paths().datapackLevel();
        if (level == null || !manager.paths().customHeights()) { send(sender, "create-failed", "world", request.name(), "error", "no data pack worlds on this server"); return; }
        WorldSettings w = request.settings();
        w.datapack = w.minY == null;
        if (w.generator.type() == GeneratorSpec.Type.PLUGIN) {
            org.bukkit.plugin.Plugin maker = manager.generators().plugin(w.generator.plugin());
            if (maker == null) { send(sender, "create-failed", "world", w.name, "error", "generator plugin " + w.generator.plugin() + " is not installed"); return; }
            if (!Generators.loadsAtStartup(maker)) {
                send(sender, "create-failed", "world", w.name, "error", maker.getName() + " must load at server start (load: STARTUP) to make the land of a new world");
                return;
            }
        }
        String error = null;
        if (w.datapack) {
            if (DimensionPack.exists(level, w.name) || Files.exists(manager.paths().folder(DimensionPack.NAMESPACE, w.name))) error = "a data pack dimension or folder for " + w.name + " already exists";
            else {
                try {
                    DimensionPack.writeVanilla(plugin.core().data().files(), level, w.name, w.kind, plugin.owner().getServer().getClass().getClassLoader());
                    plugin.registry().put(w);
                    if (!plugin.saveRegistry()) {
                        plugin.registry().remove(w.name);
                        DimensionPack.remove(level, w.name);
                        send(sender, "save-retry");
                        return;
                    }
                } catch (IOException | RuntimeException failure) {
                    plugin.owner().getLogger().log(Level.WARNING, "Could not write the data pack for " + w.name, failure);
                    error = String.valueOf(failure.getMessage());
                }
            }
        } else {
            WorldManager.Outcome outcome = manager.create(w);
            if ("save-retry".equals(outcome.error())) { send(sender, "save-retry"); return; }
            error = outcome.error();
        }
        if (error == null && (!w.generator.none() || !w.biomeProvider.isBlank())) {
            // the server asks this plugin for the land; it makes the world's generator and, later, its zones around it
            try { Generators.configure(plugin.core().data().files(), Generators.PAPER_GLOBAL, Generators.BUKKIT_YML, WorldDimensions.serverName(w), plugin.owner().getName()); }
            catch (IOException | RuntimeException failure) { error = "the server's list of generators: " + failure.getMessage(); }
        }
        if (error != null) {
            plugin.audit(sender, w.name, "FAILED /worlds create " + w.name);
            send(sender, "create-failed", "world", w.name, "error", error);
            return;
        }
        plugin.audit(sender, w.name, "/worlds create " + w.name + " (made at the next restart)");
        plugin.owner().getLogger().info("World " + w.name + " (" + w.kind.id() + ") is in the data pack; the server makes it as " + WorldDimensions.serverName(w) + " at the next start.");
        send(sender, "folia-created", "world", w.name, "type", w.kind.id());
        pendingLine(sender);
    }

    /** One line with the worlds that wait for the restart (made or removed then). */
    void pendingLine(CommandSender sender) {
        List<String> made = new ArrayList<>(), removed = new ArrayList<>();
        Map<String, Pending> deletes = pendingDeletes();
        for (WorldSettings w : sorted()) {
            State state = state(w, deletes);
            if (state == State.AFTER_RESTART) made.add(w.name);
            else if (state == State.REMOVED_AT_RESTART) removed.add(w.name);
        }
        if (!made.isEmpty() || !removed.isEmpty())
            send(sender, "folia-pending", "created", made.isEmpty() ? "-" : String.join(", ", made), "removed", removed.isEmpty() ? "-" : String.join(", ", removed));
    }

    // ------------------------------------------------------------------ state and list

    State state(WorldSettings w, Map<String, Pending> deletes) {
        if (deletes.containsKey(WorldRegistry.key(w.name))) return State.REMOVED_AT_RESTART;
        if (WorldManager.loaded(w.name) != null) return State.LOADED;
        Path level = plugin.manager().paths().datapackLevel();
        if (w.packWorld() && level != null && DimensionPack.exists(level, w.name)) return State.AFTER_RESTART;
        return State.NOT_LOADED;
    }

    static String stateKey(State state) {
        return switch (state) {
            case LOADED -> "folia-state-loaded";
            case AFTER_RESTART -> "folia-state-restart";
            case REMOVED_AT_RESTART -> "folia-state-removed";
            case NOT_LOADED -> "folia-state-unloaded";
        };
    }

    private List<WorldSettings> sorted() {
        List<WorldSettings> list = new ArrayList<>(plugin.registry().all());
        list.sort(Comparator.comparing((WorldSettings w) -> !w.serverWorld).thenComparing(w -> w.name));
        return list;
    }

    /** Worlds a sender may see: all for admins, loaded and not hidden for players. */
    private List<WorldSettings> visible(CommandSender sender, Map<String, Pending> deletes) {
        boolean admin = sender.hasPermission(WorldsCommand.ADMIN_NODE);
        List<WorldSettings> list = new ArrayList<>();
        for (WorldSettings w : sorted()) {
            if (admin || !w.hidden && state(w, deletes) == State.LOADED && !deletes.containsKey(WorldRegistry.key(w.name))) list.add(w);
        }
        return list;
    }

    static int players(World world) {
        if (world == null) return 0;
        int count = 0;
        for (Player p : Bukkit.getOnlinePlayers()) if (world.equals(p.getWorld())) count++;
        return count;
    }

    void list(CommandSender sender) {
        Map<String, Pending> deletes = pendingDeletes();
        List<WorldSettings> worlds = visible(sender, deletes);
        send(sender, "folia-list-header", "count", worlds.size());
        for (WorldSettings w : worlds) {
            State state = state(w, deletes);
            World world = WorldManager.loaded(w.name);
            String stateText = plugin.lang().plain(sender, stateKey(state), "players", players(world));
            Component line = plugin.lang().component(sender, "folia-list-line", "world", w.name, "type", w.kind.id(), "state", stateText);
            if (state == State.LOADED && sender instanceof Player)
                line = line.append(Component.space()).append(plugin.core().message().chat().command(plugin.lang().plain(sender, "button-tp"), plugin.lang().plain(sender, "button-tp-hover"), "/worlds tp " + w.name));
            plugin.core().compat().platform().sendMessage(sender, line);
        }
        if (sender.hasPermission(WorldsCommand.ADMIN_NODE)) pendingLine(sender);
    }

    // ------------------------------------------------------------------ teleport

    private void tp(CommandSender sender, String[] args) {
        if (args.length < 2) { send(sender, "usage-tp"); return; }
        WorldSettings w = plugin.registry().get(args[1]);
        World world = w == null ? WorldManager.loaded(args[1]) : WorldManager.loaded(w.name);
        if (w == null && world != null) w = plugin.settings(world);
        boolean admin = sender.hasPermission(WorldsCommand.ADMIN_NODE);
        if (w == null || w.hidden && !admin) { send(sender, "unknown-world", "world", args[1]); return; }
        if (world == null) {
            send(sender, state(w, pendingDeletes()) == State.AFTER_RESTART ? "folia-not-yet" : "not-loaded", "world", w.name);
            return;
        }
        if (args.length > 2) {
            if (!admin) { send(sender, "denied"); return; }
            Player target = plugin.owner().getServer().getPlayerExact(args[2]);
            if (target == null) { send(sender, "player-offline", "player", args[2]); return; }
            go(target, world, w, sender);
            return;
        }
        if (!(sender instanceof Player p)) { send(sender, "player-only"); return; }
        go(p, world, w, sender);
    }

    /**
     * Teleports with {@code teleportAsync}: the chunks around the target are loaded asynchronously, the safe spot is
     * looked up on the target's region thread, the teleport starts on the player's thread. Any thread.
     */
    void go(Player player, World world, WorldSettings w, CommandSender reportTo) {
        Location target = Teleports.spawn(world, w);
        int radius = Math.clamp(plugin.owner().getConfig().getInt("teleport.safe-radius", 8), 0, 32);
        int cx = target.getBlockX() >> 4, cz = target.getBlockZ() >> 4, r = (radius + 15) >> 4;
        List<CompletableFuture<?>> loads = new ArrayList<>();
        for (int x = cx - r; x <= cx + r; x++) for (int z = cz - r; z <= cz + r; z++) loads.add(plugin.core().compat().platform().getChunkAtAsync(world, x, z));
        CompletableFuture.allOf(loads.toArray(CompletableFuture[]::new)).whenComplete((done, failure) -> plugin.sched().region(target, () -> {
            boolean safe = Features.on(plugin.owner().getConfig(), Features.SAFE_SPOT) && (w == null || w.safeTeleport);
            Location spot = Teleports.landing(target, radius, safe);
            if (spot == null) { plugin.sched().global(() -> send(reportTo, "no-safe-spot", "world", w == null ? world.getName() : w.name)); return; }
            plugin.sched().entity(player, () -> plugin.core().compat().platform().teleportAsync(player, spot, PlayerTeleportEvent.TeleportCause.PLUGIN)
                    .whenComplete((ok, error) -> plugin.sched().global(() -> {
                        String name = w == null ? world.getName() : w.name;
                        if (!Boolean.TRUE.equals(ok)) send(reportTo, "send-failed", "player", player.getName(), "world", name);
                        else if (reportTo != player) send(reportTo, "sent", "player", player.getName(), "world", name);
                        else send(player, "teleported", "world", Menus.plain(w == null ? new WorldSettings(name) : w));
                    })));
        }));
    }

    private void setSpawn(CommandSender sender) {
        if (!(sender instanceof Player p)) { send(sender, "player-only"); return; }
        plugin.sched().entity(p, () -> {
            Location at = p.getLocation();
            plugin.sched().global(() -> {
                WorldSettings w = plugin.settings(at.getWorld());
                if (w == null) { send(sender, "unknown-world", "world", at.getWorld().getName()); return; }
                w.spawn = new WorldSettings.Spawn(at.getX(), at.getY(), at.getZ(), at.getYaw(), at.getPitch());
                if (!plugin.saveRegistry()) { send(sender, "save-retry"); return; }
                plugin.audit(sender, w.name, "/worlds setspawn");
                // the world's own spawn too (compass, respawn); it belongs to the spawn's region on Folia
                plugin.sched().region(at, () -> {
                    try { at.getWorld().setSpawnLocation(at); }
                    catch (RuntimeException refused) { plugin.owner().getLogger().log(Level.FINE, "World spawn of " + w.name + " not set by the server", refused); }
                });
                send(sender, "spawn-set", "world", w.name, "x", at.getBlockX(), "y", at.getBlockY(), "z", at.getBlockZ());
            });
        });
    }

    // ------------------------------------------------------------------ delete at the next start

    /** A world taken out of the data pack whose folder goes to the backups at the next start. */
    record Pending(String name, String folder, String stamp, String stem, String type, String generator) {}

    Map<String, Pending> pendingDeletes() { return readPending(pendingFile()); }

    static Map<String, Pending> readPending(Path file) {
        Map<String, Pending> map = new LinkedHashMap<>();
        if (!Files.isRegularFile(file)) return map;
        YamlConfiguration yaml = new YamlConfiguration();
        try { yaml.loadFromString(Files.readString(file, StandardCharsets.UTF_8)); }
        catch (IOException | InvalidConfigurationException broken) { return map; }
        var worlds = yaml.getConfigurationSection("worlds");
        if (worlds == null) return map;
        for (String name : worlds.getKeys(false)) {
            var s = worlds.getConfigurationSection(name);
            if (s == null || !WorldSettings.validName(name)) continue;
            map.put(WorldRegistry.key(name), new Pending(name, s.getString("folder", ""), s.getString("stamp", ""), s.getString("dimension"), s.getString("dimension-type"), s.getString("generator", "")));
        }
        return map;
    }

    static String writePending(Map<String, Pending> map) {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.options().setHeader(List.of("Worlds that Vystorm Worlds removes at the next server start (Folia): their folder goes to backups/.",
                "Undo before the restart with /worlds delete WORLD cancel."));
        for (Pending p : map.values()) {
            String at = "worlds." + p.name() + ".";
            yaml.set(at + "folder", p.folder());
            yaml.set(at + "stamp", p.stamp());
            yaml.set(at + "dimension", p.stem());
            yaml.set(at + "dimension-type", p.type());
            yaml.set(at + "generator", p.generator().isEmpty() ? null : p.generator());
        }
        return yaml.saveToString();
    }

    private void savePending(Map<String, Pending> map) throws IOException {
        if (map.isEmpty()) { Files.deleteIfExists(pendingFile()); return; }
        plugin.core().data().files().write(pendingFile(), writePending(map).getBytes(StandardCharsets.UTF_8));
    }

    /** Only a folder of the Vystorm Worlds data pack ({@code <level>/dimensions/vystormworlds/<name>}) is ever moved. */
    static boolean packFolder(Path folder, String name) {
        if (folder == null || folder.getNameCount() < 4) return false;
        Path normal = folder.toAbsolutePath().normalize();
        return normal.getFileName().toString().equals(name.toLowerCase(Locale.ROOT))
                && normal.getParent().getFileName().toString().equals(DimensionPack.NAMESPACE)
                && normal.getParent().getParent().getFileName().toString().equals("dimensions");
    }

    private void delete(CommandSender sender, String label, String[] args) {
        if (!Features.on(plugin.owner().getConfig(), Features.MANAGEMENT)) { send(sender, Features.OFF); return; }
        if (args.length < 2) { send(sender, "usage-delete", "label", label); return; }
        Map<String, Pending> deletes = pendingDeletes();
        if (args.length == 3 && args[2].equalsIgnoreCase("cancel")) { cancel(sender, args[1], deletes); return; }
        WorldSettings w = plugin.registry().get(args[1]);
        if (w == null) { send(sender, "unknown-world", "world", args[1]); return; }
        if (deletes.containsKey(WorldRegistry.key(w.name))) { send(sender, "folia-delete-marked", "world", w.name, "label", label); return; }
        if (w.serverWorld || !w.packWorld()) { send(sender, "folia-delete-own-only", "world", w.name, "label", label); return; }
        if (args.length < 3 || !args[2].equalsIgnoreCase(w.name)) {
            Component line = plugin.lang().component(sender, "folia-delete-confirm", "world", w.name, "label", label);
            if (sender instanceof Player) {
                String command = "/" + label + " delete " + w.name + " " + w.name;
                line = line.append(Component.space()).append(plugin.core().message().chat().command(command, command, command));
            }
            plugin.core().compat().platform().sendMessage(sender, line);
            return;
        }
        Path level = plugin.manager().paths().datapackLevel();
        World world = WorldManager.loaded(w.name);
        String generator = Generators.configured(Generators.PAPER_GLOBAL, Generators.BUKKIT_YML, WorldDimensions.serverName(w))[0];
        String stem, type;
        try {
            stem = level == null ? null : DimensionPack.read(level, w.name, "dimension");
            type = level == null ? null : DimensionPack.read(level, w.name, "dimension_type");
        } catch (IOException failure) { send(sender, "delete-failed", "world", w.name); return; }
        if (world == null) {
            // never made: nothing on disk but the data pack entry
            try {
                if (level != null) DimensionPack.remove(level, w.name);
                if (!generator.isBlank()) Generators.configure(plugin.core().data().files(), Generators.PAPER_GLOBAL, Generators.BUKKIT_YML, WorldDimensions.serverName(w), "");
            } catch (IOException failure) { plugin.owner().getLogger().log(Level.WARNING, "Could not remove the data pack entry of " + w.name, failure); send(sender, "delete-failed", "world", w.name); return; }
            plugin.registry().remove(w.name);
            plugin.saveRegistry();
            plugin.audit(sender, w.name, "/worlds delete " + w.name + " (not made yet)");
            send(sender, "folia-delete-dropped", "world", w.name);
            return;
        }
        Path folder = world.getWorldFolder().toPath().toAbsolutePath().normalize();
        if (!packFolder(folder, w.name)) {
            plugin.owner().getLogger().warning("Not removing " + w.name + ": its folder " + folder + " is not a folder of the Vystorm Worlds data pack.");
            send(sender, "folia-delete-own-only", "world", w.name, "label", label);
            return;
        }
        String stamp = new SimpleDateFormat("yyyy-MM-dd_HHmmss", Locale.ROOT).format(new Date()) + "-" + ThreadLocalRandom.current().nextInt(1000, 9999);
        deletes.put(WorldRegistry.key(w.name), new Pending(w.name, folder.toString(), stamp, stem, type, generator));
        try {
            savePending(deletes);
            DimensionPack.remove(level, w.name);
            if (!generator.isBlank()) Generators.configure(plugin.core().data().files(), Generators.PAPER_GLOBAL, Generators.BUKKIT_YML, WorldDimensions.serverName(w), "");
        } catch (IOException failure) {
            plugin.owner().getLogger().log(Level.WARNING, "Could not mark " + w.name + " for removal", failure);
            send(sender, "delete-failed", "world", w.name);
            return;
        }
        plugin.audit(sender, w.name, "/worlds delete " + w.name + " (at the next restart)");
        plugin.owner().getLogger().info("World " + w.name + " is out of the data pack; its folder moves to the backups at the next start.");
        // nobody stays in a world that is gone after the restart
        World main = Bukkit.getWorlds().getFirst();
        plugin.sched().eachPlayer(p -> {
            if (!world.equals(p.getWorld())) return;
            plugin.core().compat().platform().teleportAsync(p, main.getSpawnLocation().add(0.5, 0, 0.5), PlayerTeleportEvent.TeleportCause.PLUGIN);
            plugin.lang().send(p, "folia-delete-moved", "world", w.name);
        });
        send(sender, "folia-delete-marked", "world", w.name, "label", label);
    }

    private void cancel(CommandSender sender, String name, Map<String, Pending> deletes) {
        Pending p = deletes.get(WorldRegistry.key(name));
        if (p == null) { send(sender, "folia-delete-not-pending", "world", name); return; }
        Path level = plugin.manager().paths().datapackLevel();
        WorldSettings w = plugin.registry().get(p.name());
        try {
            if (p.stem() != null && level != null)
                DimensionPack.writeStem(plugin.core().data().files(), level, p.name(), p.stem(), p.type(), DimensionPack.dataFormat(plugin.owner().getServer().getClass().getClassLoader()));
            if (!p.generator().isBlank() && w != null) Generators.configure(plugin.core().data().files(), Generators.PAPER_GLOBAL, Generators.BUKKIT_YML, WorldDimensions.serverName(w), p.generator());
            deletes.remove(WorldRegistry.key(name));
            savePending(deletes);
        } catch (IOException failure) {
            plugin.owner().getLogger().log(Level.WARNING, "Could not undo the removal of " + p.name(), failure);
            send(sender, "delete-failed", "world", p.name());
            return;
        }
        plugin.audit(sender, p.name(), "/worlds delete " + p.name() + " cancel");
        send(sender, "folia-delete-cancelled", "world", p.name());
    }

    /**
     * At start, before the server makes its worlds (this plugin loads at STARTUP): the folders of removed worlds go to
     * {@code backups/<name>-deleted-<stamp>} and their entries leave worlds.yml. Any platform; nothing without the file.
     */
    void finishDeletes() {
        Map<String, Pending> deletes = pendingDeletes();
        if (deletes.isEmpty()) return;
        if (plugin.registry().error() != null) {
            plugin.owner().getLogger().severe("worlds.yml could not be read, so the worlds in " + PENDING_FILE + " are not removed at this start: " + deletes.keySet());
            return;
        }
        Map<String, Pending> left = new LinkedHashMap<>();
        boolean changed = false;
        for (Pending p : deletes.values()) {
            Path folder = p.folder().isBlank() ? null : Path.of(p.folder());
            if (folder == null || !packFolder(folder, p.name())) {
                plugin.owner().getLogger().severe("Not removing world " + p.name() + ": " + p.folder() + " is not a folder of the Vystorm Worlds data pack. Remove it from " + PENDING_FILE + ".");
                left.put(WorldRegistry.key(p.name()), p);
                continue;
            }
            Path level = folder.toAbsolutePath().normalize().getParent().getParent().getParent();
            if (DimensionPack.exists(level, p.name())) {
                plugin.owner().getLogger().warning("World " + p.name() + " is in the data pack again, so it is not removed.");
                continue;
            }
            Path target = plugin.owner().getDataFolder().toPath().resolve("backups").resolve(p.name() + "-deleted-" + p.stamp());
            try {
                if (Files.exists(folder)) {
                    Files.createDirectories(target.getParent());
                    YamlConfiguration metadata = new YamlConfiguration();
                    metadata.set("format", 1);
                    metadata.set("name", p.name());
                    WorldSettings w = plugin.registry().get(p.name());
                    if (w != null) w.write(metadata.createSection("settings"));
                    if (p.stem() != null) metadata.set("datapack.dimension", p.stem());
                    if (p.type() != null) metadata.set("datapack.dimension_type", p.type());
                    Files.writeString(target.resolveSibling(target.getFileName() + ".yml"), metadata.saveToString(), java.nio.file.StandardOpenOption.CREATE_NEW);
                    try { Files.move(folder, target); }
                    catch (IOException notAtOnce) { WorldPaths.moveTree(folder, target); }
                }
            } catch (IOException failure) {
                plugin.owner().getLogger().log(Level.SEVERE, "Could not move the folder of the removed world " + p.name() + " to " + target + "; it is tried again at the next start.", failure);
                left.put(WorldRegistry.key(p.name()), p);
                continue;
            }
            plugin.registry().remove(p.name());
            changed = true;
            plugin.owner().getLogger().info("Removed world " + p.name() + ": its folder is now in " + target + ".");
        }
        if (changed) plugin.saveRegistry();
        try { savePending(left); }
        catch (IOException failure) { plugin.owner().getLogger().log(Level.WARNING, "Could not update " + PENDING_FILE, failure); }
    }

    // ------------------------------------------------------------------ menu (built on the global thread, opened on the player's)

    private static Component flat(Component c) { return c.decorationIfAbsent(TextDecoration.ITALIC, TextDecoration.State.FALSE); }

    private ItemStack item(Player player, Material material, Component name, List<Component> lore) {
        ItemStack item = new ItemStack(material);
        plugin.core().compat().platform().editMeta(item, meta -> {
            plugin.core().compat().platform().displayName(meta, flat(name));
            plugin.core().compat().platform().lore(meta, lore.stream().map(FoliaWorlds::flat).toList());
        });
        return item;
    }

    private ItemStack button(Player player, Material material, String nameKey, String loreKey, Object... values) {
        return item(player, material, plugin.lang().component(player, nameKey, values), loreKey == null ? List.of() : plugin.lang().lines(player, loreKey, values));
    }

    /** The world list: click = teleport; admins: shift-click = the world's page, "New world" = the create dialog. */
    void menu(Player player) {
        if (!Features.on(plugin.owner().getConfig(), Features.SELECTOR) && !player.hasPermission(WorldsCommand.ADMIN_NODE)) { send(player, Features.OFF); return; }
        Map<String, Pending> deletes = pendingDeletes();
        List<WorldSettings> worlds = visible(player, deletes);
        boolean admin = player.hasPermission(WorldsCommand.ADMIN_NODE);
        int count = Math.min(45, worlds.size());
        int size = Math.clamp((count + 8) / 9 * 9 + 9, 18, 54);
        Menus.Menu menu = new Menus.Menu();
        menu.inventory = plugin.core().compat().platform().createInventory(menu, size, plugin.lang().component(player, "folia-menu-title", "count", worlds.size()));
        int slot = 0;
        for (WorldSettings w : worlds.subList(0, count)) {
            State state = state(w, deletes);
            World world = WorldManager.loaded(w.name);
            List<Component> lore = new ArrayList<>();
            lore.add(plugin.lang().component(player, "folia-menu-type", "type", w.kind.id()));
            lore.add(plugin.lang().component(player, stateKey(state), "players", players(world)));
            if (state == State.LOADED) lore.add(plugin.lang().component(player, "folia-menu-click"));
            if (admin) lore.add(plugin.lang().component(player, "folia-menu-admin"));
            ItemStack icon = item(player, state == State.LOADED ? Menus.icon(w) : state == State.REMOVED_AT_RESTART ? Material.BARRIER : Material.CLOCK, Menus.title(w), lore);
            String name = w.name;
            menu.put(slot++, icon, (viewer, click) -> plugin.sched().global(() -> worldClick(viewer, name, click)));
        }
        int base = size - 9;
        if (admin && Features.on(plugin.owner().getConfig(), Features.MANAGEMENT))
            menu.put(base + 4, button(player, Material.EMERALD, "folia-menu-new", "folia-menu-new-lore"), (viewer, click) -> { viewer.closeInventory(); plugin.menus().createDialog(viewer); });
        plugin.sched().entity(player, () -> player.openInventory(menu.inventory));
    }

    private void worldClick(Player player, String name, ClickType click) {
        WorldSettings w = plugin.registry().get(name);
        if (w == null) { send(player, "world-changed", "world", name); return; }
        if (click.isShiftClick() && player.hasPermission(WorldsCommand.ADMIN_NODE)) { page(player, w); return; }
        World world = WorldManager.loaded(w.name);
        if (world == null) { send(player, state(w, pendingDeletes()) == State.AFTER_RESTART ? "folia-not-yet" : "not-loaded", "world", w.name); return; }
        plugin.sched().entity(player, player::closeInventory);
        go(player, world, w, player);
    }

    /** An admin's page of one world: teleport, spawn here, pre-generator, zones, removal at the restart. */
    private void page(Player player, WorldSettings w) {
        State state = state(w, pendingDeletes());
        Menus.Menu menu = new Menus.Menu();
        menu.inventory = plugin.core().compat().platform().createInventory(menu, 27, plugin.lang().component(player, "folia-page-title", "world", w.name));
        String name = w.name;
        String label = "worlds";
        menu.put(4, item(player, Menus.icon(w), Menus.title(w), List.of(
                plugin.lang().component(player, "folia-menu-type", "type", w.kind.id()),
                plugin.lang().component(player, stateKey(state), "players", players(WorldManager.loaded(name))))), null);
        if (state == State.LOADED) {
            menu.put(10, button(player, Material.ENDER_PEARL, "folia-page-tp", null), (v, c) -> plugin.sched().global(() -> worldClick(v, name, ClickType.LEFT)));
            menu.put(11, button(player, Material.RED_BED, "folia-page-setspawn", "folia-page-setspawn-lore"), (v, c) -> { v.closeInventory(); command(v, "setspawn"); });
            menu.put(13, button(player, Material.MAP, "folia-page-pregen", "folia-page-pregen-lore", "world", name), (v, c) -> { v.closeInventory(); command(v, "pregen", name); });
        }
        if (w.kind.environment == World.Environment.NORMAL && w.kind != WorldKind.VOID)
            menu.put(14, button(player, Material.FILLED_MAP, "folia-page-zones", "folia-page-zones-lore", "world", name), (v, c) -> { v.closeInventory(); command(v, "zones", name); });
        if (state == State.REMOVED_AT_RESTART)
            menu.put(16, button(player, Material.LIME_DYE, "folia-page-undelete", null), (v, c) -> { v.closeInventory(); command(v, "delete", name, "cancel"); });
        else if (!w.serverWorld && w.packWorld())
            menu.put(16, button(player, Material.BARRIER, "folia-page-delete", "folia-page-delete-lore"), (v, c) -> { v.closeInventory(); command(v, "delete", name); });
        menu.put(22, button(player, Material.ARROW, "page-back", null), (v, c) -> plugin.sched().global(() -> menu(v)));
        plugin.sched().entity(player, () -> player.openInventory(menu.inventory));
    }

    private void command(Player player, String... args) {
        WorldsCommand commands = plugin.commands();
        if (commands != null) commands.run(player, "worlds", args);
    }
}
