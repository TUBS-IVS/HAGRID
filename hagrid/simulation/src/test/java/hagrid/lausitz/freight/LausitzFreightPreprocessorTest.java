package hagrid.lausitz.freight;

import hagrid.lausitz.drt.DrtDepotReader;
import hagrid.lausitz.drt.DrtE2eFixtures;
import hagrid.lausitz.modular.Modular;
import hagrid.lausitz.modular.ModularVehicleTypes;
import hagrid.core.util.Delivery;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.api.io.TempDir;
import org.matsim.api.core.v01.Coord;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.network.Link;
import org.matsim.api.core.v01.network.Network;
import org.matsim.api.core.v01.network.Node;
import org.matsim.core.config.ConfigUtils;
import org.matsim.core.network.NetworkUtils;
import org.matsim.core.network.io.NetworkWriter;
import org.matsim.core.scenario.ScenarioUtils;
import org.matsim.freight.carriers.Carrier;
import org.matsim.freight.carriers.CarrierPlanXmlReader;
import org.matsim.freight.carriers.Carriers;
import org.matsim.freight.carriers.CarrierVehicleTypeWriter;
import org.matsim.freight.carriers.CarrierVehicleTypes;
import org.matsim.freight.carriers.ScheduledTour;
import org.matsim.testcases.MatsimTestUtils;
import org.matsim.vehicles.VehicleType;
import org.matsim.vehicles.VehicleUtils;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Random;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("LausitzFreightPreprocessor")
class LausitzFreightPreprocessorTest {

    @RegisterExtension
    public MatsimTestUtils utils = new MatsimTestUtils();

    @Test
    @DisplayName("run() produces a routed carrier XML with one carrier per demanded LSP")
    void producesRoutedCarriers() throws Exception {
        Path dir = Path.of(utils.getOutputDirectory());
        StagedFixture fixture = stageLmdFixture(dir);

        Path carriersOut = dir.resolve("lmd_carriers_routed.xml");
        LausitzFreightPreprocessor.run(fixture.demandShp().toString(), fixture.depotCsv().toString(),
                fixture.netFile().toString(), fixture.typesFile().toString(), carriersOut.toString(), /*jsprit*/ 1);

        assertThat(Files.exists(carriersOut)).isTrue();

        // load the result and assert carriers + selected (routed) plans
        var scenario = ScenarioUtils.createScenario(ConfigUtils.createConfig());
        Carriers carriers = new Carriers();
        new CarrierPlanXmlReader(carriers, fixture.types()).readFile(carriersOut.toString());
        assertThat(carriers.getCarriers()).containsOnlyKeys(
                Id.create("dhl", Carrier.class), Id.create("hermes", Carrier.class));
        assertThat(carriers.getCarriers().get(Id.create("dhl", Carrier.class)).getSelectedPlan())
                .as("dhl carrier must have a routed (selected) plan").isNotNull();
        assertThat(carriers.getCarriers().get(Id.create("hermes", Carrier.class)).getSelectedPlan())
                .as("hermes carrier must have a routed (selected) plan").isNotNull();
    }

    /**
     * Pins the LMD_BASELINE carrier output to a golden hash. The Baseline is explicitly out of
     * scope for the district-depot change (spec 2026-08-17 §D2), and
     * {@code LmdCarrierBuilder.buildCore} documents an RNG draw-order contract that the overlay
     * rework touches. If this fails, the Baseline moved and every existing Baseline run became
     * incomparable.
     *
     * <p>Golden re-pinned 2026-11-03 (hannover-consistency-fixes Task 7): the output gained exactly
     * one {@code dailyDeliveryBias} attribute line per carrier. With those lines removed the file
     * hashes to the previous golden 6ce4bf6e...49628, i.e. routes and departures are unchanged.
     */
    @Test
    void baselineCarrierOutputIsUnchanged(@TempDir Path tmp) throws Exception {
        StagedFixture fixture = stageLmdFixture(tmp);
        Path out = tmp.resolve("baseline_carriers.xml");
        LausitzFreightPreprocessor.run(fixture.demandShp().toString(), fixture.depotCsv().toString(),
                fixture.netFile().toString(), fixture.typesFile().toString(), out.toString(),
                /*jspritIterations*/ 5);

        String actual = sha256(out);
        Path golden = Path.of("src/test/resources/baseline-golden/carriers-golden.sha256");
        assertThat(golden).as("golden file missing - see plan Task 1 Step 2").exists();
        assertThat(actual)
                .as("Baseline carrier output changed. The Baseline is out of scope for the "
                        + "district-depot change (spec §D2) - investigate before proceeding.")
                .isEqualTo(Files.readString(golden).trim());
    }

    /**
     * Task C5: the new entry point with {@code backgroundTraffic} absent is the golden output as well (the
     * jsprit costs keep the freight default travel time, {@code backgroundProfile = null}).
     */
    @Test
    void baselineWithoutBackgroundProfileIsGolden(@TempDir Path tmp) throws Exception {
        StagedFixture fixture = stageLmdFixture(tmp);
        Path out = tmp.resolve("baseline_carriers.xml");
        LausitzFreightPreprocessor.run(fixture.demandShp().toString(), fixture.depotCsv().toString(),
                fixture.netFile().toString(), fixture.typesFile().toString(), out.toString(),
                /*jspritIterations*/ 5, null, null, /*backgroundTraffic*/ null);
        assertThat(sha256(out)).isEqualTo(Files.readString(
                Path.of("src/test/resources/baseline-golden/carriers-golden.sha256")).trim());
    }

