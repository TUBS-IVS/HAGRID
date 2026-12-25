package hagrid.hannover.demand;

import static hagrid.hannover.demand.AllocationPlan.Reason.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import hagrid.core.CargoBikeConfig;
import hagrid.core.MicroHub;
import hagrid.core.MicroHubRule;
import hagrid.core.routing.ModeRoutingContext;
import hagrid.core.util.Delivery;
import hagrid.core.util.Delivery.Parcel;
import hagrid.hannover.demand.AllocationPlan.Group;
import hagrid.hannover.demand.AllocationPlan.Reserve;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.IntStream;
import org.geotools.feature.simple.SimpleFeatureBuilder;
import org.geotools.feature.simple.SimpleFeatureTypeBuilder;
import org.junit.jupiter.api.Test;
import org.locationtech.jts.geom.Envelope;
import org.locationtech.jts.geom.GeometryFactory;
import org.locationtech.jts.geom.MultiPolygon;
import org.locationtech.jts.geom.Polygon;
import org.matsim.api.core.v01.Coord;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.network.Network;
import org.matsim.core.network.NetworkUtils;

class MicroHubAllocatorTest {
  private final Network network = NetworkUtils.createNetwork();

  private void link(String name, int from, int to, double distance) {
    var factory = network.getFactory();
    for (int x : List.of(from, to)) {
      if (!network.getNodes().containsKey(Id.createNodeId(x))) {
        network.addNode(factory.createNode(Id.createNodeId(x), new Coord(x, 0)));
      }
    }
    var edge =
        factory.createLink(
            Id.createLinkId(name),
            network.getNodes().get(Id.createNodeId(from)),
            network.getNodes().get(Id.createNodeId(to)));
    edge.setLength(distance);
    edge.setFreespeed(5);
    edge.setAllowedModes(Set.of("cargobike"));
    network.addLink(edge);
  }

  private void ring() {
    link("a", 0, 10, 10);
    link("out", 10, 20, 20);
    link("customer", 20, 30, 10);
    link("back", 30, 0, 20);
  }

  private static MicroHubRule rule(String site, int priority, String operator, int slots) {
    return rule(site, priority, operator, slots, null);
  }

  private static MicroHubRule rule(
      String site, int priority, String operator, int slots, hagrid.core.BikeProfile profile) {
    var access = new MicroHub.Access(site, null);
    var hub = new MicroHub(site, 0, 0, access, access, 0, 5000, slots, 10, 0);
    return new MicroHubRule(
        "chain-" + site,
        priority,
        hub,
        operator,
        "source-" + operator,
        Set.of(operator.equals("wl") ? "dhl" : operator),
        Set.of("Hannover"),
        Set.of("B2B", "B2C"),
        Set.of("home"),
        10,
        50,
        "60_m",
        1,
        2,
        100,
        200,
        400,
        300,
        500,
        35,
        65, profile);
  }

  private static Delivery delivery(String operator, int count) {
    return Delivery.builder()
        .id(operator)
        .coordinate(new Coord(25, 0))
        .provider(operator)
        .postalCode("30159")
        .municipality("Hannover")
        .stopType("home")
        .deliveryMode(Delivery.DeliveryMode.HOME)
        .parcelType(Delivery.ParcelType.B2C)
        .build()
        .withParcels(
            IntStream.range(0, count)
                .mapToObj(i -> new Parcel(operator + i, operator, 1))
                .toList());
  }

  private AllocationPlan allocate(List<Delivery> deliveries, MicroHubRule... rules) {
    return allocate(deliveries, new MicroHubAllocator.Fleet(3, 5, 5), rules);
  }

  private AllocationPlan allocate(
      List<Delivery> deliveries, MicroHubAllocator.Fleet fleet, MicroHubRule... rules) {
    return MicroHubAllocator.allocate(
        Map.of("original", new ArrayList<>(deliveries)),
        new CargoBikeConfig(List.of(rules)),
        new ModeRoutingContext(
            "cargobike",
            network,
            Map.of(
                Id.createLinkId("customer"), network.getLinks().get(Id.createLinkId("customer"))),
            () -> {
              throw new AssertionError("Distance screening must not request routing costs");
            }),
        Map.of("a", Id.createLinkId("a"), "b", Id.createLinkId("b")),
        ignored -> fleet,
        300,
        500,
        10);
  }

