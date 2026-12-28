package hagrid.hannover.demand;

import com.google.inject.Inject;
import hagrid.hannover.HannoverPaths;
import hagrid.core.HagridConfig;
import hagrid.core.WhiteLabelStage;
import hagrid.core.util.Hub;
import hagrid.core.util.HAGRIDUtils;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.Scenario;
import org.matsim.api.core.v01.network.Link;
import org.matsim.api.core.v01.network.Network;
import org.matsim.freight.carriers.*;
import org.matsim.freight.carriers.CarrierCapabilities.FleetSize;
import java.util.*;

/**
 * The SupplyCarrierGenerator class is responsible for generating supply
 * carriers based on the previously generated carriers and their services.
 */
public class SupplyCarrierGenerator implements Runnable {

    private static final Logger LOGGER = LogManager.getLogger(SupplyCarrierGenerator.class);

    // Values loaded from HagridConfig at runtime
    private int supplyVehCap;
    private int durationPerStop;
    private int minSupplySplitDemand;
    private Map<String, Id<Link>> supplyLinkDirections;
    private List<Id<Link>> supplyLinkIds;
    private Map<String, Double> supplyDirectionProbabilities;    

    private Random rand;

    @Inject
    private Scenario scenario;

    @Inject
    private HagridConfig hagridConfig;

    private CarrierVehicleFactory carrierVehicleFactory;
    private CarrierVehicleTypes vehicleTypes;
    private Network network;
    private SupplyParcels parcels;
    private final Map<String, List<String>> loads = new HashMap<>();
    private final Set<String> timedInbound = new HashSet<>();
    private final Set<String> timedTransfers = new HashSet<>();
    private final Set<String> transferredSources = new HashSet<>();

    @Override
    public void run() {
        try {
            LOGGER.info("Starting supply carrier generation...");

            // Load configuration values from HagridConfig
            loadConfigValues();

            // Use a deterministic random seed based on the runId for reproducibility
            String runId = hagridConfig.getRunId();
            long seed = hagridConfig.comparisonSeed() != null
                    ? hagridConfig.comparisonSeed() : (runId != null ? runId.hashCode() : 42L);
            this.rand = new Random(seed);
            CarrierVehicleFactory.setGlobalRandomSeed(seed);

            // Retrieve existing carriers from the scenario
            Carriers carriers = HAGRIDUtils.getScenarioElementAs("carriers", scenario);
            LOGGER.info("Retrieved {} carriers from the scenario.", carriers.getCarriers().size());

            // Retrieve hubs, vehicle types, and network from the scenario
            Map<Id<Hub>, Hub> hubs = HAGRIDUtils.getScenarioElementAs("hubList", scenario);
            vehicleTypes = HAGRIDUtils.getScenarioElementAs("carrierVehicleTypes", scenario);
            network = HAGRIDUtils.getScenarioElementAs("carFilteredNetwork", scenario);

            LOGGER.info("Retrieved {} hubs, {} vehicle types, and network from the scenario.", hubs.size(),
                    vehicleTypes.getVehicleTypes().size());

            // Create an instance of CarrierVehicleFactory with the retrieved vehicle types
            carrierVehicleFactory = new CarrierVehicleFactory(vehicleTypes);

            // Create supply carriers based on existing carriers
            AllocationPlan plan = hagridConfig.trackParcels()
                    ? HAGRIDUtils.getScenarioElementAs("microHubAllocation", scenario) : null;
            parcels = plan == null ? null : new SupplyParcels(plan);
            loads.clear();
            timedInbound.clear();
            timedTransfers.clear();
            transferredSources.clear();
            Carriers supplyCarriers = createSupplyCarriersAndServices(carriers, hubs, plan);

            // Split supply carriers into sub-carriers based on different starting points on
            // the map (North, East, South, West)
            // This step ensures that the supply services are distributed across multiple
            // starting points,
            // improving the efficiency and accuracy of the simulation by accounting for
            // geographical spread.
            // Each sub-carrier will have its own set of vehicles and services, and will
            // operate from a specific starting point.
            Carriers splitSupplyCarriers = splitSupplyCarriers(supplyCarriers);

            // Validate generated supply carriers
            validateSupply(supplyCarriers, hubs);
            validateSupply(splitSupplyCarriers, hubs);

            // Only external legs split by direction. Each feeder starts at its fixed source.
            if (plan != null && !plan.bikeGroups().isEmpty()) {
                Map<String, Id<Link>> links = HAGRIDUtils.getScenarioElementAs("microHubRoadLinks", scenario);
                var feeders = new MicroHubFeederGenerator(
                        hagridConfig, vehicleTypes, hubs, links, network, parcels, transferredSources);
                for (Carrier feeder : feeders.create(plan).getCarriers().values()) {
                    supplyCarriers.addCarrier(feeder);
                    splitSupplyCarriers.addCarrier(feeder);
                }
            }


            new CarrierPlanWriter(supplyCarriers).write(new HannoverPaths(hagridConfig.io()).supplyCarriersUnrouted());
            LOGGER.info("Written: {}", new HannoverPaths(hagridConfig.io()).supplyCarriersUnrouted());

            new CarrierPlanWriter(splitSupplyCarriers).write(new HannoverPaths(hagridConfig.io()).supplyCarriersSplitUnrouted());
            LOGGER.info("Written: {}", new HannoverPaths(hagridConfig.io()).supplyCarriersSplitUnrouted());
            scenario.addScenarioElement("supply", splitSupplyCarriers);
            LOGGER.info("Supply carrier generation completed successfully.");

        } catch (Exception e) {
            throw new IllegalStateException("Cannot generate supply carriers", e);
        }
    }

