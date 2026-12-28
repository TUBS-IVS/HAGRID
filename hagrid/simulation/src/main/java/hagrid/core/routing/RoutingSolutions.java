package hagrid.core.routing;

import com.graphhopper.jsprit.core.problem.job.Job;
import com.graphhopper.jsprit.core.problem.solution.VehicleRoutingProblemSolution;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.network.Network;
import org.matsim.core.population.routes.NetworkRoute;
import org.matsim.freight.carriers.Carrier;
import org.matsim.freight.carriers.CarrierPlan;
import org.matsim.freight.carriers.CarrierShipment;
import org.matsim.freight.carriers.CarriersUtils;
import org.matsim.freight.carriers.Tour;
import org.matsim.freight.carriers.jsprit.MatsimJspritFactory;
import org.matsim.freight.carriers.jsprit.NetworkRouter;
import org.matsim.freight.carriers.jsprit.VRPTransportCosts;

/** Checks the actual MATSim tours before a carrier plan can be published or replaced. */
public final class RoutingSolutions {
  private RoutingSolutions() {}

  public static CarrierPlan completePlan(
      Carrier carrier, Collection<VehicleRoutingProblemSolution> solutions) {
    return completePlan(carrier, solutions, null);
  }

  /** Route candidates in cost order. The network times may differ from jsprit's time slices. */
  public static CarrierPlan completePlan(
      Carrier carrier,
      Collection<VehicleRoutingProblemSolution> solutions,
      VRPTransportCosts costs) {
    var candidates =
        solutions.stream()
            .sorted(Comparator.comparingDouble(VehicleRoutingProblemSolution::getCost))
            .toList();
    String failure = "no candidates";
    for (var candidate : candidates) {
      if (!candidate.getUnassignedJobs().isEmpty()) {
        failure = "unassigned " + candidate.getUnassignedJobs().stream().map(Job::getId).toList();
        continue;
      }
      var plan = MatsimJspritFactory.createPlan(candidate);
      failure = coverageError(carrier, plan);
      if (failure == null && costs != null) {
        NetworkRouter.routePlan(plan, costs);
        failure = scheduleError(carrier, plan, costs);
      }
      if (failure == null) {
        HAGRIDRouterUtils.recordUnassignedJobs(carrier, List.of());
        return plan;
      }
    }
    if (!candidates.isEmpty()) {
      HAGRIDRouterUtils.recordUnassignedJobs(
          carrier, candidates.getFirst().getUnassignedJobs().stream().map(Job::getId).toList());
    }
    throw new IncompletePlanException(
        "Carrier " + carrier.getId() + " has no complete plan: " + failure);
  }

  /** Recheck a previous candidate with the current network before using it as a fallback. */
  public static boolean rerouteIfComplete(
      Carrier carrier, CarrierPlan plan, VRPTransportCosts costs) {
    if (!coversAllJobs(carrier, plan)) return false;
    NetworkRouter.routePlan(plan, costs);
    return isScheduleFeasible(carrier, plan, costs);
  }

  /** Check already routed times, including waiting, service and the return to base. */
  public static boolean isScheduleFeasible(Carrier carrier, CarrierPlan plan, VRPTransportCosts costs) {
    return scheduleError(carrier, plan, costs) == null;
  }

  private static String scheduleError(Carrier carrier, CarrierPlan plan, VRPTransportCosts costs) {
    var overtime = hagrid.core.Overtime.forCarrier(carrier);
    Object limit = carrier.getAttributes().getAttribute("maxTourM");
    Object payload = carrier.getAttributes().getAttribute("payloadKg");
    boolean finiteWave = limit != null
        || "microhub_feeder".equals(carrier.getAttributes().getAttribute("supplyStage"));
    var used = finiteWave ? new HashSet<String>() : null;
    for (var scheduled : plan.getScheduledTours()) {
      var vehicle = scheduled.getVehicle();
      if (finiteWave && (!carrier.getCarrierCapabilities().getCarrierVehicles().containsKey(vehicle.getId())
          || !used.add(vehicle.getId().toString()))) {
        return "missing or reused vehicle " + vehicle.getId();
      }
      double distance = 0;
      int parcels = 0;
      double kg = 0;
      double departure = scheduled.getDeparture();
      if (!Double.isFinite(departure) || departure < vehicle.getEarliestStartTime()) {
        return "invalid departure for " + vehicle.getId() + " at " + departure;
      }
      double time = departure;
      for (var element : scheduled.getTour().getTourElements()) {
        if (element instanceof Tour.Leg leg) {
          double travel = leg.getExpectedTransportTime();
          if (!Double.isFinite(travel) || travel < 0)
            return "invalid travel time for " + vehicle.getId();
          time += travel;
          if (limit != null) {
            distance += legDistance(leg, costs.getNetwork());
          }
        } else if (element instanceof Tour.TourActivity activity) {
          if (finiteWave && activity instanceof Tour.ServiceActivity service) {
            parcels += service.getService().getCapacityDemand();
            if (payload instanceof Number max) {
              kg += BikePayload.kg(carrier.getServices().get(service.getService().getId()));
              if (kg > max.doubleValue() + 1e-9) {
                return "payload exceeded for " + vehicle.getId();
              }
            }
          }
          var window = activity.getTimeWindow();
          time = Math.max(time, window.getStart());
          if (time > window.getEnd() + 1e-6) {
            return "arrival at "
                + activity.getLocation()
                + " at "
                + time
                + " after "
                + window.getEnd();
          }
          time += activity.getDuration();
        }
      }
      if (limit instanceof Number max && distance > max.doubleValue() + 1e-6) {
        return "tour length " + distance + " m exceeds " + max + " m for " + vehicle.getId();
      }
      if (finiteWave && parcels > vehicle.getType().getCapacity().getOther()) {
        return "parcel capacity exceeded for " + vehicle.getId();
      }
      double deadline =
          Math.min(vehicle.getLatestEndTime(), departure
              + overtime.limit(vehicle.getType().getId().toString(), HAGRIDRouterUtils.MAXROUTEDURATION));
      if (!Double.isFinite(time) || time > deadline + 1e-6) {
        return "return of " + vehicle.getId() + " at " + time + " exceeds deadline " + deadline;
      }
    }
    return null;
  }

