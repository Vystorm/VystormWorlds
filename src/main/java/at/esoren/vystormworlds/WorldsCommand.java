package at.esoren.vystormworlds;

import Vystorm.vystorm_core.commands.Arg;
import Vystorm.vystorm_core.commands.CommandContext;
import Vystorm.vystorm_core.commands.CommandSpec;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

/** {@code /worlds} (aliases {@code /vw}, {@code /mvw}). Players get menus; admins get every operation as command too. */
final class WorldsCommand {
    private static final List<String> ADMIN = List.of("admin", "list", "info", "groups", "create", "import", "load", "unload", "delete", "regen",
            "clone", "set", "edit", "settings", "setspawn", "link", "generators", "generator", "height", "zones", "pregen", "reload", "template", "move", "instance", "reset");
    private static final List<String> PLAYER = List.of("menu", "tp", "spawn", "arrival", "favorite", "favorites", "help", "visit", "leave");

    static final String USE_NODE = "vystormworlds.use", ADMIN_NODE = "vystormworlds.admin";

    /** The node {@link #dispatch} checks for a subcommand (1.21.0: the menu asks the same, see {@link MenuAccess}). */
    static String nodeOf(String sub) { return PLAYER.contains(sub) ? USE_NODE : ADMIN_NODE; }

    /** Subcommands that change worlds or files: each run is written to the audit log (1.21.0). */
    static final List<String> AUDITED = List.of("setspawn", "reload");

    private final FullMode plugin;

    WorldsCommand(FullMode plugin) { this.plugin = plugin; }

    private Actions actions() { return plugin.menus().actions(); }

    private void send(CommandSender sender, String key, Object... placeholders) { plugin.lang().send(sender, key, placeholders); }

    /** The world a clone message is about: name problems ("exists", "folder-exists") concern the new name, not the source. */
    static String cloneSubject(String problem, String source, String target) {
        return "exists".equals(problem) || "folder-exists".equals(problem) ? target : source;
    }

    private WorldSettings world(CommandSender sender, String name) {
        WorldSettings w = plugin.registry().get(name);
        if (w == null) {
            World loaded = WorldManager.loaded(name);
            if (loaded != null) w = plugin.settings(loaded);
        }
        if (w == null) send(sender, "unknown-world", "world", name);
        return w;
    }

    /** The old dispatch on English subcommand ids; Core hands it the canonical arguments (see {@link #commandSpec}). */
    void run(CommandSender sender, String label, String[] args) {
        if (plugin.folia()) { folia(sender, label, args); return; }
        dispatch(sender, label, args);
    }

    /** Folia (1.26.0): what runs there; everything else needs parts that are off on Folia. */
    static final java.util.Set<String> FOLIA_SUBS = java.util.Set.of("zones", "pregen", "help", "generators",
            // 1.25.0: worlds made at the next start, their list, teleports and menu (FoliaWorlds)
            "create", "delete", "list", "tp", "spawn", "setspawn", "menu", "admin");
    /** what needs worlds created, loaded or unloaded while the server runs */
    static final java.util.Set<String> RUNTIME_SUBS = java.util.Set.of("create", "import", "load", "unload", "delete", "regen", "clone",
            "instance", "reset", "template", "visit", "leave", "generator", "height");

    static boolean foliaAllows(String sub) { return FOLIA_SUBS.contains(sub); }

    /** Folia: one clear message for what is off; the rest runs on the global thread, where the plugin's own state lives. */
    private void folia(CommandSender sender, String label, String[] args) {
        String sub = args.length == 0 ? (sender instanceof Player ? "menu" : "list") : args[0].toLowerCase(Locale.ROOT);
        if (!foliaAllows(sub)) {
            if (RUNTIME_SUBS.contains(sub)) {
                Sched.unsupported(plugin.owner(), Sched.RUNTIME_WORLDS, "/worlds " + sub);
                send(sender, "folia-runtime-worlds", "label", label, "sub", sub);
            } else send(sender, "folia-off", "label", label, "sub", sub);
            return;
        }
        String[] copy = args.length == 0 ? new String[] {sub} : args.clone();
        // the console already runs on the global thread (its answer then reaches RCON too); a player's command goes there
        if (Sched.ownsGlobal()) dispatch(sender, label, copy);
        else plugin.sched().global(() -> dispatch(sender, label, copy));
    }

