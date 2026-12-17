package at.esoren.vystormworlds;

import Vystorm.vystorm_core.CoreApi;
import Vystorm.vystorm_core._uiMethods.chat.ChatActions;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import net.kyori.adventure.text.Component;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

/** Operations shared by the command, the menus and the dialogs; every one checks permissions itself. */
final class Actions {
    private final FullMode plugin;

    Actions(FullMode plugin) { this.plugin = plugin; }

    private Vystorm.vystorm_core.lang.Lang lang() { return plugin.lang(); }

    // ------------------------------------------------------------------ travel

    /** A player travels to a world through the selector or {@code /worlds tp}: access check, price confirmation, safe teleport. */
    void travel(Player player, WorldSettings w, boolean preferLast) {
        travel(player, w, preferLast, false, 0);
    }

    void selectorTravel(Player player, WorldSettings w, boolean preferLast) {
        travel(player, w, preferLast, true, 0);
    }

    private void travel(Player player, WorldSettings w, boolean preferLast, boolean selector, double approved) {
        if (selector && plugin.menus().selectorDestination(player, w.name) == null) return;
        World world = WorldManager.ensureLoaded(plugin, w.name);
        Access.Result result = world != null && world.equals(player.getWorld()) ? Access.Result.OK : plugin.rules().access(player, w, world);
        if (result != Access.Result.OK && result != Access.Result.PAY) {
            plugin.rules().explain(player, w, result);
            return;
        }
        double price = result == Access.Result.PAY && !world.equals(player.getWorld()) ? w.price : 0;
        Runnable retry = () -> {
            WorldSettings current = plugin.registry().get(w.name);
            if (current == null) lang().send(player, "world-changed", "world", w.name);
            else travel(player, current, preferLast, selector, price);
        };
        if (price > 0 && price != approved) {
            plugin.dialogs().confirm(plugin.owner(), player, lang().plain(player, "pay-title"),
                    lang().plain(player, "pay-question", "world", Menus.plain(w), "price", plugin.money().format(price)),
                    retry, () -> {}, Player::isOnline);
            return;
        }
        Location target = plugin.teleports().arrival(player, world, w, preferLast);
        // 1.26.0: warmup, cooldown and combat block of the world the player is in
        gated(player, () -> plugin.teleports().land(player, target, spot -> {
            if (selector && plugin.menus().selectorDestination(player, w.name) == null) return;
            if (spot == null) {
                if (preferLast && target.equals(plugin.teleports().last(player, world)) && !target.equals(Teleports.spawn(world, w))) {
                    plugin.dialogs().confirm(plugin.owner(), player, lang().plain(player, "arrival-spawn"),
                            lang().plain(player, "try-spawn", "world", w.name), () -> {
                                WorldSettings current = plugin.registry().get(w.name);
                                if (current != null) travel(player, current, false, selector, approved);
                            }, () -> {}, Player::isOnline);
                }
                return;
            }
            if (plugin.rules().quotedTeleport(player, spot, price, retry))
                plugin.core().compat().platform().sendActionBar(player, lang().component(player, "teleported", "world", Menus.title(w)));
        }));
    }

    /** Through the teleport gate (1.26.0) when there is one. */
    void gated(Player player, Runnable go) {
        TeleportGate gate = plugin.gate();
        if (gate == null) go.run(); else gate.start(player, go);
    }

    void go(Player player, WorldSettings w, World world, boolean preferLast) {
        go(player, w, world, preferLast, ok -> {});
    }

    void go(Player player, WorldSettings w, World world, boolean preferLast, java.util.function.Consumer<Boolean> done) {
        Location target = plugin.teleports().arrival(player, world, w, preferLast);
        plugin.teleports().send(player, target, ok -> {
            if (ok) plugin.core().compat().platform().sendActionBar(player, lang().component(player, "teleported", "world", Menus.title(w)));
            done.accept(ok);
        });
    }

