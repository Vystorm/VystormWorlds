package at.esoren.vystormworlds;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Properties;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;
import java.util.zip.InflaterInputStream;

/**
 * {@code /worlds pregen trim} (1.25.0): deletes chunks outside an area and/or chunks players spent almost no time in
 * (InhabitedTime), straight in the region files. Never automatic and never on a running world:
 * <ol>
 *   <li>a dry run counts what would go ({@link #scan}, read only);</li>
 *   <li>the admin confirms: a plan file is written; nothing is deleted yet;</li>
 *   <li>at the next server start, before the worlds load ({@link #atStart}), every region, entities and poi file that
 *   changes is copied to a backup folder first, then the chunks are removed from the file headers.</li>
 * </ol>
 * The server rebuilds a removed chunk from the generator when someone comes near it again.
 */
final class PregenTrim {
    private static final Pattern NAME = Pattern.compile("r\\.(-?\\d+)\\.(-?\\d+)\\.mca");
    private static final byte[] INHABITED = "InhabitedTime".getBytes(StandardCharsets.UTF_8);
    static final List<String> DATA = List.of("region", "entities", "poi");

    private PregenTrim() {}

    /**
     * Which chunks go: outside {@code keep} (null = no area rule) and, when {@code minInhabitedTicks >= 0}, with less
     * time spent in them than that (20 ticks = 1 s). At least one of the two rules must be set.
     */
    record Rule(PregenArea keep, long minInhabitedTicks) {
        Rule {
            if (keep == null && minInhabitedTicks < 0) throw new IllegalArgumentException("trim needs an area or an inhabited time");
        }

        boolean needsInhabited() { return minInhabitedTicks >= 0; }

        /** {@code inhabited} = -1 when unknown (unknown never goes by the time rule) */
        boolean delete(int chunkX, int chunkZ, long inhabited) {
            if (keep != null && keep.contains(chunkX, chunkZ)) return false;
            if (minInhabitedTicks >= 0) return inhabited >= 0 && inhabited < minInhabitedTicks;
            return true;
        }
    }

    /** what a scan found: chunks in the files, chunks that go, region files touched, files emptied completely */
    record Counts(long chunks, long delete, int files, int emptied) {}

    /** Counts what {@code rule} would delete in a world folder (with region/), read only. */
    static Counts scan(Path worldFolder, Rule rule) throws IOException {
        return run(worldFolder, rule, null);
    }

    /** Deletes: backs up every file it changes into {@code backup} first. Only with the world not loaded. */
    static Counts apply(Path worldFolder, Rule rule, Path backup) throws IOException {
        if (backup == null) throw new IllegalArgumentException("no backup folder");
        return run(worldFolder, rule, backup);
    }

    private static Counts run(Path worldFolder, Rule rule, Path backup) throws IOException {
        File regionDir = worldFolder.resolve("region").toFile();
        File[] files = regionDir.listFiles((d, n) -> NAME.matcher(n).matches());
        if (files == null) return new Counts(0, 0, 0, 0);
        java.util.Arrays.sort(files);
        long chunks = 0, delete = 0;
        int touched = 0, emptied = 0;
        for (File f : files) {
            Matcher m = NAME.matcher(f.getName());
            if (!m.matches() || f.length() < 8192) continue;
            int rx = Integer.parseInt(m.group(1)), rz = Integer.parseInt(m.group(2));
            boolean[] gone = new boolean[1024];
            int present = 0, going = 0;
            try (RandomAccessFile raf = new RandomAccessFile(f, "r")) {
                byte[] header = new byte[4096];
                raf.readFully(header);
                for (int i = 0; i < 1024; i++) {
                    int loc = location(header, i), sectors = header[i * 4 + 3] & 0xFF;
                    if (loc < 2 || sectors == 0) continue;
                    present++;
                    int cx = rx * 32 + (i & 31), cz = rz * 32 + (i >> 5);
                    long inhabited = rule.needsInhabited() ? inhabited(raf, f, (long) loc * 4096, cx, cz) : -1;
                    if (rule.delete(cx, cz, inhabited)) { gone[i] = true; going++; }
                }
            }
            chunks += present;
            delete += going;
            if (going == 0) continue;
            touched++;
            if (going == present) emptied++;
            if (backup == null) continue;
            for (String sub : DATA) {
                File same = worldFolder.resolve(sub).resolve(f.getName()).toFile();
                if (!same.isFile()) continue;
                Path copy = backup.resolve(sub).resolve(f.getName());
                Files.createDirectories(copy.getParent());
                Files.copy(same.toPath(), copy, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.COPY_ATTRIBUTES);
                if (going == present) Files.delete(same.toPath()); // every chunk of the file goes
                else clear(same, gone);
            }
        }
        return new Counts(chunks, delete, touched, emptied);
    }

    private static int location(byte[] header, int i) {
        return (header[i * 4] & 0xFF) << 16 | (header[i * 4 + 1] & 0xFF) << 8 | header[i * 4 + 2] & 0xFF;
    }

    /** removes chunks from a region file's header (location and timestamp); the data sectors become free space */
    static void clear(File file, boolean[] gone) throws IOException {
        if (file.length() < 8192) return;
        try (RandomAccessFile raf = new RandomAccessFile(file, "rw")) {
            byte[] header = new byte[8192];
            raf.readFully(header);
            for (int i = 0; i < 1024; i++) {
                if (!gone[i]) continue;
                for (int b = 0; b < 4; b++) { header[i * 4 + b] = 0; header[4096 + i * 4 + b] = 0; }
            }
            raf.seek(0);
            raf.write(header);
        }
    }

