package at.esoren.vystormworlds;

import at.esoren.vystormworlds.zones.SlowTerrain;
import at.esoren.vystormworlds.zones.Zone;
import at.esoren.vystormworlds.zones.ZoneGenerator;
import at.esoren.vystormworlds.zones.ZoneSet;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.world.AsyncStructureSpawnEvent;
import org.bukkit.generator.BiomeProvider;
import org.bukkit.generator.ChunkGenerator;
import org.bukkit.util.BoundingBox;

/** Generator zones: {@code /worlds zones}, the generator of a world that has them, and structures at their edges. */
final class WorldZones implements Listener {
    private final FullMode plugin;

    private final ZonePreparation preparation;

    WorldZones(FullMode plugin) { this.plugin = plugin; this.preparation = new ZonePreparation(plugin); }

    ZonePreparation preparation() { return preparation; }

    /** Why something is not possible: a language key with its values, and plain English for the log. */
    static final class Refused extends IllegalArgumentException {
        final String key;
        final transient Object[] values;

        Refused(String key, String english, Object... values) { super(english); this.key = key; this.values = values; }
    }

    /** Checks the generators of a world that was just made; the reason why it cannot stay loaded, or null. */
    String start(World world, ZoneGenerator zones) {
        try { trial(zones, world); }
        catch (Refused refused) { return refused.getMessage(); }
        zones.onWait((x, z, millis) -> preparation.waiting(world.getName(), x, z, millis));
        zones.onUnjoined((x, z) -> preparation.unjoined(world.getName(), x, z));
        return null;
    }

    /** Lets every generator of the zones make a few chunks of its land; nothing is written to the world. */
    private static void trial(ZoneGenerator zones, World world) { trial(zones, world, world.getName()); }

    /** @param own how the world's own generator is named in the reason */
    private static void trial(ZoneGenerator zones, World world, String own) {
        ZoneGenerator.Problem problem;
        try { problem = zones.trial(world); }
        catch (RuntimeException | LinkageError failure) { problem = new ZoneGenerator.Problem(0, ZoneGenerator.Problem.Reason.FAILS, failure.toString()); }
        if (problem == null) return;
        String who = problem.zone() < 0 ? own : zones.zones().zones().get(problem.zone()).generator();
        throw switch (problem.reason()) {
            case FAILS -> new Refused("zones-trial-fails", who + " cannot make land in this world: " + problem.detail(), "generator", who, "detail", problem.detail());
            case NO_GROUND -> new Refused("zones-trial-ground", who + " makes floating islands or no land at all, which cannot be joined with normal land", "generator", who);
            case TOO_HIGH -> new Refused("zones-trial-high", who + " makes land that is higher than this world", "generator", who);
        };
    }

    /**
     * @param serverOk a world the server makes itself may have zones (1.26.0): Vystorm Worlds is then named as its
     *                 generator in bukkit.yml (paper-global.yml on 26.4) and makes them from the next start on
     * @throws Refused when a world cannot have zones
     */
    static void check(WorldSettings w, boolean supported, boolean serverOk) {
        if (!supported) throw new Refused("zones-no-paper", "generator zones need Paper 1.20.6 or newer (or a fork of it), on 26.4 with Vystorm Core 0.85.4 or newer");
        if (w.serverWorld && !serverOk) throw new Refused("zones-no-server-world", "the server makes " + w.name + " itself before this plugin runs; use a world made with /worlds create", "world", w.name);
        if (w.kind.environment != World.Environment.NORMAL || w.kind == WorldKind.VOID) throw new Refused("zones-no-kind", "generator zones work in overworld terrain only, not in a " + w.kind.id() + " world", "kind", w.kind.id());
        if (w.customHeight()) throw new Refused("zones-no-height", "the server itself makes worlds with a custom build height, without generator zones");
    }

    private static final String STRATA = "VystormStrata";

