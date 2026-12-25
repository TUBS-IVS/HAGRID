package hagrid.core;

import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Objects;

public record CargoBikeConfig(List<MicroHubRule> rules) {
  public CargoBikeConfig {
    rules = List.copyOf(rules);
    // A wave is a time slot for the same physical fleet. A feeder is dispatched per wave.
    var previous = new HashMap<String, MicroHubRule>();
    for (var next : rules.stream().sorted(Comparator.comparingInt(MicroHubRule::releaseAt)).toList()) {
      var hub = next.hub();
      String fleet = hub.id() + "/" + next.operator();
      var last = previous.put(fleet, next);
      if (last == null) continue;
      if (hub.reloadSeconds() == null || !last.hub().equals(hub)
          || !last.sourceId().equals(next.sourceId()) || last.bikeCount() != next.bikeCount()
          || !Objects.equals(last.bikeProfile(), next.bikeProfile())
          || (long) last.bikeReturnBy() + hub.reloadSeconds() > next.releaseAt()) {
        throw new IllegalArgumentException("Invalid duplicate wave " + fleet + " in "
            + next.chainId() + ": check source, fleet, returnBy and reloadSeconds");
      }
    }
  }

  public static CargoBikeConfig disabled() {
    return new CargoBikeConfig(List.of());
  }

  public boolean enabled() {
    return !rules.isEmpty();
  }
}
