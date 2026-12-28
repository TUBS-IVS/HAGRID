package hagrid.core.simulation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import hagrid.core.DeliveryRecovery;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.matsim.api.core.v01.Coord;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.network.Link;
import org.matsim.core.network.NetworkUtils;

class ReturnPathsTest {
  private final Id<Link> door = Id.createLinkId("door");

  private ReturnPaths paths() {
    var network = NetworkUtils.createNetwork();
    var factory = network.getFactory();
    for (int i = 0; i < 3; i++) {
      network.addNode(factory.createNode(Id.createNodeId(i), new Coord(50 * i, 0)));
    }
    int index = 0;
    for (String id : new String[] {"door", "near", "far"}) {
      var link = factory.createLink(Id.createLinkId(id),
          network.getNodes().get(Id.createNodeId(index)),
          network.getNodes().get(Id.createNodeId((index + 1) % 3)));
      link.setAllowedModes(Set.of("car"));
      link.setFreespeed(10);
      link.setLength(100);
      network.addLink(link);
      index++;
    }
    return new ReturnPaths(network, "car", 10);
  }

  @Test
  void nearestReachableShopHonoursModeCapacityHoursAndNetworkDistance() {
    var paths = paths();
    var shops = Map.of(
        "a", new DeliveryRecovery.Shop(Map.of("car", "far"), 0, 900, 2),
        "b", new DeliveryRecovery.Shop(Map.of("car", "near"), 0, 800, 1),
        "c", new DeliveryRecovery.Shop(Map.of("cargobike", "door"), 0, 900, 1));
    var all = Map.of("a", 2, "b", 1, "c", 1);
    assertThat(paths.nearestShop(door, shops, all, 700, 200)).isEqualTo("b");
    assertThat(paths.nearestShop(door, shops, all, 700, 99)).isNull();
    assertThat(paths.nearestShop(door, shops, all, 800, 200)).isEqualTo("a");
    assertThat(paths.nearestShop(door, shops, Map.of("a", 2, "b", 0), 700, 200)).isEqualTo("a");
    assertThat(paths.nearestShop(door, shops, all, 900, 200)).isNull();
    assertThatThrownBy(() -> new DeliveryRecovery("shop", 1, 0, 0, 1800, 2, 60, shops, 0))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void retryAtTheLastAddressRequiresAnActualLoop() {
    var paths = paths();
    assertThat(paths.route(door, door, 29, true)).isNull();
    assertThat(paths.route(door, door, 30, true).metres()).isEqualTo(300);
    var same = paths.route(door, door, 1, false);
    assertThat(same.metres()).isZero();
    assertThat(same.route().getEndLinkId()).isEqualTo(door);
  }
}