    /** The Strata landscape a generator text names ("" = its default one), or null for anything else. */
    private static String landscape(String generator) {
        GeneratorSpec spec = GeneratorSpec.parse(generator);
        if (spec.type() == GeneratorSpec.Type.PLUGIN && spec.plugin().equalsIgnoreCase(STRATA)) return spec.id().split(":")[0].toLowerCase(Locale.ROOT);
        return spec.type() == GeneratorSpec.Type.PRESET && spec.id().startsWith("vystormstrata:") ? spec.id().substring("vystormstrata:".length()) : null;
    }

    /** Vystorm Strata can make several landscapes in one world since 1.8.3. */
    static boolean severalLandscapes(String version) {
        int[] need = {1, 8, 3};
        String[] parts = version.split("[^0-9]+");
        for (int i = 0; i < need.length; i++) {
            int part = i < parts.length && !parts[i].isEmpty() && parts[i].length() < 6 ? Integer.parseInt(parts[i]) : 0;
            if (part != need[i]) return part > need[i];
        }
        return true;
    }

    /** @throws Refused when the generators of the zones are not there or cannot work side by side */
    private void check(WorldSettings w, ZoneSet zones) {
        check(w, ZoneGenerator.supported(), true);
        Generators generators = plugin.manager().generators();
        org.bukkit.plugin.Plugin maker = generators.plugin(STRATA);
        boolean several = maker != null && severalLandscapes(maker.getDescription().getVersion());
        String strata = w.generator.none() ? null : landscape(w.generator.toString());
        for (Zone zone : zones.active().zones()) {
            GeneratorSpec spec = GeneratorSpec.parse(zone.generator());
            if (spec.type() == GeneratorSpec.Type.PLUGIN && generators.plugin(spec.plugin()) == null) throw new Refused("zones-no-plugin", "no plugin " + spec.plugin(), "plugin", spec.plugin());
            if (spec.type() == GeneratorSpec.Type.PRESET && VystormWorldsApi.generator(spec.id()).isEmpty()) throw new Refused("zones-no-preset", "no preset " + spec.id(), "preset", spec.id());
            String here = landscape(zone.generator());
            if (!several && here != null && strata != null && !here.equals(strata)) throw new Refused("zones-one-strata", "Vystorm Strata can make one landscape per world, this world already has '" + strata + "'", "landscape", strata.isEmpty() ? "default" : strata);
            if (here != null) strata = here;
        }
        World world = WorldManager.loaded(w.name);
        if (world == null) return; // tried when the world is loaded
        List<Zone> list = new ArrayList<>();
        List<ZoneGenerator.Source> sources = new ArrayList<>();
        List<Zone> before = w.zones.active().zones();
        // the world's own generator plugin must make ground too: one that makes no land (a void generator) was only
        // refused when the world was loaded again, so the whole world stayed unloaded after the restart
        if (before.isEmpty() && !zones.active().zones().isEmpty() && !w.generator.none() && landscape(w.generator.toString()) == null) {
            Generators.Resolved own = generators.resolve(w.generator, w.biomeProvider, w.name);
            if (own.failed()) throw new Refused("zones-trial-fails", own.error(), "generator", w.generator.toString(), "detail", own.error());
            trial(ZoneGenerator.ownTrial(zones.active(), new ZoneGenerator.Source(own.generator(), own.biomes())), world, w.generator.toString());
        }
        for (Zone zone : zones.active().zones()) {
            GeneratorSpec spec = GeneratorSpec.parse(zone.generator());
            if (spec.none() || landscape(zone.generator()) != null || before.stream().anyMatch(known -> known.generator().equals(zone.generator()))) continue;
            Generators.Resolved made = generators.resolve(spec, "", w.name);
            if (made.failed()) throw new Refused("zones-trial-fails", made.error(), "generator", zone.generator(), "detail", made.error());
            list.add(zone);
            sources.add(new ZoneGenerator.Source(made.generator(), made.biomes()));
        }
        if (!list.isEmpty()) trial(new ZoneGenerator(zones.withZones(list), new ZoneGenerator.Source(null, null), sources), world);
    }

    /** The generator of {@code w} with its zones around what the world would use alone ({@code null} = vanilla). */
    static Generators.Resolved wrap(Generators generators, WorldSettings w, ChunkGenerator generator, BiomeProvider biomes, boolean supported) {
        return wrap(generators, w, generator, biomes, supported, false);
    }