    /**
     * Task C5: with {@code backgroundTraffic} set, jsprit plans on the congested static link times of the C2
     * table. Every square link of the fixture is congested to 600 s (free flow 71.9 s), so the routed legs
     * take longer than with the same inputs and no profile.
     */
    @Test
    void baselineWithBackgroundProfilePlansOnCongestedTimes(@TempDir Path tmp) throws Exception {
        StagedFixture fixture = stageLmdFixture(tmp);
        Path shp = tmp.resolve("area").resolve("drt-service-area.shp");
        Files.createDirectories(shp.getParent());
        DrtE2eFixtures.writeRectangleShapefile(shp, -500, -500, 1500, 1500);
        StringBuilder rows = new StringBuilder();
        for (String id : new String[]{"a_b", "b_c", "c_d", "d_a", "b_a", "c_b", "d_c", "a_d"}) {
            rows.append(id).append(";600.0;50\n");
        }
        Path bg = c2RunOutput(tmp.resolve("bg"), shp, rows.toString());

        Path off = tmp.resolve("off.xml");
        Path on = tmp.resolve("on.xml");
        LausitzFreightPreprocessor.run(fixture.demandShp().toString(), fixture.depotCsv().toString(),
                fixture.netFile().toString(), fixture.typesFile().toString(), off.toString(), 5,
                shp.toString(), null, null);
        LausitzFreightPreprocessor.run(fixture.demandShp().toString(), fixture.depotCsv().toString(),
                fixture.netFile().toString(), fixture.typesFile().toString(), on.toString(), 5,
                shp.toString(), null, bg.toString());

        double offLegs = legSeconds(off, fixture.types());
        double onLegs = legSeconds(on, fixture.types());
        assertThat(offLegs).isPositive();
        assertThat(onLegs).as("legs on 600 s links instead of 71.9 s").isGreaterThan(offLegs);
        // every driven leg is a whole number of 600 s links (the to-link counts, the from-link does not)
        Carriers routed = new Carriers();
        new CarrierPlanXmlReader(routed, fixture.types()).readFile(on.toString());
        routed.getCarriers().values().forEach(c -> c.getSelectedPlan().getScheduledTours().forEach(st ->
                st.getTour().getTourElements().stream()
                        .filter(e -> e instanceof org.matsim.freight.carriers.Tour.Leg)
                        .map(e -> ((org.matsim.freight.carriers.Tour.Leg) e).getExpectedTransportTime())
                        .forEach(t -> assertThat(t % 600.0).as("leg " + t).isEqualTo(0.0))));
    }

    /** Sum of the expected transport times of every leg of every selected plan. */
    private static double legSeconds(Path carriersFile, CarrierVehicleTypes types) {
        Carriers routed = new Carriers();
        new CarrierPlanXmlReader(routed, types).readFile(carriersFile.toString());
        return routed.getCarriers().values().stream()
                .flatMap(c -> c.getSelectedPlan().getScheduledTours().stream())
                .flatMap(st -> st.getTour().getTourElements().stream())
                .filter(e -> e instanceof org.matsim.freight.carriers.Tour.Leg)
                .mapToDouble(e -> ((org.matsim.freight.carriers.Tour.Leg) e).getExpectedTransportTime())
                .sum();
    }

    /** A minimal C2 {@code --mode run} output whose manifest names {@code areaShp} as the area. */
    static Path c2RunOutput(Path dir, Path areaShp, String jspritRows) throws Exception {
        Files.createDirectories(dir);
        Files.writeString(dir.resolve("manifest.json"), "{\"bg_version\": \"bg-1\", \"mode\": \"run\","
                + " \"status\": \"ok\", \"parameters\": {\"min_obs\": 10, \"delivery_window_s\": [27000.0, 75600.0]},"
                + " \"inputs\": {\"area\": {\"path\": \"x\", \"sha256\": \"" + sha256(areaShp) + "\"}}}");
        Files.writeString(dir.resolve("background_nce.xml.gz"), "");
        Files.writeString(dir.resolve("daily_max_tt.csv"), "# BG_VERSION=bg-1\nlink;max_slot_tt_s;slot_start_s;n_slot\n");
        Files.writeString(dir.resolve("jsprit_link_tt.csv"), "# BG_VERSION=bg-1\nlink;mean_tt_s;n\n" + jspritRows);
        return dir;
    }

    private static String sha256(Path file) throws Exception {
        java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-256");
        md.update(Files.readAllBytes(file));
        return java.util.HexFormat.of().formatHex(md.digest());
    }

    @Test
    @DisplayName("run(): the second call with identical inputs is a cache hit, byte-identical and golden")
    void runIsServedFromTheCacheOnTheSecondCall(@TempDir Path tmp) throws Exception {
        StagedFixture fixture = stageLmdFixture(tmp);
        Path cacheDir = tmp.resolve("jsprit-cache");
        Path out1 = tmp.resolve("RUN_A_lmd_carriers_routed.xml");
        Path out2 = tmp.resolve("b").resolve("carriers").resolve("RUN_B_lmd_carriers_routed.xml");
        JarFingerprint.setOverrideForTests("test-fingerprint");
        JspritPlanCache.resetJvmScenarioForTests();   // other tests in this JVM may have claimed it
        try {
            JspritCacheResult r1 = LausitzFreightPreprocessor.run(fixture.demandShp().toString(),
                    fixture.depotCsv().toString(), fixture.netFile().toString(), fixture.typesFile().toString(),
                    out1.toString(), /*jspritIterations*/ 5, null, cacheDir);
            JspritCacheResult r2 = LausitzFreightPreprocessor.run(fixture.demandShp().toString(),
                    fixture.depotCsv().toString(), fixture.netFile().toString(), fixture.typesFile().toString(),
                    out2.toString(), /*jspritIterations*/ 5, null, cacheDir);

            assertThat(r1.status()).isEqualTo(JspritCacheResult.Status.MISS);
            assertThat(r2.status()).isEqualTo(JspritCacheResult.Status.HIT);
            assertThat(r2.sourceRun()).isEqualTo("RUN_A");
            assertThat(Files.mismatch(out1, out2)).isEqualTo(-1L);
            // same fixture and jspritIterations as baselineCarrierOutputIsUnchanged: the hit is the golden output
            assertThat(sha256(out2)).isEqualTo(Files.readString(
                    Path.of("src/test/resources/baseline-golden/carriers-golden.sha256")).trim());
        } finally {
            JarFingerprint.setOverrideForTests(null);
            JspritPlanCache.resetJvmScenarioForTests();
        }
    }

