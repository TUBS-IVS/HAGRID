package hagrid.hannover.demand;

import hagrid.hannover.demand.AllocationPlan.Group;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.matsim.freight.carriers.Carrier;
import org.matsim.freight.carriers.Carriers;
import org.matsim.freight.carriers.CarriersUtils;
import org.matsim.utils.objectattributes.attributable.Attributable;

/** Trace every final assignment backwards to exactly one external inbound service. */
public final class ParcelFlowBalance {
  private ParcelFlowBalance() {}

  public static void verify(Carriers deliveries, Carriers supply, AllocationPlan plan) {
    var parcels = new SupplyParcels(plan);
    Map<String, String> requiredAt = new HashMap<>();
    for (var carrier : deliveries.getCarriers().values()) {
      String depot = text(carrier, "hubId");
      String provider = text(carrier, "provider");
      Group bike =
          "cargobike".equals(CarriersUtils.getCarrierMode(carrier)) ? group(carrier) : null;
      for (var service : carrier.getServices().values()) {
        for (String id : parcels.read(service)) {
          var expected = parcels.assignment(id);
          if (!expected.operator().equals(provider)
              || !Objects.equals(expected.group(), bike)
              || (bike != null && !bike.hubId().equals(depot))) {
            throw new IllegalStateException(
                "Wrong final assignment for parcel " + id + " at " + depot);
          }
          if (requiredAt.putIfAbsent(id, bike == null ? depot : bike.sourceId()) != null) {
            throw new IllegalStateException("Duplicate final delivery for parcel " + id);
          }
        }
      }
    }
    int expectedCount = plan.vanCount() + plan.bikeCount();
    if (requiredAt.size() != expectedCount) {
      throw new IllegalStateException(
          "Expected " + expectedCount + " final parcels, got " + requiredAt.size());
    }

    // A transfer changes the required inbound destination. Inbound services can be split
    // across several entry directions and can occur before transfers in the XML.
    Set<String> fed = new HashSet<>();
    Set<String> transferred = new HashSet<>();
    for (var carrier : supply.getCarriers().values()) {
      String stage = text(carrier, "supplyStage");
      if ("inbound".equals(stage)) {
        continue;
      }
      String origin = text(carrier, "hubId");
      Group feeder = "microhub_feeder".equals(stage) ? group(carrier) : null;
      if (feeder == null && !"transfer".equals(stage)) {
        throw new IllegalStateException(
            "Unknown supply stage " + stage + " for " + carrier.getId());
      }
      for (var service : carrier.getServices().values()) {
        String destination = text(service, "destinationHub");
        for (String id : parcels.read(service)) {
          var expected = parcels.assignment(id);
          checkOperator(carrier, id, expected.operator());
          if (feeder != null) {
            if (!feeder.equals(expected.group())
                || !origin.equals(feeder.sourceId())
                || !destination.equals(feeder.hubId())
                || !fed.add(id)) {
              throw new IllegalStateException(
                  "Invalid feeder for parcel " + id + " to " + destination);
            }
          } else if (origin.equals(destination)
              || !transferred.add(id)
              || !requiredAt.replace(id, destination, origin)) {
            throw new IllegalStateException(
                "Invalid transfer for parcel " + id + " to " + destination);
          }
        }
      }
    }
    if (fed.size() != plan.bikeCount()) {
      throw new IllegalStateException(
          "Expected " + plan.bikeCount() + " feeder parcels, got " + fed.size());
    }
    for (var carrier : supply.getCarriers().values()) {
      if (!"inbound".equals(text(carrier, "supplyStage"))) {
        continue;
      }
      String hub = text(carrier, "hubId");
      for (var service : carrier.getServices().values()) {
        String destination = text(service, "destinationHub");
        for (String id : parcels.read(service)) {
          checkOperator(carrier, id, parcels.assignment(id).operator());
          if (!hub.equals(destination) || !requiredAt.remove(id, destination)) {
            throw new IllegalStateException(
                "Invalid inbound for parcel " + id + " to " + destination);
          }
        }
      }
    }
    if (!requiredAt.isEmpty()) {
      var missing = requiredAt.entrySet().iterator().next();
      throw new IllegalStateException(
          "Missing inbound for parcel " + missing.getKey() + " at " + missing.getValue());
    }
  }

  private static void checkOperator(Carrier carrier, String id, String expected) {
    String provider = text(carrier, "provider");
    if (!provider.equals(expected) && !("dp/dhl".equals(provider) && "dhl".equals(expected))) {
      throw new IllegalStateException("Wrong supply operator " + provider + " for parcel " + id);
    }
  }

  private static Group group(Carrier carrier) {
    return new Group(
        text(carrier, "operator"),
        text(carrier, "sourceId"),
        text(carrier, "destinationHub"),
        text(carrier, "waveId"));
  }

  private static String text(Attributable item, String key) {
    if (item.getAttributes().getAttribute(key) instanceof String value && !value.isBlank()) {
      return value;
    }
    throw new IllegalStateException("Missing " + key + " for " + item);
  }
}