  @Test
  void municipalEligibilityRequiresGeometryAndPostalCode() {
    var fields = new SimpleFeatureTypeBuilder();
    fields.setName("areas");
    fields.add("the_geom", MultiPolygon.class);
    fields.add("NAME_3", String.class);
    var factory = new GeometryFactory();
    var boundary = (Polygon) factory.toGeometry(new Envelope(20, 30, -5, 5));
    var hannover =
        SimpleFeatureBuilder.build(
            fields.buildFeatureType(),
            new Object[] {factory.createMultiPolygon(new Polygon[] {boundary}), "Hannover"},
            "city");
    var valid = ParcelOriginTest.stop(1L, 25);
    var outside = ParcelOriginTest.stop(2L, 55);
    var otherPostalCode = ParcelOriginTest.stop(3L, 25);
    otherPostalCode.setAttribute("postal_cod", "30880");
    var stops = List.of(valid, outside, otherPostalCode);
    DemandProcessor.markMunicipalities(stops, List.of(hannover), Set.of("Hannover"));
    var input = ParcelOriginTest.deliveries(ParcelOriginTest.config("c"), stops);
    var accepted =
        input.values().stream()
            .flatMap(List::stream)
            .filter(d -> "Hannover".equalsIgnoreCase(d.getMunicipality()))
            .map(Delivery::getId)
            .toList();
    assertThat(accepted).containsExactlyInAnyOrder("1_dhl_B2B", "1_hermes_B2C", "1_ups_B2C");
  }

  @Test
  void shorterRoundTripWinsTiesAndExcludedStopsStayRegularVans() {
    ring();
    link("b", 0, 10, 5);
    var a = rule("a", 1, "dhl", 10);
    var b = rule("b", 1, "dhl", 10);
    var input = delivery("dhl", 1);
    assertThat(allocate(List.of(input), a, b).bikeGroups().keySet())
        .extracting(Group::hubId)
        .containsExactly("b");
    network.getLinks().get(Id.createLinkId("b")).setLength(10);
    assertThat(allocate(List.of(input), b, a).bikeGroups().keySet())
        .extracting(Group::hubId)
        .containsExactly("a");
    input.setStopType("shop");
    assertThat(allocate(List.of(input), a).regularVanCount()).isOne();
    input.setStopType("home");
    input.setMunicipality("Laatzen");
    assertThat(allocate(List.of(input), a).regularVanCount()).isOne();
  }

  @Test
  void rejectsDuplicatedParcels() {
    ring();
    var input = List.of(delivery("dhl", 1), delivery("dhl", 1));
    assertThatThrownBy(() -> allocate(input, rule("a", 1, "dhl", 10)))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("dhl0");
  }

  @Test
  void twoBikesCanCarryAtMostFortySixParcelsAndStopsFitOneBike() {
    ring();
    var plan =
        allocate(
            List.of(delivery("dhl", 50)),
            new MicroHubAllocator.Fleet(23, 60, 5),
            rule("a", 1, "dhl", 60));
    assertThat(plan.bikeCount()).isEqualTo(46);
    assertThat(plan.bikeGroups().values().iterator().next())
        .extracting(stop -> stop.delivery().getAmount())
        .containsExactly(23, 23);
    assertThat(plan.reserveCount()).isEqualTo(4);
    assertThat(plan.reserve()).extracting(Reserve::reason).containsOnly(FLEET_CAPACITY);
    var restored = plan.demote(plan.bikeGroups().keySet().iterator().next());
    assertThat(restored.bikeCount()).isZero();
    assertThat(restored.bikeParcelsBySource()).isEmpty();
    assertThat(restored.reserve())
        .extracting(Reserve::reason)
        .containsExactlyInAnyOrder(FLEET_CAPACITY, BIKE_PLAN_INFEASIBLE);
    assertThat(restored.vanDeliveries().get("original").getFirst().getParcels())
        .containsExactlyElementsOf(delivery("dhl", 50).getParcels());
  }

  @Test
  void payloadIsPerBikeAndDoesNotExhaustOtherBikesOrDropParcels() {
    ring();
    var profile = new hagrid.core.BikeProfile(3, 2, 2.7, 18, 30, 0, 15, 20, 0.04);
    var plan = allocate(List.of(delivery("dhl", 5)), rule("a", 1, "dhl", 10, profile));
    assertThat(plan.bikeCount()).isEqualTo(4);
    assertThat(plan.bikeGroups().values().iterator().next())
        .extracting(stop -> stop.delivery().getAmount()).containsExactly(2, 2);
    assertThat(plan.reserveCount()).isOne();
    assertThat(plan.reserve().getFirst().reason().name()).isEqualTo("PAYLOAD_KG");
  }

