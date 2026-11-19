package hagrid.lausitz.simulation;

import hagrid.lausitz.drt.DrtFleetGenerator;
import hagrid.lausitz.drt.DrtE2eFixtures;
import hagrid.core.util.PopulationClipper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.locationtech.jts.geom.*;
import org.matsim.api.core.v01.Coord;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.Scenario;
import org.matsim.api.core.v01.TransportMode;
import org.matsim.api.core.v01.network.*;
import org.matsim.api.core.v01.population.*;
import org.matsim.contrib.drt.routing.DrtRoute;
import org.matsim.contrib.drt.run.MultiModeDrtConfigGroup;
import org.matsim.core.config.ConfigUtils;
import org.matsim.core.network.NetworkUtils;
import org.matsim.core.network.io.NetworkWriter;
import org.matsim.core.population.PopulationUtils;
import org.matsim.run.prepare.PrepareNetwork;

import java.net.URL;
import java.nio.file.Path;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Unit test for {@link DrtScenarioBuilder}.
 * <p>
 * Drives the package-private path-based {@code build(...)} overload with temp-dir
 * fixtures produced by the same helpers used in {@code DrtBaselineIntegrationTest}.
 * Asserts that the returned {@link Scenario} has:
 * <ul>
 *   <li>a non-empty population (proves plans were loaded)</li>
 *   <li>at least one network link carrying the {@code drt} mode (proves PrepareNetwork.prepareDrtNetwork
 *       ran and ScenarioUtils.loadScenario loaded the augmented network)</li>
 *   <li>the {@link DrtRoute} route-factory registered on the population factory (proves
 *       the two-step create+register+load pattern was used)</li>
 * </ul>
 */
@DisplayName("DrtScenarioBuilder")
class DrtScenarioBuilderTest {

    /** Deliberately != the default (12), so a dropped or defaulted drtThreads shows up. */
    private static final int DRT_THREADS = 8;

    /** Size of the square service area (metres). All fixture nodes are inside this box. */
    private static final double AREA_SIZE = 2000.0;

