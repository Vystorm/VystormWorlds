package at.esoren.vystormworlds;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.logging.Level;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.event.Cancellable;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockBurnEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.hanging.HangingBreakEvent;
import org.bukkit.event.player.PlayerBucketEmptyEvent;
import org.bukkit.event.player.PlayerBucketFillEvent;

/**
 * Template and instance worlds (1.26.0). A world with {@code template: true} is a read-only master: the server does not
 * save it and nobody changes its blocks, except while an admin switched on edit mode ({@code /worlds instance edit
 * TEMPLATE on}); edit mode off saves it once and makes it read-only again. {@code /worlds instance TEMPLATE [NAME]}
 * copies the template's folder off the server thread into a new temporary world; an instance is deleted (without a
 * backup) {@code instances.empty-delete-seconds} after its last player left, or after {@code instances.max-minutes}
 * with everyone moved out first. {@code /worlds reset WORLD [TEMPLATE]} puts a world back to its template: the old
 * folder goes to backups first. Instances left over from a restart are deleted on start. Other plugins use
 * {@link VystormWorldsApi#createInstance}.
 */
final class Instances {
    /** What a create or reset ended with: the world, or the language key of the problem. */
    record Result(World world, String error) {}

    /** A running instance: its template, when it was made, when it became empty (0 = players inside). */
    static final class Running {
        final String template;
        final long created;
        final boolean autoDelete;
        long emptySince;
        boolean emptyFired;
        final List<Consumer<World>> onEmpty = new ArrayList<>();

        Running(String template, long created, boolean autoDelete) { this.template = template; this.created = created; this.autoDelete = autoDelete; }
    }

    private final FullMode plugin;
    private final Map<String, Running> running = new LinkedHashMap<>();
    private final Set<String> creating = new HashSet<>();
    private final Set<String> editing = new HashSet<>();

    Instances(FullMode plugin) { this.plugin = plugin; }

    static String key(String name) { return WorldRegistry.key(name); }

    boolean on() { return Features.on(plugin.owner().getConfig(), Features.INSTANCES); }

    int maxCount() { return Math.clamp(plugin.owner().getConfig().getInt("instances.max-count", 20), 1, 500); }

    int emptySeconds() { return Math.clamp(plugin.owner().getConfig().getInt("instances.empty-delete-seconds", 60), 0, 3600); }

    int maxMinutes() { return Math.clamp(plugin.owner().getConfig().getInt("instances.max-minutes", 0), 0, 10080); }

    boolean editing(String template) { return editing.contains(key(template)); }

    /** The template is protected now: read-only and not in edit mode. */
    boolean readOnly(WorldSettings w) { return w != null && w.template && !editing(w.name); }

    Map<String, Running> running() { return running; }

    int count() { return running.size() + creating.size(); }

    /** The next free {@code TEMPLATE_N} name. */
    static String nextName(String template, java.util.function.Predicate<String> taken) {
        String base = template.length() > 34 ? template.substring(0, 34) : template;
        for (int i = 1; i < 100000; i++) if (!taken.test(base + "_" + i)) return base + "_" + i;
        return null;
    }

    /** The settings of a new instance: the template's rules under the new name, hidden, never loaded on start. */
    static WorldSettings instanceSettings(WorldSettings template, String name, String managedBy) {
        WorldSettings copy = WorldMaintenance.copyOf(template, null, name);
        copy.template = false;
        copy.temporary = true;
        copy.instanceOf = template.name;
        copy.hidden = true;
        copy.autoload = false;
        copy.managedBy = managedBy == null ? "" : managedBy;
        copy.displayName = template.displayName;
        return copy;
    }

    // ------------------------------------------------------------------ create

