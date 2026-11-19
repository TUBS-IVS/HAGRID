package hagrid.lausitz.simulation;

import hagrid.core.simulation.HAGRIDSimulationConfig;
import hagrid.core.simulation.SimulationRunnerUtils;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.matsim.api.core.v01.Coord;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.Scenario;
import org.matsim.core.config.ConfigUtils;
import org.matsim.core.scenario.ScenarioUtils;
import org.matsim.pt.transitSchedule.api.*;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * ptBus (Lausitz v2 B1): the production seam {@link DrtScenarioBuilder#build(HAGRIDSimulationConfig,
 * DrtScenarioBuilder.PathBuild)} takes the DRT access/egress tag off every stop that no rail route
 * serves when the switch is on, and leaves the tagged schedule alone when it is off.
 */
@DisplayName("ptBus wiring in DrtScenarioBuilder (B1)")
class PtBusWiringTest {

    private static final String BASE = "concept=drt_baseline,date=2025-05-13,maxIter=3";
    private static final String TAG = "allowDrtAccessEgress";

    /** railStop served by rail, busStop by bus only; both carry the coordinate-only tag. */
    private static Scenario taggedMini() {
        Scenario scenario = ScenarioUtils.createScenario(ConfigUtils.createConfig());
        TransitSchedule schedule = scenario.getTransitSchedule();
        TransitScheduleFactory sf = schedule.getFactory();
        TransitStopFacility rail = sf.createTransitStopFacility(
                Id.create("railStop", TransitStopFacility.class), new Coord(0, 0), false);
        TransitStopFacility bus = sf.createTransitStopFacility(
                Id.create("busStop", TransitStopFacility.class), new Coord(10, 0), false);
        schedule.addStopFacility(rail);
        schedule.addStopFacility(bus);
        addRoute(schedule, sf, "railLine", "rail", rail);
        addRoute(schedule, sf, "busLine", "bus", bus);
        schedule.getFacilities().values().forEach(s -> s.getAttributes().putAttribute(TAG, "true"));
        return scenario;
    }

    private static void addRoute(TransitSchedule schedule, TransitScheduleFactory sf,
                                 String id, String mode, TransitStopFacility stop) {
        TransitLine line = sf.createTransitLine(Id.create(id, TransitLine.class));
        line.addRoute(sf.createTransitRoute(Id.create(id + "_r", TransitRoute.class), null,
                List.of(sf.createTransitRouteStop(stop, 0, 0)), mode));
        schedule.addTransitLine(line);
    }

    private static Object tagOf(Scenario s, String stopId) {
        return s.getTransitSchedule().getFacilities()
                .get(Id.create(stopId, TransitStopFacility.class)).getAttributes().getAttribute(TAG);
    }

    @Test
    @DisplayName("on: bus-only stop loses the tag, rail stop keeps it")
    void onUntagsBusStops() {
        HAGRIDSimulationConfig cfg = SimulationRunnerUtils.parseScenario(BASE + ",ptBus=true");
        Scenario scenario = DrtScenarioBuilder.build(cfg, (a, b, c, d, e, f, g, h, i, j, k, l, m) -> taggedMini());
        assertThat(tagOf(scenario, "busStop")).isNull();
        assertThat(tagOf(scenario, "railStop")).isEqualTo("true");
    }

    @Test
    @DisplayName("off: the tagged schedule is untouched (today)")
    void offLeavesTags() {
        HAGRIDSimulationConfig cfg = SimulationRunnerUtils.parseScenario(BASE);
        Scenario scenario = DrtScenarioBuilder.build(cfg, (a, b, c, d, e, f, g, h, i, j, k, l, m) -> taggedMini());
        assertThat(tagOf(scenario, "busStop")).isEqualTo("true");
        assertThat(tagOf(scenario, "railStop")).isEqualTo("true");
    }
}
