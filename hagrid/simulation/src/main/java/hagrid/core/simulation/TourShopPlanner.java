package hagrid.core.simulation;

import hagrid.core.DeliveryRecovery;
import hagrid.core.DeliveryRecovery.ProviderRule;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;

/** Fixed tour choices. Failure flags and runtime capacity are deliberately unavailable here. */
final class TourShopPlanner {
  private record Address(String provider, String stop) {}

  private static final class Coverage {
    int additional;
    int total;
    long metres;

    boolean betterThan(Coverage other) {
      if (additional != other.additional) return additional > other.additional;
      if (total != other.total) return total > other.total;
      return metres < other.metres;
    }
  }

  private final DeliveryRecovery rule;
  private final Map<String, Address> addresses = new HashMap<>();

  TourShopPlanner(DeliveryRecovery rule) {
    this.rule = rule;
  }

  void add(String parcel, String provider, String stop) {
    if (provider.isBlank()) throw new IllegalArgumentException("Missing provider for " + parcel);
    if (rule.providerRules().containsKey(provider)) {
      addresses.put(parcel, new Address(provider, stop));
    }
  }

  private Integer distance(Address address, String shop, boolean fallback) {
    var contract = rule.providerRules().get(address.provider());
    if (fallback && !contract.allowFallback()) return null;
    Integer metres = rule.shops().get(shop).walkingMetres().get(address.stop());
    return metres != null && metres <= contract.maxShopDistanceM() ? metres : null;
  }

  ProviderRule eligible(String parcel, String shop, boolean fallback) {
    var address = addresses.get(parcel);
    if (address == null) return null;
    var contract = rule.providerRules().get(address.provider());
    return contract.shops().contains(shop) && distance(address, shop, fallback) != null
        ? contract : null;
  }

  List<String> choose(String mode, List<String> parcels) {
    var planned = new HashSet<Address>();
    for (String id : parcels) {
      var address = addresses.get(id);
      if (address != null) planned.add(address);
    }
    var selected = new ArrayList<String>(2);
    var covered = new HashSet<Address>();
    for (int i = 0; i < rule.maxStops(); i++) {
      var scores = new HashMap<String, Coverage>();
      for (var address : planned) {
        for (String id : rule.providerRules().get(address.provider()).shops()) {
          if (selected.contains(id) || !rule.shops().get(id).links().containsKey(mode)) continue;
          Integer metres = distance(address, id, i > 0);
          if (metres == null) continue;
          var score = scores.computeIfAbsent(id, k -> new Coverage());
          if (!covered.contains(address)) score.additional++;
          score.total++;
          score.metres += metres;
        }
      }
      String best = null;
      Coverage winner = null;
      // The sorted shop map resolves exact ties by stable physical shop ID.
      for (String id : rule.shops().keySet()) {
        var score = scores.get(id);
        if (score != null && (winner == null || score.betterThan(winner))) {
          best = id;
          winner = score;
        }
      }
      if (best == null) break;
      selected.add(best);
      if (i == 0 && rule.maxStops() > 1) {
        for (var address : planned) {
          if (rule.providerRules().get(address.provider()).shops().contains(best)
              && distance(address, best, false) != null) covered.add(address);
        }
      }
    }
    return List.copyOf(selected);
  }
}
