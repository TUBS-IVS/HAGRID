package hagrid.core.routing;

import com.graphhopper.jsprit.core.problem.Location;
import com.graphhopper.jsprit.core.problem.driver.Driver;
import com.graphhopper.jsprit.core.problem.vehicle.Vehicle;
import java.util.Collection;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.network.Network;
import org.matsim.core.network.TimeDependentNetwork;
import org.matsim.core.router.speedy.SpeedyALTFactory;
import org.matsim.core.router.util.LeastCostPathCalculator;
import org.matsim.core.router.util.TravelTime;
import org.matsim.freight.carriers.CarrierVehicleTypes;
import org.matsim.freight.carriers.jsprit.NetworkBasedTransportCosts;
import org.matsim.freight.carriers.jsprit.VRPTransportCosts;

/** Adapts the pinned MATSim Freight distance convention and jsprit's vehicle-free costs. */
public final class PlanningTransportCosts implements VRPTransportCosts {
  private final NetworkBasedTransportCosts delegate;
  private final int timeSliceWidth;
  private final boolean staticDistanceRouting;
  private final Vehicle distanceVehicle;

  // Step A uses free-flow speeds without tolls. Reuse a single path per direction and
  // vehicle type only if there are no scheduled speed changes on the planning network.
  public static int planningTimeSlice(Network network) {
    return network instanceof TimeDependentNetwork timed && timed.getNetworkChangeEvents().isEmpty()
        ? Integer.MAX_VALUE
        : 1800;
  }

  public static PlanningTransportCosts create(Network network, CarrierVehicleTypes vehicleTypes) {
    // Share immutable graph and landmarks within this run. Each worker keeps its own search state.
    SpeedyALTFactory factory = new SpeedyALTFactory();
    int slice = planningTimeSlice(network);
    var delegate =
        NetworkBasedTransportCosts.Builder.newInstance(
                network, vehicleTypes.getVehicleTypes().values())
            .setTimeSliceWidth(slice)
            .setThreadSafeLeastCostPathCalculatorFactory(
                (net, disutility, travelTime) -> {
                  // MATSim 2025 checks and fills the factory caches in separate operations.
                  synchronized (factory) {
                    return factory.createPathCalculator(net, disutility, travelTime);
                  }
                })
            .build();
    return new PlanningTransportCosts(delegate, slice, true);
  }

  public PlanningTransportCosts(
      NetworkBasedTransportCosts delegate, int timeSliceWidth, boolean distanceRouting) {
    this(delegate, timeSliceWidth, distanceRouting, null);
  }

  private PlanningTransportCosts(
      NetworkBasedTransportCosts delegate,
      int timeSliceWidth,
      boolean distanceRouting,
      Vehicle distanceVehicle) {
    if (timeSliceWidth <= 0) throw new IllegalArgumentException("Invalid time slice");
    this.timeSliceWidth = timeSliceWidth;
    this.delegate = delegate;
    this.staticDistanceRouting = distanceRouting && timeSliceWidth == Integer.MAX_VALUE;
    this.distanceVehicle = distanceVehicle;
  }

  /** A carrier-local view. Never change the shared provider while other workers are solving. */
  public PlanningTransportCosts forVehicles(Collection<Vehicle> vehicles) {
    if (!staticDistanceRouting || vehicles.isEmpty()) return this;
    Vehicle reference = vehicles.iterator().next();
    var type = reference.getType();
    var rates = type.getVehicleCostParams();
    if (!(rates.perDistanceUnit > 0)
        || !Double.isFinite(rates.perDistanceUnit)
        || rates.perTransportTimeUnit != 0
        || vehicles.stream().anyMatch(v -> !type.equals(v.getType()))) {
      return this;
    }
    return new PlanningTransportCosts(delegate, timeSliceWidth, true, reference);
  }

  @Override
  public double getTransportCost(
      Location from, Location to, double time, Driver driver, Vehicle v) {
    // The neighbourhood metric is metres. A positive constant rate selects the same
    // shortest path, but the monetary amount and capped travel time are vehicle-specific.
    if (v == null && distanceVehicle != null) return getDistance(from, to, time, distanceVehicle);
    return delegate.getTransportCost(from, to, time, driver, v);
  }

  @Override
  public double getDistance(Location from, Location to, double time, Vehicle v) {
    if (from.getId().equals(to.getId())) return 0;
    double raw = delegate.getDistance(from, to, time, v == null ? distanceVehicle : v);
    if (raw == Double.MAX_VALUE) return raw;
    // Freight 2025 caches the origin plus the intermediate links in all three getters.
    // Time, cost and QSim entries instead include the destination.
    var links = getNetwork().getLinks();
    return raw
        - links.get(Id.createLinkId(from.getId())).getLength()
        + links.get(Id.createLinkId(to.getId())).getLength();
  }

  @Override
  public double getTransportTime(
      Location from, Location to, double time, Driver driver, Vehicle v) {
    return delegate.getTransportTime(from, to, time, driver, v);
  }

  @Override
  public double getBackwardTransportCost(
      Location from, Location to, double time, Driver d, Vehicle v) {
    double departure =
        timeSliceWidth == Integer.MAX_VALUE
            ? time
            : time - getBackwardTransportTime(from, to, time, d, v);
    return getTransportCost(from, to, departure, d, v);
  }

  @Override
  public double getBackwardTransportTime(
      Location from, Location to, double time, Driver d, Vehicle v) {
    if (timeSliceWidth == Integer.MAX_VALUE) {
      return delegate.getBackwardTransportTime(from, to, time, d, v);
    }
    return ZoneBasedTransportCosts.backwardDuration(this, timeSliceWidth, from, to, time, d, v);
  }

  @Override
  public Network getNetwork() {
    return delegate.getNetwork();
  }

  @Override
  public LeastCostPathCalculator getRouter() {
    return delegate.getRouter();
  }

  @Override
  public TravelTime getTravelTime() {
    return delegate.getTravelTime();
  }

  public Collection<NetworkBasedTransportCosts.InternalLeastCostPathCalculatorListener>
      getInternalListeners() {
    return delegate.getInternalListeners();
  }
}