    /**
     * Loads configuration values from HagridConfig.
     * Converts string-based link IDs from config to proper Id<Link> objects.
     */
    private void loadConfigValues() {
        // Basic numeric values
        this.supplyVehCap = hagridConfig.getSupplyVehCap();
        this.durationPerStop = hagridConfig.getSupplyDurationPerStop();
        this.minSupplySplitDemand = hagridConfig.getMinSupplySplitDemand();
        if (supplyVehCap <= 0) {
            throw new IllegalArgumentException("Supply vehicle capacity must be positive");
        }
        // Convert supply link directions from String to Id<Link>
        this.supplyLinkDirections = new HashMap<>();
        this.supplyLinkIds = new ArrayList<>();
        for (Map.Entry<String, String> entry : hagridConfig.getSupplyLinkDirections().entrySet()) {
            Id<Link> linkId = Id.createLinkId(entry.getValue());
            supplyLinkDirections.put(entry.getKey(), linkId);
            supplyLinkIds.add(linkId);
        }
        
        // Copy direction probabilities
        this.supplyDirectionProbabilities = new HashMap<>(hagridConfig.getSupplyDirectionProbabilities());
        
        LOGGER.info("Loaded supply config: supplyVehCap={}, durationPerStop={}, minSupplySplitDemand={}, directions={}",
                supplyVehCap, durationPerStop, minSupplySplitDemand, supplyLinkDirections.keySet());
    }

    /** Only inbound vehicles may start from a regional entry link. */
    private Carriers splitSupplyCarriers(Carriers supplyCarriers) {

        LOGGER.info("Split Supply Services in different Starting Points on the Map");
        LOGGER.info("Using minSupplySplitDemand = {} (supplyVehCap / 2 = {} / 2)", 
                minSupplySplitDemand, supplyVehCap);

        Carriers splitSupplyCarriers = new Carriers();

        // Iterate over the original supply carriers
        for (Carrier carrier : new ArrayList<>(supplyCarriers.getCarriers().values())) {
            // Skip the carrier "from_dhl_anderten"
            if (!isTransfer(carrier)) {
                
                int carrierDemand = getNumberOfParcels(carrier);
                
                // Only split if demand is large enough, otherwise keep carrier as-is
                if (carrierDemand < minSupplySplitDemand) {
                    splitSupplyCarriers.addCarrier(carrier);
                    LOGGER.info("Carrier ID = {} NOT split (Demand = {} < {})", 
                            carrier.getId(), carrierDemand, minSupplySplitDemand);
                    continue;
                }
                
                // Create sub-carriers for each direction (North, East, South, West)
                Carriers splitCarriers = createSubSupplyCarriers(carrier);

                // Add split carriers to the main supplyCarriers if they have services
                for (Carrier splitCarrier : splitCarriers.getCarriers().values()) {
                    if (!splitCarrier.getServices().isEmpty()) {
                        splitSupplyCarriers.addCarrier(splitCarrier);
                        LOGGER.info("Split Carrier ID = {}, Direction = {}, Demand = {}",
                                splitCarrier.getId(),
                                getDirectionFromCarrierId(splitCarrier.getId().toString()),
                                getNumberOfParcels(splitCarrier));
                    }
                }
            } else {
                splitSupplyCarriers.addCarrier(carrier);
            }
        }


        return splitSupplyCarriers;
    }

