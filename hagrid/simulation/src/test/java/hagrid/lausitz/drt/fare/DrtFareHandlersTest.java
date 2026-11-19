package hagrid.lausitz.drt.fare;

import com.google.inject.Guice;
import hagrid.lausitz.shareduse.SharedUse;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.matsim.api.core.v01.Coord;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.events.ActivityStartEvent;
import org.matsim.api.core.v01.events.PersonMoneyEvent;
import org.matsim.api.core.v01.events.handler.PersonMoneyEventHandler;
import org.matsim.api.core.v01.network.Link;
import org.matsim.contrib.vsp.pt.fare.ChainedPtFareCalculator;
import org.matsim.contrib.vsp.pt.fare.PtFareCalculator;
import org.matsim.contrib.vsp.pt.fare.PtFareHandler;
import org.matsim.core.api.experimental.events.EventsManager;
import org.matsim.core.config.groups.QSimConfigGroup;
import org.matsim.core.events.EventsUtils;
import org.matsim.drt.ChainedPtAndDrtFareHandler;
import org.matsim.drt.PtAndDrtFareUpperBoundHandler;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

/**
 * Fare handlers of Lausitz v2 (spec 2026-11-17 section 4.2, KPI-04): tariff A and B for pure DRT
 * trips, the pt fare for trips with a pt leg, and parcel agents of 1c fare-exempt.
 */
@DisplayName("DRT fare handlers (tariff A/B, parcel exemption)")
class DrtFareHandlersTest {

    private static final Id<Link> L = Id.createLinkId("l");
    private static final String PT = "pt interaction";
    private static final String DRT = "drt interaction";
    private static final double PT_FARE = 2.60;
    private static final String PT_PARTNER = "VVO Tarifzone 20";

    /** pt calculator stub: a flat 2.60 and every (from, to) it was asked for. */
    static final class FlatPtFare extends ChainedPtFareCalculator {
        final List<Coord[]> asked = new ArrayList<>();

        @Override
        public Optional<PtFareCalculator.FareResult> calculateFare(Coord from, Coord to) {
            asked.add(new Coord[]{from, to});
            return Optional.of(new PtFareCalculator.FareResult(PT_FARE, PT_PARTNER));
        }
    }

    /** One handler under test plus the money events it emitted. */
    static final class Rig {
        final EventsManager events = EventsUtils.createEventsManager();
        final List<PersonMoneyEvent> money = new ArrayList<>();
        final FlatPtFare pt = new FlatPtFare();
        final PtFareHandler handler;

        Rig(DrtFareSettings settings) {
            events.addHandler((PersonMoneyEventHandler) money::add);
            handler = switch (settings.tariff()) {
                case A -> new DrtFareAHandler(events, pt, settings);
                case B -> new DrtFareBHandler(events, pt, settings);
                case PT -> new PtFareParcelExemptHandler(events, pt, settings);
            };
        }

        Rig act(double t, String person, String type, double x) {
            handler.handleEvent(new ActivityStartEvent(t, Id.createPersonId(person), L, null, type,
                    new Coord(x, 0.0)));
            return this;
        }

        /** home - [interactions] - work, all on the x axis. */
        Rig trip(String person, double homeX, double workX, Object... interactions) {
            act(0, person, "home", homeX);
            for (int i = 0; i < interactions.length; i += 2) {
                act(10 + i, person, (String) interactions[i], (Double) interactions[i + 1]);
            }
            return act(100, person, "work", workX);
        }

        List<PersonMoneyEvent> of(String person) {
            return money.stream().filter(m -> m.getPersonId().toString().equals(person)).toList();
        }
    }

    private static DrtFareSettings fare(DrtFareSettings.Tariff t) {
        return new DrtFareSettings(t, 1.00, false);
    }

    @Test
    @DisplayName("fareA: 3.00 up to 7.5 km beeline, +0.40 EUR per km beyond")
    void fareAFormula() {
        assertThat(DrtFareAHandler.fareA(0.0)).isEqualTo(3.0, within(1e-12));
        assertThat(DrtFareAHandler.fareA(7500.0)).isEqualTo(3.0, within(1e-12));
        assertThat(DrtFareAHandler.fareA(10000.0)).isEqualTo(4.0, within(1e-12));
    }

