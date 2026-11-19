package hagrid.lausitz.drt;

import org.matsim.api.core.v01.Coord;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.TransportMode;
import org.matsim.api.core.v01.network.Link;
import org.matsim.api.core.v01.network.Network;
import org.matsim.api.core.v01.network.NetworkFactory;
import org.matsim.api.core.v01.network.Node;
import org.matsim.core.network.NetworkUtils;

import java.util.Set;

/**
 * Directed mini network for the service-window tests: depot link {@code dep} (S -> A), its twin
 * {@code dep_r} (A -> S), and a far node B reached fast and left slowly:
 * {@code go} (A -> B, {@code goLength} m at 20 m/s) and {@code ret} (B -> A, {@code goLength} m at 5 m/s).
 * QSim free-flow link times: {@code dep}/{@code dep_r} 11 s; with the default 6000 m, {@code go} 301 s
 * and {@code ret} 1201 s. The return from B is four times the way out - a symmetric (undirected)
 * estimate would under-run it.
 */
final class ServiceWindowFixtures {

    static final double DEFAULT_GO_LENGTH_M = 6000.0;

    private ServiceWindowFixtures() {
    }

    static Network asymmetric() {
        return asymmetric(DEFAULT_GO_LENGTH_M, 20.0, 5.0);
    }

    static Network asymmetric(double goLengthM, double goSpeed, double retSpeed) {
        Network n = NetworkUtils.createNetwork();
        NetworkFactory f = n.getFactory();
        Node s = node(n, f, "S", -100, 0);
        Node a = node(n, f, "A", 0, 0);
        Node b = node(n, f, "B", goLengthM, 0);
        link(n, f, "dep", s, a, 100, 10.0);
        link(n, f, "dep_r", a, s, 100, 10.0);
        link(n, f, "go", a, b, goLengthM, goSpeed);
        link(n, f, "ret", b, a, goLengthM, retSpeed);
        return n;
    }

    /**
     * Two depots {@code lengthM} apart: depot 1 at {@code dep} (S1 -> A, twin {@code dep_r}), depot 2 at
     * {@code dep2} (S2 -> B, twin {@code dep2_r}); A and B joined by {@code go} / {@code ret}, all at
     * 20 m/s. A trip ending on {@code dep2_r} ends next to depot 2.
     */
    static Network twoDepots(double lengthM) {
        Network n = NetworkUtils.createNetwork();
        NetworkFactory f = n.getFactory();
        Node s1 = node(n, f, "S1", -100, 0);
        Node a = node(n, f, "A", 0, 0);
        Node b = node(n, f, "B", lengthM, 0);
        Node s2 = node(n, f, "S2", lengthM + 100, 0);
        link(n, f, "dep", s1, a, 100, 20.0);
        link(n, f, "dep_r", a, s1, 100, 20.0);
        link(n, f, "go", a, b, lengthM, 20.0);
        link(n, f, "ret", b, a, lengthM, 20.0);
        link(n, f, "dep2", s2, b, 100, 20.0);
        link(n, f, "dep2_r", b, s2, 100, 20.0);
        return n;
    }

    static Id<Link> id(String link) {
        return Id.createLinkId(link);
    }

    private static Node node(Network n, NetworkFactory f, String id, double x, double y) {
        Node node = f.createNode(Id.createNodeId(id), new Coord(x, y));
        n.addNode(node);
        return node;
    }

    private static void link(Network n, NetworkFactory f, String id, Node from, Node to, double length, double speed) {
        Link l = f.createLink(Id.createLinkId(id), from, to);
        l.setLength(length);
        l.setFreespeed(speed);
        l.setCapacity(1800);
        l.setNumberOfLanes(1);
        l.setAllowedModes(Set.of(TransportMode.car, TransportMode.drt));
        n.addLink(l);
    }
}
