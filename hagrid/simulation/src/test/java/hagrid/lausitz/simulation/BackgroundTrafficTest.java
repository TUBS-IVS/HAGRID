package hagrid.lausitz.simulation;

import hagrid.core.simulation.HAGRIDSimulationConfig;
import hagrid.core.simulation.SimulationRunnerUtils;
import hagrid.lausitz.drt.DrtFleetGenerator;
import hagrid.lausitz.drt.ReturnReserveCalculator;
import hagrid.lausitz.drt.ServiceWindow;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.matsim.api.core.v01.Coord;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.Scenario;
import org.matsim.api.core.v01.TransportMode;
import org.matsim.api.core.v01.events.LinkLeaveEvent;
import org.matsim.api.core.v01.events.handler.LinkLeaveEventHandler;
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
import org.matsim.core.config.ConfigWriter;
import org.matsim.core.config.groups.QSimConfigGroup;
import org.matsim.core.controler.PrepareForSimUtils;
import org.matsim.core.events.EventsUtils;
import org.matsim.core.mobsim.qsim.QSimBuilder;
import org.matsim.core.network.NetworkChangeEvent;
import org.matsim.core.network.NetworkUtils;
import org.matsim.core.network.io.NetworkChangeEventsWriter;
import org.matsim.core.network.io.NetworkWriter;
import org.matsim.core.population.PopulationUtils;
import org.matsim.core.population.routes.RouteUtils;
import org.matsim.core.router.util.TravelTime;
import org.matsim.core.scenario.ScenarioUtils;
import org.matsim.vehicles.VehicleType;
import org.matsim.vehicles.VehicleUtils;

import java.io.StringWriter;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Switch {@code backgroundTraffic} (spec 2026-11-17 section 4.10, Teilplan C task C3): the change events of
 * task C2 as hourly residual flow capacity on a time-variant network, and the conservative travel time of
 * the B6 return reserve / journey bound from the C2 tables (ruling C2-M3: per link max of the daily-max slot,
 * the jsprit mean and the QSim free flow).
 */
@DisplayName("backgroundTraffic: hourly residual flow capacity (Teilplan C task C3)")
class BackgroundTrafficTest {

    private static final String BASE = "concept=drt_baseline,date=2025-05-13,maxIter=3";

    // ------------------------------------------------------------------ QSim: the change events act

    @Test
    @DisplayName("QSim: capacity halved by a change event at 17:00 -> throughput halved from 17:00, not at 16:59")
    void changeEventHalvesThroughputAtItsTime(@TempDir Path tmp) throws Exception {
        double cap = 1200.0;   // veh/h on the bottleneck, PCU 1 -> 20 vehicles per minute
        Path bg = backgroundDir(tmp.resolve("bg"), List.of(nce(17 * 3600, cap / 2.0 / 3600.0)));
        Map<Integer, Double> perMinute = bottleneckOutflow(tmp, bg, cap, 1.0, 16 * 3600 + 40 * 60,
                17 * 3600 + 20 * 60, 1.0, 60);
        int m1659 = (16 * 3600 + 59 * 60) / 60;
        int m1700 = 17 * 60;
        System.out.println("C3 halving ledger (veh/min, cap 20 -> 10): 16:58=" + perMinute.get(m1659 - 1)
                + " 16:59=" + perMinute.get(m1659) + " 17:00=" + perMinute.get(m1700) + " 17:01="
                + perMinute.get(m1700 + 1));
        assertThat(perMinute.get(m1659)).as("16:59 still at full capacity (20/min)").isCloseTo(20.0,
                org.assertj.core.data.Offset.offset(1.0));
        assertThat(perMinute.get(m1700)).as("17:00 halved (10/min)").isCloseTo(10.0,
                org.assertj.core.data.Offset.offset(1.0));
        for (int m = m1700 + 1; m < m1700 + 10; m++) {
            assertThat(perMinute.get(m)).as("minute %d after 17:00", m).isCloseTo(10.0,
                    org.assertj.core.data.Offset.offset(1.0));
        }
    }

