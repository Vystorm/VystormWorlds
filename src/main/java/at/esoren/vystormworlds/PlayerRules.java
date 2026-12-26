package at.esoren.vystormworlds;

import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.entity.Ambient;
import org.bukkit.entity.Animals;
import org.bukkit.entity.Enemy;
import org.bukkit.entity.Player;
import org.bukkit.entity.WaterMob;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.event.entity.FoodLevelChangeEvent;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerGameModeChangeEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.persistence.PersistentDataType;

/**
 * Rules on the way into a world (permission, player limit, price), on arrival (inventory group, game mode, flight)
 * and inside it (hunger, mob spawning, respawn). Vystorm Core plugin worlds and running Core visits are left alone:
 * Core saves and restores the player there itself.
 */
final class PlayerRules implements Listener {
    private final FullMode plugin;
    private final Set<String> missingEconomy = new java.util.HashSet<>();
    private final NamespacedKey stampKey, flyKey, unlockedKey, previousModeKey, lastWorldKey;
    private final Map<UUID, Long> lastTitle = new HashMap<>();
    private final Map<UUID, Location> origins = new HashMap<>();

    PlayerRules(FullMode plugin) {
        this.plugin = plugin;
        previousModeKey = new NamespacedKey(plugin.owner(), "previous_game_mode");
        stampKey = new NamespacedKey(plugin.owner(), "group");
        flyKey = new NamespacedKey(plugin.owner(), "fly_granted");
        unlockedKey = new NamespacedKey(plugin.owner(), "unlocked");
        lastWorldKey = new NamespacedKey(plugin.owner(), "last_world");
    }

    // ------------------------------------------------------------------ Core worlds

    boolean coreWorld(World world) {
        try { return plugin.core().worldGenerator().worlds().managed(world); } catch (RuntimeException none) { return false; }
    }

    boolean inVisit(Player player) {
        try { return plugin.core().worldGenerator().worlds().visits().inVisit(player.getUniqueId()); } catch (RuntimeException none) { return false; }
    }

    String groupOf(World world) {
        WorldSettings settings = plugin.settings(world);
        return settings == null ? plugin.defaultGroup() : settings.group;
    }

    String stamp(Player player) { return player.getPersistentDataContainer().get(stampKey, PersistentDataType.STRING); }

    /**
     * The state a player holds in a group (1.26.0): with {@code groups.game-mode-profiles} creative, adventure and
     * spectator keep their own state inside the group ({@code group@creative}); survival uses the group itself.
     */
    static String profile(String group, GameMode mode, boolean profiles) {
        if (!profiles || mode == null || mode == GameMode.SURVIVAL) return group;
        return group + "@" + mode.name().toLowerCase(Locale.ROOT);
    }

    /** The plain group of a profile name. */
    static String baseGroup(String profile) {
        if (profile == null) return null;
        int at = profile.indexOf('@');
        return at < 0 ? profile : profile.substring(0, at);
    }

    boolean gameModeProfiles() { return gameModeProfiles(plugin.owner().getConfig()); }

    /**
     * On for new servers (the line in the shipped config.yml); a config.yml from before 1.26.0 without the line keeps one
     * state per group, so an update never moves inventories by itself. The jar default is not asked on purpose.
     */
    static boolean gameModeProfiles(org.bukkit.configuration.ConfigurationSection config) {
        return config.getBoolean("groups.game-mode-profiles", false);
    }

    /**
     * Puts an earlier state back (1.26.0, admins): the player must be online. In the group they are in now the live
     * state is saved first (so it becomes a snapshot itself) and the old one applied; for another group the old state
     * becomes that group's file. Returns null or an error id.
     */
    String restore(Player player, StateStore.Snapshot snapshot) {
        StateStore store = plugin.switcher().store();
        PlayerState state = store.read(snapshot);
        if (state == null) return "snapshot-broken";
        if (!plugin.switcher().lock(player.getUniqueId())) return "group-busy";
        try {
            BukkitLivePlayer live = new BukkitLivePlayer(player, stampKey, plugin.core().compat());
            Set<PlayerState.Part> parts = parts();
            PlayerState restored = new PlayerState(state.group(), System.currentTimeMillis(), state.parts(), state.inventory(), state.heldSlot(), state.enderChest(),
                    state.level(), state.progress(), state.totalExperience(), state.health(), state.food(), state.saturation(), state.exhaustion(), state.effects(), state.maxHealth());
            if (snapshot.group().equals(live.stamp())) {
                PlayerState now = live.capture(snapshot.group(), parts);
                store.save(player.getUniqueId(), new PlayerState(now.group(), System.currentTimeMillis(), now.parts(), now.inventory(), now.heldSlot(), now.enderChest(),
                        now.level(), now.progress(), now.totalExperience(), now.health(), now.food(), now.saturation(), now.exhaustion(), now.effects(), now.maxHealth()));
                store.save(player.getUniqueId(), restored);
                live.apply(restored, parts);
                live.persist();
            } else {
                store.save(player.getUniqueId(), restored);
            }
            return null;
        } catch (java.io.IOException | RuntimeException failure) {
            plugin.owner().getLogger().log(java.util.logging.Level.WARNING, "Restoring " + snapshot.id() + " for " + player.getName() + " failed", failure);
            return "snapshot-failed";
        } finally {
            plugin.switcher().unlock(player.getUniqueId());
        }
    }

