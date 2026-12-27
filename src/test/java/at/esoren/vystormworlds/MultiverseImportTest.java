package at.esoren.vystormworlds;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.TreeSet;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** 1.25.0: reading what Multiverse and PerWorldInventory left behind (made-up fixtures, no real player data). */
class MultiverseImportTest {
    @TempDir Path plugins;

    static final String MV4 = """
            worlds:
              survival:
                ==: MVWorld
                hidden: 'false'
                alias: '&6Survival &lland'
                color: WHITE
                pvp: 'false'
                scale: '1.0'
                respawnWorld: ''
                allowWeather: 'false'
                difficulty: HARD
                spawning:
                  ==: MVSpawnSettings
                  animals:
                    ==: MVSpawnSubSettings
                    spawn: 'true'
                  monsters:
                    ==: MVSpawnSubSettings
                    spawn: 'false'
                entryfee:
                  ==: MVEntryFee
                  amount: '25.0'
                  currency: AIR
                hunger: 'false'
                autoHeal: 'true'
                portalForm: ALL
                gameMode: ADVENTURE
                keepSpawnInMemory: 'false'
                spawnLocation:
                  ==: MVSpawnLocation
                  x: 10.5
                  y: 70.0
                  z: -3.5
                  pitch: 0.0
                  yaw: 90.0
                autoLoad: 'true'
                bedRespawn: 'false'
                environment: NORMAL
                seed: '12345'
                generator: 'null'
                playerLimit: '20'
              survival_nether:
                ==: MVWorld
                environment: NETHER
                seed: '12345'
                generator: 'null'
                scale: '8.0'
              shop:
                ==: MVWorld
                environment: NORMAL
                seed: '-7'
                generator: VoidGen:plains
                entryfee:
                  ==: MVEntryFee
                  amount: '3.0'
                  currency: DIAMOND
                autoLoad: 'false'
              bad.name:
                ==: MVWorld
                environment: NORMAL
                seed: '1'
            """;

    /** Multiverse-Core 5 layout as its WorldConfigNodes write it (read-only.environment/seed, entry-fee.enabled, spawning.<category>). */
    static final String MV5 = """
            creative:
              alias: ''
              allow-flight: true
              auto-load: true
              difficulty: PEACEFUL
              entry-fee:
                enabled: true
                amount: 5.0
                currency: '@vault-economy'
              gamemode: CREATIVE
              generator: ''
              hidden: true
              hunger: true
              keep-spawn-in-memory: true
              player-limit: -1
              pvp: true
              respawn-world: survival
              scale: 1.0
              spawning:
                animal:
                  spawn: false
                  tick-rate: -2
                monster:
                  spawn: true
              read-only:
                environment: NORMAL
                seed: 99
              version: 1.2
            minecraft:the_nether:
              entry-fee:
                enabled: false
                amount: 9.0
              read-only:
                environment: NETHER
                seed: -9223372036854775808
            my[dot]arena:
              read-only:
                environment: THE_END
                seed: 4
            """;

    private void write(String file, String text) throws Exception {
        Path path = plugins.resolve(file);
        Files.createDirectories(path.getParent());
        Files.writeString(path, text);
    }

    @Test
    void nothingThereIsNotPresent() {
        assertFalse(MultiverseImport.present(plugins));
        assertTrue(MultiverseImport.read(plugins).empty());
    }