    /**
     * Saturated bottleneck over two hour boundaries (17:00, 18:00) with a small residual capacity and PCU 3.5
     * vehicles. Every change event resets the link's flow accumulator (QueueWithBuffer
     * .recalcTimeVariantAttributes sets it to one step's capacity): a debt left by the last 3.5-PCU vehicle is
     * forgiven, so each event can let one vehicle through early. C2 merges equal consecutive hours into one
     * event; this measures what that buys against an event every hour. The numbers go into the ledger.
     */
    @Test
    @DisplayName("QSim: saturated, PCU 3.5, two hour boundaries -> measured PCU per hour vs target; merged events deviate less than hourly")
    void saturatedThroughputPerHourMergedVersusHourly(@TempDir Path tmp) throws Exception {
        double cap = 600.0;        // veh/h original
        // PCU/h residual 16:00-19:00: 3.5 PCU per 168 s, 21.4 vehicles per hour - not a whole number, so the
        // hour boundary falls inside a vehicle's recovery time (70 PCU/h = exactly 20 vehicles would put a
        // departure on every boundary and hide the reset)
        double residual = 75.0;
        double v = residual / 3600.0;
        double back = cap / 3600.0;
        Path merged = backgroundDir(tmp.resolve("merged"), List.of(nce(16 * 3600, v), nce(19 * 3600, back)));
        Path hourly = backgroundDir(tmp.resolve("hourly"), List.of(nce(16 * 3600, v), nce(17 * 3600, v),
                nce(18 * 3600, v), nce(19 * 3600, back)));
        Map<Integer, Double> m = bottleneckOutflow(tmp.resolve("m"), merged, cap, 3.5, 15 * 3600 + 30 * 60,
                19 * 3600, 60.0, 3600);
        Map<Integer, Double> h = bottleneckOutflow(tmp.resolve("h"), hourly, cap, 3.5, 15 * 3600 + 30 * 60,
                19 * 3600, 60.0, 3600);
        double devMerged = 0.0;
        double devHourly = 0.0;
        StringBuilder ledger = new StringBuilder("C3 saturation ledger (target " + residual + " PCU/h):");
        for (int hour = 16; hour <= 18; hour++) {
            double pm = m.getOrDefault(hour, 0.0);
            double ph = h.getOrDefault(hour, 0.0);
            devMerged += Math.abs(pm - residual);
            devHourly += Math.abs(ph - residual);
            ledger.append(String.format(java.util.Locale.ROOT, " h%d merged=%.1f hourly=%.1f;", hour, pm, ph));
            assertThat(pm).as("merged, hour %d: within one 3.5-PCU vehicle of the target", hour)
                    .isCloseTo(residual, org.assertj.core.data.Offset.offset(3.5));
        }
        double totalMerged = m.getOrDefault(16, 0.0) + m.getOrDefault(17, 0.0) + m.getOrDefault(18, 0.0);
        double totalHourly = h.getOrDefault(16, 0.0) + h.getOrDefault(17, 0.0) + h.getOrDefault(18, 0.0);
        ledger.append(String.format(java.util.Locale.ROOT,
                " sum|dev| merged=%.1f hourly=%.1f PCU; 16-19 h total merged=%.1f hourly=%.1f target=%.1f PCU",
                devMerged, devHourly, totalMerged, totalHourly, 3 * residual));
        System.out.println(ledger);
        assertThat(Math.abs(totalMerged - 3 * residual)).as("merged: three hours within one vehicle of the target")
                .isLessThanOrEqualTo(3.5);
        assertThat(Math.abs(totalMerged - 3 * residual))
                .as("merged events reset the accumulator less often: smaller deviation than hourly events")
                .isLessThan(Math.abs(totalHourly - 3 * residual));
        assertThat(devMerged).as("per hour as well").isLessThan(devHourly);
    }

    // ------------------------------------------------------------------ config switch

    @Test
    @DisplayName("off (absent/blank): config untouched, no time-variant network - byte-identical config XML")
    void offLeavesTheConfigUntouched() {
        Config before = ConfigUtils.createConfig();
        Config after = ConfigUtils.createConfig();
        BackgroundTraffic.apply(after, "");
        BackgroundTraffic.apply(after, null);
        assertThat(after.network().isTimeVariantNetwork()).isFalse();
        assertThat(after.network().getChangeEventsInputFile()).isNull();
        assertThat(xml(after)).isEqualTo(xml(before));
        assertThat(BackgroundTraffic.isOn("")).isFalse();
        assertThat(BackgroundTraffic.isOn(null)).isFalse();
        assertThat(BackgroundTraffic.isOn("  ")).isFalse();
    }

