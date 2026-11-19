package hagrid.lausitz.freight;

import hagrid.core.util.Delivery;
import hagrid.core.routing.HAGRIDRouterUtils;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.network.Link;
import org.matsim.api.core.v01.network.Network;
import org.matsim.core.network.NetworkUtils;
import org.matsim.freight.carriers.Carrier;
import org.matsim.freight.carriers.CarrierCapabilities.FleetSize;
import org.matsim.freight.carriers.CarrierService;
import org.matsim.freight.carriers.CarrierVehicle;
import org.matsim.freight.carriers.CarriersUtils;
import org.matsim.freight.carriers.TimeWindow;
import org.matsim.vehicles.VehicleType;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

/**
 * Builds a single {@link Carrier} for one LSP in the Lausitz LMD baseline. One {@link CarrierService}
 * per {@link Delivery} (capacity = parcel count, duration via the reused HAGRID formula
 * {@code min(durationPerParcel*60*count, maxDurationPerStop*60)}), and one {@link CarrierVehicle}
 * per van type anchored at the LSP depot link. Fleet size is INFINITE so jsprit decides tour count.
 *
 * <p>Also records a <strong>missed-delivery overlay</strong> (Fehlzustellung) on the carrier, mirroring
 * the Hannover legacy {@code CarrierGenerator}: per-provider delivery success rates (with a Gaussian
 * daily bias, B2B treated as ~99% reliable) are drawn per parcel; the missed service-ids are persisted
 * as the {@code missedParcelDeliveriesAsString} carrier attribute that {@code DashboardGenerator} reads
 * for the "Delivery Rate" KPI. This is purely a statistical overlay — it does NOT change routing or the
 * services that get driven (the vehicle still attempts every stop), exactly as in the legacy model.
 *
 * <p>{@link #build} is the LMD_BASELINE (and Hannover-parity) entry point: dispatch-wave vehicles with
 * jittered departures, one carrier per LSP. {@link #buildDistrict} is the 1d DRT_MODULAR entry point
 * ({@code LausitzFreightPreprocessor.runModular}, spec 2026-08-17): one carrier per delivery district,
 * one service per pooled stop; the capsule "vehicles" are virtual placeholders for the DRT fleet, so
 * it builds ONE un-jittered vehicle per vehicle type with an explicit operating window, and its
 * missed-delivery overlay draws each parcel against its own provider's rate.
 * {@link #buildSingleWindow} is the per-LSP predecessor of {@code buildDistrict}; it has no
 * production caller any more and is exercised by tests only. {@code build} and
 * {@code buildSingleWindow} share the carrier-skeleton/service/overlay core ({@code buildCore}).
 */
public final class LmdCarrierBuilder {

    private static final org.apache.logging.log4j.Logger LOG =
            org.apache.logging.log4j.LogManager.getLogger(LmdCarrierBuilder.class);

    /**
     * Whole-day service time window for the delivery stops: <b>07:30-21:00</b>, the delivery day
     * shared by all three Lausitz arms ({@link hagrid.lausitz.DeliveryDay}). Was 08:00-20:00
     * until 2026-07-30 — a narrower window than 1c and 1d, which biased every delivery-rate
     * comparison against the Baseline (the arm the integrated scenarios are measured against).
     * <b>All Baseline runs produced before that change are comparison-invalid</b> (METHODS-LOG §1.2).
     */
    private static final double DAY_START = hagrid.lausitz.DeliveryDay.START_S;
    /** End of the service time window, see {@link #DAY_START}. */
    private static final double DAY_END = hagrid.lausitz.DeliveryDay.END_S;

    /** Absolute cap on any vehicle's operating end: the vehicle must be back by the day's end. */
    private static final double LATEST_VEHICLE_END = hagrid.lausitz.DeliveryDay.END_S;

    /**
     * Jittered vehicle copies per van type per dispatch wave. With {@code FleetSize.INFINITE}
     * jsprit clones a single template, so ONE jittered start would still stack every tour of a
     * wave on the same minute — several copies give jsprit distinct departure times to pick from,
     * spreading real tour starts (legacy Hannover creates one template per dispatch HOUR instead).
     */
    static final int VEHICLES_PER_TYPE_PER_WAVE = 4;

