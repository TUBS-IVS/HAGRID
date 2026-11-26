package hagrid.lausitz.freight;

import org.geotools.api.feature.simple.SimpleFeature;
import org.geotools.api.feature.simple.SimpleFeatureType;
import org.geotools.feature.simple.SimpleFeatureBuilder;
import org.geotools.feature.simple.SimpleFeatureTypeBuilder;
import org.locationtech.jts.geom.Coordinate;
import org.locationtech.jts.geom.GeometryFactory;
import org.locationtech.jts.geom.Point;
import org.matsim.core.utils.gis.GeoFileWriter;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Writes tiny point demand shapefiles for LMD tests. Columns follow the PANDA export schema
 * ({@code str_idx}, {@code postal_cod}, {@code <provider>_tag}, {@code <provider>_type} for all
 * seven LSPs, only dhl/hermes carry demand);
 * note that the real export truncates {@code hermes_type}/{@code amazon_type} to 10 characters.
 */
public final class LmdTestShapefiles {
    /** Zero-demand columns of the five LSPs this helper does not parameterise (real names). */
    private static final String[] OTHER_PROVIDER_COLUMNS = {
            "amazon_tag", "amazon_typ", "dpd_tag", "dpd_type", "gls_tag", "gls_type",
            "ups_tag", "ups_type", "fedex_tag", "fedex_type"};

    private LmdTestShapefiles() {}

    public static void writeDemand(Path shp, double[][] xy, long[] dhlTag, long[] dhlType, long[] hermesTag) {
        SimpleFeatureTypeBuilder tb = new SimpleFeatureTypeBuilder();
        tb.setName("demand");
        try {
            tb.setCRS(org.geotools.referencing.CRS.decode("EPSG:25832"));
        } catch (Exception ignored) {
            // CRS is metadata-only in this synthetic test; safe to leave unset if HSQL is unavailable
        }
        tb.add("the_geom", Point.class);
        tb.add("str_idx", String.class);
        tb.add("postal_cod", String.class);
        tb.add("dhl_tag", Long.class);
        tb.add("dhl_type", Long.class);
        tb.add("hermes_tag", Long.class);
        tb.add("hermes_type", Long.class);
        // The remaining five LSPs carry no demand here, but LmdDemandReader requires every
        // provider's columns (H2, handover point 3), as the real PANDA export has them.
        for (String col : OTHER_PROVIDER_COLUMNS) {
            tb.add(col, Long.class);
        }
        SimpleFeatureType type = tb.buildFeatureType();

        GeometryFactory gf = new GeometryFactory();
        SimpleFeatureBuilder fb = new SimpleFeatureBuilder(type);
        List<SimpleFeature> features = new ArrayList<>();
        for (int i = 0; i < xy.length; i++) {
            Point p = gf.createPoint(new Coordinate(xy[i][0], xy[i][1]));
            fb.add(p);
            fb.add("seg_" + (i + 1));
            fb.add("02977");
            fb.add(dhlTag[i]);
            fb.add(dhlType[i]);
            fb.add(hermesTag[i]);
            fb.add(0L);
            for (int c = 0; c < OTHER_PROVIDER_COLUMNS.length; c++) {
                fb.add(0L);
            }
            features.add(fb.buildFeature(String.valueOf(i + 1)));
        }
        // NOTE: the repo's GeoFileWriter has writeGeometries (not writeFeatures)
        GeoFileWriter.writeGeometries(features, shp.toString());
    }
}
