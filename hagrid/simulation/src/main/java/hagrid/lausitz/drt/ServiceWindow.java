package hagrid.lausitz.drt;

import hagrid.core.HagridConfig;
import hagrid.core.simulation.HAGRIDSimulationConfig;
import hagrid.lausitz.DeliveryDay;

import java.nio.file.Path;

/**
 * The DRT operating window (spec 2026-11-17 section 7.2; runner keys {@code drtRequestOpen} /
 * {@code drtLastPickup}). Three times kept apart:
 * <ul>
 *   <li>{@code requestOpen}: the first departure a request may have (fleet {@code t_0});</li>
 *   <li>{@code lastPickup}: the last departure a request may have and the latest pickup any request
 *       gets planned for - a planning limit, not a boarding lock: a pickup that congestion pushes
 *       past it after acceptance is still performed and counted ({@link ServiceWindowStats});</li>
 *   <li>{@code vehicleServiceEnd}: the fleet's {@code t_1}, {@code lastPickup + maxJourneyBound +
 *       returnReserve}. MATSim derives insertion slack from the service end, so an end of 23:00
 *       would forbid a 22:59 pickup that arrives at 23:20; the reserve then still lets the last
 *       relocation home arrive strictly before it ({@link ReturnReserveCalculator}).</li>
 * </ul>
 * {@code homingStart} is when idle vehicles are sent to their own depot ({@link DepotHomingStrategy}).
 *
 * <p><b>Off state.</b> {@code drtLastPickup} at its default {@link #DAY_END_S} switches the window
 * off: {@link #OFF} = {@code (0, 86400, 86400, 81000)}, the service times and the homing start of
 * every run before the keys, and no bound or reserve is computed.
 */
public record ServiceWindow(double requestOpen, double lastPickup, double vehicleServiceEnd, double homingStart) {

    /** End of the simulated day; {@code drtLastPickup} at this value = window off (the default). */
    public static final double DAY_END_S = DrtConfigComposer.SERVICE_END_S;

    /** The state before the keys: service 00-24 h, homing from 22:30 (DrtConfigComposer). */
    public static final ServiceWindow OFF = new ServiceWindow(0.0, DAY_END_S,
            DrtConfigComposer.SERVICE_END_S, DrtConfigComposer.HOMING_START_S);

    /** The v2 target window (spec 7.2, my setting): requests from 05:00 ... */
    public static final double V2_REQUEST_OPEN_S = 5 * 3600.0;
    /** ... last pickup 23:00. */
    public static final double V2_LAST_PICKUP_S = 23 * 3600.0;

    /** The two preprocessed terms of {@code vehicleServiceEnd}; written to the inputs fingerprint. */
    public record Bounds(double maxJourneyBoundS, double returnReserveS) {
        public Bounds {
            if (!(maxJourneyBoundS >= 0.0) || !Double.isFinite(maxJourneyBoundS)
                    || !(returnReserveS > 0.0) || !Double.isFinite(returnReserveS)) {
                throw new IllegalArgumentException("service window bounds must be finite, journey bound >= 0"
                        + " and reserve > 0: " + maxJourneyBoundS + ", " + returnReserveS);
            }
        }
    }

    /** Whether a window is set ({@code drtLastPickup} below {@link #DAY_END_S}). */
    public static boolean isOn(double lastPickup) {
        return lastPickup < DAY_END_S;
    }

    public boolean isOn() {
        return isOn(lastPickup);
    }

