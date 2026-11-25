package hagrid.lausitz.freight;

import hagrid.core.util.Delivery;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.geotools.api.feature.simple.SimpleFeature;
import org.geotools.api.feature.simple.SimpleFeatureType;
import org.geotools.api.feature.type.AttributeDescriptor;
import org.locationtech.jts.geom.Point;
import org.matsim.api.core.v01.Coord;
import org.matsim.core.utils.gis.GeoFileReader;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Reads the PANDA parcel-demand shapefile and groups it into one bucket per LSP for the Lausitz
 * LMD baseline. Each segment feature yields, per provider, up to two {@link Delivery} objects:
 * one B2C ({@code <provider>_tag}) and one B2B ({@code <provider>_type}/{@code _typ}). No PLZ
 * grouping, no region filtering, no parcel-locker diversion — every delivery is a HOME stop at
 * the segment point (decision: B2C door-vs-Packstation is a non-question for the segment demand).
 */
public final class LmdDemandReader {

    /** Same seven LSPs as {@link LmdDepotLoader#PROVIDERS}, ordered for stable output. */
    static final String[] PROVIDERS = {"dhl", "amazon", "hermes", "dpd", "gls", "ups", "fedex"};

    private static final Logger LOG = LogManager.getLogger(LmdDemandReader.class);

    /** Source label of {@link #group(Collection)}, which has no file name to report. */
    static final String UNNAMED_SOURCE = "<features without a source file>";

    private LmdDemandReader() {}

    public static Collection<SimpleFeature> read(String shpPath) {
        try {
            return new GeoFileReader().readFileAndInitialize(shpPath);
        } catch (Exception e) {
            throw new IllegalStateException("Cannot read LMD demand shapefile: " + shpPath, e);
        }
    }

    /** {@link #read} + {@link #group(Collection, String)}, labelled with the file path. */
    public static Map<String, List<Delivery>> readAndGroup(String shpPath) {
        return group(read(shpPath), shpPath);
    }

    public static Map<String, List<Delivery>> group(Collection<SimpleFeature> features) {
        return group(features, UNNAMED_SOURCE);
    }

    /**
     * Groups the features per LSP. {@code source} (the shapefile path) only labels the schema
     * error and the provider-sum log line.
     *
     * @throws IllegalStateException if the schema lacks a column the reader uses (handover
     *     point 3: {@code getAttribute} of an absent column returns null, which used to become
     *     the id "null" or a silent zero demand for a whole provider)
     */
    public static Map<String, List<Delivery>> group(Collection<SimpleFeature> features,
                                                    String source) {
        if (!features.isEmpty()) {
            requireSchema(features.iterator().next().getFeatureType(), source);
        }
        Map<String, List<Delivery>> grouped = new LinkedHashMap<>();
        for (String p : PROVIDERS) {
            grouped.put(p, new ArrayList<>());
        }

        for (SimpleFeature feature : features) {
            Point point = ((Point) feature.getAttribute(0)).getCentroid();
            Coord coord = new Coord(point.getX(), point.getY());
            // PANDA's segment key ("seg_<from>_<to>"); the export has no "id" column. The id is
            // informational only: nothing in the Lausitz path reads Delivery.getId(), and it does
            // not reach the carrier XML (service ids are "<carrier>_<n>").
            String pointId = String.valueOf(feature.getAttribute("str_idx"));
            String postalCode = (String) feature.getAttribute("postal_cod");

            for (String provider : PROVIDERS) {
                long b2c = asLong(feature.getAttribute(safe10(provider + "_tag")));
                Object b2bAttr = feature.getAttribute(safe10(provider + "_type"));
                if (b2bAttr == null) {
                    b2bAttr = feature.getAttribute(safe10(provider + "_typ"));
                }
                long b2b = asLong(b2bAttr);

                if (b2b > 0) {
                    grouped.get(provider).add(delivery(pointId + "_B2B", coord, provider,
                            Delivery.ParcelType.B2B, (int) b2b, postalCode));
                }
                if (b2c > 0) {
                    grouped.get(provider).add(delivery(pointId + "_B2C", coord, provider,
                            Delivery.ParcelType.B2C, (int) b2c, postalCode));
                }
            }
        }

        // Drop providers with no demand so downstream builds no empty carriers.
        grouped.values().removeIf(List::isEmpty);
        logProviderSums(grouped, source);
        return grouped;
    }

    /**
     * Fails fast when a column {@link #group} reads is absent, or a count column is not numeric
     * ({@link #asLong} would turn every value of it into 0). Checked once per file, on the
     * schema, so a column that is present but empty in some rows is still read as before.
     */
    static void requireSchema(SimpleFeatureType type, String source) {
        requireColumn(type, source, "str_idx", false);
        requireColumn(type, source, "postal_cod", false);
        for (String provider : PROVIDERS) {
            requireColumn(type, source, safe10(provider + "_tag"), true);
            String b2b = safe10(provider + "_type");
            if (type.getDescriptor(b2b) == null) {
                b2b = safe10(provider + "_typ");
            }
            if (type.getDescriptor(b2b) == null) {
                throw new IllegalStateException("LMD demand shapefile " + source
                        + " lacks required column '" + safe10(provider + "_type") + "' (or '"
                        + safe10(provider + "_typ") + "')");
            }
            requireColumn(type, source, b2b, true);
        }
    }

    private static void requireColumn(SimpleFeatureType type, String source, String column,
                                      boolean numeric) {
        AttributeDescriptor d = type.getDescriptor(column);
        if (d == null) {
            throw new IllegalStateException("LMD demand shapefile " + source
                    + " lacks required column '" + column + "'");
        }
        if (numeric && !Number.class.isAssignableFrom(d.getType().getBinding())) {
            throw new IllegalStateException("LMD demand shapefile " + source + ": column '"
                    + column + "' is " + d.getType().getBinding().getSimpleName()
                    + ", not numeric");
        }
    }

    private static void logProviderSums(Map<String, List<Delivery>> grouped, String source) {
        long total = 0;
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, List<Delivery>> e : grouped.entrySet()) {
            long b2c = 0;
            long b2b = 0;
            for (Delivery d : e.getValue()) {
                if (d.getParcelType() == Delivery.ParcelType.B2B) {
                    b2b += d.getAmount();
                } else {
                    b2c += d.getAmount();
                }
            }
            total += b2c + b2b;
            sb.append(sb.length() == 0 ? "" : ", ").append(e.getKey()).append('=').append(b2c + b2b)
                    .append(" (B2C ").append(b2c).append(", B2B ").append(b2b).append(')');
        }
        LOG.info("LMD demand {}: {} parcels by provider: {}", source, total, sb);
    }

    private static Delivery delivery(String id, Coord coord, String provider,
                                     Delivery.ParcelType type, int amount, String postalCode) {
        return Delivery.builder()
                .id(id)
                .coordinate(coord)
                .provider(provider)
                .parcelType(type)
                .amount(amount)
                .postalCode(postalCode)
                .deliveryMode(Delivery.DeliveryMode.HOME)
                .build();
    }

    static String safe10(String s) { return s.length() > 10 ? s.substring(0, 10) : s; }
    static long asLong(Object v) { return v instanceof Number ? ((Number) v).longValue() : 0L; }
}