    @Test
    void multiverse4WorldsAreReadWithTheirRules() throws Exception {
        write("Multiverse-Core/worlds.yml", MV4);
        MultiverseImport.Plan plan = MultiverseImport.read(plugins);
        assertEquals(3, plan.worlds().size(), "the world with a dot in its name is skipped");
        assertTrue(plan.notes().stream().anyMatch(n -> n.key().equals("mv-note-name") && n.args().contains("bad.name")));
        WorldSettings s = plan.world("survival").settings();
        assertEquals(WorldKind.NORMAL, s.kind);
        assertEquals(12345L, s.seed);
        assertTrue(s.generator.none());
        assertEquals("<gold>Survival <bold>land", s.displayName);
        assertFalse(s.pvp);
        assertFalse(s.hunger);
        assertTrue(s.animals);
        assertFalse(s.monsters);
        assertEquals("hard", s.difficulty);
        assertEquals("adventure", s.gameMode);
        assertEquals("clear", s.weatherLock, "allowWeather false locks the weather clear");
        assertEquals(25.0, s.price);
        assertEquals("every-visit", s.priceMode);
        assertEquals(20, s.playerLimit);
        assertEquals(10.5, s.spawn.x());
        assertEquals(90f, s.spawn.yaw());
        assertTrue(plan.world("survival").notes().stream().anyMatch(n -> n.key().equals("mv-note-bed")));
        assertEquals(WorldKind.NETHER, plan.world("survival_nether").settings().kind);
        assertTrue(plan.world("survival_nether").notes().isEmpty(), "the vanilla scale 8 of a nether is no note");
        WorldSettings shop = plan.world("shop").settings();
        assertEquals("VoidGen:plains", shop.generator.toString());
        assertFalse(shop.autoload);
        assertEquals(0.0, shop.price, "item fees do not carry over");
        assertTrue(plan.world("shop").notes().stream().anyMatch(n -> n.key().equals("mv-note-fee")));
    }

    @Test
    void multiverse5WorldsAreReadToo() throws Exception {
        write("Multiverse-Core/worlds.yml", MV5);
        MultiverseImport.Plan plan = MultiverseImport.read(plugins);
        WorldSettings s = plan.world("creative").settings();
        assertEquals(99L, s.seed);
        assertEquals("peaceful", s.difficulty);
        assertEquals("creative", s.gameMode);
        assertTrue(s.hidden);
        assertTrue(s.keepSpawnLoaded);
        assertFalse(s.animals);
        assertEquals(0, s.playerLimit, "-1 means no limit");
        assertEquals(5.0, s.price);
        assertEquals("survival", s.respawnWorld);
        assertFalse(plan.world("creative").fields().contains("player-limit"));
    }

    @Test
    void multiverse5KeysAreWorldNames() throws Exception {
        write("Multiverse-Core/worlds.yml", MV5);
        MultiverseImport.Plan plan = MultiverseImport.read(plugins, "lobby");
        WorldSettings nether = plan.world("lobby_nether").settings();
        assertEquals(WorldKind.NETHER, nether.kind, "minecraft:the_nether is the level-name nether");
        assertFalse(plan.world("lobby_nether").fields().contains("seed"), "Long.MIN_VALUE means no seed");
        assertEquals(0.0, nether.price, "a fee that is not enabled is no fee");
        assertTrue(plan.notes().stream().anyMatch(n -> n.key().equals("mv-note-name") && n.args().contains("my.arena")), "[dot] is a dot (then refused like any dotted name)");
        assertEquals("ns_arena", MultiverseImport.worldName("ns:arena", "lobby"));
        assertEquals("lobby", MultiverseImport.worldName("minecraft:overworld", "lobby"));
        assertEquals("lobby_the_end", MultiverseImport.worldName("minecraft:the_end", "lobby"));
        assertEquals("farm", MultiverseImport.worldName("minecraft:farm", "lobby"));
    }

    @Test
    void multiverse4NamesWithDotsWereNestedSections() throws Exception {
        write("Multiverse-Core/worlds.yml", """
                worlds:
                  my:
                    world:
                      ==: MVWorld
                      environment: NORMAL
                      seed: '5'
                  plain:
                    ==: MVWorld
                    environment: NETHER
                    seed: '6'
                """);
        MultiverseImport.Plan plan = MultiverseImport.read(plugins);
        assertTrue(plan.notes().stream().anyMatch(n -> n.key().equals("mv-note-name") && n.args().contains("my.world")),
                "found under its full name (and refused for the dot like any other)");
        assertEquals(WorldKind.NETHER, plan.world("plain").settings().kind);
    }