    /**
     * Copies {@code templateName} into a new instance. {@code name} null = {@code TEMPLATE_N}; {@code managedBy}: the
     * plugin that asked (API), empty for admins; {@code autoDelete} false leaves the deletion to that plugin.
     */
    void create(String templateName, String name, String managedBy, boolean autoDelete, Consumer<Result> done) {
        if (!on()) { done.accept(new Result(null, Features.OFF)); return; }
        WorldSettings template = plugin.registry().get(templateName);
        if (template == null) { done.accept(new Result(null, "unknown-world")); return; }
        if (!template.template) { done.accept(new Result(null, "not-template")); return; }
        if (template.packWorld()) { done.accept(new Result(null, "clone-height")); return; }
        if (editing(template.name)) { done.accept(new Result(null, "template-editing")); return; }
        if (count() >= maxCount()) { done.accept(new Result(null, "instance-limit")); return; }
        String target = name == null || name.isBlank() ? nextName(template.name, n -> plugin.manager().checkNewName(n) != null) : name;
        String problem = target == null ? "bad-name" : plugin.manager().checkNewName(target);
        if (problem != null) { done.accept(new Result(null, problem)); return; }
        Path from = plugin.manager().folder(template.name), to = plugin.manager().paths().folder(target);
        if (!Files.isDirectory(from)) { done.accept(new Result(null, "template-folder")); return; }
        if (!WorldPaths.strictlyInside(plugin.manager().paths().root(), to)) { done.accept(new Result(null, "refused")); return; }
        String targetKey = key(target);
        creating.add(targetKey);
        plugin.manager().holdBackups(target);
        // the template is never saved while read-only, so its folder is the master and may be read while it is loaded
        plugin.tasks().async(() -> {
            String error = null;
            try { WorldPaths.copyTree(from, to); }
            catch (IOException failure) {
                error = "clone-failed";
                plugin.owner().getLogger().log(Level.WARNING, "Copying template " + template.name + " to " + target + " failed", failure);
                try { WorldPaths.deleteTree(to); } catch (IOException ignored) { }
            }
            String copyError = error;
            plugin.tasks().now(() -> {
                creating.remove(targetKey);
                plugin.manager().releaseBackups(target);
                if (copyError != null) { done.accept(new Result(null, copyError)); return; }
                WorldSettings settings = instanceSettings(template, target, managedBy);
                WorldManager.Outcome outcome = plugin.manager().load(settings);
                if (outcome.world() == null) {
                    plugin.tasks().async(() -> { try { WorldPaths.deleteTree(to); } catch (IOException ignored) { } });
                    done.accept(new Result(null, "load-failed"));
                    return;
                }
                plugin.registry().put(settings);
                running.put(targetKey, new Running(template.name, System.currentTimeMillis(), autoDelete));
                plugin.saveRegistry();
                plugin.owner().getLogger().info("Instance " + target + " of template " + template.name + " created" + (managedBy == null || managedBy.isEmpty() ? "" : " for " + managedBy) + ".");
                done.accept(new Result(outcome.world(), null));
            });
        });
    }

    /** Registers a callback for the moment the last player leaves the instance (once per time it becomes empty). */
    boolean onEmpty(String instance, Consumer<World> callback) {
        Running r = running.get(key(instance));
        if (r == null || callback == null) return false;
        r.onEmpty.add(callback);
        return true;
    }

    // ------------------------------------------------------------------ delete

    /** Deletes an instance at once: players to the main spawn, unload, folder removed (no backup), entry removed. */
    void delete(String instance, Consumer<String> done) {
        WorldSettings w = plugin.registry().get(instance);
        if (w == null || !w.temporary) { done.accept(w == null ? "unknown-world" : "not-instance"); return; }
        running.remove(key(instance));
        plugin.manager().delete(w.name, false, problem -> {
            if (problem != null) plugin.owner().getLogger().warning("Instance " + w.name + " could not be deleted: " + problem);
            done.accept(problem);
        });
    }

    /** Leftovers of the last run (the server stopped with instances): deleted on start, before anything else. */
    void cleanupLeftovers() {
        for (WorldSettings w : List.copyOf(plugin.registry().all())) {
            if (!w.temporary || running.containsKey(key(w.name))) continue;
            plugin.owner().getLogger().info("Deleting instance " + w.name + " left from the last run.");
            plugin.manager().delete(w.name, false, problem -> {
                if (problem != null) plugin.owner().getLogger().warning("Leftover instance " + w.name + " could not be deleted: " + problem);
            });
        }
    }

