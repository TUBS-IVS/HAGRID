package org.matsim.contrib.dvrp.path;

import com.google.common.collect.Maps;
import org.matsim.api.core.v01.network.Link;
import org.matsim.api.core.v01.network.Node;
import org.matsim.contrib.dvrp.path.OneToManyPathSearch.PathData;
import org.matsim.core.router.speedy.SparseResetLeastCostPathTree;
import org.matsim.core.router.speedy.SpeedyGraph;
import org.matsim.core.router.util.LeastCostPathCalculator.Path;
import org.matsim.core.router.util.TravelDisutility;
import org.matsim.core.router.util.TravelTime;
import org.matsim.core.utils.misc.OptionalTime;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Map;
import java.util.function.Supplier;

import static java.util.stream.Collectors.toList;
import static org.matsim.contrib.dvrp.path.LeastCostPathTreeStopCriteria.allEndNodesReached;
import static org.matsim.contrib.dvrp.path.VrpPaths.FIRST_LINK_TT;

/**
 * HAGRID counterpart of {@link OneToManyPathSearch#calcPathDataMap(Link, Collection, double, boolean)} with lazy
 * path creation (dvrp 2025.0, GPL-2.0-or-later, author Michal Maciejewski), on a
 * {@link SparseResetLeastCostPathTree} instead of the native tree. NOT part of MATSim; the native class cannot be
 * given another tree (private constructor, static factory), so the few lines of {@link OneToManyPathSearch} and
 * of the package-private {@code OneToManyPathCalculator} that the extensive DRT insertion search uses are
 * mirrored here, statement by statement. The results are the native {@link PathData} objects.
 *
 * <p>Only what {@code MultiInsertionDetourPathCalculator} calls is mirrored: the map form, lazy paths, no travel
 * time limit. {@code SparseResetOneToManyPathSearchTest} compares travel times and paths against the native
 * search. Re-check against both native classes whenever the MATSim version changes
 * ({@code MatsimUpgradeGuardTest} pins their class files).
 */
public final class SparseResetOneToManyPathSearch {

    private final SparseResetLeastCostPathTree dijkstraTree;
    private final TravelTime travelTime;

    private SparseResetOneToManyPathSearch(SparseResetLeastCostPathTree dijkstraTree, TravelTime travelTime) {
        this.dijkstraTree = dijkstraTree;
        this.travelTime = travelTime;
    }

    /** As {@code OneToManyPathSearch.createSearch(graph, travelTime, travelDisutility, true)}. */
    public static SparseResetOneToManyPathSearch createSearch(SpeedyGraph graph, TravelTime travelTime,
                                                             TravelDisutility travelDisutility) {
        return new SparseResetOneToManyPathSearch(
                new SparseResetLeastCostPathTree(graph, travelTime, travelDisutility), travelTime);
    }

    /** As {@link OneToManyPathSearch#calcPathDataMap(Link, Collection, double, boolean)} with lazy paths. */
    public Map<Link, PathData> calcPathDataMap(Link fromLink, Collection<Link> toLinks, double startTime,
                                               boolean forward) {
        Search search = new Search(forward, fromLink, startTime);
        search.calculateDijkstraTree(toLinks);
        Map<Link, PathData> pathDataMap = Maps.newHashMapWithExpectedSize(toLinks.size());
        for (Link toLink : toLinks) {
            pathDataMap.put(toLink, search.createPathDataLazily(toLink));
        }
        return pathDataMap;
    }

    /** {@code OneToManyPathCalculator} of dvrp 2025.0 on the sparse tree. */
    private final class Search {
        private final boolean forwardSearch;
        private final Link fromLink;
        private final double startTime;

        Search(boolean forwardSearch, Link fromLink, double startTime) {
            this.forwardSearch = forwardSearch;
            this.fromLink = fromLink;
            this.startTime = startTime;
        }

        void calculateDijkstraTree(Collection<Link> toLinks) {
            var toNodes = toLinks.stream().filter(link -> link != fromLink).map(this::getEndNode).collect(toList());
            if (toNodes.isEmpty()) {
                return;
            }
            // native: withMaxTravelTime(allEndNodesReached(toNodes), +infinity) == allEndNodesReached(toNodes)
            var stopCriterion = allEndNodesReached(toNodes);
            if (forwardSearch) {
                dijkstraTree.calculate(fromLink, startTime, null, null, stopCriterion);
            } else {
                dijkstraTree.calculateBackwards(fromLink, startTime, null, null, stopCriterion);
            }
        }

        PathData createPathDataLazily(Link toLink) {
            if (toLink == fromLink) {
                return PathData.EMPTY;
            } else {
                Node endNode = getEndNode(toLink);
                double pathTravelTime = getTravelTime(endNode.getId().index());
                if (pathTravelTime == Double.POSITIVE_INFINITY) {
                    return PathData.INFEASIBLE;
                }
                Supplier<Path> pathSupplier = () -> createPath(endNode);
                return new PathData(pathSupplier, pathTravelTime,
                        getFirstAndLastLinkTT(fromLink, toLink, pathTravelTime, startTime));
            }
        }

        Path createPath(Node toNode) {
            int toNodeIndex = toNode.getId().index();
            double pathTravelTime = getTravelTime(toNodeIndex);
            if (pathTravelTime == Double.POSITIVE_INFINITY) {
                return null;
            }
            ArrayList<Node> nodes = new ArrayList<>();
            nodes.add(toNode);
            dijkstraTree.getNodePathIterator(toNode).forEachRemaining(nodes::add);
            ArrayList<Link> links = new ArrayList<>();
            dijkstraTree.getLinkPathIterator(toNode).forEachRemaining(links::add);
            if (forwardSearch) {
                Collections.reverse(nodes);
                Collections.reverse(links);
            }
            double cost = dijkstraTree.getCost(toNodeIndex);
            return new Path(nodes, links, pathTravelTime, cost);
        }

        private double getTravelTime(int toNodeIndex) {
            OptionalTime endTime = dijkstraTree.getTime(toNodeIndex);
            if (endTime.isUndefined()) {
                return Double.POSITIVE_INFINITY;
            }
            int travelTimeMultiplier = forwardSearch ? 1 : -1;
            return travelTimeMultiplier * (dijkstraTree.getTime(toNodeIndex).seconds() - startTime);
        }

        private Node getEndNode(Link link) {
            return forwardSearch ? link.getFromNode() : link.getToNode();
        }

        private double getFirstAndLastLinkTT(Link fromLink, Link toLink, double pathTravelTime, double time) {
            double lastLinkTT = forwardSearch
                    ? VrpPaths.getLastLinkTT(travelTime, toLink, time + pathTravelTime)
                    : VrpPaths.getLastLinkTT(travelTime, fromLink, time);
            return FIRST_LINK_TT + lastLinkTT;
        }
    }
}