    @Test
    @DisplayName("A: a pure DRT trip pays fare A under 'drt fare A', the pt calculator is not asked")
    void pureDrtPaysFareA() {
        Rig r = new Rig(fare(DrtFareSettings.Tariff.A));
        r.trip("short", 0, 3000, DRT, 0.0, DRT, 3000.0);
        r.trip("long", 0, 12000, DRT, 0.0, DRT, 12000.0);

        assertThat(r.money).hasSize(2);
        assertThat(r.of("short")).singleElement().satisfies(m -> {
            assertThat(m.getAmount()).isEqualTo(-3.0, within(1e-12));
            assertThat(m.getPurpose()).isEqualTo("drt fare A");
        });
        assertThat(r.of("long")).singleElement().satisfies(m -> {
            assertThat(m.getAmount()).isEqualTo(-(3.0 + 0.40 * 4.5), within(1e-12));
            assertThat(m.getPurpose()).isEqualTo("drt fare A");
        });
        assertThat(r.pt.asked).isEmpty();
    }

    @Test
    @DisplayName("A: a DRT+pt trip (rail feeder) keeps the pt fare under the native intermodal purpose")
    void intermodalKeepsPtFareUnderIntermodalPurpose() {
        Rig r = new Rig(fare(DrtFareSettings.Tariff.A));
        r.trip("p", 0, 30000, DRT, 0.0, DRT, 2000.0, PT, 2000.0, PT, 30000.0);

        assertThat(r.money).singleElement().satisfies(m -> {
            assertThat(m.getAmount()).isEqualTo(-PT_FARE, within(1e-12));
            assertThat(m.getPurpose()).isEqualTo("drt or drt-pt intermodal fare")
                    .isEqualTo(ChainedPtAndDrtFareHandler.DRT_OR_PT_FARE);
            assertThat(m.getTransactionPartner()).isEqualTo(PT_PARTNER);
        });
        // from the first to the last interaction, as the native handler
        assertThat(r.pt.asked).singleElement().satisfies(c -> {
            assertThat(c[0].getX()).isEqualTo(0.0);
            assertThat(c[1].getX()).isEqualTo(30000.0);
        });
    }

    @Test
    @DisplayName("A and B: a pure pt trip pays the pt fare under 'pt fare'")
    void purePtPaysPtFare() {
        for (DrtFareSettings.Tariff t : List.of(DrtFareSettings.Tariff.A, DrtFareSettings.Tariff.B)) {
            Rig r = new Rig(fare(t));
            r.trip("p", 0, 20000, PT, 0.0, PT, 20000.0);
            assertThat(r.money).as("tariff %s", t).singleElement().satisfies(m -> {
                assertThat(m.getAmount()).isEqualTo(-PT_FARE, within(1e-12));
                assertThat(m.getPurpose()).isEqualTo("pt fare");
                assertThat(m.getTransactionPartner()).isEqualTo(PT_PARTNER);
            });
        }
    }

    @Test
    @DisplayName("A: the distance is stop to stop (drt interaction coords), not activity to activity")
    void longTripUsesInteractionCoordsNotActivityCoords() {
        Rig r = new Rig(fare(DrtFareSettings.Tariff.A));
        // activities 3 km before the first and 3 km after the last stop: 9 km stop to stop,
        // 15 km activity to activity
        r.trip("p", -3000, 12000, DRT, 0.0, DRT, 9000.0);
        assertThat(r.money).singleElement().satisfies(m ->
                assertThat(m.getAmount()).isEqualTo(-(3.0 + 0.40 * 1.5), within(1e-12)));
        assertThat(DrtFareAHandler.fareA(15000.0)).as("the activity distance would price differently")
                .isNotEqualTo(DrtFareAHandler.fareA(9000.0));
    }

