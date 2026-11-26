package hagrid.lausitz.freight;

import hagrid.core.routing.HAGRIDRouterUtils;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.network.Link;
import org.matsim.freight.carriers.Carrier;
import org.matsim.freight.carriers.CarrierPlan;
import org.matsim.freight.carriers.CarrierService;
import org.matsim.freight.carriers.CarrierVehicle;
import org.matsim.freight.carriers.CarriersUtils;
import org.matsim.freight.carriers.ScheduledTour;
import org.matsim.freight.carriers.Tour;
import org.matsim.vehicles.VehicleType;
import org.matsim.vehicles.VehicleUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Root-cause context (2026-07-30): with {@code FleetSize.INFINITE} jsprit clones ONE vehicle
 * template per provider x type, so every clone tour departs at the identical jittered second
 * (observed: 14 dhl tours at 07:41:32 in {@code bandz_central_seed1234}). Legacy Hannover only
 * looks staggered because its 187 provider-x-hub carriers each draw their own jitter. The
 * retimer restores per-vehicle staggering AFTER jsprit: every scheduled tour gets its own
 * fresh Gaussian draw around its template's wave hour, on its own vehicle copy.
 */
@DisplayName("LmdTourRetimer")
class LmdTourRetimerTest {

    private static final Id<Link> DEPOT = Id.createLinkId("ab");
    private static final double H8 = 8 * 3600.0;
    private static final double H21 = 21 * 3600.0;

    private VehicleType van(String id) {
        VehicleType t = VehicleUtils.createVehicleType(Id.create(id, VehicleType.class));
        t.getCapacity().setOther(165);
        t.setNetworkMode("car");
        return t;
    }

    private CarrierVehicle template(String vehId, VehicleType type, double start) {
        return CarrierVehicle.Builder.newInstance(Id.createVehicleId(vehId), DEPOT, type)
                .setEarliestStart(start)
                .setLatestEnd(Math.min(start + HAGRIDRouterUtils.MAXROUTEDURATION + 3600.0, H21))
                .build();
    }

    /**
     * Builds a jsprit-shaped scheduled tour (start - leg - service - leg - end) whose leg
     * expected times are consistent with {@code departure}, so the planned duration readable
     * from the last leg is exactly {@code durationSec}.
     */
    private ScheduledTour tour(String tourId, CarrierVehicle vehicle, double departure,
                               double durationSec) {
        double legTime = 600.0;
        double serviceDuration = durationSec - 2 * legTime;
        CarrierService service = CarrierService.Builder
                .newInstance(Id.create(tourId + "_svc", CarrierService.class), DEPOT)
                .setServiceDuration(serviceDuration)
                .build();
        Tour.Builder tb = Tour.Builder.newInstance(Id.create(tourId, Tour.class));
        tb.scheduleStart(DEPOT);
        tb.addLeg(tb.createLeg(null, departure, legTime));
        tb.scheduleService(service);
        tb.addLeg(tb.createLeg(null, departure + legTime + serviceDuration, legTime));
        tb.scheduleEnd(DEPOT);
        return ScheduledTour.newInstance(tb.build(), vehicle, departure);
    }

    private Carrier carrier() {
        return CarriersUtils.createCarrier(Id.create("dhl", Carrier.class));
    }

