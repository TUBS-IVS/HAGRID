package hagrid.lausitz.shareduse;

import java.util.Locale;
import java.util.Objects;

/**
 * Values of the runner key {@code chiGateForm} (spec 2026-11-17 section 4.13 SU-01): which time loss
 * of a parcel insertion the χ-gate ({@link ChiGateInsertionCostCalculator}) compares with χ.
 */
public enum ChiGateForm {
    /**
     * The state before the key (METHODS-LOG 2.35): each leg's time loss minus the request's NOMINAL own
     * stop duration on that leg, clamped per leg at 0, then summed.
     */
    LEGS("legs"),
    /**
     * The added time of the whole insertion minus the ACTUAL change of the stop durations of every stop
     * it touches (docked, running and new stops), computed with the simulation's own stop-time
     * calculator; clamped once at 0. Fixes the "dropoff directly after pickup" branch, where MATSim books
     * the whole replaced drive on the pickup leg and the per-leg clamp then over-reads the detour.
     */
    MARGINAL("marginal");

    private final String key;

    ChiGateForm(String key) {
        this.key = key;
    }

    /** The canonical runner-key value ({@code legs}, {@code marginal}). */
    public String key() {
        return key;
    }

    /** Case-insensitive parse of a {@code chiGateForm} value; fails naming the allowed values. */
    public static ChiGateForm fromKey(String raw) {
        String v = Objects.requireNonNull(raw, "chiGateForm").trim().toLowerCase(Locale.ROOT);
        for (ChiGateForm f : values()) {
            if (f.key.equals(v)) {
                return f;
            }
        }
        throw new IllegalArgumentException("Invalid chiGateForm: '" + raw + "' (allowed: legs, marginal)");
    }
}
