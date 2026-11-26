package hagrid.lausitz.drt;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.matsim.api.core.v01.TransportMode;
import org.matsim.contrib.drt.optimizer.rebalancing.mincostflow.MinCostFlowRebalancingStrategyParams;
import org.matsim.contrib.drt.run.DrtConfigGroup;
import org.matsim.contrib.drt.run.MultiModeDrtConfigGroup;
import org.matsim.contrib.dvrp.run.DvrpConfigGroup;
import org.matsim.core.config.Config;
import org.matsim.core.config.ConfigUtils;
import org.matsim.core.controler.Controler;
import hagrid.lausitz.drt.fare.DrtFareSettings;

import java.util.Arrays;

import static org.assertj.core.api.Assertions.*;

@DisplayName("DrtConfigComposer")
class DrtConfigComposerTest {

    @Test
    @DisplayName("composes a single full-simulation, service-area DRT mode")
    void composesDrtMode() {
        Config config = ConfigUtils.createConfig();
        DrtConfigComposer.composeConfig(config, "input/drt/drt-service-area.shp", "out/fleet.xml", 12);

        MultiModeDrtConfigGroup multi = MultiModeDrtConfigGroup.get(config);
        assertThat(multi.getModalElements()).hasSize(1);
        DrtConfigGroup drt = multi.getModalElements().iterator().next();
        assertThat(drt.getMode()).isEqualTo(TransportMode.drt);
        assertThat(drt.getSimulationType()).isEqualTo(DrtConfigGroup.SimulationType.fullSimulation);
        assertThat(drt.getOperationalScheme()).isEqualTo(DrtConfigGroup.OperationalScheme.serviceAreaBased);
        assertThat(drt.getStopDuration()).isEqualTo(60.0);
        assertThat(drt.getDrtServiceAreaShapeFile()).isEqualTo("input/drt/drt-service-area.shp");
        assertThat(drt.getVehiclesFile()).isEqualTo("out/fleet.xml");
    }

    @Test
    @DisplayName("sets the DRT thread count from the argument, not the machine's core count")
    void composeSetsNumberOfThreads() {
        Config config = ConfigUtils.createConfig();
        DrtConfigComposer.composeConfig(config, "a.shp", "f.xml", 5);
        DrtConfigGroup drt = MultiModeDrtConfigGroup.get(config).getModalElements().iterator().next();
        assertThat(drt.getNumberOfThreads()).isEqualTo(5);
    }

    @Test
    @DisplayName("registers dvrp network mode = drt")
    void dvrpNetworkMode() {
        Config config = ConfigUtils.createConfig();
        DrtConfigComposer.composeConfig(config, "a.shp", "f.xml", 12);
        assertThat(DvrpConfigGroup.get(config).getNetworkModes()).containsExactly(TransportMode.drt);
    }

    @Test
    @DisplayName("adds drt to subtour mode choice")
    void drtInModeChoice() {
        Config config = ConfigUtils.createConfig();
        DrtConfigComposer.composeConfig(config, "a.shp", "f.xml", 12);
        assertThat(Arrays.asList(config.subtourModeChoice().getModes())).contains(TransportMode.drt);
    }

    @Test
    @DisplayName("does NOT configure PT intermodality (DRT-only)")
    void noIntermodality() {
        Config config = ConfigUtils.createConfig();
        DrtConfigComposer.composeConfig(config, "a.shp", "f.xml", 12);
        // SwissRailRaptor module must not have been added with intermodal access/egress
        assertThat(config.getModules()).doesNotContainKey("swissRailRaptor");
    }

    @Test
    @DisplayName("registers drt leg-mode scoring params so CharyparNagel can score DRT legs")
    void drtLegModeScoringParams() {
        Config config = ConfigUtils.createConfig();
        DrtConfigComposer.composeConfig(config, "a.shp", "f.xml", 12);
        assertThat(config.scoring().getModes())
                .as("drt leg mode must have a ModeParams entry after composeConfig")
                .containsKey(TransportMode.drt);
    }

