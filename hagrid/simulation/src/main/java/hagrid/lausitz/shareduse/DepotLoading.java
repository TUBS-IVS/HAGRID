package hagrid.lausitz.shareduse;

import java.util.Locale;
import java.util.Objects;

/**
 * Values of the runner key {@code depotLoading} (spec 2026-11-17 section 4.13 SU-03, decision 7.5 e):
 * how the depot loading of several parcel segments at ONE stop adds up.
 */
public enum DepotLoading {
    /**
     * The state before the key: MATSim's {@code ParallelStopTimeCalculator}, the stop lasts the LONGEST
     * segment's load time - "30 s per parcel, at most 600 s" then holds within a segment only.
     */
    PARALLEL("parallel"),
    /**
     * Segments load one after the other ({@link SharedUseStopTimeCalculator}): each segment adds its own
     * {@link SharedUse#depotPickupSeconds(int)} (still capped at 600 s per segment, no cap per stop);
     * passenger boarding and alighting keep running in parallel to it.
     */
    ADDITIVE("additive");

    private final String key;

    DepotLoading(String key) {
        this.key = key;
    }

    /** The canonical runner-key value ({@code parallel}, {@code additive}). */
    public String key() {
        return key;
    }

    /** Case-insensitive parse of a {@code depotLoading} value; fails naming the allowed values. */
    public static DepotLoading fromKey(String raw) {
        String v = Objects.requireNonNull(raw, "depotLoading").trim().toLowerCase(Locale.ROOT);
        for (DepotLoading d : values()) {
            if (d.key.equals(v)) {
                return d;
            }
        }
        throw new IllegalArgumentException("Invalid depotLoading: '" + raw + "' (allowed: parallel, additive)");
    }
}
