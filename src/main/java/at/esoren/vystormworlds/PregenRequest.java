package at.esoren.vystormworlds;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** The request of a start command, parsed; {@code error} is a language key. Any thread. */
record PregenRequest(int radius, Double x, Double z, PregenPlan.Shape shape, PregenArea area, boolean confirmed, String error) {
    PregenRequest(int radius, Double x, Double z, PregenPlan.Shape shape, boolean confirmed, String error) { this(radius, x, z, shape, null, confirmed, error); }

    private static PregenRequest bad(String key) { return new PregenRequest(0, null, null, PregenPlan.Shape.SQUARE, null, false, key); }

    /** {@code console}: whether {@code --yes} may stand for {@code confirm} */
    static PregenRequest parse(String[] args, int from, int defaultRadius) { return parse(args, from, defaultRadius, false); }

    static PregenRequest parse(String[] args, int from, int defaultRadius, boolean console) {
        int radius = defaultRadius;
        Double x = null, z = null;
        PregenPlan.Shape shape = PregenPlan.Shape.SQUARE;
        PregenArea area = null;
        boolean confirmed = false;
        for (int i = from; i < args.length; i++) {
            String a = args[i].toLowerCase(Locale.ROOT);
            try {
                switch (a) {
                    case "confirm" -> confirmed = true;
                    case "--yes", "-y" -> { if (console) confirmed = true; }
                    case "square", "circle" -> shape = PregenPlan.Shape.parse(a);
                    case "spawn" -> { x = null; z = null; }
                    case "center" -> {
                        if (i + 2 >= args.length) return bad("pregen-usage");
                        x = Double.parseDouble(args[++i]);
                        z = Double.parseDouble(args[++i]);
                    }
                    case "rect", "rectangle" -> {
                        if (i + 4 >= args.length) return bad("pregen-usage");
                        area = PregenArea.Rect.ofBlocks(Double.parseDouble(args[++i]), Double.parseDouble(args[++i]), Double.parseDouble(args[++i]), Double.parseDouble(args[++i]));
                    }
                    case "polygon", "poly" -> {
                        List<double[]> pts = new ArrayList<>();
                        while (i + 2 < args.length && number(args[i + 1]) && number(args[i + 2]))
                            pts.add(new double[] {Double.parseDouble(args[++i]), Double.parseDouble(args[++i])});
                        if (pts.size() < 3) return bad("pregen-polygon");
                        area = PregenArea.polygon(pts);
                    }
                    case "zones", "edges" -> {
                        int band = 64;
                        if (i + 1 < args.length && number(args[i + 1])) band = (int) Double.parseDouble(args[++i]);
                        area = new PregenArea.Zones(band);
                    }
                    default -> radius = Integer.parseInt(a.replace("_", "").replace("k", "000"));
                }
            } catch (NumberFormatException bad) {
                return bad("pregen-usage");
            }
        }
        if (radius < 0 || radius > 30_000) return bad("pregen-radius");
        return new PregenRequest(radius, x, z, shape, area, confirmed, null);
    }

    private static boolean number(String s) {
        try { Double.parseDouble(s); return true; } catch (NumberFormatException no) { return false; }
    }

    /** the plan of this request around a spawn */
    PregenPlan plan(double spawnX, double spawnZ) {
        if (area instanceof PregenArea.Rect r) return PregenPlan.around(r);
        if (area instanceof PregenArea.Polygon p) return PregenPlan.around(p);
        PregenPlan plan = PregenPlan.ofBlocks(x != null ? x : spawnX, z != null ? z : spawnZ, radius, shape);
        return area == null ? plan : plan.with(area);
    }

    /** a circle of chunks as a polygon (64 corners, in blocks) */
    static PregenArea circle(int cx, int cz, int radius) {
        List<double[]> pts = new ArrayList<>();
        double bx = cx * 16 + 8, bz = cz * 16 + 8, r = radius * 16 + 8;
        for (int i = 0; i < 64; i++) { double a = Math.PI * 2 * i / 64; pts.add(new double[] {bx + Math.cos(a) * r, bz + Math.sin(a) * r}); }
        return PregenArea.polygon(pts);
    }
}
