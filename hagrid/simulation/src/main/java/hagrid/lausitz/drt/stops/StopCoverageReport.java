package hagrid.lausitz.drt.stops;

import hagrid.lausitz.shareduse.SharedUse;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.locationtech.jts.geom.Coordinate;
import org.locationtech.jts.geom.Geometry;
import org.locationtech.jts.geom.GeometryFactory;
import org.locationtech.jts.geom.prep.PreparedGeometry;
import org.locationtech.jts.geom.prep.PreparedGeometryFactory;
import org.matsim.api.core.v01.Coord;
import org.matsim.api.core.v01.population.Activity;
import org.matsim.api.core.v01.population.Person;
import org.matsim.api.core.v01.population.PlanElement;
import org.matsim.api.core.v01.population.Population;
import org.matsim.core.router.TripStructureUtils;
import org.matsim.core.utils.collections.QuadTree;
import org.matsim.core.utils.geometry.CoordUtils;
import org.matsim.pt.transitSchedule.api.TransitStopFacility;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * Coverage check of the virtual stops (spec 2026-11-17 section 4.3): for every activity of a
 * passenger (every person that is not a {@code parcel_} agent - parcels ride door to door) whose
 * coordinate lies in the service area, the Euclidean distance to the nearest stop, which is what the
 * native {@code ClosestAccessEgressFacilityFinder} compares with {@code maxWalkDistance}.
 *
 * <p>Three files next to each other: the summary {@code metric;value} at {@code out}, the outliers
 * (every activity beyond the 150-m placement target, with a flag for "beyond the router radius") at
 * {@link #outliersPath}, the gaps of {@link VirtualStopGenerator} at {@link #gapsPath}.
 *
 * <p>{@code drtPaxMaxWalkM} for v2 = the largest distance here + 50 m ({@link Summary#requiredPaxMaxWalkM},
 * my setting from spec 4.3: every activity reaches a stop, no new walk fallback). An activity beyond
 * the radius is reported here and counted at run time ({@link StopAccessFallbacks}).
 */
public final class StopCoverageReport {

    private static final Logger LOG = LogManager.getLogger(StopCoverageReport.class);

    /** Margin on the largest distance for the v2 router radius (spec 4.3, my setting). */
    public static final double RADIUS_MARGIN_M = 50.0;

    /**
     * @param requiredPaxMaxWalkM ceil(largest in-area distance) + {@link #RADIUS_MARGIN_M}, independent of the
     *                            configured radius (one Prepare pass gives the v2 radius, review M5)
     * @param activitiesOutOfArea activities of the reported persons outside the area (not in the rule for R)
     * @param outOfAreaWithinRouterRadius of those, within the configured radius of a stop
     */
    public record Summary(int activitiesInArea, int withinPlacementTarget, int withinRouterRadius,
                          int beyondRouterRadius, double maxDistanceM, double requiredPaxMaxWalkM,
                          int gapLinks, int gapStreets, int activitiesOutOfArea, int outOfAreaWithinRouterRadius) {
    }

    private record Row(String person, int actIndex, String type, Coord coord, double distance, String stop) {
    }

    private StopCoverageReport() {
    }

    /** {@code <stem>_outliers.csv} next to the summary. */
    public static Path outliersPath(Path summary) {
        return sibling(summary, "_outliers.csv");
    }

    /** {@code <stem>_gaps.csv} next to the summary. */
    public static Path gapsPath(Path summary) {
        return sibling(summary, "_gaps.csv");
    }

    /**
     * Computes and writes the report.
     *
     * @param population  the run population (parcel agents are skipped)
     * @param stops       the generator result (stops and gaps)
     * @param area        the DRT service area
     * @param paxMaxWalkM the router radius of the run ({@code drtPaxMaxWalkM})
     * @param out         the summary file
     */
    public static Summary write(Population population, VirtualStopGenerator.Result stops, Geometry area,
                                double paxMaxWalkM, Path out) {
        PreparedGeometry inArea = PreparedGeometryFactory.prepare(area);
        GeometryFactory gf = new GeometryFactory();
        QuadTree<TransitStopFacility> tree = tree(stops.stops());

        List<Row> rows = new ArrayList<>();
        int withoutCoord = 0;
        // activities of the clipped persons outside the area: R applies to them too (review M4); not part
        // of the in-area rule for R
        int outOfArea = 0;
        int outOfAreaWithinRadius = 0;
        List<Person> persons = new ArrayList<>(population.getPersons().values());
        persons.sort(Comparator.comparing(p -> p.getId().toString()));
        for (Person person : persons) {
            if (SharedUse.isParcelPerson(person.getId().toString()) || person.getSelectedPlan() == null) {
                continue;
            }
            int index = -1;
            for (PlanElement pe : person.getSelectedPlan().getPlanElements()) {
                if (!(pe instanceof Activity act)) {
                    continue;
                }
                index++;
                if (TripStructureUtils.isStageActivityType(act.getType())) {
                    continue;
                }
                Coord c = act.getCoord();
                if (c == null) {
                    withoutCoord++;
                    continue;
                }
                TransitStopFacility nearest = tree.getClosest(c.getX(), c.getY());
                if (!inArea.contains(gf.createPoint(new Coordinate(c.getX(), c.getY())))) {
                    outOfArea++;
                    if (CoordUtils.calcEuclideanDistance(c, nearest.getCoord()) <= paxMaxWalkM) {
                        outOfAreaWithinRadius++;
                    }
                    continue;
                }
                rows.add(new Row(person.getId().toString(), index, act.getType(), c,
                        CoordUtils.calcEuclideanDistance(c, nearest.getCoord()), nearest.getId().toString()));
            }
        }

        double target = DrtStops.PLACEMENT_TARGET_M;
        int within150 = (int) rows.stream().filter(r -> r.distance() <= target).count();
        int withinRadius = (int) rows.stream().filter(r -> r.distance() <= paxMaxWalkM).count();
        double[] d = rows.stream().mapToDouble(Row::distance).sorted().toArray();
        double max = d.length == 0 ? 0.0 : d[d.length - 1];
        double required = Math.ceil(max) + RADIUS_MARGIN_M;
        int gapLinks = stops.gaps().size();
        Summary s = new Summary(rows.size(), within150, withinRadius, rows.size() - withinRadius, max, required,
                gapLinks, stops.gapStreets(), outOfArea, outOfAreaWithinRadius);

        List<String> summary = new ArrayList<>();
        summary.add("metric;value");
        summary.add("activities_in_area;" + rows.size());
        summary.add("activities_without_coord;" + withoutCoord);
        summary.add("placement_target_m;" + target);
        summary.add("within_placement_target;" + within150);
        summary.add("share_within_placement_target;" + fmt(share(within150, rows.size())));
        summary.add("pax_max_walk_m;" + paxMaxWalkM);
        summary.add("within_router_radius;" + withinRadius);
        summary.add("share_within_router_radius;" + fmt(share(withinRadius, rows.size())));
        summary.add("beyond_router_radius;" + s.beyondRouterRadius());
        summary.add("activities_out_of_area;" + outOfArea);
        summary.add("out_of_area_within_router_radius;" + outOfAreaWithinRadius);
        summary.add("share_out_of_area_within_router_radius;" + fmt(share(outOfAreaWithinRadius, outOfArea)));
        summary.add("distance_p50_m;" + fmt(quantile(d, 0.50)));
        summary.add("distance_p95_m;" + fmt(quantile(d, 0.95)));
        summary.add("distance_p99_m;" + fmt(quantile(d, 0.99)));
        summary.add("max_distance_m;" + fmt(max));
        summary.add("required_pax_max_walk_m;" + required);
        summary.add("stops_total;" + stops.stops().size());
        summary.add("stops_intersection;" + stops.intersectionStops());
        summary.add("stops_bus_own;" + stops.busStopsNew());
        summary.add("bus_stops_merged;" + stops.busStopsMerged());
        summary.add("bus_stops_skipped_ineligible_link;" + stops.busStopsSkippedIneligible());
        summary.add("stops_fill;" + stops.fillStops());
        summary.add("gap_links;" + gapLinks);
        summary.add("gap_streets;" + stops.gapStreets());
        summary.add("gap_max_distance_m;" + fmt(stops.gaps().stream()
                .mapToDouble(VirtualStopGenerator.Gap::maxDistanceM).max().orElse(0.0)));

        List<String> outliers = new ArrayList<>();
        outliers.add("person;act_index;act_type;x;y;distance_m;nearest_stop;beyond_router_radius");
        rows.stream().filter(r -> r.distance() > target)
                .sorted(Comparator.comparingDouble(Row::distance).reversed()
                        .thenComparing(Row::person).thenComparingInt(Row::actIndex))
                .forEach(r -> outliers.add(r.person() + ";" + r.actIndex() + ";" + r.type() + ";"
                        + fmt(r.coord().getX()) + ";" + fmt(r.coord().getY()) + ";" + fmt(r.distance()) + ";"
                        + r.stop() + ";" + (r.distance() > paxMaxWalkM)));

        List<String> gaps = new ArrayList<>();
        gaps.add("link;uncovered_points;max_distance_m");
        stops.gaps().forEach(g -> gaps.add(g.linkId() + ";" + g.uncoveredPoints() + ";" + fmt(g.maxDistanceM())));

        try {
            Path parent = out.toAbsolutePath().getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Files.write(out, summary, StandardCharsets.UTF_8);
            Files.write(outliersPath(out), outliers, StandardCharsets.UTF_8);
            Files.write(gapsPath(out), gaps, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot write the stop coverage report " + out, e);
        }
        LOG.info("Stop coverage: {} activities in the area, {} within {} m ({}), {} within drtPaxMaxWalkM={} m ({}),"
                        + " max {} m -> required drtPaxMaxWalkM {} m; out of the area {} activities, {} of them within"
                        + " drtPaxMaxWalkM; {} gap links ({} streets) -> {}",
                rows.size(), within150, target, fmt(share(within150, rows.size())), withinRadius, paxMaxWalkM,
                fmt(share(withinRadius, rows.size())), fmt(max), required, outOfArea, outOfAreaWithinRadius,
                gapLinks, stops.gapStreets(), out);
        if (s.beyondRouterRadius() > 0) {
            LOG.warn("Stop coverage: {} activities in the area lie beyond drtPaxMaxWalkM={} m (largest {} m): a drt trip"
                            + " from or to them gets the walk fallback (counted per iteration in"
                            + " drt_stop_access_fallbacks.csv). v2 rule: drtPaxMaxWalkM = {} m",
                    s.beyondRouterRadius(), paxMaxWalkM, fmt(max), required);
        }
        return s;
    }

    private static QuadTree<TransitStopFacility> tree(List<TransitStopFacility> stops) {
        if (stops.isEmpty()) {
            throw new IllegalArgumentException("no virtual stops to report coverage for");
        }
        double minX = stops.stream().mapToDouble(s -> s.getCoord().getX()).min().orElseThrow();
        double minY = stops.stream().mapToDouble(s -> s.getCoord().getY()).min().orElseThrow();
        double maxX = stops.stream().mapToDouble(s -> s.getCoord().getX()).max().orElseThrow();
        double maxY = stops.stream().mapToDouble(s -> s.getCoord().getY()).max().orElseThrow();
        QuadTree<TransitStopFacility> t = new QuadTree<>(minX - 1, minY - 1, maxX + 1, maxY + 1);
        stops.forEach(s -> t.put(s.getCoord().getX(), s.getCoord().getY(), s));
        return t;
    }

    private static double share(int part, int whole) {
        return whole == 0 ? Double.NaN : (double) part / whole;
    }

    private static double quantile(double[] sorted, double q) {
        if (sorted.length == 0) {
            return Double.NaN;
        }
        int i = (int) Math.ceil(q * sorted.length) - 1;
        return sorted[Math.max(0, Math.min(sorted.length - 1, i))];
    }

    private static String fmt(double v) {
        return String.format(Locale.ROOT, "%.4f", v);
    }

    private static Path sibling(Path summary, String suffix) {
        String name = summary.getFileName().toString();
        String stem = name.endsWith(".csv") ? name.substring(0, name.length() - 4) : name;
        return summary.resolveSibling(stem + suffix);
    }
}
