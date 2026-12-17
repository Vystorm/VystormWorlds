package at.esoren.vystormworlds;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Worlds made at the next start on Folia (1.25.0): the parts that need no running server. */
class FoliaWorldsTest {
    @TempDir Path dir;

    private static CreateRequest request(String... tokens) {
        CreateRequest.Parsed parsed = CreateRequest.parse("lobby", List.of(tokens), "default");
        assertNull(parsed.error(), String.valueOf(parsed.error()));
        return parsed.request();
    }

    @Test
    void foliaRefusesWhatTheDataPackCannotCarry() {
        assertNull(FoliaWorlds.foliaProblem(request()));
        assertNull(FoliaWorlds.foliaProblem(request("nether")));
        assertNull(FoliaWorlds.foliaProblem(request("generator:preset:vystormworlds:caves")));
        assertEquals("folia-create-seed", FoliaWorlds.foliaProblem(request("seed:42")));
        assertEquals("folia-create-companions", FoliaWorlds.foliaProblem(request("with-nether")));
        assertEquals("folia-create-companions", FoliaWorlds.foliaProblem(request("+end")));
        assertEquals("folia-create-structures", FoliaWorlds.foliaProblem(request("structures:false")));
    }

    @Test
    void datapackFlagIsStoredOnlyWhenSet() {
        WorldSettings w = new WorldSettings("lobby");
        assertFalse(w.packWorld());
        YamlConfiguration plain = new YamlConfiguration();
        w.write(plain.createSection("w"));
        assertFalse(plain.contains("w.datapack"), "worlds.yml of other worlds stays as it was");
        w.datapack = true;
        assertTrue(w.packWorld());
        assertFalse(w.customHeight(), "a data pack world keeps the vanilla height, so it may have generator zones");
        YamlConfiguration yaml = new YamlConfiguration();
        w.write(yaml.createSection("w"));
        WorldSettings back = WorldSettings.read("lobby", yaml.getConfigurationSection("w"));
        assertTrue(back.datapack);
        assertTrue(back.problems.isEmpty(), back.problems.toString());
        WorldZones.check(back, true, true); // no Refused: zones are allowed on it
    }

    @Test
    void serverNamesOfDataPackWorldsFindTheirEntry() {
        WorldSettings lobby = new WorldSettings("lobby");
        lobby.datapack = true;
        WorldSettings bigLobby = new WorldSettings("big_lobby");
        bigLobby.datapack = true;
        WorldSettings plain = new WorldSettings("farm");
        List<WorldSettings> all = List.of(plain, lobby, bigLobby);
        assertSame(lobby, WorldDimensions.packEntry(all, "world_vystormworlds_lobby"));
        assertSame(lobby, WorldDimensions.packEntry(all, "vystormworlds:lobby"));
        assertSame(bigLobby, WorldDimensions.packEntry(all, "world_vystormworlds_big_lobby"), "the longest name wins");
        assertNull(WorldDimensions.packEntry(all, "world_vystormworlds_farm"), "only worlds of the data pack");
        assertNull(WorldDimensions.packEntry(all, "world_vtest_lobby"));
        assertNull(WorldDimensions.packEntry(all, null));
        assertEquals("world_vystormworlds_lobby", WorldDimensions.packName("world", "Lobby"));
    }

    @Test
    void vanillaStemUsesTheVanillaTypeOfItsKind() {
        JsonObject nether = JsonParser.parseString(DimensionPack.levelStem(StorageTest.PRESET, WorldKind.NETHER, DimensionPack.vanillaTypeKey(WorldKind.NETHER))).getAsJsonObject();
        assertEquals("minecraft:the_nether", nether.get("type").getAsString());
        assertEquals("minecraft:nether", nether.getAsJsonObject("generator").get("settings").getAsString());
        assertEquals("minecraft:overworld", DimensionPack.vanillaTypeKey(WorldKind.LARGE_BIOMES));
        assertEquals("minecraft:the_end", DimensionPack.vanillaTypeKey(WorldKind.END));
    }

