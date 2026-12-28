package hagrid.core.simulation;

import hagrid.core.WhiteLabelStage;
import hagrid.core.routing.RoutingSolutions;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.matsim.api.core.v01.Id;
import org.matsim.core.controler.events.AfterMobsimEvent;
import org.matsim.core.controler.listener.AfterMobsimListener;
import org.matsim.freight.carriers.Carrier;
import org.matsim.freight.carriers.CarrierService;
import org.matsim.freight.carriers.Carriers;
import org.matsim.freight.carriers.Tour;
import org.matsim.freight.carriers.events.CarrierServiceEndEvent;
import org.matsim.freight.carriers.events.CarrierTourEndEvent;
import org.matsim.freight.carriers.events.CarrierTourStartEvent;
import org.matsim.freight.carriers.events.eventhandler.CarrierServiceEndEventHandler;
import org.matsim.freight.carriers.events.eventhandler.CarrierTourEndEventHandler;
import org.matsim.freight.carriers.events.eventhandler.CarrierTourStartEventHandler;
import org.matsim.vehicles.Vehicle;

/** Reconciles selected plans with observed transfers before an iteration can be scored. */
final class MicroHubTiming
    implements CarrierTourStartEventHandler,
        CarrierTourEndEventHandler,
        CarrierServiceEndEventHandler,
        AfterMobsimListener {
  record Group(String sourceId, String destinationHub, String operator, String waveId) {}

  record Result(
      Group group,
      int parcels,
      int b2b,
      int b2c,
      int feeders,
      int bikes,
      int vans,
      double vanUtilization,
      double feederUtilization,
      double bikeUtilization,
      double lastUnload,
      int handlingSeconds,
      int releaseAt,
      int unloadBy,
      double firstDeparture,
      double handlingCostEur) {}

  private record Trip(Id<Carrier> carrier, Id<Tour> tour) {}

  private record Stop(Id<Carrier> carrier, Id<CarrierService> service) {}

  private record Observation(Id<Vehicle> vehicle, double time) {}

  private final Map<Group, List<Carrier>> groups = new LinkedHashMap<>();
  private final Map<Id<Carrier>, Carrier> monitored = new HashMap<>();

  private record Source(String hub, int offset) {}

  private final Map<Stop, Source> sources = new HashMap<>();
  private final Map<Trip, Observation> starts = new HashMap<>();
  private final Map<Trip, Observation> ends = new HashMap<>();
  private final Map<Stop, Observation> stops = new HashMap<>();
  private String duplicate;

  MicroHubTiming(Carriers carriers) {
    for (var carrier : carriers.getCarriers().values()) {
      var attrs = carrier.getAttributes();
      boolean hubDelivery = attrs.getAttribute("supplyStage") == null
          && attrs.getAttribute("waveId") != null && attrs.getAttribute("destinationHub") != null;
      if (!isFeeder(carrier) && !hubDelivery) {
        continue;
      }
      var group =
          new Group(
              required(carrier, "sourceId", String.class),
              required(carrier, "destinationHub", String.class),
              required(carrier, "operator", String.class),
              required(carrier, "waveId", String.class));
      groups.computeIfAbsent(group, ignored -> new ArrayList<>()).add(carrier);
      monitored.put(carrier.getId(), carrier);
    }
    if (!isActive()) return;
    for (var carrier : carriers.getCarriers().values()) {
      if (isFeeder(carrier)) continue;
      var stage = WhiteLabelStage.of(carrier);
      if (stage != WhiteLabelStage.INBOUND && stage != WhiteLabelStage.TRANSFER) continue;
      for (var service : carrier.getServices().values()) {
        Object hub = service.getAttributes().getAttribute("destinationHub");
        if (groups.keySet().stream().anyMatch(group -> group.sourceId().equals(hub))) {
          var stop = new Stop(carrier.getId(), service.getId());
          sources.put(
              stop,
              new Source(hub.toString(), required(carrier, "serviceDayOffset", Integer.class)));
        }
      }
    }
  }

  static boolean isFeeder(Carrier carrier) {
    return "microhub_feeder".equals(carrier.getAttributes().getAttribute("supplyStage"));
  }

  private static <T> T required(Carrier carrier, String name, Class<T> type) {
    Object value = carrier.getAttributes().getAttribute(name);
    if (!type.isInstance(value) || value.toString().isBlank()) {
      throw new IllegalStateException(carrier.getId() + " invalid " + name + "=" + value);
    }
    return type.cast(value);
  }

  private static int seconds(Carrier carrier, String name) {
    int value = required(carrier, name, Integer.class);
    if (value < 0)
      throw new IllegalStateException(carrier.getId() + " invalid " + name + "=" + value);
    return value;
  }

  static double handlingCost(Carrier carrier) {
    if (!isFeeder(carrier)) return 0;
    double rate = required(carrier, "handlingCostPerParcelEur", Double.class);
    if (!Double.isFinite(rate) || rate < 0) {
      throw new IllegalStateException(carrier.getId() + " invalid handling rate " + rate);
    }
    return rate
        * carrier.getServices().values().stream().mapToInt(CarrierService::getCapacityDemand).sum();
  }

  boolean isActive() {
    return !groups.isEmpty();
  }

  @Override
  public void reset(int iteration) {
    starts.clear();
    ends.clear();
    stops.clear();
    duplicate = null;
  }

  private <K> void record(Map<K, Observation> map, K key, Id<Vehicle> vehicle, double time) {
    var previous = map.putIfAbsent(key, new Observation(vehicle, time));
    if (previous != null)
      duplicate = "duplicate " + key + " at " + previous.time() + " and " + time;
  }

  @Override
  public void handleEvent(CarrierTourStartEvent event) {
    if (monitored.containsKey(event.getCarrierId())) {
      record(
          starts,
          new Trip(event.getCarrierId(), event.getTourId()),
          event.getVehicleId(),
          event.getTime());
    }
  }

  @Override
  public void handleEvent(CarrierTourEndEvent event) {
    if (monitored.containsKey(event.getCarrierId())) {
      record(
          ends,
          new Trip(event.getCarrierId(), event.getTourId()),
          event.getVehicleId(),
          event.getTime());
    }
  }

  @Override
  public void handleEvent(CarrierServiceEndEvent event) {
    var stop = new Stop(event.getCarrierId(), event.getServiceId());
    var carrier = monitored.get(event.getCarrierId());
    if (carrier != null && event.getServiceId().toString().startsWith("recovery_")
        && !carrier.getServices().containsKey(event.getServiceId())) return;
    if (monitored.containsKey(event.getCarrierId()) || sources.containsKey(stop)) {
      record(stops, stop, event.getVehicleId(), event.getTime());
    }
  }

  @Override
  public void notifyAfterMobsim(AfterMobsimEvent event) {
    var output = Path.of(event.getServices().getConfig().controller().getOutputDirectory());
    verifyAndWrite(output, event.getIteration());
  }

  void verifyAndWrite(Path output, int iteration) {
    List<Result> results;
    try {
      results = verify();
    } catch (IllegalStateException failure) {
      RunMetadataWriter.writeTiming(output, iteration, List.of(), failure.getMessage());
      throw failure;
    }
    RunMetadataWriter.writeTiming(output, iteration, results, null);
  }

  List<Result> verify() {
    if (duplicate != null) throw new IllegalStateException(duplicate);
    var available = new HashMap<String, Double>();
    sources.forEach(
        (stop, source) -> {
          var event = observed(stops, stop, source.hub());
          available.merge(source.hub(), event.time() + 86400.0 * source.offset(), Math::max);
        });
    var results = new ArrayList<Result>();
    int tours = 0;
    int services = sources.size();
    for (var entry : groups.entrySet()) {
      var group = entry.getKey();
      var day = new Balance(group, entry.getValue().getFirst());
      for (var carrier : entry.getValue()) {
        var plan = carrier.getSelectedPlan();
        if (plan == null
            || plan.getScheduledTours().isEmpty()
            || !RoutingSolutions.coversAllJobs(carrier, plan)) {
          throw new IllegalStateException(
              group + " missing or incomplete plan for " + carrier.getId());
        }
        day.check(carrier, available.getOrDefault(group.sourceId(), 0.0));
        tours += plan.getScheduledTours().size();
        services += carrier.getServices().size();
      }
      results.add(day.result());
    }
    if (starts.size() != tours || ends.size() != tours || stops.size() != services) {
      throw new IllegalStateException("Unexpected microhub events for " + groups.keySet());
    }
    return results;
  }

  private static <K> Observation observed(Map<K, Observation> map, K key, String context) {
    var event = map.get(key);
    if (event == null || !Double.isFinite(event.time()) || event.vehicle() == null) {
      throw new IllegalStateException(context + " missing or invalid event " + key + " " + event);
    }
    return event;
  }

  private static void between(String context, double time, double lower, double upper) {
    if (!(lower <= time && time <= upper)) {
      throw new IllegalStateException(
          context + " at " + time + " s, expected " + lower + ".." + upper + " s");
    }
  }

  private final class Balance {
    private final Group group;
    private final int handling;
    private final int release;
    private final int unloadBy;
    private final double rate;
    private int feeders;
    private int bikes;
    private int vans;
    private int inbound;
    private int delivered;
    private int inboundB2b;
    private int deliveredB2b;
    private double feederCapacity;
    private double bikeCapacity;
    private double lastUnload;
    private double firstDeparture = Double.POSITIVE_INFINITY;

    Balance(Group group, Carrier first) {
      this.group = group;
      handling = seconds(first, "handlingSeconds");
      release = seconds(first, "releaseAt");
      unloadBy = seconds(first, "unloadBy");
      rate = required(first, "handlingCostPerParcelEur", Double.class);
    }

    void check(Carrier carrier, double available) {
      if (seconds(carrier, "serviceDayOffset") != 0
          || seconds(carrier, "handlingSeconds") != handling
          || seconds(carrier, "releaseAt") != release
          || seconds(carrier, "unloadBy") != unloadBy
          || !Double.isFinite(rate)
          || rate < 0
          || required(carrier, "handlingCostPerParcelEur", Double.class) != rate) {
        throw new IllegalStateException(group + " inconsistent settings on " + carrier.getId());
      }
      boolean feeder = isFeeder(carrier);
      for (var scheduled : carrier.getSelectedPlan().getScheduledTours()) {
        var trip = new Trip(carrier.getId(), scheduled.getTour().getId());
        var vehicle = scheduled.getVehicle();
        double capacity = vehicle.getType().getCapacity().getOther();
        int load = 0;
        int business = 0;
        var start = observed(starts, trip, group.toString());
        var end = observed(ends, trip, group.toString());
        double previous = start.time();
        for (var element : scheduled.getTour().getTourElements()) {
          if (!(element instanceof Tour.ServiceActivity activity)) continue;
          var id = activity.getService().getId();
          var service = carrier.getServices().get(id);
          int parcels = service.getCapacityDemand();
          var detail = group + " " + trip + " service=" + id + " parcels=" + parcels;
          var attrs = service.getAttributes();
          if (!(attrs.getAttribute("b2b") instanceof Integer b2b)
              || !(attrs.getAttribute("b2c") instanceof Integer b2c)
              || b2b < 0
              || b2c < 0
              || parcels <= 0
              || b2b + b2c != parcels) {
            throw new IllegalStateException(detail + " invalid B2B/B2C");
          }
          load += parcels;
          business += b2b;
          var stop = observed(stops, new Stop(carrier.getId(), id), detail);
          if (!start.vehicle().equals(stop.vehicle()) || !start.vehicle().equals(end.vehicle())) {
            throw new IllegalStateException(
                detail + " vehicle mismatch " + start + " " + stop + " " + end);
          }
          between(detail, stop.time(), previous, end.time());
          var window = service.getServiceStartTimeWindow();
          between(
              detail,
              stop.time() - service.getServiceDuration(),
              window.getStart(),
              window.getEnd());
          previous = stop.time();
          if (feeder) {
            between(detail + " unloadBy", stop.time(), start.time(), unloadBy);
            between(
                detail + " releaseAt=" + release, stop.time(), start.time(), release - handling);
            lastUnload = Math.max(lastUnload, stop.time());
          }
        }
        String detail = group + " " + trip + " parcels=" + load;
        if (load == 0 || !(load <= capacity)) {
          throw new IllegalStateException(detail + " capacity=" + capacity);
        }
        double earliest = Math.max(vehicle.getEarliestStartTime(), feeder ? available : release);
        if (feeder) earliest = Math.max(earliest, scheduled.getDeparture());
        double latest = Math.min(vehicle.getLatestEndTime(), seconds(carrier, "returnBy"));
        between(detail + " departure", start.time(), earliest, latest);
        between(detail + " return", end.time(), start.time(), latest);
        if (feeder) {
          feeders++;
          inbound += load;
          inboundB2b += business;
          feederCapacity += capacity;
        } else {
          if ("car".equals(carrier.getAttributes().getAttribute("carrierMode"))) vans++;
          else bikes++;
          delivered += load;
          deliveredB2b += business;
          bikeCapacity += capacity;
          firstDeparture = Math.min(firstDeparture, start.time());
        }
      }
    }

    Result result() {
      if (inbound != delivered || inboundB2b != deliveredB2b || inbound == 0) {
        throw new IllegalStateException(
            group
                + " parcels="
                + inbound
                + "/"
                + delivered
                + " B2B="
                + inboundB2b
                + "/"
                + deliveredB2b);
      }
      return new Result(
          group,
          inbound,
          inboundB2b,
          inbound - inboundB2b,
          feeders,
          bikes,
          vans,
          vans == 0 ? 0 : delivered / bikeCapacity,
          inbound / feederCapacity,
          bikes == 0 ? 0 : delivered / bikeCapacity,
          lastUnload,
          handling,
          release,
          unloadBy,
          firstDeparture,
          rate * inbound);
    }
  }
}