    @Test
    void netherPortalsLinksYmlOfVersion51() throws Exception {
        write("Multiverse-Core/worlds.yml", MV4);
        write("Multiverse-NetherPortals/links.yml", """
                survival:
                  nether: survival_nether
                  end: shop
                """);
        write("Multiverse-NetherPortals/config.yml", """
                worlds:
                  survival:
                    portalgoesto:
                      NETHER: ignored_because_links_yml_wins
                  shop:
                    portalgoesto:
                      NETHER: survival_nether
                """);
        MultiverseImport.Plan plan = MultiverseImport.read(plugins);
        assertEquals("survival_nether", plan.world("survival").settings().nether);
        assertEquals("shop", plan.world("survival").settings().end);
        assertEquals("survival_nether", plan.world("shop").settings().nether, "old links still count where links.yml has none");
    }

    @Test
    void groupsInTheOldConfigFile() throws Exception {
        write("Multiverse-Core/worlds.yml", MV4);
        write("Multiverse-Inventories/config.yml", "groups:\n  main:\n    worlds: [survival, shop]\n");
        assertEquals("main", MultiverseImport.read(plugins).world("shop").settings().group);
    }

    @Test
    void profilesOfSkippedWorldsAreNotImported() throws Exception {
        write("Multiverse-Core/worlds.yml", MV4);
        write("Multiverse-Inventories/groups.yml", "groups:\n  main:\n    worlds: [survival]\n  gone:\n    worlds: [shop]\n");
        write("Multiverse-Inventories/groups/main/Steve.json", "{}");
        write("Multiverse-Inventories/groups/gone/Steve.json", "{}");
        write("Multiverse-Inventories/worlds/shop/Alex.json", "{}");
        write("Multiverse-Inventories/worlds/nowhere/Alex.json", "{}");
        MultiverseImport.Plan plan = MultiverseImport.read(plugins);
        assertEquals(4, plan.profiles().size());
        // shop has no folder here: its group "gone" is not made, so neither of its profiles comes over
        var kept = MigrationRunner.filterProfiles(plan, new java.util.TreeSet<>(java.util.Set.of("main")), w -> w.name().equals("shop"), n -> false);
        assertEquals(1, kept.size());
        assertEquals("main", kept.getFirst().group());
        assertEquals("Steve", kept.getFirst().owner());
    }

    @Test
    void enforcedAccessNeedsTheEntryPermission() throws Exception {
        write("Multiverse-Core/worlds.yml", MV5);
        write("Multiverse-Core/config.yml", "multiverse-configuration:\n  enforceaccess: 'true'\n");
        assertTrue(MultiverseImport.read(plugins).world("creative").settings().permission);
    }

    @Test
    void netherPortalsLinksBecomeWorldLinks() throws Exception {
        write("Multiverse-Core/worlds.yml", MV4);
        write("Multiverse-NetherPortals/config.yml", """
                worlds:
                  survival:
                    portalgoesto:
                      NETHER: survival_nether
                      ENDER: shop
                  survival_nether:
                    portalgoesto:
                      NETHER: survival
                  ghost:
                    portalgoesto:
                      NETHER: survival
                """);
        MultiverseImport.Plan plan = MultiverseImport.read(plugins);
        assertEquals("survival_nether", plan.world("survival").settings().nether);
        assertEquals("shop", plan.world("survival").settings().end);
        assertEquals("", plan.world("survival_nether").settings().nether, "the way back follows the family");
        assertTrue(plan.notes().stream().anyMatch(n -> n.key().equals("mv-note-link") && n.args().contains("ghost")));
    }

    @Test
    void inventoryGroupsAndWorldsWithoutAGroup() throws Exception {
        write("Multiverse-Core/worlds.yml", MV4);
        write("Multiverse-Inventories/groups.yml", """
                groups:
                  Main World:
                    worlds:
                    - survival
                    - survival_nether
                    - world
                    shares:
                    - all
                  partial:
                    worlds:
                    - survival
                    shares:
                    - inventory
                """);
        MultiverseImport.Plan plan = MultiverseImport.read(plugins);
        assertEquals("main-world", plan.world("survival").settings().group);
        assertEquals("main-world", plan.world("survival_nether").settings().group);
        assertEquals("shop", plan.world("shop").settings().group, "a world without a group keeps its own inventory");
        assertEquals("main-world", plan.groupOf().get("world"), "worlds only the inventory plugin knew keep their group");
        assertTrue(plan.notes().stream().anyMatch(n -> n.key().equals("mv-note-group-twice")));
        assertTrue(plan.notes().stream().anyMatch(n -> n.key().equals("mv-note-shares") && n.args().getFirst().equals("partial")));
    }

