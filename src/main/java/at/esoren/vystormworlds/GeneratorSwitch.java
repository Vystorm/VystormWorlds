package at.esoren.vystormworlds;

import at.esoren.vystormworlds.land.LandSwitch;
import at.esoren.vystormworlds.land.SwitchPlan;
import Vystorm.vystorm_core.compat.dialog.DialogBody;
import Vystorm.vystorm_core.compat.dialog.DialogButton;
import Vystorm.vystorm_core.compat.dialog.DialogRequest;
import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

/**
 * {@code /worlds generator WORLD ...} and the menu entry "Generator of existing land" (1.25.0): change what new land of
 * an existing world looks like. Vanilla normal or Large Biomes (recommended), a plugin generator added or removed;
 * from the edge of the land that exists or from a distance. The land that exists never changes; see {@link LandSwitch}.
 */
final class GeneratorSwitch {
    static final String STRATA = "VystormStrata";

    private final FullMode plugin;
    private final LandSwitch land;

    GeneratorSwitch(FullMode plugin) {
        this.plugin = plugin;
        this.land = new LandSwitch(plugin.owner(), this::pregenDone, (w, x, z) -> plugin.core().compat().platform().getChunkAtAsync(w, x, z));
    }

    LandSwitch land() { return land; }

    private void send(CommandSender s, String key, Object... args) { plugin.lang().send(s, key, args); }

    /** What the admin asked for, read from the words after the world name. */
    record Request(String op, SwitchPlan.Vanilla vanilla, String generator, int from, int band, boolean confirmed, String error) {
        static Request parse(String[] args, int start) {
            String op = args.length > start ? args[start].toLowerCase(Locale.ROOT) : "status";
            SwitchPlan.Vanilla vanilla = SwitchPlan.Vanilla.KEEP;
            String generator = null, error = null;
            int from = 0, band = SwitchPlan.DEFAULT_BAND;
            boolean confirmed = false;
            int i = start + 1;
            switch (op) {
                case "switch", "large", "normal" -> {
                    String type = op.equals("switch") ? (args.length > i ? args[i++] : "") : op;
                    vanilla = SwitchPlan.Vanilla.parse(type);
                    if (vanilla == SwitchPlan.Vanilla.KEEP) error = "gen-usage";
                    op = "switch";
                }
                case "remove" -> {
                    vanilla = SwitchPlan.Vanilla.LARGE;
                    if (args.length > i && SwitchPlan.Vanilla.parse(args[i]) != SwitchPlan.Vanilla.KEEP) vanilla = SwitchPlan.Vanilla.parse(args[i++]);
                    generator = "";
                }
                case "add" -> {
                    if (args.length <= i) error = "gen-usage";
                    else {
                        String g = args[i++];
                        SwitchPlan.Vanilla v = SwitchPlan.Vanilla.parse(g);
                        if (v != SwitchPlan.Vanilla.KEEP) { op = "switch"; vanilla = v; }
                        else generator = g;
                    }
                }
                case "status", "cancel" -> { }
                default -> error = "gen-usage";
            }
            for (; i < args.length; i++) {
                String w = args[i].toLowerCase(Locale.ROOT);
                if (w.equals("confirm")) confirmed = true;
                else if ((w.equals("from") || w.equals("band")) && i + 1 < args.length) {
                    int n;
                    try { n = Integer.parseInt(args[++i].replace("_", "")); } catch (NumberFormatException bad) { error = "gen-bad-number"; continue; }
                    if (n < 0) { error = "gen-bad-number"; continue; }
                    if (w.equals("from")) from = n; else band = SwitchPlan.clampBand(n);
                } else error = "gen-usage";
            }
            return new Request(op, vanilla, generator, from, band, confirmed, error);
        }
    }

