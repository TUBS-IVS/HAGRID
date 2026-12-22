package hagrid.core.routing;

import static org.junit.jupiter.api.Assertions.*;

import com.graphhopper.jsprit.core.algorithm.box.Jsprit;
import com.graphhopper.jsprit.core.algorithm.state.StateManager;
import com.graphhopper.jsprit.core.problem.Location;
import com.graphhopper.jsprit.core.problem.constraint.SwitchNotFeasible;
import com.graphhopper.jsprit.core.problem.constraint.VehicleDependentTimeWindowConstraints;
import com.graphhopper.jsprit.core.problem.VehicleRoutingProblem;
import com.graphhopper.jsprit.core.problem.job.Service;
import com.graphhopper.jsprit.core.problem.solution.VehicleRoutingProblemSolution;
import com.graphhopper.jsprit.core.problem.solution.route.VehicleRoute;
import com.graphhopper.jsprit.core.problem.solution.route.activity.TimeWindow;
import com.graphhopper.jsprit.core.problem.vehicle.VehicleImpl;
import com.graphhopper.jsprit.core.problem.vehicle.VehicleTypeImpl;
import com.graphhopper.jsprit.core.util.Solutions;
import com.graphhopper.jsprit.core.util.VehicleRoutingTransportCostsMatrix;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.matsim.api.core.v01.Id;
import org.matsim.freight.carriers.Carrier;
import org.matsim.freight.carriers.CarrierService;
import org.matsim.freight.carriers.CarriersUtils;

class RoutingRegressionTest {
  @Test
  void registersEachStandardCheckOnceInTheBuiltSolver() {
    var depot = Location.newInstance(0, 0);
    var problem = VehicleRoutingProblem.Builder.newInstance()
        .addVehicle(VehicleImpl.Builder.newInstance("v").setStartLocation(depot).build())
        .addJob(Service.Builder.newInstance("job").setLocation(depot).build()).build();
    var states = new StateManager(problem);
    var constraints = HAGRIDRouterUtils.createConstraints(problem, states, 100);
    Jsprit.Builder.newInstance(problem).setStateAndConstraintManager(states, constraints).buildAlgorithm();
    assertEquals(1, constraints.getHighPrioHardActivityConstraints().stream()
        .filter(VehicleDependentTimeWindowConstraints.class::isInstance).count());
    assertEquals(1, constraints.getHardRouteConstraints().stream()
        .filter(SwitchNotFeasible.class::isInstance).count());
  }

  @Test
  void considersLaterInsertionAfterDetourWouldMissShiftEnd() {
    var depot = Location.newInstance(0, 0);
    var a = Location.newInstance(20, 0);
    var b = Location.newInstance(5, 0);
    var vehicle = VehicleImpl.Builder.newInstance("van")
        .setStartLocation(depot).setLatestArrival(100).build();
    var first = Service.Builder.newInstance("A").setLocation(a).setPriority(1)
        .setServiceTime(5).setTimeWindow(TimeWindow.newInstance(0, 100)).build();
    var second = Service.Builder.newInstance("B").setLocation(b).setPriority(10)
        .setServiceTime(5).setTimeWindow(TimeWindow.newInstance(0, 100)).build();
    var links = VehicleRoutingTransportCostsMatrix.Builder.newInstance(false);
    var points = List.of(depot, a, b);
    for (int i = 0; i < points.size(); i++) {
      for (int j = 0; j < points.size(); j++) {
        int travel = 30 * ((j - i + 3) % 3);
        String from = points.get(i).getId();
        String to = points.get(j).getId();
        links.addTransportTime(from, to, travel).addTransportDistance(from, to, travel);
      }
    }
    var problem = VehicleRoutingProblem.Builder.newInstance().addVehicle(vehicle)
        .addJob(first).addJob(second).setRoutingCost(links.build()).build();
    var algorithm = HAGRIDRouterUtils.configureAlgorithm(problem, 2, 1, null, 0);
    algorithm.setMaxIterations(0);
    var result = Solutions.bestOf(algorithm.searchSolutions());
    assertTrue(result.getUnassignedJobs().isEmpty());
    assertEquals(1, result.getRoutes().size());
    var route = result.getRoutes().iterator().next();
    assertEquals(a, route.getActivities().getFirst().getLocation());
    assertEquals(b, route.getActivities().getLast().getLocation());
    assertEquals(100, route.getEnd().getArrTime());
  }

  @Test
  void revaluesTheShiftedRouteWithTheConfiguredObjective() {
    var type = VehicleTypeImpl.Builder.newInstance("van").setFixedCost(189.15)
        .setCostPerWaitingTime(10).setCostPerDistance(1).build();
    var vehicle = VehicleImpl.Builder.newInstance("v").setType(type)
        .setStartLocation(Location.newInstance(0, 0)).setLatestArrival(100).build();
    var service = Service.Builder.newInstance("A").setLocation(Location.newInstance(5, 0))
        .setTimeWindow(TimeWindow.newInstance(50, 90)).build();
    var problem = VehicleRoutingProblem.Builder.newInstance().addVehicle(vehicle).addJob(service).build();
    var algorithm = HAGRIDRouterUtils.configureAlgorithm(problem, 1, 1, null, 0);
    algorithm.setMaxIterations(0);
    var result = Solutions.bestOf(algorithm.searchSolutions());
    var route = result.getRoutes().iterator().next();
    assertEquals(45, route.getDepartureTime());
    assertEquals(55, route.getEnd().getArrTime());
    assertEquals(199.15, result.getCost(), 1e-8);
  }