    /**
     * 1.26.0: at the join, before the group check, states that waited for this player are put in place: Multiverse
     * profiles kept for a player the server did not know at the import, then a snapshot an admin put back while the
     * player was offline.
     */
    void pendingStates(Player player) {
        PendingStates pending = plugin.pending();
        if (pending == null) return;
        StateStore store = plugin.switcher().store();
        if (plugin.switcher().lock(player.getUniqueId())) {
            try {
                PendingStates.Claimed claimed = pending.claim(player.getName(), player.getUniqueId(), store);
                if (claimed.any()) plugin.owner().getLogger().info("Multiverse inventories kept for " + player.getName() + ": " + claimed.taken().size() + " imported " + claimed.taken()
                        + (claimed.kept().isEmpty() ? "" : ", " + claimed.kept() + " not taken (the player has them already)")
                        + (claimed.broken().isEmpty() ? "" : ", " + claimed.broken() + " unreadable (left in plugins/VystormWorlds/pending-profiles)"));
            } finally { plugin.switcher().unlock(player.getUniqueId()); }
        }
        String id = pending.restoreWaiting(player.getUniqueId());
        if (id == null) return;
        StateStore.Snapshot snapshot = WorldsCommand.pickSnapshot(store.snapshots(player.getUniqueId()), id);
        if (snapshot == null) {
            plugin.owner().getLogger().warning("The snapshot " + id + " put back for " + player.getName() + " is gone; nothing was changed.");
            pending.restoreDone(player.getUniqueId());
            return;
        }
        String problem = restore(player, snapshot);
        if ("group-busy".equals(problem)) return; // tried again at the next join
        pending.restoreDone(player.getUniqueId());
        plugin.owner().getLogger().info("Snapshot " + id + " put back for " + player.getName() + " at the join" + (problem == null ? "" : " FAILED: " + problem));
        if (problem == null) plugin.lang().send(player, "snapshot-restored-join", "group", baseGroup(snapshot.group()), "time", WorldsCommand.snapshotTime(snapshot.savedAt()));
    }

    // ------------------------------------------------------------------ unlocks

    boolean unlocked(Player player, String world) {
        String list = player.getPersistentDataContainer().get(unlockedKey, PersistentDataType.STRING);
        if (list == null) return false;
        for (String entry : list.split(",")) if (entry.equalsIgnoreCase(world)) return true;
        return false;
    }

    void unlock(Player player, String world) {
        if (unlocked(player, world)) return;
        String list = player.getPersistentDataContainer().get(unlockedKey, PersistentDataType.STRING);
        player.getPersistentDataContainer().set(unlockedKey, PersistentDataType.STRING, list == null || list.isEmpty() ? world.toLowerCase(Locale.ROOT) : list + "," + world.toLowerCase(Locale.ROOT));
    }

    Access.Viewer viewer(Player player, WorldSettings world) {
        boolean economy = world.price > 0 && plugin.money().available();
        // entry-rules.enabled false (1.17.0): nobody is held back by permission, limit or price
        boolean bypass = player.hasPermission("vystormworlds.bypass") || !Features.on(plugin.owner().getConfig(), Features.ENTRY_RULES);
        return new Access.Viewer(bypass,
                player.hasPermission(Access.permission(world.name)) || player.hasPermission("vystormworlds.enter.*"),
                unlocked(player, world.name), economy, economy && plugin.money().has(player, world.price));
    }

