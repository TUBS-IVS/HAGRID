package org.matsim.core.router.speedy;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.matsim.api.core.v01.Coord;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.TransportMode;
import org.matsim.api.core.v01.network.Link;
import org.matsim.api.core.v01.network.Network;
import org.matsim.api.core.v01.network.NetworkFactory;
import org.matsim.api.core.v01.network.Node;
import org.matsim.contrib.dvrp.path.LeastCostPathTreeStopCriteria;
import org.matsim.core.network.NetworkUtils;
import org.matsim.core.router.util.TravelDisutility;
import org.matsim.core.router.util.TravelTime;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * {@link SparseResetLeastCostPathTree} against MATSim's {@link LeastCostPathTree}: after every search of a long
 * sequence on ONE instance each (the reset is what differs), every node slot holds the same cost, time and
 * distance and both path iterators yield the same sequences. HAGRID test in MATSim's package (package-private
 * graph accessors).
 */
@DisplayName("SparseResetLeastCostPathTree: same tree as MATSim's LeastCostPathTree, search after search")
class SparseResetLeastCostPathTreeTest {

    /** time-dependent, so a wrong start time or a stale time slot changes the tree */
    private static final TravelTime TT = (link, time, person, vehicle) -> link.getLength() / link.getFreespeed()
            * (1.0 + 0.5 * Math.abs(Math.sin(time / 900.0 + link.getId().index())));
    private static final TravelDisutility TD = new TravelDisutility() {
        @Override
        public double getLinkTravelDisutility(Link link, double time, org.matsim.api.core.v01.population.Person person,
                                              org.matsim.vehicles.Vehicle vehicle) {
            return TT.getLinkTravelTime(link, time, person, vehicle) + 0.001 * link.getLength();
        }

        @Override
        public double getLinkMinimumTravelDisutility(Link link) {
            return link.getLength() / link.getFreespeed();
        }
    };

    /**
     * 150 connected nodes with two-way and one-way links plus an island of 5 nodes nothing leads to, and ids
     * outside the network before and between, so the graph has empty slots as in the Lausitz scenario.
     */
    static Network network(String prefix, long seed) {
        Random rnd = new Random(seed);
        for (int i = 0; i < 300; i++) {
            Id.createNodeId(prefix + "ghost_before_" + i);
            Id.createLinkId(prefix + "ghost_before_" + i);
        }
        Network net = NetworkUtils.createNetwork();
        NetworkFactory f = net.getFactory();
        List<Node> nodes = new ArrayList<>();
        for (int i = 0; i < 155; i++) {
            Node n = f.createNode(Id.createNodeId(prefix + "n" + i), new Coord(rnd.nextDouble() * 5000, rnd.nextDouble() * 5000));
            net.addNode(n);
            nodes.add(n);
            Id.createNodeId(prefix + "ghost_between_" + i);
        }
        int linkNo = 0;
        for (int i = 1; i < 150; i++) {            // spanning chain, both ways
            linkNo = twoWay(net, f, prefix, linkNo, nodes.get(i - 1), nodes.get(i), rnd);
        }
        for (int k = 0; k < 220; k++) {            // chords, a third of them one-way
            Node a = nodes.get(rnd.nextInt(150));
            Node b = nodes.get(rnd.nextInt(150));
            if (a == b) {
                continue;
            }
            if (rnd.nextInt(3) == 0) {
                linkNo = oneWay(net, f, prefix, linkNo, a, b, rnd);
            } else {
                linkNo = twoWay(net, f, prefix, linkNo, a, b, rnd);
            }
        }
        for (int i = 151; i < 155; i++) {          // island 150..154: reachable from nowhere else
            linkNo = twoWay(net, f, prefix, linkNo, nodes.get(i - 1), nodes.get(i), rnd);
        }
        linkNo = oneWay(net, f, prefix, linkNo, nodes.get(150), nodes.get(0), rnd);   // island -> main, not back
        return net;
    }

    private static int twoWay(Network net, NetworkFactory f, String prefix, int linkNo, Node a, Node b, Random rnd) {
        return oneWay(net, f, prefix, oneWay(net, f, prefix, linkNo, a, b, rnd), b, a, rnd);
    }

    private static int oneWay(Network net, NetworkFactory f, String prefix, int linkNo, Node a, Node b, Random rnd) {
        Link l = f.createLink(Id.createLinkId(prefix + "l" + linkNo), a, b);
        l.setLength(50 + rnd.nextInt(900));
        l.setFreespeed(5 + rnd.nextInt(20));
        l.setCapacity(1000);
        net.addLink(l);
        Id.createLinkId(prefix + "ghost_between_" + linkNo);
        return linkNo + 1;
    }

