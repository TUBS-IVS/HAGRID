package hagrid.hannover.demand;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.google.inject.Guice;
import hagrid.core.HagridConfig;
import hagrid.core.WhiteLabelConfig;
import hagrid.core.util.Delivery;
import hagrid.core.util.WeightGenerator;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.geotools.api.feature.simple.SimpleFeature;
import org.geotools.feature.simple.SimpleFeatureBuilder;
import org.geotools.feature.simple.SimpleFeatureTypeBuilder;
import org.junit.jupiter.api.Test;
import org.locationtech.jts.geom.Coordinate;
import org.locationtech.jts.geom.GeometryFactory;
import org.locationtech.jts.geom.Point;
import org.matsim.api.core.v01.Scenario;
import org.matsim.core.config.ConfigUtils;
import org.matsim.core.scenario.ScenarioUtils;

class ParcelOriginTest {
  static SimpleFeature stop(Long id, double x) {
    var fields = new SimpleFeatureTypeBuilder();
    fields.setName("demand");
    fields.add("the_geom", Point.class);
    fields.add("id", Long.class);
    fields.add("postal_cod", String.class);
    fields.add("stop_type", String.class);
    fields.add("dhl_type", Long.class);
    fields.add("hermes_tag", Long.class);
    fields.add("ups_tag", Long.class);
    fields.add("wl_tag", Long.class);
    fields.add("hermes_typ", Long.class);
    fields.add("dhl_tag", Long.class);
    return SimpleFeatureBuilder.build(
        fields.buildFeatureType(),
        new Object[] {
          new GeometryFactory().createPoint(new Coordinate(x, 0)),
          id,
          "30159",
          "home",
          4L,
          6L,
          3L,
          13L,
          0L,
          0L
        },
        "demand." + id);
  }

  static HagridConfig config(String tag, String... providers) {
    var config = new HagridConfig();
    if (providers.length > 0) {
      config.setConcept("white_label");
      config.setWhiteLabel(WhiteLabelConfig.selected(providers));
    }
    config.setTag(tag);
    config.setSimulationDate(LocalDate.of(2025, 5, 13));
    return config;
  }

  static Map<String, ArrayList<Delivery>> deliveries(
      HagridConfig config, List<SimpleFeature> stops) {
    var injector =
        Guice.createInjector(
            binder -> {
              binder
                  .bind(Scenario.class)
                  .toInstance(ScenarioUtils.createScenario(ConfigUtils.createConfig()));
              binder.bind(HagridConfig.class).toInstance(config);
            });
    var demand =
        injector.getInstance(DemandProcessor.class).groupFeaturesByProviderAndPostalCode(stops);
    return injector.getInstance(DeliveryGenerator.class).convertDemandFromShapeToParcels(demand);
  }

  @Test
  void legacyDrawsBusinessBeforeResidentialAcrossAllPooledProviders() {
    var config = config("a", "dhl", "hermes", "ups");
    var stop = stop(1L, 10);
    stop.setAttribute("hermes_typ", 1L);
    stop.setAttribute("dhl_tag", 1L);
    stop.setAttribute("wl_tag", 15L);
    var generator = new WeightGenerator();
    WeightGenerator.setGlobalRandomSeed(42);
    var expected = new ArrayList<Double>();
    for (int i = 0; i < 15; i++) {
      expected.add(generator.generateWeight(i < 5));
    }
    WeightGenerator.setGlobalRandomSeed(42);
    var result = deliveries(config, List.of(stop)).get("wl_30159");
    assertThat(result.stream().flatMap(d -> d.getIndividualWeights().stream()))
        .containsExactlyElementsOf(expected);
  }

  @Test
  void configOrderAndTagDoNotChangeDemand() {
    var a = config("a", "ups", "hermes");
    var b = config("b", "hermes", "ups");
    var c = config("c");
    var stops = List.of(stop(1L, 10), stop(2L, 20));
    for (var config : List.of(a, b, c)) {
      config.setComparisonSeed(42L);
    }
    var original = parcels(a, stops);
    assertThat(original).hasSize(26).doesNotHaveDuplicates();
    assertThat(parcels(b, stops.reversed())).containsExactlyInAnyOrderElementsOf(original);
    var baseline = parcels(c, stops);
    assertThat(baseline).containsExactlyInAnyOrderElementsOf(original);
    c.setComparisonSeed(43L);
    assertThat(parcels(c, stops)).isNotEqualTo(baseline);
    var parcel = original.getFirst();
    assertThat(parcel.seed(42, "weight")).isNotEqualTo(parcel.seed(42, "attempt"));
  }

  private static List<Delivery.Parcel> parcels(HagridConfig config, List<SimpleFeature> stops) {
    return deliveries(config, stops).values().stream()
        .flatMap(List::stream)
        .flatMap(d -> d.getParcels().stream())
        .toList();
  }

  @Test
  void pooledSegmentRetainsAllOriginsAndWeights() {
    var stop = stop(1L, 10);
    stop.setAttribute("stop_type", "shop");
    var grouped = deliveries(config("a", "ups", "hermes"), List.of(stop));
    var pooled = grouped.get("wl_30159").getFirst();
    assertThat(pooled.getAmount()).isEqualTo(9);
    assertThat(pooled.getStopType()).isEqualTo("shop");
    assertThat(pooled.getParcels())
        .extracting(Delivery.Parcel::provider)
        .containsExactly(
            "hermes", "hermes", "hermes", "hermes", "hermes", "hermes", "ups", "ups", "ups");
    assertThat(pooled.getParcels())
        .extracting(Delivery.Parcel::weightKg)
        .containsExactlyElementsOf(pooled.getIndividualWeights());
    assertThat(pooled.getParcels()).extracting(Delivery.Parcel::id).doesNotHaveDuplicates();
  }

  @Test
  void missingStopCannotIdentifyParcels() {
    assertThatThrownBy(() -> deliveries(config("a"), List.of(stop(null, 10))))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("demand.null");
  }
}
