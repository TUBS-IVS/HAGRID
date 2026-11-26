package hagrid.lausitz.drt;

import hagrid.lausitz.shareduse.SharedUse;
import hagrid.lausitz.simulation.BackgroundTraffic;
import org.locationtech.jts.geom.Coordinate;
import org.locationtech.jts.geom.Geometry;
import org.locationtech.jts.geom.GeometryFactory;
import org.locationtech.jts.geom.prep.PreparedGeometry;
import org.locationtech.jts.geom.prep.PreparedGeometryFactory;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.network.Link;
import org.matsim.api.core.v01.network.Network;
import org.matsim.api.core.v01.network.Node;
import org.matsim.contrib.dvrp.path.VrpPaths;
import org.matsim.contrib.dvrp.trafficmonitoring.QSimFreeSpeedTravelTime;
import org.matsim.core.router.util.TravelTime;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;

/**
 * The two preprocessed terms of the vehicle service end ({@link ServiceWindow}, spec 2026-11-17
 * section 7.2): the journey bound {@code maxJourneyBoundS = alpha * D + beta} and the return reserve.
 *
 * <p><b>Conservative travel time.</b> Every bound here is taken over one {@link TravelTime}, queried
 * as a time-invariant upper envelope (at time 0). v2 passes {@link #freeFlow()}; with background
 * traffic (Teilplan C, task C3) the caller passes {@link #conservativeTravelTime} - per link the maximum of
 * the C2 tables and free flow over the whole day - the same object for the journey bound and the way home.
 *
 * <p><b>Convention.</b> A trip from link {@code a} to link {@code b != a} takes what
 * {@code VrpPaths.createPath} gives {@code DrtRouteCreator} and {@code EmptyVehicleRelocator}:
 * {@code FIRST_LINK_TT - NODE_TRANSITION_TIME + (shortest time a.toNode -> b.fromNode) + tt(b)}. The
 * network is directed: the way back can be much longer than the way out, so no undirected or
 * eccentricity estimate is used (on a directed network it is no bound).
 *
 * <p><b>Service-area links.</b> Links of the DRT network with their from- or to-node inside the area,
 * the rule {@code PrepareNetwork.prepareDrtNetwork} gives links the drt mode by (matsim-lausitz 2.0,
 * bytecode) - so in production every link of the DRT network, a superset of the DRT stops. A vehicle
 * can stand on any of them. {@code area == null} takes every link of {@code drtNet}.
 */
public final class ReturnReserveCalculator {

    /** Positive safety distance: MATSim plans a relocation only with an arrival STRICTLY before the service end. */
    public static final double MARGIN_S = 60.0;

    /**
     * Longest rest of a running stop when the last drop-off has begun: the longest stop any arm plans
     * after the last pickup - native 60 s (legacy), 28/18 s (harmann), the 60 s parcel floor (1c;
     * parcel stops end with the delivery day at 21:00, before the last pickup).
     */
    public static final double MAX_RESIDUAL_STOP_S = Math.max(
            Math.max(DrtConfigComposer.STOP_DURATION_S, SharedUse.PARCEL_STOP_FLOOR_S),
            Math.max(PaxStopTimes.BOARDING_S, PaxStopTimes.ALIGHTING_S));

    private static final double TRIP_OFFSET_S = VrpPaths.FIRST_LINK_TT - VrpPaths.NODE_TRANSITION_TIME;

    private ReturnReserveCalculator() {
    }

    /**
     * The conservative travel times the bounds can be computed with, each with the label the inputs
     * fingerprint records. One source: the preprocessing creates the travel time from the same constant
     * whose label goes into the fingerprint ({@link #conservativeFor}).
     */
    public enum ConservativeTravelTime {
        /** The QSim free-flow link time DVRP itself starts from (1 s time step). */
        QSIM_FREE_FLOW("qsimFreeFlow"),
        /**
         * {@code backgroundTraffic} (Teilplan C task C3, ruling C2-M3): per link the maximum of the C2
         * daily-max slot, the C2 jsprit mean and {@link #QSIM_FREE_FLOW} - a link in neither table keeps free
         * flow. Time-invariant: the worst value of the day at every time.
         */
        BACKGROUND_PROFILE_MAX("max(bgDailyMax,bgJsprit,qsimFreeFlow)");

