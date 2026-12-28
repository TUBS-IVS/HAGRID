package hagrid.core.simulation;

import hagrid.core.WhiteLabelStage;
import java.util.HashMap;
import java.util.Map;
import org.matsim.api.core.v01.Id;
import org.matsim.core.controler.events.IterationEndsEvent;
import org.matsim.core.controler.listener.IterationEndsListener;
import org.matsim.freight.carriers.Carrier;
import org.matsim.freight.carriers.Carriers;
import org.matsim.freight.carriers.Tour;
import org.matsim.freight.carriers.events.CarrierTourEndEvent;
import org.matsim.freight.carriers.events.CarrierTourStartEvent;
import org.matsim.freight.carriers.events.eventhandler.CarrierTourEndEventHandler;
import org.matsim.freight.carriers.events.eventhandler.CarrierTourStartEventHandler;

/** Check observed QSim times after event processing, including tours that never finished. */
final class WhiteLabelTiming implements CarrierTourStartEventHandler, CarrierTourEndEventHandler,
        IterationEndsListener {
    private record Key(Id<Carrier> carrier, Id<Tour> tour) {}

    private final Map<Id<Carrier>, Carrier> monitored = new HashMap<>();
    private final Map<Key, Double> departures = new HashMap<>();
    private final Map<Key, Double> returns = new HashMap<>();

    WhiteLabelTiming(Carriers carriers) {
        for (Carrier carrier : carriers.getCarriers().values()) {
            if (!"microhub_feeder".equals(carrier.getAttributes().getAttribute("supplyStage"))
                    && WhiteLabelStage.of(carrier) != null) {
                monitored.put(carrier.getId(), carrier);
            }
        }
    }

    boolean isActive() {
        return !monitored.isEmpty();
    }

    @Override
    public void reset(int iteration) {
        departures.clear();
        returns.clear();
    }

    @Override
    public void handleEvent(CarrierTourStartEvent event) {
        if (monitored.containsKey(event.getCarrierId())) {
            departures.put(new Key(event.getCarrierId(), event.getTourId()), event.getTime());
        }
    }

    @Override
    public void handleEvent(CarrierTourEndEvent event) {
        if (monitored.containsKey(event.getCarrierId())) {
            returns.put(new Key(event.getCarrierId(), event.getTourId()), event.getTime());
        }
    }

    @Override
    public void notifyIterationEnds(IterationEndsEvent event) {
        verify();
    }

    void verify() {
        for (Carrier carrier : monitored.values()) {
            var stage = WhiteLabelStage.of(carrier);
            for (var tour : carrier.getSelectedPlan().getScheduledTours()) {
                var key = new Key(carrier.getId(), tour.getTour().getId());
                Double start = departures.get(key);
                Double end = returns.get(key);
                if (start == null || end == null) {
                    throw new IllegalStateException("White Label " + stage + " missing start or end for " + key);
                }
                double earliest = stage == WhiteLabelStage.TRANSFER
                        ? tour.getVehicle().getEarliestStartTime() : stage.start();
                if (!(earliest <= start && start <= end && end <= stage.end())) {
                    throw new IllegalStateException("White Label " + stage + " " + key + " ran from " + start
                            + " to " + end + " s, expected " + earliest + " to " + stage.end() + " s");
                }
            }
        }
    }
}
