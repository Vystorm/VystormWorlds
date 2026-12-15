package at.esoren.vystormworlds;

import static org.junit.jupiter.api.Assertions.*;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.zip.DeflaterOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** 1.25.0 pregenerator additions: governor, speed cap, hours, areas, queue files, ETA, history, trim. */
class PregenMoreTest {
    private static PregenGovernor.Settings settings(int maxPlayers, boolean empty, String hours) {
        return new PregenGovernor.Settings(maxPlayers, empty, 40, 55, 10, 10, 10, 1000, 32, PregenGovernor.Window.parse(hours));
    }

    private static PregenGovernor.Load load(int players, double mspt, double free, int chunks) {
        return new PregenGovernor.Load(players, mspt, free, chunks, 12);
    }

    @Test
    void governorPlayersAndEmpty() {
        PregenGovernor g = new PregenGovernor(settings(2, false, ""));
        assertFalse(g.decide(load(2, 20, 80, 0)).pause());
        PregenGovernor.Decision d = g.decide(load(3, 20, 80, 0));
        assertTrue(d.pause());
        assertEquals("players", d.reason());
        PregenGovernor e = new PregenGovernor(settings(-1, true, ""));
        assertEquals("empty", e.decide(load(1, 20, 80, 0)).reason());
        assertEquals(PregenGovernor.State.RUN, e.decide(load(0, 20, 80, 0)).state());
        assertEquals(32, e.decide(load(0, 20, 80, 0)).inFlight());
    }

    @Test
    void governorBusyHasHysteresis() {
        PregenGovernor g = new PregenGovernor(settings(-1, false, ""));
        PregenGovernor.Decision slow = g.decide(load(0, 45, 80, 0));
        assertEquals(PregenGovernor.State.SLOW, slow.state());
        assertEquals(4, slow.inFlight());
        assertTrue(g.decide(load(0, 60, 80, 0)).pause());
        // still above 55 - 10: stays paused
        assertTrue(g.decide(load(0, 50, 80, 0)).pause());
        assertEquals("busy", g.decide(load(0, 46, 80, 0)).reason());
        // clearly back
        assertFalse(g.decide(load(0, 44, 80, 0)).pause());
        // and does not pause again at 50 (below the pause line)
        assertFalse(g.decide(load(0, 50, 80, 0)).pause());
    }

    @Test
    void memoryBrake() {
        PregenGovernor g = new PregenGovernor(settings(-1, false, ""));
        assertEquals(16, g.decide(load(0, 20, 25, 0)).inFlight(), "75 % used: half");
        assertEquals(8, g.decide(load(0, 20, 12, 0)).inFlight(), "88 % used: a quarter");
        PregenGovernor.Decision low = g.decide(load(0, 20, 5, 0));
        assertTrue(low.pause());
        assertEquals("memory", low.reason());
        assertTrue(g.decide(load(0, 20, 15, 0)).pause(), "needs 10 + 10 % free to go on");
        assertFalse(g.decide(load(0, 20, 25, 0)).pause());
        PregenGovernor.Decision chunks = g.decide(load(0, 20, 80, 1500));
        assertEquals(1, chunks.inFlight());
        assertEquals("chunks", chunks.reason());
        assertEquals(16, g.decide(load(0, 20, 80, 800)).inFlight());
    }

    @Test
    void hours() {
        PregenGovernor.Window w = PregenGovernor.Window.parse("22-6, 13");
        assertTrue(w.allows(23));
        assertTrue(w.allows(0));
        assertTrue(w.allows(5));
        assertFalse(w.allows(6));
        assertFalse(w.allows(12));
        assertTrue(w.allows(13));
        assertFalse(w.allows(14));
        assertTrue(PregenGovernor.Window.parse("").allows(3));
        assertTrue(PregenGovernor.Window.parse("0-24").allows(17));
        assertThrows(IllegalArgumentException.class, () -> PregenGovernor.Window.parse("night"));
        assertThrows(IllegalArgumentException.class, () -> PregenGovernor.Window.parse("25-3"));
        PregenGovernor g = new PregenGovernor(settings(-1, false, "1-5"));
        assertEquals("hours", g.decide(load(0, 20, 80, 0)).reason());
    }

    @Test
    void speedCap() {
        PregenGovernor.SpeedCap cap = new PregenGovernor.SpeedCap(10);
        long t = 1_000_000_000L;
        int n = 0;
        // ten simulated seconds, asked every millisecond
        for (int ms = 0; ms < 10_000; ms++) if (cap.take(t + ms * 1_000_000L)) n++;
        assertTrue(n >= 99 && n <= 111, "about 10 per second, got " + n);
        PregenGovernor.SpeedCap off = new PregenGovernor.SpeedCap(0);
        for (int i = 0; i < 1000; i++) assertTrue(off.take(t));
    }

