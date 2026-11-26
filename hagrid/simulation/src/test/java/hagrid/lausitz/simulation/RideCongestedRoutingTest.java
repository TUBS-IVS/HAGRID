package hagrid.lausitz.simulation;

import hagrid.core.simulation.HAGRIDSimulationConfig;
import hagrid.core.simulation.SimulationRunnerUtils;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.api.io.TempDir;
import org.matsim.api.core.v01.Coord;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.Scenario;
import org.matsim.api.core.v01.TransportMode;
import org.matsim.api.core.v01.network.Link;
import org.matsim.api.core.v01.network.Network;
import org.matsim.api.core.v01.network.Node;
import org.matsim.api.core.v01.population.Activity;
import org.matsim.api.core.v01.population.Leg;
import org.matsim.api.core.v01.population.Person;
import org.matsim.api.core.v01.population.Plan;
import org.matsim.api.core.v01.population.PopulationFactory;
import org.matsim.core.config.Config;
import org.matsim.core.config.ConfigUtils;
import org.matsim.core.config.groups.ReplanningConfigGroup;
import org.matsim.core.config.groups.ScoringConfigGroup;
import org.matsim.core.controler.AbstractModule;
import org.matsim.core.controler.Controler;
import org.matsim.core.controler.OutputDirectoryHierarchy;
import org.matsim.core.population.routes.NetworkRoute;
import org.matsim.core.router.util.TravelTime;
import org.matsim.testcases.MatsimTestUtils;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * DRT-03 ({@code rideCongested}, plan Task A20): {@code ride} routed on the congested car travel
 * time AND with the car travel disutility, the two bindings of the native
 * {@code LausitzScenario$1.install()}.
 *
 * <p>Proof by route choice on competing paths (spec DRT-03), not by travel-time values: between
 * A and B a slow-short link {@code s} (1000 m, 10 m/s, free flow 100 s) competes with a fast-long
 * detour {@code l1}+{@code l2} (3000 m, 25 m/s, 120 s). The car travel time is congested on
 * {@code s} (1000 s), which makes the long path the car's choice. The ride scoring charges a
 * steep distance rate (car: none), so ride's OWN disutility keeps the short path even on the
 * congested time. Hence each of the two bindings alone leaves ride on {@code s}; only both
 * together put ride on the car's path:</p>
 * <pre>
 *   travel time    disutility   ride path
 *   free flow      ride         s        (switch off, today)
 *   congested car  ride         s        (travel-time binding only)
 *   free flow      car          s        (disutility binding only)
 *   congested car  car          l1, l2   (switch on = car path)
 * </pre>
 */
@DisplayName("rideCongested (DRT-03)")
class RideCongestedRoutingTest {

    private static final String BASE = "concept=drt_baseline,date=2025-05-13,maxIter=3";
    private static final Id<Link> SHORT = Id.createLinkId("s");
    private static final List<Id<Link>> LONG = List.of(Id.createLinkId("l1"), Id.createLinkId("l2"));

    /** MATSim output (log files stay open until shutdown, which a JUnit TempDir cannot delete). */
    @RegisterExtension
    MatsimTestUtils utils = new MatsimTestUtils();

    // ---------------------------------------------------------------- route choice

    @Test
    @DisplayName("switch on: ride takes the car's congested-time path (fast-long), not the free-flow one")
    void onRideFollowsCar() {
        HAGRIDSimulationConfig cfg = SimulationRunnerUtils.parseScenario(BASE + ",rideCongested=true");
        Routes r = route(cfg);
        assertThat(r.car).as("car on congested time").isEqualTo(LONG);
        assertThat(r.ride).as("ride with both bindings").isEqualTo(r.car);
    }

    @Test
    @DisplayName("switch off: ride keeps today's free-flow route (slow-short) while car detours")
    void offRideStaysFreeFlow() {
        HAGRIDSimulationConfig cfg = SimulationRunnerUtils.parseScenario(BASE);
        Routes r = route(cfg);
        assertThat(r.car).as("car on congested time").isEqualTo(LONG);
        assertThat(r.ride).as("ride today").isEqualTo(List.of(SHORT));
    }

    @Test
    @DisplayName("install: no-op (false) when off, true when on")
    void installReturn() {
        HAGRIDSimulationConfig off = SimulationRunnerUtils.parseScenario(BASE);
        HAGRIDSimulationConfig on = SimulationRunnerUtils.parseScenario(BASE + ",rideCongested=true");
        assertThat(RideCongested.install(controler(), off)).isFalse();
        assertThat(RideCongested.install(controler(), on)).isTrue();
    }

