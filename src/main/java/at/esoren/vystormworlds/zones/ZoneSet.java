package at.esoren.vystormworlds.zones;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import org.bukkit.configuration.ConfigurationSection;

/**
 * The zones of one world and how their edges are joined. Where two overlap the first one in the list wins; areas always
 * stand before compass directions, which are measured (like "all around") from {@code centerX, centerZ}. The generators
 * of a mix share one pattern of regions, fill what the other zones leave, and therefore stand last.
 */
public record ZoneSet(List<Zone> zones, int width, Style style, int passEvery, int centerX, int centerZ) {
    /** ROCKS: slopes, rock steps, cliffs; SEA: a sea channel runs along every edge. */
    public enum Style { ROCKS, SEA }

    public static final int MIN_WIDTH = 32, MAX_WIDTH = 512, DEFAULT_WIDTH = 96, DEFAULT_PASS = 384, MIN_PASS = 128, MAX_PASS = 10_000;
    public static final ZoneSet NONE = new ZoneSet(List.of(), DEFAULT_WIDTH, Style.ROCKS, DEFAULT_PASS, 0, 0);
    private static final int CENTER_LIMIT = 20_000_000;

    public ZoneSet {
        zones = mixesLast(order(zones));
        centerX = Math.max(-CENTER_LIMIT, Math.min(CENTER_LIMIT, centerX));
        centerZ = Math.max(-CENTER_LIMIT, Math.min(CENTER_LIMIT, centerZ));
        width = Math.max(MIN_WIDTH, Math.min(MAX_WIDTH, width));
        passEvery = passEvery <= 0 ? 0 : Math.max(MIN_PASS, Math.min(MAX_PASS, passEvery));
    }

    public boolean isEmpty() { return zones.isEmpty(); }

    ZoneSet(List<Zone> zones, int width, Style style, int passEvery) { this(zones, width, style, passEvery, 0, 0); }

    public ZoneSet withZones(List<Zone> next) { return new ZoneSet(next, width, style, passEvery, centerX, centerZ); }
    public ZoneSet withWidth(int next) { return new ZoneSet(zones, next, style, passEvery, centerX, centerZ); }
    public ZoneSet withStyle(Style next) { return new ZoneSet(zones, width, next, passEvery, centerX, centerZ); }
    public ZoneSet withPassEvery(int next) { return new ZoneSet(zones, width, style, next, centerX, centerZ); }
    public ZoneSet withCenter(int x, int z) { return new ZoneSet(zones, width, style, passEvery, x, z); }

    /** Compass directions move behind the last area, everything else keeps its place. */
    private static List<Zone> order(List<Zone> zones) {
        List<Zone> list = new ArrayList<>(zones), sides = new ArrayList<>();
        int lastArea = -1, firstSide = -1;
        for (int i = 0; i < list.size(); i++) {
            if (list.get(i).kind() == Zone.Kind.AREA) lastArea = i;
            if (list.get(i).kind() == Zone.Kind.SIDE && firstSide < 0) firstSide = i;
        }
        if (firstSide < 0 || firstSide > lastArea) return List.copyOf(list);
        for (int i = 0; i < lastArea; i++) if (list.get(i).kind() == Zone.Kind.SIDE) sides.add(list.get(i));
        list.addAll(lastArea + 1, sides);
        for (int i = 0, gone = 0; gone < sides.size(); ) if (list.get(i).kind() == Zone.Kind.SIDE) { list.remove(i); gone++; } else i++;
        return List.copyOf(list);
    }

    private static List<Zone> mixesLast(List<Zone> zones) {
        List<Zone> list = new ArrayList<>(zones.stream().filter(z -> z.kind() != Zone.Kind.MIX).toList()), mixes = zones.stream().filter(z -> z.kind() == Zone.Kind.MIX).toList();
        for (Zone mix : mixes) list.add(mix.withRegion(mixes.getFirst().region())); // one pattern, one size
        return List.copyOf(list);
    }

