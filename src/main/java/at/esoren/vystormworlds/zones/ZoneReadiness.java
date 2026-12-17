package at.esoren.vystormworlds.zones;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.generator.ChunkGenerator;
import org.bukkit.generator.WorldInfo;
import at.esoren.vystormworlds.zones.ZoneGenerator.*;

/**
 * Whether the land a {@link ZoneGenerator} needs around a chunk is ready (slow plugin generators work it out ahead),
 * asking for it to be prepared, the biome walk that warms it and the chunks along an edge. Any thread.
 */
final class ZoneReadiness {
    private final ZoneGenerator owner;

    ZoneReadiness(ZoneGenerator owner) { this.owner = owner; }

    /** The blocks a slow generator has to have ready for a chunk, empty if none; remembered, it is asked again and again. */
    int[] needed(WorldInfo info, ChunkGenerator generator, int chunkX, int chunkZ) {
        Map<Long, int[]> known = owner.boxes.computeIfAbsent(generator, g -> new ConcurrentHashMap<>());
        int[] box = known.get(ZoneGenerator.key(chunkX, chunkZ));
        if (box != null) return box;
        if (known.size() > 20_000) known.clear();
        box = owner.use(info, generator, chunkX, chunkZ);
        known.put(ZoneGenerator.key(chunkX, chunkZ), box = box == null ? ZoneGenerator.NOTHING : box);
        return box;
    }

    /** Slow land of one chunk at an edge: true when nothing has to be waited for. */
    boolean ready(WorldInfo info, int chunkX, int chunkZ) {
        for (var entry : owner.slow.entrySet()) {
            int[] box = needed(info, entry.getKey(), chunkX, chunkZ);
            if (box.length == 4 && !entry.getValue().ready(box)) return false;
        }
        return true;
    }

    /** Whether every edge within {@code reach} blocks of a place can be generated without waiting. */
    boolean readyAround(WorldInfo info, double x, double z, int reach) {
        if (owner.slow.isEmpty()) return true;
        for (int[] chunk : edgeChunks(info, x, z, 128, 2 * reach / 128 + 1))
            if (Math.hypot((chunk[0] << 4) - x, (chunk[1] << 4) - z) < reach + 64 && !ready(info, chunk[0], chunk[1])) return false;
        return true;
    }

    /** Has the slow land of one chunk at an edge worked out ahead. */
    void prepare(WorldInfo info, int chunkX, int chunkZ, int rank) {
        for (var entry : owner.slow.entrySet()) {
            int[] box = needed(info, entry.getKey(), chunkX, chunkZ);
            if (box.length == 4 && !entry.getValue().ready(box)) entry.getValue().prepare(box, rank);
        }
    }

    /** Biomes are the first step in which a joined chunk needs its true land: wait here, but only when this very step asks. */
    void biomesOf(WorldInfo info, int x, int z) {
        if (owner.slow.isEmpty() || owner.asked.get() == ZoneGenerator.key(x, z)) return;
        owner.asked.set(ZoneGenerator.key(x, z));
        if (!owner.plan(info, x, z).joined() || ready(info, x, z)) return;
        if (ZoneGenerator.WALKER.walk(s -> s.limit(64).anyMatch(f -> ZoneGenerator.BIOME_STEP.contains(f.getMethodName())))) await(info, x, z);
        else owner.asked.remove(); // a search for structures or biomes: a rough answer is enough, ask again next time
    }

    /** Waits for the slow land of a chunk; false if it was given up. */
    boolean await(WorldInfo info, int x, int z) {
        if (owner.slow.isEmpty() || ready(info, x, z)) return true;
        long start = System.nanoTime();
        prepare(info, x, z, 0);
        while (!ready(info, x, z)) {
            if (!owner.wait.on(x, z, (System.nanoTime() - start) / 1_000_000)) return false;
            try { Thread.sleep(50); }
            catch (InterruptedException stop) { Thread.currentThread().interrupt(); throw new IllegalStateException("stopped while waiting for land", stop); }
        }
        return true;
    }

    /** Chunks at the edges near a place, the nearest first: at most {@code limit} places on each edge, {@code step} blocks apart. */
    List<int[]> edgeChunks(WorldInfo info, double x, double z, int step, int limit) {
        List<int[]> list = new ArrayList<>();
        EdgeShape[] lines = owner.lines(info);
        for (int i = 0; i < lines.length; i++) {
            double far = Math.abs(lines[i].zone.distance(x, z)) + step * (limit + 1.0);
            List<Outline.EdgePoint> points = new ArrayList<>(lines[i].zone.edgePoints(x, z, step, far));
            points.sort(java.util.Comparator.comparingDouble(p -> Math.hypot(p.x() - x, p.z() - z)));
            for (Outline.EdgePoint p : points.subList(0, Math.min(limit, points.size())))
                for (int side = -1; side <= 1; side++) {
                    double off = side * (lines[i].half + lines[i].wobble() * 0.6);
                    list.add(new int[] {(int) Math.floor(p.x() + p.nx() * off) >> 4, (int) Math.floor(p.z() + p.nz() * off) >> 4});
                }
        }
        list.sort(java.util.Comparator.comparingDouble(c -> Math.hypot((c[0] << 4) - x, (c[1] << 4) - z)));
        return list;
    }

}
