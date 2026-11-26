package hagrid.lausitz.simulation;

import hagrid.core.simulation.HAGRIDSimulationConfig;
import hagrid.lausitz.freight.JspritCacheResult;
import hagrid.lausitz.freight.JspritPlanCache;
import hagrid.lausitz.modular.Modular;
import hagrid.core.util.StudyArea;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class RunMetadataWriterTest {

    @TempDir
    Path tmp;

    @Test
    void writesFlatJsonWithAllKeys() throws Exception {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("run_id", "DRT_BASELINE_13052025_married120");
        m.put("run_dir_name", "DRT_BASELINE_13052025_married120_iter150_jsprit100");
        m.put("scenario", "DRT_BASELINE");
        m.put("study_area", "lausitz_hoyerswerda");
        m.put("operation_mode", "conventional");
        m.put("tag", "married120");
        m.put("sim_date", "13052025");
        m.put("matsim_iterations", 150);
        m.put("jsprit_iterations", 100);
        m.put("fleet_size", 120);
        m.put("drt_with_freight", true);
        // I2/M5: sweep coordinates that are NOT part of the runId travel via the metadata
        m.put("chi_threshold", 600.0);
        m.put("no_parcels", false);
        // F3: the MATSim seed is a runner key; error-band assembly binds replicates via it
        m.put("matsim_seed", 1337L);
        m.put("created", "2026-07-06T12:00:00");

        Path file = RunMetadataWriter.writeMap(m, tmp);

        assertTrue(Files.exists(file));
        String json = Files.readString(file);
        assertTrue(json.contains("\"run_id\": \"DRT_BASELINE_13052025_married120\""));
        assertTrue(json.contains("\"matsim_iterations\": 150"));
        assertTrue(json.contains("\"fleet_size\": 120"));
        assertTrue(json.contains("\"drt_with_freight\": true"));
        assertTrue(json.contains("\"chi_threshold\": 600.0"));
        assertTrue(json.contains("\"no_parcels\": false"));
        assertTrue(json.contains("\"matsim_seed\": 1337"));
        // valid enough JSON for Python's json.loads: braces + quoted keys
        assertTrue(json.trim().startsWith("{") && json.trim().endsWith("}"));
    }

    @Test
    void nullFleetSizeSerializesAsJsonNull() throws Exception {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("run_id", "LMD_BASELINE_13052025_x");
        m.put("fleet_size", null);
        Path file = RunMetadataWriter.writeMap(m, tmp);
        assertTrue(Files.readString(file).contains("\"fleet_size\": null"));
    }

    /**
     * Plan 2026-09-04, Task 6. NONE of these keys is part of the runId, so without them a finished
     * run directory cannot say which dispatch configuration produced it. That has already cost
     * time twice in this campaign: recovering an existing run's theta meant grepping console logs,
     * and one whole comparison rested on a .bat whose BASE variable set fleetSize twice. Asserted
     * against a REAL config object (not writeMap) so the getter each key reads is pinned too - a
     * key wired to the wrong getter would serialize perfectly and still describe the wrong run.
     */
    @Test
    void writesTheDispatchAndBudgetCoordinates() throws Exception {
        HAGRIDSimulationConfig cfg = new HAGRIDSimulationConfig(
                "drt_modular", LocalDate.of(2025, 5, 13), /*maxIterations*/ 3,
                /*jspritIterations*/ 1, false, 0.0, 1.0, "meta_coords",
                StudyArea.LAUSITZ_HOYERSWERDA, /*fleetSize*/ 130, /*drtWithFreight*/ true,
                /*kpiDashboard*/ false, /*chiThreshold*/ 600.0, /*noParcels*/ false,
                /*seed*/ 1337L, /*idleThreshold*/ 0.15, /*maxTourDurationSeconds*/ 12600,
                List.of(), /*maxJobsPerDistrict*/ 300, /*maxConcurrentFreight*/ 40,
                Modular.parseWindows("08:00-11:00,16:00-17:00"),
                Modular.BudgetMode.SELFREF, /*budgetSmoothing*/ 5, /*budgetHeadroom*/ 0.15);

        String json = Files.readString(RunMetadataWriter.write(cfg, tmp));

        assertTrue(json.contains("\"idle_threshold\": 0.15"), json);
        assertTrue(json.contains("\"max_tour_duration_s\": 12600"), json);
        assertTrue(json.contains("\"max_concurrent_freight\": 40"), json);
        assertTrue(json.contains("\"freight_windows\": \"08:00:00-11:00:00,16:00:00-17:00:00\""), json);
        assertTrue(json.contains("\"budget_mode\": \"selfref\""), json);
        assertTrue(json.contains("\"budget_smoothing\": 5"), json);
        assertTrue(json.contains("\"budget_headroom\": 0.15"), json);
    }

    /**
     * An EMPTY window list is "always open", which is a real configuration, not missing data --
     * hence a named default, mirroring open_depots' "all". An empty string would read as "the
     * writer had nothing to say", and those two are not the same claim.
     */
    @Test
    void emptyWindowListIsRecordedAsAlwaysOpenNotAsAnEmptyString() {
        assertEquals("always_open", RunMetadataWriter.formatWindows(List.of()));
        assertEquals("08:00:00-11:00:00",
                RunMetadataWriter.formatWindows(Modular.parseWindows("08:00-11:00")));
    }

    @Test
    void escapesQuotesAndBackslashes() throws Exception {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("tag", "we\"ird\\tag");
        Path file = RunMetadataWriter.writeMap(m, tmp);
        assertTrue(Files.readString(file).contains("\"tag\": \"we\\\"ird\\\\tag\""));
    }

    @Test
    void escapesControlCharsInStrings() throws Exception {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("tag", "line1\nline2\rtabbed\tend");
        Path file = RunMetadataWriter.writeMap(m, tmp);
        assertTrue(Files.readString(file).contains("\"tag\": \"line1\\nline2\\rtabbed\\tend\""));
    }

    private static HAGRIDSimulationConfig baselineCfg(String tag) {
        return new HAGRIDSimulationConfig(
                "drt_baseline", LocalDate.of(2025, 5, 13), /*maxIterations*/ 3,
                /*jspritIterations*/ 1, false, 0.0, 1.0, tag,
                StudyArea.LAUSITZ_HOYERSWERDA, /*fleetSize*/ 120, /*drtWithFreight*/ true,
                /*kpiDashboard*/ false, /*chiThreshold*/ 600.0, /*noParcels*/ false,
                /*seed*/ 1337L, /*idleThreshold*/ 0.15, /*maxTourDurationSeconds*/ 12600,
                List.of(), /*maxJobsPerDistrict*/ 300, /*maxConcurrentFreight*/ 40,
                Modular.parseWindows(""), Modular.BudgetMode.OFF, /*budgetSmoothing*/ 5, /*budgetHeadroom*/ 0.15);
    }

    @Test
    void writesTheJspritCacheProvenance() throws Exception {
        JspritCacheResult r = new JspritCacheResult(JspritCacheResult.Status.HIT, JspritCacheResult.Mode.ON,
                null, "abc123", "baseline", "DRT_BASELINE_13052025_src", "2026-10-01T10:00:00", 8100.0);
        String json = Files.readString(RunMetadataWriter.write(baselineCfg("meta_cache"), tmp, r));
        assertTrue(json.contains("\"jsprit_cache\": \"hit\""), json);
        assertTrue(json.contains("\"jsprit_cache_key\": \"abc123\""), json);
        assertTrue(json.contains("\"jsprit_cache_source_run\": \"DRT_BASELINE_13052025_src\""), json);
    }

    private static String jsonString(String key, Path value) {
        return "\"" + key + "\": \"" + value.toString().replace("\\", "\\\\") + "\"";
    }

    /**
     * Spec 2026-11-03 section 3.2 / final review C1: the KPI layer finds the preprocessing run dir
     * (drt_fleet, carriers, parcel-demand provenance) and the input root through these two keys.
     * Pinned against the config's own getters, absolute and normalized.
     */
    @Test
    void writesThePreprocessingRunDirAndInputRoot() throws Exception {
        HAGRIDSimulationConfig cfg = baselineCfg("meta_paths");
        String json = Files.readString(RunMetadataWriter.write(cfg, tmp));
        Path pre = cfg.getPreprocessingRunDir().toAbsolutePath().normalize();
        Path in = cfg.getInputRoot().toAbsolutePath().normalize();
        assertTrue(pre.isAbsolute() && pre.endsWith(Path.of("hagrid-output", cfg.getRunId())), pre.toString());
        assertTrue(in.endsWith("input") && in.resolve("lausitz").equals(Path.of(cfg.getLmdDepotCsv())
                .toAbsolutePath().normalize().getParent().getParent()), in.toString());
        assertTrue(json.contains(jsonString("hagrid_output_dir", pre)), json);
        assertTrue(json.contains(jsonString("input_root", in)), json);
    }

    /**
     * Under HAGRID_OUTPUT_ROOT only the MATSim tree moves: the recorded preprocessing dir and input
     * root stay at the module, i.e. NOT next to the (moved) MATSim run dir - exactly the case the
     * old sibling lookup gets wrong.
     */
    @Test
    void locationsStayAtTheModuleUnderAnOutputRootOverride() throws Exception {
        Path override = tmp.resolve("override-root");
        String old = System.getProperty(hagrid.core.HagridPaths.OUTPUT_ROOT_PROPERTY);
        System.setProperty(hagrid.core.HagridPaths.OUTPUT_ROOT_PROPERTY, override.toString());
        try {
            HAGRIDSimulationConfig cfg = baselineCfg("meta_paths_ovr");
            assertTrue(cfg.getOutputDirectory().startsWith(override.toAbsolutePath().normalize()));
            String json = Files.readString(RunMetadataWriter.write(cfg, tmp));
            Path pre = cfg.getPreprocessingRunDir().toAbsolutePath().normalize();
            assertFalse(pre.startsWith(override.toAbsolutePath().normalize()), pre.toString());
            assertNotEquals(cfg.getOutputDirectory().getParent().getParent().resolve("hagrid-output")
                    .resolve(cfg.getRunId()), pre);
            assertTrue(json.contains(jsonString("hagrid_output_dir", pre)), json);
            assertTrue(json.contains(jsonString("input_root", cfg.getInputRoot().toAbsolutePath().normalize())), json);
        } finally {
            if (old == null) System.clearProperty(hagrid.core.HagridPaths.OUTPUT_ROOT_PROPERTY);
            else System.setProperty(hagrid.core.HagridPaths.OUTPUT_ROOT_PROPERTY, old);
        }
    }

    /**
     * Review 2026-10-01 #2: the same DRT_BASELINE run id first with, then without freight leaves the
     * first run's sidecar in carriers/. The second run never ran the preprocessing, so it must say
     * not_applicable - the writer takes the status from memory, never from that file.
     */
    @Test
    void aRunWithoutPreprocessingIsNotApplicableEvenNextToAStaleSidecar() throws Exception {
        HAGRIDSimulationConfig cfg = baselineCfg("meta_stale");
        Path sidecar = JspritPlanCache.sidecarPathFor(Path.of(cfg.getLmdCarriersRouted()));
        // The config always resolves into the module's real hagrid-output/ (the root only moves with a
        // global system property), so this test removes exactly what it creates: the sidecar, then
        // carriers/ and the run directory if they did not exist before (final review M7).
        Path carriersDir = sidecar.toAbsolutePath().getParent();
        Path runDir = carriersDir.getParent();
        boolean createdRunDir = Files.notExists(runDir);
        boolean createdCarriersDir = Files.notExists(carriersDir);
        Files.createDirectories(carriersDir);
        Files.writeString(sidecar, "{\"status\": \"hit\", \"key\": \"stale-key\"}");
        try {
            String json = Files.readString(RunMetadataWriter.write(cfg, tmp, null));
            assertTrue(json.contains("\"jsprit_cache\": \"not_applicable\""), json);
            assertTrue(json.contains("\"jsprit_cache_key\": null"), json);
            assertTrue(json.contains("\"jsprit_cache_source_run\": null"), json);
            assertFalse(json.contains("stale-key"), json);
            // the two-argument form is the same as passing null
            assertTrue(Files.readString(RunMetadataWriter.write(cfg, tmp)).contains("\"jsprit_cache\": \"not_applicable\""));
        } finally {
            Files.deleteIfExists(sidecar);
            // non-recursive on purpose: anything else in there was not written by this test
            if (createdCarriersDir) {
                Files.deleteIfExists(carriersDir);
            }
            if (createdRunDir) {
                Files.deleteIfExists(runDir);
            }
        }
    }

    private static String field(String json, String key) {
        java.util.regex.Matcher mt = java.util.regex.Pattern
                .compile("\"" + key + "\": (\"[^\"]*\"|[^,\n]+)").matcher(json);
        assertTrue(mt.find(), "missing key " + key + " in " + json);
        return mt.group(1);
    }

    @Test
    void writesHomingAndCodeState() throws Exception {
        java.time.LocalDateTime started = java.time.LocalDateTime.of(2026, 11, 18, 8, 0, 0);
        String json = Files.readString(RunMetadataWriter.write(
                baselineCfg("meta_homing"), tmp, null, started, 86400.0));

        assertEquals("81000.0", field(json, "homing_start_s"));
        assertEquals("86400.0", field(json, "service_end_s"));
        assertEquals("1800", field(json, "rebalancing_interval_s"));
        assertEquals("86400.0", field(json, "sim_end_s"));
        assertTrue(Double.parseDouble(field(json, "sim_end_s")) > 0);
        assertTrue(field(json, "code_commit").matches("\"([0-9a-f]{40}|unknown)\""), json);
        // not run from a JAR in tests
        assertEquals("\"none\"", field(json, "jar_sha256"));
        assertEquals("\"2026-11-18T08:00:00\"", field(json, "started_at"));
        String finished = field(json, "finished_at");
        assertEquals(finished, field(json, "created"), "created stays an alias of finished_at");
        assertNotEquals("null", finished);
    }

    @Test
    void homingValuesAreTheSimulationConstants() {
        // the writer and SimulationRunnerUtils both read these: no second copy of 81000/86400/1800
        assertEquals(81000.0, hagrid.lausitz.drt.DrtConfigComposer.HOMING_START_S);
        assertEquals(86400.0, hagrid.lausitz.drt.DrtConfigComposer.SERVICE_END_S);
        assertEquals(1800, hagrid.lausitz.drt.DrtConfigComposer.REBALANCE_INTERVAL_S);
        assertEquals(1800, hagrid.lausitz.drt.DrtConfigComposer.DEMAND_ESTIMATION_PERIOD_S);
    }

    @Test
    void withoutRecorderOrStartSimEndAndStartAreNull() throws Exception {
        String json = Files.readString(RunMetadataWriter.write(baselineCfg("meta_nulls"), tmp));
        assertEquals("null", field(json, "sim_end_s"));
        assertEquals("null", field(json, "started_at"));
    }

    @Test
    void gitHeadIsUnknownWhenGitFails() throws Exception {
        // an empty temp dir is no repository: git exits non-zero
        Path notARepo = Files.createDirectory(tmp.resolve("no-repo"));
        assertEquals("unknown", RunMetadataWriter.gitHead(notARepo));
        // a directory that does not exist: the process cannot even start
        assertEquals("unknown", RunMetadataWriter.gitHead(tmp.resolve("does-not-exist")));
    }

    @Test
    void gitHeadReadsTheRepositoryHead() throws Exception {
        // the test JVM runs inside the HAGRID work tree, so HEAD resolves to a full SHA
        String sha = RunMetadataWriter.gitHead(new hagrid.core.HagridPaths().getPipelineRoot());
        assertTrue(sha.matches("[0-9a-f]{40}") || sha.equals("unknown"), sha);
    }

    @Test
    void simEndRecorderKeepsTheLastMobsimEnd() {
        SimEndRecorder r = new SimEndRecorder();
        assertNull(r.simEndS());
        r.record(86400.0);
        r.record(90123.0); // a later iteration overwrites
        assertEquals(90123.0, r.simEndS());
    }

    /**
     * Production wiring as far as it is testable without the Lausitz scenario: SimEndRecorder.install
     * on a real Controler (the call SimulationRunnerUtils makes) must see the QSim end of a real,
     * tiny run. This pins the listener binding and the Netsim clock read; that the runner passes the
     * recorder on to the writer is plain code in writeRunMetadataSafely and needs the full scenario.
     */
    @Test
    void installedRecorderSeesTheMobsimEndOfARealTinyRun() {
        org.matsim.core.config.Config config = org.matsim.core.config.ConfigUtils.createConfig();
        config.controller().setOutputDirectory(tmp.resolve("matsim-out").toString());
        config.controller().setLastIteration(1);
        config.controller().setWriteEventsInterval(0);
        config.controller().setCreateGraphsInterval(0);
        config.controller().setDumpDataAtEnd(false);
        config.controller().setOverwriteFileSetting(
                org.matsim.core.controler.OutputDirectoryHierarchy.OverwriteFileSetting.deleteDirectoryIfExists);
        config.replanning().addStrategySettings(strategy());
        org.matsim.core.config.groups.ScoringConfigGroup.ActivityParams act =
                new org.matsim.core.config.groups.ScoringConfigGroup.ActivityParams("h");
        act.setTypicalDuration(3600);
        config.scoring().addActivityParams(act);
        org.matsim.api.core.v01.Scenario sc = org.matsim.core.scenario.ScenarioUtils.createScenario(config);
        org.matsim.api.core.v01.network.Network net = sc.getNetwork();
        org.matsim.api.core.v01.network.Node a = net.getFactory().createNode(
                org.matsim.api.core.v01.Id.createNodeId("a"), new org.matsim.api.core.v01.Coord(0, 0));
        org.matsim.api.core.v01.network.Node b = net.getFactory().createNode(
                org.matsim.api.core.v01.Id.createNodeId("b"), new org.matsim.api.core.v01.Coord(1000, 0));
        net.addNode(a);
        net.addNode(b);
        org.matsim.api.core.v01.network.Link l = net.getFactory().createLink(
                org.matsim.api.core.v01.Id.createLinkId("ab"), a, b);
        l.setFreespeed(10);
        l.setCapacity(1000);
        l.setLength(1000);
        net.addLink(l);
        org.matsim.api.core.v01.network.Link back = net.getFactory().createLink(
                org.matsim.api.core.v01.Id.createLinkId("ba"), b, a);
        back.setFreespeed(10);
        back.setCapacity(1000);
        back.setLength(1000);
        net.addLink(back);
        org.matsim.api.core.v01.population.Population pop = sc.getPopulation();
        org.matsim.api.core.v01.population.Person p = pop.getFactory().createPerson(
                org.matsim.api.core.v01.Id.createPersonId("p"));
        org.matsim.api.core.v01.population.Plan plan = pop.getFactory().createPlan();
        org.matsim.api.core.v01.population.Activity h = pop.getFactory().createActivityFromLinkId("h", l.getId());
        h.setEndTime(100);
        plan.addActivity(h);
        p.addPlan(plan);
        pop.addPerson(p);

        org.matsim.core.controler.Controler controler = new org.matsim.core.controler.Controler(sc);
        SimEndRecorder rec = SimEndRecorder.install(controler);
        assertNull(rec.simEndS());
        controler.run();
        assertNotNull(rec.simEndS(), "listener never fired: binding not effective");
        assertTrue(rec.simEndS() > 0, "sim end must be a positive simulation time");
    }

    private static org.matsim.core.config.groups.ReplanningConfigGroup.StrategySettings strategy() {
        org.matsim.core.config.groups.ReplanningConfigGroup.StrategySettings ss =
                new org.matsim.core.config.groups.ReplanningConfigGroup.StrategySettings();
        ss.setStrategyName("KeepLastSelected");
        ss.setWeight(1.0);
        return ss;
    }

    // ---- DRT operating window (Lausitz v2 B6) --------------------------------------------

    @Test
    void windowOffRecordsTheKeysAndTodaysHoming() throws Exception {
        HAGRIDSimulationConfig cfg = hagrid.core.simulation.SimulationRunnerUtils.parseScenario(
                "concept=drt_baseline,date=2025-05-13,maxIter=3,tag=meta_win_off");
        String json = Files.readString(RunMetadataWriter.write(cfg, tmp));
        assertEquals("0.0", field(json, "drt_request_open_s"));
        assertEquals("86400.0", field(json, "drt_last_pickup_s"));
        assertEquals("81000.0", field(json, "homing_start_s"));
        assertEquals("86400.0", field(json, "service_end_s"));
        assertEquals("null", field(json, "drt_max_journey_bound_s"));
        assertEquals("null", field(json, "drt_return_reserve_s"));
    }

    @Test
    void windowOnRecordsTheResolvedWindowAndItsBounds() throws Exception {
        HAGRIDSimulationConfig cfg = hagrid.core.simulation.SimulationRunnerUtils.parseScenario(
                "concept=drt_baseline,date=2025-05-13,maxIter=3,tag=meta_win_on,drtRequestOpen=18000,drtLastPickup=82800");
        // as the runner does after ServiceWindow.forRun
        cfg.setServiceWindowBounds(new hagrid.lausitz.drt.ServiceWindow.Bounds(3000.0, 2500.0));
        String json = Files.readString(RunMetadataWriter.write(cfg, tmp));
        assertEquals("18000.0", field(json, "drt_request_open_s"));
        assertEquals("82800.0", field(json, "drt_last_pickup_s"));
        assertEquals("82800.0", field(json, "homing_start_s"));
        assertEquals("88300.0", field(json, "service_end_s"));
        assertEquals("3000.0", field(json, "drt_max_journey_bound_s"));
        assertEquals("2500.0", field(json, "drt_return_reserve_s"));
    }

    @Test
    void windowOnWithoutResolvedBoundsWritesNullsNotTodaysValues() throws Exception {
        HAGRIDSimulationConfig cfg = hagrid.core.simulation.SimulationRunnerUtils.parseScenario(
                "concept=drt_baseline,date=2025-05-13,maxIter=3,tag=meta_win_unres,drtLastPickup=82800");
        String json = Files.readString(RunMetadataWriter.write(cfg, tmp));
        assertEquals("null", field(json, "homing_start_s"));
        assertEquals("null", field(json, "service_end_s"));
    }
}