    @Test
    @DisplayName("the drt ASC is copied from the pt ASC and drt gets no marginal utility of travelling")
    void drtAscEqualsPtAsc() {
        Config config = ConfigUtils.createConfig();
        // A value != 0: with the default pt ASC of 0.0 a composer that never copied it would
        // still leave drt at its own default of 0.0 and pass.
        config.scoring().getModes().get(TransportMode.pt).setConstant(-1.3);
        DrtConfigComposer.composeConfig(config, "a.shp", "f.xml", 12);

        var drtParams = config.scoring().getModes().get(TransportMode.drt);
        assertThat(drtParams.getConstant())
                .as("drt ASC must equal the pt ASC of the base config").isEqualTo(-1.3);
        assertThat(drtParams.getMarginalUtilityOfTraveling() == 0.0)
                .as("drt marginalUtilityOfTraveling is 0 (composer writes -0.0), got %s",
                        drtParams.getMarginalUtilityOfTraveling())
                .isTrue();
    }

    @Test
    @DisplayName("installModules: with fares composed and pt scoring present the PtAndDrtFareModule is installed")
    void fareModuleInstalledWhenFaresComposed() {
        Config config = ConfigUtils.createConfig();
        DrtConfigComposer.composeConfig(config, "a.shp", "f.xml", 12);
        org.matsim.contrib.vsp.pt.fare.PtFareConfigGroup ptFare = ConfigUtils.addOrGetModule(
                config, org.matsim.contrib.vsp.pt.fare.PtFareConfigGroup.class);
        org.matsim.contrib.vsp.pt.fare.FareZoneBasedPtFareParams zone =
                new org.matsim.contrib.vsp.pt.fare.FareZoneBasedPtFareParams();
        zone.setTransactionPartner("test zone");
        zone.setDescription("test zone");
        zone.setOrder(1);
        zone.setFareZoneShp("zone.shp");
        ptFare.addParameterSet(zone);

        org.matsim.core.controler.Controler controler = new org.matsim.core.controler.Controler(
                org.matsim.core.scenario.ScenarioUtils.createScenario(config));
        try (hagrid.core.util.LogCapture log = hagrid.core.util.LogCapture.of(DrtConfigComposer.class)) {
            DrtConfigComposer.installModules(controler);
            assertThat(log.infos()).anyMatch(m -> m.contains("PtAndDrtFareModule installed"));
            assertThat(log.warnings()).noneMatch(m -> m.contains("PtAndDrtFareModule NOT installed"));
        }
    }

    @Test
    @DisplayName("installModules: without composed fares the PtAndDrtFareModule is skipped, and that is warned")
    void fareModuleSkippedWithoutFaresIsWarned() {
        Config config = ConfigUtils.createConfig();
        DrtConfigComposer.composeConfig(config, "a.shp", "f.xml", 12);

        org.matsim.core.controler.Controler controler = new org.matsim.core.controler.Controler(
                org.matsim.core.scenario.ScenarioUtils.createScenario(config));
        try (hagrid.core.util.LogCapture log = hagrid.core.util.LogCapture.of(DrtConfigComposer.class)) {
            DrtConfigComposer.installModules(controler);
            assertThat(log.warnings()).anyMatch(m -> m.contains("PtAndDrtFareModule NOT installed")
                    && m.contains("faresComposed=false") && m.contains("ptScoringParams=true"));
            assertThat(log.infos()).noneMatch(m -> m.contains("PtAndDrtFareModule installed"));
        }
    }

    // ---- Lausitz v2 B2: drtAscOffset, drtFare, parcelFareExempt (spec 2026-11-17 section 4.2)