    /**
     * Fallback dispatch waves when no explicit list is supplied (mirrors HAGRID CEP
     * {@code VehicleSchedule.SIMPLE_STAGGERED}: morning + afternoon wave). NOT the active
     * configuration: the only production caller ({@code LausitzFreightPreprocessor}) passes
     * its own {@code DISPATCH_HOURS} explicitly, so this is reached from tests only.
     */
    static final List<Integer> DEFAULT_DISPATCH_HOURS = List.of(8, 14);

    /**
     * Per-provider overall delivery success rates (percent), reused from the Hannover
     * {@code HagridConfig} defaults for comparability. B2B parcels override to {@link #B2B_DELIVERY_RATE}.
     */
    private static final Map<String, Double> DELIVERY_RATES = Map.of(
            "dhl", 94.0, "gls", 91.0, "hermes", 91.0, "dpd", 89.0,
            "ups", 89.0, "amazon", 93.0, "fedex", 89.0);
    /** Fallback only: all seven Lausitz providers are in {@link #DELIVERY_RATES}, so reaching
     *  it means an unknown provider id -- logged as a warning, see {@code buildCore} (once per
     *  carrier) and {@link #buildDistrict} (once per provider and district). */
    private static final double DEFAULT_DELIVERY_RATE = 90.0;
    private static final double B2B_DELIVERY_RATE = 99.0;
    /** Effective B2C rate is capped here (100% is never realistic), matching the legacy clamp. */
    private static final double MAX_EFFECTIVE_RATE = 98.0;

    private LmdCarrierBuilder() {}

    /**
     * Builds a carrier with one vehicle per van type <em>per dispatch hour</em>,
     * staggering departures across the supplied {@code dispatchHours} (e.g. {@code [8, 14]}
     * creates a morning and an afternoon wave, matching the HAGRID CEP strategy).
     */
    public static Carrier build(String provider, List<Delivery> deliveries, Id<Link> depotLink,
                                Network network, VehicleType[] vanTypes,
                                int durationPerParcelMin, int maxDurationPerStopMin,
                                List<Integer> dispatchHours, Random random) {
        Carrier carrier = buildCore(provider, deliveries, network, durationPerParcelMin,
                maxDurationPerStopMin, random, TimeWindow.newInstance(DAY_START, DAY_END));

        List<Integer> hours = (dispatchHours == null || dispatchHours.isEmpty())
                ? DEFAULT_DISPATCH_HOURS : dispatchHours;
        for (int hour : hours) {
            for (VehicleType vanType : vanTypes) {
                for (int copy = 0; copy < VEHICLES_PER_TYPE_PER_WAVE; copy++) {
                    // Legacy-parity Gaussian departure jitter (CarrierVehicleFactory.getTimeShift):
                    // sigma 15 min for size m, 5 min for size l — depot departures spread realistically
                    // instead of all vans leaving hard on the hour.
                    double jitterSec = random.nextGaussian() * jitterSigmaMinutes(vanType) * 60.0;
                    double earliestStart = hour * 3600.0 + jitterSec;
                    // Hannover parity (CarrierVehicleFactory.calculateEndTime): the operating window
                    // is WAVE-RELATIVE — start + 7h route cap + 1h buffer, capped at 21:00. This is
                    // what gives the 14:00 wave a real role: an 08:00 van may only operate until
                    // ~16:00, so late-afternoon workload can only go to the afternoon wave.
                    double latestEnd = Math.min(
                            earliestStart + HAGRIDRouterUtils.MAXROUTEDURATION + 3600.0,
                            LATEST_VEHICLE_END);
                    String vehId = provider + "_" + vanType.getId().toString() + "_h" + hour + "_v" + copy;
                    CarrierVehicle vehicle = CarrierVehicle.Builder
                            .newInstance(Id.createVehicleId(vehId), depotLink, vanType)
                            .setEarliestStart(earliestStart)
                            .setLatestEnd(latestEnd)
                            .build();
                    CarriersUtils.addCarrierVehicle(carrier, vehicle);
                }
            }
        }

        return carrier;
    }

