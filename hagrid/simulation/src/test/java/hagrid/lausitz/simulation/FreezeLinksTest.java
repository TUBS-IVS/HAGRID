package hagrid.lausitz.simulation;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.matsim.api.core.v01.Coord;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.Scenario;
import org.matsim.api.core.v01.TransportMode;
import org.matsim.api.core.v01.events.LinkEnterEvent;
import org.matsim.api.core.v01.events.handler.LinkEnterEventHandler;
import org.matsim.api.core.v01.network.Link;
import org.matsim.api.core.v01.network.Network;
import org.matsim.api.core.v01.network.NetworkFactory;
import org.matsim.api.core.v01.network.Node;
import org.matsim.api.core.v01.population.Activity;
import org.matsim.api.core.v01.population.Leg;
import org.matsim.api.core.v01.population.Person;
import org.matsim.api.core.v01.population.Plan;
import org.matsim.api.core.v01.population.Population;
import org.matsim.api.core.v01.population.PopulationFactory;
import org.matsim.core.api.experimental.events.EventsManager;
import org.matsim.core.config.Config;
import org.matsim.core.config.ConfigUtils;
import org.matsim.core.config.groups.QSimConfigGroup;
import org.matsim.core.config.groups.QSimConfigGroup.InflowCapacitySetting;
import org.matsim.core.config.groups.QSimConfigGroup.TrafficDynamics;
import org.matsim.core.controler.PrepareForSimUtils;
import org.matsim.core.events.EventsUtils;
import org.matsim.core.mobsim.qsim.QSimBuilder;
import org.matsim.core.network.NetworkUtils;
import org.matsim.core.population.routes.RouteUtils;
import org.matsim.core.scenario.ScenarioUtils;
import org.matsim.vehicles.VehicleType;
import org.matsim.vehicles.VehicleUtils;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Switch {@code fixFreezeLinks} (Teilplan C task C10b, user decision D1 = A): the freeze condition of the
 * kinematic-waves inflow accumulator (MATSim 2025.0 {@code QueueWithBuffer}) and the per-link minimum length,
 * against hand-computed cases; the network patch; and the positive control in the QSim itself.
 *
 * <p>Hand computation: {@code m = (lanes / 7.5) / (1 / (15 / 3.6) + 1 / v_ff)} veh per step,
 * {@code K = floor(L / v_ff) + floor(L / v_hole) + 2} steps (dt = 1 s, v_hole = 4.1667 m/s); a link freezes
 * when {@code K m < 1} (car, PCE 1). The patched length is the first breakpoint of {@code K} with
 * {@code K m >= 1}, plus 0.05 m, rounded up to 0.01 m.
 */
@DisplayName("fixFreezeLinks: QSim freeze condition, minimum length, network patch, QSim control (task C10b)")
class FreezeLinksTest {

    private static final FreezeLinks.Rule LAUSITZ =
            new FreezeLinks.Rule(TrafficDynamics.kinematicWaves, InflowCapacitySetting.INFLOW_FROM_FDIAG, true, 1.0);
    private static final double CELL = 7.5;
    /** Free speed of the diagnosis link -259887377#1 (3.94 m, 1 lane). */
    private static final double V_DIAG = 6.2475;
    private static final double V_FAST = 10.42;

    // ================================================================== condition (hand-computed)

    @Test
    @DisplayName("-259887377#1 (3.94 m, 1 lane, 6.2475 m/s): m = 0.33328, K = 2 -> freezes")
    void diagnosisLinkFreezes() {
        assertThat(FreezeLinks.maxInflowPerStep(1, V_DIAG, CELL, InflowCapacitySetting.INFLOW_FROM_FDIAG))
                .isCloseTo(0.333280, within(1e-6));
        assertThat(FreezeLinks.activeSteps(3.94, V_DIAG, 1.0)).isEqualTo(2);
        assertThat(FreezeLinks.freezes(3.94, 1, V_DIAG, CELL, LAUSITZ)).isTrue();
    }

