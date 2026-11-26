package hagrid.lausitz.drt.fare;

import com.google.inject.Inject;
import org.matsim.api.core.v01.Coord;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.population.Person;
import org.matsim.contrib.vsp.pt.fare.ChainedPtFareCalculator;
import org.matsim.core.api.experimental.events.EventsManager;

/**
 * {@code drtFare=pt} with {@code parcelFareExempt=true} (spec 2026-11-17 KPI-04): every trip is
 * priced as by the native {@code ChainedPtAndDrtFareHandler} (same amount, purpose, transaction
 * partner and reference), parcel agents are skipped by the base class. With
 * {@code parcelFareExempt=false} this handler is not bound at all (native binding untouched).
 */
public final class PtFareParcelExemptHandler extends PureDrtTripFareHandler {

    @Inject
    PtFareParcelExemptHandler(EventsManager events, ChainedPtFareCalculator fareCalculator,
                              DrtFareSettings settings) {
        super(events, fareCalculator, settings);
    }

    @Override
    protected void chargeTrip(double time, Id<Person> person, Coord from, Coord to,
                              boolean usedDrt, boolean usedPt) {
        chargePtFare(time, person, from, to, usedDrt);
    }
}
