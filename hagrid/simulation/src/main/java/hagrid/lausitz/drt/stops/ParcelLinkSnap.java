package hagrid.lausitz.drt.stops;

import org.locationtech.jts.geom.Coordinate;
import org.locationtech.jts.geom.Geometry;
import org.locationtech.jts.geom.GeometryFactory;
import org.locationtech.jts.geom.prep.PreparedGeometry;
import org.locationtech.jts.geom.prep.PreparedGeometryFactory;
import org.matsim.api.core.v01.Coord;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.network.Link;
import org.matsim.api.core.v01.network.Network;
import org.matsim.api.core.v01.network.Node;
import org.matsim.core.network.NetworkUtils;
import org.matsim.core.utils.collections.QuadTree;
import org.matsim.core.utils.geometry.CoordUtils;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Pickup and drop-off link of a parcel agent under {@code drtStops=virtual} (B7 fix round 1, review I1).
 *
 * <p>DVRP serves a request at the TO-NODE of its link. The nearest LINK to a coordinate
 * ({@code NetworkUtils.getNearestLinkExactly}, the rule before) can end kilometres away on a long rural
 * link - the Elsterheide depot sat on a 5,744-m link whose to-node lies 3,912 m from the yard. This snap
 * therefore measures to the drop-off point itself:
 * <ol>
 *   <li>eligible links = links of the DRT network whose to-node lies in the service area (the native
 *       {@code serviceAreaBased} stop set, {@code DrtModeRoutingModule.createDrtStopNetworkFromServiceArea});</li>
 *   <li>the eligible to-node nearest to the coordinate (Euclidean; ties: smallest node id);</li>
 *   <li>among that node's eligible in-links the SHORTEST (ties: smallest link id).</li>
 * </ol>
 * Used for the depot and the door alike; the fleet, its start links and the homing targets keep their
 * own snap (v1 / {@code drtStops=door} byte identity).
 */
public final class ParcelLinkSnap {

    /** Rule identifier for the DRT inputs fingerprint (via {@link VirtualStopGenerator#parameters()}). */
    public static final String RULE = "toNodeNearest(tie:nodeId),shortestInLink(tie:linkId),doorShiftToNode";

    private final QuadTree<Node> toNodes;
    private final Map<Id<Node>, Link> pickLink = new HashMap<>();

    /**
     * @param drtNet the DRT subnetwork (drt-mode links only)
     * @param area   the DRT service area (network CRS)
     */
    public ParcelLinkSnap(Network drtNet, Geometry area) {
        PreparedGeometry inArea = PreparedGeometryFactory.prepare(area);
        GeometryFactory gf = new GeometryFactory();
        Map<Id<Node>, List<Link>> inLinks = new HashMap<>();
        for (Link l : drtNet.getLinks().values()) {
            Coord c = l.getToNode().getCoord();
            if (inArea.contains(gf.createPoint(new Coordinate(c.getX(), c.getY())))) {
                inLinks.computeIfAbsent(l.getToNode().getId(), k -> new ArrayList<>()).add(l);
            }
        }
        if (inLinks.isEmpty()) {
            throw new IllegalArgumentException("no DRT link ends inside the service area: no parcel link can be snapped");
        }
        double[] b = NetworkUtils.getBoundingBox(drtNet.getNodes().values());
        toNodes = new QuadTree<>(b[0] - 1.0, b[1] - 1.0, b[2] + 1.0, b[3] + 1.0);
        Comparator<Link> shortest = Comparator.comparingDouble(Link::getLength).thenComparing(l -> l.getId().toString());
        inLinks.forEach((nodeId, links) -> {
            Node n = links.get(0).getToNode();
            toNodes.put(n.getCoord().getX(), n.getCoord().getY(), n);
            pickLink.put(nodeId, links.stream().min(shortest).orElseThrow());
        });
    }

    /** The link a parcel agent at {@code c} is picked up from or dropped off on. */
    public Link snap(Coord c) {
        Node closest = toNodes.getClosest(c.getX(), c.getY());
        double d = CoordUtils.calcEuclideanDistance(c, closest.getCoord());
        // every node at the same distance (QuadTree.getClosest leaves ties to the tree layout)
        Node node = toNodes.getDisk(c.getX(), c.getY(), d + 1e-6).stream()
                .min(Comparator.comparingDouble((Node n) -> CoordUtils.calcEuclideanDistance(c, n.getCoord()))
                        .thenComparing(n -> n.getId().toString()))
                .orElse(closest);
        return pickLink.get(node.getId());
    }
}