    /**
     * Extracts the direction from the carrier ID.
     *
     * @param carrierId The ID of the carrier.
     * @return The direction (North, East, South, West).
     */
    private String getDirectionFromCarrierId(String carrierId) {
        if (carrierId.endsWith("north")) {
            return "north";
        } else if (carrierId.endsWith("east")) {
            return "east";
        } else if (carrierId.endsWith("south")) {
            return "south";
        } else if (carrierId.endsWith("west")) {
            return "west";
        } else {
            return "Unknown";
        }
    }

    /**
     * Creates sub-supply carriers for each direction (North, East, South, West)
     * from the original carrier.
     *
     * @param originalCarrier The original supply carrier to be split.
     * @return A Carriers object containing the sub-supply carriers.
     */
    private Carriers createSubSupplyCarriers(Carrier originalCarrier) {
        Carriers splitCarriers = new Carriers();
        Map<String, Carrier> subCarriers = new HashMap<>();

        // Initialize sub-carriers for each direction
        for (Map.Entry<String, Id<Link>> entry : supplyLinkDirections.entrySet()) {
            String direction = entry.getKey();
            Id<Link> linkId = entry.getValue();

            // Create a new sub-carrier with the original carrier's ID and the direction
            Carrier subCarrier = CarriersUtils
                    .createCarrier(Id.create(originalCarrier.getId().toString() + "_" + direction, Carrier.class));
            CarriersUtils.setCarrierMode(subCarrier, "car");

            // Copy attributes from the original carrier to the sub-carrier
            subCarrier.getAttributes().putAttribute("carrierType",
                    originalCarrier.getAttributes().getAttribute("carrierType"));
            subCarrier.getAttributes().putAttribute("provider",
                    originalCarrier.getAttributes().getAttribute("provider"));
            subCarrier.getAttributes().putAttribute("supplyLink", linkId.toString());
            subCarrier.getAttributes().putAttribute("hubId", originalCarrier.getAttributes().getAttribute("hubId"));
            subCarrier.getAttributes().putAttribute("supplyStage", "inbound");
            // Set up vehicles for the sub-carrier based on the link ID
            setupCarrierSupplyVehicles(subCarrier, linkId);

            // Set fleet size to infinite for the sub-carrier
            subCarrier.getCarrierCapabilities().setFleetSize(FleetSize.INFINITE);

            // Add the sub-carrier to the splitCarriers and subCarriers map
            splitCarriers.addCarrier(subCarrier);
            subCarriers.put(direction, subCarrier);
        }

        // Assign each service from the original carrier to a sub-carrier
        for (CarrierService service : originalCarrier.getServices().values()) {
            // Get a random direction based on predefined probabilities
            String direction = getRandomDirectionBasedOnProbability();
            Carrier subCarrier = subCarriers.get(direction);

            // Add the service to the corresponding sub-carrier
            CarriersUtils.addService(subCarrier, service);
        }

        return splitCarriers;
    }