    @Test
    void perWorldInventoryGroupsWhenThereIsNoMultiverseInventories() throws Exception {
        write("PerWorldInventory/worlds.yml", "groups:\n  lobby:\n    worlds: [hub, hub_nether]\n");
        Files.createDirectories(plugins.resolve("PerWorldInventory/data"));
        assertTrue(MultiverseImport.present(plugins));
        MultiverseImport.Plan plan = MultiverseImport.read(plugins);
        assertEquals("lobby", plan.groupOf().get("hub_nether"));
        assertTrue(plan.notes().stream().anyMatch(n -> n.key().equals("mv-note-pwi-data")));
    }

    @Test
    void profileFilesAreFoundPerGroupAndPerWorld() throws Exception {
        write("Multiverse-Core/worlds.yml", MV4);
        write("Multiverse-Inventories/groups.yml", "groups:\n  default:\n    worlds: [survival]\n");
        String id = UUID.randomUUID().toString();
        write("Multiverse-Inventories/groups/default/Steve.json", "{}");
        write("Multiverse-Inventories/groups/default/" + id + ".json", "{}");
        write("Multiverse-Inventories/worlds/shop/Alex.json", "{}");
        MultiverseImport.Plan plan = MultiverseImport.read(plugins);
        assertEquals(3, plan.profiles().size());
        assertTrue(plan.profiles().stream().anyMatch(p -> p.owner().equals("Alex") && p.group().equals("shop")));
        assertEquals(UUID.fromString(id), MigrationRunner.owner(id, Map.of()));
        assertEquals(UUID.fromString(id), MigrationRunner.owner("steve", Map.of("steve", UUID.fromString(id))));
        assertNull(MigrationRunner.owner("nobody", Map.of()));
    }

    @Test
    void aBrokenWorldsFileIsANoteNotAnError() throws Exception {
        write("Multiverse-Core/worlds.yml", "worlds: [\n  broken");
        MultiverseImport.Plan plan = MultiverseImport.read(plugins);
        assertTrue(plan.worlds().isEmpty());
        assertTrue(plan.notes().stream().anyMatch(n -> n.key().equals("mv-note-unreadable")));
    }

    @Test
    void rulesOfAKnownWorldAreCopiedButNotItsSeedOrGenerator() throws Exception {
        write("Multiverse-Core/worlds.yml", MV4);
        MultiverseImport.WorldPlan plan = MultiverseImport.read(plugins).world("shop");
        WorldSettings known = new WorldSettings("shop");
        known.seed = 1L;
        known.autoload = true;
        MigrationRunner.copyRules(plan, known);
        assertEquals(1L, known.seed);
        assertTrue(known.generator.none());
        assertFalse(known.autoload);
    }