    private boolean dispatch(CommandSender sender, String label, String[] args) {
        String sub = args.length == 0 ? (sender instanceof Player ? "menu" : "list") : args[0].toLowerCase(Locale.ROOT);
        if (ADMIN.contains(sub) && !sender.hasPermission("vystormworlds.admin")) { send(sender, "denied"); return true; }
        if (PLAYER.contains(sub) && !sender.hasPermission("vystormworlds.use")) { send(sender, "denied"); return true; }
        if (plugin.registry().error() != null && List.of("create", "import", "delete", "regen", "clone", "set", "link", "zones").contains(sub)) {
            send(sender, "registry-broken", "error", plugin.registry().error());
            return true;
        }
        for (String key : switchesOf(sub, args)) {
            if (!Features.on(plugin.owner().getConfig(), key)) { send(sender, Features.OFF); return true; }
        }
        if (audited(sub, args) && (!sub.equals("tp") || sender.hasPermission(ADMIN_NODE))) {
            String world = sub.equals("setspawn") && sender instanceof Player p ? p.getWorld().getName() : AuditLog.worldOf(sub, args);
            plugin.audit(sender, world, "ATTEMPT /worlds " + String.join(" ", args));
        }
        if (plugin.folia() && FoliaWorlds.SUBS.contains(sub)) { plugin.foliaWorlds().run(sender, label, sub, args); return true; }
        switch (sub) {
            case "instance" -> instance(sender, label, args);
            case "reset" -> {
                if (args.length < 2 || args.length > 3) { send(sender, "usage-reset", "label", label); return true; }
                String template = args.length > 2 ? args[2] : null;
                send(sender, "reset-started", "world", args[1]);
                plugin.instances().reset(args[1], template, r -> {
                    plugin.audit(sender, args[1], (r.error() == null ? "" : "FAILED ") + "/worlds " + String.join(" ", args));
                    WorldSettings w = plugin.registry().get(args[1]);
                    send(sender, r.error() == null ? "reset-done" : r.error(), "world", args[1], "template", w == null ? "-" : w.instanceOf.isEmpty() ? String.valueOf(template) : w.instanceOf);
                });
            }
            case "template" -> {
                if (!Features.on(plugin.owner().getConfig(), Features.TEMPLATES)) send(sender, Features.OFF);
                else if (plugin.templates() == null) send(sender, "template-failed"); else plugin.templates().command(sender, args);
            }
            case "visit" -> {
                if (!(sender instanceof Player p)) { send(sender,"player-only"); return true; }
                // only new visits are refused; /worlds leave and the visit timer keep working for players already inside
                if (!Features.on(plugin.owner().getConfig(), Features.TEMPLATES)) send(sender, Features.OFF);
                else if (plugin.templates() == null) send(sender,"template-failed"); else plugin.templates().visit(p,args.length>1?args[1]:null);
            }
            case "leave" -> {
                if (!(sender instanceof Player p)) { send(sender,"player-only"); return true; }
                if (plugin.templates() == null) send(sender,"template-failed"); else plugin.templates().leave(p);
            }
            case "menu" -> { if (sender instanceof Player p) plugin.menus().selector(p, 0); else send(sender, "player-only"); }
            case "admin" -> {
                if (sender instanceof Player p && args.length == 3 && args[1].equalsIgnoreCase("alerts")
                        && List.of("all", "failures", "off").contains(args[2].toLowerCase(Locale.ROOT))) {
                    plugin.resets().alerts(p, args[2].toLowerCase(Locale.ROOT));
                    send(p, "reset-alerts", "value", args[2]);
                } else if (sender instanceof Player p) plugin.menus().admin(p, 0);
                else actions().list(sender);
            }
            case "help" -> help(sender, label);
            case "tp" -> tp(sender, args);
            case "favorites" -> { if (sender instanceof Player p) plugin.menus().selector(p, 0, true); else send(sender, "player-only"); }
            case "favorite" -> {
                if (!(sender instanceof Player p)) { send(sender, "player-only"); return true; }
                if (args.length > 2) { send(sender, "usage-favorite"); return true; }
                plugin.menus().favorite(p, args.length == 2 ? args[1] : p.getWorld().getName());
            }
            case "arrival" -> {
                if (!(sender instanceof Player p)) { send(sender, "player-only"); return true; }
                if (args.length == 3 && args[1].equalsIgnoreCase("title") && List.of("on", "off").contains(args[2].toLowerCase(Locale.ROOT))) {
                    var key = new org.bukkit.NamespacedKey(plugin.owner(), "hide_arrival_title");
                    if (args[2].equalsIgnoreCase("on")) p.getPersistentDataContainer().remove(key);
                    else p.getPersistentDataContainer().set(key, org.bukkit.persistence.PersistentDataType.BYTE, (byte) 1);
                    send(p, "title-preference", "value", args[2]);
                    return true;
                }
                if (args.length != 2 || !List.of("spawn", "last").contains(args[1].toLowerCase(Locale.ROOT))) {
                    send(sender, "usage-arrival", "label", label);
                    return true;
                }
                boolean spawn = args[1].equalsIgnoreCase("spawn");
                plugin.teleports().preferSpawn(p, spawn);
                send(sender, spawn ? "arrival-spawn" : "arrival-last");
            }
            case "spawn" -> {
                if (!(sender instanceof Player p)) { send(sender, "player-only"); return true; }
                actions().gated(p, () -> plugin.teleports().send(p, Teleports.spawn(p.getWorld(), plugin.settings(p.getWorld())), ok -> { }));
            }
            case "list" -> actions().list(sender);
            case "info" -> {
                if ((args.length == 4 || args.length == 5 && args[4].equalsIgnoreCase("apply")) && args[2].equalsIgnoreCase("backups")) {
                    actions().retention(sender, args[1], args[3], args.length == 5);
                    return true;
                }
                WorldSettings w = args.length > 1 ? world(sender, args[1]) : sender instanceof Player p ? plugin.settings(p.getWorld()) : null;
                if (w != null) actions().info(sender, w);
                else if (args.length <= 1) send(sender, "usage-info", "label", label);
            }
            case "groups" -> {
                if (args.length > 1 && args[1].equalsIgnoreCase("preview")) previewGroups(sender, args);
                else if (args.length > 1 && args[1].equalsIgnoreCase("selftest")) selfTest(sender);
                else if (args.length > 1 && args[1].equalsIgnoreCase("snapshots")) snapshots(sender, label, args);
                else if (args.length > 1 && args[1].equalsIgnoreCase("restore")) restore(sender, label, args);
                else groups(sender);
            }
            case "create" -> {
                if (args.length < 2) {
                    if (sender instanceof Player p) plugin.menus().createDialog(p);
                    else send(sender, "usage-create", "label", label);
                    return true;
                }
                if (args.length == 3 && List.of("retry-nether", "retry-end").contains(args[2])) {
                    WorldSettings parent = world(sender, args[1]);
                    if (parent != null && actions().companion(sender, parent, args[2].equals("retry-nether") ? WorldKind.NETHER : WorldKind.END)) {
                        boolean saved = plugin.saveRegistry();
                        plugin.links().sync();
                        send(sender, saved ? "loaded" : "save-retry", "world", args[2].equals("retry-nether") ? parent.nether : parent.end);
                    }
                    return true;
                }
                CreateRequest.Parsed parsed = CreateRequest.parse(args[1], Arrays.asList(args).subList(2, args.length), plugin.newGroup(args[1]));
                if (parsed.error() != null) send(sender, parsed.error(), "token", parsed.token());
                else actions().create(sender, parsed.request());
            }
            case "import" -> {
                if (args.length >= 2 && args[1].equalsIgnoreCase("multiverse")) {
                    if (args.length > 2 && args[2].equalsIgnoreCase("apply")) plugin.migration().apply(sender);
                    else plugin.migration().check(sender);
                } else if (args.length == 3 && args[2].startsWith("backup:")) {
                    plugin.manager().restore(args[1], args[2].substring(7), problem -> {
                        plugin.audit(sender, args[1], (problem == null ? "" : "FAILED ") + "/worlds " + String.join(" ", args));
                        send(sender, problem == null ? "restored-world" : problem, "world", args[1]);
                    });
                } else if (args.length < 2) actions().importList(sender);
                else actions().importWorld(sender, args[1], Arrays.asList(args).subList(2, args.length));
            }
            case "load" -> {
                if (args.length < 2) { send(sender, "usage-world", "label", label, "sub", sub); return true; }
                WorldSettings w = world(sender, args[1]);
                if (w == null) return true;
                if (WorldManager.loaded(w.name) != null) { send(sender, "already-loaded", "world", w.name); return true; }
                WorldManager.Outcome outcome = plugin.manager().load(w);
                if (outcome.world() != null) { plugin.links().sync(); boolean saved = plugin.saveRegistry(); if (saved) plugin.audit(sender, w.name, "/worlds load " + w.name); send(sender, saved ? "loaded" : "save-retry", "world", w.name); }
                else {
                    plugin.audit(sender, w.name, "FAILED /worlds load " + w.name);
                    send(sender, "create-failed", "world", w.name, "error", plugin.loadDetail(sender, outcome.error()));
                }
            }
            case "unload" -> {
                if (args.length < 2 || args.length > 3 || args.length == 3 && !args[2].equalsIgnoreCase("confirm")) {
                    send(sender, "usage-unload", "label", label);
                    return true;
                }
                World loaded = WorldManager.loaded(args[1]);
                int players = loaded == null ? 0 : loaded.getPlayers().size();
                if (players > 0 && !WorldManager.serverWorld(loaded) && args.length == 2) {
                    if (sender instanceof Player p) {
                        plugin.dialogs().confirm(plugin.owner(), p, plugin.lang().plain(p, "page-unload"),
                                plugin.lang().plain(p, "page-unload-players", "world", args[1], "players", players),
                                () -> run(p, label, new String[]{"unload", args[1], "confirm"}), () -> {}, Player::isOnline);
                    } else send(sender, "unload-confirm", "label", label, "world", args[1], "players", players);
                    return true;
                }
                String problem = plugin.manager().unload(args[1]);
                plugin.audit(sender, args[1], (problem == null ? "" : "FAILED ") + "/worlds unload " + args[1]);
                send(sender, problem == null ? "unloaded" : problem, "world", args[1]);
            }
            case "move" -> {
                if (args.length != 3) { send(sender, "usage-move", "label", label); return true; }
                World from = WorldManager.loaded(args[1]);
                if (from == null) { send(sender, "not-loaded", "world", args[1]); return true; }
                WorldSettings to = world(sender, args[2]);
                if (to == null) return true;
                World target = WorldManager.ensureLoaded(plugin, to.name);
                if (target == null) { send(sender, "not-loaded", "world", to.name); return true; }
                if (target.equals(from)) { send(sender, "move-same", "world", to.name); return true; }
                actions().moveAll(sender, from, to, target);
            }
            case "delete" -> destructive(sender, args, label, true);
            case "regen" -> destructive(sender, args, label, false);
            case "clone" -> {
                if (args.length < 3) { send(sender, "usage-clone", "label", label); return true; }
                send(sender, "cloning", "world", args[1], "target", args[2]);
                boolean confirmed = args.length > 3 && args[3].equalsIgnoreCase("confirm");
                String target = args[2].toLowerCase(Locale.ROOT);
                plugin.manager().cloneWorld(args[1], target, confirmed, problem -> {
                    plugin.audit(sender, args[1], (problem == null ? "" : "FAILED ") + "/worlds clone " + args[1] + " " + target);
                    send(sender, problem == null ? "cloned" : problem, "world", cloneSubject(problem, args[1], target), "target", target, "label", label);
                    WorldSettings source = plugin.registry().get(args[1]);
                    if (problem == null && sender instanceof Player && source != null && !source.reset.equals("off"))
                        send(sender, "clone-reset", "schedule", source.reset, "world", target);
                });
            }
            case "set" -> {
                if (args.length < 3) { send(sender, "usage-set", "label", label); properties(sender); return true; }
                WorldSettings w = world(sender, args[1]);
                if (w == null) return true;
                if (args[2].equalsIgnoreCase("build-height") || args[2].equalsIgnoreCase("generator") || args[2].equalsIgnoreCase("seed")) {
                    send(sender, "fixed-at-creation", "key", args[2]);
                    return true;
                }
                actions().setProperty(sender, w, args[2].toLowerCase(Locale.ROOT), args.length > 3 ? String.join(" ", Arrays.copyOfRange(args, 3, args.length)) : "");
            }
            case "link" -> {
                if (args.length < 4 || !List.of("nether", "end").contains(args[2].toLowerCase(Locale.ROOT))) { send(sender, "usage-link", "label", label); return true; }
                WorldSettings w = world(sender, args[1]);
                if (w != null) actions().setProperty(sender, w, args[2].toLowerCase(Locale.ROOT), args[3]);
            }
            case "edit", "settings" -> {
                if (!(sender instanceof Player p)) { send(sender, "player-only"); return true; }
                WorldSettings w = args.length > 1 ? world(sender, args[1]) : plugin.settings(p.getWorld());
                if (w == null) return true;
                if (sub.equals("edit")) plugin.menus().world(p, w.name);
                else WorldSection.open(plugin, p, w.name);
            }
            case "setspawn" -> {
                if (!(sender instanceof Player p)) { send(sender, "player-only"); return true; }
                WorldSettings w = plugin.settings(p.getWorld());
                if (w == null) { send(sender, "unknown-world", "world", p.getWorld().getName()); return true; }
                Location at = p.getLocation();
                w.spawn = new WorldSettings.Spawn(at.getX(), at.getY(), at.getZ(), at.getYaw(), at.getPitch());
                if (!actions().changed(w)) { send(sender, "save-retry"); return true; }
                plugin.audit(sender, w.name, "/worlds setspawn");
                send(sender, "spawn-set", "world", w.name, "x", at.getBlockX(), "y", at.getBlockY(), "z", at.getBlockZ());
            }
            case "generators" -> generators(sender);
            case "generator" -> plugin.generatorSwitch().command(sender, label, args);
            case "height" -> plugin.deepHeight().command(sender, label, args);
            case "pregen" -> plugin.pregen().command(sender, label, args);
            case "zones" -> {
                if (args.length < 2) { send(sender, "usage-zones", "label", label); return true; }
                WorldSettings w = world(sender, args[1]);
                if (w != null) plugin.zones().command(sender, w, label, args);
            }
            case "reload" -> {
                if (args.length == 2 && args[1].equalsIgnoreCase("retry-save") && plugin.unsavedRegistry() && !plugin.saveRegistry()) { send(sender, "save-retry"); return true; }
                plugin.reload();
                plugin.audit(sender, "", (plugin.unsavedRegistry() || plugin.registry().error() != null || plugin.configProblem() != null ? "FAILED " : "") + "/worlds reload");
                if (plugin.unsavedRegistry()) { send(sender, "save-retry"); return true; }
                if (plugin.configProblem() != null) send(sender, "config-broken", "file", "config.yml", "problem", plugin.configProblem());
                if (plugin.registry().error() != null) send(sender, "registry-broken", "error", plugin.registry().error());
                else if (plugin.configProblem() == null) send(sender, "reloaded", "count", plugin.registry().all().size());
            }
            default -> {
                // "/worlds <world>" travels there
                // 1.26.0: subcommands of add-ons (Virtual Worlds) come before world names
                if (VystormWorldsApi.runSubcommand(sender, label, args)) return true;
                WorldSettings w = plugin.registry().get(args[0]);
                if (w != null && sender instanceof Player p && sender.hasPermission("vystormworlds.use") && !w.hidden) {
                    if (!Features.on(plugin.owner().getConfig(), Features.SELECTOR)) send(sender, Features.OFF);
                    else actions().travel(p, w, true);
                }
                else help(sender, label);
            }
        }
        return true;
    }

