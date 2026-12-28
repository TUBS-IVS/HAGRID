package hagrid.core.simulation;

import hagrid.core.Overtime;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.events.Event;
import org.matsim.api.core.v01.events.LinkEnterEvent;
import org.matsim.api.core.v01.events.VehicleEntersTrafficEvent;
import org.matsim.api.core.v01.events.VehicleLeavesTrafficEvent;
import org.matsim.api.core.v01.network.Link;
import org.matsim.api.core.v01.network.Network;
import org.matsim.api.core.v01.population.Activity;
import org.matsim.api.core.v01.population.Leg;
import org.matsim.core.population.routes.NetworkRoute;
import org.matsim.core.scoring.ScoringFunction;
import org.matsim.core.scoring.SumScoringFunction;
import org.matsim.freight.carriers.Carrier;
import org.matsim.freight.carriers.CarrierPlan;
import org.matsim.freight.carriers.CarrierVehicle;
import org.matsim.freight.carriers.TimeWindow;
import org.matsim.freight.carriers.controller.CarrierScoringFunctionFactory;
import org.matsim.freight.carriers.controller.FreightActivity;
import org.matsim.freight.carriers.jsprit.VehicleTypeDependentRoadPricingCalculator;
import org.matsim.vehicles.Vehicle;


import org.matsim.freight.carriers.events.AbstractCarrierEvent;
import org.matsim.freight.carriers.events.CarrierServiceStartEvent;
import org.matsim.freight.carriers.events.CarrierShipmentDeliveryStartEvent;
import org.matsim.freight.carriers.events.CarrierShipmentPickupStartEvent;
import org.matsim.freight.carriers.events.CarrierTourEndEvent;
import org.matsim.freight.carriers.events.CarrierTourStartEvent;
import java.util.HashMap;
import java.util.Map;
import java.util.HashSet;
import java.util.Set;

/**
 * Defines carrier scoring function (factory).
 * <p>
 * The score is a MATSim utility value used for replanning (including soft penalties
 * like U-turn costs). The <b>actual monetary costs</b> (fix, distance, time, overtime,
 * time-window penalties) are tracked separately via {@link CarrierCostTracker} and
 * written to the carrier's attributes at the end of each iteration for analysis.
 *
 * @author stefan / HAGRID Team
 */
public class ScoringFunctions implements CarrierScoringFunctionFactory{

    private static final Logger LOGGER = LogManager.getLogger(ScoringFunctions.class);

    // =========================================================================
    //  CarrierCostTracker — tracks real monetary costs separately from score
    // =========================================================================

    /**
     * Accumulates the actual monetary cost components of a carrier's plan.
     * <p>
     * All scoring components write their cost contributions here. At the end of
     * scoring, {@link CostAttributeWriter} persists these values as carrier
     * attributes so they can be read for analysis without confusing them with
     * the MATSim utility score (which also contains soft penalties).
     * <p>
     * All values are stored as <b>positive</b> numbers (€ or cost units).
     */
    public static class CarrierCostTracker {
        /** Vehicle fixed costs (per vehicle employed). */
        double fixCosts = 0.0;
        /** Distance-dependent costs (€/m × distance). */
        double distanceCosts = 0.0;
        /** Time-dependent costs (€/s × travel time). */
        double timeCosts = 0.0;
        /** Activity/service handling time costs. */
        double activityCosts = 0.0;
        double handlingCosts = 0.0;
        /** Penalty for exceeding maximum work duration. */
        double overtimeCosts = 0.0;
        double overtimeSeconds;
        int overLimitTours;
        final Map<String, Double> overtimeByVehicle = new java.util.TreeMap<>();
        /** Penalty for missed time windows. */
        double timeWindowPenaltyCosts = 0.0;
        /** Total distance driven (meters). */
        double totalDistanceMeters = 0.0;
        /** Total travel time (seconds). */
        double totalTravelTimeSeconds = 0.0;
        /** Number of U-turns detected on routes. */
        int uTurnCount = 0;

        /** Sum of all real monetary cost components. */
        public double getTotalCosts() {
            return fixCosts + distanceCosts + timeCosts + activityCosts
                    + overtimeCosts + timeWindowPenaltyCosts + handlingCosts;
        }
    }

    /**
     * Scoring component that writes the tracked cost breakdown to carrier attributes.
     * Only the per-parcel microhub charge has no other scoring component.
     */
    static class CostAttributeWriter implements SumScoringFunction.BasicScoring {
        private final Carrier carrier;
        private final CarrierCostTracker tracker;