        private final String label;

        ConservativeTravelTime(String label) {
            this.label = label;
        }

        /** The fingerprint label ({@code serviceWindow.formula}, {@code travelTime=...}). */
        public String label() {
            return label;
        }

        /** {@link #QSIM_FREE_FLOW} only; {@link #BACKGROUND_PROFILE_MAX} needs its tables ({@link #create(Path)}). */
        public TravelTime create() {
            if (this != QSIM_FREE_FLOW) {
                throw new IllegalStateException(label + " needs the backgroundTraffic directory: create(Path)");
            }
            return new QSimFreeSpeedTravelTime(1.0);
        }

        /** {@link #BACKGROUND_PROFILE_MAX} over the C2 tables in {@code backgroundDir}. */
        public TravelTime create(Path backgroundDir) {
            if (this != BACKGROUND_PROFILE_MAX) {
                throw new IllegalStateException(label + " takes no background directory: create()");
            }
            Map<Id<Link>, Double> profileMax = BackgroundTraffic.profileMaxLinkTimes(backgroundDir);
            TravelTime freeFlow = QSIM_FREE_FLOW.create();
            return (link, time, person, vehicle) -> Math.max(freeFlow.getLinkTravelTime(link, time, person, vehicle),
                    profileMax.getOrDefault(link.getId(), 0.0));
        }
    }

    /** v2's conservative travel time (free flow): used by the preprocessing and named in the fingerprint. */
    public static final ConservativeTravelTime V2_CONSERVATIVE = ConservativeTravelTime.QSIM_FREE_FLOW;

    /** {@code V2_CONSERVATIVE.create()}. */
    public static TravelTime freeFlow() {
        return V2_CONSERVATIVE.create();
    }

    /** The conservative travel time of a run's {@code backgroundTraffic} value: off = {@link #V2_CONSERVATIVE}. */
    public static ConservativeTravelTime conservativeFor(String backgroundTraffic) {
        return BackgroundTraffic.isOn(backgroundTraffic) ? ConservativeTravelTime.BACKGROUND_PROFILE_MAX
                : V2_CONSERVATIVE;
    }

    /** {@link #conservativeFor}{@code (backgroundTraffic)}, created (over the C2 tables when on). */
    public static TravelTime conservativeTravelTime(String backgroundTraffic) {
        ConservativeTravelTime c = conservativeFor(backgroundTraffic);
        return c == V2_CONSERVATIVE ? c.create() : c.create(Path.of(backgroundTraffic.trim()));
    }

    /**
     * The production bounds: {@code alpha}/{@code beta} of the composed DRT constraint set, the
     * rebalancing interval and {@link #MARGIN_S}.
     */
    public static ServiceWindow.Bounds bounds(Network drtNet, Geometry area,
                                              Map<Id<Link>, Id<Link>> ownDepotByStartLink, TravelTime conservative) {
        double d = maxDirectRideTimeS(drtNet, area, conservative);
        return new ServiceWindow.Bounds(
                maxJourneyBoundS(d, DrtConfigComposer.MAX_TRAVEL_TIME_ALPHA, DrtConfigComposer.MAX_TRAVEL_TIME_BETA_S),
                reserveSeconds(drtNet, area, ownDepotByStartLink, conservative,
                        DrtConfigComposer.REBALANCE_INTERVAL_S, MARGIN_S));
    }

