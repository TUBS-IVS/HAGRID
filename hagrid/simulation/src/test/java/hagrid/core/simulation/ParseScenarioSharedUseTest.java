package hagrid.core.simulation;

import hagrid.core.HagridConfig.Scenario;
import hagrid.lausitz.modular.Modular;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * NOTE (review I2/M5): every DRT_SHAREDUSE spec below carries an explicit {@code tag=...}.
 * parseScenario now REJECTS a shareduse spec with a blank tag, because chiThreshold/noParcels
 * are not part of the runId and MATSim deletes an existing output directory — two sweep points
 * differing only in chi would silently destroy each other's outputs (see
 * {@link #blankTagIsRejectedForSharedUse()}).
 *
 * <p>Task 11 (1d) broadened this class beyond its original DRT_SHAREDUSE-only scope: it also
 * covers {@code idleThreshold}/{@code maxTourDuration} (DRT_MODULAR's 1d keys, parsed/constructed
 * with the exact same pattern as {@code chiThreshold} above) and the
 * {@link SimulationRunnerUtils#runsCarrierModules(Scenario, boolean)} static guard those keys'
 * runner branch depends on — extended here rather than in a new file because chiThreshold is
 * the closest analogous key already covered by a dedicated parse-test class.</p>
 */
@DisplayName("parseScenario: chiThreshold/noParcels (1c) + idleThreshold/maxTourDuration (1d) + carrier-module guard")
class ParseScenarioSharedUseTest {

    @Test
    @DisplayName("chiThreshold parses to the given value")
    void chiThresholdParses() {
        HAGRIDSimulationConfig cfg = SimulationRunnerUtils.parseScenarios(new String[]{
                "concept=drt_shareduse,date=2025-05-13,studyArea=LAUSITZ_HOYERSWERDA,tag=chi450,chiThreshold=450"}).get(0);
        assertEquals(450.0, cfg.getChiThreshold(), 1e-9);
    }

    @Test
    @DisplayName("chiThreshold defaults to 600.0 when omitted")
    void chiThresholdDefaults() {
        HAGRIDSimulationConfig def = SimulationRunnerUtils.parseScenarios(new String[]{
                "concept=drt_shareduse,date=2025-05-13,studyArea=LAUSITZ_HOYERSWERDA,tag=chi600"}).get(0);
        assertEquals(600.0, def.getChiThreshold(), 1e-9);
    }

    @Test
    @DisplayName("chiThreshold=-1 (hard-closed gate) is accepted")
    void chiThresholdNegativeParses() {
        // < 0 = gate hard-closed (rejects ALL parcels; Task-10 leakage probe) — the parser
        // must not reject negative values (was nonNegDouble before rev. 2026-07-27).
        HAGRIDSimulationConfig cfg = SimulationRunnerUtils.parseScenarios(new String[]{
                "concept=drt_shareduse,date=2025-05-13,studyArea=LAUSITZ_HOYERSWERDA,tag=chineg1,chiThreshold=-1"}).get(0);
        assertEquals(-1.0, cfg.getChiThreshold(), 1e-9);
    }

    @Test
    @DisplayName("noParcels defaults to false when omitted")
    void noParcelsDefaultsFalse() {
        HAGRIDSimulationConfig def = SimulationRunnerUtils.parseScenarios(new String[]{
                "concept=drt_shareduse,date=2025-05-13,studyArea=LAUSITZ_HOYERSWERDA,tag=chi600"}).get(0);
        assertFalse(def.isNoParcels(), "noParcels must default to false (parcels injected)");
    }

    @Test
    @DisplayName("noParcels=true parses to the leakage-control switch")
    void noParcelsParsesTrue() {
        HAGRIDSimulationConfig cfg = SimulationRunnerUtils.parseScenarios(new String[]{
                "concept=drt_shareduse,date=2025-05-13,studyArea=LAUSITZ_HOYERSWERDA,tag=noparcels,noParcels=true"}).get(0);
        assertTrue(cfg.isNoParcels(), "noParcels=true must enable the 8-seat leakage control");
    }

    @Test
    @DisplayName("I2/M5: a DRT_SHAREDUSE spec WITHOUT a tag is rejected (output-collision guard)")
    void blankTagIsRejectedForSharedUse() {
        // runId = CONCEPT_date[_tag]; chiThreshold/noParcels are not part of it, and MATSim
        // deletes an existing output dir — two chi sweep points without distinguishing tags
        // would silently destroy each other. The parser must refuse instead.
        assertThatThrownBy(() -> SimulationRunnerUtils.parseScenario(
                "concept=drt_shareduse,date=2025-05-13,studyArea=LAUSITZ_HOYERSWERDA,chiThreshold=300"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("tag")
                .hasMessageContaining("chi");
    }

    @Test
    @DisplayName("I2/M5 guard is shareduse-only: other DRT concepts still parse without a tag")
    void otherDrtConceptsStillParseWithoutTag() {
        HAGRIDSimulationConfig cfg = SimulationRunnerUtils.parseScenario(
                "concept=drt_baseline,date=2025-05-13,studyArea=LAUSITZ_HOYERSWERDA");
        assertEquals("", cfg.getTag(), "non-shareduse concepts keep the optional-tag behaviour");
    }

    // ---- Task 11 (1d): idleThreshold / maxTourDuration (DRT_MODULAR) ------------------------

    @Test
    @DisplayName("parseScenario: modular keys parse with 1c-pattern defaults and validation")
    void parsesModularKeys() {
        HAGRIDSimulationConfig cfg = SimulationRunnerUtils.parseScenario(
                "concept=DRT_MODULAR,date=2025-06-10,maxIter=1,jspritIter=1,fleetSize=120,"
                + "idleThreshold=0.7,maxTourDuration=25200");
        assertThat(cfg.getIdleThreshold()).isEqualTo(0.7);
        assertThat(cfg.getMaxTourDurationSeconds()).isEqualTo(25200);

        HAGRIDSimulationConfig defaults = SimulationRunnerUtils.parseScenario(
                "concept=DRT_MODULAR,date=2025-06-10,maxIter=1,jspritIter=1");
        assertThat(defaults.getIdleThreshold()).isEqualTo(Modular.DEFAULT_IDLE_THRESHOLD);
        assertThat(defaults.getMaxTourDurationSeconds()).isEqualTo(Modular.DEFAULT_MAX_TOUR_DURATION_S);

        assertThatThrownBy(() -> SimulationRunnerUtils.parseScenario(
                "concept=DRT_MODULAR,date=2025-06-10,maxIter=1,jspritIter=1,idleThreshold=1.5"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("idleThreshold=1.0 (never-dispatch control arm, Task 12) is ACCEPTED, not rejected")
    void idleThresholdOneIsAccepted() {
        // The upper bound is INCLUSIVE (ctor validates idleThreshold > 1.0, not >= 1.0) because
        // 1.0 is the never-dispatch control arm the next task (12) is built on. A one-character
        // slip from > to >= would silently reject it while every other test here (including
        // idleThreshold=1.5 throwing above) stays green — that case does not discriminate this
        // boundary at all. Pin it explicitly instead of relying on the reject-side test alone.
        HAGRIDSimulationConfig cfg = SimulationRunnerUtils.parseScenario(
                "concept=DRT_MODULAR,date=2025-06-10,maxIter=1,jspritIter=1,idleThreshold=1.0");
        assertThat(cfg.getIdleThreshold()).isEqualTo(1.0);
    }

    @Test
    @DisplayName("idleThreshold=NaN is rejected at parse time (it passes every '< 0 || > 1' range test)")
    void idleThresholdNaNIsRejected() {
        // Double.parseDouble("NaN") succeeds, and NaN < 0.0 and NaN > 1.0 are both false - so NaN
        // went through the parser and the config ctor, and the gate "idleShare > NaN" then
        // dispatched nothing all day in a run that looked healthy.
        assertThatThrownBy(() -> SimulationRunnerUtils.parseScenario(
                "concept=DRT_MODULAR,date=2025-06-10,maxIter=1,jspritIter=1,idleThreshold=NaN"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("idleThreshold");
        // the lower bound stays inclusive
        assertThat(SimulationRunnerUtils.parseScenario(
                "concept=DRT_MODULAR,date=2025-06-10,maxIter=1,jspritIter=1,idleThreshold=0.0")
                .getIdleThreshold()).isEqualTo(0.0);
    }

    @Test
    @DisplayName("carrier-module guard: married yes, shareduse no, MODULAR NO (double-delivery), lmd n/a")
    void carrierModuleGuard() {
        assertThat(SimulationRunnerUtils.runsCarrierModules(Scenario.DRT_BASELINE, true)).isTrue();
        assertThat(SimulationRunnerUtils.runsCarrierModules(Scenario.DRT_BASELINE, false)).isFalse();
        assertThat(SimulationRunnerUtils.runsCarrierModules(Scenario.DRT_SHAREDUSE, true)).isFalse();
        assertThat(SimulationRunnerUtils.runsCarrierModules(Scenario.DRT_MODULAR, true)).isFalse();
        assertThat(SimulationRunnerUtils.runsCarrierModules(Scenario.DRT_MODULAR, false)).isFalse();
    }

    // ---- Lausitz v2 B9: chiGateForm / depotLoading (spec 2026-11-17 section 4.13 SU-01, SU-03) ----

    private static final String SU = "concept=drt_shareduse,date=2025-05-13,studyArea=LAUSITZ_HOYERSWERDA,tag=t";

    @Test
    @DisplayName("chiGateForm/depotLoading: defaults legs/parallel, values carried (canonical), garbage rejected")
    void chiGateFormAndDepotLoadingKeys() {
        HAGRIDSimulationConfig def = SimulationRunnerUtils.parseScenario(SU);
        assertThat(def.getChiGateForm()).isEqualTo("legs");
        assertThat(def.getDepotLoading()).isEqualTo("parallel");
        HAGRIDSimulationConfig on = SimulationRunnerUtils.parseScenario(SU + ",chiGateForm=MARGINAL,depotLoading=Additive");
        assertThat(on.getChiGateForm()).isEqualTo("marginal");
        assertThat(on.getDepotLoading()).isEqualTo("additive");
        assertThatThrownBy(() -> SimulationRunnerUtils.parseScenario(SU + ",chiGateForm=sum"))
                .hasMessageContaining("chiGateForm");
        assertThatThrownBy(() -> SimulationRunnerUtils.parseScenario(SU + ",depotLoading=serial"))
                .hasMessageContaining("depotLoading");
    }

    @Test
    @DisplayName("chiGateForm/depotLoading act in drt_shareduse only: set on another concept they are rejected")
    void chiGateFormAndDepotLoadingRejectedOutsideSharedUse() {
        String baseline = "concept=drt_baseline,date=2025-05-13,maxIter=3";
        assertThatThrownBy(() -> SimulationRunnerUtils.parseScenario(baseline + ",chiGateForm=marginal"))
                .hasMessageContaining("chiGateForm");
        assertThatThrownBy(() -> SimulationRunnerUtils.parseScenario(baseline + ",depotLoading=additive"))
                .hasMessageContaining("depotLoading");
        assertThat(SimulationRunnerUtils.parseScenario(baseline + ",chiGateForm=legs,depotLoading=parallel")
                .getDepotLoading()).as("the default stays accepted, as for the other switches").isEqualTo("parallel");
    }

    @Test
    @DisplayName("chiGateForm/depotLoading: the runner hands both keys (and paxStopTimes) to SharedUseModule")
    void runnerHandsTheKeysToSharedUseModule() {
        var drtCfg = new org.matsim.contrib.drt.run.DrtConfigGroup();
        var on = SimulationRunnerUtils.sharedUseModule(drtCfg, SimulationRunnerUtils.parseScenario(
                SU + ",chiGateForm=marginal,depotLoading=additive,paxStopTimes=harmann"));
        assertThat(on.chiGateForm()).isEqualTo(hagrid.lausitz.shareduse.ChiGateForm.MARGINAL);
        assertThat(on.depotLoading()).isEqualTo(hagrid.lausitz.shareduse.DepotLoading.ADDITIVE);
        assertThat(on.paxStopTimes()).isEqualTo(hagrid.lausitz.drt.PaxStopTimes.HARMANN);
        var off = SimulationRunnerUtils.sharedUseModule(drtCfg, SimulationRunnerUtils.parseScenario(SU));
        assertThat(off.chiGateForm()).isEqualTo(hagrid.lausitz.shareduse.ChiGateForm.LEGS);
        assertThat(off.depotLoading()).isEqualTo(hagrid.lausitz.shareduse.DepotLoading.PARALLEL);
        assertThat(off.paxStopTimes()).isEqualTo(hagrid.lausitz.drt.PaxStopTimes.LEGACY);
    }

    @Test
    @DisplayName("chiGateForm/depotLoading: run_metadata.json records them")
    void chiGateFormAndDepotLoadingMetadata(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) throws Exception {
        String off = java.nio.file.Files.readString(hagrid.lausitz.simulation.RunMetadataWriter.write(
                SimulationRunnerUtils.parseScenario(SU), java.nio.file.Files.createDirectories(dir.resolve("off"))));
        assertThat(off).containsPattern("\"chi_gate_form\"\\s*:\\s*\"legs\"")
                .containsPattern("\"depot_loading\"\\s*:\\s*\"parallel\"");
        String on = java.nio.file.Files.readString(hagrid.lausitz.simulation.RunMetadataWriter.write(
                SimulationRunnerUtils.parseScenario(SU + ",chiGateForm=marginal,depotLoading=additive"),
                java.nio.file.Files.createDirectories(dir.resolve("on"))));
        assertThat(on).containsPattern("\"chi_gate_form\"\\s*:\\s*\"marginal\"")
                .containsPattern("\"depot_loading\"\\s*:\\s*\"additive\"");
    }
}
