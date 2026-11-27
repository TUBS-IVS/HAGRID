package org.matsim.core.router.speedy;

import com.google.common.base.Preconditions;
import org.matsim.api.core.v01.network.Link;
import org.matsim.api.core.v01.network.Node;
import org.matsim.api.core.v01.population.Person;
import org.matsim.core.router.util.TravelDisutility;
import org.matsim.core.router.util.TravelTime;
import org.matsim.core.utils.misc.OptionalTime;
import org.matsim.vehicles.Vehicle;

import java.util.Arrays;
import java.util.Iterator;
import java.util.NoSuchElementException;

/**
 * HAGRID copy of MATSim's {@link LeastCostPathTree} (matsim 2025.0, GPL-2.0-or-later; authors mrieser / Simunto,
 * hrewald and nkuehnel / MOIA) with ONE change: the search state is reset for the nodes and links the previous
 * search touched instead of for the whole graph. It is NOT part of MATSim and lives in MATSim's package only
 * because {@link SpeedyGraph#nodeCount}, {@link SpeedyGraph#getNode(int)}, {@link SpeedyGraph#getLink(int)} and
 * {@link NodeMinHeap} are package-private.
 *
 * <p><b>Why.</b> A {@link SpeedyGraph} is dimensioned by the global id counters ({@code Id.getNumberOfIds}), not by
 * the network it is built from. In the Lausitz scenario that is 264,184 node slots and 474,453 link slots for a
 * DRT network of 1,315 nodes. The native tree fills three arrays over all node slots before every search, fills a
 * fourth over all link slots after it and then walks all node slots once more. Flight recorder, v2, 12
 * iterations: {@code Arrays.fill} 19.1 % of all samples (short test 2026-11-26).
 *
 * <p><b>Same result by construction.</b> Before a search every slot holds the value the native fills write
 * (cost/time/distance = +infinity, {@code comingFrom} = {@code fromLink} = {@code comingFromLink} = -1): the
 * constructor fills once, and {@link #reset()} restores exactly the slots written since. The search loop is the
 * native one, statement by statement. The native post-pass sets {@code comingFromLink[l] = fromLink[i]} for
 * every out-link (backwards: in-link) {@code l} of every node {@code i}; for a node the search never reached
 * that is -1, the value already there, so the pass over the touched nodes writes the same array.
 * {@code SparseResetLeastCostPathTreeTest} compares every node's cost, time, distance and both path iterators
 * against the native tree over sequences of forward and backward searches.
 *
 * <p><b>Not supported:</b> graphs with turn restrictions (the native tree then also consolidates coloured node
 * copies over all slots). {@link #supports(SpeedyGraph)} tells; the constructor refuses such a graph.
 *
 * <p>Not thread-safe, like the native tree. Re-check against {@link LeastCostPathTree} whenever the MATSim
 * version changes ({@code MatsimUpgradeGuardTest} pins the native class file).
 */
public final class SparseResetLeastCostPathTree {

    private final SpeedyGraph graph;
    private final TravelTime tt;
    private final TravelDisutility td;
    private final double[] data; // 3 entries per node: cost, time, distance
    private final int[] comingFrom;
    private final int[] fromLink;
    private final int[] comingFromLink;
    private final SpeedyGraph.LinkIterator outLI;
    private final SpeedyGraph.LinkIterator inLI;
    private final NodeMinHeap pq;

    /** Nodes whose data the last search wrote, and links whose {@code comingFromLink} it wrote. */
    private int[] touchedNodes = new int[1024];
    private int touchedNodeCount;
    private int[] touchedLinks = new int[4096];
    private int touchedLinkCount;

    /** Whether this tree can stand in for the native one on {@code graph} (no turn restrictions). */
    public static boolean supports(SpeedyGraph graph) {
        return graph.getTurnRestrictions().isEmpty();
    }

    public SparseResetLeastCostPathTree(SpeedyGraph graph, TravelTime tt, TravelDisutility td) {
        Preconditions.checkArgument(supports(graph),
                "graph with turn restrictions: use the native LeastCostPathTree");
        this.graph = graph;
        this.tt = tt;
        this.td = td;
        this.data = new double[graph.nodeCount * 3];
        this.comingFrom = new int[graph.nodeCount];
        this.fromLink = new int[graph.nodeCount];
        this.comingFromLink = new int[graph.linkCount];
        this.pq = new NodeMinHeap(graph.nodeCount, this::getCost, this::setCost);
        this.outLI = graph.getOutLinkIterator();
        this.inLI = graph.getInLinkIterator();
        // once, what the native tree fills per search
        Arrays.fill(this.data, Double.POSITIVE_INFINITY);
        Arrays.fill(this.comingFrom, -1);
        Arrays.fill(this.fromLink, -1);
        Arrays.fill(this.comingFromLink, -1);
    }

