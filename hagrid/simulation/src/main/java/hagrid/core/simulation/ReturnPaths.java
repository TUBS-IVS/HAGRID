package hagrid.core.simulation;

import hagrid.core.DeliveryRecovery;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Map;
import java.util.PriorityQueue;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.network.Link;
import org.matsim.api.core.v01.network.Network;
import org.matsim.api.core.v01.network.Node;
import org.matsim.core.population.routes.NetworkRoute;
import org.matsim.core.population.routes.RouteUtils;

/** Local, bounded searches on an already filtered modal network. No VRP or all-pairs table. */
final class ReturnPaths {
  record Path(NetworkRoute route, double seconds, double metres) {}

  private record Label(Node node, double cost, Label previous, Link incoming) {}

  private final Network network;
  private final double speed;
  private final String mode;

  ReturnPaths(Network network, String mode, double speed) {
    this.network = network;
    this.mode = mode;
    this.speed = speed;
  }

  private Link link(Id<Link> id) {
    var link = network.getLinks().get(id);
    if (link == null || !link.getAllowedModes().contains(mode)) {
      throw new IllegalArgumentException("Invalid " + mode + " access " + id);
    }
    return link;
  }

  private double seconds(Link link) {
    return link.getLength() / Math.min(speed, link.getFreespeed());
  }

  double length(NetworkRoute route) {
    double sum = 0;
    for (var id : route.getLinkIds()) sum += link(id).getLength();
    if (!route.getStartLinkId().equals(route.getEndLinkId()) || !route.getLinkIds().isEmpty()) {
      sum += link(route.getEndLinkId()).getLength();
    }
    return sum;
  }

  /** Search once per failed service, regardless of the number of shops. */
  String nearestShop(Id<Link> from, Map<String, DeliveryRecovery.Shop> shops,
      Map<String, Integer> remaining, double now, double maxMetres) {
    var targets = new HashMap<Id<Link>, String>();
    for (var entry : shops.entrySet()) {
      var shop = entry.getValue();
      var access = shop.links().get(mode);
      if (access != null && shop.closesAt() > now && remaining.get(entry.getKey()) > 0) {
        targets.putIfAbsent(Id.createLinkId(access), entry.getKey());
      }
    }
    if (targets.isEmpty()) return null;
    if (targets.containsKey(from)) return targets.get(from);
    var result = search(from, targets, maxMetres, true);
    return result == null ? null : targets.get(result.incoming().getId());
  }

  Path route(Id<Link> from, Id<Link> to, double limit, boolean revisit) {
    var ids = new ArrayList<Id<Link>>();
    ids.add(from);
    double seconds = 0;
    double metres = 0;
    if (revisit || !from.equals(to)) {
      var end = search(from, Map.of(to, ""), limit, false);
      if (end == null) return null;
      var reverse = new ArrayList<Id<Link>>();
      for (var cursor = end; cursor.incoming() != null; cursor = cursor.previous()) {
        reverse.add(cursor.incoming().getId());
        metres += cursor.incoming().getLength();
      }
      ids.addAll(reverse.reversed());
      seconds = end.cost();
    }
    NetworkRoute route = ids.size() == 1
        ? RouteUtils.createLinkNetworkRouteImpl(from, to) : RouteUtils.createNetworkRoute(ids);
    route.setDistance(metres);
    route.setTravelTime(seconds);
    return new Path(route, seconds, metres);
  }

  private Label search(Id<Link> from, Map<Id<Link>, String> targets, double limit, boolean metres) {
    var start = link(from).getToNode();
    var queue = new PriorityQueue<>(Comparator.comparingDouble(Label::cost)
        .thenComparing(a -> a.node().getId()));
    var best = new HashMap<Node, Double>();
    best.put(start, 0.0);
    queue.add(new Label(start, 0, null, null));
    Label selected = null;
    while (!queue.isEmpty()) {
      var current = queue.remove();
      if (current.cost() > limit) break;
      if (current.cost() > best.get(current.node())) continue;
      for (var edge : current.node().getOutLinks().values()) {
        if (!edge.getAllowedModes().contains(mode)) continue;
        double cost = current.cost() + (metres ? edge.getLength() : seconds(edge));
        if (cost > limit) continue;
        var next = edge.getToNode();
        String key = targets.get(edge.getId());
        if (key != null && (selected == null || cost < limit
            || key.compareTo(targets.get(selected.incoming().getId())) < 0)) {
          selected = new Label(next, cost, current, edge);
          limit = cost;
        }
        if (cost < best.getOrDefault(next, Double.POSITIVE_INFINITY)) {
          best.put(next, cost);
          queue.add(new Label(next, cost, current, edge));
        }
      }
    }
    return selected;
  }
}
