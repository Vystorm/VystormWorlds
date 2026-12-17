package at.esoren.vystormworlds.zones;

import java.lang.reflect.Proxy;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.data.BlockData;
import org.bukkit.generator.BlockPopulator;
import org.bukkit.generator.LimitedRegion;
import org.bukkit.generator.WorldInfo;

/**
 * Runs a generator's own populator (trees, plants, loot) only where its terrain is. Near an edge the populator first
 * writes into a record of this chunk and its eight neighbours; then whole plants are kept or dropped: a tree that
 * stands on untouched ground of its generator is placed completely, also where its crown reaches over the edge, one
 * that would stand in the transition strip is left out completely. So no tree is cut and none hangs in the air.
 */
final class ZonePlants extends BlockPopulator {
    private static final int LEAF_REACH = 8;

    private final ZoneGenerator generator;
    private final int source;
    private final BlockPopulator populator;
    /** The populator needs more of the region than blocks; it then runs only in chunks that are wholly its own. */
    private volatile boolean direct;
    private final Map<Long, Map<Pos, BlockData>> records = Collections.synchronizedMap(new LinkedHashMap<>(64, 0.75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<Long, Map<Pos, BlockData>> eldest) { return size() > 256; }
    });

    record Pos(int x, int y, int z) {}

    ZonePlants(ZoneGenerator generator, int source, BlockPopulator populator) {
        this.generator = generator;
        this.source = source;
        this.populator = populator;
    }

    private boolean own(WorldInfo info, int x, int z) {
        ZoneGenerator.Plan plan = generator.plan(info, x, z);
        return !plan.joined() && plan.bottom() == source;
    }

    /** The same numbers whether a chunk is populated or only recorded by a neighbour. */
    private static Random random(WorldInfo info, int x, int z) { return new Random(ZoneNoise.hash(info.getSeed(), x, 2, z)); }

    @Override public void populate(WorldInfo info, Random random, int x, int z, LimitedRegion region) {
        boolean all = true, any = false;
        for (int dx = -1; dx <= 1; dx++) for (int dz = -1; dz <= 1; dz++) {
            boolean own = own(info, x + dx, z + dz);
            all &= own;
            any |= own;
        }
        if (!any) return;
        if (!all && !direct && joined(info, x, z, region)) return;
        if (own(info, x, z)) populator.populate(info, random(info, x, z), x, z, region);
    }

    /** @return false if the populator cannot be recorded (nothing was written) */
    private boolean joined(WorldInfo info, int x, int z, LimitedRegion region) {
        Map<Pos, BlockData> near = new HashMap<>(), mine = null;
        for (int dx = -1; dx <= 1; dx++) for (int dz = -1; dz <= 1; dz++) {
            Map<Pos, BlockData> record = record(info, x + dx, z + dz);
            if (record == null) return false;
            if (dx == 0 && dz == 0) mine = record;
            near.putAll(record);
        }
        for (Pos p : whole(near, pos -> generator.pureOwner(info, pos.x, pos.z) == source)) {
            boolean inside = p.x >> 4 == x && p.z >> 4 == z;
            if (!inside && !mine.containsKey(p) || !region.isInRegion(p.x, p.y, p.z)) continue;
            if (generator.pureOwner(info, p.x, p.z) != source && Terrain.ground(region.getType(p.x, p.y, p.z))) continue;
            region.setBlockData(p.x, p.y, p.z, near.get(p));
        }
        return true;
    }

    /** Leaves and small plants; everything else (wood, big mushrooms, crystals) holds a plant together. */
    static boolean leafy(Material material) {
        String name = material.name();
        boolean wood = name.endsWith("_LOG") || name.endsWith("_WOOD") || name.endsWith("_STEM") || name.endsWith("_HYPHAE") || name.endsWith("MUSHROOM_BLOCK") || name.equals("MANGROVE_ROOTS");
        return !wood && !Terrain.ground(material);
    }

    interface Rooted { boolean at(Pos foot); }

    /** The blocks of those plants whose whole foot stands on own ground. */
    static List<Pos> whole(Map<Pos, BlockData> blocks, Rooted rooted) {
        Map<Pos, Boolean> kept = new HashMap<>();
        Map<Pos, Integer> reach = new HashMap<>();
        ArrayDeque<Pos> open = new ArrayDeque<>();
        List<Pos> order = new ArrayList<>(blocks.keySet());
        order.sort(Comparator.comparingInt(Pos::y).thenComparingInt(Pos::x).thenComparingInt(Pos::z));
        for (Pos start : order) {
            if (kept.containsKey(start) || leafy(blocks.get(start).getMaterial())) continue;
            List<Pos> wood = new ArrayList<>(List.of(start)); // start is its lowest block
            kept.put(start, false);
            for (int i = 0; i < wood.size(); i++)
                for (Pos n : around(wood.get(i))) if (blocks.containsKey(n) && !kept.containsKey(n) && !leafy(blocks.get(n).getMaterial())) { kept.put(n, false); wood.add(n); }
            boolean stands = true;
            for (Pos p : wood) if (p.y <= start.y + 1 && !rooted.at(p)) { stands = false; break; }
            for (Pos p : wood) { kept.put(p, stands); reach.put(p, 0); open.add(p); }
        }
        while (!open.isEmpty()) {
            Pos p = open.poll();
            int next = reach.get(p) + 1;
            if (next > LEAF_REACH) continue;
            for (Pos n : around(p)) if (blocks.containsKey(n) && !kept.containsKey(n)) { kept.put(n, kept.get(p)); reach.put(n, next); open.add(n); }
        }
        List<Pos> list = new ArrayList<>();
        for (Pos p : order) if (kept.containsKey(p) ? kept.get(p) : rooted.at(p)) list.add(p);
        return list;
    }

    private static List<Pos> around(Pos p) {
        List<Pos> list = new ArrayList<>(26);
        for (int x = -1; x <= 1; x++) for (int y = -1; y <= 1; y++) for (int z = -1; z <= 1; z++)
            if (x != 0 || y != 0 || z != 0) list.add(new Pos(p.x + x, p.y + y, p.z + z));
        return list;
    }

    /** What the populator writes for one chunk of its own terrain, or null if it cannot be recorded. */
    private Map<Pos, BlockData> record(WorldInfo info, int x, int z) {
        Map<Pos, BlockData> known = records.get(ZoneGenerator.key(x, z));
        if (known != null) return known;
        Map<Pos, BlockData> blocks = new HashMap<>();
        Map<Long, int[]> ground = new HashMap<>();
        Heights heights = generator.heights(info, source);
        LimitedRegion region = (LimitedRegion) Proxy.newProxyInstance(LimitedRegion.class.getClassLoader(), new Class<?>[] {LimitedRegion.class}, (self, method, args) -> {
            Object[] a = args == null ? new Object[0] : args;
            Pos p = a.length >= 3 && a[0] instanceof Integer px && a[1] instanceof Integer py && a[2] instanceof Integer pz ? new Pos(px, py, pz)
                    : a.length >= 1 && a[0] instanceof Location l ? new Pos(l.getBlockX(), l.getBlockY(), l.getBlockZ()) : null;
            switch (method.getName()) {
                case "getBuffer" -> { return 16; }
                case "getCenterChunkX" -> { return x; }
                case "getCenterChunkZ" -> { return z; }
                case "getCenterBlockX" -> { return (x << 4) + 8; }
                case "getCenterBlockZ" -> { return (z << 4) + 8; }
                case "isInRegion" -> {
                    if (p != null) return p.x >= (x - 1) << 4 && p.x < (x + 2) << 4 && p.z >= (z - 1) << 4 && p.z < (z + 2) << 4 && p.y >= info.getMinHeight() && p.y < info.getMaxHeight();
                }
                case "getType", "getBlockData" -> {
                    if (p == null) break;
                    BlockData set = blocks.get(p);
                    if (set == null) {
                        int[] column = ground.computeIfAbsent(ZoneGenerator.key(p.x, p.z), k -> new int[] {heights.floor(p.x, p.z), heights.water(p.x, p.z)});
                        set = generator.block(p.y < column[0] ? Material.STONE : p.y < column[1] ? Material.WATER : Material.AIR);
                    }
                    return method.getName().equals("getType") ? set.getMaterial() : set;
                }
                case "setType" -> { if (p != null) { blocks.put(p, generator.block((Material) a[a.length - 1])); return null; } }
                case "setBlockData" -> { if (p != null) { blocks.put(p, (BlockData) a[a.length - 1]); return null; } }
                case "getHighestBlockYAt" -> { if (a.length >= 2 && a[0] instanceof Integer hx && a[1] instanceof Integer hz) return heights.water(hx, hz) - 1; }
                case "hashCode" -> { return System.identityHashCode(self); }
                case "equals" -> { return self == a[0]; }
                case "toString" -> { return "plants of one chunk"; }
                default -> { }
            }
            throw new UnsupportedOperationException(method.getName());
        });
        // a populator that needs more than blocks asks for something the record has not got; one that reaches into the
        // server itself casts the region to the server's own class (TerraformGenerator): any failure on the record means
        // it runs only in its own chunks. Before, the ClassCastException stopped the chunk system and crashed the server.
        try { populator.populate(info, random(info, x, z), x, z, region); }
        catch (RuntimeException | LinkageError more) { direct = true; return null; }
        records.put(ZoneGenerator.key(x, z), blocks);
        return blocks;
    }
}
