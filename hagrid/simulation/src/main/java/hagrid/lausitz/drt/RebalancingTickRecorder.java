package hagrid.lausitz.drt;

import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.network.Link;
import org.matsim.contrib.common.zones.Zone;
import org.matsim.contrib.common.zones.ZoneSystem;
import org.matsim.contrib.drt.optimizer.rebalancing.RebalancingParams;
import org.matsim.contrib.drt.optimizer.rebalancing.RebalancingStrategy;
import org.matsim.contrib.drt.optimizer.rebalancing.RebalancingUtils;
import org.matsim.contrib.drt.optimizer.rebalancing.mincostflow.MinCostFlowRebalancingStrategy;
import org.matsim.contrib.drt.optimizer.rebalancing.mincostflow.MinCostFlowRebalancingStrategyParams;
import org.matsim.contrib.drt.optimizer.rebalancing.targetcalculator.RebalancingTargetCalculator;
import org.matsim.contrib.dvrp.fleet.DvrpVehicle;
import org.matsim.contrib.dvrp.fleet.Fleet;
import org.matsim.contrib.dvrp.schedule.StayTask;
import org.matsim.core.controler.events.AfterMobsimEvent;
import org.matsim.core.controler.events.IterationStartsEvent;
import org.matsim.core.controler.listener.AfterMobsimListener;
import org.matsim.core.controler.listener.IterationStartsListener;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.ToDoubleFunction;

/**
 * Runtime instrument of the rebalancing diagnosis (task B8, spec 2026-11-17 section 4.5 step 1): the
 * per-tick targets of MinCostFlow cannot be rebuilt from the outputs ({@code PreviousIterationDrtDemandEstimator}
 * answers with the PREVIOUS iteration's departures, {@code drt_idleVehiclesPerZoneXY.csv} has no target), so
 * this recorder wraps the bound {@link RebalancingTargetCalculator} and {@link RebalancingStrategy} and writes
 * what they saw and decided, per iteration, to {@code ITERS/it.N/<prefix>N.}{@value #FILE_NAME}.
 *
 * <p><b>Changes no decision.</b> The target wrapper returns the delegate's function unchanged and only notes
 * each value MinCostFlow asks for; the strategy wrapper hands the delegate the same idle vehicles in the same
 * order (collected once, then re-streamed) and returns the delegate's list unchanged. The soon-idle count is
 * re-derived with the native read-only {@link RebalancingUtils#groupSoonIdleVehicles}. Installed by
 * {@link ReturnToDepotRebalancingModule} in every arm, window on and off; {@value #FILE_NAME} is the only
 * output it adds ({@code RebalancingTickRecorderEndToEndTest}: events byte-identical with and without).
 *
 * <p><b>Format</b> ({@code ;}-separated, header {@link #HEADER}, one file per iteration, three row kinds keyed
 * by {@code row}; an empty cell means "not computed at this tick", never 0):
 * <ul>
 *   <li>{@code TICK} - one per rebalancing tick: {@code time}, {@code idle} = idle vehicles offered to the
 *       strategy, {@code rebalancable} / {@code soon_idle} = fleet totals when MinCostFlow asked its target
 *       calculator at this tick (empty when it did not: no rebalancable vehicle, or a homing tick of
 *       {@link DepotHomingStrategy}).</li>
 *   <li>{@code ZONE} - per tick and zone with any non-zero value: {@code raw_target} (the calculator's value),
 *       {@code scaled_target} = {@code floor(alpha * raw + beta)} as MinCostFlow computes it, {@code idle}
 *       (idle vehicles standing in the zone), {@code rebalancable} (idle and {@code serviceEnd > t +
 *       minServiceTime}), {@code soon_idle}, {@code surplus} = {@code min(rebalancable + soon_idle - scaled,
 *       rebalancable)} (MinCostFlow's surplus: positive = sender, negative = receiver). Zone
 *       {@value #OUTSIDE} collects vehicles on links outside every rebalancing zone (MinCostFlow ignores them).
 *       All-zero zones are omitted.</li>
 *   <li>{@code RELOCATION} - per relocation the strategy returned, in its order: {@code vehicle},
 *       {@code from_link}/{@code from_zone} (the vehicle's current stay link), {@code to_link}/{@code to_zone}.
 *       These are the decisions; the optimizer skips {@code from_link == to_link} and the native relocator
 *       drops a move that cannot arrive before the vehicle's service end, so executed {@code RELOCATE} tasks
 *       can be fewer.</li>
 * </ul>
 * One DRT mode per run (the file name carries no mode; HAGRID has one).
 */