  @Test
  void nonFiniteWeightCannotBypassParcelLimit() {
    assertThatThrownBy(() -> new Parcel("bad", "dhl", Double.NaN))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("bad");
  }

  @Test
  void rejectsCarShortcutInBikeContext() {
    ring();
    network.getLinks().get(Id.createLinkId("out")).setAllowedModes(Set.of("car"));
    var plan = allocate(List.of(delivery("dhl", 1)), rule("a", 1, "dhl", 5));
    assertThat(plan.reserve()).extracting(Reserve::reason).containsExactly(OUT_OF_RANGE);
  }

  @Test
  void nearestServiceLinkWinsEvenWhenAnotherLinkHasAShorterRoute() {
    ring();
    var demand = delivery("dhl", 1);
    var hub = Id.createLinkId("a");
    var customer = Id.createLinkId("customer");
    var bike =
        new ModeRoutingContext(
            "cargobike",
            network,
            Map.of(hub, network.getLinks().get(hub), customer, network.getLinks().get(customer)),
            () -> {
              throw new AssertionError("Unexpected routing costs");
            });
    var plan =
        MicroHubAllocator.allocate(
            Map.of("dhl", new ArrayList<>(List.of(demand))),
            new CargoBikeConfig(List.of(rule("a", 1, "dhl", 5))),
            bike,
            Map.of("a", Id.createLinkId("a")),
            ignored -> new MicroHubAllocator.Fleet(3, 5, 5),
            300,
            500,
            10);
    assertThat(plan.bikeGroups().values().iterator().next())
        .extracting(AllocationPlan.BikeStop::customerLink)
        .containsExactly(Id.createLinkId("customer"));
  }

  @Test
  void sharedCapacityIsReservedOnce() {
    ring();
    var dhl = rule("a", 1, "dhl", 4);
    var ups = rule("a", 1, "ups", 4);
    var input = List.of(delivery("ups", 3), delivery("dhl", 2));
    var plan = allocate(input, dhl, ups);
    var reversed = allocate(input.reversed(), ups, dhl);
    assertThat(plan.bikeParcelsBySource())
        .containsExactlyInAnyOrderEntriesOf(Map.of("source-dhl", 2, "source-ups", 2));
    assertThat(plan.bikeCount()).isEqualTo(4);
    assertThat(plan.reserve()).extracting(Reserve::reason).containsExactly(HUB_CAPACITY);
    assertThat(plan.vanCount()).isEqualTo(1);
    assertThat(plan.reserveCount()).isEqualTo(1);
    assertThat(plan.regularVanCount()).isZero();
    for (var result : List.of(plan, reversed)) {
      assertThat(result.vanDeliveries().get("original").getFirst().getParcels())
          .extracting(Parcel::id)
          .containsExactly("ups2");
    }
  }

  @Test
  void poolingRetainsProviderEligibility() {
    ring();
    var groups =
        ParcelOriginTest.deliveries(
            ParcelOriginTest.config("c", "dhl", "hermes"), List.of(ParcelOriginTest.stop(7L, 25)));
    var input =
        groups.values().stream()
            .flatMap(List::stream)
            .map(
                d -> {
                  d.setMunicipality("Hannover");
                  return d.withParcels(
                      d.getParcels().stream()
                          .map(p -> new Parcel(p.id(), p.provider(), 1))
                          .toList());
                })
            .toList();
    var plan = allocate(input, rule("a", 1, "wl", 10));
    assertThat(plan.bikeCount()).isEqualTo(4);
    assertThat(plan.bikeGroups().values().iterator().next())
        .extracting(stop -> stop.delivery().getAmount())
        .containsExactly(3, 1);
    assertThat(plan.bikeGroups().values().iterator().next())
        .allSatisfy(
            stop -> {
              assertThat(stop.customerLink()).isEqualTo(Id.createLinkId("customer"));
              assertThat(stop.delivery().getParcels())
                  .extracting(Parcel::provider)
                  .containsOnly("dhl");
            });
    assertThat(plan.vanDeliveries().get("original"))
        .extracting(Delivery::getAmount)
        .containsExactlyInAnyOrder(6, 3);
    assertThat(plan.reserve()).isEmpty();
  }