    /** Access check for a player entering a world (players already inside are not counted twice). */
    Access.Result access(Player player, WorldSettings settings, World world) {
        if (world != null && world.equals(player.getWorld())) return Access.Result.OK;
        if (locked(player, settings)) return Access.Result.MAINTENANCE;
        int players = 0;
        if (world != null) for (Player other : world.getPlayers())
            if (!other.equals(player) && !other.hasPermission("vystormworlds.bypass")) players++;
        Access.Viewer viewer = viewer(player, settings);
        // 1.26.0: a world unloaded for being idle counts as there; it loads when the player travels
        boolean there = world != null || plugin.idle() != null && plugin.idle().sleeping(settings.name);
        Access.Result result = Access.check(settings, there, viewer, players);
        if (settings.price > 0 && !viewer.economy()) {
            if (missingEconomy.add(settings.name)) plugin.owner().getLogger().warning("Economy unavailable for priced world " + settings.name);
            if (result == Access.Result.OK && !viewer.bypass() && !("once".equals(settings.priceMode) && viewer.unlocked())
                    && !plugin.owner().getConfig().getBoolean("entry-rules.allow-without-economy", true)) return Access.Result.NO_ECONOMY;
        } else missingEconomy.remove(settings.name);
        return result;
    }

    void explain(Player player, WorldSettings settings, Access.Result result) {
        switch (result) {
            case NOT_LOADED -> plugin.lang().send(player, "not-loaded", "world", settings.name);
            case NO_PERMISSION -> plugin.lang().send(player, "no-entry", "world", settings.name);
            case FULL -> plugin.lang().send(player, "world-full", "world", settings.name, "limit", settings.playerLimit);
            case NO_ECONOMY -> plugin.lang().send(player, "economy-offline", "price", plugin.money().format(settings.price));
            case NO_MONEY -> plugin.lang().send(player, "too-poor", "world", settings.name, "price", plugin.money().format(settings.price));
            case MAINTENANCE -> plugin.lang().send(player, "world-maintenance", "world", Menus.title(settings));
            default -> { }
        }
    }

    /** The world is locked for maintenance and the player may not be there (1.25.0; part of the entry rules). */
    boolean locked(Player player, WorldSettings settings) {
        return settings != null && settings.maintenance && Features.on(plugin.owner().getConfig(), Features.ENTRY_RULES)
                && !player.hasPermission(Access.MAINTENANCE_NODE) && !settings.name.equalsIgnoreCase(org.bukkit.Bukkit.getWorlds().getFirst().getName()) && !coreWorld(WorldManager.loaded(settings.name) == null ? player.getWorld() : WorldManager.loaded(settings.name));
    }

    /** Moves everyone who may not stay out of a world that was just locked for maintenance. */
    void enforceMaintenance(WorldSettings settings) {
        World world = settings == null ? null : WorldManager.loaded(settings.name);
        if (world == null || !settings.maintenance) return;
        for (Player player : List.copyOf(world.getPlayers())) {
            if (!locked(player, settings)) continue;
            plugin.lang().send(player, "world-maintenance-moved", "world", Menus.title(settings));
            leaveSafely(player);
        }
    }

    /** To the safe main-world spawn (used when a player's world is closed, missing or locked). */
    void leaveSafely(Player player) {
        Location target = WorldManager.safeFallback();
        if (target.getWorld().equals(player.getWorld()) && target.distanceSquared(player.getLocation()) < 4) return;
        player.teleport(target, PlayerTeleportEvent.TeleportCause.PLUGIN);
    }

    // ------------------------------------------------------------------ teleports

    /**
     * Refusing the way into a world goes through Core's stages: PROTECT, so no other Vystorm plugin acts on a
     * teleport that is not allowed (no entry right, portal fee not yet confirmed, quoted price changed). It does not
     * see a cancelled teleport. {@link #entered} notes the fee and the origin of a teleport that really happens:
     * OBSERVE, it never cancels. The changed-world handler collects the fee after the inventory swap.
     */
    void handleSharedEvents(Vystorm.vystorm_core._coreMethods.eventRegulator.EventStages stages) {
        stages.handle(plugin.owner(), PlayerTeleportEvent.class, Vystorm.vystorm_core._coreMethods.eventRegulator.EventStage.PROTECT, this::checkEntry);
        stages.handle(plugin.owner(), PlayerTeleportEvent.class, Vystorm.vystorm_core._coreMethods.eventRegulator.EventStage.OBSERVE, this::entered);
    }

    /** Stage PROTECT, registered in {@link #handleSharedEvents}. */
    public void checkEntry(PlayerTeleportEvent event) {
        Location to = event.getTo();
        if (to == null || to.getWorld() == null || to.getWorld().equals(event.getFrom().getWorld())) return;
        WorldSettings settings = plugin.settings(to.getWorld());
        if (settings == null || coreWorld(to.getWorld()) || to.getWorld().equals(returning.get(event.getPlayer().getUniqueId()))) return;
        Access.Result result = access(event.getPlayer(), settings, to.getWorld());
        if (result == Access.Result.OK || result == Access.Result.PAY) { checkFee(event, settings); return; }
        event.setCancelled(true);
        explain(event.getPlayer(), settings, result);
    }

