package hagrid.lausitz.freight;

import hagrid.core.util.Delivery;
import hagrid.core.routing.HAGRIDRouterUtils;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.matsim.api.core.v01.Coord;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.network.Network;
import org.matsim.api.core.v01.network.Node;
import org.matsim.core.network.NetworkUtils;
import org.matsim.freight.carriers.Carrier;
import org.matsim.freight.carriers.CarrierVehicleTypes;
import org.matsim.freight.carriers.CarrierPlan;
import org.matsim.freight.carriers.Carriers;
import org.matsim.freight.carriers.ScheduledTour;
import org.matsim.freight.carriers.Tour;
import org.matsim.vehicles.VehicleType;
import org.matsim.vehicles.VehicleUtils;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;

import static org.assertj.core.api.Assertions.*;

/**
 * The {@code hagrid.jsprit.onlyCarrier} diagnostic switch: routes a single carrier instead of the
 * whole set, so a jsprit seed/iteration probe can target the dominant carrier without paying for
 * the other six (the largest Lausitz carrier is ~35 % of the jsprit phase, METHODS-LOG section 2.2).
 */
@DisplayName("LausitzFreightPreprocessor: single-carrier routing switch")
class LausitzCarrierSelectionTest {

    private static final int JSPRIT_ITERS = 10;

    @AfterEach
    void clearProperty() {
        System.clearProperty(HAGRIDRouterUtils.JSPRIT_ONLY_CARRIER_PROPERTY);
    }

    @Test
    @DisplayName("unset: every carrier is routed (regression guard for production runs)")
    void unsetRoutesAll() {
        Fixture f = new Fixture();
        LausitzFreightPreprocessor.routeWithDurationCap(f.carriers, f.net, f.types, JSPRIT_ITERS);

        assertThat(f.carriers.getCarriers().values())
                .allSatisfy(c -> assertThat(c.getSelectedPlan())
                        .as("carrier %s must be routed when the switch is unset", c.getId())
                        .isNotNull());
    }

    @Test
    @DisplayName("'largest' routes only the carrier with the most services")
    void largestRoutesOnlyTheBiggest() {
        Fixture f = new Fixture();
        System.setProperty(HAGRIDRouterUtils.JSPRIT_ONLY_CARRIER_PROPERTY, "largest");

        LausitzFreightPreprocessor.routeWithDurationCap(f.carriers, f.net, f.types, JSPRIT_ITERS);

        // The others are dropped from the container, not merely left unrouted: writeCarriers()
        // persists the container, and a file with plan-less carriers would read as a complete run.
        assertThat(f.carriers.getCarriers()).hasSize(1);
        assertThat(f.carrier("big").getSelectedPlan()).as("the largest carrier is routed").isNotNull();
    }

    @Test
    @DisplayName("an explicit carrier id routes exactly that carrier")
    void explicitIdRoutesThatCarrier() {
        Fixture f = new Fixture();
        // Resolve the real id rather than assuming the builder's naming scheme.
        System.setProperty(HAGRIDRouterUtils.JSPRIT_ONLY_CARRIER_PROPERTY,
                f.carrier("mid").getId().toString());

        LausitzFreightPreprocessor.routeWithDurationCap(f.carriers, f.net, f.types, JSPRIT_ITERS);

        assertThat(f.carriers.getCarriers()).hasSize(1);
        assertThat(f.carrier("mid").getSelectedPlan()).isNotNull();
    }

    @Test
    @DisplayName("an unknown carrier id fails loudly instead of routing nothing")
    void unknownIdThrows() {
        Fixture f = new Fixture();
        System.setProperty(HAGRIDRouterUtils.JSPRIT_ONLY_CARRIER_PROPERTY, "does_not_exist");

        // A silent no-match would produce an empty carrier file that reads as a finished run.
        assertThatThrownBy(() ->
                LausitzFreightPreprocessor.routeWithDurationCap(f.carriers, f.net, f.types, JSPRIT_ITERS))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("does_not_exist")
                .hasMessageContaining(HAGRIDRouterUtils.JSPRIT_ONLY_CARRIER_PROPERTY);
        assertThat(f.carriers.getCarriers())
                .as("a failed match must not have dropped anything")
                .hasSize(3);
    }

