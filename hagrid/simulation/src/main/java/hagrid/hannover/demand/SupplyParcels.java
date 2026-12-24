package hagrid.hannover.demand;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import hagrid.core.util.Delivery;
import hagrid.core.util.Delivery.ParcelType;
import hagrid.hannover.demand.AllocationPlan.Group;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.matsim.freight.carriers.CarrierService;

/** Original parcel assignments and their representation on each transport service. */
final class SupplyParcels {
  private static final ObjectMapper JSON =
      new ObjectMapper().enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

  record Assignment(String operator, ParcelType segment, Group group) {}

  private final Map<String, Assignment> assignments = new HashMap<>();

  SupplyParcels(AllocationPlan plan) {
    plan.vanDeliveries().values().forEach(stops -> stops.forEach(stop -> add(stop, null)));
    plan.bikeGroups().forEach((group, stops) -> stops.forEach(stop -> add(stop.delivery(), group)));
  }

  private void add(Delivery delivery, Group group) {
    var assignment = new Assignment(delivery.getProvider(), delivery.getParcelType(), group);
    if ((assignment.segment() != ParcelType.B2B && assignment.segment() != ParcelType.B2C)
        || (group != null && !group.operator().equals(assignment.operator()))) {
      throw new IllegalStateException("Invalid parcel assignment " + assignment);
    }
    for (var parcel : delivery.getParcels()) {
      if (assignments.putIfAbsent(parcel.id(), assignment) != null) {
        throw new IllegalStateException("Duplicate allocation for parcel " + parcel.id());
      }
    }
  }

  Assignment assignment(String id) {
    var assignment = assignments.get(id);
    if (assignment == null) {
      throw new IllegalStateException("Unknown parcel " + id);
    }
    return assignment;
  }

  static List<String> bikeIds(List<AllocationPlan.BikeStop> stops) {
    return stops.stream()
        .flatMap(stop -> stop.delivery().getParcels().stream())
        .map(Delivery.Parcel::id)
        .toList();
  }

  private int businessCount(List<String> ids) {
    return (int) ids.stream().filter(id -> assignment(id).segment() == ParcelType.B2B).count();
  }

  void write(CarrierService service, List<String> ids) {
    int business = businessCount(ids);
    var attributes = service.getAttributes();
    attributes.putAttribute("b2b", business);
    attributes.putAttribute("b2c", ids.size() - business);
    try {
      attributes.putAttribute("parcelIds", JSON.writeValueAsString(ids));
    } catch (JsonProcessingException e) {
      throw new IllegalStateException("Cannot serialize parcels for " + service.getId(), e);
    }
  }

  List<String> read(CarrierService service) {
    var attributes = service.getAttributes();
    if (!(attributes.getAttribute("parcelIds") instanceof String json)) {
      throw new IllegalStateException("Missing parcelIds for " + service.getId());
    }
    var ids = new ArrayList<String>(service.getCapacityDemand());
    try {
      var values = JSON.readTree(json);
      if (!values.isArray() || values.isEmpty() || values.size() != service.getCapacityDemand()) {
        throw new IllegalStateException("Parcel count mismatch for " + service.getId());
      }
      for (var value : values) {
        if (!value.isTextual()) {
          throw new IllegalStateException("Invalid parcel ID for " + service.getId());
        }
        ids.add(value.textValue());
      }
    } catch (JsonProcessingException e) {
      throw new IllegalStateException("Invalid parcelIds for " + service.getId(), e);
    }
    int business = businessCount(ids);
    if (!Integer.valueOf(business).equals(attributes.getAttribute("b2b"))
        || !Integer.valueOf(ids.size() - business).equals(attributes.getAttribute("b2c"))) {
      throw new IllegalStateException("Parcel segment mismatch for " + service.getId());
    }
    return ids;
  }
}