    @Test
    @DisplayName("clone tours of ONE template get distinct per-tour departures near the wave hour")
    void spreadsCloneToursOfOneTemplate() {
        Carrier carrier = carrier();
        VehicleType m = van("ct_cep_size_m");
        CarrierVehicle tpl = template("dhl_ct_cep_size_m_h8_v2", m, 27692.0); // 07:41:32
        CarriersUtils.addCarrierVehicle(carrier, tpl);

        List<ScheduledTour> tours = new ArrayList<>(List.of(
                tour("t1", tpl, 27692.0, 2 * 3600.0),
                tour("t2", tpl, 27692.0, 2 * 3600.0),
                tour("t3", tpl, 27692.0, 2 * 3600.0)));
        // captured BEFORE retime: the plan mutates the tour list in place, so asserting against
        // "tours" afterwards would compare the plan with itself
        List<Tour> originalTours = tours.stream().map(ScheduledTour::getTour).toList();
        CarrierPlan plan = new CarrierPlan(tours);
        plan.setJspritScore(-123.0);

        LmdTourRetimer.retime(carrier, plan, new Random(42),
                HAGRIDRouterUtils.MAXROUTEDURATION);

        assertThat(plan.getScheduledTours()).hasSize(3);
        List<Double> departures = plan.getScheduledTours().stream()
                .map(ScheduledTour::getDeparture).distinct().toList();
        assertThat(departures)
                .as("every clone tour must get its own departure second, not the template's")
                .hasSize(3);
        // sigma 15 min for size m: all draws stay near the 08:00 wave hour (1h > 3 sigma)
        assertThat(plan.getScheduledTours())
                .allMatch(st -> Math.abs(st.getDeparture() - H8) < 3600.0);
        for (ScheduledTour st : plan.getScheduledTours()) {
            // each tour rides its own vehicle copy whose window matches the new departure
            assertThat(st.getVehicle().getEarliestStartTime()).isEqualTo(st.getDeparture());
            assertThat(st.getVehicle().getLatestEndTime()).isEqualTo(Math.min(
                    st.getDeparture() + HAGRIDRouterUtils.MAXROUTEDURATION + 3600.0, H21));
            assertThat(st.getVehicle().getType()).isSameAs(m);
            assertThat(st.getVehicle().getLinkId()).isEqualTo(DEPOT);
            // the new vehicle must be registered, or the written carrier XML cannot be re-read
            assertThat(carrier.getCarrierCapabilities().getCarrierVehicles())
                    .containsKey(st.getVehicle().getId());
        }
        // distinct vehicle ids per tour
        assertThat(plan.getScheduledTours().stream()
                .map(st -> st.getVehicle().getId()).distinct()).hasSize(3);
        // tour composition untouched (same Tour objects), jsprit score preserved
        assertThat(plan.getScheduledTours()).extracting(ScheduledTour::getTour)
                .containsExactlyInAnyOrderElementsOf(originalTours);
        assertThat(plan.getJspritScore()).isEqualTo(-123.0);
    }

    @Test
    @DisplayName("deterministic: same seed -> identical departures (reproducible runs)")
    void deterministicUnderSameSeed() {
        List<List<Double>> results = new ArrayList<>();
        for (int run = 0; run < 2; run++) {
            Carrier carrier = carrier();
            VehicleType m = van("ct_cep_size_m");
            CarrierVehicle tpl = template("dhl_ct_cep_size_m_h8_v2", m, 27692.0);
            CarriersUtils.addCarrierVehicle(carrier, tpl);
            CarrierPlan plan = new CarrierPlan(new ArrayList<>(List.of(
                    tour("t1", tpl, 27692.0, 2 * 3600.0),
                    tour("t2", tpl, 27692.0, 2 * 3600.0))));
            LmdTourRetimer.retime(carrier, plan, new Random(4711),
                    HAGRIDRouterUtils.MAXROUTEDURATION);
            results.add(plan.getScheduledTours().stream().map(ScheduledTour::getDeparture).toList());
        }
        assertThat(results.get(0)).isEqualTo(results.get(1));
    }

    @Test
    @DisplayName("afternoon wave: a late draw is clamped so the tour still ends by 21:00")
    void clampsToLatestVehicleEnd() {
        Carrier carrier = carrier();
        VehicleType m = van("ct_cep_size_m");
        CarrierVehicle tpl = template("dhl_ct_cep_size_m_h14_v0", m, 14 * 3600.0);
        CarriersUtils.addCarrierVehicle(carrier, tpl);
        double duration = 6.5 * 3600.0; // planned 14:00-20:30
        CarrierPlan plan = new CarrierPlan(new ArrayList<>(List.of(
                tour("t1", tpl, 14 * 3600.0, duration))));

        // force a +2 sigma draw: raw start 15:00 -> tour would end 21:30, past the 21:00 cap
        Random alwaysPlusTwoSigma = new Random() {
            @Override
            public synchronized double nextGaussian() {
                return 2.0;
            }
        };
        LmdTourRetimer.retime(carrier, plan, alwaysPlusTwoSigma,
                HAGRIDRouterUtils.MAXROUTEDURATION);

        ScheduledTour st = plan.getScheduledTours().iterator().next();
        assertThat(st.getDeparture() + duration)
                .as("clamped departure must keep the planned tour inside the 21:00 hard end")
                .isLessThanOrEqualTo(H21);
        assertThat(st.getDeparture()).isEqualTo(H21 - duration); // 14:30
        assertThat(st.getVehicle().getEarliestStartTime()).isEqualTo(st.getDeparture());
    }