    @Test
    @DisplayName("the filtered carrier's plan is IDENTICAL to routing it among all carriers")
    void filteringDoesNotChangeTheResult() {
        // THE decisive property for the seed probe: carriers are routed independently (own VRP, own
        // algorithm, own RNG), and the shared NetworkBasedTransportCosts is a deterministic
        // memoisation. So a single-carrier probe measures exactly what a full-arm run would measure
        // for that carrier. If this ever breaks, the probe's results stop transferring.
        // Compared is the canonical plan CONTENT (service ids, vehicles, stop order, departures,
        // routes, times), not tour count and score, which a changed plan can leave untouched (FRT-07).
        Fixture full = new Fixture();
        LausitzFreightPreprocessor.routeWithDurationCap(full.carriers, full.net, full.types, JSPRIT_ITERS);
        Carrier fullBig = full.carrier("big");
        String amongAll = CanonicalPlan.of(fullBig);

        // Preconditions: a degenerate fixture (one tour, everything assigned) would pass vacuously.
        assertThat(fullBig.getSelectedPlan().getScheduledTours())
                .as("the fixture must branch into several tours (binding capacity)")
                .hasSizeGreaterThanOrEqualTo(2);
        assertThat(amongAll).as("the 9-parcel stop exceeds every vehicle capacity and stays unassigned")
                .contains("unassigned=[big_7]");

        Fixture solo = new Fixture();
        System.setProperty(HAGRIDRouterUtils.JSPRIT_ONLY_CARRIER_PROPERTY, "big");
        LausitzFreightPreprocessor.routeWithDurationCap(solo.carriers, solo.net, solo.types, JSPRIT_ITERS);

        assertThat(CanonicalPlan.of(solo.carrier("big")))
                .as("routing one carrier alone must yield the same plan as routing it in the set")
                .isEqualTo(amongAll);
    }

    @Test
    @DisplayName("canonical plan comparison detects two swapped stops (same tour count, same score)")
    void canonicalPlanDetectsReorderedStops() {
        Fixture f = new Fixture();
        LausitzFreightPreprocessor.routeWithDurationCap(f.carriers, f.net, f.types, JSPRIT_ITERS);
        Carrier big = f.carrier("big");
        String before = CanonicalPlan.of(big);
        int tours = big.getSelectedPlan().getScheduledTours().size();
        Double score = big.getSelectedPlan().getJspritScore();

        // Mutation: in the first tour with two or more stops, swap the order of the first two stops
        // (legs, vehicle, departure and the per-position arrival times stay as they were).
        CarrierPlan original = big.getSelectedPlan();
        List<ScheduledTour> mutated = new ArrayList<>();
        boolean swapped = false;
        for (ScheduledTour st : original.getScheduledTours()) {
            long stops = st.getTour().getTourElements().stream()
                    .filter(e -> e instanceof Tour.ServiceActivity).count();
            mutated.add(!swapped && stops >= 2 ? swapFirstTwoStops(st) : st);
            swapped |= stops >= 2;
        }
        assertThat(swapped).as("the fixture needs a tour with two stops").isTrue();
        CarrierPlan changed = new CarrierPlan(big, mutated);
        changed.setJspritScore(score);
        big.addPlan(changed);
        big.setSelectedPlan(changed);

        assertThat(big.getSelectedPlan().getScheduledTours()).hasSize(tours);
        assertThat(big.getSelectedPlan().getJspritScore()).isEqualTo(score);
        assertThat(CanonicalPlan.of(big)).as("tour count and score are unchanged, the content is not")
                .isNotEqualTo(before);
    }

    private static ScheduledTour swapFirstTwoStops(ScheduledTour st) {
        List<Tour.TourElement> src = st.getTour().getTourElements();
        List<Tour.ServiceActivity> stops = new ArrayList<>();
        for (Tour.TourElement e : src) {
            if (e instanceof Tour.ServiceActivity sa) {
                stops.add(sa);
            }
        }
        Collections.swap(stops, 0, 1);
        Tour.Builder b = Tour.Builder.newInstance(st.getTour().getId());
        b.scheduleStart(st.getTour().getStartLinkId());
        int next = 0;
        for (Tour.TourElement e : src) {
            if (e instanceof Tour.Leg leg) {
                Tour.Leg copy = b.createLeg(leg.getRoute(), leg.getExpectedDepartureTime(),
                        leg.getExpectedTransportTime());
                b.addLeg(copy);
            } else if (e instanceof Tour.ServiceActivity) {
                b.scheduleService(stops.get(next++).getService());
            }
        }
        b.scheduleEnd(st.getTour().getEndLinkId());
        Tour rebuilt = b.build();
        // Keep the arrival time of each POSITION, so only the stop order differs.
        List<Tour.TourElement> out = rebuilt.getTourElements();
        for (int i = 0; i < out.size() && i < src.size(); i++) {
            if (out.get(i) instanceof Tour.TourActivity oa && src.get(i) instanceof Tour.TourActivity sa) {
                oa.setExpectedArrival(sa.getExpectedArrival());
            }
        }
        return ScheduledTour.newInstance(rebuilt, st.getVehicle(), st.getDeparture());
    }