    /**
     * 1d single-window variant (plan C4 revised, user 2026-07-28): the capsule "vehicles" are
     * virtual (the DRT fleet executes the tours), so NO dispatch waves, NO departure jitter -
     * ONE vehicle per van type with an explicit operating window, services with the start time
     * window the caller passes. When this was written 1d used 07:30-21:00 against the Baseline's
     * 08:00-20:00; since 2026-07-30 the Baseline's service window is 07:30-21:00 as well
     * ({@link hagrid.lausitz.DeliveryDay}). Per-LSP carriers: superseded in production by
     * {@link #buildDistrict} (spec 2026-08-17), reached from tests only.
     */
    public static Carrier buildSingleWindow(String provider, List<Delivery> deliveries,
            Id<Link> depotLink, Network network, VehicleType[] vanTypes, int durationPerParcelMin,
            int maxDurationPerStopMin, Random random, double vehicleEarliestStart,
            double vehicleLatestEnd, double serviceTwStart, double serviceTwEnd) {
        Carrier carrier = buildCore(provider, deliveries, network, durationPerParcelMin,
                maxDurationPerStopMin, random, TimeWindow.newInstance(serviceTwStart, serviceTwEnd));
        for (VehicleType vanType : vanTypes) {
            CarrierVehicle vehicle = CarrierVehicle.Builder
                    .newInstance(Id.createVehicleId(provider + "_" + vanType.getId() + "_day_v0"),
                            depotLink, vanType)
                    .setEarliestStart(vehicleEarliestStart)
                    .setLatestEnd(vehicleLatestEnd)
                    .build();
            CarriersUtils.addCarrierVehicle(carrier, vehicle);
        }
        return carrier;
    }

