package hagrid.lausitz.drt.fare;

import hagrid.lausitz.shareduse.SharedUse;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.matsim.api.core.v01.Coord;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.events.ActivityStartEvent;
import org.matsim.api.core.v01.events.PersonMoneyEvent;
import org.matsim.api.core.v01.population.Person;
import org.matsim.contrib.vsp.pt.fare.ChainedPtFareCalculator;
import org.matsim.contrib.vsp.pt.fare.PtFareCalculator;
import org.matsim.contrib.vsp.pt.fare.PtFareHandler;
import org.matsim.core.api.experimental.events.AgentWaitingForPtEvent;
import org.matsim.core.api.experimental.events.EventsManager;
import org.matsim.core.config.groups.ScoringConfigGroup;
import org.matsim.core.router.StageActivityTypeIdentifier;
import org.matsim.drt.ChainedPtAndDrtFareHandler;
import org.matsim.pt.PtConstants;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Trip bookkeeping of the native {@link ChainedPtAndDrtFareHandler} (matsim-lausitz 2.0), with the
 * pricing left to the subclass (Lausitz v2, spec 2026-11-17 section 4.2 and KPI-04).
 *
 * <p>Per person it records the coordinate of the first and the last {@code pt interaction} /
 * {@code drt interaction} of the current trip and whether DRT and pt were used. When the trip
 * ends (the next non-stage activity starts) it calls {@link #chargeTrip}. A trip without any
 * interaction (walk, car, ...) is not charged. The fare distance is therefore stop to stop, as in
 * the native handler and the pt fare calculators.</p>
 *
 * <p>With {@code parcelFareExempt} a person whose id starts with
 * {@link SharedUse#PARCEL_PERSON_PREFIX} (1c parcel agents) is skipped before any bookkeeping:
 * no fare under any purpose, pure DRT and DRT+pt alike.</p>
 */
public abstract class PureDrtTripFareHandler implements PtFareHandler {

    private static final Logger LOG = LogManager.getLogger(PureDrtTripFareHandler.class);

    /** Native purpose of a pure pt trip (counted by the native daily cap). */
    public static final String PURPOSE_PT = "pt fare";
    /** Native purpose of any trip with a DRT leg priced like pt (counted by the daily cap). */
    public static final String PURPOSE_DRT_OR_INTERMODAL = ChainedPtAndDrtFareHandler.DRT_OR_PT_FARE;
    /** Tariff A of a pure DRT trip (outside the daily cap); revenue.py maps it verbatim. */
    public static final String PURPOSE_FARE_A = "drt fare A";
    /** Tariff B surcharge of a pure DRT trip (outside the daily cap); revenue.py maps it verbatim. */
    public static final String PURPOSE_SURCHARGE_B = "drt surcharge B";

    private static final String DRT_INTERACTION = ScoringConfigGroup.createStageActivityType("drt");

    private final EventsManager events;
    private final ChainedPtFareCalculator fareCalculator;
    protected final DrtFareSettings settings;

    private final Map<Id<Person>, Coord> departure = new HashMap<>();
    private final Map<Id<Person>, Coord> arrival = new HashMap<>();
    private final Set<Id<Person>> usedDrt = new HashSet<>();
    private final Set<Id<Person>> usedPt = new HashSet<>();

    private int pureDrtTrips;
    private int drtPtTrips;
    private int ptTrips;
    private final Set<Id<Person>> skippedParcelPersons = new HashSet<>();

    protected PureDrtTripFareHandler(EventsManager events, ChainedPtFareCalculator fareCalculator,
                                     DrtFareSettings settings) {
        this.events = Objects.requireNonNull(events, "events");
        this.fareCalculator = Objects.requireNonNull(fareCalculator, "fareCalculator");
        this.settings = Objects.requireNonNull(settings, "settings");
    }

    /**
     * Prices one finished trip that had at least one pt or drt interaction.
     *
     * @param from    coordinate of the first interaction of the trip
     * @param to      coordinate of the last interaction of the trip
     * @param usedDrt the trip had a {@code drt interaction}
     * @param usedPt  the trip had a {@code pt interaction}
     */
    protected abstract void chargeTrip(double time, Id<Person> person, Coord from, Coord to,
                                       boolean usedDrt, boolean usedPt);

    /** Whether {@code person} is a parcel agent that this run exempts from every fare. */
    final boolean isExemptParcel(Id<Person> person) {
        return settings.parcelFareExempt() && person.toString().startsWith(SharedUse.PARCEL_PERSON_PREFIX);
    }

    @Override
    public final void handleEvent(ActivityStartEvent event) {
        Id<Person> person = event.getPersonId();
        if (isExemptParcel(person)) {
            skippedParcelPersons.add(person);
            return;
        }
        String type = event.getActType();
        boolean pt = type.equals(PtConstants.TRANSIT_ACTIVITY_TYPE);
        boolean drt = type.equals(DRT_INTERACTION);
        if (pt || drt) {
            departure.computeIfAbsent(person, p -> event.getCoord());
            arrival.put(person, event.getCoord());
            if (drt) {
                usedDrt.add(person);
            }
            if (pt) {
                usedPt.add(person);
            }
        }
        if (StageActivityTypeIdentifier.isStageActivity(type) || !departure.containsKey(person)) {
            return;
        }
        boolean drtTrip = usedDrt.contains(person);
        boolean ptTrip = usedPt.contains(person);
        if (drtTrip && !ptTrip) {
            pureDrtTrips++;
        } else if (drtTrip) {
            drtPtTrips++;
        } else {
            ptTrips++;
        }
        chargeTrip(event.getTime(), person, departure.get(person), arrival.get(person), drtTrip, ptTrip);
        departure.remove(person);
        arrival.remove(person);
        usedDrt.remove(person);
        usedPt.remove(person);
    }

    /**
     * The native pricing: pt fare from the chained calculator, purpose
     * {@value #PURPOSE_DRT_OR_INTERMODAL} when the trip used DRT, else {@value #PURPOSE_PT};
     * transaction partner from the calculator, reference = person id (as the native handler).
     */
    protected final void chargePtFare(double time, Id<Person> person, Coord from, Coord to, boolean usedDrt) {
        PtFareCalculator.FareResult res = fareCalculator.calculateFare(from, to).orElseThrow();
        events.processEvent(new PersonMoneyEvent(time, person, -res.fare(),
                usedDrt ? PURPOSE_DRT_OR_INTERMODAL : PURPOSE_PT, res.transactionPartner(), person.toString()));
    }

    /** Charges {@code amountEur} (positive = the person pays) under {@code purpose}. */
    protected final void charge(double time, Id<Person> person, double amountEur, String purpose,
                                String transactionPartner) {
        events.processEvent(new PersonMoneyEvent(time, person, -amountEur, purpose, transactionPartner,
                person.toString()));
    }

    @Override
    public void handleEvent(AgentWaitingForPtEvent event) {
        // not needed (as the native handler)
    }

    @Override
    public void reset(int iteration) {
        if (pureDrtTrips + drtPtTrips + ptTrips > 0 || !skippedParcelPersons.isEmpty()) {
            LOG.info("{} (drtFare={}, parcelFareExempt={}): {} pure DRT, {} DRT+pt, {} pt trips charged;"
                            + " {} parcel persons skipped",
                    getClass().getSimpleName(), settings.tariff().key(), settings.parcelFareExempt(),
                    pureDrtTrips, drtPtTrips, ptTrips, skippedParcelPersons.size());
        }
        pureDrtTrips = 0;
        drtPtTrips = 0;
        ptTrips = 0;
        skippedParcelPersons.clear();
        departure.clear();
        arrival.clear();
        usedDrt.clear();
        usedPt.clear();
    }
}
