package hagrid.hannover.demand;

import hagrid.core.HagridConfig;
import hagrid.core.MicroHubRule;
import hagrid.core.WhiteLabelStage;
import hagrid.core.util.Hub;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.network.Link;
import org.matsim.api.core.v01.network.Network;
import org.matsim.core.population.PopulationUtils;
import org.matsim.freight.carriers.Carrier;
import org.matsim.freight.carriers.CarrierCapabilities.FleetSize;
import org.matsim.freight.carriers.CarrierService;
import org.matsim.freight.carriers.CarrierVehicle;
import org.matsim.freight.carriers.CarrierVehicleTypes;
import org.matsim.freight.carriers.Carriers;
import org.matsim.freight.carriers.CarriersUtils;
import org.matsim.freight.carriers.TimeWindow;
import org.matsim.utils.objectattributes.attributable.AttributesUtils;
import org.matsim.vehicles.VehicleType;
import org.matsim.vehicles.VehicleUtils;

/** Builds one finite road fleet per nonempty micro-hub wave. */
public final class MicroHubFeederGenerator {
  private static final Pattern SIZE = Pattern.compile("([1-9][0-9]*)(?:_([ml]))?|([ml])");

  /** Register the same vehicle type for allocation, routing and the final vehicle file. */
  public static VehicleType vehicleType(CarrierVehicleTypes types, String vehicleSize) {
    return roadType(types, vehicleSize, true);
  }

  static VehicleType roadType(CarrierVehicleTypes types, String vehicleSize, boolean supply) {
    String size = vehicleSize.trim().toLowerCase(Locale.ROOT);
    var match = SIZE.matcher(size);
    if (!match.matches()) {
      throw new IllegalArgumentException("Invalid road feeder size " + vehicleSize);
    }
    int requested = match.group(1) == null ? 0 : Integer.parseInt(match.group(1));
    String alias = match.group(3) != null ? match.group(3) : match.group(2);
    if (alias == null) {
      alias = requested <= 165 ? "m" : "l";
    }
    var templateId = Id.create("ct_cep_size_" + alias, VehicleType.class);
    var template = types.getVehicleTypes().get(templateId);
    if (template == null) {
      throw new IllegalStateException("Missing feeder template " + templateId);
    }
    double capacity = requested > 0 ? requested : template.getCapacity().getOther();
    if (capacity <= 0 || capacity != (int) capacity) {
      throw new IllegalArgumentException("Invalid feeder capacity for " + templateId);
    }
    var id = Id.create((supply ? "microhub_feeder_" : "microhub_van_") + size, VehicleType.class);
    return types
        .getVehicleTypes()
        .computeIfAbsent(
            id,
            key -> {
              var type = VehicleUtils.createVehicleType(key);
              type.setMaximumVelocity(template.getMaximumVelocity());
              type.setDescription(template.getDescription());
              type.setLength(template.getLength());
              type.setPcuEquivalents(template.getPcuEquivalents());
              type.setFlowEfficiencyFactor(template.getFlowEfficiencyFactor());
              var costs = template.getCostInformation();
              type.getCostInformation()
                  .setFixedCost(costs.getFixedCosts())
                  .setCostsPerMeter(costs.getCostsPerMeter())
                  .setCostsPerSecond(costs.getCostsPerSecond());
              AttributesUtils.copyAttributesFromTo(costs, type.getCostInformation());
              AttributesUtils.copyAttributesFromTo(
                  template.getEngineInformation(), type.getEngineInformation());
              AttributesUtils.copyAttributesFromTo(template, type);

              type.setWidth(template.getWidth());
              type.getCapacity().setSeats(template.getCapacity().getSeats());
              type.getCapacity().setStandingRoom(template.getCapacity().getStandingRoom());
              type.getCapacity().setOther(capacity);
              type.setNetworkMode("car");
              CarriersUtils.setSkills(type, Set.of(supply ? "supply" : "conventional"));
              return type;
            });
  }

  private final HagridConfig config;
  private final CarrierVehicleTypes types;
  private final Map<Id<Hub>, Hub> hubs;
  private final Map<String, Id<Link>> links;
  private final Network network;
  private final SupplyParcels parcels;
  private final Set<String> transferred;

  MicroHubFeederGenerator(
      HagridConfig config,
      CarrierVehicleTypes types,
      Map<Id<Hub>, Hub> hubs,
      Map<String, Id<Link>> links,
      Network network,
      SupplyParcels parcels,
      Set<String> transferred) {
    this.config = config;
    this.types = types;
    this.hubs = hubs;
    this.links = links;
    this.network = network;
    this.parcels = parcels;
    this.transferred = transferred;
  }

