package org.matsim.contrib.drt.optimizer.insertion.extensive;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.network.Link;
import org.matsim.api.core.v01.network.Network;
import org.matsim.contrib.drt.optimizer.Waypoint;
import org.matsim.contrib.drt.passenger.DrtRequest;
import org.matsim.contrib.drt.run.DrtConfigGroup;
import org.matsim.contrib.dvrp.path.OneToManyPathSearch.PathData;
import org.matsim.contrib.dvrp.path.SparseResetOneToManyPathSearch;
import org.matsim.core.mobsim.framework.events.MobsimBeforeCleanupEvent;
import org.matsim.core.router.speedy.SparseResetLeastCostPathTree;
import org.matsim.core.router.speedy.SpeedyGraph;
import org.matsim.core.router.speedy.SpeedyGraphBuilder;
import org.matsim.core.router.util.TravelDisutility;
import org.matsim.core.router.util.TravelTime;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Function;
import java.util.stream.Stream;

import static org.matsim.contrib.drt.optimizer.insertion.InsertionGenerator.Insertion;

/**
 * HAGRID replacement of {@link MultiInsertionDetourPathCalculator} (drt 2025.0, GPL-2.0-or-later, author
 * michalm) - NOT part of MATSim. It lives in MATSim's package because the native class, {@link DetourPathDataCache}
 * consumers and the insertion search that takes it are package-private (as {@link SplitStageExtensiveInsertionSearch}).
 *
 * <p>Same four one-to-many searches per request, in the same four tasks, with the same results; two costs that
 * grow with the WHOLE scenario network instead of the DRT network are gone (flight recorder v2, short test
 * 2026-11-26: 36.9 % of all samples):
 * <ol>
 *   <li>the native {@code getDetourLinks} collects a handful of links in an {@code IdMap} over all link ids
 *       (474,453 slots in the Lausitz scenario) and its {@code values()} is scanned twice per search;
 *       {@link #distinctByIdIndex} returns the same links in the same order from a small map;</li>
 *   <li>the native search tree resets its state over all node and link slots per search;
 *       {@link SparseResetLeastCostPathTree} resets what the last search touched.</li>
 * </ol>
 *
 * <p>Subclass, because the insertion search wants the native type. The native fields are not used: the
 * {@code @VisibleForTesting} constructor is called with no searches (the public one would build four native
 * trees of several megabytes per QSim), and {@link #calculatePaths} is replaced as a whole.
 *
 * <p>Re-check against the native class whenever the MATSim version changes ({@code MatsimUpgradeGuardTest}
 * pins its class file).
 */
final class SparseDetourPathCalculator extends MultiInsertionDetourPathCalculator {

    private static final Logger LOG = LogManager.getLogger(SparseDetourPathCalculator.class);

    private final SparseResetOneToManyPathSearch toPickupPathSearch;
    private final SparseResetOneToManyPathSearch fromPickupPathSearch;
    private final SparseResetOneToManyPathSearch toDropoffPathSearch;
    private final SparseResetOneToManyPathSearch fromDropoffPathSearch;
    private final ExecutorService executorService;

    /**
     * The calculator for {@code network}: this class, or the native one when the network has turn restrictions
     * (the sparse tree does not support them).
     */
    static MultiInsertionDetourPathCalculator create(Network network, TravelTime travelTime,
                                                     TravelDisutility travelDisutility, DrtConfigGroup drtCfg) {
        SpeedyGraph graph = SpeedyGraphBuilder.build(network);
        if (!SparseResetLeastCostPathTree.supports(graph)) {
            LOG.warn("DRT network of mode {} has turn restrictions: native detour path calculator (no sparse reset)",
                    drtCfg.getMode());
            return new MultiInsertionDetourPathCalculator(network, travelTime, travelDisutility, drtCfg);
        }
        return new SparseDetourPathCalculator(graph, travelTime, travelDisutility, drtCfg.getNumberOfThreads());
    }

    SparseDetourPathCalculator(SpeedyGraph graph, TravelTime travelTime, TravelDisutility travelDisutility,
                               int numberOfThreads) {
        super(null, null, null, null, 1);   // native searches unused, see class comment
        toPickupPathSearch = SparseResetOneToManyPathSearch.createSearch(graph, travelTime, travelDisutility);
        fromPickupPathSearch = SparseResetOneToManyPathSearch.createSearch(graph, travelTime, travelDisutility);
        toDropoffPathSearch = SparseResetOneToManyPathSearch.createSearch(graph, travelTime, travelDisutility);
        fromDropoffPathSearch = SparseResetOneToManyPathSearch.createSearch(graph, travelTime, travelDisutility);
        executorService = Executors.newFixedThreadPool(Math.min(numberOfThreads, MAX_THREADS));
    }

