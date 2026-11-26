package hagrid.lausitz.drt;

import com.google.inject.Key;
import hagrid.lausitz.shareduse.DeliveryChannelResolver;
import hagrid.lausitz.shareduse.SharedUse;
import hagrid.lausitz.shareduse.SharedUseModule;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.matsim.api.core.v01.Coord;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.Scenario;
import org.matsim.api.core.v01.TransportMode;
import org.matsim.api.core.v01.network.Link;
import org.matsim.api.core.v01.network.Network;
import org.matsim.api.core.v01.network.NetworkFactory;
import org.matsim.api.core.v01.network.Node;
import org.matsim.api.core.v01.population.Activity;
import org.matsim.api.core.v01.population.Leg;
import org.matsim.api.core.v01.population.Person;
import org.matsim.api.core.v01.population.Plan;
import org.matsim.api.core.v01.population.PopulationFactory;
import org.matsim.contrib.drt.optimizer.constraints.ConstraintSetChooser;
import org.matsim.contrib.drt.optimizer.constraints.DrtOptimizationConstraintsSet;
import org.matsim.contrib.drt.passenger.events.DrtRequestSubmittedEvent;
import org.matsim.contrib.drt.passenger.events.DrtRequestSubmittedEventHandler;
import org.matsim.contrib.drt.routing.DrtRoute;
import org.matsim.contrib.drt.routing.DrtRouteFactory;
import org.matsim.contrib.drt.run.DrtConfigGroup;
import org.matsim.contrib.drt.run.MultiModeDrtConfigGroup;
import org.matsim.contrib.dvrp.optimizer.Request;
import org.matsim.contrib.dvrp.passenger.PassengerDroppedOffEvent;
import org.matsim.contrib.dvrp.passenger.PassengerDroppedOffEventHandler;
import org.matsim.contrib.dvrp.passenger.PassengerPickedUpEvent;
import org.matsim.contrib.dvrp.passenger.PassengerPickedUpEventHandler;
import org.matsim.contrib.dvrp.passenger.PassengerRequestRejectedEvent;
import org.matsim.contrib.dvrp.passenger.PassengerRequestRejectedEventHandler;
import org.matsim.contrib.dvrp.run.DvrpModes;
import org.matsim.core.config.Config;
import org.matsim.core.config.ConfigUtils;
import org.matsim.core.config.groups.ScoringConfigGroup;
import org.matsim.core.controler.AbstractModule;
import org.matsim.core.controler.Controler;
import org.matsim.core.controler.OutputDirectoryHierarchy;
import org.matsim.core.network.NetworkUtils;
import org.matsim.core.network.io.NetworkWriter;
import org.matsim.core.population.PopulationUtils;
import org.matsim.core.router.TripStructureUtils;
import org.matsim.core.scenario.ScenarioUtils;
import org.matsim.testcases.MatsimTestUtils;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Runner keys {@code drtMaxDetourAlpha=2} / {@code drtMaxAbsoluteDetourS=900} (spec 2026-11-17
 * section 4.12) in a real QSim, wired as the runner wires the arms (config half
 * {@code DrtConfigComposer.applyPassengerDetourLimit}, binding half
 * {@code DrtConfigComposer.installPassengerDetourLimit}, 1c with {@code SharedUseModule} last).
 *
 * <p>Mini-scenario with a forced pooling detour. One vehicle, a hub H and two dead-end branches:
 * E1 is 700 s from H, E2 1000 s. The first traveller (pax, H to E1) is accepted and in its pickup
 * stop at H when the second request (H to E2) arrives. The cheapest insertion for the operator
 * takes the second one along to E1 first: vehicle time loss 700 + 1000 s, against 2 x 1000 s for
 * dropping it first (which also breaks the first traveller's travel-time bound). Its ride is then
 * about 2 x 700 + 1000 + 60 s = 2460 s for a direct ride of about 1000 s, above
 * min(2 x direct, direct + 900) = 1900 s. Waiting for the vehicle to come back from E1 breaks the
 * 1200 s wait bound. So without the limit that ride happens; with the limit a passenger's is
 * infeasible and the request is rejected; a parcel (default set) still takes it.
 *
 * <p>A third branch E3 (400 s) gives the opposite case: a short second request dropped FIRST, which
 * stretches the already accepted first passenger ({@code acceptedPassenger...},
 * {@code pickupDelayZero...}, key {@code drtMaxPickupDelayS}).
 *
 * <p>The assertions are on the ride performed per request (dropoff minus pickup event), against
 * the direct ride time of its submission event; never on rejection counts alone.
 */
@DisplayName("drtMaxDetour*: passenger detour limit in a QSim, parcels keep the default set")
class DetourConstraintTest {

    @RegisterExtension
    public MatsimTestUtils utils = new MatsimTestUtils();

    private static final double ALPHA = 2.0;
    private static final double ABS_S = 900.0;
    /**
     * The insertion check uses estimated (free-flow) link times; the QSim may take a second more
     * per link transition, so a performed ride can sit a little above the bound it was admitted under.
     */
    private static final double FREE_FLOW_TOLERANCE_S = 5.0;

    private static final String PAX_1 = "pax_1";
    private static final String PAX_2 = "pax_2";
    private static final String PARCEL = SharedUse.PARCEL_PERSON_PREFIX + "detour_1_B2C";

    // ---- baseline arm (passengers only) ----------------------------------------------------

    @Test
    @DisplayName("without the limit: the second passenger rides the forced detour, above min(2 x direct, direct + 900)")
    void withoutLimitATripExceedsTheDetour() throws Exception {
        Run run = run(new Setup(false, 0, 0, PAX_2, 1010, 0, Double.NaN));
        Trip second = run.tripOf(PAX_2);
        assertThat(second.served()).as("second passenger served").isTrue();
        assertThat(second.ride()).as("ride %s s, direct %s s", second.ride(), second.direct())
                .isGreaterThan(limit(second.direct()));
        assertThat(second.maxRideDuration()).isEqualTo(Double.POSITIVE_INFINITY);
    }

    /**
     * Proves the bound for the request BEING INSERTED only: pax_2's detoured insertion (the one
     * {@link #withoutLimitATripExceedsTheDetour} performs) is refused. It says nothing about an
     * already accepted passenger being stretched by a later insertion: here the only stretching
     * insertion (pax_2 dropped first) is excluded by pax_1's travel-time window anyway. That case
     * is {@link #acceptedPassengerNativeOvershootIsBounded}.
     */
    @Test
    @DisplayName("with the limit: the request being inserted gets no ride above min(2 x direct, direct + 900)")
    void withLimitTheInsertedRequestGetsNoRideAboveTheDetour() throws Exception {
        Run run = run(new Setup(false, ALPHA, ABS_S, PAX_2, 1010, 0, Double.NaN));
        Trip first = run.tripOf(PAX_1);
        Trip second = run.tripOf(PAX_2);
        assertThat(first.served()).as("the vehicle runs (pax_1 served)").isTrue();
        assertThat(second.maxRideDuration()).as("pax_2 carries the bound from its route")
                .isEqualTo(limit(second.direct()));
        if (second.served()) {
            assertThat(second.ride()).as("pax_2: ride %s s, direct %s s", second.ride(), second.direct())
                    .isLessThanOrEqualTo(limit(second.direct()));
        }
        assertThat(first.maxRideDuration()).isEqualTo(limit(first.direct()));
    }

    /**
     * The native overshoot for an ACCEPTED passenger (drt 2025.0 {@code DefaultOfferAcceptor}): at
     * acceptance the dropoff deadline becomes {@code min(latestStart, offeredPickup +
     * maxPickupDelay) + maxRide}; with {@code maxAllowedPickupDelay = +Inf} that is
     * {@code latestStart + maxRide}, so a later insertion may stretch the ride up to
     * {@code latestStart - actualPickup} above the limit. Here pax_2 (H to E3, 400 s) arrives while
     * pax_1 (H to E1, 702 s direct, limit 1404 s) is in its pickup stop: dropping pax_2 first costs
     * the operator 2 x 400 s and keeps pax_2 direct, so pax_1 rides about 702 + 800 + 60 s, above
     * 1404 s, yet before its travel-time deadline (about 3253 s) and its acceptance deadline.
     */
    @Test
    @DisplayName("native: a later insertion stretches an accepted passenger above the limit, by at most latestStart - pickup")
    void acceptedPassengerNativeOvershootIsBounded() throws Exception {
        Run run = run(new Setup(false, ALPHA, ABS_S, PAX_2, 1010, 0, Double.NaN, "h3", Double.POSITIVE_INFINITY));
        Trip first = run.tripOf(PAX_1);
        Trip second = run.tripOf(PAX_2);
        assertThat(second.served()).as("pax_2 served").isTrue();
        assertThat(second.dropoff()).as("pax_2 dropped first").isLessThan(first.dropoff());
        double lim = limit(first.direct());
        assertThat(first.ride()).as("pax_1: ride %s s, limit %s s", first.ride(), lim).isGreaterThan(lim);
        assertThat(first.ride()).as("overshoot bounded by latestStart %s - pickup %s", first.latestPickup, first.pickup())
                .isLessThanOrEqualTo(first.latestPickup - first.pickup() + lim);
        assertThat(second.ride()).isLessThanOrEqualTo(limit(second.direct()));
    }

    @Test
    @DisplayName("drtMaxPickupDelayS=0: the same later insertion cannot stretch the accepted passenger above the limit")
    void pickupDelayZeroKeepsAcceptedPassengerWithinLimit() throws Exception {
        Run run = run(new Setup(false, ALPHA, ABS_S, PAX_2, 1010, 0, Double.NaN, "h3", 0.0));
        Trip first = run.tripOf(PAX_1);
        assertThat(first.ride()).as("pax_1: ride %s s, direct %s s", first.ride(), first.direct())
                .isLessThanOrEqualTo(limit(first.direct()) + FREE_FLOW_TOLERANCE_S);
        for (Trip t : run.trips.values()) {
            if (t.served()) {
                assertThat(t.ride()).as(t.person).isLessThanOrEqualTo(limit(t.direct()) + FREE_FLOW_TOLERANCE_S);
            }
        }
    }

    @Test
    @DisplayName("off: the native chooser stays bound (default set for everyone), one constraint set")
    void offIsNativeDefaultChooser() throws Exception {
        Run run = run(new Setup(false, 0, 0, PAX_2, 1010, 0, Double.NaN));
        assertThat(run.chooser).isNotInstanceOf(PersonTypeConstraintSetChooser.class);
        assertThat(run.constraintSets).singleElement()
                .satisfies(s -> assertThat(s.name).isEqualTo("default"));
        assertThat(run.chooser.chooseConstraintSet(0, null, null,
                PopulationUtils.getFactory().createPerson(Id.createPersonId(PAX_1)), null))
                .containsSame(run.constraintSets.get(0));
        for (Trip t : run.trips.values()) {
            assertThat(t.maxRideDuration()).as(t.person).isEqualTo(Double.POSITIVE_INFINITY);
        }
    }

    // ---- 1c (Shared-Use) ------------------------------------------------------------------

    @Test
    @DisplayName("1c with the limit: a parcel is still accepted on the long detour; the passenger keeps the bound")
    void parcelLongDetourStillAccepted() throws Exception {
        Run run = run(new Setup(true, ALPHA, ABS_S, PARCEL, 1010, 0, Double.NaN));
        assertThat(run.chooser).isInstanceOf(PersonTypeConstraintSetChooser.class);
        Trip parcel = run.tripOf(PARCEL);
        Trip pax = run.tripOf(PAX_1);
        assertThat(parcel.served()).as("parcel delivered").isTrue();
        assertThat(parcel.pickup()).as("pooled: parcel boarded before the passenger got off")
                .isLessThan(pax.dropoff());
        assertThat(parcel.ride()).as("parcel ride %s s, direct %s s", parcel.ride(), parcel.direct())
                .isGreaterThan(limit(parcel.direct()));
        assertThat(parcel.maxRideDuration()).isEqualTo(Double.POSITIVE_INFINITY);
        assertThat(pax.maxRideDuration()).isEqualTo(limit(pax.direct()));
        assertThat(pax.ride()).isLessThanOrEqualTo(limit(pax.direct()));
    }

    @Test
    @DisplayName("1c retry: a parcel rejected first and inserted on a later attempt keeps the default set (long detour accepted)")
    void parcelRetryKeepsDefaultSet() throws Exception {
        // The vehicle starts service at 2000 s, the passenger departs then. The parcel departs at
        // 1110 s with a 120 s wait bound: no attempt before 2000 s can pick it up in time, so the
        // ParcelOnlyRetryQueue re-offers it every 300 s; the attempt at 2010 s finds the passenger
        // in the pickup stop at H - the same forced detour as above, now on the retried request.
        Run run = run(new Setup(true, ALPHA, ABS_S, PARCEL, 1110, 2000, 120.0));
        Trip parcel = run.tripOf(PARCEL);
        Trip pax = run.tripOf(PAX_1);
        assertThat(parcel.served()).as("parcel delivered").isTrue();
        assertThat(parcel.pickup())
                .as("picked up after the FIRST attempt's latest pickup %s s: only a retried copy can be",
                        parcel.latestPickup)
                .isGreaterThan(parcel.latestPickup);
        assertThat(parcel.pickup()).as("pooled with the passenger").isLessThan(pax.dropoff());
        assertThat(parcel.ride()).as("retried parcel ride %s s, direct %s s", parcel.ride(), parcel.direct())
                .isGreaterThan(limit(parcel.direct()));
        // the route the retried request was built from: default set, no ride bound
        assertThat(run.routeMaxRideTime.get(PARCEL)).isEqualTo(Double.POSITIVE_INFINITY);
        assertThat(run.routeMaxRideTime.get(PAX_1)).isEqualTo(limit(pax.direct()));
        assertThat(pax.ride()).isLessThanOrEqualTo(limit(pax.direct()));
    }

    // ---- fixture ---------------------------------------------------------------------------

    private static double limit(double direct) {
        return Math.min(ALPHA * direct, direct + ABS_S);
    }

    /**
     * @param secondPerson  id of the second request's person (a passenger or a {@code parcel_} person)
     * @param secondDep     departure of the second request
     * @param fleetBegin    vehicle service begin; the first passenger departs then too (0 = at 1000 s)
     * @param maxWaitS      default-set maxWaitTime override (NaN = the composed 1200 s)
     */
    private record Setup(boolean sharedUse, double alpha, double absS, String secondPerson,
                         double secondDep, double fleetBegin, double maxWaitS, String secondTo,
                         double maxPickupDelayS) {
        /** Second request to E2, no pickup-delay bound. */
        Setup(boolean sharedUse, double alpha, double absS, String secondPerson,
              double secondDep, double fleetBegin, double maxWaitS) {
            this(sharedUse, alpha, absS, secondPerson, secondDep, fleetBegin, maxWaitS, "h2",
                    Double.POSITIVE_INFINITY);
        }

        double firstDep() {
            return fleetBegin > 0 ? fleetBegin : 1000.0;
        }
    }

    private static final class Trip {
        final String person;
        double direct = Double.NaN;
        double maxRide = Double.NaN;
        double latestPickup = Double.NaN;
        double pickup = Double.NaN;
        double dropoff = Double.NaN;

        Trip(String person) {
            this.person = person;
        }

        boolean served() {
            return !Double.isNaN(pickup) && !Double.isNaN(dropoff);
        }

        double ride() {
            assertThat(served()).as("%s was served", person).isTrue();
            return dropoff - pickup;
        }

        double direct() {
            return direct;
        }

        double maxRideDuration() {
            return maxRide;
        }

        double pickup() {
            return pickup;
        }

        double dropoff() {
            return dropoff;
        }
    }

    private record Run(Map<Id<Request>, Trip> trips, ConstraintSetChooser chooser,
                       List<DrtOptimizationConstraintsSet> constraintSets, Map<String, Double> routeMaxRideTime) {
        Trip tripOf(String person) {
            List<Trip> hits = trips.values().stream().filter(t -> t.person.equals(person)).toList();
            assertThat(hits).as("exactly one request of %s (trips %s)", person, trips.keySet()).hasSize(1);
            return hits.get(0);
        }
    }

    private static final class Recorder implements DrtRequestSubmittedEventHandler, PassengerPickedUpEventHandler,
            PassengerDroppedOffEventHandler, PassengerRequestRejectedEventHandler {
        final Map<Id<Request>, Trip> trips = new LinkedHashMap<>();

        @Override
        public void handleEvent(DrtRequestSubmittedEvent e) {
            Trip t = new Trip(e.getPersonIds().get(0).toString());
            t.direct = e.getUnsharedRideTime();
            t.maxRide = e.getMaxRideDuration();
            t.latestPickup = e.getLatestPickupTime();
            trips.put(e.getRequestId(), t);
        }

        @Override
        public void handleEvent(PassengerPickedUpEvent e) {
            trips.get(e.getRequestId()).pickup = e.getTime();
        }

        @Override
        public void handleEvent(PassengerDroppedOffEvent e) {
            trips.get(e.getRequestId()).dropoff = e.getTime();
        }

        @Override
        public void handleEvent(PassengerRequestRejectedEvent e) {
            // nothing to record: a rejected request simply has no ride
        }

        @Override
        public void reset(int iteration) {
            trips.clear();
        }
    }

    private Run run(Setup s) throws Exception {
        Path dir = Path.of(utils.getOutputDirectory());
        Network net = star();
        Path netFile = dir.resolve("drt_network.xml.gz");
        new NetworkWriter(net).write(netFile.toString());
        Path fleet = dir.resolve("fleet.xml.gz");
        // one vehicle on the alphabetically first link "a_in" (S -> H)
        DrtFleetGenerator.write(net, 1, SharedUse.SEATS, s.fleetBegin(), 86400.0, fleet);

        Config config = ConfigUtils.createConfig();
        config.global().setCoordinateSystem("EPSG:25832");
        config.network().setInputFile(netFile.toString());
        config.controller().setOutputDirectory(dir.resolve("matsim").toString());
        config.controller().setLastIteration(0);
        config.controller().setOverwriteFileSetting(
                OutputDirectoryHierarchy.OverwriteFileSetting.deleteDirectoryIfExists);
        config.qsim().setEndTime(30 * 3600.0);
        for (String act : List.of("home", "work")) {
            ScoringConfigGroup.ActivityParams p = new ScoringConfigGroup.ActivityParams(act);
            p.setTypicalDuration(8 * 3600);
            config.scoring().addActivityParams(p);
        }
        DrtConfigComposer.composeConfig(config, "UNUSED_for_door2door.shp", fleet.toString(), 1);
        DrtConfigGroup drtCfg = MultiModeDrtConfigGroup.get(config).getModalElements().iterator().next();
        drtCfg.setOperationalScheme(DrtConfigGroup.OperationalScheme.door2door);
        drtCfg.setDrtServiceAreaShapeFile(null);
        if (!Double.isNaN(s.maxWaitS())) {
            drtCfg.addOrGetDrtOptimizationConstraintsParams().addOrGetDefaultDrtOptimizationConstraintsSet()
                    .maxWaitTime = s.maxWaitS();
        }
        // runner order: DrtScenarioBuilder applies the config half, then the runner composeSharedUse
        DrtConfigComposer.applyPassengerDetourLimit(config, s.alpha(), s.absS(), s.maxPickupDelayS());
        if (s.sharedUse()) {
            DrtConfigComposer.composeSharedUse(config);
        }

        Scenario scenario = ScenarioUtils.createScenario(config);
        scenario.getPopulation().getFactory().getRouteFactories()
                .setRouteFactory(DrtRoute.class, new DrtRouteFactory());
        ScenarioUtils.loadScenario(scenario);
        addPassenger(scenario, PAX_1, s.firstDep(), "h1");
        if (SharedUse.isParcelPerson(s.secondPerson())) {
            addParcel(scenario, s.secondPerson(), s.secondDep());
        } else {
            addPassenger(scenario, s.secondPerson(), s.secondDep(), s.secondTo());
        }

        Recorder recorder = new Recorder();
        Controler controler = new Controler(scenario);
        DrtConfigComposer.installModules(controler);
        DrtConfigComposer.installPassengerDetourLimit(controler, s.alpha(), s.absS());
        if (s.sharedUse()) {
            controler.addOverridingModule(new SharedUseModule(drtCfg, 7200.0));
        }
        controler.addOverridingModule(new AbstractModule() {
            @Override
            public void install() {
                addEventHandlerBinding().toInstance(recorder);
            }
        });
        controler.run();

        ConstraintSetChooser chooser = controler.getInjector().getInstance(
                Key.get(ConstraintSetChooser.class, DvrpModes.mode(TransportMode.drt)));
        Map<String, Double> routeMaxRide = new LinkedHashMap<>();
        for (Person p : scenario.getPopulation().getPersons().values()) {
            for (Leg leg : TripStructureUtils.getLegs(p.getSelectedPlan())) {
                if (leg.getRoute() instanceof DrtRoute r) {
                    routeMaxRide.put(p.getId().toString(), r.getConstraints().maxRideTime());
                }
            }
        }
        return new Run(recorder.trips, chooser,
                new ArrayList<>(drtCfg.addOrGetDrtOptimizationConstraintsParams().getDrtOptimizationConstraintsSets()),
                routeMaxRide);
    }

    private static void addPassenger(Scenario scenario, String id, double dep, String toLink) {
        PopulationFactory pf = scenario.getPopulation().getFactory();
        Person p = pf.createPerson(Id.createPersonId(id));
        Plan plan = pf.createPlan();
        Activity home = pf.createActivityFromLinkId("home", Id.createLinkId("a_in"));
        home.setEndTime(dep);
        plan.addActivity(home);
        plan.addLeg(pf.createLeg(TransportMode.drt));
        plan.addActivity(pf.createActivityFromLinkId("work", Id.createLinkId(toLink)));
        p.addPlan(plan);
        p.setSelectedPlan(plan);
        scenario.getPopulation().addPerson(p);
    }

    /** A parcel person with the full attribute set ParcelAgentGenerator writes (ParcelAttributes is strict). */
    private static void addParcel(Scenario scenario, String id, double dep) {
        PopulationFactory pf = scenario.getPopulation().getFactory();
        Person p = pf.createPerson(Id.createPersonId(id));
        PopulationUtils.putSubpopulation(p, SharedUse.PARCEL_SUBPOPULATION);
        p.getAttributes().putAttribute(SharedUse.LOAD_ATTRIBUTE, 1);
        p.getAttributes().putAttribute(SharedUse.DWELL_ATTRIBUTE, SharedUse.segmentDwellSeconds(1));
        p.getAttributes().putAttribute(SharedUse.WINDOW_END_ATTRIBUTE, SharedUse.WINDOW_END_S);
        p.getAttributes().putAttribute(SharedUse.CHANNEL_ATTRIBUTE, DeliveryChannelResolver.Channel.DOOR.name());
        Plan plan = pf.createPlan();
        Activity depot = pf.createActivityFromLinkId(SharedUse.ACT_DEPOT, Id.createLinkId("a_in"));
        depot.setEndTime(dep);
        plan.addActivity(depot);
        plan.addLeg(pf.createLeg(TransportMode.drt));
        plan.addActivity(pf.createActivityFromLinkId(SharedUse.ACT_DELIVERY, Id.createLinkId("h2")));
        p.addPlan(plan);
        p.setSelectedPlan(plan);
        scenario.getPopulation().addPerson(p);
    }

    /**
     * Hub H with a short access link S -> H ({@code a_in}, the vehicle's start link) and two
     * dead-end branches at 10 m/s: H -> E1 7000 m ({@code h1}, 700 s), H -> E2 10000 m
     * ({@code h2}, 1000 s), H -> E3 4000 m ({@code h3}, 400 s), each with its way back.
     */
    private static Network star() {
        Network n = NetworkUtils.createNetwork();
        NetworkFactory f = n.getFactory();
        Node s = node(n, f, "S", -100, 0);
        Node h = node(n, f, "H", 0, 0);
        Node e1 = node(n, f, "E1", 0, 7000);
        Node e2 = node(n, f, "E2", 10000, 0);
        Node e3 = node(n, f, "E3", 0, -4000);
        link(n, f, "a_in", s, h, 100);
        link(n, f, "b_out", h, s, 100);
        link(n, f, "h1", h, e1, 7000);
        link(n, f, "h1r", e1, h, 7000);
        link(n, f, "h2", h, e2, 10000);
        link(n, f, "h2r", e2, h, 10000);
        link(n, f, "h3", h, e3, 4000);
        link(n, f, "h3r", e3, h, 4000);
        return n;
    }

    private static Node node(Network n, NetworkFactory f, String id, double x, double y) {
        Node node = f.createNode(Id.createNodeId(id), new Coord(x, y));
        n.addNode(node);
        return node;
    }

    private static void link(Network n, NetworkFactory f, String id, Node a, Node b, double length) {
        Link l = f.createLink(Id.createLinkId(id), a, b);
        l.setLength(length);
        l.setFreespeed(10.0);
        l.setCapacity(1800);
        l.setNumberOfLanes(1);
        l.setAllowedModes(Set.of(TransportMode.car, TransportMode.drt));
        n.addLink(l);
    }
}