    @Test
    @DisplayName("drtAscOffset: drt ASC = pt ASC + offset, pt ASC unchanged; 0 leaves the config untouched")
    void ascOffsetAddsToPtAsc() {
        Config shifted = ConfigUtils.createConfig();
        shifted.scoring().getModes().get(TransportMode.pt).setConstant(-1.3);
        DrtConfigComposer.composeConfig(shifted, "a.shp", "f.xml", 12);
        DrtConfigComposer.applyDrtAscOffset(shifted, -2.0);
        assertThat(shifted.scoring().getModes().get(TransportMode.drt).getConstant()).isEqualTo(-1.3 + -2.0);
        assertThat(shifted.scoring().getModes().get(TransportMode.pt).getConstant())
                .as("the pt ASC itself must not move").isEqualTo(-1.3);

        Config zero = ConfigUtils.createConfig();
        zero.scoring().getModes().get(TransportMode.pt).setConstant(-1.3);
        DrtConfigComposer.composeConfig(zero, "a.shp", "f.xml", 12);
        DrtConfigComposer.applyDrtAscOffset(zero, 0.0);
        assertThat(zero.scoring().getModes().get(TransportMode.drt).getConstant()).isEqualTo(-1.3);

        Config notComposed = ConfigUtils.createConfig();   // no drt scoring params to offset into
        assertThatThrownBy(() -> DrtConfigComposer.applyDrtAscOffset(notComposed, -1.0))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("drtAscOffset")
                .hasMessageContaining("drt scoring params");
        assertThatCode(() -> DrtConfigComposer.applyDrtAscOffset(notComposed, 0.0)).doesNotThrowAnyException();
    }

    private static Config fareConfig() {
        Config config = ConfigUtils.createConfig();
        DrtConfigComposer.composeConfig(config, "a.shp", "f.xml", 12);
        org.matsim.contrib.vsp.pt.fare.PtFareConfigGroup ptFare = ConfigUtils.addOrGetModule(
                config, org.matsim.contrib.vsp.pt.fare.PtFareConfigGroup.class);
        org.matsim.contrib.vsp.pt.fare.FareZoneBasedPtFareParams zone =
                new org.matsim.contrib.vsp.pt.fare.FareZoneBasedPtFareParams();
        zone.setTransactionPartner("test zone");
        zone.setDescription("test zone");
        zone.setOrder(1);
        zone.setFareZoneShp("zone.shp");   // ShpOptions reads lazily: never opened here
        ptFare.addParameterSet(zone);
        return config;
    }

    /**
     * The production fare path {@code installFares} with its overriding modules collected in order
     * (as Controler.addOverridingModule chains them) on top of an EventsManager, and the
     * PtFareHandler plus the event-handler set a MATSim injector resolves from exactly those.
     */
    private record Installed(java.util.List<org.matsim.core.controler.AbstractModule> modules,
                             Object handler, java.util.Set<org.matsim.core.events.handler.EventHandler> eventHandlers) {
    }

    private static Installed install(DrtFareSettings settings) {
        Config config = fareConfig();
        java.util.List<org.matsim.core.controler.AbstractModule> added = new java.util.ArrayList<>();
        DrtConfigComposer.installFares(config, added::add, settings);
        org.matsim.core.controler.AbstractModule chain = new org.matsim.core.controler.AbstractModule() {
            @Override
            public void install() {
                bind(org.matsim.core.api.experimental.events.EventsManager.class)
                        .toInstance(org.matsim.core.events.EventsUtils.createEventsManager());
            }
        };
        for (org.matsim.core.controler.AbstractModule m : added) {
            chain = org.matsim.core.controler.AbstractModule.override(java.util.List.of(chain), m);
        }
        com.google.inject.Injector injector = org.matsim.core.controler.Injector.createInjector(config, chain);
        return new Installed(added, injector.getInstance(org.matsim.contrib.vsp.pt.fare.PtFareHandler.class),
                injector.getInstance(com.google.inject.Key.get(
                        new com.google.inject.TypeLiteral<java.util.Set<org.matsim.core.events.handler.EventHandler>>() {
                        })));
    }

    private static Object boundFareHandler(DrtFareSettings settings) {
        return install(settings).handler();
    }

