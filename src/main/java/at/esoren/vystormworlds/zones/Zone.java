package at.esoren.vystormworlds.zones;

import java.util.List;
import java.util.Locale;

/**
 * One generator zone of a world: {@link Kind#AREA} = from/to on X and on Z, an axis without limits is open (a strip);
 * {@link Kind#SIDE} = everything beyond a distance in one compass direction; {@link Kind#AROUND} = from a distance to
 * the centre, optionally up to a second distance (a ring); {@link Kind#MIX} = a share of large regions strewn over
 * everything the other zones leave ({@code x1} = size of a region, {@code x2} = percent of them, 0 = an equal share). Limits may be given in either order. {@code generator} is a
 * generator reference as in worlds.yml ("" = vanilla). A zone that is not {@code on} stays in the list but makes no land.
 */
public record Zone(Kind kind, Side side, double x1, double x2, double z1, double z2, String generator, boolean on) {
    public enum Kind { AROUND, AREA, SIDE, MIX }

    public static final int MIN_REGION = 512, MAX_REGION = 100_000;

    /** Compass directions as Minecraft has them: north is toward negative Z. */
    public enum Side {
        NORTH(0, -1), EAST(1, 0), SOUTH(0, 1), WEST(-1, 0);
        final int x, z;
        Side(int x, int z) { this.x = x; this.z = z; }
        public String word() { return name().toLowerCase(Locale.ROOT); }
    }

    static final double OPEN = Double.POSITIVE_INFINITY;
    /** vanilla's world limit; numbers beyond it are typing mistakes */
    static final double LIMIT = 30_000_000;

    public Zone {
        if (x1 > x2 && kind != Kind.MIX) { double t = x1; x1 = x2; x2 = t; }
        if (z1 > z2) { double t = z1; z1 = z2; z2 = t; }
        if (Double.isNaN(x1 + x2) && !(Double.isInfinite(x1) && Double.isInfinite(x2))) throw new IllegalArgumentException("not a number");
        generator = generator == null ? "" : generator.strip();
        if ((side != null) != (kind == Kind.SIDE)) throw new IllegalArgumentException("a side belongs to a direction");
    }

    public Zone withGenerator(String next) { return new Zone(kind, side, x1, x2, z1, z2, next, on); }
    public Zone withOn(boolean next) { return new Zone(kind, side, x1, x2, z1, z2, generator, next); }

    /** Everything farther than {@code from} blocks from the centre in one direction. */
    public static Zone side(Side side, double from, String generator) {
        if (from < 0) throw new IllegalArgumentException("a distance cannot be negative");
        return new Zone(Kind.SIDE, side, from, OPEN, 0, 0, generator, true);
    }

    /** Regions about {@code size} blocks wide; {@code percent} of them belong to this generator, 0 = as many as the others get. */
    public static Zone mix(double size, double percent, String generator) {
        if (size < MIN_REGION || size > MAX_REGION) throw new IllegalArgumentException("regions are " + MIN_REGION + " to " + MAX_REGION + " blocks wide");
        if (percent < 0 || percent > 100) throw new IllegalArgumentException("a share is 1 to 100 percent");
        return new Zone(Kind.MIX, null, Math.rint(size), percent, 0, 0, generator, true);
    }

    /** Width of a region of a mix. */
    public double region() { return x1; }

    /** Percent of the regions, 0 = an equal share. */
    public double percent() { return x2; }

    Zone withRegion(double size) { return new Zone(kind, side, size, x2, z1, z2, generator, on); }

    /** {@code to} = {@link #OPEN}: everything farther out than {@code from}. */
    public static Zone around(double from, double to, String generator) {
        if (from < 0 || to < 0) throw new IllegalArgumentException("a distance cannot be negative");
        Zone zone = new Zone(Kind.AROUND, null, from, to, 0, 0, generator, true);
        if (zone.x2 - zone.x1 < 1) throw new IllegalArgumentException("from and to are the same");
        return zone;
    }

    /** Infinite limits leave that side open. */
    public static Zone area(double x1, double x2, double z1, double z2, String generator) {
        Zone zone = new Zone(Kind.AREA, null, x1, x2, z1, z2, generator, true);
        if (zone.x2 - zone.x1 < 1 || zone.z2 - zone.z1 < 1) throw new IllegalArgumentException("from and to are the same");
        if (Double.isInfinite(x1) && Double.isInfinite(x2) && Double.isInfinite(z1) && Double.isInfinite(z2)) throw new IllegalArgumentException("a zone needs a limit on x or z");
        return zone;
    }

    /** Smallest extent between two edges (infinite for a half plane or an outer region). */
    public double narrowest() { return switch (kind) {
        case AROUND -> x1 <= 0 ? 2 * x2 : x2 - x1;
        case AREA -> Math.min(x2 - x1, z2 - z1);
        case SIDE -> OPEN;
        case MIX -> x1 / 2;
    }; }