    @Test
    @DisplayName("600 forward and backward searches, with and without a stop criterion: identical state every time")
    void sameTreeAsNativeOverASequenceOfSearches() {
        Network net = network("lcpt_", 20261127L);
        SpeedyGraph graph = SpeedyGraphBuilder.build(net);
        assertThat(graph.nodeCount).as("fixture: the graph has slots without a node").isGreaterThan(net.getNodes().size());
        LeastCostPathTree nativeTree = new LeastCostPathTree(graph, TT, TD);
        SparseResetLeastCostPathTree sparseTree = new SparseResetLeastCostPathTree(graph, TT, TD);
        List<Link> links = new ArrayList<>(net.getLinks().values());
        List<Node> nodes = new ArrayList<>(net.getNodes().values());
        Random rnd = new Random(4711L);

        int stoppedEarly = 0;
        int unreachable = 0;
        for (int search = 0; search < 600; search++) {
            Link start = links.get(rnd.nextInt(links.size()));
            double time = 6 * 3600 + rnd.nextInt(12 * 3600);
            boolean forward = rnd.nextBoolean();
            List<Node> endNodes = new ArrayList<>();
            int ends = rnd.nextInt(4) == 0 ? 0 : 1 + rnd.nextInt(6);   // a quarter of the searches run to the end
            for (int k = 0; k < ends; k++) {
                endNodes.add(nodes.get(rnd.nextInt(150)));               // main component only, so the criterion can fire
            }
            // the criterion counts down, one instance per tree
            LeastCostPathTree.StopCriterion forNative = criterion(endNodes);
            LeastCostPathTree.StopCriterion forSparse = criterion(endNodes);
            if (forward) {
                nativeTree.calculate(start, time, null, null, forNative);
                sparseTree.calculate(start, time, null, null, forSparse);
            } else {
                nativeTree.calculateBackwards(start, time, null, null, forNative);
                sparseTree.calculateBackwards(start, time, null, null, forSparse);
            }

            // the whole state, not only what the accessors show: a stale comingFromLink entry of a link off
            // every path is never read through the iterators (mutation probe 2026-11-27), so compare the arrays
            for (String field : List.of("data", "comingFrom", "fromLink", "comingFromLink")) {
                Object expected = privateArray(LeastCostPathTree.class, nativeTree, field);
                Object actual = privateArray(SparseResetLeastCostPathTree.class, sparseTree, field);
                boolean same = expected instanceof double[] d
                        ? java.util.Arrays.equals(d, (double[]) actual)
                        : java.util.Arrays.equals((int[]) expected, (int[]) actual);
                assertThat(same).as("search %d array %s", search, field).isTrue();
            }

            int reached = 0;
            for (int i = 0; i < graph.nodeCount; i++) {
                assertThat(Double.doubleToLongBits(sparseTree.getCost(i))).as("search %d cost of slot %d", search, i)
                        .isEqualTo(Double.doubleToLongBits(nativeTree.getCost(i)));
                assertThat(sparseTree.getTime(i)).as("search %d time of slot %d", search, i)
                        .isEqualTo(nativeTree.getTime(i));
                assertThat(Double.doubleToLongBits(sparseTree.getDistance(i))).as("search %d distance of slot %d", search, i)
                        .isEqualTo(Double.doubleToLongBits(nativeTree.getDistance(i)));
                if (nativeTree.getTime(i).isDefined()) {
                    reached++;
                }
            }
            for (Node node : nodes) {
                List<Node> nativeNodes = new ArrayList<>();
                nativeTree.getNodePathIterator(node).forEachRemaining(nativeNodes::add);
                List<Node> sparseNodes = new ArrayList<>();
                sparseTree.getNodePathIterator(node).forEachRemaining(sparseNodes::add);
                assertThat(sparseNodes).as("search %d node path to %s", search, node.getId()).isEqualTo(nativeNodes);
                List<Link> nativeLinks = new ArrayList<>();
                nativeTree.getLinkPathIterator(node).forEachRemaining(nativeLinks::add);
                List<Link> sparseLinks = new ArrayList<>();
                sparseTree.getLinkPathIterator(node).forEachRemaining(sparseLinks::add);
                assertThat(sparseLinks).as("search %d link path to %s", search, node.getId()).isEqualTo(nativeLinks);
            }
            if (reached < 150) {
                stoppedEarly++;
            }
            if (reached < net.getNodes().size()) {
                unreachable++;
            }
        }
        // controls: the sequence really mixes partial and full trees, or the reset is never exercised
        assertThat(stoppedEarly).as("searches that stopped before the whole main component").isGreaterThan(100);
        assertThat(600 - stoppedEarly).as("searches that covered the whole main component").isGreaterThan(50);
        assertThat(unreachable).as("searches with unreachable nodes").isGreaterThan(100);
    }

    private static Object privateArray(Class<?> type, Object tree, String name) {
        try {
            java.lang.reflect.Field f = type.getDeclaredField(name);
            f.setAccessible(true);
            return f.get(tree);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError("field " + name + " of " + type.getSimpleName()
                    + " - re-check SparseResetLeastCostPathTree against the MATSim class", e);
        }
    }

    private static LeastCostPathTree.StopCriterion criterion(List<Node> endNodes) {
        return endNodes.isEmpty()
                ? (nodeIndex, arrivalTime, travelCost, distance, departureTime) -> false
                : LeastCostPathTreeStopCriteria.allEndNodesReached(endNodes);
    }

    @Test
    @DisplayName("a graph with turn restrictions is not supported and refused")
    void turnRestrictionsAreRefused() {
        Network net = network("lcpt_tr_", 7L);
        assertThat(SparseResetLeastCostPathTree.supports(SpeedyGraphBuilder.build(net))).isTrue();
        Link first = net.getLinks().get(Id.createLinkId("lcpt_tr_l0"));
        Link next = first.getToNode().getOutLinks().values().iterator().next();
        NetworkUtils.addDisallowedNextLinks(first, TransportMode.car, List.of(next.getId()));
        SpeedyGraph restricted = SpeedyGraphBuilder.build(net, TransportMode.car);
        assertThat(SparseResetLeastCostPathTree.supports(restricted)).isFalse();
        assertThatThrownBy(() -> new SparseResetLeastCostPathTree(restricted, TT, TD))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("turn restrictions");
    }
}