    /** {@code args}: {@code generator WORLD [op ...]} */
    void command(CommandSender sender, String label, String[] args) {
        if (args.length < 2) { send(sender, "gen-usage", "label", label); return; }
        String name = args[1];
        World world = WorldManager.loaded(name);
        WorldSettings w = plugin.registry().get(name);
        if (w == null && world != null) w = plugin.settings(world);
        if (world == null && w == null) { send(sender, "unknown-world", "world", name); return; }
        if (world != null) name = world.getName(); else name = w.name;
        Request r = Request.parse(args, 2);
        if (r.error() != null) { send(sender, r.error(), "label", label); return; }
        if (world != null && world.getEnvironment() != World.Environment.NORMAL || w != null && w.kind.environment != World.Environment.NORMAL) {
            send(sender, "gen-not-overworld", "world", name); return;
        }
        String current = currentGenerator(name, w);
        switch (r.op()) {
            case "status" -> status(sender, label, name, current);
            case "cancel" -> cancel(sender, name, w);
            default -> change(sender, label, args, name, world, w, current, r);
        }
    }

    private boolean serverWorld(String name, WorldSettings w) { return w == null || w.serverWorld; }

    String currentGenerator(String name, WorldSettings w) {
        if (!serverWorld(name, w)) return w.generator.toString();
        return Generators.configured(Generators.PAPER_GLOBAL, Generators.BUKKIT_YML, name)[0];
    }

    /** the folder of the world's dimension (with region/ and data/), whether it is loaded or not */
    Path folder(String name, World world) {
        List<File> tries = new ArrayList<>();
        if (world != null) {
            tries.add(world.getWorldFolder());
            tries.add(new File(world.getWorldFolder(), "dimensions/minecraft/overworld"));
        }
        WorldPaths paths = plugin.manager().paths();
        if (paths.modern() && Bukkit.getWorlds().size() > 0 && Bukkit.getWorlds().getFirst().getName().equalsIgnoreCase(name))
            tries.add(paths.level().resolve("dimensions/minecraft/overworld").toFile());
        tries.add(paths.folder(name).toFile());
        for (File f : tries) if (new File(f, "region").isDirectory()) return f.toPath().toAbsolutePath().normalize();
        return tries.getFirst().toPath().toAbsolutePath().normalize();
    }

    private void status(CommandSender sender, String label, String name, String current) {
        SwitchPlan plan = land.plan(name);
        String terrain = "?";
        try {
            Path file = at.esoren.vystormworlds.land.GenSettings.file(folder(name, WorldManager.loaded(name)));
            if (file != null) terrain = at.esoren.vystormworlds.land.GenSettings.read(file);
        } catch (IOException unreadable) { terrain = "?"; }
        send(sender, "gen-status", "world", name, "generator", current.isBlank() ? plugin.lang().plain(sender, "gen-vanilla") : current,
                "terrain", terrainName(sender, terrain));
        if (plan != null) {
            send(sender, "gen-plan", "stage", plugin.lang().plain(sender, "gen-stage-" + plan.stage.name().toLowerCase(Locale.ROOT)),
                    "vanilla", plugin.lang().plain(sender, "gen-type-" + plan.vanilla.id()), "generator", plan.generator == null ? "-" : plan.generator.isBlank() ? plugin.lang().plain(sender, "gen-vanilla") : plan.generator,
                    "band", plan.band, "from", plan.from, "progress", land.status(name).isBlank() ? String.valueOf(plan.progress) : land.status(name));
        }
        send(sender, "gen-options", "label", label, "world", name);
    }

    private String terrainName(CommandSender sender, String settings) {
        if (settings == null) return "?";
        if (settings.equals(SwitchPlan.Vanilla.LARGE.settings)) return plugin.lang().plain(sender, "gen-type-large");
        if (settings.equals(SwitchPlan.Vanilla.NORMAL.settings)) return plugin.lang().plain(sender, "gen-type-normal");
        return settings;
    }

