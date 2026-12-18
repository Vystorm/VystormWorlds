package at.esoren.vystormworlds.land;

import at.esoren.vystormworlds.zones.Terrain;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import org.bukkit.Chunk;
import org.bukkit.ChunkSnapshot;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.block.data.BlockData;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.persistence.PersistentDataType;

/**
 * The join of one world whose generator was changed: which chunks are old (read once from the region files) and how a
 * new chunk next to them is moved to a natural transition. Works on chunks the server has just generated with the new
 * generator (vanilla, Large Biomes or a plugin generator), so it needs no generator of its own: once every chunk of the
 * band around the old land is done, the world needs nothing of this plugin any more.
 */
public final class LandJoin {
    static final String LAND_FILE = "old-land.bin.gz";

    private final OldLand land;
    private final JoinShape shape;
    private final NamespacedKey mark;
    public final AtomicLong shaped = new AtomicLong(), nanos = new AtomicLong(), blocks = new AtomicLong();

    private LandJoin(OldLand land, JoinShape shape, NamespacedKey mark) { this.land = land; this.shape = shape; this.mark = mark; }

    /** The old land of a world: read from {@code folder} if it was stored, else scanned from the region files and stored there. */
    public static LandJoin open(World world, File regionDir, File folder, int band, NamespacedKey mark, java.util.logging.Logger log) throws IOException {
        return open(world, regionDir, folder, band, mark, log, null);
    }

    /** @param tall the taller terrain whose peaks are brought down to the old land (1.28.0), or null for an ordinary join */
    public static LandJoin open(World world, File regionDir, File folder, int band, NamespacedKey mark, java.util.logging.Logger log, JoinShape.Tall tall) throws IOException {
        File file = new File(folder, LAND_FILE);
        OldLand land;
        if (file.isFile()) land = OldLand.read(file);
        else {
            long start = System.nanoTime();
            OldLand.Builder builder = new OldLand.Builder();
            int seen = regionDir != null && regionDir.isDirectory() ? RegionScan.scan(regionDir, builder) : 0;
            land = builder.build();
            folder.mkdirs();
            land.write(file);
            log.info("World " + world.getName() + " keeps its " + land.chunkCount() + " existing chunks (" + seen + " in " + regionDir + ", read in "
                    + (System.nanoTime() - start) / 1_000_000 + " ms); the new land next to them is joined over " + band + " blocks.");
        }
        int sea = world.getSeaLevel();
        return new LandJoin(land, new JoinShape(land, world.getSeed(), band, world.getMinHeight(), world.getMaxHeight(), sea, tall), mark);
    }

    public int oldChunks() { return land.chunkCount(); }

    /** share of vanilla terrain per place (taller-terrain joins only; default: all vanilla) */
    private volatile java.util.function.DoubleBinaryOperator vanilla = (x, z) -> 1;

    void vanillaShare(java.util.function.DoubleBinaryOperator share) { this.vanilla = share; }

    /** taller terrain faded at zone edges (1.28.0): the fade and the distance of a place to such an edge */
    private volatile TallFade fade;
    private volatile java.util.function.DoubleBinaryOperator fadeDistance;

    void zoneFade(TallFade fade, java.util.function.DoubleBinaryOperator distance) { this.fade = fade; this.fadeDistance = distance; }

    /**
     * A column near a zone edge was already brought down by the fade there: the join works from its full taller height,
     * so the land ends at the lower of both (never lowered twice). Null where the fade does not matter.
     */
    private JoinShape.Target faded(OldLand.Field field, int x, int z, int ground, int water) {
        TallFade f = fade;
        if (f == null || shape.tall == null || ground <= f.from()) return null;
        double d = fadeDistance.applyAsDouble(x + 0.5, z + 0.5);
        if (d >= f.band()) return null;
        int full = f.original(x, z, ground, d), ownWater = Math.max(ground, water);
        if (full < 0) return new JoinShape.Target(ground, ownWater, 1, true); // at its old height already
        JoinShape.Target t = shape.target(field, x, z, full, full + (ownWater - ground));
        if (t.own() || t.ground() >= ground) return new JoinShape.Target(ground, ownWater, 1, true);
        return new JoinShape.Target(t.ground(), ownWater > ground ? t.ground() + (ownWater - ground) : t.ground(), t.share(), false);
    }

    public boolean isOld(int cx, int cz) { return land.isOld(cx, cz); }

    /** Whether a chunk lies in the band (new land next to the old land). */
    public boolean inBand(int cx, int cz) { return !land.isOld(cx, cz) && !shape.far(cx, cz); }

