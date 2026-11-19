package hagrid.lausitz.drt.stops;

import org.locationtech.jts.geom.Coordinate;
import org.locationtech.jts.geom.Geometry;
import org.locationtech.jts.geom.GeometryFactory;
import org.matsim.api.core.v01.Coord;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.TransportMode;
import org.matsim.api.core.v01.network.Link;
import org.matsim.api.core.v01.network.Network;
import org.matsim.api.core.v01.network.NetworkFactory;
import org.matsim.api.core.v01.network.Node;
import org.matsim.core.config.ConfigUtils;
import org.matsim.core.network.NetworkUtils;
import org.matsim.core.scenario.ScenarioUtils;
import org.matsim.pt.transitSchedule.api.TransitSchedule;
import org.matsim.pt.transitSchedule.api.TransitStopFacility;

import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/** Small networks and schedules for the B7 virtual-stop tests. */
final class StopFixtures {

    private StopFixtures() {
    }

    /** Square polygon {@code 0..size} in both axes. */
    static Geometry square(double size) {
        return new GeometryFactory().createPolygon(new Coordinate[]{
                new Coordinate(0, 0), new Coordinate(size, 0), new Coordinate(size, size),
                new Coordinate(0, size), new Coordinate(0, 0)});
    }

    /**
     * {@code n x n} grid, nodes {@code g<i>_<j>} at {@code (100 + i*spacing, 100 + j*spacing)}, links
     * {@code g<i>_<j>-g<k>_<l>} in both directions; car and drt allowed.
     */
    static Network grid(int n, double spacing) {
        Network net = NetworkUtils.createNetwork();
        NetworkFactory f = net.getFactory();
        for (int i = 0; i < n; i++) {
            for (int j = 0; j < n; j++) {
                net.addNode(f.createNode(nodeId(i, j), new Coord(100 + i * spacing, 100 + j * spacing)));
            }
        }
        for (int i = 0; i < n; i++) {
            for (int j = 0; j < n; j++) {
                if (i + 1 < n) {
                    both(net, nodeId(i, j), nodeId(i + 1, j));
                }
                if (j + 1 < n) {
                    both(net, nodeId(i, j), nodeId(i, j + 1));
                }
            }
        }
        return net;
    }

    static Id<Node> nodeId(int i, int j) {
        return Id.createNodeId("g" + i + "_" + j);
    }

    /** Link id of the grid link from node (i,j) to node (k,l). */
    static Id<Link> gridLink(int i, int j, int k, int l) {
        return Id.createLinkId(nodeId(i, j) + "-" + nodeId(k, l));
    }

    /** One street {@code a (100,500) <-> b (100+length,500)}, links {@code ab} and {@code ba}, no cross street. */
    static Network longStreet(double length) {
        Network net = NetworkUtils.createNetwork();
        NetworkFactory f = net.getFactory();
        Node a = f.createNode(Id.createNodeId("a"), new Coord(100, 500));
        Node b = f.createNode(Id.createNodeId("b"), new Coord(100 + length, 500));
        net.addNode(a);
        net.addNode(b);
        addLink(net, "ab", a, b);
        addLink(net, "ba", b, a);
        return net;
    }

    static void both(Network net, Id<Node> a, Id<Node> b) {
        Node na = net.getNodes().get(a);
        Node nb = net.getNodes().get(b);
        addLink(net, a + "-" + b, na, nb);
        addLink(net, b + "-" + a, nb, na);
    }

    static Link addLink(Network net, String id, Node from, Node to) {
        Link l = net.getFactory().createLink(Id.createLinkId(id), from, to);
        l.setLength(org.matsim.core.utils.geometry.CoordUtils.calcEuclideanDistance(from.getCoord(), to.getCoord()));
        l.setFreespeed(13.9);
        l.setCapacity(1800);
        l.setNumberOfLanes(1);
        l.setAllowedModes(Set.of(TransportMode.car, TransportMode.drt));
        net.addLink(l);
        return l;
    }

    /** A schedule holding only stop facilities (id -> coord), each on a dummy pt link. */
    static TransitSchedule schedule(Map<String, Coord> stops) {
        TransitSchedule s = ScenarioUtils.createScenario(ConfigUtils.createConfig()).getTransitSchedule();
        for (Map.Entry<String, Coord> e : new TreeMap<>(stops).entrySet()) {
            TransitStopFacility f = s.getFactory().createTransitStopFacility(
                    Id.create(e.getKey(), TransitStopFacility.class), e.getValue(), false);
            f.setLinkId(Id.createLinkId("pt_" + e.getKey()));
            s.addStopFacility(f);
        }
        return s;
    }
}
