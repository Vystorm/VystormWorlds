package at.esoren.vystormworlds;

import at.esoren.vystormworlds.zones.ZoneGenerator;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

/** Handles pregeneration commands, trim requests and completions. Server thread only. */
final class PregenCommand {
    private final FullMode plugin;
    private final WorldPregen runtime;

    PregenCommand(FullMode plugin, WorldPregen runtime) {
        this.plugin = plugin;
        this.runtime = runtime;
    }

    /** above this many chunks the command asks for {@code confirm} */
    static final long CONFIRM_ABOVE = 40_000;

    /**
     * {@code /worlds pregen} | {@code status} | {@code history [N]} | {@code bar [on|off]} | {@code speed N} |
     * {@code all [options]} | {@code trim WORLD ...} | {@code WORLD [options]} | {@code WORLD status|pause|continue|cancel [#ID]}
     */
    void command(CommandSender sender, String label, String[] args) {
        if (args.length < 2 || args[1].equalsIgnoreCase("status") || args[1].equalsIgnoreCase("list")) { status(sender, label); return; }
        String first = args[1].toLowerCase(Locale.ROOT);
        switch (first) {
            case "history" -> { history(sender, args.length > 2 ? parseInt(args[2], 10) : 10); return; }
            case "bar", "bossbar" -> { runtime.progress().bar(sender, args.length > 2 ? args[2] : "toggle"); return; }
            case "speed" -> { speed(sender, label, args.length > 2 ? args[2] : null); return; }
            case "all" -> { startAll(sender, label, args); return; }
            case "trim" -> { trim(sender, label, args); return; }
            default -> { }
        }
        String op = args.length > 2 ? args[2].toLowerCase(Locale.ROOT) : "";
        World loaded = world(args[1]);
        String name = loaded != null ? loaded.getName() : args[1];
        List<PregenJob> mine = jobsOf(name, args.length > 3 ? args[3] : null);
        switch (op) {
            case "status" -> {
                if (mine.isEmpty()) { send(sender, "pregen-none", "world", name, "label", label); return; }
                for (PregenJob j : mine) status(sender, j);
            }
            case "pause" -> {
                if (mine.isEmpty()) { send(sender, "pregen-none", "world", name, "label", label); return; }
                for (PregenJob j : mine) { j.paused = true; j.clearSamples(); runtime.store().save(j, false); }
                send(sender, "pregen-paused", "world", name, "label", label);
            }
            case "continue", "resume" -> {
                if (mine.isEmpty()) { send(sender, "pregen-none", "world", name, "label", label); return; }
                for (PregenJob j : mine) {
                    j.paused = false;
                    if (sender instanceof Player p) j.starter = p.getUniqueId().toString();
                    runtime.store().save(j, false);
                }
                send(sender, "pregen-continued", "world", name);
            }
            case "cancel", "stop" -> {
                if (mine.isEmpty()) { send(sender, "pregen-none", "world", name, "label", label); return; }
                long done = 0;
                for (PregenJob j : mine) { done += j.done; runtime.end(j, "cancelled"); }
                send(sender, "pregen-cancelled", "world", name, "done", done);
            }
            default -> start(sender, label, args);
        }
    }

    /** the jobs of a world, or the one with {@code #ID} */
    private List<PregenJob> jobsOf(String world, String idArg) {
        List<PregenJob> out = new ArrayList<>();
        Integer id = idArg != null && idArg.startsWith("#") ? parseInt(idArg.substring(1), -1) : null;
        for (PregenJob j : runtime.jobs()) if (WorldPregen.key(j.world).equals(WorldPregen.key(world)) && (id == null || j.id == id)) out.add(j);
        return out;
    }

    private static int parseInt(String s, int fallback) {
        try { return Integer.parseInt(s.trim()); } catch (NumberFormatException bad) { return fallback; }
    }