    /** Gives every zone of the mix the size of regions of {@code zone}, the one that was typed last. */
    public static List<Zone> sameRegions(List<Zone> zones, Zone zone) {
        return zone.kind() != Zone.Kind.MIX ? zones : zones.stream().map(z -> z.kind() == Zone.Kind.MIX ? z.withRegion(zone.region()) : z).toList();
    }

    /** The zones that make land: without those switched off. */
    public ZoneSet active() { return withZones(zones.stream().filter(Zone::on).toList()); }

    /** The zone of a compass direction, or null. */
    public Zone side(Zone.Side side) {
        for (Zone zone : zones) if (zone.side() == side) return zone;
        return null;
    }

    /** Adds a zone; a compass direction replaces the one that is there and goes before "all around". */
    public ZoneSet plus(Zone zone) {
        List<Zone> list = new ArrayList<>(sameRegions(zones, zone));
        if (zone.kind() != Zone.Kind.SIDE) { list.add(zone); return withZones(list); }
        for (int i = 0; i < list.size(); i++) if (list.get(i).side() == zone.side()) { list.set(i, zone); return withZones(list); }
        int at = list.size();
        while (at > 0 && list.get(at - 1).kind() == Zone.Kind.AROUND) at--;
        list.add(at, zone);
        return withZones(list);
    }

    Outline outline(int index) { return outline(index, 0); }

    /** @param seed of the world: it decides where the regions of a mix lie */
    Outline outline(int index, long seed) {
        Zone zone = zones.get(index);
        if (zone.kind() == Zone.Kind.MIX) {
            List<Zone> mixes = zones.stream().filter(z -> z.on() && z.kind() == Zone.Kind.MIX).toList();
            int own = (int) zones.subList(0, index).stream().filter(z -> z.on() && z.kind() == Zone.Kind.MIX).count();
            return new Outline(zone, 0, 0, List.of(), new Regions(zone.region(), Regions.shares(mixes), own, seed));
        }
        List<Zone> lower = new ArrayList<>();
        if (zone.kind() == Zone.Kind.SIDE) for (Zone other : zones.subList(index + 1, zones.size())) if (other.on() && other.kind() == Zone.Kind.SIDE && other.side() != zone.side()) lower.add(other);
        return new Outline(zone, centerX, centerZ, lower);
    }

    // ------------------------------------------------------------------ notes for the admin

    /** {@code lower} loses land to {@code upper} (1-based numbers); {@code hidden}: nothing of it is left. */
    public record Overlap(int upper, int lower, boolean hidden) {}

    /** Which zones lie over each other. Neighbouring compass directions share their corner on purpose and are not listed. */
    public List<Overlap> overlaps() {
        List<Overlap> list = new ArrayList<>();
        for (int low = 1; low < zones.size(); low++) {
            if (!zones.get(low).on() || zones.get(low).kind() == Zone.Kind.MIX) continue; // a mix fills what is left on purpose
            List<double[]> inside = new ArrayList<>(samples(low));
            List<Integer> over = new ArrayList<>();
            for (int up = 0; up < low; up++) {
                if (!zones.get(up).on()) continue;
                Outline upper = outline(up), lower = outline(low);
                boolean sides = zones.get(up).kind() == Zone.Kind.SIDE && zones.get(low).kind() == Zone.Kind.SIDE && zones.get(up).side() != zones.get(low).side();
                boolean meets = false;
                for (double[] p : inside) meets |= upper.distance(p[0], p[1]) > 0;
                for (double[] p : samples(up)) meets |= lower.distance(p[0], p[1]) > 0;
                if (meets && !sides) over.add(up);
            }
            boolean hidden = inside.stream().allMatch(p -> over.stream().anyMatch(up -> outline(up).distance(p[0], p[1]) > 0));
            for (int up : over) list.add(new Overlap(up + 1, low + 1, hidden));
        }
        return list;
    }

