package hagrid.lausitz.drt.stops;

import java.util.Locale;
import java.util.Objects;

/**
 * Values of the runner key {@code drtStops} (spec 2026-11-17 sections 4.3 and 4.7): where DRT
 * passengers board and alight, and with them the access of 1c parcel agents.
 */
public enum DrtStops {
    /**
     * The state before the key: native {@code serviceAreaBased} scheme, every DRT link inside the
     * service area is a stop; passengers and parcels alike walk to the stop nearest to their
     * activity coordinate, within the default set's {@code maxWalkDistance}.
     */
    DOOR("door"),
    /**
     * Virtual stops (Harmann et al. 2022, intersection method plus bus stops plus fill) for
     * passengers, written by the preprocessing as {@code drt-stops.xml}; parcel agents ride door to
     * door on exactly the links {@code ParcelAgentGenerator} gave them, without any walk.
     */
    VIRTUAL("virtual");

    /** Placement target: no street point farther than this from the nearest virtual stop (spec 4.3). */
    public static final double PLACEMENT_TARGET_M = 150.0;
    /** {@code maxSpacingM} of {@link VirtualStopGenerator}: twice the placement target. */
    public static final double MAX_SPACING_M = 2.0 * PLACEMENT_TARGET_M;
    /** Upper bound of the yard-gate shift of a parcel door link (spec 4.7). */
    public static final double DOOR_SHIFT_MAX_M = 200.0;
    /** {@code drtPaxMaxWalkM} unset: only valid with {@link #DOOR} (today's PT-coupled radius). */
    public static final double PAX_MAX_WALK_UNSET = Double.NaN;

    private final String key;

    DrtStops(String key) {
        this.key = key;
    }

    /** The canonical runner-key value ({@code door}, {@code virtual}). */
    public String key() {
        return key;
    }

    /** Case-insensitive parse of a {@code drtStops} value; fails naming the allowed values. */
    public static DrtStops fromKey(String raw) {
        String v = Objects.requireNonNull(raw, "drtStops").trim().toLowerCase(Locale.ROOT);
        for (DrtStops s : values()) {
            if (s.key.equals(v)) {
                return s;
            }
        }
        throw new IllegalArgumentException("Invalid drtStops: '" + raw + "' (allowed: door, virtual)");
    }

    /**
     * Value check of {@code drtStops} / {@code drtPaxMaxWalkM}: {@code virtual} needs a finite radius
     * &gt; 0 (spec 4.3: largest distance of the coverage report + 50 m); {@code door} takes none, because
     * under {@code door} passengers and parcels share the one native finder whose radius stays today's
     * value (the transit router search radius, {@code LausitzDrtConfigurator.configureRailIntermodality}).
     */
    public static void checkKeys(String drtStops, double drtPaxMaxWalkM) {
        DrtStops s = fromKey(drtStops);
        if (s == VIRTUAL && !(Double.isFinite(drtPaxMaxWalkM) && drtPaxMaxWalkM > 0.0)) {
            throw new IllegalArgumentException("drtStops=virtual needs drtPaxMaxWalkM (finite, > 0; v2: largest"
                    + " distance in the stop coverage report + 50 m), got " + drtPaxMaxWalkM);
        }
        if (s == DOOR && !Double.isNaN(drtPaxMaxWalkM)) {
            throw new IllegalArgumentException("drtPaxMaxWalkM=" + drtPaxMaxWalkM + " has no effect with drtStops=door:"
                    + " passengers and parcels share the native finder there. Set drtStops=virtual or remove the key.");
        }
    }
}
