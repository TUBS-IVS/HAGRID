package hagrid.lausitz.freight;

import hagrid.core.util.Delivery;
import org.geotools.api.feature.simple.SimpleFeature;
import org.geotools.api.feature.simple.SimpleFeatureType;
import org.geotools.feature.simple.SimpleFeatureBuilder;
import org.geotools.feature.simple.SimpleFeatureTypeBuilder;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.locationtech.jts.geom.GeometryFactory;
import org.locationtech.jts.geom.Point;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("LmdDemandReader.group")
class LmdDemandReaderTest {

    /**
     * The PANDA export schema: str_idx, postal_cod and, per LSP, a B2C {@code _tag} and a B2B
     * column -- {@code _type}, truncated to {@code _typ} where the DBF 10-character limit bites
     * (amazon, hermes). Columns named in {@code omit} are left out.
     */
    private SimpleFeatureType type(Set<String> omit) {
        SimpleFeatureTypeBuilder b = new SimpleFeatureTypeBuilder();
        b.setName("demand");
        b.add("the_geom", Point.class);
        for (String col : List.of("str_idx", "postal_cod")) {
            if (!omit.contains(col)) {
                b.add(col, String.class);
            }
        }
        for (String p : LmdDemandReader.PROVIDERS) {
            for (String col : List.of(LmdDemandReader.safe10(p + "_tag"),
                    LmdDemandReader.safe10(p + "_type"))) {
                if (!omit.contains(col)) {
                    b.add(col, Long.class);
                }
            }
        }
        return b.buildFeatureType();
    }

    private SimpleFeatureType type() {
        return type(Set.of());
    }

    /** One feature; {@code counts} maps a count column to its value, all others are 0. */
    private SimpleFeature feature(SimpleFeatureType t, String fid, double x, double y,
                                  Map<String, Long> counts) {
        GeometryFactory gf = new GeometryFactory();
        SimpleFeatureBuilder fb = new SimpleFeatureBuilder(t);
        fb.set("the_geom", gf.createPoint(new org.locationtech.jts.geom.Coordinate(x, y)));
        if (t.getDescriptor("str_idx") != null) {
            fb.set("str_idx", "seg_" + fid);
        }
        if (t.getDescriptor("postal_cod") != null) {
            fb.set("postal_cod", "02977");
        }
        t.getAttributeDescriptors().stream()
                .filter(d -> Number.class.isAssignableFrom(d.getType().getBinding()))
                .forEach(d -> fb.set(d.getLocalName(), counts.getOrDefault(d.getLocalName(), 0L)));
        return fb.buildFeature(fid);
    }

    @Test
    @DisplayName("LmdDemandReader.PROVIDERS and LmdDepotLoader.PROVIDERS are identical sets")
    void providersAreConsistent() {
        assertThat(Arrays.asList(LmdDemandReader.PROVIDERS))
                .containsExactlyInAnyOrderElementsOf(LmdDepotLoader.PROVIDERS);
    }

