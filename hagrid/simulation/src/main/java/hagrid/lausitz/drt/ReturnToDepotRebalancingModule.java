package hagrid.lausitz.drt;

import org.locationtech.jts.geom.Coordinate;
import org.locationtech.jts.geom.GeometryFactory;
import org.locationtech.jts.geom.Point;
import org.matsim.api.core.v01.Coord;
import org.matsim.contrib.common.zones.Zone;
import org.matsim.contrib.common.zones.ZoneSystem;
import org.matsim.contrib.drt.optimizer.rebalancing.RebalancingParams;
import org.matsim.contrib.drt.optimizer.rebalancing.RebalancingStrategy;
import org.matsim.contrib.drt.analysis.zonal.DrtZoneTargetLinkSelector;
import org.matsim.contrib.drt.analysis.zonal.MostCentralDrtZoneTargetLinkSelector;
import org.matsim.contrib.drt.analysis.zonal.RandomDrtZoneTargetLinkSelector;
import org.matsim.contrib.drt.optimizer.rebalancing.demandestimator.PreviousIterationDrtDemandEstimator;
import org.matsim.contrib.drt.optimizer.rebalancing.mincostflow.MinCostFlowRebalancingStrategy;
import org.matsim.contrib.drt.optimizer.rebalancing.mincostflow.MinCostFlowRebalancingStrategyParams;
import org.matsim.contrib.drt.optimizer.rebalancing.mincostflow.ZonalRelocationCalculator;
import org.matsim.contrib.drt.run.DrtConfigGroup;
import org.matsim.contrib.drt.run.MultiModeDrtConfigGroup;
import org.matsim.contrib.dvrp.fleet.Fleet;
import org.matsim.contrib.drt.optimizer.rebalancing.demandestimator.ZonalDemandEstimator;
import org.matsim.contrib.drt.optimizer.rebalancing.targetcalculator.DemandEstimatorAsTargetCalculator;
import org.matsim.contrib.drt.optimizer.rebalancing.targetcalculator.RebalancingTargetCalculator;
import org.matsim.contrib.dvrp.run.AbstractDvrpModeModule;
import org.matsim.contrib.dvrp.run.AbstractDvrpModeQSimModule;
import org.matsim.api.core.v01.network.Network;
import org.matsim.core.router.costcalculators.TravelDisutilityFactory;
import org.matsim.core.router.util.TravelTime;
import org.matsim.core.utils.geometry.CoordUtils;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Rebinds the DRT mode's {@link RebalancingTargetCalculator} to a
 * {@link ReturnToDepotTargetCalculator}: demand-based by day, depot-targeting from
 * {@code returnStart} (effective at one rebalancing tick only, see
 * {@link ReturnToDepotTargetCalculator}). Installed AFTER MultiModeDrtModule so it
 * overrides the default target-calculator binding.
 *
 * <p>With the DRT operating window on ({@link ServiceWindow#isOn()}) the {@link RebalancingStrategy}
 * itself is rebound, too: {@link DepotHomingStrategy} around the native MinCostFlow strategy (built
 * exactly as {@code DrtModeMinCostFlowRebalancingModule} builds it), so from {@code homingStart} every
 * idle vehicle drives to its own depot link (spec 2026-11-17 section 4.5 step 3, decision 7.5 b). The
 * target calculator above then only ever answers before {@code homingStart}. Window off: homing as
 * before the keys.
 *
 * <p>In both states the bound target calculator and strategy are wrapped by a {@link RebalancingTickRecorder}
 * (task B8, no switch): window off, the native MinCostFlow strategy is therefore rebuilt here exactly as
 * {@code DrtModeMinCostFlowRebalancingModule} builds it. The recorder changes no decision; its file
 * {@value RebalancingTickRecorder#FILE_NAME} is the only output it adds. 1c and 1d get it too
 * ({@code ModularDispatchModule} resolves the modal {@link RebalancingStrategy} bound here).
 */
public final class ReturnToDepotRebalancingModule extends AbstractDvrpModeModule {

    private static final org.apache.logging.log4j.Logger LOG =
            org.apache.logging.log4j.LogManager.getLogger(ReturnToDepotRebalancingModule.class);

    private final List<Coord> depotCoords;
    private final double returnStart;
    private final double perDepotCapacity;
    private final double demandEstimationPeriod;
    private final ServiceWindow window;
    private final boolean recordTicks;
    private final boolean depotZones;

    public ReturnToDepotRebalancingModule(String mode, List<Coord> depotCoords,
                                          double returnStart, double perDepotCapacity,
                                          double demandEstimationPeriod) {
        this(mode, depotCoords, returnStart, perDepotCapacity, demandEstimationPeriod, ServiceWindow.OFF);
    }

    /**
     * @param window the DRT operating window; on: {@code returnStart} must be its {@code homingStart}
     *               and the strategy is rebound to {@link DepotHomingStrategy}
     */
    public ReturnToDepotRebalancingModule(String mode, List<Coord> depotCoords,
                                          double returnStart, double perDepotCapacity,
                                          double demandEstimationPeriod, ServiceWindow window) {
        this(mode, depotCoords, returnStart, perDepotCapacity, demandEstimationPeriod, window, true);
    }

    /**
     * @param recordTicks test seam (task B8): false binds exactly as before the {@link RebalancingTickRecorder}
     *                    (window off: the native strategy binding untouched); production always passes true
     */
    ReturnToDepotRebalancingModule(String mode, List<Coord> depotCoords,
                                   double returnStart, double perDepotCapacity,
                                   double demandEstimationPeriod, ServiceWindow window, boolean recordTicks) {
        this(mode, depotCoords, returnStart, perDepotCapacity, demandEstimationPeriod, window, recordTicks, false);
    }

    /**
     * @param depotZones runner key {@code rebalancingDepotZones} (task B8b): true adds the depot cells to the
     *                   rebalancing zone system ({@link RebalancingDepotZones}) and rebinds its native
     *                   controller-scope consumers; false (default) binds exactly as before the key
     */
    ReturnToDepotRebalancingModule(String mode, List<Coord> depotCoords,
                                   double returnStart, double perDepotCapacity,
                                   double demandEstimationPeriod, ServiceWindow window, boolean recordTicks,
                                   boolean depotZones) {
        super(mode);
        this.recordTicks = recordTicks;
        this.depotZones = depotZones;
        if (window.isOn() && returnStart != window.homingStart()) {
            throw new IllegalArgumentException("returnStart " + returnStart + " differs from the window's homingStart "
                    + window.homingStart() + ": one source for the homing start");
        }
        this.depotCoords = depotCoords;
        this.returnStart = returnStart;
        this.perDepotCapacity = perDepotCapacity;
        this.demandEstimationPeriod = demandEstimationPeriod;
        this.window = window;
    }

    @Override
    public void install() {
        // Task B8: the tick recorder, always on (no switch); drt_rebalancing_ticks.csv is its only output.
        RebalancingTickRecorder recorder = recordTicks ? new RebalancingTickRecorder() : null;
        if (recorder != null) {
            addControlerListenerBinding().toInstance(recorder);
        }
        if (depotZones) {
            installDepotZones();
        }
        // RebalancingTargetCalculator is bound inside the QSim child injector by
        // DrtModeMinCostFlowRebalancingModule$1 (AbstractDvrpModeQSimModule scope). To override it we
        // must bind in the SAME QSim scope via installOverridingQSimModule — a controller-scope
        // bindModal would be a second, conflicting binding (Guice BindingAlreadySet).
        //
        // matsim 2025.0: ZoneSystem is NOT bound directly; RebalancingModule registers it in a modal
        // MapBinder<String, Provider<ZoneSystem>> keyed REBALANCING_ZONE_SYSTEM (reachable from the
        // QSim getter). Retrieve it exactly like the stock QSim target calculators do — a plain
        // getModal(ZoneSystem.class) fails with "ZoneSystem ... not explicitly bound". Task B8b: through
        // RebalancingDepotZones.rebalancingZones, which returns the depot-zones entry when the key is on and
        // exactly that native entry otherwise.
        installOverridingQSimModule(new AbstractDvrpModeQSimModule(getMode()) {
            @Override
            protected void configureQSim() {
                bindModal(RebalancingTargetCalculator.class).toProvider(modalProvider(getter -> {
                    ZoneSystem zones = RebalancingDepotZones.rebalancingZones(getter);
                    ZonalDemandEstimator estimator = getter.getModal(ZonalDemandEstimator.class);
                    RebalancingTargetCalculator daytime =
                            new DemandEstimatorAsTargetCalculator(estimator, demandEstimationPeriod);
                    RebalancingTargetCalculator target = new ReturnToDepotTargetCalculator(daytime,
                            buildDepotCapacities(zones, depotCoords, perDepotCapacity), returnStart);
                    return recorder == null ? target
                            : recorder.wrap(target, zones, getter.getModal(Fleet.class), rebalancingParams());
                })).asEagerSingleton();
                // Window on: DepotHomingStrategy around MinCostFlow. Recorder on (window off): the native
                // MinCostFlow strategy rebuilt as DrtModeMinCostFlowRebalancingModule builds it, so it can be
                // wrapped (Guice cannot decorate the native binding). Depot zones on (task B8b): rebuilt, too, so
                // the strategy reads the extended zones. None of these: the native binding untouched.
                if (window.isOn() || recorder != null || depotZones) {
                    bindModal(RebalancingStrategy.class).toProvider(modalProvider(getter -> {
                        ZoneSystem zones = RebalancingDepotZones.rebalancingZones(getter);
                        RebalancingStrategy strategy = new MinCostFlowRebalancingStrategy(
                                getter.getModal(RebalancingTargetCalculator.class), zones,
                                getter.getModal(Fleet.class), getter.getModal(ZonalRelocationCalculator.class),
                                rebalancingParams());
                        if (window.isOn()) {
                            TravelTime travelTime = getter.getModal(TravelTime.class);
                            strategy = new DepotHomingStrategy(strategy, window.homingStart(),
                                    getter.getModal(Network.class), travelTime,
                                    getter.getModal(TravelDisutilityFactory.class).createTravelDisutility(travelTime));
                        }
                        return recorder == null ? strategy : recorder.wrap(strategy, zones);
                    })).asEagerSingleton();
                }
            }
        });
    }

    private DrtConfigGroup drtConfig() {
        return MultiModeDrtConfigGroup.get(getConfig()).getModalElements().stream()
                .filter(d -> d.getMode().equals(getMode())).findFirst()
                .orElseThrow(() -> new IllegalStateException("no DRT config group for mode " + getMode()));
    }

    private RebalancingParams rebalancingParams() {
        return drtConfig().getRebalancingParams().orElseThrow(() -> new IllegalStateException(
                "DRT mode " + getMode() + " has no rebalancing params: depot homing needs the MinCostFlow strategy"));
    }

    /**
     * Runner key {@code rebalancingDepotZones} (task B8b), controller scope: registers the extended zone system
     * as the map entry {@value RebalancingDepotZones#ZONE_SYSTEM} and rebinds the two native controller-scope
     * consumers of MATSim's rebalancing zones ({@code RebalancingModule}'s target-link selector and
     * {@code DrtModeMinCostFlowRebalancingModule}'s {@code PreviousIterationDrtDemandEstimator}) to it. The QSim
     * consumers (target calculator, strategy) above and the 1c {@code SharedUseModule} estimator resolve it through
     * {@link RebalancingDepotZones#rebalancingZones}.
     */
    private void installDepotZones() {
        DrtConfigGroup drt = drtConfig();
        RebalancingParams rebalancing = rebalancingParams();
        double cellSize = RebalancingDepotZones.cellSize(rebalancing);
        modalMapBinder(String.class, ZoneSystem.class).addBinding(RebalancingDepotZones.ZONE_SYSTEM)
                .toProvider(modalProvider(getter -> {
                    Network network = getter.getModal(Network.class);
                    java.util.function.Predicate<Zone> area =
                            RebalancingDepotZones.serviceAreaFilter(drt, getConfig().getContext());
                    java.util.Set<org.matsim.api.core.v01.Id<org.matsim.api.core.v01.network.Link>> depots =
                            RebalancingDepotZones.depotLinks(getter.getModal(
                                    org.matsim.contrib.dvrp.fleet.FleetSpecification.class));
                    ZoneSystem zones = RebalancingDepotZones.build(network, cellSize, area, depots);
                    RebalancingDepotZones.logAddedCells(network, cellSize, area, depots, zones);
                    return zones;
                })).asEagerSingleton();

        bindModal(DrtZoneTargetLinkSelector.class).toProvider(modalProvider(getter -> {
            ZoneSystem zones = RebalancingDepotZones.rebalancingZones(getter);
            return switch (rebalancing.getTargetLinkSelection()) {
                case mostCentral -> new MostCentralDrtZoneTargetLinkSelector(zones);
                case random -> new RandomDrtZoneTargetLinkSelector(zones);
            };
        })).asEagerSingleton();

        if (rebalancing.getRebalancingStrategyParams() instanceof MinCostFlowRebalancingStrategyParams mcf
                && mcf.getZonalDemandEstimatorType()
                == MinCostFlowRebalancingStrategyParams.ZonalDemandEstimatorType.PreviousIterationDemand) {
            // the native event-handler, listener and ZonalDemandEstimator bindings point at this key
            bindModal(PreviousIterationDrtDemandEstimator.class).toProvider(modalProvider(getter ->
                    new PreviousIterationDrtDemandEstimator(RebalancingDepotZones.rebalancingZones(getter), drt,
                            mcf.getDemandEstimationPeriod()))).asEagerSingleton();
        }
    }

    /**
     * Maps each depot to its zone and accumulates capacities: two depots sharing a 2km grid
     * cell yield one zone entry with 2x the per-depot capacity (a plain Set would silently
     * halve the return pull toward that depot pair).
     */
    static Map<Zone, Double> buildDepotCapacities(ZoneSystem zones, List<Coord> depotCoords,
                                                  double perDepotCapacity) {
        GeometryFactory gf = new GeometryFactory();
        Map<Zone, Double> capacities = new LinkedHashMap<>();
        for (Coord c : depotCoords) {
            zoneForCoord(zones, c, gf).ifPresent(z ->
                    capacities.merge(z, perDepotCapacity, Double::sum));
        }
        return capacities;
    }

    /**
     * ZoneSystem has no coord lookup: find the zone containing the coord (point-in-polygon),
     * else the zone with the nearest centroid.
     */
    private static Optional<Zone> zoneForCoord(ZoneSystem zones, Coord c, GeometryFactory gf) {
        Point p = gf.createPoint(new Coordinate(c.getX(), c.getY()));
        Zone nearest = null;
        double best = Double.MAX_VALUE;
        for (Zone z : zones.getZones().values()) {
            if (z.getPreparedGeometry() != null && z.getPreparedGeometry().contains(p)) {
                return Optional.of(z);
            }
            double d = CoordUtils.calcEuclideanDistance(c, z.getCentroid());
            if (d < best) { best = d; nearest = z; }
        }
        // Behaviour kept: the evening pull still goes to the nearest zone. But an in-area depot
        // landing here means the zone grid does not cover it, which moves the return target.
        // The calculator is rebuilt in every QSim, so warn once per depot and zone, not per iteration.
        if (nearest != null && WARNED_FALLBACKS.add(c.getX() + "," + c.getY() + "->" + nearest.getId())) {
            LOG.warn("Depot at ({}, {}) lies outside every rebalancing zone - assigned to the nearest"
                            + " centroid zone {} ({} m away)",
                    c.getX(), c.getY(), nearest.getId(), Math.round(best));
        }
        return Optional.ofNullable(nearest);
    }

    private static final java.util.Set<String> WARNED_FALLBACKS =
            java.util.concurrent.ConcurrentHashMap.newKeySet();
}