    @Test
    @DisplayName("its patched length is 6.30 m (K 4 from 6.2475 m); 4.20 m (K 3, 3 m = 0.99984) still freezes")
    void diagnosisLinkPatchedLength() {
        // K needed = ceil(1 / 0.33328) = 4; K(L) reaches 4 at L = v_ff = 6.2475 (floor(L/v_hole) is 1 there)
        assertThat(FreezeLinks.minimumLength(3.94, 1, V_DIAG, CELL, LAUSITZ)).isCloseTo(6.2475, within(1e-9));
        assertThat(FreezeLinks.patchedLength(3.94, 1, V_DIAG, CELL, LAUSITZ)).isEqualTo(6.30);
        assertThat(FreezeLinks.activeSteps(6.30, V_DIAG, 1.0)).isEqualTo(4);
        assertThat(FreezeLinks.freezes(6.30, 1, V_DIAG, CELL, LAUSITZ)).isFalse();
        // the diagnosis' ">= 4.2 m": K = 3 between 4.17 and 6.2475 m, 3 x 0.33328 = 0.99984 < 1
        assertThat(FreezeLinks.activeSteps(4.20, V_DIAG, 1.0)).isEqualTo(3);
        assertThat(FreezeLinks.freezes(4.20, 1, V_DIAG, CELL, LAUSITZ)).isTrue();
        assertThat(FreezeLinks.freezes(6.24, 1, V_DIAG, CELL, LAUSITZ)).isTrue();
    }

    @Test
    @DisplayName("slow link 1.39 m/s: 4.2 m is not enough (K 6 of 8 needed), the patch gives 7.00 m")
    void slowLinkNeedsMore() {
        // m = 0.133333 / (0.24 + 0.719424) = 0.138972 -> K needed = ceil(7.196) = 8
        assertThat(FreezeLinks.maxInflowPerStep(1, 1.39, CELL, InflowCapacitySetting.INFLOW_FROM_FDIAG))
                .isCloseTo(0.138972, within(1e-6));
        // K(4.2) = floor(3.02) + floor(1.008) + 2 = 6
        assertThat(FreezeLinks.activeSteps(4.2, 1.39, 1.0)).isEqualTo(6);
        assertThat(FreezeLinks.freezes(4.2, 1, 1.39, CELL, LAUSITZ)).isTrue();
        // breakpoints above 3.0 m: 4.17 (travel, K 5), 4.1667 (hole), 5.56 (K 7), 6.95 (K 8) -> 6.95 + 0.05 = 7.00
        assertThat(FreezeLinks.patchedLength(3.0, 1, 1.39, CELL, LAUSITZ)).isEqualTo(7.00);
        assertThat(FreezeLinks.freezes(7.00, 1, 1.39, CELL, LAUSITZ)).isFalse();
        assertThat(FreezeLinks.freezes(6.94, 1, 1.39, CELL, LAUSITZ)).isTrue();
    }

    @Test
    @DisplayName("10.42 m/s, 1 lane: below 4.17 m K = 2, 2 m = 0.79 < 1 -> freezes (patched 4.22 m); 5 m is not a candidate")
    void fastOneLaneLink() {
        // m = 0.133333 / (0.24 + 0.095969) = 0.396861. The diagnosis formula (3 + 0 + 0) m = 1.19 > 1 says "no";
        // the accumulator does not refill while the link is inactive, so the deficit 1 - 2 m adds up (QSim test below).
        assertThat(FreezeLinks.maxInflowPerStep(1, V_FAST, CELL, InflowCapacitySetting.INFLOW_FROM_FDIAG))
                .isCloseTo(0.396861, within(1e-6));
        assertThat(FreezeLinks.freezes(3.94, 1, V_FAST, CELL, LAUSITZ)).isTrue();
        assertThat(FreezeLinks.patchedLength(3.94, 1, V_FAST, CELL, LAUSITZ)).isEqualTo(4.22);
        assertThat(FreezeLinks.freezes(5.0, 1, V_FAST, CELL, LAUSITZ)).isFalse();
        assertThat(FreezeLinks.freezes(120.0, 1, V_FAST, CELL, LAUSITZ)).isFalse();
    }

