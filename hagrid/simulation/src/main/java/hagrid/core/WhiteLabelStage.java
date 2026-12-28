package hagrid.core;

import org.matsim.core.population.PopulationUtils;
import org.matsim.freight.carriers.Carrier;

/** Clock times on the recurring MATSim day, relative to the day of delivery. */
public enum WhiteLabelStage {
    INBOUND(-1, 20 * 3600, 24 * 3600),
    TRANSFER(0, 6 * 3600, 7 * 3600 + 45 * 60),
    DELIVERY(0, TRANSFER.end, 24 * 3600);

    /** The planning reserve is consumed by traffic. The actual return deadline stays at 07:45. */
    public record TransferWindow(String startAt,
            @com.fasterxml.jackson.annotation.JsonProperty(required = true) int returnReserveMinutes) {
        public static final TransferWindow DEFAULT = new TransferWindow("06:00", 0);

        public TransferWindow {
            if (startAt == null || !startAt.matches("[01][0-9]:[0-5][0-9]")
                    || returnReserveMinutes < 0
                    || java.time.LocalTime.parse(startAt).toSecondOfDay()
                            + 60L * returnReserveMinutes >= TRANSFER.end()) {
                throw new IllegalArgumentException("Invalid run.planning.transfer window");
            }
        }

        public int start() {
            return java.time.LocalTime.parse(startAt).toSecondOfDay();
        }

        public int plannedReturn() {
            return TRANSFER.end() - returnReserveMinutes * 60;
        }
    }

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

    public int planningStart(TransferWindow transfer) {
        return this == TRANSFER ? transfer.start() : start;
    }

    public int planningEnd(TransferWindow transfer) {
        return this == TRANSFER ? transfer.plannedReturn() : end;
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