    @Test
    @DisplayName("sigma per van size: a +1 sigma draw is 15 min for size m, 5 min for size l")
    void sigmaPerVanSize() {
        Random alwaysPlusOneSigma = new Random() {
            @Override
            public synchronized double nextGaussian() {
                return 1.0;
            }
        };
        for (String size : List.of("m", "l")) {
            Carrier carrier = carrier();
            VehicleType type = van("ct_cep_size_" + size);
            CarrierVehicle tpl = template("dhl_ct_cep_size_" + size + "_h8_v0", type, H8);
            CarriersUtils.addCarrierVehicle(carrier, tpl);
            CarrierPlan plan = new CarrierPlan(new ArrayList<>(List.of(tour("t1", tpl, H8, 2 * 3600.0))));
            LmdTourRetimer.retime(carrier, plan, alwaysPlusOneSigma, HAGRIDRouterUtils.MAXROUTEDURATION);
            double expected = H8 + (size.equals("l") ? 5.0 : 15.0) * 60.0;
            assertThat(plan.getScheduledTours().iterator().next().getDeparture()).as(size).isEqualTo(expected);
        }
    }

    @Test
    @DisplayName("vehicles without the wave-id pattern (e.g. modular _day_v0) stay untouched")
    void leavesNonWaveVehiclesAlone() {
        Carrier carrier = carrier();
        VehicleType m = van("ct_cep_size_m");
        CarrierVehicle day = CarrierVehicle.Builder
                .newInstance(Id.createVehicleId("dhl_ct_cep_size_m_day_v0"), DEPOT, m)
                .setEarliestStart(27000.0).setLatestEnd(75600.0).build();
        CarriersUtils.addCarrierVehicle(carrier, day);
        CarrierPlan plan = new CarrierPlan(new ArrayList<>(List.of(
                tour("t1", day, 27000.0, 2 * 3600.0))));

        LmdTourRetimer.retime(carrier, plan, new Random(42),
                HAGRIDRouterUtils.MAXROUTEDURATION);

        ScheduledTour st = plan.getScheduledTours().iterator().next();
        assertThat(st.getDeparture()).isEqualTo(27000.0);
        assertThat(st.getVehicle()).isSameAs(day);
        assertThat(carrier.getCarrierCapabilities().getCarrierVehicles()).hasSize(1);
    }

    // ---------------------------------------------------------------------------------------------
    // Task C6 (spec 4.10 "Retimer"): after retime AND re-route every shifted tour is checked against
    // the route-duration cap, the 21:00 vehicle end and the service windows. A cap violation is repaired
    // by later departures in 5-min steps (up to a tour end at 21:00), a 21:00 or window violation by
    // earlier ones (not before 07:30); no feasible step aborts the preprocessing.
    // ---------------------------------------------------------------------------------------------

    private static final double H14 = 14 * 3600.0;
    private static final double DAY_START = hagrid.lausitz.DeliveryDay.START_S;   // 07:30
    /** Congested static link time of every ring link (free flow 100 s). */
    private static final double LINK_TT = 600.0;
    private static final Id<Link> NET_DEPOT = Id.createLinkId("A_B");
    private static final Id<Link> SERVICE_LINK = Id.createLinkId("C_D");
    private static final List<String> NET_LINKS =
            List.of("A_B", "B_A", "B_C", "C_B", "C_D", "D_C", "D_A", "A_D");
    /** Depot A_B -> service C_D: B_C and the to-link C_D. */
    private static final double OUTBOUND = 2 * LINK_TT;
    /** Service C_D -> depot A_B: D_A and the to-link A_B. */
    private static final double RETURN = 2 * LINK_TT;

    @org.junit.jupiter.api.io.TempDir
    java.nio.file.Path tmp;

    /**
     * Square ring A(0,0) - B(1000,0) - C(1000,1000) - D(0,1000), every edge both directions, 1000 m at 10 m/s
     * (free flow 100 s). Depot and service link share no node on purpose: with a from-node == to-node leg
     * (depot link ending where the service link starts) the freight router's leg time depended on which
     * other test of this class had run first (not investigated further).
     */
    private static org.matsim.api.core.v01.network.Network corridor() {
        org.matsim.api.core.v01.network.Network net = org.matsim.core.network.NetworkUtils.createNetwork();
        var a = org.matsim.core.network.NetworkUtils.createAndAddNode(net, Id.createNodeId("A"),
                new org.matsim.api.core.v01.Coord(0, 0));
        var b = org.matsim.core.network.NetworkUtils.createAndAddNode(net, Id.createNodeId("B"),
                new org.matsim.api.core.v01.Coord(1000, 0));
        var c = org.matsim.core.network.NetworkUtils.createAndAddNode(net, Id.createNodeId("C"),
                new org.matsim.api.core.v01.Coord(1000, 1000));
        var d = org.matsim.core.network.NetworkUtils.createAndAddNode(net, Id.createNodeId("D"),
                new org.matsim.api.core.v01.Coord(0, 1000));
        for (var p : List.of(List.of(a, b), List.of(b, c), List.of(c, d), List.of(d, a))) {
            for (var dir : List.of(p, List.of(p.get(1), p.get(0)))) {
                org.matsim.core.network.NetworkUtils.createAndAddLink(net,
                        Id.createLinkId(dir.get(0).getId() + "_" + dir.get(1).getId()), dir.get(0), dir.get(1),
                        1000.0, 10.0, 1800, 1);
            }
        }
        return net;
    }

