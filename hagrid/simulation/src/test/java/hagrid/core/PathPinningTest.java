package hagrid.core;

import hagrid.core.util.StudyArea;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assumptions.assumeThat;

/**
 * Pins the resolved path of every public path accessor, for both study areas, as literal
 * strings (separators normalised to '/'). Written against the undivided {@code HagridPaths}
 * before the split into core root detection + {@code HannoverPaths} + {@code LausitzPaths}
 * (code-hygiene wave, handover point 4); the expected values must never change with it.
 */
@DisplayName("Path pinning: every accessor resolves to the same path before and after the split")
class PathPinningTest {

    private static final Path ROOT = Path.of("pinroot");
    private static final String RUN = "PIN_RUN";

    private static String s(Object path) {
        return path.toString().replace('\\', '/');
    }

    private static Map<String, Supplier<Object>> accessors(HagridPaths p) {
        Map<String, Supplier<Object>> m = new LinkedHashMap<>();
        // core: inputs
        m.put("inputBase", p::inputBase);
        m.put("inputRoot", p::inputRoot);
        m.put("demandDir", p::demandDir);
        m.put("demandDir(run)", () -> p.demandDir("BASECASE_13052025"));
        m.put("demandShapefile", () -> p.demandShapefile("BASECASE_13052025", "2025-05-13", "Tuesday"));
        m.put("hubsDir", p::hubsDir);
        m.put("hubDataFile", p::hubDataFile);
        m.put("shippingPointsDir", p::shippingPointsDir);
        m.put("parcelLockersFile", p::parcelLockersFile);
        m.put("networkInputDir", p::networkInputDir);
        m.put("networkFile", p::networkFile);
        m.put("vehicleInputDir", p::vehicleInputDir);
        m.put("vehicleTypesFile", p::vehicleTypesFile);
        m.put("configDir", p::configDir);
        m.put("jspritAlgorithmFile", p::jspritAlgorithmFile);
        // core: shared + run layout
        m.put("sharedDir", p::sharedDir);
        m.put("runDir", p::runDir);
        m.put("carrierDir", p::carrierDir);
        m.put("deliveryCarriersRouted", p::deliveryCarriersRouted);
        m.put("supplyCarriersRouted", p::supplyCarriersRouted);
        m.put("vehicleOutputDir", p::vehicleOutputDir);
        m.put("networkOutputDir", p::networkOutputDir);
        m.put("routingDir", p::routingDir);
        m.put("demandOutputDir", p::demandOutputDir);
        m.put("summaryDir", p::summaryDir);
        m.put("cacheDir", p::cacheDir);
        m.put("logDir", p::logDir);
        m.put("runnerLog", p::runnerLog);
        m.put("matsimRunDir-rel", () -> p.matsimOutputBase().relativize(p.matsimRunDir()));
        m.put("matsimRunDir(it)-rel", () -> p.matsimOutputBase().relativize(p.matsimRunDir(250, 100)));
        // Hannover-specific
        m.put("geodataDir", p::geodataDir);
        m.put("cargobikeNetworkFile", p::cargobikeNetworkFile);
        m.put("zoneShapefile", p::zoneShapefile);
        m.put("matsimConfigFile", p::matsimConfigFile);
        m.put("sharedZonesDir", p::sharedZonesDir);
        m.put("sharedNetworkChangeEvents", p::sharedNetworkChangeEvents);
        m.put("networkChangeEvents", p::networkChangeEvents);
        m.put("deliveryCarriersUnrouted", p::deliveryCarriersUnrouted);
        m.put("deliveryCarriersMerged", p::deliveryCarriersMerged);
        m.put("supplyCarriersUnrouted", p::supplyCarriersUnrouted);
        m.put("supplyCarriersSplitUnrouted", p::supplyCarriersSplitUnrouted);
        m.put("carrierPlansCombined", p::carrierPlansCombined);
        m.put("vehicleTypesOutput", p::vehicleTypesOutput);
        m.put("networkFiltered", p::networkFiltered);
        m.put("routingMetrics", p::routingMetrics);
        m.put("routingStatus", p::routingStatus);
        m.put("clusteringDir", p::clusteringDir);
        m.put("scenarioSummary", p::scenarioSummary);
        m.put("carrierRoutingCsv", p::carrierRoutingCsv);
        // Lausitz-specific
        m.put("jspritCacheDir", p::jspritCacheDir);
        m.put("lmdCarriersRouted", p::lmdCarriersRouted);
        m.put("drtServiceAreaShapefile", p::drtServiceAreaShapefile);
        m.put("lausitzNetworkRaw", p::lausitzNetworkRaw);
        m.put("passengerPlansRaw", p::passengerPlansRaw);
        m.put("lausitzBaseConfig", p::lausitzBaseConfig);
        m.put("lausitzTransitScheduleRaw", p::lausitzTransitScheduleRaw);
        m.put("lausitzTransitVehiclesRaw", p::lausitzTransitVehiclesRaw);
        m.put("lausitzVehicleTypes", p::lausitzVehicleTypes);
        m.put("lmdDepotCsv", p::lmdDepotCsv);
        m.put("lmdDemandShapefile", p::lmdDemandShapefile);
        m.put("lmdVehicleTypes", p::lmdVehicleTypes);
        m.put("drtNetworkClipped", p::drtNetworkClipped);
        m.put("passengerPlansClipped", p::passengerPlansClipped);
        m.put("drtFleetFile", p::drtFleetFile);
        m.put("drtInputsFingerprint", p::drtInputsFingerprint);
        m.put("drtStopsFile", p::drtStopsFile);
        m.put("drtStopCoverageReport", p::drtStopCoverageReport);
        m.put("railScheduleFiltered", p::railScheduleFiltered);
        m.put("railTransitVehiclesFiltered", p::railTransitVehiclesFiltered);
        return m;
    }