    /** Every chunk of the band, nearest to {@code (x, z)} first. */
    public List<long[]> band(int x, int z) {
        int r = (shape.reach() >> 4) + 1;
        Set<Long> seen = new HashSet<>();
        List<long[]> list = new ArrayList<>();
        for (long k : land.outlineChunks()) {
            int ox = OldLand.keyX(k), oz = OldLand.keyZ(k);
            for (int dz = -r; dz <= r; dz++) for (int dx = -r; dx <= r; dx++) {
                int cx = ox + dx, cz = oz + dz;
                if (land.isOld(cx, cz) || !seen.add(OldLand.key(cx, cz)) || shape.far(cx, cz)) continue;
                list.add(new long[] {cx, cz});
            }
        }
        list.sort(java.util.Comparator.comparingDouble(c -> Math.hypot((c[0] << 4) + 8 - x, (c[1] << 4) + 8 - z)));
        return list;
    }

    public boolean done(Chunk chunk) { return chunk.getPersistentDataContainer().has(mark, PersistentDataType.BYTE); }

    /** the chunk is joined again by the next {@link #shape} (its land was rewritten by someone else) */
    void forget(Chunk chunk) { chunk.getPersistentDataContainer().remove(mark); }

    /** Joins one freshly generated chunk of the band to the old land (main thread); false if it had nothing to do. */
    public boolean shape(Chunk chunk) {
        int cx = chunk.getX(), cz = chunk.getZ();
        if (!inBand(cx, cz) || done(chunk)) return false;
        long start = System.nanoTime();
        World world = chunk.getWorld();
        int minY = shape.minY, maxY = shape.maxY, h = maxY - minY;
        ChunkSnapshot snap = chunk.getChunkSnapshot(false, false, false);
        // chests, hives, furnaces ... of the new chunk: their contents move with their block (read below)
        List<org.bukkit.block.BlockState> tiles = new ArrayList<>();
        Palette ids = new Palette();
        short[][] rows = new short[256][h];
        int[] ground = new int[256], water = new int[256];
        for (int lz = 0; lz < 16; lz++) for (int lx = 0; lx < 16; lx++) {
            short[] col = rows[lz << 4 | lx];
            int g = Integer.MIN_VALUE, w = Integer.MIN_VALUE;
            for (int y = maxY - 1; y >= minY; y--) {
                short id = ids.id(snap.getBlockData(lx, y, lz));
                col[y - minY] = id;
                // read now: the server creates a new chunk's block entities only when they are first asked for
                if (ids.tile(id)) tiles.add(chunk.getBlock(lx, y, lz).getState());
                if (g == Integer.MIN_VALUE) {
                    JoinShape.Kind kind = ids.kind(id);
                    if (kind == JoinShape.Kind.SOIL || kind == JoinShape.Kind.ROCK) g = y + 1;
                    else if (w == Integer.MIN_VALUE && kind == JoinShape.Kind.WATER) w = y + 1;
                }
            }
            if (g == Integer.MIN_VALUE) g = minY;
            ground[lz << 4 | lx] = g;
            water[lz << 4 | lx] = w == Integer.MIN_VALUE ? g : Math.max(g, w);
        }
        List<OldLand.Edge> edges = land.edgesNear(cx << 4, cz << 4, (cx << 4) + 15, (cz << 4) + 15, shape.reach() + 2);
        JoinShape.Target[] targets = new JoinShape.Target[256];
        for (int i = 0; i < 256; i++) {
            int x = (cx << 4) + (i & 15), z = (cz << 4) + (i >> 4);
            OldLand.Field field = OldLand.field(edges, x + 0.5, z + 0.5);
            targets[i] = faded(field, x, z, ground[i], water[i]);
            if (targets[i] == null) targets[i] = shape.target(field, x, z, ground[i], water[i]);
            if (shape.tall != null && !targets[i].own()) targets[i] = shape.share(targets[i], ground[i], water[i], vanilla.applyAsDouble(x + 0.5, z + 0.5));
        }
        long changed = 0;
        int[] shift = new int[256];
        for (int i = 0; i < 256; i++) {
            JoinShape.Target t = targets[i];
            shift[i] = t.ground() - ground[i];
            if (t.own()) continue;
            int lx = i & 15, lz = i >> 4, steep = 0;
            if (lx > 0) steep = Math.max(steep, Math.abs(targets[i - 1].ground() - t.ground()));
            if (lx < 15) steep = Math.max(steep, Math.abs(targets[i + 1].ground() - t.ground()));
            if (lz > 0) steep = Math.max(steep, Math.abs(targets[i - 16].ground() - t.ground()));
            if (lz < 15) steep = Math.max(steep, Math.abs(targets[i + 16].ground() - t.ground()));
            short[] out = shape.column(rows[i], ground[i], t, steep, ids);
            for (int y = 0; y < h; y++) {
                if (out[y] == rows[i][y]) continue;
                chunk.getBlock(lx, minY + y, lz).setBlockData(ids.data(out[y]), false);
                changed++;
            }
        }
        for (org.bukkit.block.BlockState s : tiles) {
            int i = (s.getZ() & 15) << 4 | s.getX() & 15, y = s.getY() + shift[i];
            if (shift[i] == 0 || y < minY || y >= maxY) continue;
            org.bukkit.block.Block to = chunk.getBlock(s.getX() & 15, y, s.getZ() & 15);
            if (to.getType() == s.getType()) s.copy(to.getLocation()).update(true, false);
        }
        chunk.getPersistentDataContainer().set(mark, PersistentDataType.BYTE, (byte) 1);
        // animals of the new chunk stand on its old ground: they move with it
        for (Entity e : chunk.getEntities()) {
            if (!(e instanceof LivingEntity)) continue;
            int i = (e.getLocation().getBlockZ() & 15) << 4 | e.getLocation().getBlockX() & 15;
            if (shift[i] != 0) e.teleport(e.getLocation().add(0, shift[i], 0));
        }
        blocks.addAndGet(changed);
        shaped.incrementAndGet();
        nanos.addAndGet(System.nanoTime() - start);
        return true;
    }

