package hagrid.lausitz.drt;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.network.Link;
import org.matsim.api.core.v01.network.Network;
import org.matsim.contrib.dvrp.path.VrpPaths;
import org.matsim.core.router.costcalculators.OnlyTimeDependentTravelDisutility;
import org.matsim.core.router.speedy.SpeedyALTFactory;
import org.matsim.core.router.util.LeastCostPathCalculator;
import org.matsim.core.router.util.TravelTime;

import java.util.Map;

import static hagrid.lausitz.drt.ServiceWindowFixtures.id;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("ReturnReserveCalculator: directed bounds of the service window")
class ReturnReserveCalculatorTest {

    private static final Map<Id<Link>, Id<Link>> OWN_DEPOT = Map.of(id("dep"), id("dep"));

    @Test
    @DisplayName("reserve covers the slow way back: longest directed trip to the own depot + tick + stop + margin")
    void reserveCoversTheSlowReturn() {
        Network net = ServiceWindowFixtures.asymmetric();
        TravelTime ff = ReturnReserveCalculator.freeFlow();
        // go (ends at B) -> ret 1201 -> dep_r 11 -> dep 11, VrpPaths convention: 2 + 1212 + 11 - 1
        double home = ReturnReserveCalculator.maxHomeTravelTimeS(net, null, OWN_DEPOT.values(), ff);
        assertThat(home).isEqualTo(1224.0);
        assertThat(home).as("an undirected estimate (way out 301 s) would under-run it")
                .isGreaterThan(1 + 301 + 11 + 11);
        assertThat(ReturnReserveCalculator.reserveSeconds(net, null, OWN_DEPOT, ff, 1800.0, 60.0))
                .isEqualTo(1224.0 + 1800.0 + ReturnReserveCalculator.MAX_RESIDUAL_STOP_S + 60.0);
    }

    @Test
    @DisplayName("D is the exact maximum over directed pairs, in the native VrpPaths convention")
    void directRideMaximumIsDirectedAndExact() {
        Network net = ServiceWindowFixtures.asymmetric();
        TravelTime ff = ReturnReserveCalculator.freeFlow();
        double d = ReturnReserveCalculator.maxDirectRideTimeS(net, null, ff);
        // dep_r (ends at S) -> dep 11 -> go 301 -> ret 1201: 2 + 312 + 1201 - 1
        assertThat(d).isEqualTo(1514.0);
        assertThat(d).isEqualTo(bruteForceMaxPair(net, ff));
        assertThat(ReturnReserveCalculator.maxJourneyBoundS(d, 1.5, 1200.0)).isEqualTo(1.5 * 1514.0 + 1200.0);
    }

    @Test
    @DisplayName("a conservative travel time above free flow gives larger bounds (the Teilplan-C seam)")
    void conservativeTravelTimeAboveFreeFlowGivesLargerBounds() {
        Network net = ServiceWindowFixtures.asymmetric();
        TravelTime ff = ReturnReserveCalculator.freeFlow();
        TravelTime slower = (link, time, person, vehicle) -> 2 * ff.getLinkTravelTime(link, time, person, vehicle);
        assertThat(ReturnReserveCalculator.maxHomeTravelTimeS(net, null, OWN_DEPOT.values(), slower))
                .isGreaterThan(ReturnReserveCalculator.maxHomeTravelTimeS(net, null, OWN_DEPOT.values(), ff));
        assertThat(ReturnReserveCalculator.maxDirectRideTimeS(net, null, slower))
                .isGreaterThan(ReturnReserveCalculator.maxDirectRideTimeS(net, null, ff));
        ServiceWindow.Bounds b = ReturnReserveCalculator.bounds(net, null, OWN_DEPOT, slower);
        ServiceWindow.Bounds a = ReturnReserveCalculator.bounds(net, null, OWN_DEPOT, ff);
        assertThat(b.maxJourneyBoundS()).isGreaterThan(a.maxJourneyBoundS());
        assertThat(b.returnReserveS()).isGreaterThan(a.returnReserveS());
    }

