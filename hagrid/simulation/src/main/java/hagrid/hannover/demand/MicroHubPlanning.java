package hagrid.hannover.demand;

import com.google.inject.Inject;
import hagrid.core.HagridConfig;
import hagrid.core.MicroHub;
import hagrid.core.MicroHubRule;
import hagrid.core.routing.ModeNetworks;
import hagrid.core.routing.ModeRoutingContext;
import hagrid.core.routing.ThreadingType;
import hagrid.core.util.Delivery;
import hagrid.core.util.HAGRIDUtils;
import hagrid.core.util.Hub;
import hagrid.hannover.demand.AllocationPlan.Group;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.matsim.api.core.v01.Coord;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.Scenario;
import org.matsim.api.core.v01.TransportMode;
import org.matsim.api.core.v01.network.Link;
import org.matsim.freight.carriers.Carrier;
import org.matsim.freight.carriers.CarrierCapabilities.FleetSize;
import org.matsim.freight.carriers.CarrierVehicle;
import org.matsim.freight.carriers.CarrierVehicleTypes;
import org.matsim.freight.carriers.Carriers;
import org.matsim.freight.carriers.CarriersUtils;
import org.matsim.utils.objectattributes.attributable.AttributesUtils;
import org.matsim.vehicles.VehicleType;
import org.matsim.vehicles.VehicleUtils;

/** Plan finite bike fleets before any depot demand is committed. A wave can fall back only once. */
public final class MicroHubPlanning {
  private final Scenario scenario;
  private final HagridConfig config;
  private final CarrierGenerator services;
  private final Carriers bikes = new Carriers();
  private final Map<String, Id<Link>> roadLinks = new LinkedHashMap<>();
  private final Map<String, Id<Link>> bikeLinks = new LinkedHashMap<>();
  private AllocationPlan plan;
  private boolean routed;

  @Inject
  MicroHubPlanning(Scenario scenario, HagridConfig config, CarrierGenerator services) {
    this.scenario = scenario;
    this.config = config;
    this.services = services;
  }

  public void prepare(boolean merge, boolean route) {
    if (!config.trackParcels()) return;
    if (!config.cargoBike().enabled()) {
      Map<String, ArrayList<Delivery>> deliveries =
          HAGRIDUtils.getScenarioElementAs("deliveries", scenario);
      var original = new LinkedHashMap<String, List<Delivery>>();
      deliveries.forEach((key, stops) -> original.put(key, List.copyOf(stops)));
      plan = new AllocationPlan(original, Map.of());
      scenario.addScenarioElement("microHubAllocation", plan);
      routed = route;
      return;
    }
    var networks = ModeNetworks.from(scenario);
    var road = networks.forMode(TransportMode.car);
    var bike = config.cargoBike().needsBikeNetwork()
        ? networks.forMode(ModeNetworks.CARGO_BIKE) : null;
    Map<Id<Hub>, Hub> sources = HAGRIDUtils.getScenarioElementAs("hubList", scenario);
    Map<Group, MicroHubRule> rules = new LinkedHashMap<>();
    for (var rule : config.cargoBike().rules()) {
      var hub = rule.hub();
      var source = sources.get(Id.create(rule.sourceId(), Hub.class));
      if (source == null
          || !source.serves(rule.operator())
          || !road.network().getLinks().containsKey(source.getLink())) {
        throw new IllegalArgumentException(
            "Invalid road source " + rule.sourceId() + " for " + rule.operator());
      }
      roadLinks.computeIfAbsent(hub.id(), id -> resolve(road, hub, hub.car()));
      if (rule.usesBike()) {
        bikeLinks.computeIfAbsent(hub.id(), id -> resolve(bike, hub, hub.cargobike()));
      }
      var group = new Group(rule.operator(), rule.sourceId(), hub.id(), rule.chainId());
      if (rules.putIfAbsent(group, rule) != null) {
        throw new IllegalArgumentException("Duplicate bike wave " + group);
      }
    }

    CarrierVehicleTypes types = HAGRIDUtils.getScenarioElementAs("carrierVehicleTypes", scenario);
    Map<String, VehicleType> fleetTypes = new HashMap<>();
    for (var rule : rules.values()) {
      fleetTypes.computeIfAbsent(rule.chainId(), ignored -> rule.usesBike() || rule.bikeProfile() != null
          ? deliveryType(types, rule)
          : MicroHubFeederGenerator.roadType(types, rule.deliveryVehicleSize(), false));
    }
    Map<String, ArrayList<Delivery>> original =
        HAGRIDUtils.getScenarioElementAs("deliveries", scenario);
    plan =
        MicroHubAllocator.allocateByMode(
            original,
            config.cargoBike(),
            networks::forMode,
            mode -> TransportMode.car.equals(mode) ? roadLinks : bikeLinks,
            rule -> fleet(types, fleetTypes.get(rule.chainId()), rule),
            config.getDeliveryTimeWindowStart(),
            config.getDeliveryTimeWindowEnd(),
            Math.min(config.getDurationPerParcel(), config.getMaxDurationPerStop()) * 60);

    var rates = services.dailyRates();
    Map<Id<Carrier>, Group> groups = new HashMap<>();
    plan.bikeGroups()
        .forEach(
            (group, stops) -> {
              var carrier = createWave(rules.get(group), fleetTypes.get(group.chainId()),
                  (rules.get(group).usesBike() ? bikeLinks : roadLinks).get(group.hubId()));
              if (config.overtime() != null) {
                config.overtime().attach(carrier, rules.get(group).operator());
              }
              services.addBikeStops(carrier, stops, rates);
              bikes.addCarrier(carrier);
              groups.put(carrier.getId(), group);
            });
    var beforeMerge = serviceInputs(bikes);
    var wavesByMode = new LinkedHashMap<String, Carriers>();
    for (var wave : bikes.getCarriers().values()) {
      wavesByMode.computeIfAbsent(ModeNetworks.modeOf(wave), ignored -> new Carriers())
          .addCarrier(wave);
    }
    if (merge) {
      wavesByMode.forEach((mode, waves) -> CarrierServiceMerger.mergeOnNetwork(
          waves, networks.forMode(mode).network(), config, true));
    }
    if (route && !groups.isEmpty()) {
      var router = new Router(ThreadingType.FIXED_THREAD_POOL, null, config, types);
      for (var batch : wavesByMode.entrySet()) {
        for (var id : router.planBikeWaves(batch.getValue(), networks.forMode(batch.getKey()))) {
          plan = plan.demote(groups.get(id));
          bikes.getCarriers().remove(id);
          beforeMerge.getCarriers().remove(id);
        }
      }
      if (wavesByMode.containsKey(TransportMode.car)) road.fleetWillChange();
      scenario.addScenarioElement("bikeRoutingMetrics", List.copyOf(router.getMetrics()));
    }
    scenario.addScenarioElement(
        "bikeInputs", new BikeInputs(beforeMerge, merge ? serviceInputs(bikes) : beforeMerge));
    routed = route;
    scenario.addScenarioElement("microHubAllocation", plan);
    scenario.addScenarioElement("microHubRoadLinks", Map.copyOf(roadLinks));
  }