    @Test
    void rectAndPolygonAreas() {
        PregenPlan rect = PregenPlan.around(PregenArea.Rect.ofBlocks(-100, -40, 100, 40));
        Set<String> seen = new HashSet<>();
        for (long i = 0; i < rect.indices(); i++) if (rect.contains(i)) { int[] c = rect.at(i); seen.add(c[0] + " " + c[1]); }
        // blocks -100..100 = chunks -7..6, -40..40 = chunks -3..2
        assertEquals(14 * 6, seen.size());
        assertEquals(14 * 6, rect.chunks());
        assertTrue(seen.contains("-7 -3"));
        assertTrue(seen.contains("6 2"));
        assertFalse(seen.contains("7 2"));

        PregenArea.Polygon tri = (PregenArea.Polygon) PregenArea.parse("polygon 0 0 320 0 0 320");
        assertTrue(tri.contains(1, 1));
        assertFalse(tri.contains(18, 18));
        PregenPlan p = PregenPlan.around(tri);
        long n = p.chunks();
        assertTrue(n > 180 && n < 230, "about half of 20x20, got " + n);
        assertEquals(tri, PregenArea.parse(tri.spec()));
        assertEquals(new PregenArea.Rect(1, 2, 3, 4), PregenArea.parse("rect 3 4 1 2"));
        assertNull(PregenArea.parse("none"));
        assertThrows(IllegalArgumentException.class, () -> PregenArea.parse("polygon 1 2 3"));
        assertThrows(IllegalArgumentException.class, () -> PregenArea.parse("blob"));
    }

    @Test
    void zonesBandBindsLater() {
        PregenArea.Zones z = (PregenArea.Zones) PregenArea.parse("zones 48");
        assertEquals(48, z.band);
        PregenPlan plan = new PregenPlan(0, 0, 10, PregenPlan.Shape.SQUARE, z);
        assertEquals(441, plan.chunks(), "unbound: every chunk counts until the world runs");
        z.bind((x, cz, band) -> x == 0); // an edge along x = 0
        plan.recount();
        assertEquals(21, plan.chunks());
        long found = 0;
        for (long i = 0; i < plan.indices(); i++) if (plan.contains(i)) { found++; assertEquals(0, plan.at(i)[0]); }
        assertEquals(21, found);
    }

    @Test
    void jobWithAreaAndIdReadsBack() {
        PregenJob job = new PregenJob("w", PregenPlan.around(new PregenArea.Rect(-2, -2, 5, 1)));
        job.id = 7;
        job.failed = 3;
        job.activeMillis = 12_345;
        PregenJob back = PregenJob.parse(job.toYaml());
        assertEquals(7, back.id);
        assertEquals(3, back.failed);
        assertEquals(12_345, back.activeMillis);
        assertEquals(job.plan, back.plan);
        assertEquals(job.total(), back.total());
        // a file of the first 1.25.0 builds has no id and no area
        PregenJob old = PregenJob.parse("world: x\nradius: 3\ncenter-x: 0\ncenter-z: 0\n");
        assertEquals(0, old.id);
        assertNull(old.plan.area());
    }

    @Test
    void adaptiveEta() {
        assertEquals(-1, PregenJob.eta(100, 0, 0));
        assertEquals(10, PregenJob.eta(100, 10, 0));
        assertEquals(10, PregenJob.eta(100, 0, 10));
        // 0.7 * 20 + 0.3 * 10 = 17 chunks/s
        assertEquals(6, PregenJob.eta(100, 20, 10));
        assertEquals(0, PregenJob.eta(0, 5, 5));
    }

    @Test
    void consoleYesAndShapes() {
        WorldPregen.Request r = WorldPregen.Request.parse(new String[] {"pregen", "w", "--yes"}, 2, 1000, true);
        assertTrue(r.confirmed());
        assertFalse(WorldPregen.Request.parse(new String[] {"pregen", "w", "--yes"}, 2, 1000, false).confirmed(), "--yes only from the console");
        WorldPregen.Request rect = WorldPregen.Request.parse(new String[] {"pregen", "w", "rect", "0", "0", "160", "160"}, 2, 1000, false);
        assertNull(rect.error());
        assertEquals(121, rect.plan(0, 0).chunks());
        WorldPregen.Request poly = WorldPregen.Request.parse(new String[] {"pregen", "w", "polygon", "0", "0", "100", "0", "0", "100", "confirm"}, 2, 1000, false);
        assertInstanceOf(PregenArea.Polygon.class, poly.area());
        assertTrue(poly.confirmed());
        assertEquals("pregen-polygon", WorldPregen.Request.parse(new String[] {"pregen", "w", "polygon", "0", "0", "1", "1"}, 2, 1000, false).error());
        WorldPregen.Request zones = WorldPregen.Request.parse(new String[] {"pregen", "w", "3000", "zones", "32"}, 2, 1000, false);
        assertEquals(new PregenArea.Zones(32), zones.area());
        assertEquals(3000, zones.radius());
    }