    /** A van the freight router can cost (type-specific costs + max velocity). */
    private VehicleType routableVan(String id) {
        VehicleType t = van(id);
        t.setMaximumVelocity(30.0);
        t.getCostInformation().setFixedCost(0.0).setCostsPerMeter(0.001).setCostsPerSecond(0.01);
        return t;
    }

    /**
     * The production costs of Task C5: {@link CongestedStaticTravelTime} (every ring link 600 s, independent
     * of the time of day) on the {@code NetworkBasedTransportCosts} builder, time slices of 1800 s.
     */
    private org.matsim.freight.carriers.jsprit.NetworkBasedTransportCosts congestedCosts(
            org.matsim.api.core.v01.network.Network net, VehicleType type) throws Exception {
        java.nio.file.Path table = tmp.resolve("jsprit_link_tt.csv");
        StringBuilder rows = new StringBuilder("# BG_VERSION=bg-1\nlink;mean_tt_s;n\n");
        for (String l : NET_LINKS) {
            rows.append(l).append(';').append(LINK_TT).append(";50\n");
        }
        java.nio.file.Files.writeString(table, rows.toString());
        var gf = new org.locationtech.jts.geom.GeometryFactory();
        var area = gf.createPolygon(new org.locationtech.jts.geom.Coordinate[]{
                new org.locationtech.jts.geom.Coordinate(-100, -100),
                new org.locationtech.jts.geom.Coordinate(1100, -100),
                new org.locationtech.jts.geom.Coordinate(1100, 1100),
                new org.locationtech.jts.geom.Coordinate(-100, 1100),
                new org.locationtech.jts.geom.Coordinate(-100, -100)});
        return org.matsim.freight.carriers.jsprit.NetworkBasedTransportCosts.Builder
                .newInstance(net, List.of(type))
                .setTimeSliceWidth(1800)
                .setTravelTime(CongestedStaticTravelTime.read(table, net, area))
                .build();
    }

    /** Depot - one service on C_D with window {@code tw} - depot; legs unrouted (the caller routes). */
    private ScheduledTour netTour(String tourId, CarrierVehicle vehicle, double departure,
                                  org.matsim.freight.carriers.TimeWindow tw, double serviceDuration) {
        CarrierService service = CarrierService.Builder
                .newInstance(Id.create(tourId + "_svc", CarrierService.class), SERVICE_LINK)
                .setServiceDuration(serviceDuration)
                .setServiceStartTimeWindow(tw)
                .build();
        Tour.Builder tb = Tour.Builder.newInstance(Id.create(tourId, Tour.class));
        tb.scheduleStart(NET_DEPOT);
        tb.addLeg(tb.createLeg());
        tb.scheduleService(service);
        tb.addLeg(tb.createLeg());
        tb.scheduleEnd(NET_DEPOT);
        return ScheduledTour.newInstance(tb.build(), vehicle, departure);
    }

    private CarrierVehicle netTemplate(String vehId, VehicleType type, double start) {
        return CarrierVehicle.Builder.newInstance(Id.createVehicleId(vehId), NET_DEPOT, type)
                .setEarliestStart(start)
                .setLatestEnd(Math.min(start + HAGRIDRouterUtils.MAXROUTEDURATION + 3600.0, H21))
                .build();
    }

    /** Routed tour end (departure + transport time of the depot-return leg). */
    private static double end(ScheduledTour st) {
        List<Tour.TourElement> els = st.getTour().getTourElements();
        Tour.Leg last = (Tour.Leg) els.get(els.size() - 1);
        return last.getExpectedDepartureTime() + last.getExpectedTransportTime();
    }

    private static double duration(ScheduledTour st) {
        return end(st) - st.getDeparture();
    }

    private static Tour.ServiceActivity serviceAct(ScheduledTour st) {
        return (Tour.ServiceActivity) st.getTour().getTourElements().get(1);
    }

    private static Random fixedSigma(double z) {
        return new Random() {
            @Override
            public synchronized double nextGaussian() {
                return z;
            }
        };
    }

    private static ScheduledTour only(CarrierPlan plan) {
        assertThat(plan.getScheduledTours()).hasSize(1);
        return plan.getScheduledTours().iterator().next();
    }