    /** @param server the world is one the server makes itself while it starts (its generator is this plugin) */
    static Generators.Resolved wrap(Generators generators, WorldSettings w, ChunkGenerator generator, BiomeProvider biomes, boolean supported, boolean server) {
        try { check(w, supported, server); }
        catch (Refused refused) { return new Generators.Resolved(null, null, refused.getMessage()); }
        ZoneSet active = w.zones.active();
        ZoneGenerator[] zoned = new ZoneGenerator[1];
        List<ChunkGenerator> takingPart = new ArrayList<>();
        Map<String, ZoneGenerator.Source> known = new HashMap<>();
        List<ZoneGenerator.Source> sources = new ArrayList<>();
        try { generator = adopt(generator, zoned, takingPart); }
        catch (RuntimeException | LinkageError refused) { return new Generators.Resolved(null, null, "its own generator: " + refused.getMessage()); }
        for (Zone zone : active.zones()) {
            ZoneGenerator.Source source = known.get(zone.generator());
            if (source == null) {
                GeneratorSpec spec;
                try { spec = GeneratorSpec.parse(zone.generator()); }
                catch (IllegalArgumentException bad) { return new Generators.Resolved(null, null, "zone " + zone + ": " + bad.getMessage()); }
                Generators.Resolved resolved = generators.resolve(spec, "", w.name);
                if (resolved.failed()) return new Generators.Resolved(null, null, "zone " + zone + ": " + resolved.error());
                try { source = new ZoneGenerator.Source(adopt(resolved.generator(), zoned, takingPart), resolved.biomes()); }
                catch (RuntimeException | LinkageError refused) { return new Generators.Resolved(null, null, "zone " + zone + ": " + refused.getMessage()); }
                known.put(zone.generator(), source);
            }
            sources.add(source);
        }
        zoned[0] = new ZoneGenerator(active, new ZoneGenerator.Source(generator, biomes), sources);
        return new Generators.Resolved(zoned[0], null, null); // it brings its own biomes, which must be asked early
    }

    /** Tells a generator that it shares the world, and takes the one it names for that. */
    private static ChunkGenerator adopt(ChunkGenerator generator, ZoneGenerator[] zoned, List<ChunkGenerator> takingPart) {
        if (generator == null) return null;
        ChunkGenerator[] own = new ChunkGenerator[1];
        if (generator.getClass().getName().startsWith("at.esoren.strata.") && !SlowTerrain.takesPart(generator))
            throw new IllegalArgumentException("generator zones need Vystorm Strata 1.8.3 or newer");
        own[0] = SlowTerrain.forZones(generator, chunk -> zoned[0] == null || own[0] == null ? null : zoned[0].use(own[0], chunk), List.copyOf(takingPart));
        takingPart.add(own[0]);
        return own[0];
    }

    // ------------------------------------------------------------------ structures

    /**
     * A village, outpost or temple whose place reaches into a transition strip would be torn by the edge, so it does not
     * start there. What lies completely under the ground of both sides (mineshafts, strongholds) is left alone.
     */
    @EventHandler(ignoreCancelled = true)
    public void structure(AsyncStructureSpawnEvent event) {
        if (!(event.getWorld().getGenerator() instanceof ZoneGenerator zones)) return;
        BoundingBox box = event.getBoundingBox();
        World world = event.getWorld();
        for (double x = box.getMinX(); ; x = Math.min(x + 12, box.getMaxX())) {
            for (double z = box.getMinZ(); ; z = Math.min(z + 12, box.getMaxZ())) {
                if (zones.inStrip(world, x, z) && box.getMaxY() > zones.lowestGround(world, (int) x, (int) z) - 8) { event.setCancelled(true); return; }
                if (z >= box.getMaxZ()) break;
            }
            if (x >= box.getMaxX()) break;
        }
    }

    // ------------------------------------------------------------------ command

