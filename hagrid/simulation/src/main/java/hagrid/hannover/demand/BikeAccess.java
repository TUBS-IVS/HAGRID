package hagrid.hannover.demand;

import hagrid.core.routing.ModeNetworks;
import hagrid.core.routing.ModeRoutingContext;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;
import org.locationtech.jts.geom.Envelope;
import org.locationtech.jts.index.strtree.STRtree;
import org.matsim.api.core.v01.Coord;
import org.matsim.api.core.v01.network.Link;
import org.matsim.api.core.v01.network.Node;
import org.matsim.core.utils.geometry.CoordUtils;

/** Nearest permitted service edges and bounded distance trees on a directed delivery network. */
final class BikeAccess {
  private final STRtree index = new STRtree();

  BikeAccess(ModeRoutingContext bike) {
    if (bike.serviceLinks().isEmpty()) {
      throw new IllegalArgumentException("Expected a delivery network with service links");
    }
    for (Link link : bike.serviceLinks().values()) {
      if (!link.getAllowedModes().contains(bike.mode())
          || !bike.network().getLinks().containsKey(link.getId())) {
        throw new IllegalArgumentException("Invalid service link " + link.getId());
      }
      Coord a = link.getFromNode().getCoord();
      Coord b = link.getToNode().getCoord();
      index.insert(new Envelope(a.getX(), b.getX(), a.getY(), b.getY()), link);
    }
    index.build();
  }

  /** Parallel opposite directions can share a geometry. Consider both before choosing a trip. */
  List<Link> nearest(Coord point) {
    var box = new Envelope(point.getX(), point.getX(), point.getY(), point.getY());
    Link nearest =
        (Link)
            index.nearestNeighbour(
                box,
                point,
                (a, b) -> distance((Link) (a.getItem() instanceof Link ? a : b).getItem(), point));
    double limit = distance(nearest, point);
    box.expandBy(Math.nextUp(limit));
    var matches = new ArrayList<Link>();
    index.query(
        box,
        item -> {
          Link link = (Link) item;
          if (distance(link, point) <= limit) {
            matches.add(link);
          }
        });
    matches.sort(Comparator.comparing(link -> link.getId().toString()));
    return matches;
  }

  static double distance(Link link, Coord point) {
    // Keep the same horizontal distance calculation and tie breaking on opposite links.
    return CoordUtils.distancePointLinesegment(
        horizontal(link.getFromNode().getCoord()),
        horizontal(link.getToNode().getCoord()),
        horizontal(point));
  }

  private static Coord horizontal(Coord coord) {
    return coord.hasZ() ? new Coord(coord.getX(), coord.getY()) : coord;
  }

  record Path(double metres, double seconds) {
    Path plus(Link link, double speed) {
      double length = link.getLength();
      double velocity = Math.min(link.getFreespeed(), speed);
      if (!(velocity > 0) || !Double.isFinite(length) || length < 0) {
        throw new IllegalArgumentException("Invalid delivery link " + link.getId());
      }
      return new Path(metres + length, seconds + length / velocity);
    }
  }

  record Trip(Path outward, Path back) {
    double metres() {
      return outward.metres() + back.metres();
    }
  }

  /** Paths start after the previous service link and include traversal of the destination link. */
  static final class Reach {
    private static final Path ZERO = new Path(0, 0);
    private final Link hub;
    private final String mode;
    private final double speed;
    private final Map<Node, Path> forward;
    private final Map<Node, Path> reverse;
    private Set<Node> canReturn;

    Reach(Link hub, double speed, double limit) {
      this(hub, speed, limit, ModeNetworks.CARGO_BIKE);
    }

    Reach(Link hub, double speed, double limit, String mode) {
      this.mode = mode;
      this.hub = hub;
      this.speed = speed;
      forward = search(hub.getToNode(), false, limit);
      reverse = search(hub.getFromNode(), true, limit);
    }

    Trip trip(Link customer) {
      if (hub.getId().equals(customer.getId())) {
        return new Trip(ZERO, ZERO);
      }
      Path out = forward.get(customer.getFromNode());
      Path back = reverse.get(customer.getToNode());
      return new Trip(
          out == null ? null : out.plus(customer, speed),
          back == null ? null : back.plus(hub, speed));
    }

    // Only needed to distinguish a long detour from a disconnected return path.
    boolean hasReturn(Link customer) {
      if (canReturn == null) {
        canReturn = new HashSet<>();
        var queue = new ArrayDeque<Node>();
        queue.add(hub.getFromNode());
        canReturn.add(hub.getFromNode());
        while (!queue.isEmpty()) {
          for (var link : queue.remove().getInLinks().values()) {
            if (link.getAllowedModes().contains(mode)
                && canReturn.add(link.getFromNode())) {
              queue.add(link.getFromNode());
            }
          }
        }
      }
      return canReturn.contains(customer.getToNode());
    }

    private record Label(Node node, Path path) {}

    private Map<Node, Path> search(Node root, boolean backwards, double limit) {
      Comparator<Path> order =
          Comparator.comparingDouble(Path::metres).thenComparingDouble(Path::seconds);
      var queue = new PriorityQueue<>(Comparator.comparing(Label::path, order));
      var best = new HashMap<Node, Path>();
      best.put(root, ZERO);
      queue.add(new Label(root, ZERO));
      while (!queue.isEmpty()) {
        var current = queue.remove();
        if (best.get(current.node()) != current.path()) {
          continue;
        }
        var edges = backwards ? current.node().getInLinks() : current.node().getOutLinks();
        for (Link link : edges.values()) {
          if (!link.getAllowedModes().contains(mode)) {
            continue;
          }
          Node next = backwards ? link.getFromNode() : link.getToNode();
          Path path = current.path().plus(link, speed);
          if (path.metres() > limit) {
            continue;
          }
          Path known = best.get(next);
          if (known == null || order.compare(path, known) < 0) {
            best.put(next, path);
            queue.add(new Label(next, path));
          }
        }
      }
      return best;
    }
  }
}