    /**
     * The feature switches a subcommand needs (1.17.0); an empty list for the ones that always work (help, list,
     * info, groups, generators, reload, set, setspawn, link) and for those with their own check (template, visit).
     * {@code tp WORLD PLAYER} is an admin tool and needs no switch.
     */
    static List<String> switchesOf(String sub, String[] args) {
        return switch (sub) {
            case "create", "import", "load", "unload", "delete", "regen", "clone", "zones", "generator", "height", "move" -> List.of(Features.MANAGEMENT);
            case "instance", "reset" -> List.of(Features.MANAGEMENT, Features.INSTANCES);
            case "admin", "edit", "settings" -> List.of(Features.ADMIN_MENU);
            case "menu", "spawn" -> List.of(Features.SELECTOR);
            case "tp" -> args.length > 2 ? List.of() : List.of(Features.SELECTOR);
            case "favorite", "favorites" -> List.of(Features.SELECTOR, Features.FAVORITES);
            case "arrival" -> args.length > 1 && args[1].equalsIgnoreCase("title") ? List.of() : List.of("teleport.return-to-last-position");
            default -> List.of();
        };
    }

    /**
     * Whether a run is written to the audit log: commands that change worlds or files, {@code template} only for
     * create/open/close, {@code tp WORLD PLAYER} (moves someone else); never a bare usage line.
     */
    static boolean audited(String sub, String[] args) {
        if (sub.equals("tp")) return args.length > 2;
        if (sub.equals("template")) return args.length > 1 && List.of("create", "open", "close", "duration", "retire").contains(args[1].toLowerCase(Locale.ROOT));
        if (sub.equals("move")) return args.length > 2;
        // instance and reset are written when they really ran (with the outcome)
        if (sub.equals("instance") || sub.equals("reset")) return false;
        if (sub.equals("create") || sub.equals("import") || sub.equals("set") || sub.equals("link") || sub.equals("clone")
                || sub.equals("load") || sub.equals("unload")) return args.length > 1;
        // delete and regen are written when they really run (after the typed name), in Actions
        return AUDITED.contains(sub);
    }