    /** A loaded world by its Bukkit name or a namespaced key ({@code minecraft:overworld}, {@code minecraft:the_nether}). */
    static World world(String name) {
        World w = WorldManager.loaded(name);
        if (w != null) return w;
        w = Bukkit.getWorld(name);
        if (w != null || name == null || !name.contains(":")) return w;
        String lower = name.toLowerCase(Locale.ROOT);
        List<World> all = Bukkit.getWorlds();
        if (!all.isEmpty()) {
            World main = all.getFirst();
            switch (lower) {
                case "minecraft:overworld" -> { return main; }
                case "minecraft:the_nether" -> { for (World x : all) if (x.getEnvironment() == World.Environment.NETHER) return x; }
                case "minecraft:the_end" -> { for (World x : all) if (x.getEnvironment() == World.Environment.THE_END) return x; }
                default -> { }
            }
        }
        // Bukkit.getWorld(NamespacedKey) is Paper only: looked up by reflection so Spigot loads this class unchanged
        try {
            NamespacedKey k = NamespacedKey.fromString(lower);
            if (k != null) w = (World) Bukkit.class.getMethod("getWorld", NamespacedKey.class).invoke(null, k);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError old) { w = null; }
        if (w == null && lower.startsWith("minecraft:")) w = WorldManager.loaded(lower.substring("minecraft:".length()));
        return w;
    }

    private void start(CommandSender sender, String label, String[] args) {
        World world = world(args[1]);
        if (world == null) { send(sender, "pregen-not-loaded", "world", args[1]); return; }
        PregenRequest r = PregenRequest.parse(args, 2, plugin.owner().getConfig().getInt("pregen.default-radius", 1000), !(sender instanceof Player));
        if (r.error() != null) { send(sender, r.error(), "label", label); return; }
        PregenJob job = job(sender, world, r);
        if (job == null) { send(sender, "pregen-no-zones", "world", world.getName()); return; }
        long chunks = job.total();
        if (chunks > CONFIRM_ABOVE && !r.confirmed()) {
            StringBuilder again = new StringBuilder("/" + label);
            for (String a : args) again.append(' ').append(a);
            send(sender, "pregen-confirm", "world", world.getName(), "chunks", chunks, "command", again + " confirm");
            return;
        }
        queue(sender, label, job, r.radius(), args);
    }

    /** a job for a world; null when a zones area was asked for a world without zones */
    private PregenJob job(CommandSender sender, World world, PregenRequest r) {
        Location spawn = world.getSpawnLocation();
        PregenPlan plan = r.plan(spawn.getX(), spawn.getZ());
        if (plan.area() instanceof PregenArea.Zones zones) {
            if (!(world.getGenerator() instanceof ZoneGenerator)) return null;
            WorldPregen.bind(zones, world);
            plan.recount();
        }
        PregenJob job = new PregenJob(world.getName(), plan);
        if (sender instanceof Player p) job.starter = p.getUniqueId().toString();
        return job;
    }

    private void queue(CommandSender sender, String label, PregenJob job, int radius, String[] args) {
        runtime.enqueue(job);
        plugin.audit(sender, job.world, "/worlds pregen " + String.join(" ", java.util.Arrays.copyOfRange(args, 1, args.length)));
        boolean first = runtime.runnable().orElse(null) == job;
        PregenPlan plan = job.plan;
        send(sender, first ? "pregen-started" : "pregen-queued", "world", job.world, "chunks", job.total(), "radius", radius,
                "x", plan.centerX() * 16 + 8, "z", plan.centerZ() * 16 + 8, "shape", plan.area() == null ? plan.shape().id() : plan.area().spec(),
                "label", label, "id", job.id, "place", runtime.jobs().indexOf(job) + 1);
    }

    /** {@code /worlds pregen all [options]}: one job for every loaded world (other dimensions and plugin worlds too) */
    private void startAll(CommandSender sender, String label, String[] args) {
        PregenRequest r = PregenRequest.parse(args, 2, plugin.owner().getConfig().getInt("pregen.default-radius", 1000), !(sender instanceof Player));
        if (r.error() != null) { send(sender, r.error(), "label", label); return; }
        List<PregenJob> made = new ArrayList<>();
        long total = 0;
        for (World w : Bukkit.getWorlds()) {
            PregenJob job = job(sender, w, r);
            if (job == null) continue; // zones asked, world has none
            made.add(job);
            total += job.total();
        }
        if (made.isEmpty()) { send(sender, "pregen-idle", "label", label); return; }
        if (total > CONFIRM_ABOVE && !r.confirmed()) {
            StringBuilder again = new StringBuilder("/" + label);
            for (String a : args) again.append(' ').append(a);
            send(sender, "pregen-confirm", "world", made.size() + " worlds", "chunks", total, "command", again + " confirm");
            return;
        }
        for (PregenJob job : made) queue(sender, label, job, r.radius(), args);
        send(sender, "pregen-all", "count", made.size(), "chunks", total);
    }