    @Test
    @DisplayName("runModular(): the second call with identical inputs is a cache hit and byte-identical")
    void runModularIsServedFromTheCacheOnTheSecondCall(@TempDir Path tmp) throws Exception {
        StagedFixture fixture = stageLmdFixture(tmp);
        Path shpFile = tmp.resolve("service-area.shp");
        DrtE2eFixtures.writeSquareShapefile(shpFile, 1000.0);
        Path cacheDir = tmp.resolve("jsprit-cache");
        Path out1 = tmp.resolve("RUN_M1_lmd_carriers_routed.xml");
        Path out2 = tmp.resolve("RUN_M2_lmd_carriers_routed.xml");
        JarFingerprint.setOverrideForTests("test-fingerprint");
        JspritPlanCache.resetJvmScenarioForTests();   // other tests in this JVM may have claimed it
        try {
            JspritCacheResult r1 = LausitzFreightPreprocessor.runModular(fixture.demandShp().toString(),
                    fixture.depotCsv().toString(), fixture.netFile().toString(), fixture.typesFile().toString(),
                    out1.toString(), 1, shpFile.toString(), 12600, List.of(), 300, cacheDir);
            JspritCacheResult r2 = LausitzFreightPreprocessor.runModular(fixture.demandShp().toString(),
                    fixture.depotCsv().toString(), fixture.netFile().toString(), fixture.typesFile().toString(),
                    out2.toString(), 1, shpFile.toString(), 12600, List.of(), 300, cacheDir);

            assertThat(r1.status()).isEqualTo(JspritCacheResult.Status.MISS);
            assertThat(r1.variant()).isEqualTo("modular");
            assertThat(r2.status()).isEqualTo(JspritCacheResult.Status.HIT);
            assertThat(Files.mismatch(out1, out2)).isEqualTo(-1L);
            Carriers routed = new Carriers();
            new CarrierPlanXmlReader(routed, ModularVehicleTypes.createCapsuleTypes(fixture.typesFile().toString()))
                    .readFile(out2.toString());
            assertThat(routed.getCarriers()).isNotEmpty();
        } finally {
            JarFingerprint.setOverrideForTests(null);
            JspritPlanCache.resetJvmScenarioForTests();
        }
    }

    @Test
    @DisplayName("without a JAR (tests, IDE) the cache is off and nothing is stored")
    void withoutAJarTheCacheIsOffAndStoresNothing(@TempDir Path tmp) throws Exception {
        StagedFixture fixture = stageLmdFixture(tmp);
        Path cacheDir = tmp.resolve("jsprit-cache");
        Path out = tmp.resolve("RUN_X_lmd_carriers_routed.xml");
        JspritCacheResult r = LausitzFreightPreprocessor.run(fixture.demandShp().toString(),
                fixture.depotCsv().toString(), fixture.netFile().toString(), fixture.typesFile().toString(),
                out.toString(), 1, null, cacheDir);
        assertThat(r.status()).isEqualTo(JspritCacheResult.Status.OFF);
        assertThat(r.reason()).isEqualTo("no-jar");
        assertThat(Files.exists(out)).isTrue();
        assertThat(Files.exists(cacheDir)).isFalse();
    }

    /**
     * Fixture files (+ the in-memory van {@link CarrierVehicleTypes}) shared by every
     * {@link #stageLmdFixture(Path)} caller: grid network, single van type, dhl+hermes depot csv,
     * 3-point demand shapefile. {@code producesRoutedCarriers()} and the runModular tests below all
     * stage the IDENTICAL recipe, so it lives here exactly once (review Finding 1, 2026-07-28).
     */
    private record StagedFixture(Path netFile, Path typesFile, Path depotCsv, Path demandShp,
                                  CarrierVehicleTypes types) {}

    /**
     * Stages the tiny grid network / single van type / dhl+hermes depot csv / 3-point demand
     * shapefile shared by every test in this class that needs a routable LMD/Modular fixture.
     *
     * <p>The depot csv carries a {@code site} column (dhl -&gt; wittichenau, hermes -&gt; hoy_sued,
     * mirroring the real depot naming, spec 2026-08-17 D7) so {@link DrtDepotReader#readBySite}
     * can resolve it; {@link LmdDepotLoader#load} only reads columns 0-2, so this is invisible to
     * the Baseline path and does not move {@code baselineCarrierOutputIsUnchanged}'s golden hash.
     */
    private StagedFixture stageLmdFixture(Path dir) throws Exception {
        // tiny grid network (car), 4 links in a square
        var net = NetworkUtils.createNetwork();
        Node a = NetworkUtils.createAndAddNode(net, Id.createNodeId("a"), new Coord(0, 0));
        Node b = NetworkUtils.createAndAddNode(net, Id.createNodeId("b"), new Coord(1000, 0));
        Node c = NetworkUtils.createAndAddNode(net, Id.createNodeId("c"), new Coord(1000, 1000));
        Node d = NetworkUtils.createAndAddNode(net, Id.createNodeId("d"), new Coord(0, 1000));
        for (var e : new Node[][]{{a, b}, {b, c}, {c, d}, {d, a}, {b, a}, {c, b}, {d, c}, {a, d}}) {
            NetworkUtils.createAndAddLink(net, Id.createLinkId(e[0].getId() + "_" + e[1].getId()),
                    e[0], e[1], 1000, 13.9, 1800, 1);
        }
        Path netFile = dir.resolve("net.xml.gz");
        new NetworkWriter(net).write(netFile.toString());

        // van types XML
        CarrierVehicleTypes types = new CarrierVehicleTypes();
        VehicleType m = VehicleUtils.createVehicleType(Id.create("ct_cep_size_m", VehicleType.class));
        m.getCapacity().setOther(165); m.setNetworkMode("car");
        m.getCostInformation().setCostsPerMeter(0.0004).setCostsPerSecond(0.0).setFixedCost(170.0);
        types.getVehicleTypes().put(m.getId(), m);
        Path typesFile = dir.resolve("vans.xml");
        new CarrierVehicleTypeWriter(types).write(typesFile.toString());

        // depot CSV (dhl + hermes), with a site column for DrtDepotReader.readBySite
        Path depotCsv = dir.resolve("depots.csv");
        Files.writeString(depotCsv,
                "provider;x;y;site\ndhl;0;0;wittichenau\nhermes;1000;1000;hoy_sued\n");

        // demand shapefile with 3 points carrying dhl + hermes parcels
        Path demandShp = dir.resolve("demand.shp");
        LmdTestShapefiles.writeDemand(demandShp,
                new double[][]{{200, 100}, {800, 100}, {500, 900}},
                new long[]{4, 6, 0},     // dhl_tag (B2C)
                new long[]{1, 0, 0},     // dhl_type (B2B)
                new long[]{0, 0, 5});    // hermes_tag (B2C)

        return new StagedFixture(netFile, typesFile, depotCsv, demandShp, types);
    }