    /** The switches that decide whether a subcommand is listed in tab completion and help. */
    static List<String> listingSwitches(String sub) {
        List<String> keys = new ArrayList<>(switchesOf(sub, new String[0]));
        if (sub.equals("template") || sub.equals("visit")) keys.add(Features.TEMPLATES);
        return keys;
    }

    /** Whether a subcommand's feature is switched off NOW (asked by Core at every completion; reload updates the config). */
    boolean offNow(String sub) {
        if (plugin.folia() && !foliaAllows(sub)) return true;
        for (String key : listingSwitches(sub)) if (!Features.on(plugin.owner().getConfig(), key)) return true;
        return false;
    }

    /** The current state of every switch that decides a listing; a reload that changes it refreshes the command lists. */
    static java.util.Map<String, Boolean> listing(org.bukkit.configuration.ConfigurationSection config) {
        java.util.Map<String, Boolean> state = new java.util.TreeMap<>();
        for (String sub : SUBS) for (String key : listingSwitches(sub)) state.put(key, Features.on(config, key));
        return state;
    }

    private void tp(CommandSender sender, String[] args) {
        if (args.length < 2) { send(sender, "usage-tp"); return; }
        WorldSettings w = world(sender, args[1]);
        if (w == null) return;
        if (args.length > 2) {
            if (!sender.hasPermission("vystormworlds.admin")) { send(sender, "denied"); return; }
            Player target = plugin.owner().getServer().getPlayerExact(args[2]);
            if (target == null) { send(sender, "player-offline", "player", args[2]); return; }
            World world = WorldManager.ensureLoaded(plugin, w.name);
            if (world == null) { send(sender, "not-loaded", "world", w.name); return; }
            actions().go(target, w, world, false, ok -> {
                plugin.audit(sender, w.name, (ok ? "" : "FAILED ") + "/worlds " + String.join(" ", args));
                send(sender, ok ? "sent" : "send-failed", "player", target.getName(), "world", w.name);
            });
            return;
        }
        if (!(sender instanceof Player p)) { send(sender, "player-only"); return; }
        if (w.hidden && !p.hasPermission("vystormworlds.admin")) { send(sender, "unknown-world", "world", args[1]); return; }
        actions().travel(p, w, true);
    }