    @Test
    @DisplayName("on: time-variant network with the C2 change-event file; flowCapacityFactor != 1 fails by name")
    void onSetsTheTimeVariantNetwork(@TempDir Path tmp) throws Exception {
        Path bg = backgroundDir(tmp.resolve("bg"), List.of(nce(3600, 0.1)));
        Config config = ConfigUtils.createConfig();
        BackgroundTraffic.apply(config, bg.toString());
        assertThat(config.network().isTimeVariantNetwork()).isTrue();
        assertThat(config.network().getChangeEventsInputFile())
                .isEqualTo(bg.resolve(BackgroundTraffic.NCE_FILE).toAbsolutePath().normalize().toUri().toString());

        Config scaled = ConfigUtils.createConfig();
        scaled.qsim().setFlowCapFactor(0.5);
        assertThatThrownBy(() -> BackgroundTraffic.apply(scaled, bg.toString()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("flowCapacityFactor").hasMessageContaining("0.5");
        assertThat(scaled.network().isTimeVariantNetwork()).as("nothing applied on failure").isFalse();
    }

    @Test
    @DisplayName("on: a missing file, a validation-mode output or an unknown BG_VERSION fails by name")
    void rejectsWrongOutputs(@TempDir Path tmp) throws Exception {
        Config config = ConfigUtils.createConfig();
        assertThatThrownBy(() -> BackgroundTraffic.apply(config, tmp.resolve("nope").toString()))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining(BackgroundTraffic.NCE_FILE);

        Path val = backgroundDir(tmp.resolve("val"), List.of(nce(3600, 0.1)));
        Files.writeString(val.resolve(BackgroundTraffic.MANIFEST_FILE),
                "{\"bg_version\": \"bg-1\", \"mode\": \"validation\", \"status\": \"ok\"}");
        assertThatThrownBy(() -> BackgroundTraffic.apply(ConfigUtils.createConfig(), val.toString()))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("validation");

        Path v2 = backgroundDir(tmp.resolve("v2"), List.of(nce(3600, 0.1)));
        Files.writeString(v2.resolve(BackgroundTraffic.MANIFEST_FILE),
                "{\"bg_version\": \"bg-2\", \"mode\": \"run\", \"status\": \"ok\"}");
        assertThatThrownBy(() -> BackgroundTraffic.apply(ConfigUtils.createConfig(), v2.toString()))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("bg-2");

        Path csv = backgroundDir(tmp.resolve("csv"), List.of(nce(3600, 0.1)));
        Files.writeString(csv.resolve(BackgroundTraffic.DAILY_MAX_FILE),
                "# BG_VERSION=bg-0\nlink;max_slot_tt_s;slot_start_s;n_slot\n");
        assertThatThrownBy(() -> BackgroundTraffic.profileMaxLinkTimes(csv))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("bg-0");
    }

    @Test
    @DisplayName("on: the scenario loads the change events onto the network (absolute veh/s, past 24:00 kept)")
    void scenarioLoadsTheChangeEvents(@TempDir Path tmp) throws Exception {
        Network net = corridor(1200.0);
        Path netFile = tmp.resolve("net.xml");
        new NetworkWriter(net).write(netFile.toString());
        Path bg = backgroundDir(tmp.resolve("bg"), List.of(nce(17 * 3600, 0.1), nce(25 * 3600, 1200.0 / 3600.0)));
        Config config = ConfigUtils.createConfig();
        config.network().setInputFile(netFile.toString());
        BackgroundTraffic.apply(config, bg.toString());
        Scenario sc = ScenarioUtils.loadScenario(config);
        assertThat(NetworkUtils.getNetworkChangeEvents(sc.getNetwork())).hasSize(2);
        Link bn = sc.getNetwork().getLinks().get(Id.createLinkId("bn"));
        assertThat(bn.getFlowCapacityPerSec(16 * 3600)).isEqualTo(1200.0 / 3600.0);
        assertThat(bn.getFlowCapacityPerSec(17 * 3600)).isEqualTo(0.1);
        assertThat(bn.getFlowCapacityPerSec(24 * 3600 + 1800)).as("series past 24:00 not cut").isEqualTo(0.1);
        assertThat(bn.getFlowCapacityPerSec(25 * 3600)).isEqualTo(1200.0 / 3600.0);
    }

    @Test
    @DisplayName("DrtScenarioBuilder: off = config XML byte-identical to the build without the key; on = NCE loaded")
    void scenarioBuilderAppliesTheSwitch(@TempDir Path tmp) throws Exception {
        String[] in = drtInputs(tmp);
        Scenario before = DrtScenarioBuilder.build(in[0], in[1], in[2], "UNUSED.shp", in[3], null, null, null,
                tmp.resolve("o1").toString(), "BG_OFF0", 0, 1337L, 4);
        Scenario off = DrtScenarioBuilder.build(in[0], in[1], in[2], "UNUSED.shp", in[3], null, null, null,
                tmp.resolve("o1").toString(), "BG_OFF0", 0, 1337L, 4, "");
        assertThat(xml(off.getConfig())).isEqualTo(xml(before.getConfig()));
        assertThat(off.getConfig().network().isTimeVariantNetwork()).isFalse();
        assertThat(NetworkUtils.getNetworkChangeEvents(off.getNetwork())).isEmpty();

        Path bg = backgroundDir(tmp.resolve("bg"), List.of(nce(17 * 3600, 0.05, "l0")));
        Scenario on = DrtScenarioBuilder.build(in[0], in[1], in[2], "UNUSED.shp", in[3], null, null, null,
                tmp.resolve("o2").toString(), "BG_ON", 0, 1337L, 4, bg.toString());
        assertThat(on.getConfig().network().isTimeVariantNetwork()).isTrue();
        assertThat(NetworkUtils.getNetworkChangeEvents(on.getNetwork())).hasSize(1);
        assertThat(on.getNetwork().getLinks().get(Id.createLinkId("l0")).getFlowCapacityPerSec(17 * 3600))
                .isEqualTo(0.05);
    }

    @Test
    @DisplayName("build(cfg) records the NCE SHA-256 and bg_version; run_metadata.json writes them (null when off)")
    void provenanceAndMetadata(@TempDir Path tmp) throws Exception {
        Path bg = backgroundDir(tmp.resolve("bg"), List.of(nce(3600, 0.1)));
        HAGRIDSimulationConfig on = SimulationRunnerUtils.parseScenario(BASE + ",backgroundTraffic=" + bg);
        DrtScenarioBuilder.build(on, (a, b, c, d, e, f, g, h, i, j, k, l, m) ->
                ScenarioUtils.createScenario(ConfigUtils.createConfig()));
        String sha = BackgroundTraffic.sha256(bg.resolve(BackgroundTraffic.NCE_FILE));
        assertThat(on.getBackgroundTrafficNceSha256()).isEqualTo(sha).hasSize(64);
        assertThat(on.getBackgroundTrafficBgVersion()).isEqualTo("bg-1");

        String json = Files.readString(RunMetadataWriter.write(on, Files.createDirectories(tmp.resolve("on")), null));
        assertThat(json).contains("\"background_traffic\": \""
                        + bg.toAbsolutePath().normalize().toString().replace("\\", "\\\\") + "\"")
                .contains("\"background_traffic_nce_sha256\": \"" + sha + "\"")
                .contains("\"background_traffic_bg_version\": \"bg-1\"");

        HAGRIDSimulationConfig off = SimulationRunnerUtils.parseScenario(BASE);
        String offJson = Files.readString(RunMetadataWriter.write(off, Files.createDirectories(tmp.resolve("off")),
                null));
        assertThat(offJson).contains("\"background_traffic\": null")
                .contains("\"background_traffic_nce_sha256\": null")
                .contains("\"background_traffic_bg_version\": null");
    }

    // ------------------------------------------------------------------ runner key

    @Test
    @DisplayName("key: default empty (off), path carried, non-DRT concept rejected")
    void runnerKey(@TempDir Path tmp) {
        assertThat(SimulationRunnerUtils.parseScenario(BASE).getBackgroundTraffic()).isEmpty();
        assertThat(SimulationRunnerUtils.parseScenario(BASE).isBackgroundTrafficOn()).isFalse();
        HAGRIDSimulationConfig on = SimulationRunnerUtils.parseScenario(BASE + ",backgroundTraffic=" + tmp);
        assertThat(on.getBackgroundTraffic()).isEqualTo(tmp.toString());
        assertThat(on.isBackgroundTrafficOn()).isTrue();
        assertThat(SimulationRunnerUtils.parseScenario(
                "concept=drt_modular,date=2025-05-13,maxIter=1,tag=t,backgroundTraffic=" + tmp)
                .getBackgroundTraffic()).isEqualTo(tmp.toString());
        assertThatThrownBy(() -> SimulationRunnerUtils.parseScenario(
                "concept=lmd_baseline,date=2025-05-13,maxIter=3,backgroundTraffic=" + tmp))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("backgroundTraffic").hasMessageContaining("has no effect");
        // help text: ParseScenarioKeysTest.usageTextNamesEveryKnownKey covers every KNOWN_KEYS entry
    }

    // ------------------------------------------------------------------ B6 reserve / bound

    @Test
    @DisplayName("conservative link time = max(daily-max slot, jsprit mean, QSim free flow); missing rows fall back")
    void conservativeLinkTimeIsTheMaximum(@TempDir Path tmp) throws Exception {
        Network net = corridor(1200.0);   // free flow: in/out 51 s, bn 51 s (1000 m at 20 m/s, floor + 1)
        Path bg = backgroundDir(tmp.resolve("bg"), List.of(nce(3600, 0.1)));
        Files.writeString(bg.resolve(BackgroundTraffic.DAILY_MAX_FILE), "# BG_VERSION=bg-1\n"
                + "link;max_slot_tt_s;slot_start_s;n_slot\nbn;200.000;61200;5\nin;30.000;0;4\n");
        Files.writeString(bg.resolve(BackgroundTraffic.JSPRIT_TT_FILE), "# BG_VERSION=bg-1\n"
                + "link;mean_tt_s;n\nbn;90.000;400\nout;75.500;12\n");
        TravelTime tt = ReturnReserveCalculator.conservativeTravelTime(bg.toString());
        TravelTime ff = ReturnReserveCalculator.V2_CONSERVATIVE.create();
        Link bn = net.getLinks().get(Id.createLinkId("bn"));
        Link in = net.getLinks().get(Id.createLinkId("in"));
        Link out = net.getLinks().get(Id.createLinkId("out"));
        assertThat(tt.getLinkTravelTime(bn, 0, null, null)).as("daily max above jsprit").isEqualTo(200.0);
        assertThat(tt.getLinkTravelTime(in, 0, null, null)).as("never under free flow")
                .isEqualTo(ff.getLinkTravelTime(in, 0, null, null));
        assertThat(tt.getLinkTravelTime(out, 0, null, null)).as("no daily-max row: jsprit mean").isEqualTo(75.5);
        assertThat(tt.getLinkTravelTime(bn, 17 * 3600, null, null)).as("time-invariant envelope").isEqualTo(200.0);

        assertThat(ReturnReserveCalculator.conservativeFor("")).isSameAs(ReturnReserveCalculator.V2_CONSERVATIVE);
        assertThat(ReturnReserveCalculator.conservativeTravelTime(""))
                .isInstanceOf(ReturnReserveCalculator.V2_CONSERVATIVE.create().getClass());
        assertThat(ReturnReserveCalculator.conservativeFor(bg.toString()).label())
                .isNotEqualTo(ReturnReserveCalculator.V2_CONSERVATIVE.label());
    }

    /**
     * Ruling P2 (C2): a link below the jsprit threshold (no {@code jsprit_link_tt.csv} row) that has one
     * congested half hour in {@code daily_max_tt.csv} raises the B6 bound.
     */
    @Test
    @DisplayName("a link under the jsprit threshold with one congested half hour raises the B6 bound and reserve")
    void congestedHalfHourBelowJspritThresholdRaisesTheBound(@TempDir Path tmp) throws Exception {
        Network net = loop();
        Map<Id<Link>, Id<Link>> depot = Map.of(Id.createLinkId("dep"), Id.createLinkId("dep"));
        Path bg = backgroundDir(tmp.resolve("bg"), List.of(nce(3600, 0.1)));
        // 'ret' has no jsprit row (n < min-obs) but one congested slot at 17:00
        Files.writeString(bg.resolve(BackgroundTraffic.DAILY_MAX_FILE), "# BG_VERSION=bg-1\n"
                + "link;max_slot_tt_s;slot_start_s;n_slot\nret;900.000;61200;3\n");
        Files.writeString(bg.resolve(BackgroundTraffic.JSPRIT_TT_FILE), "# BG_VERSION=bg-1\nlink;mean_tt_s;n\n");
        ServiceWindow.Bounds without = ReturnReserveCalculator.bounds(net, null, depot,
                ReturnReserveCalculator.V2_CONSERVATIVE.create());
        ServiceWindow.Bounds with = ReturnReserveCalculator.bounds(net, null, depot,
                ReturnReserveCalculator.conservativeTravelTime(bg.toString()));
        assertThat(with.maxJourneyBoundS()).isGreaterThan(without.maxJourneyBoundS());
        assertThat(with.returnReserveS()).isGreaterThan(without.returnReserveS());

        // an empty profile (no rows at all) gives exactly the free-flow bounds: reserve with >= without
        Path empty = backgroundDir(tmp.resolve("empty"), List.of(nce(3600, 0.1)));
        ServiceWindow.Bounds same = ReturnReserveCalculator.bounds(net, null, depot,
                ReturnReserveCalculator.conservativeTravelTime(empty.toString()));
        assertThat(same).isEqualTo(without);
    }

    // ------------------------------------------------------------------ fingerprint

    @Test
    @DisplayName("fingerprint: background on with the window on is drift against a free-flow preparation and on table change")
    void detectsBackgroundTrafficDrift(@TempDir Path tmp) throws Exception {
        System.setProperty("hagrid.pipeline.root", tmp.toAbsolutePath().toString());
        try {
            Path bg = backgroundDir(tmp.resolve("bg"), List.of(nce(3600, 0.1)));
            String window = ",drtRequestOpen=18000,drtLastPickup=82800";
            HAGRIDSimulationConfig ff = SimulationRunnerUtils.parseScenario(BASE + window);
            HAGRIDSimulationConfig on = SimulationRunnerUtils.parseScenario(BASE + window + ",backgroundTraffic=" + bg);
            Path fp = Path.of(ff.getDrtInputsFingerprint());
            Files.createDirectories(fp.getParent());
            ServiceWindow.Bounds b = new ServiceWindow.Bounds(3000.0, 2500.0);

            hagrid.lausitz.drt.DrtInputsFingerprint.write(ff, fp, b);
            assertThat(hagrid.lausitz.drt.DrtInputsFingerprint.mismatches(ff, fp)).isEmpty();
            assertThat(String.join("\n", Files.readAllLines(fp))).doesNotContain("backgroundTraffic");
            assertThat(hagrid.lausitz.drt.DrtInputsFingerprint.mismatches(on, fp))
                    .anyMatch(x -> x.contains("serviceWindow.formula"))
                    .anyMatch(x -> x.contains("backgroundTraffic.dailyMaxSha256") && x.contains("prepared=null"));

            hagrid.lausitz.drt.DrtInputsFingerprint.write(on, fp, b);
            assertThat(hagrid.lausitz.drt.DrtInputsFingerprint.mismatches(on, fp)).isEmpty();
            assertThat(hagrid.lausitz.drt.DrtInputsFingerprint.mismatches(ff, fp)).isNotEmpty();
            Files.writeString(bg.resolve(BackgroundTraffic.DAILY_MAX_FILE), "# BG_VERSION=bg-1\n"
                    + "link;max_slot_tt_s;slot_start_s;n_slot\nl0;99.000;0;3\n");
            assertThat(hagrid.lausitz.drt.DrtInputsFingerprint.mismatches(on, fp))
                    .anyMatch(x -> x.contains("backgroundTraffic.dailyMaxSha256"));

            // window off: the reserve is not computed, so background traffic changes no prepared artifact
            HAGRIDSimulationConfig offWindow = SimulationRunnerUtils.parseScenario(BASE);
            HAGRIDSimulationConfig onNoWindow = SimulationRunnerUtils.parseScenario(BASE + ",backgroundTraffic=" + bg);
            hagrid.lausitz.drt.DrtInputsFingerprint.write(offWindow, fp);
            assertThat(hagrid.lausitz.drt.DrtInputsFingerprint.mismatches(onNoWindow, fp)).isEmpty();
        } finally {
            System.clearProperty("hagrid.pipeline.root");
        }
    }

    @Test
    @DisplayName("final review C3: resolving backgroundTraffic at parse leaves the DRT fingerprint of an absolute path unchanged")
    void parseResolutionKeepsTheFingerprint(@TempDir Path tmp) throws Exception {
        System.setProperty("hagrid.pipeline.root", tmp.toAbsolutePath().toString());
        try {
            Path bg = backgroundDir(tmp.resolve("bg"), List.of(nce(3600, 0.1)));
            String raw = bg.toAbsolutePath().toString();   // what every committed run string passes
            String window = ",drtRequestOpen=18000,drtLastPickup=82800";
            HAGRIDSimulationConfig cfg = SimulationRunnerUtils.parseScenario(BASE + window + ",backgroundTraffic=" + raw);
            assertThat(cfg.getBackgroundTraffic()).isEqualTo(raw);
            Path fp = Path.of(cfg.getDrtInputsFingerprint());
            Files.createDirectories(fp.getParent());
            hagrid.lausitz.drt.DrtInputsFingerprint.write(cfg, fp, new ServiceWindow.Bounds(3000.0, 2500.0));
            java.util.Properties p = new java.util.Properties();
            try (java.io.Reader r = Files.newBufferedReader(fp)) {
                p.load(r);
            }
            // the entries the fingerprint derived from the RAW string before C3 (Path.of(raw) at each use)
            assertThat(p.getProperty("backgroundTraffic.bgVersion"))
                    .isEqualTo(BackgroundTraffic.bgVersionOrAbsent(Path.of(raw)));
            assertThat(p.getProperty("backgroundTraffic.dailyMaxSha256"))
                    .isEqualTo(BackgroundTraffic.sha256(Path.of(raw).resolve(BackgroundTraffic.DAILY_MAX_FILE)));
            assertThat(p.getProperty("backgroundTraffic.jspritTtSha256"))
                    .isEqualTo(BackgroundTraffic.sha256(Path.of(raw).resolve(BackgroundTraffic.JSPRIT_TT_FILE)));
            assertThat(p.getProperty("serviceWindow.formula"))
                    .endsWith("travelTime=" + ReturnReserveCalculator.conservativeFor(raw).label());
            // the path string itself never enters, so an unnormalised spelling of the same directory matches
            assertThat(p.values()).noneMatch(v -> v.toString().contains(raw));
            HAGRIDSimulationConfig unnormalised = SimulationRunnerUtils.parseScenario(BASE + window
                    + ",backgroundTraffic=" + raw + java.io.File.separator + "." + java.io.File.separator);
            assertThat(unnormalised.getBackgroundTraffic()).isEqualTo(raw);
            assertThat(hagrid.lausitz.drt.DrtInputsFingerprint.mismatches(unnormalised, fp)).isEmpty();
        } finally {
            System.clearProperty("hagrid.pipeline.root");
        }
    }

    @Test
    @DisplayName("final review C3: validateInputFiles fails on an unusable background output before any jsprit work")
    void validationChecksTheBackgroundOutputUpFront(@TempDir Path tmp) throws Exception {
        System.setProperty("hagrid.pipeline.root", tmp.toAbsolutePath().toString());
        try {
            Path bg = backgroundDir(tmp.resolve("bg"), List.of(nce(3600, 0.1)));
            String window = ",drtRequestOpen=18000,drtLastPickup=82800";
            // a valid output adds no problem (the rest of the inputs are missing in this sandbox)
            assertThatThrownBy(() -> SimulationRunnerUtils.parseScenario(BASE + window + ",backgroundTraffic=" + bg)
                    .validateInputFiles()).hasMessageNotContaining("Invalid background traffic");
            // an unfinished extraction: reported by validation, not after jsprit
            Files.writeString(bg.resolve(BackgroundTraffic.MANIFEST_FILE),
                    "{\n \"bg_version\": \"bg-1\",\n \"mode\": \"run\",\n \"status\": \"running\"\n}\n");
            assertThatThrownBy(() -> SimulationRunnerUtils.parseScenario(BASE + ",backgroundTraffic=" + bg)
                    .validateInputFiles()).hasMessageContaining("Invalid background traffic")
                    .hasMessageContaining("status 'running'");
            Files.writeString(bg.resolve(BackgroundTraffic.MANIFEST_FILE),
                    "{\n \"bg_version\": \"bg-1\",\n \"mode\": \"run\",\n \"status\": \"ok\"\n}\n");
            // a broken daily-max table: read by the B6 bounds only with the window on
            Files.writeString(bg.resolve(BackgroundTraffic.DAILY_MAX_FILE), "# BG_VERSION=bg-1\nwrong;header\n");
            assertThatThrownBy(() -> SimulationRunnerUtils.parseScenario(BASE + window + ",backgroundTraffic=" + bg)
                    .validateInputFiles()).hasMessageContaining("Invalid background traffic")
                    .hasMessageContaining(BackgroundTraffic.DAILY_MAX_FILE);
            assertThatThrownBy(() -> SimulationRunnerUtils.parseScenario(BASE + ",backgroundTraffic=" + bg)
                    .validateInputFiles()).hasMessageNotContaining("Invalid background traffic");
        } finally {
            System.clearProperty("hagrid.pipeline.root");
        }
    }

    @Test
    @DisplayName("validateInputFiles creates no link ids: the id index order is that of the run, not of the early check (METHODS-LOG 2.111)")
    void validationCreatesNoLinkIds(@TempDir Path tmp) throws Exception {
        System.setProperty("hagrid.pipeline.root", tmp.toAbsolutePath().toString());
        try {
            Path bg = backgroundDir(tmp.resolve("bg"), List.of(nce(3600, 0.1)));
            // links no other test has named: an id that exists already would hide its creation
            String fresh = "idorder_" + System.nanoTime() + "_";
            String dailyMax = "# BG_VERSION=bg-1\nlink;max_slot_tt_s;slot_start_s;n_slot\n"
                    + fresh + "a;12.5;28800;4\n" + fresh + "b;7.0;61200;2\n";
            String jspritTt = "# BG_VERSION=bg-1\nlink;mean_tt_s;n\n" + fresh + "a;9.0;40\n" + fresh + "c;3.0;11\n";
            Files.writeString(bg.resolve(BackgroundTraffic.DAILY_MAX_FILE), dailyMax);
            Files.writeString(bg.resolve(BackgroundTraffic.JSPRIT_TT_FILE), jspritTt);
            HAGRIDSimulationConfig cfg = SimulationRunnerUtils.parseScenario(
                    BASE + ",drtRequestOpen=18000,drtLastPickup=82800,backgroundTraffic=" + bg);

            int before = Id.getNumberOfIds(Link.class);
            // valid tables: no background problem (the rest of the inputs are missing in this sandbox)
            assertThatThrownBy(cfg::validateInputFiles).hasMessageNotContaining("Invalid background traffic");
            assertThat(Id.getNumberOfIds(Link.class)).as("link ids after the early check").isEqualTo(before);

            // the early check still reads both tables to the end: a link listed twice is reported
            Files.writeString(bg.resolve(BackgroundTraffic.JSPRIT_TT_FILE), jspritTt + fresh + "c;4.0;2\n");
            assertThatThrownBy(cfg::validateInputFiles).hasMessageContaining("Invalid background traffic")
                    .hasMessageContaining(BackgroundTraffic.JSPRIT_TT_FILE).hasMessageContaining("listed twice");
            Files.writeString(bg.resolve(BackgroundTraffic.JSPRIT_TT_FILE), jspritTt);
            assertThat(Id.getNumberOfIds(Link.class)).as("link ids after a failed early check").isEqualTo(before);

            // positive control: the reader the run uses does create them, in the same tables
            assertThat(BackgroundTraffic.profileMaxLinkTimes(bg))
                    .containsOnly(Map.entry(Id.createLinkId(fresh + "a"), 12.5),
                            Map.entry(Id.createLinkId(fresh + "b"), 7.0), Map.entry(Id.createLinkId(fresh + "c"), 3.0));
            assertThat(Id.getNumberOfIds(Link.class)).isEqualTo(before + 3);
            // ... in file order: daily-max table first (a, b), then what the jsprit table adds (c)
            assertThat(Id.createLinkId(fresh + "a").index()).isEqualTo(before);
            assertThat(Id.createLinkId(fresh + "b").index()).isEqualTo(before + 1);
            assertThat(Id.createLinkId(fresh + "c").index()).isEqualTo(before + 2);
        } finally {
            System.clearProperty("hagrid.pipeline.root");
        }
    }

    @Test
    @DisplayName("ARTIFACT_VERSION bumped for the background reserve (v2-5)")
    void artifactVersionBumped() throws Exception {
        java.lang.reflect.Field f = hagrid.lausitz.drt.DrtInputsFingerprint.class.getDeclaredField("ARTIFACT_VERSION");
        f.setAccessible(true);
        assertThat(f.get(null)).isEqualTo("v2-5");
    }

    // ================================================================== fixtures

    /** A change event setting the bottleneck {@code bn} (or {@code link}) to {@code vehPerS} at {@code t}. */
    private static NetworkChangeEvent nce(double t, double vehPerS) {
        return nce(t, vehPerS, "bn");
    }

    private static NetworkChangeEvent nce(double t, double vehPerS, String link) {
        NetworkChangeEvent e = new NetworkChangeEvent(t);
        // the link object is resolved by id when the file is written/read; a stand-alone link carries the id
        Network n = NetworkUtils.createNetwork();
        Node a = n.getFactory().createNode(Id.createNodeId("x"), new Coord(0, 0));
        Node b = n.getFactory().createNode(Id.createNodeId("y"), new Coord(1, 0));
        e.addLink(n.getFactory().createLink(Id.createLinkId(link), a, b));
        e.setFlowCapacityChange(new NetworkChangeEvent.ChangeValue(
                NetworkChangeEvent.ChangeType.ABSOLUTE_IN_SI_UNITS, vehPerS));
        return e;
    }

    /** A C2-shaped output directory: NCE file, manifest, both travel-time tables (header only). */
    static Path backgroundDir(Path dir, List<NetworkChangeEvent> events) throws Exception {
        Files.createDirectories(dir);
        new NetworkChangeEventsWriter().write(dir.resolve(BackgroundTraffic.NCE_FILE).toString(), events);
        Files.writeString(dir.resolve(BackgroundTraffic.MANIFEST_FILE),
                "{\n \"bg_version\": \"bg-1\",\n \"mode\": \"run\",\n \"status\": \"ok\"\n}\n");
        Files.writeString(dir.resolve(BackgroundTraffic.DAILY_MAX_FILE),
                "# BG_VERSION=bg-1\nlink;max_slot_tt_s;slot_start_s;n_slot\n");
        Files.writeString(dir.resolve(BackgroundTraffic.JSPRIT_TT_FILE), "# BG_VERSION=bg-1\nlink;mean_tt_s;n\n");
        return dir;
    }

    /** in (wide) -> bn (bottleneck, {@code capVph}) -> out (wide); 1000 m each at 20 m/s; back closes the loop. */
    private static Network corridor(double capVph) {
        Network n = NetworkUtils.createNetwork();
        NetworkFactory f = n.getFactory();
        Node n0 = node(n, f, "n0", 0);
        Node n1 = node(n, f, "n1", 1000);
        Node n2 = node(n, f, "n2", 2000);
        Node n3 = node(n, f, "n3", 3000);
        link(n, f, "in", n0, n1, 36000.0, 10);
        link(n, f, "bn", n1, n2, capVph, 1);
        link(n, f, "out", n2, n3, 36000.0, 10);
        link(n, f, "back", n3, n0, 36000.0, 10);   // strongly connected, as the QSim's car network requires
        return n;
    }

    /** dep (S -> A), go (A -> B), ret (B -> A), dep_r (A -> S): a loop for the bound tests. */
    private static Network loop() {
        Network n = NetworkUtils.createNetwork();
        NetworkFactory f = n.getFactory();
        Node s = node(n, f, "S", -100);
        Node a = node(n, f, "A", 0);
        Node b = node(n, f, "B", 2000);
        link(n, f, "dep", s, a, 1800.0, 1);
        link(n, f, "dep_r", a, s, 1800.0, 1);
        link(n, f, "go", a, b, 1800.0, 1);
        link(n, f, "ret", b, a, 1800.0, 1);
        return n;
    }

    private static Node node(Network n, NetworkFactory f, String id, double x) {
        Node node = f.createNode(Id.createNodeId(id), new Coord(x, 0));
        n.addNode(node);
        return node;
    }

    private static void link(Network n, NetworkFactory f, String id, Node from, Node to, double cap, int lanes) {
        Link l = f.createLink(Id.createLinkId(id), from, to);
        l.setLength(Math.abs(to.getCoord().getX() - from.getCoord().getX()));
        l.setFreespeed(20.0);
        l.setCapacity(cap);
        l.setNumberOfLanes(lanes);
        l.setAllowedModes(Set.of(TransportMode.car, TransportMode.drt));
        n.addLink(l);
    }

    /**
     * One mobsim on the corridor with the change events of {@code bg} loaded through the switch: one vehicle
     * of {@code pcu} departs on {@code in} every {@code headwayS} from {@code firstDep} to {@code lastDep}; the
     * production qsim settings (kinematic waves, PassingQ, factors 1). Returns the PCU leaving {@code bn} per
     * {@code binS} bin (bin = floor(t / binS)).
     */
    private static Map<Integer, Double> bottleneckOutflow(Path tmp, Path bg, double capVph, double pcu,
                                                          double firstDep, double lastDep, double headwayS,
                                                          int binS) throws Exception {
        Files.createDirectories(tmp);
        Path netFile = tmp.resolve("corridor.xml");
        new NetworkWriter(corridor(capVph)).write(netFile.toString());
        Config config = ConfigUtils.createConfig();
        config.network().setInputFile(netFile.toString());
        QSimConfigGroup q = config.qsim();
        q.setEndTime(36 * 3600);
        q.setFlowCapFactor(1.0);
        q.setStorageCapFactor(1.0);
        q.setTrafficDynamics(QSimConfigGroup.TrafficDynamics.kinematicWaves);
        q.setLinkDynamics(QSimConfigGroup.LinkDynamics.PassingQ);
        q.setInsertingWaitingVehiclesBeforeDrivingVehicles(true);
        q.setStuckTime(36 * 3600);   // a saturated queue must not be cleared by the stuck rule
        q.setMainModes(Set.of(TransportMode.car));
        q.setVehiclesSource(QSimConfigGroup.VehiclesSource.modeVehicleTypesFromVehiclesData);
        BackgroundTraffic.apply(config, bg.toString());
        Scenario sc = ScenarioUtils.loadScenario(config);
        VehicleType type = VehicleUtils.createVehicleType(Id.create(TransportMode.car, VehicleType.class));
        type.setPcuEquivalents(pcu);
        type.setMaximumVelocity(30.0);
        sc.getVehicles().addVehicleType(type);
        Population pop = sc.getPopulation();
        PopulationFactory pf = pop.getFactory();
        Link in = sc.getNetwork().getLinks().get(Id.createLinkId("in"));
        Link out = sc.getNetwork().getLinks().get(Id.createLinkId("out"));
        int i = 0;
        for (double t = firstDep; t <= lastDep; t += headwayS) {
            Person p = pf.createPerson(Id.createPersonId("p" + i++));
            Plan plan = pf.createPlan();
            Activity h = pf.createActivityFromLinkId("h", in.getId());
            h.setEndTime(t);
            plan.addActivity(h);
            Leg leg = pf.createLeg(TransportMode.car);
            leg.setRoute(RouteUtils.createLinkNetworkRouteImpl(in.getId(), List.of(Id.createLinkId("bn")),
                    out.getId()));
            plan.addLeg(leg);
            plan.addActivity(pf.createActivityFromLinkId("w", out.getId()));
            p.addPlan(plan);
            p.setSelectedPlan(plan);
            pop.addPerson(p);
        }
        PrepareForSimUtils.createDefaultPrepareForSim(sc).run();
        EventsManager events = EventsUtils.createEventsManager();
        Map<Integer, Double> bins = new TreeMap<>();
        events.addHandler((LinkLeaveEventHandler) e -> {
            if (e.getLinkId().toString().equals("bn")) {
                bins.merge((int) Math.floor(e.getTime() / binS), pcu, Double::sum);
            }
        });
        new QSimBuilder(config).useDefaults().build(sc, events).run();
        return bins;
    }

    /** Base config, DRT network, plans, fleet for the path-based DrtScenarioBuilder overloads. */
    private static String[] drtInputs(Path tmp) throws Exception {
        Network net = NetworkUtils.createNetwork();
        NetworkFactory f = net.getFactory();
        Node[] nodes = new Node[4];
        double[][] xy = {{100, 100}, {1000, 100}, {1000, 1000}, {100, 1000}};
        for (int i = 0; i < 4; i++) {
            nodes[i] = f.createNode(Id.createNodeId("n" + i), new Coord(xy[i][0], xy[i][1]));
            net.addNode(nodes[i]);
        }
        for (int i = 0; i < 4; i++) {
            for (String[] dir : new String[][]{{"l" + i, "f"}, {"l" + i + "r", "r"}}) {
                Node from = dir[1].equals("f") ? nodes[i] : nodes[(i + 1) % 4];
                Node to = dir[1].equals("f") ? nodes[(i + 1) % 4] : nodes[i];
                Link l = f.createLink(Id.createLinkId(dir[0]), from, to);
                l.setLength(1000);
                l.setFreespeed(13.9);
                l.setCapacity(1800);
                l.setNumberOfLanes(1);
                l.setAllowedModes(Set.of(TransportMode.car, TransportMode.drt));
                net.addLink(l);
            }
        }
        Path netFile = tmp.resolve("drt_network.xml.gz");
        new NetworkWriter(net).write(netFile.toString());
        Path fleet = tmp.resolve("fleet.xml.gz");
        DrtFleetGenerator.write(net, 2, 8, 0.0, 86400.0, fleet);
        Population pop = PopulationUtils.createPopulation(ConfigUtils.createConfig());
        Person p = pop.getFactory().createPerson(Id.createPersonId("p0"));
        Plan plan = pop.getFactory().createPlan();
        Activity h = pop.getFactory().createActivityFromCoord("home", new Coord(150, 150));
        h.setEndTime(8 * 3600);
        plan.addActivity(h);
        plan.addLeg(pop.getFactory().createLeg(TransportMode.walk));
        plan.addActivity(pop.getFactory().createActivityFromCoord("work", new Coord(950, 950)));
        p.addPlan(plan);
        pop.addPerson(p);
        Path plans = tmp.resolve("plans.xml.gz");
        PopulationUtils.writePopulation(pop, plans.toString());
        URL cfg = BackgroundTrafficTest.class.getClassLoader().getResource("lausitz-native-like.config.xml");
        assertThat(cfg).isNotNull();
        return new String[]{cfg.toString(), netFile.toString(), plans.toString(), fleet.toString()};
    }

    private static String xml(Config config) {
        StringWriter w = new StringWriter();
        new ConfigWriter(config).writeStream(w);
        return w.toString();
    }
}
