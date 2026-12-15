package at.esoren.vystormworlds.zones;

import java.util.ArrayList;
import java.util.List;

/**
 * Where a zone lies in its world. Compass directions share the corners between them: a place that is beyond the start
 * of two directions belongs to the one it is farther beyond, so their border is the diagonal through the point where
 * both begin. The direction that stands higher in the list carries that border ({@code rivals} are the lower ones).
 */
final class Outline {
    private static final double DIAGONAL = Math.sqrt(2);

    final Zone zone;
    private final double centerX, centerZ;
    private final List<Zone> rivals;
    private final Regions regions;

    Outline(Zone zone, double centerX, double centerZ, List<Zone> rivals) { this(zone, centerX, centerZ, rivals, null); }

    Outline(Zone zone, double centerX, double centerZ, List<Zone> rivals, Regions regions) {
        this.regions = regions;
        boolean area = zone.kind() == Zone.Kind.AREA;
        this.zone = zone;
        this.centerX = area ? 0 : centerX;
        this.centerZ = area ? 0 : centerZ;
        this.rivals = zone.kind() == Zone.Kind.SIDE ? List.copyOf(rivals) : List.of();
    }

    private static double beyond(Zone side, double x, double z) { return x * side.side().x + z * side.side().z - side.x1(); }

    /** Signed distance to the straight outline: positive inside, negative outside. */
    double distance(double worldX, double worldZ) {
        double x = worldX - centerX, z = worldZ - centerZ;
        switch (zone.kind()) {
            case AROUND -> {
                double r = Math.sqrt(x * x + z * z);
                return Math.min(r - zone.x1(), zone.x2() - r);
            }
            case MIX -> { return regions.distance(x, z); }
            case SIDE -> {
                double own = beyond(zone, x, z), nearest = own;
                for (Zone rival : rivals) nearest = Math.min(nearest, (own - beyond(rival, x, z)) / DIAGONAL);
                return nearest;
            }
            default -> {
                double dx = Math.min(x - zone.x1(), zone.x2() - x), dz = Math.min(z - zone.z1(), zone.z2() - z);
                if (dx >= 0 || dz >= 0) return Math.min(dx, dz);
                return -Math.sqrt(dx * dx + dz * dz);
            }
        }
    }

    /** A number that stays the same while the place of the zone does, whatever else is in the list. */
    long id() {
        if (regions != null) return regions.id();
        boolean area = zone.kind() == Zone.Kind.AREA;
        long id = ZoneNoise.hash(zone.kind().ordinal(), zone.side() == null ? 9 : zone.side().ordinal(), area ? 0 : (long) centerX, area ? 0 : (long) centerZ);
        for (double limit : new double[] {zone.x1(), zone.x2(), zone.z1(), zone.z2()}) id = ZoneNoise.hash(id, (long) Math.max(-1e9, Math.min(1e9, limit)), 1, 0);
        return id;
    }

    /** A point on an edge with the direction into the zone. */
    record EdgePoint(double x, double z, double nx, double nz, long id) {}

