package hagrid.core.simulation;

import hagrid.lausitz.drt.DrtConfigComposer;
import hagrid.lausitz.drt.PaxStopTimesModule;
import hagrid.lausitz.drt.PersonTypeConstraintSetChooser;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.matsim.core.config.Config;
import org.matsim.core.config.ConfigUtils;
import org.matsim.core.controler.AbstractModule;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The runner glue of the passenger-side switches: what {@code runSimulation} adds after
 * {@code DrtConfigComposer.installModules} ({@link SimulationRunnerUtils#installPassengerSwitchModules}),
 * per arm. A run with the 'passenger' constraint set in the config but without the chooser module
 * would route passengers with the native chooser and silently drop the detour limit.
 */
@DisplayName("runSimulation glue: passenger switch modules per arm")
class PassengerSwitchModulesTest {

    private static final String BASE = "concept=drt_baseline,date=2025-05-13,maxIter=3";
    private static final String DETOUR = ",drtMaxDetourAlpha=2.0,drtMaxAbsoluteDetourS=900";

    private static List<AbstractModule> modules(String keys, boolean sharedUse) {
        HAGRIDSimulationConfig cfg = SimulationRunnerUtils.parseScenario(BASE + keys);
        Config config = ConfigUtils.createConfig();
        DrtConfigComposer.composeConfig(config, "a.shp", "f.xml", 1);
        DrtConfigComposer.applyPassengerDetourLimit(config, cfg.getDrtMaxDetourAlpha(),
                cfg.getDrtMaxAbsoluteDetourS(), cfg.getDrtMaxPickupDelayS());
        List<AbstractModule> added = new ArrayList<>();
        SimulationRunnerUtils.installPassengerSwitchModules(config, added::add, cfg, sharedUse);
        return added;
    }

    @Test
    @DisplayName("defaults: nothing added (byte-identical), Baseline/1d and 1c")
    void defaultsAddNothing() {
        assertThat(modules("", false)).isEmpty();
        assertThat(modules("", true)).isEmpty();
    }

    @Test
    @DisplayName("detour keys on: the chooser module is added in Baseline/1d and in 1c")
    void detourKeysAddChooserInEveryArm() {
        assertThat(modules(DETOUR, false)).singleElement().isInstanceOf(PersonTypeConstraintSetChooser.Module.class);
        assertThat(modules(DETOUR, true)).singleElement().isInstanceOf(PersonTypeConstraintSetChooser.Module.class);
        assertThat(modules(DETOUR + ",drtMaxPickupDelayS=0", true))
                .singleElement().isInstanceOf(PersonTypeConstraintSetChooser.Module.class);
    }

    @Test
    @DisplayName("drtLastPickup on: the service-window module is added in every arm; off adds nothing")
    void serviceWindowModuleInEveryArm() {
        String keys = ",drtRequestOpen=18000,drtLastPickup=82800";
        for (boolean sharedUse : new boolean[]{false, true}) {
            HAGRIDSimulationConfig cfg = SimulationRunnerUtils.parseScenario(BASE + keys);
            Config config = ConfigUtils.createConfig();
            DrtConfigComposer.composeConfig(config, "a.shp", "f.xml", 1);
            hagrid.lausitz.drt.ServiceWindow window = hagrid.lausitz.drt.ServiceWindow.of(cfg, 3000.0, 2500.0);
            List<AbstractModule> added = new ArrayList<>();
            SimulationRunnerUtils.installPassengerSwitchModules(config, added::add, cfg, sharedUse, window);
            assertThat(added).singleElement().isInstanceOf(hagrid.lausitz.drt.ServiceWindowModule.class);

            List<AbstractModule> off = new ArrayList<>();
            SimulationRunnerUtils.installPassengerSwitchModules(config, off::add,
                    SimulationRunnerUtils.parseScenario(BASE), sharedUse, hagrid.lausitz.drt.ServiceWindow.OFF);
            assertThat(off).isEmpty();
        }
    }

    @Test
    @DisplayName("drtStops=virtual: the stops module in Baseline/1d and 1c, after the chooser and before the window")
    void drtStopsVirtualInEveryArm() {
        String stops = ",drtStops=virtual,drtPaxMaxWalkM=500";
        for (boolean sharedUse : new boolean[]{false, true}) {
            assertThat(modules(stops, sharedUse)).singleElement()
                    .isInstanceOf(hagrid.lausitz.drt.stops.PersonTypeDrtRoutingModule.Module.class);
            assertThat(modules(stops + DETOUR, sharedUse)).extracting(m -> (Class) m.getClass())
                    .containsExactly(PersonTypeConstraintSetChooser.Module.class,
                            hagrid.lausitz.drt.stops.PersonTypeDrtRoutingModule.Module.class);

            String keys = stops + DETOUR + ",drtRequestOpen=18000,drtLastPickup=82800";
            HAGRIDSimulationConfig cfg = SimulationRunnerUtils.parseScenario(BASE + keys);
            Config config = ConfigUtils.createConfig();
            DrtConfigComposer.composeConfig(config, "a.shp", "f.xml", 1);
            DrtConfigComposer.applyPassengerDetourLimit(config, cfg.getDrtMaxDetourAlpha(),
                    cfg.getDrtMaxAbsoluteDetourS(), cfg.getDrtMaxPickupDelayS());
            List<AbstractModule> added = new ArrayList<>();
            SimulationRunnerUtils.installPassengerSwitchModules(config, added::add, cfg, sharedUse,
                    hagrid.lausitz.drt.ServiceWindow.of(cfg, 3000.0, 2500.0));
            assertThat(added).extracting(m -> (Class) m.getClass())
                    .containsExactly(PersonTypeConstraintSetChooser.Module.class,
                            hagrid.lausitz.drt.stops.PersonTypeDrtRoutingModule.Module.class,
                            hagrid.lausitz.drt.ServiceWindowModule.class);
        }
        assertThat(modules(",drtStops=door", false)).isEmpty();
        assertThat(modules(",drtStops=door", true)).isEmpty();
    }

    @Test
    @DisplayName("paxStopTimes=harmann: PaxStopTimesModule in Baseline/1d only (1c binds its own)")
    void paxStopTimesOutside1cOnly() {
        assertThat(modules(",paxStopTimes=harmann", false)).singleElement().isInstanceOf(PaxStopTimesModule.class);
        assertThat(modules(",paxStopTimes=harmann", true)).isEmpty();
        assertThat(modules(",paxStopTimes=harmann" + DETOUR, false)).hasSize(2);
    }
}