    /** Part of PROTECT: a paid entry waits for the portal fee confirmation, and a quoted price must still be the same. */
    private void checkFee(PlayerTeleportEvent event, WorldSettings settings) {
        Player player = event.getPlayer();
        World to = event.getTo().getWorld();
        if (!Access.charges(settings, viewer(player, settings))) return;
        if (!portalApproved(event, settings)) { event.setCancelled(true); return; }
        Quote quote = activeQuote;
        if (quote != null && quote.player().equals(player) && (!quote.world().equals(to) || quote.price() != settings.price)) {
            event.setCancelled(true);
            if (quote.world().equals(to)) plugin.tasks().now(quote.retry());
        }
    }

    private record Quote(Player player, World world, double price, Runnable retry) {}
    private record PortalConsent(World from, World to, double price, long expires, boolean approved) {
        boolean matches(World origin, World destination, double fee) {
            return from.equals(origin) && to.equals(destination) && price == fee && System.currentTimeMillis() < expires;
        }
    }

    private final Map<UUID, PortalConsent> portalConsent = new HashMap<>();

    private boolean portalApproved(PlayerTeleportEvent event, WorldSettings destination) {
        if (event.getCause() != PlayerTeleportEvent.TeleportCause.NETHER_PORTAL && event.getCause() != PlayerTeleportEvent.TeleportCause.END_PORTAL) return true;
        Player player = event.getPlayer();
        UUID id = player.getUniqueId();
        World from = event.getFrom().getWorld(), to = event.getTo().getWorld();
        PortalConsent existing = portalConsent.get(id);
        if (existing != null && existing.matches(from, to, destination.price)) return existing.approved();
        PortalConsent pending = new PortalConsent(from, to, destination.price, System.currentTimeMillis() + 60_000, false);
        portalConsent.put(id, pending);
        plugin.sched().entityLater(player, 1L, () -> {
            if (!player.isOnline() || !from.equals(player.getWorld()) || portalConsent.get(id) != pending) return;
            plugin.dialogs().confirm(plugin.owner(), player, plugin.lang().plain(player, "pay-title"),
                    plugin.lang().plain(player, "pay-question", "world", Menus.plain(destination), "price", plugin.money().format(pending.price())),
                    () -> {
                        if (portalConsent.replace(id, pending, new PortalConsent(from, to, pending.price(), System.currentTimeMillis() + 60_000, true)))
                            plugin.lang().send(player, "portal-approved", "world", destination.name);
                    }, () -> portalConsent.remove(id, pending), Player::isOnline);
        });
        return false;
    }

    private Quote activeQuote;
    private record Charge(PlayerTeleportEvent event, World from, World to, double amount, boolean once) {}
    private final Map<UUID, Charge> charges = new HashMap<>();
    private final Map<UUID, World> returning = new HashMap<>();

    // The safe destination chunk is loaded. Scope the quote to this synchronous Bukkit event dispatch.
    boolean quotedTeleport(Player player, Location spot, double price, Runnable retry) {
        Quote previous = activeQuote;
        activeQuote = new Quote(player, spot.getWorld(), price, retry);
        try {
            return player.teleport(spot, PlayerTeleportEvent.TeleportCause.PLUGIN);
        } finally {
            activeQuote = previous;
        }
    }

    /** Stage OBSERVE, registered in {@link #handleSharedEvents}: notes the fee to collect on arrival and where the player came from. */
    public void entered(PlayerTeleportEvent event) {
        Location to = event.getTo();
        Player player = event.getPlayer();
        if (to == null || to.getWorld() == null || to.getWorld().equals(event.getFrom().getWorld())) return;
        WorldSettings settings = plugin.settings(to.getWorld());
        charges.remove(player.getUniqueId());
        if (!to.getWorld().equals(returning.get(player.getUniqueId())) && settings != null && !coreWorld(to.getWorld()) && Access.charges(settings, viewer(player, settings))) {
            charges.put(player.getUniqueId(), new Charge(event, event.getFrom().getWorld(), to.getWorld(), settings.price, "once".equals(settings.priceMode)));
        }
        if (!coreWorld(event.getFrom().getWorld()) && !inVisit(player)) plugin.teleports().remember(player, event.getFrom());
        origins.put(player.getUniqueId(), event.getFrom().clone());
    }

