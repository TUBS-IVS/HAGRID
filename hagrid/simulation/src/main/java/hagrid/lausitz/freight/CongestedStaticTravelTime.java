package hagrid.lausitz.freight;

import com.fasterxml.jackson.databind.JsonNode;
import hagrid.core.util.GeoUtils;
import hagrid.lausitz.simulation.BackgroundTraffic;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.locationtech.jts.geom.Coordinate;
import org.locationtech.jts.geom.Geometry;
import org.locationtech.jts.geom.GeometryFactory;
import org.matsim.api.core.v01.Coord;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.network.Link;
import org.matsim.api.core.v01.network.Network;
import org.matsim.api.core.v01.population.Person;
import org.matsim.core.router.util.TravelTime;
import org.matsim.core.utils.gis.GeoFileReader;
import org.matsim.vehicles.Vehicle;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Task C5 (spec 2026-11-17 section 4.10 "jsprit-Fahrzeiten", user 18.11. variant B): the offline jsprit tour
 * planning drives on fixed, congestion-adjusted link travel times instead of pure free flow.
 *
 * <p>Source: {@code jsprit_link_tt.csv} of the C2 extractor ({@code tools/lausitz/background}, {@code bg-1}):
 * per service-area link the traversal-weighted mean travel time of the VSP traversals entering in the delivery
 * window 07:30-21:00; links with fewer than {@code min_obs} traversals are left out there.
 *
 * <p>{@link #getLinkTravelTime} returns, <b>independent of {@code time}</b>,
 * {@code max(mean_tt_s, length / min(freespeed, vehicle.maxVelocity))}; a link without an entry, or with an
 * entry but outside the area mask, gets exactly the freight default of
 * {@code NetworkBasedTransportCosts.Builder} ({@code length / min(freespeed, vehicle.maxVelocity)}). Because
 * the time does not depend on the clock, the time-slice rounding, the backward queries and jsprit's
 * time-window and tour-duration checks stay valid, and no cost component of our own is needed. Because it is
 * never below free flow, the free-flow lower bounds of the ALT router stay admissible.
 *
 * <p><b>Area mask</b> (ruling C2-M2): a second guard next to C2, with the extractor's rule - a link counts only
 * when BOTH its end nodes lie inside the union of the features of {@code drt-service-area.shp}. Entries outside
 * the mask or for links missing from the routing network are ignored and counted.
 *
 * <p><b>Limitation</b> (named in the METHODS-LOG): no iterative re-planning in the run (spec 4.10); the tours
 * learn the time of day of the congestion only in the simulation.
 */
public final class CongestedStaticTravelTime implements TravelTime {

    private static final Logger LOG = LogManager.getLogger(CongestedStaticTravelTime.class);
    private static final GeometryFactory GF = new GeometryFactory();

    /** Profile kind in {@link Profile#settings()}. */
    public static final String KIND = "jsprit_link_tt;static;max(mean_tt_s,length/min(freespeed,vmax))";
    /** Area-mask rule in {@link Profile#settings()} (the extractor's rule, ruling C2-M2). */
    public static final String MASK_RULE = "from-and-to-node-inside-union-of-features";

    private final Map<Id<Link>, Double> meanTravelTime;
    private final int ignoredOutsideArea;
    private final int ignoredNotInNetwork;

    private CongestedStaticTravelTime(Map<Id<Link>, Double> meanTravelTime, int ignoredOutsideArea,
                                      int ignoredNotInNetwork) {
        this.meanTravelTime = meanTravelTime;
        this.ignoredOutsideArea = ignoredOutsideArea;
        this.ignoredNotInNetwork = ignoredNotInNetwork;
    }

    /**
     * The jsprit table of a C2 output and the settings that enter the jsprit cache key
     * ({@link LmdPreprocessInputs#backgroundProfile()} / {@link LmdPreprocessInputs#profileSettings()}).
     */
    public record Profile(Path table, String settings) {
    }

    /**
     * {@code null} when {@code backgroundTraffic} is absent or blank (jsprit keeps the freight default, byte
     * identical). Otherwise checks the C2 contract and returns the jsprit table plus the settings
     * {@code kind, bg_version, delivery window, min_obs, mask rule, area} (the area as the hash of the whole
     * shapefile family).
     *
     * @throws IllegalStateException when the output is not a finished {@code run} output of {@code bg-1}, when
     *                               no service area is given (the mask), when the manifest's area input is not
     *                               this {@code .shp}, or when a row has fewer than {@code min_obs} traversals
     */
    public static Profile profile(String backgroundTraffic, String serviceAreaShp) {
        if (!BackgroundTraffic.isOn(backgroundTraffic)) {
            return null;
        }
        Path dir = Path.of(backgroundTraffic.trim());
        String version = BackgroundTraffic.checkOutput(dir);
        if (serviceAreaShp == null || serviceAreaShp.isBlank()) {
            throw new IllegalStateException("backgroundTraffic: jsprit's congested link times need the service area"
                    + " as the area mask, but no service-area shapefile is set");
        }
        Path shp = Path.of(serviceAreaShp);
        JsonNode manifest = BackgroundTraffic.manifest(dir);
        String manifestArea = manifest.path("inputs").path("area").path("sha256").asText("");
        String areaSha;
        String areaFamily;
        try {
            areaSha = Sha256.ofFile(shp);
            areaFamily = ShapefileFamily.hash(shp);
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot hash the service area " + shp, e);
        }
        if (!areaSha.equalsIgnoreCase(manifestArea)) {
            throw new IllegalStateException("backgroundTraffic: " + dir.resolve(BackgroundTraffic.MANIFEST_FILE)
                    + " was extracted for the area with sha256 '" + manifestArea + "', but the service area " + shp
                    + " has " + areaSha + " - extract the background for this area");
        }
        JsonNode params = manifest.path("parameters");
        int minObs = params.path("min_obs").asInt(-1);
        JsonNode window = params.path("delivery_window_s");
        if (minObs < 1 || !window.isArray() || window.size() != 2) {
            throw new IllegalStateException("backgroundTraffic: " + dir.resolve(BackgroundTraffic.MANIFEST_FILE)
                    + " lacks parameters.min_obs (>= 1) or parameters.delivery_window_s [start, end]");
        }
        Path table = dir.resolve(BackgroundTraffic.JSPRIT_TT_FILE);
        BackgroundTraffic.jspritObservations(table).forEach((link, n) -> {
            if (n < minObs) {
                throw new IllegalStateException(table + ": link " + link + " has n = " + n.longValue()
                        + " traversals, below the manifest's min_obs = " + minObs
                        + " - C2 leaves such links out (jsprit takes free flow there)");
            }
        });
        String settings = "kind=" + KIND
                + ";bg_version=" + version
                + ";delivery_window_s=" + seconds(window.get(0)) + "-" + seconds(window.get(1))
                + ";min_obs=" + minObs
                + ";mask=" + MASK_RULE
                + ";area=" + areaFamily;
        return new Profile(table, settings);
    }

    private static String seconds(JsonNode v) {
        double s = v.asDouble();
        return s == Math.rint(s) ? Long.toString((long) s) : String.format(Locale.ROOT, "%s", s);
    }

    /** {@link #read(Path, Network, Geometry)} with the union of the features of {@code serviceAreaShp} as mask. */
    public static CongestedStaticTravelTime read(Path table, Network network, Path serviceAreaShp) {
        return read(table, network, GeoUtils.getBoundaryGeometry(GeoFileReader.getAllFeatures(serviceAreaShp.toString())));
    }

    /**
     * Reads the jsprit table ({@link BackgroundTraffic#jspritMeanTravelTimes}: version line, header, finite
     * values) and keeps the entries whose link is in {@code network} with both end nodes inside {@code area}.
     */
    public static CongestedStaticTravelTime read(Path table, Network network, Geometry area) {
        Map<Id<Link>, Double> kept = new HashMap<>();
        int outside = 0;
        int notInNetwork = 0;
        for (Map.Entry<Id<Link>, Double> e : BackgroundTraffic.jspritMeanTravelTimes(table).entrySet()) {
            Link link = network.getLinks().get(e.getKey());
            if (link == null) {
                notInNetwork++;
            } else if (!inside(area, link.getFromNode().getCoord()) || !inside(area, link.getToNode().getCoord())) {
                outside++;
            } else {
                kept.put(e.getKey(), e.getValue());
            }
        }
        if (outside > 0) {
            LOG.warn("jsprit congested link times: {} entries of {} lie outside the service area (an end node"
                    + " outside) - ignored, free flow there. C2 writes area links only: check the area input.",
                    outside, table);
        }
        LOG.info("jsprit congested link times from {}: {} area links, {} entries not in the routing network"
                + " (ignored), {} outside the area (ignored); every other link free flow.",
                table, kept.size(), notInNetwork, outside);
        return new CongestedStaticTravelTime(kept, outside, notInNetwork);
    }

    private static boolean inside(Geometry area, Coord c) {
        return area.contains(GF.createPoint(new Coordinate(c.getX(), c.getY())));
    }

    /**
     * {@code max(mean_tt_s, free flow)} for a profiled link, free flow otherwise; {@code time} and
     * {@code person} are not used.
     */
    @Override
    public double getLinkTravelTime(Link link, double time, Person person, Vehicle vehicle) {
        double freeFlow = freeFlow(link, vehicle);
        Double mean = meanTravelTime.get(link.getId());
        return mean == null ? freeFlow : Math.max(mean, freeFlow);
    }

    /**
     * The freight default of {@code NetworkBasedTransportCosts.Builder} (freight contrib, the {@code travelTime}
     * field): {@code length / min(vehicle max velocity, freespeed)}, failing on a non-positive velocity. Uses the
     * time-invariant freespeed; the jsprit routing network is never time-variant, so this equals the default's
     * {@code getFreespeed(time)} there.
     */
    static double freeFlow(Link link, Vehicle vehicle) {
        double velocity = Math.min(vehicle.getType().getMaximumVelocity(), link.getFreespeed());
        if (velocity <= 0.0) {
            throw new IllegalStateException("velocity must be bigger than zero");
        }
        return link.getLength() / velocity;
    }

    /** Area links with a congested time. */
    public int profiledLinks() {
        return meanTravelTime.size();
    }

    /** Table entries ignored because an end node lies outside the area. */
    public int ignoredOutsideArea() {
        return ignoredOutsideArea;
    }

    /** Table entries ignored because the link is not in the routing network. */
    public int ignoredNotInNetwork() {
        return ignoredNotInNetwork;
    }
}