    // ------------------------------------------------------------------ text

    /**
     * {@code mix <size> [percent] <generator>}, {@code around <from> [to] <generator>}, {@code north|east|south|west <from> <generator>} or
     * {@code area [x <from> <to>] [z <from> <to>] <generator>}; numbers may end in k (10k = 10000), {@code off} in front
     * switches the zone off.
     */
    public static Zone parse(List<String> words) {
        if (words.isEmpty()) throw new IllegalArgumentException("around, area, mix, north, east, south or west?");
        String kind = words.get(0).toLowerCase(Locale.ROOT);
        if (kind.equals("off")) return parse(words.subList(1, words.size())).withOn(false);
        int i = 1;
        for (Side side : Side.values()) if (side.word().equals(kind)) {
            if (words.size() < 3) throw new IllegalArgumentException(kind + " <from> <generator>");
            return side(side, number(words.get(1)), rest(words, 2));
        }
        if (kind.equals("around")) {
            if (words.size() < 3) throw new IllegalArgumentException("around <from> [to] <generator>");
            double from = number(words.get(i++)), to = OPEN;
            if (i < words.size() - 1 && isNumber(words.get(i))) to = number(words.get(i++));
            return around(from, to, rest(words, i));
        }
        if (kind.equals("mix")) {
            if (words.size() < 3) throw new IllegalArgumentException("mix <size of a region> [percent] <generator>");
            double size = number(words.get(i++)), percent = 0;
            if (i < words.size() - 1 && isNumber(words.get(i).replaceFirst("%$", ""))) percent = number(words.get(i++).replaceFirst("%$", ""));
            return mix(size, percent, rest(words, i));
        }
        if (!kind.equals("area")) throw new IllegalArgumentException("around, area, mix, north, east, south or west, not " + words.get(0));
        double[] x = {-OPEN, OPEN}, z = {-OPEN, OPEN};
        while (i < words.size() && (words.get(i).equalsIgnoreCase("x") || words.get(i).equalsIgnoreCase("z"))) {
            if (words.size() < i + 3) throw new IllegalArgumentException(words.get(i) + " <from> <to>");
            double[] axis = words.get(i).equalsIgnoreCase("x") ? x : z;
            axis[0] = open(number(words.get(i + 1)));
            axis[1] = open(number(words.get(i + 2)));
            i += 3;
        }
        return area(x[0], x[1], z[0], z[1], rest(words, i));
    }

    private static double open(double value) { return Math.abs(value) == LIMIT ? Math.copySign(OPEN, value) : value; }

    private static String rest(List<String> words, int i) {
        if (i != words.size() - 1) throw new IllegalArgumentException("one generator at the end, for example VystormStrata:alps");
        String generator = words.get(i);
        if (isNumber(generator)) throw new IllegalArgumentException("the generator is missing after " + generator);
        return generator.equalsIgnoreCase("vanilla") ? "" : generator;
    }

    private static boolean isNumber(String text) { return text.matches("[+-]?[0-9]+(\\.[0-9]+)?[kK]?"); }

    /** A distance or coordinate, also as {@code 10k}. */
    public static double number(String text) {
        if (!isNumber(text)) throw new IllegalArgumentException("not a number: " + text);
        boolean kilo = text.toLowerCase(Locale.ROOT).endsWith("k");
        double value = Double.parseDouble(kilo ? text.substring(0, text.length() - 1) : text) * (kilo ? 1000 : 1);
        if (Math.abs(value) > LIMIT) throw new IllegalArgumentException("beyond the world limit: " + text);
        return value;
    }

    private static String plain(double value) { return value == Math.rint(value) ? Long.toString((long) value) : Double.toString(value); }

    /** The text {@link #parse} reads. */
    @Override public String toString() {
        StringBuilder text = new StringBuilder(on ? "" : "off ").append(switch (kind) { case AROUND -> "around "; case AREA -> "area"; case SIDE -> side.word() + " "; case MIX -> "mix "; });
        if (kind == Kind.SIDE) text.append(plain(x1));
        else if (kind == Kind.MIX) {
            text.append(plain(x1));
            if (x2 > 0) text.append(' ').append(plain(x2));
        }
        else if (kind == Kind.AROUND) {
            text.append(plain(x1));
            if (!Double.isInfinite(x2)) text.append(' ').append(plain(x2));
        } else {
            if (!Double.isInfinite(x1) || !Double.isInfinite(x2)) text.append(" x ").append(limit(x1)).append(' ').append(limit(x2));
            if (!Double.isInfinite(z1) || !Double.isInfinite(z2)) text.append(" z ").append(limit(z1)).append(' ').append(limit(z2));
        }
        return text.append(' ').append(generator.isEmpty() ? "vanilla" : generator).toString();
    }

    private static String limit(double value) { return plain(Double.isInfinite(value) ? Math.copySign(LIMIT, value) : value); }
}
