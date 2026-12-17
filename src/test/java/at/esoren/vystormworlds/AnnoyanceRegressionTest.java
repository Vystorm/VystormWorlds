package at.esoren.vystormworlds;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.nio.file.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class AnnoyanceRegressionTest {
    @TempDir Path dir;

    @Test void brokenReloadKeepsLiveWorldsUntilRepair() throws Exception {
        Path file = dir.resolve("worlds.yml");
        WorldRegistry registry = new WorldRegistry(file, Vystorm.vystorm_core._coreMethods.dataStorage.AtomicFilesInterface.DEFAULT);
        Files.writeString(file, "worlds: {farm: {hidden: true}}");
        assertTrue(registry.load(true));
        for (String invalid : new String[] {"[", "worlds: {farm: {hidden: typo}}", "worlds: invalid"}) {
            Files.writeString(file, invalid);
            assertFalse(registry.load(true));
            assertTrue(registry.get("farm").hidden);
            assertFalse(registry.save());
            assertEquals(invalid, Files.readString(file));
        }
        Files.writeString(file, "worlds: {lake: {}}");
        assertTrue(registry.load(true));
        assertNull(registry.get("farm"));
    }

    @Test void cloneRequiresOptInForScheduledReset() {
        WorldSettings source = new WorldSettings("farm");
        source.reset = "daily 04:00";
        assertEquals("off", WorldMaintenance.copyOf(source, null, "copy").reset);
        assertEquals("daily 04:00", source.reset);
    }

    @Test void conventionalDimensionReturnsToItsFamilyUnlessOverridden() {
        WorldRegistry registry = new WorldRegistry(dir.resolve("worlds.yml"), null);
        WorldSettings farm = new WorldSettings("farm");
        WorldSettings nether = new WorldSettings("farm_nether");
        nether.kind = WorldKind.NETHER;
        registry.put(farm);
        registry.put(nether);
        assertSame(farm, registry.family(nether.name));
        farm.nether = "other";
        assertSame(nether, registry.family(nether.name));
    }

    @Test void archivesLegacyTerrainAndRollsBackOnLaterFailure() throws Exception {
        Path world = dir.resolve("farm_nether");
        Path region = Files.createDirectories(world.resolve("DIM-1/region"));
        Files.writeString(region.resolve("chunk.mca"), "terrain");
        Path invalid = Files.writeString(world.resolve("DIM-1/entities"), "invalid");
        Path failed = dir.resolve("failed");
        assertThrows(java.io.IOException.class, () -> WorldPaths.archiveTerrain(world, WorldKind.NETHER, failed));
        assertEquals("terrain", Files.readString(region.resolve("chunk.mca")));
        assertFalse(Files.exists(failed));
        Files.delete(invalid);
        Path backup = dir.resolve("finished");
        WorldPaths.archiveTerrain(world, WorldKind.NETHER, backup);
        assertFalse(Files.exists(region));
        assertEquals("terrain", Files.readString(backup.resolve("DIM-1/region/chunk.mca")));
    }

    @Test void rotationPreservesManualUnfinishedAndOtherWorldBackups() throws Exception {
        String stamp = "2026-12-01_040000-1234";
        for (String name : java.util.List.of("farm-regenerated-" + stamp, "farm-scheduled-" + stamp,
                "farm-scheduled-" + stamp + ".pending", "farm-scheduled-old-scheduled-" + stamp))
            Files.createDirectory(dir.resolve(name));
        assertEquals(1, WorldResets.prune(dir, "farm-scheduled-", 0));
        assertTrue(Files.isDirectory(dir.resolve("farm-regenerated-" + stamp)));
        assertTrue(Files.isDirectory(dir.resolve("farm-scheduled-" + stamp + ".pending")));
        assertTrue(Files.isDirectory(dir.resolve("farm-scheduled-old-scheduled-" + stamp)));
    }

    @Test void savingPartialSnapshotPreservesSeparatedItems() throws Exception {
        StateStore store = new StateStore(dir, Vystorm.vystorm_core._coreMethods.dataStorage.AtomicFilesInterface.DEFAULT);
        var id = java.util.UUID.randomUUID();
        store.save(id, new PlayerState("farm", 1, java.util.EnumSet.allOf(PlayerState.Part.class),
                "gear", 4, "chest", 2, 0, 3, 10, 5, 1, 0, java.util.List.of()));
        store.save(id, new PlayerState("farm", 2, java.util.Set.of(PlayerState.Part.EXPERIENCE),
                "", 0, "", 8, 0, 16, 20, 20, 5, 0, java.util.List.of()));
        var saved = store.load(id, "farm").state();
        assertEquals("gear", saved.inventory());
        assertEquals(4, saved.heldSlot());
        assertEquals("chest", saved.enderChest());
        assertEquals(8, saved.level());
    }

    @Test void auditRestoresSuccessfulChangeAcrossRestart() {
        var clock = (java.util.function.Supplier<java.time.ZonedDateTime>) java.time.ZonedDateTime::now;
        AuditLog log = new AuditLog(dir, clock, Runnable::run);
        log.record(true, "CONSOLE", null, "farm", "DONE /worlds set farm pvp true");
        log.record(true, "CONSOLE", null, "farm", "ATTEMPT /worlds set farm pvp typo");
        log.record(true, "CONSOLE", null, "farm", "FAILED /worlds unload farm");
        assertEquals("/worlds set farm pvp true", new AuditLog(dir, clock, Runnable::run).last("farm").action());
    }

    @Test void retentionPreviewIncludesAllBytesWithoutDeletingFiles() throws Exception {
        Path first = Files.createDirectory(dir.resolve("farm-deleted-2026-12-01_000000-1111"));
        Path next = Files.createDirectory(dir.resolve("farm-deleted-2026-12-02_000000-1111"));
        Files.writeString(first.resolve("data"), "123");
        Files.writeString(next.resolve("data"), "45678");
        Files.createDirectory(dir.resolve("farm-old-deleted-2026-12-01_000000-1111"));
        var preview = WorldResets.deletionPreview(dir, "farm", 1);
        assertEquals(8, preview.bytes());
        assertEquals(java.util.List.of(first), preview.selected());
        assertTrue(Files.exists(first.resolve("data")));
    }

    @Test void maintenanceWindowRequiredOnlyForNewHeightSchedule() {
        var world = new WorldSettings("tall");
        world.minY = -128;
        world.height = 512;
        assertEquals("reset-maintenance", Properties.set(world, "reset", "daily 04:00", name -> true));
        assertEquals("off", world.reset);
        world.resetMaintenance = true;
        assertNull(Properties.set(world, "reset", "daily 04:00", name -> true));
        assertTrue(PendingChanges.copy(world).resetMaintenance);
    }

    @Test void disablingAutoLinkSurvivesRegistryRoundTrip() {
        var world = new WorldSettings("farm");
        assertNull(Properties.set(world, "nether", "none", name -> false));
        assertTrue(PendingChanges.copy(world).netherDisabled);
        assertNull(Properties.set(world, "nether", "auto", name -> false));
        assertFalse(world.netherDisabled);
    }

    @Test void retirementFreesRecipeSlotOnDisk() throws Exception {
        var file = dir.resolve("templates.yml");
        var files = Vystorm.vystorm_core._coreMethods.dataStorage.AtomicFilesInterface.DEFAULT;
        TemplateStore store = new TemplateStore(file, files);
        store.put(new WorldTemplate("cave", "flat", 30, "kit", false));
        store.remove("cave");
        assertTrue(new TemplateStore(file, files).all().isEmpty());
    }

    @Test void narrowNetherBorderUsesItsCentre() {
        var source = mock(org.bukkit.World.class);
        var target = mock(org.bukkit.World.class);
        var border = mock(org.bukkit.WorldBorder.class);
        when(target.getEnvironment()).thenReturn(org.bukkit.World.Environment.NETHER);
        when(target.getWorldBorder()).thenReturn(border);
        when(border.getSize()).thenReturn(16d);
        when(border.getCenter()).thenReturn(new org.bukkit.Location(target, 42, 0, -88));
        var exit = PortalLinks.scaled(new org.bukkit.Location(source, 1050, 64, 900), target);
        assertEquals(42d, exit.getX());
        assertEquals(-88d, exit.getZ());
    }

    @Test void pausedResetRearmsEvenWhenScheduleTextIsUnchanged() {
        var plugin = TestCore.worlds();
        var config = new org.bukkit.configuration.file.YamlConfiguration();
        when(plugin.owner().getConfig()).thenReturn(config);
        var registry = new WorldRegistry(dir.resolve("worlds.yml"), null);
        when(plugin.registry()).thenReturn(registry);
        WorldSettings world = new WorldSettings("farm");
        registry.put(world);
        WorldResets resets = new WorldResets(plugin);
        String schedule = "daily " + java.time.LocalTime.now().plusHours(4).format(java.time.format.DateTimeFormatter.ofPattern("HH:mm"));
        world.reset = schedule;
        resets.tick();
        assertNotNull(resets.nextReset("farm"));
        world.reset = "off";
        resets.tick();
        assertNull(resets.nextReset("farm"));
        world.reset = schedule;
        resets.tick();
        assertNotNull(resets.nextReset("farm"));
    }

    @Test void checkedRestoreKeepsBackupAndDoesNotReplaceNewFamilyLinks() throws Exception {
        var plugin = TestCore.worlds();
        when(plugin.owner().getDataFolder()).thenReturn(dir.toFile());
        var registry = new WorldRegistry(dir.resolve("worlds.yml"), null);
        when(plugin.registry()).thenReturn(registry);
        when(plugin.saveRegistry()).thenReturn(true);
        var tasks = mock(Vystorm.vystorm_core.schedule.TaskGroup.class);
        when(plugin.tasks()).thenReturn(tasks);
        org.mockito.stubbing.Answer<Object> run = call -> { ((Runnable) call.getArgument(0)).run(); return null; };
        doAnswer(run).when(tasks).now(any(Runnable.class));
        doAnswer(run).when(tasks).async(any(Runnable.class));
        var container = Files.createDirectory(dir.resolve("worlds"));
        WorldManager manager = new WorldManager(plugin, new WorldPaths(null, container), null);
        String stamp = "2026-12-01_000000-1111";
        Path folder = Files.createDirectories(dir.resolve("backups/farm-deleted-" + stamp));
        Files.writeString(folder.resolve("level.dat"), "original data");
        Files.writeString(folder.resolveSibling(folder.getFileName() + ".yml"), """
                format: 1
                name: farm
                settings: {group: miners}
                references: {lobby: {nether: farm, respawn-world: farm}}
                """);
        var lobby = new WorldSettings("lobby");
        lobby.nether = "replacement";
        registry.put(lobby);
        var result = new java.util.concurrent.atomic.AtomicReference<String>("not called");
        try (var bukkit = mockStatic(org.bukkit.Bukkit.class); var worlds = mockStatic(WorldManager.class)) {
            bukkit.when(org.bukkit.Bukkit::getWorlds).thenReturn(java.util.List.of());
            manager.restore("farm", stamp, result::set);
            assertNull(result.get());
            assertEquals("miners", registry.get("farm").group);
            assertEquals("replacement", lobby.nether);
            assertEquals("farm", lobby.respawnWorld);
            assertEquals("original data", Files.readString(container.resolve("farm/level.dat")));
            assertTrue(Files.exists(folder.resolve("level.dat")));
            manager.restore("farm", stamp, result::set);
            assertEquals("exists", result.get());
        }
    }

    @Test void setupPreservesTheExistingDefaultUnlessFamilyGroupsAreChosen() {
        var owner = mock(org.bukkit.plugin.java.JavaPlugin.class);
        var config = new org.bukkit.configuration.file.YamlConfiguration();
        when(owner.getConfig()).thenReturn(config);
        config.set("default-group", "shared");
        FullMode mode = new FullMode(owner);
        assertEquals("shared", mode.newGroup("Farm"));
        config.set("groups.new-family", true);
        assertEquals("farm", mode.newGroup("Farm"));
        config.set("groups.enabled", false);
        assertEquals("shared", mode.newGroup("Farm"));
    }
}