    /**
     * {@code /worlds move FROM TO} (1.25.0): everyone in FROM to the spawn of TO, each with a safe teleport. The entry
     * rules of TO apply as for {@code /worlds tp WORLD PLAYER}. One summary line when all are done.
     */
    void moveAll(CommandSender sender, World from, WorldSettings to, World target) {
        List<Player> players = List.copyOf(from.getPlayers());
        if (players.isEmpty()) { lang().send(sender, "move-nobody", "world", from.getName()); return; }
        int[] counts = new int[2];
        for (Player player : players) {
            lang().send(player, "move-notice", "world", Menus.title(to));
            go(player, to, target, false, ok -> {
                counts[ok && target.equals(player.getWorld()) ? 0 : 1]++;
                if (counts[0] + counts[1] < players.size()) return;
                plugin.audit(sender, from.getName(), (counts[1] > 0 ? "PARTLY " : "") + "/worlds move " + from.getName() + " " + to.name + " (" + counts[0] + "/" + players.size() + ")");
                lang().send(sender, counts[1] == 0 ? "moved-all" : "moved-some", "world", from.getName(), "target", to.name, "count", counts[0], "failed", counts[1]);
            });
        }
    }

    // ------------------------------------------------------------------ changes

    /** After a property change: save, apply to the loaded world, update links and players. */
    boolean changed(WorldSettings w) {
        boolean saved = plugin.saveRegistry();
        World world = WorldManager.loaded(w.name);
        if (world != null) {
            plugin.manager().apply(world, w);
        }
        plugin.links().sync();
        plugin.rules().recheckAll();
        plugin.rules().enforceMaintenance(w);
        return saved;
    }

    /** Sets a property; messages go to the sender. */
    boolean setProperty(CommandSender sender, WorldSettings w, String key, String value) {
        // 1.26.0: one permission per setting, checked now (not only when the command was listed)
        if (Properties.KEYS.contains(key) && !sender.hasPermission(Properties.node(key))) { lang().send(sender, "denied-setting", "key", key, "node", Properties.node(key)); return false; }
        if (Features.blocks(plugin.owner().getConfig(), w, key, value)) { lang().send(sender, Features.OFF); return false; }
        String error = Properties.set(w, key, value, name -> plugin.registry().contains(name) || WorldManager.loaded(name) != null);
        if (error != null) {
            plugin.audit(sender, w.name, "FAILED /worlds set " + w.name + " " + key + " " + value);
            lang().send(sender, error, "key", key, "value", value, "world", value);
            return false;
        }
        if (!changed(w)) { lang().send(sender, "save-retry"); return false; }
        plugin.audit(sender, w.name, "/worlds set " + w.name + " " + key + " " + value);
        lang().send(sender, "property-set", "world", w.name, "key", key, "value", Properties.get(w, key));
        return true;
    }

    /**
     * Applies the world page's pending changes at once (1.21.0): every change is checked first with the rules of
     * {@code /worlds set}, so either all are applied with one save or none. Each change gets its audit line.
     *
     * @return null when applied, else the first problem (nothing was changed)
     */
    PendingChanges.Problem applyAll(CommandSender sender, WorldSettings w, java.util.Map<String, String> changes) {
        java.util.function.Predicate<String> exists = name -> plugin.registry().contains(name) || WorldManager.loaded(name) != null;
        java.util.Map<String, String> checked = new java.util.LinkedHashMap<>();
        for (var entry : changes.entrySet()) {
            if (Properties.KEYS.contains(entry.getKey()) && !sender.hasPermission(Properties.node(entry.getKey())))
                return new PendingChanges.Problem("denied-setting", entry.getKey(), Properties.node(entry.getKey()));
            PendingChanges.Problem problem = PendingChanges.check(w, checked, entry.getKey(), entry.getValue(), plugin.owner().getConfig(), exists);
            if (problem != null) return problem;
            checked.put(entry.getKey(), entry.getValue());
        }
        List<PendingChanges.Change> list = PendingChanges.changes(w, checked, exists);
        if (list.isEmpty()) return plugin.saveRegistry() ? null : new PendingChanges.Problem("save-retry", "", "");
        for (PendingChanges.Change change : list) {
            Properties.set(w, change.key(), checked.get(change.key()), exists);
        }
        if (!changed(w)) return new PendingChanges.Problem("save-retry", "", "");
        for (PendingChanges.Change change : list) plugin.audit(sender, w.name, change.command(w.name));
        return null;
    }

