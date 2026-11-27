package org.matsim.contrib.dvrp.path;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.matsim.api.core.v01.Coord;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.network.Link;
import org.matsim.api.core.v01.network.Network;
import org.matsim.api.core.v01.network.NetworkFactory;
import org.matsim.api.core.v01.network.Node;
import org.matsim.contrib.dvrp.path.OneToManyPathSearch.PathData;
import org.matsim.core.network.NetworkUtils;
import org.matsim.core.router.speedy.SpeedyGraph;
import org.matsim.core.router.speedy.SpeedyGraphBuilder;
import org.matsim.core.router.util.LeastCostPathCalculator.Path;
import org.matsim.core.router.util.TravelDisutility;
import org.matsim.core.router.util.TravelTime;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link SparseResetOneToManyPathSearch} against MATSim's {@link OneToManyPathSearch} with lazy paths: the same
 * {@link PathData} per target link - travel time, and the path read AFTER the map is built (lazily, as the DRT
 * insertion search reads it) - over a sequence of searches on one instance each. HAGRID test in MATSim's package.
 */
@DisplayName("SparseResetOneToManyPathSearch: same path data as MATSim's OneToManyPathSearch")
class SparseResetOneToManyPathSearchTest {

    private static final TravelTime TT = (link, time, person, vehicle) -> link.getLength() / link.getFreespeed()
            * (1.0 + 0.5 * Math.abs(Math.sin(time / 900.0 + link.getId().index())));
    private static final TravelDisutility TD = new TravelDisutility() {
        @Override
        public double getLinkTravelDisutility(Link link, double time, org.matsim.api.core.v01.population.Person person,
                                              org.matsim.vehicles.Vehicle vehicle) {
            return TT.getLinkTravelTime(link, time, person, vehicle);
        }

        @Override
        public double getLinkMinimumTravelDisutility(Link link) {
            return link.getLength() / link.getFreespeed();
        }
    };

    /** 8 x 8 grid, both ways, plus a dead-end pair that only leads INTO the grid (unreachable from it). */
    private static Network grid(String prefix) {
        Random rnd = new Random(99L);
        Network net = NetworkUtils.createNetwork();
        NetworkFactory f = net.getFactory();
        Node[][] n = new Node[8][8];
        for (int x = 0; x < 8; x++) {
            for (int y = 0; y < 8; y++) {
                n[x][y] = f.createNode(Id.createNodeId(prefix + x + "_" + y), new Coord(x * 400, y * 400));
                net.addNode(n[x][y]);
                Id.createNodeId(prefix + "ghost_" + x + "_" + y);
            }
        }
        int linkNo = 0;
        for (int x = 0; x < 8; x++) {
            for (int y = 0; y < 8; y++) {
                if (x < 7) {
                    linkNo = both(net, f, prefix, linkNo, n[x][y], n[x + 1][y], rnd);
                }
                if (y < 7) {
                    linkNo = both(net, f, prefix, linkNo, n[x][y], n[x][y + 1], rnd);
                }
            }
        }
        Node out = f.createNode(Id.createNodeId(prefix + "out"), new Coord(-400, 0));
        net.addNode(out);
        Node outer = f.createNode(Id.createNodeId(prefix + "outer"), new Coord(-800, 0));
        net.addNode(outer);
        linkNo = both(net, f, prefix, linkNo, outer, out, rnd);
        one(net, f, prefix, linkNo, out, n[0][0], rnd);
        return net;
    }

    private static int both(Network net, NetworkFactory f, String prefix, int linkNo, Node a, Node b, Random rnd) {
        return one(net, f, prefix, one(net, f, prefix, linkNo, a, b, rnd), b, a, rnd);
    }

    private static int one(Network net, NetworkFactory f, String prefix, int linkNo, Node a, Node b, Random rnd) {
        Link l = f.createLink(Id.createLinkId(prefix + "l" + linkNo), a, b);
        l.setLength(400);
        l.setFreespeed(6 + rnd.nextInt(12));
        l.setCapacity(1000);
        net.addLink(l);
        Id.createLinkId(prefix + "ghost_" + linkNo);
        return linkNo + 1;
    }

    @Test
    @DisplayName("400 searches, forward and backward, targets incl. the start link and unreachable links")
    void samePathDataAsNative() {
        Network net = grid("otm_");
        SpeedyGraph graph = SpeedyGraphBuilder.build(net);
        OneToManyPathSearch nativeSearch = OneToManyPathSearch.createSearch(graph, TT, TD, true);
        SparseResetOneToManyPathSearch sparseSearch = SparseResetOneToManyPathSearch.createSearch(graph, TT, TD);
        List<Link> links = new ArrayList<>(net.getLinks().values());
        Random rnd = new Random(31L);

        int infeasible = 0;
        int empty = 0;
        int withPath = 0;
        for (int search = 0; search < 400; search++) {
            Link from = links.get(rnd.nextInt(links.size()));
            List<Link> toLinks = new ArrayList<>();
            int targets = 1 + rnd.nextInt(8);
            for (int k = 0; k < targets; k++) {
                toLinks.add(links.get(rnd.nextInt(links.size())));
            }
            if (rnd.nextInt(5) == 0) {
                toLinks.add(from);
            }
            if (rnd.nextInt(20) == 0) {
                toLinks = new ArrayList<>(List.of(from));   // no search at all: the tree keeps its last state
            }
            double time = 7 * 3600 + rnd.nextInt(3600 * 10);
            boolean forward = rnd.nextBoolean();

            Map<Link, PathData> expected = nativeSearch.calcPathDataMap(from, toLinks, time, forward);
            Map<Link, PathData> actual = sparseSearch.calcPathDataMap(from, toLinks, time, forward);

            assertThat(actual.keySet()).as("search %d", search).isEqualTo(expected.keySet());
            for (Link to : expected.keySet()) {
                PathData e = expected.get(to);
                PathData a = actual.get(to);
                if (e == PathData.EMPTY || e == PathData.INFEASIBLE) {
                    assertThat(a).as("search %d to %s", search, to.getId()).isSameAs(e);
                    if (e == PathData.EMPTY) {
                        empty++;
                    } else {
                        infeasible++;
                    }
                    continue;
                }
                assertThat(Double.doubleToLongBits(a.getTravelTime())).as("search %d travel time to %s", search, to.getId())
                        .isEqualTo(Double.doubleToLongBits(e.getTravelTime()));
                Path ep = e.getPath();   // lazily, after both maps are complete
                Path ap = a.getPath();
                assertThat(ap.links).as("search %d links to %s", search, to.getId()).isEqualTo(ep.links);
                assertThat(ap.nodes).as("search %d nodes to %s", search, to.getId()).isEqualTo(ep.nodes);
                assertThat(Double.doubleToLongBits(ap.travelTime)).isEqualTo(Double.doubleToLongBits(ep.travelTime));
                assertThat(Double.doubleToLongBits(ap.travelCost)).isEqualTo(Double.doubleToLongBits(ep.travelCost));
                withPath++;
            }
        }
        // controls: all three kinds of path data occur
        assertThat(withPath).as("targets with a path").isGreaterThan(1000);
        assertThat(empty).as("targets on the start link").isGreaterThan(30);
        assertThat(infeasible).as("unreachable targets").isGreaterThan(10);
    }
}