    @Test
    @DisplayName("buildsDrtOnlyScenario — returns Scenario with drt-mode links and non-empty population")
    void buildsDrtOnlyScenario(@TempDir Path tmp) throws Exception {

        // --- 1. tiny grid network (all inside the 0..2000 service area) ---
        Network rawNet = buildGrid();
        Path rawNetFile = tmp.resolve("raw_network.xml.gz");
        new NetworkWriter(rawNet).write(rawNetFile.toString());

        // --- 2. Run PrepareNetwork.prepareDrtNetwork to produce a drt-annotated network ---
        Geometry area = square(AREA_SIZE);
        Path serviceAreaShp = tmp.resolve("service_area.shp");
        DrtE2eFixtures.writeSquareShapefile(serviceAreaShp, AREA_SIZE);
        // in place, exactly as LausitzDrtPreprocessor does; rawNet is already written above
        PrepareNetwork.prepareDrtNetwork(rawNet, serviceAreaShp.toString());
        Network drtNet = rawNet;
        Path drtNetFile = tmp.resolve("drt_network.xml.gz");
        new NetworkWriter(drtNet).write(drtNetFile.toString());

        // --- 3. Fleet ---
        Path fleetFile = tmp.resolve("fleet.xml.gz");
        DrtFleetGenerator.write(drtNet, 4, 8, 0.0, 86400.0, fleetFile);

        // --- 4. Clipped population ---
        Population pop = buildDemand(rawNet);
        Path rawPlansFile = tmp.resolve("raw_plans.xml.gz");
        PopulationUtils.writePopulation(pop, rawPlansFile.toString());
        Path clippedPlansFile = tmp.resolve("clipped_plans.xml.gz");
        PopulationUtils.writePopulation(PopulationClipper.clip(pop, area), clippedPlansFile.toString());

        // --- 5. Base config — use the portable test fixture on the classpath ---
        URL cfgUrl = DrtScenarioBuilderTest.class.getClassLoader()
                .getResource("lausitz-native-like.config.xml");
        assertThat(cfgUrl).as("test fixture lausitz-native-like.config.xml must be on the test classpath")
                .isNotNull();
        String baseConfig = cfgUrl.toString();

        String outDir = tmp.resolve("matsim").toString();

        // --- 6. Invoke the path-based build overload (seed-aware 12-arg variant, review F3:
        // this is the exact overload the HAGRIDSimulationConfig path delegates to, so the
        // seed assertion below covers the real DRT simulation path) ---
        long seed = 20260728L;   // deliberately != the base-config/MATSim default (4711)
        Scenario scenario = DrtScenarioBuilder.build(
                baseConfig,
                drtNetFile.toString(),
                clippedPlansFile.toString(),
                "UNUSED_door2door.shp",  // service area shp — overridden to door2door below
                fleetFile.toString(),
                /*railScheduleFile*/ null, /*railTransitVehiclesFile*/ null, /*vehicleTypesFile*/ null,
                outDir,
                "DRT_TEST_BUILD",
                0,
                seed,
                DRT_THREADS);

        // Override operational scheme to door2door so no real shapefile is needed.
        // (The Config was already built by LausitzDrtConfigurator; the scenario was loaded from it.)
        // We inspect what was loaded, not re-run the controler, so no override is needed here.

        // --- Assertions ---
        // (a) Non-empty population
        assertThat(scenario.getPopulation().getPersons())
                .as("population must be non-empty after loadScenario")
                .isNotEmpty();

        // (b) At least one link carries the drt mode
        boolean hasDrtLink = scenario.getNetwork().getLinks().values().stream()
                .anyMatch(l -> l.getAllowedModes().contains(TransportMode.drt));
        assertThat(hasDrtLink)
                .as("network must have at least one link with allowed mode 'drt'")
                .isTrue();

        // (c) DrtRoute factory is registered (proves the two-step pattern was used).
        // RouteFactories.getRouteClassForType(type) returns non-null when the factory is registered.
        Class<?> registeredClass = scenario.getPopulation().getFactory().getRouteFactories()
                .getRouteClassForType(DrtRoute.ROUTE_TYPE);
        assertThat(registeredClass)
                .as("DrtRoute route factory must be registered (getRouteClassForType(ROUTE_TYPE) != null)")
                .isNotNull()
                .isEqualTo(DrtRoute.class);

        // (d) F3 load-bearing assertion: the runner seed genuinely reaches the built MATSim
        // config (AbstractController resets MatsimRandom from it every iteration) — it must
        // override whatever the base config pins.
        assertThat(scenario.getConfig().global().getRandomSeed())
                .as("runner seed must reach config.global().randomSeed on the DRT path")
                .isEqualTo(seed);

        // (e) drtThreads travels builder -> configurator -> composer into the DRT group.
        assertThat(MultiModeDrtConfigGroup.get(scenario.getConfig()).getModalElements()
                .iterator().next().getNumberOfThreads())
                .as("drtThreads must reach DrtConfigGroup.numberOfThreads on the DRT path")
                .isEqualTo(DRT_THREADS);
    }

    // -------------------------------------------------------------------------
    // Fixture helpers (mirrors DrtBaselineIntegrationTest)
    // -------------------------------------------------------------------------

    private Geometry square(double size) {
        GeometryFactory gf = new GeometryFactory();
        return gf.createPolygon(new Coordinate[]{
                new Coordinate(0, 0), new Coordinate(size, 0),
                new Coordinate(size, size), new Coordinate(0, size), new Coordinate(0, 0)});
    }

