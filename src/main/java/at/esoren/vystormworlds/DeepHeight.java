package at.esoren.vystormworlds;

import at.esoren.vystormworlds.land.DeepLand;
import at.esoren.vystormworlds.land.DeepPack;
import at.esoren.vystormworlds.land.DeepPlan;
import at.esoren.vystormworlds.land.GenSettings;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.WorldCreator;
import org.bukkit.WorldType;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

/**
 * {@code /worlds height WORLD extend-down NEW_MIN_Y} (1.25.0): makes the overworld of the server deeper. The bottom of
 * the overworld is one setting of the whole server (the overworld dimension type), so every overworld that uses it gets
 * deeper together; the admin sees the list before confirming. A data pack in the main world sets the new height and
 * moves the vanilla terrain down with it (applied at the next start); {@link DeepLand} then fills the chunks that existed
 * below their old bottom. Raising the bottom or lowering the top is refused: blocks would be lost.
 *
 * <p>{@code extend-up NEW_TOP_Y} (1.27.0) raises the top the same way, alone or together with {@code extend-down} in one
 * restart: the dimension type gets the new top, the terrain settings stay (vanilla land is not changed); the server keeps
 * every saved section of the old chunks, the new rows above are sky, and {@link DeepLand} gives that sky the biome of
 * the old top.</p>
 */
final class DeepHeight {
    private final FullMode plugin;
    private final DeepLand land;

    DeepHeight(FullMode plugin) {
        this.plugin = plugin;
        this.land = new DeepLand(plugin.owner(), new Host());
    }

    DeepLand land() { return land; }

    private void send(CommandSender s, String key, Object... args) { plugin.lang().send(s, key, args); }

    /**
     * What the admin asked for: {@code [status] | extend-down Y [extend-up Y] [confirm] | extend-up Y [confirm] | cancel}.
     * {@code newMin}/{@code newTop} are null where that side stays.
     */
    record Request(String op, Integer newMin, Integer newTop, boolean tall, boolean confirmed, String error) {
        static Request parse(String[] args, int start) {
            String op = args.length > start ? args[start].toLowerCase(Locale.ROOT) : "status";
            Integer newMin = null, newTop = null;
            boolean confirmed = false, tall = false;
            String error = null;
            int i = start;
            switch (op) {
                case "status", "cancel" -> i++;
                case "extend-down", "down", "extend", "extend-up", "up", "terrain" -> op = "extend";
                case "raise", "lower-top", "shrink", "set" -> error = "deep-only-grow";
                default -> error = "deep-usage";
            }
            for (; error == null && i < args.length; i++) {
                String word = args[i].toLowerCase(Locale.ROOT);
                if (op.equals("extend") && !confirmed && (word.equals("extend-down") || word.equals("down") || word.equals("extend") || word.equals("extend-up") || word.equals("up"))) {
                    boolean up = word.endsWith("up");
                    if (up ? newTop != null : newMin != null) { error = "deep-usage"; break; }
                    if (args.length <= i + 1) { error = "deep-usage"; break; }
                    int value;
                    try { value = Integer.parseInt(args[++i].replace("_", "")); } catch (NumberFormatException bad) { error = "deep-bad-number"; break; }
                    if (up) newTop = value; else newMin = value;
                } else if (op.equals("extend") && !confirmed && word.equals("terrain")) {
                    // 1.28.0: taller vanilla terrain; there is no way back to the lower one (new land would end in walls)
                    if (tall || args.length <= i + 1) { error = "deep-usage"; break; }
                    String how = args[++i].toLowerCase(Locale.ROOT);
                    if (how.equals("tall") || how.equals("taller") || how.equals("high")) tall = true;
                    else { error = how.equals("normal") || how.equals("vanilla") ? "deep-tall-keep" : "deep-usage"; break; }
                } else if (word.equals("confirm")) confirmed = true;
                else error = "deep-usage";
            }
            if (error == null && op.equals("extend") && newMin == null && newTop == null && !tall) error = "deep-usage";
            return new Request(op, newMin, newTop, tall, confirmed, error);
        }
    }