    @Test
    void aProfileIsReadWithItsSlotsStatsAndEffects() {
        String json = """
                {"SURVIVAL": {
                  "inventoryContents": {"0": {"type": "STONE", "amount": 64, "v": 3953}, "8": {"type": "BREAD", "amount": 3, "v": 3953}},
                  "armorContents": {"3": {"type": "IRON_HELMET", "v": 3953}},
                  "offHandItem": {"type": "SHIELD", "v": 3953},
                  "enderChestContents": {"26": {"type": "DIAMOND", "amount": 2, "v": 3953}},
                  "stats": {"hp": "14.5", "el": "7", "xp": "0.25", "txp": "130", "fl": "18", "sa": "2.0", "ex": "0.5"},
                  "potions": [{"effect": "speed", "duration": 600, "amplifier": 1}]
                }, "CREATIVE": {"inventoryContents": {}}}
                """;
        MultiverseProfiles.Profile p = MultiverseProfiles.parse(json);
        assertNull(p.problem());
        assertEquals(Map.of("type", "STONE", "amount", 64, "v", 3953), p.inventory().get(0));
        assertNotNull(p.inventory().get(39), "helmet (armour slot 3) goes to inventory slot 39");
        assertNotNull(p.inventory().get(40), "off-hand goes to slot 40");
        assertNotNull(p.enderChest().get(26));
        PlayerState state = MultiverseProfiles.toState(p, "main", 7, slots -> "inv" + new TreeSet<>(slots.keySet()), slots -> "ender" + slots.keySet());
        assertEquals("inv[0, 8, 39, 40]", state.inventory());
        assertEquals("ender[26]", state.enderChest());
        assertEquals(14.5, state.health());
        assertEquals(7, state.level());
        assertEquals(130, state.totalExperience());
        assertEquals(18, state.food());
        assertEquals("minecraft:speed", state.effects().getFirst().type());
        assertFalse(state.has(PlayerState.Part.MAX_HEALTH), "no mhp in the file: the target server's max health stays");
    }

    @Test
    void multiverse5ProfileWithMaxHealthBytesAndSerializedEffects() {
        // the shape Multiverse-Inventories 5 writes: stats as text values incl. mhp, item bytes as Base64 text,
        // effects as Bukkit maps with a type tag
        String json = """
                {"SURVIVAL": {
                  "inventoryContents": {"0": "AAAA", "36": {"==": "org.bukkit.inventory.ItemStack", "v": 4189, "type": "DIAMOND_BOOTS"}},
                  "armorContents": {"0": {"==": "org.bukkit.inventory.ItemStack", "v": 4189, "type": "DIAMOND_BOOTS"}},
                  "offHandItem": {"==": "org.bukkit.inventory.ItemStack", "v": 4189, "type": "AIR", "amount": 0},
                  "potions": [{"==": "org.bukkit.potion.PotionEffect", "effect": "minecraft:regeneration", "duration": 100, "amplifier": 0,
                               "ambient": false, "has-particles": true, "has-icon": true}],
                  "stats": {"ex": "0.0", "ma": "300", "mhp": "30.0", "fl": "20", "el": "0", "hp": "20.0", "xp": "0.0", "txp": "0", "sa": "5.0", "ft": "-20", "fd": "0.0", "ra": "300"}
                }}
                """;
        MultiverseProfiles.Profile p = MultiverseProfiles.parse(json);
        assertNull(p.problem());
        assertEquals("AAAA", p.inventory().get(0), "byte-serialized items stay text until the server turns them into items");
        PlayerState state = MultiverseProfiles.toState(p, "g", 1, s -> "", s -> "");
        assertTrue(state.has(PlayerState.Part.MAX_HEALTH));
        assertEquals(30.0, state.maxHealth());
        assertEquals("minecraft:regeneration", state.effects().getFirst().type());
    }

    @Test
    void gameModeProfilesBecomeGroupAtMode() {
        String json = """
                {"SURVIVAL": {"inventoryContents": {"0": {"type": "STONE", "v": 3953}}, "stats": {"hp": "20.0"}},
                 "CREATIVE": {"inventoryContents": {"1": {"type": "BEDROCK", "v": 3953}}},
                 "ADVENTURE": {"inventoryContents": {}},
                 "SPECTATOR": {"stats": {"el": "4"}}}
                """;
        Map<String, MultiverseProfiles.Profile> all = MultiverseProfiles.parseAll(json);
        assertEquals(java.util.List.of("", "creative", "spectator"), java.util.List.copyOf(all.keySet()), "an empty adventure profile is left out");
        assertNotNull(all.get("").inventory().get(0));
        assertNotNull(all.get("creative").inventory().get(1));
        assertEquals("main", MigrationRunner.profileGroup("main", ""));
        assertEquals("main@creative", MigrationRunner.profileGroup("main", "creative"));
        assertEquals(PlayerRules.profile("main", org.bukkit.GameMode.SPECTATOR, true), MigrationRunner.profileGroup("main", "spectator"),
                "the import names a profile as the game mode switch looks for it");
        assertEquals(1, MultiverseProfiles.parseAll("{\"SURVIVAL\": {\"stats\": {\"hp\": \"3\"}}}").size());
        assertNotNull(MultiverseProfiles.parseAll("not json").get("").problem());
    }