    @Test
    @DisplayName("drtFare=pt, parcelFareExempt=false: no override, the native ChainedPtAndDrtFareHandler stays bound")
    void nativeBindingWhenFarePtAndNotExempt() {
        DrtFareSettings nat = DrtFareSettings.NATIVE;
        assertThat(nat.isNative()).isTrue();
        assertThat(DrtConfigComposer.fareOverride(nat)).isEmpty();
        Installed installed = install(nat);
        assertThat(installed.modules()).as("PtAndDrtFareModule only, nothing on top").singleElement()
                .isExactlyInstanceOf(org.matsim.drt.PtAndDrtFareModule.class);
        assertThat(installed.handler()).isExactlyInstanceOf(org.matsim.drt.ChainedPtAndDrtFareHandler.class);
        assertThat(installed.eventHandlers()).filteredOn(h -> h instanceof org.matsim.contrib.vsp.pt.fare.PtFareHandler)
                .singleElement().isExactlyInstanceOf(org.matsim.drt.ChainedPtAndDrtFareHandler.class);
        // the surcharge value alone does not leave the native binding (it only acts with B)
        assertThat(DrtConfigComposer.fareOverride(
                new DrtFareSettings(DrtFareSettings.Tariff.PT, 2.0, false))).isEmpty();

        // the production entry adds the fare module and nothing on top
        Controler controler = new Controler(org.matsim.core.scenario.ScenarioUtils.createScenario(fareConfig()));
        try (hagrid.core.util.LogCapture log = hagrid.core.util.LogCapture.of(DrtConfigComposer.class)) {
            assertThat(DrtConfigComposer.installFares(controler, nat)).as("override added").isFalse();
            assertThat(log.infos()).anyMatch(m -> m.contains("PtAndDrtFareModule installed"));
            assertThat(log.infos()).noneMatch(m -> m.contains("fare handler"));
        }
    }

    @Test
    @DisplayName("drtFare A/B or parcelFareExempt: the override binds the matching handler")
    void overrideBindsHandlerPerSetting() {
        assertThat(boundFareHandler(new DrtFareSettings(DrtFareSettings.Tariff.A, 1.0, false)))
                .isExactlyInstanceOf(hagrid.lausitz.drt.fare.DrtFareAHandler.class);
        assertThat(boundFareHandler(new DrtFareSettings(DrtFareSettings.Tariff.B, 1.0, true)))
                .isExactlyInstanceOf(hagrid.lausitz.drt.fare.DrtFareBHandler.class);
        assertThat(boundFareHandler(new DrtFareSettings(DrtFareSettings.Tariff.PT, 1.0, true)))
                .isExactlyInstanceOf(hagrid.lausitz.drt.fare.PtFareParcelExemptHandler.class);
        // the replaced handler is the one that receives the events (the fare module's event-handler
        // binding points at the PtFareHandler key), and the native one is not registered as well
        assertThat(install(new DrtFareSettings(DrtFareSettings.Tariff.A, 1.0, false)).eventHandlers())
                .filteredOn(h -> h instanceof org.matsim.contrib.vsp.pt.fare.PtFareHandler)
                .singleElement().isExactlyInstanceOf(hagrid.lausitz.drt.fare.DrtFareAHandler.class);

        Controler controler = new Controler(org.matsim.core.scenario.ScenarioUtils.createScenario(fareConfig()));
        try (hagrid.core.util.LogCapture log = hagrid.core.util.LogCapture.of(DrtConfigComposer.class)) {
            assertThat(DrtConfigComposer.installFares(controler,
                    new DrtFareSettings(DrtFareSettings.Tariff.A, 1.0, true))).as("override added").isTrue();
            assertThat(log.infos()).anyMatch(m -> m.contains("fare handler") && m.contains("DrtFareAHandler")
                    && m.contains("parcelFareExempt=true"));
        }
    }