    /** {@code args}: {@code height WORLD [op ...]} */
    void command(CommandSender sender, String label, String[] args) {
        if (args.length < 2) { send(sender, "deep-usage", "label", label); return; }
        Request r = Request.parse(args, 2);
        if (r.error() != null) { send(sender, r.error(), "label", label); return; }
        World world = WorldManager.loaded(args[1]);
        WorldSettings w = plugin.registry().get(args[1]);
        if (world == null && w == null) { send(sender, "unknown-world", "world", args[1]); return; }
        String name = world != null ? world.getName() : w.name;
        if (world != null && world.getEnvironment() != World.Environment.NORMAL || world == null && w.kind.environment != World.Environment.NORMAL) {
            send(sender, "deep-not-overworld", "world", name); return;
        }
        if (world != null && world.getKey().getNamespace().equals(DimensionPack.NAMESPACE) || world == null && w.customHeight()) {
            send(sender, "deep-custom", "world", name); return;
        }
        switch (r.op()) {
            case "status" -> status(sender, label, name, world);
            case "cancel" -> cancel(sender, name);
            default -> extend(sender, label, args, name, world, r);
        }
    }

    private void status(CommandSender sender, String label, String name, World world) {
        DeepPlan plan = land.plan();
        DeepPlan.Entry e = plan == null ? null : plan.entry(name);
        int min = world != null ? world.getMinHeight() : -64, max = world != null ? world.getMaxHeight() : 320;
        send(sender, "deep-status", "world", name, "min", min, "max", max);
        if (e != null) {
            String progress = land.status(name);
            send(sender, "deep-status-plan", "from", plan.oldMin + ".." + plan.top, "to", plan.newMin + ".." + plan.newTop,
                    "stage", plugin.lang().plain(sender, "deep-stage-" + e.stage.name().toLowerCase(Locale.ROOT)),
                    "progress", progress.isBlank() ? e.progress + "/" + e.total : progress);
            if (plan.down()) send(sender, "deep-status-way", "way", plugin.lang().plain(sender, "deep-way-" + e.way.name().toLowerCase(Locale.ROOT)));
        }
        if (plan != null && plan.tall) send(sender, "deep-status-tall", "from", DeepPack.TALL_FROM);
        if (min > -2032) send(sender, "deep-options", "label", label, "world", name, "example", Math.max(-2032, min - 192));
        if (max < 2032) send(sender, "deep-options-up", "label", label, "world", name, "example", Math.min(2032, Math.max(512, max + 128)));
    }

    private void cancel(CommandSender sender, String name) {
        DeepPlan plan = land.plan();
        if (plan == null || plan.stage() == DeepPlan.Stage.DONE) { send(sender, "deep-nothing", "world", name); return; }
        if (plan.stage() != DeepPlan.Stage.RESTART || plan.worlds.values().stream().anyMatch(e -> e.stage != DeepPlan.Stage.RESTART)) {
            send(sender, "deep-too-late", "world", name); return;
        }
        try {
            restorePack(plan.oldMin, plan.top, plan.tallBefore);
            for (DeepPlan.Entry e : plan.worlds.values()) e.stage = DeepPlan.Stage.DONE;
            plan.log.add(java.time.Instant.now() + " cancelled by " + sender.getName());
            land.save(plan, false);
        } catch (IOException failure) { send(sender, "deep-failed", "error", failure.getMessage()); return; }
        plugin.audit(sender, name, "/worlds height " + name + " cancel");
        send(sender, "deep-cancelled", "world", name);
    }