    /**
     * Three carriers of clearly different size ("big" 8 stops, "mid" 4, "small" 2) on a branching
     * network: an east line N1..N6 and a north spur B1..B3 off the junction C. "big" uses a van of
     * capacity 4 against stop demands {2,2,2,3,1,2,2,9}: capacity binds (several tours) and the
     * 9-parcel stop fits no vehicle (unassigned). "mid" and "small" use the roomy van.
     */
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
            for (int i = 1; i <= 6; i++) {
                Node n = NetworkUtils.createAndAddNode(net, Id.createNodeId("N" + i), new Coord(2000.0 * i, 0));
                NetworkUtils.createAndAddLink(net, Id.createLinkId("L" + i), prev, n, 2000.0, 13.9, 1800, 1);
                NetworkUtils.createAndAddLink(net, Id.createLinkId("R" + i), n, prev, 2000.0, 13.9, 1800, 1);
                prev = n;
            }
            prev = c;
            for (int i = 1; i <= 3; i++) {
                Node n = NetworkUtils.createAndAddNode(net, Id.createNodeId("B" + i), new Coord(0, 2000.0 * i));
                NetworkUtils.createAndAddLink(net, Id.createLinkId("U" + i), prev, n, 2000.0, 13.9, 1800, 1);
                NetworkUtils.createAndAddLink(net, Id.createLinkId("W" + i), n, prev, 2000.0, 13.9, 1800, 1);
                prev = n;
            }

            VehicleType van = VehicleUtils.createVehicleType(Id.create("ct_cep_size_l", VehicleType.class));
            van.getCapacity().setOther(230);
            van.setNetworkMode("car");
            van.getCostInformation().setCostsPerMeter(0.0004).setCostsPerSecond(0.0).setFixedCost(170.0);
            types.getVehicleTypes().put(van.getId(), van);

            VehicleType smallVan = VehicleUtils.createVehicleType(Id.create("ct_cep_size_s", VehicleType.class));
            smallVan.getCapacity().setOther(4);
            smallVan.setNetworkMode("car");
            smallVan.getCostInformation().setCostsPerMeter(0.0004).setCostsPerSecond(0.0).setFixedCost(170.0);
            types.getVehicleTypes().put(smallVan.getId(), smallVan);

            addCarrier("big", new int[]{2, 2, 2, 3, 1, 2, 2, 9}, smallVan);
            addCarrier("mid", new int[]{1, 1, 1, 1}, van);
            addCarrier("small", new int[]{1, 1}, van);
        }

        private void addCarrier(String provider, int[] amounts, VehicleType van) {
            List<Delivery> deliveries = new ArrayList<>();
            for (int i = 1; i <= amounts.length; i++) {
                // Stops 1-6 on the east line, further ones on the north spur.
                Coord at = i <= 6 ? new Coord(2000.0 * i, 0) : new Coord(0, 2000.0 * (i - 6));
                deliveries.add(Delivery.builder().id(provider + "_" + i)
                        .coordinate(at).provider(provider)
                        .parcelType(Delivery.ParcelType.B2B).amount(amounts[i - 1])
                        .deliveryMode(Delivery.DeliveryMode.HOME).postalCode("02977").build());
            }
            carriers.addCarrier(LmdCarrierBuilder.build(provider, deliveries, Id.createLinkId("D_C"),
                    net, new VehicleType[]{van}, 2, 15, List.of(8), new Random(1)));
        }

        Carrier carrier(String provider) {
            Carrier found = carriers.getCarriers().values().stream()
                    .filter(x -> x.getId().toString().contains(provider))
                    .findFirst().orElseThrow(() -> new AssertionError("no carrier for " + provider));
            return found;
        }
    }
}
