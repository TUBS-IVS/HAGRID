package hagrid.core.simulation;

import hagrid.core.DeliveryRecovery;
import hagrid.core.Overtime;
import hagrid.core.routing.ModeNetworks;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.network.Link;
import org.matsim.api.core.v01.population.Leg;
import org.matsim.core.mobsim.qsim.QSim;
import org.matsim.core.mobsim.qsim.agents.WithinDayAgentUtils;
import org.matsim.core.population.PopulationUtils;
import org.matsim.core.population.routes.NetworkRoute;
import org.matsim.freight.carriers.Carrier;
import org.matsim.freight.carriers.CarrierService;
import org.matsim.freight.carriers.ScheduledTour;
import org.matsim.freight.carriers.TimeWindow;
import org.matsim.freight.carriers.Tour;
import org.matsim.freight.carriers.controller.CarrierAgentTracker;
import org.matsim.vehicles.Vehicle;

/** Extend the current driver's return leg only. Never change the carrier's next iteration. */
final class ReturnRepair {
  record Miss(String id, Id<Link> link, double attemptedAt, double latest) {}
  record Visit(CarrierService service, String shop, List<String> parcels) {}
  record Trip(Carrier carrier, ScheduledTour scheduled, Id<Vehicle> vehicle, double departure) {
    double shiftEnd(boolean shop) {
      var template = scheduled.getVehicle();
      double limit = Overtime.forCarrier(carrier).returnLimit(template.getType().getId().toString(), shop);
      return Math.min(template.getLatestEndTime(), departure + limit);
    }
  }
  private record Batch(Id<Link> link, String shop, List<Miss> misses) {}

  private final DeliveryRecovery rule;
  private final TourShopPlanner planner;
  private final ModeNetworks networks;
  private final Map<String, Integer> remaining = new HashMap<>();

  ReturnRepair(DeliveryRecovery rule, ModeNetworks networks, TourShopPlanner planner) {
    this.planner = planner;
    this.rule = rule;
    this.networks = networks;
    reset();
  }

  void reset() {
    rule.shops().forEach((name, shop) -> remaining.put(name, shop.capacityParcels()));
  }

  private List<Batch> group(ReturnPaths paths, String mode, List<Miss> misses, double now,
      double maxMetres) {
    var groups = new LinkedHashMap<String, Batch>();
    var choices = new HashMap<Id<Link>, String>();
    double reach = rule.maxShopDistanceM() == null ? maxMetres
        : Math.min(maxMetres, rule.maxShopDistanceM());
    for (var miss : misses) {
      if ("retry".equals(rule.action())) {
        groups.computeIfAbsent(miss.link().toString(),
            k -> new Batch(miss.link(), null, new ArrayList<>())).misses().add(miss);
      } else {
        // Cache misses too. Several parcels can be addressed to one service link.
        if (!choices.containsKey(miss.link())) {
          choices.put(miss.link(),
              paths.nearestShop(miss.link(), rule.shops(), remaining, now, reach));
        }
        String name = choices.get(miss.link());
        if (name == null) continue;
        var target = Id.createLinkId(rule.shops().get(name).links().get(mode));
        var batch = groups.computeIfAbsent(name, k -> new Batch(target, name, new ArrayList<>()));
        if (batch.misses().size() < remaining.get(name)) batch.misses().add(miss);
      }
    }
    return List.copyOf(groups.values());
  }

  private List<Batch> planned(String mode, List<String> choices, List<Miss> misses) {
    var batches = new ArrayList<Batch>();
    for (String id : choices) {
      boolean fallback = !batches.isEmpty();
      var eligible = misses.stream()
          .filter(m -> planner.eligible(m.id(), id, fallback) != null).toList();
      var link = Id.createLinkId(rule.shops().get(id).links().get(mode));
      batches.add(new Batch(link, id, eligible));
    }
    return batches;
  }

  private record Handover(Batch batch, double seconds, double deadline) {}

