package at.esoren.vystormworlds.zones;

import java.util.ArrayList;
import java.util.List;
import org.bukkit.generator.ChunkGenerator;
import org.bukkit.generator.WorldInfo;
import at.esoren.vystormworlds.zones.ZoneGenerator.*;

/**
 * Tries every zone's generator of a {@link ZoneGenerator} on a few chunks before the world makes its first one,
 * and finds the lowest ground at a place. The thread that creates the world.
 */
final class ZoneTrial {
    private final ZoneGenerator owner;

    ZoneTrial(ZoneGenerator owner) { this.owner = owner; }

    /** Lets every ordinary generator build a few chunks of its zone on trial (nothing is written to the world). */
    Problem trial(WorldInfo info) {
        java.util.Set<ChunkGenerator> known = new java.util.HashSet<>();
        for (int i = ZoneGenerator.WORLD; i < owner.sources.size(); i++) {
            Source source = owner.source(i);
            if (source.vanilla() || owner.slow.containsKey(source.generator()) || !known.add(source.generator())) continue;
            int empty = 0, cut = 0, all = 0;
            for (int[] chunk : trialChunks(info, i)) {
                int cx = chunk[0], cz = chunk[1];
                EdgePainter.Ground ground;
                try { ground = EdgePainter.Ground.of(owner.build(info, source.generator(), cx, cz)); }
                catch (RuntimeException | LinkageError failure) {
                    Throwable root = failure;
                    while (root.getCause() != null && root.getCause() != root) root = root.getCause();
                    return new Problem(i, Problem.Reason.FAILS, root.getMessage() == null ? root.getClass().getSimpleName() : root.getMessage());
                }
                for (int floor : ground.floor()) {
                    all++;
                    if (floor <= info.getMinHeight() + 1) empty++;
                    if (floor >= info.getMaxHeight() - 1) cut++;
                }
            }
            if (empty * 4 > all) return new Problem(i, Problem.Reason.NO_GROUND, "");
            if (cut * 20 > all) return new Problem(i, Problem.Reason.TOO_HIGH, "");
        }
        return null;
    }

    /** A few chunks of a zone, from close to its edge to far inside. */
    List<int[]> trialChunks(WorldInfo info, int zone) {
        List<int[]> list = new ArrayList<>();
        if (zone != ZoneGenerator.WORLD) for (Outline.EdgePoint p : owner.lines(info)[zone].zone.edgePoints(0, 0, 1024, Math.abs(owner.lines(info)[zone].zone.distance(0, 0)) + 3000)) {
            double in = 2 * owner.set.width() + 150.0 * list.size(), x = p.x() + p.nx() * in, z = p.z() + p.nz() * in;
            if (owner.pureOwner(info, x, z) == zone) list.add(new int[] {(int) Math.floor(x) >> 4, (int) Math.floor(z) >> 4});
            if (list.size() == 6) break;
        }
        for (int n = 0; list.size() < 6; n++) list.add(new int[] {61 * (n - 2) + 7, 43 * (n * n % 5) - 50});
        return list;
    }

    /** Lowest ground of the two sides at a place in a strip, for structures that reach under it. */
    int lowestGround(WorldInfo info, int x, int z) {
        State state = owner.state(info);
        int lowest = state.worldHeights.floor(x, z);
        for (Heights heights : state.heights) lowest = Math.min(lowest, heights.floor(x, z));
        return lowest;
    }

}
