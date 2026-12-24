package hagrid.core.routing;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import org.matsim.api.core.v01.Scenario;
import org.matsim.api.core.v01.TransportMode;
import org.matsim.api.core.v01.network.Network;
import org.matsim.core.config.Config;
import org.matsim.core.config.ConfigUtils;
import org.matsim.core.router.util.TravelTime;
import org.matsim.freight.carriers.Carriers;
import org.matsim.freight.carriers.FreightCarriersConfigGroup;
import org.matsim.freight.carriers.jsprit.VRPTransportCosts;
import org.matsim.vehicles.VehicleType;

public class ZoneBasedTransportCostsFactory implements VRPTransportCostsFactory {
  private final Scenario scenario;
  private final Carriers carriers;
  private final Map<String, TravelTime> travelTimes;
  private final Config config;
  private final boolean zoneBasedCachingEnabled;
  private final double zoneBasedEuclideanThresholdMeters;

  public ZoneBasedTransportCostsFactory(
      Scenario scenario,
      Carriers carriers,
      Map<String, TravelTime> travelTimes,
      Config config,
      boolean zoneBasedCachingEnabled,
      double zoneBasedEuclideanThresholdMeters) {
    this.scenario = scenario;
    this.carriers = carriers;
    this.travelTimes = travelTimes;
    this.config = config;
    this.zoneBasedCachingEnabled = zoneBasedCachingEnabled;
    this.zoneBasedEuclideanThresholdMeters = zoneBasedEuclideanThresholdMeters;
  }

  @Override
  public Map<String, VRPTransportCosts> createVRPTransportCostsWithModeCongestedTravelTime() {
    FreightCarriersConfigGroup freightConfigGroup =
        ConfigUtils.addOrGetModule(config, FreightCarriersConfigGroup.class);
    Map<String, Set<VehicleType>> fleets = new HashMap<>();
    Map<String, Network> networks = new HashMap<>();
    for (var carrier : carriers.getCarriers().values()) {
      String mode = ModeNetworks.modeOf(carrier);
      String key = ModeNetworks.CARGO_BIKE.equals(mode) ? "bikeNetwork" : "carNetwork";
      Network network = (Network) scenario.getScenarioElement(key);
      if (network == null || travelTimes.get(mode) == null) {
        throw new IllegalStateException(
            "Missing routing network or travel times for carrier "
                + carrier.getId()
                + " in mode "
                + mode);
      }
      networks.put(mode, network);
      var fleet = fleets.computeIfAbsent(mode, ignored -> new HashSet<>());
      for (var vehicle : carrier.getCarrierCapabilities().getCarrierVehicles().values()) {
        fleet.add(vehicle.getType());
      }
    }

    Map<String, VRPTransportCosts> costs = new HashMap<>();
    fleets.forEach(
        (mode, fleet) -> {
          boolean bike = ModeNetworks.CARGO_BIKE.equals(mode);
          TravelTime profile = travelTimes.get(mode);
          var builder =
              ZoneBasedTransportCosts.Builder.newInstance(networks.get(mode), fleet)
                  .setTimeSliceWidth(freightConfigGroup.getTravelTimeSliceWidth());
          if (bike) {
            builder.setTravelTime(
                (link, time, person, vehicle) -> {
                  double speed =
                      Math.min(link.getFreespeed(time), vehicle.getType().getMaximumVelocity());
                  return Math.max(
                      link.getLength() / speed,
                      profile.getLinkTravelTime(link, time, person, vehicle));
                });
          } else {
            builder.setTravelTime(profile);
            if (zoneBasedCachingEnabled) {
              builder.enableZoneBasedCaching(true);
              builder.setZoneBasedEuclideanThreshold(zoneBasedEuclideanThresholdMeters);
            }
          }
          costs.put(mode, builder.build());
        });
    return costs;
  }

  @Override
  public VRPTransportCosts createVRPTransportCosts() {
    FreightCarriersConfigGroup freightConfigGroup =
        ConfigUtils.addOrGetModule(config, FreightCarriersConfigGroup.class);
    Set<VehicleType> vehicleTypes = new HashSet<>();
    carriers
        .getCarriers()
        .values()
        .forEach(
            carrier -> vehicleTypes.addAll(carrier.getCarrierCapabilities().getVehicleTypes()));

    ZoneBasedTransportCosts.Builder zoneBuilder =
        ZoneBasedTransportCosts.Builder.newInstance(scenario.getNetwork(), vehicleTypes);
    zoneBuilder.setTimeSliceWidth(freightConfigGroup.getTravelTimeSliceWidth());
    zoneBuilder.setTravelTime(travelTimes.get(TransportMode.car));

    if (zoneBasedCachingEnabled) {
      zoneBuilder.enableZoneBasedCaching(true);
      zoneBuilder.setZoneBasedEuclideanThreshold(zoneBasedEuclideanThresholdMeters);
    }

    // Create ZoneBasedTransportCosts, which uses the shared cache
    return zoneBuilder.build();
  }
}