    @Test
    @DisplayName("production bounds: alpha/beta of the composed DRT set, 1800 s tick, 60 s margin")
    void productionBoundsUseTheComposedConstants() {
        Network net = ServiceWindowFixtures.asymmetric();
        ServiceWindow.Bounds b = ReturnReserveCalculator.bounds(net, null, OWN_DEPOT, ReturnReserveCalculator.freeFlow());
        assertThat(b.maxJourneyBoundS()).isEqualTo(DrtConfigComposer.MAX_TRAVEL_TIME_ALPHA * 1514.0
                + DrtConfigComposer.MAX_TRAVEL_TIME_BETA_S);
        assertThat(b.returnReserveS()).isEqualTo(1224.0 + DrtConfigComposer.REBALANCE_INTERVAL_S
                + ReturnReserveCalculator.MAX_RESIDUAL_STOP_S + ReturnReserveCalculator.MARGIN_S);
        assertThat(ReturnReserveCalculator.MARGIN_S).isEqualTo(60.0);
        assertThat(ReturnReserveCalculator.MAX_RESIDUAL_STOP_S).as("longest stop of any arm: 60 s").isEqualTo(60.0);
    }

    @Test
    @DisplayName("a depot not reachable from some service-area link fails loudly")
    void unreachableDepotFails() {
        Network net = ServiceWindowFixtures.asymmetric();
        net.removeLink(id("ret"));   // B is a dead end now
        assertThatThrownBy(() -> ReturnReserveCalculator.maxHomeTravelTimeS(net, null, OWN_DEPOT.values(),
                ReturnReserveCalculator.freeFlow()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("go");
    }

    @Test
    @DisplayName("an area that contains no DRT link fails loudly instead of returning zero bounds")
    void emptyServiceAreaFails() {
        Network net = ServiceWindowFixtures.asymmetric();
        org.locationtech.jts.geom.GeometryFactory gf = new org.locationtech.jts.geom.GeometryFactory();
        org.locationtech.jts.geom.Geometry elsewhere = gf.toGeometry(
                new org.locationtech.jts.geom.Envelope(1e6, 1e6 + 10, 1e6, 1e6 + 10));
        TravelTime ff = ReturnReserveCalculator.freeFlow();
        assertThatThrownBy(() -> ReturnReserveCalculator.maxDirectRideTimeS(net, elsewhere, ff))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("no DRT link");
        assertThatThrownBy(() -> ReturnReserveCalculator.maxHomeTravelTimeS(net, elsewhere, OWN_DEPOT.values(), ff))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("no DRT link");
        assertThatThrownBy(() -> ReturnReserveCalculator.bounds(net, elsewhere, OWN_DEPOT, ff))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("no depot fails loudly instead of returning a zero way home")
    void emptyDepotSetFails() {
        Network net = ServiceWindowFixtures.asymmetric();
        TravelTime ff = ReturnReserveCalculator.freeFlow();
        assertThatThrownBy(() -> ReturnReserveCalculator.maxHomeTravelTimeS(net, null, java.util.List.of(), ff))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("depot");
        assertThatThrownBy(() -> ReturnReserveCalculator.reserveSeconds(net, null, Map.of(), ff, 1800, 60))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("depot");
    }

    @Test
    @DisplayName("one source for the conservative travel time: the fingerprint label names what the preprocessing uses")
    void conservativeTravelTimeLabelIsSingleSourced() {
        assertThat(ReturnReserveCalculator.V2_CONSERVATIVE.label()).isEqualTo("qsimFreeFlow");
        assertThat(ReturnReserveCalculator.V2_CONSERVATIVE.create())
                .isInstanceOf(org.matsim.contrib.dvrp.trafficmonitoring.QSimFreeSpeedTravelTime.class);
        assertThat(ReturnReserveCalculator.freeFlow()).isInstanceOf(
                ReturnReserveCalculator.V2_CONSERVATIVE.create().getClass());
    }

    /** All ordered pairs through the native VrpPaths/SpeedyALT path, the convention DrtRouteCreator uses. */
    private static double bruteForceMaxPair(Network net, TravelTime tt) {
        LeastCostPathCalculator router = new SpeedyALTFactory().createPathCalculator(net,
                new OnlyTimeDependentTravelDisutility(tt), tt);
        double max = 0;
        for (Link from : net.getLinks().values()) {
            for (Link to : net.getLinks().values()) {
                if (from != to) {
                    max = Math.max(max, VrpPaths.calcAndCreatePath(from, to, 0.0, router, tt).getTravelTime());
                }
            }
        }
        return max;
    }
}