    private void cancel(CommandSender sender, String name, WorldSettings w) {
        SwitchPlan plan = land.plan(name);
        if (plan == null || plan.stage == SwitchPlan.Stage.DONE) { send(sender, "gen-nothing", "world", name); return; }
        if (plan.stage == SwitchPlan.Stage.JOIN) { send(sender, "gen-too-late", "world", name); return; }
        land.cancelJob(name);
        if (plan.stage == SwitchPlan.Stage.RESTART && plan.generator != null) setGenerator(name, w, plan.before, SwitchPlan.Vanilla.KEEP);
        plan.stage = SwitchPlan.Stage.DONE;
        plan.log.add(java.time.Instant.now() + " cancelled by " + sender.getName());
        try { land.save(plan, false); } catch (IOException bad) { plugin.owner().getLogger().warning("Cannot save the plan of " + name + ": " + bad.getMessage()); }
        send(sender, "gen-cancelled", "world", name);
    }

    private void change(CommandSender sender, String label, String[] args, String name, World world, WorldSettings w, String current, Request r) {
        // 1.26.0: a world with zones may change its vanilla terrain (Large Biomes or normal between the zones); its plugin
        // generators are changed in the zones
        // the server's own world names this plugin as its generator for the zones: that is vanilla land with zones
        boolean self = current.equalsIgnoreCase(plugin.owner().getName());
        boolean vanillaOnly = r.op().equals("switch") && (current.isBlank() || self);
        if (w != null && !w.zones.active().isEmpty() && !vanillaOnly) { send(sender, "gen-zones", "world", name, "label", label); return; }
        SwitchPlan running = land.plan(name);
        if (running != null && running.stage != SwitchPlan.Stage.DONE && !(running.stage == SwitchPlan.Stage.JOIN && land.status(name).isBlank())) {
            send(sender, "gen-busy", "world", name, "label", label); return;
        }
        String generator = r.generator();
        SwitchPlan.Vanilla vanilla = r.vanilla();
        boolean plugged = !current.isBlank() && !self;
        if (r.op().equals("switch") && plugged) generator = ""; // a vanilla type for a world with a plugin generator: the generator goes
        if (r.op().equals("remove") && !plugged) { send(sender, "gen-no-plugin", "world", name, "label", label); return; }
        if (r.op().equals("add")) {
            String pluginName = generator.split(":", 2)[0];
            if (pluginName.equalsIgnoreCase(STRATA) && plugin.manager().generators().plugin(STRATA) != null) { strata(sender, name, generator, args, r); return; }
            var target = plugin.manager().generators().plugin(pluginName);
            if (target == null || !Generators.providesGenerator(target) && !generator.startsWith(GeneratorSpec.PRESET_PREFIX)) {
                send(sender, "gen-unknown", "generator", generator, "label", label); return;
            }
            if (generator.equalsIgnoreCase(current)) { send(sender, "gen-same", "world", name); return; }
            if (serverWorld(name, w) && !Generators.loadsAtStartup(target)) send(sender, "gen-not-startup", "plugin", target.getName());
        }
        if (r.op().equals("switch") && !plugged && r.from() == 0 && vanilla.settings.equals(readTerrain(name, world))) {
            send(sender, "gen-same", "world", name); return;
        }
        String what = describe(sender, vanilla, generator);
        if (!r.confirmed()) {
            send(sender, "gen-explain", "world", name, "what", what, "band", r.band());
            send(sender, r.from() > 0 ? "gen-explain-from" : "gen-explain-edge", "from", r.from());
            send(sender, "gen-explain-keep");
            if (sender instanceof Player p) {
                String[] withConfirm = java.util.Arrays.copyOf(args, args.length + 1);
                withConfirm[args.length] = "confirm";
                plugin.dialogs().confirm(plugin.owner(), p, plugin.lang().plain(p, "gen-confirm-title", "world", name),
                        plugin.lang().plain(p, "gen-confirm", "world", name, "what", what, "from", r.from()),
                        () -> command(p, label, withConfirm), () -> send(p, "gen-cancelled", "world", name), Player::isOnline);
            } else send(sender, "gen-confirm-console", "command", "/" + label + " " + String.join(" ", args));
            return;
        }
        SwitchPlan plan = new SwitchPlan(name, folder(name, world));
        plan.vanilla = vanilla;
        plan.main = world != null ? Bukkit.getWorlds().getFirst().equals(world) : name.equalsIgnoreCase(Bukkit.getWorlds().getFirst().getName());
        plan.generator = generator;
        plan.before = current;
        plan.band = r.band();
        plan.from = r.from();
        var spawn = world != null ? world.getSpawnLocation() : null;
        plan.centerX = spawn == null ? 0 : spawn.getBlockX();
        plan.centerZ = spawn == null ? 0 : spawn.getBlockZ();
        plan.by = sender.getName();
        plan.created = java.time.Instant.now().toString();
        plan.stage = r.from() > 0 ? SwitchPlan.Stage.PREGEN : SwitchPlan.Stage.RESTART;
        plan.log.add(plan.created + " asked by " + sender.getName() + ": " + String.join(" ", args));
        try {
            if (plan.stage == SwitchPlan.Stage.RESTART) apply(plan, w);
            land.save(plan, true);
        } catch (IOException failure) {
            send(sender, "gen-failed", "world", name, "error", failure.getMessage());
            return;
        }
        plugin.audit(sender, name, "/worlds " + String.join(" ", args));
        if (plan.stage == SwitchPlan.Stage.PREGEN) {
            if (world != null) land.startPregen(world, plan);
            send(sender, "gen-saved-pregen", "world", name, "from", plan.from, "label", label);
        } else {
            if (plan.main && plan.vanilla != SwitchPlan.Vanilla.KEEP) land.writeMain(plan);
            send(sender, "gen-saved-restart", "world", name, "label", label);
        }
    }

