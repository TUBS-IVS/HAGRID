package hagrid.lausitz.modular;

import java.util.Locale;
import java.util.Objects;

/**
 * Values of the runner key {@code modularDispatch} (spec 2026-11-17 section 4.8/10, audit MOD-01,
 * decision 7.5 f; Teilplan B task B10): how {@link ModularTourDispatcher} picks the vehicle for a
 * pending 1d tour and when it gives a tour up.
 */
public enum ModularDispatchMode {
    /**
     * The state before the key: ONE candidate per tour and simstep, the idle vehicle EUCLIDEAN-nearest
     * to the depot (ties by id); expiry once {@code now + chainDuration > deadlineCap}, where
     * {@code chainDuration} is the learned maximum of the routed excursion INCLUDING the approach of
     * whichever vehicle was dispatched (or the free-flow bound times
     * {@link Modular#CHAIN_BOOTSTRAP_FACTOR}); the profile learns from successful dispatches only.
     */
    LEGACY("legacy"),
    /**
     * Candidates = every idle vehicle, ordered by ROUTED approach time to the depot link (ties by
     * id), offered to the splicer in that order until one fits (fallback vehicle). The approach is
     * carried separately from the chain core: budget span, booking and urgency use
     * {@code approach of the candidate + core estimate}; the profile learns the core (without the
     * approach) from every fully routed result, accepted or refused. A tour expires only when
     * {@code now + minimumChainDurationS > deadlineCap} - not even a vehicle standing at the depot
     * right now could finish it; a tick in which every current candidate fails leaves it pending.
     */
    V2("v2");

    private final String key;

    ModularDispatchMode(String key) {
        this.key = key;
    }

    /** The canonical runner-key value ({@code legacy}, {@code v2}). */
    public String key() {
        return key;
    }

    /** Case-insensitive parse of a {@code modularDispatch} value; fails naming the allowed values. */
    public static ModularDispatchMode fromKey(String raw) {
        String v = Objects.requireNonNull(raw, "modularDispatch").trim().toLowerCase(Locale.ROOT);
        for (ModularDispatchMode m : values()) {
            if (m.key.equals(v)) {
                return m;
            }
        }
        throw new IllegalArgumentException("Invalid modularDispatch: '" + raw + "' (allowed: legacy, v2)");
    }
}