    // ---------------------------------------------------------------- key, concept guard, metadata

    @Test
    @DisplayName("parser: default false, true/false carried, garbage rejected")
    void parserKey() {
        assertThat(SimulationRunnerUtils.parseScenario(BASE).isRideCongested()).isFalse();
        assertThat(SimulationRunnerUtils.parseScenario(BASE + ",rideCongested=true").isRideCongested()).isTrue();
        assertThat(SimulationRunnerUtils.parseScenario(BASE + ",rideCongested=false").isRideCongested()).isFalse();
        assertThatThrownBy(() -> SimulationRunnerUtils.parseScenario(BASE + ",rideCongested=maybe"))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("rideCongested");
        for (String concept : List.of("drt_sharedUse,tag=x", "drt_modular")) {
            assertThat(SimulationRunnerUtils.parseScenario("concept=" + concept
                    + ",date=2025-05-13,maxIter=3,rideCongested=true").isRideCongested()).isTrue();
        }
    }

    @Test
    @DisplayName("model-fidelity switches set true on a non-DRT concept are rejected (no 'true' in metadata)")
    void nonDrtConceptRejected() {
        for (String key : List.of("rideCongested", "incomeDependentMoney")) {
            for (String spec : List.of("concept=lmd_baseline,date=2025-05-13,maxIter=3",
                    "concept=basecase,date=2025-05-13")) {
                assertThatThrownBy(() -> SimulationRunnerUtils.parseScenario(spec + "," + key + "=true"))
                        .as(spec + " " + key)
                        .isInstanceOf(IllegalArgumentException.class).hasMessageContaining(key)
                        .hasMessageContaining("DRT");
                // false stays accepted: it is the state the concept runs in anyway
                SimulationRunnerUtils.parseScenario(spec + "," + key + "=false");
            }
        }
    }

    @Test
    @DisplayName("run_metadata.json: ride_congested true/false on DRT; both switches null on a non-DRT concept")
    void metadata(@TempDir Path dir) throws Exception {
        HAGRIDSimulationConfig off = SimulationRunnerUtils.parseScenario(BASE);
        String offJson = Files.readString(RunMetadataWriter.write(off, Files.createDirectories(dir.resolve("off")), null));
        assertThat(offJson).containsPattern("\"ride_congested\"\\s*:\\s*false");

        HAGRIDSimulationConfig on = SimulationRunnerUtils.parseScenario(BASE + ",rideCongested=true");
        String onJson = Files.readString(RunMetadataWriter.write(on, Files.createDirectories(dir.resolve("on")), null));
        assertThat(onJson).containsPattern("\"ride_congested\"\\s*:\\s*true");

        // A programmatic config bypasses the parser guard: the writer still records null, not true.
        HAGRIDSimulationConfig lmd = new HAGRIDSimulationConfig("lmd_baseline",
                java.time.LocalDate.of(2025, 5, 13), 3, 1, false, 0.0, 1.0, "",
                hagrid.core.util.StudyArea.LAUSITZ_HOYERSWERDA, 20, true, true, 600.0, false, 1337L,
                0.5, 3600, List.of(), 300, 0, List.of(),
                hagrid.lausitz.modular.Modular.DEFAULT_BUDGET_MODE,
                hagrid.lausitz.modular.Modular.DEFAULT_BUDGET_SMOOTHING,
                hagrid.lausitz.modular.Modular.DEFAULT_BUDGET_HEADROOM,
                hagrid.lausitz.modular.Modular.DEFAULT_BUDGET_URGENCY_LEAD_S,
                HAGRIDSimulationConfig.DEFAULT_DRT_THREADS, true, true);
        String lmdJson = Files.readString(RunMetadataWriter.write(lmd, Files.createDirectories(dir.resolve("lmd")), null));
        assertThat(lmdJson).containsPattern("\"ride_congested\"\\s*:\\s*null")
                .containsPattern("\"income_dependent_money\"\\s*:\\s*null");
    }

    // ---------------------------------------------------------------- helpers

    private record Routes(List<Id<Link>> car, List<Id<Link>> ride) {}

    /**
     * Runs iteration 0 (PrepareForSim routes both legs through the injected TripRouter) with the
     * car travel time congested on {@code s}, then returns the inner links of both routes.
     */
    private Routes route(HAGRIDSimulationConfig cfg) {
        Controler controler = controler();
        TravelTime congested = (link, time, person, vehicle) -> link.getId().equals(SHORT)
                ? 1000.0 : link.getLength() / link.getFreespeed();
        controler.addOverridingModule(new AbstractModule() {
            @Override
            public void install() {
                addTravelTimeBinding(TransportMode.car).toInstance(congested);
            }
        });
        RideCongested.install(controler, cfg);
        controler.run();
        return new Routes(innerLinks(controler, "car"), innerLinks(controler, "ride"));
    }