    /** Points every {@code spacing} blocks along the edges (the same for every caller), those within {@code reach} of a place. */
    List<EdgePoint> edgePoints(double worldX, double worldZ, double spacing, double reach) {
        List<EdgePoint> list = new ArrayList<>();
        double x = worldX - centerX, z = worldZ - centerZ;
        switch (zone.kind()) {
            case MIX -> { return regions.edgePoints(x, z, spacing, reach); }
            case AROUND -> {
                ring(list, zone.x1(), 1, 1, x, z, spacing, reach);
                ring(list, zone.x2(), -1, 2, x, z, spacing, reach);
            }
            case AREA -> {
                line(list, zone.x1(), 1, zone.z1(), zone.z2(), true, 1, x, z, spacing, reach);
                line(list, zone.x2(), -1, zone.z1(), zone.z2(), true, 2, x, z, spacing, reach);
                line(list, zone.z1(), 1, zone.x1(), zone.x2(), false, 3, z, x, spacing, reach);
                line(list, zone.z2(), -1, zone.x1(), zone.x2(), false, 4, z, x, spacing, reach);
            }
            case SIDE -> {
                Zone.Side side = zone.side();
                boolean alongZ = side.x != 0;
                int sign = side.x + side.z;
                line(list, sign * zone.x1(), sign, -Zone.OPEN, Zone.OPEN, alongZ, 1, alongZ ? x : z, alongZ ? z : x, spacing, reach);
                list.removeIf(p -> distance(p.x + centerX, p.z + centerZ) < -1e-6); // beyond a corner the next direction has this place
                for (Zone rival : rivals) diagonal(list, rival, x, z, spacing, reach);
            }
        }
        if (centerX == 0 && centerZ == 0) return list;
        return list.stream().map(p -> new EdgePoint(p.x + centerX, p.z + centerZ, p.nx, p.nz, p.id)).toList();
    }

    /** The border to the next direction, outward from the point where both begin. */
    private void diagonal(List<EdgePoint> list, Zone rival, double x, double z, double spacing, double reach) {
        Zone.Side a = zone.side(), b = rival.side();
        if (a.x * b.x + a.z * b.z != 0) return; // opposite directions never meet
        double cx = a.x * zone.x1() + b.x * rival.x1(), cz = a.z * zone.x1() + b.z * rival.x1();
        double ux = (a.x + b.x) / DIAGONAL, uz = (a.z + b.z) / DIAGONAL, along = (x - cx) * ux + (z - cz) * uz;
        for (long k = Math.max(0, (long) Math.floor((along - reach) / spacing)); k <= (long) Math.ceil((along + reach) / spacing); k++) {
            double u = (k + 0.5) * spacing, px = cx + u * ux, pz = cz + u * uz;
            if (Math.hypot(px - x, pz - z) <= reach) list.add(new EdgePoint(px, pz, (a.x - b.x) / DIAGONAL, (a.z - b.z) / DIAGONAL, k * 8 + 2 + b.ordinal()));
        }
    }

    private static void ring(List<EdgePoint> list, double radius, int inward, int edge, double x, double z, double spacing, double reach) {
        if (radius <= 0 || Double.isInfinite(radius) || Math.abs(Math.sqrt(x * x + z * z) - radius) > reach) return;
        long count = Math.max(1, Math.round(2 * Math.PI * radius / spacing));
        double step = 2 * Math.PI / count, at = Math.atan2(z, x);
        long middle = Math.round(at / step), span = Math.min(count / 2 + 1, (long) Math.ceil(reach / (radius * step)) + 1);
        for (long k = middle - span; k <= middle + span; k++) {
            long index = Math.floorMod(k, count);
            double angle = index * step, ex = Math.cos(angle) * radius, ez = Math.sin(angle) * radius;
            EdgePoint point = new EdgePoint(ex, ez, Math.cos(angle) * inward, Math.sin(angle) * inward, index * 8 + edge);
            if (Math.hypot(ex - x, ez - z) <= reach && !list.contains(point)) list.add(point);
        }
    }

    private static void line(List<EdgePoint> list, double at, int inward, double from, double to, boolean alongZ, int edge, double across, double along, double spacing, double reach) {
        if (Double.isInfinite(at) || Math.abs(across - at) > reach) return;
        for (long k = (long) Math.floor((along - reach) / spacing); k <= (long) Math.ceil((along + reach) / spacing); k++) {
            double u = (k + 0.5) * spacing;
            if (u < from + spacing / 4 || u > to - spacing / 4 || Math.hypot(u - along, across - at) > reach) continue;
            list.add(alongZ ? new EdgePoint(at, u, inward, 0, k * 8 + edge) : new EdgePoint(u, at, 0, inward, k * 8 + edge));
        }
    }
}