    /** the worlds that share the overworld height, with the way each gets its underground; null entry way = refused */
    List<DeepPlan.Entry> affected(List<String> flat) {
        List<DeepPlan.Entry> out = new ArrayList<>();
        List<String> seen = new ArrayList<>();
        for (World world : Bukkit.getWorlds()) {
            if (world.getEnvironment() != World.Environment.NORMAL || DeepLand.twin(world.getName())) continue;
            if (world.getKey().getNamespace().equals(DimensionPack.NAMESPACE)) continue; // own height
            seen.add(world.getName().toLowerCase(Locale.ROOT));
            DeepPlan.Entry e = entry(world.getName(), world, plugin.settings(world), flat);
            if (e != null) out.add(e);
        }
        for (WorldSettings w : plugin.registry().all()) {
            if (seen.contains(w.name.toLowerCase(Locale.ROOT)) || w.kind.environment != World.Environment.NORMAL || w.customHeight() || DeepLand.twin(w.name)) continue;
            if (!Files.isDirectory(plugin.generatorSwitch().folder(w.name, null))) continue;
            DeepPlan.Entry e = entry(w.name, null, w, flat);
            if (e != null) out.add(e);
        }
        return out;
    }

    private DeepPlan.Entry entry(String name, World world, WorldSettings w, List<String> flat) {
        Path folder = plugin.generatorSwitch().folder(name, world);
        DeepPlan.Entry e = new DeepPlan.Entry(name, folder);
        e.seed = world != null ? world.getSeed() : w.seed == null ? 0 : w.seed;
        e.structures = world != null ? world.canGenerateStructures() : w.structures;
        boolean plugged = world != null ? world.getGenerator() != null : !w.generator.none() || !w.zones.active().isEmpty();
        if (w != null && w.kind == WorldKind.VOID) { e.way = DeepPlan.Way.NONE; return e; }
        String settings = null;
        try { Path f = GenSettings.file(folder); settings = f == null ? null : GenSettings.read(f); } catch (IOException unreadable) { settings = null; }
        e.vanillaZones = world != null ? world.getGenerator() instanceof at.esoren.vystormworlds.zones.ZoneGenerator zones && zones.hasVanilla()
                : w != null && w.generator.none() && !w.zones.active().isEmpty();
        if (plugged) { e.way = DeepPlan.Way.OWN; if (e.vanillaZones && settings != null) e.settings = settings; } // the shape of its vanilla land
        else if (settings != null) { e.way = DeepPlan.Way.GENERATOR; e.settings = settings; }
        else if (w != null && w.kind == WorldKind.FLAT || flatType(world, w)) { flat.add(name); e.way = DeepPlan.Way.NONE; return e; } // a deeper bottom is refused for it
        else { e.way = DeepPlan.Way.GENERATOR; e.settings = settingsOf(w); }
        return e;
    }

    private static boolean flatType(World world, WorldSettings w) {
        if (w != null) return w.kind == WorldKind.FLAT;
        try { return world != null && Bukkit.getWorlds().getFirst().equals(world) && "flat".equalsIgnoreCase(Bukkit.getWorldType()); }
        catch (RuntimeException | LinkageError unknown) { return false; }
    }

    private static String settingsOf(WorldSettings w) {
        if (w == null) return GenSettings.NORMAL;
        return switch (w.kind) { case LARGE_BIOMES -> GenSettings.LARGE; case AMPLIFIED -> "minecraft:amplified"; default -> GenSettings.NORMAL; };
    }

