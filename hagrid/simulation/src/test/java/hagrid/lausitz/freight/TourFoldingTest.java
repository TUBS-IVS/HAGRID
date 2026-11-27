package hagrid.lausitz.freight;

import hagrid.core.util.Delivery;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.matsim.api.core.v01.Coord;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.network.Network;
import org.matsim.api.core.v01.network.Node;
import org.matsim.core.network.NetworkUtils;
import org.matsim.freight.carriers.Carrier;
import org.matsim.freight.carriers.CarrierPlanXmlReader;
import org.matsim.freight.carriers.CarrierVehicleTypes;
import org.matsim.freight.carriers.Carriers;
import org.matsim.freight.carriers.CarriersUtils;
import org.matsim.freight.carriers.ScheduledTour;
import org.matsim.freight.carriers.Tour;
import org.matsim.vehicles.VehicleType;
import org.matsim.vehicles.VehicleUtils;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Tour folding ({@link TourFolding}): the duration cap as a target, a tour given up when the
 * other tours of the depot can take its stops below a ceiling and the excess is worth it.
 *
 * <p>Fixture: one depot, five stops of 12 min each strung along one road, 144 s apart. Under a
 * hard cap of 50 min they need several tours; one tour of all five takes about 84 min.
 * The assertions are relations (fewer tours, same tours), not jsprit's exact plans.
 */
@DisplayName("TourFolding: the tour duration as a target")
class TourFoldingTest {

    private static final int JSPRIT_ITERS = 30;
    private static final int TARGET_S = 3000;

    /** Routes under the hard cap = target, without folding. */
    private static Carrier route(Fixture f) {
        return route(f, null);
    }

    private static Carrier route(Fixture f, TourFolding folding) {
        LausitzFreightPreprocessor.routeWithDurationCap(f.carriers, f.net, f.types, JSPRIT_ITERS, TARGET_S,
                null, null, folding);
        return f.carriers.getCarriers().values().iterator().next();
    }

    private static TourFolding folding(int ceilingSeconds, int budgetSeconds) {
        return new TourFolding(TARGET_S, ceilingSeconds, budgetSeconds);
    }

    private static int tours(Carrier c) {
        return c.getSelectedPlan().getScheduledTours().size();
    }

    private static int servedStops(Carrier c) {
        int n = 0;
        for (ScheduledTour t : c.getSelectedPlan().getScheduledTours()) {
            for (Tour.TourElement e : t.getTour().getTourElements()) {
                if (e instanceof Tour.ServiceActivity) {
                    n++;
                }
            }
        }
        return n;
    }

    @Test
    @DisplayName("without folding the cap is hard: several tours")
    void unsetKeepsTheHardCap() {
        Carrier c = route(new Fixture());

        assertThat(tours(c)).as("five 12-min stops cannot be one 50-min tour").isGreaterThanOrEqualTo(2);
        assertThat(servedStops(c)).isEqualTo(5);
    }

    @Test
    @DisplayName("a generous ceiling and budget give up tours and still serve every stop")
    void foldsWhenTheExcessIsWorthIt(@TempDir Path dir) {
        int hard = tours(route(new Fixture()));

        Fixture f = new Fixture();
        Carrier folded = route(f, folding(10800, 7200));

        assertThat(tours(folded)).as("tours under the target alone: %d", hard).isLessThan(hard);
        assertThat(servedStops(folded)).as("no stop is dropped to save a tour").isEqualTo(5);
        assertThat(folded.getAttributes().getAttribute("unassignedJobs")).isEqualTo(0);

        // The folded plan drives copies of the carrier's vehicle: the plan file must stay readable.
        Path file = dir.resolve("carriers.xml");
        CarriersUtils.writeCarriers(f.carriers, file.toString());
        Carriers back = new Carriers();
        new CarrierPlanXmlReader(back, f.types).readFile(file.toString());
        assertThat(tours(back.getCarriers().values().iterator().next())).isEqualTo(tours(folded));
    }

    @Test
    @DisplayName("a budget of ten minutes gives up exactly the one tour that costs seconds of excess")
    void foldsOneTourWhenOnlyThatIsWorthIt() {
        // Two tours instead of three exceed the 50-min target by well under a minute; one tour
        // instead of two would exceed it by about 39 min. The fold attempt runs with exactly one
        // vehicle fewer: left to open routes freely, jsprit would open the third again.
        int hard = tours(route(new Fixture()));
        assertThat(hard).as("fixture: three tours under the hard cap").isEqualTo(3);

        Carrier c = route(new Fixture(), folding(10800, 600));

        assertThat(tours(c)).isEqualTo(2);
        assertThat(servedStops(c)).isEqualTo(5);
    }

    @Test
    @DisplayName("a budget of one second per tour folds nothing")
    void keepsThePlanWhenTheExcessIsNotWorthIt() {
        int hard = tours(route(new Fixture()));

        Carrier c = route(new Fixture(), folding(10800, 1));

        assertThat(tours(c)).isEqualTo(hard);
        assertThat(servedStops(c)).isEqualTo(5);
    }

    @Test
    @DisplayName("a ceiling one second above the target folds nothing")
    void keepsThePlanWhenTheCeilingLeavesNoRoom() {
        int hard = tours(route(new Fixture()));

        Carrier c = route(new Fixture(), folding(TARGET_S + 1, 7200));

        assertThat(tours(c)).isEqualTo(hard);
        assertThat(servedStops(c)).isEqualTo(5);
    }