  @Test
  void initialOrderCanBeatTheIncumbentAfterWaitingIsRemoved() {
    var type = VehicleTypeImpl.Builder.newInstance("van")
        .setCostPerWaitingTime(10).setCostPerDistance(1).build();
    var vehicle = VehicleImpl.Builder.newInstance("van").setType(type)
        .setStartLocation(Location.newInstance(0, 0)).setLatestArrival(100).build();
    var a = Service.Builder.newInstance("A").setLocation(Location.newInstance(5, 0))
        .setTimeWindow(TimeWindow.newInstance(50, 90)).build();
    var b = Service.Builder.newInstance("B").setLocation(Location.newInstance(10, 0)).build();
    var problem = VehicleRoutingProblem.Builder.newInstance().addVehicle(vehicle).addJob(a).addJob(b).build();
    var initial = new VehicleRoutingProblemSolution(
        List.of(VehicleRoute.Builder.newInstance(vehicle).addService(a).addService(b).build()), 470);
    var incumbent = new VehicleRoutingProblemSolution(
        List.of(VehicleRoute.Builder.newInstance(vehicle).addService(b).addService(a).build()), 370);
    var candidates = new java.util.ArrayList<>(List.of(incumbent));
    var algorithm = HAGRIDRouterUtils.configureAlgorithm(problem, 2, 1, null, 0);
    var scheduler = new DepartureTimeReScheduler(100);
    scheduler.informAlgorithmStarts(problem, algorithm, List.of(initial));
    scheduler.informIterationStarts(1, problem, List.of(initial));
    scheduler.informAlgorithmEnds(problem, candidates);
    var winner = Solutions.bestOf(candidates);
    assertEquals(20, winner.getCost(), 1e-8);
    assertEquals(45, winner.getRoutes().iterator().next().getDepartureTime());
    assertEquals(0, initial.getRoutes().iterator().next().getDepartureTime());
  }

  @Test
  void rejectsSilentLossAndPrefersACompleteCandidateEvenWhenMoreExpensive() {
    var carrier = CarriersUtils.createCarrier(Id.create("test", Carrier.class));
    var requested = CarrierService.Builder.newInstance(Id.create("parcel", CarrierService.class),
        Id.createLinkId("s")).setCapacityDemand(2).build();
    carrier.getServices().put(requested.getId(), requested);
    var vehicle = VehicleImpl.Builder.newInstance("van").setStartLocation(Location.newInstance("d"))
        .setType(VehicleTypeImpl.Builder.newInstance("truck").addCapacityDimension(0, 10).build())
        .build();
    var job = Service.Builder.newInstance("parcel").setLocation(Location.newInstance("s"))
        .setTimeWindow(TimeWindow.newInstance(0, requested.getServiceStartTimeWindow().getEnd()))
        .addSizeDimension(0, 2).build();
    var route = VehicleRoute.Builder.newInstance(vehicle).addService(job).build();
    var missing = new VehicleRoutingProblemSolution(List.of(), 0);
    var duplicate = new VehicleRoutingProblemSolution(List.of(route, VehicleRoute.copyOf(route)), 1);
    var valid = new VehicleRoutingProblemSolution(List.of(route), 10);

    assertThrows(RoutingSolutions.IncompletePlanException.class,
        () -> RoutingSolutions.completePlan(carrier, List.of(missing, duplicate)));
    var winner = RoutingSolutions.completePlan(carrier, List.of(missing, duplicate, valid));
    assertEquals(1, winner.getScheduledTours().size());
    assertEquals(-10, winner.getJspritScore(), 1e-8);

    // A cached tour must not redirect a current parcel to yesterday's delivery link.
    var moved = CarrierService.Builder.newInstance(requested.getId(), Id.createLinkId("other"))
        .setCapacityDemand(2).build();
    carrier.getServices().put(moved.getId(), moved);
    assertFalse(RoutingSolutions.coversAllJobs(carrier, winner));
  }

  @Test
  void refusesAPlanThatWouldDropAnInfeasibleService() {
    var type = VehicleTypeImpl.Builder.newInstance("van").addCapacityDimension(0, 1).build();
    var truck = VehicleImpl.Builder.newInstance("v").setStartLocation(Location.newInstance(0, 0))
        .setType(type).build();
    var job = Service.Builder.newInstance("too-large").setLocation(Location.newInstance(2, 0))
        .addSizeDimension(0, 2).build();
    var problem = VehicleRoutingProblem.Builder.newInstance().addVehicle(truck).addJob(job).build();
    var algorithm = HAGRIDRouterUtils.configureAlgorithm(problem, 1, 1, null, 0);
    algorithm.setMaxIterations(0);
    var carrier = CarriersUtils.createCarrier(Id.create("test", Carrier.class));
    var requested = CarrierService.Builder.newInstance(Id.create("too-large", CarrierService.class),
        Id.createLinkId("s")).setCapacityDemand(2).build();
    carrier.getServices().put(requested.getId(), requested);
    var candidates = algorithm.searchSolutions();
    var error = assertThrows(RoutingSolutions.IncompletePlanException.class,
        () -> RoutingSolutions.completePlan(carrier, candidates));
    assertTrue(error.getMessage().contains("too-large"));
  }
}
