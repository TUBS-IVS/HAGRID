package hagrid.lausitz.drt.stops;

import com.google.inject.Key;
import com.google.inject.name.Names;
import hagrid.lausitz.drt.ServiceWindow;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.matsim.api.core.v01.Coord;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.TransportMode;
import org.matsim.api.core.v01.network.Link;
import org.matsim.api.core.v01.network.Network;
import org.matsim.api.core.v01.population.Activity;
import org.matsim.api.core.v01.population.Leg;
import org.matsim.api.core.v01.population.Person;
import org.matsim.api.core.v01.population.PlanElement;
import org.matsim.contrib.drt.routing.DrtRoute;
import org.matsim.contrib.dvrp.router.DvrpRoutingModule;
import org.matsim.contrib.dvrp.run.DvrpModes;
import org.matsim.core.router.DefaultRoutingRequest;
import org.matsim.core.router.RoutingModule;
import org.matsim.core.router.TripStructureUtils;
import org.matsim.core.utils.geometry.CoordUtils;
import org.matsim.core.utils.io.IOUtils;
import org.matsim.facilities.FacilitiesUtils;
import org.matsim.facilities.Facility;
import org.matsim.pt.transitSchedule.api.TransitStopFacility;
import org.matsim.testcases.MatsimTestUtils;

import java.io.BufferedReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Task B7 (spec 2026-11-17 sections 4.3, 4.7): with {@code drtStops=virtual} passengers walk to the
 * nearest virtual stop, parcel agents get ONE drt leg from their depot link to their door link (no
 * access or egress walk at all), a passenger beyond the router radius is counted instead of silently
 * walking, and the routing composes with the operating-window wrapper (B6a) in either install order.
 */
@DisplayName("PersonTypeDrtRoutingModule: virtual stops for passengers, door to door for parcels (B7)")
class PersonTypeDrtRoutingModuleTest {

    @RegisterExtension
    public MatsimTestUtils utils = new MatsimTestUtils();

    private static Id<Link> depot() {
        return StopFixtures.gridLink(0, 0, 1, 0);
    }
    private static final Coord DEPOT_COORD = new Coord(150, 40);      // the depot yard, off the link
    private static final Coord DOOR_COORD = new Coord(2400, 560);     // the address, off the long street

    @Test
    @DisplayName("passenger: walk to the nearest virtual stop, drt, walk; the drt leg starts at that stop")
    void passengerLegStartsAtNearestStopWithWalk() throws Exception {
        // 22 m from the plain street node 'mid' (a stop under door, none under virtual), 92 m from g1_1
        Coord home = new Coord(390, 320);
        VirtualStopsScenario.Run run = VirtualStopsScenario.run(dir(), VirtualStopsScenario.Setup.virtual(300.0),
                sc -> VirtualStopsScenario.addPassenger(sc, "pax", home, new Coord(690, 770), 8 * 3600.0), null);

        assertThat(run.stops()).as("fixture: no virtual stop at the plain street node")
                .noneMatch(s -> run.scenario().getNetwork().getLinks().get(s.getLinkId()).getToNode().getId()
                        .equals(VirtualStopsScenario.mid()));
        List<PlanElement> plan = selected(run, "pax");
        List<Leg> legs = TripStructureUtils.getLegs(plan);
        assertThat(legs).extracting(Leg::getMode).containsExactly(TransportMode.walk, TransportMode.drt, TransportMode.walk);
        TransitStopFacility nearest = nearestStop(run.stops(), home);
        assertThat(nearest.getCoord()).isEqualTo(new Coord(300, 300));
        Leg drt = legs.get(1);
        assertThat(drt.getRoute().getStartLinkId()).isEqualTo(nearest.getLinkId());
        assertThat(TripStructureUtils.getActivities(plan, TripStructureUtils.StageActivityHandling.StagesAsNormalActivities))
                .filteredOn(a -> TripStructureUtils.isStageActivityType(a.getType()))
                .first().satisfies(a -> assertThat(a.getLinkId()).isEqualTo(nearest.getLinkId()));
        assertThat(TripStructureUtils.getRoutingMode(drt)).isEqualTo(TransportMode.drt);
    }