    private void status(CommandSender sender, String label) {
        if (runtime.jobs().isEmpty()) { send(sender, "pregen-idle", "label", label); return; }
        for (PregenJob j : runtime.jobs()) status(sender, j);
        if (runtime.decision().pause() || runtime.cap().perSecond() > 0)
            send(sender, "pregen-governor", "state", runtime.stateText(sender), "cap", runtime.cap().perSecond() > 0 ? WorldPregen.fmt(runtime.cap().perSecond()) : "-");
    }

    private void status(CommandSender sender, PregenJob job) {
        send(sender, "pregen-status", "world", job.world + " #" + job.id, "done", job.done, "total", job.total(), "percent", WorldPregen.fmt(job.percent()),
                "rate", WorldPregen.fmt(job.rate()), "eta", PregenJob.duration(job.etaSeconds()),
                "state", plugin.lang().plain(sender, job.paused || job == runtime.current() && runtime.decision().pause() ? "pregen-state-paused" : job == runtime.current() ? "pregen-state-running" : "pregen-state-waiting"),
                "later", job.later.size());
    }

    /** read right here: the log is small (one line per job) and an answer later would not reach RCON */
    private void history(CommandSender sender, int n) {
        List<String> out;
        try { out = runtime.store().history(n); }
        catch (IOException failure) { out = List.of(); }
        if (out.isEmpty()) { send(sender, "pregen-history-none"); return; }
        send(sender, "pregen-history-head", "count", out.size());
        for (String l : out) sender.sendMessage(" " + l);
    }

    /** {@code /worlds pregen speed N}: the speed cap in chunks per second (0 = none), saved in config.yml */
    private void speed(CommandSender sender, String label, String value) {
        if (value == null) { send(sender, "pregen-speed-now", "cap", runtime.cap().perSecond() > 0 ? WorldPregen.fmt(runtime.cap().perSecond()) : "-", "label", label); return; }
        double v;
        try { v = Math.max(0, Math.min(10_000, Double.parseDouble(value))); }
        catch (NumberFormatException bad) { send(sender, "pregen-usage", "label", label); return; }
        plugin.owner().getConfig().set("pregen.max-chunks-per-second", v);
        plugin.owner().saveConfig();
        runtime.cap().set(v);
        send(sender, "pregen-speed-set", "cap", v > 0 ? WorldPregen.fmt(v) : "-");
    }

    // ------------------------------------------------------------------ trim

