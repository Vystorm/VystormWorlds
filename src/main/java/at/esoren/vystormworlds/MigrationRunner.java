package at.esoren.vystormworlds;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Date;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.logging.Level;
import org.bukkit.OfflinePlayer;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.serialization.ConfigurationSerializable;
import org.bukkit.configuration.serialization.ConfigurationSerialization;
import org.bukkit.inventory.ItemStack;

/**
 * {@code /worlds import multiverse [apply]} and the "From Multiverse" part of the import page (1.25.0): shows what
 * {@link MultiverseImport} found, then applies it. worlds.yml is copied before anything changes. Worlds already in
 * Vystorm Worlds keep their type, seed and generator and get the rules from Multiverse; new worlds are added only when
 * their folder exists (and loaded when Multiverse loaded them). Saved inventories of Multiverse-Inventories become group
 * states; a player who already has a state in that group keeps it, so running the import twice changes nothing.
 */
final class MigrationRunner {
    /** What the last check or apply found, for the menu. */
    record Summary(int newWorlds, int updated, int missing, int groups, int profiles, int notes, boolean found) {}

    private final FullMode plugin;
    private boolean running;

    MigrationRunner(FullMode plugin) { this.plugin = plugin; }

    Path pluginsFolder() { return plugin.owner().getDataFolder().toPath().toAbsolutePath().getParent(); }

    MultiverseImport.Plan plan() {
        List<World> worlds = plugin.owner().getServer().getWorlds();
        return MultiverseImport.read(pluginsFolder(), worlds.isEmpty() ? "world" : worlds.getFirst().getName());
    }

    /** Counts for the menu, without changing anything. */
    Summary summary() {
        if (!MultiverseImport.present(pluginsFolder())) return new Summary(0, 0, 0, 0, 0, 0, false);
        MultiverseImport.Plan plan = plan();
        int created = 0, updated = 0, missing = 0, notes = plan.notes().size();
        for (MultiverseImport.WorldPlan w : plan.worlds()) {
            notes += w.notes().size();
            switch (state(w)) {
                case "new" -> created++;
                case "update" -> updated++;
                default -> missing++;
            }
        }
        return new Summary(created, updated, missing, groups(plan).size(), importable(plan, groups(plan)).size(), notes, true);
    }

    /** The inventory groups the import makes: not those of worlds that are skipped for lack of a folder. */
    java.util.Set<String> groups(MultiverseImport.Plan plan) {
        java.util.Set<String> groups = new java.util.TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        for (MultiverseImport.WorldPlan w : plan.worlds())
            if (!state(w).equals("missing")) groups.add(plan.groupOf().getOrDefault(w.name().toLowerCase(Locale.ROOT), MultiverseImport.group(w.name())));
        for (var entry : plan.groupOf().entrySet()) if (plan.world(entry.getKey()) == null) groups.add(entry.getValue());
        return groups;
    }

    /**
     * The profile files that are imported: only into groups the import really makes, and never those of a world that
     * is skipped for lack of a folder (a worlds/<world>/ profile of such a world would make a group nobody can enter).
     */
    List<MultiverseImport.ProfileFile> importable(MultiverseImport.Plan plan, java.util.Set<String> groups) {
        return filterProfiles(plan, groups, w -> state(w).equals("missing"),
                name -> plugin.registry().contains(name) || WorldManager.loaded(name) != null);
    }

    static List<MultiverseImport.ProfileFile> filterProfiles(MultiverseImport.Plan plan, java.util.Set<String> groups,
            java.util.function.Predicate<MultiverseImport.WorldPlan> skipped, java.util.function.Predicate<String> knownHere) {
        List<MultiverseImport.ProfileFile> out = new ArrayList<>();
        for (MultiverseImport.ProfileFile f : plan.profiles()) {
            if (f.world() != null) {
                MultiverseImport.WorldPlan w = plan.world(f.world());
                if (w != null ? skipped.test(w) : !knownHere.test(f.world())) continue;
            }
            if (!groups.contains(f.group())) continue;
            out.add(f);
        }
        return out;
    }

    /** "update" (known to Worlds or loaded), "new" (folder found) or "missing" (no folder: skipped). */
    String state(MultiverseImport.WorldPlan w) {
        if (plugin.registry().contains(w.name()) || WorldManager.loaded(w.name()) != null) return "update";
        return candidate(w.name()) != null ? "new" : "missing";
    }