    @Override
    DetourPathDataCache calculatePaths(DrtRequest drtRequest, List<Insertion> filteredInsertions) {
        // as the native method: four tasks, one per search
        var pathsToPickupFuture = executorService.submit(() -> calcPathsToPickup(drtRequest, filteredInsertions));
        var pathsFromPickupFuture = executorService.submit(() -> calcPathsFromPickup(drtRequest, filteredInsertions));
        var pathsToDropoffFuture = executorService.submit(() -> calcPathsToDropoff(drtRequest, filteredInsertions));
        var pathsFromDropoffFuture = executorService.submit(
                () -> calcPathsFromDropoff(drtRequest, filteredInsertions));

        try {
            return new DetourPathDataCache(pathsToPickupFuture.get(), pathsFromPickupFuture.get(),
                    pathsToDropoffFuture.get(), pathsFromDropoffFuture.get(), PathData.EMPTY);
        } catch (InterruptedException | ExecutionException e) {
            throw new RuntimeException(e);
        }
    }

    private Map<Link, PathData> calcPathsToPickup(DrtRequest drtRequest, List<Insertion> filteredInsertions) {
        // calc backward dijkstra from pickup to ends of selected stops + starts
        double earliestPickupTime = drtRequest.getEarliestStartTime(); // optimistic
        List<Link> toLinks = distinctByIdIndex(
                filteredInsertions.stream().map(insertion -> insertion.pickup.previousWaypoint.getLink()));
        return toPickupPathSearch.calcPathDataMap(drtRequest.getFromLink(), toLinks, earliestPickupTime, false);
    }

    private Map<Link, PathData> calcPathsFromPickup(DrtRequest drtRequest, List<Insertion> filteredInsertions) {
        // calc forward dijkstra from pickup to beginnings of selected stops + dropoff
        double earliestPickupTime = drtRequest.getEarliestStartTime(); // optimistic
        List<Link> toLinks = distinctByIdIndex(
                filteredInsertions.stream().map(insertion -> insertion.pickup.nextWaypoint.getLink()));
        return fromPickupPathSearch.calcPathDataMap(drtRequest.getFromLink(), toLinks, earliestPickupTime, true);
    }

    private Map<Link, PathData> calcPathsToDropoff(DrtRequest drtRequest, List<Insertion> filteredInsertions) {
        // calc backward dijkstra from dropoff to ends of selected stops
        double latestDropoffTime = drtRequest.getLatestArrivalTime(); // pessimistic
        List<Link> toLinks = distinctByIdIndex(filteredInsertions.stream()
                .filter(insertion -> !(insertion.dropoff.previousWaypoint instanceof Waypoint.Pickup))
                .map(insertion -> insertion.dropoff.previousWaypoint.getLink()));
        return toDropoffPathSearch.calcPathDataMap(drtRequest.getToLink(), toLinks, latestDropoffTime, false);
    }

    private Map<Link, PathData> calcPathsFromDropoff(DrtRequest drtRequest, List<Insertion> filteredInsertions) {
        // calc forward dijkstra from dropoff to beginnings of selected stops
        double latestDropoffTime = drtRequest.getLatestArrivalTime(); // pessimistic
        List<Link> toLinks = distinctByIdIndex(filteredInsertions.stream()
                .filter(insertion -> !(insertion.dropoff.nextWaypoint instanceof Waypoint.End))
                .map(insertion -> insertion.dropoff.nextWaypoint.getLink()));
        return fromDropoffPathSearch.calcPathDataMap(drtRequest.getToLink(), toLinks, latestDropoffTime, true);
    }

    /**
     * The native {@code getDetourLinks}: per link id the first link seen, in ascending id index - what
     * {@code IdMap.putIfAbsent} + {@code IdMap.values()} yield, without an array over all link ids.
     */
    static List<Link> distinctByIdIndex(Stream<Link> links) {
        Map<Id<Link>, Link> byId = new HashMap<>();
        links.forEach(link -> byId.putIfAbsent(link.getId(), link));
        List<Link> distinct = new ArrayList<>(byId.values());
        distinct.sort(Comparator.comparingInt((Link link) -> link.getId().index()));
        return distinct;
    }

    /** For tests: the function form the native method has. */
    static List<Link> distinctByIdIndex(Stream<Insertion> insertions, Function<Insertion, Link> detourLinkExtractor) {
        return distinctByIdIndex(insertions.map(detourLinkExtractor));
    }

    @Override
    public void notifyMobsimBeforeCleanup(@SuppressWarnings("rawtypes") MobsimBeforeCleanupEvent e) {
        executorService.shutdown();
        super.notifyMobsimBeforeCleanup(e);   // the unused pool of the native constructor
    }
}