    private void extend(CommandSender sender, String label, String[] args, String name, World world, Request r) {
        DeepPlan running = land.plan();
        if (running != null && running.stage() != DeepPlan.Stage.DONE) { send(sender, "deep-busy", "world", name, "label", label); return; }
        int currentMin = world != null ? world.getMinHeight() : Bukkit.getWorlds().getFirst().getMinHeight();
        int top = world != null ? world.getMaxHeight() : Bukkit.getWorlds().getFirst().getMaxHeight();
        int newMin = r.newMin() != null ? r.newMin() : currentMin, newTop = r.newTop() != null ? r.newTop() : top;
        boolean down = r.newMin() != null, up = r.newTop() != null;
        boolean tallBefore = running != null && running.tall, tall = r.tall() || tallBefore;
        if (r.tall() && !tallBefore && newTop < DeepPack.TALL_MIN_TOP) { send(sender, "deep-tall-low", "world", name, "max", newTop, "value", DeepPack.TALL_MIN_TOP); return; }
        if (r.tall() && tallBefore && !down && !up) { send(sender, "deep-tall-already", "world", name); return; }
        if (up) {
            String problem = DeepPlan.validateTop(newMin, top, newTop);
            if (problem != null) { send(sender, problem, "world", name, "max", top, "value", newTop); return; }
        }
        if (down) {
            String problem = DeepPlan.validate(currentMin, newTop, newMin);
            if (problem != null) { send(sender, problem, "world", name, "min", currentMin, "value", newMin); return; }
        }
        if (plugin.manager().paths().datapackLevel() == null) { send(sender, "deep-failed", "error", "no main world folder for the data pack"); return; }
        List<String> flat = new ArrayList<>();
        List<DeepPlan.Entry> worlds = affected(flat);
        if (down && !flat.isEmpty()) { send(sender, "deep-flat", "worlds", String.join(", ", flat)); return; }
        String list = String.join(", ", worlds.stream().map(e -> e.world + (down ? " (" + plugin.lang().plain(sender, "deep-way-" + e.way.name().toLowerCase(Locale.ROOT)) + ")" : "")).toList());
        if (!r.confirmed()) {
            if (down) send(sender, "deep-explain", "from", currentMin, "to", newMin);
            if (up) send(sender, "deep-explain-up", "from", top, "to", newTop);
            send(sender, "deep-explain-worlds", "worlds", list);
            if (down) send(sender, "deep-explain-keep");
            if (up) send(sender, "deep-explain-keep-up");
            if (r.tall() && !tallBefore) send(sender, "deep-explain-tall", "top", DeepPack.tallPeak(newTop), "from", DeepPack.TALL_FROM, "band", DeepLand.TALL_BAND);
            send(sender, "deep-explain-final");
            if (sender instanceof Player p) {
                String[] withConfirm = java.util.Arrays.copyOf(args, args.length + 1);
                withConfirm[args.length] = "confirm";
                plugin.dialogs().confirm(plugin.owner(), p, plugin.lang().plain(p, "deep-confirm-title", "world", name),
                        plugin.lang().plain(p, "deep-confirm", "from", currentMin + ".." + top, "to", newMin + ".." + newTop, "worlds", list),
                        () -> command(p, label, withConfirm), () -> send(p, "deep-cancelled", "world", name), Player::isOnline);
            } else send(sender, "deep-confirm-console", "command", "/" + label + " " + String.join(" ", args));
            return;
        }
        DeepPlan plan = new DeepPlan();
        plan.oldMin = currentMin;
        plan.newMin = newMin;
        plan.top = top;
        plan.newTop = newTop;
        plan.tall = tall;
        plan.tallBefore = tallBefore;
        plan.by = sender.getName();
        plan.created = java.time.Instant.now().toString();
        for (DeepPlan.Entry e : worlds) plan.add(e);
        plan.log.add(plan.created + " asked by " + sender.getName() + ": " + String.join(" ", args) + " -> " + list);
        try {
            writePack(plan.newMin, plan.newTop, plan.tall);
            land.save(plan, true);
        } catch (IOException | RuntimeException failure) {
            send(sender, "deep-failed", "error", failure.getMessage());
            return;
        }
        plugin.audit(sender, name, "/worlds " + String.join(" ", args));
        Bukkit.dispatchCommand(Bukkit.getConsoleSender(), "save-all");
        send(sender, plan.down() || plan.up() ? "deep-saved-restart" : "deep-saved-restart-tall", "world", name, "label", label, "to", plan.newMin, "top", plan.newTop);
    }

    // ------------------------------------------------------------------------------------------ the data pack

    /** paths inside the pack this feature writes (only these are ever replaced or removed) */
    static final String TYPE_FILE = "data/minecraft/dimension_type/overworld.json";

    static String settingsFile(String settings) { return "data/minecraft/worldgen/noise_settings/" + settings + ".json"; }