    /** Places inside a zone, spread over it and close to its limits. */
    private List<double[]> samples(int index) {
        Zone zone = zones.get(index);
        Outline outline = outline(index);
        List<double[]> list = new ArrayList<>();
        double far = 5_000_000;
        if (zone.kind() == Zone.Kind.AREA) {
            double[] xs = spread(zone.x1(), zone.x2(), far), zs = spread(zone.z1(), zone.z2(), far);
            for (double x : xs) for (double z : zs) list.add(new double[] {x, z});
        } else for (double r : spread(zone.x1(), zone.x2(), far)) for (int i = 0; i < 32; i++) {
            double angle = i * Math.PI / 16 + 0.01, x = centerX + Math.cos(angle) * r, z = centerZ + Math.sin(angle) * r;
            if (zone.kind() == Zone.Kind.SIDE) { // beyond the start, from far left to far right
                double across = (i - 15.5) / 16 * 2 * far;
                x = centerX + zone.side().x * r + zone.side().z * across;
                z = centerZ + zone.side().z * r + zone.side().x * across;
            }
            if (outline.distance(x, z) > 0) list.add(new double[] {x, z});
        }
        return list;
    }

    private static double[] spread(double from, double to, double far) {
        double a = Double.isInfinite(from) ? Math.min(-far, to - far) : from, b = Double.isInfinite(to) ? Math.max(far, a + far) : to;
        double step = Math.min(1, (b - a) / 4);
        return new double[] {a + step, a + (b - a) * 0.001, a + (b - a) * 0.02, a + (b - a) * 0.25, (a + b) / 2, a + (b - a) * 0.75, b - step};
    }

    /** Zones so narrow that two transition strips meet inside them (1-based numbers). */
    public List<Integer> tooNarrow() {
        List<Integer> list = new ArrayList<>();
        for (int i = 0; i < zones.size(); i++) if (zones.get(i).on() && zones.get(i).narrowest() < 2.0 * width) list.add(i + 1);
        return list;
    }

    /** Reads {@code zones} and {@code zone-edge} of a world entry; broken lines are reported and stop the world from loading. */
    public static ZoneSet read(ConfigurationSection world, List<String> problems) {
        if (world == null || !world.contains("zones") && !world.contains("zone-edge")) return NONE;
        List<Zone> zones = new ArrayList<>();
        if (world.contains("zones") && !world.isList("zones")) problems.add("zones: expected a list");
        for (String line : world.getStringList("zones")) {
            try { zones.add(Zone.parse(Arrays.asList(line.strip().split("\\s+")))); }
            catch (IllegalArgumentException bad) { problems.add("zones: \"" + line + "\": " + bad.getMessage()); }
        }
        Style style = Style.ROCKS;
        String raw = world.getString("zone-edge.style", "rocks");
        try { style = Style.valueOf(raw.toUpperCase(Locale.ROOT)); }
        catch (IllegalArgumentException bad) { problems.add("zone-edge.style: rocks or sea, not " + raw); }
        int[] center = {0, 0};
        String text = world.getString("zone-edge.center", "0 0");
        try { center = center(Arrays.asList(text.strip().split("[\\s,]+"))); }
        catch (IllegalArgumentException bad) { problems.add("zone-edge.center: " + bad.getMessage()); }
        return new ZoneSet(zones, world.getInt("zone-edge.width", DEFAULT_WIDTH), style, world.getInt("zone-edge.pass-every", DEFAULT_PASS), center[0], center[1]);
    }

    /** Two whole numbers, X and Z. */
    public static int[] center(List<String> words) {
        if (words.size() != 2) throw new IllegalArgumentException("center X Z");
        int[] center = {(int) Zone.number(words.get(0)), (int) Zone.number(words.get(1))};
        if (Math.abs(center[0]) > CENTER_LIMIT || Math.abs(center[1]) > CENTER_LIMIT) throw new IllegalArgumentException("center at most " + CENTER_LIMIT);
        return center;
    }

    /** Writes nothing at all for a world without zones, so its entry stays byte-identical. */
    public void write(ConfigurationSection world) {
        if (equals(NONE)) return;
        world.set("zones", zones.stream().map(Zone::toString).toList());
        world.set("zone-edge.width", width);
        world.set("zone-edge.style", style.name().toLowerCase(Locale.ROOT));
        world.set("zone-edge.pass-every", passEvery);
        world.set("zone-edge.center", centerX + " " + centerZ);
    }
}