    /** {@code /worlds zones WORLD [add ZONE | set N ZONE | insert N ZONE | up N | on N | off N | remove N | clear | center X Z | width N | style rocks|sea | pass N]} */
    void command(CommandSender sender, WorldSettings w, String label, String[] args) {
        if (args.length == 2) { show(sender, w); return; }
        boolean land;
        try { land = edit(sender, w, Arrays.asList(args).subList(2, args.length)); }
        catch (IllegalArgumentException bad) {
            plugin.lang().send(sender, "zones-bad", "problem", why(sender, bad));
            if (!(bad instanceof Refused)) plugin.lang().send(sender, "usage-zones", "label", label);
            return;
        }
        show(sender, w);
        notes(sender, w.zones);
        if (land && startWorld(w)) plugin.lang().send(sender, "zones-changed-restart", "world", w.name);
        else if (land) plugin.lang().send(sender, "zones-changed", "world", w.name, "label", label);
        else plugin.lang().send(sender, "zones-saved", "world", w.name);
    }

    /** The reason of a refused change in the reader's language. */
    String why(CommandSender sender, IllegalArgumentException bad) {
        return bad instanceof Refused refused ? plugin.lang().plain(sender, refused.key, refused.values) : bad.getMessage();
    }

    /**
     * Changes the zones of a world and saves them; command and menu both end here. Chunks are never touched: the running
     * world keeps its generator until it is loaded again.
     *
     * @return whether the land of new chunks changes
     * @throws IllegalArgumentException when the change is not possible; nothing is changed then
     */
    boolean edit(CommandSender sender, WorldSettings w, List<String> words) {
        ZoneSet before = w.zones, next = change(before, words);
        // switching off, removing and reordering stay possible while another generator is missing
        if (List.of("add", "insert", "set", "on").contains(words.get(0).toLowerCase(Locale.ROOT)) && !next.active().isEmpty()) check(w, next);
        // 1.26.0: a world the server makes itself gets this plugin as its generator, so it makes the zones after a restart
        if (startWorld(w) && !next.active().isEmpty() && !serverGenerator(w)) {
            String value = plugin.owner().getName() + (w.generator.none() ? "" : ":" + w.generator);
            try { Generators.configure(plugin.core().data().files(), Generators.PAPER_GLOBAL, Generators.BUKKIT_YML, WorldDimensions.serverName(w), value); }
            catch (java.io.IOException | RuntimeException failure) {
                throw new Refused("zones-server-config", "the generator of " + w.name + " cannot be set in the server's configuration: " + failure.getMessage(), "world", w.name, "detail", String.valueOf(failure.getMessage()));
            }
            plugin.owner().getLogger().info("World " + w.name + ": generator set to " + value + " in the server's configuration, so its generator zones apply from the next start.");
        }
        w.zones = next;
        if (!plugin.saveRegistry()) { w.zones = before; throw new Refused("save-retry", "worlds.yml could not be written"); }
        plugin.audit(sender, w.name, "/worlds zones " + w.name + " " + String.join(" ", words));
        return !before.active().equals(next.active());
    }

    /**
     * A world the server makes itself while it starts: its main worlds, a datapack dimension ({@code <level>_<ns>_<id>})
     * and, on Folia, every loaded world (nothing can load one later there). Its zones come through the server's
     * configuration naming this plugin as the generator.
     */
    boolean startWorld(WorldSettings w) {
        if (w.serverWorld) return true;
        World world = WorldManager.loaded(w.name);
        // Folia (1.25.0): a world of the data pack that waits for the restart gets its generator now, so it starts with its zones
        if (plugin.folia() && w.packWorld()) return true;
        return world != null && (plugin.folia() || WorldDimensions.datapackDimension(world));
    }

    /** Whether the server's configuration names this plugin as the generator of a world it makes itself. */
    boolean serverGenerator(WorldSettings w) {
        String[] configured = Generators.configured(Generators.PAPER_GLOBAL, Generators.BUKKIT_YML, WorldDimensions.serverName(w));
        try {
            GeneratorSpec spec = GeneratorSpec.parse(configured[0]);
            return spec.type() == GeneratorSpec.Type.PLUGIN && spec.plugin().equalsIgnoreCase(plugin.owner().getName()) && plugin.manager().generators().presetOf(spec) == null;
        } catch (IllegalArgumentException bad) { return false; }
    }

