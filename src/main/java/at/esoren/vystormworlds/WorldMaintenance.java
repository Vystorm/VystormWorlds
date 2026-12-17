package at.esoren.vystormworlds;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Consumer;
import java.util.logging.Level;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;

/** Coordinates copies, restores, resets and deletion. Server thread only, with file work dispatched asynchronously. */
final class WorldMaintenance {
    private final FullMode plugin;
    private final WorldManager manager;
    private final WorldPaths paths;

    WorldMaintenance(FullMode plugin, WorldManager manager) {
        this.plugin = plugin;
        this.manager = manager;
        this.paths = manager.paths();
    }

    /** Folders that must never be removed: every other loaded world and the main world. */
    private List<Path> protectedFolders(String except) {
        List<Path> list = new ArrayList<>();
        for (World world : Bukkit.getWorlds()) if (!world.getName().equalsIgnoreCase(except)) list.add(world.getWorldFolder().toPath());
        return list;
    }

    private Path backupTarget(String name, String what) {
        String stamp = new SimpleDateFormat("yyyy-MM-dd_HHmmss", Locale.ROOT).format(new Date());
        return plugin.owner().getDataFolder().toPath().resolve("backups").resolve(name + "-" + what + "-" + stamp + "-" + ThreadLocalRandom.current().nextInt(1000, 9999));
    }

    /** Deletes a world: unload, then move its folder to backups (or erase it), then forget it. */
    void delete(String name, Consumer<String> done) { delete(name, null, done); }

    /** As {@link #delete(String, Consumer)}; {@code keepBackup} null = as delete.backup says (instances: false). */
    void delete(String name, Boolean keepBackup, Consumer<String> done) {
        WorldSettings w = plugin.registry().get(name);
        World world = WorldManager.loaded(name);
        if (world != null && WorldManager.serverWorld(world) || w != null && w.serverWorld) { done.accept("server-world"); return; }
        if (manager.busy(name)) { done.accept("busy"); return; }
        Path folder = manager.folder(name);
        if (world != null) {
            String problem = manager.unload(name);
            if (problem != null) { done.accept(problem); return; }
        }
        try { paths.checkDestructible(folder, protectedFolders(name)); }
        catch (IOException refused) {
            if (Files.exists(folder)) { plugin.owner().getLogger().warning(refused.getMessage()); done.accept("refused"); return; }
        }
        boolean backup = keepBackup != null ? keepBackup : plugin.owner().getConfig().getBoolean("delete.backup", true);
        manager.holdBackups(name);
        Path target = backupTarget(name, "deleted");
        org.bukkit.configuration.file.YamlConfiguration metadata = new org.bukkit.configuration.file.YamlConfiguration();
        if (backup && w != null) {
            metadata.set("format", 1);
            metadata.set("name", name);
            w.write(metadata.createSection("settings"));
            for (WorldSettings other : plugin.registry().all()) {
                String prefix = "references." + other.name + ".";
                if (other.nether.equalsIgnoreCase(name)) metadata.set(prefix + "nether", name);
                if (other.end.equalsIgnoreCase(name)) metadata.set(prefix + "end", name);
                if (other.respawnWorld.equalsIgnoreCase(name)) metadata.set(prefix + "respawn-world", name);
            }
        }
        if (backup && w != null && w.packWorld() && paths.customHeights()) {
            Path data = DimensionPack.folder(paths.datapackLevel()).resolve("data").resolve(DimensionPack.NAMESPACE);
            try {
                for (String part : w.customHeight() ? List.of("dimension", "dimension_type") : List.of("dimension"))
                    metadata.set("datapack." + part, Files.readString(data.resolve(part).resolve(name.toLowerCase(Locale.ROOT) + ".json")));
            } catch (IOException failure) {
                manager.releaseBackups(name);
                plugin.owner().getLogger().log(Level.WARNING, "Could not back up dimension metadata for " + name, failure);
                done.accept("delete-failed");
                return;
            }
        }
        String definition = metadata.saveToString();
        plugin.tasks().async(() -> {
            String error = null;
            try {
                if (Files.exists(folder)) {
                    if (backup) {
                        Files.createDirectories(target.getParent());
                        Files.writeString(target.resolveSibling(target.getFileName() + ".yml"), definition, java.nio.file.StandardOpenOption.CREATE_NEW);
                        Path pending = target.resolveSibling(target.getFileName() + ".pending");
                        WorldPaths.moveTree(folder, pending);
                        Files.move(pending, target);
                    }
                    else WorldPaths.deleteTree(folder);
                }
            } catch (IOException failure) {
                error = failure.toString();
                plugin.owner().getLogger().log(Level.WARNING, "Deleting world folder " + folder + " failed", failure);
            }
            String result = error;
            plugin.tasks().now(() -> {
                manager.releaseBackups(name);
                if (result != null) { done.accept("delete-failed"); return; }
                if (w != null && w.packWorld() && paths.customHeights()) {
                    try { DimensionPack.remove(paths.datapackLevel(), name); }
                    catch (IOException failure) { plugin.owner().getLogger().log(Level.WARNING, "Could not remove the data pack files of " + name, failure); }
                    if (w.generator.type() == GeneratorSpec.Type.PLUGIN || w.datapack) {
                        String bukkitName = Bukkit.getWorlds().getFirst().getName() + "_" + DimensionPack.NAMESPACE + "_" + name.toLowerCase(Locale.ROOT);
                        try { Generators.configure(plugin.core().data().files(), Generators.PAPER_GLOBAL, Generators.BUKKIT_YML, bukkitName, ""); }
                        catch (IOException failure) { plugin.owner().getLogger().log(Level.WARNING, "Could not remove " + bukkitName + " from the server's list of generators", failure); }
                    }
                }
                plugin.registry().remove(name);
                for (WorldSettings other : plugin.registry().all()) {
                    if (other.nether.equalsIgnoreCase(name)) other.nether = "";
                    if (other.end.equalsIgnoreCase(name)) other.end = "";
                    if (other.respawnWorld.equalsIgnoreCase(name)) other.respawnWorld = "";
                }
                manager.clearLoadError(name);
                boolean saved = plugin.saveRegistry();
                plugin.links().sync();
                done.accept(saved ? null : "save-retry");
            });
        });
    }