    /** Asks the player to type a word (the world name) to confirm; anything else cancels. */
    void typedConfirm(Player player, String titleKey, String questionKey, String expected, Runnable action) {
        String question = lang().plain(player, questionKey, "world", expected);
        if (questionKey.equals("delete-question") || questionKey.equals("regen-question")) question += " " + lang().plain(player, plugin.backupPolicy());
        plugin.dialogs().prompt(plugin.owner(), player, lang().plain(player, titleKey, "world", expected), question, "", typed -> {
            if (typed != null && typed.strip().equalsIgnoreCase(expected)) action.run();
            else lang().send(player, "confirm-mismatch", "world", expected);
        }, () -> lang().send(player, "cancelled"), p -> p.isOnline() && p.hasPermission("vystormworlds.admin"));
    }

    // ------------------------------------------------------------------ create

    void create(CommandSender sender, CreateRequest request) {
        if (!Features.on(plugin.owner().getConfig(), Features.MANAGEMENT)) { lang().send(sender, Features.OFF); return; }
        if (request.minY() != null && !Features.on(plugin.owner().getConfig(), Features.BUILD_HEIGHT)) { lang().send(sender, Features.OFF); return; }
        if (request.minY() != null && (request.withNether() || request.withEnd())) { lang().send(sender, "height-companions"); return; }
        WorldManager manager = plugin.manager();
        String problem = request.name().length() > 32 ? "bad-name" : manager.checkNewName(request.name());
        if (problem == null && request.withNether()) problem = manager.checkNewName(request.name() + "_nether");
        if (problem == null && request.withEnd()) problem = manager.checkNewName(request.name() + "_the_end");
        if (problem != null) { lang().send(sender, problem, "world", request.name()); return; }
        WorldSettings w = request.settings();
        lang().send(sender, "creating", "world", w.name);
        WorldManager.Outcome outcome = manager.create(w);
        if ("save-retry".equals(outcome.error())) { lang().send(sender, "save-retry"); return; }
        if (outcome.world() == null && outcome.error() == null) {
            plugin.audit(sender, w.name, "/worlds create " + w.name + " (staged for restart)");
            lang().send(sender, "created-restart", "world", w.name, "min", w.minY, "max", w.minY + w.height);
            return;
        }
        if (outcome.world() == null) { plugin.audit(sender, w.name, "FAILED /worlds create " + w.name); lang().send(sender, "create-failed", "world", w.name, "error", plugin.loadDetail(sender, outcome.error())); return; }
        plugin.audit(sender, w.name, "/worlds create " + w.name);
        List<String> extra = new ArrayList<>();
        if (request.withNether() && companion(sender, w, WorldKind.NETHER)) extra.add(w.nether);
        if (request.withEnd() && companion(sender, w, WorldKind.END)) extra.add(w.end);
        if (!plugin.saveRegistry()) { lang().send(sender, "save-retry"); return; }
        plugin.links().sync();
        plugin.core().compat().platform().sendMessage(sender, lang().component(sender, "created", "world", w.name, "type", w.kind.id(), "seed", String.valueOf(w.seed),
                        "extra", extra.isEmpty() ? "-" : String.join(", ", extra))
                .append(Component.space()).append(plugin.core().message().chat().command(lang().plain(sender, "button-tp"), lang().plain(sender, "button-tp-hover"), "/worlds tp " + w.name))
                .append(Component.space()).append(plugin.core().message().chat().command(lang().plain(sender, "button-edit"), lang().plain(sender, "button-edit-hover"), "/worlds edit " + w.name)));
        World world = outcome.world();
        if (manager.spawnPending(world)) {
            lang().send(sender, "spawn-searching", "world", w.name);
            manager.findSpawn(world, checked -> lang().send(sender, "spawn-search-progress", "world", w.name, "count", checked),
                    spawn -> { if (spawn != null) lang().send(sender, "spawn-found", "world", w.name, "x", spawn.getBlockX(), "y", spawn.getBlockY(), "z", spawn.getBlockZ()); });
        }
    }

    boolean companion(CommandSender sender, WorldSettings parent, WorldKind kind) {
        String linked = kind == WorldKind.NETHER ? parent.nether : parent.end;
        if (!linked.isBlank() || parent.kind.environment != World.Environment.NORMAL || parent.packWorld()) {
            lang().send(sender, "links-overworld");
            return false;
        }
        WorldSettings dimension = CreateRequest.companion(parent.name, kind, parent.seed, parent.group, parent.structures);
        String problem = plugin.manager().checkNewName(dimension.name);
        if (problem != null) { lang().send(sender, problem, "world", dimension.name); return false; }
        var result = plugin.manager().create(dimension);
        if (result.world() == null) {
            lang().send(sender, "create-failed", "world", dimension.name, "error", plugin.loadDetail(sender, result.error()));
            if (sender instanceof Player) {
                String command = "/worlds create " + parent.name + " retry-" + kind.id();
                plugin.core().compat().platform().sendMessage(sender, plugin.core().message().chat().command(command, command, command));
            }
            return false;
        }
        if (kind == WorldKind.NETHER) { parent.nether = dimension.name; parent.netherDisabled = false; }
        else { parent.end = dimension.name; parent.endDisabled = false; }
        return true;
    }