    // ------------------------------------------------------------------ arrival

    @EventHandler(priority = EventPriority.MONITOR)
    public void changedWorld(PlayerChangedWorldEvent event) {
        Player player = event.getPlayer();
        rememberWorld(player);
        portalConsent.remove(player.getUniqueId());
        Charge charge = charges.remove(player.getUniqueId());
        if (!arrive(player)) return;
        if (charge != null && !charge.event().isCancelled() && charge.from().equals(event.getFrom()) && charge.to().equals(player.getWorld())) {
            WorldSettings settings = plugin.settings(charge.to());
            if (!plugin.money().withdraw(player, charge.amount())) {
                plugin.lang().send(player, "too-poor", "world", settings.name, "price", plugin.money().format(charge.amount()));
                returnToOrigin(player, origins.remove(player.getUniqueId()));
                return;
            }
            if (charge.once()) unlock(player, settings.name);
            plugin.lang().send(player, "paid", "world", Menus.title(settings), "price", plugin.money().format(charge.amount()));
        }
        announce(event.getPlayer());
        plugin.explored(event.getPlayer());
        if (plugin.resets() != null) plugin.resets().onEntry(event.getPlayer());
        if (plugin.borders() != null) plugin.borders().onEntry(event.getPlayer());
    }

    /** Title with the world's display name and its description when a player arrives in another world (arrival-title). */
    void announce(Player player) {
        if (!plugin.owner().getConfig().getBoolean("arrival-title", true) || coreWorld(player.getWorld()) || inVisit(player)) return;
        WorldSettings settings = plugin.settings(player.getWorld());
        if (settings == null) return;
        var data = player.getPersistentDataContainer();
        if (data != null && data.has(new NamespacedKey(plugin.owner(), "hide_arrival_title"), PersistentDataType.BYTE)) return;
        long now = System.currentTimeMillis();
        Long previous = lastTitle.get(player.getUniqueId());
        if (previous != null && now - previous < 3700) return;
        lastTitle.put(player.getUniqueId(), now);
        plugin.core().compat().platform().showTitle(player, net.kyori.adventure.title.Title.title(plugin.lang().component(player, "arrival-title", "world", Menus.title(settings)), subtitle(settings),
                net.kyori.adventure.title.Title.Times.times(java.time.Duration.ofMillis(400), java.time.Duration.ofMillis(2500), java.time.Duration.ofMillis(800))));
    }

    /** The description as subtitle (MiniMessage like in the selector), empty when there is none. */
    static net.kyori.adventure.text.Component subtitle(WorldSettings w) {
        if (w.description == null || w.description.isBlank()) return net.kyori.adventure.text.Component.empty();
        try { return net.kyori.adventure.text.minimessage.MiniMessage.miniMessage().deserialize("<gray>" + w.description); }
        catch (RuntimeException bad) { return net.kyori.adventure.text.Component.text(w.description); }
    }

    /**
     * 1.25.0: a player whose saved world is gone (deleted, renamed, not loaded) is put by the server into the main world at
     * the old coordinates, often inside rock or over the void. The name of the world is kept in the player's data on
     * every world change and quit; when it no longer exists at the next join, the player goes to the safe main spawn.
     */
    private boolean cameFromMissingWorld(Player player) {
        var data = player.getPersistentDataContainer();
        String last = data.get(lastWorldKey, PersistentDataType.STRING);
        if (last == null || last.equalsIgnoreCase(player.getWorld().getName()) || plugin.owner().getServer().getWorld(last) != null || inVisit(player)) return false;
        if (!Features.on(plugin.owner().getConfig(), Features.SAFE_SPOT)) return false;
        plugin.owner().getLogger().info(player.getName() + " was saved in the world " + last + ", which is not there any more; moved to the main spawn.");
        plugin.lang().send(player, "world-gone", "world", last);
        leaveSafely(player);
        return true;
    }

    /** Vystorm Core plugin worlds and visits are left out: Core brings players back from those itself. */
    private void rememberWorld(Player player) {
        if (coreWorld(player.getWorld()) || inVisit(player)) player.getPersistentDataContainer().remove(lastWorldKey);
        else player.getPersistentDataContainer().set(lastWorldKey, PersistentDataType.STRING, player.getWorld().getName());
    }