    /** {@code /worlds instance list | edit TEMPLATE on|off | close INSTANCE | TEMPLATE [NAME]} (1.26.0). */
    private void instance(CommandSender sender, String label, String[] args) {
        Instances instances = plugin.instances();
        String action = args.length > 1 ? args[1].toLowerCase(Locale.ROOT) : "list";
        switch (action) {
            case "list" -> instances.list(sender);
            case "edit" -> {
                Boolean on = args.length == 4 ? Properties.bool(args[3].toLowerCase(Locale.ROOT)) : null;
                if (on == null) { send(sender, "usage-instance", "label", label); return; }
                String problem = instances.edit(args[2], on);
                plugin.audit(sender, args[2], (problem == null ? "" : "FAILED ") + "/worlds " + String.join(" ", args));
                send(sender, problem == null ? (on ? "instance-edit-started" : "instance-edit-ended") : problem, "world", args[2]);
            }
            case "close" -> {
                if (args.length != 3) { send(sender, "usage-instance", "label", label); return; }
                instances.delete(args[2], problem -> {
                    plugin.audit(sender, args[2], (problem == null ? "" : "FAILED ") + "/worlds " + String.join(" ", args));
                    send(sender, problem == null ? "instance-deleted" : problem, "world", args[2]);
                });
            }
            default -> {
                if (args.length > 3) { send(sender, "usage-instance", "label", label); return; }
                String template = args[1], name = args.length > 2 ? args[2] : null;
                instances.create(template, name, "", true, r -> {
                    plugin.audit(sender, template, (r.error() == null ? "" : "FAILED ") + "/worlds " + String.join(" ", args));
                    if (r.error() != null) { send(sender, r.error(), "world", template, "template", template, "max", instances.maxCount()); return; }
                    send(sender, "instance-created", "world", r.world().getName(), "template", template, "seconds", instances.emptySeconds());
                    if (sender instanceof Player p && p.hasPermission(USE_NODE)) plugin.teleports().send(p, Teleports.spawn(r.world(), plugin.settings(r.world())), ok -> {});
                });
            }
        }
    }

    private void destructive(CommandSender sender, String[] args, String label, boolean delete) {
        if (args.length < 2) { send(sender, delete ? "usage-delete" : "usage-regen", "label", label); return; }
        WorldSettings w = world(sender, args[1]);
        if (w == null) return;
        if (w.serverWorld) { send(sender, "server-world", "world", w.name); return; }
        String seed = delete ? null : args.length > 2 ? args[2] : "same";
        if (sender instanceof Player p) {
            plugin.menus().actions().typedConfirm(p, delete ? "delete-title" : "regen-title", delete ? "delete-question" : "regen-question", w.name, () -> {
                if (delete) actions().delete(p, w.name);
                else actions().regenerate(p, w.name, seed);
            });
            return;
        }
        // console / RCON: the world name must be typed a second time as the last argument
        String confirm = args[args.length - 1];
        if (args.length < (delete ? 3 : 4) || !confirm.equalsIgnoreCase(w.name)) {
            send(sender, delete ? "confirm-console-delete" : "confirm-console-regen", "label", label, "world", w.name, "seed", seed);
            return;
        }
        if (delete) actions().delete(sender, w.name);
        else actions().regenerate(sender, w.name, seed);
    }

    private void previewGroups(CommandSender sender, String[] args) {
        var before = plugin.rules().parts();
        var after = java.util.EnumSet.noneOf(PlayerState.Part.class);
        for (int i = 2; i < args.length; i++) {
            var part = PlayerState.Part.parse(args[i]);
            if (part == null) { send(sender, "bad-value", "key", "groups.separate", "value", args[i]); return; }
            after.add(part);
        }
        send(sender, "group-preview", "parts", after.stream().map(PlayerState.Part::id).toList(),
                "added", after.stream().filter(p -> !before.contains(p)).map(PlayerState.Part::id).toList(),
                "removed", before.stream().filter(p -> !after.contains(p)).map(PlayerState.Part::id).toList());
    }

    /** {@code /worlds groups selftest} (1.25.0): see {@link GroupSelfTest}. */
    void selfTest(CommandSender sender) {
        var codec = plugin.core().compat().items();
        org.bukkit.inventory.ItemStack sword = new org.bukkit.inventory.ItemStack(org.bukkit.Material.DIAMOND_SWORD);
        var meta = sword.getItemMeta();
        if (meta != null) { meta.setDisplayName("Selftest"); sword.setItemMeta(meta); }
        org.bukkit.inventory.ItemStack[] sample = {sword, new org.bukkit.inventory.ItemStack(org.bukkit.Material.STONE, 64), null, new org.bukkit.inventory.ItemStack(org.bukkit.Material.SHIELD)};
        var items = GroupSelfTest.items(stacks -> BukkitLivePlayer.encode(codec, stacks), text -> BukkitLivePlayer.decode(codec, text), sample,
                (a, b) -> a == null || a.getType().isAir() ? b == null || b.getType().isAir() : b != null && a.isSimilar(b) && a.getAmount() == b.getAmount());
        java.util.List<GroupSelfTest.Check> checks = GroupSelfTest.run(plugin.owner().getDataFolder().toPath().resolve("groups"), plugin.core().data().files(), items);
        boolean all = checks.stream().allMatch(GroupSelfTest.Check::ok);
        send(sender, all ? "selftest-ok" : "selftest-failed", "count", checks.size());
        for (GroupSelfTest.Check c : checks) send(sender, c.ok() ? "selftest-pass" : "selftest-fail", "name", c.name(), "detail", c.detail());
        plugin.owner().getLogger().info("Group self-test: " + (all ? "all passed" : "FAILED") + " " + checks);
    }