  private record BikeInputs(Carriers before, Carriers after) {}

  /** Snapshot services without plans. The road merger must never change a solved bike wave. */
  private static Carriers serviceInputs(Carriers waves) {
    var inputs = new Carriers();
    for (var wave : waves.getCarriers().values()) {
      var jobs = CarriersUtils.createCarrier(wave.getId());
      AttributesUtils.copyAttributesFromTo(wave, jobs);
      jobs.getCarrierCapabilities().setFleetSize(wave.getCarrierCapabilities().getFleetSize());
      wave.getCarrierCapabilities()
          .getCarrierVehicles()
          .values()
          .forEach(v -> CarriersUtils.addCarrierVehicle(jobs, v));
      wave.getServices().values().forEach(s -> CarriersUtils.addService(jobs, s));
      inputs.addCarrier(jobs);
    }
    return inputs;
  }

  static Carriers deliveryInputs(Scenario scenario, Carriers vans, boolean merged) {
    if (!(scenario.getScenarioElement("bikeInputs") instanceof BikeInputs inputs)) return vans;
    var snapshot = new Carriers();
    vans.getCarriers().values().forEach(snapshot::addCarrier);
    (merged ? inputs.after() : inputs.before())
        .getCarriers()
        .values()
        .forEach(snapshot::addCarrier);
    return snapshot;
  }

  /** Supply sees vans only. Publish the bike plans once the final feeders have been generated. */
  public void finish() {
    if (plan == null) return;
    Carriers delivery = HAGRIDUtils.getScenarioElementAs("carriers", scenario);
    Carriers supply = HAGRIDUtils.getScenarioElementAs("supply", scenario);
    var snapshots = (BikeInputs) scenario.getScenarioElement("bikeInputs");
    if (snapshots != null) {
      snapshots.before().getCarriers().clear();
      snapshots.after().getCarriers().clear();
    }
    bikes.getCarriers().values().forEach(delivery::addCarrier);
    ParcelFlowBalance.verify(delivery, supply, plan);
    MicroHubReport.write(config, ModeNetworks.from(scenario), plan, roadLinks, bikeLinks, routed);
  }

  private static MicroHubAllocator.Fleet fleet(
      CarrierVehicleTypes types, VehicleType bike, MicroHubRule rule) {
    double places = bike.getCapacity().getOther();
    if (places != (int) places)
      throw new IllegalArgumentException("Invalid bike capacity " + places);
    var feeder = MicroHubFeederGenerator.vehicleType(types, rule.feederVehicleSize());
    return new MicroHubAllocator.Fleet(
        (int) places, feeder.getCapacity().getOther().intValue(), bike.getMaximumVelocity());
  }