public final class RebalancingTickRecorder implements IterationStartsListener, AfterMobsimListener {

    public static final String FILE_NAME = "drt_rebalancing_ticks.csv";
    public static final String HEADER = "row;time;zone;raw_target;scaled_target;idle;rebalancable;soon_idle;surplus;"
            + "vehicle;from_link;from_zone;to_link;to_zone";
    /** Zone of a vehicle on a link outside every rebalancing zone. */
    public static final String OUTSIDE = "outside";

    private final List<String> rows = new ArrayList<>();
    private Tick current;

    @Override
    public void notifyIterationStarts(IterationStartsEvent event) {
        rows.clear();
        current = null;
    }

    @Override
    public void notifyAfterMobsim(AfterMobsimEvent event) {
        Path file = Path.of(event.getServices().getControlerIO().getIterationFilename(event.getIteration(), FILE_NAME));
        try (BufferedWriter w = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {
            w.write(HEADER);
            w.write('\n');
            for (String row : rows) {
                w.write(row);
                w.write('\n');
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        rows.clear();
    }

    /** QSim scope: wraps the bound strategy (MinCostFlow or {@link DepotHomingStrategy}). */
    RebalancingStrategy wrap(RebalancingStrategy delegate, ZoneSystem zones) {
        return (rebalancableVehicles, time) -> {
            List<DvrpVehicle> idle = new ArrayList<>();
            rebalancableVehicles.forEach(idle::add);
            Tick tick = new Tick(time);
            for (DvrpVehicle v : idle) {
                tick.zone(zoneOf(zones, stayLink(v).getId())).idle++;
            }
            current = tick;
            List<RebalancingStrategy.Relocation> relocations;
            try {
                relocations = delegate.calcRelocations(idle.stream(), time);
            } finally {
                current = null;
            }
            for (RebalancingStrategy.Relocation r : relocations) {
                Link from = stayLink(r.vehicle);
                tick.relocations.add(String.join(";", "RELOCATION", num(time), "", "", "", "", "", "", "",
                        r.vehicle.getId().toString(), from.getId().toString(), zoneOf(zones, from.getId()),
                        r.link.getId().toString(), zoneOf(zones, r.link.getId())));
            }
            tick.writeTo(rows, idle.size());
            return relocations;
        };
    }

    /** QSim scope: wraps the bound target calculator; MinCostFlow's alpha/beta and soon-idle rule from {@code params}. */
    RebalancingTargetCalculator wrap(RebalancingTargetCalculator delegate, ZoneSystem zones, Fleet fleet,
                                     RebalancingParams params) {
        if (!(params.getRebalancingStrategyParams() instanceof MinCostFlowRebalancingStrategyParams mcf)) {
            throw new IllegalStateException("the rebalancing tick recorder needs MinCostFlow rebalancing, got "
                    + params.getRebalancingStrategyParams());
        }
        return (time, rebalancablePerZone) -> {
            ToDoubleFunction<Zone> targets = delegate.calculate(time, rebalancablePerZone);
            Tick tick = current;
            if (tick == null || tick.time != time) {
                return targets; // asked outside a recorded tick: nothing to attach it to
            }
            tick.asked = true;
            rebalancablePerZone.forEach((z, vs) -> tick.zone(zoneKey(zones, z)).rebalancable += vs.size());
            RebalancingUtils.groupSoonIdleVehicles(zones, params, fleet, time)
                    .forEach((z, vs) -> tick.zone(zoneKey(zones, z)).soonIdle += vs.size());
            return z -> {
                double raw = targets.applyAsDouble(z);
                ZoneRow row = tick.zone(zoneKey(zones, z));
                row.raw = raw;
                row.scaled = scaledTarget(mcf, z, raw);
                return raw;
            };
        };
    }

    /**
     * {@code floor(alpha * raw + beta)} with alpha/beta from the source MinCostFlow uses
     * ({@link MinCostFlowRebalancingStrategy}, drt 2025.0, the three {@code TargetCoefficientSource} cases).
     */
    static int scaledTarget(MinCostFlowRebalancingStrategyParams p, Zone z, double raw) {
        double alpha;
        double beta;
        switch (p.getTargetCoefficientSource()) {
            case Static -> {
                alpha = p.getTargetAlpha();
                beta = p.getTargetBeta();
            }
            case FromZoneAttribute -> {
                alpha = (Double) z.getAttributes().getAttribute(MinCostFlowRebalancingStrategy.REBALANCING_ZONAL_TARGET_ALPHA);
                beta = (Double) z.getAttributes().getAttribute(MinCostFlowRebalancingStrategy.REBALANCING_ZONAL_TARGET_BETA);
            }
            case FromZoneAttributeOrStatic -> {
                Object a = z.getAttributes().getAttribute(MinCostFlowRebalancingStrategy.REBALANCING_ZONAL_TARGET_ALPHA);
                alpha = a == null ? p.getTargetAlpha() : (Double) a;
                Object b = z.getAttributes().getAttribute(MinCostFlowRebalancingStrategy.REBALANCING_ZONAL_TARGET_BETA);
                beta = b == null ? p.getTargetBeta() : (Double) b;
            }
            default -> throw new IllegalStateException("Unknown target coefficient source " + p.getTargetCoefficientSource());
        }
        return (int) Math.floor(alpha * raw + beta);
    }

    private static Link stayLink(DvrpVehicle v) {
        return ((StayTask) v.getSchedule().getCurrentTask()).getLink();
    }

    private static String zoneOf(ZoneSystem zones, Id<Link> link) {
        return zones.getZoneForLinkId(link).map(z -> z.getId().toString()).orElse(OUTSIDE);
    }

    /** A zone of the zone system by its id; the per-vehicle dummy zones of {@code RebalancingUtils} -> {@value #OUTSIDE}. */
    private static String zoneKey(ZoneSystem zones, Zone z) {
        return zones.getZones().get(z.getId()) == z ? z.getId().toString() : OUTSIDE;
    }

    private static String num(double d) {
        return d == Math.rint(d) && Math.abs(d) < 1e15 ? Long.toString((long) d) : Double.toString(d);
    }

    private static final Comparator<String> ZONE_ORDER = Comparator
            .comparing((String z) -> z.equals(OUTSIDE))
            .thenComparing((String z) -> z.chars().allMatch(Character::isDigit) ? z.length() : Integer.MAX_VALUE)
            .thenComparing(Comparator.naturalOrder());

    private static final class ZoneRow {
        double raw = Double.NaN;
        int scaled;
        int idle;
        int rebalancable;
        int soonIdle;

        boolean hasTarget() {
            return !Double.isNaN(raw);
        }
    }

    private static final class Tick {
        final double time;
        final Map<String, ZoneRow> zones = new TreeMap<>(ZONE_ORDER);
        final List<String> relocations = new ArrayList<>();
        boolean asked;

        Tick(double time) {
            this.time = time;
        }

        ZoneRow zone(String id) {
            return zones.computeIfAbsent(id, k -> new ZoneRow());
        }

        void writeTo(List<String> out, int idleTotal) {
            String t = num(time);
            int rebalancable = zones.values().stream().mapToInt(r -> r.rebalancable).sum();
            int soonIdle = zones.values().stream().mapToInt(r -> r.soonIdle).sum();
            out.add(String.join(";", "TICK", t, "", "", "", Integer.toString(idleTotal),
                    asked ? Integer.toString(rebalancable) : "", asked ? Integer.toString(soonIdle) : "",
                    "", "", "", "", "", ""));
            zones.forEach((id, r) -> {
                if (r.idle == 0 && r.rebalancable == 0 && r.soonIdle == 0 && (!r.hasTarget() || (r.raw == 0 && r.scaled == 0))) {
                    return;
                }
                boolean target = r.hasTarget();
                out.add(String.join(";", "ZONE", t, id,
                        target ? num(r.raw) : "", target ? Integer.toString(r.scaled) : "",
                        Integer.toString(r.idle),
                        asked ? Integer.toString(r.rebalancable) : "", asked ? Integer.toString(r.soonIdle) : "",
                        target ? Integer.toString(Math.min(r.rebalancable + r.soonIdle - r.scaled, r.rebalancable)) : "",
                        "", "", "", "", ""));
            });
            out.addAll(relocations);
        }
    }
}