    // ------------------------------------------------------------------ destructive

    void delete(CommandSender sender, String name) {
        if (!Features.on(plugin.owner().getConfig(), Features.MANAGEMENT)) { lang().send(sender, Features.OFF); return; }
        lang().send(sender, "deleting", "world", name);
        plugin.manager().delete(name, problem -> {
            plugin.audit(sender, name, (problem == null ? "" : "FAILED ") + "/worlds delete " + name);
            if (problem == null) lang().send(sender, plugin.owner().getConfig().getBoolean("delete.backup", true) ? "deleted-backup" : "deleted", "world", name);
            else lang().send(sender, problem, "world", name);
        });
    }

    void regenerate(CommandSender sender, String name, String seedOption) {
        if (!Features.on(plugin.owner().getConfig(), Features.MANAGEMENT)) { lang().send(sender, Features.OFF); return; }
        Long seed = null;
        if (seedOption != null && !seedOption.isBlank() && !seedOption.equalsIgnoreCase("same")) {
            seed = seedOption.equalsIgnoreCase("random") ? java.util.concurrent.ThreadLocalRandom.current().nextLong() : CreateRequest.seed(seedOption);
        }
        lang().send(sender, "regenerating", "world", name);
        plugin.manager().regenerate(name, seed, problem -> {
            plugin.audit(sender, name, ((problem == null || "regenerated-restart".equals(problem)) ? "" : "FAILED ") + "/worlds regen " + name);
            if (problem == null) lang().send(sender, "regenerated", "world", name);
            else lang().send(sender, problem, "world", name);
        });
    }

    // ------------------------------------------------------------------ overview

    /** Clickable admin list: every known world with state, players, chunks and buttons. */
    void list(CommandSender sender) {
        List<WorldSettings> all = new ArrayList<>(plugin.registry().all());
        all.sort(Comparator.comparing((WorldSettings w) -> WorldManager.loaded(w.name) == null).thenComparing(w -> w.name));
        lang().send(sender, "list-header", "count", all.size(), "tps", tps(plugin.core().compat().platform()));
        for (WorldSettings w : all) {
            World world = WorldManager.loaded(w.name);
            String state = world != null ? "loaded" : plugin.manager().busy(w.name) ? "busy" : plugin.manager().loadError(w.name) != null ? "error" : "unloaded";
            Component line = lang().component(sender, "list-entry-" + state, "world", w.name, "type", w.kind.id(), "group", w.group,
                    "players", world == null ? 0 : world.getPlayers().size(), "chunks", world == null ? 0 : world.getLoadedChunks().length,
                    "entities", world == null ? 0 : world.getEntities().size(), "error", String.valueOf(plugin.loadDetail(sender, plugin.manager().loadError(w.name))));
            if (sender instanceof Player) {
                if (world != null) line = line.append(Component.space()).append(plugin.core().message().chat().command(lang().plain(sender, "button-tp"), lang().plain(sender, "button-tp-hover"), "/worlds tp " + w.name));
                line = line.append(Component.space()).append(plugin.core().message().chat().command(lang().plain(sender, "button-edit"), lang().plain(sender, "button-edit-hover"), "/worlds edit " + w.name));
                line = line.append(Component.space()).append(plugin.core().message().chat().command(lang().plain(sender, "button-info"), lang().plain(sender, "button-info-hover"), "/worlds info " + w.name));
                if (world == null) line = line.append(Component.space()).append(plugin.core().message().chat().command(lang().plain(sender, "button-load"), lang().plain(sender, "button-load-hover"), "/worlds load " + w.name));
                else if (!WorldManager.serverWorld(world)) line = line.append(Component.space()).append(plugin.core().message().chat().command(lang().plain(sender, "button-unload"), lang().plain(sender, "button-unload-hover"), "/worlds unload " + w.name));
            }
            plugin.core().compat().platform().sendMessage(sender, line);
        }
        if (sender instanceof Player) plugin.core().compat().platform().sendMessage(sender, plugin.core().message().chat().command(lang().plain(sender, "button-create"), lang().plain(sender, "button-create-hover"), "/worlds create")
                .append(Component.space()).append(plugin.core().message().chat().command(lang().plain(sender, "button-import"), lang().plain(sender, "button-import-hover"), "/worlds import")));
    }

