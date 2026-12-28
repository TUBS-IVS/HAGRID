package hagrid.hannover.demand;

import hagrid.core.HagridConfig;
import hagrid.core.MicroHubRule;
import hagrid.core.routing.ModeNetworks;
import hagrid.hannover.BicycleSpeeds;
import hagrid.hannover.HannoverPaths;
import hagrid.hannover.pipeline.ScenarioFile;
import hagrid.hannover.pipeline.ScenarioFileLoader;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.apache.logging.log4j.LogManager;
import org.matsim.api.core.v01.Coord;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.network.Link;
import org.matsim.api.core.v01.network.Network;
import org.matsim.api.core.v01.network.Node;
import org.matsim.core.network.io.NetworkWriter;

/** Preserve directed bike tours for the union of active scenarios and pin the graph for QSim. */
final class RegionalBikeNetwork {
  private RegionalBikeNetwork() {}

  static Network prepare(HagridConfig config) throws IOException {
    var network = ModeNetworks.readBikes(config.cargoBikeNetwork());
    int original = network.getLinks().size();
    if (original == 0) {
      throw new IllegalArgumentException("Empty cargo bike network " + config.cargoBikeNetwork());
    }
    var file = config.network().getScenarioFile();
    if (file != null) {
      var scenario = ScenarioFileLoader.read(file);
      var options = scenario.document().network();
      if (options.reductionEnabled()) {
        var rules =
            ScenarioFileLoader.resolve(scenario).scenarios().stream()
                .flatMap(variant -> variant.cargoBike().rules().stream())
                .filter(MicroHubRule::usesBike)
                .distinct()
                .toList();
        clip(network, rules, options.bikeBufferKm() * 1000);
      }
      if (options.bicycle() != null) {
        BicycleSpeeds.apply(network, options.bicycle());
      } else {
        applySpeeds(network, options.bikeSpeedKmh());
      }
    }
    var target = new HannoverPaths(config.io()).runBikeNetwork();
    new NetworkWriter(network).write(target.toString());
    LogManager.getLogger(RegionalBikeNetwork.class)
        .info(
            "Prepared {} of {} cargo bike links for both stages at {}",
            network.getLinks().size(),
            original,
            target);
    return network;
  }

  static void applySpeeds(Network network, Map<String, Double> speeds) {
    if (speeds == null || speeds.isEmpty()) return;
    for (var link : network.getLinks().values()) {
      String[] parts = ScenarioFile.Network.bikeClasses(link);
      var road = speeds.get("highway:" + parts[0]);
      var surface = speeds.get("surface:" + parts[1]);
      var incline = speeds.get("incline:" + parts[2]);
      if (road == null && surface == null && incline == null) continue;
      double kmh = road == null ? link.getFreespeed() * 3.6 : road;
      if (surface != null) kmh = Math.min(kmh, surface);
      if (incline != null) kmh = Math.min(kmh, incline);
      link.setFreespeed(kmh / 3.6);
    }
  }

  private record Area(Id<Link> home, Coord centre, double radius, double tourLimit) {}

  static void clip(Network network, List<MicroHubRule> rules, double bufferMetres) {
    if (rules.isEmpty()) throw new IllegalArgumentException("No active bike service areas");
    Set<Id<Link>> keep = new HashSet<>();
    Set<Area> areas = new LinkedHashSet<>();
    for (var rule : rules) {
      var hub = rule.hub();
      var home =
          MicroHubPlanning.resolve(
              network.getLinks(), ModeNetworks.CARGO_BIKE, hub, hub.cargobike());
      // A closer alternative to an eligible customer link can be up to two snap radii away.
      double radius = rule.maxOneWayM() + Math.max(bufferMetres, 2 * rule.maxCustomerSnapM());
      areas.add(new Area(home, new Coord(hub.x(), hub.y()), radius, rule.maxTourM()));
    }
    for (var area : areas) {
      var home = network.getLinks().get(area.home());
      // Keep every edge that could occur on a feasible closed tour, even outside the buffer.
      // Speed only breaks distance ties. The actual bike and its limits are applied at allocation.
      var reach = new BikeAccess.Reach(home, Double.POSITIVE_INFINITY, area.tourLimit());
      for (var link : network.getLinks().values()) {
        if (keep.contains(link.getId())) continue;
        if (BikeAccess.distance(link, area.centre()) <= area.radius()) {
          keep.add(link.getId());
          continue;
        }
        var trip = reach.trip(link);
        if (trip.outward() != null && trip.back() != null && trip.metres() <= area.tourLimit()) {
          keep.add(link.getId());
        }
      }
    }
    // QSim requires one strongly connected modal network, even at the buffer boundary.
    // Deleting isolated pieces here could change which customer link is nearest.
    var anchor = network.getLinks().get(areas.iterator().next().home()).getToNode();
    reconnect(network, keep, anchor, false);
    reconnect(network, keep, anchor, true);
    network.getLinks().keySet().stream()
        .filter(id -> !keep.contains(id))
        .toList()
        .forEach(network::removeLink);
    network.getNodes().values().stream()
        .filter(node -> node.getInLinks().isEmpty() && node.getOutLinks().isEmpty())
        .map(node -> node.getId())
        .toList()
        .forEach(network::removeNode);
  }

  /** Restore paths to every retained endpoint, following existing bike links only. */
  private static void reconnect(
      Network network, Set<Id<Link>> keep, Node anchor, boolean reverse) {
    var reached = new HashSet<Node>();
    var queue = new ArrayDeque<Node>();
    var boundary = new ArrayDeque<Node>();
    reached.add(anchor);
    queue.add(anchor);
    while (!queue.isEmpty()) {
      var node = queue.remove();
      boolean border = false;
      var edges = reverse ? node.getInLinks() : node.getOutLinks();
      for (Link link : edges.values()) {
        if (!keep.contains(link.getId())) {
          border = true;
          continue;
        }
        var next = reverse ? link.getFromNode() : link.getToNode();
        if (reached.add(next)) queue.add(next);
      }
      if (border) boundary.add(node);
    }

    var missing = new HashSet<Node>();
    for (var id : keep) {
      var link = network.getLinks().get(id);
      if (!reached.contains(link.getFromNode())) missing.add(link.getFromNode());
      if (!reached.contains(link.getToNode())) missing.add(link.getToNode());
    }
    // Search from the entire reachable boundary, stopping when every gap is bridged.
    var parent = new HashMap<Node, Link>();
    while (!missing.isEmpty() && !boundary.isEmpty()) {
      var node = boundary.remove();
      var edges = reverse ? node.getInLinks() : node.getOutLinks();
      for (Link link : edges.values()) {
        if (!link.getAllowedModes().contains(ModeNetworks.CARGO_BIKE)) continue;
        var next = reverse ? link.getFromNode() : link.getToNode();
        if (!reached.add(next)) continue;
        parent.put(next, link);
        boundary.add(next);
        if (missing.remove(next)) {
          Link step;
          while ((step = parent.remove(next)) != null) {
            keep.add(step.getId());
            next = reverse ? step.getToNode() : step.getFromNode();
          }
        }
      }
    }
    if (!missing.isEmpty()) {
      throw new IllegalArgumentException(
          "Missing cargo bike " + (reverse ? "return" : "outbound")
              + " path between hub node " + anchor.getId() + " and node "
              + missing.iterator().next().getId() + " in the source network");
    }
  }
}