    @EventHandler(priority = EventPriority.LOW)
    public void join(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        pendingStates(player);
        cameFromMissingWorld(player);
        rememberWorld(player);
        WorldSettings settings = plugin.settings(player.getWorld());
        if (settings != null && settings.permission && Features.on(plugin.owner().getConfig(), Features.ENTRY_RULES) && !coreWorld(player.getWorld()) && !player.hasPermission("vystormworlds.bypass")
                && !player.hasPermission(Access.permission(settings.name)) && !player.hasPermission("vystormworlds.enter.*")) {
            plugin.lang().send(player, "no-entry", "world", settings.name);
            leaveSafely(player);
        } else if (locked(player, settings)) {
            plugin.lang().send(player, "world-maintenance-moved", "world", Menus.title(settings));
            leaveSafely(player);
        }
        arrive(player);
        plugin.explored(player);
        if (plugin.resets() != null) plugin.resets().onEntry(player);
        if (plugin.borders() != null) plugin.borders().onEntry(player);
    }

    /** After a respawn (possibly into another world or group). */
    @EventHandler(priority = EventPriority.MONITOR)
    public void respawned(org.bukkit.event.player.PlayerRespawnEvent event) {
        // Bukkit's event runs before the player changes world; reconcile only after the respawn completes.
        plugin.sched().entity(event.getPlayer(), () -> {
            if (event.getPlayer().isOnline()) arrive(event.getPlayer());
        });
    }

    @EventHandler
    public void quit(PlayerQuitEvent event) { rememberWorld(event.getPlayer()); origins.remove(event.getPlayer().getUniqueId()); lastTitle.remove(event.getPlayer().getUniqueId()); charges.remove(event.getPlayer().getUniqueId()); portalConsent.remove(event.getPlayer().getUniqueId()); }

    /** Group swap and arrival rules for the world the player is in now. */
    boolean arrive(Player player) {
        World world = player.getWorld();
        if (coreWorld(world) || inVisit(player)) return true;
        if (!reconcile(player)) return false;
        WorldSettings settings = plugin.settings(world);
        applyGameMode(player, settings);
        applyFlight(player, settings);
        return true;
    }

    static final String GROUP_BYPASS = "vystormworlds.groups.bypass";

    Set<PlayerState.Part> parts() {
        Set<PlayerState.Part> parts = EnumSet.noneOf(PlayerState.Part.class);
        for (String raw : plugin.owner().getConfig().getStringList("groups.separate")) {
            PlayerState.Part part = PlayerState.Part.parse(raw);
            if (part != null) parts.add(part);
        }
        return parts;
    }

    /** Swaps the player's group state if it does not belong to the group of their world. */
    boolean reconcile(Player player) { return reconcile(player, player.getGameMode()); }

    /**
     * As {@link #reconcile(Player)}, for the game mode the player has or is about to have: the game mode change event
     * (1.26.1) swaps for the new mode while the inventory still belongs to the old one.
     */
    boolean reconcile(Player player, GameMode mode) {
        if (!plugin.owner().getConfig().getBoolean("groups.enabled", true) || player.isDead() || !player.isOnline()) return true;
        // worlds.yml unreadable: every world would look like the default group, so leave inventories alone until it is fixed
        if (plugin.registry().error() != null && plugin.registry().all().isEmpty()) return true;
        World world = player.getWorld();
        if (coreWorld(world) || inVisit(player)) return true;
        // 1.25.0: builders and admins with this node keep one inventory in every group (not given to ops by default)
        if (player.hasPermission(GROUP_BYPASS)) return true;
        Set<PlayerState.Part> parts = parts();
        // 1.26.0: an add-on (Virtual Worlds) may decide the group of the place the player stands in
        String target = profile(VystormWorldsApi.resolvedGroup(player, player.getLocation()).orElseGet(() -> groupOf(world)), mode, gameModeProfiles());
        GroupSwitcher.Result result = plugin.switcher().switchTo(new BukkitLivePlayer(player, stampKey, plugin.core().compat()), target, parts, System.currentTimeMillis());
        if (result.brokenSetAside()) {
            plugin.owner().getLogger().severe("Group file " + target + " of " + player.getName() + " was unreadable and set aside as .broken-*; the player starts fresh in this group. Check plugins/VystormWorlds/groups/" + player.getUniqueId());
            plugin.lang().send(player, "group-file-broken", "group", target);
        }
        switch (result.outcome()) {
            case SWITCHED, SWITCHED_FIRST_VISIT -> {
                // 1.26.0: other plugins hear about it (saved first, then loaded)
                try {
                    plugin.owner().getServer().getPluginManager().callEvent(new GroupSaveEvent(player, result.from()));
                    plugin.owner().getServer().getPluginManager().callEvent(new GroupLoadEvent(player, target, result.outcome() == GroupSwitcher.Outcome.SWITCHED_FIRST_VISIT));
                } catch (RuntimeException failure) { plugin.owner().getLogger().log(java.util.logging.Level.WARNING, "A group event listener failed", failure); }
                boolean sameGroup = baseGroup(result.from()).equals(baseGroup(target));
                if (!sameGroup && result.outcome() == GroupSwitcher.Outcome.SWITCHED_FIRST_VISIT && plugin.owner().getConfig().getBoolean("groups.notify", true))
                    plugin.lang().send(player, "group-first", "group", baseGroup(result.from()));
                if (!sameGroup && plugin.owner().getConfig().getBoolean("groups.notify", true))
                    plugin.core().compat().platform().sendActionBar(player, plugin.lang().component(player, "group-switched", "group", baseGroup(target)));
            }
            case BUSY -> {
                // a swap or an import holds the player's group files: the inventory still matches its stamp, so try again shortly
                plugin.sched().entityLater(player, 5L, () -> { if (player.isOnline()) arrive(player); });
                return true;
            }
            case FAILED_SAVE, FAILED_NEWER, FAILED_APPLY -> {
                plugin.owner().getLogger().severe("Could not switch " + player.getName() + " from group " + result.from() + " to " + target + ": " + result.detail()
                        + ". Inventory unchanged.");
                plugin.lang().send(player, "group-failed");
                Location origin = origins.remove(player.getUniqueId());
                if (origin != null && origin.getWorld() != null && groupOf(origin.getWorld()).equals(baseGroup(result.from()))) returnToOrigin(player, origin);
                return false;
            }
            default -> { }
        }
        return true;
    }