    @Test
    @DisplayName("C6: without window waiting a shift keeps the tour duration (static congested costs)")
    void retimeKeepsDurationWithoutWaiting() throws Exception {
        var net = corridor();
        VehicleType m = routableVan("ct_cep_size_m");
        var costs = congestedCosts(net, m);
        Carrier carrier = carrier();
        CarrierVehicle tpl = netTemplate("dhl_ct_cep_size_m_h8_v0", m, H8);
        CarriersUtils.addCarrierVehicle(carrier, tpl);
        // whole-day window 07:30-21:00 (the production service window): the 08:00 arrival never waits
        CarrierPlan plan = new CarrierPlan(new ArrayList<>(List.of(netTour("t1", tpl, H8,
                org.matsim.freight.carriers.TimeWindow.newInstance(DAY_START, H21), 3600.0))));
        org.matsim.freight.carriers.jsprit.NetworkRouter.routePlan(plan, costs);
        double before = duration(only(plan));
        assertThat(before).as("congested legs, no waiting").isEqualTo(OUTBOUND + 3600.0 + RETURN);

        LmdTourRetimer.retime(carrier, plan, fixedSigma(1.0), HAGRIDRouterUtils.MAXROUTEDURATION);
        org.matsim.freight.carriers.jsprit.NetworkRouter.routePlan(plan, costs);

        ScheduledTour st = only(plan);
        assertThat(st.getDeparture()).isEqualTo(H8 + 900.0);
        assertThat(duration(st)).isCloseTo(before, org.assertj.core.data.Offset.offset(1e-9));
        assertThat(LmdTourRetimer.validateAndRepair(carrier, plan, costs, HAGRIDRouterUtils.MAXROUTEDURATION))
                .isZero();
        assertThat(only(plan).getDeparture()).isEqualTo(H8 + 900.0);
    }

    @Test
    @DisplayName("C6: window waiting makes the duration depend on the shift (later: less, earlier: more)")
    void retimeChangesDurationThroughWindowWaiting() throws Exception {
        var net = corridor();
        VehicleType m = routableVan("ct_cep_size_m");
        var costs = congestedCosts(net, m);
        var tw = org.matsim.freight.carriers.TimeWindow.newInstance(8.5 * 3600.0, H21);   // opens 08:30
        double base = OUTBOUND + 3600.0 + RETURN;

        // planned at 08:00: arrival 08:20, 10 min waiting for 08:30
        // +2 sigma (size m: 30 min) -> 08:30, arrival 08:50 after the window opened: no waiting
        // -1 sigma -> 07:45, arrival 08:05: 25 min waiting
        double[][] cases = {{2.0, 1800.0, 0.0}, {-1.0, -900.0, 1500.0}};
        for (double[] c : cases) {
            Carrier carrier = carrier();
            CarrierVehicle tpl = netTemplate("dhl_ct_cep_size_m_h8_v0", m, H8);
            CarriersUtils.addCarrierVehicle(carrier, tpl);
            CarrierPlan plan = new CarrierPlan(new ArrayList<>(List.of(netTour("t1", tpl, H8, tw, 3600.0))));
            org.matsim.freight.carriers.jsprit.NetworkRouter.routePlan(plan, costs);
            assertThat(duration(only(plan))).isEqualTo(base + 600.0);

            LmdTourRetimer.retime(carrier, plan, fixedSigma(c[0]), HAGRIDRouterUtils.MAXROUTEDURATION);
            org.matsim.freight.carriers.jsprit.NetworkRouter.routePlan(plan, costs);

            ScheduledTour st = only(plan);
            assertThat(st.getDeparture()).isEqualTo(H8 + c[1]);
            assertThat(duration(st)).as("shift %s sigma", c[0]).isEqualTo(base + c[2]);
            assertThat(LmdTourRetimer.validateAndRepair(carrier, plan, costs,
                    HAGRIDRouterUtils.MAXROUTEDURATION)).isZero();
        }
    }

