package hagrid.lausitz.drt;

import java.util.Locale;
import java.util.Objects;

/**
 * Values of the runner key {@code paxStopTimes} (spec 2026-11-17 section 4.4): how long a DRT stop
 * takes for passengers. Parcel stop times (1c segment dwell, 1d freight tasks) are not part of it.
 */
public enum PaxStopTimes {
    /** The state before the key: one native stop duration of 60 s for boarding and alighting alike. */
    LEGACY("legacy"),
    /**
     * Harmann et al. (2025): {@link #BOARDING_S} for boarding and {@link #ALIGHTING_S} for
     * alighting, regression values for punctual passengers at a virtual stop; pickups and dropoffs
     * at one stop run in parallel.
     */
    HARMANN("harmann");

    /** Boarding time per stop under {@link #HARMANN}. */
    public static final double BOARDING_S = 28.0;
    /** Alighting time per stop under {@link #HARMANN}. */
    public static final double ALIGHTING_S = 18.0;

    private final String key;

    PaxStopTimes(String key) {
        this.key = key;
    }

    /** The canonical runner-key value ({@code legacy}, {@code harmann}). */
    public String key() {
        return key;
    }

    /** Case-insensitive parse of a {@code paxStopTimes} value; fails naming the allowed values. */
    public static PaxStopTimes fromKey(String raw) {
        String v = Objects.requireNonNull(raw, "paxStopTimes").trim().toLowerCase(Locale.ROOT);
        for (PaxStopTimes t : values()) {
            if (t.key.equals(v)) {
                return t;
            }
        }
        throw new IllegalArgumentException("Invalid paxStopTimes: '" + raw + "' (allowed: legacy, harmann)");
    }
}