    /** Once a second: empty instances run out, instances past max-minutes close. */
    void tick() {
        long now = System.currentTimeMillis();
        int maxMinutes = maxMinutes();
        int emptySeconds = emptySeconds();
        for (Map.Entry<String, Running> entry : List.copyOf(running.entrySet())) {
            Running r = entry.getValue();
            WorldSettings w = plugin.registry().get(entry.getKey());
            World world = w == null ? null : WorldManager.loaded(w.name);
            if (w == null || world == null) { running.remove(entry.getKey()); continue; }
            if (plugin.manager().busy(w.name)) continue;
            boolean empty = world.getPlayers().isEmpty();
            if (!empty) { r.emptySince = 0; r.emptyFired = false; }
            else if (r.emptySince == 0) r.emptySince = now;
            if (empty && !r.emptyFired) {
                r.emptyFired = true;
                for (Consumer<World> callback : List.copyOf(r.onEmpty)) {
                    try { callback.accept(world); }
                    catch (RuntimeException | LinkageError failure) { plugin.owner().getLogger().log(Level.WARNING, "An instance callback failed for " + w.name, failure); }
                }
                if (WorldManager.loaded(w.name) == null) continue;   // the callback deleted it
            }
            if (!r.autoDelete) continue;
            boolean timeUp = maxMinutes > 0 && now - r.created >= maxMinutes * 60_000L;
            boolean ranEmpty = empty && now - r.emptySince >= emptySeconds * 1000L;
            if (timeUp || ranEmpty) {
                if (timeUp) for (Player player : world.getPlayers()) plugin.lang().send(player, "instance-closed", "world", Menus.title(w));
                delete(w.name, problem -> { });
            }
        }
    }

    // ------------------------------------------------------------------ edit mode

    /** Edit mode of a template: on = saving on and block changes allowed for admins; off = saved once, read-only again. */
    String edit(String templateName, boolean on) {
        WorldSettings w = plugin.registry().get(templateName);
        if (w == null) return "unknown-world";
        if (!w.template) return "not-template";
        World world = WorldManager.loaded(w.name);
        if (on) {
            editing.add(key(w.name));
            if (world != null) world.setAutoSave(true);
        } else {
            boolean was = editing.remove(key(w.name));
            if (world != null) {
                if (was) world.save();
                world.setAutoSave(false);
            }
        }
        return null;
    }

    /** Whether the world must not be saved by the server (a read-only template). */
    boolean noSave(World world) { return readOnly(plugin.settings(world)); }

    // ------------------------------------------------------------------ protection

    /** A change of blocks in a read-only template: cancelled. Admins with edit mode on change it freely. */
    boolean guarded(World world) { return world != null && on() && readOnly(plugin.settings(world)); }

    void handleSharedEvents(Vystorm.vystorm_core._coreMethods.eventRegulator.EventStages stages) {
        var protect = Vystorm.vystorm_core._coreMethods.eventRegulator.EventStage.PROTECT;
        stages.handle(plugin.owner(), BlockBreakEvent.class, protect, e -> deny(e, e.getBlock().getWorld(), e.getPlayer()));
        stages.handle(plugin.owner(), BlockPlaceEvent.class, protect, e -> deny(e, e.getBlock().getWorld(), e.getPlayer()));
        stages.handle(plugin.owner(), PlayerBucketEmptyEvent.class, protect, e -> deny(e, e.getBlock().getWorld(), e.getPlayer()));
        stages.handle(plugin.owner(), PlayerBucketFillEvent.class, protect, e -> deny(e, e.getBlock().getWorld(), e.getPlayer()));
        stages.handle(plugin.owner(), EntityChangeBlockEvent.class, protect, e -> deny(e, e.getBlock().getWorld(), null));
        stages.handle(plugin.owner(), BlockBurnEvent.class, protect, e -> deny(e, e.getBlock().getWorld(), null));
        stages.handle(plugin.owner(), HangingBreakEvent.class, protect, e -> deny(e, e.getEntity().getWorld(), null));
        stages.handle(plugin.owner(), EntityExplodeEvent.class, protect, e -> { if (guarded(e.getLocation().getWorld())) e.blockList().clear(); });
        stages.handle(plugin.owner(), BlockExplodeEvent.class, protect, e -> { if (guarded(e.getBlock().getWorld())) e.blockList().clear(); });
    }

    private long lastNotice;

    private void deny(Cancellable event, World world, Player player) {
        WorldSettings w = world == null || !on() ? null : plugin.settings(world);
        if (w == null || !w.template) return;
        // edit mode: admins build, everyone else still finds the template read-only
        if (editing(w.name) && (player == null || player.hasPermission(WorldsCommand.ADMIN_NODE))) return;
        event.setCancelled(true);
        long now = System.currentTimeMillis();
        if (player != null && now - lastNotice > 2000) {
            lastNotice = now;
            plugin.lang().actionBar(player, "template-read-only", "world", world.getName());
        }
    }

    // ------------------------------------------------------------------ reset

