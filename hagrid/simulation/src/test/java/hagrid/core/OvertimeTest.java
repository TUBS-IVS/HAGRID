package hagrid.core;

import static org.junit.jupiter.api.Assertions.*;

import com.graphhopper.jsprit.core.problem.Location;
import com.graphhopper.jsprit.core.problem.VehicleRoutingProblem;
import com.graphhopper.jsprit.core.problem.job.Service;
import com.graphhopper.jsprit.core.problem.solution.VehicleRoutingProblemSolution;
import com.graphhopper.jsprit.core.problem.vehicle.VehicleImpl;
import com.graphhopper.jsprit.core.problem.vehicle.VehicleTypeImpl;
import com.graphhopper.jsprit.core.util.Solutions;
import hagrid.core.routing.HAGRIDRouterUtils;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.matsim.api.core.v01.Id;
import org.matsim.freight.carriers.Carrier;
import org.matsim.freight.carriers.CarriersUtils;

class OvertimeTest {
  private final Overtime.Rule standard = new Overtime.Rule(7, 8, 9, 25, 50);

  @Test
  void onlyChargesTheExtraPortionOfEachTier() {
    double rate = 20.0 / 3600;
    assertEquals(0, standard.premium(25200, rate));
    assertEquals(2.5, standard.premium(27000, rate), 1e-8);
    assertEquals(5, standard.premium(28800, rate), 1e-8);
    assertEquals(10, standard.premium(30600, rate), 1e-8);
    assertEquals(15, standard.premium(32400, rate), 1e-8);
    assertEquals(25, standard.premium(36000, rate), 1e-8);
    assertEquals(7.20, standard.premium(28800, 0), 1e-8);
    var override = new Overtime.Rule(7, 8, 9, 25, 50, 24.0);
    assertEquals(6, override.premium(28800, rate), 1e-8);
    assertThrows(IllegalArgumentException.class, () -> new Overtime.Rule(10, 9, 20, 25, 50));
    assertThrows(IllegalArgumentException.class, () -> new Overtime.Rule(10, 15, 20, -1, 50));
    assertThrows(IllegalArgumentException.class, () -> new Overtime.Rule(10, 15, 20, 25, Double.NaN));
  }

  @Test
  void resolvesOperatorAndVehicleBeforePersistingRulesOnCarrier() {
    var shortDay = new Overtime.Rule(1, 2, 3, 10, 20);
    var policy = new Overtime(Map.of(
        "*", Map.of("*", standard), "wl", Map.of("bike", shortDay)));
    var carrier = CarriersUtils.createCarrier(Id.create("test", Carrier.class));
    policy.attach(carrier, "wl");
    assertEquals(shortDay, Overtime.forCarrier(carrier).rule("bike"));
    assertEquals(standard, Overtime.forCarrier(carrier).rule("van"));
    policy.attach(carrier, "dhl");
    assertEquals(standard, Overtime.forCarrier(carrier).rule("bike"));
  }

  @Test
  void standardSeparatesPlanningFromOvertimeAndHonoursShorterShifts() {
    var policy = new HagridConfig().overtime();
    assertEquals(1, solve(policy, 100, 12600).getRoutes().size());
    assertEquals(2, solve(policy, 100, 12601).getRoutes().size());
    var shortDay = new Overtime(Map.of("*", Map.of("*", new Overtime.Rule(6, 8, 9, 25, 50))), false);
    assertEquals(2, solve(shortDay, 100, 12000).getRoutes().size());
    var carrier = CarriersUtils.createCarrier(Id.create("test", Carrier.class));
    policy.attach(carrier, "wl");
    var schedule = Overtime.forCarrier(carrier);
    assertEquals(25200, schedule.limit("van", 0));
    assertEquals(3.60, schedule.rule("van").premium(27000, 0), 1e-8);
    carrier.getAttributes().putAttribute(Overtime.ATTRIBUTE,
        new com.fasterxml.jackson.databind.ObjectMapper().valueToTree(
            Map.of("types", Map.of("van", standard))).toString());
    assertEquals(32400, Overtime.forCarrier(carrier).limit("van", 0));
  }

  @Test
  void pricesExtraHourAgainstOpeningAnotherVehicleAndEnforcesReturnLimit() {
    assertEquals(2, plan(null, 100, 14400).getRoutes().size());
    var combined = plan(standard, 100, 14400);
    assertEquals(1, combined.getRoutes().size());
    assertEquals(105, combined.getCost(), 1e-6);
    assertEquals(2, plan(standard, 1, 14400).getRoutes().size());
    assertEquals(1, plan(standard, 100, 16200).getRoutes().size());
    assertEquals(2, plan(standard, 100, 16201).getRoutes().size());
  }

  private VehicleRoutingProblemSolution plan(Overtime.Rule rule, double fixed, int service) {
    return solve(rule == null ? null : new Overtime(Map.of("wl", Map.of("van", rule))), fixed, service);
  }

  private VehicleRoutingProblemSolution solve(Overtime policy, double fixed, int service) {
    var carrier = CarriersUtils.createCarrier(Id.create("test", Carrier.class));
    if (policy != null) policy.attach(carrier, "wl");
    var depot = Location.newInstance(0, 0);
    var type = VehicleTypeImpl.Builder.newInstance("van").addCapacityDimension(0, 10)
        .setFixedCost(fixed).setCostPerTransportTime(20.0 / 3600).build();
    var vehicle = VehicleImpl.Builder.newInstance("v").setType(type)
        .setStartLocation(depot).setLatestArrival(40000).build();
    var builder = VehicleRoutingProblem.Builder.newInstance().addVehicle(vehicle);
    for (String id : new String[] {"first", "second"}) {
      builder.addJob(Service.Builder.newInstance(id).setLocation(depot)
          .setServiceTime(service).build());
    }
    var algorithm = HAGRIDRouterUtils.configureAlgorithm(builder.build(), 2, 1, null, 0, 42L, carrier);
    var best = Solutions.bestOf(algorithm.searchSolutions());
    assertTrue(best.getUnassignedJobs().isEmpty());
    return best;
  }
}