    private static List<Id<Link>> innerLinks(Controler controler, String personId) {
        Person p = controler.getScenario().getPopulation().getPersons().get(Id.createPersonId(personId));
        Leg leg = (Leg) p.getSelectedPlan().getPlanElements().get(1);
        assertThat(leg.getMode()).isEqualTo(personId);
        return new ArrayList<>(((NetworkRoute) leg.getRoute()).getLinkIds());
    }

    /**
     * o -> A, then A -> B either via s (short, slow) or l1, l2 (long, fast), then B -> d. Ride is a
     * network mode as in the native Lausitz config ({@code networkModes=car,ride,...}), teleported
     * along its network route (not a qsim main mode). Routing randomness 0 (deterministic choice).
     */
    private Controler controler() {
        Config config = ConfigUtils.createConfig();
        config.controller().setOutputDirectory(utils.getOutputDirectory());
        config.controller().setLastIteration(0);
        config.controller().setOverwriteFileSetting(
                OutputDirectoryHierarchy.OverwriteFileSetting.deleteDirectoryIfExists);
        config.controller().setCreateGraphsInterval(0);
        config.controller().setDumpDataAtEnd(false);
        ReplanningConfigGroup.StrategySettings keep = new ReplanningConfigGroup.StrategySettings();
        keep.setStrategyName("ChangeExpBeta");
        keep.setWeight(1.0);
        config.replanning().addStrategySettings(keep);
        config.routing().setNetworkModes(Set.of(TransportMode.car, TransportMode.ride));
        config.routing().removeTeleportedModeParams(TransportMode.ride);
        config.routing().setRoutingRandomness(0.0);
        ScoringConfigGroup.ActivityParams h = new ScoringConfigGroup.ActivityParams("h");
        h.setTypicalDuration(12 * 3600.0);
        config.scoring().addActivityParams(h);
        config.scoring().setMarginalUtilityOfMoney(1.0);
        config.scoring().getOrCreateModeParams(TransportMode.car).setMonetaryDistanceRate(0.0);
        // ride: 0.01 util per metre -> s 10, l1+l2 30; dominates any time difference here
        config.scoring().getOrCreateModeParams(TransportMode.ride).setMonetaryDistanceRate(-0.01);

        Scenario scenario = org.matsim.core.scenario.ScenarioUtils.createScenario(config);
        Network net = scenario.getNetwork();
        Node n0 = node(net, "0", -1000, 0);
        Node a = node(net, "A", 0, 0);
        Node c = node(net, "C", 500, 1400);
        Node b = node(net, "B", 1000, 0);
        Node n9 = node(net, "9", 2000, 0);
        link(net, "o", n0, a, 1000, 25);
        link(net, "s", a, b, 1000, 10);
        link(net, "l1", a, c, 1500, 25);
        link(net, "l2", c, b, 1500, 25);
        link(net, "d", b, n9, 1000, 25);
        // closes the loop (MATSim aborts on a not strongly connected mode network); offers no
        // alternative between A and B
        link(net, "back", n9, n0, 3000, 25);
        PopulationFactory f = scenario.getPopulation().getFactory();
        for (String mode : List.of("car", "ride")) {
            Person p = f.createPerson(Id.createPersonId(mode));
            Plan plan = f.createPlan();
            Activity h1 = f.createActivityFromLinkId("h", Id.createLinkId("o"));
            h1.setEndTime(8 * 3600.0);
            plan.addActivity(h1);
            plan.addLeg(f.createLeg(mode));
            plan.addActivity(f.createActivityFromLinkId("h", Id.createLinkId("d")));
            p.addPlan(plan);
            scenario.getPopulation().addPerson(p);
        }
        return new Controler(scenario);
    }

    private static Node node(Network net, String id, double x, double y) {
        Node n = net.getFactory().createNode(Id.createNodeId(id), new Coord(x, y));
        net.addNode(n);
        return n;
    }

    private static void link(Network net, String id, Node from, Node to, double length, double speed) {
        Link l = net.getFactory().createLink(Id.createLinkId(id), from, to);
        l.setLength(length);
        l.setFreespeed(speed);
        l.setCapacity(3600);
        l.setNumberOfLanes(1);
        l.setAllowedModes(Set.of(TransportMode.car, TransportMode.ride));
        net.addLink(l);
    }
}