  Carriers create(AllocationPlan plan) {
    var feeders = new Carriers();
    plan.bikeGroups()
        .forEach(
            (group, stops) -> {
              var ids = SupplyParcels.bikeIds(stops);
              if (ids.isEmpty()) {
                return;
              }
              var rule =
                  config.cargoBike().rules().stream()
                      .filter(
                          r ->
                              group.operator().equals(r.operator())
                                  && group.sourceId().equals(r.sourceId())
                                  && group.hubId().equals(r.hub().id())
                                  && group.chainId().equals(r.chainId()))
                      .findFirst()
                      .orElseThrow(() -> new IllegalStateException("Missing feeder rule " + group));
              feeders.addCarrier(createCarrier(rule, ids));
            });
    return feeders;
  }

  private Carrier createCarrier(MicroHubRule rule, List<String> ids) {
    var hub = rule.hub();
    var origin = hubs.get(Id.create(rule.sourceId(), Hub.class)).getLink();
    var destination = links.get(hub.id());
    if (destination == null
        || !network.getLinks().containsKey(destination)
        || !network.getLinks().get(destination).getAllowedModes().contains("car")) {
      throw new IllegalStateException("Missing road access at micro-hub " + hub.id());
    }
    var type = vehicleType(types, rule.feederVehicleSize());
    int capacity = type.getCapacity().getOther().intValue();
    if (ids.size() > (long) capacity * rule.feederCount()) {
      throw new IllegalStateException(
          "Insufficient feeder capacity for " + hub.id() + " at " + rule.sourceId());
    }
    int start =
        transferred.contains(rule.sourceId())
            ? Math.max(rule.departAt(), WhiteLabelStage.TRANSFER.end())
            : rule.departAt();
    String id = "supply_microhub_" + rule.operator() + "_" + rule.chainId();
    var carrier = CarriersUtils.createCarrier(Id.create(id, Carrier.class));
    CarriersUtils.setCarrierMode(carrier, "car");
    PopulationUtils.putSubpopulation(carrier, WhiteLabelStage.SUPPLY_SUBPOPULATION);
    var attrs = carrier.getAttributes();
    attrs.putAttribute("carrierType", "supply");
    attrs.putAttribute("supplyStage", "microhub_feeder");
    attrs.putAttribute("supplyLink", origin.toString());
    attrs.putAttribute("provider", rule.operator());
    attrs.putAttribute("hubId", rule.sourceId());
    attrs.putAttribute("sourceId", rule.sourceId());
    attrs.putAttribute("destinationHub", hub.id());
    attrs.putAttribute("operator", rule.operator());
    attrs.putAttribute("waveId", rule.chainId());
    attrs.putAttribute("handlingSeconds", hub.handlingSeconds());
    attrs.putAttribute("releaseAt", rule.releaseAt());
    attrs.putAttribute("unloadBy", rule.unloadBy());
    attrs.putAttribute("returnBy", rule.feederReturnBy());
    attrs.putAttribute("handlingCostPerParcelEur", hub.handlingCostPerParcelEur());
    attrs.putAttribute("serviceDayOffset", 0);
    carrier.getCarrierCapabilities().setFleetSize(FleetSize.FINITE);
    for (int i = 0; i < rule.feederCount(); i++) {
      var vehicle =
          CarrierVehicle.Builder.newInstance(Id.createVehicleId(id + "_" + i), origin, type)
              .setEarliestStart(start)
              .setLatestEnd(rule.feederReturnBy())
              .build();
      CarriersUtils.addCarrierVehicle(carrier, vehicle);
    }
    for (int from = 0; from < ids.size(); from += capacity) {
      var batch = ids.subList(from, Math.min(from + capacity, ids.size()));
      // Handling starts after the last feeder service has finished unloading.
      int duration =
          hub.unloadSecondsPerParcel() == null
              ? 60 * Math.min(config.getDurationPerParcel() * batch.size(), config.getMaxDurationPerStop())
              : Math.multiplyExact(hub.unloadSecondsPerParcel(), batch.size());
      int earliest = Math.max(start, hub.openSeconds());
      int latest = Math.min(rule.unloadBy(), hub.closeSeconds()) - duration;
      if (latest < earliest || rule.unloadBy() + hub.handlingSeconds() > rule.releaseAt()) {
        throw new IllegalStateException("Invalid feeder window for " + id + " at " + hub.id());
      }
      var service =
          CarrierService.Builder.newInstance(
                  Id.create(id + "_" + from, CarrierService.class), destination)
              .setCapacityDemand(batch.size())
              .setServiceDuration(duration)
              .setServiceStartingTimeWindow(TimeWindow.newInstance(earliest, latest))
              .build();
      service.getAttributes().putAttribute("destinationHub", hub.id());
      service.getAttributes().putAttribute("provider", rule.operator());
      service.getAttributes().putAttribute("type", "supply");
      service.getAttributes().putAttribute("coord", network.getLinks().get(destination).getCoord());
      parcels.write(service, batch);
      CarriersUtils.addSkill(service, "supply");
      CarriersUtils.addService(carrier, service);
    }
    return carrier;
  }
}
