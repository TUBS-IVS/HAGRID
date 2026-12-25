package hagrid.core.routing;

import com.graphhopper.jsprit.core.problem.constraint.ConstraintManager;
import com.graphhopper.jsprit.core.problem.constraint.HardRouteConstraint;
import java.util.HashMap;
import org.matsim.freight.carriers.Carrier;
import org.matsim.freight.carriers.CarrierService;

/** Keep MATSim's parcel demand intact and check the independent mass limit for deliveries. */
public final class BikePayload {
  private BikePayload() {}

  public static double kg(CarrierService service) {
    if (service != null && service.getAttributes().getAttribute("cargoKg") instanceof Number value
        && Double.isFinite(value.doubleValue()) && value.doubleValue() >= 0) {
      return value.doubleValue();
    }
    throw new IllegalArgumentException("Invalid or missing cargoKg for " + service);
  }

  static void constrain(Carrier carrier, ConstraintManager constraints) {
    if (!(carrier.getAttributes().getAttribute("payloadKg") instanceof Number limit)) return;
    double max = limit.doubleValue();
    if (!Double.isFinite(max) || max <= 0) throw new IllegalArgumentException("Invalid payloadKg");
    var weights = new HashMap<String, Double>();
    carrier.getServices().forEach((id, service) -> weights.put(id.toString(), kg(service)));
    if (weights.values().stream().mapToDouble(Double::doubleValue).sum() <= max + 1e-9) return;
    HardRouteConstraint fits = insertion -> {
      double total = weights.get(insertion.getJob().getId());
      for (var job : insertion.getRoute().getTourActivities().getJobs()) {
        total += weights.get(job.getId());
        if (total > max + 1e-9) return false;
      }
      return total <= max + 1e-9;
    };
    constraints.addConstraint(fits);
  }
}