    @Test
    @DisplayName("multi-lane: m counts all lanes (2 lanes at 6.2475: no candidate; 2 lanes at 2.78 m/s, 1 m: 2.83 m)")
    void multiLane() {
        // 2 lanes: m = 0.66656, K = 2 -> 1.333 >= 1
        assertThat(FreezeLinks.freezes(3.94, 2, V_DIAG, CELL, LAUSITZ)).isFalse();
        // 2 lanes at 2.78 m/s: m = 0.266667 / (0.24 + 0.359712) = 0.444658 -> K needed 3; K(1.0) = 2;
        // first breakpoint 2.78 (travel) -> 2.83
        assertThat(FreezeLinks.maxInflowPerStep(2, 2.78, CELL, InflowCapacitySetting.INFLOW_FROM_FDIAG))
                .isCloseTo(0.444658, within(1e-6));
        assertThat(FreezeLinks.freezes(1.0, 2, 2.78, CELL, LAUSITZ)).isTrue();
        assertThat(FreezeLinks.patchedLength(1.0, 2, 2.78, CELL, LAUSITZ)).isEqualTo(2.83);
        // MAX_CAP_FOR_ONE_LANE takes one lane whatever the link has
        FreezeLinks.Rule oneLane = new FreezeLinks.Rule(TrafficDynamics.kinematicWaves,
                InflowCapacitySetting.MAX_CAP_FOR_ONE_LANE, true, 1.0);
        assertThat(FreezeLinks.freezes(3.94, 2, V_DIAG, CELL, oneLane)).isTrue();
    }

    @Test
    @DisplayName("the rule applies to kinematic waves with the fast update and an fdiag inflow only")
    void ruleAppliesOnlyToTheMechanism() {
        for (FreezeLinks.Rule r : List.of(
                new FreezeLinks.Rule(TrafficDynamics.queue, InflowCapacitySetting.INFLOW_FROM_FDIAG, true, 1.0),
                new FreezeLinks.Rule(TrafficDynamics.withHoles, InflowCapacitySetting.INFLOW_FROM_FDIAG, true, 1.0),
                new FreezeLinks.Rule(TrafficDynamics.kinematicWaves, InflowCapacitySetting.INFLOW_FROM_FDIAG, false, 1.0),
                new FreezeLinks.Rule(TrafficDynamics.kinematicWaves, InflowCapacitySetting.NR_OF_LANES_FROM_FDIAG,
                        true, 1.0))) {
            assertThat(r.applies()).as(r.toString()).isFalse();
            assertThat(r.whyNot()).isNotBlank();
            assertThat(FreezeLinks.freezes(3.94, 1, V_DIAG, CELL, r)).as(r.toString()).isFalse();
            Network n = corridor(3.94, V_DIAG, 1);
            assertThat(FreezeLinks.patch(n, r).count()).isZero();
            assertThat(link(n, "short").getLength()).isEqualTo(3.94);
        }
        assertThat(LAUSITZ.applies()).isTrue();
        assertThat(LAUSITZ.key()).startsWith(FreezeLinks.VERSION + ";").contains("INFLOW_FROM_FDIAG")
                .contains("applies=true");
        // Rule.of reads the qsim group
        Config c = ConfigUtils.createConfig();
        lausitzQsim(c.qsim());
        assertThat(FreezeLinks.Rule.of(c.qsim())).isEqualTo(LAUSITZ);
    }

    @Test
    @DisplayName("the cell size is the network's effectiveCellSize (4.0 m: 3.94 m at 6.2475 m/s does not freeze)")
    void cellSizeFromTheNetwork() {
        Network n = corridor(3.94, V_DIAG, 1);
        assertThat(FreezeLinks.frozenLinks(n, LAUSITZ)).extracting(l -> l.getId().toString()).containsExactly("short");
        n.setEffectiveCellSize(4.0);   // m = 0.25 / 0.400064 = 0.6249, K 2 -> 1.25
        assertThat(FreezeLinks.frozenLinks(n, LAUSITZ)).isEmpty();
    }