    private String readTerrain(String name, World world) {
        try {
            Path file = at.esoren.vystormworlds.land.GenSettings.file(folder(name, world));
            return file == null ? null : at.esoren.vystormworlds.land.GenSettings.read(file);
        } catch (IOException unreadable) { return null; }
    }

    private String describe(CommandSender s, SwitchPlan.Vanilla vanilla, String generator) {
        if (generator != null && !generator.isBlank()) return plugin.lang().plain(s, "gen-what-plugin", "generator", generator);
        String type = plugin.lang().plain(s, "gen-type-" + (vanilla == SwitchPlan.Vanilla.KEEP ? "normal" : vanilla.id()));
        return generator == null ? plugin.lang().plain(s, "gen-what-vanilla", "type", type) : plugin.lang().plain(s, "gen-what-remove", "type", type);
    }

    /** Strata joins its own land to the old land itself (it shapes while it generates): Worlds hands the world over. */
    private void strata(CommandSender sender, String name, String generator, String[] args, Request r) {
        String[] parts = generator.split(":");
        StringBuilder line = new StringBuilder("strata adopt ").append(name);
        if (parts.length > 1 && !parts[1].isBlank()) line.append(' ').append(parts[1]);
        if (parts.length > 2 && !parts[2].isBlank()) line.append(' ').append(parts[2]);
        send(sender, "gen-strata", "world", name);
        Bukkit.dispatchCommand(sender, line.toString());
    }

    private void apply(SwitchPlan plan, WorldSettings w) throws IOException {
        if (plan.generator != null || plan.vanilla != SwitchPlan.Vanilla.KEEP) setGenerator(plan.world, w, plan.generator, plan.vanilla);
    }

    /** Writes the generator where the server (server worlds) or worlds.yml (own worlds) keeps it; null leaves it. */
    private void setGenerator(String name, WorldSettings w, String generator, SwitchPlan.Vanilla vanilla) {
        try {
            if (serverWorld(name, w)) {
                if (generator != null) Generators.configure(plugin.core().data().files(), Generators.PAPER_GLOBAL, Generators.BUKKIT_YML, name, generator);
                return;
            }
            if (generator != null) w.generator = generator.isBlank() ? GeneratorSpec.NONE : GeneratorSpec.parse(generator);
            if (vanilla == SwitchPlan.Vanilla.LARGE && w.kind == WorldKind.NORMAL) w.kind = WorldKind.LARGE_BIOMES;
            if (vanilla == SwitchPlan.Vanilla.NORMAL && w.kind == WorldKind.LARGE_BIOMES) w.kind = WorldKind.NORMAL;
            plugin.saveRegistry();
        } catch (IOException | IllegalArgumentException failure) {
            throw new IllegalStateException(failure.getMessage(), failure);
        }
    }

