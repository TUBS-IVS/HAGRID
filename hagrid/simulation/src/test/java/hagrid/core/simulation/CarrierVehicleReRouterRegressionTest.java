package hagrid.core.simulation;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.graphhopper.jsprit.core.problem.Location;
import com.graphhopper.jsprit.core.problem.job.Service;
import com.graphhopper.jsprit.core.problem.solution.route.activity.ServiceActivity;
import com.graphhopper.jsprit.core.problem.vehicle.VehicleImpl;
import com.graphhopper.jsprit.core.problem.vehicle.VehicleTypeImpl;
import org.junit.jupiter.api.Test;

class CarrierVehicleReRouterRegressionTest {
  @Test
  void serviceTimeIsIndependentOfPriorWaitingAndChargedAtServiceRate() {
    var costs = CarrierVehicleReRouter.createVehicleRoutingActivityCosts();
    var location = Location.newInstance(1, 0);
    var type = VehicleTypeImpl.Builder.newInstance("van")
        .setCostPerWaitingTime(10).setCostPerServiceTime(2).build();
    var vehicle = VehicleImpl.Builder.newInstance("v").setType(type).setStartLocation(location).build();
    var stop = ServiceActivity.newInstance(Service.Builder.newInstance("A")
        .setServiceTime(120).setLocation(location).build());
    stop.setTheoreticalEarliestOperationStartTime(30);
    stop.setTheoreticalLatestOperationStartTime(90);
    assertEquals(120, costs.getActivityDuration(stop, 10, null, vehicle));
    stop.setArrTime(10);
    stop.setEndTime(150);
    assertEquals(120, costs.getActivityDuration(stop, 10, null, vehicle));
    assertEquals(440, costs.getActivityCost(stop, 10, null, vehicle));
    assertEquals(240, costs.getActivityCost(stop, 30, null, vehicle));
    assertEquals(290, costs.getActivityCost(stop, 100, null, vehicle));
  }
}
