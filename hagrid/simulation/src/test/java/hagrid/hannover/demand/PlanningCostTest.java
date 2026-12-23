package hagrid.hannover.demand;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.graphhopper.jsprit.core.problem.Location;
import com.graphhopper.jsprit.core.problem.vehicle.VehicleImpl;
import com.graphhopper.jsprit.core.problem.vehicle.VehicleTypeImpl;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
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

  private static VehicleImpl vehicle(String id, double speed) {
    var type = VehicleTypeImpl.Builder.newInstance(id).setMaxVelocity(speed).build();
    return VehicleImpl.Builder.newInstance(id).setStartLocation(START).setType(type).build();
  }

  private static NetworkBasedTransportCosts costs(boolean transfer, boolean dynamic) {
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
      type.getCostInformation().setCostsPerMeter(1.0).setCostsPerSecond(0.0).setFixedCost(10.0);
      types.getVehicleTypes().put(type.getId(), type);
    }
    return transfer ? CarrierRouter.createTransferCosts(network, types)
        : CarrierRouter.createNetworkCosts(network, types);
  }

  private static AtomicInteger countPaths(NetworkBasedTransportCosts costs) {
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