    /**
     * Gets a random direction (North, East, South, West) based on predefined
     * probabilities.
     *
     * @return The direction.
     */
    private String getRandomDirectionBasedOnProbability() {
        double randomValue = rand.nextDouble();
        double cumulativeProbability = 0.0;

        // Iterate over the supply direction probabilities
        for (Map.Entry<String, Double> entry : supplyDirectionProbabilities.entrySet()) {
            cumulativeProbability += entry.getValue();
            if (randomValue <= cumulativeProbability) {
                return entry.getKey();
            }
        }

        // Default to "south" if something goes wrong
        return "south";
    }

    private static boolean isTransfer(Carrier carrier) {
        return "transfer".equals(carrier.getAttributes().getAttribute("supplyStage"));
    }

    private Carriers createSupplyCarriersAndServices(
            Carriers deliveries, Map<Id<Hub>, Hub> hubs, AllocationPlan plan) {
        // Hub selection reserved capacity before consolidation. Rebuild from final services exactly once.
        hubs.values().forEach(hub -> hub.setAssignedSupplyDemand(0));
        for (Carrier delivery : deliveries.getCarriers().values()) {
            String id = (String) delivery.getAttributes().getAttribute("hubId");
            Hub hub = hubs.get(Id.create(id, Hub.class));
            String operator = (String) delivery.getAttributes().getAttribute("provider");
            if (hub == null || !hub.serves(operator)) {
                throw new IllegalStateException("Unknown delivery hub " + id + " for " + delivery.getId());
            }
            hub.increaseAssignedSupplyDemand(getNumberOfParcels(delivery));
            if (parcels != null) {
                var load = loads.computeIfAbsent(id, key -> new ArrayList<>());
                delivery.getServices().values().forEach(service -> load.addAll(parcels.read(service)));
            }
        }
        if (plan != null) {
            plan.bikeGroups().forEach((group, stops) -> {
                String source = group.sourceId();
                Hub hub = hubs.get(Id.create(source, Hub.class));
                if (hub == null || !hub.serves(group.operator())) {
                    throw new IllegalStateException("Unknown or ineligible feeder source " + group);
                }
                List<String> ids = SupplyParcels.bikeIds(stops);
                if (!hub.hasCapacity(ids.size())) {
                    throw new IllegalStateException("Insufficient capacity at feeder source " + source
                            + " for " + hub.getAssignedSupplyDemand() + " + " + ids.size() + " parcels");
                }
                hub.increaseAssignedSupplyDemand(ids.size());
                loads.computeIfAbsent(source, key -> new ArrayList<>()).addAll(ids);
                timedInbound.add(source);
            });
        }

        Carriers supply = new Carriers();
        String transferId = hagridConfig.whiteLabel().transshipmentHub();
        Map<String, Hub> gateways = new LinkedHashMap<>();
        if (!transferId.isEmpty()) {
            gateways.put("wl", requireGateway(hubs, transferId, "wl"));
        }
        Map<String, List<Hub>> indirect = new LinkedHashMap<>();
        for (Hub hub : hubs.values()) {
            if (hub.getAssignedSupplyDemand() == 0) {
                continue;
            }
            String operator = hub.getProvider();
            if ("dhl".equals(operator)) {
                gateways.computeIfAbsent(operator, key -> requireGateway(hubs, "dhl_hannover_anderten", key));
            }
            if (gateways.containsKey(operator)) {
                indirect.computeIfAbsent(operator, key -> new ArrayList<>()).add(hub);
            } else {
                String id = "supply_" + hub.getId().toString().replace("/", "_");
                Carrier inbound = createSupplyCarrier(hub, getRandomSupplyLinkID(), id, false);
                addSupplyServices(inbound, hub, hub.getAssignedSupplyDemand(), loads.get(hub.getId().toString()));
                supply.addCarrier(inbound);
            }
        }
        indirect.forEach((operator, depots) -> {
            String suffix = "dhl".equals(operator) ? "dhl_anderten" : "wl_" + transferId.replace("/", "_");
            supplyVia(supply, gateways.get(operator), depots, suffix);
        });
        return supply;
    }

