package hagrid.lausitz.freight;

import hagrid.lausitz.simulation.FreezeLinks;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.matsim.api.core.v01.Coord;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.TransportMode;
import org.matsim.api.core.v01.network.Link;
import org.matsim.api.core.v01.network.Network;
import org.matsim.api.core.v01.network.NetworkFactory;
import org.matsim.api.core.v01.network.Node;
import org.matsim.core.config.groups.QSimConfigGroup;
import org.matsim.core.network.NetworkUtils;
import org.matsim.core.network.io.NetworkWriter;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Switch {@code fixFreezeLinks} (task C10b): the offline jsprit planning routes on the lengthened links. */
@DisplayName("fixFreezeLinks: jsprit routing network (task C10b)")
class FreezeLinksRoutingNetworkTest {

    private static final FreezeLinks.Rule LAUSITZ = new FreezeLinks.Rule(QSimConfigGroup.TrafficDynamics.kinematicWaves,
            QSimConfigGroup.InflowCapacitySetting.INFLOW_FROM_FDIAG, true, 1.0);

    @Test
    @DisplayName("on: the freeze link of the car network is 6.30 m; off: as read; a rule not in the key is refused")
    void routingNetworkIsPatched(@TempDir Path dir) throws Exception {
        JspritCacheKeyTest.Fixture f = JspritCacheKeyTest.stage(dir.resolve("in"));
        Files.delete(f.p("net.xml.gz"));
        new NetworkWriter(square()).write(f.s("net.xml.gz"));
        LmdPreprocessInputs off = f.baseline();
        LmdPreprocessInputs on = off.withNetworkPatch(LAUSITZ.key());

        Network offNet = LausitzFreightPreprocessor.routingNetwork(off, null);
        assertThat(offNet.getLinks().get(Id.createLinkId("short")).getLength()).isEqualTo(3.94);
        Network onNet = LausitzFreightPreprocessor.routingNetwork(on, LAUSITZ);
        assertThat(onNet.getLinks().get(Id.createLinkId("short")).getLength()).isEqualTo(6.30);
        assertThat(onNet.getLinks().get(Id.createLinkId("b")).getLength()).isEqualTo(1000.0);
        assertThat(onNet.getLinks()).doesNotContainKey(Id.createLinkId("pt"));   // car sub-network as before
        assertThat(FreezeLinks.frozenLinks(onNet, LAUSITZ)).isEmpty();

        assertThatThrownBy(() -> LausitzFreightPreprocessor.routingNetwork(off, LAUSITZ))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("networkPatch");
        assertThatThrownBy(() -> LausitzFreightPreprocessor.routingNetwork(on, null))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("networkPatch");
    }

    /** n0 -short (3.94 m, 6.2475 m/s)-> n1 -b-> n2 -c-> n0, plus a pt-only link; strongly connected for car. */
    private static Network square() {
        Network n = NetworkUtils.createNetwork();
        NetworkFactory f = n.getFactory();
        Node n0 = node(n, f, "n0", 0, 0);
        Node n1 = node(n, f, "n1", 3.94, 0);
        Node n2 = node(n, f, "n2", 500, 500);
        add(n, f, "short", n0, n1, 3.94, 6.2475, Set.of(TransportMode.car));
        add(n, f, "b", n1, n2, 1000, 13.9, Set.of(TransportMode.car));
        add(n, f, "c", n2, n0, 1000, 13.9, Set.of(TransportMode.car));
        add(n, f, "pt", n0, n2, 2.0, 5.0, Set.of(TransportMode.pt));
        return n;
    }

    private static Node node(Network n, NetworkFactory f, String id, double x, double y) {
        Node node = f.createNode(Id.createNodeId(id), new Coord(x, y));
        n.addNode(node);
        return node;
    }

    private static void add(Network n, NetworkFactory f, String id, Node a, Node b, double len, double v,
                            Set<String> modes) {
        Link l = f.createLink(Id.createLinkId(id), a, b);
        l.setLength(len);
        l.setFreespeed(v);
        l.setCapacity(1200);
        l.setNumberOfLanes(1);
        l.setAllowedModes(modes);
        n.addLink(l);
    }
}
