package at.esoren.vystormworlds;

import at.esoren.vystormworlds.zones.Zone;
import at.esoren.vystormworlds.zones.ZoneSet;
import java.util.ArrayList;
import java.util.List;

/**
 * What the zone menus show of one world, in the words of the viewer's language ({@code text}). Pure: the screen
 * ({@link ZonePages}) and the chests ({@link ZoneChests}) print the same sentences.
 *
 * @param refused why this world cannot have zones ("" = it can)
 * @param waiting saved changes that apply when the world is loaded again
 * @param percent of the edges near the spawn that are worked out, -1 = nothing to wait for
 * @param joining {done, total, joined} of the join to the land the world had before its zones changed (1.26.0), or null
 */
record ZoneView(String world, ZoneSet zones, List<AdminPages.Choice> generators, String refused, String error, int players, boolean waiting, int percent, int distance, long[] joining) {
    ZoneView(String world, ZoneSet zones, List<AdminPages.Choice> generators, String refused, String error, int players, boolean waiting, int percent, int distance) {
        this(world, zones, generators, refused, error, players, waiting, percent, distance, null);
    }

    ZoneView(String world, ZoneSet zones, List<AdminPages.Choice> generators, String refused, String error, int players, boolean waiting, int percent) {
        this(world, zones, generators, refused, error, players, waiting, percent, ZonePreparation.DEFAULT_DISTANCE);
    }

    interface Text { String of(String key, Object... values); }

    static String distance(double value) { return String.format(java.util.Locale.ROOT, "%,d", Math.round(value)).replace(',', ' '); }

    /** "North, from 30 000 blocks", "X 1 000 to 5 000, Z everywhere". */
    static String place(Zone zone, Text text) {
        return switch (zone.kind()) {
            case SIDE -> text.of("zone-from", "name", text.of("zone-" + zone.side().word()), "from", distance(zone.x1()));
            case AROUND -> Double.isInfinite(zone.x2()) ? text.of("zone-from", "name", text.of("zone-around"), "from", distance(zone.x1()))
                    : text.of("zone-from-to", "name", text.of("zone-around"), "from", distance(zone.x1()), "to", distance(zone.x2()));
            case MIX -> zone.percent() > 0 ? text.of("zone-mix-text", "size", distance(zone.region()), "percent", distance(zone.percent())) : text.of("zone-mix-even", "size", distance(zone.region()));
            case AREA -> text.of("zone-area-text", "x", range(zone.x1(), zone.x2(), text), "z", range(zone.z1(), zone.z2(), text));
        };
    }

    private static String range(double from, double to, Text text) {
        if (Double.isInfinite(from) && Double.isInfinite(to)) return text.of("zone-open");
        if (Double.isInfinite(to)) return text.of("zone-above", "from", distance(from));
        if (Double.isInfinite(from)) return text.of("zone-below", "to", distance(to));
        return text.of("zone-range", "from", distance(from), "to", distance(to));
    }

    String generator(Zone zone, Text text) {
        if (zone.generator().isEmpty()) return text.of("zone-vanilla");
        for (AdminPages.Choice choice : generators) if (choice.value().equals(zone.generator())) return choice.label();
        return zone.generator();
    }

    /** Lines above the list: what is going on, then what is wrong. */
    List<String> notes(Text text) {
        List<String> lines = new ArrayList<>();
        lines.add(text.of("zone-note"));
        if (!refused.isEmpty()) lines.add(refused);
        if (!error.isEmpty()) lines.add(text.of("info-error", "error", error));
        if (waiting) lines.add(text.of("zone-waiting"));
        if (percent >= 0 && percent < 100) lines.add(text.of("zone-progress", "percent", percent, "distance", distance));
        if (joining != null) lines.add(text.of("zone-joining", "done", Math.max(0, joining[0]), "total", Math.max(0, joining[1]), "joined", joining[2]));
        if (!zones.tooNarrow().isEmpty()) lines.add(text.of("zones-narrow", "zones", zones.tooNarrow().toString(), "width", zones.width()));
        for (ZoneSet.Overlap o : zones.overlaps()) lines.add(text.of(o.hidden() ? "zones-hidden" : "zones-overlap", "upper", o.upper(), "lower", o.lower()));
        return lines;
    }
}