        CostAttributeWriter(Carrier carrier, CarrierCostTracker tracker) {
            this.carrier = carrier;
            this.tracker = tracker;
        }

        @Override
        public void finish() {
            if (MicroHubTiming.isFeeder(carrier)) {
                tracker.handlingCosts = MicroHubTiming.handlingCost(carrier);
                carrier.getAttributes().putAttribute("costHandling", tracker.handlingCosts);
            }
            carrier.getAttributes().putAttribute("costTotal", tracker.getTotalCosts());
            carrier.getAttributes().putAttribute("costFix", tracker.fixCosts);
            carrier.getAttributes().putAttribute("costDistance", tracker.distanceCosts);
            carrier.getAttributes().putAttribute("costTime", tracker.timeCosts);
            carrier.getAttributes().putAttribute("costActivity", tracker.activityCosts);
            carrier.getAttributes().putAttribute("costOvertime", tracker.overtimeCosts);
            carrier.getAttributes().putAttribute("overtimeSeconds", tracker.overtimeSeconds);
            carrier.getAttributes().putAttribute("overLimitTours", tracker.overLimitTours);
            if (!tracker.overtimeByVehicle.isEmpty()) {
                carrier.getAttributes().putAttribute("overtimeByVehicle",
                        Overtime.encodeCosts(tracker.overtimeByVehicle));
            }
            carrier.getAttributes().putAttribute("costTimeWindowPenalty", tracker.timeWindowPenaltyCosts);
            carrier.getAttributes().putAttribute("totalDistanceMeters", tracker.totalDistanceMeters);
            carrier.getAttributes().putAttribute("totalTravelTimeSeconds", tracker.totalTravelTimeSeconds);
            carrier.getAttributes().putAttribute("uTurnCount", tracker.uTurnCount);
            LOGGER.debug("Carrier {} costs: total={} (fix={} dist={} time={} act={} ot={} tw={})",
                    carrier.getId(), String.format("%.2f", tracker.getTotalCosts()),
                    String.format("%.2f", tracker.fixCosts),
                    String.format("%.2f", tracker.distanceCosts),
                    String.format("%.2f", tracker.timeCosts),
                    String.format("%.2f", tracker.activityCosts),
                    String.format("%.2f", tracker.overtimeCosts),
                    String.format("%.2f", tracker.timeWindowPenaltyCosts));
        }

        @Override
        public double getScore() {
            return -tracker.handlingCosts;
        }
    }

