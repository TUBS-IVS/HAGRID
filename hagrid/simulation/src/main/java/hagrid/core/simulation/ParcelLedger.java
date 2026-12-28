package hagrid.core.simulation;

import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.ObjectMapper;
import hagrid.core.DeliveryRecovery;
import hagrid.core.routing.ModeNetworks;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.zip.GZIPOutputStream;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.Scenario;
import org.matsim.core.controler.events.AfterMobsimEvent;
import org.matsim.core.controler.listener.AfterMobsimListener;
import org.matsim.core.mobsim.framework.events.MobsimBeforeSimStepEvent;
import org.matsim.core.mobsim.framework.listeners.MobsimBeforeSimStepListener;
import org.matsim.core.mobsim.qsim.QSim;
import org.matsim.freight.carriers.Carrier;
import org.matsim.freight.carriers.CarrierService;
import org.matsim.freight.carriers.Carriers;
import org.matsim.freight.carriers.CarriersUtils;
import org.matsim.freight.carriers.Tour;
import org.matsim.freight.carriers.controller.CarrierAgentTracker;
import org.matsim.freight.carriers.events.CarrierServiceEndEvent;
import org.matsim.freight.carriers.events.CarrierServiceStartEvent;
import org.matsim.freight.carriers.events.CarrierTourEndEvent;
import org.matsim.freight.carriers.events.CarrierTourStartEvent;
import org.matsim.freight.carriers.events.eventhandler.CarrierServiceEndEventHandler;
import org.matsim.freight.carriers.events.eventhandler.CarrierServiceStartEventHandler;
import org.matsim.freight.carriers.events.eventhandler.CarrierTourEndEventHandler;
import org.matsim.freight.carriers.events.eventhandler.CarrierTourStartEventHandler;
import org.matsim.vehicles.Vehicle;

