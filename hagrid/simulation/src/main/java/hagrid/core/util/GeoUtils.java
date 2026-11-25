package hagrid.core.util;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Set;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.geotools.api.feature.simple.SimpleFeature;
import org.geotools.api.feature.simple.SimpleFeatureType;
import org.geotools.api.geometry.MismatchedDimensionException;
import org.geotools.api.referencing.FactoryException;
import org.geotools.api.referencing.operation.MathTransform;
import org.geotools.api.referencing.operation.TransformException;
import org.locationtech.jts.geom.Coordinate;
import org.locationtech.jts.geom.Geometry;
import org.locationtech.jts.geom.GeometryFactory;
import org.locationtech.jts.geom.LineString;
import org.locationtech.jts.geom.Point;
import org.matsim.api.core.v01.Coord;
import org.matsim.api.core.v01.network.Link;
import org.matsim.core.utils.geometry.CoordinateTransformation;
import org.matsim.core.utils.geometry.transformations.TransformationFactory;
import org.matsim.freight.carriers.Carrier;
import org.matsim.freight.carriers.CarrierService;


/**
 * Utility class for coordinate transformations.
 */
public class GeoUtils {

    private static final Logger LOGGER = LogManager.getLogger(GeoUtils.class);
    private static final Set<String> WARNED_NO_COORD = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /**
     * Transforms coordinates to the desired EPSG:25832 format if they are not
     * already in that format.
     *
     * @param coordinates The coordinates to be transformed.
     * @return The transformed coordinates in EPSG:25832 format.
     */
    public static Coord transformIfNeeded(Coord coordinates) {
        double x = coordinates.getX();
        double y = coordinates.getY();

        // Heuristic check if coordinates are likely in WGS84 (longitude and latitude)
        if (x < 100 || y < 100) {
            CoordinateTransformation transformation = TransformationFactory
                    .getCoordinateTransformation(TransformationFactory.WGS84, "EPSG:25832");
            coordinates = transformation.transform(coordinates);
        } else if (x < 250000 || x > 850000 || y < 5100000 || y > 6100000) {
            // Check if coordinates are outside the typical range for EPSG:25832
            LOGGER.warn(
                    "Coordinates are outside the typical range for EPSG:25832. Manual verification may be required.");
        }

        return coordinates;
    }

    /**
     * Finds the closest delivery to the specified coordinate from a list of
     * deliveries.
     *
     * @param deliveries List of Delivery objects to search.
     * @param coord      The coordinate to compare distances.
     * @return The Delivery object closest to the specified coordinate.
     * @throws IllegalArgumentException if the list of deliveries is empty.
     */
    public static Delivery findClosestDeliveryToCoord(List<Delivery> deliveries, Coord coord) {
        if (deliveries.isEmpty()) {
            throw new IllegalArgumentException("The list of deliveries is empty.");
        }

        return deliveries.stream()
                .min((d1, d2) -> {
                    double dist1 = calculateDistance(d1.getCoordinate(), coord);
                    double dist2 = calculateDistance(d2.getCoordinate(), coord);
                    return Double.compare(dist1, dist2);
                })
                .orElseThrow(() -> new IllegalArgumentException("No deliveries found."));
    }

    /**
     * Calculates the Euclidean distance between two coordinates.
     *
     * @param coord1 The first coordinate.
     * @param coord2 The second coordinate.
     * @return The Euclidean distance between the two coordinates.
     */
    private static double calculateDistance(Coord coord1, Coord coord2) {
        double dx = coord1.getX() - coord2.getX();
        double dy = coord1.getY() - coord2.getY();
        return Math.sqrt(dx * dx + dy * dy);
    }

    /**
     * Checks if a given coordinate intersects with a specified geometry.
     *
     * @param geo   The geometry to check intersection with.
     * @param coord The coordinate to be checked.
     * @return True if the coordinate intersects the geometry, false otherwise.
     */
    public static boolean isCoordIntersectingShape(Geometry geo, Coord coord) {
        Point point = getPointFromCoord(coord);
        return geo.intersects(point);
    }

    /**
     * Converts a MATSim Coord object to a JTS Point object.
     *
     * @param coord The MATSim coordinate.
     * @return The corresponding JTS Point.
     */
    public static Point getPointFromCoord(Coord coord) {
        GeometryFactory geometryFactory = new GeometryFactory();
        return geometryFactory.createPoint(new Coordinate(coord.getX(), coord.getY()));
    }

    /**
     * Creates a LineString geometry from a MATSim Link.
     *
     * @param link The MATSim link
     * @return A LineString representing the link geometry
     */
    public static LineString createLineStringFromLink(Link link) {
        GeometryFactory geometryFactory = new GeometryFactory();
        Coordinate fromCoord = new Coordinate(
                link.getFromNode().getCoord().getX(),
                link.getFromNode().getCoord().getY());
        Coordinate toCoord = new Coordinate(
                link.getToNode().getCoord().getX(),
                link.getToNode().getCoord().getY());
        return geometryFactory.createLineString(new Coordinate[] { fromCoord, toCoord });
    }

    /**
     * Retrieves the combined boundary geometry from a collection of features.
     *
     * @param boundaryFeatures The collection of boundary features
     * @return A Geometry object representing the combined boundary
     */
    public static Geometry getBoundaryGeometry(Collection<SimpleFeature> boundaryFeatures) {
        Geometry combinedGeometry = null;
        for (SimpleFeature feature : boundaryFeatures) {
            Geometry geometry = (Geometry) feature.getDefaultGeometry();
            if (combinedGeometry == null) {
                combinedGeometry = geometry;
            } else {
                combinedGeometry = combinedGeometry.union(geometry);
            }
        }
        return combinedGeometry;
    }

    /**
     * Computes the median coordinate of a carrier's services using stored "coord"
     * attributes.
     * 
     * @param carrier Carrier with services (each having "coord" set).
     * @return Median coordinate. Returns (0,0) if no services available.
     */    
    public static Coord getMedianCoordOfStoredServiceCoords(Carrier carrier) {
        List<CarrierService> services = new ArrayList<>(carrier.getServices().values());

        if (services.isEmpty()) {
            return new Coord(0, 0);
        }

        List<Double> xCoords = new ArrayList<>();
        List<Double> yCoords = new ArrayList<>();

        for (CarrierService service : services) {
            Object attr = service.getAttributes().getAttribute("coord");

            if (attr instanceof Coord coord) {
                xCoords.add(coord.getX());
                yCoords.add(coord.getY());
            }
        }

        if (xCoords.isEmpty() || yCoords.isEmpty()) {
            // Behaviour kept ((0,0) is what the callers have always received), but a carrier WITH
            // services and none of them carrying "coord" is a data defect, not an empty carrier.
            // Called in merge loops, hence once per carrier.
            if (WARNED_NO_COORD.add(String.valueOf(carrier.getId()))) {
                LOGGER.warn("Carrier {} has {} services but none carries a 'coord' attribute - median"
                        + " coordinate falls back to (0,0)", carrier.getId(), services.size());
            }
            return new Coord(0, 0);
        }

        Collections.sort(xCoords);
        Collections.sort(yCoords);

        double medianX = computeMedian(xCoords);
        double medianY = computeMedian(yCoords);

        return new Coord(medianX, medianY);
    }

    /**
     * Computes the median value from a sorted list.
     */
    private static double computeMedian(List<Double> values) {
        int size = values.size();
        if (size % 2 == 1) {
            return values.get(size / 2);
        } else {
            return (values.get(size / 2 - 1) + values.get(size / 2)) / 2.0;
        }
    }
}