    static String tps(Vystorm.vystorm_core.compat.PlatformCompatInterface platform) {
        try {
            double tps = platform.getTPS()[0];
            return String.format(Locale.ROOT, "%.1f TPS, %.1f ms", Math.min(20, tps), platform.getAverageTickTime());
        } catch (RuntimeException | LinkageError unknown) { return "?"; }
    }

    void retention(CommandSender sender, String name, String keepText, boolean apply) {
        if (!sender.hasPermission("vystormworlds.admin")) { lang().send(sender, "denied"); return; }
        int keep;
        try { keep = Integer.parseInt(keepText); }
        catch (NumberFormatException invalid) { keep = -1; }
        if (keep < 0 || !WorldSettings.validName(name)) { lang().send(sender, "bad-value", "key", "backups", "value", keepText); return; }
        int retained = keep;
        var folder = plugin.owner().getDataFolder().toPath().resolve("backups");
        plugin.tasks().async(() -> {
            try {
                var preview = WorldResets.deletionPreview(folder, name, retained);
                plugin.tasks().now(() -> {
                    if (sender instanceof Player p && !p.isOnline()) return;
                    lang().send(sender, "backup-preview", "size", new WorldResets.Backups(0, 0, preview.bytes()).size(), "world", name,
                            "names", preview.selected().stream().map(p -> p.getFileName().toString()).toList());
                    if (!apply || preview.selected().isEmpty()) return;
                    Runnable prune = () -> {
                        if (!sender.hasPermission("vystormworlds.admin")) return;
                        if (!plugin.manager().holdBackups(name)) { lang().send(sender, "busy", "world", name); return; }
                        plugin.tasks().async(() -> {
                            try {
                                for (var backup : preview.selected()) {
                                    WorldPaths.deleteTree(backup);
                                    java.nio.file.Files.deleteIfExists(backup.resolveSibling(backup.getFileName() + ".yml"));
                                }
                                plugin.tasks().now(() -> lang().send(sender, "backup-pruned", "count", preview.selected().size()));
                            } catch (java.io.IOException failure) { backupError(sender, name, failure); }
                            finally { plugin.tasks().now(() -> plugin.manager().releaseBackups(name)); }
                        });
                    };
                    if (sender instanceof Player p) typedConfirm(p, "delete-title", "backup-confirm", name, prune);
                    else prune.run();
                });
            } catch (java.io.IOException | java.io.UncheckedIOException failure) { backupError(sender, name, failure); }
        });
    }

    private void backupError(CommandSender sender, String name, Exception failure) {
        plugin.owner().getLogger().log(java.util.logging.Level.WARNING, "Backup maintenance failed for " + name, failure);
        plugin.tasks().now(() -> lang().send(sender, "backup-error", "world", name));
    }

    void info(CommandSender sender, WorldSettings w) {
        World world = WorldManager.loaded(w.name);
        lang().send(sender, "info-header", "world", w.name, "title", Menus.title(w));
        lang().send(sender, "info-state", "state", world != null ? lang().plain(sender, "state-loaded") : lang().plain(sender, "state-unloaded"),
                "type", w.kind.id(), "seed", String.valueOf(w.seed), "generator", w.generator.none() ? "-" : w.generator.toString(),
                "group", w.group, "height", w.customHeight() ? w.minY + ".." + (w.minY + w.height) : "-");
        if (world != null) lang().send(sender, "info-load", "players", world.getPlayers().size(), "chunks", world.getLoadedChunks().length,
                "entities", world.getEntities().size(), "tiles", java.util.Arrays.stream(world.getLoadedChunks()).mapToInt(chunk -> chunk.getTileEntities().length).sum(), "tps", tps(plugin.core().compat().platform()));
        String error = plugin.loadDetail(sender, plugin.manager().loadError(w.name));
        if (error != null) lang().send(sender, "info-error", "error", error);
        StringBuilder props = new StringBuilder();
        for (String key : Properties.KEYS) props.append(props.isEmpty() ? "" : ", ").append(key).append('=').append(Properties.get(w, key));
        lang().send(sender, "info-properties", "properties", props.toString());
        // backups: counted off the server thread (a world copy can be thousands of files), answered on it
        java.nio.file.Path folder = plugin.owner().getDataFolder().toPath().resolve("backups");
        int keep = Math.clamp(plugin.owner().getConfig().getInt("reset.keep-backups", 3), 0, 100);
        plugin.tasks().async(() -> {
            WorldResets.Backups backups = WorldResets.backups(folder, w.name);
            if (backups.count() == 0) return;
            plugin.tasks().now(() -> {
                if (sender instanceof Player p && !p.isOnline()) return;
                lang().send(sender, "info-backups", "regenerated", backups.regenerated(), "deleted", backups.deleted(),
                        "keep", keep, "size", backups.size());
            });
        });
    }