    /** Why this world cannot have zones at all, in the reader's language, or null. */
    String refusal(CommandSender sender, WorldSettings w) {
        try { check(w, ZoneGenerator.supported(), true); return null; }
        catch (Refused refused) { return why(sender, refused); }
    }

    /** Saved zones that are not those of the running world, or a world that did not load with them. */
    boolean waiting(WorldSettings w) {
        World world = WorldManager.loaded(w.name);
        if (world == null) return !w.zones.isEmpty() && plugin.manager().loadError(w.name) != null;
        return world.getGenerator() instanceof ZoneGenerator zoned ? !zoned.zones().equals(w.zones.active()) : !w.zones.active().isEmpty();
    }

    private void notes(CommandSender sender, ZoneSet zones) {
        if (!zones.tooNarrow().isEmpty()) plugin.lang().send(sender, "zones-narrow", "zones", zones.tooNarrow().toString(), "width", zones.width());
        for (ZoneSet.Overlap o : zones.overlaps()) plugin.lang().send(sender, o.hidden() ? "zones-hidden" : "zones-overlap", "upper", o.upper(), "lower", o.lower());
    }

    /** The zones after one change. Pure, for tests. */
    static ZoneSet change(ZoneSet zones, List<String> words) {
        String op = words.get(0).toLowerCase(Locale.ROOT);
        List<Zone> list = new ArrayList<>(zones.zones());
        switch (op) {
            case "add" -> { return zones.plus(zone(words, 1)); }
            case "insert" -> {
                int at = number(words, 1, list.size() + 1);
                Zone zone = zone(words, 2);
                list = new ArrayList<>(ZoneSet.sameRegions(list, zone));
                list.add(at - 1, zone);
            }
            case "set" -> {
                int at = number(words, 1, list.size()) - 1;
                Zone zone = zone(words, 2);
                for (int i = 0; i < list.size(); i++) if (i != at && zone.side() != null && list.get(i).side() == zone.side()) throw new IllegalArgumentException(zone.side().word() + " is zone " + (i + 1) + " already");
                list = new ArrayList<>(ZoneSet.sameRegions(list, zone));
                list.set(at, zone);
            }
            case "on", "off" -> {
                int at = number(words, 1, list.size()) - 1;
                list.set(at, list.get(at).withOn(op.equals("on")));
            }
            case "up" -> {
                int at = number(words, 1, list.size()) - 1;
                if (at > 0) java.util.Collections.swap(list, at, at - 1);
            }
            case "remove" -> list.remove(number(words, 1, list.size()) - 1);
            case "clear" -> { return ZoneSet.NONE; }
            case "center" -> {
                int[] center = ZoneSet.center(words.subList(1, words.size()));
                return zones.withCenter(center[0], center[1]);
            }
            case "width" -> { return zones.withWidth(between(words, ZoneSet.MIN_WIDTH, ZoneSet.MAX_WIDTH)); }
            case "pass" -> { return zones.withPassEvery(words.size() > 1 && words.get(1).equals("0") ? 0 : between(words, ZoneSet.MIN_PASS, ZoneSet.MAX_PASS)); }
            case "style" -> {
                try { return zones.withStyle(ZoneSet.Style.valueOf(words.size() < 2 ? "" : words.get(1).toUpperCase(Locale.ROOT))); }
                catch (IllegalArgumentException bad) { throw new IllegalArgumentException("style rocks or style sea"); }
            }
            default -> throw new IllegalArgumentException("unknown: " + words.get(0));
        }
        return zones.withZones(list);
    }

    /** A zone whose generator text can be read. */
    private static Zone zone(List<String> words, int from) {
        Zone zone = Zone.parse(words.subList(from, words.size()));
        if (!zone.generator().matches("\\S*")) throw new IllegalArgumentException("a generator without spaces");
        return zone.withGenerator(GeneratorSpec.parse(zone.generator()).toString());
    }

