package hagrid.lausitz.simulation;

import hagrid.lausitz.drt.DrtInputsFingerprint;
import hagrid.lausitz.modular.Modular;
import hagrid.core.simulation.HAGRIDSimulationConfig;
import hagrid.core.util.StudyArea;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Unit tests for {@link HAGRIDSimulationConfig#validateInputFiles()}.
 */
@DisplayName("HAGRIDSimulationConfig — validateInputFiles")
class HAGRIDSimulationConfigTest {

    /**
     * For a passenger-only DRT run ({@code drtWithFreight=false}) the freight-input checks
     * (config, vehicle types, car network, bike network, change events, freight zone, delivery
     * carriers, supply carriers) AND the married-only LMD preprocessing inputs (demand shapefile,
     * LMD vehicle types, raw Lausitz network) must be SKIPPED. Only the 3 clipped-DRT files + the
     * service-area shp + Lausitz base config + depot CSV are required. This test creates stub
     * files at only those 9 paths and asserts that validateInputFiles() does NOT throw, even
     * though the freight files are absent.
     */
    @Test
    @DisplayName("validateSkipsFreightForDrt — freight files absent, DRT stubs present, freight=false → no exception")
    void validateSkipsFreightForDrt(@TempDir Path tempDir) throws Exception {

        // Build a passenger-only DRT HAGRIDSimulationConfig rooted at the temp dir so all paths
        // are writable. We override the pipeline root via the system property used by
        // HagridPaths.detectPipelineRoot().
        System.setProperty("hagrid.pipeline.root", tempDir.toAbsolutePath().toString());
        try {
            HAGRIDSimulationConfig cfg = drtConfig(20);
            stubDrtInputs(tempDir, cfg);
            // Prepared inputs carry a fingerprint of the config they were built from; the
            // preprocessor writes it, so the happy path has to supply it too.
            DrtInputsFingerprint.write(cfg, Path.of(cfg.getDrtInputsFingerprint()));

            // No freight files exist — must not throw.
            assertThatCode(cfg::validateInputFiles)
                    .as("DRT validation must skip freight checks; only the 9 DRT stub files are present")
                    .doesNotThrowAnyException();

        } finally {
            System.clearProperty("hagrid.pipeline.root");
        }
    }

    /**
     * Task 11 review Finding 2: DRT_MODULAR must require the LMD preprocessing trio (demand
     * shapefile, vehicle types, raw network) even when {@code drtWithFreight=false} — unlike
     * DRT_BASELINE (see {@link #validateSkipsFreightForDrt}), which skips them in that case. This
     * closes the coverage gap the Task 11 report itself flagged: {@code ModularEndToEndTest}
     * bypasses {@code validateInputFiles()} entirely, so nothing else in the suite exercises the
     * widened condition. Stubs the same 9 DRT files as {@link #validateSkipsFreightForDrt} plus
     * the fingerprint, but deliberately leaves the LMD demand shapefile absent — if the widened
     * condition ever regressed back to {@code isDrtWithFreight()} alone, this would wrongly NOT
     * throw.
     */
    @Test
    @DisplayName("modularRequiresLmdTrioRegardlessOfFreightFlag — DRT_MODULAR + freight=false still requires the LMD trio")
    void modularRequiresLmdTrioRegardlessOfFreightFlag(@TempDir Path tempDir) throws Exception {
        System.setProperty("hagrid.pipeline.root", tempDir.toAbsolutePath().toString());
        try {
            HAGRIDSimulationConfig cfg = modularConfig(20);
            stubDrtInputs(tempDir, cfg);
            DrtInputsFingerprint.write(cfg, Path.of(cfg.getDrtInputsFingerprint()));
            // Deliberately NOT stubbed: getLmdDemandShapefile() / getLmdVehicleTypes() /
            // getLausitzNetworkRaw() — the LMD trio this test proves is still required.

            assertThatThrownBy(cfg::validateInputFiles)
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("LMD demand shapefile");
        } finally {
            System.clearProperty("hagrid.pipeline.root");
        }
    }

    /**
     * Task 6 review (depot-CSV pre-check): the modular-specific branch
     * ({@code isDrtWithFreight() || modular}) checks the LMD demand shapefile / vehicle types /
     * raw network trio and now ALSO checks the depot CSV there directly, mirroring the same
     * {@code requireFile}-style call used for the demand shapefile. Note this does not change
     * observable behaviour today: the depot CSV was (and still is) already required
     * unconditionally for every {@code isDrtScenario()} concept a few lines above the modular
     * branch, so DRT_MODULAR already could not pass without it. This test pins the modular
     * branch's OWN, now-independent requirement — defense-in-depth against a future edit to that
     * generic check silently dropping depot-CSV coverage for DRT_MODULAR specifically — by
     * stubbing every other required file (the 8 non-depot DRT stubs plus the LMD trio) and
     * deliberately leaving ONLY the depot CSV absent.
     */
    @Test
    @DisplayName("modularRequiresDepotCsv — DRT_MODULAR missing only the depot CSV still aborts naming it")
    void modularRequiresDepotCsv(@TempDir Path tempDir) throws Exception {
        System.setProperty("hagrid.pipeline.root", tempDir.toAbsolutePath().toString());
        try {
            HAGRIDSimulationConfig cfg = modularConfig(20);
            createStub(tempDir, cfg.getDrtNetworkClipped());
            createStub(tempDir, cfg.getPassengerPlansClipped());
            createStub(tempDir, cfg.getDrtFleetFile());
            createStub(tempDir, cfg.getDrtServiceAreaShapefile());
            createStub(tempDir, cfg.getLausitzBaseConfig());
            createStub(tempDir, cfg.getLausitzTransitScheduleRaw());
            createStub(tempDir, cfg.getLausitzTransitVehiclesRaw());
            createStub(tempDir, cfg.getLausitzVehicleTypes());
            createStub(tempDir, cfg.getLmdDemandShapefile());
            createStub(tempDir, cfg.getLmdVehicleTypes());
            createStub(tempDir, cfg.getLausitzNetworkRaw());
            // Deliberately NOT stubbed: cfg.getLmdDepotCsv() — the one file this test proves is
            // still required.
            DrtInputsFingerprint.write(cfg, Path.of(cfg.getDrtInputsFingerprint()));

            assertThatThrownBy(cfg::validateInputFiles)
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("LMD depot CSV");
        } finally {
            System.clearProperty("hagrid.pipeline.root");
        }
    }

    /**
     * Inputs present but never fingerprinted (prepared before this guard existed). Existence
     * alone must NOT be accepted — otherwise the run silently uses artifacts whose provenance
     * is unknown.
     */
    @Test
    @DisplayName("missing fingerprint → abort with a re-prepare instruction")
    void rejectsPreparedInputsWithoutFingerprint(@TempDir Path tempDir) throws Exception {
        System.setProperty("hagrid.pipeline.root", tempDir.toAbsolutePath().toString());
        try {
            HAGRIDSimulationConfig cfg = drtConfig(20);
            stubDrtInputs(tempDir, cfg);

            assertThatThrownBy(cfg::validateInputFiles)
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("fingerprint missing")
                    .hasMessageContaining("PrepareLausitzDrtInputs");
        } finally {
            System.clearProperty("hagrid.pipeline.root");
        }
    }

    /**
     * The regression this guard exists for: fleetSize is NOT part of the run id, so inputs
     * prepared for a 20-vehicle fleet sit at exactly the paths a 50-vehicle run reads. Before
     * the fingerprint, that run started happily on the 20-vehicle fleet file while logging
     * "fleet 50" — and the depot parking capacity was still derived from 50.
     */
    @Test
    @DisplayName("fleetSize drift between prepare and run → abort naming the mismatch")
    void detectsFleetSizeDrift(@TempDir Path tempDir) throws Exception {
        System.setProperty("hagrid.pipeline.root", tempDir.toAbsolutePath().toString());
        try {
            HAGRIDSimulationConfig prepared = drtConfig(20);
            stubDrtInputs(tempDir, prepared);
            DrtInputsFingerprint.write(prepared, Path.of(prepared.getDrtInputsFingerprint()));

            HAGRIDSimulationConfig run = drtConfig(50);   // same concept/date/tag -> same paths

            assertThatThrownBy(run::validateInputFiles)
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("fleetSize")
                    .hasMessageContaining("prepared=20")
                    .hasMessageContaining("run wants=50");
        } finally {
            System.clearProperty("hagrid.pipeline.root");
        }
    }

    /**
     * A re-staged raw input (same path, new content) must invalidate the derived artifacts —
     * otherwise the run keeps simulating yesterday's network/population.
     */
    @Test
    @DisplayName("re-staged raw input → abort naming the stale source")
    void detectsRawInputChange(@TempDir Path tempDir) throws Exception {
        System.setProperty("hagrid.pipeline.root", tempDir.toAbsolutePath().toString());
        try {
            HAGRIDSimulationConfig cfg = drtConfig(20);
            stubDrtInputs(tempDir, cfg);
            DrtInputsFingerprint.write(cfg, Path.of(cfg.getDrtInputsFingerprint()));

            // Re-stage the depot CSV with different content (size changes -> fingerprint changes).
            Files.writeString(Path.of(cfg.getLmdDepotCsv()), "provider;x;y\ndhl;1;2\n");

            assertThatThrownBy(cfg::validateInputFiles)
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("source.depotCsv");
        } finally {
            System.clearProperty("hagrid.pipeline.root");
        }
    }

    /**
     * District-based depot assignment (spec 2026-08-17): every shorter constructor must default
     * {@code openDepots} to "every depot open" (empty list) and {@code maxJobsPerDistrict} to
     * 300, so existing callers that never mention either key keep the pre-task-7 behaviour.
     *
     * <p>The brief's snippet references {@code HAGRIDSimulationConfig.defaults()} /
     * {@code withDistrictSettings(...)}, neither of which exists in this codebase — adapted to
     * the constructor-based style every other test in this file already uses (e.g.
     * {@link #drtConfig(int)}).</p>
     */
    @Test
    @DisplayName("openDepotsDefaultsToAllAndMaxJobsToThreeHundred - shorter constructors default district keys")
    void openDepotsDefaultsToAllAndMaxJobsToThreeHundred() {
        HAGRIDSimulationConfig cfg = drtConfig(50);
        assertThat(cfg.getOpenDepots()).isEmpty();
        assertThat(cfg.getMaxJobsPerDistrict()).isEqualTo(300);
    }

    /**
     * The fullest constructor must reject a non-positive {@code maxJobsPerDistrict} next to the
     * existing {@code maxTourDurationSeconds &lt;= 0} check.
     */
    @Test
    @DisplayName("maxJobsPerDistrictMustBePositive - fullest constructor rejects maxJobsPerDistrict <= 0")
    void maxJobsPerDistrictMustBePositive() {
        assertThatThrownBy(() -> new HAGRIDSimulationConfig(
                "DRT_MODULAR", LocalDate.of(2025, 5, 13), 1, 1,
                false, 0.0, 0.0, "", StudyArea.LAUSITZ_HOYERSWERDA, 4,
                false, true, 600.0, false, 1337L,
                Modular.DEFAULT_IDLE_THRESHOLD, Modular.DEFAULT_MAX_TOUR_DURATION_S,
                List.of("hoy_sued"), 0))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("maxJobsPerDistrict");
    }

    /**
     * Audit 2026-11-17 §7.3 (MOD-06 rest): NaN passes every {@code < 0 || > 1} range test, and a
     * NaN theta never opens the gate - a green run without a single freight dispatch. The parser
     * already rejects it; the constructor is the second door and must be shut too.
     */
    @Test
    @DisplayName("constructorRejectsNaNIdleThreshold - NaN is not in [0, 1]")
    void constructorRejectsNaNIdleThreshold() {
        assertThatThrownBy(() -> new HAGRIDSimulationConfig(
                "DRT_MODULAR", LocalDate.of(2025, 5, 13), 1, 1,
                false, 0.0, 0.0, "", StudyArea.LAUSITZ_HOYERSWERDA, 4,
                false, true, 600.0, false, 1337L,
                Double.NaN, Modular.DEFAULT_MAX_TOUR_DURATION_S,
                List.of("hoy_sued"), 300))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("idleThreshold");
    }

    /**
     * DOC-02 (audit 2026-11-17 §7.2): every DRT scenario composes the PT/DRT fares
     * ({@code LausitzDrtConfigurator.composePtFareConfig}), which points at the VVO Tarifzone 20
     * shapefile next to the Lausitz base config. A missing shapefile used to pass the start-up
     * check and fail only once the fare module loaded it. The expected location is spelled out
     * here instead of asked from production code, so a wrong path in the check fails this test.
     */
    @Test
    @DisplayName("missingTariffZoneShapefileIsReported - DRT start-up check names the VVO zone shapefile")
    void missingTariffZoneShapefileIsReported(@TempDir Path tempDir) throws Exception {
        System.setProperty("hagrid.pipeline.root", tempDir.toAbsolutePath().toString());
        try {
            HAGRIDSimulationConfig cfg = drtConfig(20);
            stubDrtInputs(tempDir, cfg);
            DrtInputsFingerprint.write(cfg, Path.of(cfg.getDrtInputsFingerprint()));
            Files.delete(tariffZoneShapefile(cfg));

            assertThatThrownBy(cfg::validateInputFiles)
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("tariff zone shapefile")
                    .hasMessageContaining("v2.0_vvo_tarifzone20_hoyerswerda_utm32n.shp");
        } finally {
            System.clearProperty("hagrid.pipeline.root");
        }
    }

    /** Where the fare composition expects the VVO zone shapefile: next to the base config. */
    private static Path tariffZoneShapefile(HAGRIDSimulationConfig cfg) {
        return Path.of(cfg.getLausitzBaseConfig()).toAbsolutePath().getParent()
                .resolve("vvo_tarifzone20").resolve("v2.0_vvo_tarifzone20_hoyerswerda_utm32n.shp");
    }

    /**
     * Review 2026-10-02 #2: MATSim deletes an existing output directory at startup, and the runId
     * is only CONCEPT_date[_tag], so a spec differing from a FINISHED run only in seed, fleetSize
     * or theta used to destroy it with nothing more than a log warning. A finished run is the
     * directory holding run_metadata.json, which is written after controler.run() returns.
     */
    @Test
    @DisplayName("completed run in the output directory → abort, naming overwrite=true")
    void refusesToReplaceACompletedRun(@TempDir Path tempDir) throws Exception {
        System.setProperty("hagrid.pipeline.root", tempDir.toAbsolutePath().toString());
        try {
            HAGRIDSimulationConfig cfg = preparedDrtConfig(tempDir);
            Files.createDirectories(cfg.getOutputDirectory());
            Files.writeString(cfg.getOutputDirectory().resolve(RunMetadataWriter.FILE_NAME), "{}");

            assertThatThrownBy(cfg::validateInputFiles)
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("Run output exists (run_metadata.json)")
                    .hasMessageContaining("overwrite=true");
        } finally {
            System.clearProperty("hagrid.pipeline.root");
        }
    }

    @Test
    @DisplayName("overwrite=true replaces a completed run deliberately")
    void overwriteFlagAllowsReplacingACompletedRun(@TempDir Path tempDir) throws Exception {
        System.setProperty("hagrid.pipeline.root", tempDir.toAbsolutePath().toString());
        try {
            HAGRIDSimulationConfig cfg = preparedDrtConfig(tempDir);
            Files.createDirectories(cfg.getOutputDirectory());
            Files.writeString(cfg.getOutputDirectory().resolve(RunMetadataWriter.FILE_NAME), "{}");
            cfg.setOverwriteCompletedRun(true);

            assertThatCode(cfg::validateInputFiles).doesNotThrowAnyException();
        } finally {
            System.clearProperty("hagrid.pipeline.root");
        }
    }

    /** A crashed run never wrote run_metadata.json: restarting it must need no flag. */
    @Test
    @DisplayName("crashed run (output dir without run_metadata.json) restarts without a flag")
    void crashedRunRestartsWithoutAFlag(@TempDir Path tempDir) throws Exception {
        System.setProperty("hagrid.pipeline.root", tempDir.toAbsolutePath().toString());
        try {
            HAGRIDSimulationConfig cfg = preparedDrtConfig(tempDir);
            Files.createDirectories(cfg.getOutputDirectory().resolve("ITERS"));

            assertThatCode(cfg::validateInputFiles).doesNotThrowAnyException();
        } finally {
            System.clearProperty("hagrid.pipeline.root");
        }
    }

    /**
     * Review 2026-10-02 #3: the 1c preprocessor builds the parcel agents from the districts of the
     * OPEN depots, so openDepots is baked into the prepared plans. It was not in the fingerprint:
     * same tag, other depots, no re-prepare, and the run used the old parcel agents while its
     * metadata named the new depots.
     */
    @Test
    @DisplayName("1c: openDepots drift between prepare and run → abort naming it")
    void detectsOpenDepotsDriftForSharedUse(@TempDir Path tempDir) throws Exception {
        System.setProperty("hagrid.pipeline.root", tempDir.toAbsolutePath().toString());
        try {
            HAGRIDSimulationConfig prepared = sharedUseConfig(List.of("hoy_sued"));
            stubSharedUseInputs(tempDir, prepared);
            DrtInputsFingerprint.write(prepared, Path.of(prepared.getDrtInputsFingerprint()));

            HAGRIDSimulationConfig run = sharedUseConfig(List.of("hoy_sued", "lauta"));

            assertThatThrownBy(run::validateInputFiles)
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("openDepots")
                    .hasMessageContaining("prepared=hoy_sued");
        } finally {
            System.clearProperty("hagrid.pipeline.root");
        }
    }

    /** The district builder filters in depot-CSV order, so the order given must not matter. */
    @Test
    @DisplayName("1c: openDepots in another order is not drift")
    void openDepotsOrderIsNotDrift(@TempDir Path tempDir) throws Exception {
        System.setProperty("hagrid.pipeline.root", tempDir.toAbsolutePath().toString());
        try {
            HAGRIDSimulationConfig prepared = sharedUseConfig(List.of("lauta", "hoy_sued"));
            stubSharedUseInputs(tempDir, prepared);
            DrtInputsFingerprint.write(prepared, Path.of(prepared.getDrtInputsFingerprint()));

            assertThatCode(sharedUseConfig(List.of("hoy_sued", "lauta"))::validateInputFiles)
                    .doesNotThrowAnyException();
        } finally {
            System.clearProperty("hagrid.pipeline.root");
        }
    }

    /**
     * Review 2026-10-02 #4: the parcel counts live in the demand shapefile's .dbf, but only the
     * .shp's size and mtime were fingerprinted. Same-size content change, so a size check alone
     * would miss it too.
     */
    @Test
    @DisplayName("1c: changed parcel counts in the demand .dbf → abort naming the demand source")
    void detectsDemandDbfChange(@TempDir Path tempDir) throws Exception {
        System.setProperty("hagrid.pipeline.root", tempDir.toAbsolutePath().toString());
        try {
            HAGRIDSimulationConfig cfg = sharedUseConfig(List.of());
            stubSharedUseInputs(tempDir, cfg);
            DrtInputsFingerprint.write(cfg, Path.of(cfg.getDrtInputsFingerprint()));

            Files.writeString(dbfOf(cfg.getLmdDemandShapefile()), "dhl_tag=9");   // was dhl_tag=4

            assertThatThrownBy(cfg::validateInputFiles)
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("source.lmdDemandShp");
        } finally {
            System.clearProperty("hagrid.pipeline.root");
        }
    }

    /**
     * A fingerprint written before v2 has no artifactVersion: it must abort with the re-prepare
     * instruction instead of being accepted (a missing key is drift in both directions).
     */
    @Test
    @DisplayName("fingerprint without artifactVersion -> abort naming it and the re-prepare instruction")
    void rejectsFingerprintWithoutArtifactVersion(@TempDir Path tempDir) throws Exception {
        System.setProperty("hagrid.pipeline.root", tempDir.toAbsolutePath().toString());
        try {
            HAGRIDSimulationConfig cfg = drtConfig(20);
            stubDrtInputs(tempDir, cfg);
            Path fp = Path.of(cfg.getDrtInputsFingerprint());
            DrtInputsFingerprint.write(cfg, fp);
            java.util.Properties pre = new java.util.Properties();
            try (java.io.Reader r = Files.newBufferedReader(fp)) { pre.load(r); }
            pre.remove("artifactVersion");
            try (java.io.Writer w = Files.newBufferedWriter(fp)) { pre.store(w, "pre-v2"); }

            List<String> mismatches = DrtInputsFingerprint.mismatches(cfg, fp);
            assertThat(mismatches).anyMatch(m -> m.contains("artifactVersion"));
            assertThat(mismatches).anyMatch(m -> m.contains("Re-run PrepareLausitzDrtInputs"));
            assertThatThrownBy(cfg::validateInputFiles)
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("artifactVersion")
                    .hasMessageContaining("Re-run PrepareLausitzDrtInputs");
        } finally {
            System.clearProperty("hagrid.pipeline.root");
        }
    }

    @Test
    @DisplayName("baseline with freight: changed demand .dbf -> source.lmdDemandShp drift")
    void detectsDemandChangeForBaseline(@TempDir Path tempDir) throws Exception {
        System.setProperty("hagrid.pipeline.root", tempDir.toAbsolutePath().toString());
        try {
            HAGRIDSimulationConfig cfg = baselineConfig(true, false);
            stubSharedUseInputs(tempDir, cfg);
            Path fp = Path.of(cfg.getDrtInputsFingerprint());
            DrtInputsFingerprint.write(cfg, fp);

            Files.writeString(dbfOf(cfg.getLmdDemandShapefile()), "dhl_tag=9");

            assertThat(DrtInputsFingerprint.mismatches(cfg, fp))
                    .anyMatch(m -> m.contains("source.lmdDemandShp"));
        } finally {
            System.clearProperty("hagrid.pipeline.root");
        }
    }

    @Test
    @DisplayName("1d: changed demand .dbf -> drift, also with noParcels=true")
    void detectsDemandChangeForModular(@TempDir Path tempDir) throws Exception {
        System.setProperty("hagrid.pipeline.root", tempDir.toAbsolutePath().toString());
        try {
            HAGRIDSimulationConfig cfg = modularConfigNoParcels();
            stubSharedUseInputs(tempDir, cfg);
            Path fp = Path.of(cfg.getDrtInputsFingerprint());
            DrtInputsFingerprint.write(cfg, fp);

            Files.writeString(dbfOf(cfg.getLmdDemandShapefile()), "dhl_tag=9");

            assertThat(DrtInputsFingerprint.mismatches(cfg, fp))
                    .anyMatch(m -> m.contains("source.lmdDemandShp"));
        } finally {
            System.clearProperty("hagrid.pipeline.root");
        }
    }

    @Test
    @DisplayName("baseline without freight: demand change is not drift")
    void baselineWithoutFreightHasNoDemandHash(@TempDir Path tempDir) throws Exception {
        System.setProperty("hagrid.pipeline.root", tempDir.toAbsolutePath().toString());
        try {
            HAGRIDSimulationConfig cfg = baselineConfig(false, false);
            stubSharedUseInputs(tempDir, cfg);
            Path fp = Path.of(cfg.getDrtInputsFingerprint());
            DrtInputsFingerprint.write(cfg, fp);

            Files.writeString(dbfOf(cfg.getLmdDemandShapefile()), "dhl_tag=9");

            assertThat(DrtInputsFingerprint.mismatches(cfg, fp)).isEmpty();
        } finally {
            System.clearProperty("hagrid.pipeline.root");
        }
    }

    /** Present-but-different version: what every Teilplan-B bump of ARTIFACT_VERSION hits. */
    @Test
    @DisplayName("artifactVersion present but different -> abort naming it and the re-prepare instruction")
    void rejectsFingerprintWithOtherArtifactVersion(@TempDir Path tempDir) throws Exception {
        System.setProperty("hagrid.pipeline.root", tempDir.toAbsolutePath().toString());
        try {
            HAGRIDSimulationConfig cfg = drtConfig(20);
            stubDrtInputs(tempDir, cfg);
            Path fp = Path.of(cfg.getDrtInputsFingerprint());
            DrtInputsFingerprint.write(cfg, fp);
            java.util.Properties old = new java.util.Properties();
            try (java.io.Reader r = Files.newBufferedReader(fp)) { old.load(r); }
            old.setProperty("artifactVersion", "v1");
            try (java.io.Writer w = Files.newBufferedWriter(fp)) { old.store(w, "old version"); }

            List<String> mismatches = DrtInputsFingerprint.mismatches(cfg, fp);
            assertThat(mismatches).anyMatch(m -> m.contains("artifactVersion") && m.contains("prepared=v1"));
            assertThat(mismatches).anyMatch(m -> m.contains("Re-run PrepareLausitzDrtInputs"));
            assertThatThrownBy(cfg::validateInputFiles)
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("artifactVersion")
                    .hasMessageContaining("Re-run PrepareLausitzDrtInputs");
        } finally {
            System.clearProperty("hagrid.pipeline.root");
        }
    }

    @Test
    @DisplayName("1d with noParcels=false: changed demand .dbf -> drift")
    void detectsDemandChangeForModularWithParcels(@TempDir Path tempDir) throws Exception {
        System.setProperty("hagrid.pipeline.root", tempDir.toAbsolutePath().toString());
        try {
            HAGRIDSimulationConfig cfg = modularConfig(20);
            stubSharedUseInputs(tempDir, cfg);
            Path fp = Path.of(cfg.getDrtInputsFingerprint());
            DrtInputsFingerprint.write(cfg, fp);
            Files.writeString(dbfOf(cfg.getLmdDemandShapefile()), "dhl_tag=9");
            assertThat(DrtInputsFingerprint.mismatches(cfg, fp))
                    .anyMatch(m -> m.contains("source.lmdDemandShp"));
        } finally {
            System.clearProperty("hagrid.pipeline.root");
        }
    }

    @Test
    @DisplayName("1c with noParcels=true: no demand hash, demand change is not drift")
    void sharedUseWithoutParcelsHasNoDemandHash(@TempDir Path tempDir) throws Exception {
        System.setProperty("hagrid.pipeline.root", tempDir.toAbsolutePath().toString());
        try {
            HAGRIDSimulationConfig cfg = new HAGRIDSimulationConfig(
                    "DRT_SHAREDUSE", LocalDate.of(2025, 5, 13), 1, 1,
                    false, 0.0, 0.0, "fp", StudyArea.LAUSITZ_HOYERSWERDA, 20,
                    true, true, 600.0, true);
            stubSharedUseInputs(tempDir, cfg);
            Path fp = Path.of(cfg.getDrtInputsFingerprint());
            DrtInputsFingerprint.write(cfg, fp);
            Files.writeString(dbfOf(cfg.getLmdDemandShapefile()), "dhl_tag=9");
            assertThat(DrtInputsFingerprint.mismatches(cfg, fp)).isEmpty();
        } finally {
            System.clearProperty("hagrid.pipeline.root");
        }
    }

    private static HAGRIDSimulationConfig baselineConfig(boolean drtWithFreight, boolean noParcels) {
        return new HAGRIDSimulationConfig(
                "DRT_BASELINE", LocalDate.of(2025, 5, 13), 1, 1,
                false, 0.0, 0.0, "fp", StudyArea.LAUSITZ_HOYERSWERDA, 20,
                drtWithFreight, true, 600.0, noParcels);
    }

    private static HAGRIDSimulationConfig modularConfigNoParcels() {
        return new HAGRIDSimulationConfig(
                "DRT_MODULAR", LocalDate.of(2025, 5, 13), 1, 1,
                false, 0.0, 0.0, "fp", StudyArea.LAUSITZ_HOYERSWERDA, 20,
                false, true, 600.0, true);
    }

    /** DRT_SHAREDUSE with parcels, given open depots, at the temp root. */
    private static HAGRIDSimulationConfig sharedUseConfig(List<String> openDepots) {
        return new HAGRIDSimulationConfig(
                "DRT_SHAREDUSE", LocalDate.of(2025, 5, 13), 1, 1,
                false, 0.0, 0.0, "fp", StudyArea.LAUSITZ_HOYERSWERDA, 20,
                false, true, 600.0, false, 1337L,
                Modular.DEFAULT_IDLE_THRESHOLD, Modular.DEFAULT_MAX_TOUR_DURATION_S,
                openDepots, 300);
    }

    /** The passenger-only stubs plus a demand shapefile family (.shp + .dbf). */
    private static void stubSharedUseInputs(Path tempDir, HAGRIDSimulationConfig cfg) throws Exception {
        stubDrtInputs(tempDir, cfg);
        createStub(tempDir, cfg.getLmdDemandShapefile());
        Files.writeString(dbfOf(cfg.getLmdDemandShapefile()), "dhl_tag=4");
    }

    private static Path dbfOf(String shp) {
        return Path.of(shp.substring(0, shp.length() - ".shp".length()) + ".dbf");
    }

    @Test
    @DisplayName("finishedRunWithoutMetadata - ITERS/it.<maxIter> aborts validation unless overwrite is set")
    void finishedRunWithoutMetadataAborts(@TempDir Path tempDir) throws Exception {
        System.setProperty("hagrid.pipeline.root", tempDir.toAbsolutePath().toString());
        try {
            HAGRIDSimulationConfig cfg = preparedDrtConfig(tempDir);
            Files.createDirectories(cfg.getOutputDirectory().resolve("ITERS")
                    .resolve("it." + cfg.getMaxIterations()));

            assertThatThrownBy(cfg::validateInputFiles)
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("Run output exists (ITERS/it.1): ");

            cfg.setOverwriteCompletedRun(true);
            assertThatCode(cfg::validateInputFiles).doesNotThrowAnyException();
        } finally {
            System.clearProperty("hagrid.pipeline.root");
        }
    }

    /** Passenger-only DRT config with every input stubbed and fingerprinted, i.e. valid. */
    private static HAGRIDSimulationConfig preparedDrtConfig(Path tempDir) throws Exception {
        HAGRIDSimulationConfig cfg = drtConfig(20);
        stubDrtInputs(tempDir, cfg);
        DrtInputsFingerprint.write(cfg, Path.of(cfg.getDrtInputsFingerprint()));
        return cfg;
    }

    // ---- ptBus (Lausitz v2 B1): bus routes in the area, DRT feeder to rail stops only

    private static final String PT_BUS_BASE = "concept=drt_baseline,date=2025-05-13,maxIter=3";

    @Test
    @DisplayName("ptBus: parser default false, true/false carried, garbage and non-DRT true rejected, usage text")
    void ptBusKey() {
        assertThat(hagrid.core.simulation.SimulationRunnerUtils.parseScenario(PT_BUS_BASE).isPtBus()).isFalse();
        assertThat(hagrid.core.simulation.SimulationRunnerUtils.parseScenario(PT_BUS_BASE + ",ptBus=true")
                .isPtBus()).isTrue();
        assertThat(hagrid.core.simulation.SimulationRunnerUtils.parseScenario(PT_BUS_BASE + ",ptBus=false")
                .isPtBus()).isFalse();
        assertThatThrownBy(() -> hagrid.core.simulation.SimulationRunnerUtils.parseScenario(
                PT_BUS_BASE + ",ptBus=maybe")).hasMessageContaining("ptBus");
        assertThatThrownBy(() -> hagrid.core.simulation.SimulationRunnerUtils.parseScenario(
                "concept=lmd_baseline,date=2025-05-13,maxIter=3,ptBus=true")).hasMessageContaining("ptBus");
    }

    @Test
    @DisplayName("ptBus: run_metadata.json records pt_bus true/false on DRT, null on non-DRT")
    void ptBusMetadata(@TempDir Path dir) throws Exception {
        String off = Files.readString(RunMetadataWriter.write(
                hagrid.core.simulation.SimulationRunnerUtils.parseScenario(PT_BUS_BASE),
                Files.createDirectories(dir.resolve("off")), null));
        assertThat(off).containsPattern("\"pt_bus\"\\s*:\\s*false");
        String on = Files.readString(RunMetadataWriter.write(
                hagrid.core.simulation.SimulationRunnerUtils.parseScenario(PT_BUS_BASE + ",ptBus=true"),
                Files.createDirectories(dir.resolve("on")), null));
        assertThat(on).containsPattern("\"pt_bus\"\\s*:\\s*true");
        String lmd = Files.readString(RunMetadataWriter.write(
                hagrid.core.simulation.SimulationRunnerUtils.parseScenario(
                        "concept=lmd_baseline,date=2025-05-13,maxIter=3"),
                Files.createDirectories(dir.resolve("lmd")), null));
        assertThat(lmd).containsPattern("\"pt_bus\"\\s*:\\s*null");
    }

    @Test
    @DisplayName("ptBus drift: prepared with bus off, run wants on (and vice versa) -> abort naming ptBus")
    void detectsPtBusDrift(@TempDir Path tempDir) throws Exception {
        System.setProperty("hagrid.pipeline.root", tempDir.toAbsolutePath().toString());
        try {
            HAGRIDSimulationConfig off = hagrid.core.simulation.SimulationRunnerUtils.parseScenario(PT_BUS_BASE);
            HAGRIDSimulationConfig on = hagrid.core.simulation.SimulationRunnerUtils.parseScenario(
                    PT_BUS_BASE + ",ptBus=true");
            Path fp = Path.of(off.getDrtInputsFingerprint());
            Files.createDirectories(fp.getParent());

            DrtInputsFingerprint.write(off, fp);
            assertThat(DrtInputsFingerprint.mismatches(off, fp)).isEmpty();
            assertThat(DrtInputsFingerprint.mismatches(on, fp))
                    .anyMatch(m -> m.contains("ptBus") && m.contains("prepared=false")
                            && m.contains("run wants=true"));

            DrtInputsFingerprint.write(on, fp);
            assertThat(DrtInputsFingerprint.mismatches(on, fp)).isEmpty();
            assertThat(DrtInputsFingerprint.mismatches(off, fp))
                    .anyMatch(m -> m.contains("ptBus") && m.contains("prepared=true"));
        } finally {
            System.clearProperty("hagrid.pipeline.root");
        }
    }

    // ---- drtFare / drtFareBSurchargeEur / drtAscOffset / parcelFareExempt (Lausitz v2 B2)

    private static HAGRIDSimulationConfig parse(String extra) {
        return hagrid.core.simulation.SimulationRunnerUtils.parseScenario(PT_BUS_BASE + extra);
    }

    @Test
    @DisplayName("fare keys: defaults = state before the keys (pt, 1.00, 0.0, false)")
    void fareKeyDefaults() {
        HAGRIDSimulationConfig cfg = parse("");
        assertThat(cfg.getDrtFare()).isEqualTo("pt");
        assertThat(cfg.getDrtFareBSurchargeEur()).isEqualTo(1.00);
        assertThat(cfg.getDrtAscOffset()).isEqualTo(0.0);
        assertThat(cfg.isParcelFareExempt()).isFalse();
        assertThat(hagrid.lausitz.drt.fare.DrtFareSettings.of(cfg))
                .isEqualTo(hagrid.lausitz.drt.fare.DrtFareSettings.NATIVE);
        assertThat(hagrid.lausitz.drt.fare.DrtFareSettings.of(cfg).isNative()).isTrue();
    }

    @Test
    @DisplayName("fare keys: values carried into the config and DrtFareSettings.of(cfg)")
    void fareKeysCarried() {
        HAGRIDSimulationConfig a = parseSu(",drtFare=A,parcelFareExempt=true,drtAscOffset=-1.5");
        assertThat(a.getDrtFare()).isEqualTo("A");
        assertThat(a.isParcelFareExempt()).isTrue();
        assertThat(a.getDrtAscOffset()).isEqualTo(-1.5);
        assertThat(hagrid.lausitz.drt.fare.DrtFareSettings.of(a)).isEqualTo(new hagrid.lausitz.drt.fare.DrtFareSettings(
                hagrid.lausitz.drt.fare.DrtFareSettings.Tariff.A, 1.00, true));

        HAGRIDSimulationConfig b = parse(",drtFare=B,drtFareBSurchargeEur=1.5");
        assertThat(b.getDrtFare()).isEqualTo("B");
        assertThat(b.getDrtFareBSurchargeEur()).isEqualTo(1.5);
        assertThat(hagrid.lausitz.drt.fare.DrtFareSettings.of(b)).isEqualTo(new hagrid.lausitz.drt.fare.DrtFareSettings(
                hagrid.lausitz.drt.fare.DrtFareSettings.Tariff.B, 1.5, false));

        assertThat(parse(",drtFare=pt").getDrtFare()).isEqualTo("pt");
        assertThat(parse(",drtFare=a").getDrtFare()).as("case-insensitive, stored canonical").isEqualTo("A");
    }

    @Test
    @DisplayName("fare keys: garbage, a surcharge without tariff B and non-DRT use are rejected")
    void fareKeysRejected() {
        assertThatThrownBy(() -> parse(",drtFare=C")).hasMessageContaining("drtFare");
        assertThatThrownBy(() -> parse(",drtFareBSurchargeEur=-1")).hasMessageContaining("drtFareBSurchargeEur");
        assertThatThrownBy(() -> parse(",drtFare=B,drtFareBSurchargeEur=NaN"))
                .hasMessageContaining("drtFareBSurchargeEur");
        assertThatThrownBy(() -> parse(",drtFareBSurchargeEur=1.5"))
                .hasMessageContaining("drtFareBSurchargeEur").hasMessageContaining("drtFare=B");
        assertThatThrownBy(() -> parse(",drtAscOffset=abc")).hasMessageContaining("drtAscOffset");
        assertThatThrownBy(() -> parse(",drtAscOffset=Infinity")).hasMessageContaining("drtAscOffset");
        assertThatThrownBy(() -> parse(",parcelFareExempt=maybe")).hasMessageContaining("parcelFareExempt");
        String lmd = "concept=lmd_baseline,date=2025-05-13,maxIter=3";
        for (String extra : List.of(",drtFare=A", ",parcelFareExempt=true", ",drtAscOffset=-1")) {
            assertThatThrownBy(() -> hagrid.core.simulation.SimulationRunnerUtils.parseScenario(lmd + extra))
                    .as(extra).hasMessageContaining(extra.substring(1, extra.indexOf('=')));
        }
        assertThatCode(() -> hagrid.core.simulation.SimulationRunnerUtils.parseScenario(
                lmd + ",drtFare=pt,parcelFareExempt=false,drtAscOffset=0")).doesNotThrowAnyException();
    }

    /** 1c with parcel agents (tag required for drt_shareduse). */
    private static final String SU_BASE = "concept=drt_shareduse,date=2025-05-13,maxIter=3,tag=t";

    private static HAGRIDSimulationConfig parseSu(String extra) {
        return hagrid.core.simulation.SimulationRunnerUtils.parseScenario(SU_BASE + extra);
    }

    @Test
    @DisplayName("parcelFareExempt=true: rejected where no parcel agents exist (Baseline, 1d, 1c noParcels)")
    void parcelFareExemptNeedsParcelAgents() {
        for (String spec : List.of(PT_BUS_BASE, "concept=drt_modular,date=2025-05-13,maxIter=3",
                SU_BASE + ",noParcels=true")) {
            assertThatThrownBy(() -> hagrid.core.simulation.SimulationRunnerUtils.parseScenario(
                    spec + ",parcelFareExempt=true"))
                    .as(spec).hasMessageContaining("parcelFareExempt=true").hasMessageContaining("no effect");
            assertThatCode(() -> hagrid.core.simulation.SimulationRunnerUtils.parseScenario(
                    spec + ",parcelFareExempt=false")).as(spec).doesNotThrowAnyException();
        }
        assertThat(parseSu(",parcelFareExempt=true").isParcelFareExempt()).isTrue();
    }

    @Test
    @DisplayName("1c drtStops=virtual: door-to-door parcels have no stop interaction, so parcelFareExempt=true is required")
    void virtualStopsInSharedUseRequireParcelFareExempt() {
        String virtual = ",drtStops=virtual,drtPaxMaxWalkM=450";
        assertThatThrownBy(() -> parseSu(virtual))
                .hasMessageContaining("drtStops=virtual").hasMessageContaining("parcelFareExempt=true");
        assertThatThrownBy(() -> parseSu(virtual + ",parcelFareExempt=false"))
                .hasMessageContaining("cannot be fared");
        for (String tariff : List.of("", ",drtFare=A", ",drtFare=B")) {
            HAGRIDSimulationConfig ok = parseSu(virtual + tariff + ",parcelFareExempt=true");
            assertThat(ok.getDrtStops()).as(tariff).isEqualTo("virtual");
            assertThat(ok.isParcelFareExempt()).as(tariff).isTrue();
        }
        // no parcel agents, nothing to fare: virtual stays accepted with the default
        assertThatCode(() -> parseSu(virtual + ",noParcels=true")).doesNotThrowAnyException();
        assertThatCode(() -> parse(virtual)).as("Baseline").doesNotThrowAnyException();
        assertThatCode(() -> hagrid.core.simulation.SimulationRunnerUtils.parseScenario(
                "concept=drt_modular,date=2025-05-13,maxIter=3" + virtual)).as("1d").doesNotThrowAnyException();
        // door: parcels walk to a stop and ride stop to stop, the default stays accepted
        assertThatCode(() -> parseSu(",drtStops=door")).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("fare keys: run_metadata.json records them on DRT, null on non-DRT")
    void fareKeysMetadata(@TempDir Path dir) throws Exception {
        String off = Files.readString(RunMetadataWriter.write(parse(""),
                Files.createDirectories(dir.resolve("off")), null));
        assertThat(off).containsPattern("\"drt_fare\"\\s*:\\s*\"pt\"")
                .containsPattern("\"drt_fare_b_surcharge_eur\"\\s*:\\s*null")
                .containsPattern("\"drt_asc_offset\"\\s*:\\s*0\\.0")
                .containsPattern("\"parcel_fare_exempt\"\\s*:\\s*false");
        String on = Files.readString(RunMetadataWriter.write(
                parseSu(",drtFare=B,drtFareBSurchargeEur=1.25,drtAscOffset=-1.0,parcelFareExempt=true"),
                Files.createDirectories(dir.resolve("on")), null));
        assertThat(on).containsPattern("\"drt_fare\"\\s*:\\s*\"B\"")
                .containsPattern("\"drt_fare_b_surcharge_eur\"\\s*:\\s*1\\.25")
                .containsPattern("\"drt_asc_offset\"\\s*:\\s*-1\\.0")
                .containsPattern("\"parcel_fare_exempt\"\\s*:\\s*true");
        String lmd = Files.readString(RunMetadataWriter.write(
                hagrid.core.simulation.SimulationRunnerUtils.parseScenario(
                        "concept=lmd_baseline,date=2025-05-13,maxIter=3"),
                Files.createDirectories(dir.resolve("lmd")), null));
        assertThat(lmd).containsPattern("\"drt_fare\"\\s*:\\s*null")
                .containsPattern("\"drt_asc_offset\"\\s*:\\s*null")
                .containsPattern("\"parcel_fare_exempt\"\\s*:\\s*null");
    }

    // ---- paxStopTimes (Lausitz v2 B4, spec 2026-11-17 section 4.4)

    @Test
    @DisplayName("paxStopTimes: default legacy, harmann carried (canonical), garbage and non-DRT use rejected")
    void paxStopTimesKey() {
        assertThat(parse("").getPaxStopTimes()).isEqualTo("legacy");
        assertThat(parse(",paxStopTimes=harmann").getPaxStopTimes()).isEqualTo("harmann");
        assertThat(parse(",paxStopTimes=HARMANN").getPaxStopTimes()).isEqualTo("harmann");
        assertThat(parse(",paxStopTimes=legacy").getPaxStopTimes()).isEqualTo("legacy");
        assertThatThrownBy(() -> parse(",paxStopTimes=fast")).hasMessageContaining("paxStopTimes");
        String lmd = "concept=lmd_baseline,date=2025-05-13,maxIter=3";
        assertThatThrownBy(() -> hagrid.core.simulation.SimulationRunnerUtils.parseScenario(
                lmd + ",paxStopTimes=harmann")).hasMessageContaining("paxStopTimes");
        assertThatCode(() -> hagrid.core.simulation.SimulationRunnerUtils.parseScenario(
                lmd + ",paxStopTimes=legacy")).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("paxStopTimes: run_metadata.json records it on DRT, null on non-DRT")
    void paxStopTimesMetadata(@TempDir Path dir) throws Exception {
        String off = Files.readString(RunMetadataWriter.write(parse(""),
                Files.createDirectories(dir.resolve("off")), null));
        assertThat(off).containsPattern("\"pax_stop_times\"\\s*:\\s*\"legacy\"");
        String on = Files.readString(RunMetadataWriter.write(parse(",paxStopTimes=harmann"),
                Files.createDirectories(dir.resolve("on")), null));
        assertThat(on).containsPattern("\"pax_stop_times\"\\s*:\\s*\"harmann\"");
        String lmd = Files.readString(RunMetadataWriter.write(
                hagrid.core.simulation.SimulationRunnerUtils.parseScenario(
                        "concept=lmd_baseline,date=2025-05-13,maxIter=3"),
                Files.createDirectories(dir.resolve("lmd")), null));
        assertThat(lmd).containsPattern("\"pax_stop_times\"\\s*:\\s*null");
    }

    // ---- drtMaxDetourAlpha / drtMaxAbsoluteDetourS (Lausitz v2 B5, spec 2026-11-17 section 4.12)

    @Test
    @DisplayName("detour keys: default 0/0 (off), v2 values carried, bad values and non-DRT use rejected")
    void detourKeys() {
        assertThat(parse("").getDrtMaxDetourAlpha()).isEqualTo(0.0);
        assertThat(parse("").getDrtMaxAbsoluteDetourS()).isEqualTo(0.0);
        HAGRIDSimulationConfig on = parse(",drtMaxDetourAlpha=2.0,drtMaxAbsoluteDetourS=900");
        assertThat(on.getDrtMaxDetourAlpha()).isEqualTo(2.0);
        assertThat(on.getDrtMaxAbsoluteDetourS()).isEqualTo(900.0);
        assertThatThrownBy(() -> parse(",drtMaxDetourAlpha=0.5")).hasMessageContaining("drtMaxDetourAlpha");
        assertThatThrownBy(() -> parse(",drtMaxDetourAlpha=Infinity")).hasMessageContaining("drtMaxDetourAlpha");
        assertThatThrownBy(() -> parse(",drtMaxAbsoluteDetourS=-1")).hasMessageContaining("drtMaxAbsoluteDetourS");
        assertThatThrownBy(() -> parse(",drtMaxAbsoluteDetourS=x")).hasMessageContaining("drtMaxAbsoluteDetourS");
        String lmd = "concept=lmd_baseline,date=2025-05-13,maxIter=3";
        assertThatThrownBy(() -> hagrid.core.simulation.SimulationRunnerUtils.parseScenario(
                lmd + ",drtMaxDetourAlpha=2")).hasMessageContaining("drtMaxDetourAlpha");
        assertThatThrownBy(() -> hagrid.core.simulation.SimulationRunnerUtils.parseScenario(
                lmd + ",drtMaxAbsoluteDetourS=900")).hasMessageContaining("drtMaxAbsoluteDetourS");
        assertThatCode(() -> hagrid.core.simulation.SimulationRunnerUtils.parseScenario(
                lmd + ",drtMaxDetourAlpha=0,drtMaxAbsoluteDetourS=0")).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("detour keys: run_metadata.json records them on DRT, null on non-DRT")
    void detourKeysMetadata(@TempDir Path dir) throws Exception {
        String off = Files.readString(RunMetadataWriter.write(parse(""),
                Files.createDirectories(dir.resolve("off")), null));
        assertThat(off).containsPattern("\"drt_max_detour_alpha\"\\s*:\\s*0\\.0")
                .containsPattern("\"drt_max_absolute_detour_s\"\\s*:\\s*0\\.0");
        String on = Files.readString(RunMetadataWriter.write(
                parse(",drtMaxDetourAlpha=2.0,drtMaxAbsoluteDetourS=900"),
                Files.createDirectories(dir.resolve("on")), null));
        assertThat(on).containsPattern("\"drt_max_detour_alpha\"\\s*:\\s*2\\.0")
                .containsPattern("\"drt_max_absolute_detour_s\"\\s*:\\s*900\\.0");
        String lmd = Files.readString(RunMetadataWriter.write(
                hagrid.core.simulation.SimulationRunnerUtils.parseScenario(
                        "concept=lmd_baseline,date=2025-05-13,maxIter=3"),
                Files.createDirectories(dir.resolve("lmd")), null));
        assertThat(lmd).containsPattern("\"drt_max_detour_alpha\"\\s*:\\s*null")
                .containsPattern("\"drt_max_absolute_detour_s\"\\s*:\\s*null")
                .containsPattern("\"drt_max_pickup_delay_s\"\\s*:\\s*null");
    }

    @Test
    @DisplayName("drtMaxPickupDelayS: absent = +Inf (off), value carried, needs drtMaxDetourAlpha > 0, non-DRT rejected")
    void pickupDelayKey() {
        assertThat(parse("").getDrtMaxPickupDelayS()).isEqualTo(Double.POSITIVE_INFINITY);
        assertThat(parse(",drtMaxDetourAlpha=2.0,drtMaxPickupDelayS=0").getDrtMaxPickupDelayS()).isEqualTo(0.0);
        assertThat(parse(",drtMaxDetourAlpha=2.0,drtMaxPickupDelayS=240").getDrtMaxPickupDelayS()).isEqualTo(240.0);
        assertThatThrownBy(() -> parse(",drtMaxPickupDelayS=60")).hasMessageContaining("drtMaxDetourAlpha");
        // final review M3: drtMaxAbsoluteDetourS alone also creates the passenger set
        assertThat(parse(",drtMaxAbsoluteDetourS=900,drtMaxPickupDelayS=60").getDrtMaxPickupDelayS()).isEqualTo(60.0);
        assertThatThrownBy(() -> parse(",drtMaxDetourAlpha=2.0,drtMaxAbsoluteDetourS=900,drtMaxPickupDelayS=-1"))
                .hasMessageContaining("drtMaxPickupDelayS");
        assertThatThrownBy(() -> parse(",drtMaxDetourAlpha=2.0,drtMaxPickupDelayS=Infinity"))
                .hasMessageContaining("drtMaxPickupDelayS");
        assertThatThrownBy(() -> hagrid.core.simulation.SimulationRunnerUtils.parseScenario(
                "concept=lmd_baseline,date=2025-05-13,maxIter=3,drtMaxDetourAlpha=2,drtMaxPickupDelayS=0"))
                .hasMessageContaining("has no effect");
    }

    @Test
    @DisplayName("drtMaxPickupDelayS: run_metadata.json records the value, null when off")
    void pickupDelayMetadata(@TempDir Path dir) throws Exception {
        String off = Files.readString(RunMetadataWriter.write(parse(DETOUR_ON),
                Files.createDirectories(dir.resolve("off")), null));
        assertThat(off).containsPattern("\"drt_max_pickup_delay_s\"\\s*:\\s*null");
        String on = Files.readString(RunMetadataWriter.write(parse(DETOUR_ON + ",drtMaxPickupDelayS=0"),
                Files.createDirectories(dir.resolve("on")), null));
        assertThat(on).containsPattern("\"drt_max_pickup_delay_s\"\\s*:\\s*0\\.0");
    }

    private static final String DETOUR_ON = ",drtMaxDetourAlpha=2.0,drtMaxAbsoluteDetourS=900";

    /** Passenger-only DRT config at the temp root; only fleetSize varies across tests. */
    private static HAGRIDSimulationConfig drtConfig(int fleetSize) {
        return new HAGRIDSimulationConfig(
                "DRT_BASELINE",
                LocalDate.of(2025, 5, 13),
                1,  // maxIterations
                1,  // jspritIterations
                false, 0.0, 0.0, "",
                StudyArea.LAUSITZ_HOYERSWERDA,
                fleetSize,
                false);  // drtWithFreight=false: passenger-only DRT run
    }

    /**
     * DRT_MODULAR config with {@code drtWithFreight=false} at the temp root: 1d always needs the
     * LMD preprocessing trio regardless of the freight flag (it always runs the offline jsprit
     * preprocessing), unlike DRT_BASELINE above where {@code drtWithFreight=false} skips them.
     */
    private static HAGRIDSimulationConfig modularConfig(int fleetSize) {
        return new HAGRIDSimulationConfig(
                "DRT_MODULAR",
                LocalDate.of(2025, 5, 13),
                1,  // maxIterations
                1,  // jspritIterations
                false, 0.0, 0.0, "",
                StudyArea.LAUSITZ_HOYERSWERDA,
                fleetSize,
                false);  // drtWithFreight=false: must NOT skip the LMD trio for DRT_MODULAR
    }

    // ---- drtRequestOpen / drtLastPickup (Lausitz v2 B6) ----------------------------------

    @Test
    @DisplayName("service window drift: prepared off, run on (and different last pickup) -> abort naming the key")
    void detectsServiceWindowDrift(@TempDir Path tempDir) throws Exception {
        System.setProperty("hagrid.pipeline.root", tempDir.toAbsolutePath().toString());
        try {
            HAGRIDSimulationConfig off = hagrid.core.simulation.SimulationRunnerUtils.parseScenario(PT_BUS_BASE);
            HAGRIDSimulationConfig on = hagrid.core.simulation.SimulationRunnerUtils.parseScenario(
                    PT_BUS_BASE + ",drtRequestOpen=18000,drtLastPickup=82800");
            HAGRIDSimulationConfig later = hagrid.core.simulation.SimulationRunnerUtils.parseScenario(
                    PT_BUS_BASE + ",drtRequestOpen=18000,drtLastPickup=84600");
            Path fp = Path.of(off.getDrtInputsFingerprint());
            Files.createDirectories(fp.getParent());

            DrtInputsFingerprint.write(off, fp);
            assertThat(DrtInputsFingerprint.mismatches(off, fp)).isEmpty();
            assertThat(DrtInputsFingerprint.mismatches(on, fp))
                    .anyMatch(m -> m.contains("drtLastPickupS") && m.contains("prepared=86400.0")
                            && m.contains("run wants=82800.0"));

            DrtInputsFingerprint.write(on, fp, new hagrid.lausitz.drt.ServiceWindow.Bounds(3000.0, 2500.0));
            assertThat(DrtInputsFingerprint.mismatches(on, fp)).isEmpty();
            assertThat(DrtInputsFingerprint.mismatches(later, fp))
                    .anyMatch(m -> m.contains("drtLastPickupS") && m.contains("run wants=84600.0"));
            assertThat(DrtInputsFingerprint.mismatches(off, fp)).anyMatch(m -> m.contains("drtRequestOpenS"));
            assertThat(DrtInputsFingerprint.storedBounds(fp))
                    .contains(new hagrid.lausitz.drt.ServiceWindow.Bounds(3000.0, 2500.0));
        } finally {
            System.clearProperty("hagrid.pipeline.root");
        }
    }

    @Test
    @DisplayName("service window: a window-on fingerprint without bounds is rejected at write time")
    void windowOnFingerprintNeedsBounds(@TempDir Path tempDir) throws Exception {
        System.setProperty("hagrid.pipeline.root", tempDir.toAbsolutePath().toString());
        try {
            HAGRIDSimulationConfig on = hagrid.core.simulation.SimulationRunnerUtils.parseScenario(
                    PT_BUS_BASE + ",drtLastPickup=82800");
            Path fp = Path.of(on.getDrtInputsFingerprint());
            Files.createDirectories(fp.getParent());
            assertThatThrownBy(() -> DrtInputsFingerprint.write(on, fp))
                    .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("drtLastPickup");
        } finally {
            System.clearProperty("hagrid.pipeline.root");
        }
    }

    // ---- drtStops / drtPaxMaxWalkM (Lausitz v2 B7) ------------------------------------------

    @Test
    @DisplayName("drtStops: default door (radius unset), virtual + radius carried, bad combinations and non-DRT rejected")
    void drtStopsKeys() {
        HAGRIDSimulationConfig off = parse("");
        assertThat(off.getDrtStops()).isEqualTo("door");
        assertThat(off.isVirtualStops()).isFalse();
        assertThat(off.getDrtPaxMaxWalkM()).isNaN();
        HAGRIDSimulationConfig on = parse(",drtStops=VIRTUAL,drtPaxMaxWalkM=450");
        assertThat(on.getDrtStops()).isEqualTo("virtual");
        assertThat(on.isVirtualStops()).isTrue();
        assertThat(on.getDrtPaxMaxWalkM()).isEqualTo(450.0);
        assertThat(parse(",drtStops=door").getDrtStops()).isEqualTo("door");
        assertThatThrownBy(() -> parse(",drtStops=virtual")).hasMessageContaining("drtPaxMaxWalkM");
        assertThatThrownBy(() -> parse(",drtPaxMaxWalkM=450")).hasMessageContaining("drtStops=door");
        assertThatThrownBy(() -> parse(",drtStops=virtual,drtPaxMaxWalkM=0")).hasMessageContaining("drtPaxMaxWalkM");
        assertThatThrownBy(() -> parse(",drtStops=virtual,drtPaxMaxWalkM=-5")).hasMessageContaining("drtPaxMaxWalkM");
        assertThatThrownBy(() -> parse(",drtStops=stops")).hasMessageContaining("drtStops");
        String lmd = "concept=lmd_baseline,date=2025-05-13,maxIter=3";
        assertThatThrownBy(() -> hagrid.core.simulation.SimulationRunnerUtils.parseScenario(
                lmd + ",drtStops=virtual,drtPaxMaxWalkM=450")).hasMessageContaining("has no effect");
        assertThatCode(() -> hagrid.core.simulation.SimulationRunnerUtils.parseScenario(lmd + ",drtStops=door"))
                .doesNotThrowAnyException();
    }

    @Test
    @DisplayName("drtStops: run_metadata.json records stops and radius on DRT, null on non-DRT and for the unset radius")
    void drtStopsMetadata(@TempDir Path dir) throws Exception {
        String off = Files.readString(RunMetadataWriter.write(parse(""),
                Files.createDirectories(dir.resolve("off")), null));
        assertThat(off).containsPattern("\"drt_stops\"\\s*:\\s*\"door\"")
                .containsPattern("\"drt_pax_max_walk_m\"\\s*:\\s*null");
        String on = Files.readString(RunMetadataWriter.write(parse(",drtStops=virtual,drtPaxMaxWalkM=450"),
                Files.createDirectories(dir.resolve("on")), null));
        assertThat(on).containsPattern("\"drt_stops\"\\s*:\\s*\"virtual\"")
                .containsPattern("\"drt_pax_max_walk_m\"\\s*:\\s*450\\.0");
        String lmd = Files.readString(RunMetadataWriter.write(
                hagrid.core.simulation.SimulationRunnerUtils.parseScenario(
                        "concept=lmd_baseline,date=2025-05-13,maxIter=3"),
                Files.createDirectories(dir.resolve("lmd")), null));
        assertThat(lmd).containsPattern("\"drt_stops\"\\s*:\\s*null");
    }

    @Test
    @DisplayName("drtStops drift: stops switched or stop file replaced -> abort naming the key; radius alone is no drift")
    void detectsDrtStopsDrift(@TempDir Path tempDir) throws Exception {
        System.setProperty("hagrid.pipeline.root", tempDir.toAbsolutePath().toString());
        try {
            HAGRIDSimulationConfig off = parse("");
            HAGRIDSimulationConfig on = parse(",drtStops=virtual,drtPaxMaxWalkM=450");
            HAGRIDSimulationConfig wider = parse(",drtStops=virtual,drtPaxMaxWalkM=600");
            Path fp = Path.of(off.getDrtInputsFingerprint());
            Files.createDirectories(fp.getParent());

            DrtInputsFingerprint.write(off, fp);
            assertThat(DrtInputsFingerprint.mismatches(off, fp)).isEmpty();
            assertThat(String.join("\n", Files.readAllLines(fp))).doesNotContain("drtStops")
                    .doesNotContain("virtualStops").doesNotContain("drtPaxMaxWalkM");
            assertThat(DrtInputsFingerprint.mismatches(on, fp))
                    .anyMatch(m -> m.contains("drtStops") && m.contains("prepared=null") && m.contains("run wants=virtual"));

            Path stops = Path.of(on.getDrtStopsFile());
            Files.writeString(stops, "<transitSchedule/>");
            DrtInputsFingerprint.write(on, fp);
            assertThat(DrtInputsFingerprint.mismatches(on, fp)).isEmpty();
            assertThat(DrtInputsFingerprint.mismatches(off, fp)).anyMatch(m -> m.contains("drtStops"));
            // the radius changes no prepared artifact (only the shares of the coverage report): stored as a
            // derived value, never compared, so one Prepare pass serves every radius (B7 fix round 1, M5)
            assertThat(DrtInputsFingerprint.mismatches(wider, fp)).isEmpty();
            assertThat(String.join("\n", Files.readAllLines(fp)))
                    .contains("derived.coverageReport.drtPaxMaxWalkM=450.0")
                    .doesNotContainPattern("(?m)^drtPaxMaxWalkM=");
            assertThat(String.join("\n", Files.readAllLines(fp))).contains("virtualStops.generator=maxSpacingM\\=300.0")
                    .contains("parcelLinkSnap\\=toNodeNearest");

            Files.writeString(stops, "<transitSchedule><!-- replaced --></transitSchedule>");
            assertThat(DrtInputsFingerprint.mismatches(on, fp)).anyMatch(m -> m.contains("virtualStops.fileSha256"));
        } finally {
            System.clearProperty("hagrid.pipeline.root");
        }
    }

    /** The 10 files a passenger-only DRT run requires (5 DRT-specific + 3 rail PT + 1 depot CSV
     *  + the VVO tariff zone shapefile the fare composition reads). */
    private static void stubDrtInputs(Path tempDir, HAGRIDSimulationConfig cfg) throws Exception {
        createStub(tempDir, cfg.getDrtNetworkClipped());
        createStub(tempDir, cfg.getPassengerPlansClipped());
        createStub(tempDir, cfg.getDrtFleetFile());
        createStub(tempDir, cfg.getDrtServiceAreaShapefile());
        createStub(tempDir, cfg.getLausitzBaseConfig());
        createStub(tempDir, cfg.getLmdDepotCsv());
        createStub(tempDir, cfg.getLausitzTransitScheduleRaw());
        createStub(tempDir, cfg.getLausitzTransitVehiclesRaw());
        createStub(tempDir, cfg.getLausitzVehicleTypes());
        createStub(tempDir, tariffZoneShapefile(cfg).toString());
    }

    /** Creates the file (and any missing parent directories) as an empty stub. */
    private static void createStub(Path tempDir, String absolutePathString) throws Exception {
        // The path coming from HagridPaths may be absolute or relative to tempDir.
        Path p = Path.of(absolutePathString);
        if (!p.isAbsolute()) {
            p = tempDir.resolve(p);
        }
        Files.createDirectories(p.getParent());
        if (!Files.exists(p)) {
            Files.writeString(p, "stub");
        }
    }
}
