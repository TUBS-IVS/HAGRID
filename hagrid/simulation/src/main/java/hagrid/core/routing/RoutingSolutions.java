package hagrid.core.routing;

import com.graphhopper.jsprit.core.problem.job.Job;
import com.graphhopper.jsprit.core.problem.solution.VehicleRoutingProblemSolution;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.matsim.api.core.v01.Id;
import org.matsim.freight.carriers.Carrier;
import org.matsim.freight.carriers.CarrierPlan;
import org.matsim.freight.carriers.CarrierShipment;
import org.matsim.freight.carriers.Tour;
import org.matsim.freight.carriers.jsprit.MatsimJspritFactory;

/** Checks the actual MATSim tours before a carrier plan can be published or replaced. */
public final class RoutingSolutions {
  private RoutingSolutions() {}

  public static CarrierPlan completePlan(
      Carrier carrier, Collection<VehicleRoutingProblemSolution> solutions) {
    var candidates = solutions.stream()
        .sorted(Comparator.comparingDouble(VehicleRoutingProblemSolution::getCost)).toList();
    String failure = "no candidates";
    for (var candidate : candidates) {
      if (!candidate.getUnassignedJobs().isEmpty()) {
        failure = "unassigned " + candidate.getUnassignedJobs().stream().map(Job::getId).toList();
        continue;
      }
      var plan = MatsimJspritFactory.createPlan(candidate);
      failure = coverageError(carrier, plan);
      if (failure == null) {
        HAGRIDRouterUtils.recordUnassignedJobs(carrier, List.of());
        return plan;
      }
    }
    if (!candidates.isEmpty()) {
      HAGRIDRouterUtils.recordUnassignedJobs(carrier,
          candidates.getFirst().getUnassignedJobs().stream().map(Job::getId).toList());
    }
    throw new IncompletePlanException("Carrier " + carrier.getId() + " has no complete plan: " + failure);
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
        } else if (element instanceof Tour.ShipmentBasedActivity activity) {
          var shipment = activity.getShipment();
          var id = shipment.getId();
          if (activity instanceof Tour.Pickup) {
            if (!shipments.remove(id)) return "unexpected or repeated pickup " + id;
            onBoard.add(id);
          } else if (!onBoard.remove(id)) {
            return "delivery without matching pickup " + id;
          }
          if (shipment.getCapacityDemand() != carrier.getShipments().get(id).getCapacityDemand()) {
            return "changed shipment size for " + id;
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

  public static final class IncompletePlanException extends IllegalStateException {
    private IncompletePlanException(String message) {
      super(message);
    }
  }
}