    /**
     * District variant for the INTEGRATED scenarios (spec 2026-08-17): the carrier is a delivery
     * district, not an LSP. One {@link CarrierService} per pooled stop, and the missed-delivery
     * overlay draws each parcel against ITS OWN provider's rate - a district spans several
     * providers, so the per-carrier lookup used by {@link #buildCore} would fall through to the
     * 90 percent default and move 1d's delivery rate by roughly 3.6 percentage points.
     *
     * <p>Draw order (contract): providers in first-appearance order get one daily bias each, then
     * stops in list order, within a stop the parts in list order, within a part one draw per parcel.
     *
     * <p>A provider without an entry in {@link #DELIVERY_RATES} falls back to
     * {@link #DEFAULT_DELIVERY_RATE} for its B2C parcels and is warned once per provider and
     * district (the warning draws nothing, so the draw order above is unaffected).
     */
    public static Carrier buildDistrict(String districtId,
            List<hagrid.lausitz.DeliveryDistrictBuilder.PooledStop> stops, Id<Link> depotLink,
            Network network, VehicleType[] vehicleTypes, int durationPerParcelMin,
            int maxDurationPerStopMin, Random random, double vehicleEarliestStart,
            double vehicleLatestEnd, double serviceTwStart, double serviceTwEnd) {

        Carrier carrier = CarriersUtils.createCarrier(Id.create(districtId, Carrier.class));
        CarriersUtils.setCarrierMode(carrier, "car");
        carrier.getCarrierCapabilities().setFleetSize(FleetSize.INFINITE);
        carrier.getAttributes().putAttribute("district", districtId);

        // One daily bias per provider present in this district (first-appearance order).
        Map<String, Double> dailyBias = new LinkedHashMap<>();
        for (var stop : stops) {
            for (Delivery d : stop.parts()) {
                String p = d.getProvider() == null ? "" : d.getProvider().trim().toLowerCase();
                // First appearance of a provider in this district: warn if it has no rate. Log
                // only - no draw, so the RNG stream is the same with and without the warning.
                if (!dailyBias.containsKey(p) && !DELIVERY_RATES.containsKey(p)) {
                    LOG.warn("District '{}': unknown provider '{}' - no delivery rate in"
                            + " LmdCarrierBuilder.DELIVERY_RATES, its B2C parcels fall back to"
                            + " DEFAULT_DELIVERY_RATE = {} %", districtId, p, DEFAULT_DELIVERY_RATE);
                }
                dailyBias.computeIfAbsent(p, key ->
                        random.nextGaussian() * ("dhl".equals(key) ? 2.5 : 5.0));
            }
        }

        TimeWindow tw = TimeWindow.newInstance(serviceTwStart, serviceTwEnd);
        List<Id<CarrierService>> missedParcels = new ArrayList<>();
        // Real per-provider parcel counts, first-appearance order - the analysis layer needs this
        // split explicitly since the carrier itself is a district, not an LSP (plan Task 9).
        Map<String, Integer> parcelsByProvider = new LinkedHashMap<>();
        int totalParcels = 0;
        int n = 0;
        for (var stop : stops) {
            Link link = NetworkUtils.getNearestLinkExactly(network, stop.coord());
            double duration = Math.min(
                    (durationPerParcelMin * 60.0) * stop.totalParcels(),
                    maxDurationPerStopMin * 60.0);
            Id<CarrierService> serviceId = Id.create(districtId + "_" + n++, CarrierService.class);
            CarriersUtils.addService(carrier, CarrierService.Builder
                    .newInstance(serviceId, link.getId())
                    .setCapacityDemand(stop.totalParcels())
                    .setServiceDuration(duration)
                    .setServiceStartTimeWindow(tw)
                    .build());
            totalParcels += stop.totalParcels();

            for (Delivery d : stop.parts()) {
                String p = d.getProvider() == null ? "" : d.getProvider().trim().toLowerCase();
                parcelsByProvider.merge(p, d.getAmount(), Integer::sum);
                double effectiveRate = d.getParcelType() == Delivery.ParcelType.B2B
                        ? B2B_DELIVERY_RATE
                        : Math.max(0.0, Math.min(MAX_EFFECTIVE_RATE,
                                DELIVERY_RATES.getOrDefault(p, DEFAULT_DELIVERY_RATE)
                                        + dailyBias.getOrDefault(p, 0.0)));
                for (int i = 0; i < d.getAmount(); i++) {
                    if (random.nextDouble() * 100.0 > effectiveRate) {
                        missedParcels.add(serviceId);
                    }
                }
            }
        }

        for (VehicleType type : vehicleTypes) {
            CarriersUtils.addCarrierVehicle(carrier, CarrierVehicle.Builder
                    .newInstance(Id.createVehicleId(districtId + "_" + type.getId() + "_day_v0"),
                            depotLink, type)
                    .setEarliestStart(vehicleEarliestStart)
                    .setLatestEnd(vehicleLatestEnd)
                    .build());
        }

        carrier.getAttributes().putAttribute("numberOfParcels", totalParcels);
        carrier.getAttributes().putAttribute("missedParcels", missedParcels.size());
        carrier.getAttributes().putAttribute("missedParcelsAsList", new ArrayList<>(missedParcels));
        carrier.getAttributes().putAttribute("missedParcelDeliveriesAsString", missedParcels.toString());

        // Provider identity is operationally dissolved, but the ANALYSIS layer still needs the
        // split - a district mixes all providers, so carrier id != provider (see plan Task 9).
        StringBuilder breakdown = new StringBuilder();
        parcelsByProvider.forEach((prov, count) -> {
            if (breakdown.length() > 0) {
                breakdown.append(';');
            }
            breakdown.append(prov).append('=').append(count);
        });
        carrier.getAttributes().putAttribute("parcelsByProvider", breakdown.toString());

        // Daily bias per provider (percentage points), same first-appearance order; attribute only,
        // the draws already happened above.
        StringBuilder biasBreakdown = new StringBuilder();
        dailyBias.forEach((prov, bias) -> {
            if (biasBreakdown.length() > 0) {
                biasBreakdown.append(';');
            }
            biasBreakdown.append(prov).append('=').append(bias);
        });
        carrier.getAttributes().putAttribute("dailyDeliveryBiasByProvider", biasBreakdown.toString());
        return carrier;
    }

