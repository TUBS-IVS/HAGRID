package hagrid.lausitz.drt.stops;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.matsim.api.core.v01.Coord;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.TransportMode;
import org.matsim.api.core.v01.network.Link;
import org.matsim.api.core.v01.network.Network;
import org.matsim.api.core.v01.population.Activity;
import org.matsim.api.core.v01.population.Leg;
import org.matsim.api.core.v01.population.Person;
import org.matsim.api.core.v01.population.Plan;
import org.matsim.api.core.v01.population.PlanElement;
import org.matsim.api.core.v01.population.Population;
import org.matsim.api.core.v01.population.PopulationFactory;
import org.matsim.contrib.drt.routing.DrtStopFacilityImpl;
import org.matsim.contrib.dvrp.router.ClosestAccessEgressFacilityFinder;
import org.matsim.contrib.dvrp.router.DvrpRoutingModule;
import org.matsim.core.config.ConfigUtils;
import org.matsim.core.network.NetworkUtils;
import org.matsim.core.population.PopulationUtils;
import org.matsim.core.router.DefaultRoutingRequest;
import org.matsim.core.router.RoutingModule;
import org.matsim.core.router.TripStructureUtils;
import org.matsim.core.utils.collections.QuadTrees;
import org.matsim.core.utils.geometry.CoordUtils;
import org.matsim.core.utils.timing.TimeInterpretation;
import org.matsim.facilities.FacilitiesUtils;
import org.matsim.facilities.Facility;
import org.matsim.pt.transitSchedule.api.TransitSchedule;
import org.matsim.pt.transitSchedule.api.TransitStopFacility;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Task B7 (spec 2026-11-17 section 4.3): virtual stops by the intersection method, plus the bus stops
 * of the filtered schedule, plus a fill on other links until no street point is farther than 150 m
 * from a stop; one stop per link; gaps that only a link split could close go to the coverage report.
 */
@DisplayName("VirtualStopGenerator + StopCoverageReport (B7)")
class VirtualStopGeneratorTest {

    private static final double R = DrtStops.PLACEMENT_TARGET_M;

    @Test
    @DisplayName("grid: every intersection has a stop, no street point beyond 150 m, one stop per link, no gap")
    void gridCoverage() {
        Network net = StopFixtures.grid(5, 200.0);
        VirtualStopGenerator.Result r = VirtualStopGenerator.run(net, StopFixtures.square(5000), null,
                DrtStops.MAX_SPACING_M);
        List<TransitStopFacility> stops = r.stops();

        // every node with >= 3 distinct neighbours carries a stop on one of its own links, at its coordinate
        Map<Id<Link>, TransitStopFacility> byLink = stops.stream()
                .collect(Collectors.toMap(TransitStopFacility::getLinkId, s -> s));
        int intersections = 0;
        for (var node : net.getNodes().values()) {
            Set<Object> neighbours = new HashSet<>();
            node.getInLinks().values().forEach(l -> neighbours.add(l.getFromNode().getId()));
            node.getOutLinks().values().forEach(l -> neighbours.add(l.getToNode().getId()));
            if (neighbours.size() < 3) {
                continue;
            }
            intersections++;
            boolean hasStop = node.getInLinks().keySet().stream().anyMatch(byLink::containsKey);
            assertThat(hasStop).as("intersection %s has a stop on one of its in-links", node.getId()).isTrue();
        }
        assertThat(intersections).isEqualTo(21);   // 9 interior + 12 edge nodes of a 5x5 grid
        assertThat(r.intersectionStops()).isEqualTo(21);

        // a stop sits at the end of its link, where DVRP serves it
        for (TransitStopFacility s : stops) {
            assertThat(s.getCoord()).isEqualTo(net.getLinks().get(s.getLinkId()).getToNode().getCoord());
        }
        // one stop per link
        assertThat(stops.stream().map(TransitStopFacility::getLinkId).distinct().count()).isEqualTo(stops.size());
        // no street point farther than 150 m from the nearest stop
        assertThat(maxStreetPointDistance(net, stops)).isLessThanOrEqualTo(R + 1e-9);
        assertThat(r.gaps()).isEmpty();
        // the four corners are filled (200 m from the nearest edge stop)
        assertThat(r.fillStops()).isEqualTo(4);
    }

