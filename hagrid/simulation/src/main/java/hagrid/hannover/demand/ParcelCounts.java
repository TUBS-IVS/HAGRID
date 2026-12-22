package hagrid.hannover.demand;

import hagrid.core.WhiteLabelConfig;
import org.geotools.api.feature.simple.SimpleFeature;

/** The Python export's wl_tag is a check total, never an additional source of parcels. */
record ParcelCounts(long b2b, long b2c) {

    static ParcelCounts read(SimpleFeature feature, String operator, WhiteLabelConfig config) {
        if (!operator.equals("wl")) {
            return source(feature, operator);
        }
        long business = 0;
        long privateParcels = 0;
        for (String provider : config.providers()) {
            var counts = source(feature, provider);
            business = Math.addExact(business, counts.b2b);
            privateParcels = Math.addExact(privateParcels, counts.b2c);
        }
        return new ParcelCounts(business, privateParcels);
    }

    private static ParcelCounts source(SimpleFeature feature, String provider) {
        Object business = feature.getAttribute(provider + "_type");
        if (business == null) {
            // DBF attribute names are limited to ten characters, e.g. amazon_typ.
            business = feature.getAttribute(provider + "_typ");
        }
        return new ParcelCounts(count(feature, provider, business),
                count(feature, provider, feature.getAttribute(provider + "_tag")));
    }

    private static long count(SimpleFeature feature, String provider, Object value) {
        if (value == null) {
            return 0;
        }
        if (value instanceof Number n && n.longValue() >= 0 && n.longValue() <= Integer.MAX_VALUE
                && n.doubleValue() == n.longValue()) {
            return n.longValue();
        }
        throw new IllegalArgumentException("Invalid count for " + provider + " at " + feature.getID() + ": " + value);
    }

    long total() {
        return Math.addExact(b2b, b2c);
    }
}