/** Reconcile Step A parcel identities with actual service completions on every iteration. */
final class ParcelLedger implements CarrierServiceStartEventHandler, CarrierServiceEndEventHandler,
    CarrierTourStartEventHandler, CarrierTourEndEventHandler, MobsimBeforeSimStepListener,
    AfterMobsimListener {
  private static final ObjectMapper JSON = new ObjectMapper();
  private record Key(Id<Carrier> carrier, Id<CarrierService> service) {}
  private record Observed(Id<Vehicle> vehicle, double seconds) {}
  private record Pending(ReturnRepair.Trip trip, List<ReturnRepair.Miss> misses,
      List<String> shops) {}

  private final Carriers carriers;
  private final DeliveryRecovery rule;
  private final ReturnRepair repair;
  private final TourShopPlanner planner;
  private final Map<Key, List<String>> plannedShops = new HashMap<>();
  private final Map<Key, List<String>> deliveryIds = new HashMap<>();
  private final Map<String, Boolean> absent = new HashMap<>();
  private final Map<Key, Observed> observed = new HashMap<>();
  private final Map<Key, ReturnRepair.Visit> visits = new HashMap<>();
  private final Map<Id<Vehicle>, Double> departures = new HashMap<>();
  private final Map<Id<Vehicle>, Observed> returned = new HashMap<>();
  private final Map<Key, org.matsim.freight.carriers.ScheduledTour> lastStops = new HashMap<>();
  private final Map<Id<Vehicle>, Pending> pending = new TreeMap<>();
  private final int expected;
  private int attempted;
  @com.google.inject.Inject private com.google.inject.Provider<CarrierAgentTracker> tracker;

  static void attach(Scenario scenario, Path run) throws IOException {
    var manifest = run.resolve("scenario.json");
    if (!Files.isRegularFile(manifest)) return;
    var doc = JSON.readTree(manifest.toFile());
    if (!doc.path("parcelLedger").asBoolean()) return;
    var policy = doc.has("recovery")
        ? JSON.treeToValue(doc.get("recovery"), DeliveryRecovery.class) : null;
    scenario.addScenarioElement("parcelLedger", new ParcelLedger(scenario,
        run.resolve("summary/microhub-allocation.json"), policy));
  }

  ParcelLedger(Scenario scenario, Path allocation, DeliveryRecovery policy) throws IOException {
    carriers = CarriersUtils.getCarriers(scenario);
    rule = policy;
    planner = policy != null && policy.providerRules() != null ? new TourShopPlanner(policy) : null;
    repair = policy == null ? null : new ReturnRepair(policy, ModeNetworks.from(scenario), planner);
    var ids = new HashMap<String, String>();
    try (var parser = JSON.createParser(allocation.toFile())) {
      if (parser.nextToken() != JsonToken.START_OBJECT) throw new IOException("Missing allocation");
      Long seed = null;
      while (parser.nextToken() == JsonToken.FIELD_NAME) {
        String field = parser.currentName();
        parser.nextToken();
        if ("comparisonSeed".equals(field) && parser.hasToken(JsonToken.VALUE_NUMBER_INT)) {
          seed = parser.getLongValue();
        }
        if (!"parcels".equals(field)) {
          parser.skipChildren();
          continue;
        }
        if (!parser.isExpectedStartArrayToken()) throw new IOException("Missing parcels");
        while (parser.nextToken() == JsonToken.START_OBJECT) {
          com.fasterxml.jackson.databind.JsonNode p = JSON.readTree(parser);
          String id = p.path("id").asText();
          String link = p.path("customerLink").asText("");
          if (id.isBlank() || link.isBlank() || ids.putIfAbsent(id, link) != null) {
            throw new IOException("Invalid parcel or missing customer link for " + id);
          }
          if (policy != null && p.path("home").asBoolean()
              && "B2C".equals(p.path("segment").asText())) {
            String address = p.path("originalStop").asText();
            if (seed == null || address.isBlank()) throw new IOException("Missing seed or original stop");
            String provider = p.path("provider").asText("");
            if (planner != null) planner.add(id, provider, address);
            if (policy.absent(seed, address, provider)) {
              absent.put(id, "retry".equals(policy.action()) && policy.absent(seed, address, true));
            }
          }
        }
        if (!parser.hasToken(JsonToken.END_ARRAY)) throw new IOException("Invalid parcel list");
      }
    }
    expected = ids.size();
    for (var carrier : carriers.getCarriers().values()) {
      if (!delivery(carrier)) continue;
      for (var job : carrier.getServices().values()) {
        var parcelIds = parcels(job);
        if (planner != null) deliveryIds.put(new Key(carrier.getId(), job.getId()), parcelIds);
        for (String id : parcelIds) {
          if (!job.getServiceLinkId().toString().equals(ids.remove(id))) {
            throw new IOException("Wrong destination, unexpected or duplicate parcel " + id);
          }
        }
      }
    }
    if (!ids.isEmpty() || expected == 0) throw new IOException("Missing final services: " + ids.size());
  }

  private static boolean delivery(Carrier carrier) {
    return "delivery".equals(carrier.getAttributes().getAttribute("carrierType"));
  }

  private static List<String> parcels(CarrierService service) {
    try {
      Object data = service.getAttributes().getAttribute("parcelIds");
      if (!(data instanceof String text)) throw new IOException("Missing parcelIds " + service.getId());
      var result = List.of(JSON.readValue(text, String[].class));
      if (result.size() != service.getCapacityDemand()) throw new IOException("Parcel count mismatch");
      return result;
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  @Override
  public void reset(int iteration) {
    departures.clear();
    observed.clear();
    returned.clear();
    lastStops.clear();
    plannedShops.clear();
    pending.clear();
    visits.clear();
    attempted = 0;
    if (repair == null) return;
    repair.reset();
    for (var carrier : carriers.getCarriers().values()) {
      if (!delivery(carrier) || carrier.getSelectedPlan() == null) continue;
      for (var scheduled : carrier.getSelectedPlan().getScheduledTours()) {
        var elements = scheduled.getTour().getTourElements();
        if (elements.size() < 3) continue;
        var last = (Tour.ServiceActivity) elements.get(elements.size() - 2);
        var key = new Key(carrier.getId(), last.getService().getId());
        lastStops.put(key, scheduled);
        if (planner != null) {
          var ids = new ArrayList<String>();
          for (var element : elements) {
            if (element instanceof Tour.ServiceActivity service) {
              ids.addAll(deliveryIds.get(new Key(carrier.getId(), service.getService().getId())));
            }
          }
          plannedShops.put(key, planner.choose(ModeNetworks.modeOf(carrier), ids));
        }
      }
    }
  }

  @Override
  public void handleEvent(CarrierTourStartEvent event) {
    if (repair != null) departures.put(event.getVehicleId(), event.getTime());
  }

  @Override
  public void handleEvent(CarrierServiceStartEvent event) {
    if (repair == null) return;
    var key = new Key(event.getCarrierId(), event.getServiceId());
    var scheduled = lastStops.get(key);
    if (scheduled == null) return;
    var carrier = carriers.getCarriers().get(key.carrier());
    var misses = new ArrayList<ReturnRepair.Miss>();
    for (var element : scheduled.getTour().getTourElements()) {
      if (!(element instanceof Tour.ServiceActivity act)) continue;
      // Replanning creates service copies without user attributes. Read the canonical job.
      var service = carrier.getServices().get(act.getService().getId());
      var k = new Key(key.carrier(), service.getId());
      var earlier = observed.get(k);
      if (!k.equals(key) && (earlier == null || !earlier.vehicle().equals(event.getVehicleId()))) {
        throw new IllegalStateException("Missing preceding delivery " + k);
      }
      double time = earlier == null ? event.getTime() : earlier.seconds();
      for (var id : planner == null ? parcels(service) : deliveryIds.get(k)) {
        if (absent.containsKey(id)) {
          misses.add(new ReturnRepair.Miss(id, act.getLocation(), time,
              service.getServiceStartTimeWindow().getEnd()));
        }
      }
    }
    if (!misses.isEmpty()) {
      Double departure = departures.get(event.getVehicleId());
      if (departure == null) throw new IllegalStateException("Missing tour start for " + event.getVehicleId());
      var trip = new ReturnRepair.Trip(carrier, scheduled, event.getVehicleId(), departure);
      pending.put(event.getVehicleId(), new Pending(trip, misses, plannedShops.get(key)));
    }
  }

  @Override
  public void notifyMobsimBeforeSimStep(MobsimBeforeSimStepEvent event) {
    if (pending.isEmpty()) return;
    var qsim = (QSim) event.getQueueSimulation();
    for (var item : pending.values()) {
      var trip = item.trip();
      var added = repair.extend(trip, item.misses(), item.shops(), qsim,
          event.getSimulationTime(), tracker.get());
      for (var visit : added) {
        var key = new Key(trip.carrier().getId(), visit.service().getId());
        if (visits.putIfAbsent(key, visit) != null) throw new IllegalStateException("Duplicate " + key);
      }
    }
    pending.clear();
  }

  @Override
  public void handleEvent(CarrierServiceEndEvent event) {
    var key = new Key(event.getCarrierId(), event.getServiceId());
    if (observed.putIfAbsent(key, new Observed(event.getVehicleId(), event.getTime())) != null) {
      throw new IllegalStateException("Duplicate service event " + key);
    }
  }

  @Override
  public void handleEvent(CarrierTourEndEvent event) {
    departures.remove(event.getVehicleId());
    returned.put(event.getVehicleId(), new Observed(event.getVehicleId(), event.getTime()));
  }

  @Override
  public void notifyAfterMobsim(AfterMobsimEvent event) {
    var out = Path.of(event.getServices().getConfig().controller().getOutputDirectory());
    boolean last = event.getIteration() == event.getServices().getConfig().controller().getLastIteration();
    var failed = new HashMap<String, Id<Vehicle>>();
    int shop = 0;
    int retry = 0;
    int jobs = 0;
    try (var stream = last ? new GZIPOutputStream(
        Files.newOutputStream(out.resolve("parcel-events.jsonl.gz"))) : null) {
      for (var carrier : carriers.getCarriers().values()) {
        String phase = delivery(carrier) ? "delivery"
            : String.valueOf(carrier.getAttributes().getAttribute("supplyStage"));
        var offset = carrier.getAttributes().getAttribute("serviceDayOffset");
        for (var service : carrier.getServices().values()) {
          var key = new Key(carrier.getId(), service.getId());
          var seen = require(key);
          jobs++;
          if (delivery(carrier)) attempted += service.getCapacityDemand();
          if (!last && (repair == null || !delivery(carrier))) continue;
          var ids = planner != null && delivery(carrier) ? deliveryIds.get(key) : parcels(service);
          if (delivery(carrier)) {
            for (var id : ids) if (absent.containsKey(id)) failed.put(id, seen.vehicle());
          }
          if (last) write(stream, phase, key, seen, service, ids,
              delivery(carrier) ? ids.stream().filter(absent::containsKey).toList() : List.of(),
              offset instanceof Number n ? n.intValue() : 0, "");
        }
      }
      if (attempted != expected || failed.size() != absent.size()
          || jobs + visits.size() != observed.size() || !pending.isEmpty()) {
        throw new IllegalStateException("Incomplete delivery events in iteration " + event.getIteration());
      }
      var handled = new HashSet<String>();
      for (var entry : visits.entrySet()) {
        var seen = require(entry.getKey());
        var visit = entry.getValue();
        boolean atShop = visit.shop() != null;
        var undelivered = new ArrayList<String>();
        for (var id : visit.parcels()) {
          if (!seen.vehicle().equals(failed.get(id)) || !handled.add(id)) {
            throw new IllegalStateException("Invalid follow-up for " + id);
          }
          if (atShop && seen.seconds() <= rule.shops().get(visit.shop()).closesAt()) {
            shop++;
          } else if (!atShop && !absent.get(id)
              && seen.seconds() - rule.serviceSeconds() <= visit.service().getServiceStartTimeWindow().getEnd()) {
            retry++;
          } else {
            undelivered.add(id);
            continue;
          }
          failed.remove(id);
        }
        if (last) write(stream, rule.action(), entry.getKey(), seen, visit.service(),
            visit.parcels(), undelivered, 0, atShop ? visit.shop() : "");
      }
      if (last) {
        for (var entry : failed.entrySet()) {
          var back = returned.get(entry.getValue());
          stream.write(JSON.writeValueAsBytes(Map.of("phase", "returned", "vehicle",
              back.vehicle().toString(), "seconds", back.seconds(), "parcelIds", List.of(entry.getKey()))));
          stream.write('\n');
        }
        if (planner != null) {
          var byDriver = new TreeMap<String, List<String>>();
          plannedShops.forEach((key, choices) -> {
            String driver = require(key).vehicle().toString();
            if (byDriver.putIfAbsent(driver, choices) != null) {
              throw new IllegalStateException("Duplicate driver " + driver);
            }
          });
          JSON.writeValue(out.resolve("shop-plans.json").toFile(), byDriver);
        }
        JSON.writeValue(out.resolve("parcel-outcomes.json").toFile(), Map.of(
            "iteration", event.getIteration(), "parcels", expected,
            "firstDelivered", expected - absent.size(), "retryDelivered", retry,
            "shopDelivered", shop, "returned", failed.size(), "extraStops", visits.size(),
            "policy", rule == null ? "disabled" : rule.action()));
      }
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private Observed require(Key key) {
    var seen = observed.get(key);
    if (seen == null || !returned.containsKey(seen.vehicle())
        || returned.get(seen.vehicle()).seconds() < seen.seconds()) {
      throw new IllegalStateException("Missing service or vehicle return " + key);
    }
    return seen;
  }

  private static void write(GZIPOutputStream stream, String phase, Key key, Observed observation,
      CarrierService service, List<String> ids, List<String> failed, int offset, String shop)
      throws IOException {
    stream.write(JSON.writeValueAsBytes(Map.of(
        "phase", phase, "carrier", key.carrier().toString(), "service", key.service().toString(),
        "link", service.getServiceLinkId().toString(), "vehicle", observation.vehicle().toString(),
        "seconds", observation.seconds() + offset * 86400.0, "parcelIds", ids,
        "failed", failed, "shop", shop)));
    stream.write('\n');
  }
}