    @Test
    @DisplayName("bus stop of the filtered schedule: own stop on its nearest DRT link; outside the area ignored")
    void busStopAdopted() {
        Network net = StopFixtures.longStreet(1000.0);   // no intersection: the bus stop's link is free
        TransitSchedule sched = StopFixtures.schedule(Map.of(
                "bus_mid", new Coord(600, 510),
                "bus_far", new Coord(99_999, 99_999)));  // outside the area
        VirtualStopGenerator.Result r = VirtualStopGenerator.run(net, StopFixtures.square(5000), sched,
                DrtStops.MAX_SPACING_M);

        Link nearest = NetworkUtils.getNearestLinkExactly(net, new Coord(600, 510));
        TransitStopFacility adopted = stopOnLink(r.stops(), nearest.getId());
        assertThat(adopted.getAttributes().getAttribute(VirtualStopGenerator.ATTR_BUS_STOP)).isEqualTo("bus_mid");
        assertThat(adopted.getAttributes().getAttribute(VirtualStopGenerator.ATTR_SOURCE)).isEqualTo("busStop");
        assertThat(r.busStopsNew()).isEqualTo(1);
        assertThat(r.busStopsMerged()).isZero();
        assertThat(r.busStopsSkippedIneligible()).as("outside the area is not 'ineligible'").isZero();
        assertThat(r.stops()).noneMatch(s -> "bus_far".equals(s.getAttributes().getAttribute(VirtualStopGenerator.ATTR_BUS_STOP)));
        assertThat(r.stops().stream().map(TransitStopFacility::getLinkId).distinct().count()).isEqualTo(r.stops().size());
    }

    @Test
    @DisplayName("bus stop whose nearest link already has a stop: no second stop on that link, the stop is tagged")
    void busStopOnATakenLinkIsMerged() {
        Network net = StopFixtures.grid(5, 200.0);
        Coord at = new Coord(210, 104);
        Link nearest = NetworkUtils.getNearestLinkExactly(net, at);
        VirtualStopGenerator.Result without = VirtualStopGenerator.run(net, StopFixtures.square(5000), null,
                DrtStops.MAX_SPACING_M);
        boolean taken = without.stops().stream().anyMatch(s -> s.getLinkId().equals(nearest.getId()));

        VirtualStopGenerator.Result r = VirtualStopGenerator.run(net, StopFixtures.square(5000),
                StopFixtures.schedule(Map.of("bus_mid", at)), DrtStops.MAX_SPACING_M);

        TransitStopFacility s = stopOnLink(r.stops(), nearest.getId());
        assertThat(s.getAttributes().getAttribute(VirtualStopGenerator.ATTR_BUS_STOP)).isEqualTo("bus_mid");
        assertThat(r.busStopsNew() + r.busStopsMerged()).isEqualTo(1);
        assertThat(r.busStopsMerged()).isEqualTo(taken ? 1 : 0);
        assertThat(r.stops().stream().map(TransitStopFacility::getLinkId).distinct().count()).isEqualTo(r.stops().size());
    }

    private static TransitStopFacility stopOnLink(List<TransitStopFacility> stops, Id<Link> link) {
        return stops.stream().filter(s -> s.getLinkId().equals(link)).findFirst()
                .orElseThrow(() -> new AssertionError("no stop on link " + link));
    }

    @Test
    @DisplayName("1-km link without a cross street: gap in the report; the two end stops sit on different links")
    void longLinkGap() {
        Network net = StopFixtures.longStreet(1000.0);
        VirtualStopGenerator.Result r = VirtualStopGenerator.run(net, StopFixtures.square(5000), null,
                DrtStops.MAX_SPACING_M);

        assertThat(r.stops()).hasSize(2);
        assertThat(r.stops().get(0).getLinkId()).isNotEqualTo(r.stops().get(1).getLinkId());
        assertThat(r.gaps()).extracting(VirtualStopGenerator.Gap::linkId)
                .containsExactlyInAnyOrder(Id.createLinkId("ab"), Id.createLinkId("ba"));
        assertThat(r.gaps()).allSatisfy(g -> {
            assertThat(g.uncoveredPoints()).isPositive();
            assertThat(g.maxDistanceM()).isGreaterThan(R).isLessThanOrEqualTo(500.0 + 1e-9);
        });
        assertThat(r.gapStreets()).isEqualTo(1);
    }