    @Test
    @DisplayName("B: a pure DRT trip pays the pt fare (intermodal purpose, in the cap) plus the surcharge")
    void fareBChargesPtFarePlusSurcharge() {
        Rig r = new Rig(new DrtFareSettings(DrtFareSettings.Tariff.B, 1.00, false));
        r.trip("p", 0, 3000, DRT, 0.0, DRT, 3000.0);

        assertThat(r.money).hasSize(2);
        assertThat(r.money.get(0).getPurpose()).isEqualTo("drt or drt-pt intermodal fare");
        assertThat(r.money.get(0).getAmount()).isEqualTo(-PT_FARE, within(1e-12));
        assertThat(r.money.get(0).getTransactionPartner()).isEqualTo(PT_PARTNER);
        assertThat(r.money.get(1).getPurpose()).isEqualTo("drt surcharge B");
        assertThat(r.money.get(1).getAmount()).isEqualTo(-1.00, within(1e-12));

        // the surcharge comes from the setting, not a constant
        Rig other = new Rig(new DrtFareSettings(DrtFareSettings.Tariff.B, 1.75, false));
        other.trip("p", 0, 3000, DRT, 0.0, DRT, 3000.0);
        assertThat(other.money.get(1).getAmount()).isEqualTo(-1.75, within(1e-12));

        // a DRT+pt trip pays the pt fare only (no surcharge)
        Rig feeder = new Rig(new DrtFareSettings(DrtFareSettings.Tariff.B, 1.00, false));
        feeder.trip("p", 0, 30000, DRT, 0.0, DRT, 2000.0, PT, 2000.0, PT, 30000.0);
        assertThat(feeder.money).singleElement().satisfies(m ->
                assertThat(m.getPurpose()).isEqualTo("drt or drt-pt intermodal fare"));
    }

    @Test
    @DisplayName("B: the native daily cap refunds pt fares beyond 1.5 x the dearest, never the surcharge")
    void surchargeOutsideCap() {
        Rig r = new Rig(new DrtFareSettings(DrtFareSettings.Tariff.B, 1.00, false));
        PtAndDrtFareUpperBoundHandler cap = new PtAndDrtFareUpperBoundHandler(1.5);
        QSimConfigGroup qsim = new QSimConfigGroup();
        qsim.setEndTime(30 * 3600.0);
        Guice.createInjector(b -> {
            b.bind(EventsManager.class).toInstance(r.events);
            b.bind(QSimConfigGroup.class).toInstance(qsim);
        }).injectMembers(cap);
        r.events.addHandler(cap);

        // there and back by pure DRT: 2 x (2.60 pt fare + 1.00 surcharge)
        r.trip("p", 0, 3000, DRT, 0.0, DRT, 3000.0);
        r.act(200, "p", DRT, 3000).act(210, "p", DRT, 0).act(300, "p", "home", 0);
        cap.notifyAfterMobsim(null);

        List<PersonMoneyEvent> refunds = r.money.stream()
                .filter(m -> m.getPurpose().equals(PtAndDrtFareUpperBoundHandler.PT_REFUND)).toList();
        // capped at 1.5 x 2.60 = 3.90: refund 5.20 - 3.90 = 1.30. Were the surcharges in the cap
        // (records 2.60, 1.00, 2.60, 1.00), the refund would be 7.20 - 3.90 = 3.30.
        assertThat(refunds).singleElement().satisfies(m ->
                assertThat(m.getAmount()).isEqualTo(1.30, within(1e-9)));
        double net = r.of("p").stream().mapToDouble(PersonMoneyEvent::getAmount).sum();
        assertThat(net).as("paid: the capped 3.90 plus both surcharges").isEqualTo(-5.90, within(1e-9));
    }