    @Test
    @DisplayName("groups deliveries by provider, splitting B2B and B2C")
    void groupsByProvider() {
        SimpleFeatureType t = type();
        List<SimpleFeature> features = List.of(
                // dhl 5 B2C + 2 B2B, hermes 3 B2C
                feature(t, "1", 100, 100, Map.of("dhl_tag", 5L, "dhl_type", 2L, "hermes_tag", 3L)),
                // hermes 4 B2C only
                feature(t, "2", 200, 200, Map.of("hermes_tag", 4L)));

        Map<String, List<Delivery>> grouped = LmdDemandReader.group(features);

        assertThat(grouped).containsOnlyKeys("dhl", "hermes");
        // dhl: one B2C delivery (5) + one B2B delivery (2) from feature 1
        assertThat(grouped.get("dhl")).hasSize(2);
        assertThat(grouped.get("dhl")).anyMatch(
                d -> d.getParcelType() == Delivery.ParcelType.B2B && d.getAmount() == 2);
        assertThat(grouped.get("dhl")).anyMatch(
                d -> d.getParcelType() == Delivery.ParcelType.B2C && d.getAmount() == 5);
        // hermes: B2C 3 (feature 1) + B2C 4 (feature 2)
        assertThat(grouped.get("hermes")).hasSize(2);
        assertThat(grouped.get("hermes")).allMatch(d -> d.getParcelType() == Delivery.ParcelType.B2C);
        assertThat(grouped.get("hermes")).allMatch(d -> d.getDeliveryMode() == Delivery.DeliveryMode.HOME);
        // ids come from the PANDA segment key column str_idx (the export has no "id" column)
        assertThat(grouped.get("dhl")).extracting(Delivery::getId)
                .containsExactlyInAnyOrder("seg_1_B2B", "seg_1_B2C");
        assertThat(grouped.get("hermes")).extracting(Delivery::getId)
                .containsExactly("seg_1_B2C", "seg_2_B2C");
    }

    /**
     * Audit 2026-11-17 §7.3: a DBF column name holds at most 10 characters, so the PANDA export
     * writes the Hermes B2B column as {@code hermes_typ}, not {@code hermes_type}. Here the
     * column has the real, truncated name and a non-zero count.
     */
    @Test
    @DisplayName("readsHermesTypColumn - the 10-character DBF column hermes_typ yields Hermes B2B deliveries")
    void readsHermesTypColumn() {
        SimpleFeatureType t = type();
        assertThat(t.getDescriptor("hermes_typ")).as("fixture uses the truncated name").isNotNull();

        Map<String, List<Delivery>> grouped = LmdDemandReader.group(List.of(
                feature(t, "7", 10, 20, Map.of("hermes_tag", 2L, "hermes_typ", 6L))));

        assertThat(grouped).containsOnlyKeys("hermes");
        assertThat(grouped.get("hermes")).anyMatch(
                d -> d.getParcelType() == Delivery.ParcelType.B2B && d.getAmount() == 6
                        && d.getId().equals("seg_7_B2B"));
        assertThat(grouped.get("hermes")).anyMatch(
                d -> d.getParcelType() == Delivery.ParcelType.B2C && d.getAmount() == 2);
        assertThat(grouped.get("hermes")).hasSize(2);
    }

    /**
     * Handover point 3: {@code getAttribute} of an absent column returns null, so a shapefile
     * without {@code str_idx} produced ids "null_B2C", and one without a provider's columns
     * silently dropped that LSP's whole demand. Each required column must abort, naming the
     * column and the file.
     */
    @Test
    @DisplayName("missingColumnAborts - an absent required column names column and file")
    void missingColumnAborts() {
        String file = "C:/demand/hagrid_parcel_demand.shp";
        for (String col : List.of("str_idx", "postal_cod", "dhl_tag", "gls_type", "amazon_typ")) {
            SimpleFeatureType t = type(Set.of(col));
            List<SimpleFeature> features = List.of(feature(t, "1", 0, 0, Map.of()));
            assertThatThrownBy(() -> LmdDemandReader.group(features, file))
                    .as(col)
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("'" + col + "'")
                    .hasMessageContaining(file);
        }
    }

    @Test
    @DisplayName("nonNumericCountColumnAborts - a text count column would read as 0 everywhere")
    void nonNumericCountColumnAborts() {
        SimpleFeatureTypeBuilder b = new SimpleFeatureTypeBuilder();
        b.init(type(Set.of("ups_tag")));
        b.add("ups_tag", String.class);
        SimpleFeatureType t = b.buildFeatureType();
        List<SimpleFeature> features = List.of(feature(t, "1", 0, 0, Map.of()));
        assertThatThrownBy(() -> LmdDemandReader.group(features, "demand.shp"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("'ups_tag'")
                .hasMessageContaining("demand.shp")
                .hasMessageContaining("not numeric");
    }
}
