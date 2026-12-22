package hagrid.core;

import org.matsim.core.population.PopulationUtils;
import org.matsim.freight.carriers.Carrier;

/** Clock times on the recurring MATSim day, relative to the day of delivery. */
public enum WhiteLabelStage {
    INBOUND(-1, 20 * 3600, 24 * 3600),
    TRANSFER(0, 6 * 3600, 7 * 3600 + 45 * 60),
    DELIVERY(0, TRANSFER.end, 24 * 3600);

    public static final String SUPPLY_SUBPOPULATION = "white_label_supply";

    private final int dayOffset;
    private final int start;
    private final int end;

    WhiteLabelStage(int dayOffset, int start, int end) {
        this.dayOffset = dayOffset;
        this.start = start;
        this.end = end;
    }

    public int start() {
        return start;
    }

    public int end() {
        return end;
    }

    public void mark(Carrier carrier) {
        carrier.getAttributes().putAttribute("whiteLabelStage", name());
        carrier.getAttributes().putAttribute("serviceDayOffset", dayOffset);
        if (this != DELIVERY) {
            PopulationUtils.putSubpopulation(carrier, SUPPLY_SUBPOPULATION);
        }
    }

    public static WhiteLabelStage of(Carrier carrier) {
        Object name = carrier.getAttributes().getAttribute("whiteLabelStage");
        if (name == null) {
            return null;
        }
        WhiteLabelStage stage = valueOf(name.toString());
        if (!Integer.valueOf(stage.dayOffset).equals(carrier.getAttributes().getAttribute("serviceDayOffset"))) {
            throw new IllegalStateException("Invalid service day for White Label carrier " + carrier.getId());
        }
        return stage;
    }
}
