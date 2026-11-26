package hagrid.lausitz.drt.fare;

import com.google.inject.Inject;
import org.matsim.api.core.v01.Coord;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.population.Person;
import org.matsim.contrib.vsp.pt.fare.ChainedPtFareCalculator;
import org.matsim.core.api.experimental.events.EventsManager;

/**
 * Tariff B, a sensitivity (spec 2026-11-17 section 4.2, runner keys {@code drtFare=B} and
 * {@code drtFareBSurchargeEur}, default 1.00 EUR).
 *
 * <p>A pure DRT trip pays the pt fare under {@value #PURPOSE_DRT_OR_INTERMODAL}, so it enters the
 * native pt daily cap, <b>plus</b> the surcharge under {@value #PURPOSE_SURCHARGE_B}, which the cap
 * does not count (it is never refunded). DRT+pt and pure pt trips pay the pt fare as natively.</p>
 */
public final class DrtFareBHandler extends PureDrtTripFareHandler {

    @Inject
    DrtFareBHandler(EventsManager events, ChainedPtFareCalculator fareCalculator, DrtFareSettings settings) {
        super(events, fareCalculator, settings);
    }

    @Override
    protected void chargeTrip(double time, Id<Person> person, Coord from, Coord to,
                              boolean usedDrt, boolean usedPt) {
        chargePtFare(time, person, from, to, usedDrt);
        if (usedDrt && !usedPt) {
            charge(time, person, settings.surchargeBEur(), PURPOSE_SURCHARGE_B, "DRT tariff B surcharge");
        }
    }
}