    /**
     * Return reserve = longest directed trip from a service-area link to the vehicle's own depot link
     * + {@code rebalancingIntervalS} (an idle vehicle waits up to one tick for its relocation)
     * + {@link #MAX_RESIDUAL_STOP_S} + {@code marginS}.
     *
     * @param ownDepotByStartLink vehicle start link -> its own depot link (in production the same link:
     *                            vehicles start on their depot's link)
     */
    public static double reserveSeconds(Network drtNet, Geometry area, Map<Id<Link>, Id<Link>> ownDepotByStartLink,
                                        TravelTime conservative, double rebalancingIntervalS, double marginS) {
        if (!(marginS > 0.0)) {
            throw new IllegalArgumentException("marginS must be > 0 (arrival strictly before the service end): " + marginS);
        }
        return maxHomeTravelTimeS(drtNet, area, ownDepotByStartLink.values(), conservative)
                + rebalancingIntervalS + MAX_RESIDUAL_STOP_S + marginS;
    }

    /**
     * Longest directed trip from any service-area link to any of {@code depotLinks}: one Dijkstra per
     * depot on the reversed network, from the depot link's from-node.
     *
     * @throws IllegalStateException when a service-area link cannot reach a depot
     */
    public static double maxHomeTravelTimeS(Network drtNet, Geometry area, Collection<Id<Link>> depotLinks,
                                            TravelTime conservative) {
        if (depotLinks.isEmpty()) {
            throw new IllegalStateException("no depot link given: the way home - and so the return reserve -"
                    + " would silently be 0");
        }
        Graph g = new Graph(drtNet, conservative);
        List<Link> origins = nonEmptyServiceAreaLinks(drtNet, area);
        double max = 0.0;
        for (Id<Link> depotId : new LinkedHashSet<>(depotLinks)) {
            Link depot = drtNet.getLinks().get(depotId);
            if (depot == null) {
                throw new IllegalArgumentException("depot link " + depotId + " is not in the DRT network");
            }
            double[] toDepot = g.dijkstra(g.index(depot.getFromNode()), true);
            double depotTt = g.linkTime(depot);
            for (Link l : origins) {
                if (l == depot) {
                    continue;
                }
                double path = toDepot[g.index(l.getToNode())];
                if (Double.isInfinite(path)) {
                    throw new IllegalStateException("service-area link " + l.getId() + " cannot reach depot link "
                            + depotId + " on the DRT network: no return reserve can cover it");
                }
                max = Math.max(max, TRIP_OFFSET_S + path + depotTt);
            }
        }
        return max;
    }

    /**
     * {@code D}: the exact maximum of the directed shortest trip time over all ordered pairs of distinct
     * service-area links (one forward Dijkstra per distinct origin node).
     *
     * @throws IllegalStateException when some pair is not connected
     */
    public static double maxDirectRideTimeS(Network drtNet, Geometry area, TravelTime conservative) {
        Graph g = new Graph(drtNet, conservative);
        List<Link> links = nonEmptyServiceAreaLinks(drtNet, area);
        Map<Node, List<Link>> byToNode = new HashMap<>();
        for (Link l : links) {
            byToNode.computeIfAbsent(l.getToNode(), n -> new ArrayList<>()).add(l);
        }
        double max = 0.0;
        for (Map.Entry<Node, List<Link>> origin : byToNode.entrySet()) {
            double[] dist = g.dijkstra(g.index(origin.getKey()), false);
            for (Link to : links) {
                double path = dist[g.index(to.getFromNode())];
                for (Link from : origin.getValue()) {
                    if (from == to) {
                        continue;
                    }
                    if (Double.isInfinite(path)) {
                        throw new IllegalStateException("no DRT path from link " + from.getId() + " to link "
                                + to.getId() + ": the DRT network is not strongly connected");
                    }
                    max = Math.max(max, TRIP_OFFSET_S + path + g.linkTime(to));
                }
            }
        }
        return max;
    }

    /** {@code alpha * D + beta}: the longest a request may take from its departure to its arrival. */
    public static double maxJourneyBoundS(double maxDirectRideTimeS, double alpha, double beta) {
        return alpha * maxDirectRideTimeS + beta;
    }