    private static int number(List<String> words, int i, int max) {
        try {
            int value = Integer.parseInt(words.size() > i ? words.get(i) : "");
            if (value >= 1 && value <= max) return value;
        } catch (NumberFormatException bad) { /* below */ }
        throw new IllegalArgumentException("number of a zone, 1 to " + max);
    }

    private static int between(List<String> words, int min, int max) {
        try {
            int value = Integer.parseInt(words.size() > 1 ? words.get(1) : "");
            if (value >= min && value <= max) return value;
        } catch (NumberFormatException bad) { /* below */ }
        throw new IllegalArgumentException(words.get(0) + " " + min + " to " + max);
    }

    private void show(CommandSender sender, WorldSettings w) {
        if (w.zones.isEmpty()) { plugin.lang().send(sender, "zones-none", "world", w.name); return; }
        plugin.lang().send(sender, "zones-header", "world", w.name, "count", w.zones.zones().size(), "width", w.zones.width(),
                "style", w.zones.style().name().toLowerCase(Locale.ROOT), "pass", w.zones.passEvery());
        int i = 0;
        for (Zone zone : w.zones.zones()) plugin.lang().send(sender, zone.on() ? "zones-entry" : "zones-entry-off", "number", ++i, "zone", zone.withOn(true).toString());
        if (w.zones.centerX() != 0 || w.zones.centerZ() != 0) plugin.lang().send(sender, "zones-center", "x", w.zones.centerX(), "z", w.zones.centerZ());
        String error = plugin.manager().loadError(w.name);
        if (error != null) plugin.lang().send(sender, "zones-bad", "problem", error);
        World world = WorldManager.loaded(w.name);
        int percent = preparation.percent(world);
        if (percent >= 0 && percent < 100) plugin.lang().send(sender, "zones-progress", "percent", percent);
        long[] joining = plugin.existingLand() == null ? null : plugin.existingLand().progress(w.name);
        if (joining != null) plugin.lang().send(sender, "zones-joining", "done", Math.max(0, joining[0]), "total", Math.max(0, joining[1]), "joined", joining[2]);
        if (world != null && world.getGenerator() instanceof ZoneGenerator zoned && zoned.joined() > 0)
            plugin.lang().send(sender, "zones-timing", "chunks", zoned.joined(), "millis", String.format(Locale.ROOT, "%.1f", zoned.millisEach()));
    }

    /** Completion after {@code /worlds zones WORLD}. */
    static List<String> complete(String[] args, List<String> generators) {
        if (args.length == 3) return List.of("add", "set", "insert", "up", "on", "off", "remove", "clear", "center", "width", "style", "pass");
        String op = args[2].toLowerCase(Locale.ROOT);
        if (op.equals("style") && args.length == 4) return List.of("rocks", "sea");
        if (op.equals("width") && args.length == 4) return List.of("64", "96", "160");
        if (op.equals("pass") && args.length == 4) return List.of("0", "256", "384", "1000");
        if (op.equals("center") && args.length <= 5) return List.of("0");
        int kind = op.equals("add") ? 3 : op.equals("insert") || op.equals("set") ? 4 : -1;
        if (kind < 0 || args.length <= kind) return List.of();
        if (args.length == kind + 1) return List.of("around", "north", "east", "south", "west", "area", "mix");
        List<String> list = new ArrayList<>();
        int words = args.length - kind - 2; // finished words after the kind
        boolean area = args[kind].equalsIgnoreCase("area"), mix = args[kind].equalsIgnoreCase("mix"), around = mix || args[kind].equalsIgnoreCase("around");
        if (area && words % 3 == 0) list.addAll(List.of("x", "z"));
        if (area ? words > 0 && words % 3 == 0 : words > 0) { list.addAll(generators); list.add("vanilla"); }
        if (area ? words % 3 != 0 : words < (around ? 2 : 1)) list.addAll(!mix ? List.of("10k", "20k") : words == 0 ? List.of("2k", "3k", "5k") : List.of("25", "50"));
        return list;
    }
}