    /** the chunk's InhabitedTime in ticks, -1 when it cannot be read */
    static long inhabited(RandomAccessFile raf, File file, long offset, int cx, int cz) {
        try {
            if (offset + 5 > raf.length()) return -1;
            raf.seek(offset);
            int length = raf.readInt();
            int type = raf.readUnsignedByte();
            if (length <= 1 || length > 64 << 20) return -1;
            byte[] data;
            if ((type & 0x80) != 0) {
                File external = new File(file.getParentFile(), "c." + cx + "." + cz + ".mcc");
                if (!external.isFile()) return -1;
                data = Files.readAllBytes(external.toPath());
            } else {
                if (offset + 5 + length - 1 > raf.length()) return -1;
                data = new byte[length - 1];
                raf.readFully(data);
            }
            InputStream in = switch (type & 0x7F) {
                case 1 -> new GZIPInputStream(new ByteArrayInputStream(data));
                case 2 -> new InflaterInputStream(new ByteArrayInputStream(data));
                case 3 -> new ByteArrayInputStream(data);
                default -> null; // LZ4 or a custom format: unknown, so the chunk stays
            };
            if (in == null) return -1;
            return inhabited(readAll(in));
        } catch (IOException | RuntimeException broken) {
            return -1;
        }
    }

    private static byte[] readAll(InputStream in) throws IOException {
        try (in) {
            ByteArrayOutputStream out = new ByteArrayOutputStream(1 << 16);
            in.transferTo(out);
            return out.toByteArray();
        }
    }

    /** finds the long tag {@code InhabitedTime} in uncompressed NBT: type 4, name length 13, the name, 8 bytes */
    static long inhabited(byte[] nbt) {
        outer:
        for (int i = 3; i + INHABITED.length + 8 <= nbt.length; i++) {
            if (nbt[i - 3] != 4 || nbt[i - 2] != 0 || nbt[i - 1] != INHABITED.length) continue;
            for (int k = 0; k < INHABITED.length; k++) if (nbt[i + k] != INHABITED[k]) continue outer;
            long v = 0;
            for (int k = 0; k < 8; k++) v = v << 8 | (nbt[i + INHABITED.length + k] & 0xFF);
            return v;
        }
        return -1;
    }

    // ------------------------------------------------------------------ plan applied at the next start

    static File planFile(File dataFolder, String world) {
        return new File(new File(dataFolder, "pregen"), "trim-" + world.replaceAll("[^A-Za-z0-9_.-]", "_") + ".properties");
    }

    /** Writes the confirmed trim; it runs at the next server start. */
    static void savePlan(File dataFolder, String world, Path folder, Rule rule) throws IOException {
        Properties p = new Properties();
        p.setProperty("world", world);
        p.setProperty("folder", folder.toAbsolutePath().normalize().toString());
        p.setProperty("keep", rule.keep() == null ? "none" : rule.keep().spec());
        p.setProperty("min-inhabited-ticks", Long.toString(rule.minInhabitedTicks()));
        File f = planFile(dataFolder, world);
        Files.createDirectories(f.getParentFile().toPath());
        try (var out = Files.newOutputStream(f.toPath())) { p.store(out, "Vystorm Worlds trim, applied at the next server start (delete this file to cancel)"); }
    }

    /** Called before the worlds load: applies every confirmed trim plan once, backup first. */
    static void atStart(File dataFolder, Logger log) {
        File dir = new File(dataFolder, "pregen");
        File[] plans = dir.listFiles((d, n) -> n.startsWith("trim-") && n.endsWith(".properties"));
        if (plans == null) return;
        for (File f : plans) {
            Properties p = new Properties();
            try (var in = Files.newInputStream(f.toPath())) { p.load(in); }
            catch (IOException broken) { log.warning("Trim plan " + f.getName() + " cannot be read: " + broken.getMessage()); continue; }
            String world = p.getProperty("world", "?");
            try {
                PregenArea keep = PregenArea.parse(p.getProperty("keep", "none"));
                if (keep instanceof PregenArea.Zones) throw new IllegalArgumentException("zones cannot be used for trim");
                Rule rule = new Rule(keep, Long.parseLong(p.getProperty("min-inhabited-ticks", "-1")));
                Path folder = Path.of(p.getProperty("folder"));
                Path backup = dataFolder.toPath().resolve("pregen").resolve("trim-backup")
                        .resolve(world.replaceAll("[^A-Za-z0-9_.-]", "_") + "-" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")));
                Counts c = apply(folder, rule, backup);
                log.info("Vystorm Worlds: trimmed " + world + ": " + c.delete() + " of " + c.chunks() + " chunks removed in " + c.files()
                        + " region files (" + c.emptied() + " emptied); backup of every changed file in " + backup);
                Files.move(f.toPath(), f.toPath().resolveSibling(f.getName() + ".done"), StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException | RuntimeException failure) {
                log.severe("Vystorm Worlds: trim of " + world + " failed, nothing more was changed (" + failure + "); the plan stays in " + f.getName());
            }
        }
    }
}