    /**
     * Writes the whole height state {@code newMin..newTop} (always worked out from the server's vanilla files, so a
     * second change keeps the first): the dimension type, and the terrain settings moved down when the bottom is below
     * vanilla's. A higher top alone never changes the terrain settings; {@code tall} (1.28.0) makes them taller
     * and pins the features anchored to the top ({@link DeepPack#tallSettings}).
     */
    private void writePack(int newMin, int newTop, boolean tall) throws IOException {
        ClassLoader server = plugin.owner().getServer().getClass().getClassLoader();
        Path pack = DimensionPack.folder(plugin.manager().paths().datapackLevel());
        var files = plugin.core().data().files();
        String type = DeepPack.read(server, TYPE_FILE);
        int vanillaMin = DeepPack.range(type)[0];
        // everything is worked out before the first file is written: a half-written pack would mix two heights
        java.util.Map<String, String> out = new java.util.LinkedHashMap<>();
        out.put(TYPE_FILE, DeepPack.dimensionType(type, newMin, newTop));
        int vanillaTop = vanillaMin + DeepPack.range(type)[1];
        if (newMin != vanillaMin || tall) {
            var lookup = DeepPack.densityFunctions(server);
            for (String s : DeepPack.SETTINGS) {
                String vanilla;
                try { vanilla = DeepPack.read(server, settingsFile(s)); } catch (IOException missing) { continue; }
                String settings = newMin != vanillaMin ? DeepPack.noiseSettings(vanilla, lookup, vanillaMin, newMin) : vanilla;
                out.put(settingsFile(s), tall ? DeepPack.tallSettings(settings, lookup, newTop) : settings);
                // 1.28.0: the land without taller terrain, for the fade at the edges of generator zones (TallFade)
                if (tall) {
                    Path before = at.esoren.vystormworlds.land.TallFade.beforeTallFolder(plugin.owner().getDataFolder()).toPath();
                    Files.createDirectories(before);
                    files.write(before.resolve(s + ".json"), settings.getBytes(StandardCharsets.UTF_8));
                }
            }
        }
        if (tall) for (String f : DeepPack.TALL_FEATURES) {
            String vanilla;
            try { vanilla = DeepPack.read(server, featureFile(f)); } catch (IOException missing) { continue; }
            String fixed = DeepPack.anchorToVanillaTop(vanilla, vanillaTop);
            if (fixed != null) out.put(featureFile(f), fixed);
        }
        if (!Files.isRegularFile(pack.resolve("pack.mcmeta")))
            files.write(pack.resolve("pack.mcmeta"), DimensionPack.packMeta(DimensionPack.dataFormat(server)).getBytes(StandardCharsets.UTF_8));
        for (var e : out.entrySet()) files.write(pack.resolve(e.getKey()), e.getValue().getBytes(StandardCharsets.UTF_8));
        if (newMin == vanillaMin && !tall) for (String s : DeepPack.SETTINGS) Files.deleteIfExists(pack.resolve(settingsFile(s)));
        if (!tall) for (String f : DeepPack.TALL_FEATURES) Files.deleteIfExists(pack.resolve(featureFile(f)));
    }

    static String featureFile(String feature) { return "data/minecraft/worldgen/placed_feature/" + feature + ".json"; }

    /**
     * A cancelled change: back to the height the worlds have now. Before 1.27.0 the files were simply removed, which
     * would also have taken back an earlier, finished change; now the earlier state is written again.
     */
    private void restorePack(int min, int top, boolean tall) throws IOException {
        int[] vanilla = DeepPack.range(DeepPack.read(plugin.owner().getServer().getClass().getClassLoader(), TYPE_FILE));
        if (min == vanilla[0] && top == vanilla[0] + vanilla[1] && !tall) removePack();
        else writePack(min, top, tall);
    }

    private void removePack() throws IOException {
        Path pack = DimensionPack.folder(plugin.manager().paths().datapackLevel());
        Files.deleteIfExists(pack.resolve(TYPE_FILE));
        for (String s : DeepPack.SETTINGS) Files.deleteIfExists(pack.resolve(settingsFile(s)));
        for (String f : DeepPack.TALL_FEATURES) Files.deleteIfExists(pack.resolve(featureFile(f)));
    }