    /**
     * Value check of the keys, also used by the parser: {@code 0 <= requestOpen < lastPickup <= 86400}, both
     * finite; {@code requestOpen} needs the window on (a set opening with the window off would be
     * recorded but have no effect). For the arms that carry parcels on the DRT fleet (1c, 1d) the
     * delivery day {@link DeliveryDay} has to lie inside the window, or parcel requests would be
     * rejected by the window.
     *
     * @param concept the run concept, or {@code null} to skip the parcel-window check
     */
    public static void checkKeys(String concept, double requestOpen, double lastPickup) {
        if (!Double.isFinite(requestOpen) || !Double.isFinite(lastPickup)) {
            throw new IllegalArgumentException("drtRequestOpen / drtLastPickup must be finite: "
                    + requestOpen + " / " + lastPickup);
        }
        if (requestOpen < 0.0 || lastPickup > DAY_END_S || requestOpen >= lastPickup) {
            throw new IllegalArgumentException("need 0 <= drtRequestOpen < drtLastPickup <= " + DAY_END_S
                    + ": drtRequestOpen=" + requestOpen + ", drtLastPickup=" + lastPickup);
        }
        if (!isOn(lastPickup) && requestOpen != 0.0) {
            throw new IllegalArgumentException("drtRequestOpen=" + requestOpen + " has no effect while"
                    + " drtLastPickup is " + DAY_END_S + " (window off). Set drtLastPickup too.");
        }
        if (concept != null && isOn(lastPickup) && carriesParcelsOnTheFleet(concept)
                && (requestOpen > DeliveryDay.START_S || lastPickup < DeliveryDay.END_S)) {
            throw new IllegalArgumentException("the DRT window [" + requestOpen + ", " + lastPickup
                    + "] does not cover the delivery day [" + DeliveryDay.START_S + ", " + DeliveryDay.END_S
                    + "] of concept '" + concept + "': its parcel requests would be rejected by the window");
        }
    }

    private static boolean carriesParcelsOnTheFleet(String concept) {
        try {
            HagridConfig.Scenario s = HagridConfig.Scenario.valueOf(concept.toUpperCase());
            return s == HagridConfig.Scenario.DRT_SHAREDUSE || s == HagridConfig.Scenario.DRT_MODULAR;
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }

    /**
     * The window of {@code cfg} with the preprocessed bound and reserve. Off ({@code drtLastPickup}
     * default): {@link #OFF} exactly, the formula is not applied.
     */
    public static ServiceWindow of(HAGRIDSimulationConfig cfg, double maxJourneyBoundS, double returnReserveS) {
        return of(cfg.getDrtRequestOpenS(), cfg.getDrtLastPickupS(), maxJourneyBoundS, returnReserveS);
    }

    /** As {@link #of(HAGRIDSimulationConfig, double, double)} from the two key values. */
    public static ServiceWindow of(double requestOpen, double lastPickup, double maxJourneyBoundS,
                                   double returnReserveS) {
        checkKeys(null, requestOpen, lastPickup);
        if (!isOn(lastPickup)) {
            return OFF;
        }
        Bounds b = new Bounds(maxJourneyBoundS, returnReserveS);
        return new ServiceWindow(requestOpen, lastPickup,
                lastPickup + b.maxJourneyBoundS() + b.returnReserveS(), lastPickup);
    }

    /**
     * The window a run uses: {@link #OFF} when the keys are off (nothing is read), otherwise rebuilt
     * from the bound and reserve that {@link LausitzDrtPreprocessor} wrote into the inputs
     * fingerprint - the same values the fleet file's {@code t_1} was written from. The fingerprint has
     * been checked against {@code cfg} by {@code validateInputFiles} before.
     *
     * @throws IllegalStateException when the window is on and the fingerprint lacks the values
     */
    public static ServiceWindow forRun(HAGRIDSimulationConfig cfg) {
        if (!isOn(cfg.getDrtLastPickupS())) {
            return OFF;
        }
        Bounds b = boundsForRun(cfg);
        return of(cfg, b.maxJourneyBoundS(), b.returnReserveS());
    }

    /** The preprocessed bound and reserve of a run with the window on (from the inputs fingerprint). */
    public static Bounds boundsForRun(HAGRIDSimulationConfig cfg) {
        Path fp = Path.of(cfg.getDrtInputsFingerprint());
        return DrtInputsFingerprint.storedBounds(fp).orElseThrow(() -> new IllegalStateException(
                "drtLastPickup=" + cfg.getDrtLastPickupS() + " is set but the DRT inputs fingerprint " + fp
                        + " holds no service-window bounds. Re-run PrepareLausitzDrtInputs for '"
                        + cfg.getRunId() + "'."));
    }

    /** Whether a departure at {@code time} may be served: {@code requestOpen <= time <= lastPickup}. */
    public boolean admits(double time) {
        return time >= requestOpen && time <= lastPickup;
    }
}
