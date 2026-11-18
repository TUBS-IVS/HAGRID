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
import org.matsim.core.config.groups.RoutingConfigGroup.AccessEgressType;
import org.matsim.core.config.groups.ScoringConfigGroup;
import org.matsim.core.controler.Controler;
import org.matsim.core.controler.OutputDirectoryHierarchy;
import org.matsim.core.router.TripStructureUtils;
import org.matsim.testcases.MatsimTestUtils;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * DRT-04 ({@code accessEgressNative}, plan Task A21): network modes with native access/egress walk
 * legs, the line {@code routing().setAccessEgressType(accessEgressModeToLink)} of the native
 * {@code LausitzScenario.prepareConfig}.
 *
 * <p>The switch is driven through the production seam {@link DrtScenarioBuilder#build(
 * HAGRIDSimulationConfig, DrtScenarioBuilder.PathBuild)} (the path build replaced by a mini
 * scenario), then iteration 0 routes an unrouted {@code car} trip through the injected TripRouter
 * (PrepareForSim). On: walk - car - walk; off: the single car leg of today.</p>
 */
@DisplayName("accessEgressNative (DRT-04)")
class AccessEgressNativeTest {

    private static final String BASE = "concept=drt_baseline,date=2025-05-13,maxIter=3";

    /** MATSim output (log files stay open until shutdown, which a JUnit TempDir cannot delete). */
    @RegisterExtension
    MatsimTestUtils utils = new MatsimTestUtils();

    // ---------------------------------------------------------------- config + routed trip

    @Test
    @DisplayName("switch on: accessEgressModeToLink, and the car trip gets walk access and egress legs")
    void onWalkLegs() {
        HAGRIDSimulationConfig cfg = SimulationRunnerUtils.parseScenario(BASE + ",accessEgressNative=true");
        Scenario scenario = DrtScenarioBuilder.build(cfg, (a, b, c, d, e, f, g, h, i, j, k, l, m) -> mini());
        assertThat(scenario.getConfig().routing().getAccessEgressType())
                .isEqualTo(AccessEgressType.accessEgressModeToLink);

        List<Leg> legs = routedCarTrip(scenario);
        assertThat(legs).extracting(Leg::getMode)
                .containsExactly(TransportMode.walk, TransportMode.car, TransportMode.walk);
        assertThat(legs).allSatisfy(leg ->
                assertThat(TripStructureUtils.getRoutingMode(leg)).isEqualTo(TransportMode.car));
    }

    @Test
    @DisplayName("switch off: accessEgressType none, the car trip is the single car leg (today)")
    void offNoWalkLegs() {
        HAGRIDSimulationConfig cfg = SimulationRunnerUtils.parseScenario(BASE);
        Scenario scenario = DrtScenarioBuilder.build(cfg, (a, b, c, d, e, f, g, h, i, j, k, l, m) -> mini());
        assertThat(scenario.getConfig().routing().getAccessEgressType()).isEqualTo(AccessEgressType.none);

        assertThat(routedCarTrip(scenario)).extracting(Leg::getMode).containsExactly(TransportMode.car);
    }

    @Test
    @DisplayName("apply: no-op (false, config untouched) when off, true when on")
    void applyReturn() {
        Config off = ConfigUtils.createConfig();
        assertThat(AccessEgressNative.apply(off, SimulationRunnerUtils.parseScenario(BASE))).isFalse();
        assertThat(off.routing().getAccessEgressType()).isEqualTo(AccessEgressType.none);
        Config on = ConfigUtils.createConfig();
        assertThat(AccessEgressNative.apply(on,
                SimulationRunnerUtils.parseScenario(BASE + ",accessEgressNative=true"))).isTrue();
        assertThat(on.routing().getAccessEgressType()).isEqualTo(AccessEgressType.accessEgressModeToLink);
    }

    // ---------------------------------------------------------------- key, concept guard, metadata

    @Test
    @DisplayName("parser: default false, true/false carried, garbage rejected")
    void parserKey() {
        assertThat(SimulationRunnerUtils.parseScenario(BASE).isAccessEgressNative()).isFalse();
        assertThat(SimulationRunnerUtils.parseScenario(BASE + ",accessEgressNative=true")
                .isAccessEgressNative()).isTrue();
        assertThat(SimulationRunnerUtils.parseScenario(BASE + ",accessEgressNative=false")
                .isAccessEgressNative()).isFalse();
        assertThatThrownBy(() -> SimulationRunnerUtils.parseScenario(BASE + ",accessEgressNative=maybe"))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("accessEgressNative");
        for (String concept : List.of("drt_sharedUse,tag=x", "drt_modular")) {
            assertThat(SimulationRunnerUtils.parseScenario("concept=" + concept
                    + ",date=2025-05-13,maxIter=3,accessEgressNative=true").isAccessEgressNative()).isTrue();
        }
    }