    /** Restores the state the native fills produce, for the slots written since the last reset. */
    private void reset() {
        for (int k = 0; k < touchedNodeCount; k++) {
            int node = touchedNodes[k];
            int index = node * 3;
            this.data[index] = Double.POSITIVE_INFINITY;
            this.data[index + 1] = Double.POSITIVE_INFINITY;
            this.data[index + 2] = Double.POSITIVE_INFINITY;
            this.comingFrom[node] = -1;
            this.fromLink[node] = -1;
        }
        touchedNodeCount = 0;
        for (int k = 0; k < touchedLinkCount; k++) {
            this.comingFromLink[touchedLinks[k]] = -1;
        }
        touchedLinkCount = 0;
    }

    private void touchNode(int node) {
        if (touchedNodeCount == touchedNodes.length) {
            touchedNodes = Arrays.copyOf(touchedNodes, touchedNodes.length * 2);
        }
        touchedNodes[touchedNodeCount++] = node;
    }

    private void touchLink(int link) {
        if (touchedLinkCount == touchedLinks.length) {
            touchedLinks = Arrays.copyOf(touchedLinks, touchedLinks.length * 2);
        }
        touchedLinks[touchedLinkCount++] = link;
    }

    /** As {@link LeastCostPathTree#calculate(Link, double, Person, Vehicle, LeastCostPathTree.StopCriterion)}. */
    public void calculate(Link startLink, double startTime, Person person, Vehicle vehicle,
                          LeastCostPathTree.StopCriterion stopCriterion) {
        int startNode = startLink.getToNode().getId().index();

        reset();
        touchNode(startNode);
        setData(startNode, 0, startTime, 0);

        this.pq.clear();
        this.pq.insert(startNode);

        while (!this.pq.isEmpty()) {
            final int nodeIdx = this.pq.poll();
            double currTime = getTimeRaw(nodeIdx);
            Preconditions.checkState(currTime != Double.POSITIVE_INFINITY, "Undefined Time");
            double currCost = getCost(nodeIdx);
            double currDistance = getDistance(nodeIdx);

            if (stopCriterion.stop(graph.getNode(nodeIdx).getId().index(), currTime, currCost, currDistance,
                    startTime)) {
                break;
            }

            this.outLI.reset(nodeIdx);
            while (this.outLI.next()) {
                int linkIdx = this.outLI.getLinkIndex();
                Link link = this.graph.getLink(linkIdx);
                int toNode = this.outLI.getToNodeIndex();

                double travelTime = this.tt.getLinkTravelTime(link, currTime, person, vehicle);
                double newTime = currTime + travelTime;
                double newCost = currCost + this.td.getLinkTravelDisutility(link, currTime, person, vehicle);

                double oldCost = getCost(toNode);
                if (Double.isFinite(oldCost)) {
                    if (newCost < oldCost) {
                        this.pq.decreaseKey(toNode, newCost);
                        setData(toNode, newCost, newTime, currDistance + link.getLength());
                        this.comingFrom[toNode] = nodeIdx;
                        this.fromLink[toNode] = linkIdx;
                    }
                } else {
                    touchNode(toNode);
                    setData(toNode, newCost, newTime, currDistance + link.getLength());
                    this.pq.insert(toNode);
                    this.comingFrom[toNode] = nodeIdx;
                    this.fromLink[toNode] = linkIdx;
                }
            }
        }

        // native: comingFromLink of every out-link of every node; untouched nodes yield -1, already there
        for (int k = 0; k < touchedNodeCount; k++) {
            int node = touchedNodes[k];
            int previousLinkIdx = fromLink[node];
            this.outLI.reset(node);
            while (this.outLI.next()) {
                int linkIdx = this.outLI.getLinkIndex();
                this.comingFromLink[linkIdx] = previousLinkIdx;
                touchLink(linkIdx);
            }
        }
    }

