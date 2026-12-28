package hagrid.hannover.demand;

import hagrid.core.CargoBikeConfig;
import hagrid.core.MicroHubRule;
import hagrid.core.routing.ModeRoutingContext;
import hagrid.core.util.Delivery;
import hagrid.hannover.demand.AllocationPlan.Decision;
import hagrid.hannover.demand.AllocationPlan.Group;
import hagrid.hannover.demand.AllocationPlan.Reason;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Function;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.network.Link;

/** Screen each parcel before service merging, then compete for one shared physical wave. */
public final class MicroHubAllocator {
  private MicroHubAllocator() {}

  /** Per-vehicle parcel counts, not kilograms. */
  public record Fleet(int bikeCapacity, int feederCapacity, double bikeSpeedMps) {
    public Fleet {
      if (bikeCapacity <= 0
          || feederCapacity <= 0
          || !Double.isFinite(bikeSpeedMps)
          || bikeSpeedMps <= 0) {
        throw new IllegalArgumentException("Invalid bike or feeder vehicle data");
      }
    }

    int places(MicroHubRule rule) {
      return Math.min(
          Math.multiplyExact(bikeCapacity, rule.bikeCount()),
          Math.multiplyExact(feederCapacity, rule.feederCount()));
    }
  }

  private record Wave(MicroHubRule rule, Group group, Fleet fleet, BikeAccess.Reach reach) {}

  private record Option(Wave wave, Id<Link> customer, double metres, Reason rejection) {}

  private record Candidate(String parcelId, double kg, Option option) {}

  /** First-fit screening keeps individual stops splittable. jsprit assigns actual vehicles. */
  private static final class Loads {
    private final int[] count;
    private final double[] used;

    Loads(int bikes) {
      count = new int[bikes];
      used = new double[bikes];
    }

    int take(double kg, int slots, double payload) {
      for (int i = 0; i < used.length; i++) {
        if (count[i] < slots && used[i] + kg <= payload + 1e-9) {
          count[i]++;
          used[i] += kg;
          return i;
        }
      }
      return -1;
    }
  }

  private record SearchKey(String hub, String mode, double speed) {}

  private static final Comparator<Option> ORDER =
      Comparator.comparingInt((Option option) -> option.wave().rule().priority())
          .thenComparingDouble(Option::metres)
          .thenComparing(option -> option.wave().group().hubId())
          .thenComparing(option -> option.wave().group().chainId());

  public static AllocationPlan allocate(
      Map<String, ArrayList<Delivery>> deliveries,
      CargoBikeConfig config,
      ModeRoutingContext bike,
      Map<String, Id<Link>> bikeHubLinks,
      Function<MicroHubRule, Fleet> fleets,
      double windowStart,
      double windowEnd,
      double serviceSeconds) {
    return allocateByMode(deliveries, config, ignored -> bike, ignored -> bikeHubLinks,
        fleets, windowStart, windowEnd, serviceSeconds);
  }

