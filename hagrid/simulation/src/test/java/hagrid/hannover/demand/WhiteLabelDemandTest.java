package hagrid.hannover.demand;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.google.inject.Guice;
import hagrid.core.HagridConfig;
import hagrid.core.util.Delivery;
import hagrid.hannover.pipeline.ScenarioConfig;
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

class WhiteLabelDemandTest {

    private static SimpleFeature stop() {
        var fields = new SimpleFeatureTypeBuilder();
        fields.setName("demand");
        fields.add("the_geom", Point.class);
        fields.add("id", Long.class);
        for (String column : List.of("dhl_tag", "dhl_type", "ups_tag", "ups_type",
                "amazon_tag", "amazon_typ", "wl_tag")) {
            fields.add(column, Long.class);
        }
        fields.add("postal_cod", String.class);
        fields.add("stop_type", String.class);
        return SimpleFeatureBuilder.build(fields.buildFeatureType(), new Object[] {
            new GeometryFactory().createPoint(new Coordinate(5, 2)), 7L,
            2L, 4L, 3L, 0L, 0L, 6L, 15L, "30159", "locker"
        }, "test");
    }

    private Map<String, ArrayList<Delivery>> deliveries(HagridConfig config) {
        return deliveries(config, stop());
    }

    private Map<String, ArrayList<Delivery>> deliveries(HagridConfig config, SimpleFeature feature) {
        var injector = Guice.createInjector(binder -> {
            binder.bind(Scenario.class).toInstance(ScenarioUtils.createScenario(ConfigUtils.createConfig()));
            binder.bind(HagridConfig.class).toInstance(config);
        });
        var groups = injector.getInstance(DemandProcessor.class)
                .groupFeaturesByProviderAndPostalCode(List.of(feature));
        return injector.getInstance(DeliveryGenerator.class).convertDemandFromShapeToParcels(groups);
    }

    @Test
    void allProvidersKeepBothSegmentsAndStopType() {
        var config = new HagridConfig();
        config.setConcept("white_label");
        var deliveries = deliveries(config);
        assertThat(deliveries).containsOnlyKeys("wl_30159");
        assertThat(deliveries.get("wl_30159")).extracting(Delivery::getAmount).containsExactly(10, 5);
        assertThat(deliveries.get("wl_30159")).extracting(Delivery::getParcelType)
                .containsExactly(Delivery.ParcelType.B2B, Delivery.ParcelType.B2C);
        assertThat(deliveries.get("wl_30159")).allSatisfy(delivery -> {
            assertThat(delivery.getIndividualWeights()).hasSize(delivery.getAmount());
            assertThat(delivery.getDeliveryMode()).isEqualTo(Delivery.DeliveryMode.PARCEL_LOCKER_EXISTING);
        });
    }

    @Test
    void poolingKeepsTheBasecaseExclusionOfLargeTruckDeliveries() {
        var config = new HagridConfig();
        var feature = stop();
        feature.setAttribute("dhl_tag", 451L);
        feature.setAttribute("wl_tag", 464L);
        assertThat(deliveries(config, feature)).isEmpty();
        config.setConcept("white_label");
        assertThat(deliveries(config, feature)).isEmpty();
    }

    @Test
    void rejectsAggregateDemandThatCannotBeAssignedToProviders() {
        var config = new HagridConfig();
        config.setConcept("white_label");
        var feature = stop();
        feature.setAttribute("wl_tag", 99L);
        assertThatThrownBy(() -> deliveries(config, feature)).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("test").hasMessageContaining("99").hasMessageContaining("15");
    }

    @Test
    void switchingBackRestoresIndividualProviders() {
        var config = new HagridConfig();
        config.setConcept("white_label");
        config.setConcept("basecase");
        assertThat(deliveries(config)).containsOnlyKeys("dhl_30159", "amazon_30159", "ups_30159");
    }

    @Test
    void poolingIsSelectiveAndKeepsTheBasecaseInput() {
        var settings = ScenarioConfig.builder().whiteLabel(true, " DHL ", "Amazon").build();
        assertThat(settings.getConcepts()).containsExactly("white_label");
        var config = new HagridConfig();
        config.setConcept("white_label");
        config.setWhiteLabel(settings.getWhiteLabel("white_label"));
        config.setSimulationDate(java.time.LocalDate.of(2025, 5, 13));
        assertThat(config.getRunId()).isEqualTo("WHITE_LABEL_13052025");
        var baseline = new HagridConfig();
        baseline.setSimulationDate(config.getSimulationDate());
        assertThat(config.getFreightDemandPath()).isEqualTo(baseline.getFreightDemandPath());
        assertThat(config.getDeliveryRateUps()).isEqualTo(89);
        var demand = deliveries(config);
        assertThat(demand).containsOnlyKeys("wl_30159", "ups_30159");
        assertThat(demand.get("wl_30159")).extracting(Delivery::getAmount).containsExactly(10, 2);
        assertThat(demand.get("ups_30159")).extracting(Delivery::getAmount).containsExactly(3);
        assertThat(settings.getWhiteLabel("basecase").enabled()).isFalse();
        assertThat(ScenarioConfig.builder().whiteLabel(false).build().getConcepts()).containsExactly("basecase");
    }

    @Test
    void disablingPoolingKeepsTheSameScenarioTemplateUsable() {
        var settings = ScenarioConfig.builder().whiteLabel(false, "dhl", "hermes")
                .transshipmentHub("dhl_hannover_anderten").transshipmentCostPerParcel(0.10).build();
        assertThat(settings.getConcepts()).containsExactly("basecase");
        assertThat(settings.getWhiteLabel("basecase").enabled()).isFalse();
        assertThat(settings.getWhiteLabel("basecase").costPerParcel()).isZero();
        assertThat(settings.getWhiteLabel("basecase").transshipmentHub()).isEmpty();
    }

    @Test
    void rejectsUnknownOrRepeatedProviders() {
        assertThatThrownBy(() -> ScenarioConfig.builder().whiteLabel(true, "dhl", "unknown").build())
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("unknown");
        assertThatThrownBy(() -> ScenarioConfig.builder().whiteLabel(true, "dhl", "DHL").build())
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("dhl");
    }

    @Test
    void rejectsInvalidCostAndInactiveTransfers() {
        for (double value : List.of(-1.0, Double.NaN, Double.POSITIVE_INFINITY)) {
            assertThatThrownBy(() -> ScenarioConfig.builder().whiteLabel(true)
                    .transshipmentCostPerParcel(value).build()).isInstanceOf(IllegalArgumentException.class);
        }
        assertThatThrownBy(() -> ScenarioConfig.builder().transshipmentHub("abc").build())
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void usesTheConfiguredCapacityOfThePooledFleet() {
        var config = new HagridConfig();
        config.setConcept("white_label");
        config.setProviderVehicleSizes("wl", List.of("60_m"));
        assertThat(config.getMinVehicleCapacity("wl")).isEqualTo(60);
        assertThat(config.getMinVehicleCapacity("ups")).isEqualTo(config.getMinVehicleCapacity());
    }
}