    @Test
    @DisplayName("the two end stops of the long link give a real DRT trip, not the same-link fallback")
    void longLinkEndStopsGiveARealDrtTrip() {
        Network net = StopFixtures.longStreet(1000.0);
        List<TransitStopFacility> stops = VirtualStopGenerator.generate(net, StopFixtures.square(5000), null,
                DrtStops.MAX_SPACING_M);
        var drtStops = stops.stream().map(DrtStopFacilityImpl::createFromFacility).toList();
        ClosestAccessEgressFacilityFinder finder = new ClosestAccessEgressFacilityFinder(600.0, net,
                QuadTrees.createQuadTree(drtStops));
        RoutingModule main = req -> {
            Leg leg = PopulationUtils.createLeg(TransportMode.drt);
            leg.setDepartureTime(req.getDepartureTime());
            leg.setTravelTime(100.0);
            leg.setRoute(org.matsim.core.population.routes.RouteUtils.createGenericRouteImpl(
                    req.getFromFacility().getLinkId(), req.getToFacility().getLinkId()));
            return List.of(leg);
        };
        RoutingModule walk = req -> {
            Leg leg = PopulationUtils.createLeg(TransportMode.walk);
            leg.setDepartureTime(req.getDepartureTime());
            leg.setTravelTime(60.0);
            leg.setRoute(org.matsim.core.population.routes.RouteUtils.createGenericRouteImpl(
                    req.getFromFacility().getLinkId(), req.getToFacility().getLinkId()));
            return List.of(leg);
        };
        DvrpRoutingModule router = new DvrpRoutingModule(main, walk, walk, finder, TransportMode.drt,
                TimeInterpretation.create(ConfigUtils.createConfig()));
        Person person = PopulationUtils.getFactory().createPerson(Id.createPersonId("pax"));
        Link ab = net.getLinks().get(Id.createLinkId("ab"));
        Facility from = FacilitiesUtils.wrapLinkAndCoord(ab, new Coord(130, 520));
        Facility to = FacilitiesUtils.wrapLinkAndCoord(ab, new Coord(1070, 480));

        List<? extends PlanElement> trip = router.calcRoute(DefaultRoutingRequest.withoutAttributes(from, to, 8 * 3600.0, person));

        assertThat(trip).as("access and egress stop on different links: no null (walk fallback)").isNotNull();
        assertThat(TripStructureUtils.getLegs(trip)).extracting(Leg::getMode)
                .containsExactly(TransportMode.walk, TransportMode.drt, TransportMode.walk);
    }

    @Test
    @DisplayName("stop file: written as a transit schedule of stop facilities and read back unchanged")
    void stopFileRoundTrip(@TempDir Path dir) {
        Network net = StopFixtures.grid(3, 200.0);
        List<TransitStopFacility> stops = VirtualStopGenerator.generate(net, StopFixtures.square(5000), null,
                DrtStops.MAX_SPACING_M);
        Path file = dir.resolve("drt-stops.xml");
        VirtualStopGenerator.write(stops, file);
        List<TransitStopFacility> back = VirtualStopGenerator.read(file);
        assertThat(back).hasSameSizeAs(stops);
        Map<String, String> written = stops.stream().collect(Collectors.toMap(s -> s.getId().toString(),
                s -> s.getLinkId() + "@" + s.getCoord() + "#" + s.getAttributes().getAttribute(VirtualStopGenerator.ATTR_SOURCE)));
        Map<String, String> read = back.stream().collect(Collectors.toMap(s -> s.getId().toString(),
                s -> s.getLinkId() + "@" + s.getCoord() + "#" + s.getAttributes().getAttribute(VirtualStopGenerator.ATTR_SOURCE)));
        assertThat(read).isEqualTo(written);
        // deterministic: a second generation writes the same bytes
        Path again = dir.resolve("drt-stops-2.xml");
        VirtualStopGenerator.write(VirtualStopGenerator.generate(net, StopFixtures.square(5000), null,
                DrtStops.MAX_SPACING_M), again);
        assertThat(file).hasSameBinaryContentAs(again);
    }