  static AllocationPlan allocateByMode(
      Map<String, ArrayList<Delivery>> deliveries,
      CargoBikeConfig config,
      Function<String, ModeRoutingContext> networks,
      Function<String, Map<String, Id<Link>>> hubLinks,
      Function<MicroHubRule, Fleet> fleets,
      double windowStart,
      double windowEnd,
      double serviceSeconds) {
    var original = new TreeMap<String, List<Delivery>>();
    var seen = new HashSet<String>();
    deliveries.forEach(
        (key, stops) -> {
          for (Delivery stop : stops) {
            if (stop.getParcels() == null || stop.getParcels().size() != stop.getAmount()) {
              throw new IllegalArgumentException("Missing parcel origins at " + stop.getId());
            }
            for (var parcel : stop.getParcels()) {
              if (!seen.add(parcel.id())) {
                throw new IllegalArgumentException("Duplicate parcel " + parcel.id());
              }
            }
          }
          original.put(key, stops.stream().sorted(Comparator.comparing(Delivery::getId)).toList());
        });
    if (!config.enabled()) {
      return new AllocationPlan(original, Map.of());
    }

    var access = new HashMap<String, BikeAccess>();
    var hubs = new HashMap<String, Integer>();
    var remaining = new HashMap<Group, Integer>();
    var loads = new HashMap<Group, Loads>();
    var searches = new HashMap<SearchKey, BikeAccess.Reach>();
    var waves = new ArrayList<Wave>();
    for (var rule : config.rules()) {
      String id = rule.hub().id();
      var group = new Group(rule.operator(), rule.sourceId(), id, rule.chainId());
      var bike = networks.apply(rule.deliveryMode());
      var bikeHubLinks = hubLinks.apply(rule.deliveryMode());
      access.computeIfAbsent(rule.deliveryMode(), mode -> new BikeAccess(bike));
      var hub =
          bikeHubLinks.containsKey(id) ? bike.network().getLinks().get(bikeHubLinks.get(id)) : null;
      if (hub == null || !hub.getAllowedModes().contains(bike.mode())) {
        throw new IllegalArgumentException("Missing cargo-bike access for " + group);
      }
      int places = rule.hub().maxParcelsPerDay();
      if (hubs.getOrDefault(id, places) != places || remaining.containsKey(group)) {
        throw new IllegalArgumentException("Conflicting hub or wave " + group);
      }
      hubs.put(id, places);
      Fleet fleet = fleets.apply(rule);
      remaining.put(group, fleet.places(rule));
      if (rule.bikeProfile() != null) loads.put(group, new Loads(rule.bikeCount()));
      var key = new SearchKey(id, rule.deliveryMode(), fleet.bikeSpeedMps());
      var reach =
          searches.computeIfAbsent(
              key,
              ignored -> {
                double limit =
                    config.rules().stream()
                        .filter(r -> r.hub().id().equals(id))
                        .mapToDouble(MicroHubRule::maxOneWayM)
                        .max()
                        .orElseThrow();
                return new BikeAccess.Reach(hub, fleet.bikeSpeedMps(), limit, rule.deliveryMode());
              });
      waves.add(new Wave(rule, group, fleet, reach));
    }

    var choices = new ArrayList<Candidate>();
    var decisions = new HashMap<String, Decision>();
    for (var stops : original.values()) {
      for (var stop : stops) {
        var byMode = new HashMap<String, List<Link>>();
        for (var wave : waves) {
          var rule = wave.rule();
          if (!eligible(stop, rule)) {
            continue;
          }
          Option trip = null;
          for (var parcel : stop.getParcels()) {
            if (!rule.providers().contains(parcel.provider())) {
              continue;
            }
            if (parcel.weightKg() > rule.maxParcelKg()) {
              choices.add(
                  new Candidate(
                      parcel.id(), parcel.weightKg(),
                      new Option(wave, null, Double.POSITIVE_INFINITY, Reason.PARCEL_WEIGHT)));
              continue;
            }
            if (trip == null) {
              var nearest = byMode.computeIfAbsent(rule.deliveryMode(),
                  mode -> access.get(mode).nearest(stop.getCoordinate()));
              // A partial graph must not move remote customers to its boundary.
              trip = BikeAccess.distance(nearest.getFirst(), stop.getCoordinate()) <= rule.maxCustomerSnapM()
                  ? chooseDirection(wave, nearest, windowStart, windowEnd, serviceSeconds)
                  : new Option(wave, null, Double.POSITIVE_INFINITY, Reason.NO_SERVICE_LINK);
            }
            choices.add(new Candidate(parcel.id(), parcel.weightKg(), trip));
          }
        }
      }
    }

    // Consider physically viable alternatives before recording any screening failure.
    choices.sort(
        Comparator.comparing((Candidate c) -> c.option().rejection() != null)
            .thenComparing(Candidate::option, ORDER)
            .thenComparing(Candidate::parcelId));
    for (var candidate : choices) {
      String id = candidate.parcelId();
      var previous = decisions.get(id);
      if (previous != null && previous.reason() == null) {
        continue;
      }
      var option = candidate.option();
      var group = option.wave().group();
      Reason reason = option.rejection();
      if (reason == null && hubs.get(group.hubId()) == 0) {
        reason = Reason.HUB_CAPACITY;
      }
      if (reason == null && remaining.get(group) == 0) {
        reason = Reason.FLEET_CAPACITY;
      }
      int load = 0;
      var profile = option.wave().rule().bikeProfile();
      if (reason == null && profile != null) {
        load = loads.get(group).take(candidate.kg(), option.wave().fleet().bikeCapacity(),
            profile.payloadKg());
        if (load < 0) reason = Reason.PAYLOAD_KG;
      }
      if (reason != null) {
        decisions.putIfAbsent(id, Decision.reject(group, reason));
        continue;
      }
      hubs.merge(group.hubId(), -1, Integer::sum);
      remaining.merge(group, -1, Integer::sum);
      decisions.put(
          id, new Decision(group, option.customer(), option.wave().fleet().bikeCapacity(), null, load));
    }
    return new AllocationPlan(original, decisions);
  }

  private static boolean eligible(Delivery stop, MicroHubRule rule) {
    return rule.operator().equals(stop.getProvider())
        && rule.segments().contains(stop.getParcelType().name())
        && rule.stopTypes().contains(stop.getStopType())
        && (rule.municipalities().isEmpty()
            || rule.municipalities().stream()
                .anyMatch(city -> city.equalsIgnoreCase(stop.getMunicipality())));
  }

  private static Option chooseDirection(
      Wave wave, List<Link> links, double start, double end, double service) {
    Option best = null;
    for (var link : links) {
      var trip = wave.reach().trip(link);
      var rule = wave.rule();
      Reason reason = null;
      if (trip.outward() == null || trip.outward().metres() > rule.maxOneWayM()) {
        reason = Reason.OUT_OF_RANGE;
      } else if (trip.back() == null) {
        reason = wave.reach().hasReturn(link) ? Reason.OUT_OF_RANGE : Reason.NO_RETURN_PATH;
      } else if (trip.back().metres() > rule.maxOneWayM() || trip.metres() > rule.maxTourM()) {
        reason = Reason.OUT_OF_RANGE;
      } else {
        double arrival = Math.max(start, rule.releaseAt() + trip.outward().seconds());
        double latestReturn = Math.min(rule.bikeReturnBy(), rule.hub().closeSeconds());
        double duration = rule.bikeProfile() == null ? service : rule.bikeProfile().serviceSeconds(1);
        if (arrival > end || arrival + duration + trip.back().seconds() > latestReturn) {
          reason = Reason.SHIFT_TIME;
        }
      }
      double metres = reason == null ? trip.metres() : Double.POSITIVE_INFINITY;
      if (best == null || metres < best.metres()) {
        best = new Option(wave, link.getId(), metres, reason);
      }
    }
    return best;
  }
}
