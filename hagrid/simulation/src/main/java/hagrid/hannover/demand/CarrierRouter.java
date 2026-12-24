package hagrid.hannover.demand;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
 

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
 
import org.matsim.api.core.v01.Scenario;
import org.matsim.api.core.v01.network.Network;
import org.matsim.core.router.DijkstraFactory;
import org.matsim.core.router.costcalculators.OnlyTimeDependentTravelDisutility;
import org.matsim.core.router.util.LeastCostPathCalculator;
 
import org.matsim.freight.carriers.CarrierPlanWriter;
import org.matsim.freight.carriers.CarrierVehicleTypes;
import org.matsim.freight.carriers.Carriers;
import org.matsim.freight.carriers.jsprit.NetworkBasedTransportCosts;

import com.google.inject.Inject;
 

import hagrid.hannover.HannoverPaths;
import hagrid.core.HagridConfig;
import hagrid.core.util.HAGRIDUtils;
import hagrid.core.routing.PlanningTransportCosts;
import hagrid.core.routing.ModeNetworks;
import hagrid.core.routing.ThreadingType;
import hagrid.core.routing.CarrierRoutingMetrics;
import hagrid.core.routing.CarrierRoutingStatusLogger;
import java.util.Collection;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * The CarrierRouter class is responsible for routing both delivery and supply
 * carriers.
 * It retrieves the necessary elements from the scenario and performs the
 * routing using the specified threading type.
 */
// @Singleton
public class CarrierRouter implements Runnable {

    private ThreadingType threadingType = ThreadingType.FIXED_THREAD_POOL;

    private static final Logger LOGGER = LogManager.getLogger(CarrierRouter.class);


    @Inject
    private Scenario scenario;

    @Inject
    private HagridConfig hagridConfig;

    public void setThreadingType(ThreadingType threadingType) {
        this.threadingType = threadingType;
    }

    /**
     * Executes the routing process for both delivery and supply carriers.
     * It retrieves the necessary elements from the scenario and performs the
     * routing using the specified threading type.
     */
    @Override
    public void run() {
        try {
            LOGGER.info("Starting routing process for carriers with threading type: {}.", threadingType);

            // Retrieve existing delivery carriers from the scenario
            Carriers carriers = HAGRIDUtils.getScenarioElementAs("carriers", scenario);
            LOGGER.info("Retrieved {} delivery carriers from the scenario.", carriers.getCarriers().size());

            // Retrieve existing supply carriers from the scenario
            Carriers supplyCarriers = HAGRIDUtils.getScenarioElementAs("supply", scenario);
            LOGGER.info("Retrieved {} supply carriers from the scenario.", supplyCarriers.getCarriers().size());

            // Retrieve car filtered network from the scenario
            Network carFilteredNetwork = HAGRIDUtils.getScenarioElementAs("carFilteredNetwork", scenario);
            LOGGER.info("Retrieved {} links from the carFilteredNetwork.", carFilteredNetwork.getLinks().size());

            // Retrieve car filtered network from the scenario
            CarrierVehicleTypes vehicleTypes = HAGRIDUtils.getScenarioElementAs("carrierVehicleTypes", scenario);
            LOGGER.info("Retrieved {} carrier vehicles types.", vehicleTypes.getVehicleTypes().size());

            // Initialize the router with the specified threading type and live status CSV logger
            Path statusCsv = Path.of(new HannoverPaths(hagridConfig.io()).routingStatus());
            CarrierRoutingStatusLogger statusLogger = new CarrierRoutingStatusLogger(statusCsv);
            Router router = new Router(threadingType, statusLogger, hagridConfig, vehicleTypes);

            if (hagridConfig.cargoBike().enabled()) {
                router.routeDeliveryAndSupply(carriers, supplyCarriers, ModeNetworks.from(scenario));
                if (scenario.getScenarioElement("bikeRoutingMetrics") != null) {
                    Collection<CarrierRoutingMetrics> bikeMetrics = HAGRIDUtils.getScenarioElementAs(
                            "bikeRoutingMetrics", scenario);
                    router.getMetrics().addAll(bikeMetrics);
                }
            } else {
                for (var group : java.util.List.of(carriers, supplyCarriers)) {
                    for (var carrier : group.getCarriers().values()) {
                        if (!"car".equals(ModeNetworks.modeOf(carrier))) {
                            throw new IllegalArgumentException(
                                    "Missing cargobike network for " + carrier.getId());
                        }
                    }
                }
                var costs = createNetworkCosts(carFilteredNetwork, vehicleTypes);
                router.routeDeliveryAndSupply(carriers, supplyCarriers, costs, carFilteredNetwork);
            }

            // Write the routed plans to XML files.
            Files.createDirectories(hagridConfig.io().carrierDir());

            new CarrierPlanWriter(carriers).write(hagridConfig.io().deliveryCarriersRouted());
            LOGGER.info("Written: {}", hagridConfig.io().deliveryCarriersRouted());
            new CarrierPlanWriter(supplyCarriers).write(hagridConfig.io().supplyCarriersRouted());
            LOGGER.info("Written: {}", hagridConfig.io().supplyCarriersRouted());

            // Export per-carrier routing metrics CSV (summary at the end)
            writeMetricsCsv(router.getMetrics(), Path.of(new HannoverPaths(hagridConfig.io()).routingMetrics()));

            LOGGER.info("Routing process for carriers completed successfully.");
        } catch (Exception e) {
            throw new IllegalStateException("Carrier routing failed: " + e.getMessage(), e);
        }
    }