    /** "from N blocks": the land up to there is generated; now the generator setting changes and a restart applies it. */
    private void pregenDone(SwitchPlan plan) {
        WorldSettings w = plugin.registry().get(plan.world);
        try { apply(plan, w); }
        catch (IOException | RuntimeException failure) { plugin.owner().getLogger().severe("Vystorm Worlds: cannot change the generator of " + plan.world + ": " + failure.getMessage()); }
        if (plan.main && plan.vanilla != SwitchPlan.Vanilla.KEEP) land.writeMain(plan);
        for (Player p : Bukkit.getOnlinePlayers()) if (p.hasPermission(WorldsCommand.ADMIN_NODE)) send(p, "gen-pregen-done", "world", plan.world, "from", plan.from);
    }

    /** tab completion after {@code generator WORLD} */
    static List<String> complete(String[] args, List<String> generators) {
        if (args.length == 3) return List.of("status", "switch", "remove", "add", "cancel");
        String op = args[2].toLowerCase(Locale.ROOT), last = args[args.length - 2].toLowerCase(Locale.ROOT);
        if (last.equals("from")) return List.of("1000", "3000", "5000");
        if (last.equals("band")) return List.of("32", "64", "128");
        if (args.length == 4 && op.equals("switch")) return List.of("large", "normal");
        if (args.length == 4 && op.equals("remove")) return List.of("large", "normal", "from", "band");
        if (args.length == 4 && op.equals("add")) {
            List<String> out = new ArrayList<>(List.of("large", "normal"));
            out.addAll(generators);
            return out;
        }
        if (op.equals("status") || op.equals("cancel")) return List.of();
        return List.of("from", "band", "confirm");
    }

    // ------------------------------------------------------------------------------------------ menu

    /** The menu entry: what new land of the world should look like, as buttons; every choice is confirmed once more. */
    void menu(Player player, String name) {
        player.closeInventory();
        WorldSettings w = plugin.registry().get(name);
        World world = WorldManager.loaded(name);
        if (w == null && world == null) { send(player, "unknown-world", "world", name); return; }
        String current = currentGenerator(name, w);
        String terrain = terrainName(player, readTerrain(name, world));
        List<DialogButton> buttons = new ArrayList<>();
        String label = "worlds";
        boolean plugged = !current.isBlank();
        buttons.add(button(player, plugged ? "gen-button-remove-large" : "gen-button-large", current, new String[] {"generator", name, plugged ? "remove" : "switch", "large"}));
        buttons.add(button(player, plugged ? "gen-button-remove-normal" : "gen-button-normal", current, new String[] {"generator", name, plugged ? "remove" : "switch", "normal"}));
        buttons.add(button(player, "gen-button-large-from", current, new String[] {"generator", name, "switch", "large", "from", "3000"}));
        if (plugin.manager().generators().plugin(STRATA) != null && !current.toLowerCase(Locale.ROOT).startsWith(STRATA.toLowerCase(Locale.ROOT)))
            buttons.add(button(player, "gen-button-strata", current, new String[] {"generator", name, "add", STRATA}));
        List<DialogBody> body = List.of(DialogBody.plainMessage(plugin.lang().component(player, "gen-menu-body", "world", name,
                "generator", plugged ? current : plugin.lang().plain(player, "gen-vanilla"), "terrain", terrain, "label", label)));
        plugin.dialogs().open(plugin.owner(), player, new DialogRequest(plugin.lang().component(player, "gen-menu-title", "world", name),
                body, List.of(), buttons, p -> p.hasPermission(WorldsCommand.ADMIN_NODE), () -> {}));
    }

    private DialogButton button(Player player, String key, String current, String[] args) {
        return new DialogButton(plugin.lang().component(player, key, "generator", current), plugin.lang().component(player, key + "-desc", "generator", current),
                (p, response) -> plugin.tasks().later(1L, () -> { if (p.isOnline()) command(p, "worlds", args); }));
    }
}
