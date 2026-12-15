package at.esoren.vystormworlds;

import static org.junit.jupiter.api.Assertions.*;

import at.esoren.vystormworlds.land.SwitchPlan;
import at.esoren.vystormworlds.zones.Zone;
import at.esoren.vystormworlds.zones.ZoneSet;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.logging.Logger;
import java.util.zip.DeflaterOutputStream;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ExistingLandTest {
    @TempDir Path dir;

    private static final ExistingLand.Version V263 = new ExistingLand.Version(4780, "26.3"), V264 = new ExistingLand.Version(4790, "26.4");
    private static final Logger LOG = Logger.getAnonymousLogger();

    private static ZoneSet zones(String... words) { return ZoneSet.NONE.plus(Zone.parse(List.of(words))); }

    private static YamlConfiguration config() { return new YamlConfiguration(); }

    @Test void givenZones_whenFingerprinted_thenOnlyZonesThatAreOnAndTheCentreCount() {
        ZoneSet north = zones("north", "30k", "VystormStrata");
        assertEquals("", ExistingLand.fingerprint(ZoneSet.NONE));
        assertEquals(ExistingLand.fingerprint(north), ExistingLand.fingerprint(north.withWidth(200)), "the edge width does not change old land");
        assertNotEquals(ExistingLand.fingerprint(north), ExistingLand.fingerprint(north.withCenter(100, 0)));
        ZoneSet off = north.withZones(List.of(north.zones().get(0).withOn(false)));
        assertEquals("", ExistingLand.fingerprint(off));
    }

    @Test void givenTheLastLoad_whenDecided_thenZonesWinAndUnknownWorldsAreLeftAlone() {
        ExistingLand.Record last = new ExistingLand.Record("farm", "x", "", V263);
        assertNull(ExistingLand.decide(null, "a", V264, true, true), "never loaded with this plugin: nothing to compare");
        assertNull(ExistingLand.decide(last, "", V263, true, true));
        assertEquals(ExistingLand.ZONES, ExistingLand.decide(last, "a", V264, true, true));
        assertEquals(ExistingLand.VERSION, ExistingLand.decide(last, "", V264, true, true));
        assertNull(ExistingLand.decide(last, "a", V264, false, false), "both switched off");
        assertEquals(ExistingLand.VERSION, ExistingLand.decide(last, "a", V264, false, true));
        assertNull(ExistingLand.decide(last, "", new ExistingLand.Version(4780, "26.3.1"), true, true), "same data version: the same land");
        assertEquals(ExistingLand.VERSION, ExistingLand.decide(new ExistingLand.Record("farm", "x", "", new ExistingLand.Version(0, "26.2")), "", new ExistingLand.Version(0, "26.3"), true, true));
    }

    @Test void givenServerVersions_whenNamed_thenOnlyTheGameVersionIsLeft() {
        assertEquals("26.3", ExistingLand.Version.name("26.3.build.2659-alpha"));
        assertEquals("1.20.6", ExistingLand.Version.name("1.20.6-R0.1-SNAPSHOT"));
        assertEquals("26.4", ExistingLand.Version.name("26.4"));
    }

    @Test void givenRecords_whenWrittenAndRead_thenTheyAreTheSame() throws IOException {
        Map<String, ExistingLand.Record> records = new LinkedHashMap<>();
        records.put("world", new ExistingLand.Record("world", dir.resolve("world").toString(), "", V263));
        records.put("farm.v2", new ExistingLand.Record("Farm.v2", dir.resolve("farm").toString(), "NORTH 30000 VystormStrata @0 0", V264));
        File file = ExistingLand.records(dir.toFile());
        ExistingLand.write(file, ExistingLand.text(records));
        assertEquals(records, ExistingLand.read(file, LOG));
    }

    @Test void givenAPlayedWorld_whenItsZonesChange_thenItsLandIsWrittenDownOnceAndJoined() throws IOException {
        Path world = dir.resolve("farm");
        region(world.resolve("region/r.0.0.mca"), List.of(0, 1, 32, 33));
        File data = dir.resolve("plugin").toFile();
        ExistingLand.Record last = new ExistingLand.Record("farm", world.toString(), "", V263);
        String now = ExistingLand.fingerprint(zones("north", "100", "VystormStrata"));

        ExistingLand.prepare(data, last, now, V263, config(), LOG);

        File planFile = SwitchPlan.file(new File(data, ExistingLand.FOLDER), "farm");
        SwitchPlan plan = SwitchPlan.read(planFile);
        assertEquals(SwitchPlan.Stage.JOIN, plan.stage);
        assertEquals("zones", plan.kind);
        assertEquals(SwitchPlan.DEFAULT_BAND, plan.band);
        assertTrue(plan.log.stream().anyMatch(l -> l.contains("4 chunks with terrain")), plan.log.toString());
        String created = plan.created;

        ExistingLand.prepare(data, last, now, V263, config(), LOG);
        assertEquals(created, SwitchPlan.read(planFile).created, "the same change is not read again");
        assertFalse(new File(data, ExistingLand.FOLDER + "/.old").exists());
    }

    @Test void givenANewGameVersion_whenTheServerStarts_thenTheBorderIsCheckedFirst() throws IOException {
        Path world = dir.resolve("world");
        region(world.resolve("region/r.0.0.mca"), List.of(0));
        File data = dir.resolve("plugin").toFile();
        YamlConfiguration c = config();
        c.set("version-join.band", 32);
        ExistingLand.prepare(data, new ExistingLand.Record("world", world.toString(), "", V263), "", V264, c, LOG);
        SwitchPlan plan = SwitchPlan.read(SwitchPlan.file(new File(data, ExistingLand.FOLDER), "world"));
        assertEquals(SwitchPlan.Stage.CHECK, plan.stage);
        assertEquals("version", plan.kind);
        assertEquals(32, plan.band);
        assertEquals("26.3 (data 4780)", plan.versionFrom);
        assertEquals("26.4 (data 4790)", plan.versionTo);

        c.set("version-join.enabled", false);
        Files.delete(SwitchPlan.file(new File(data, ExistingLand.FOLDER), "world").toPath());
        ExistingLand.prepare(data, new ExistingLand.Record("world", world.toString(), "", V263), "", V264, c, LOG);
        assertFalse(SwitchPlan.file(new File(data, ExistingLand.FOLDER), "world").exists(), "switched off");
    }

    @Test void givenAWorldWithoutLand_whenItsZonesChange_thenThereIsNothingToJoin() {
        File data = dir.resolve("plugin").toFile();
        Path world = dir.resolve("empty");
        world.toFile().mkdirs();
        ExistingLand.prepare(data, new ExistingLand.Record("empty", world.toString(), "", V263), "x", V263, config(), LOG);
        assertFalse(SwitchPlan.file(new File(data, ExistingLand.FOLDER), "empty").exists());
    }

    @Test void givenWorldsYml_whenItsZonesAreRead_thenEachWorldHasItsFingerprint() throws IOException {
        Path file = dir.resolve("worlds.yml");
        Files.writeString(file, "worlds:\n  Farm:\n    zones:\n    - north 100 VystormStrata\n  plain:\n    kind: normal\n");
        Map<String, String> zones = ExistingLand.zonesInRegistry(file.toFile(), LOG);
        assertEquals(ExistingLand.fingerprint(zones("north", "100", "VystormStrata")), zones.get("farm"));
        assertEquals("", zones.get("plain"));
        Files.writeString(file, "worlds: [broken");
        assertNull(ExistingLand.zonesInRegistry(file.toFile(), LOG), "unreadable: zones are not compared");
    }

    // ------------------------------------------------------------------ a region file

    /** a region file with full chunks at the given indexes (z * 32 + x) */
    static void region(Path file, List<Integer> chunks) throws IOException {
        Files.createDirectories(file.getParent());
        try (RandomAccessFile raf = new RandomAccessFile(file.toFile(), "rw")) {
            raf.setLength(8192);
            int sector = 2;
            for (int index : chunks) {
                ByteArrayOutputStream b = new ByteArrayOutputStream();
                DataOutputStream out = new DataOutputStream(b);
                out.writeByte(10); out.writeShort(0);
                out.writeByte(8); out.writeUTF("Status"); out.writeUTF("minecraft:full");
                out.writeByte(0);
                ByteArrayOutputStream z = new ByteArrayOutputStream();
                try (DeflaterOutputStream d = new DeflaterOutputStream(z)) { d.write(b.toByteArray()); }
                byte[] data = z.toByteArray();
                int sectors = (data.length + 5 + 4095) / 4096;
                raf.seek(index * 4L);
                raf.write(new byte[] {(byte) (sector >> 16), (byte) (sector >> 8), (byte) sector, (byte) sectors});
                raf.seek(sector * 4096L);
                raf.writeInt(data.length + 1);
                raf.write(2);
                raf.write(data);
                sector += sectors;
                raf.setLength(sector * 4096L);
            }
        }
    }
}