    public static PlanningTransportCosts createNetworkCosts(Network network, CarrierVehicleTypes vehicleTypes) {
        return PlanningTransportCosts.create(network, vehicleTypes);
    }

    /** Choose the fastest road path for the short morning shift, retaining the fleet's monetary costs. */
    static PlanningTransportCosts createTransferCosts(Network network, CarrierVehicleTypes types) {
        int slice = PlanningTransportCosts.planningTimeSlice(network);
        var delegate = NetworkBasedTransportCosts.Builder.newInstance(network, types.getVehicleTypes().values())
                .setTimeSliceWidth(slice)
                .setTravelTime((link, time, person, vehicle) -> {
                    double speed = Math.min(link.getFreespeed(time), vehicle.getType().getMaximumVelocity());
                    // QSim advances vehicles in one-second steps.
                    return Math.floor(link.getLength() / speed) + 1;
                })
                .setThreadSafeLeastCostPathCalculatorFactory((net, disutility, travelTime) -> {
                    var fastest = new DijkstraFactory().createPathCalculator(net,
                            new OnlyTimeDependentTravelDisutility(travelTime), travelTime);
                    return (from, to, start, person, vehicle) -> {
                        var path = fastest.calcLeastCostPath(from, to, start, person, vehicle);
                        if (path == null) {
                            return null;
                        }
                        double cost = 0;
                        double time = start;
                        for (var link : path.links) {
                            cost += disutility.getLinkTravelDisutility(link, time, person, vehicle);
                            time += travelTime.getLinkTravelTime(link, time, person, vehicle);
                        }
                        return new LeastCostPathCalculator.Path(path.nodes, path.links, path.travelTime, cost);
                    };
                })
                .build();
        return new PlanningTransportCosts(delegate, slice, false);
    }

    private void writeMetricsCsv(Collection<CarrierRoutingMetrics> metrics, Path csvPath) throws IOException {
        Files.createDirectories(csvPath.getParent());
        // Header
        String header = String.join(",",
                "carrierId","provider","services","shipments","totalCapacityDemand","b2bParcels","b2cParcels",
                "sizeClass","threadingType","carrierType","jspritSeconds","routeSeconds","totalSeconds") + System.lineSeparator();
        Files.writeString(csvPath, header, StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING);
        // Rows
        for (CarrierRoutingMetrics m : metrics) {
            String row = String.join(",",
                    escape(m.carrierId),
                    escape(m.provider),
                    Integer.toString(m.services),
                    Integer.toString(m.shipments),
                    Integer.toString(m.totalCapacityDemand),
                    Integer.toString(m.b2bParcels),
                    Integer.toString(m.b2cParcels),
                    m.sizeClass,
                    m.threadingType,
                    m.carrierType,
                    String.format(java.util.Locale.ROOT, "%.3f", m.jspritSeconds),
                    String.format(java.util.Locale.ROOT, "%.3f", m.routeSeconds),
                    String.format(java.util.Locale.ROOT, "%.3f", m.totalSeconds)
            ) + System.lineSeparator();
            Files.writeString(csvPath, row, StandardCharsets.UTF_8, StandardOpenOption.APPEND);
        }
        LOGGER.info("Wrote carrier routing metrics CSV: {} ({} rows)", csvPath.toAbsolutePath(), metrics.size());
    }

    private static String escape(String v) {
        if (v == null) return "";
        String needsQuote = ",\n\r\"";
        boolean quote = v.chars().anyMatch(c -> needsQuote.indexOf(c) >= 0);
        String s = v.replace("\"", "\"\"");
        return quote ? ("\"" + s + "\"") : s;
    }
}
