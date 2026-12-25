package hagrid.hannover.demand;

import org.matsim.freight.carriers.Carrier;

/** Profiled stops are charged once per visit, including after spatial merging. */
final class BikeLoad {
  private BikeLoad() {}

  static double duration(Carrier carrier, int count, double fallback) {
    var attrs = carrier.getAttributes();
    if (!(attrs.getAttribute("serviceSecondsPerStop") instanceof Number stop)) return fallback;
    var parcel = (Number) attrs.getAttribute("serviceSecondsPerParcel");
    return stop.doubleValue() + count * parcel.doubleValue();
  }
}