    @Test
    @DisplayName("the Lausitz base config gives the rule (kinematicWaves, INFLOW_FROM_FDIAG default, fast update, dt 1 s)")
    void lausitzBaseConfigRule() {
        Path base = Path.of("input/lausitz/config/lausitz-v2024.2-100pct.config.xml");
        assumeTrue(Files.isRegularFile(base), "Lausitz base config not staged");
        assertThat(FreezeLinks.ruleOfConfig(base.toString())).isEqualTo(LAUSITZ);
        assertThat(FreezeLinks.fingerprintValue(base.toString())).isEqualTo(LAUSITZ.key());
        assertThat(FreezeLinks.fingerprintValue("does/not/exist.xml")).isEqualTo(FreezeLinks.VERSION + ";baseConfig=absent");
    }

    // ================================================================== network patch

    @Test
    @DisplayName("network: only freezing car links are lengthened; afterwards none freezes; all else byte-equal")
    void patchNetwork(@TempDir Path tmp) throws Exception {
        Network n = NetworkUtils.createNetwork();
        NetworkFactory f = n.getFactory();
        Node a = node(n, f, "a", 0);
        Node b = node(n, f, "b", 10);
        Node c = node(n, f, "c", 20);
        add(n, f, "diag", a, b, 3.94, V_DIAG, 1200, 1, Set.of(TransportMode.car, TransportMode.bike));
        add(n, f, "fast", b, a, 1.96, V_FAST, 1600, 1, Set.of(TransportMode.car, "ride"));
        add(n, f, "slow", b, c, 3.0, 1.39, 600, 1, Set.of(TransportMode.car));
        add(n, f, "wide", c, b, 3.94, V_DIAG, 2400, 2, Set.of(TransportMode.car));
        add(n, f, "long", a, c, 120.0, V_DIAG, 1200, 1, Set.of(TransportMode.car));
        add(n, f, "ptSlow", c, a, 5.39, 0.1857, 10000, 1, Set.of(TransportMode.pt));   // not car: never patched
        add(n, f, "bikeOnly", a, a, 1.0, V_DIAG, 1200, 1, Set.of(TransportMode.bike));
        link(n, "diag").getAttributes().putAttribute("osm:way:highway", "tertiary");
        Map<String, String> before = snapshot(n);

        FreezeLinks.Result r = FreezeLinks.patch(n, LAUSITZ);

        assertThat(r.patched()).extracting(p -> p.link().toString()).containsExactly("diag", "fast", "slow");
        assertThat(link(n, "diag").getLength()).isEqualTo(6.30);
        assertThat(link(n, "fast").getLength()).isEqualTo(4.22);
        assertThat(link(n, "slow").getLength()).isEqualTo(7.00);
        FreezeLinks.Patched d = r.patched().get(0);
        assertThat(d.oldLength()).isEqualTo(3.94);
        assertThat(d.activeStepsOld()).isEqualTo(2);
        assertThat(d.activeStepsNew()).isEqualTo(4);
        assertThat(FreezeLinks.frozenLinks(n, LAUSITZ)).isEmpty();
        // every attribute of every link is unchanged, except the length of the three patched links
        Map<String, String> after = snapshot(n);
        for (String id : before.keySet()) {
            String want = before.get(id);
            if (List.of("diag", "fast", "slow").contains(id)) {
                want = want.replaceFirst("length=[^|]*", "length=" + link(n, id).getLength());
            }
            assertThat(after.get(id)).as(id).isEqualTo(want);
        }
        // a second pass changes nothing
        assertThat(FreezeLinks.patch(n, LAUSITZ).count()).isZero();

        Path csv = tmp.resolve("x").resolve(FreezeLinks.CSV_FILE);
        FreezeLinks.writeCsv(r, csv);
        List<String> lines = Files.readAllLines(csv);
        assertThat(lines.get(0)).isEqualTo("# " + LAUSITZ.key());
        assertThat(lines.get(1)).isEqualTo(FreezeLinks.CSV_HEADER);
        assertThat(lines.get(2)).startsWith("diag;3.94;6.3;1.0;6.2475;0.333280;2;4");
        assertThat(FreezeLinks.countRows(csv)).isEqualTo(3);
        assertThat(FreezeLinks.countRows(tmp.resolve("missing.csv"))).isEqualTo(-1);
    }