    @Test
    @DisplayName("drtFare A/B or parcelFareExempt without the PtAndDrtFareModule: IllegalStateException")
    void nonNativeFareWithoutFareModuleThrows() {
        Config config = ConfigUtils.createConfig();
        DrtConfigComposer.composeConfig(config, "a.shp", "f.xml", 12);   // no ptFare group
        Controler controler = new Controler(org.matsim.core.scenario.ScenarioUtils.createScenario(config));
        assertThatThrownBy(() -> DrtConfigComposer.installModules(controler,
                new DrtFareSettings(DrtFareSettings.Tariff.PT, 1.0, true)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("PtAndDrtFareModule");
        Controler other = new Controler(org.matsim.core.scenario.ScenarioUtils.createScenario(config));
        assertThatCode(() -> DrtConfigComposer.installModules(other, DrtFareSettings.NATIVE))
                .doesNotThrowAnyException();
    }

    @Test
    @DisplayName("configures demand-based MinCostFlow rebalancing with a square-grid zone system")
    void rebalancingAndZones() {
        Config config = ConfigUtils.createConfig();
        DrtConfigComposer.composeConfig(config, "a.shp", "f.xml", 12);
        DrtConfigGroup drt = MultiModeDrtConfigGroup.get(config).getModalElements().iterator().next();

        var rebal = drt.getRebalancingParams();
        assertThat(rebal).isPresent();
        assertThat(rebal.get().getInterval()).isEqualTo(1800);

        var strategy = rebal.get().getRebalancingStrategyParams();
        assertThat(strategy).isInstanceOf(MinCostFlowRebalancingStrategyParams.class);
        var mcf = (MinCostFlowRebalancingStrategyParams) strategy;
        assertThat(mcf.getRebalancingTargetCalculatorType())
                .isEqualTo(MinCostFlowRebalancingStrategyParams.RebalancingTargetCalculatorType.EstimatedDemand);
        assertThat(mcf.getZonalDemandEstimatorType())
                .isEqualTo(MinCostFlowRebalancingStrategyParams.ZonalDemandEstimatorType.PreviousIterationDemand);
        assertThat(mcf.getDemandEstimationPeriod()).isEqualTo(1800);

        // matsim 2025.0: the zone system + target-link selection live on RebalancingParams
        // (were a DrtZoneSystemParams param set on the DRT group in PR3552).
        assertThat(rebal.get().getTargetLinkSelection())
                .isEqualTo(org.matsim.contrib.drt.optimizer.rebalancing.RebalancingParams.TargetLinkSelection.mostCentral);
        assertThat(rebal.get().getZoneSystemParams())
                .isInstanceOf(org.matsim.contrib.common.zones.systems.grid.square.SquareGridZoneSystemParams.class);
        assertThat(((org.matsim.contrib.common.zones.systems.grid.square.SquareGridZoneSystemParams)
                rebal.get().getZoneSystemParams()).getCellSize()).isEqualTo(2000.0);
    }

    @Test
    @DisplayName("a config that already carries a DRT mode is kept as is, and the skip is logged")
    void preexistingDrtModeIsKeptAndWarned() {
        Config config = ConfigUtils.createConfig();
        MultiModeDrtConfigGroup multi = ConfigUtils.addOrGetModule(config, MultiModeDrtConfigGroup.class);
        DrtConfigGroup pre = new DrtConfigGroup();
        pre.setMode(TransportMode.drt);
        pre.setStopDuration(30.0);
        pre.addOrGetDrtOptimizationConstraintsParams();
        multi.addParameterSet(pre);

        try (hagrid.core.util.LogCapture log = hagrid.core.util.LogCapture.of(DrtConfigComposer.class)) {
            DrtConfigComposer.composeConfig(config, "a.shp", "f.xml", 12);
            // the whole HAGRID composition (service area, fleet file, maxWaitTime,
            // rebalancing) is skipped here -- that must be visible in the log
            assertThat(log.warnings()).anyMatch(m -> m.contains("SKIPPED") && m.contains("drt"));
        }
        // behaviour unchanged: the pre-existing group is used, nothing of ours is written into it
        assertThat(multi.getModalElements()).hasSize(1);
        DrtConfigGroup drt = multi.getModalElements().iterator().next();
        assertThat(drt.getStopDuration()).isEqualTo(30.0);
        assertThat(drt.getVehiclesFile()).isNull();
    }

    @Test
    @DisplayName("the normal path (no DRT mode yet) composes without that warning")
    void normalPathIsQuiet() {
        Config config = ConfigUtils.createConfig();
        try (hagrid.core.util.LogCapture log = hagrid.core.util.LogCapture.of(DrtConfigComposer.class)) {
            DrtConfigComposer.composeConfig(config, "a.shp", "f.xml", 12);
            assertThat(log.warnings()).noneMatch(m -> m.contains("SKIPPED"));
        }
    }
}