    private void returnToOrigin(Player player, Location origin) {
        if (origin == null) return;
        World previous = returning.put(player.getUniqueId(), origin.getWorld());
        try {
            if (!player.teleport(origin)) plugin.owner().getLogger().warning("Return teleport refused for " + player.getName());
        } finally {
            if (previous == null) returning.remove(player.getUniqueId());
            else returning.put(player.getUniqueId(), previous);
        }
    }

    /** world-rules.enabled (1.17.0): off = the plugin applies no game mode, flight, hunger, mob or world rule. */
    boolean worldRules() { return Features.on(plugin.owner().getConfig(), Features.WORLD_RULES); }

    void applyGameMode(Player player, WorldSettings settings) {
        var data = player.getPersistentDataContainer();
        String previous = data.get(previousModeKey, PersistentDataType.STRING);
        if (!worldRules() || settings == null || settings.gameMode.isEmpty() || player.hasPermission("vystormworlds.bypass.gamemode")) {
            if (previous != null) {
                player.setGameMode(GameMode.valueOf(previous));
                if (player.getGameMode().name().equals(previous)) data.remove(previousModeKey);
            }
            return;
        }
        GameMode mode = GameMode.valueOf(settings.gameMode.toUpperCase(Locale.ROOT));
        if (player.getGameMode() != mode) {
            GameMode original = player.getGameMode();
            player.setGameMode(mode);
            if (previous == null && player.getGameMode() == mode) data.set(previousModeKey, PersistentDataType.STRING, original.name());
        }
    }

