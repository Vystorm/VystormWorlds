package at.esoren.vystormworlds.zones;

import org.bukkit.generator.ChunkGenerator.ChunkData;
import java.util.Random;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.data.BlockData;
import org.bukkit.generator.BiomeProvider;
import org.bukkit.generator.ChunkGenerator;
import org.bukkit.generator.WorldInfo;
import at.esoren.vystormworlds.zones.ZoneGenerator.*;

/**
 * Joins the land of the sides of an edge for a {@link ZoneGenerator}: the one-sided chunk, the land built by a
 * plugin generator, the server's own ground without carved caves, the join itself and the rejoin of a chunk that was
 * made without its edge. Generation threads; {@link #rejoin} server thread with the chunk loaded.
 */
final class ZoneJoin {
    private final ZoneGenerator owner;

    ZoneJoin(ZoneGenerator owner) { this.owner = owner; }

    /** Emergency: the land of one generator that need not be waited for, without an edge. */
    boolean oneSide(WorldInfo info, Plan plan, int x, int z, ChunkData chunk) {
        if (owner.usesVanilla(plan)) return true; // it is there already
        ChunkGenerator quick = owner.slow.containsKey(owner.source(plan.bottom()).generator()) ? null : owner.source(plan.bottom()).generator();
        for (int edge : plan.edges()) if (quick == null && !owner.slow.containsKey(owner.source(edge).generator())) quick = owner.source(edge).generator();
        if (quick == null) return false;
        ChunkBuffer land = build(info, quick, x, z);
        for (int bx = 0; bx < 16; bx++) for (int bz = 0; bz < 16; bz++) for (int y = chunk.getMinHeight(); y < chunk.getMaxHeight(); y++) chunk.setBlock(bx, y, bz, land.block(bx, y, bz));
        return true;
    }

    /**
     * Gives a chunk that was made without its joined edge (the server thread itself waited for it, see {@link Wait}) its
     * edge, once the land of every side is ready: the joined chunk is worked out again, exactly as generation would have
     * made it. With vanilla land on one side the chunk itself is that land and every block the join changes is written.
     * Between plugin generators only the blocks where the joined chunk differs from the one-sided chunk made back then are
     * written, so trees and other decorations the chunk got since stay. Server thread; the chunk must be loaded.
     *
     * @return blocks written, or -1 while the land is not ready yet
     */
    int rejoin(World world, int x, int z) {
        Plan plan = owner.plan(world, x, z);
        if (!plan.joined()) return 0;
        if (!owner.ready(world, x, z)) return -1;
        org.bukkit.Chunk live = world.getChunkAt(x, z);
        org.bukkit.ChunkSnapshot snap = live.getChunkSnapshot(false, false, false);
        int min = world.getMinHeight(), max = world.getMaxHeight();
        ChunkBuffer buffer = new ChunkBuffer(min, max, owner.data, (bx, y, bz) -> snap.getBiome(bx, y, bz));
        boolean vanilla = owner.usesVanilla(plan);
        // the land of a plugin generator is made again; only vanilla land comes from the chunk (it cannot be made twice)
        if (vanilla) for (int bx = 0; bx < 16; bx++) for (int bz = 0; bz < 16; bz++) for (int y = min; y < max; y++) {
            BlockData block = snap.getBlockData(bx, y, bz);
            if (!Terrain.air(block.getMaterial())) buffer.setBlock(bx, y, bz, block);
        }
        owner.vanillaGround.remove(ZoneGenerator.key(x, z));
        ChunkBuffer base = null;
        if (!vanilla) {
            base = new ChunkBuffer(min, max, owner.data, (bx, y, bz) -> snap.getBiome(bx, y, bz));
            if (!oneSide(world, plan, x, z, base)) base = null; // no one-sided land was made back then: the chunk is compared as it is
        }
        join(world, plan, x, z, buffer);
        int written = 0;
        for (int bx = 0; bx < 16; bx++) for (int bz = 0; bz < 16; bz++) for (int y = min; y < max; y++) {
            BlockData want = buffer.block(bx, y, bz), have = base != null ? base.block(bx, y, bz) : snap.getBlockData(bx, y, bz);
            if (want.equals(have) || Terrain.air(want.getMaterial()) && Terrain.air(have.getMaterial())) continue;
            live.getBlock(bx, y, bz).setBlockData(want, false);
            written++;
        }
        return written;
    }

    VanillaTerrain vanillaTerrain(State state) {
        for (int i = ZoneGenerator.WORLD; i < owner.sources.size(); i++) if (state.heights(i) instanceof VanillaTerrain found) return found;
        return null;
    }

    EdgePainter.Ground uncarved(WorldInfo info, EdgePainter.Ground seen, int x, int z) {
        VanillaTerrain terrain = vanillaTerrain(owner.state(info));
        if (terrain == null || !terrain.carvesAtOnce()) return seen;
        return uncarved(seen, (bx, bz, ground) -> terrain.height((x << 4) + bx, (z << 4) + bz, ground));
    }

    /**
     * The ground without caves and canyons that open at the surface. Asking the server for every column would take too
     * long, so 16 places are asked first, and then only the columns that lie clearly below the land between them.
     */
    static EdgePainter.Ground uncarved(EdgePainter.Ground seen, Asked server) {
        int[] real = new int[16];
        for (int i = 0; i < 16; i++) real[i] = server.height((i & 3) * 5, (i >> 2) * 5, true);
        int[] floor = seen.floor().clone(), water = seen.water().clone();
        for (int i = 0; i < 256; i++) {
            int x = i & 15, z = i >> 4, gx = Math.min(x / 5, 2), gz = Math.min(z / 5, 2), at = gz << 2 | gx;
            double fx = (x - gx * 5) / 5.0, fz = (z - gz * 5) / 5.0;
            double land = (real[at] * (1 - fx) + real[at + 1] * fx) * (1 - fz) + (real[at + 4] * (1 - fx) + real[at + 5] * fx) * fz;
            if (floor[i] >= land - 2) continue;
            floor[i] = Math.max(floor[i], server.height(x, z, true));
            water[i] = Math.max(floor[i], server.height(x, z, false));
        }
        return new EdgePainter.Ground(floor, water);
    }