    private Network buildGrid() {
        Network n = NetworkUtils.createNetwork();
        NetworkFactory f = n.getFactory();
        double[][] xy = {{100, 100}, {1000, 100}, {1000, 1000}, {100, 1000}};
        Node[] nodes = new Node[4];
        for (int i = 0; i < 4; i++) {
            nodes[i] = f.createNode(Id.createNodeId("n" + i), new Coord(xy[i][0], xy[i][1]));
            n.addNode(nodes[i]);
        }
        for (int i = 0; i < 4; i++) {
            addLink(n, f, "l" + i, nodes[i], nodes[(i + 1) % 4]);
            addLink(n, f, "l" + i + "r", nodes[(i + 1) % 4], nodes[i]);
        }
        return n;
    }

    private void addLink(Network n, NetworkFactory f, String id, Node a, Node b) {
        Link l = f.createLink(Id.createLinkId(id), a, b);
        l.setLength(1000);
        l.setFreespeed(13.9);
        l.setCapacity(1800);
        l.setNumberOfLanes(1);
        l.setAllowedModes(Set.of("car"));
        n.addLink(l);
    }

    @Test
    void scenarioBuilderCarriesDrtThreads(@TempDir Path tmp) {
        // The production entry point build(cfg) must hand cfg.getDrtThreads() to the path-based
        // build. A real run needs the whole input tree, so capture the call instead of running it.
        hagrid.core.simulation.HAGRIDSimulationConfig cfg =
                hagrid.core.simulation.SimulationRunnerUtils.parseScenario(
                        "concept=drt_baseline,date=2025-05-13,maxIter=3,drtThreads=8");
        int[] seen = {-1};
        DrtScenarioBuilder.build(cfg, (a, b, c, d, e, f, g, h, i, j, k, seed, drtThreads) -> {
            seen[0] = drtThreads;
            // a real Scenario: build(cfg) applies the DRT-04 switch to its config
            return org.matsim.core.scenario.ScenarioUtils.createScenario(ConfigUtils.createConfig());
        });
        assertThat(seen[0]).as("build(cfg) must pass cfg.getDrtThreads() (8), not a default")
                .isEqualTo(8);
    }

    @Test
    @DisplayName("build(cfg) applies drtAscOffset to the composed config: drt ASC = pt ASC + offset")
    void scenarioBuilderAppliesDrtAscOffset() {
        for (double offset : new double[]{0.0, -1.5}) {
            hagrid.core.simulation.HAGRIDSimulationConfig cfg =
                    hagrid.core.simulation.SimulationRunnerUtils.parseScenario(
                            "concept=drt_baseline,date=2025-05-13,maxIter=3,drtAscOffset=" + offset);
            Scenario scenario = DrtScenarioBuilder.build(cfg, (a, b, c, d, e, f, g, h, i, j, k, l, m) -> {
                org.matsim.core.config.Config config = ConfigUtils.createConfig();
                config.scoring().getModes().get(TransportMode.pt).setConstant(-1.3);
                hagrid.lausitz.drt.DrtConfigComposer.composeConfig(config, "a.shp", "f.xml", 12);
                return org.matsim.core.scenario.ScenarioUtils.createScenario(config);
            });
            assertThat(scenario.getConfig().scoring().getModes().get(TransportMode.drt).getConstant())
                    .as("offset %s", offset).isEqualTo(-1.3 + offset);
            assertThat(scenario.getConfig().scoring().getModes().get(TransportMode.pt).getConstant())
                    .isEqualTo(-1.3);
        }
    }

    @Test
    @DisplayName("build(cfg) applies paxStopTimes: harmann -> configured stop duration 28 s, legacy keeps 60 s")
    void scenarioBuilderAppliesPaxStopTimes() {
        for (String key : new String[]{"legacy", "harmann"}) {
            hagrid.core.simulation.HAGRIDSimulationConfig cfg =
                    hagrid.core.simulation.SimulationRunnerUtils.parseScenario(
                            "concept=drt_baseline,date=2025-05-13,maxIter=3,paxStopTimes=" + key);
            Scenario scenario = DrtScenarioBuilder.build(cfg, (a, b, c, d, e, f, g, h, i, j, k, l, m) -> {
                org.matsim.core.config.Config config = ConfigUtils.createConfig();
                hagrid.lausitz.drt.DrtConfigComposer.composeConfig(config, "a.shp", "f.xml", 12);
                return org.matsim.core.scenario.ScenarioUtils.createScenario(config);
            });
            assertThat(org.matsim.contrib.drt.run.MultiModeDrtConfigGroup.get(scenario.getConfig())
                    .getModalElements().iterator().next().getStopDuration())
                    .as(key).isEqualTo(key.equals("harmann") ? 28.0 : 60.0);
        }
    }