    /** {@code /worlds groups snapshots PLAYER}: earlier states of an online player, newest first, numbered (1.26.0). */
    private void snapshots(CommandSender sender, String label, String[] args) {
        org.bukkit.OfflinePlayer target = args.length == 3 ? known(args[2]) : null;
        if (target == null) { send(sender, args.length == 3 ? "snapshot-offline" : "usage-snapshots", "label", label, "player", args.length == 3 ? args[2] : ""); return; }
        List<StateStore.Snapshot> all = plugin.stateStore().snapshots(target.getUniqueId());
        if (all.isEmpty()) { send(sender, "snapshot-none", "player", target.getName()); return; }
        send(sender, "snapshot-header", "player", target.getName(), "count", all.size());
        for (int i = 0; i < all.size(); i++) send(sender, "snapshot-line", "number", i + 1, "group", all.get(i).group(), "time", snapshotTime(all.get(i).savedAt()));
        send(sender, "snapshot-hint", "label", label, "player", target.getName());
    }

    /** An online player by exact name, else a player who has played here (name ignoring case), else null. */
    org.bukkit.OfflinePlayer known(String name) {
        Player online = plugin.owner().getServer().getPlayerExact(name);
        if (online != null) return online;
        for (org.bukkit.OfflinePlayer p : plugin.owner().getServer().getOfflinePlayers())
            if (p.getName() != null && p.getName().equalsIgnoreCase(name)) return p;
        return null;
    }

    static String snapshotTime(long millis) {
        return java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").format(java.time.Instant.ofEpochMilli(millis).atZone(java.time.ZoneId.systemDefault()));
    }

    /** {@code /worlds groups restore PLAYER NUMBER|GROUP/MILLIS} (1.26.0). */
    private void restore(CommandSender sender, String label, String[] args) {
        if (args.length != 4) { send(sender, "usage-snapshots", "label", label); return; }
        org.bukkit.OfflinePlayer known = known(args[2]);
        if (known == null) { send(sender, "snapshot-offline", "player", args[2]); return; }
        StateStore.Snapshot snapshot = pickSnapshot(plugin.stateStore().snapshots(known.getUniqueId()), args[3]);
        if (snapshot == null) { send(sender, "snapshot-unknown", "player", known.getName(), "id", args[3]); return; }
        Player target = known.getPlayer();
        if (target == null || !target.isOnline()) {
            // 1.26.0: an offline player gets it at the next join (before the group check)
            try { plugin.pending().restoreOnJoin(known.getUniqueId(), snapshot); }
            catch (java.io.IOException failure) {
                plugin.owner().getLogger().log(java.util.logging.Level.WARNING, "Could not keep the snapshot " + snapshot.id() + " for " + known.getName(), failure);
                send(sender, "snapshot-failed");
                return;
            }
            plugin.audit(sender, known.getName(), "/worlds groups restore " + known.getName() + " " + snapshot.id() + " (at the next join)");
            send(sender, "snapshot-queued", "player", known.getName(), "group", snapshot.group(), "time", snapshotTime(snapshot.savedAt()));
            return;
        }
        String problem = plugin.rules().restore(target, snapshot);
        plugin.audit(sender, target.getName(), (problem == null ? "" : "FAILED ") + "/worlds groups restore " + target.getName() + " " + snapshot.id());
        send(sender, problem == null ? "snapshot-restored" : problem, "player", target.getName(), "group", snapshot.group(), "time", snapshotTime(snapshot.savedAt()));
    }

    /** A snapshot by its number in the list (1 = newest) or its id {@code group/millis}; null when there is none. */
    static StateStore.Snapshot pickSnapshot(List<StateStore.Snapshot> all, String id) {
        try {
            int number = Integer.parseInt(id);
            return number >= 1 && number <= all.size() ? all.get(number - 1) : null;
        } catch (NumberFormatException notNumber) {
            for (StateStore.Snapshot s : all) if (s.id().equalsIgnoreCase(id)) return s;
            return null;
        }
    }

    private void groups(CommandSender sender) {
        Map<String, List<String>> groups = new TreeMap<>();
        groups.computeIfAbsent(plugin.defaultGroup(), g -> new ArrayList<>());
        for (WorldSettings w : plugin.registry().all()) groups.computeIfAbsent(w.group, g -> new ArrayList<>()).add(w.name);
        send(sender, plugin.owner().getConfig().getBoolean("groups.enabled", true) ? "groups-header" : "groups-header-off",
                "separate", String.join(", ", plugin.owner().getConfig().getStringList("groups.separate")));
        for (var entry : groups.entrySet()) send(sender, "groups-entry", "group", entry.getKey(), "worlds", entry.getValue().isEmpty() ? "-" : String.join(", ", entry.getValue()));
    }

    private void generators(CommandSender sender) {
        var choices = plugin.manager().generators().choices();
        if (choices.isEmpty()) { send(sender, "generators-none"); return; }
        send(sender, "generators-header", "count", choices.size());
        for (Generators.Choice choice : choices) send(sender, choice.preset() ? "generators-preset" : "generators-plugin", "value", choice.value(), "name", choice.label(key -> plugin.lang().plain(sender, key)));
    }

    private void properties(CommandSender sender) { send(sender, "properties-list", "keys", String.join(", ", Properties.KEYS)); }

    private void help(CommandSender sender, String label) {
        if (plugin.folia()) { send(sender, "help-folia", "label", label); return; }
        send(sender, "help-player", "label", label);
        if (sender.hasPermission("vystormworlds.admin")) send(sender, "help-admin", "label", label);
    }

    // ------------------------------------------------------------------ tab completion