    @Test
    @DisplayName("parcel: one drt leg depot link -> door link, no walk (not even of length 0), door 1.5 km from any stop")
    void parcelLegIsDepotToDoorWithoutWalk() throws Exception {
        VirtualStopsScenario.Run run = VirtualStopsScenario.run(dir(),
                VirtualStopsScenario.Setup.virtual(300.0).withSharedUse(),
                sc -> VirtualStopsScenario.addParcel(sc, "parcel_d_1", depot(), DEPOT_COORD, VirtualStopsScenario.longLink(), DOOR_COORD, 8 * 3600.0),
                null);

        // the fixture is what the audit found: the door lies far from every stop node
        assertThat(CoordUtils.calcEuclideanDistance(DOOR_COORD, nearestStop(run.stops(), DOOR_COORD).getCoord()))
                .isGreaterThan(1000.0);

        List<PlanElement> plan = selected(run, "parcel_d_1");
        assertThat(plan).hasSize(3);
        assertThat(plan.get(1)).isInstanceOf(Leg.class);
        Leg leg = (Leg) plan.get(1);
        assertThat(leg.getMode()).isEqualTo(TransportMode.drt);
        assertThat(leg.getRoute()).isInstanceOf(DrtRoute.class);
        assertThat(leg.getRoute().getStartLinkId()).isEqualTo(depot());
        assertThat(leg.getRoute().getEndLinkId()).isEqualTo(VirtualStopsScenario.longLink());
        assertThat(TripStructureUtils.getLegs(plan)).noneMatch(l -> TransportMode.walk.equals(l.getMode()));
        assertThat(plan).noneMatch(pe -> pe instanceof Activity a && TripStructureUtils.isStageActivityType(a.getType()));
        // the depot activity ends exactly when the drt leg departs: no access walk delays the request
        assertThat(leg.getDepartureTime().seconds()).isEqualTo(((Activity) plan.get(0)).getEndTime().seconds());
    }

    @Test
    @DisplayName("passenger beyond the router radius: walk fallback is counted per iteration, not silent")
    void passengerBeyondRadiusIsCounted() throws Exception {
        VirtualStopsScenario.Run run = VirtualStopsScenario.run(dir(), VirtualStopsScenario.Setup.virtual(300.0),
                sc -> {
                    VirtualStopsScenario.addPassenger(sc, "far_pax", new Coord(2400, 900), new Coord(500, 500), 8 * 3600.0);
                    VirtualStopsScenario.addPassenger(sc, "near_pax", new Coord(210, 330), new Coord(690, 770), 8 * 3600.0);
                }, null);

        assertThat(TripStructureUtils.getLegs(selected(run, "far_pax"))).extracting(Leg::getMode)
                .containsExactly(TransportMode.walk);   // the native fallback leg
        StopAccessFallbacks fallbacks = run.controler().getInjector()
                .getInstance(Key.get(StopAccessFallbacks.class, DvrpModes.mode(TransportMode.drt)));
        assertThat(fallbacks.lastIterationCount()).isEqualTo(1);
        assertThat(fallbacks.lastIterationBeyondRadius()).isEqualTo(1);
        assertThat(fallbacks.lastIterationSameStop()).isZero();
        Path csv = Path.of(run.controler().getControlerIO().getOutputFilename(StopAccessFallbacks.FILE_NAME));
        assertThat(Files.readAllLines(csv)).containsExactly("iteration;beyond_radius;same_stop", "0;1;0");
    }

    @Test
    @DisplayName("passenger whose start and end share the nearest stop: walk fallback counted as same_stop, not beyond_radius")
    void passengerWithTheSameStopAtBothEndsIsCountedApart() throws Exception {
        // both ends nearest to the stop at (300,300): 95 m and 51 m, well inside the radius
        VirtualStopsScenario.Run run = VirtualStopsScenario.run(dir(), VirtualStopsScenario.Setup.virtual(300.0),
                sc -> VirtualStopsScenario.addPassenger(sc, "short_pax", new Coord(210, 330), new Coord(250, 310),
                        8 * 3600.0), null);

        assertThat(nearestStop(run.stops(), new Coord(210, 330)).getLinkId())
                .as("fixture: one stop serves both ends").isEqualTo(nearestStop(run.stops(), new Coord(250, 310)).getLinkId());
        assertThat(TripStructureUtils.getLegs(selected(run, "short_pax"))).extracting(Leg::getMode)
                .containsExactly(TransportMode.walk);
        StopAccessFallbacks fallbacks = run.controler().getInjector()
                .getInstance(Key.get(StopAccessFallbacks.class, DvrpModes.mode(TransportMode.drt)));
        assertThat(fallbacks.lastIterationSameStop()).isEqualTo(1);
        assertThat(fallbacks.lastIterationBeyondRadius()).isZero();
        Path csv = Path.of(run.controler().getControlerIO().getOutputFilename(StopAccessFallbacks.FILE_NAME));
        assertThat(Files.readAllLines(csv)).containsExactly("iteration;beyond_radius;same_stop", "0;0;1");
    }

