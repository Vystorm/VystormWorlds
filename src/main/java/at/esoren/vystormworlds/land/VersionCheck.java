package at.esoren.vystormworlds.land;

import java.util.ArrayList;
import java.util.List;

/**
 * After a change of the game version (1.26.0): does the vanilla land of the new version still fit the land that exists?
 * The ground heights the old version left at the outline of the existing land are compared with what the new version's
 * terrain says for the same columns, without generating a chunk. Only where the difference is clear, the new land is
 * joined to the old. Pure, no server.
 */
public final class VersionCheck {
    private VersionCheck() {}

    /** the heights of the new version's land; {@code vanilla} false where the land is not vanilla (a plugin zone) */
    public interface Sampler {
        boolean vanilla(int x, int z);
        /** first free y above the ground (below water) */
        int ground(int x, int z);
    }

    /** at most this many outline columns are compared (spread over the whole outline) */
    static final int SAMPLES = 600;
    /** fewer compared columns than this: nothing to tell */
    static final int MIN_SAMPLES = 24;
    /** a column counts as different beyond this many blocks */
    static final int FAR = 8;

    /**
     * @param compared  columns compared
     * @param median    middle absolute difference in blocks
     * @param farShare  share of the compared columns that differ by more than {@link #FAR} blocks
     * @param changed   whether the new land should be joined
     */
    public record Result(int compared, double median, double farShare, boolean changed) {
        public String describe() {
            return String.format(java.util.Locale.ROOT, "%d border columns compared, middle difference %.1f blocks, %.0f %% differ by more than %d blocks",
                    compared, median, farShare * 100, FAR);
        }
    }

    /**
     * @param threshold middle difference (blocks) from which the land counts as changed; a quarter of the columns
     *                  differing by more than {@link #FAR} blocks counts as changed too
     */
    static Result compare(OldLand land, Sampler sampler, double threshold) {
        List<OldLand.Edge> edges = spread(land, SAMPLES * 4);
        List<Integer> diffs = new ArrayList<>();
        for (OldLand.Edge e : edges) {
            if (diffs.size() >= SAMPLES) break;
            if (!e.known() || !sampler.vanilla(e.x(), e.z())) continue;
            diffs.add(Math.abs(sampler.ground(e.x(), e.z()) - e.ground()));
        }
        if (diffs.size() < MIN_SAMPLES) return new Result(diffs.size(), Double.NaN, 0, false);
        diffs.sort(null);
        int n = diffs.size();
        double median = n % 2 == 1 ? diffs.get(n / 2) : (diffs.get(n / 2 - 1) + diffs.get(n / 2)) / 2.0;
        long far = diffs.stream().filter(d -> d > FAR).count();
        double share = (double) far / n;
        return new Result(n, median, share, median >= threshold || share >= 0.25);
    }

    /** about {@code limit} outline columns, evenly picked from every part of the outline */
    static List<OldLand.Edge> spread(OldLand land, int limit) {
        List<OldLand.Edge> all = land.allEdges();
        if (all.size() <= limit) return all;
        List<OldLand.Edge> out = new ArrayList<>(limit);
        double step = (double) all.size() / limit;
        for (int i = 0; i < limit; i++) out.add(all.get((int) (i * step)));
        return out;
    }
}
