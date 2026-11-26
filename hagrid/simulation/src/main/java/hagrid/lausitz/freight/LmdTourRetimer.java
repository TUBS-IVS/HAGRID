package hagrid.lausitz.freight;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.matsim.api.core.v01.Id;
import org.matsim.core.utils.misc.Time;
import org.matsim.freight.carriers.Carrier;
import org.matsim.freight.carriers.CarrierPlan;
import org.matsim.freight.carriers.CarrierVehicle;
import org.matsim.freight.carriers.CarriersUtils;
import org.matsim.freight.carriers.ScheduledTour;
import org.matsim.freight.carriers.Tour;
import org.matsim.freight.carriers.controller.CarrierTimeAndSpaceTourRouter;
import org.matsim.freight.carriers.jsprit.VRPTransportCosts;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Post-jsprit departure staggering for the Lausitz LMD baseline (root cause 2026-07-30, see
 * BACKLOG "LMD Dispatch-Stunden besser streuen"): with {@code FleetSize.INFINITE} jsprit clones
 * ONE vehicle template per provider x van type, so every clone tour inherits the identical
 * jittered start second — with only 7 region-wide carriers the departures visibly group (e.g.
 * 14 dhl tours at 07:41:32). Legacy Hannover only looks per-vehicle staggered because its 187
 * provider-x-hub carriers each draw independent jitter.
 *
 * <p>The retimer restores that per-vehicle individuality WITHOUT touching the jsprit solution:
 * each scheduled tour keeps its exact stop sequence but gets a fresh Gaussian departure draw
 * around its template's wave hour (same sigmas as {@code CarrierVehicleFactory.getTimeShift})
 * on its own vehicle copy with a wave-relative operating window. Callers re-route the plan
 * afterwards ({@code NetworkRouter.routePlan}) so leg times stay consistent with the shifted
 * departures, and then call {@link #validateAndRepair} on the re-routed plan (Task C6). Draws happen in a
 * content-sorted tour order from a per-carrier seeded RNG, so results are reproducible run-to-run.
 *
 * <p>Only vehicles following the wave-template id pattern {@code ..._h<hour>_v<copy>} (built by
 * {@link LmdCarrierBuilder#build}) are retimed; anything else (e.g. the 1d modular
 * {@code _day_v0} vehicles) passes through untouched.
 */
final class LmdTourRetimer {

    /** Wave-template vehicle id suffix, e.g. {@code dhl_ct_cep_size_m_h8_v2}. */
    private static final Pattern WAVE_TEMPLATE_ID = Pattern.compile("_h(\\d+)_v\\d+$");

    /** Absolute cap on any vehicle's operating end (Hannover parity: 21:00). */
    private static final double LATEST_VEHICLE_END = hagrid.lausitz.DeliveryDay.END_S;

    private static final Logger LOG = LogManager.getLogger(LmdTourRetimer.class);

    /** Vehicle id of a tour {@link #retime} gave its own vehicle copy, e.g. {@code dhl_ct_cep_size_m_h8_v2_t0}. */
    private static final Pattern RETIMED_ID = Pattern.compile("_h\\d+_v\\d+_t\\d+$");

    /** Repair search step (Task C6): earlier or later departures in 5-min steps. */
    static final double REPAIR_STEP_S = 300.0;

    /** Earliest departure the repair may move a tour to: the start of the delivery day, 07:30. */
    static final double EARLIEST_REPAIR_DEPARTURE = hagrid.lausitz.DeliveryDay.START_S;

    /** Floating-point slack of the violation checks, in seconds. */
    private static final double TOLERANCE_S = 1e-6;

    /**
     * Carrier attribute with the number of tours {@link #validateAndRepair} moved to a new departure; written only
     * when positive, so a run without repairs writes the same carrier file as before Task C6.
     */
    static final String REPAIRS_ATTRIBUTE = "retimerRepairs";

    /**
     * The first violation of a routed tour (see {@link #violation}); {@code durationCap} marks a route-duration-cap
     * violation, the only kind a LATER departure can repair.
     */
    private record Violation(boolean durationCap, String text) {
        @Override
        public String toString() {
            return text;
        }
    }

    private LmdTourRetimer() {}

    /**
     * Re-times every wave-template tour of {@code plan} in place: new per-tour departure, new
     * per-tour vehicle copy (registered on {@code carrier} so the written XML stays readable).
     * The planned tour duration is read from the routed legs, and the departure is clamped so
     * the tour still ends by 21:00 (relevant for the 14:00 wave).
     */
    static void retime(Carrier carrier, CarrierPlan plan, Random random, int maxRouteDurationSeconds) {
        List<ScheduledTour> tours = new ArrayList<>(plan.getScheduledTours());
        // content-based draw order, independent of jsprit's route collection order
        tours.sort(Comparator
                .comparing((ScheduledTour st) -> st.getVehicle().getId().toString())
                .thenComparing(LmdTourRetimer::firstServiceId));

        Map<Id<?>, Integer> copyCounter = new HashMap<>();
        List<ScheduledTour> retimed = new ArrayList<>(tours.size());
        for (ScheduledTour st : tours) {
            CarrierVehicle template = st.getVehicle();
            Matcher m = WAVE_TEMPLATE_ID.matcher(template.getId().toString());
            if (!m.find()) {
                retimed.add(st);
                continue;
            }
            int waveHour = Integer.parseInt(m.group(1));
            double sigmaMinutes = LmdCarrierBuilder.jitterSigmaMinutes(template.getType());
            double start = waveHour * 3600.0 + random.nextGaussian() * sigmaMinutes * 60.0;
            // keep the planned tour inside the 21:00 hard end (binds on the 14:00 wave)
            start = Math.max(0.0, Math.min(start, LATEST_VEHICLE_END - plannedDuration(st)));
            double end = Math.min(start + maxRouteDurationSeconds + 3600.0, LATEST_VEHICLE_END);

            int copy = copyCounter.merge(template.getId(), 1, Integer::sum) - 1;
            CarrierVehicle vehicle = CarrierVehicle.Builder
                    .newInstance(Id.createVehicleId(template.getId() + "_t" + copy),
                            template.getLinkId(), template.getType())
                    .setEarliestStart(start)
                    .setLatestEnd(end)
                    .build();
            CarriersUtils.addCarrierVehicle(carrier, vehicle);
            retimed.add(ScheduledTour.newInstance(st.getTour(), vehicle, start));
        }

        Collection<ScheduledTour> planTours = plan.getScheduledTours();
        planTours.clear();
        planTours.addAll(retimed);
    }

    /**
     * Validates every retimed tour of {@code plan} after the caller has re-routed the plan on {@code costs}
     * (Task C6, spec 4.10 "Retimer") and repairs violations. With time-independent jsprit costs (free flow or
     * {@link CongestedStaticTravelTime}) a shift does not change the leg times, but the waiting time until a
     * service window opens ({@code CarrierTimeAndSpaceTourRouter#route}: {@code max(arrival, tw.start)}) and so
     * the tour duration can change; the clamp in {@link #retime} only sees the duration the legs had BEFORE the
     * shift.
     *
     * <p>Checks per tour: duration (end of the depot-return leg minus departure) at most
     * {@code maxRouteDurationSeconds}, end at most {@link hagrid.lausitz.DeliveryDay#END_S} (21:00), and every
     * activity's arrival at most its window end (the window bounds the service START). A violating tour gets new
     * departures in {@link #REPAIR_STEP_S} steps, each candidate re-routed on {@code costs} and checked for all
     * three violations again; the first candidate without a violation wins and gets a rebuilt vehicle under the
     * same id (earliest start = departure, latest end = {@code min(departure + maxRoute + 3600, 21:00)}),
     * registered on {@code carrier} in place of the retimed one. The search direction follows from the violation
     * found at the shifted departure (controller ruling C6-c1). Under time-independent costs every arrival and the
     * tour end are non-decreasing in the departure with slope 0 or 1, so the duration is non-increasing:
     * <ul>
     *   <li>21:00-end and window-end violations: only an EARLIER departure can help; candidates go down to
     *       exactly {@link #EARLIEST_REPAIR_DEPARTURE} (07:30, always tried);</li>
     *   <li>route-duration-cap violations (waiting for a window that opens after the arrival, e.g. a departure
     *       drawn so early that the van waits for 07:30): an earlier departure only waits longer, only a LATER
     *       one can help; candidates go up until a candidate's re-routed tour ends after 21:00 (every later one
     *       would too).</li>
     * </ul>
     * The other direction cannot repair the respective violation, so the one searched is exhaustive.
     *
     * <p>Only retimed tours (vehicle id {@code ..._h<hour>_v<copy>_t<n>}) are checked; other tours pass untouched.
     * Without any violation nothing is changed, not even the carrier attributes (byte-identical output).
     *
     * @return the number of repaired tours; when positive it is also stored as the carrier attribute
     *         {@link #REPAIRS_ATTRIBUTE}
     * @throws IllegalStateException when no candidate in the searched direction is free of violations, naming
     *                               carrier, tour, vehicle, the searched direction, the last candidate time and
     *                               its violation
     */
    static int validateAndRepair(Carrier carrier, CarrierPlan plan, VRPTransportCosts costs,
                                 int maxRouteDurationSeconds) {
        CarrierTimeAndSpaceTourRouter router =
                new CarrierTimeAndSpaceTourRouter(costs.getRouter(), costs.getNetwork(), costs.getTravelTime());
        List<ScheduledTour> checked = new ArrayList<>(plan.getScheduledTours().size());
        int repairs = 0;
        for (ScheduledTour st : plan.getScheduledTours()) {
            if (!RETIMED_ID.matcher(st.getVehicle().getId().toString()).find()) {
                checked.add(st);
                continue;
            }
            Violation violation = violation(st, maxRouteDurationSeconds);
            if (violation == null) {
                checked.add(st);
                continue;
            }
            ScheduledTour repaired = repair(carrier, st, violation, router, maxRouteDurationSeconds);
            checked.add(repaired);
            repairs++;
        }
        if (repairs == 0) {
            return 0;
        }
        Collection<ScheduledTour> planTours = plan.getScheduledTours();
        planTours.clear();
        planTours.addAll(checked);
        carrier.getAttributes().putAttribute(REPAIRS_ATTRIBUTE, repairs);
        LOG.warn("Carrier {}: the tour retimer repaired {} shifted tour(s) (new departure after the re-route"
                + " check, see carrier attribute {})", carrier.getId(), repairs, REPAIRS_ATTRIBUTE);
        return repairs;
    }

    /**
     * Searches a feasible departure for {@code st}: later ones for a duration-cap violation, earlier ones otherwise;
     * see {@link #validateAndRepair}.
     */
    private static ScheduledTour repair(Carrier carrier, ScheduledTour st, Violation violation,
                                        CarrierTimeAndSpaceTourRouter router, int maxRouteDurationSeconds) {
        boolean later = violation.durationCap();
        double shifted = st.getDeparture();
        double candidate = shifted;
        Violation lastViolation = violation;
        while (later || candidate > EARLIEST_REPAIR_DEPARTURE) {
            candidate = later ? candidate + REPAIR_STEP_S
                    : Math.max(candidate - REPAIR_STEP_S, EARLIEST_REPAIR_DEPARTURE);
            ScheduledTour trial = ScheduledTour.newInstance(st.getTour(),
                    vehicleFor(st.getVehicle(), candidate, maxRouteDurationSeconds), candidate);
            router.route(trial);   // re-times the (shared) tour legs for this candidate
            lastViolation = violation(trial, maxRouteDurationSeconds);
            if (lastViolation == null) {
                CarriersUtils.addCarrierVehicle(carrier, trial.getVehicle());   // replaces the retimed vehicle
                LOG.info("Carrier {}, tour {} (vehicle {}): shifted departure {} violated {}; repaired to {}",
                        carrier.getId(), st.getTour().getId(), st.getVehicle().getId(), Time.writeTime(shifted),
                        violation, Time.writeTime(candidate));
                return trial;
            }
            // The tour end is non-decreasing in the departure: once it is past 21:00 every later candidate ends after
            // 21:00 too. That condition alone already ends the loop (tourEnd >= candidate); the candidate test is
            // only a defensive net (reachable just for a zero-time tour at exactly 21:00), not what termination
            // rests on (final review, C6 Minor 1).
            if (later && (tourEnd(trial) > LATEST_VEHICLE_END + TOLERANCE_S || candidate >= LATEST_VEHICLE_END)) {
                break;
            }
        }
        String searched = later
                ? "no later departure in " + (int) REPAIR_STEP_S + " s steps up to a tour end at "
                        + Time.writeTime(LATEST_VEHICLE_END) + " is feasible (an earlier one only waits longer)"
                : "no earlier departure in " + (int) REPAIR_STEP_S + " s steps down to "
                        + Time.writeTime(EARLIEST_REPAIR_DEPARTURE) + " is feasible (a later one only ends later)";
        throw new IllegalStateException("LmdTourRetimer: carrier " + carrier.getId() + ", tour "
                + st.getTour().getId() + " (vehicle " + st.getVehicle().getId() + "): the shifted departure "
                + Time.writeTime(shifted) + " violates " + violation + " after the re-route, and " + searched
                + "; last candidate " + Time.writeTime(candidate) + " violates " + lastViolation);
    }

    /** The retimed vehicle rebuilt for {@code departure}, same id, type and depot as in {@link #retime}. */
    private static CarrierVehicle vehicleFor(CarrierVehicle retimed, double departure, int maxRouteDurationSeconds) {
        return CarrierVehicle.Builder
                .newInstance(retimed.getId(), retimed.getLinkId(), retimed.getType())
                .setEarliestStart(departure)
                .setLatestEnd(Math.min(departure + maxRouteDurationSeconds + 3600.0, LATEST_VEHICLE_END))
                .build();
    }

    /**
     * The first violation of a routed tour, {@code null} if none: route duration over the cap, end after
     * 21:00, or an activity arriving after its window end. {@link #TOLERANCE_S} absorbs floating-point rounding
     * of the leg sums (the clamp in {@link #retime} can put the end exactly on 21:00).
     */
    private static Violation violation(ScheduledTour st, int maxRouteDurationSeconds) {
        double end = tourEnd(st);
        double duration = end - st.getDeparture();
        if (duration > maxRouteDurationSeconds + TOLERANCE_S) {
            return new Violation(true, "route duration " + Time.writeTime(duration) + " > cap "
                    + Time.writeTime(maxRouteDurationSeconds));
        }
        if (end > LATEST_VEHICLE_END + TOLERANCE_S) {
            return new Violation(false, "tour end " + Time.writeTime(end) + " > vehicle end "
                    + Time.writeTime(LATEST_VEHICLE_END));
        }
        for (Tour.TourElement e : st.getTour().getTourElements()) {
            if (e instanceof Tour.TourActivity act
                    && act.getExpectedArrival() > act.getTimeWindow().getEnd() + TOLERANCE_S) {
                String what = act instanceof Tour.ServiceActivity s
                        ? "service " + s.getService().getId() : act.getActivityType() + " at " + act.getLocation();
                return new Violation(false, what + " arrival " + Time.writeTime(act.getExpectedArrival())
                        + " > window end " + Time.writeTime(act.getTimeWindow().getEnd()));
            }
        }
        return null;
    }

    /** End of a routed tour: departure + transport time of the depot-return leg (the departure without legs). */
    private static double tourEnd(ScheduledTour st) {
        List<Tour.TourElement> elements = st.getTour().getTourElements();
        if (elements.isEmpty() || !(elements.get(elements.size() - 1) instanceof Tour.Leg lastLeg)) {
            return st.getDeparture();
        }
        return lastLeg.getExpectedDepartureTime() + lastLeg.getExpectedTransportTime();
    }

    /**
     * Planned tour duration read from the routed legs: the jsprit/NetworkRouter tour shape is
     * start - leg - ... - leg - end, so the last element is the depot-return leg whose expected
     * departure + transport time is the tour end. Falls back to 0 (no clamping) if the tour has
     * no routed legs.
     */
    private static double plannedDuration(ScheduledTour st) {
        // tourEnd without routed legs is the departure itself, so this is 0 there (final review, C6 Minor 5)
        return Math.max(0.0, tourEnd(st) - st.getDeparture());
    }

    /** Stable content-based sort key: id of the tour's first service activity ("" if none). */
    private static String firstServiceId(ScheduledTour st) {
        for (Tour.TourElement e : st.getTour().getTourElements()) {
            if (e instanceof Tour.ServiceActivity act) {
                return act.getService().getId().toString();
            }
        }
        return "";
    }
}
