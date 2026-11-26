package hagrid.lausitz.drt.stops;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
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
import org.matsim.core.config.ConfigUtils;
import org.matsim.core.network.NetworkUtils;
import org.matsim.core.scenario.ScenarioUtils;
import org.matsim.core.utils.collections.QuadTree;
import org.matsim.core.utils.geometry.CoordUtils;
import org.matsim.pt.transitSchedule.TransitScheduleFactoryImpl;
import org.matsim.pt.transitSchedule.api.TransitSchedule;
import org.matsim.pt.transitSchedule.api.TransitScheduleFactory;
import org.matsim.pt.transitSchedule.api.TransitScheduleReader;
import org.matsim.pt.transitSchedule.api.TransitScheduleWriter;
import org.matsim.pt.transitSchedule.api.TransitStopFacility;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Virtual DRT stops for passengers (spec 2026-11-17 section 4.3, Harmann et al. 2022), computed from
 * the DRT network alone plus the bus stops of the filtered schedule:
 * <ol>
 *   <li><b>intersections</b>: every node inside the area with at least 3 distinct neighbour nodes in the
 *       DRT network gets a stop on one of its in-links (smallest link id);</li>
 *   <li><b>bus stops</b> of the filtered schedule inside the area: a stop on their nearest DRT link; if
 *       that link already carries a stop, that stop is tagged with the bus stop instead
 *       ({@link #ATTR_BUS_STOP});</li>
 *   <li><b>fill</b> on OTHER links until no street point (every {@value #POINT_STEP_M} m along every DRT
 *       link with its to-node in the area) is farther than {@code maxSpacingM / 2} from a stop: for an
 *       uncovered point, a stop on a free link whose to-node is nearest to it (ties: smallest link id).</li>
 * </ol>
 * <b>A stop sits at the end of its link</b> (coordinate = the link's to-node), which is where DVRP serves
 * a request on that link; this is also the native {@code serviceAreaBased} convention
 * ({@code DrtStopFacilityImpl.createFromLink}). <b>Every stop has its own link</b>: DVRP routes between
 * links, and an access and egress stop on the same link make {@code DvrpRoutingModule} return its
 * walk fallback, so two stops on one link would operationally be one.
 *
 * <p>The network is not split (setting B7): a split would change the network, the inputs fingerprint
 * and every link id. A street point that no node lies within reach of (a long link without a cross
 * street) therefore stays uncovered; such gaps are returned ({@link Gap}) for the coverage report.
 * Distances are Euclidean, as in the native {@code ClosestAccessEgressFacilityFinder}.
 */
public final class VirtualStopGenerator {

    private static final Logger LOG = LogManager.getLogger(VirtualStopGenerator.class);

    /** Stop attribute: which step placed the stop ({@code intersection}, {@code busStop}, {@code fill}). */
    public static final String ATTR_SOURCE = "virtualStopSource";
    /** Stop attribute: id(s) of the bus stop(s) of the filtered schedule the stop stands for (comma-separated). */
    public static final String ATTR_BUS_STOP = "busStopId";
    /** Spacing of the street points the fill step and the gap check look at. */
    static final double POINT_STEP_M = 10.0;
    /** Stop id prefix; the rest is the link id (unique, one stop per link). */
    static final String STOP_ID_PREFIX = "vs_";

    /** A DRT link with street points farther than {@code maxSpacingM / 2} from every stop. */
    public record Gap(Id<Link> linkId, int uncoveredPoints, double maxDistanceM) {
    }

    /**
     * @param stops             in placement order (intersections, bus stops, fill)
     * @param gaps              per link, sorted by link id
     * @param busStopsNew       bus stops that got a stop of their own
     * @param busStopsMerged    bus stops whose nearest DRT link already had a stop (tagged, no new stop)
     * @param gapStreets        gap links counted once per street (unordered node pair)
     * @param busStopsSkippedIneligible bus stops inside the area whose nearest DRT link ends outside it (no stop)
     */
    public record Result(List<TransitStopFacility> stops, List<Gap> gaps, int intersectionStops,
                         int busStopsNew, int busStopsMerged, int fillStops, int gapStreets,
                         int busStopsSkippedIneligible) {
    }

    private VirtualStopGenerator() {
    }

    /**
     * The generator parameters of a v2 run, for the DRT inputs fingerprint: a change to any of them gives
     * other stops (or another yard-gate shift), so prepared inputs have to be rebuilt.
     */
    public static String parameters() {
        return "maxSpacingM=" + DrtStops.MAX_SPACING_M + ";placementTargetM=" + DrtStops.PLACEMENT_TARGET_M
                + ";pointStepM=" + POINT_STEP_M + ";doorShiftMaxM=" + DrtStops.DOOR_SHIFT_MAX_M
                + ";rules=intersection3,busStopNearestLink,fillNearestNode,stopAtToNode,oneStopPerLink"
                + ";parcelLinkSnap=" + ParcelLinkSnap.RULE;
    }

    /** The stops of {@link #run}. */
    public static List<TransitStopFacility> generate(Network drtNet, Geometry area, TransitSchedule filteredSchedule,
                                                     double maxSpacingM) {
        return run(drtNet, area, filteredSchedule, maxSpacingM).stops();
    }

    /**
     * @param drtNet           the DRT subnetwork (drt-mode links only)
     * @param area             the DRT service area (network CRS)
     * @param filteredSchedule the filtered transit schedule of the run, or {@code null} (no bus stops)
     * @param maxSpacingM      largest stop spacing; the coverage radius is half of it (v2: 300 -> 150 m)
     */
    public static Result run(Network drtNet, Geometry area, TransitSchedule filteredSchedule, double maxSpacingM) {
        if (!(maxSpacingM > 0.0) || !Double.isFinite(maxSpacingM)) {
            throw new IllegalArgumentException("maxSpacingM must be finite and > 0: " + maxSpacingM);
        }
        double radius = maxSpacingM / 2.0;
        PreparedGeometry inArea = PreparedGeometryFactory.prepare(area);
        GeometryFactory gf = new GeometryFactory();
        TransitScheduleFactory factory = new TransitScheduleFactoryImpl();

        // links whose to-node lies in the area: the native serviceAreaBased stop rule, by id
        Map<Id<Link>, Link> eligible = new TreeMap<>(Comparator.comparing(Id::toString));
        for (Link l : drtNet.getLinks().values()) {
            if (contains(inArea, gf, l.getToNode().getCoord())) {
                eligible.put(l.getId(), l);
            }
        }
        if (eligible.isEmpty()) {
            throw new IllegalArgumentException("no DRT link ends inside the service area: no virtual stop can be placed");
        }
        double[] b = NetworkUtils.getBoundingBox(drtNet.getNodes().values());
        b = new double[]{b[0] - 1.0, b[1] - 1.0, b[2] + 1.0, b[3] + 1.0};   // stops and candidates are nodes
        QuadTree<TransitStopFacility> placed = new QuadTree<>(b[0], b[1], b[2], b[3]);
        Map<Id<Link>, TransitStopFacility> byLink = new LinkedHashMap<>();

        // (1) intersections, by node id
        int intersections = 0;
        List<Node> nodes = new ArrayList<>(drtNet.getNodes().values());
        nodes.sort(Comparator.comparing(n -> n.getId().toString()));
        for (Node node : nodes) {
            if (!contains(inArea, gf, node.getCoord()) || distinctNeighbours(node) < 3) {
                continue;
            }
            Link in = node.getInLinks().values().stream()
                    .filter(l -> eligible.containsKey(l.getId()) && !byLink.containsKey(l.getId()))
                    .min(Comparator.comparing(l -> l.getId().toString())).orElse(null);
            if (in != null) {
                add(factory, placed, byLink, in, "intersection");
                intersections++;
            }
        }

        // (2) bus stops of the filtered schedule, by stop id
        int busNew = 0;
        int busMerged = 0;
        int busIneligible = 0;
        if (filteredSchedule != null) {
            List<TransitStopFacility> busStops = new ArrayList<>(filteredSchedule.getFacilities().values());
            busStops.sort(Comparator.comparing(s -> s.getId().toString()));
            for (TransitStopFacility bus : busStops) {
                if (bus.getCoord() == null || !contains(inArea, gf, bus.getCoord())) {
                    continue;
                }
                Link nearest = NetworkUtils.getNearestLinkExactly(drtNet, bus.getCoord());
                if (nearest == null || !eligible.containsKey(nearest.getId())) {
                    busIneligible++;   // in the area, but its nearest DRT link ends outside it (review M3)
                    continue;
                }
                TransitStopFacility stop = byLink.get(nearest.getId());
                if (stop == null) {
                    stop = add(factory, placed, byLink, nearest, "busStop");
                    busNew++;
                } else {
                    busMerged++;
                }
                Object tagged = stop.getAttributes().getAttribute(ATTR_BUS_STOP);
                stop.getAttributes().putAttribute(ATTR_BUS_STOP,
                        tagged == null ? bus.getId().toString() : tagged + "," + bus.getId());
            }
        }

        // (3) fill on other links: candidate stop positions are to-nodes of free links, by node
        QuadTree<Node> candidateNodes = new QuadTree<>(b[0], b[1], b[2], b[3]);
        Set<Id<Node>> seen = new HashSet<>();
        for (Link l : eligible.values()) {
            if (seen.add(l.getToNode().getId())) {
                candidateNodes.put(l.getToNode().getCoord().getX(), l.getToNode().getCoord().getY(), l.getToNode());
            }
        }
        int fill = 0;
        for (Link l : eligible.values()) {
            for (Coord p : streetPoints(l)) {
                if (distanceToNearest(placed, p) <= radius) {
                    continue;
                }
                Link best = null;
                double bestDist = Double.POSITIVE_INFINITY;
                for (Node n : candidateNodes.getDisk(p.getX(), p.getY(), radius)) {
                    double d = CoordUtils.calcEuclideanDistance(p, n.getCoord());
                    Link free = n.getInLinks().values().stream()
                            .filter(in -> eligible.containsKey(in.getId()) && !byLink.containsKey(in.getId()))
                            .min(Comparator.comparing(in -> in.getId().toString())).orElse(null);
                    if (free == null) {
                        continue;
                    }
                    if (d < bestDist || (d == bestDist && free.getId().toString().compareTo(best.getId().toString()) < 0)) {
                        best = free;
                        bestDist = d;
                    }
                }
                if (best != null) {
                    add(factory, placed, byLink, best, "fill");
                    fill++;
                }
            }
        }

        // gaps: street points still uncovered (no node within reach - only a link split could close them)
        List<Gap> gaps = new ArrayList<>();
        Set<String> gapStreets = new HashSet<>();
        for (Link l : eligible.values()) {
            int uncovered = 0;
            double max = 0.0;
            for (Coord p : streetPoints(l)) {
                double d = distanceToNearest(placed, p);
                if (d > radius) {
                    uncovered++;
                    max = Math.max(max, d);
                }
            }
            if (uncovered > 0) {
                gaps.add(new Gap(l.getId(), uncovered, max));
                String a = l.getFromNode().getId().toString();
                String z = l.getToNode().getId().toString();
                gapStreets.add(a.compareTo(z) <= 0 ? a + "|" + z : z + "|" + a);
            }
        }
        List<TransitStopFacility> stops = List.copyOf(byLink.values());
        LOG.info("VirtualStopGenerator: {} stops ({} intersections, {} bus stops own + {} merged, {} fill) over {}"
                        + " eligible DRT links; {} bus stops in the area skipped (nearest DRT link ends outside it);"
                        + " {} gap links ({} streets) beyond {} m that only a link split could close",
                stops.size(), intersections, busNew, busMerged, fill, eligible.size(), busIneligible, gaps.size(),
                gapStreets.size(), radius);
        return new Result(stops, List.copyOf(gaps), intersections, busNew, busMerged, fill, gapStreets.size(),
                busIneligible);
    }

    /** Writes the stops as a transit schedule holding stop facilities only (the native {@code transitStopFile} format). */
    public static void write(List<TransitStopFacility> stops, Path out) {
        TransitSchedule schedule = ScenarioUtils.createScenario(ConfigUtils.createConfig()).getTransitSchedule();
        stops.forEach(schedule::addStopFacility);
        new TransitScheduleWriter(schedule).writeFile(out.toString());
    }

    /** Reads a stop file written by {@link #write}. */
    public static List<TransitStopFacility> read(Path file) {
        try {
            return read(file.toUri().toURL());
        } catch (java.net.MalformedURLException e) {
            throw new IllegalArgumentException("Bad stop file path " + file, e);
        }
    }

    /** Reads a stop file written by {@link #write}, as the native {@code stopbased} scheme reads its {@code transitStopFile}. */
    public static List<TransitStopFacility> read(java.net.URL url) {
        var scenario = ScenarioUtils.createScenario(ConfigUtils.createConfig());
        new TransitScheduleReader(scenario).readURL(url);
        return List.copyOf(scenario.getTransitSchedule().getFacilities().values());
    }

    // ------------------------------------------------------------------------------------------

    private static TransitStopFacility add(TransitScheduleFactory factory, QuadTree<TransitStopFacility> placed,
                                           Map<Id<Link>, TransitStopFacility> byLink, Link link, String source) {
        Coord at = link.getToNode().getCoord();
        TransitStopFacility stop = factory.createTransitStopFacility(
                Id.create(STOP_ID_PREFIX + link.getId(), TransitStopFacility.class), at, false);
        stop.setLinkId(link.getId());
        stop.getAttributes().putAttribute(ATTR_SOURCE, source);
        byLink.put(link.getId(), stop);
        placed.put(at.getX(), at.getY(), stop);
        return stop;
    }

    private static int distinctNeighbours(Node node) {
        Set<Id<Node>> neighbours = new HashSet<>();
        node.getInLinks().values().forEach(l -> neighbours.add(l.getFromNode().getId()));
        node.getOutLinks().values().forEach(l -> neighbours.add(l.getToNode().getId()));
        neighbours.remove(node.getId());
        return neighbours.size();
    }

    /** Points every {@link #POINT_STEP_M} m along the straight link, both ends included. */
    static List<Coord> streetPoints(Link l) {
        Coord a = l.getFromNode().getCoord();
        Coord z = l.getToNode().getCoord();
        double len = CoordUtils.calcEuclideanDistance(a, z);
        int n = Math.max(1, (int) Math.ceil(len / POINT_STEP_M));
        List<Coord> points = new ArrayList<>(n + 1);
        for (int i = 0; i <= n; i++) {
            double f = (double) i / n;
            points.add(new Coord(a.getX() + f * (z.getX() - a.getX()), a.getY() + f * (z.getY() - a.getY())));
        }
        return points;
    }

    private static double distanceToNearest(QuadTree<TransitStopFacility> placed, Coord p) {
        if (placed.size() == 0) {
            return Double.POSITIVE_INFINITY;
        }
        return CoordUtils.calcEuclideanDistance(p, placed.getClosest(p.getX(), p.getY()).getCoord());
    }

    private static boolean contains(PreparedGeometry area, GeometryFactory gf, Coord c) {
        return area.contains(gf.createPoint(new Coordinate(c.getX(), c.getY())));
    }
}