    @Test
    @DisplayName("runModular: ONLY the capsule type, full 07:30-21:00 day window (C4 revised)")
    void runModularRoutesWithCapsuleTypeAndDayWindow(@TempDir Path tmp) throws Exception {
        // stage grid network / demand shp / depots csv / vans.xml exactly like the existing
        // run(...) test in this class (via the shared stageLmdFixture helper), then:
        StagedFixture fixture = stageLmdFixture(tmp);
        Path shpFile = tmp.resolve("service-area.shp");
        DrtE2eFixtures.writeSquareShapefile(shpFile, 1000.0);

        Path carriersOut = tmp.resolve("modular_carriers_routed.xml");
        LausitzFreightPreprocessor.runModular(fixture.demandShp().toString(), fixture.depotCsv().toString(),
                fixture.netFile().toString(), fixture.typesFile().toString(), carriersOut.toString(),
                /*jspritIterations*/ 1, shpFile.toString(), /*maxTourDurationSeconds*/ 12600);

        Carriers routed = new Carriers();
        CarrierVehicleTypes capsuleTypes = ModularVehicleTypes.createCapsuleTypes(fixture.typesFile().toString());
        new CarrierPlanXmlReader(routed, capsuleTypes).readFile(carriersOut.toString());

        assertThat(routed.getCarriers()).isNotEmpty();
        for (Carrier c : routed.getCarriers().values()) {
            assertThat(c.getSelectedPlan()).isNotNull();
            // every carrier vehicle is a capsule
            c.getCarrierCapabilities().getCarrierVehicles().values().forEach(v ->
                    assertThat(v.getType().getId().toString()).isEqualTo(Modular.CARGO_CAPSULE_TYPE_ID));
            // C4 revised: every vehicle carries the full delivery-day window 07:30-21:00 (no waves)
            for (ScheduledTour st : c.getSelectedPlan().getScheduledTours()) {
                assertThat(st.getVehicle().getEarliestStartTime())
                        .isEqualTo(Modular.DELIVERY_DAY_START_S);
                assertThat(st.getVehicle().getLatestEndTime())
                        .isEqualTo(Modular.DELIVERY_DAY_END_S);
            }
            // Review Finding 2 (2026-07-28): runModular threads DELIVERY_DAY_START_S/END_S into BOTH
            // the vehicle window (asserted above) AND the service-start time window
            // (buildDistrict's serviceTwStart/serviceTwEnd) - assert the latter too, or a
            // regression that dropped the service-window arguments would pass silently.
            c.getServices().values().forEach(s -> {
                assertThat(s.getServiceStaringTimeWindow().getStart())
                        .isEqualTo(Modular.DELIVERY_DAY_START_S);
                assertThat(s.getServiceStaringTimeWindow().getEnd())
                        .isEqualTo(Modular.DELIVERY_DAY_END_S);
            });
        }

        // Review Finding 3 (human decision, 2026-07-28): give maxTourDurationSeconds its first
        // discriminating assertion. Nothing above fails if the cap parameter were silently dropped
        // and routeWithDurationCap fell back to the 7h HAGRIDRouterUtils.MAXROUTEDURATION default -
        // this tiny 3-point fixture routes far inside both 12600s and 25200s. Re-route the SAME
        // fixture with a deliberately small cap (900s) that still lets jsprit serve every stop
        // (FleetSize.INFINITE can always open another tour) but is too short for one tour to cover
        // more than one stop, forcing strictly MORE ScheduledTours than the 12600s run above.
        Path carriersOutSmallCap = tmp.resolve("modular_carriers_routed_smallcap.xml");
        LausitzFreightPreprocessor.runModular(fixture.demandShp().toString(), fixture.depotCsv().toString(),
                fixture.netFile().toString(), fixture.typesFile().toString(), carriersOutSmallCap.toString(),
                /*jspritIterations*/ 5, shpFile.toString(), /*maxTourDurationSeconds*/ 900);

        Carriers routedSmallCap = new Carriers();
        new CarrierPlanXmlReader(routedSmallCap, capsuleTypes).readFile(carriersOutSmallCap.toString());

        int toursAt12600 = routed.getCarriers().values().stream()
                .mapToInt(c -> c.getSelectedPlan().getScheduledTours().size()).sum();
        int toursAt900 = routedSmallCap.getCarriers().values().stream()
                .mapToInt(c -> c.getSelectedPlan().getScheduledTours().size()).sum();
        assertThat(toursAt900)
                .as("a cap tight enough to bind must force strictly MORE tours than the 12600s run - "
                        + "proves maxTourDurationSeconds actually reaches routeWithDurationCap instead "
                        + "of silently defaulting back to the 7h HAGRIDRouterUtils.MAXROUTEDURATION")
                .isGreaterThan(toursAt12600);
        // still fully feasible: the tight cap must split tours, not drop stops
        for (Carrier c : routedSmallCap.getCarriers().values()) {
            Object unassigned = c.getAttributes().getAttribute("unassignedJobs");
            if (unassigned != null) {
                assertThat((int) unassigned)
                        .as("the 900s cap must still be feasible - no service left unassigned")
                        .isEqualTo(0);
            }
        }
    }

    /**
     * Deviation from the plan's Step 1 snippet (spec 2026-08-17 Task 5): that snippet calls
     * {@code LmdTestShapefiles.demandShapefile/depotCsv/networkFile/vehicleTypesFile(tmp)}, but
     * {@code LmdTestShapefiles} only ever offered {@code writeDemand(...)} (Task 1's own interface
     * note says so explicitly) - those four accessors do not exist anywhere in the codebase and no
     * task creates them. Reuses this class's existing {@link #stageLmdFixture(Path)} recipe
     * instead, whose depot csv now carries a {@code wittichenau} site (see its javadoc), and
     * asserts with this file's AssertJ convention rather than the snippet's JUnit
     * {@code assertEquals}/{@code assertNotNull}.
     */
    @Test
    @DisplayName("runModular: one carrier per delivery DISTRICT, not per LSP (spec 2026-08-17 D2/D7)")
    void modularBuildsOneCarrierPerDistrictNotPerProvider(@TempDir Path tmp) throws Exception {
        StagedFixture fixture = stageLmdFixture(tmp);

        Path out = tmp.resolve("carriers.xml.gz");
        LausitzFreightPreprocessor.runModular(
                fixture.demandShp().toString(), fixture.depotCsv().toString(),
                fixture.netFile().toString(), fixture.typesFile().toString(),
                out.toString(), 1, null, 12600,
                List.of("wittichenau"), 300);

        Carriers carriers = new Carriers();
        CarrierVehicleTypes capsuleTypes = ModularVehicleTypes.createCapsuleTypes(fixture.typesFile().toString());
        new CarrierPlanXmlReader(carriers, capsuleTypes).readFile(out.toString());

        assertThat(carriers.getCarriers())
                .as("one open depot + ceiling 300 = one district carrier")
                .hasSize(1);
        Carrier only = carriers.getCarriers().values().iterator().next();
        assertThat(only.getId().toString()).as("carrier id is the district id").isEqualTo("wittichenau");
        assertThat(only.getAttributes().getAttribute("district"))
                .as("buildDistrict must stamp the district attribute the analysis layer reads")
                .isNotNull();
    }