    /**
     * The existing clamp ({@code start <= 21:00 - planned duration}) reads the duration from the legs as they
     * stand BEFORE the shift. Here those legs say 6.5 h (stale 600 s legs), the re-routed congested tour takes
     * 6 h 50 min: the +2 sigma draw 14:30 passes the clamp (21:00 - 6.5 h = 14:30) and only the post-re-route
     * check sees the 21:20 end. Repair: 14:25, 14:20, 14:15 fail (21:15, 21:10, 21:05), 14:10 ends 21:00.
     */
    @Test
    @DisplayName("C6: a 21:00 violation that only appears after the re-route is repaired by an earlier departure")
    void postRerouteViolationIsRepaired() throws Exception {
        var net = corridor();
        VehicleType m = routableVan("ct_cep_size_m");
        var costs = congestedCosts(net, m);
        Carrier carrier = carrier();
        CarrierVehicle tpl = netTemplate("dhl_ct_cep_size_m_h14_v0", m, H14);
        CarriersUtils.addCarrierVehicle(carrier, tpl);
        double planned = 6.5 * 3600.0;
        double serviceDuration = planned - 2 * 600.0;
        CarrierService service = CarrierService.Builder
                .newInstance(Id.create("t1_svc", CarrierService.class), SERVICE_LINK)
                .setServiceDuration(serviceDuration)
                .setServiceStartTimeWindow(org.matsim.freight.carriers.TimeWindow.newInstance(DAY_START, H21))
                .build();
        Tour.Builder tb = Tour.Builder.newInstance(Id.create("t1", Tour.class));
        tb.scheduleStart(NET_DEPOT);
        tb.addLeg(tb.createLeg(null, H14, 600.0));
        tb.scheduleService(service);
        tb.addLeg(tb.createLeg(null, H14 + 600.0 + serviceDuration, 600.0));
        tb.scheduleEnd(NET_DEPOT);
        Tour tour = tb.build();
        CarrierPlan plan = new CarrierPlan(new ArrayList<>(List.of(ScheduledTour.newInstance(tour, tpl, H14))));

        LmdTourRetimer.retime(carrier, plan, fixedSigma(2.0), HAGRIDRouterUtils.MAXROUTEDURATION);
        org.matsim.freight.carriers.jsprit.NetworkRouter.routePlan(plan, costs);
        ScheduledTour shifted = only(plan);
        Id<org.matsim.vehicles.Vehicle> vehicleId = shifted.getVehicle().getId();
        assertThat(shifted.getDeparture()).as("the clamp lets 14:30 pass").isEqualTo(14.5 * 3600.0);
        assertThat(end(shifted)).as("precondition: re-routed tour ends 21:20").isEqualTo(H21 + 1200.0);

        int repairs = LmdTourRetimer.validateAndRepair(carrier, plan, costs, HAGRIDRouterUtils.MAXROUTEDURATION);

        assertThat(repairs).isEqualTo(1);
        ScheduledTour st = only(plan);
        double repaired = H14 + 600.0;   // 14:10
        assertThat(st.getDeparture()).isEqualTo(repaired);
        assertThat(end(st)).as("violation removed").isLessThanOrEqualTo(H21);
        assertThat(st.getTour()).isSameAs(tour);
        assertThat(st.getVehicle().getId()).as("same vehicle id, rebuilt").isEqualTo(vehicleId);
        assertThat(st.getVehicle().getEarliestStartTime()).isEqualTo(repaired);
        assertThat(st.getVehicle().getLatestEndTime()).isEqualTo(Math.min(
                repaired + HAGRIDRouterUtils.MAXROUTEDURATION + 3600.0, H21));
        assertThat(carrier.getCarrierCapabilities().getCarrierVehicles().get(vehicleId))
                .as("the registered vehicle is the rebuilt one").isSameAs(st.getVehicle());
        assertThat(carrier.getAttributes().getAttribute(LmdTourRetimer.REPAIRS_ATTRIBUTE)).isEqualTo(1);
    }

    /**
     * Service window 07:30-08:30, planned at 08:00 (arrival 08:20). The +2 sigma shift to 08:30 arrives 08:50,
     * after the window closed; the clamp only knows 21:00. Repair: 08:25, 08:20, 08:15 fail (arrivals 08:45,
     * 08:40, 08:35), 08:10 arrives 08:30 and fits.
     */
    @Test
    @DisplayName("C6: a shifted tour that misses a service window is moved earlier until it fits")
    void postRerouteServiceWindowViolationIsRepaired() throws Exception {
        var net = corridor();
        VehicleType m = routableVan("ct_cep_size_m");
        var costs = congestedCosts(net, m);
        Carrier carrier = carrier();
        CarrierVehicle tpl = netTemplate("dhl_ct_cep_size_m_h8_v0", m, H8);
        CarriersUtils.addCarrierVehicle(carrier, tpl);
        CarrierPlan plan = new CarrierPlan(new ArrayList<>(List.of(netTour("t1", tpl, H8,
                org.matsim.freight.carriers.TimeWindow.newInstance(DAY_START, 8.5 * 3600.0), 600.0))));
        org.matsim.freight.carriers.jsprit.NetworkRouter.routePlan(plan, costs);

        LmdTourRetimer.retime(carrier, plan, fixedSigma(2.0), HAGRIDRouterUtils.MAXROUTEDURATION);
        org.matsim.freight.carriers.jsprit.NetworkRouter.routePlan(plan, costs);
        assertThat(serviceAct(only(plan)).getExpectedArrival()).as("precondition: arrives 08:50")
                .isEqualTo(8.5 * 3600.0 + 1200.0);

        assertThat(LmdTourRetimer.validateAndRepair(carrier, plan, costs, HAGRIDRouterUtils.MAXROUTEDURATION))
                .isEqualTo(1);
        ScheduledTour st = only(plan);
        assertThat(st.getDeparture()).isEqualTo(H8 + 600.0);   // 08:10
        assertThat(serviceAct(st).getExpectedArrival()).isEqualTo(8.5 * 3600.0);
        assertThat(st.getVehicle().getEarliestStartTime()).isEqualTo(H8 + 600.0);
    }

