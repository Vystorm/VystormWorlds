package at.esoren.vystormworlds;

import java.util.Locale;
import java.util.Objects;

/**
 * Which chunks a pregeneration makes, and in which order (1.25.0): rings around the centre chunk, nearest first, so
 * the land near the spawn is ready first and a stopped job leaves a closed area. The order is a pure function of the
 * index, so a job resumes with nothing but its index. An optional {@link PregenArea} (rectangle, polygon, zone edge
 * bands) skips the chunks outside it. Pure logic, no server.
 */
final class PregenPlan {
    enum Shape {
        SQUARE, CIRCLE;

        static Shape parse(String text) {
            return text != null && text.toLowerCase(Locale.ROOT).startsWith("c") ? CIRCLE : SQUARE;
        }

        String id() { return name().toLowerCase(Locale.ROOT); }
    }

    private final int centerX, centerZ, radius;
    private final Shape shape;
    private final PregenArea area;
    /** cached number of chunks of a plan with an area (counting walks every index once) */
    private long count = -1;

    /**
     * @param centerX centre chunk x
     * @param centerZ centre chunk z
     * @param radius  radius in chunks (0 = the centre chunk only)
     */
    PregenPlan(int centerX, int centerZ, int radius, Shape shape) { this(centerX, centerZ, radius, shape, null); }

    PregenPlan(int centerX, int centerZ, int radius, Shape shape, PregenArea area) {
        if (radius < 0) throw new IllegalArgumentException("radius < 0");
        this.centerX = centerX;
        this.centerZ = centerZ;
        this.radius = radius;
        this.shape = shape == null ? Shape.SQUARE : shape;
        this.area = area;
    }

    int centerX() { return centerX; }
    int centerZ() { return centerZ; }
    int radius() { return radius; }
    Shape shape() { return shape; }
    PregenArea area() { return area; }

    /** A plan from block coordinates and a radius in blocks (rounded up to whole chunks). */
    static PregenPlan ofBlocks(double centerX, double centerZ, int radiusBlocks, Shape shape) {
        return new PregenPlan((int) Math.floor(centerX) >> 4, (int) Math.floor(centerZ) >> 4, Math.max(0, (radiusBlocks + 15) >> 4), shape);
    }

    /** The smallest ring plan around a rectangle of chunks, filtered to it. */
    static PregenPlan around(PregenArea.Rect rect) {
        int cx = Math.floorDiv(rect.minX() + rect.maxX(), 2), cz = Math.floorDiv(rect.minZ() + rect.maxZ(), 2);
        int r = Math.max(Math.max(cx - rect.minX(), rect.maxX() - cx), Math.max(cz - rect.minZ(), rect.maxZ() - cz));
        return new PregenPlan(cx, cz, r, Shape.SQUARE, rect);
    }

    /** The smallest ring plan around a polygon, filtered to it. */
    static PregenPlan around(PregenArea.Polygon poly) {
        PregenArea.Rect box = PregenArea.Rect.ofBlocks(poly.minX(), poly.minZ(), poly.maxX(), poly.maxZ());
        PregenPlan p = around(box);
        return new PregenPlan(p.centerX, p.centerZ, p.radius, Shape.SQUARE, poly);
    }

    /** The same plan with another area filter. */
    PregenPlan with(PregenArea area) { return new PregenPlan(centerX, centerZ, radius, shape, area); }

    /** Number of indices (cells of the square around the centre, including those a circle or area skips). */
    long indices() {
        long side = 2L * radius + 1;
        return side * side;
    }

    /** The chunk at an index of the ring order: {@code {x, z}}. */
    int[] at(long index) {
        if (index < 0 || index >= indices()) throw new IndexOutOfBoundsException(index);
        if (index == 0) return new int[] {centerX, centerZ};
        // ring r holds the indices (2r-1)^2 .. (2r+1)^2 - 1
        int r = (int) Math.ceil((Math.sqrt(index + 1.0) - 1) / 2);
        while ((2L * r - 1) * (2L * r - 1) > index) r--;
        while ((2L * r + 1) * (2L * r + 1) <= index) r++;
        long p = index - (2L * r - 1) * (2L * r - 1);
        int side = (int) (p / (2L * r)), off = (int) (p % (2L * r));
        int dx, dz;
        switch (side) {
            case 0 -> { dx = -r + off; dz = -r; }
            case 1 -> { dx = r; dz = -r + off; }
            case 2 -> { dx = r - off; dz = r; }
            default -> { dx = -r; dz = r - off; }
        }
        return new int[] {centerX + dx, centerZ + dz};
    }

    private boolean inShape(int x, int z) {
        if (shape == Shape.SQUARE) return true;
        long dx = x - centerX, dz = z - centerZ;
        return dx * dx + dz * dz <= (long) radius * radius;
    }

    /** Whether the chunk at this index belongs to the plan. */
    boolean contains(long index) {
        if (shape == Shape.SQUARE && area == null) return true;
        int[] c = at(index);
        return inShape(c[0], c[1]) && (area == null || area.contains(c[0], c[1]));
    }

    /** Number of chunks the plan makes. */
    long chunks() {
        if (area == null) {
            if (shape == Shape.SQUARE) return indices();
            long n = 0;
            long r2 = (long) radius * radius;
            for (long dx = -radius; dx <= radius; dx++) {
                long rest = r2 - dx * dx;
                n += 2 * (long) Math.floor(Math.sqrt(rest)) + 1;
            }
            return n;
        }
        if (area instanceof PregenArea.Zones z && !z.bound()) return indices(); // not known before the world runs
        long c = count;
        if (c >= 0) return c;
        long n = 0;
        for (int x = centerX - radius; x <= centerX + radius; x++)
            for (int z = centerZ - radius; z <= centerZ + radius; z++)
                if (inShape(x, z) && area.contains(x, z)) n++;
        count = n;
        return n;
    }

    /** Forgets the cached count (after a zones area was bound). */
    void recount() { count = -1; }

    /** Chunks of the shape before an index (the chunks done when a job stands at that index). */
    long chunksBefore(long index) {
        if (shape == Shape.SQUARE && area == null) return Math.min(index, indices());
        long n = 0;
        for (long i = 0; i < Math.min(index, indices()); i++) if (contains(i)) n++;
        return n;
    }

    @Override public boolean equals(Object o) {
        return o instanceof PregenPlan p && p.centerX == centerX && p.centerZ == centerZ && p.radius == radius && p.shape == shape
                && Objects.equals(p.area == null ? null : p.area.spec(), area == null ? null : area.spec());
    }

    @Override public int hashCode() { return Objects.hash(centerX, centerZ, radius, shape, area == null ? null : area.spec()); }

    @Override public String toString() {
        return "PregenPlan[" + centerX + " " + centerZ + " r" + radius + " " + shape.id() + (area == null ? "" : " " + area.spec()) + "]";
    }
}