    @Test
    @DisplayName("runModular: with a fold ceiling the depot's tours are folded, without it the cap stays hard")
    void modularFoldsToursWhenAsked(@TempDir Path tmp) throws Exception {
        // Three stops of 10-12 min at one depot. Under a 20-min cap each stop is its own tour; folded up to
        // two hours, with two hours of excess per saved tour, fewer tours take them.
        StagedFixture fixture = stageLmdFixture(tmp);
        int target = 1200;

        Path plain = tmp.resolve("plain.xml.gz");
        LausitzFreightPreprocessor.runModular(
                fixture.demandShp().toString(), fixture.depotCsv().toString(),
                fixture.netFile().toString(), fixture.typesFile().toString(),
                plain.toString(), 20, null, target, List.of("wittichenau"), 300, null, null, null, 0, 0);
        Path folded = tmp.resolve("folded.xml.gz");
        LausitzFreightPreprocessor.runModular(
                fixture.demandShp().toString(), fixture.depotCsv().toString(),
                fixture.netFile().toString(), fixture.typesFile().toString(),
                folded.toString(), 20, null, target, List.of("wittichenau"), 300, null, null, null, 7200, 7200);

        int plainTours = modularTours(plain, fixture);
        int foldedTours = modularTours(folded, fixture);
        assertThat(plainTours).as("fixture: the 20-min cap forces several tours").isGreaterThanOrEqualTo(2);
        assertThat(foldedTours).as("tours under the hard cap: %d", plainTours).isLessThan(plainTours);

        // a ceiling that is not above the target is refused before any routing
        assertThatThrownBy(() -> LausitzFreightPreprocessor.runModular(
                fixture.demandShp().toString(), fixture.depotCsv().toString(),
                fixture.netFile().toString(), fixture.typesFile().toString(),
                tmp.resolve("refused.xml.gz").toString(), 20, null, target, List.of("wittichenau"), 300,
                null, null, null, target, 7200))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("above the tour duration target");
    }

    private static int modularTours(Path routed, StagedFixture fixture) {
        Carriers carriers = new Carriers();
        new CarrierPlanXmlReader(carriers, ModularVehicleTypes.createCapsuleTypes(fixture.typesFile().toString()))
                .readFile(routed.toString());
        return carriers.getCarriers().values().stream()
                .mapToInt(c -> c.getSelectedPlan().getScheduledTours().size()).sum();
    }

    @Test
    @DisplayName("carNetwork() keeps only the connected car sub-network (drops PT-only links + islands)")
    void carNetworkExcludesPtLinksAndDisconnectedComponents() {
        // A network-with-pt analogue: one connected car square + a PT-only link + a detached car island.
        Network full = NetworkUtils.createNetwork();

        // connected car square (8 directed links, strongly connected) — the keep set
        Node a = NetworkUtils.createAndAddNode(full, Id.createNodeId("a"), new Coord(0, 0));
        Node b = NetworkUtils.createAndAddNode(full, Id.createNodeId("b"), new Coord(1000, 0));
        Node c = NetworkUtils.createAndAddNode(full, Id.createNodeId("c"), new Coord(1000, 1000));
        Node d = NetworkUtils.createAndAddNode(full, Id.createNodeId("d"), new Coord(0, 1000));
        for (var e : new Node[][]{{a, b}, {b, c}, {c, d}, {d, a}, {b, a}, {c, b}, {d, c}, {a, d}}) {
            NetworkUtils.createAndAddLink(full, Id.createLinkId(e[0].getId() + "_" + e[1].getId()),
                    e[0], e[1], 1000, 13.9, 1800, 1);
        }

        // PT-only link (allowedModes = {pt}) — must be excluded entirely (services snap here in the raw net)
        Node pt1 = NetworkUtils.createAndAddNode(full, Id.createNodeId("pt_regio_1"), new Coord(100, 100));
        Node pt2 = NetworkUtils.createAndAddNode(full, Id.createNodeId("pt_regio_2"), new Coord(200, 100));
        Link ptLink = NetworkUtils.createAndAddLink(full, Id.createLinkId("pt_0"), pt1, pt2, 100, 13.9, 1800, 1);
        ptLink.setAllowedModes(Set.of("pt"));

        // detached car island (strongly connected pair, but smaller than the square) — NetworkCleaner drops it
        Node e1 = NetworkUtils.createAndAddNode(full, Id.createNodeId("island1"), new Coord(50000, 50000));
        Node e2 = NetworkUtils.createAndAddNode(full, Id.createNodeId("island2"), new Coord(51000, 50000));
        NetworkUtils.createAndAddLink(full, Id.createLinkId("island_fwd"), e1, e2, 1000, 13.9, 1800, 1);
        NetworkUtils.createAndAddLink(full, Id.createLinkId("island_bwd"), e2, e1, 1000, 13.9, 1800, 1);

        Network car = LausitzFreightPreprocessor.carNetwork(full);

        assertThat(car.getLinks().keySet())
                .as("keeps the connected car square")
                .contains(Id.createLinkId("a_b"), Id.createLinkId("b_c"),
                        Id.createLinkId("c_d"), Id.createLinkId("d_a"));
        assertThat(car.getLinks().keySet())
                .as("PT-only links are excluded (no pt_* in the routing graph)")
                .doesNotContain(Id.createLinkId("pt_0"));
        assertThat(car.getLinks().keySet())
                .as("disconnected island is removed by NetworkCleaner")
                .doesNotContain(Id.createLinkId("island_fwd"), Id.createLinkId("island_bwd"));
        assertThat(car.getNodes().keySet())
                .as("no PT pseudo-nodes survive (the source of the pt_regio 'no route' wedge)")
                .doesNotContain(Id.createNodeId("pt_regio_1"), Id.createNodeId("pt_regio_2"));
    }