    /** block ids of one chunk job (index 0 = air) */
    static final class Palette implements JoinShape.Blocks {
        private final List<BlockData> data = new ArrayList<>();
        private final List<JoinShape.Kind> kinds = new ArrayList<>();
        private final Map<BlockData, Short> index = new HashMap<>();
        private final short air, water, grass, dirt, stone, andesite;

        Palette() {
            air = id(Material.AIR.createBlockData());
            water = id(Material.WATER.createBlockData());
            grass = id(Material.GRASS_BLOCK.createBlockData());
            dirt = id(Material.DIRT.createBlockData());
            stone = id(Material.STONE.createBlockData());
            andesite = id(Material.ANDESITE.createBlockData());
        }

        short id(BlockData block) {
            Short known = index.get(block);
            if (known != null) return known;
            short n = (short) data.size();
            data.add(block);
            kinds.add(kindOf(block.getMaterial()));
            index.put(block, n);
            return n;
        }

        BlockData data(short id) { return data.get(id); }

        private final Map<Short, Boolean> tile = new HashMap<>();

        /** whether the block has a block entity (chest, hive, furnace, spawner ...) */
        boolean tile(short id) {
            return tile.computeIfAbsent(id, k -> {
                if (kinds.get(k) == JoinShape.Kind.AIR) return false;
                try { return data.get(k).createBlockState() instanceof org.bukkit.block.TileState; }
                catch (RuntimeException | LinkageError unknown) { return false; }
            });
        }

        static JoinShape.Kind kindOf(Material m) {
            if (Terrain.air(m)) return JoinShape.Kind.AIR;
            if (Terrain.watery(m)) return JoinShape.Kind.WATER;
            if (Terrain.soil(m)) return JoinShape.Kind.SOIL;
            if (Terrain.rock(m) && natural(m.name())) return JoinShape.Kind.ROCK;
            return JoinShape.Kind.THING; // plants, and everything built: houses move with the ground they stand on
        }

        private static final java.util.Set<String> NATURAL = java.util.Set.of("STONE", "DEEPSLATE", "GRANITE", "DIORITE", "ANDESITE", "TUFF", "CALCITE",
                "SANDSTONE", "RED_SANDSTONE", "PACKED_ICE", "BLUE_ICE", "BASALT", "SMOOTH_BASALT", "BLACKSTONE", "NETHERRACK", "OBSIDIAN", "DRIPSTONE_BLOCK",
                "AMETHYST_BLOCK", "BUDDING_AMETHYST", "BEDROCK", "MAGMA_BLOCK", "END_STONE", "GRAVEL", "INFESTED_STONE", "INFESTED_DEEPSLATE", "SULFUR", "CINNABAR");

        /** rock as the generator makes it (not cut, polished or built) */
        static boolean natural(String name) {
            if (NATURAL.contains(name) || name.endsWith("_ORE") || name.startsWith("RAW_") && name.endsWith("_BLOCK")) return true;
            return name.endsWith("TERRACOTTA") && !name.contains("GLAZED");
        }

        @Override public JoinShape.Kind kind(short id) { return kinds.get(id); }
        @Override public boolean wetFloor(short id) { Material m = data.get(id).getMaterial(); return m == Material.CLAY || m == Material.MUD; }
        @Override public short air() { return air; }
        @Override public short water() { return water; }
        @Override public short grass() { return grass; }
        @Override public short dirt() { return dirt; }
        @Override public short stone() { return stone; }
        @Override public short andesite() { return andesite; }
    }
}
