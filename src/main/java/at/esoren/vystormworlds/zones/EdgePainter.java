package at.esoren.vystormworlds.zones;

import static at.esoren.vystormworlds.zones.ZoneNoise.at;
import static at.esoren.vystormworlds.zones.ZoneNoise.unit;

import java.util.function.Function;
import org.bukkit.Material;
import org.bukkit.block.data.BlockData;

/** Joins two finished chunks along an {@link EdgeShape}: own ground stays as it is, pieces get the rock of both sides. */
final class EdgePainter {
    private final EdgeShape edge;
    private final long seed;
    private final Function<Material, BlockData> data;
    private final BlockData water, fall;

    EdgePainter(EdgeShape edge, long seed, Function<Material, BlockData> data, BlockData fall) {
        this.edge = edge;
        this.seed = seed;
        this.data = data;
        this.water = data.apply(Material.WATER);
        this.fall = fall;
    }

    /** Ground and water of one side, 256 columns each ({@code z << 4 | x}). */
    record Ground(int[] floor, int[] water) {
        static Ground of(ChunkBuffer buffer) {
            int[] floor = new int[256], water = new int[256];
            for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) {
                floor[z << 4 | x] = buffer.floor(x, z);
                water[z << 4 | x] = buffer.water(x, z, floor[z << 4 | x]);
            }
            return new Ground(floor, water);
        }
    }

    /** One column being painted. */
    private record Spot(EdgeShape.Column c, int wx, int wz, int x, int z, ChunkBuffer below, Ground low, ChunkBuffer above, Ground high, ChunkBuffer out) {
        int i() { return z << 4 | x; }
    }

    /** @return {@code out}, filled with the joined chunk */
    ChunkBuffer join(int chunkX, int chunkZ, ChunkBuffer below, Ground low, ChunkBuffer above, Ground high, ChunkBuffer out) {
        int x0 = chunkX << 4, z0 = chunkZ << 4, min = out.getMinHeight(), max = out.getMaxHeight();
        EdgeShape.Pieces pieces = edge.new Pieces(x0, z0, x0 + 15, z0 + 15);
        EdgeShape.Column[] columns = new EdgeShape.Column[256];
        int[] tops = new int[18 * 18];
        for (int z = -1; z <= 16; z++) for (int x = -1; x <= 16; x++) {
            int i = (z + 1) * 18 + x + 1, wx = x0 + x, wz = z0 + z;
            boolean own = x >= 0 && z >= 0 && x < 16 && z < 16;
            if (!own && (x < 0 || x > 15) && (z < 0 || z > 15)) continue; // corners are not asked for
            int k = own ? z << 4 | x : 0;
            int a = own ? low.floor[k] : (int) Math.round(edge.low.floor(wx, wz)), b = own ? high.floor[k] : (int) Math.round(edge.high.floor(wx, wz));
            int wa = own ? low.water[k] : Math.max(a, (int) edge.low.water(wx, wz)), wb = own ? high.water[k] : Math.max(b, (int) edge.high.water(wx, wz));
            EdgeShape.Column column = new EdgeShape.Column();
            boolean strip = edge.column(pieces, wx, wz, a, wa, b, wb, min + 5, max, column);
            tops[i] = strip ? top(column) : column.inZone ? b : a;
            if (own) columns[k] = strip ? column : null;
            if (own && !strip) copy(column.inZone ? above : below, out, x, z);
        }
        EdgeShape.tidy(columns, (x, z) -> beside(pieces, x0 + x, z0 + z, min, max));
        for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) {
            EdgeShape.Column c = columns[z << 4 | x];
            // a land under a roof has no canyons to fill, its sky holes and cavern are kept or closed by the wall rule
            if (c != null && edge.roofed(c.inZone, x0 + x, z0 + z) == null) canyon(c, c.inZone ? above : below, (c.inZone ? high : low).floor[z << 4 | x], x0, z0, x, z);
        }
        for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) {
            int i = (z + 1) * 18 + x + 1, k = z << 4 | x;
            if (columns[k] == null) continue;
            tops[i] = top(columns[k]);
            int lowest = Math.min(Math.min(tops[i - 1], tops[i + 1]), Math.min(tops[i - 18], tops[i + 18]));
            paint(new Spot(columns[k], x0 + x, z0 + z, x, z, below, low, above, high, out), tops[i], tops[i] - lowest);
        }
        return out;
    }

    /**
     * A canyon that is already dug when the land is joined (26.4) runs into the strip: rubble fills it there, rising
     * inward as a slope. Filled to the top right from the strip's border it would end as an upright wall.
     */
    private void canyon(EdgeShape.Column c, ChunkBuffer own, int floor, int x0, int z0, int x, int z) {
        c.dug = c.filled = Integer.MIN_VALUE;
        int real = own.floor(x, z);
        if (real >= floor - 2 || real <= own.getMinHeight()) return;
        double inside = edge.half - Math.abs(c.s);
        double slope = 1.1 * inside + Math.min(inside, 5) * at(seed + 12, (x0 + x) / 8.0, (z0 + z) / 8.0);
        c.dug = real;
        c.filled = c.path ? floor : (int) Math.min(floor, real + Math.max(0, slope));
        if (c.filled >= floor) return;
        for (int y = Math.max(c.from, c.filled); y < c.to; y++) {
            if (c.get(y) != EdgeShape.ROCK) continue;
            Material there = own.block(x, y, z).getMaterial();
            if (there != Material.LAVA) c.voxels[y - c.from] = Terrain.watery(there) ? EdgeShape.WATER : EdgeShape.AIR;
        }
    }

    private EdgeShape.Column beside(EdgeShape.Pieces pieces, int x, int z, int min, int max) {
        int a = (int) Math.round(edge.low.floor(x, z)), b = (int) Math.round(edge.high.floor(x, z));
        EdgeShape.Column column = new EdgeShape.Column();
        return edge.column(pieces, x, z, a, Math.max(a, (int) edge.low.water(x, z)), b, Math.max(b, (int) edge.high.water(x, z)), min + 5, max, column) ? column : null;
    }

    private static int top(EdgeShape.Column column) {
        for (int y = column.to - 1; y >= column.from; y--) if (column.get(y) == EdgeShape.ROCK) return y + 1;
        return column.from;
    }

    private static void copy(ChunkBuffer from, ChunkBuffer to, int x, int z) {
        for (int y = from.getMinHeight(); y < from.getMaxHeight(); y++) to.put(x, y, z, from.block(x, y, z));
    }

    private void paint(Spot p, int top, int step) {
        EdgeShape.Column c = p.c;
        ChunkBuffer own = c.inZone ? p.above : p.below;
        int floor = (c.inZone ? p.high : p.low).floor[p.i()], ownWater = (c.inZone ? p.high : p.low).water[p.i()];
        boolean seam = Math.abs(c.s) < 2.5;
        Roofed roof = edge.roofed(c.inZone, p.wx, p.wz);
        double inside = c.inZone ? c.s : -c.s, roofFloor = roof == null ? 0 : roof.walkFloor(p.wx, p.wz), roofCeiling = roof == null ? 0 : roof.ceiling(p.wx, p.wz);
        for (int y = own.getMinHeight(); y < c.from; y++) {
            BlockData block = own.block(p.x, y, p.z);
            // two cave systems meet here: no water or lava may run from one into the other
            if (seam && Terrain.fluid(block.getMaterial())) block = data.apply(y < 0 ? Material.DEEPSLATE : Material.STONE);
            if (y >= c.dug && y < c.filled) block = data.apply(rock(p, y));
            // the cavern of a land under a roof stays behind its wall
            if (roof != null && !Terrain.ground(block.getMaterial()) && !edge.hollow(c, p.wx, y, p.wz, inside, roofFloor, roofCeiling)) block = data.apply(rock(p, y));
            p.out.put(p.x, y, p.z, block);
        }
        boolean same = top == floor && !c.path && (roof == null || inside >= edge.half - 3);
        for (int y = c.from; y < c.to && same; y++) {
            byte voxel = c.get(y);
            same = voxel == (y < floor ? EdgeShape.ROCK : y < ownWater ? EdgeShape.WATER : EdgeShape.AIR);
        }
        if (same) {
            for (int y = c.from; y < own.getMaxHeight(); y++) p.out.put(p.x, y, p.z, own.block(p.x, y, p.z));
            return;
        }
        for (int y = c.from; y < c.to; y++) {
            switch (c.get(y)) {
                case EdgeShape.WATER -> p.out.put(p.x, y, p.z, water);
                case EdgeShape.FALL -> p.out.put(p.x, y, p.z, fall);
                case EdgeShape.ROCK -> {
                    BlockData block = own.block(p.x, y, p.z);
                    Material type = block.getMaterial();
                    // own rock stays; own caves stay where they cannot open the new surface or cut an overhang off
                    boolean deep = y < top - 6 && (y < Math.min(p.low.floor[p.i()], p.high.floor[p.i()]) - 4 || Math.abs(c.s) > 22);
                    boolean keep = roof != null ? y < floor && Terrain.rock(type) || edge.hollow(c, p.wx, y, p.wz, inside, roofFloor, roofCeiling)
                            : y < floor && (Terrain.rock(type) || !Terrain.ground(type) && !Terrain.fluid(type) && deep && (y < c.dug || y >= c.filled)); // never the canyon the rubble fills
                    // plants of the cavern (vines, lichen) only where their ceiling surely stays: at the inner end of the strip
                    if (keep && roof != null && inside < edge.half - 3 && !Terrain.ground(type) && !Terrain.air(type) && !Terrain.fluid(type)) block = data.apply(Material.CAVE_AIR);
                    p.out.put(p.x, y, p.z, keep ? block : data.apply(rock(p, y)));
                }
                default -> { }
            }
        }
        cover(p, top, step);
    }

    /** The topmost layer: soil of the nearer side on level ground, bare rock and scree where it is steep, never a wall of earth. */
    private void cover(Spot p, int top, int step) {
        EdgeShape.Column c = p.c;
        int y = top - 1, i = p.i();
        if (y <= c.from || c.get(y - 1) != EdgeShape.ROCK) return; // a thin ledge stays rock, loose ground would fall
        double grain = unit(seed, p.wx, p.wz, 5), patch = at(seed + 6, p.wx / 7.0, p.wz / 7.0);
        boolean zone = c.share > 0.5 + 0.35 * at(seed + 7, p.wx / 4.0, p.wz / 4.0);
        if (c.path) {
            put(p, y, grain < 0.45 ? Material.GRAVEL : grain < 0.7 ? Material.COARSE_DIRT : grain < 0.85 ? Material.COBBLESTONE : Material.ANDESITE);
            return;
        }
        if (top < c.to && c.get(top) == EdgeShape.WATER) {
            if (step <= 2) put(p, y, patch > 0.15 ? Material.GRAVEL : top > edge.sea - 8 ? Material.SAND : patch > -0.5 ? Material.STONE : Material.CLAY);
            return;
        }
        int sideFloor = (zone ? p.high : p.low).floor[i];
        boolean seabed = (zone ? p.high : p.low).water[i] > sideFloor;
        Material soil = sideFloor <= p.out.getMinHeight() ? Material.STONE : (zone ? p.above : p.below).block(p.x, sideFloor - 1, p.z).getMaterial();
        boolean shore = top <= edge.sea + 2 && (p.low.water[i] > p.low.floor[i] || p.high.water[i] > p.high.floor[i] || edge.channel);
        // a boulder or pillar that rises out of the sea is bare rock: no round patch of beach, no cap of sand from the seabed
        if ((shore || seabed) && top >= edge.sea && c.bed < edge.sea - 1.5) return;
        if (shore && step <= 1) { put(p, y, Material.SAND); put(p, y - 1, Material.SANDSTONE); return; }
        if (step >= 3 || step == 2 && patch < 0.35 || c.rocky && patch < -0.05) {
            if (step <= 2 && grain < 0.22) put(p, y, grain < 0.1 ? Material.GRAVEL : grain < 0.17 ? Material.COBBLESTONE : Material.MOSSY_COBBLESTONE);
            return;
        }
        if (!Terrain.soil(soil)) {
            if (Terrain.rock(soil)) put(p, y, soil);
            return;
        }
        if (soil == Material.DIRT || soil == Material.CLAY || soil == Material.MUD || soil == Material.DIRT_PATH) soil = Material.GRASS_BLOCK;
        if (patch < -0.62 && soil == Material.GRASS_BLOCK) soil = grain < 0.5 ? Material.COARSE_DIRT : Material.GRAVEL;
        put(p, y, soil);
        if (step == 0) put(p, y - 1, soil == Material.SAND ? Material.SANDSTONE : soil == Material.RED_SAND ? Material.RED_SANDSTONE : Material.DIRT);
    }

    private void put(Spot p, int y, Material material) { p.out.put(p.x, y, p.z, data.apply(material)); }

    private Material rock(Spot p, int y) {
        double grain = unit(ZoneNoise.hash(seed + 10, p.wx, y, p.wz));
        boolean zone = p.c.share > 0.5 + 0.4 * at(seed + 8, p.wx / 5.0, y / 4.0, p.wz / 5.0);
        int floor = (zone ? p.high : p.low).floor[p.i()];
        Material base = (zone ? p.above : p.below).block(p.x, Math.min(y, floor - 5), p.z).getMaterial();
        String name = base.name();
        if (!Terrain.rock(base) || name.endsWith("_ORE") || name.startsWith("RAW_") || name.startsWith("INFESTED") || base == Material.BEDROCK || base == Material.OBSIDIAN)
            base = y < 0 ? Material.DEEPSLATE : Material.STONE;
        // layers of rock that run along the face, broken up by single weathered blocks
        double band = at(seed + 9, p.wx / 60.0, y / 4.5, p.wz / 60.0);
        if (base == Material.STONE || base == Material.GRANITE || base == Material.DIORITE || base == Material.ANDESITE) {
            if (grain < 0.07) return Material.COBBLESTONE;
            if (band > 0.36) return grain < 0.8 ? Material.ANDESITE : Material.STONE;
            if (band < -0.42) return grain < 0.75 ? Material.TUFF : Material.ANDESITE;
            return grain > 0.93 ? Material.ANDESITE : Material.STONE;
        }
        if (base == Material.DEEPSLATE) return grain < 0.15 ? Material.COBBLED_DEEPSLATE : band < -0.4 ? Material.TUFF : Material.DEEPSLATE;
        return base;
    }
}