    @Test
    @DisplayName("coverage report: shares within 150 m and the router radius, outliers, required radius, gaps")
    void coverageReport(@TempDir Path dir) throws Exception {
        Network net = StopFixtures.longStreet(1000.0);
        VirtualStopGenerator.Result r = VirtualStopGenerator.run(net, StopFixtures.square(5000), null,
                DrtStops.MAX_SPACING_M);
        // stops at (100,500) and (1100,500)
        Population pop = PopulationUtils.createPopulation(ConfigUtils.createConfig());
        PopulationFactory pf = pop.getFactory();
        addPerson(pop, pf, "p_at", new Coord(100, 500), new Coord(220, 500));       // 0 m, 120 m
        addPerson(pop, pf, "p_mid", new Coord(500, 500), new Coord(800, 500));      // 400 m, 300 m
        addPerson(pop, pf, "p_far", new Coord(600, 1200), new Coord(100, 400));     // ~860 m, 100 m
        addPerson(pop, pf, "p_out", new Coord(99_999, 0), new Coord(1100, 500));    // outside area (skipped), 0 m
        addPerson(pop, pf, "parcel_d_1", new Coord(600, 3000), new Coord(600, 3000)); // parcels are door to door: skipped

        Path out = dir.resolve("run_drt_stop_coverage.csv");
        StopCoverageReport.Summary s = StopCoverageReport.write(pop, r, StopFixtures.square(5000), 500.0, out);

        assertThat(s.activitiesInArea()).isEqualTo(7);
        assertThat(s.withinPlacementTarget()).isEqualTo(4);        // 0, 120, 100, 0
        assertThat(s.withinRouterRadius()).isEqualTo(6);           // all but ~860 m
        assertThat(s.beyondRouterRadius()).isEqualTo(1);
        double far = CoordUtils.calcEuclideanDistance(new Coord(600, 1200), new Coord(100, 500));
        assertThat(s.maxDistanceM()).isCloseTo(far, org.assertj.core.data.Offset.offset(1e-6));
        assertThat(s.requiredPaxMaxWalkM()).isEqualTo(Math.ceil(far) + 50.0);
        assertThat(s.gapLinks()).isEqualTo(2);
        assertThat(s.gapStreets()).isEqualTo(1);

        String summary = Files.readString(out);
        assertThat(summary).contains("activities_in_area;7").contains("pax_max_walk_m;500.0")
                .contains("beyond_router_radius;1").contains("gap_streets;1");
        List<String> outliers = Files.readAllLines(StopCoverageReport.outliersPath(out));
        assertThat(outliers.get(0)).startsWith("person;");
        assertThat(outliers.subList(1, outliers.size()))
                .hasSize(3)                                              // 400, 300, ~860 m
                .anySatisfy(l -> assertThat(l).startsWith("p_far;").endsWith(";true"))
                .anySatisfy(l -> assertThat(l).startsWith("p_mid;").endsWith(";false"));
        assertThat(Files.readAllLines(StopCoverageReport.gapsPath(out))).hasSize(3);  // header + ab + ba
    }

    @Test
    @DisplayName("bus stop in the area whose nearest DRT link ends outside it: skipped and counted, also in the report")
    void busStopOnAnIneligibleLinkIsCounted(@TempDir Path dir) throws Exception {
        Network net = org.matsim.core.network.NetworkUtils.createNetwork();
        var a = net.getFactory().createNode(Id.createNodeId("a"), new Coord(100, 500));
        var b = net.getFactory().createNode(Id.createNodeId("b"), new Coord(1100, 500));
        var x = net.getFactory().createNode(Id.createNodeId("x"), new Coord(100, 100));
        net.addNode(a);
        net.addNode(b);
        net.addNode(x);
        StopFixtures.addLink(net, "ab", a, b);   // ends at b, outside the 600-m square: not a stop link
        StopFixtures.addLink(net, "xa", x, a);   // ends at a, inside
        TransitSchedule sched = StopFixtures.schedule(Map.of("bus_on_ab", new Coord(500, 505)));

        VirtualStopGenerator.Result r = VirtualStopGenerator.run(net, StopFixtures.square(600), sched,
                DrtStops.MAX_SPACING_M);

        assertThat(r.busStopsNew()).isZero();
        assertThat(r.busStopsMerged()).isZero();
        assertThat(r.busStopsSkippedIneligible()).isEqualTo(1);
        Path out = dir.resolve("run_drt_stop_coverage.csv");
        StopCoverageReport.write(PopulationUtils.createPopulation(ConfigUtils.createConfig()), r,
                StopFixtures.square(600), 500.0, out);
        assertThat(Files.readAllLines(out)).contains("bus_stops_skipped_ineligible_link;1");
    }