    @Test
    @DisplayName("parcel agents pay nothing under A, B and pt (exempt), pure DRT and DRT+pt alike")
    void parcelPersonPaysNothing() {
        String parcel = SharedUse.PARCEL_PERSON_PREFIX + "42";
        String parcelFeeder = SharedUse.PARCEL_PERSON_PREFIX + "43";
        for (DrtFareSettings.Tariff t : DrtFareSettings.Tariff.values()) {
            Rig r = new Rig(new DrtFareSettings(t, 1.00, true));
            r.trip(parcel, 0, 12000, DRT, 0.0, DRT, 12000.0);
            r.trip(parcelFeeder, 0, 30000, DRT, 0.0, DRT, 2000.0, PT, 2000.0, PT, 30000.0);
            r.trip("passenger", 0, 3000, DRT, 0.0, DRT, 3000.0);

            assertThat(r.of(parcel)).as("tariff %s, pure DRT", t).isEmpty();
            assertThat(r.of(parcelFeeder)).as("tariff %s, DRT+pt", t).isEmpty();
            assertThat(r.of("passenger")).as("tariff %s: the passenger still pays", t).isNotEmpty();
            assertThat(r.pt.asked).as("tariff %s: parcels never reach the pt calculator", t)
                    .noneMatch(c -> c[1].getX() == 30000.0 || c[1].getX() == 12000.0);
        }
        // positive control: without the exemption the parcel agent pays (as every v1 1c run)
        for (DrtFareSettings.Tariff t : DrtFareSettings.Tariff.values()) {
            Rig r = new Rig(new DrtFareSettings(t, 1.00, false));
            r.trip(parcel, 0, 12000, DRT, 0.0, DRT, 12000.0);
            assertThat(r.of(parcel)).as("tariff %s, not exempt", t).isNotEmpty();
        }
    }

    @Test
    @DisplayName("pt + exempt: passengers get exactly the events of the native ChainedPtAndDrtFareHandler")
    void ptExemptEqualsNativeForPassengers() {
        EventsManager nativeEvents = EventsUtils.createEventsManager();
        List<PersonMoneyEvent> nativeMoney = new ArrayList<>();
        nativeEvents.addHandler((PersonMoneyEventHandler) nativeMoney::add);
        FlatPtFare nativePt = new FlatPtFare();
        ChainedPtAndDrtFareHandler nat = new ChainedPtAndDrtFareHandler();
        Guice.createInjector(b -> {
            b.bind(EventsManager.class).toInstance(nativeEvents);
            b.bind(ChainedPtFareCalculator.class).toInstance(nativePt);
            // the stub overrides calculateFare; its injected calculator set stays empty
            com.google.inject.multibindings.Multibinder.newSetBinder(b, PtFareCalculator.class);
        }).injectMembers(nat);

        Rig ours = new Rig(new DrtFareSettings(DrtFareSettings.Tariff.PT, 1.00, true));
        List<ActivityStartEvent> stream = List.of(
                ev(0, "a", "home", 0), ev(10, "a", DRT, 0), ev(20, "a", DRT, 3000), ev(30, "a", "work", 3000),
                ev(40, "b", "home", 0), ev(50, "b", PT, 0), ev(60, "b", PT, 20000), ev(70, "b", "work", 20000),
                ev(80, "c", "home", 0), ev(90, "c", DRT, 0), ev(95, "c", PT, 2000), ev(99, "c", "work", 9000),
                ev(120, "d", "home", 0), ev(130, "d", "work", 500));
        for (ActivityStartEvent e : stream) {
            nat.handleEvent(e);
            ours.handler.handleEvent(e);
        }
        assertThat(ours.money).hasSize(3);
        // every attribute (time, person, amount, purpose, transactionPartner, reference)
        assertThat(ours.money).extracting(m -> m.getAttributes().toString())
                .containsExactlyElementsOf(nativeMoney.stream().map(m -> m.getAttributes().toString()).toList());
    }

    private static ActivityStartEvent ev(double t, String person, String type, double x) {
        return new ActivityStartEvent(t, Id.createPersonId(person), L, null, type, new Coord(x, 0.0));
    }

    @Test
    @DisplayName("reset clears an unfinished trip: it does not leak into the next iteration")
    void resetClearsOpenTrips() {
        Rig r = new Rig(fare(DrtFareSettings.Tariff.A));
        r.act(0, "p", "home", 0).act(10, "p", DRT, 0).act(20, "p", DRT, 50000);
        r.handler.reset(1);
        r.trip("p", 0, 3000, DRT, 0.0, DRT, 3000.0);
        assertThat(r.money).singleElement().satisfies(m ->
                assertThat(m.getAmount()).isEqualTo(-3.0, within(1e-12)));
    }
}
