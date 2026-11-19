package hagrid.lausitz.drt.fare;

import com.google.inject.Inject;
import org.matsim.api.core.v01.Coord;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.population.Person;
import org.matsim.contrib.vsp.pt.fare.ChainedPtFareCalculator;
import org.matsim.core.api.experimental.events.EventsManager;
import org.matsim.core.utils.geometry.CoordUtils;

/**
 * Tariff A (Thomsen and Liedtke 2026; spec 2026-11-17 section 4.2, runner key {@code drtFare=A}).
 *
 * <p>A pure DRT trip pays {@code 3.00 EUR + 0.40 EUR/km} for the beeline beyond 7.5 km between
 * the first and the last {@code drt interaction}, nominal, under {@value #PURPOSE_FARE_A}: outside
 * the native pt daily cap, which only counts {@value #PURPOSE_PT} and
 * {@value #PURPOSE_DRT_OR_INTERMODAL}. A DRT+pt trip (rail feeder) pays the pt fare under the
 * intermodal purpose, i.e. the feeder rides inside the pt ticket; a pure pt trip pays the pt fare.
 * Logic as the 2026-11-16 spike {@code SpikeDrtFareAHandler}.</p>
 */
public final class DrtFareAHandler extends PureDrtTripFareHandler {

    static final double BASE_EUR = 3.00;
    static final double PER_KM_EUR = 0.40;
    static final double FREE_KM = 7.5;

    @Inject
    DrtFareAHandler(EventsManager events, ChainedPtFareCalculator fareCalculator, DrtFareSettings settings) {
        super(events, fareCalculator, settings);
    }

    /** Tariff A for a beeline of {@code beelineMeters} between the first and last stop. */
    static double fareA(double beelineMeters) {
        return BASE_EUR + PER_KM_EUR * Math.max(0.0, beelineMeters / 1000.0 - FREE_KM);
    }

    @Override
    protected void chargeTrip(double time, Id<Person> person, Coord from, Coord to,
                              boolean usedDrt, boolean usedPt) {
        if (usedDrt && !usedPt) {
            charge(time, person, fareA(CoordUtils.calcEuclideanDistance(from, to)), PURPOSE_FARE_A,
                    "DRT tariff A");
        } else {
            chargePtFare(time, person, from, to, usedDrt);
        }
    }
}