    private static Map<String, String> expected(String area) {
        String in = "pinroot/input/" + area + "/";
        String out = "pinroot/hagrid-output/";
        String run = out + RUN + "/";
        String pre = RUN + "_";
        Map<String, String> m = new LinkedHashMap<>();
        m.put("inputBase", "pinroot/input/" + area);
        m.put("inputRoot", "pinroot/input");
        m.put("demandDir", in + "demand");
        m.put("demandDir(run)", in + "demand/BASECASE_13052025");
        m.put("demandShapefile", in + "demand/BASECASE_13052025/hagrid_parcel_demand_2025-05-13_(Tuesday).shp");
        m.put("hubsDir", in + "hubs");
        m.put("hubDataFile", in + "hubs/KEP-hubs_v3.csv");
        m.put("shippingPointsDir", in + "hubs/standorte_von_paket.net/");
        m.put("parcelLockersFile", in + "hubs/standorte_von_dhl.de.csv");
        m.put("networkInputDir", in + "network");
        m.put("networkFile", in + "network/car_network_filtered_V2.xml.gz");
        m.put("vehicleInputDir", in + "vehicles");
        m.put("vehicleTypesFile", in + "vehicles/HAGRID_vehicleTypes2.0.xml");
        m.put("configDir", in + "config");
        m.put("jspritAlgorithmFile", in + "config/jsprit-algorithm.xml");
        m.put("sharedDir", out + "shared");
        m.put("runDir", out + RUN);
        m.put("carrierDir", run + "carriers");
        m.put("deliveryCarriersRouted", run + "carriers/" + pre + "delivery_carriers_routed.xml");
        m.put("supplyCarriersRouted", run + "carriers/" + pre + "supply_carriers_routed.xml");
        m.put("vehicleOutputDir", run + "vehicles");
        m.put("networkOutputDir", run + "network");
        m.put("routingDir", run + "routing");
        m.put("demandOutputDir", run + "demand");
        m.put("summaryDir", run + "summary");
        m.put("cacheDir", run + "cache");
        m.put("logDir", run + "logs");
        m.put("runnerLog", run + "logs/runner.log");
        m.put("matsimRunDir-rel", RUN);
        m.put("matsimRunDir(it)-rel", RUN + "_iter250_jsprit100");
        m.put("geodataDir", in + "geodata");
        m.put("cargobikeNetworkFile", out + "shared/cargobike_network.xml.gz");
        m.put("zoneShapefile", out + "shared/zones/RH_useful__zone.shp");
        m.put("matsimConfigFile", out + "shared/sim-config.xml");
        m.put("sharedZonesDir", out + "shared/zones");
        m.put("sharedNetworkChangeEvents", out + "shared/network_change_events.xml.gz");
        m.put("networkChangeEvents", out + "shared/network_change_events.xml.gz");
        m.put("deliveryCarriersUnrouted", run + "carriers/" + pre + "delivery_carriers_unrouted.xml");
        m.put("deliveryCarriersMerged", run + "carriers/" + pre + "delivery_carriers_merged.xml");
        m.put("supplyCarriersUnrouted", run + "carriers/" + pre + "supply_carriers_unrouted.xml");
        m.put("supplyCarriersSplitUnrouted", run + "carriers/" + pre + "supply_carriers_split_unrouted.xml");
        m.put("carrierPlansCombined", run + "carriers/" + pre + "carrier_plans_combined.xml");
        m.put("vehicleTypesOutput", run + "vehicles/" + pre + "vehicle_types.xml");
        m.put("networkFiltered", run + "network/" + pre + "network_filtered.xml.gz");
        m.put("routingMetrics", run + "routing/" + pre + "routing_metrics.csv");
        m.put("routingStatus", run + "routing/" + pre + "routing_status.csv");
        m.put("clusteringDir", run + "demand/clustering");
        m.put("scenarioSummary", run + "summary/" + pre + "scenario_summary.txt");
        m.put("carrierRoutingCsv", run + "summary/" + pre + "carrier_routing_detail.csv");
        m.put("jspritCacheDir", out + "shared/jsprit-cache");
        m.put("lmdCarriersRouted", run + "carriers/" + pre + "lmd_carriers_routed.xml");
        m.put("drtServiceAreaShapefile", in + "drt/drt-service-area.shp");
        m.put("lausitzNetworkRaw", in + "network/lausitz-network.xml.gz");
        m.put("passengerPlansRaw", in + "population/lausitz-100pct.plans.xml.gz");
        m.put("lausitzBaseConfig", in + "config/lausitz-v2024.2-100pct.config.xml");
        m.put("lausitzTransitScheduleRaw", in + "transit/lausitz-transitSchedule.xml.gz");
        m.put("lausitzTransitVehiclesRaw", in + "transit/lausitz-transitVehicles.xml.gz");
        m.put("lausitzVehicleTypes", in + "vehicles/lausitz-vehicle-types.xml");
        m.put("lmdDepotCsv", in + "hubs/lmd-depots.csv");
        m.put("lmdDemandShapefile", in + "demand/hagrid_parcel_demand_2025-05-13_(Tuesday).shp");
        m.put("lmdVehicleTypes", in + "vehicles/lmd-vehicle-types.xml");
        m.put("drtNetworkClipped", run + pre + "drt_network.xml.gz");
        m.put("passengerPlansClipped", run + pre + "drt_population.xml.gz");
        m.put("drtFleetFile", run + pre + "drt_fleet.xml.gz");
        m.put("drtInputsFingerprint", run + pre + "drt_inputs.properties");
        m.put("drtStopsFile", run + pre + "drt-stops.xml");
        m.put("drtStopCoverageReport", run + pre + "drt_stop_coverage.csv");
        m.put("railScheduleFiltered", run + pre + "rail-transitSchedule.xml.gz");
        m.put("railTransitVehiclesFiltered", run + pre + "rail-transitVehicles.xml.gz");
        return m;
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(StudyArea.class)
    @DisplayName("every accessor resolves to its pinned literal path")
    void everyAccessorIsPinned(StudyArea area) {
        HagridPaths p = new HagridPaths(ROOT, area);
        p.initializeRun(RUN);
        Map<String, String> want = expected(area.folder());
        Map<String, Supplier<Object>> have = accessors(p);
        assertThat(have.keySet()).containsExactlyElementsOf(want.keySet());
        Map<String, String> got = new LinkedHashMap<>();
        have.forEach((k, v) -> got.put(k, s(v.get())));
        assertThat(got).containsExactlyEntriesOf(want);
    }

    @Test
    @DisplayName("MATSim output base is <root>/hagrid-matsim-output, absolute and normalised (no override set)")
    void matsimOutputBaseIsPinned() {
        assumeThat(System.getProperty(HagridPaths.OUTPUT_ROOT_PROPERTY)).isNull();
        assumeThat(System.getenv(HagridPaths.OUTPUT_ROOT_ENV)).isNull();
        HagridPaths p = new HagridPaths(ROOT, StudyArea.LAUSITZ_HOYERSWERDA);
        assertThat(p.matsimOutputBase())
                .isEqualTo(Path.of("").toAbsolutePath().resolve("pinroot").resolve("hagrid-matsim-output").normalize());
    }
}