    @Test
    void stemIsWrittenReadAndRemovedWithoutAType() throws Exception {
        Path level = Files.createDirectories(dir.resolve("world"));
        String stem = DimensionPack.levelStem(StorageTest.PRESET, WorldKind.NORMAL, DimensionPack.vanillaTypeKey(WorldKind.NORMAL));
        DimensionPack.writeStem(Vystorm.vystorm_core._coreMethods.dataStorage.AtomicFilesInterface.DEFAULT, level, "Lobby", stem, null, 107);
        assertTrue(DimensionPack.exists(level, "lobby"));
        assertEquals(stem, DimensionPack.read(level, "lobby", "dimension"));
        assertNull(DimensionPack.read(level, "lobby", "dimension_type"));
        assertTrue(Files.exists(level.resolve("datapacks/vystormworlds/pack.mcmeta")));
        DimensionPack.remove(level, "lobby");
        assertFalse(DimensionPack.exists(level, "lobby"));
    }

    @Test
    void pendingDeletesSurviveARestart() throws Exception {
        Map<String, FoliaWorlds.Pending> map = new LinkedHashMap<>();
        map.put("lobby", new FoliaWorlds.Pending("lobby", "/srv/world/dimensions/vystormworlds/lobby", "2026-12-14_210000-1234", "{\"type\":\"minecraft:overworld\"}", null, "VystormWorlds"));
        map.put("hell", new FoliaWorlds.Pending("hell", "/srv/world/dimensions/vystormworlds/hell", "2026-12-14_210001-4321", "{}", "{\"height\":256}", ""));
        Path file = dir.resolve(FoliaWorlds.PENDING_FILE);
        Files.writeString(file, FoliaWorlds.writePending(map), StandardCharsets.UTF_8);
        Map<String, FoliaWorlds.Pending> back = FoliaWorlds.readPending(file);
        assertEquals(map, back);
        assertTrue(FoliaWorlds.readPending(dir.resolve("missing.yml")).isEmpty());
        Files.writeString(file, "worlds: [broken", StandardCharsets.UTF_8);
        assertTrue(FoliaWorlds.readPending(file).isEmpty(), "a broken file removes nothing");
    }

    @Test
    void onlyFoldersOfTheDataPackAreMoved() {
        assertTrue(FoliaWorlds.packFolder(Path.of("/srv/world/dimensions/vystormworlds/lobby"), "lobby"));
        assertTrue(FoliaWorlds.packFolder(Path.of("/srv/world/dimensions/vystormworlds/lobby"), "Lobby"));
        assertFalse(FoliaWorlds.packFolder(Path.of("/srv/world/dimensions/minecraft/lobby"), "lobby"));
        assertFalse(FoliaWorlds.packFolder(Path.of("/srv/world/dimensions/vystormworlds/other"), "lobby"));
        assertFalse(FoliaWorlds.packFolder(Path.of("/srv/world/vystormworlds/lobby"), "lobby"));
        assertFalse(FoliaWorlds.packFolder(Path.of("/srv/world/dimensions/vystormworlds/x/../lobby2"), "lobby"));
        assertFalse(FoliaWorlds.packFolder(Path.of("lobby"), "lobby"));
        assertFalse(FoliaWorlds.packFolder(null, "lobby"));
    }

    @Test
    void everyStateHasItsLine() {
        for (FoliaWorlds.State state : FoliaWorlds.State.values()) assertTrue(FoliaWorlds.stateKey(state).startsWith("folia-state-"));
        assertEquals("folia-state-restart", FoliaWorlds.stateKey(FoliaWorlds.State.AFTER_RESTART));
    }

    @Test
    void foliaRunsTheNewSubcommands() {
        for (String sub : FoliaWorlds.SUBS) assertTrue(WorldsCommand.foliaAllows(sub), sub);
        assertFalse(WorldsCommand.foliaAllows("clone"));
        assertFalse(WorldsCommand.foliaAllows("load"));
    }
}