  private Handover handover(Batch candidate, boolean fallback, List<Visit> visits,
      double deadline, double directReturn, double shiftEnd) {
    if (planner == null) return new Handover(candidate, rule.serviceSeconds(), deadline);
    var selected = new ArrayList<Miss>();
    String id = candidate.shop();
    for (var miss : candidate.misses()) {
      if (visits.isEmpty() || !visits.getFirst().parcels().contains(miss.id())) selected.add(miss);
    }
    int capacity = remaining.get(id);
    // A replacement for a skipped primary is the first actual stop. Only an extra stop
    // needs a minimum load. Recheck mixed contracts after removing ineligible parcels.
    if (!visits.isEmpty()) {
      int available;
      do {
        available = selected.size();
        int count = Math.min(capacity, available);
        selected.removeIf(m -> planner.eligible(m.id(), id, fallback).minAdditionalParcels() > count);
      } while (available != selected.size());
    }
    if (selected.isEmpty() || capacity == 0) return null;
    if (selected.size() > capacity) selected.subList(capacity, selected.size()).clear();
    int fixed = 0;
    double handling = 0;
    for (var miss : selected) {
      var contract = planner.eligible(miss.id(), id, fallback);
      fixed = Math.max(fixed, contract.serviceSeconds());
      handling += contract.secondsPerParcel();
      deadline = Math.min(deadline, Math.min(directReturn + contract.maxDetourSeconds(),
          shiftEnd - contract.reserveSeconds()));
    }
    return new Handover(new Batch(candidate.link(), id, selected), fixed + handling, deadline);
  }