    private WorldPaths.Candidate candidate(String name) {
        for (WorldPaths.Candidate c : plugin.manager().paths().candidates(plugin.usedNames())) if (c.name().equalsIgnoreCase(name)) return c;
        return null;
    }

    void check(CommandSender sender) {
        if (!MultiverseImport.present(pluginsFolder())) { plugin.lang().send(sender, "mv-none"); return; }
        MultiverseImport.Plan plan = plan();
        plugin.lang().send(sender, "mv-header", "sources", String.join(", ", plan.sources()));
        for (MultiverseImport.WorldPlan w : plan.worlds()) {
            String state = state(w);
            // a world that is already here keeps its type, seed and generator: those are not listed as "gets"
            java.util.Collection<String> fields = state.equals("update") ? w.fields().stream().filter(f -> !f.equals("seed") && !f.equals("generator")).toList() : w.fields();
            plugin.lang().send(sender, "mv-world-" + state, "world", w.name(), "fields", String.join(", ", fields));
        }
        java.util.Set<String> groups = groups(plan);
        if (!groups.isEmpty()) plugin.lang().send(sender, "mv-groups", "groups", String.join(", ", groups));
        List<MultiverseImport.ProfileFile> profiles = importable(plan, groups);
        if (!profiles.isEmpty()) plugin.lang().send(sender, "mv-profiles", "count", profiles.size());
        if (profiles.size() < plan.profiles().size()) plugin.lang().send(sender, "mv-profiles-skipped", "count", plan.profiles().size() - profiles.size());
        for (MultiverseImport.Note note : notes(plan)) plugin.lang().send(sender, note.key(), note.placeholders());
        plugin.lang().send(sender, "mv-apply-hint");
    }

    static List<MultiverseImport.Note> notes(MultiverseImport.Plan plan) {
        List<MultiverseImport.Note> all = new ArrayList<>(plan.notes());
        for (MultiverseImport.WorldPlan w : plan.worlds()) all.addAll(w.notes());
        return all;
    }

    /** Applies the plan; messages go to {@code sender}. */
    void apply(CommandSender sender) {
        if (running) { plugin.lang().send(sender, "mv-running"); return; }
        if (!MultiverseImport.present(pluginsFolder())) { plugin.lang().send(sender, "mv-none"); return; }
        if (plugin.registry().error() != null) { plugin.lang().send(sender, "registry-broken", "error", plugin.registry().error()); return; }
        MultiverseImport.Plan plan = plan();
        // decided before anything changes: after the apply every imported world counts as known
        List<MultiverseImport.ProfileFile> profiles = importable(plan, groups(plan));
        Path registryFile = plugin.owner().getDataFolder().toPath().resolve("worlds.yml");
        String stamp = new SimpleDateFormat("yyyy-MM-dd_HHmmss", Locale.ROOT).format(new Date());
        try {
            if (Files.isRegularFile(registryFile))
                Files.copy(registryFile, registryFile.resolveSibling("worlds.yml.before-multiverse-" + stamp), StandardCopyOption.COPY_ATTRIBUTES);
        } catch (IOException failure) {
            plugin.owner().getLogger().log(Level.WARNING, "Could not copy worlds.yml before the Multiverse import", failure);
            plugin.lang().send(sender, "mv-failed", "error", failure.getMessage());
            return;
        }
        running = true;
        int updated = 0, missing = 0;
        Deque<Runnable> loads = new ArrayDeque<>();
        List<String> added = new ArrayList<>();
        for (MultiverseImport.WorldPlan p : plan.worlds()) {
            WorldSettings known = plugin.registry().get(p.name());
            World loaded = WorldManager.loaded(p.name());
            if (known == null && loaded != null) {
                // loaded by the server but not in worlds.yml (adopt-loaded-worlds off): take it with its real dimension
                known = new WorldSettings(loaded.getName());
                known.kind = WorldKind.of(loaded.getEnvironment());
                known.seed = loaded.getSeed();
                plugin.registry().put(known);
            }
            if (known != null) {
                copyRules(p, known);
                updated++;
                continue;
            }
            WorldPaths.Candidate folder = candidate(p.name());
            if (folder == null) { missing++; continue; }
            WorldSettings w = p.settings();
            if (!p.fields().contains("group") && w.group.equals("default")) w.group = plugin.defaultGroup();
            added.add(w.name);
            if (w.autoload) loads.add(() -> plugin.manager().importWorld(folder, w, outcome -> {
                if (outcome.world() == null && !"save-retry".equals(outcome.error()))
                    plugin.lang().send(sender, "create-failed", "world", w.name, "error", plugin.loadDetail(sender, outcome.error()));
            }));
            else plugin.registry().put(w);
        }
        // worlds that only the inventory plugin knew (server worlds for example)
        for (var entry : plan.groupOf().entrySet()) {
            WorldSettings w = plugin.registry().get(entry.getKey());
            if (w != null && plan.world(entry.getKey()) == null) w.group = entry.getValue();
        }
        dropUnknownReferences();
        boolean saved = plugin.saveRegistry();
        for (WorldSettings w : plugin.registry().all()) {
            World world = WorldManager.loaded(w.name);
            if (world != null) plugin.manager().apply(world, w);
        }
        plugin.links().sync();
        int newWorlds = added.size();
        int finalUpdated = updated, finalMissing = missing;
        plugin.audit(sender, "", "/worlds import multiverse apply (" + newWorlds + " new, " + updated + " updated)");
        loadNext(loads, () -> {
            plugin.links().sync();
            plugin.rules().recheckAll();
            plugin.lang().send(sender, saved ? "mv-done" : "save-retry", "new", newWorlds, "updated", finalUpdated, "missing", finalMissing,
                    "backup", "worlds.yml.before-multiverse-" + stamp);
            importProfiles(sender, profiles);
        });
    }