    /**
     * Arm link length of {@link #twoArmFixture} that puts the whole workload BETWEEN the 7h
     * route-duration cap and the 8h vehicle window: 8 link traversals (out and back on both arms)
     * at 46000 m / 13.9 m/s = 3309.35 s each = 26474.8 s, plus 6 stops of 120 s = 27194.8 s
     * (7.55 h). 25200 s (cap) &lt; 27194.8 s &lt; 28800 s (window, see below).
     */
    private static final double ARM_LINK_BETWEEN_CAP_AND_WINDOW_M = 46_000.0;

    @Test
    @DisplayName("routeWithDurationCap: the 7h route-duration cap - not the 8h vehicle window - splits a 7.55h workload")
    void durationCapForcesTourSplit() {
        // Two limits could split a tour here: the route-duration cap (HAGRIDRouterUtils.MAXROUTEDURATION,
        // 25200 s) and the vehicle's operating window, which LmdCarrierBuilder.build sets to
        // start + MAXROUTEDURATION + 3600 s = 28800 s. The workload (27194.8 s, see
        // ARM_LINK_BETWEEN_CAP_AND_WINDOW_M) fits the window but not the cap, and each arm alone
        // (4 x 3309.35 s + 3 x 120 s = 13597.4 s) fits both. Capacity is non-binding (230 >> 6).
        TwoArmFixture capped = twoArmFixture(ARM_LINK_BETWEEN_CAP_AND_WINDOW_M);
        LausitzFreightPreprocessor.routeWithDurationCap(capped.carriers(), capped.net(), capped.types(),
                /*jsprit*/ 50);
        assertThat(capped.carrier().getSelectedPlan()).isNotNull();
        assertThat(capped.carrier().getSelectedPlan().getScheduledTours())
                .as("the 7h route-duration cap must split the 7.55h two-arm workload into >=2 tours")
                .hasSizeGreaterThanOrEqualTo(2);
        assertThat(capped.carrier().getAttributes().getAttribute("unassignedJobs"))
                .as("the cap must split the workload, not drop stops").isEqualTo(0);

        // Control arm - the proof that the split above is the cap's doing: the SAME fixture with the
        // cap lifted to the window length (28800 s) is served by ONE tour, so the vehicle window
        // alone does not split this workload.
        TwoArmFixture control = twoArmFixture(ARM_LINK_BETWEEN_CAP_AND_WINDOW_M);
        LausitzFreightPreprocessor.routeWithDurationCap(control.carriers(), control.net(), control.types(),
                /*jsprit*/ 50, /*maxRouteDurationSeconds*/ 28800);
        assertThat(control.carrier().getSelectedPlan()).isNotNull();
        assertThat(control.carrier().getSelectedPlan().getScheduledTours())
                .as("with the cap at 28800 s the 8h vehicle window alone must let ONE tour serve all stops")
                .hasSize(1);
        assertThat(control.carrier().getAttributes().getAttribute("unassignedJobs")).isEqualTo(0);

        // Why 46 km and not a rounder 50 km: at 50 km the workload is 8 x 3597.12 s + 720 s =
        // 29497.0 s, longer than the 8h window itself, so the tour is split with or without the
        // 7h cap and the fixture would say nothing about the cap.
        TwoArmFixture tooLong = twoArmFixture(50_000.0);
        LausitzFreightPreprocessor.routeWithDurationCap(tooLong.carriers(), tooLong.net(), tooLong.types(),
                /*jsprit*/ 50, /*maxRouteDurationSeconds*/ 28800);
        assertThat(tooLong.carrier().getSelectedPlan().getScheduledTours())
                .as("a 29497 s workload exceeds the 8h vehicle window - split even with the cap at 28800 s")
                .hasSizeGreaterThanOrEqualTo(2);
    }

    /** Network, van type and routable single carrier of {@link #twoArmFixture}. */
    private record TwoArmFixture(Network net, CarrierVehicleTypes types, Carrier carrier, Carriers carriers) {}

    /**
     * Star network centred on a depot with an east and a west arm of two links each
     * ({@code armLinkM} long, 13.9 m/s), three one-parcel B2B stops per arm (120 s each), and one
     * dhl carrier built by {@link LmdCarrierBuilder#build} with a single 08:00 wave. A tour serving
     * both arms drives every arm link once in each direction: 8 link traversals + 6 stops.
     */
    private static TwoArmFixture twoArmFixture(double armLinkM) {
        Network net = NetworkUtils.createNetwork();
        Node c = NetworkUtils.createAndAddNode(net, Id.createNodeId("C"), new Coord(0, 0));
        Node depotNode = NetworkUtils.createAndAddNode(net, Id.createNodeId("D"), new Coord(0, -1));
        // SHORT depot link (1m) so it adds ~no travel; the vehicle effectively starts at the centre C.
        NetworkUtils.createAndAddLink(net, Id.createLinkId("D_C"), depotNode, c, 1.0, 13.9, 1800, 1);
        NetworkUtils.createAndAddLink(net, Id.createLinkId("C_D"), c, depotNode, 1.0, 13.9, 1800, 1);

        Node prevE = c, prevW = c;
        for (int i = 1; i <= 2; i++) {
            Node e = NetworkUtils.createAndAddNode(net, Id.createNodeId("E" + i), new Coord(armLinkM * i, 0));
            Node w = NetworkUtils.createAndAddNode(net, Id.createNodeId("W" + i), new Coord(-armLinkM * i, 0));
            link(net, prevE, e, armLinkM); link(net, e, prevE, armLinkM);
            link(net, prevW, w, armLinkM); link(net, w, prevW, armLinkM);
            prevE = e; prevW = w;
        }

        VehicleType van = VehicleUtils.createVehicleType(Id.create("ct_cep_size_l", VehicleType.class));
        van.getCapacity().setOther(230);             // >> 6 parcels -> capacity is NOT the splitter
        van.setNetworkMode("car");
        van.getCostInformation().setCostsPerMeter(0.0004).setCostsPerSecond(0.0).setFixedCost(170.0);
        CarrierVehicleTypes types = new CarrierVehicleTypes();
        types.getVehicleTypes().put(van.getId(), van);

        java.util.List<Delivery> deliveries = new java.util.ArrayList<>();
        for (int i = 1; i <= 3; i++) {
            deliveries.add(Delivery.builder().id("e" + i).coordinate(new Coord(armLinkM * i, 0)).provider("dhl")
                    .parcelType(Delivery.ParcelType.B2B).amount(1)
                    .deliveryMode(Delivery.DeliveryMode.HOME).postalCode("02977").build());
            deliveries.add(Delivery.builder().id("w" + i).coordinate(new Coord(-armLinkM * i, 0)).provider("dhl")
                    .parcelType(Delivery.ParcelType.B2B).amount(1)
                    .deliveryMode(Delivery.DeliveryMode.HOME).postalCode("02977").build());
        }

        Carrier carrier = LmdCarrierBuilder.build("dhl", deliveries, Id.createLinkId("D_C"),
                net, new VehicleType[]{van}, 2, 15, List.of(8), new Random(1));
        Carriers carriers = new Carriers();
        carriers.addCarrier(carrier);
        return new TwoArmFixture(net, types, carrier, carriers);
    }