  @Test
  void rejectsTooLongOutboundAndNoReturn() {
    link("a", 0, 10, 10);
    link("out", 10, 20, 26);
    link("customer", 20, 30, 10);
    var input = List.of(delivery("dhl", 1));
    var rule = rule("a", 1, "dhl", 4);
    assertThat(allocate(input, rule).reserve())
        .extracting(Reserve::reason)
        .containsExactly(OUT_OF_RANGE);
    network.getLinks().get(Id.createLinkId("out")).setLength(20);
    assertThat(allocate(input, rule).reserve())
        .extracting(Reserve::reason)
        .containsExactly(NO_RETURN_PATH);
    link("back", 30, 0, 26);
    assertThat(allocate(input, rule).reserve())
        .extracting(Reserve::reason)
        .containsExactly(OUT_OF_RANGE);
  }

  @Test
  void oneWayLimitDoesNotReplaceTourLimit() {
    ring();
    network.getLinks().get(Id.createLinkId("out")).setLength(24);
    network.getLinks().get(Id.createLinkId("back")).setLength(24);
    var plan = allocate(List.of(delivery("dhl", 1)), rule("a", 1, "dhl", 10));
    assertThat(plan.reserve()).extracting(Reserve::reason).containsExactly(OUT_OF_RANGE);
  }

  @Test
  void returnMustFitShiftIncludingService() {
    ring();
    network.getLinks().get(Id.createLinkId("back")).setFreespeed(0.1);
    var plan = allocate(List.of(delivery("dhl", 1)), rule("a", 1, "dhl", 10));
    assertThat(plan.reserve()).extracting(Reserve::reason).containsExactly(SHIFT_TIME);
  }

  @Test
  void partialNetworkCannotMoveRemoteCustomersToTheLastAvailableBikeLink() {
    ring();
    var near = delivery("dhl", 1);
    near.setCoordinate(new Coord(25, 50));
    var outside = delivery("dhl", 1).withParcels(List.of(new Parcel("far", "dhl", 1)));
    outside.setId("far");
    outside.setCoordinate(new Coord(25, 50.01));
    var plan = allocate(List.of(near, outside), rule("a", 1, "dhl", 10));
    assertThat(plan.bikeCount()).isOne();
    assertThat(plan.reserve()).singleElement().satisfies(reserve -> {
      assertThat(reserve.delivery().getParcels().getFirst().id()).isEqualTo("far");
      assertThat(reserve.reason().name()).isEqualTo("NO_SERVICE_LINK");
    });
  }

  @Test
  void overweightParcelGoesToVan() {
    ring();
    var d =
        delivery("dhl", 2)
            .withParcels(List.of(new Parcel("1", "dhl", 10.01), new Parcel("2", "dhl", 10)));
    var plan = allocate(List.of(d), rule("a", 1, "dhl", 10));
    assertThat(plan.reserve()).extracting(Reserve::reason).containsExactly(PARCEL_WEIGHT);
    assertThat(plan.vanDeliveries().get("original").getFirst().getIndividualWeights())
        .containsExactly(10.01);
    assertThat(plan.bikeCount()).isOne();
  }

  @Test
  void takesNextHubWhenPreferredFleetIsFull() {
    ring();
    link("b", 0, 10, 5);
    var a = rule("a", 1, "dhl", 10);
    var b = rule("b", 2, "dhl", 10);
    var input = List.of(delivery("dhl", 7));
    var single = allocate(input, a);
    assertThat(single.bikeCount()).isEqualTo(5);
    assertThat(single.reserveCount()).isEqualTo(2);
    assertThat(single.reserve()).extracting(Reserve::reason).containsOnly(FLEET_CAPACITY);
    var plan = allocate(input, b, a);
    assertThat(plan.bikeCount()).isEqualTo(7);
    var group = new Group("dhl", "source-dhl", "a", "chain-a");
    assertThat(plan.bikeGroups().get(group))
        .extracting(stop -> stop.delivery().getAmount())
        .containsExactly(3, 2);
    var fallback = plan.demote(group);
    assertThat(fallback.bikeParcelsBySource()).containsExactlyEntriesOf(Map.of("source-dhl", 2));
    assertThat(fallback.reserve()).extracting(Reserve::reason).containsOnly(BIKE_PLAN_INFEASIBLE);
    assertThat(fallback.vanCount()).isEqualTo(5);
    assertThat(fallback.vanDeliveries().get("original")).hasSize(1);
    assertThatThrownBy(() -> fallback.demote(group)).isInstanceOf(IllegalArgumentException.class);
  }
}