  List<Visit> extend(Trip trip, List<Miss> misses, List<String> choices, QSim qsim, double now,
      CarrierAgentTracker tracker) {
    var driver = Id.createPersonId(trip.vehicle().toString());
    var agent = qsim.getAgents().get(driver);
    if (agent == null) throw new IllegalStateException("Missing delivery driver " + driver);
    var original = trip.scheduled();
    var tour = original.getTour();
    var elements = tour.getTourElements();
    int index = WithinDayAgentUtils.getCurrentPlanElementIndex(agent);
    if (index != elements.size() - 1) {
      throw new IllegalStateException("Expected final service of " + driver + " at " + index);
    }
    var mode = ModeNetworks.modeOf(trip.carrier());
    double speed = original.getVehicle().getType().getMaximumVelocity();
    var paths = new ReturnPaths(networks.forMode(mode).network(), mode, speed);
    var origin = ((Tour.ServiceActivity) elements.get(index - 1)).getLocation();
    var depot = tour.getEndLinkId();
    var back = (Tour.Leg) elements.getLast();
    double depart = Math.max(now, agent.getActivityEndTime());
    double shiftEnd = trip.shiftEnd("shop".equals(rule.action()));
    double directReturn = depart + back.getExpectedTransportTime();
    double deadline = Math.min(shiftEnd, directReturn + rule.maxDetourSeconds());
    double maxDistance = trip.carrier().getAttributes().getAttribute("maxTourM") instanceof Number m
        ? m.doubleValue() : Double.POSITIVE_INFINITY;
    double travelled = 0;
    for (int i = 0; i < index; i += 2) {
      var leg = (Tour.Leg) elements.get(i);
      travelled += paths.length((NetworkRoute) leg.getRoute());
    }
    var visits = new ArrayList<Visit>();
    var legs = new ArrayList<ReturnPaths.Path>();
    ReturnPaths.Path home = null;
    if (planner == null && deadline - depart < rule.serviceSeconds()) return List.of();
    var batches = planner == null
        ? group(paths, mode, misses, depart, Math.min(maxDistance, speed * (deadline - depart)))
        : planned(mode, choices, misses);
    for (int b = 0; b < batches.size() && visits.size() < rule.maxStops(); b++) {
      var handover = handover(batches.get(b), b > 0, visits, deadline, directReturn, shiftEnd);
      if (handover == null || depart + handover.seconds() >= handover.deadline()) continue;
      var batch = handover.batch();
      boolean retry = batch.shop() == null;
      var out = paths.route(origin, batch.link(), handover.deadline() - depart, retry);
      if (out == null) continue;
      double arrival = depart + out.seconds();
      var shop = retry ? null : rule.shops().get(batch.shop());
      double open = retry
          ? batch.misses().stream().mapToDouble(Miss::attemptedAt).max().orElseThrow()
              + rule.retryDelaySeconds()
          : shop.opensAt();
      double latest = retry
          ? batch.misses().stream().mapToDouble(Miss::latest).min().orElseThrow()
          : shop.closesAt() - handover.seconds();
      // Include any waiting in this stop so it also consumes driver time in QSim.
      double start = Math.max(open, arrival);
      if (start > latest) continue;
      double finish = start + handover.seconds();
      if (finish >= handover.deadline()) continue;
      var returning = paths.route(batch.link(), depot, handover.deadline() - finish, false);
      if (returning == null || travelled + out.metres() + returning.metres() > maxDistance) continue;

      var id = Id.create("recovery_" + tour.getId() + "_" + visits.size(), CarrierService.class);
      if (trip.carrier().getServices().containsKey(id)) {
        throw new IllegalArgumentException("Reserved recovery service ID " + id);
      }
      var service = CarrierService.Builder.newInstance(id, batch.link())
          .setCapacityDemand(batch.misses().size())
          .setServiceDuration(finish - arrival)
          .setServiceStartingTimeWindow(TimeWindow.newInstance(0, latest))
          .build();
      if (!retry) remaining.merge(batch.shop(), -batch.misses().size(), Integer::sum);
      visits.add(new Visit(service, batch.shop(), batch.misses().stream().map(Miss::id).toList()));
      deadline = handover.deadline();
      legs.add(out);
      travelled += out.metres();
      depart = finish;
      origin = batch.link();
      home = returning;
    }
    if (visits.isEmpty()) return List.of();

    legs.add(home);
    var plan = WithinDayAgentUtils.getModifiablePlan(agent).getPlanElements();
    var end = plan.getLast();
    var oldLeg = (Leg) plan.get(index + 1);
    var vehicle = ((NetworkRoute) oldLeg.getRoute()).getVehicleId();
    var builder = Tour.Builder.newInstance(tour.getId());
    builder.scheduleStart(tour.getStartLinkId(), tour.getStart().getTimeWindow());
    for (int i = 0; i < index; i += 2) {
      builder.addLeg((Tour.Leg) elements.get(i));
      builder.scheduleService(((Tour.ServiceActivity) elements.get(i + 1)).getService());
    }
    var tail = new ArrayList<org.matsim.api.core.v01.population.PlanElement>();
    double time = Math.max(now, agent.getActivityEndTime());
    for (int i = 0; i < legs.size(); i++) {
      var path = legs.get(i);
      path.route().setVehicleId(vehicle);
      builder.addLeg(builder.createLeg(path.route(), time, path.seconds()));
      var leg = PopulationUtils.createLeg(mode);
      leg.setRoute(path.route());
      leg.setTravelTime(path.seconds());
      leg.setDepartureTime(time);
      tail.add(leg);
      time += path.seconds();
      if (i < visits.size()) {
        var stop = visits.get(i).service();
        builder.scheduleService(stop);
        var act = PopulationUtils.createActivityFromLinkId("service", stop.getServiceLinkId());
        act.setMaximumDuration(stop.getServiceDuration());
        tail.add(act);
        time += stop.getServiceDuration();
      }
    }
    builder.scheduleEnd(depot, tour.getEnd().getTimeWindow());
    var revised = ScheduledTour.newInstance(builder.build(), original.getVehicle(), original.getDeparture());
    tracker.extendReturnLeg(driver, original, revised);
    plan.subList(index + 1, plan.size()).clear();
    plan.addAll(tail);
    plan.add(end);
    WithinDayAgentUtils.resetCaches(agent);
    return visits;
  }
}