    /**
     * Controller ruling C6-c1: a cap violation caused by WAITING can only be repaired by a LATER departure. The
     * production case: the retime draw puts the departure before 07:30 (here -4 sigma: 07:00) and the van waits
     * at its first stop for the whole-day window 07:30-21:00. Cap 1 h, service 20 min: the tour without waiting
     * takes exactly 1 h; at 07:00 it arrives 07:20, waits 10 min, ends 08:10 (1 h 10 min). There is no earlier
     * candidate at all (07:00 &lt; 07:30) and an earlier one would only wait longer. Later: 07:05 lasts 1 h 05 min,
     * 07:10 arrives 07:30 and lasts exactly 1 h.
     */
    @Test
    @DisplayName("C6-c1: a cap violation from waiting for 07:30 is repaired by a LATER departure")
    void capViolationFromWaitingIsRepairedByLaterDeparture() throws Exception {
        var net = corridor();
        VehicleType m = routableVan("ct_cep_size_m");
        var costs = congestedCosts(net, m);
        int cap = 3600;
        Carrier carrier = carrier();
        CarrierVehicle tpl = netTemplate("dhl_ct_cep_size_m_h8_v0", m, H8);
        CarriersUtils.addCarrierVehicle(carrier, tpl);
        CarrierPlan plan = new CarrierPlan(new ArrayList<>(List.of(netTour("t1", tpl, H8,
                org.matsim.freight.carriers.TimeWindow.newInstance(DAY_START, H21), 1200.0))));
        org.matsim.freight.carriers.jsprit.NetworkRouter.routePlan(plan, costs);

        LmdTourRetimer.retime(carrier, plan, fixedSigma(-4.0), cap);
        org.matsim.freight.carriers.jsprit.NetworkRouter.routePlan(plan, costs);
        ScheduledTour shifted = only(plan);
        Id<org.matsim.vehicles.Vehicle> vehicleId = shifted.getVehicle().getId();
        assertThat(shifted.getDeparture()).as("precondition: -4 sigma draw 07:00").isEqualTo(7 * 3600.0);
        assertThat(duration(shifted)).as("precondition: 10 min waiting for 07:30 -> 1 h 10 min > cap")
                .isEqualTo(cap + 600.0);

        assertThat(LmdTourRetimer.validateAndRepair(carrier, plan, costs, cap)).isEqualTo(1);

        ScheduledTour st = only(plan);
        double repaired = 7 * 3600.0 + 600.0;   // 07:10
        assertThat(st.getDeparture()).as("moved LATER, no waiting").isEqualTo(repaired);
        assertThat(serviceAct(st).getExpectedArrival()).isEqualTo(DAY_START);
        assertThat(duration(st)).as("violation removed").isLessThanOrEqualTo(cap);
        assertThat(st.getVehicle().getId()).isEqualTo(vehicleId);
        assertThat(st.getVehicle().getEarliestStartTime()).isEqualTo(repaired);
        assertThat(st.getVehicle().getLatestEndTime()).isEqualTo(repaired + cap + 3600.0);
        assertThat(carrier.getCarrierCapabilities().getCarrierVehicles().get(vehicleId)).isSameAs(st.getVehicle());
        assertThat(carrier.getAttributes().getAttribute(LmdTourRetimer.REPAIRS_ATTRIBUTE)).isEqualTo(1);
    }

