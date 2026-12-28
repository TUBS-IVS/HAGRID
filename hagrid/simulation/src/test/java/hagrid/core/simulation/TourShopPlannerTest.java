package hagrid.core.simulation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import hagrid.core.DeliveryRecovery;
import java.util.List;
import org.junit.jupiter.api.Test;

class TourShopPlannerTest {
  private static final String CONFIG = """
      {
        "action":"shop","absenceProbability":0.1,"retryAbsenceProbability":0,
        "maxStops":2,"maxDetourSeconds":900,"retryDelaySeconds":0,"serviceSeconds":120,
        "shops":{
          "a":{"links":{"car":"1"},"opensAt":0,"closesAt":60000,"capacityParcels":2,
               "walkingMetres":{"1":200,"2":300,"3":301}},
          "b":{"links":{"car":"2"},"opensAt":0,"closesAt":60000,"capacityParcels":20,
               "walkingMetres":{"1":10,"2":40}},
          "c":{"links":{"car":"3"},"opensAt":0,"closesAt":60000,"capacityParcels":10,
               "walkingMetres":{"3":300}}
        },
        "providerRules":{
          "dhl":{"shops":["a","b","c"],"allowFallback":true,"minAdditionalParcels":3,
                 "maxShopDistanceM":300,"maxDetourSeconds":900,"reserveSeconds":600,
                 "serviceSeconds":120,"secondsPerParcel":10},
          "ups":{"shops":["a"],"allowFallback":false,"minAdditionalParcels":1,
                 "maxShopDistanceM":300,"maxDetourSeconds":800,"reserveSeconds":500,
                 "serviceSeconds":100,"secondsPerParcel":15,"absenceProbability":1}
        }
      }
      """;

  private static DeliveryRecovery rule(String text) throws Exception {
    return new ObjectMapper().readValue(text, DeliveryRecovery.class);
  }

  @Test
  void selectsBeforeFailuresByDistinctAddressAndThenDistance() throws Exception {
    var planner = new TourShopPlanner(rule(CONFIG));
    planner.add("one", "dhl", "1");
    planner.add("two", "dhl", "2");
    for (int i = 0; i < 4; i++) planner.add("three" + i, "dhl", "3");
    planner.add("other", "ups", "1");
    planner.add("unknown", "gls", "1");
    var all = List.of("one", "two", "three0", "three1", "three2", "three3", "unknown");
    assertEquals(List.of("b", "c"), planner.choose("car", all));
    assertEquals(List.of("b", "c"), planner.choose("car", all.reversed()));
    assertEquals(List.of(), planner.choose("cargobike", all));
    assertEquals(List.of("a"), planner.choose("car", List.of("other")));
    assertEquals(List.of(), planner.choose("car", List.of("unknown")));
    assertEquals(List.of("c"), planner.choose("car", List.of("three0")));
    assertEquals(List.of("a", "b"), planner.choose("car", List.of("one", "other", "two")));
  }

  @Test
  void validatesContractsAndUsesTheSameAddressDraw() throws Exception {
    assertThrows(JsonProcessingException.class,
        () -> rule(CONFIG.replace("[\"a\"]", "[\"missing\"]")));
    assertThrows(JsonProcessingException.class,
        () -> rule(CONFIG.replace("\"secondsPerParcel\":10", "\"secondsPerParcel\":-1")));
    var policy = rule(CONFIG);
    assertTrue(policy.absent(42, "1", "ups"));
    assertEquals(policy.absent(42, "1", false), policy.absent(42, "1", "dhl"));
    assertEquals(policy.absent(42, "1", false), policy.absent(42, "1", "gls"));
    assertEquals(policy, rule(new ObjectMapper().writeValueAsString(policy)));
  }
}