    /**
     * As {@link LeastCostPathTree#calculateBackwards(Link, double, Person, Vehicle, LeastCostPathTree.StopCriterion)}.
     */
    public void calculateBackwards(Link arrivalLink, double arrivalTime, Person person, Vehicle vehicle,
                                   LeastCostPathTree.StopCriterion stopCriterion) {
        int arrivalNode = arrivalLink.getFromNode().getId().index();

        reset();
        touchNode(arrivalNode);
        setData(arrivalNode, 0, arrivalTime, 0);

        this.pq.clear();
        this.pq.insert(arrivalNode);

        while (!this.pq.isEmpty()) {
            final int nodeIdx = this.pq.poll();
            double currTime = getTimeRaw(nodeIdx);
            Preconditions.checkState(currTime != Double.POSITIVE_INFINITY, "Undefined Time");
            double currCost = getCost(nodeIdx);
            double currDistance = getDistance(nodeIdx);

            if (stopCriterion.stop(graph.getNode(nodeIdx).getId().index(), arrivalTime, currCost, currDistance,
                    currTime)) {
                break;
            }

            this.inLI.reset(nodeIdx);
            while (this.inLI.next()) {
                int linkIdx = this.inLI.getLinkIndex();
                Link link = this.graph.getLink(linkIdx);
                int fromNode = this.inLI.getFromNodeIndex();

                double travelTime = this.tt.getLinkTravelTime(link, currTime, person, vehicle);
                double newTime = currTime - travelTime;
                double newCost = currCost + this.td.getLinkTravelDisutility(link, currTime, person, vehicle);

                double oldCost = getCost(fromNode);
                if (Double.isFinite(oldCost)) {
                    if (newCost < oldCost) {
                        this.pq.decreaseKey(fromNode, newCost);
                        setData(fromNode, newCost, newTime, currDistance + link.getLength());
                        this.comingFrom[fromNode] = nodeIdx;
                        this.fromLink[fromNode] = linkIdx;
                    }
                } else {
                    touchNode(fromNode);
                    setData(fromNode, newCost, newTime, currDistance + link.getLength());
                    this.pq.insert(fromNode);
                    this.comingFrom[fromNode] = nodeIdx;
                    this.fromLink[fromNode] = linkIdx;
                }
            }
        }

        // native: comingFromLink of every in-link of every node; untouched nodes yield -1, already there
        for (int k = 0; k < touchedNodeCount; k++) {
            int node = touchedNodes[k];
            int previousLinkIdx = fromLink[node];
            this.inLI.reset(node);
            while (this.inLI.next()) {
                int linkIdx = this.inLI.getLinkIndex();
                this.comingFromLink[linkIdx] = previousLinkIdx;
                touchLink(linkIdx);
            }
        }
    }

    public double getCost(int nodeIndex) {
        return this.data[nodeIndex * 3];
    }

    private double getTimeRaw(int nodeIndex) {
        return this.data[nodeIndex * 3 + 1];
    }

    public OptionalTime getTime(int nodeIndex) {
        double time = getTimeRaw(nodeIndex);
        if (Double.isInfinite(time)) {
            return OptionalTime.undefined();
        }
        return OptionalTime.defined(time);
    }

    public double getDistance(int nodeIndex) {
        return this.data[nodeIndex * 3 + 2];
    }

    private void setCost(int nodeIndex, double cost) {
        this.data[nodeIndex * 3] = cost;
    }

    private void setData(int nodeIndex, double cost, double time, double distance) {
        int index = nodeIndex * 3;
        this.data[index] = cost;
        this.data[index + 1] = time;
        this.data[index + 2] = distance;
    }

    /** As {@link LeastCostPathTree#getNodePathIterator(Node)}. */
    public Iterator<Node> getNodePathIterator(Node node) {
        return new PathIterator(node);
    }

    /** As {@link LeastCostPathTree#getLinkPathIterator(Node)}. */
    public Iterator<Link> getLinkPathIterator(Node node) {
        return new LinkPathIterator(node);
    }

    private final class PathIterator implements Iterator<Node> {
        private int current;

        PathIterator(Node startNode) {
            current = startNode.getId().index();
        }

        @Override
        public Node next() {
            current = comingFrom[current];
            if (current < 0) {
                throw new NoSuchElementException();
            }
            return graph.getNode(current);
        }

        @Override
        public boolean hasNext() {
            return comingFrom[current] >= 0;
        }
    }

    private final class LinkPathIterator implements Iterator<Link> {
        private boolean firstStep = true;
        private int current;

        LinkPathIterator(Node startNode) {
            current = fromLink[startNode.getId().index()];
        }

        @Override
        public Link next() {
            if (firstStep) {
                firstStep = false;
                return graph.getLink(current);
            }
            current = comingFromLink[current];
            if (current < 0) {
                throw new NoSuchElementException();
            }
            return graph.getLink(current);
        }

        @Override
        public boolean hasNext() {
            return current >= 0 && (comingFromLink[current] >= 0 || firstStep);
        }
    }
}