    /** Old tab completion options for canonical arguments, unfiltered (Core filters by the typed prefix). */
    List<String> complete(CommandSender sender, String[] args) {
        boolean admin = sender.hasPermission("vystormworlds.admin");
        List<String> options = new ArrayList<>();
        if (args.length == 1) {
            options.addAll(PLAYER);
            if (admin) options.addAll(ADMIN);
            for (WorldSettings w : plugin.registry().all()) if (!w.hidden && WorldManager.loaded(w.name) != null) options.add(w.name);
        } else {
            String sub = args[0].toLowerCase(Locale.ROOT);
            if (sub.equals("visit") && args.length == 2 && sender.hasPermission(USE_NODE) && plugin.templates() != null)
                return plugin.templates().open().stream().map(WorldTemplate::id).toList();
            if (sub.equals("template") && admin) {
                if (args.length == 2) return List.of("list", "create", "open", "close");
                String op = args[1].toLowerCase(Locale.ROOT);
                if (args.length == 3 && plugin.templates() != null && List.of("open", "close").contains(op))
                    return plugin.templates().all().stream().filter(t -> t.enabled() == op.equals("close")).map(WorldTemplate::id).toList();
                if (op.equals("create")) return switch (args.length) {
                    case 4 -> List.of("flat", "island");
                    case 5 -> List.of("60", "120");
                    case 6 -> List.of("locked", "kit");
                    default -> List.of();
                };
            }
            if (args.length == 3 && sub.equals("unload") && admin) return List.of("confirm");
            if (args.length == 2 && sub.equals("groups") && admin) return List.of("preview", "selftest", "snapshots", "restore");
            if (args.length == 3 && sub.equals("groups") && admin && List.of("snapshots", "restore").contains(args[1].toLowerCase(Locale.ROOT))) {
                for (Player p : plugin.owner().getServer().getOnlinePlayers()) options.add(p.getName());
                return options;
            }
            if (args.length == 2 && sub.equals("arrival")) return List.of("spawn", "last", "title");
            if (args.length == 3 && sub.equals("arrival") && args[1].equalsIgnoreCase("title")) return List.of("on", "off");
            if (sub.equals("instance") && admin) {
                if (args.length == 2) {
                    options.addAll(List.of("list", "edit", "close"));
                    for (WorldSettings w : plugin.registry().all()) if (w.template) options.add(w.name);
                } else if (args.length == 3 && args[1].equalsIgnoreCase("edit")) {
                    for (WorldSettings w : plugin.registry().all()) if (w.template) options.add(w.name);
                } else if (args.length == 3 && args[1].equalsIgnoreCase("close")) {
                    for (WorldSettings w : plugin.registry().all()) if (w.temporary) options.add(w.name);
                } else if (args.length == 4 && args[1].equalsIgnoreCase("edit")) options.addAll(List.of("on", "off"));
                return options;
            }
            if (sub.equals("reset") && admin) {
                if (args.length == 2) for (WorldSettings w : plugin.registry().all()) { if (!w.template && !w.serverWorld) options.add(w.name); }
                else if (args.length == 3) for (WorldSettings w : plugin.registry().all()) if (w.template) options.add(w.name);
                return options;
            }
            if (args.length == 2 && sub.equals("favorite") && sender instanceof Player p && p.hasPermission("vystormworlds.use"))
                return plugin.menus().selectable(p).stream().map(w -> w.name).toList();
            if (args.length == 3 && sub.equals("move") && admin) {
                for (WorldSettings w : plugin.registry().all()) if (WorldManager.loaded(w.name) != null && !w.name.equalsIgnoreCase(args[1])) options.add(w.name);
                return options;
            }
            if (args.length == 2 && sub.equals("move") && admin) {
                for (World w : plugin.owner().getServer().getWorlds()) if (!w.getPlayers().isEmpty()) options.add(w.getName());
                return options;
            }
            if (args.length == 2 && List.of("tp", "info", "load", "unload", "delete", "regen", "clone", "set", "edit", "settings", "link", "zones", "generator", "height").contains(sub)) {
                for (WorldSettings w : plugin.registry().all()) if (admin || !w.hidden && sub.equals("tp")) options.add(w.name);
            } else if (args.length == 2 && sub.equals("import") && admin) {
                for (WorldPaths.Candidate c : plugin.manager().paths().candidates(plugin.usedNames())) options.add(c.name());
                if (MultiverseImport.present(plugin.migration().pluginsFolder())) options.add("multiverse");
            } else if (args.length == 3 && sub.equals("import") && admin && args[1].equalsIgnoreCase("multiverse")) {
                options.add("apply");
            } else if (args.length == 3 && sub.equals("tp") && admin) {
                for (Player p : plugin.owner().getServer().getOnlinePlayers()) options.add(p.getName());
            } else if (args.length >= 3 && sub.equals("generator") && admin) {
                options.addAll(GeneratorSwitch.complete(args, plugin.manager().generators().choices().stream().map(Generators.Choice::value).toList()));
            } else if (args.length >= 2 && sub.equals("pregen") && admin) {
                options.addAll(PregenCommand.complete(args, rootWorlds()));
            } else if (args.length >= 3 && sub.equals("height") && admin) {
                options.addAll(DeepHeight.complete(args));
            } else if (args.length >= 3 && sub.equals("zones") && admin) {
                options.addAll(WorldZones.complete(args, plugin.manager().generators().choices().stream().map(Generators.Choice::value).toList()));
            } else if (args.length == 3 && sub.equals("set") && admin) {
                options.addAll(Properties.KEYS);
            } else if (args.length == 4 && sub.equals("set") && admin) {
                options.addAll(Properties.suggestions(args[2].toLowerCase(Locale.ROOT)));
                if (List.of("respawn-world", "nether", "end").contains(args[2].toLowerCase(Locale.ROOT)))
                    for (WorldSettings w : plugin.registry().all()) options.add(w.name);
            } else if (args.length == 4 && sub.equals("clone") && admin) {
                options.add("confirm");
            } else if (args.length == 3 && sub.equals("link") && admin) {
                options.addAll(List.of("nether", "end"));
            } else if (args.length == 4 && sub.equals("link") && admin) {
                options.add("none");
                for (WorldSettings w : plugin.registry().all()) options.add(w.name);
            } else if (args.length == 3 && sub.equals("regen") && admin) {
                options.addAll(List.of("same", "random"));
            } else if (args.length >= 3 && (sub.equals("create") || sub.equals("import")) && admin) {
                String last = args[args.length - 1].toLowerCase(Locale.ROOT);
                for (WorldKind kind : WorldKind.values()) options.add(kind.id());
                options.addAll(List.of("seed:", "generator:", "biomes:", "structures:false", "group:" + plugin.defaultGroup()));
                if (sub.equals("create")) options.addAll(List.of("with-nether", "with-end"));
                if (sub.equals("create") && Features.on(plugin.owner().getConfig(), Features.BUILD_HEIGHT)) options.addAll(List.of("min-y:-128", "height:512"));
                if (last.startsWith("generator:") || last.startsWith("gen:") || last.startsWith("biomes:")) {
                    String prefix = last.substring(0, last.indexOf(':') + 1);
                    for (Generators.Choice choice : plugin.manager().generators().choices()) options.add(prefix + choice.value());
                }
            }
        }
        return options.stream().distinct().toList();
    }