    @Test
    @DisplayName("clipToArea drops deliveries outside the area and removes emptied providers")
    void clipToServiceAreaDropsOutOfAreaDeliveries() {
        // Service area = rectangle [0,0]..[1000,1000]. dhl has one in-area + one far-out delivery;
        // hermes has ONLY a far-out delivery -> provider must be dropped entirely.
        org.locationtech.jts.geom.GeometryFactory gf = new org.locationtech.jts.geom.GeometryFactory();
        org.locationtech.jts.geom.Geometry area = gf.createPolygon(new org.locationtech.jts.geom.Coordinate[]{
                new org.locationtech.jts.geom.Coordinate(0, 0),
                new org.locationtech.jts.geom.Coordinate(1000, 0),
                new org.locationtech.jts.geom.Coordinate(1000, 1000),
                new org.locationtech.jts.geom.Coordinate(0, 1000),
                new org.locationtech.jts.geom.Coordinate(0, 0)});

        Delivery dhlIn = Delivery.builder().id("in").coordinate(new Coord(500, 500)).provider("dhl")
                .parcelType(Delivery.ParcelType.B2C).amount(3)
                .deliveryMode(Delivery.DeliveryMode.HOME).postalCode("02977").build();
        Delivery dhlOut = Delivery.builder().id("out").coordinate(new Coord(50000, 50000)).provider("dhl")
                .parcelType(Delivery.ParcelType.B2C).amount(2)
                .deliveryMode(Delivery.DeliveryMode.HOME).postalCode("02977").build();
        Delivery hermesOut = Delivery.builder().id("hout").coordinate(new Coord(-9000, -9000)).provider("hermes")
                .parcelType(Delivery.ParcelType.B2C).amount(5)
                .deliveryMode(Delivery.DeliveryMode.HOME).postalCode("02977").build();

        java.util.Map<String, List<Delivery>> byProvider = new java.util.LinkedHashMap<>();
        byProvider.put("dhl", new java.util.ArrayList<>(List.of(dhlIn, dhlOut)));
        byProvider.put("hermes", new java.util.ArrayList<>(List.of(hermesOut)));

        var clipped = LausitzFreightPreprocessor.clipToArea(byProvider, area);

        assertThat(clipped).as("hermes had only out-of-area demand -> provider dropped").containsOnlyKeys("dhl");
        assertThat(clipped.get("dhl")).as("only the in-area dhl delivery survives").containsExactly(dhlIn);
    }

    @Test
    @DisplayName("routeWithDurationCap records jobs jsprit cannot assign as carrier attributes")
    void tracksUnassignedJobs() {
        // Square car network, depot on a_b. dhl gets one routable stop (2 parcels) plus one stop whose
        // 500 parcels exceed every van capacity (230) -> jsprit can never insert it and must leave it
        // unassigned. hermes is fully assignable -> must carry explicit zero attributes.
        Network net = NetworkUtils.createNetwork();
        Node a = NetworkUtils.createAndAddNode(net, Id.createNodeId("a"), new Coord(0, 0));
        Node b = NetworkUtils.createAndAddNode(net, Id.createNodeId("b"), new Coord(1000, 0));
        Node c = NetworkUtils.createAndAddNode(net, Id.createNodeId("c"), new Coord(1000, 1000));
        Node d = NetworkUtils.createAndAddNode(net, Id.createNodeId("d"), new Coord(0, 1000));
        for (var e : new Node[][]{{a, b}, {b, c}, {c, d}, {d, a}, {b, a}, {c, b}, {d, c}, {a, d}}) {
            NetworkUtils.createAndAddLink(net, Id.createLinkId(e[0].getId() + "_" + e[1].getId()),
                    e[0], e[1], 1000, 13.9, 1800, 1);
        }

        VehicleType van = VehicleUtils.createVehicleType(Id.create("ct_cep_size_l", VehicleType.class));
        van.getCapacity().setOther(230);
        van.setNetworkMode("car");
        van.getCostInformation().setCostsPerMeter(0.0004).setCostsPerSecond(0.0).setFixedCost(170.0);
        CarrierVehicleTypes types = new CarrierVehicleTypes();
        types.getVehicleTypes().put(van.getId(), van);

        List<Delivery> dhlDeliveries = List.of(
                Delivery.builder().id("ok").coordinate(new Coord(500, 100)).provider("dhl")
                        .parcelType(Delivery.ParcelType.B2B).amount(2)
                        .deliveryMode(Delivery.DeliveryMode.HOME).postalCode("02977").build(),
                Delivery.builder().id("huge").coordinate(new Coord(900, 900)).provider("dhl")
                        .parcelType(Delivery.ParcelType.B2B).amount(500)
                        .deliveryMode(Delivery.DeliveryMode.HOME).postalCode("02977").build());
        List<Delivery> hermesDeliveries = List.of(
                Delivery.builder().id("fine").coordinate(new Coord(100, 900)).provider("hermes")
                        .parcelType(Delivery.ParcelType.B2B).amount(3)
                        .deliveryMode(Delivery.DeliveryMode.HOME).postalCode("02977").build());

        Carrier dhl = LmdCarrierBuilder.build("dhl", dhlDeliveries, Id.createLinkId("a_b"),
                net, new VehicleType[]{van}, 2, 15, List.of(8), new Random(1));
        Carrier hermes = LmdCarrierBuilder.build("hermes", hermesDeliveries, Id.createLinkId("a_b"),
                net, new VehicleType[]{van}, 2, 15, List.of(8), new Random(1));
        Carriers carriers = new Carriers();
        carriers.addCarrier(dhl);
        carriers.addCarrier(hermes);

        LausitzFreightPreprocessor.routeWithDurationCap(carriers, net, types, /*jsprit*/ 10);

        // dhl: the oversized stop (service id dhl_1) is unassigned; the routable one is still scheduled
        assertThat(dhl.getAttributes().getAttribute("unassignedJobs"))
                .as("dhl must report exactly the oversized stop as unassigned").isEqualTo(1);
        assertThat(dhl.getAttributes().getAttribute("unassignedParcels"))
                .as("parcel-level count of the unassigned stop").isEqualTo(500);
        assertThat((String) dhl.getAttributes().getAttribute("unassignedJobsAsString"))
                .as("unassigned service ids are persisted for the dashboard").contains("dhl_1");
        assertThat(dhl.getSelectedPlan().getScheduledTours())
                .as("the routable dhl stop must still be driven").isNotEmpty();

        // hermes: fully assignable -> explicit zeros (dashboard reads the attribute unconditionally)
        assertThat(hermes.getAttributes().getAttribute("unassignedJobs")).isEqualTo(0);
        assertThat(hermes.getAttributes().getAttribute("unassignedParcels")).isEqualTo(0);
        assertThat((String) hermes.getAttributes().getAttribute("unassignedJobsAsString")).isEqualTo("[]");
    }