    @Test
    @DisplayName("accessEgressNative=true on a non-DRT concept is rejected; false stays accepted")
    void nonDrtConceptRejected() {
        for (String spec : List.of("concept=lmd_baseline,date=2025-05-13,maxIter=3",
                "concept=basecase,date=2025-05-13")) {
            assertThatThrownBy(() -> SimulationRunnerUtils.parseScenario(spec + ",accessEgressNative=true"))
                    .as(spec).isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("accessEgressNative").hasMessageContaining("DRT");
            SimulationRunnerUtils.parseScenario(spec + ",accessEgressNative=false");
        }
    }

    @Test
    @DisplayName("run_metadata.json: access_egress_native true/false on DRT, null on a non-DRT concept")
    void metadata(@TempDir Path dir) throws Exception {
        HAGRIDSimulationConfig off = SimulationRunnerUtils.parseScenario(BASE);
        String offJson = Files.readString(RunMetadataWriter.write(off, Files.createDirectories(dir.resolve("off")), null));
        assertThat(offJson).containsPattern("\"access_egress_native\"\\s*:\\s*false");

        HAGRIDSimulationConfig on = SimulationRunnerUtils.parseScenario(BASE + ",accessEgressNative=true");
        String onJson = Files.readString(RunMetadataWriter.write(on, Files.createDirectories(dir.resolve("on")), null));
        assertThat(onJson).containsPattern("\"access_egress_native\"\\s*:\\s*true");

        // A programmatic config bypasses the parser guard: the writer still records null, not true.
        HAGRIDSimulationConfig lmd = new HAGRIDSimulationConfig("lmd_baseline",
                java.time.LocalDate.of(2025, 5, 13), 3, 1, false, 0.0, 1.0, "",
                hagrid.core.util.StudyArea.LAUSITZ_HOYERSWERDA, 20, true, true, 600.0, false, 1337L,
                0.5, 3600, List.of(), 300, 0, List.of(),
                hagrid.lausitz.modular.Modular.DEFAULT_BUDGET_MODE,
                hagrid.lausitz.modular.Modular.DEFAULT_BUDGET_SMOOTHING,
                hagrid.lausitz.modular.Modular.DEFAULT_BUDGET_HEADROOM,
                hagrid.lausitz.modular.Modular.DEFAULT_BUDGET_URGENCY_LEAD_S,
                HAGRIDSimulationConfig.DEFAULT_DRT_THREADS, false, false, true);
        String lmdJson = Files.readString(RunMetadataWriter.write(lmd, Files.createDirectories(dir.resolve("lmd")), null));
        assertThat(lmdJson).containsPattern("\"access_egress_native\"\\s*:\\s*null");
    }

    // ---------------------------------------------------------------- helpers

    /** Runs iteration 0 and returns the legs of the person's (single) car trip. */
    private static List<Leg> routedCarTrip(Scenario scenario) {
        Controler controler = new Controler(scenario);
        controler.run();
        Person p = scenario.getPopulation().getPersons().get(Id.createPersonId("p"));
        List<TripStructureUtils.Trip> trips = TripStructureUtils.getTrips(p.getSelectedPlan());
        assertThat(trips).hasSize(1);
        return trips.get(0).getLegsOnly();
    }

    /** o -> A -> B -> d; one person with an unrouted car leg from link o to link d. */
    private Scenario mini() {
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
        ScoringConfigGroup.ActivityParams h = new ScoringConfigGroup.ActivityParams("h");
        h.setTypicalDuration(12 * 3600.0);
        config.scoring().addActivityParams(h);

        Scenario scenario = org.matsim.core.scenario.ScenarioUtils.createScenario(config);
        Network net = scenario.getNetwork();
        Node n0 = node(net, "0", 0, 0);
        Node a = node(net, "A", 1000, 0);
        Node b = node(net, "B", 2000, 0);
        Node n9 = node(net, "9", 3000, 0);
        link(net, "o", n0, a);
        link(net, "m", a, b);
        link(net, "d", b, n9);
        link(net, "back", n9, n0); // strongly connected car network
        PopulationFactory f = scenario.getPopulation().getFactory();
        Person p = f.createPerson(Id.createPersonId("p"));
        Plan plan = f.createPlan();
        // activity coords off the links: the access/egress walk has a real distance to cover
        Activity h1 = f.createActivityFromCoord("h", new Coord(500, 200));
        h1.setLinkId(Id.createLinkId("o"));
        h1.setEndTime(8 * 3600.0);
        plan.addActivity(h1);
        plan.addLeg(f.createLeg(TransportMode.car));
        Activity h2 = f.createActivityFromCoord("h", new Coord(2500, 200));
        h2.setLinkId(Id.createLinkId("d"));
        plan.addActivity(h2);
        p.addPlan(plan);
        scenario.getPopulation().addPerson(p);
        return scenario;
    }

    private static Node node(Network net, String id, double x, double y) {
        Node n = net.getFactory().createNode(Id.createNodeId(id), new Coord(x, y));
        net.addNode(n);
        return n;
    }

    private static void link(Network net, String id, Node from, Node to) {
        Link l = net.getFactory().createLink(Id.createLinkId(id), from, to);
        l.setLength(1000);
        l.setFreespeed(15);
        l.setCapacity(3600);
        l.setNumberOfLanes(1);
        l.setAllowedModes(Set.of(TransportMode.car));
        net.addLink(l);
    }
}