    private static Hub requireGateway(Map<Id<Hub>, Hub> hubs, String id, String operator) {
        Hub hub = hubs.get(Id.create(id, Hub.class));
        if (hub == null || !operator.equals(hub.getProvider())) {
            throw new IllegalArgumentException("Unknown or ineligible transshipment hub " + id + " for " + operator);
        }
        return hub;
    }

    private void supplyVia(Carriers carriers, Hub gateway, List<Hub> depots, String suffix) {
        int total = depots.stream().mapToInt(Hub::getAssignedSupplyDemand).sum();
        String gatewayId = gateway.getId().toString();
        List<String> inboundIds = new ArrayList<>(parcels == null ? 0 : total);
        for (Hub depot : depots) {
            String id = depot.getId().toString();
            if (parcels != null) {
                inboundIds.addAll(loads.get(id));
            }
            if (!id.equals(gatewayId) && timedInbound.contains(id)) {
                timedInbound.add(gatewayId);
                timedTransfers.add(gatewayId);
                transferredSources.add(id);
            }
        }
        Carrier inbound = createSupplyCarrier(gateway, getRandomSupplyLinkID(), "supply_to_" + suffix, false);
        addSupplyServices(inbound, gateway, total, inboundIds);
        carriers.addCarrier(inbound);

        Carrier outbound = createSupplyCarrier(gateway, gateway.getLink(), "supply_from_" + suffix, true);
        for (Hub depot : depots) {
            if (!depot.getId().equals(gateway.getId())) {
                addSupplyServices(outbound, depot, depot.getAssignedSupplyDemand(),
                        loads.get(depot.getId().toString()));
            }
        }
        if (!outbound.getServices().isEmpty()) {
            carriers.addCarrier(outbound);
        }
    }

    private Carrier createSupplyCarrier(Hub hub, Id<Link> origin, String id, boolean transfer) {
        Carrier carrier = CarriersUtils.createCarrier(Id.create(id, Carrier.class));
        CarriersUtils.setCarrierMode(carrier, "car");
        carrier.getAttributes().putAttribute("carrierType", "supply");
        carrier.getAttributes().putAttribute("supplyStage", transfer ? "transfer" : "inbound");
        carrier.getAttributes().putAttribute("supplyLink", origin.toString());
        carrier.getAttributes().putAttribute("hubId", hub.getId().toString());
        carrier.getAttributes().putAttribute("provider", hub.getProvider());
        setupCarrierSupplyVehicles(carrier, origin);
        carrier.getCarrierCapabilities().setFleetSize(FleetSize.INFINITE);
        return carrier;
    }

    /**
     * Sets up the carrier vehicles for the given carrier.
     *
     * @param carrier The carrier to set up vehicles for.
     * @param linkId  The link ID where the vehicles are located.
     */
    private void setupCarrierSupplyVehicles(Carrier carrier, Id<Link> linkId) {
        String hub = (String) carrier.getAttributes().getAttribute("hubId");
        boolean predecessor = isTransfer(carrier)
                ? timedTransfers.contains(hub)
                : timedInbound.contains(hub);
        if (predecessor || "wl".equals(carrier.getAttributes().getAttribute("provider"))) {
            var stage = isTransfer(carrier) ? WhiteLabelStage.TRANSFER : WhiteLabelStage.INBOUND;
            stage.mark(carrier);
            CarriersUtils.addCarrierVehicle(carrier,
                    carrierVehicleFactory.createSupplyVehicle(carrier.getId().toString(), linkId, stage,
                            hagridConfig.supply().transfer()));
            return;
        }
        CarrierVehicle carrierVehicleEarly = carrierVehicleFactory.createSupplyVehicle(carrier.getId().toString(),
                linkId, true);
        CarriersUtils.addCarrierVehicle(carrier, carrierVehicleEarly);
        CarrierVehicle carrierVehicleLate = carrierVehicleFactory.createSupplyVehicle(carrier.getId().toString(),
                linkId, false);
        CarriersUtils.addCarrierVehicle(carrier, carrierVehicleLate);
    }

    /**
     * Retrieves the number of parcels for the given carrier.
     *
     * @param carrier The carrier.
     * @return The number of parcels.
     */
    private int getNumberOfParcels(Carrier carrier) {
        return carrier.getServices().values().stream().mapToInt(CarrierService::getCapacityDemand).sum();
    }