    static EdgePainter.Ground ground(ChunkData chunk) {
        int[] floor = new int[256], water = new int[256];
        for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) {
            int y = chunk.getMaxHeight() - 1, top = Integer.MIN_VALUE;
            for (; y >= chunk.getMinHeight(); y--) {
                Material type = chunk.getType(x, y, z);
                if (Terrain.ground(type)) break;
                if (top == Integer.MIN_VALUE && Terrain.watery(type)) top = y + 1;
            }
            floor[z << 4 | x] = y + 1;
            water[z << 4 | x] = Math.max(y + 1, top);
        }
        return new EdgePainter.Ground(floor, water);
    }

    /** One generator's own chunk, as if the whole world were its. */
    ChunkBuffer build(WorldInfo info, ChunkGenerator generator, int x, int z) {
        BiomeProvider provider = owner.biomes.of(info, generator);
        ChunkBuffer buffer = new ChunkBuffer(info.getMinHeight(), info.getMaxHeight(), owner.data, (bx, y, bz) -> provider.getBiome(info, (x << 4) + bx, y, (z << 4) + bz));
        long seed = ZoneNoise.hash(info.getSeed(), x, 1, z);
        generator.generateNoise(info, new Random(seed), x, z, buffer);
        generator.generateSurface(info, new Random(seed + 1), x, z, buffer);
        generator.generateBedrock(info, new Random(seed + 2), x, z, buffer);
        generator.generateCaves(info, new Random(seed + 3), x, z, buffer);
        return buffer;
    }

    void join(WorldInfo info, Plan plan, int x, int z, ChunkData chunk) {
        State state = owner.state(info);
        ChunkBuffer vanilla = null;
        EdgePainter.Ground vanillaLand = null;
        if (owner.usesVanilla(plan)) {
            vanilla = ChunkBuffer.copy(chunk, owner.data);
            vanillaLand = vanillaLand(state, vanilla, owner.vanillaGround.remove(ZoneGenerator.key(x, z)), x, z);
        }
        ChunkBuffer current = owner.source(plan.bottom()).vanilla() ? vanilla : build(info, owner.source(plan.bottom()).generator(), x, z);
        EdgePainter.Ground land = current == vanilla ? vanillaLand : lidded(state.heights(plan.bottom()), EdgePainter.Ground.of(current), x, z);
        for (int edge : plan.edges()) {
            ChunkBuffer above = owner.source(edge).vanilla() ? vanilla : build(info, owner.source(edge).generator(), x, z);
            EdgePainter.Ground aboveLand = above == vanilla ? vanillaLand : lidded(state.heights[edge], EdgePainter.Ground.of(above), x, z);
            ChunkBuffer out = new ChunkBuffer(chunk.getMinHeight(), chunk.getMaxHeight(), owner.data, chunk::getBiome);
            current = state.painters[edge].join(x, z, current, land, above, aboveLand, out);
            land = EdgePainter.Ground.of(current);
        }
        for (int bz = 0; bz < 16; bz++) for (int bx = 0; bx < 16; bx++) {
            for (int y = chunk.getMinHeight(); y < chunk.getMaxHeight(); ) {
                BlockData block = current.block(bx, y, bz);
                int from = y++;
                if (vanilla == null ? Terrain.air(block.getMaterial()) : block == vanilla.block(bx, from, bz)) continue;
                while (y < chunk.getMaxHeight() && current.block(bx, y, bz) == block) y++;
                chunk.setRegion(bx, from, bz, bx + 1, y, bz + 1, block);
            }
        }
    }

    /** The ground of a land under a roof is the top of its lid, also where a sky hole opens it. */
    static EdgePainter.Ground lidded(Heights heights, EdgePainter.Ground seen, int x, int z) {
        if (!(heights instanceof RoofHeights roof)) return seen;
        for (int i = 0; i < 256; i++) {
            int top = roof.floor((x << 4) + (i & 15), (z << 4) + (i >> 4));
            seen.floor()[i] = Math.max(seen.floor()[i], top);
            seen.water()[i] = Math.max(seen.water()[i], seen.floor()[i]);
        }
        return seen;
    }

    /** The ground before carvers dug into it: measured in the noise step, or asked again if the server stopped in between. */
    EdgePainter.Ground vanillaLand(State state, ChunkBuffer vanilla, EdgePainter.Ground before, int x, int z) {
        EdgePainter.Ground land = before;
        if (land == null) {
            VanillaTerrain terrain = vanillaTerrain(state);
            land = new EdgePainter.Ground(new int[256], new int[256]);
            for (int i = 0; i < 256; i++) {
                land.floor()[i] = terrain.height((x << 4) + (i & 15), (z << 4) + (i >> 4), true);
                land.water()[i] = terrain.height((x << 4) + (i & 15), (z << 4) + (i >> 4), false);
            }
        }
        for (int i = 0; i < 256; i++) { // surface rules may build higher (badlands spires, icebergs)
            land.floor()[i] = Math.max(land.floor()[i], vanilla.floor(i & 15, i >> 4));
            land.water()[i] = Math.max(land.water()[i], land.floor()[i]);
        }
        return land;
    }

}