    /**
     *
     * Example activity scoring that penalizes missed time-windows with 1.0 per second.
     *
     * @author stefan
     *
     */
    static class DriversActivityScoring implements SumScoringFunction.BasicScoring,
            SumScoringFunction.ActivityScoring, SumScoringFunction.ArbitraryEventScoring {

        private double score;
        private final CarrierCostTracker costTracker;

        private final double timeParameter;

        private final double missedTimeWindowPenalty = 5.0;
        private final double maxWorkDuration = 7.5 * 3600;

        private record Shift(double start, Overtime.Rule rule, double rate) {}

        private final Carrier carrier;
        private final Overtime.Schedule schedule;
        private final Map<Id<Vehicle>, Shift> shifts = new HashMap<>();
        private final Map<Id<Vehicle>, Double> firstService = new HashMap<>();
        private final Set<Id<Vehicle>> overtimeCharged = new HashSet<>();

        public DriversActivityScoring(CarrierCostTracker costTracker) {
            this(costTracker, Overtime.DEFAULT_SERVICE_RATE, null);
        }

        DriversActivityScoring(CarrierCostTracker costTracker, double timeParameter) {
            this(costTracker, timeParameter, null);
        }

        DriversActivityScoring(CarrierCostTracker costTracker, double timeParameter, Carrier carrier) {
            this.costTracker = costTracker;
            this.timeParameter = timeParameter;
            this.carrier = carrier;
            this.schedule = Overtime.forCarrier(carrier);
        }

        @Override
        public void finish() { }

        // MATSim assigns each driver a simulation vehicle, even for a shared fleet template.
        @Override
        public void handleEvent(Event event) {
            if (event instanceof CarrierTourStartEvent start && !schedule.types().isEmpty()) {
                var type = vehicleFor(carrier, start.getVehicleId()).getType();
                var rule = schedule.rule(type.getId().toString());
                if (rule != null) {
                    shifts.put(start.getVehicleId(),
                            new Shift(start.getTime(), rule, type.getCostInformation().getCostsPerSecond()));
                }
            } else if (event instanceof CarrierTourEndEvent end) {
                var shift = shifts.remove(end.getVehicleId());
                if (shift != null) {
                    double duration = end.getTime() - shift.start();
                    // Leg and activity scoring already cover the base costs.
                    double premium = shift.rule().premium(duration, shift.rate());
                    score -= premium;
                    costTracker.overtimeCosts += premium;
                    costTracker.overtimeByVehicle.merge(end.getVehicleId().toString(), premium, Double::sum);
                    costTracker.overtimeSeconds += Math.max(0, duration - shift.rule().regularSeconds());
                    if (duration > shift.rule().maxSeconds()) {
                        costTracker.overLimitTours++;
                    }
                    return;
                }
                firstService.remove(end.getVehicleId());
                overtimeCharged.remove(end.getVehicleId());
            } else if (event instanceof CarrierServiceStartEvent
                    || event instanceof CarrierShipmentPickupStartEvent
                    || event instanceof CarrierShipmentDeliveryStartEvent) {
                var vehicle = ((AbstractCarrierEvent) event).getVehicleId();
                if (vehicle == null || shifts.containsKey(vehicle)) return;
                double start = firstService.computeIfAbsent(vehicle, ignored -> event.getTime());
                if (event.getTime() - start > maxWorkDuration && overtimeCharged.add(vehicle)) {
                    score -= missedTimeWindowPenalty;
                    costTracker.overtimeCosts += missedTimeWindowPenalty;
                }
            }
        }

        @Override
        public double getScore() {
            return score;
        }

        @Override
        public void handleFirstActivity(Activity act) {
            handleActivity(act);
        }

        @Override
        public void handleActivity(Activity act) {
            if(act instanceof FreightActivity) {
            	double actStartTime = act.getStartTime().seconds();

                TimeWindow tw = ((FreightActivity) act).getTimeWindow();
                if(actStartTime > tw.getEnd()){
                    double penalty_score = (-1)*(actStartTime - tw.getEnd())*missedTimeWindowPenalty;
                    if (penalty_score > 0.0) {
                        throw new IllegalStateException("penalty score must be negative but was " + penalty_score);
                    }
//                    log.info("penalty " + penalty_score);
                    score += penalty_score;
                    costTracker.timeWindowPenaltyCosts += Math.abs(penalty_score);

                }
                double actTimeCosts = (act.getEndTime().seconds()-actStartTime)*timeParameter;
//                log.info("actCosts " + actTimeCosts);
                if (actTimeCosts < 0.0) {
                    throw new IllegalStateException("actTimeCosts must be non-negative but was " + actTimeCosts);
                }
                score += actTimeCosts * (-1);
                costTracker.activityCosts += actTimeCosts;
//                try {
//					fileWriter.write("actLinkId="+ act.getLinkId() + "; actArrTime=" + Time.writeTime(actStartTime) +
//							"; twEnd=" + tw.getEnd() + "; minTooLate=" + Time.writeTime(Math.max(0, actStartTime-tw.getEnd()))
//							+ "; penaltyMissedTW=" + (Math.max(0, actStartTime-tw.getEnd())*missedTimeWindowPenalty) +
//							"; actCosts=" +actTimeCosts + "\n");
//				} catch (IOException e) {
//					// TODO Auto-generated catch block
//					e.printStackTrace();
//				}
            }
        }

        @Override
        public void handleLastActivity(Activity act) {
            handleActivity(act);
        }

    }

    static class VehicleEmploymentScoring implements SumScoringFunction.BasicScoring {

        private final Carrier carrier;
        private final CarrierCostTracker costTracker;

        public VehicleEmploymentScoring(Carrier carrier, CarrierCostTracker costTracker) {
            super();
            this.carrier = carrier;
            this.costTracker = costTracker;
        }

        @Override
        public void finish() {
            CarrierPlan selected = carrier.getSelectedPlan();
            costTracker.fixCosts = selected == null ? 0 : selected.getScheduledTours().stream()
                    .filter(tour -> !tour.getTour().getTourElements().isEmpty())
                    .mapToDouble(tour -> tour.getVehicle().getType().getCostInformation().getFixedCosts())
                    .sum();
        }

        @Override
        public double getScore() {
            return -costTracker.fixCosts;
        }

    }