    @Test
    @DisplayName("coverage report: out-of-area activities of the clipped persons, and how many reach a stop within R")
    void coverageReportCountsOutOfAreaActivities(@TempDir Path dir) throws Exception {
        Network net = StopFixtures.longStreet(1000.0);
        VirtualStopGenerator.Result r = VirtualStopGenerator.run(net, StopFixtures.square(5000), null,
                DrtStops.MAX_SPACING_M);
        // stops at (100,500) and (1100,500); the area is 0..5000
        Population pop = PopulationUtils.createPopulation(ConfigUtils.createConfig());
        PopulationFactory pf = pop.getFactory();
        addPerson(pop, pf, "p_edge", new Coord(-100, 500), new Coord(100, 500));     // out 200 m, in 0 m
        addPerson(pop, pf, "p_out", new Coord(99_999, 0), new Coord(1100, 500));    // out ~98.9 km, in 0 m
        addPerson(pop, pf, "parcel_d_1", new Coord(-50, 500), new Coord(600, 3000)); // parcels: skipped

        Path out = dir.resolve("run_drt_stop_coverage.csv");
        StopCoverageReport.Summary s = StopCoverageReport.write(pop, r, StopFixtures.square(5000), 500.0, out);

        assertThat(s.activitiesInArea()).isEqualTo(2);
        assertThat(s.activitiesOutOfArea()).isEqualTo(2);
        assertThat(s.outOfAreaWithinRouterRadius()).isEqualTo(1);
        assertThat(s.requiredPaxMaxWalkM()).as("the in-area rule stays: required R from in-area activities only")
                .isEqualTo(50.0);
        assertThat(Files.readAllLines(out)).contains("activities_out_of_area;2",
                "out_of_area_within_router_radius;1", "share_out_of_area_within_router_radius;0.5000");
    }

    // ------------------------------------------------------------------------------------------

    private static void addPerson(Population pop, PopulationFactory pf, String id, Coord a, Coord b) {
        Person p = pf.createPerson(Id.createPersonId(id));
        Plan plan = pf.createPlan();
        Activity h = pf.createActivityFromCoord("home", a);
        h.setEndTime(8 * 3600.0);
        plan.addActivity(h);
        plan.addLeg(pf.createLeg(TransportMode.car));
        plan.addActivity(pf.createActivityFromCoord("work", b));
        p.addPlan(plan);
        p.setSelectedPlan(plan);
        pop.addPerson(p);
    }

    /** Largest distance of any 1-m street point (both directions) to its nearest stop. */
    static double maxStreetPointDistance(Network net, List<TransitStopFacility> stops) {
        double max = 0.0;
        for (Link l : net.getLinks().values()) {
            Coord a = l.getFromNode().getCoord();
            Coord b = l.getToNode().getCoord();
            double len = CoordUtils.calcEuclideanDistance(a, b);
            int n = Math.max(1, (int) Math.ceil(len));
            for (int i = 0; i <= n; i++) {
                double f = (double) i / n;
                Coord p = new Coord(a.getX() + f * (b.getX() - a.getX()), a.getY() + f * (b.getY() - a.getY()));
                double best = Double.POSITIVE_INFINITY;
                for (TransitStopFacility s : stops) {
                    best = Math.min(best, CoordUtils.calcEuclideanDistance(p, s.getCoord()));
                }
                max = Math.max(max, best);
            }
        }
        return max;
    }
}