    /** Restores an ordinary world into an unused name. The archive is kept until the owner removes it. */
    void restore(String name, String stamp, Consumer<String> done) {
        if (!WorldSettings.validName(name) || !stamp.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}_[0-9]{6}-[0-9]{4}")) {
            done.accept("restore-refused");
            return;
        }
        String problem = manager.checkNewName(name);
        if (problem != null) { done.accept(problem); return; }
        Path base = plugin.owner().getDataFolder().toPath().resolve("backups");
        Path archive = base.resolve(name + "-deleted-" + stamp);
        Path manifest = archive.resolveSibling(archive.getFileName() + ".yml");
        Path destination = paths.folder(name);
        try {
            paths.checkDestructible(destination, protectedFolders(name));
            if (!Files.isDirectory(archive, java.nio.file.LinkOption.NOFOLLOW_LINKS) || !WorldPaths.hasWorldData(archive) && WorldPaths.legacyKind(archive) == null
                    || !Files.isRegularFile(manifest, java.nio.file.LinkOption.NOFOLLOW_LINKS) || Files.exists(archive.resolve(WorldPaths.RESET_MARKER))
                    || WorldPaths.coreWorld(archive)) { done.accept("restore-refused"); return; }
            var yaml = new org.bukkit.configuration.file.YamlConfiguration();
            yaml.load(manifest.toFile());
            if (yaml.getInt("format") != 1 || !name.equals(yaml.getString("name")) || !yaml.isConfigurationSection("settings")) {
                done.accept("restore-refused"); return;
            }
            WorldSettings settings = WorldSettings.read(name, yaml.getConfigurationSection("settings"));
            if (settings.serverWorld || settings.packWorld() || !settings.problems.isEmpty()) { done.accept("restore-refused"); return; }
            manager.holdBackups(name);
            plugin.tasks().async(() -> {
                Path stage = null;
                try {
                    Files.createDirectories(destination.getParent());
                    stage = Files.createTempDirectory(destination.getParent(), ".restore-");
                    WorldPaths.copyTree(archive, stage, false);
                    Path prepared = stage;
                    plugin.tasks().now(() -> {
                        try {
                            if (plugin.registry().error() != null || plugin.registry().contains(name) || WorldManager.loaded(name) != null || Files.exists(destination))
                                throw new IOException("World name or registry changed during restore");
                            Files.move(prepared, destination);
                            plugin.registry().put(settings);
                            var references = yaml.getConfigurationSection("references");
                            if (references != null) for (String origin : references.getKeys(false)) {
                                WorldSettings other = plugin.registry().get(origin);
                                if (other == null) continue;
                                if (other.nether.isEmpty() && !other.netherDisabled && name.equals(references.getString(origin + ".nether"))) other.nether = name;
                                if (other.end.isEmpty() && !other.endDisabled && name.equals(references.getString(origin + ".end"))) other.end = name;
                                if (other.respawnWorld.isEmpty() && name.equals(references.getString(origin + ".respawn-world"))) other.respawnWorld = name;
                            }
                            done.accept(plugin.saveRegistry() ? null : "save-retry");
                        } catch (IOException failure) {
                            plugin.owner().getLogger().log(Level.WARNING, "Restore failed for " + name, failure);
                            done.accept("restore-refused");
                        } finally {
                            manager.releaseBackups(name);
                            plugin.tasks().async(() -> discardStage(prepared));
                        }
                    });
                } catch (IOException failure) {
                    if (stage != null) discardStage(stage);
                    plugin.owner().getLogger().log(Level.WARNING, "Restore failed for " + name, failure);
                    plugin.tasks().now(() -> { manager.releaseBackups(name); done.accept("restore-refused"); });
                }
            });
        } catch (IOException | org.bukkit.configuration.InvalidConfigurationException failure) {
            plugin.owner().getLogger().log(Level.WARNING, "Backup validation failed for " + name, failure);
            done.accept("restore-refused");
        }
    }

    private void discardStage(Path stage) {
        try { WorldPaths.deleteTree(stage); }
        catch (IOException failure) { plugin.owner().getLogger().log(Level.WARNING, "Restore staging cleanup failed for " + stage, failure); }
    }

    /**
     * Regenerates a world: unload, move its chunk data to backups, load again with {@code seed} (null = keep the seed,
     * "random" handled by the caller). The world entry and its properties stay.
     */
    void regenerate(String name, Long seed, Consumer<String> done) {
        regenerate(name, seed, false, done);
    }

    void regenerate(String name, Long seed, boolean scheduled, Consumer<String> done) {
        WorldSettings w = plugin.registry().get(name);
        if (w == null) { done.accept("unknown-world"); return; }
        World world = WorldManager.loaded(name);
        if (world != null && WorldManager.serverWorld(world) || w.serverWorld) { done.accept("server-world"); return; }
        if (manager.busy(name)) { done.accept("busy"); return; }
        if (!w.generator.none() && manager.generators().resolve(w.generator, w.biomeProvider, w.name).failed()) { done.accept("generator-missing"); return; }
        Path folder = manager.folder(name);
        if (world != null) {
            String problem = manager.unload(name);
            if (problem != null) { done.accept(problem); return; }
        }
        try { paths.checkDestructible(folder, protectedFolders(name)); }
        catch (IOException refused) { if (Files.exists(folder)) { plugin.owner().getLogger().warning(refused.getMessage()); done.accept("refused"); return; } }
        manager.holdBackups(name);
        Path target = backupTarget(name, scheduled ? "scheduled" : "regenerated");
        boolean backup = plugin.owner().getConfig().getBoolean("delete.backup", true);
        boolean wasLoaded = world != null;
        plugin.tasks().async(() -> {
            String error = null;
            boolean intact = false;
            try {
                WorldPaths.archiveTerrain(folder, w.kind, target);
                if (!backup) {
                    try { WorldPaths.deleteTree(target); }
                    catch (IOException cleanup) { plugin.owner().getLogger().log(Level.WARNING, "Could not remove temporary backup " + target, cleanup); }
                }
            } catch (IOException failure) {
                error = failure.toString();
                intact = failure.getSuppressed().length == 0 && Files.notExists(folder.resolve(WorldPaths.RESET_MARKER));
                plugin.owner().getLogger().log(Level.WARNING, "Regenerating " + name + " failed. Check " + folder.resolve(WorldPaths.RESET_MARKER) + " and " + target, failure);
            }
            String result = error;
            boolean reopenOriginal = wasLoaded && intact;
            plugin.tasks().now(() -> {
                manager.releaseBackups(name);
                if (result != null) {
                    if (reopenOriginal) manager.load(w);
                    done.accept("regen-failed");
                    return;
                }
                if (seed != null) w.seed = seed;
                w.generation = java.util.UUID.randomUUID().toString();
                w.spawn = null;
                WorldManager.Outcome outcome = w.kind == WorldKind.VOID && w.generator.none() ? recreateVoid(w) : manager.load(w);
                if (!plugin.saveRegistry()) { done.accept("save-retry"); return; }
                done.accept(outcome.world() == null ? (w.customHeight() ? "regenerated-restart" : "load-failed") : null);
            });
        });
    }

    private WorldManager.Outcome recreateVoid(WorldSettings w) {
        plugin.registry().remove(w.name);
        return manager.create(w);
    }

    /** How a world is copied: not loaded (plain copy), unloaded for the copy and loaded again, or copied while loaded. Any thread. */
    enum CloneMode { OFFLINE, RELOAD, LIVE }

    /**
     * A loaded world is unloaded for the copy (all chunks saved and the region files closed, so the copy can never be
     * torn) and loaded again afterwards. Worlds that cannot be unloaded and loaded by us (server worlds, custom build
     * heights, worlds of other plugins) are copied live after a flushed save with auto-save off.
     */
    static CloneMode cloneMode(boolean loaded, boolean serverWorld, WorldSettings from) {
        if (!loaded) return CloneMode.OFFLINE;
        if (serverWorld || from == null || from.serverWorld || from.packWorld() || from.hidden && !from.autoload) return CloneMode.LIVE;
        return CloneMode.RELOAD;
    }

    /** Players in the source world: the admin must confirm (they are moved out, or their latest changes may be missing). */
    static String clonePlayersProblem(CloneMode mode, int players, boolean confirmed) {
        if (mode == CloneMode.OFFLINE || players == 0 || confirmed) return null;
        return mode == CloneMode.RELOAD ? "clone-confirm-evacuate" : "clone-confirm-live";
    }

    /**
     * Copies a world's folder to a new world name and loads it with the same properties. See {@link #cloneMode} for
     * how a loaded source is kept consistent; {@code confirmed}: go on although players are in the source world.
     */
    void cloneWorld(String source, String targetName, boolean confirmed, Consumer<String> done) {
        WorldSettings from = plugin.registry().get(source);
        World world = WorldManager.loaded(source);
        if (from != null && from.packWorld()) { done.accept("clone-height"); return; }
        if (from == null && world == null) { done.accept("unknown-world"); return; }
        String problem = manager.checkNewName(targetName);
        if (problem != null) { done.accept(problem); return; }
        if (manager.busy(source)) { done.accept("busy"); return; }
        Path sourceFolder = manager.folder(source), targetFolder = paths.folder(targetName);
        if (!WorldPaths.strictlyInside(paths.root(), targetFolder)) { done.accept("refused"); return; }
        CloneMode mode = cloneMode(world != null, world != null && WorldManager.serverWorld(world), from);
        String players = clonePlayersProblem(mode, world == null ? 0 : world.getPlayers().size(), confirmed);
        if (players != null) { done.accept(players); return; }
        if (mode == CloneMode.LIVE && !WorldCompat.INSTANCE.canFlush()) { done.accept("clone-live-unsupported"); return; }
        Map<java.util.UUID, Location> displaced = new HashMap<>();
        if (mode == CloneMode.RELOAD) for (Player player : world.getPlayers()) displaced.put(player.getUniqueId(), player.getLocation());
        boolean autoSave = world != null && world.isAutoSave();
        if (mode == CloneMode.RELOAD) {
            String unloaded = manager.unload(source); // saves every chunk and closes the region files
            if (unloaded != null) { done.accept(unloaded); return; }
        } else if (mode == CloneMode.LIVE) {
            WorldCompat.INSTANCE.flush(world); // flush: written to disk before the copy starts, not only queued
            world.setAutoSave(false);
        }
        World live = mode == CloneMode.LIVE ? world : null;
        manager.holdBackups(source);
        manager.holdBackups(targetName);
        plugin.tasks().async(() -> {
            String error = null;
            try { WorldPaths.copyTree(sourceFolder, targetFolder); }
            catch (IOException failure) {
                error = failure.toString();
                plugin.owner().getLogger().log(Level.WARNING, "Cloning " + source + " failed", failure);
                try { WorldPaths.deleteTree(targetFolder); } catch (IOException ignored) { }
            }
            String result = error;
            plugin.tasks().now(() -> {
                manager.releaseBackups(source);
                manager.releaseBackups(targetName);
                if (live != null && Bukkit.getWorld(live.getUID()) != null) live.setAutoSave(autoSave);
                if (mode == CloneMode.RELOAD && manager.load(from).world() == null)
                    plugin.owner().getLogger().warning("World " + source + " could not be loaded again after copying it; load it with /worlds load " + source);
                World reopened = WorldManager.loaded(source);
                if (reopened != null) displaced.forEach((id, previous) -> {
                    Player player = Bukkit.getPlayer(id);
                    if (player == null || !player.getWorld().equals(WorldManager.fallback().getWorld())) return;
                    plugin.dialogs().confirm(plugin.owner(), player, source, plugin.lang().plain(player, "return-copy", "world", source), () -> {
                        if (WorldManager.loaded(source) != reopened) return;
                        previous.setWorld(reopened);
                        plugin.teleports().send(player, previous, ok -> {});
                    }, () -> {}, Player::isOnline);
                });
                if (result != null) { done.accept("clone-failed"); return; }
                WorldSettings copy = copyOf(from, world, targetName);
                WorldManager.Outcome outcome = manager.load(copy);
                if (outcome.world() == null) { done.accept("load-failed"); return; }
                plugin.registry().put(copy);
                done.accept(plugin.saveRegistry() ? null : "save-retry");
            });
        });
    }

    /**
     * Settings of a clone: the source's properties under the new name. A copy of a server world or of an adopted world of
     * another plugin (both registered with autoload off, the latter hidden) is an ordinary world of this plugin, so it
     * loads on start and shows in the selector; without that it was gone after the next restart.
     */
    static WorldSettings copyOf(WorldSettings from, World world, String name) {
        WorldSettings copy = new WorldSettings(name);
        boolean adopted = from != null && (from.serverWorld || from.hidden && !from.autoload);
        if (from != null) {
            org.bukkit.configuration.file.YamlConfiguration yaml = new org.bukkit.configuration.file.YamlConfiguration();
            from.write(yaml);
            copy = WorldSettings.read(name, yaml);
        } else {
            copy.kind = WorldKind.of(world.getEnvironment());
            copy.seed = world.getSeed();
        }
        copy.serverWorld = false;
        copy.reset = "off";
        copy.resetMaintenance = false;
        copy.nether = "";
        copy.end = "";
        copy.netherDisabled = false;
        copy.endDisabled = false;
        copy.displayName = "";
        copy.template = false;
        copy.temporary = false;
        copy.instanceOf = "";
        copy.managedBy = "";
        if (adopted) {
            copy.autoload = true;
            copy.hidden = false;
        }
        return copy;
    }
}