    // ------------------------------------------------------------------------------------------ host for the fill

    private final class Host implements DeepLand.Host {
        @Override public CompletableFuture<Chunk> chunk(World world, int cx, int cz) {
            return plugin.core().compat().platform().getChunkAtAsync(world, cx, cz);
        }

        @Override public World twin(DeepPlan.Entry e) {
            String name = DeepLand.TWIN_PREFIX + e.world.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_]", "_");
            World loaded = Bukkit.getWorld(name);
            if (loaded != null) return loaded;
            WorldPaths paths = plugin.manager().paths();
            WorldCreator creator = paths.modern()
                    ? plugin.core().compat().world().worldCreator(new NamespacedKey(NamespacedKey.MINECRAFT, name))
                    : new WorldCreator(name);
            creator.environment(World.Environment.NORMAL).seed(e.seed).generateStructures(e.structures);
            switch (e.settings) {
                case GenSettings.LARGE -> creator.type(WorldType.LARGE_BIOMES);
                case "minecraft:amplified" -> creator.type(WorldType.AMPLIFIED);
                default -> creator.type(WorldType.NORMAL);
            }
            SpawnSearch.forceSpawn(creator, 0, 64, 0);
            try {
                World twin = creator.createWorld();
                if (twin != null) twin.setAutoSave(false);
                return twin;
            } catch (RuntimeException | LinkageError failure) {
                plugin.owner().getLogger().warning("Vystorm Worlds: the hidden copy " + name + " could not be made: " + failure);
                return null;
            }
        }

        @Override public void dropTwin(World twin) {
            String name = twin.getName();
            if (!DeepLand.twin(name)) return;
            java.io.File folder = twin.getWorldFolder();
            Path managed = plugin.manager().paths().folder(name);
            if (!Bukkit.unloadWorld(twin, false)) { plugin.owner().getLogger().warning("Vystorm Worlds: the hidden copy " + name + " could not be unloaded; delete it after a restart."); return; }
            plugin.tasks().later(40L, () -> {
                for (Path p : List.of(managed, folder.toPath())) {
                    Path f = p.toAbsolutePath().normalize();
                    if (!f.getFileName().toString().toLowerCase(Locale.ROOT).startsWith(DeepLand.TWIN_PREFIX) || !Files.isDirectory(f)) continue;
                    try { WorldPaths.deleteTree(f); plugin.owner().getLogger().info("Vystorm Worlds: removed the hidden copy " + name + "."); }
                    catch (IOException failure) { plugin.owner().getLogger().warning("Vystorm Worlds: could not delete " + f + ": " + failure.getMessage()); }
                }
            });
        }
    }

    /** tab completion after {@code height WORLD} */
    static List<String> complete(String[] args) {
        if (args.length == 3) return List.of("status", "extend-down", "extend-up", "terrain", "cancel");
        String first = args[2].toLowerCase(Locale.ROOT);
        if (args.length < 4 || !first.startsWith("extend") && !first.equals("terrain")) return List.of();
        String before = args[args.length - 2].toLowerCase(Locale.ROOT);
        if (before.equals("extend-down")) return List.of("-128", "-256", "-512");
        if (before.equals("extend-up")) return List.of("384", "448", "512");
        if (before.equals("terrain")) return List.of("tall");
        if (before.equals("confirm")) return List.of();
        boolean hasDown = false, hasUp = false, hasTerrain = false;
        for (int i = 2; i < args.length - 1; i++) { hasDown |= args[i].equalsIgnoreCase("extend-down"); hasUp |= args[i].equalsIgnoreCase("extend-up"); hasTerrain |= args[i].equalsIgnoreCase("terrain"); }
        List<String> out = new ArrayList<>();
        if (!hasDown) out.add("extend-down");
        if (!hasUp) out.add("extend-up");
        if (!hasTerrain) out.add("terrain");
        out.add("confirm");
        return out;
    }
}
