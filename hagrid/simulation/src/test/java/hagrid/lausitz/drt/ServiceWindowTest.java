package hagrid.lausitz.drt;

import hagrid.core.simulation.HAGRIDSimulationConfig;
import hagrid.core.simulation.SimulationRunnerUtils;
import hagrid.lausitz.DeliveryDay;
import hagrid.lausitz.shareduse.SharedUse;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("ServiceWindow: drtRequestOpen / drtLastPickup")
class ServiceWindowTest {

    private static final String BASE = "concept=drt_baseline,date=2025-05-13,maxIter=3";
    private static final String V2 = ",drtRequestOpen=18000,drtLastPickup=82800";

    @Test
    @DisplayName("off (drtLastPickup default): exactly today's (0, 86400, 86400, 81000), no formula applied")
    void offIsTodayExactly() {
        HAGRIDSimulationConfig cfg = SimulationRunnerUtils.parseScenario(BASE);
        assertThat(cfg.getDrtRequestOpenS()).isEqualTo(0.0);
        assertThat(cfg.getDrtLastPickupS()).isEqualTo(86400.0);
        assertThat(ServiceWindow.of(cfg, 1234.0, 567.0)).isEqualTo(new ServiceWindow(0, 86400, 86400, 81000))
                .isSameAs(ServiceWindow.OFF);
        assertThat(ServiceWindow.OFF.homingStart()).isEqualTo(81000.0);
        assertThat(ServiceWindow.forRun(cfg)).as("nothing is read when off").isSameAs(ServiceWindow.OFF);
        assertThat(ServiceWindow.OFF.isOn()).isFalse();
    }

    @Test
    @DisplayName("on: vehicle service end = last pickup + journey bound + reserve; homingStart at 05:00/23:00 == 82800")
    void onFormula() {
        HAGRIDSimulationConfig cfg = SimulationRunnerUtils.parseScenario(BASE + V2);
        ServiceWindow w = ServiceWindow.of(cfg, 3000.0, 2500.0);
        assertThat(w).isEqualTo(new ServiceWindow(18000, 82800, 82800 + 3000 + 2500, 82800));
        assertThat(w.homingStart()).isEqualTo(82800.0);
        assertThat(w.isOn()).isTrue();
    }

    @Test
    @DisplayName("boundaries: 04:59 no / 05:00 yes; 22:59 and 23:00 yes / 23:01 no")
    void admitsBoundaries() {
        ServiceWindow w = ServiceWindow.of(ServiceWindow.V2_REQUEST_OPEN_S, ServiceWindow.V2_LAST_PICKUP_S, 3000, 2500);
        assertThat(w.admits(4 * 3600 + 59 * 60)).isFalse();
        assertThat(w.admits(5 * 3600)).isTrue();
        assertThat(w.admits(22 * 3600 + 59 * 60)).isTrue();
        assertThat(w.admits(23 * 3600)).isTrue();
        assertThat(w.admits(23 * 3600 + 60)).isFalse();
    }

    @Test
    @DisplayName("the parcel day 07:30-21:00 lies inside the v2 window (breaks when either window moves)")
    void parcelWindowInsideTheV2Window() {
        assertThat(ServiceWindow.V2_REQUEST_OPEN_S).isLessThanOrEqualTo(DeliveryDay.START_S);
        assertThat(ServiceWindow.V2_LAST_PICKUP_S).isGreaterThanOrEqualTo(DeliveryDay.END_S);
        assertThat(SharedUse.SUBMIT_FROM_S).isGreaterThanOrEqualTo(ServiceWindow.V2_REQUEST_OPEN_S);
        assertThat(SharedUse.WINDOW_END_S).isLessThanOrEqualTo(ServiceWindow.V2_LAST_PICKUP_S);
        // the v2 window passes the parcel check for the arms that carry parcels on the fleet
        SimulationRunnerUtils.parseScenario("concept=drt_sharedUse,date=2025-05-13,maxIter=3,tag=t" + V2);
        SimulationRunnerUtils.parseScenario("concept=drt_modular,date=2025-05-13,maxIter=3" + V2);
    }

    @Test
    @DisplayName("a window that cuts the parcel day is rejected for 1c/1d (accepted for the Baseline)")
    void windowCuttingTheParcelDayIsRejected() {
        String cut = ",drtRequestOpen=28800,drtLastPickup=82800";   // opens 08:00 > 07:30
        assertThatThrownBy(() -> SimulationRunnerUtils.parseScenario(
                "concept=drt_sharedUse,date=2025-05-13,maxIter=3,tag=t" + cut))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("delivery day");
        assertThatThrownBy(() -> SimulationRunnerUtils.parseScenario(
                "concept=drt_modular,date=2025-05-13,maxIter=3,drtLastPickup=72000"))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("delivery day");
        assertThat(SimulationRunnerUtils.parseScenario(BASE + cut).getDrtRequestOpenS()).isEqualTo(28800.0);
    }

    @Test
    @DisplayName("key checks: open < last <= 86400; an opening without a last pickup is rejected; non-DRT rejected")
    void keyChecks() {
        assertThatThrownBy(() -> SimulationRunnerUtils.parseScenario(BASE + ",drtRequestOpen=18000"))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("drtLastPickup");
        assertThatThrownBy(() -> SimulationRunnerUtils.parseScenario(BASE + ",drtRequestOpen=82800,drtLastPickup=82800"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> SimulationRunnerUtils.parseScenario(BASE + ",drtLastPickup=90000"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> SimulationRunnerUtils.parseScenario(BASE + ",drtLastPickup=NaN"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> SimulationRunnerUtils.parseScenario(
                "concept=lmd_baseline,date=2025-05-13,maxIter=3,drtLastPickup=82800"))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("drtLastPickup");
    }

    @Test
    @DisplayName("forRun with the window on reads the bounds the preprocessing wrote to the fingerprint")
    void forRunReadsTheFingerprint(@TempDir Path dir) throws Exception {
        System.setProperty("hagrid.pipeline.root", dir.toAbsolutePath().toString());
        try {
            HAGRIDSimulationConfig cfg = SimulationRunnerUtils.parseScenario(BASE + V2);
            Path fp = Path.of(cfg.getDrtInputsFingerprint());
            Files.createDirectories(fp.getParent());
            assertThatThrownBy(() -> ServiceWindow.forRun(cfg)).isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("PrepareLausitzDrtInputs");
            DrtInputsFingerprint.write(cfg, fp, new ServiceWindow.Bounds(3000.0, 2500.0));
            assertThat(ServiceWindow.forRun(cfg)).isEqualTo(new ServiceWindow(18000, 82800, 88300, 82800));
            assertThat(DrtInputsFingerprint.mismatches(cfg, fp)).as("derived values are not drift").isEmpty();
            // the v2-3 formula string is pinned; its travel-time label comes from V2_CONSERVATIVE
            java.util.Properties stored = new java.util.Properties();
            try (java.io.Reader r = Files.newBufferedReader(fp)) {
                stored.load(r);
            }
            assertThat(stored.getProperty("serviceWindow.formula"))
                    .isEqualTo("alpha=1.5;beta=1200.0;tick=1800;stop=60.0;margin=60.0;travelTime=qsimFreeFlow")
                    .endsWith("travelTime=" + ReturnReserveCalculator.V2_CONSERVATIVE.label());
        } finally {
            System.clearProperty("hagrid.pipeline.root");
        }
    }
}