    @Test
    void historyLines(@TempDir Path dir) throws IOException {
        PregenJob job = new PregenJob("w", new PregenPlan(0, 0, 2, PregenPlan.Shape.SQUARE));
        job.id = 4;
        job.done = 25;
        job.made = 20;
        job.activeMillis = 5000;
        String line = PregenHistory.line(job, "done", 0);
        assertTrue(line.contains("| w | #4 |"), line);
        assertTrue(line.contains("25/25 chunks, 20 new, 0 failed"), line);
        assertTrue(line.contains("5.0 chunks/s"), line);
        assertTrue(PregenHistory.last(dir, 5).isEmpty());
        for (int i = 0; i < 7; i++) PregenHistory.append(dir, "line " + i);
        List<String> last = PregenHistory.last(dir, 3);
        assertEquals(List.of("line 4", "line 5", "line 6"), last);
    }

    // ------------------------------------------------------------------ trim

    /** a region file with the given chunks (index -> inhabited ticks), zlib-compressed tiny NBT */
    private static void region(Path file, java.util.Map<Integer, Long> chunks) throws IOException {
        Files.createDirectories(file.getParent());
        try (RandomAccessFile raf = new RandomAccessFile(file.toFile(), "rw")) {
            raf.setLength(8192);
            int sector = 2;
            for (var e : chunks.entrySet()) {
                byte[] nbt = nbt(e.getValue());
                ByteArrayOutputStream z = new ByteArrayOutputStream();
                try (DeflaterOutputStream d = new DeflaterOutputStream(z)) { d.write(nbt); }
                byte[] data = z.toByteArray();
                int sectors = (data.length + 5 + 4095) / 4096;
                raf.seek(e.getKey() * 4L);
                raf.write(new byte[] {(byte) (sector >> 16), (byte) (sector >> 8), (byte) sector, (byte) sectors});
                raf.seek(4096 + e.getKey() * 4L);
                raf.writeInt(1);
                raf.seek(sector * 4096L);
                raf.writeInt(data.length + 1);
                raf.write(2);
                raf.write(data);
                sector += sectors;
                raf.setLength(sector * 4096L);
            }
        }
    }

    private static byte[] nbt(long inhabited) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(b);
        out.writeByte(10); out.writeShort(0); // root compound
        out.writeByte(8); out.writeUTF("Status"); out.writeUTF("minecraft:full");
        out.writeByte(4); out.writeUTF("InhabitedTime"); out.writeLong(inhabited);
        out.writeByte(0);
        return b.toByteArray();
    }

    @Test
    void trimCountsThenAppliesWithBackup(@TempDir Path world) throws IOException {
        // region 0 0: chunks (0,0) (1,0) (5,5) (20,20); region -1 0: chunk (-1,0) only
        region(world.resolve("region/r.0.0.mca"), java.util.Map.of(0, 100L, 1, 5000L, 5 + 5 * 32, 0L, 20 + 20 * 32, 9000L));
        region(world.resolve("region/r.-1.0.mca"), java.util.Map.of(31, 10L));
        region(world.resolve("entities/r.0.0.mca"), java.util.Map.of(0, 0L, 20 + 20 * 32, 0L));
        byte[] before = Files.readAllBytes(world.resolve("region/r.0.0.mca"));

        // keep chunks 0..5 x 0..5
        PregenTrim.Rule area = new PregenTrim.Rule(new PregenArea.Rect(0, 0, 5, 5), -1);
        PregenTrim.Counts c = PregenTrim.scan(world, area);
        assertEquals(5, c.chunks());
        assertEquals(2, c.delete()); // (20,20) and (-1,0)
        assertEquals(2, c.files());
        assertEquals(1, c.emptied());
        assertArrayEquals(before, Files.readAllBytes(world.resolve("region/r.0.0.mca")), "a dry run changes nothing");

        // time rule alone: chunks with less than 1000 ticks
        PregenTrim.Counts t = PregenTrim.scan(world, new PregenTrim.Rule(null, 1000));
        assertEquals(3, t.delete()); // 100, 0 and 10 ticks

        Path backup = world.resolve("backup");
        PregenTrim.Counts done = PregenTrim.apply(world, area, backup);
        assertEquals(2, done.delete());
        assertArrayEquals(before, Files.readAllBytes(backup.resolve("region/r.0.0.mca")), "the backup is the file before");
        assertTrue(Files.isRegularFile(backup.resolve("entities/r.0.0.mca")));
        assertFalse(Files.exists(world.resolve("region/r.-1.0.mca")), "a file whose chunks all go is removed");
        assertTrue(Files.isRegularFile(backup.resolve("region/r.-1.0.mca")));
        PregenTrim.Counts after = PregenTrim.scan(world, area);
        assertEquals(3, after.chunks());
        assertEquals(0, after.delete());
        assertThrows(IllegalArgumentException.class, () -> new PregenTrim.Rule(null, -1));
    }

    @Test
    void inhabitedFromNbt() throws IOException {
        assertEquals(123456789L, PregenTrim.inhabited(nbt(123456789L)));
        assertEquals(-1, PregenTrim.inhabited("nothing here".getBytes(StandardCharsets.UTF_8)));
    }
}