    /** One world per tick, so a long list does not stop the server at once. */
    private void loadNext(Deque<Runnable> loads, Runnable done) {
        Runnable next = loads.poll();
        if (next == null) { done.run(); return; }
        next.run();
        plugin.tasks().later(1L, () -> loadNext(loads, done));
    }

    /** The rules of a world Worlds already knows: never its type, seed or generator. */
    static void copyRules(MultiverseImport.WorldPlan p, WorldSettings to) {
        WorldSettings from = p.settings();
        for (String field : p.fields()) {
            switch (field) {
                case "display-name" -> to.displayName = from.displayName;
                case "hidden" -> to.hidden = from.hidden;
                case "pvp" -> to.pvp = from.pvp;
                case "hunger" -> to.hunger = from.hunger;
                case "keep-spawn-loaded" -> to.keepSpawnLoaded = from.keepSpawnLoaded;
                case "autoload" -> { if (!to.serverWorld) to.autoload = from.autoload; }
                case "animals" -> to.animals = from.animals;
                case "monsters" -> to.monsters = from.monsters;
                case "difficulty" -> to.difficulty = from.difficulty;
                case "game-mode" -> to.gameMode = from.gameMode;
                case "respawn-world" -> to.respawnWorld = from.respawnWorld;
                case "player-limit" -> to.playerLimit = from.playerLimit;
                case "weather-lock" -> to.weatherLock = from.weatherLock;
                case "price" -> to.price = from.price;
                case "price-mode" -> to.priceMode = from.priceMode;
                case "spawn" -> to.spawn = from.spawn;
                case "permission" -> to.permission = from.permission;
                case "nether" -> { to.nether = from.nether; to.netherDisabled = false; }
                case "end" -> { to.end = from.end; to.endDisabled = false; }
                case "group" -> to.group = from.group;
                default -> { }   // seed and generator stay as the world has them
            }
        }
    }

    /** Links and respawn worlds that point at worlds Worlds does not know are dropped (Multiverse lists can be stale). */
    private void dropUnknownReferences() {
        for (WorldSettings w : plugin.registry().all()) {
            if (!w.nether.isBlank() && !plugin.registry().contains(w.nether) && WorldManager.loaded(w.nether) == null) w.nether = "";
            if (!w.end.isBlank() && !plugin.registry().contains(w.end) && WorldManager.loaded(w.end) == null) w.end = "";
            if (!w.respawnWorld.isBlank() && !w.respawnWorld.equals("vanilla") && !plugin.registry().contains(w.respawnWorld) && WorldManager.loaded(w.respawnWorld) == null) w.respawnWorld = "";
        }
    }