    /**
     * Shared carrier-skeleton + service-building + missed-delivery-overlay body of {@link #build}
     * and {@link #buildSingleWindow}: creates the carrier ({@code FleetSize.INFINITE}), one
     * {@link CarrierService} per {@link Delivery} using the given {@code serviceTimeWindow}, and
     * draws the missed-delivery overlay attributes. Callers add their own vehicles afterwards.
     *
     * <p><strong>RNG draw order is part of this method's contract</strong> (byte-identity of the
     * legacy {@code build} output depends on it): the per-carrier daily bias is drawn first, then
     * exactly one per-parcel miss draw per delivery, in delivery order — unchanged from the
     * pre-extraction code.
     */
    private static Carrier buildCore(String provider, List<Delivery> deliveries, Network network,
            int durationPerParcelMin, int maxDurationPerStopMin, Random random,
            TimeWindow serviceTimeWindow) {
        Carrier carrier = CarriersUtils.createCarrier(Id.create(provider, Carrier.class));
        CarriersUtils.setCarrierMode(carrier, "car");
        carrier.getCarrierCapabilities().setFleetSize(FleetSize.INFINITE);

        // Legacy-parity attribute read back by the analysis layer (provider colouring + per-LSP tables).
        carrier.getAttributes().putAttribute("provider", provider);

        // Per-provider base rate + a daily bias sampled once per carrier (mirrors CarrierGenerator).
        if (!DELIVERY_RATES.containsKey(provider)) {
            LOG.warn("Unknown provider '{}' - no delivery rate in LmdCarrierBuilder.DELIVERY_RATES,"
                    + " falling back to DEFAULT_DELIVERY_RATE = {} %", provider, DEFAULT_DELIVERY_RATE);
        }
        double baseRate = DELIVERY_RATES.getOrDefault(provider, DEFAULT_DELIVERY_RATE);
        double sigmaPercent = "dhl".equals(provider) ? 2.5 : 5.0;
        double dailyBias = random.nextGaussian() * sigmaPercent;
        // Stored for the analysis layer only (same attribute name as Hannover's CarrierGenerator).
        // putAttribute, NOT another draw: the RNG stream feeds the overlay and the departure jitter.
        carrier.getAttributes().putAttribute("dailyDeliveryBias", dailyBias);

        List<Id<CarrierService>> missedParcels = new ArrayList<>();
        int totalParcels = 0;
        int n = 0;
        for (Delivery d : deliveries) {
            Link link = NetworkUtils.getNearestLinkExactly(network, d.getCoordinate());
            double duration = Math.min(
                    (durationPerParcelMin * 60.0) * d.getAmount(),
                    maxDurationPerStopMin * 60.0);
            Id<CarrierService> serviceId = Id.create(provider + "_" + n++, CarrierService.class);
            CarrierService service = CarrierService.Builder
                    .newInstance(serviceId, link.getId())
                    .setCapacityDemand(d.getAmount())
                    .setServiceDuration(duration)
                    .setServiceStartTimeWindow(serviceTimeWindow)
                    .build();
            CarriersUtils.addService(carrier, service);
            totalParcels += d.getAmount();

            // Cosmetic missed-delivery overlay: draw each parcel against the effective rate.
            double effectiveRate = d.getParcelType() == Delivery.ParcelType.B2B
                    ? B2B_DELIVERY_RATE
                    : Math.max(0.0, Math.min(MAX_EFFECTIVE_RATE, baseRate + dailyBias));
            for (int p = 0; p < d.getAmount(); p++) {
                if (random.nextDouble() * 100.0 > effectiveRate) {
                    missedParcels.add(serviceId);
                }
            }
        }

        // Attributes consumed by CarrierXmlParser/DashboardGenerator (Delivery Rate = (parcels-missed)/parcels).
        carrier.getAttributes().putAttribute("numberOfParcels", totalParcels);
        carrier.getAttributes().putAttribute("missedParcels", missedParcels.size());
        carrier.getAttributes().putAttribute("missedParcelsAsList", new ArrayList<>(missedParcels));
        carrier.getAttributes().putAttribute("missedParcelDeliveriesAsString", missedParcels.toString());

        return carrier;
    }

    /** Legacy Hannover jitter widths ({@code CarrierVehicleFactory.getTimeShift}), in minutes.
     *  Package-private: {@link LmdTourRetimer} reuses the same sigmas for its per-tour draws. */
    static double jitterSigmaMinutes(VehicleType vanType) {
        String id = vanType.getId().toString().toLowerCase();
        if (id.endsWith("_s") || id.endsWith("_m")) {
            return 15.0;
        }
        if (id.endsWith("_l")) {
            return 5.0;
        }
        throw new IllegalArgumentException("No LMD jitter sigma defined for van type '" + id
                + "' (expected size suffix _s, _m or _l)");
    }
}