    void applyFlight(Player player, WorldSettings settings) {
        if (!worldRules()) return;
        boolean survivalLike = player.getGameMode() == GameMode.SURVIVAL || player.getGameMode() == GameMode.ADVENTURE;
        boolean granted = player.getPersistentDataContainer().has(flyKey, PersistentDataType.BYTE);
        boolean wanted = settings != null && settings.fly && survivalLike;
        if (wanted && !player.getAllowFlight()) {
            player.setAllowFlight(true);
            player.getPersistentDataContainer().set(flyKey, PersistentDataType.BYTE, (byte) 1);
        } else if (!wanted && granted) {
            player.getPersistentDataContainer().remove(flyKey);
            if (survivalLike) {
                player.setFlying(false);
                player.setAllowFlight(false);
                player.setFallDistance(0);
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void gameModeChanged(PlayerGameModeChangeEvent event) {
        Player player = event.getPlayer();
        // 1.26.1: game mode profiles swap the state inside the group at once, while the inventory still belongs to the
        // old mode. 1.26.0 swapped a tick later: whatever the player got in the meantime (a command or plugin giving
        // items right after the mode change) was saved into the old mode's profile and vanished from the new one.
        if (gameModeProfiles()) reconcile(player, event.getNewGameMode());
        plugin.sched().entityLater(player, 1L, () -> {
            if (!player.isOnline()) return;
            applyFlight(player, plugin.settings(player.getWorld()));
            // safety net: nothing to do when the swap above matched (a change the event did not report, a busy swap)
            if (gameModeProfiles()) reconcile(player);
        });
    }

    // ------------------------------------------------------------------ inside

    @EventHandler(priority = EventPriority.HIGH)
    public void respawn(PlayerRespawnEvent event) {
        // 1.26.0: leaving an end with end-exit (after the credits) goes to that world, bed or not
        if (event.getRespawnReason() == PlayerRespawnEvent.RespawnReason.END_PORTAL && plugin.ends() != null) {
            Location exit = plugin.ends().exit(event.getPlayer().getWorld());
            if (exit != null) {
                Location safe = exit.getWorld().isChunkLoaded(exit.getBlockX() >> 4, exit.getBlockZ() >> 4) ? Teleports.safe(exit, 4) : null;
                event.setRespawnLocation(safe != null ? safe : exit);
                return;
            }
        }
        if (event.isBedSpawn() || event.isAnchorSpawn()) return;
        Player player = event.getPlayer();
        World died = player.getWorld();
        if (coreWorld(died) || inVisit(player)) return;
        WorldSettings settings = plugin.settings(died);
        if (settings == null) return;
        String target = settings.respawnWorld;
        if (target.equalsIgnoreCase("vanilla")) return;
        if (target.isBlank()) {
            if (!plugin.owner().getConfig().getBoolean("respawn.same-world", true)) return;
            WorldSettings family = plugin.registry().family(plugin.settings(died) == null ? died.getName() : plugin.settings(died).name);
            target = family == null ? died.getName() : family.name;
        }
        World world = WorldManager.ensureLoaded(plugin, target);
        if (world == null) return;
        Location spawn = Teleports.spawn(world, plugin.settings(world));
        world.getChunkAt(spawn.getBlockX() >> 4, spawn.getBlockZ() >> 4);
        Location safe = Teleports.safe(spawn, 4);
        if (safe != null) event.setRespawnLocation(safe);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void hunger(FoodLevelChangeEvent event) {
        if (!(event.getEntity() instanceof Player player) || event.getFoodLevel() >= player.getFoodLevel()) return;
        WorldSettings settings = plugin.settings(player.getWorld());
        if (settings != null && !settings.hunger && worldRules()) event.setCancelled(true);
    }

    private static final Set<CreatureSpawnEvent.SpawnReason> NATURAL = EnumSet.of(CreatureSpawnEvent.SpawnReason.NATURAL,
            CreatureSpawnEvent.SpawnReason.PATROL, CreatureSpawnEvent.SpawnReason.REINFORCEMENTS,
            CreatureSpawnEvent.SpawnReason.JOCKEY, CreatureSpawnEvent.SpawnReason.MOUNT, CreatureSpawnEvent.SpawnReason.VILLAGE_INVASION);

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void spawn(CreatureSpawnEvent event) {
        if (!worldRules()) return;
        WorldSettings settings = plugin.settings(event.getLocation().getWorld());
        if (settings == null || !counts(settings.spawnReasons, event.getSpawnReason())) return;
        var entity = event.getEntity();
        // 1.26.0: only the listed mobs spawn (mob-allow), for the listed reasons (spawn-reasons)
        if (!allowed(settings.mobAllow, entity.getType().name())) { event.setCancelled(true); return; }
        if (!settings.monsters && entity instanceof Enemy) event.setCancelled(true);
        else if (!settings.animals && (entity instanceof Animals || entity instanceof WaterMob || entity instanceof Ambient)) event.setCancelled(true);
    }

    /** Whether the mob rules of a world count for this spawn reason; "" = natural spawning (as before 1.26.0). */
    static boolean counts(String reasons, CreatureSpawnEvent.SpawnReason reason) {
        if (reasons == null || reasons.isEmpty()) return NATURAL.contains(reason);
        for (String r : reasons.split(",")) {
            if (r.equals("all") || r.equalsIgnoreCase(reason.name()) || r.equals("natural") && NATURAL.contains(reason)) return true;
        }
        return false;
    }

    /** Whether a mob type may spawn under a mob-allow list ("" = every mob). */
    static boolean allowed(String list, String type) {
        if (list == null || list.isEmpty()) return true;
        String name = type.toLowerCase(Locale.ROOT);
        for (String m : list.split(",")) if (m.equals(name)) return true;
        return false;
    }

    /** Re-checks every online player, e.g. after the group setup changed. */
    void recheckAll() {
        for (Player player : List.copyOf(plugin.owner().getServer().getOnlinePlayers())) arrive(player);
    }
}