    /**
     * Puts a world back to its template ({@code templateName} null = the one it came from; given = also remembered as
     * its template from now on). Players are moved out, the world is unloaded, its folder goes to backups, the
     * template's folder is copied in and the world is loaded again with its own settings.
     */
    void reset(String worldName, String templateName, Consumer<Result> done) {
        if (!on()) { done.accept(new Result(null, Features.OFF)); return; }
        WorldSettings w = plugin.registry().get(worldName);
        if (w == null) { done.accept(new Result(null, "unknown-world")); return; }
        World world = WorldManager.loaded(w.name);
        if (w.serverWorld || world != null && WorldManager.serverWorld(world)) { done.accept(new Result(null, "server-world")); return; }
        if (w.template) { done.accept(new Result(null, "template-reset-self")); return; }
        WorldSettings template = plugin.registry().get(templateName == null || templateName.isBlank() ? w.instanceOf : templateName);
        if (template == null) { done.accept(new Result(null, w.instanceOf.isEmpty() && templateName == null ? "no-template" : "unknown-world")); return; }
        if (!template.template) { done.accept(new Result(null, "not-template")); return; }
        if (template.packWorld() || w.packWorld()) { done.accept(new Result(null, "clone-height")); return; }
        if (editing(template.name)) { done.accept(new Result(null, "template-editing")); return; }
        if (plugin.manager().busy(w.name)) { done.accept(new Result(null, "busy")); return; }
        Path folder = plugin.manager().folder(w.name), source = plugin.manager().folder(template.name);
        if (!Files.isDirectory(source)) { done.accept(new Result(null, "template-folder")); return; }
        if (world != null) {
            String problem = plugin.manager().unload(w.name);
            if (problem != null) { done.accept(new Result(null, problem)); return; }
        }
        String stamp = new SimpleDateFormat("yyyy-MM-dd_HHmmss", Locale.ROOT).format(new Date());
        Path backup = plugin.owner().getDataFolder().toPath().resolve("backups").resolve(w.name + "-reset-" + stamp);
        plugin.manager().holdBackups(w.name);
        plugin.tasks().async(() -> {
            String error = null;
            try {
                if (Files.exists(folder)) {
                    Files.createDirectories(backup.getParent());
                    WorldPaths.moveTree(folder, backup);
                }
                WorldPaths.copyTree(source, folder);
            } catch (IOException failure) {
                error = "reset-failed";
                plugin.owner().getLogger().log(Level.WARNING, "Resetting " + w.name + " to template " + template.name + " failed; the old folder is in " + backup, failure);
            }
            String result = error;
            plugin.tasks().now(() -> {
                plugin.manager().releaseBackups(w.name);
                if (result != null) { done.accept(new Result(null, result)); return; }
                w.instanceOf = template.name;
                w.kind = template.kind;
                w.seed = template.seed;
                w.generator = template.generator;
                w.biomeProvider = template.biomeProvider;
                w.spawn = template.spawn;
                WorldManager.Outcome outcome = plugin.manager().load(w);
                plugin.saveRegistry();
                plugin.owner().getLogger().info("World " + w.name + " reset to template " + template.name + "; the old folder is in " + backup.getFileName() + ".");
                done.accept(new Result(outcome.world(), outcome.world() == null ? "load-failed" : null));
            });
        });
    }

    /** Running instances of a template, for the menu and the list. */
    List<String> of(String template) {
        List<String> out = new ArrayList<>();
        for (Map.Entry<String, Running> e : running.entrySet()) if (e.getValue().template.equalsIgnoreCase(template)) {
            WorldSettings w = plugin.registry().get(e.getKey());
            if (w != null) out.add(w.name);
        }
        return out;
    }

    /** Lines for {@code /worlds instance list}. */
    void list(org.bukkit.command.CommandSender sender) {
        List<WorldSettings> templates = plugin.registry().all().stream().filter(w -> w.template).toList();
        if (templates.isEmpty()) { plugin.lang().send(sender, "instance-no-templates"); return; }
        for (WorldSettings t : templates) {
            List<String> names = of(t.name);
            plugin.lang().send(sender, "instance-list-line", "template", t.name, "count", names.size(), "names", names.isEmpty() ? "-" : String.join(", ", names),
                    "edit", plugin.lang().plain(sender, editing(t.name) ? "instance-edit-on" : "instance-edit-off"));
        }
        plugin.lang().send(sender, "instance-count", "count", count(), "max", maxCount());
    }

    /** Plugin stops: running instances are deleted at the next start; edit mode ends with a save. */
    void close() {
        for (String template : List.copyOf(editing)) {
            WorldSettings w = plugin.registry().get(template);
            World world = w == null ? null : Bukkit.getWorld(w.name);
            if (world != null) { world.save(); world.setAutoSave(false); }
        }
        editing.clear();
    }
}