	/**
	 * Example leg scoring.
	 *
	 * @author stefan
	 *
	 */
    public static class SimpleDriversLegScoring implements SumScoringFunction.BasicScoring,
            SumScoringFunction.LegScoring, SumScoringFunction.ArbitraryEventScoring {

		private double score = 0.0;
		private final Network network;
		private final Carrier carrier;
        // A generic route carries neither the vehicle ID nor the number of entered links.
        private final Map<Id<Vehicle>, ShortLeg> active = new HashMap<>();

        private static final class ShortLeg {
            final double departure;
            Id<Link> entered;
            double replaySeconds = Double.NaN;

            ShortLeg(double departure) {
                this.departure = departure;
            }
        }
		private final double uTurnPenaltyCost;
		private final CarrierCostTracker costTracker;

		public SimpleDriversLegScoring( Carrier carrier, Network network, double uTurnPenaltyCost,
				CarrierCostTracker costTracker ) {
			super();
			this.network = network;
			this.carrier = carrier;
			this.uTurnPenaltyCost = uTurnPenaltyCost;
			this.costTracker = costTracker;
		}

		@Override
		public void finish() {
            // Only replay streams without traffic-exit events can have unmatched arrivals.
            active.forEach((id, leg) -> {
                if (Double.isFinite(leg.replaySeconds)) {
                    charge(vehicleFor(carrier, id), network.getLinks().get(leg.entered).getLength(), leg.replaySeconds);
                }
            });
            active.clear();
        }

        @Override
        public double getScore() {
            return score;
        }

        @Override
        public void handleEvent(Event event) {
            if (event instanceof VehicleEntersTrafficEvent start) {
                active.put(start.getVehicleId(), new ShortLeg(start.getTime()));
            } else if (event instanceof LinkEnterEvent link) {
                var current = active.get(link.getVehicleId());
                if (current == null) return;
                if (current.entered == null) {
                    current.entered = link.getLinkId();
                } else {
                    // Two or more entries produce a NetworkRoute, handled once in handleLeg.
                    active.remove(link.getVehicleId());
                }
            } else if (event instanceof VehicleLeavesTrafficEvent end) {
                var current = active.remove(end.getVehicleId());
                if (current != null && current.entered != null) {
                    charge(vehicleFor(carrier, end.getVehicleId()), network.getLinks().get(current.entered).getLength(),
                            end.getTime() - current.departure);
                }
            }
        }

        @Override
        public void handleLeg(Leg leg) {
            if (!(leg.getRoute() instanceof NetworkRoute route)) {
                // Some event replays deliver arrival directly without a traffic-exit event.
                if (leg.getRoute() == null || !leg.getDepartureTime().isDefined()) return;
                for (var current : active.values()) {
                    if (current.entered != null && current.departure == leg.getDepartureTime().seconds()
                            && current.entered.equals(leg.getRoute().getEndLinkId())) {
                        current.replaySeconds = leg.getTravelTime().seconds();
                        break;
                    }
                }
                return;
            }
            double distance = network.getLinks().get(route.getStartLinkId()).getLength();
            for (Id<Link> link : route.getLinkIds()) {
                distance += network.getLinks().get(link).getLength();
            }
            distance += network.getLinks().get(route.getEndLinkId()).getLength();
            charge(vehicleFor(carrier, route.getVehicleId()), distance, leg.getTravelTime().seconds());
            if (uTurnPenaltyCost > 0) {
                int count = countUTurns(route);
                score -= count * uTurnPenaltyCost;
                costTracker.uTurnCount += count;
            }
        }

        private void charge(CarrierVehicle vehicle, double distance, double seconds) {
            double distanceCosts = distance * vehicle.getType().getCostInformation().getCostsPerMeter();
            double timeCosts = seconds * vehicle.getType().getCostInformation().getCostsPerSecond();
            if (!(distanceCosts >= 0 && timeCosts >= 0)) {
                throw new IllegalStateException("Invalid leg costs for " + vehicle.getId());
            }
            score -= distanceCosts + timeCosts;
            costTracker.distanceCosts += distanceCosts;
            costTracker.totalDistanceMeters += distance;
            costTracker.timeCosts += timeCosts;
            costTracker.totalTravelTimeSeconds += seconds;
        }

		/**
		 * Counts reverse-link U-turns along a network route.
		 * A U-turn is detected when consecutive links are reverse pairs
		 * (link A→B followed by link B→A).
		 */
		private int countUTurns(NetworkRoute route) {
			java.util.List<Id<Link>> linkIds = route.getLinkIds();
			// Build the full link sequence: start → intermediate → end
			java.util.List<Id<Link>> allLinks = new java.util.ArrayList<>(linkIds.size() + 2);
			allLinks.add(route.getStartLinkId());
			allLinks.addAll(linkIds);
			allLinks.add(route.getEndLinkId());

			int count = 0;
			for (int i = 0; i < allLinks.size() - 1; i++) {
				Link current = network.getLinks().get(allLinks.get(i));
				Link next = network.getLinks().get(allLinks.get(i + 1));
				if (current == null || next == null) continue;
				// Same link can appear consecutively (loop) — not a U-turn
				if (current.getId().equals(next.getId())) continue;
				// Reverse-link check: current goes A→B, next goes B→A
				if (current.getToNode().getId().equals(next.getFromNode().getId())
						&& current.getFromNode().getId().equals(next.getToNode().getId())) {
					count++;
				}
			}
			return count;
		}

	}


