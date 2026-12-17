package at.esoren.vystormworlds;

import java.util.ArrayList;
import java.util.List;

/** Orders candidate chunks and filters wet biomes for the spawn search. Any thread. */
final class SpawnRules {
    private SpawnRules() {}

    /** Chunks checked for a spawn, nearest first: rings around 0,0 every {@code step} chunks up to {@code radius} chunks. */
    static List<int[]> spawnChunks(int radius, int step) {
        List<int[]> list = new ArrayList<>();
        for (int r = 0; r <= radius; r += step)
            for (int x = -r; x <= r; x += step)
                for (int z = -r; z <= r; z += step)
                    if (Math.max(Math.abs(x), Math.abs(z)) == r) list.add(new int[] {x, z});
        return list;
    }

    static boolean wetBiome(String key) { return key.contains("ocean") || key.contains("river"); }
}
