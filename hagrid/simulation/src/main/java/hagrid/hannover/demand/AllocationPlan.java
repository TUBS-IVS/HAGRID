package hagrid.hannover.demand;

import hagrid.core.util.Delivery;
import hagrid.core.util.Delivery.Parcel;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.network.Link;

/** One final-mile assignment per parcel. Reserve deliveries are also included in the van output. */
public final class AllocationPlan {
  public record Group(String operator, String sourceId, String hubId, String chainId) {}

  public record BikeStop(Delivery delivery, Id<Link> customerLink) {}

  public record Reserve(Delivery delivery, Group group, Reason reason) {}

  public enum Reason {
    NO_SERVICE_LINK,
    OUT_OF_RANGE,
    NO_RETURN_PATH,
    PARCEL_WEIGHT,
    PAYLOAD_KG,
    SHIFT_TIME,
    HUB_CAPACITY,
    FLEET_CAPACITY,
    BIKE_PLAN_INFEASIBLE
  }

  /** Absent decisions mean regular vans. A decision without a rejection reason means bike. */
  record Decision(Group group, Id<Link> customerLink, int bikeCapacity, Reason reason, int load) {
    Decision(Group group, Id<Link> customerLink, int bikeCapacity, Reason reason) {
      this(group, customerLink, bikeCapacity, reason, 0);
    }

    static Decision reject(Group group, Reason reason) {
      return new Decision(group, null, 0, reason);
    }
  }

  private final Map<String, List<Delivery>> original;
  private final Map<String, Decision> decisions;
  private final Map<String, ArrayList<Delivery>> vans = new LinkedHashMap<>();
  private final Map<Group, List<BikeStop>> bikes = new LinkedHashMap<>();
  private final Map<String, Integer> sources = new TreeMap<>();
  private final List<Reserve> reserve = new ArrayList<>();
  private int vanCount;
  private int bikeCount;
  private int reserveCount;

  AllocationPlan(Map<String, List<Delivery>> original, Map<String, Decision> decisions) {
    this.original = original;
    this.decisions = decisions;
    original.forEach((key, deliveries) -> deliveries.forEach(d -> split(key, d)));
    bikes.replaceAll((group, stops) -> List.copyOf(stops));
  }

  private void split(String key, Delivery delivery) {
    var van = new ArrayList<Parcel>();
    var portions = new LinkedHashMap<Decision, List<Parcel>>();
    for (var parcel : delivery.getParcels()) {
      var decision = decisions.get(parcel.id());
      if (decision == null || decision.reason() != null) {
        van.add(parcel);
      }
      if (decision != null) {
        portions.computeIfAbsent(decision, ignored -> new ArrayList<>()).add(parcel);
      }
    }
    if (!van.isEmpty()) {
      vans.computeIfAbsent(key, ignored -> new ArrayList<>())
          .add(van.size() == delivery.getAmount() ? delivery : delivery.withParcels(van));
      vanCount += van.size();
    }
    portions.forEach(
        (decision, parcels) -> {
          var group = decision.group();
          if (decision.reason() != null) {
            reserve.add(new Reserve(delivery.withParcels(parcels), group, decision.reason()));
            reserveCount += parcels.size();
            return;
          }
          var stops = bikes.computeIfAbsent(group, ignored -> new ArrayList<>());
          for (int start = 0; start < parcels.size(); start += decision.bikeCapacity()) {
            int end = Math.min(start + decision.bikeCapacity(), parcels.size());
            var part = delivery.withParcels(parcels.subList(start, end));
            stops.add(new BikeStop(part, decision.customerLink()));
          }
          sources.merge(group.sourceId(), parcels.size(), Math::addExact);
          bikeCount += parcels.size();
        });
  }

  /** Only a failed complete bike plan permits this one-way transition. Do not retry allocation. */
  public AllocationPlan demote(Group group) {
    if (!bikes.containsKey(group)) {
      throw new IllegalArgumentException("No active bike group " + group);
    }
    var revised = new HashMap<>(decisions);
    var fallback = Decision.reject(group, Reason.BIKE_PLAN_INFEASIBLE);
    revised.replaceAll(
        (id, decision) ->
            decision.group().equals(group) && decision.reason() == null ? fallback : decision);
    return new AllocationPlan(original, revised);
  }

  public Map<Group, List<BikeStop>> bikeGroups() {
    return Collections.unmodifiableMap(bikes);
  }

  public Map<String, ArrayList<Delivery>> vanDeliveries() {
    var copy = new LinkedHashMap<String, ArrayList<Delivery>>();
    vans.forEach((key, deliveries) -> copy.put(key, new ArrayList<>(deliveries)));
    return copy;
  }

  public Map<String, Integer> bikeParcelsBySource() {
    return Collections.unmodifiableMap(sources);
  }

  public List<Reserve> reserve() {
    return Collections.unmodifiableList(reserve);
  }

  public int bikeCount() {
    return bikeCount;
  }

  public int vanCount() {
    return vanCount;
  }

  public int regularVanCount() {
    return vanCount - reserveCount;
  }

  public int reserveCount() {
    return reserveCount;
  }
}