    @Test
    @DisplayName("detour keys + virtual stops: the parcel route carries the default set, the passenger route the passenger set (B5)")
    void constraintSetsPerPersonTypeUnderVirtualStops() throws Exception {
        VirtualStopsScenario.Run run = VirtualStopsScenario.run(dir(),
                VirtualStopsScenario.Setup.virtual(300.0).withSharedUse().withDetour(2.0, 900.0),
                sc -> {
                    VirtualStopsScenario.addPassenger(sc, "pax", new Coord(210, 330), new Coord(690, 770), 8 * 3600.0);
                    VirtualStopsScenario.addParcel(sc, "parcel_d_1", depot(), DEPOT_COORD, VirtualStopsScenario.longLink(), DOOR_COORD, 8 * 3600.0);
                }, null);

        DrtRoute parcel = (DrtRoute) ((Leg) selected(run, "parcel_d_1").get(1)).getRoute();
        DrtRoute pax = (DrtRoute) TripStructureUtils.getLegs(selected(run, "pax")).get(1).getRoute();
        // default set: no ride-time bound (as before the detour keys); passenger set: alpha 2 / +900 s
        assertThat(parcel.getConstraints().maxRideTime()).isEqualTo(Double.POSITIVE_INFINITY);
        assertThat(pax.getConstraints().maxRideTime()).isFinite()
                .isEqualTo(Math.min(2.0 * pax.getDirectRideTime(), pax.getDirectRideTime() + 900.0));
    }

    @Test
    @DisplayName("operating window on, stops module installed AFTER the window: both wrappers act")
    void composesWithTheWindowStopsAfter() throws Exception {
        assertBothWrappersAct(false);
    }

    @Test
    @DisplayName("operating window on, stops module installed BEFORE the window: both wrappers act")
    void composesWithTheWindowStopsBefore() throws Exception {
        assertBothWrappersAct(true);
    }

    private void assertBothWrappersAct(boolean windowBeforeStops) throws Exception {
        ServiceWindow window = ServiceWindow.of(0.0, 20 * 3600.0, 3000.0, 2500.0);
        VirtualStopsScenario.Run run = VirtualStopsScenario.run(dir(),
                VirtualStopsScenario.Setup.virtual(300.0).withSharedUse().withWindow(window, windowBeforeStops),
                sc -> {
                    VirtualStopsScenario.addPassenger(sc, "pax", new Coord(210, 330), new Coord(690, 770), 8 * 3600.0);
                    VirtualStopsScenario.addParcel(sc, "parcel_d_1", depot(), DEPOT_COORD, VirtualStopsScenario.longLink(), DOOR_COORD, 8 * 3600.0);
                }, null);
        RoutingModule drt = run.controler().getInjector()
                .getInstance(Key.get(RoutingModule.class, Names.named(TransportMode.drt)));
        Network net = run.scenario().getNetwork();
        Person pax = run.scenario().getPopulation().getPersons().get(Id.createPersonId("pax"));
        Person parcel = run.scenario().getPopulation().getPersons().get(Id.createPersonId("parcel_d_1"));

        // person-type branch: the parcel gets its single depot -> door leg
        List<? extends PlanElement> parcelTrip = drt.calcRoute(DefaultRoutingRequest.withoutAttributes(
                FacilitiesUtils.wrapLinkAndCoord(net.getLinks().get(depot()), DEPOT_COORD),
                FacilitiesUtils.wrapLinkAndCoord(net.getLinks().get(VirtualStopsScenario.longLink()), DOOR_COORD), 8 * 3600.0, parcel));
        assertThat(parcelTrip).hasSize(1);
        assertThat(((Leg) parcelTrip.get(0)).getRoute().getEndLinkId()).isEqualTo(VirtualStopsScenario.longLink());

        // window wrapper: a rail feeder call after the last pickup gets no route ...
        TransitStopFacility rail = run.scenario().getTransitSchedule().getFactory().createTransitStopFacility(
                Id.create("rail", TransitStopFacility.class), new Coord(700, 700), false);
        rail.setLinkId(StopFixtures.gridLink(3, 2, 3, 3));
        Facility home = FacilitiesUtils.wrapLinkAndCoord(net.getLinks().get(StopFixtures.gridLink(1, 1, 1, 2)),
                new Coord(210, 330));
        assertThat(drt.calcRoute(DefaultRoutingRequest.withoutAttributes(home, rail, 21 * 3600.0, pax))).isNull();
        // ... and inside the window it is routed through the virtual stops (walk, drt, walk)
        List<? extends PlanElement> feeder = drt.calcRoute(DefaultRoutingRequest.withoutAttributes(home, rail, 8 * 3600.0, pax));
        assertThat(TripStructureUtils.getLegs(feeder)).extracting(Leg::getMode)
                .containsExactly(TransportMode.walk, TransportMode.drt, TransportMode.walk);

        // and the plans routed in iteration 0 went through both as well
        assertThat(selected(run, "parcel_d_1")).hasSize(3);
        assertThat(TripStructureUtils.getLegs(selected(run, "pax"))).extracting(Leg::getMode)
                .containsExactly(TransportMode.walk, TransportMode.drt, TransportMode.walk);
    }