    // ------------------------------------------------------------------ inventories

    /** One profile file: "" = the group's own profile, else the game mode profiles (1.26.0) */
    private record Read(MultiverseImport.ProfileFile file, Map<String, MultiverseProfiles.Profile> profiles) {
        MultiverseProfiles.Profile profile() { return profiles.get(""); }
    }

    /** Files are read off the server thread, items are made on it (a few players per tick), states are written off it again. */
    private void importProfiles(CommandSender sender, List<MultiverseImport.ProfileFile> files) {
        if (files.isEmpty()) { running = false; return; }
        Map<String, UUID> names = new HashMap<>();
        for (OfflinePlayer p : plugin.owner().getServer().getOfflinePlayers()) if (p.getName() != null) names.put(p.getName().toLowerCase(Locale.ROOT), p.getUniqueId());
        StateStore store = plugin.stateStore();
        plugin.tasks().async(() -> {
            List<Read> reads = new ArrayList<>();
            for (MultiverseImport.ProfileFile f : files) {
                try { reads.add(new Read(f, MultiverseProfiles.parseAll(Files.readString(f.file(), StandardCharsets.UTF_8)))); }
                catch (IOException | RuntimeException broken) { reads.add(new Read(f, Map.of("", new MultiverseProfiles.Profile(Map.of(), Map.of(), Map.of(), List.of(), String.valueOf(broken.getMessage()))))); }
            }
            plugin.tasks().now(() -> convert(sender, store, names, new ArrayDeque<>(reads), new ArrayList<>(), new int[4]));
        });
    }

    /** A converted state for a known player ({@code player}), or for one the server has not seen yet ({@code name}). */
    private record Ready(UUID player, String name, PlayerState state) {}

    /** The Worlds profile of a Multiverse profile: the group itself, or {@code group@creative} and so on (1.26.0). */
    static String profileGroup(String group, String mode) { return mode.isEmpty() ? group : group + "@" + mode; }

    /** counts: 0 imported, 1 kept (state already there), 2 player not seen here yet (kept for the first join), 3 unreadable */
    private void convert(CommandSender sender, StateStore store, Map<String, UUID> names, Deque<Read> left, List<Ready> ready, int[] counts) {
        for (int i = 0; i < 20 && !left.isEmpty(); i++) {
            Read read = left.poll();
            UUID id = owner(read.file().owner(), names);
            if (read.profile().problem() != null) { counts[3]++; log(read, read.profile().problem()); continue; }
            // 1.26.0: a player the server does not know yet (Multiverse names files by player name) gets them at the first join
            String unknown = id == null ? read.file().owner() : null;
            if (unknown != null && !validName(unknown)) { counts[3]++; log(read, "the file name is no player name or id"); continue; }
            try {
                var codec = plugin.core().compat().items();
                boolean any = false;
                for (var entry : read.profiles().entrySet()) {
                    String group = profileGroup(read.file().group(), entry.getKey());
                    if (id != null && store.groups(id).contains(group)) continue;
                    PlayerState state = MultiverseProfiles.toState(entry.getValue(), group, System.currentTimeMillis(),
                            slots -> BukkitLivePlayer.encode(codec, items(slots, 41)), slots -> BukkitLivePlayer.encode(codec, items(slots, 27)));
                    ready.add(new Ready(id, unknown, state));
                    any = true;
                }
                if (!any) counts[1]++;
            } catch (RuntimeException | LinkageError broken) { counts[3]++; log(read, String.valueOf(broken)); }
        }
        if (!left.isEmpty()) { plugin.tasks().later(1L, () -> convert(sender, store, names, left, ready, counts)); return; }
        // while the files are written, a player joining or changing worlds waits (their swap answers BUSY and retries)
        java.util.Set<UUID> held = new java.util.HashSet<>();
        for (Ready r : ready) if (r.player() != null && !held.contains(r.player()) && plugin.switcher().lock(r.player())) held.add(r.player());
        PendingStates pending = plugin.pending();
        plugin.tasks().async(() -> {
            for (Ready r : ready) {
                if (r.player() == null) {
                    try { if (pending.keep(r.name(), r.state())) counts[2]++; else counts[1]++; }
                    catch (IOException | RuntimeException failure) {
                        counts[3]++;
                        plugin.owner().getLogger().log(Level.WARNING, "Could not keep the imported inventory of " + r.name() + " in group " + r.state().group() + " for the first join", failure);
                    }
                    continue;
                }
                if (!held.contains(r.player())) { counts[1]++; continue; }
                try {
                    if (store.groups(r.player()).contains(r.state().group())) { counts[1]++; continue; }
                    store.save(r.player(), r.state());
                    counts[0]++;
                } catch (IOException | RuntimeException failure) {
                    counts[3]++;
                    plugin.owner().getLogger().log(Level.WARNING, "Could not write the imported inventory of " + r.player() + " in group " + r.state().group(), failure);
                }
            }
            plugin.tasks().now(() -> {
                for (UUID id : held) plugin.switcher().unlock(id);
                running = false;
                plugin.lang().send(sender, "mv-profiles-done", "imported", counts[0], "kept", counts[1], "unknown", counts[2], "failed", counts[3]);
                plugin.owner().getLogger().info("Multiverse inventories: " + counts[0] + " imported, " + counts[1] + " kept, " + counts[2] + " kept for players not seen here yet (given at their first join), " + counts[3] + " unreadable");
            });
        });
    }