    // ================================================================== run: DrtScenarioBuilder check

    @Test
    @DisplayName("run: with the switch a network that still has a freeze link aborts; patched it passes and the count"
            + " of the prepared list is recorded; off nothing is checked")
    void runChecksTheLoadedNetwork(@TempDir Path tmp) throws Exception {
        System.setProperty("hagrid.pipeline.root", tmp.toAbsolutePath().toString());
        try {
            String spec = "concept=drt_baseline,date=2025-05-13,maxIter=3,tag=fz";
            hagrid.core.simulation.HAGRIDSimulationConfig on =
                    hagrid.core.simulation.SimulationRunnerUtils.parseScenario(spec + ",fixFreezeLinks=true");
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> DrtScenarioBuilder.build(on,
                            (a, b, c, d, e, f, g, h, i, j, k, l, m) -> scenario(false)))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("fixFreezeLinks").hasMessageContaining("short")
                    .hasMessageContaining("PrepareLausitzDrtInputs");

            FreezeLinks.Result r = FreezeLinks.patch(corridor(3.94, V_DIAG, 1), LAUSITZ);
            FreezeLinks.writeCsv(r, Path.of(on.getFreezeLinksCsv()));
            Scenario ok = DrtScenarioBuilder.build(on, (a, b, c, d, e, f, g, h, i, j, k, l, m) -> scenario(true));
            assertThat(link(ok.getNetwork(), "short").getLength()).isEqualTo(6.30);
            assertThat(on.getFreezeLinksPatched()).isEqualTo(1);
            assertThat(on.getFreezeLinksRule()).isEqualTo(LAUSITZ.key());

            hagrid.core.simulation.HAGRIDSimulationConfig off =
                    hagrid.core.simulation.SimulationRunnerUtils.parseScenario(spec);
            Scenario unchecked = DrtScenarioBuilder.build(off, (a, b, c, d, e, f, g, h, i, j, k, l, m) -> scenario(false));
            assertThat(link(unchecked.getNetwork(), "short").getLength()).isEqualTo(3.94);
            assertThat(off.getFreezeLinksPatched()).isNull();
            assertThat(off.getFreezeLinksRule()).isNull();
        } finally {
            System.clearProperty("hagrid.pipeline.root");
        }
    }

    /** A scenario with the Lausitz qsim settings and the corridor (diagnosis link), patched or not. */
    private static Scenario scenario(boolean patched) {
        Config config = ConfigUtils.createConfig();
        lausitzQsim(config.qsim());
        Scenario sc = ScenarioUtils.createScenario(config);
        Network built = corridor(3.94, V_DIAG, 1);
        if (patched) {
            FreezeLinks.patch(built, LAUSITZ);
        }
        built.getNodes().values().forEach(sc.getNetwork()::addNode);
        built.getLinks().values().forEach(sc.getNetwork()::addLink);
        return sc;
    }

    // ================================================================== QSim positive control

    @Test
    @DisplayName("QSim: the 3.94 m diagnosis link passes ~116 veh/h of 300 (entries ~31 s apart); patched: all 300")
    void qsimDiagnosisLink() {
        Throughput off = throughput(3.94, V_DIAG, 1, 300, 1, false);
        assertThat(off.perHour[0]).isBetween(100, 120);
        assertThat(off.shareOfGapsBetween(30, 34)).isGreaterThan(0.9);
        Throughput on = throughput(3.94, V_DIAG, 1, 300, 1, true);
        assertThat(on.patchedLength).isEqualTo(6.30);
        assertThat(on.perHour[0]).isGreaterThanOrEqualTo(295);
    }

    @Test
    @DisplayName("QSim: a 3.94 m 10.42 m/s link freezes too (the diagnosis formula misses it); patched: all 300")
    void qsimFastLinkFreezesToo() {
        assertThat(throughput(3.94, V_FAST, 1, 300, 1, false).perHour[0]).isBetween(100, 120);
        Throughput on = throughput(3.94, V_FAST, 1, 300, 1, true);
        assertThat(on.patchedLength).isEqualTo(4.22);
        assertThat(on.perHour[0]).isGreaterThanOrEqualTo(295);
    }

    @Test
    @DisplayName("QSim: 4.20 m at 6.2475 m/s carries 300 veh/h for ~7 h, then freezes; the patch (6.30 m) holds 10 h")
    void qsimDiagnosisLengthIsNotEnough() {
        Throughput fourPointTwo = throughput(4.20, V_DIAG, 1, 300, 10, false);
        assertThat(fourPointTwo.perHour[0]).isGreaterThanOrEqualTo(295);   // 3 m = 0.99984: a deficit of 0.00016 per car
        assertThat(fourPointTwo.perHour[9]).isBetween(100, 120);            // ~2,080 cars later it is frozen
        Throughput patched = throughput(4.20, V_DIAG, 1, 300, 10, true);
        assertThat(patched.patchedLength).isEqualTo(6.30);
        for (int h = 0; h < 10; h++) {
            assertThat(patched.perHour[h]).as("hour " + h).isGreaterThanOrEqualTo(295);
        }
    }

    // ================================================================== fixtures

    /** Entries into the short link per hour from 08:00 and their gaps. */
    private record Throughput(int[] perHour, List<Double> entries, double patchedLength) {
        double shareOfGapsBetween(double lo, double hi) {
            int n = 0;
            for (int i = 1; i < entries.size(); i++) {
                double g = entries.get(i) - entries.get(i - 1);
                if (g >= lo && g <= hi) {
                    n++;
                }
            }
            return entries.size() < 2 ? 0 : n / (double) (entries.size() - 1);
        }
    }

    /**
     * up (500 m, 2 lanes) -> short ({@code len}, {@code lanes}, {@code v}) -> down (500 m); one car (PCE 1) departs on
     * {@code up} every 3600 / {@code vph} s from 08:00 for {@code hours}; the Lausitz qsim settings
     * (kinematicWaves, INFLOW_FROM_FDIAG default, fast capacity update, stuckTime 30 s, PassingQ).
     * {@code fix}: the network is patched with {@link FreezeLinks#patch} under the run's qsim config first.
     */
    private static Throughput throughput(double len, double v, int lanes, int vph, int hours, boolean fix) {
        Config config = ConfigUtils.createConfig();
        lausitzQsim(config.qsim());
        Scenario sc = ScenarioUtils.createScenario(config);
        Network built = corridor(len, v, lanes);
        built.getNodes().values().forEach(sc.getNetwork()::addNode);
        built.getLinks().values().forEach(sc.getNetwork()::addLink);
        if (fix) {
            FreezeLinks.patch(sc.getNetwork(), FreezeLinks.Rule.of(config.qsim()));
        }
        double patchedLength = link(sc.getNetwork(), "short").getLength();
        VehicleType type = VehicleUtils.createVehicleType(Id.create(TransportMode.car, VehicleType.class));
        type.setPcuEquivalents(1.0);
        type.setMaximumVelocity(38.89);
        sc.getVehicles().addVehicleType(type);
        Population pop = sc.getPopulation();
        PopulationFactory pf = pop.getFactory();
        double t0 = 8 * 3600;
        double headway = 3600.0 / vph;
        for (int i = 0; i < vph * hours; i++) {
            Person p = pf.createPerson(Id.createPersonId("p" + i));
            Plan plan = pf.createPlan();
            Activity h = pf.createActivityFromLinkId("h", Id.createLinkId("up"));
            h.setEndTime(t0 + i * headway);
            plan.addActivity(h);
            Leg leg = pf.createLeg(TransportMode.car);
            leg.setRoute(RouteUtils.createLinkNetworkRouteImpl(Id.createLinkId("up"),
                    List.of(Id.createLinkId("short")), Id.createLinkId("down")));
            plan.addLeg(leg);
            plan.addActivity(pf.createActivityFromLinkId("w", Id.createLinkId("down")));
            p.addPlan(plan);
            p.setSelectedPlan(plan);
            pop.addPerson(p);
        }
        PrepareForSimUtils.createDefaultPrepareForSim(sc).run();
        EventsManager events = EventsUtils.createEventsManager();
        int[] perHour = new int[hours];
        List<Double> entries = new ArrayList<>();
        events.addHandler((LinkEnterEventHandler) e -> {
            if (e.getLinkId().toString().equals("short") && e.getTime() >= t0) {
                int hh = (int) ((e.getTime() - t0) / 3600);
                if (hh < hours) {
                    perHour[hh]++;
                    entries.add(e.getTime());
                }
            }
        });
        new QSimBuilder(config).useDefaults().build(sc, events).run();
        return new Throughput(perHour, entries, patchedLength);
    }

    private static void lausitzQsim(QSimConfigGroup q) {
        q.setEndTime(36 * 3600);
        q.setTrafficDynamics(TrafficDynamics.kinematicWaves);
        q.setInflowCapacitySetting(InflowCapacitySetting.INFLOW_FROM_FDIAG);
        q.setUsingFastCapacityUpdate(true);
        q.setLinkDynamics(QSimConfigGroup.LinkDynamics.PassingQ);
        q.setInsertingWaitingVehiclesBeforeDrivingVehicles(true);
        q.setStuckTime(30.0);
        q.setFlowCapFactor(1.0);
        q.setStorageCapFactor(1.0);
        q.setMainModes(Set.of(TransportMode.car));
        q.setVehiclesSource(QSimConfigGroup.VehiclesSource.modeVehicleTypesFromVehiclesData);
    }

    /** up (500 m) -> short -> down (500 m) -> back (1000 m), car only. */
    private static Network corridor(double len, double v, int lanes) {
        Network n = NetworkUtils.createNetwork();
        NetworkFactory f = n.getFactory();
        Node n0 = node(n, f, "n0", 0);
        Node n1 = node(n, f, "n1", 500);
        Node n2 = node(n, f, "n2", 500 + len);
        Node n3 = node(n, f, "n3", 1000 + len);
        Set<String> car = Set.of(TransportMode.car);
        add(n, f, "up", n0, n1, 500, 13.9, 3600, 2, car);
        add(n, f, "short", n1, n2, len, v, 1200.0 * lanes, lanes, car);
        add(n, f, "down", n2, n3, 500, 13.9, 3600, 2, car);
        add(n, f, "back", n3, n0, 1000, 13.9, 3600, 2, car);
        return n;
    }

    private static Node node(Network n, NetworkFactory f, String id, double x) {
        Node node = f.createNode(Id.createNodeId(id), new Coord(x, 0));
        n.addNode(node);
        return node;
    }

    private static void add(Network n, NetworkFactory f, String id, Node a, Node b, double len, double v, double cap,
                            int lanes, Set<String> modes) {
        Link l = f.createLink(Id.createLinkId(id), a, b);
        l.setLength(len);
        l.setFreespeed(v);
        l.setCapacity(cap);
        l.setNumberOfLanes(lanes);
        l.setAllowedModes(modes);
        n.addLink(l);
    }

    private static Link link(Network n, String id) {
        return n.getLinks().get(Id.createLinkId(id));
    }

    private static Map<String, String> snapshot(Network n) {
        Map<String, String> m = new LinkedHashMap<>();
        for (Link l : n.getLinks().values()) {
            m.put(l.getId().toString(), "length=" + l.getLength() + "|from=" + l.getFromNode().getId() + "|to="
                    + l.getToNode().getId() + "|v=" + l.getFreespeed() + "|cap=" + l.getCapacity() + "|lanes="
                    + l.getNumberOfLanes() + "|modes=" + new java.util.TreeSet<>(l.getAllowedModes()) + "|attr="
                    + l.getAttributes().getAsMap());
        }
        return m;
    }
}