    @Test
    @DisplayName("drtStops=door: native routing module, no stop file, routes byte-identical to the code before the key")
    void doorKeepsTheRoutesOfToday() throws Exception {
        java.util.function.Consumer<org.matsim.api.core.v01.Scenario> population = sc -> {
            VirtualStopsScenario.addPassenger(sc, "pax", new Coord(210, 330), new Coord(690, 770), 8 * 3600.0);
            VirtualStopsScenario.addParcel(sc, "parcel_d_1", depot(), DEPOT_COORD, VirtualStopsScenario.longLink(), DOOR_COORD, 8 * 3600.0);
        };
        VirtualStopsScenario.Run door = VirtualStopsScenario.run(Files.createDirectories(dir().resolve("door")),
                VirtualStopsScenario.Setup.door().withSharedUse(), population, null);
        VirtualStopsScenario.Run before = VirtualStopsScenario.run(Files.createDirectories(dir().resolve("before")),
                VirtualStopsScenario.Setup.beforeTheKey().withSharedUse(), population, null);

        RoutingModule drt = door.controler().getInjector()
                .getInstance(Key.get(RoutingModule.class, Names.named(TransportMode.drt)));
        assertThat(drt.getClass()).isEqualTo(DvrpRoutingModule.class);
        assertThat(door.controler().getInjector().getExistingBinding(
                Key.get(StopAccessFallbacks.class, DvrpModes.mode(TransportMode.drt)))).isNull();
        assertThat(door.dir().resolve("drt-stops.xml")).doesNotExist();
        assertThat(plansXml(door)).isEqualTo(plansXml(before));
        // today's door routing walks the parcel to the nearest service-area link (the audit's SU-04)
        assertThat(TripStructureUtils.getLegs(selected(door, "parcel_d_1"))).extracting(Leg::getMode)
                .contains(TransportMode.walk);
    }

    // ------------------------------------------------------------------------------------------

    private Path dir() throws Exception {
        return Files.createDirectories(Path.of(utils.getOutputDirectory()));
    }

    static List<PlanElement> selected(VirtualStopsScenario.Run run, String person) {
        return run.scenario().getPopulation().getPersons().get(Id.createPersonId(person)).getSelectedPlan().getPlanElements();
    }

    static TransitStopFacility nearestStop(List<TransitStopFacility> stops, Coord c) {
        return stops.stream().min(Comparator.comparingDouble((TransitStopFacility s) ->
                CoordUtils.calcEuclideanDistance(c, s.getCoord())).thenComparing(s -> s.getId().toString())).orElseThrow();
    }

    private static String plansXml(VirtualStopsScenario.Run run) throws Exception {
        String file = run.controler().getControlerIO().getOutputFilename("output_plans.xml.gz");
        try (BufferedReader r = IOUtils.getBufferedReader(file)) {
            return r.lines().collect(Collectors.joining("\n"));
        }
    }
}