    /**
     * {@link #serviceAreaLinks}, but an empty set fails: a maximum over nothing would be a silent 0 s
     * bound (wrong area file, CRS mismatch, empty DRT network).
     */
    private static List<Link> nonEmptyServiceAreaLinks(Network drtNet, Geometry area) {
        List<Link> links = serviceAreaLinks(drtNet, area);
        if (links.isEmpty()) {
            throw new IllegalStateException("no DRT link lies in the service area (" + drtNet.getLinks().size()
                    + " DRT links; area " + (area == null ? "none" : area.getEnvelopeInternal()) + "): the"
                    + " journey bound and the return reserve would silently be 0 - check the area file and its CRS");
        }
        return links;
    }

    /** DRT links with from- or to-node inside {@code area} (all links when {@code area == null}). */
    static List<Link> serviceAreaLinks(Network drtNet, Geometry area) {
        if (area == null) {
            return new ArrayList<>(drtNet.getLinks().values());
        }
        PreparedGeometry prepared = PreparedGeometryFactory.prepare(area);
        GeometryFactory gf = new GeometryFactory();
        List<Link> out = new ArrayList<>();
        for (Link l : drtNet.getLinks().values()) {
            if (inside(prepared, gf, l.getFromNode()) || inside(prepared, gf, l.getToNode())) {
                out.add(l);
            }
        }
        return out;
    }

    private static boolean inside(PreparedGeometry area, GeometryFactory gf, Node n) {
        return area.contains(gf.createPoint(new Coordinate(n.getCoord().getX(), n.getCoord().getY())));
    }

    /** Array-backed node graph with one time per link (the conservative envelope at time 0). */
    private static final class Graph {
        private final Map<Id<Node>, Integer> index = new HashMap<>();
        private final int[][] out;
        private final int[][] in;
        private final int[] from;
        private final int[] to;
        private final double[] time;
        private final Map<Id<Link>, Integer> linkIndex = new HashMap<>();

        Graph(Network net, TravelTime tt) {
            int n = 0;
            for (Node node : net.getNodes().values()) {
                index.put(node.getId(), n++);
            }
            int m = net.getLinks().size();
            from = new int[m];
            to = new int[m];
            time = new double[m];
            int[] outDeg = new int[n];
            int[] inDeg = new int[n];
            int k = 0;
            for (Link l : net.getLinks().values()) {
                from[k] = index.get(l.getFromNode().getId());
                to[k] = index.get(l.getToNode().getId());
                time[k] = tt.getLinkTravelTime(l, 0.0, null, null);
                if (!(time[k] >= 0.0) || Double.isInfinite(time[k])) {
                    throw new IllegalArgumentException("link " + l.getId() + " has no finite travel time: " + time[k]);
                }
                linkIndex.put(l.getId(), k);
                outDeg[from[k]]++;
                inDeg[to[k]]++;
                k++;
            }
            out = new int[n][];
            in = new int[n][];
            for (int i = 0; i < n; i++) {
                out[i] = new int[outDeg[i]];
                in[i] = new int[inDeg[i]];
            }
            int[] o = new int[n];
            int[] p = new int[n];
            for (int e = 0; e < m; e++) {
                out[from[e]][o[from[e]]++] = e;
                in[to[e]][p[to[e]]++] = e;
            }
        }

        int index(Node node) {
            return index.get(node.getId());
        }

        double linkTime(Link l) {
            return time[linkIndex.get(l.getId())];
        }

        /** Shortest times from {@code source} (forward) or to {@code source} ({@code reversed}). */
        double[] dijkstra(int source, boolean reversed) {
            double[] dist = new double[out.length];
            Arrays.fill(dist, Double.POSITIVE_INFINITY);
            dist[source] = 0.0;
            PriorityQueue<double[]> pq = new PriorityQueue<>((a, b) -> Double.compare(a[0], b[0]));
            pq.add(new double[]{0.0, source});
            while (!pq.isEmpty()) {
                double[] top = pq.poll();
                int u = (int) top[1];
                if (top[0] > dist[u]) {
                    continue;
                }
                for (int e : reversed ? in[u] : out[u]) {
                    int v = reversed ? from[e] : to[e];
                    double nd = dist[u] + time[e];
                    if (nd < dist[v]) {
                        dist[v] = nd;
                        pq.add(new double[]{nd, v});
                    }
                }
            }
            return dist;
        }
    }
}
