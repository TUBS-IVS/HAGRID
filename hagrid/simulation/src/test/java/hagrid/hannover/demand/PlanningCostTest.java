package hagrid.hannover.demand;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.graphhopper.jsprit.core.problem.Location;
import com.graphhopper.jsprit.core.problem.vehicle.Vehicle;
import com.graphhopper.jsprit.core.problem.vehicle.VehicleImpl;
import com.graphhopper.jsprit.core.problem.vehicle.VehicleTypeImpl;
import hagrid.core.routing.PlanningTransportCosts;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.matsim.api.core.v01.Coord;
import org.matsim.api.core.v01.Id;
import org.matsim.core.config.ConfigUtils;
import org.matsim.core.network.NetworkChangeEvent;
import org.matsim.core.network.NetworkUtils;
import org.matsim.core.network.TimeDependentNetwork;
import org.matsim.freight.carriers.CarrierVehicleTypes;
import org.matsim.freight.carriers.jsprit.NetworkBasedTransportCosts;
import org.matsim.vehicles.VehicleType;
import org.matsim.vehicles.VehicleUtils;

class PlanningCostTest {
  private static final Location START = Location.newInstance("depot");
  private static final Location END = Location.newInstance("stop");

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void staticPathsAreSharedAcrossTimeButNotDirectionsOrVehicleTypes(boolean transfer) {
    var costs = costs(transfer, false);
    var paths = countPaths(costs);
    var van = vehicle("van", 20);
    for (int time = 0; time < 86400; time += 1800) {
      assertEquals(transfer ? 11 : 10, costs.getTransportTime(START, END, time, null, van));
      assertEquals(100, costs.getTransportCost(START, END, time, null, van));
      assertEquals(100, costs.getDistance(START, END, time, van));
      assertEquals(transfer ? 11 : 10, costs.getBackwardTransportTime(START, END, time, null, van));
    }
    assertEquals(1, paths.get());
    costs.getTransportTime(END, START, 0, null, van);
    assertEquals(2, paths.get());
    assertEquals(transfer ? 21 : 20,
        costs.getTransportTime(START, END, 0, null, vehicle("truck", 5)));
    assertEquals(3, paths.get());
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void speedChangesKeepTheHalfHourResolution(boolean transfer) {
    var costs = costs(transfer, true);
    var paths = countPaths(costs);
    var van = vehicle("van", 20);
    assertEquals(transfer ? 11 : 10, costs.getTransportTime(START, END, 0, null, van));
    assertEquals(transfer ? 11 : 10, costs.getTransportTime(START, END, 1799, null, van));
    assertEquals(transfer ? 21 : 20, costs.getTransportTime(START, END, 1800, null, van));
    assertEquals(2, paths.get());
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void distanceIncludesDestinationAndExcludesOriginForEveryFirstQuery(boolean transfer) {
    for (int first = 0; first < 3; first++) {
      var costs = costs(transfer, false);
      costs.getNetwork().getLinks().get(Id.createLinkId("depot")).setLength(20);
      var van = vehicle("van", 20);
      if (first == 0) costs.getTransportTime(START, END, 0, null, van);
      if (first == 1) costs.getTransportCost(START, END, 0, null, van);
      assertEquals(100, costs.getDistance(START, END, 0, van));
      assertEquals(20, costs.getDistance(END, START, 0, van));
      assertEquals(0, costs.getDistance(END, END, 0, van));
    }
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void onlyStaticShortestDistanceUsesTheVanForNeighbourhoodCosts(boolean transfer) {
    var van = vehicle("van", 20);
    var costs = costs(transfer, false).forVehicles(List.of(van));
    var paths = countPaths(costs);
    var stop = costs.getNetwork().getLinks().get(Id.createLinkId("stop"));
    stop.setFreespeed(50);
    assertEquals(100, costs.getTransportCost(START, END, 0, null, null));
    assertEquals(transfer ? 6 : 5, costs.getTransportTime(START, END, 0, null, van));
    assertEquals(transfer ? 2 : 1, paths.get());
    assertEquals(transfer ? 3 : 2, costs.getTransportTime(START, END, 0, null, null));
    assertEquals(2, paths.get());
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void backwardsReplaysTheEarlierSliceWhenNewSpeedPreventsAnOnTimeArrival(boolean transfer) {
    var costs = costs(transfer, true);
    var van = vehicle("van", 20);
    double departure = 1815 - costs.getBackwardTransportTime(START, END, 1815, null, van);
    assertEquals(Math.nextDown(1800.0), departure);
    assertEquals(transfer ? 11 : 10, costs.getTransportTime(START, END, departure, null, van));
  }

  @Test
  void neighbourhoodUsesMetresAndTheVanKeepsItsMonetaryCosts() {
    var van = vehicle("van", 20);
    var costs = costs(false, false, 0.003).forVehicles(List.of(van));
    var paths = countPaths(costs);
    assertEquals(100, costs.getTransportCost(START, END, 0, null, null));
    assertEquals(0.3, costs.getTransportCost(START, END, 0, null, van), 1e-10);
    assertEquals(100, costs.getDistance(START, END, 0, van));
    assertEquals(1, paths.get());
  }

  @Test
  void timeCostsAndHeterogeneousFleetsKeepTheDefaultProfile() {
    var expensive = VehicleTypeImpl.Builder.newInstance("van").setCostPerTransportTime(1).build();
    var timed = VehicleImpl.Builder.newInstance("timed").setStartLocation(START)
        .setType(expensive).build();
    var mixed = List.<Vehicle>of(
        vehicle("van", 20), vehicle("truck", 5));
    var base = costs(false, false);
    assertEquals(base, base.forVehicles(List.of(timed)));
    assertEquals(base, base.forVehicles(mixed));
    var dynamic = costs(false, true);
    assertEquals(dynamic, dynamic.forVehicles(List.of(vehicle("van", 20))));
  }

  private static VehicleImpl vehicle(String id, double speed) {
    var type = VehicleTypeImpl.Builder.newInstance(id).setMaxVelocity(speed).build();
    return VehicleImpl.Builder.newInstance(id).setStartLocation(START).setType(type).build();
  }

  private static PlanningTransportCosts costs(boolean transfer, boolean dynamic) {
    return costs(transfer, dynamic, 1.0);
  }

  private static PlanningTransportCosts costs(boolean transfer, boolean dynamic, double perMeter) {
    var config = ConfigUtils.createConfig().network();
    config.setTimeVariantNetwork(dynamic);
    var network = NetworkUtils.createNetwork(config);
    var a = NetworkUtils.createAndAddNode(network, Id.createNodeId("a"), new Coord(0, 0));
    var b = NetworkUtils.createAndAddNode(network, Id.createNodeId("b"), new Coord(100, 0));
    NetworkUtils.createAndAddLink(network, Id.createLinkId("depot"), a, b, 100, 10, 1000, 1);
    var stop = NetworkUtils.createAndAddLink(network, Id.createLinkId("stop"), b, a, 100, 10, 1000, 1);
    if (dynamic) {
      var change = new NetworkChangeEvent(1800);
      change.addLink(stop);
      change.setFreespeedChange(new NetworkChangeEvent.ChangeValue(
          NetworkChangeEvent.ChangeType.ABSOLUTE_IN_SI_UNITS, 5));
      ((TimeDependentNetwork) network).addNetworkChangeEvent(change);
    }
    var types = new CarrierVehicleTypes();
    for (String id : List.of("van", "truck")) {
      var type = VehicleUtils.createVehicleType(Id.create(id, VehicleType.class));
      type.setMaximumVelocity(id.equals("van") ? 20 : 5);
      type.getCostInformation().setCostsPerMeter(perMeter).setCostsPerSecond(0.0).setFixedCost(10.0);
      types.getVehicleTypes().put(type.getId(), type);
    }
    return transfer ? CarrierRouter.createTransferCosts(network, types)
        : CarrierRouter.createNetworkCosts(network, types);
  }

  private static AtomicInteger countPaths(PlanningTransportCosts costs) {
    var paths = new AtomicInteger();
    costs.getInternalListeners().add(new NetworkBasedTransportCosts.InternalLeastCostPathCalculatorListener() {
      @Override
      public void startCalculation(long routerId) {
        paths.incrementAndGet();
      }

      @Override
      public void endCalculation(long routerId) {}
    });
    return paths;
  }
}