    /** Importable folders as clickable lines. */
    void importList(CommandSender sender) {
        if (!Features.on(plugin.owner().getConfig(), Features.MANAGEMENT)) { lang().send(sender, Features.OFF); return; }
        List<WorldPaths.Candidate> candidates = plugin.manager().paths().candidates(plugin.usedNames());
        // 1.25.0: an admin who types /worlds import after switching from Multiverse learns about the one-step import
        if (MultiverseImport.present(plugin.migration().pluginsFolder())) lang().send(sender, "mv-found", "label", "worlds");
        if (candidates.isEmpty()) { lang().send(sender, "import-none"); return; }
        lang().send(sender, "import-header", "count", candidates.size());
        for (WorldPaths.Candidate c : candidates) {
            Component line = lang().component(sender, c.legacy() ? "import-entry-legacy" : "import-entry", "world", c.name(), "type", c.kind().id());
            if (sender instanceof Player) line = line.append(Component.space())
                    .append(plugin.core().message().chat().command(lang().plain(sender, "button-import-one"), lang().plain(sender, "button-import-one-hover"), "/worlds import " + c.name() + " " + c.kind().id()));
            plugin.core().compat().platform().sendMessage(sender, line);
        }
    }

    void importWorld(CommandSender sender, String name, List<String> options) {
        if (!Features.on(plugin.owner().getConfig(), Features.MANAGEMENT)) { lang().send(sender, Features.OFF); return; }
        WorldPaths.Candidate candidate = null;
        for (WorldPaths.Candidate c : plugin.manager().paths().candidates(plugin.usedNames()))
            if (c.name().equalsIgnoreCase(name)) candidate = c;
        if (candidate == null) { lang().send(sender, "import-unknown", "world", name); return; }
        CreateRequest.Parsed parsed = CreateRequest.parse(candidate.name(), options, plugin.defaultGroup());
        if (parsed.error() != null) { lang().send(sender, parsed.error(), "token", parsed.token()); return; }
        WorldSettings w = parsed.request().settings();
        w.minY = null;
        w.height = null;
        boolean kindGiven = options.stream().anyMatch(o -> o.indexOf(':') < 0 && WorldKind.parse(o) != null);
        if (!kindGiven) w.kind = candidate.kind();
        if (w.generator.none()) {
            String[] bukkit = Generators.configured(Generators.PAPER_GLOBAL, Generators.BUKKIT_YML, candidate.name());
            try { w.generator = GeneratorSpec.parse(bukkit[0]); } catch (IllegalArgumentException ignored) { }
            if (w.biomeProvider.isBlank()) w.biomeProvider = bukkit[1];
            if (!w.generator.none()) lang().send(sender, "import-bukkit-generator", "generator", w.generator.toString());
        }
        lang().send(sender, "importing", "world", w.name);
        plugin.manager().importWorld(candidate, w, outcome -> {
            if ("save-retry".equals(outcome.error())) { lang().send(sender, "save-retry"); return; }
            if (outcome.world() != null) { plugin.audit(sender, w.name, "/worlds import " + w.name); lang().send(sender, "imported", "world", w.name); }
            else {
                plugin.audit(sender, w.name, "FAILED /worlds import " + w.name);
                lang().send(sender, "create-failed", "world", w.name, "error", plugin.loadDetail(sender, outcome.error()));
            }
        });
    }
}