    @Test
    @DisplayName("build(cfg) applies the detour keys: on adds the 'passenger' constraint set, off keeps one set")
    void scenarioBuilderAppliesPassengerDetourLimit() {
        for (String extra : new String[]{"", ",drtMaxDetourAlpha=2.0,drtMaxAbsoluteDetourS=900",
                ",drtMaxDetourAlpha=2.0,drtMaxAbsoluteDetourS=900,drtMaxPickupDelayS=0"}) {
            hagrid.core.simulation.HAGRIDSimulationConfig cfg =
                    hagrid.core.simulation.SimulationRunnerUtils.parseScenario(
                            "concept=drt_baseline,date=2025-05-13,maxIter=3" + extra);
            Scenario scenario = DrtScenarioBuilder.build(cfg, (a, b, c, d, e, f, g, h, i, j, k, l, m) -> {
                org.matsim.core.config.Config config = ConfigUtils.createConfig();
                hagrid.lausitz.drt.DrtConfigComposer.composeConfig(config, "a.shp", "f.xml", 12);
                return org.matsim.core.scenario.ScenarioUtils.createScenario(config);
            });
            var sets = org.matsim.contrib.drt.run.MultiModeDrtConfigGroup.get(scenario.getConfig())
                    .getModalElements().iterator().next()
                    .addOrGetDrtOptimizationConstraintsParams().getDrtOptimizationConstraintsSets();
            if (extra.isEmpty()) {
                assertThat(sets).as("off").singleElement().satisfies(s -> assertThat(s.name).isEqualTo("default"));
            } else {
                assertThat(sets).as("on").extracting(s -> s.name).containsExactly("default", "passenger");
                var pax = (org.matsim.contrib.drt.optimizer.constraints.DrtOptimizationConstraintsSetImpl) sets.get(1);
                assertThat(pax.maxDetourAlpha).isEqualTo(2.0);
                assertThat(pax.maxAbsoluteDetour).isEqualTo(900.0);
                assertThat(pax.maxAllowedPickupDelay).as(extra)
                        .isEqualTo(extra.contains("drtMaxPickupDelayS") ? 0.0 : Double.POSITIVE_INFINITY);
                assertThat(((org.matsim.contrib.drt.optimizer.constraints.DrtOptimizationConstraintsSetImpl) sets.get(0))
                        .maxAllowedPickupDelay).as("parcels' default set untouched").isEqualTo(Double.POSITIVE_INFINITY);
            }
        }
    }

    private Population buildDemand(Network net) {
        Population pop = PopulationUtils.createPopulation(ConfigUtils.createConfig());
        PopulationFactory pf = pop.getFactory();
        for (int i = 0; i < 3; i++) {
            Person p = pf.createPerson(Id.createPersonId("p" + i));
            Plan plan = pf.createPlan();
            Activity h = pf.createActivityFromCoord("home", new Coord(150, 150));
            h.setEndTime(8 * 3600 + i * 60);
            plan.addActivity(h);
            Leg leg = pf.createLeg(TransportMode.walk);
            plan.addLeg(leg);
            plan.addActivity(pf.createActivityFromCoord("work", new Coord(950, 950)));
            p.addPlan(plan);
            p.setSelectedPlan(plan);
            pop.addPerson(p);
        }
        return pop;
    }
}
