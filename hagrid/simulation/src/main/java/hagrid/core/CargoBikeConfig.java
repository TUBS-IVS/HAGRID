package hagrid.core;

import java.util.List;

public record CargoBikeConfig(List<MicroHubRule> rules) {
  public CargoBikeConfig {
    rules = List.copyOf(rules);
  }

  public static CargoBikeConfig disabled() {
    return new CargoBikeConfig(List.of());
  }

  public boolean enabled() {
    return !rules.isEmpty();
  }
}