    @Test
    @DisplayName("warnUnassignedOnCacheHit: one WARN per carrier with unassigned stops, none for a clean carrier")
    void warnsAboutUnassignedStopsOfAReplayedPlan() {
        Carriers replayed = new Carriers();
        Carrier dirty = org.matsim.freight.carriers.CarriersUtils.createCarrier(Id.create("dhl", Carrier.class));
        dirty.getAttributes().putAttribute("unassignedJobs", 2);
        dirty.getAttributes().putAttribute("unassignedParcels", 510);
        dirty.getAttributes().putAttribute("unassignedJobsAsString", "[dhl_1, dhl_4]");
        Carrier clean = org.matsim.freight.carriers.CarriersUtils.createCarrier(Id.create("hermes", Carrier.class));
        clean.getAttributes().putAttribute("unassignedJobs", 0);
        clean.getAttributes().putAttribute("unassignedParcels", 0);
        clean.getAttributes().putAttribute("unassignedJobsAsString", "[]");
        Carrier legacy = org.matsim.freight.carriers.CarriersUtils.createCarrier(Id.create("gls", Carrier.class));
        replayed.addCarrier(dirty);
        replayed.addCarrier(clean);
        replayed.addCarrier(legacy);          // no attribute at all (file older than the attribute)

        try (hagrid.core.util.LogCapture log =
                     hagrid.core.util.LogCapture.of(LausitzFreightPreprocessor.class)) {
            LausitzFreightPreprocessor.warnUnassignedOnCacheHit(replayed);
            assertThat(log.warnings()).singleElement().satisfies(m ->
                    assertThat(m).contains("dhl").contains("UNASSIGNED").contains("510")
                            .contains("[dhl_1, dhl_4]"));
        }
    }

    @Test
    @DisplayName("run(): a cache hit repeats the UNASSIGNED warning that the jsprit run printed on the miss")
    void cacheHitWarnsAboutUnassignedStops(@TempDir Path tmp) throws Exception {
        StagedFixture fixture = stageLmdFixture(tmp);
        // Same three points, but the second dhl stop carries 500 parcels against the fixture's only
        // van type (capacity 165): jsprit can never insert it, so the routed plan has one unassigned job.
        Path oversizeDemand = tmp.resolve("demand_oversize.shp");
        LmdTestShapefiles.writeDemand(oversizeDemand,
                new double[][]{{200, 100}, {800, 100}, {500, 900}},
                new long[]{4, 500, 0}, new long[]{1, 0, 0}, new long[]{0, 0, 5});
        Path cacheDir = tmp.resolve("jsprit-cache");
        Path out1 = tmp.resolve("RUN_U1_lmd_carriers_routed.xml");
        Path out2 = tmp.resolve("RUN_U2_lmd_carriers_routed.xml");
        JarFingerprint.setOverrideForTests("test-fingerprint");
        JspritPlanCache.resetJvmScenarioForTests();   // other tests in this JVM may have claimed it
        try {
            JspritCacheResult r1 = LausitzFreightPreprocessor.run(oversizeDemand.toString(),
                    fixture.depotCsv().toString(), fixture.netFile().toString(), fixture.typesFile().toString(),
                    out1.toString(), /*jspritIterations*/ 1, null, cacheDir);
            assertThat(r1.status()).isEqualTo(JspritCacheResult.Status.MISS);

            try (hagrid.core.util.LogCapture log =
                         hagrid.core.util.LogCapture.of(LausitzFreightPreprocessor.class)) {
                JspritCacheResult r2 = LausitzFreightPreprocessor.run(oversizeDemand.toString(),
                        fixture.depotCsv().toString(), fixture.netFile().toString(),
                        fixture.typesFile().toString(), out2.toString(), /*jspritIterations*/ 1, null, cacheDir);
                assertThat(r2.status()).isEqualTo(JspritCacheResult.Status.HIT);
                assertThat(log.warnings())
                        .as("on a hit jsprit does not run - the preprocessor must repeat the warning itself")
                        .anyMatch(m -> m.contains("dhl") && m.contains("UNASSIGNED") && m.contains("500"));
            }
            assertThat(Files.mismatch(out1, out2)).as("the warning only reads").isEqualTo(-1L);
        } finally {
            JarFingerprint.setOverrideForTests(null);
            JspritPlanCache.resetJvmScenarioForTests();
        }
    }

    /** Adds a 13.9 m/s directed link of {@code lengthM} metres named {@code <from>_<to>}. */
    private static void link(Network net, Node from, Node to, double lengthM) {
        NetworkUtils.createAndAddLink(net, Id.createLinkId(from.getId() + "_" + to.getId()),
                from, to, lengthM, 13.9, 1800, 1);
    }
}
