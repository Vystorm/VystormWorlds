package at.esoren.vystormworlds.land;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * The vanilla terrain of a world as the server keeps it ({@code data/minecraft/world_gen_settings.dat} since 26.x,
 * {@code level.dat} before): {@code minecraft:overworld} (normal) or {@code minecraft:large_biomes}. Read and changed
 * tag by tag, so everything else in the file stays exactly as it was. Only changed while the world is not loaded
 * (before the server starts it), because the server writes the file itself.
 */
public final class GenSettings {
    public static final String NORMAL = "minecraft:overworld", LARGE = "minecraft:large_biomes";

    private GenSettings() {}

    /** the file of a world folder (the dimension folder on 26.x, the world folder before), or null if there is none */
    public static Path file(Path folder) {
        Path modern = folder.resolve("data").resolve("minecraft").resolve("world_gen_settings.dat");
        if (Files.isRegularFile(modern)) return modern;
        Path level = folder.resolve("level.dat");
        return Files.isRegularFile(level) ? level : null;
    }

    /** the noise settings of the world's overworld terrain ({@link #NORMAL}, {@link #LARGE} ...), or null if none */
    public static String read(Path file) throws IOException {
        Named root = load(file);
        List<Map<String, Tag>> found = new ArrayList<>();
        terrains(root.tag, found);
        for (Map<String, Tag> generator : found) return (String) generator.get("settings").value;
        return null;
    }

    /**
     * Sets the noise settings of every overworld-like terrain (noise generator with the overworld biome list) in the
     * file. A copy of the old file is kept as {@code <name>.vystormworlds-backup}. True if something changed.
     */
    public static boolean write(Path file, String settings) throws IOException {
        Named root = load(file);
        List<Map<String, Tag>> found = new ArrayList<>();
        terrains(root.tag, found);
        if (found.isEmpty()) throw new IOException("no overworld terrain in " + file);
        boolean changed = false;
        for (Map<String, Tag> generator : found) {
            if (settings.equals(generator.get("settings").value)) continue;
            generator.put("settings", new Tag(8, settings));
            changed = true;
        }
        if (!changed) return false;
        Files.copy(file, file.resolveSibling(file.getFileName() + ".vystormworlds-backup"), StandardCopyOption.REPLACE_EXISTING);
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(new BufferedOutputStream(new GZIPOutputStream(bytes)))) {
            out.writeByte(10);
            out.writeUTF(root.name);
            writeValue(out, root.tag);
        }
        Path temp = file.resolveSibling(file.getFileName() + ".vystormworlds-new");
        Files.write(temp, bytes.toByteArray());
        Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        return true;
    }

    /** the generator compounds of noise terrains that use the overworld biomes */
    @SuppressWarnings("unchecked")
    private static void terrains(Tag tag, List<Map<String, Tag>> out) {
        if (tag.type == 9) { for (Object o : ((ListTag) tag.value).items) if (o instanceof Tag t) terrains(t, out); return; }
        if (tag.type != 10) return;
        Map<String, Tag> map = (Map<String, Tag>) tag.value;
        Tag type = map.get("type"), settings = map.get("settings"), biomes = map.get("biome_source");
        if (type != null && "minecraft:noise".equals(type.value) && settings != null && settings.type == 8 && biomes != null && biomes.type == 10) {
            Tag preset = ((Map<String, Tag>) biomes.value).get("preset");
            if (preset != null && "minecraft:overworld".equals(preset.value)) { out.add(map); return; }
        }
        for (Tag child : map.values()) terrains(child, out);
    }

    // ------------------------------------------------------------------------------------------ NBT, type for type

    record Tag(int type, Object value) {}
    record ListTag(int type, List<Object> items) {}
    private record Named(String name, Tag tag) {}

    private static Named load(Path file) throws IOException {
        try (InputStream raw = Files.newInputStream(file);
             DataInputStream in = new DataInputStream(new BufferedInputStream(new GZIPInputStream(raw)))) {
            int type = in.readUnsignedByte();
            if (type != 10) throw new IOException("not an NBT compound: " + file);
            String name = in.readUTF();
            return new Named(name, new Tag(10, readValue(in, 10)));
        }
    }

    private static Object readValue(DataInputStream in, int type) throws IOException {
        switch (type) {
            case 1: return in.readByte();
            case 2: return in.readShort();
            case 3: return in.readInt();
            case 4: return in.readLong();
            case 5: return in.readFloat();
            case 6: return in.readDouble();
            case 7: { byte[] b = new byte[in.readInt()]; in.readFully(b); return b; }
            case 8: return in.readUTF();
            case 9: {
                int inner = in.readUnsignedByte(), n = in.readInt();
                List<Object> items = new ArrayList<>(Math.max(0, n));
                for (int i = 0; i < n; i++) items.add(inner == 10 || inner == 9 ? new Tag(inner, readValue(in, inner)) : readValue(in, inner));
                return new ListTag(inner, items);
            }
            case 10: {
                Map<String, Tag> map = new LinkedHashMap<>();
                while (true) {
                    int t = in.readUnsignedByte();
                    if (t == 0) return map;
                    String name = in.readUTF();
                    map.put(name, new Tag(t, readValue(in, t)));
                }
            }
            case 11: { int[] a = new int[in.readInt()]; for (int i = 0; i < a.length; i++) a[i] = in.readInt(); return a; }
            case 12: { long[] a = new long[in.readInt()]; for (int i = 0; i < a.length; i++) a[i] = in.readLong(); return a; }
            default: throw new IOException("unknown NBT tag " + type);
        }
    }

    @SuppressWarnings("unchecked")
    private static void writeValue(DataOutputStream out, Tag tag) throws IOException {
        Object v = tag.value;
        switch (tag.type) {
            case 1 -> out.writeByte((Byte) v);
            case 2 -> out.writeShort((Short) v);
            case 3 -> out.writeInt((Integer) v);
            case 4 -> out.writeLong((Long) v);
            case 5 -> out.writeFloat((Float) v);
            case 6 -> out.writeDouble((Double) v);
            case 7 -> { byte[] b = (byte[]) v; out.writeInt(b.length); out.write(b); }
            case 8 -> out.writeUTF((String) v);
            case 9 -> {
                ListTag list = (ListTag) v;
                out.writeByte(list.type);
                out.writeInt(list.items.size());
                for (Object item : list.items) writeValue(out, item instanceof Tag t ? t : new Tag(list.type, item));
            }
            case 10 -> {
                for (Map.Entry<String, Tag> e : ((Map<String, Tag>) v).entrySet()) {
                    out.writeByte(e.getValue().type);
                    out.writeUTF(e.getKey());
                    writeValue(out, e.getValue());
                }
                out.writeByte(0);
            }
            case 11 -> { int[] a = (int[]) v; out.writeInt(a.length); for (int i : a) out.writeInt(i); }
            case 12 -> { long[] a = (long[]) v; out.writeInt(a.length); for (long l : a) out.writeLong(l); }
            default -> throw new IOException("unknown NBT tag " + tag.type);
        }
    }
}