    @Test
    void playerNamesForKeptProfiles() {
        assertTrue(MigrationRunner.validName("Steve_01"));
        assertFalse(MigrationRunner.validName("../evil"));
        assertFalse(MigrationRunner.validName("averyveryverylongname"));
    }

    @Test
    void oldEffectFormatsWithNumericIds() {
        MultiverseProfiles.Profile legacy = MultiverseProfiles.parse("{\"SURVIVAL\": {\"potions\": \"[{\\\"pt\\\":1,\\\"pd\\\":200,\\\"pa\\\":1}]\"}}");
        assertEquals("minecraft:speed", legacy.effects().getFirst().type());
        assertEquals(200, legacy.effects().getFirst().duration());
        MultiverseProfiles.Profile numeric = MultiverseProfiles.parse("{\"SURVIVAL\": {\"potions\": [{\"effect\": 33, \"duration\": 5}, {\"effect\": 999, \"duration\": 5}]}}");
        assertEquals(1, numeric.effects().size(), "an unknown id is left out");
        assertEquals("minecraft:darkness", numeric.effects().getFirst().type());
    }

    @Test
    void statsWrittenAsOneTextAreRead() {
        MultiverseProfiles.Profile p = MultiverseProfiles.parse("{\"SURVIVAL\": {\"stats\": \"hp:9.0;el:3;fl:5\"}}");
        PlayerState state = MultiverseProfiles.toState(p, "g", 1, s -> "", s -> "");
        assertEquals(9.0, state.health());
        assertEquals(3, state.level());
        assertEquals(5, state.food());
    }

    @Test
    void aFileWithoutAProfileIsRefused() {
        assertNotNull(MultiverseProfiles.parse("[1,2]").problem());
        assertNotNull(MultiverseProfiles.parse("{\"playerData\": {}}").problem());
        assertNotNull(MultiverseProfiles.parse("not json {").problem());
    }

    @Test
    void groupNamesBecomeValidWorldsGroups() {
        assertEquals("main-world", MultiverseImport.group("Main World"));
        assertTrue(WorldSettings.validGroup(MultiverseImport.group("Ünïcode-Gruppe_with_a_very_long_name_indeed")));
    }

    @Test
    void legacyColoursBecomeMiniMessage() {
        assertEquals("<red>Red <reset>world", MultiverseImport.legacyToMini("&cRed &rworld"));
        assertEquals("50 & more", MultiverseImport.legacyToMini("50 & more"));
    }

    /** Every note the reader can write has a text in every language. */
    @Test
    void everyNoteKeyHasATextInEveryLanguage() throws Exception {
        String source = Files.readString(Path.of("src/main/java/at/esoren/vystormworlds/MultiverseImport.java"));
        Matcher m = Pattern.compile("note\\(\"(mv-note-[a-z-]+)\"").matcher(source);
        TreeSet<String> keys = new TreeSet<>();
        while (m.find()) keys.add(m.group(1));
        assertTrue(keys.size() >= 15, keys.toString());
        for (String lang : new String[] {"en", "de", "fr", "es", "it", "pt_br", "ru", "zh_cn", "nl", "pl", "id", "ja", "ko", "tr", "vi", "el"}) {
            YamlConfiguration yaml = YamlConfiguration.loadConfiguration(new File("src/main/resources/lang/" + lang + ".yml"));
            for (String key : keys) assertTrue(yaml.isString(key), lang + " " + key);
            for (String state : new String[] {"new", "update", "missing"}) assertTrue(yaml.isString("mv-world-" + state), lang + " mv-world-" + state);
        }
    }
}
