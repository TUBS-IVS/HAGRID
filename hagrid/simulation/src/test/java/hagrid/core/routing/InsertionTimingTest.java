package hagrid.core.routing;

import static com.graphhopper.jsprit.core.problem.constraint.HardActivityConstraint.ConstraintsStatus.FULFILLED;
import static org.junit.jupiter.api.Assertions.assertEquals;

import com.graphhopper.jsprit.core.algorithm.state.StateManager;
import com.graphhopper.jsprit.core.problem.Location;
import com.graphhopper.jsprit.core.problem.VehicleRoutingProblem;
import com.graphhopper.jsprit.core.problem.driver.Driver;
import com.graphhopper.jsprit.core.problem.job.Service;
import com.graphhopper.jsprit.core.problem.misc.JobInsertionContext;
import com.graphhopper.jsprit.core.problem.solution.route.VehicleRoute;
import com.graphhopper.jsprit.core.problem.solution.route.activity.ServiceActivity;
import com.graphhopper.jsprit.core.problem.solution.route.activity.TimeWindow;
import com.graphhopper.jsprit.core.problem.vehicle.Vehicle;
import com.graphhopper.jsprit.core.problem.vehicle.VehicleImpl;
import com.graphhopper.jsprit.core.util.CrowFlyCosts;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class InsertionTimingTest {
  private static final Location DEPOT = Location.newInstance("depot");
  private static final Location STOP = Location.newInstance("stop");
  private final Vehicle van = VehicleImpl.Builder.newInstance("v").setStartLocation(DEPOT)
      .setLatestArrival(40000).build();
  private final Service job = Service.Builder.newInstance("service").setLocation(STOP)
      .setServiceTime(25000).setTimeWindow(TimeWindow.newInstance(3600, 3600)).build();
  private final VehicleRoute route = VehicleRoute.Builder.newInstance(van).build();
  private final JobInsertionContext context =
      new JobInsertionContext(route, job, van, route.getDriver(), 0);
  private final ServiceActivity stop = ServiceActivity.newInstance(job);

  InsertionTimingTest() {
    stop.setTheoreticalEarliestOperationStartTime(3600);
    stop.setTheoreticalLatestOperationStartTime(3600);
  }

  private StateManager states(CrowFlyCosts costs) {
    return new StateManager(VehicleRoutingProblem.Builder.newInstance().addJob(job)
        .addVehicle(van).setRoutingCost(costs).build());
  }

  @Test
  void checksTheReturnLegOncePerInsertion() {
    var calls = new AtomicInteger();
    var costs = new CrowFlyCosts(null) {
      @Override
      public double getTransportTime(Location a, Location b, double time, Driver d, Vehicle v) {
        if (a == STOP && b == DEPOT) calls.incrementAndGet();
        return a == b ? 0 : 10;
      }
    };
    var constraint = new TimeWindowConstraintWithDriverTime(states(costs), costs, 25200);
    assertEquals(FULFILLED, constraint.fulfilled(context, route.getStart(), stop, route.getEnd(), 0));
    assertEquals(1, calls.get());
  }

  @ParameterizedTest
  @CsvSource({"30,300,false", "300,30,true", "30,30,true", "300,300,false"})
  void shiftStartsAtTheLatestFeasibleDeparture(double early, double late, boolean feasible) {
    var costs = new CrowFlyCosts(null) {
      @Override
      public double getTransportTime(Location a, Location b, double time, Driver d, Vehicle v) {
        if (a == b) return 0;
        if (b == DEPOT) return 10;
        return time < 1800 ? early : late;
      }

      @Override
      public double getBackwardTransportTime(Location a, Location b, double time, Driver d, Vehicle v) {
        return getTransportTime(a, b, time, d, v);
      }
    };
    var max = new MaxRouteDurationConstraint(25200, states(costs), costs);
    var windows = new TimeWindowConstraintWithDriverTime(states(costs), costs, 25200);
    assertEquals(feasible, max.fulfilled(context, route.getStart(), stop, route.getEnd(), 0) == FULFILLED);
    assertEquals(feasible, windows.fulfilled(context, route.getStart(), stop, route.getEnd(), 0) == FULFILLED);
  }
}
