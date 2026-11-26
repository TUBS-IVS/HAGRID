package hagrid.lausitz.drt.fare;

import hagrid.core.simulation.HAGRIDSimulationConfig;
import org.matsim.contrib.vsp.pt.fare.PtFareHandler;

import java.util.Locale;
import java.util.Objects;

/**
 * The fare switches of Lausitz v2 (spec 2026-11-17 section 4.2 and KPI-04): runner keys
 * {@code drtFare}, {@code drtFareBSurchargeEur} and {@code parcelFareExempt}. Bound into the
 * injector by {@code DrtConfigComposer.fareOverride} so the handlers can read it.
 *
 * @param tariff           {@code drtFare}: what a pure DRT trip pays
 * @param surchargeBEur    {@code drtFareBSurchargeEur}: tariff B surcharge per pure DRT trip
 *                         (EUR, nominal); read by tariff B only
 * @param parcelFareExempt {@code parcelFareExempt}: persons with the id prefix
 *                         {@code SharedUse.PARCEL_PERSON_PREFIX} (1c parcel agents) pay nothing
 */
public record DrtFareSettings(Tariff tariff, double surchargeBEur, boolean parcelFareExempt) {

    /** Default of {@code drtFareBSurchargeEur} (spec section 4.2 / 7). */
    public static final double DEFAULT_SURCHARGE_B_EUR = 1.00;

    /** The state before the keys: native PtAndDrtFareModule, parcel agents pay. */
    public static final DrtFareSettings NATIVE =
            new DrtFareSettings(Tariff.PT, DEFAULT_SURCHARGE_B_EUR, false);

    /** Values of the runner key {@code drtFare}. */
    public enum Tariff {
        /** DRT priced like pt (native {@code ChainedPtAndDrtFareHandler}). */
        PT("pt"),
        /** Pure DRT trips pay tariff A (Thomsen and Liedtke 2026), outside the pt daily cap. */
        A("A"),
        /** Pure DRT trips pay the pt fare (in the daily cap) plus a fixed surcharge (outside it). */
        B("B");

        private final String key;

        Tariff(String key) {
            this.key = key;
        }

        /** The canonical runner-key value ({@code pt}, {@code A}, {@code B}). */
        public String key() {
            return key;
        }

        /** Case-insensitive parse of a {@code drtFare} value; fails naming the allowed values. */
        public static Tariff fromKey(String raw) {
            String v = Objects.requireNonNull(raw, "drtFare").trim();
            for (Tariff t : values()) {
                if (t.key.toLowerCase(Locale.ROOT).equals(v.toLowerCase(Locale.ROOT))) {
                    return t;
                }
            }
            throw new IllegalArgumentException("Invalid drtFare: '" + raw + "' (allowed: pt, A, B)");
        }
    }

    public DrtFareSettings {
        Objects.requireNonNull(tariff, "tariff");
        if (!Double.isFinite(surchargeBEur) || surchargeBEur < 0) {
            throw new IllegalArgumentException("drtFareBSurchargeEur must be finite and >= 0: " + surchargeBEur);
        }
    }

    /** The settings a run config asks for. */
    public static DrtFareSettings of(HAGRIDSimulationConfig cfg) {
        return new DrtFareSettings(Tariff.fromKey(cfg.getDrtFare()), cfg.getDrtFareBSurchargeEur(),
                cfg.isParcelFareExempt());
    }

    /**
     * Whether the native binding stays untouched: tariff pt and parcels not exempt. The surcharge
     * value does not matter there (only tariff B reads it).
     */
    public boolean isNative() {
        return tariff == Tariff.PT && !parcelFareExempt;
    }

    /** The handler that replaces the native one; meaningless when {@link #isNative()}. */
    public Class<? extends PtFareHandler> handlerClass() {
        return switch (tariff) {
            case A -> DrtFareAHandler.class;
            case B -> DrtFareBHandler.class;
            case PT -> PtFareParcelExemptHandler.class;
        };
    }
}