  private static Id<Link> resolve(
      ModeRoutingContext context, MicroHub hub, MicroHub.Access access) {
    return resolve(context.serviceLinks(), context.mode(), hub, access);
  }

  public static Id<Link> resolve(
      Map<Id<Link>, ? extends Link> links, String mode, MicroHub hub, MicroHub.Access access) {
    if (access.linkId() != null) {
      var id = Id.createLinkId(access.linkId());
      if (links.containsKey(id) && links.get(id).getAllowedModes().contains(mode)) return id;
    } else {
      var point = new Coord(hub.x(), hub.y());
      double best = access.maxSnapDistanceM();
      Id<Link> match = null;
      for (var link : links.values()) {
        if (!link.getAllowedModes().contains(mode)) continue;
        double distance = BikeAccess.distance(link, point);
        if (distance < best
            || (distance == best && (match == null || link.getId().compareTo(match) < 0))) {
          best = distance;
          match = link.getId();
        }
      }
      if (match != null) return match;
    }
    throw new IllegalArgumentException("No " + mode + " access for " + hub.id() + ": " + access);
  }

  private static VehicleType deliveryType(CarrierVehicleTypes types, MicroHubRule rule) {
    var profile = rule.bikeProfile();
    if (profile == null) return new CarrierVehicleFactory(types).getVehicleType("bike");
    var id = Id.create("ct_cep_" + rule.deliveryVehicleSize() + "_" + rule.chainId(), VehicleType.class);
    var type = VehicleUtils.createVehicleType(id);
    type.setNetworkMode(rule.deliveryMode());
    if ("electricVan".equals(rule.deliveryVehicleSize())) {
      type.getEngineInformation().getAttributes().putAttribute("fuelType", "electricity");
    }
    type.setLength(profile.lengthM());
    type.setMaximumVelocity(profile.maxSpeedKmh() / 3.6);
    type.getCapacity().setOther(profile.parcels());
    type.getAttributes().putAttribute("payloadKg", profile.payloadKg());
    CarriersUtils.setSkills(type, java.util.Set.of(rule.usesBike() ? "cargoBike" : "conventional"));
    var costs = type.getCostInformation();
    double rate = profile.eurPerHour() / 3600;
    costs.setFixedCost(profile.fixedEurPerDay())
        .setCostsPerMeter(profile.eurPerKm() / 1000)
        .setCostsPerSecond(rate);
    costs.getAttributes().putAttribute("costsPerSecondInService", rate);
    costs.getAttributes().putAttribute("costsPerSecondWaiting", rate);
    if (types.getVehicleTypes().putIfAbsent(id, type) != null) {
      throw new IllegalArgumentException("Profile vehicle type already exists: " + id);
    }
    return type;
  }

  private static Carrier createWave(MicroHubRule rule, VehicleType type, Id<Link> home) {
    var hub = rule.hub();
    String key = (rule.usesBike() ? "cargobike_" : "hubvan_") + rule.operator() + "_" + rule.chainId() + "_" + hub.id();
    var carrier = CarriersUtils.createCarrier(Id.create(key, Carrier.class));
    CarriersUtils.setCarrierMode(carrier, rule.deliveryMode());
    carrier.getCarrierCapabilities().setFleetSize(FleetSize.FINITE);
    for (int i = 1; i <= rule.bikeCount(); i++) {
      var vehicle =
          CarrierVehicle.Builder.newInstance(Id.createVehicleId(key + "_" + i), home, type)
              .setEarliestStart(rule.releaseAt())
              .setLatestEnd(Math.min(rule.bikeReturnBy(), hub.closeSeconds()))
              .build();
      CarriersUtils.addCarrierVehicle(carrier, vehicle);
    }
    var attrs = carrier.getAttributes();
    attrs.putAttribute("carrierType", "delivery");
    attrs.putAttribute("provider", rule.operator());
    attrs.putAttribute("operator", rule.operator());
    attrs.putAttribute("hubId", hub.id());
    attrs.putAttribute("sourceId", rule.sourceId());
    attrs.putAttribute("destinationHub", hub.id());
    attrs.putAttribute("waveId", rule.chainId());
    attrs.putAttribute("handlingSeconds", hub.handlingSeconds());
    attrs.putAttribute("handlingCostPerParcelEur", hub.handlingCostPerParcelEur());
    attrs.putAttribute("unloadBy", rule.unloadBy());
    attrs.putAttribute("releaseAt", rule.releaseAt());
    attrs.putAttribute("returnBy", rule.bikeReturnBy());
    attrs.putAttribute("serviceDayOffset", 0);
    attrs.putAttribute("maxTourM", rule.maxTourM());
    var profile = rule.bikeProfile();
    if (profile != null) {
      attrs.putAttribute("payloadKg", profile.payloadKg());
      attrs.putAttribute("serviceSecondsPerStop", profile.serviceSecondsPerStop());
      attrs.putAttribute("serviceSecondsPerParcel", profile.serviceSecondsPerParcel());
    }
    return carrier;
  }
}