    // ------------------------------------------------------------------ Vystorm Core command tree

    /** Free arguments of every subcommand: as many single words as the old syntax uses, then the rest of the line. */
    private static final int WORDS = 12;
    /** English keyword values by subcommand and argument position (0 = the subcommand itself), localized in the lang files. */
    private static final Map<String, Map<Integer, List<String>>> KEYWORDS = Map.of(
            "arrival", Map.of(1, List.of("spawn", "last")),
            "unload", Map.of(2, List.of("confirm")),
            "clone", Map.of(3, List.of("confirm")),
            "link", Map.of(2, List.of("nether", "end"), 3, List.of("none")),
            "regen", Map.of(2, List.of("same", "random")));
    private static final List<String> SUBS = List.of("menu", "tp", "spawn", "arrival", "favorite", "favorites", "admin", "list", "info", "groups", "create", "import", "load", "unload",
            "delete", "regen", "clone", "set", "edit", "settings", "setspawn", "link", "generators", "generator", "height", "zones", "pregen", "reload", "template", "visit", "leave", "move", "instance", "reset");
    /** Subcommands the old executor ran without looking at further words. */
    private static final List<String> NO_ARGS = List.of("menu", "spawn", "favorites", "list", "setspawn", "generators", "leave");
    private static final List<String> PLAYER_ONLY = List.of("menu", "spawn", "arrival", "favorite", "favorites", "edit", "settings", "setspawn", "visit", "leave");

    /**
     * {@code /worlds} as a Vystorm Core command tree: subcommand names, keyword values, usage and help come from
     * {@code commands.worlds.*} in the language files ({@code /welten liste}, {@code /世界 列表}); English always works.
     * Every node hands the arguments, with subcommand names and keywords turned back into the English ids, to the
     * unchanged {@link #run} dispatch, so behaviour and messages stay those of the old executor. {@code /worlds WORLD}
     * (a world name instead of a subcommand) is the root's argument. {@code c} may be {@code null} in tests that only
     * inspect names and help.
     */
    static CommandSpec commandSpec(WorldsCommand c) {
        CommandSpec.Builder root = CommandSpec.command("worlds").aliases("vw", "mvw")
                .arg(Arg.word("world").optional().suggests((ctx, prefix) -> rootChoices(c.rootWorlds(), ctx.sender())))
                .arg(Arg.greedy("extra").optional().suggests(List.of()))
                .executes(ctx -> c.run(ctx.sender(), ctx.label(), canonical(ctx)));
        for (String id : SUBS) {
            root.sub(id, s -> {
                s.permission(PLAYER.contains(id) ? "vystormworlds.use" : "vystormworlds.admin");
                if (PLAYER_ONLY.contains(id)) s.playerOnly();
                // switched off: not in tab completion or help; Core asks at every completion, so a switch applies at once
                if (c != null) s.visibleWhen(() -> !c.offNow(id));
                s.usage("");
                if (!NO_ARGS.contains(id)) {
                    // single words, not one greedy argument: Core completes a greedy argument only at its first word
                    for (int i = 1; i <= WORDS; i++) s.arg(Arg.word("a" + i).optional().suggests((ctx, prefix) -> c.suggest(ctx, prefix)));
                    s.arg(Arg.greedy("more").optional().suggests((ctx, prefix) -> c.suggest(ctx, prefix)));
                }
                s.executes(ctx -> c.run(ctx.sender(), ctx.label(), canonical(ctx)));
            });
        }
        return root.build();
    }

    /** The typed arguments with localized subcommand names and keyword values replaced by the English ids. */
    static String[] canonical(CommandContext ctx) {
        String[] args = ctx.rawArgs();
        List<String> path = ctx.path();
        for (int i = 0; i < path.size() && i < args.length; i++) args[i] = path.get(i);
        Map<Integer, List<String>> keywords = path.isEmpty() ? null : KEYWORDS.get(path.get(0));
        if (keywords != null)
            for (var entry : keywords.entrySet()) {
                int at = entry.getKey();
                if (at >= args.length) continue;
                String key = ctx.keyword(args[at], entry.getValue().toArray(String[]::new));
                if (key != null) args[at] = key;
            }
        return args;
    }

    /** Completion for subcommand arguments: the old options, keyword values in the player's language. */
    List<String> suggest(CommandContext ctx, String prefix) {
        String[] args = canonical(ctx);
        Map<Integer, List<String>> keywords = KEYWORDS.getOrDefault(ctx.path().isEmpty() ? "" : ctx.path().get(0), Map.of());
        List<String> words = keywords.getOrDefault(args.length - 1, List.of());
        List<String> out = new ArrayList<>();
        String typed = prefix == null ? "" : prefix.toLowerCase(Locale.ROOT);
        for (String option : complete(ctx.sender(), args)) {
            if (!words.contains(option)) { out.add(option); continue; }
            String shown = ctx.valueName(option);
            out.add(shown);
            if (!typed.isEmpty() && option.startsWith(typed) && !shown.toLowerCase(Locale.ROOT).startsWith(typed)) out.add(option);
        }
        return out;
    }

    /** Root completion: visible worlds plus the add-on subcommands this sender may use (1.26.0). */
    static List<String> rootChoices(List<String> worlds, CommandSender sender) {
        List<String> out = new ArrayList<>(worlds == null ? List.of() : worlds);
        if (sender != null) out.addAll(VystormWorldsApi.subcommands(sender));
        return out;
    }

    /** Whether {@code /worlds NAME} is a built-in subcommand (add-ons may not take these names). */
    static boolean builtIn(String name) { return SUBS.contains(name); }

    /** {@code /worlds WORLD}: the loaded, visible worlds (subcommands are offered by Core). */
    List<String> rootWorlds() {
        List<String> out = new ArrayList<>();
        for (WorldSettings w : plugin.registry().all()) if (!w.hidden && WorldManager.loaded(w.name) != null) out.add(w.name);
        return out;
    }
}