    @Test
    @DisplayName("a ceiling at or below the target and a budget of zero are refused")
    void refusesSettingsThatCannotFold() {
        assertThatThrownBy(() -> new TourFolding(TARGET_S, TARGET_S, 3600))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("above the tour duration target");
        assertThatThrownBy(() -> new TourFolding(TARGET_S, 10800, 0))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("budget");
    }

    @Test
    @DisplayName("the preprocessing inputs say whether and how to fold")
    void readsTheInputs() {
        LmdPreprocessInputs plain = LmdPreprocessInputs.modular("d.shp", "d.csv", "n.xml", "v.xml", 10, null,
                TARGET_S, List.of(), 300);
        assertThat(TourFolding.of(plain)).as("no folding asked for").isNull();
        assertThat(TourFolding.of(plain.withTourFolding(0, 3600))).as("ceiling 0 = off").isNull();
        assertThat(plain.withTourFolding(0, 7200)).as("off is one state, whatever the budget").isEqualTo(plain);
        assertThat(TourFolding.of(plain.withTourFolding(10800, 3600))).isNotNull();
        assertThatThrownBy(() -> TourFolding.of(plain.withTourFolding(TARGET_S, 3600)))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("above the tour duration target");
    }

    @Test
    @DisplayName("folding that cannot run fails instead of leaving a plan that is labelled as folded")
    void failsWhereItCannotFold() {
        Fixture noFixedCost = new Fixture();
        noFixedCost.types.getVehicleTypes().values().iterator().next().getCostInformation().setFixedCost(0.0);
        assertThatThrownBy(() -> route(noFixedCost, folding(10800, 7200)))
                .hasStackTraceContaining("tourFoldCeilingS").hasStackTraceContaining("fixed cost");

        Fixture twoVehicles = new Fixture();
        Carrier carrier = twoVehicles.carriers.getCarriers().values().iterator().next();
        var first = carrier.getCarrierCapabilities().getCarrierVehicles().values().iterator().next();
        CarriersUtils.addCarrierVehicle(carrier, org.matsim.freight.carriers.CarrierVehicle.Builder
                .newInstance(Id.createVehicleId("second"), first.getLinkId(), first.getType())
                .setEarliestStart(first.getEarliestStartTime()).setLatestEnd(first.getLatestEndTime()).build());
        assertThatThrownBy(() -> route(twoVehicles, folding(10800, 7200)))
                .hasStackTraceContaining("exactly one vehicle");
    }

    private static final class Fixture {
        final Network net = NetworkUtils.createNetwork();
        final CarrierVehicleTypes types = new CarrierVehicleTypes();
        final Carriers carriers = new Carriers();

        Fixture() {
            Node depot = NetworkUtils.createAndAddNode(net, Id.createNodeId("D"), new Coord(0, -1));
            Node c = NetworkUtils.createAndAddNode(net, Id.createNodeId("C"), new Coord(0, 0));
            NetworkUtils.createAndAddLink(net, Id.createLinkId("D_C"), depot, c, 1.0, 13.9, 1800, 1);
            NetworkUtils.createAndAddLink(net, Id.createLinkId("C_D"), c, depot, 1.0, 13.9, 1800, 1);
            Node prev = c;
            for (int i = 1; i <= 5; i++) {
                Node n = NetworkUtils.createAndAddNode(net, Id.createNodeId("N" + i), new Coord(2000.0 * i, 0));
                NetworkUtils.createAndAddLink(net, Id.createLinkId("L" + i), prev, n, 2000.0, 13.9, 1800, 1);
                NetworkUtils.createAndAddLink(net, Id.createLinkId("R" + i), n, prev, 2000.0, 13.9, 1800, 1);
                prev = n;
            }
            VehicleType capsule = VehicleUtils.createVehicleType(Id.create("ct_cep_size_l", VehicleType.class));
            capsule.getCapacity().setOther(216);
            capsule.setNetworkMode("car");
            capsule.getCostInformation().setCostsPerMeter(0.000386).setCostsPerSecond(0.0).setFixedCost(189.15);
            types.getVehicleTypes().put(capsule.getId(), capsule);

            List<Delivery> deliveries = new ArrayList<>();
            for (int i = 1; i <= 5; i++) {
                deliveries.add(Delivery.builder().id("d_" + i).coordinate(new Coord(2000.0 * i, 0)).provider("depot")
                        .parcelType(Delivery.ParcelType.B2B).amount(6)       // 6 parcels x 2 min = 12 min
                        .deliveryMode(Delivery.DeliveryMode.HOME).postalCode("02977").build());
            }
            Carrier carrier = LmdCarrierBuilder.build("depot", deliveries, Id.createLinkId("D_C"),
                    net, new VehicleType[]{capsule}, 2, 15, List.of(8), new Random(1));
            // A capsule carrier (LmdCarrierBuilder.buildDistrict) owns ONE vehicle; build() makes
            // jittered copies per wave for the van baseline. Keep the first.
            var vehicles = carrier.getCarrierCapabilities().getCarrierVehicles();
            var first = vehicles.keySet().iterator().next();
            vehicles.keySet().removeIf(id -> !id.equals(first));
            carriers.addCarrier(carrier);
        }
    }
}