    private void addSupplyServices(Carrier carrier, Hub destination, int demand, List<String> ids) {
        String hubId = destination.getId().toString();
        Id<Link> link = destination.getLink();
        if (!network.getLinks().containsKey(link)) {
            throw new IllegalStateException("Missing delivery link " + link + " for hub " + hubId);
        }
        var stage = WhiteLabelStage.of(carrier);
        var transfer = hagridConfig.supply().transfer();
        if (stage != null && durationPerStop > stage.planningEnd(transfer) - stage.planningStart(transfer)) {
            throw new IllegalArgumentException("Unloading time exceeds the " + stage + " window");
        }
        TimeWindow window = stage == null ? TimeWindow.newInstance(0, 24 * 3600)
                : TimeWindow.newInstance(stage.planningStart(transfer), stage.planningEnd(transfer) - durationPerStop);
        for (int i = 0; demand > 0; i++) {
            int amount = Math.min(demand, supplyVehCap);
            var serviceId = Id.create(hubId.replace("/", "_") + "_" + i, CarrierService.class);
            CarrierService service = CarrierService.Builder.newInstance(serviceId, link)
                    .setCapacityDemand(amount)
                    .setServiceDuration(durationPerStop)
                    .setServiceStartingTimeWindow(window)
                    .build();
            if ("wl".equals(destination.getProvider()) && !isTransfer(carrier)) {
                // Inbound volumes include parcels delivered locally at the gateway.
                service.getAttributes().putAttribute("transshipmentCostEur",
                        hagridConfig.whiteLabel().costFor(amount).toPlainString());
            }
            service.getAttributes().putAttribute("destinationHub", hubId);
            service.getAttributes().putAttribute("provider", destination.getProvider());
            service.getAttributes().putAttribute("type", "supply");
            service.getAttributes().putAttribute("coord", network.getLinks().get(link).getCoord());
            if (parcels != null) {
                int start = ids.size() - demand;
                parcels.write(service, ids.subList(start, start + amount));
            }
            CarriersUtils.addSkill(service, "supply");
            CarriersUtils.addService(carrier, service);
            demand -= amount;
        }
    }

    /** At each depot, inbound parcels minus onward transfers must equal last-mile demand. */
    private void validateSupply(Carriers supply, Map<Id<Hub>, Hub> hubs) {
        Map<String, Integer> balance = new HashMap<>();
        for (Carrier carrier : supply.getCarriers().values()) {
            String origin = (String) carrier.getAttributes().getAttribute("hubId");
            if (isTransfer(carrier)) {
                balance.merge(origin, -getNumberOfParcels(carrier), Math::addExact);
            }
            for (CarrierService service : carrier.getServices().values()) {
                String id = (String) service.getAttributes().getAttribute("destinationHub");
                Hub hub = hubs.get(Id.create(id, Hub.class));
                if (hub == null || !hub.getLink().equals(service.getServiceLinkId())
                        || !hub.getProvider().equals(carrier.getAttributes().getAttribute("provider"))
                        || service.getCapacityDemand() <= 0 || service.getCapacityDemand() > supplyVehCap) {
                    throw new IllegalStateException("Invalid supply service " + service.getId() + " for hub " + id);
                }
                balance.merge(id, service.getCapacityDemand(), Math::addExact);
            }
        }
        for (Hub hub : hubs.values()) {
            int received = balance.getOrDefault(hub.getId().toString(), 0);
            if (received != hub.getAssignedSupplyDemand()) {
                throw new IllegalStateException("Supply mismatch at " + hub.getId() + ": received " + received
                        + ", expected " + hub.getAssignedSupplyDemand());
            }
        }
    }

    /**
     * Retrieves a random supply link ID from the configured list.
     *
     * @return A random supply link ID.
     */
    private Id<Link> getRandomSupplyLinkID() {
        return supplyLinkIds.get(rand.nextInt(supplyLinkIds.size()));
    }
}