    private static CarrierVehicle vehicleFor(Carrier carrier, Id<Vehicle> id) {
        var fleet = carrier.getCarrierCapabilities().getCarrierVehicles();
        var vehicle = fleet.get(id);
        if (vehicle != null) return vehicle;
        // CarrierAgent creates one simulation vehicle per driver, even with an infinite fleet.
        String prefix = "freight_" + carrier.getId() + "_veh_";
        String driver = id.toString();
        int suffix = driver.lastIndexOf('_');
        if (driver.startsWith(prefix) && suffix > prefix.length()) {
            vehicle = fleet.get(Id.createVehicleId(driver.substring(prefix.length(), suffix)));
        }
        if (vehicle == null) throw new IllegalStateException("Unknown freight vehicle " + id);
        return vehicle;
    }

    static class TollScoring implements SumScoringFunction.BasicScoring, SumScoringFunction.ArbitraryEventScoring {

        private double score = 0.;

        private final Carrier carrier;

        private final Network network;

        private final VehicleTypeDependentRoadPricingCalculator roadPricing;

        public TollScoring(Carrier carrier, Network network, VehicleTypeDependentRoadPricingCalculator roadPricing) {
            this.carrier = carrier;
            this.roadPricing = roadPricing;
            this.network = network;
        }

        @Override
        public void handleEvent(Event event) {
            if(event instanceof LinkEnterEvent){
                CarrierVehicle carrierVehicle = getVehicle(((LinkEnterEvent) event).getVehicleId());
                if(carrierVehicle == null) throw new IllegalStateException("carrier vehicle missing");
                double toll = roadPricing.getTollAmount(carrierVehicle.getType().getId(),network.getLinks().get(((LinkEnterEvent) event).getLinkId()),event.getTime());
                if(toll > 0.) System.out.println("bing: vehicle " + carrierVehicle.getId() + " paid toll " + toll);
                score += (-1) * toll;
            }
        }

        private CarrierVehicle getVehicle(Id<Vehicle> vehicleId) {
            for(CarrierVehicle v : carrier.getCarrierCapabilities().getCarrierVehicles().values()){
                if(v.getId().equals(vehicleId)){
                    return v;
                }
            }
            return null;
        }

        @Override
        public void finish() {

        }

        @Override
        public double getScore() {
            return score;
        }
    }

    private final Network network;
    private final double uTurnPenaltyCost;

    public ScoringFunctions(Network network, double uTurnPenaltyCost) {
        super();
        this.network = network;
        this.uTurnPenaltyCost = uTurnPenaltyCost;
    }


	@Override
	public ScoringFunction createScoringFunction(Carrier carrier) {
		CarrierCostTracker costTracker = new CarrierCostTracker();

		SumScoringFunction sf = new SumScoringFunction();
		SimpleDriversLegScoring driverLegScoring = new SimpleDriversLegScoring(carrier, network, uTurnPenaltyCost, costTracker);
		VehicleEmploymentScoring vehicleEmployment = new VehicleEmploymentScoring(carrier, costTracker);
		double serviceRate = carrier.getAttributes().getAttribute("payloadKg") == null
				? Overtime.DEFAULT_SERVICE_RATE : carrier.getCarrierCapabilities().getCarrierVehicles().values()
						.iterator().next().getType().getCostInformation().getCostsPerSecond();
		DriversActivityScoring actScoring = new DriversActivityScoring(costTracker, serviceRate, carrier);
		CostAttributeWriter costWriter = new CostAttributeWriter(carrier, costTracker);
		sf.addScoringFunction(driverLegScoring);
		sf.addScoringFunction(vehicleEmployment);
		sf.addScoringFunction(actScoring);
		sf.addScoringFunction(costWriter);
		return sf;
	}



}