    /**
     * Wiring: the production routing loop ({@code LausitzFreightPreprocessor.routeWithDurationCap} with a retime
     * RNG, as LMD_BASELINE {@code run()} calls it) runs the check after its re-route. jsprit plans the single stop
     * (window 07:30-08:30) on the 08:00 template, arrival 08:20; the +2 sigma retime to 08:30 misses the window.
     */
    @Test
    @DisplayName("C6: the baseline routing loop repairs a shifted tour and records the count on the carrier")
    void routingLoopRunsTheRepair() throws Exception {
        var net = corridor();
        VehicleType m = routableVan("ct_cep_size_m");
        var tt = (org.matsim.core.router.util.TravelTime) congestedCosts(net, m).getTravelTime();
        Carrier carrier = carrier();
        CarriersUtils.setCarrierMode(carrier, "car");
        carrier.getCarrierCapabilities().setFleetSize(org.matsim.freight.carriers.CarrierCapabilities.FleetSize.INFINITE);
        CarriersUtils.addCarrierVehicle(carrier, netTemplate("dhl_ct_cep_size_m_h8_v0", m, H8));
        CarriersUtils.addService(carrier, CarrierService.Builder
                .newInstance(Id.create("dhl_0", CarrierService.class), SERVICE_LINK)
                .setCapacityDemand(1)
                .setServiceDuration(600.0)
                .setServiceStartTimeWindow(org.matsim.freight.carriers.TimeWindow.newInstance(DAY_START, 8.5 * 3600.0))
                .build());
        var carriers = new org.matsim.freight.carriers.Carriers();
        carriers.addCarrier(carrier);
        var types = new org.matsim.freight.carriers.CarrierVehicleTypes();
        types.getVehicleTypes().put(m.getId(), m);

        LausitzFreightPreprocessor.routeWithDurationCap(carriers, net, types, 1,
                HAGRIDRouterUtils.MAXROUTEDURATION, c -> fixedSigma(2.0), tt);

        ScheduledTour st = only(carrier.getSelectedPlan());
        assertThat(st.getDeparture()).as("08:30 shift repaired to 08:10").isEqualTo(H8 + 600.0);
        assertThat(serviceAct(st).getExpectedArrival()).isEqualTo(8.5 * 3600.0);
        assertThat(carrier.getAttributes().getAttribute(LmdTourRetimer.REPAIRS_ATTRIBUTE)).isEqualTo(1);
    }

    @Test
    @DisplayName("C6: no feasible departure in either direction -> IllegalStateException with carrier, tour,"
            + " searched direction, last candidate")
    void noFeasibleDepartureAborts() throws Exception {
        var net = corridor();
        VehicleType m = routableVan("ct_cep_size_m");
        var costs = congestedCosts(net, m);

        // (a) the window closes 07:35: even the 07:30 departure arrives 07:50 (a later one arrives later still)
        Carrier carrier = carrier();
        CarrierVehicle tpl = netTemplate("dhl_ct_cep_size_m_h8_v0", m, H8);
        CarriersUtils.addCarrierVehicle(carrier, tpl);
        CarrierPlan plan = new CarrierPlan(new ArrayList<>(List.of(netTour("t1", tpl, H8,
                org.matsim.freight.carriers.TimeWindow.newInstance(DAY_START, DAY_START + 300.0), 600.0))));
        org.matsim.freight.carriers.jsprit.NetworkRouter.routePlan(plan, costs);
        LmdTourRetimer.retime(carrier, plan, fixedSigma(0.0), HAGRIDRouterUtils.MAXROUTEDURATION);
        org.matsim.freight.carriers.jsprit.NetworkRouter.routePlan(plan, costs);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> LmdTourRetimer.validateAndRepair(
                        carrier, plan, costs, HAGRIDRouterUtils.MAXROUTEDURATION))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("carrier dhl")
                .hasMessageContaining("tour t1")
                .hasMessageContaining("no earlier departure")
                .hasMessageContaining("last candidate 07:30:00")
                .hasMessageContaining("t1_svc");

        // (b) route-duration cap 40 min, whole-day window, the tour takes 50 min without any waiting: an earlier
        // departure only waits longer, a later one never gets shorter; the later search stops at 20:15, the first
        // candidate ending after 21:00 (21:05)
        Carrier carrier2 = carrier();
        CarrierVehicle tpl2 = netTemplate("dhl_ct_cep_size_m_h8_v0", m, H8);
        CarriersUtils.addCarrierVehicle(carrier2, tpl2);
        CarrierPlan plan2 = new CarrierPlan(new ArrayList<>(List.of(netTour("t2", tpl2, H8,
                org.matsim.freight.carriers.TimeWindow.newInstance(DAY_START, H21), 600.0))));
        org.matsim.freight.carriers.jsprit.NetworkRouter.routePlan(plan2, costs);
        LmdTourRetimer.retime(carrier2, plan2, fixedSigma(0.0), 2400);
        org.matsim.freight.carriers.jsprit.NetworkRouter.routePlan(plan2, costs);
        assertThat(only(plan2).getDeparture()).as("precondition: departure 08:00").isEqualTo(H8);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> LmdTourRetimer.validateAndRepair(
                        carrier2, plan2, costs, 2400))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("carrier dhl")
                .hasMessageContaining("tour t2")
                .hasMessageContaining("no later departure")
                .hasMessageContaining("last candidate 20:15:00")
                .hasMessageContaining("route duration");
    }
}