    private void log(Read read, String problem) {
        plugin.owner().getLogger().warning("Multiverse inventory " + read.file().file().getFileName() + " (group " + read.file().group() + ") not imported: " + problem);
    }

    /** A Minecraft player name (what Multiverse-Inventories names its files by). */
    static boolean validName(String name) { return name != null && name.matches("[A-Za-z0-9_]{1,16}"); }

    static UUID owner(String stem, Map<String, UUID> names) {
        try { return UUID.fromString(stem); } catch (IllegalArgumentException notUuid) { return names.get(stem.toLowerCase(Locale.ROOT)); }
    }

    /** Item entries to items; any entry that is not an item stops the whole profile (never half an inventory). */
    static ItemStack[] items(Map<Integer, Object> slots, int size) {
        ItemStack[] out = new ItemStack[size];
        for (var entry : slots.entrySet()) {
            if (entry.getKey() < 0 || entry.getKey() >= size || entry.getValue() == null) continue;
            out[entry.getKey()] = item(entry.getValue());
        }
        return out;
    }

    static ItemStack item(Object raw) {
        if (raw instanceof String text) {
            if (text.isBlank()) return null;
            byte[] bytes = java.util.Base64.getDecoder().decode(text.strip());
            try {
                // Paper's own item bytes; not on Spigot
                return (ItemStack) ItemStack.class.getMethod("deserializeBytes", byte[].class).invoke(null, (Object) bytes);
            } catch (ReflectiveOperationException unsupported) { throw new IllegalArgumentException("items as bytes need Paper"); }
        }
        Object revived = revive(raw);
        if (revived instanceof ItemStack stack) return stack;
        if (raw instanceof Map<?, ?> map && map.isEmpty()) return null;
        throw new IllegalArgumentException("not an item: " + raw);
    }

    /** Bukkit's serialized maps (with {@code ==}) back to objects, inner ones first, as the YAML reader does it. */
    @SuppressWarnings("unchecked")
    static Object revive(Object raw) {
        if (raw instanceof List<?> list) {
            List<Object> out = new ArrayList<>();
            for (Object o : list) out.add(revive(o));
            return out;
        }
        if (!(raw instanceof Map<?, ?> map)) return raw;
        Map<String, Object> out = new java.util.LinkedHashMap<>();
        for (var e : map.entrySet()) out.put(String.valueOf(e.getKey()), revive(e.getValue()));
        if (out.containsKey(ConfigurationSerialization.SERIALIZED_TYPE_KEY)) {
            ConfigurationSerializable object = ConfigurationSerialization.deserializeObject(out);
            if (object == null) throw new IllegalArgumentException("unknown type " + out.get(ConfigurationSerialization.SERIALIZED_TYPE_KEY));
            return object;
        }
        if (out.containsKey("type") && (out.containsKey("v") || out.containsKey("amount") || out.containsKey("DataVersion")))
            return ItemStack.deserialize(out);   // an item map written without its type tag
        return out;
    }
}
