package at.esoren.vystormworlds;

import at.esoren.vystormworlds.zones.Zone;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * What an admin typed into a zone form (screen and chest alike) and the {@code /worlds zones} words it means. Pure.
 *
 * @param number 1-based place in the list, 0 = a new zone
 * @param kind   {@code area}, {@code around}, {@code mix} or a compass direction
 * @param source generator as the picker stores it ({@code vanilla}, {@code preset:...} or a plugin name)
 * @param id     parameter for a plugin, may be empty
 * @param seen   the zone the admin saw when he opened the form, null for a new one
 * @param x1     from (area: X from), {@code x2} to; empty = open; mix: size of a region and percent, empty = an equal share
 */
record ZoneForm(int number, Zone seen, String kind, String source, String id, String x1, String x2, String z1, String z2) {
    static final String DEFAULT_DISTANCE = "10000", DEFAULT_REGION = "3000";

    static ZoneForm fresh(String kind) { return new ZoneForm(0, null, kind, "vanilla", "", kind.equals("area") ? "" : kind.equals("mix") ? DEFAULT_REGION : DEFAULT_DISTANCE, "", "", ""); }

    static ZoneForm of(int number, Zone zone) {
        GeneratorSpec spec = GeneratorSpec.parse(zone.generator());
        String source = spec.none() ? "vanilla" : spec.type() == GeneratorSpec.Type.PRESET ? spec.toString() : spec.plugin();
        return new ZoneForm(number, zone, zone.side() != null ? zone.side().word() : zone.kind().name().toLowerCase(Locale.ROOT), source,
                spec.type() == GeneratorSpec.Type.PLUGIN ? spec.id() : "", number(zone.x1()), zone.kind() == Zone.Kind.MIX && zone.percent() == 0 ? "" : number(zone.x2()), number(zone.z1()), number(zone.z2()));
    }

    static String number(double value) { return Double.isInfinite(value) ? "" : value == Math.rint(value) ? Long.toString((long) value) : Double.toString(value); }

    ZoneForm with(Map<String, ?> values) {
        return new ZoneForm(number, seen, kind, text(values, "source", source), text(values, "id", id), text(values, "x1", x1), text(values, "x2", x2), text(values, "z1", z1), text(values, "z2", z2));
    }

    private static String text(Map<String, ?> values, String key, String now) {
        Object value = values.get(key);
        return value == null ? now : value.toString().strip();
    }

    boolean area() { return kind.equals("area"); }
    boolean around() { return kind.equals("around"); }
    boolean mix() { return kind.equals("mix"); }

    /** A parameter only goes with a plugin. */
    boolean takesId() { return !source.equals("vanilla") && !source.startsWith(GeneratorSpec.PRESET_PREFIX); }

    /** The language key of what is wrong with the typed numbers, or null. */
    String problem() {
        for (String value : List.of(x1, x2, z1, z2)) {
            if (value.isEmpty()) continue;
            try { if (Zone.number(value) < 0 && !area()) return "zone-bad-number"; }
            catch (IllegalArgumentException bad) { return "zone-bad-number"; }
        }
        if (mix()) {
            try { Zone.parse(words().subList(number == 0 ? 1 : 2, words().size())); }
            catch (IllegalArgumentException bad) { return id.matches("\\S*") ? "zone-bad-mix" : "zone-bad-id"; }
        }
        if (area() && x1.isEmpty() && x2.isEmpty() && z1.isEmpty() && z2.isEmpty()) return "zone-bad-open";
        try { if (area()) Zone.parse(words().subList(number == 0 ? 1 : 2, words().size())); else if (around() && !x2.isEmpty() && Math.abs(Zone.number(x2) - Zone.number(x1.isEmpty() ? "0" : x1)) < 1) return "zone-bad-same"; }
        catch (IllegalArgumentException bad) { return "zone-bad-same"; }
        return id.matches("\\S*") ? null : "zone-bad-id";
    }

    /** The words after {@code /worlds zones WORLD}. */
    List<String> words() {
        List<String> words = new ArrayList<>(number == 0 ? List.of("add", kind) : List.of("set", Integer.toString(number), kind));
        if (area()) {
            axis(words, "x", x1, x2);
            axis(words, "z", z1, z2);
        } else {
            words.add(x1.isEmpty() ? "0" : x1);
            if ((around() || mix()) && !x2.isEmpty()) words.add(x2);
        }
        words.add(takesId() && !id.isEmpty() ? source + ":" + id : source);
        return words;
    }

    private static void axis(List<String> words, String axis, String from, String to) {
        if (from.isEmpty() && to.isEmpty()) return;
        words.add(axis);
        words.add(from.isEmpty() ? "-30000000" : from);
        words.add(to.isEmpty() ? "30000000" : to);
    }
}