    /**
     * {@code /worlds pregen trim WORLD [RADIUS] [center X Z] [square|circle] [rect ..] [polygon ..] [inhabited SECONDS] [confirm|--yes]}:
     * always counts first; with confirm the plan is saved and applied at the next server start (backup first).
     */
    private void trim(CommandSender sender, String label, String[] args) {
        if (args.length < 3) { send(sender, "pregen-trim-usage", "label", label); return; }
        World world = world(args[2]);
        String name = world != null ? world.getName() : args[2];
        long inhabited = -1;
        List<String> rest = new ArrayList<>();
        for (int i = 3; i < args.length; i++) {
            if (args[i].equalsIgnoreCase("inhabited") && i + 1 < args.length) {
                try { inhabited = Math.max(0, Math.round(Double.parseDouble(args[++i]) * 20)); }
                catch (NumberFormatException bad) { send(sender, "pregen-trim-usage", "label", label); return; }
            } else rest.add(args[i]);
        }
        boolean hasArea = rest.stream().anyMatch(a -> !a.equalsIgnoreCase("confirm") && !a.equalsIgnoreCase("--yes") && !a.equalsIgnoreCase("-y"));
        String[] reqArgs = new String[rest.size() + 2];
        reqArgs[0] = "pregen";
        reqArgs[1] = name;
        for (int i = 0; i < rest.size(); i++) reqArgs[i + 2] = rest.get(i);
        PregenRequest r = PregenRequest.parse(reqArgs, 2, 0, !(sender instanceof Player));
        if (r.error() != null || r.area() instanceof PregenArea.Zones) { send(sender, "pregen-trim-usage", "label", label); return; }
        if (!hasArea && inhabited < 0) { send(sender, "pregen-trim-usage", "label", label); return; }
        PregenArea keep = null;
        if (hasArea) {
            Location spawn = world != null ? world.getSpawnLocation() : new Location(null, 0, 0, 0);
            PregenPlan plan = r.plan(spawn.getX(), spawn.getZ());
            PregenArea shape = plan.area();
            if (shape == null) {
                // the square or circle of the plan as an area to keep
                int cx = plan.centerX(), cz = plan.centerZ(), rad = plan.radius();
                shape = plan.shape() == PregenPlan.Shape.SQUARE ? new PregenArea.Rect(cx - rad, cz - rad, cx + rad, cz + rad)
                        : PregenRequest.circle(cx, cz, rad);
            }
            keep = shape;
        }
        PregenTrim.Rule rule = new PregenTrim.Rule(keep, inhabited);
        Path dir = world != null ? folderOf(world) : plugin.generatorSwitch().folder(name, null);
        boolean confirmed = r.confirmed();
        StringBuilder again = new StringBuilder("/" + label);
        for (String a : args) again.append(' ').append(a);
        send(sender, "pregen-trim-counting", "world", name);
        plugin.tasks().async(() -> {
            PregenTrim.Counts c;
            try { c = PregenTrim.scan(dir, rule); }
            catch (IOException | RuntimeException failure) {
                plugin.tasks().now(() -> send(sender, "pregen-trim-failed", "world", name, "error", String.valueOf(failure.getMessage())));
                return;
            }
            PregenTrim.Counts counts = c;
            String saved = null;
            if (confirmed && counts.delete() > 0) {
                try { PregenTrim.savePlan(plugin.owner().getDataFolder(), name, dir, rule); saved = "ok"; }
                catch (IOException failure) { saved = null; }
            }
            String done = saved;
            plugin.owner().getLogger().info("Trim " + name + " (counted, nothing deleted): " + counts.chunks() + " chunks in the region files, "
                    + counts.delete() + " would go in " + counts.files() + " region files" + (confirmed && done != null ? "; planned for the next server start" : ""));
            plugin.tasks().now(() -> {
                send(sender, "pregen-trim-count", "world", name, "chunks", counts.chunks(), "delete", counts.delete(), "files", counts.files());
                if (counts.delete() == 0) return;
                if (!confirmed) { send(sender, "pregen-trim-confirm", "command", again + " confirm"); return; }
                if (done == null) { send(sender, "pregen-trim-failed", "world", name, "error", "plan not saved"); return; }
                plugin.audit(sender, name, "/worlds pregen trim " + String.join(" ", java.util.Arrays.copyOfRange(args, 2, args.length)));
                send(sender, "pregen-trim-planned", "world", name);
            });
        });
    }

    /** the folder of a world's chunk data (with region/), also for nether and end of the old folder layout */
    private Path folderOf(World world) {
        Path f = plugin.generatorSwitch().folder(world.getName(), world);
        if (Files.isDirectory(f.resolve("region"))) return f;
        for (String dim : List.of("DIM-1", "DIM1")) if (Files.isDirectory(f.resolve(dim).resolve("region"))) return f.resolve(dim);
        return f;
    }

    private void send(CommandSender s, String key, Object... args) { plugin.lang().send(s, key, args); }

    // ------------------------------------------------------------------ completion

    static List<String> complete(String[] args, List<String> worlds) {
        List<String> out = new ArrayList<>();
        if (args.length == 2) {
            out.addAll(worlds);
            out.addAll(List.of("status", "history", "bar", "speed", "all", "trim"));
            return out;
        }
        String first = args[1].toLowerCase(Locale.ROOT);
        if (first.equals("trim") && args.length == 3) return worlds;
        if (first.equals("bar") && args.length == 3) return List.of("on", "off");
        if (first.equals("speed") && args.length == 3) return List.of("0", "50", "100", "200");
        if (args.length == 3 && !first.equals("trim") && !first.equals("all"))
            out.addAll(List.of("1000", "2000", "5000", "status", "pause", "continue", "cancel"));
        else if (args.length >= 3) {
            String prev = args[args.length - 2].toLowerCase(Locale.ROOT);
            if (prev.equals("center")) out.add("0");
            else if (prev.equals("inhabited")) out.add("60");
            else {
                out.addAll(List.of("center", "spawn", "square", "circle", "rect", "polygon", "zones", "confirm"));
                if (first.equals("trim")) out.add("inhabited");
            }
        }
        return out;
    }
}