  // MATSim Freight omits the distance on nonempty network routes. Count the destination
  // once and exclude the origin, exactly as for travel time, including the final depot leg.
  private static double legDistance(Tour.Leg leg, Network network) {
    if (!(leg.getRoute() instanceof NetworkRoute route)) {
      throw new IllegalStateException("A range-limited vehicle requires a network route");
    }
    if (route.getLinkIds().isEmpty() && route.getStartLinkId().equals(route.getEndLinkId())) {
      return 0;
    }
    double distance = network.getLinks().get(route.getEndLinkId()).getLength();
    for (var id : route.getLinkIds()) {
      distance += network.getLinks().get(id).getLength();
    }
    return distance;
  }

  public static boolean coversAllJobs(Carrier carrier, CarrierPlan plan) {
    return coverageError(carrier, plan) == null;
  }

  private static String coverageError(Carrier carrier, CarrierPlan plan) {
    var remaining = new HashSet<>(carrier.getServices().keySet());
    var shipments = new HashSet<>(carrier.getShipments().keySet());
    for (var tour : plan.getScheduledTours()) {
      Set<Id<CarrierShipment>> onBoard = new HashSet<>();
      for (var element : tour.getTour().getTourElements()) {
        if (element instanceof Tour.ServiceActivity activity) {
          var service = activity.getService();
          var id = service.getId();
          if (!remaining.remove(id)) return "unexpected or repeated service " + id;
          var requested = carrier.getServices().get(id);
          if (!requested.getLocationLinkId().equals(service.getLocationLinkId())) {
            return "changed delivery link for " + id;
          }
          if (service.getCapacityDemand() != requested.getCapacityDemand()) {
            return "changed parcel count for " + id;
          }
          if (requested != service
              && (requested.getServiceDuration() != service.getServiceDuration()
                  || !requested
                      .getServiceStartTimeWindow()
                      .equals(service.getServiceStartTimeWindow())
                  || !sameSkills(CarriersUtils.getSkills(requested), CarriersUtils.getSkills(service)))) {
            return "changed service requirements for " + id;
          }
        } else if (element instanceof Tour.ShipmentBasedActivity activity) {
          var shipment = activity.getShipment();
          var id = shipment.getId();
          if (activity instanceof Tour.Pickup) {
            if (!shipments.remove(id)) return "unexpected or repeated pickup " + id;
            onBoard.add(id);
          } else if (!onBoard.remove(id)) {
            return "delivery without matching pickup " + id;
          }
          var requested = carrier.getShipments().get(id);
          if (shipment != requested
              && (shipment.getCapacityDemand() != requested.getCapacityDemand()
                  || !shipment.getPickupLinkId().equals(requested.getPickupLinkId())
                  || !shipment.getDeliveryLinkId().equals(requested.getDeliveryLinkId())
                  || shipment.getPickupServiceTime() != requested.getPickupServiceTime()
                  || shipment.getDeliveryServiceTime() != requested.getDeliveryServiceTime()
                  || !shipment
                      .getPickupStartingTimeWindow()
                      .equals(requested.getPickupStartingTimeWindow())
                  || !shipment
                      .getDeliveryStartingTimeWindow()
                      .equals(requested.getDeliveryStartingTimeWindow())
                  || !sameSkills(CarriersUtils.getSkills(requested), CarriersUtils.getSkills(shipment)))) {
            return "changed shipment requirements for " + id;
          }
        }
      }
      if (!onBoard.isEmpty()) return "undelivered shipments " + onBoard;
    }
    if (!remaining.isEmpty() || !shipments.isEmpty()) {
      return "missing services " + remaining + ", missing shipments " + shipments;
    }
    return null;
  }

  // jsprit 1.8 trims and lowercases skills and returns them as an unordered set.
  private static boolean sameSkills(Collection<String> expected, Collection<String> actual) {
    if (expected.equals(actual)) return true;
    return normalizedSkills(expected).equals(normalizedSkills(actual));
  }

  /** jsprit treats skills as a case-insensitive set, including when restoring a cache entry. */
  public static Set<String> normalizedSkills(Collection<String> skills) {
    var result = new HashSet<String>();
    for (String skill : skills) result.add(skill.trim().toLowerCase(java.util.Locale.ROOT));
    return result;
  }

  public static final class IncompletePlanException extends IllegalStateException {
    private IncompletePlanException(String message) {
      super(message);
    }
  }
}
