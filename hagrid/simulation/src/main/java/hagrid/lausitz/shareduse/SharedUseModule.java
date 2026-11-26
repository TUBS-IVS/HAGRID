package hagrid.lausitz.shareduse;

import hagrid.lausitz.drt.PaxStopTimes;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.population.Person;
import org.matsim.api.core.v01.population.Population;
import org.matsim.contrib.common.zones.ZoneSystem;
import org.matsim.contrib.drt.optimizer.DrtRequestInsertionRetryParams;
import org.matsim.contrib.drt.optimizer.DrtRequestInsertionRetryQueue;
import org.matsim.contrib.drt.optimizer.insertion.CostCalculationStrategy;
import org.matsim.contrib.drt.optimizer.insertion.DefaultInsertionCostCalculator;
import org.matsim.contrib.drt.optimizer.insertion.DrtInsertionSearch;
import org.matsim.contrib.drt.optimizer.insertion.InsertionCostCalculator;
import org.matsim.contrib.drt.optimizer.insertion.extensive.ExtensiveInsertionSearchParams;
import org.matsim.contrib.drt.optimizer.insertion.extensive.SplitStageExtensiveInsertionSearch;
import org.matsim.contrib.drt.optimizer.rebalancing.demandestimator.ZonalDemandEstimator;
import org.matsim.contrib.drt.optimizer.rebalancing.mincostflow.MinCostFlowRebalancingStrategyParams;
import org.matsim.contrib.drt.run.DrtConfigGroup;
import org.matsim.contrib.drt.schedule.DrtTaskFactory;
import org.matsim.contrib.drt.scheduler.DefaultRequestInsertionScheduler;
import org.matsim.contrib.drt.scheduler.RequestInsertionScheduler;
import org.matsim.contrib.drt.stops.MinimumStopDurationAdapter;
import org.matsim.contrib.drt.stops.ParallelStopTimeCalculator;
import org.matsim.contrib.drt.stops.PassengerStopDurationProvider;
import org.matsim.contrib.drt.stops.StopTimeCalculator;
import org.matsim.contrib.dvrp.fleet.Fleet;
import org.matsim.contrib.dvrp.load.DvrpLoadFromFleet;
import org.matsim.contrib.dvrp.load.DvrpLoadType;
import org.matsim.contrib.dvrp.run.AbstractDvrpModeModule;
import org.matsim.contrib.dvrp.run.AbstractDvrpModeQSimModule;
import org.matsim.contrib.dvrp.run.DvrpMode;
import org.matsim.contrib.dvrp.schedule.ScheduleTimingUpdater;
import org.matsim.core.mobsim.framework.MobsimTimer;
import org.matsim.core.modal.ModalProviders;
import org.matsim.core.router.util.TravelTime;

import java.util.Map;

/**
 * Shared-Use (cargo-hitching) composition for a DRT mode. This is the
 * CONTROLLER-scope half: per-request stop dwell and the 2D fleet capacity.
 *
 * <p>It overrides four bindings that {@code DrtModeModule}/{@code FleetModule} and the
 * rebalancing module install by default, so it MUST be added via {@code controler.addOverridingModule}
 * AFTER {@code DrtConfigComposer.installModules} (the same override-ordering
 * mechanism {@code PtAndDrtFareModule} relies on):
 * <ul>
 *   <li>{@link PassengerStopDurationProvider} — replaced by a
 *       {@link SharedUseStopDurationProvider} snapshotting parcel load + dwell;</li>
 *   <li>{@link StopTimeCalculator} — a {@link ParallelStopTimeCalculator} (prices a
 *       shared pax+parcel stop as {@code max(durations)}) under the parcel floor
 *       {@link SharedUse#PARCEL_STOP_FLOOR_S}: on every stop ({@link MinimumStopDurationAdapter},
 *       mirroring the native prebooking branch of {@code DrtModeModule}) under
 *       {@code paxStopTimes=legacy}, on parcel stops only ({@link ParcelFloorStopTimeCalculator})
 *       under {@code harmann}; with {@code depotLoading=additive} the parallel calculator is replaced by
 *       {@link SharedUseStopTimeCalculator} (segments at one depot stop load one after the other);</li>
 *   <li>{@link DvrpLoadFromFleet} — gives every vehicle {@link SharedUse#PARCEL_SLOTS}
 *       parcel slots in addition to the fleet-XML seat scalar (the default fleet
 *       loader would leave {@code "parcels"} at 0);</li>
 *   <li>the modal {@code ZonalDemandEstimator} — replaced by a
 *       {@link PaxOnlyPreviousIterationDrtDemandEstimator} (1c M7) so rebalancing sees
 *       PASSENGER demand only, excluding the parcel phantom depot departures.</li>
 * </ul>
 *
 * <p>The QSim overrides — the χ-gate on parcel insertion
 * ({@link ChiGateInsertionCostCalculator}), the extensive insertion search rebuilt so that only
 * its exact stage records into {@link ChiGateStats} (Audit SU-02), and the parcel-only
 * pending/retry queue ({@link ParcelOnlyRetryQueue}) — are installed via {@code installOverridingQSimModule}
 * at the end of {@link #install()} (QSim-scope keys must not be bound at controller scope).
 */
public final class SharedUseModule extends AbstractDvrpModeModule {

    private final DrtConfigGroup drtCfg;
    /** χ-gate threshold (seconds of max acceptable DRIVE-only added vehicle time per
     *  parcel insertion — each leg's own stop duration is subtracted from that leg;
     *  &lt; 0 = gate hard-closed, rejects all parcels); consumed by the QSim-half
     *  {@link ChiGateInsertionCostCalculator}. */
    private final double chiThreshold;
    /** Runner key {@code paxStopTimes} (spec 2026-11-17 section 4.4): the passenger side of the stop times. */
    private final PaxStopTimes paxStopTimes;
    /** Runner key {@code chiGateForm} (spec 2026-11-17 section 4.13 SU-01): per leg or marginal. */
    private final ChiGateForm chiGateForm;
    /** Runner key {@code depotLoading} (spec 2026-11-17 section 4.13 SU-03): parallel or additive. */
    private final DepotLoading depotLoading;

    /** {@code paxStopTimes=legacy}: the state before the key. */
    public SharedUseModule(DrtConfigGroup drtCfg, double chiThreshold) {
        this(drtCfg, chiThreshold, PaxStopTimes.LEGACY);
    }

    /** {@code chiGateForm=legs}, {@code depotLoading=parallel}: the state before those keys. */
    public SharedUseModule(DrtConfigGroup drtCfg, double chiThreshold, PaxStopTimes paxStopTimes) {
        this(drtCfg, chiThreshold, paxStopTimes, ChiGateForm.LEGS, DepotLoading.PARALLEL);
    }

    public SharedUseModule(DrtConfigGroup drtCfg, double chiThreshold, PaxStopTimes paxStopTimes,
                           ChiGateForm chiGateForm, DepotLoading depotLoading) {
        super(drtCfg.getMode());
        this.drtCfg = drtCfg;
        this.chiThreshold = chiThreshold;
        this.paxStopTimes = java.util.Objects.requireNonNull(paxStopTimes, "paxStopTimes");
        this.chiGateForm = java.util.Objects.requireNonNull(chiGateForm, "chiGateForm");
        this.depotLoading = java.util.Objects.requireNonNull(depotLoading, "depotLoading");
    }

    /** Runner key {@code paxStopTimes} this module was built with. */
    public PaxStopTimes paxStopTimes() {
        return paxStopTimes;
    }

    /** Runner key {@code chiGateForm} this module was built with. */
    public ChiGateForm chiGateForm() {
        return chiGateForm;
    }

    /** Runner key {@code depotLoading} this module was built with. */
    public DepotLoading depotLoading() {
        return depotLoading;
    }

    @Override
    public void install() {
        // Per-request dwell. Snapshot parcel load (for scaled depot pickup) and door dwell
        // (dropoff) from the population; parcel-persons are static, so the snapshot stays valid.
        bindModal(PassengerStopDurationProvider.class).toProvider(modalProvider(getter -> {
            Population population = getter.get(Population.class);
            // STRICT: a parcel-person without a usable load/dwell attribute aborts the run here
            // (eager singleton -> at startup). The previous lenient snapshot let such a person
            // through and the provider then dwelled it as a single parcel, quietly understating
            // both depot pickup and door service. See ParcelAttributes.
            return stopDurationProvider(ParcelAttributes.loads(population), ParcelAttributes.dwells(population));
        })).asEagerSingleton();

        bindModal(StopTimeCalculator.class).toProvider(modalProvider(getter ->
                stopTimeCalculator(getter.getModal(PassengerStopDurationProvider.class)))).asEagerSingleton();

        // 2D fleet capacity: fleet XML scalar -> seats ("passengers"), plus fixed parcel slots.
        bindModal(DvrpLoadFromFleet.class).toProvider(modalProvider(getter -> {
            DvrpLoadType loadType = getter.getModal(DvrpLoadType.class);
            return (capacity, vehicleId) -> loadType.fromMap(Map.<String, Number>of(
                    "passengers", capacity,                 // fleet XML scalar = seats
                    "parcels", SharedUse.PARCEL_SLOTS));     // repurposed back-bench volume
        })).asEagerSingleton();

        // delta / channel KPIs (Task 7): tracks submitted/delivered/rejected parcel requests
        // via the native DVRP passenger events and writes shareduse_channel_stats.csv at
        // shutdown. Controller-scope singleton (not modal): the handler keys everything by
        // request id / person id itself, so it never needs a modal binding.
        // M6 χ-gate instrumentation. Controller-scope singleton BECAUSE the gate is rebuilt in
        // the QSim child injector every iteration: counters living on the gate would be thrown
        // away before the KPI handler could read them. The gate writes, the handler reads and
        // resets — so both MUST receive this same instance.
        // chiGateForm=marginal additionally counts chi_form_divergence_over_60s; under legs the binding is
        // the one from before the key, so a legs run writes exactly the files it wrote before.
        if (chiGateForm == ChiGateForm.MARGINAL) {
            bind(ChiGateStats.class).toInstance(ChiGateStats.withFormDivergence());
        } else {
            bind(ChiGateStats.class).asEagerSingleton();
        }

        // One row per accepted parcel insertion. Controller scope for the same reason as the
        // χ counters: the scheduler that writes it is rebuilt per QSim, the handler that
        // resets and writes it lives across iterations.
        bind(AcceptedInsertionLog.class).asEagerSingleton();

        bind(SharedUseKpiHandler.class).asEagerSingleton();
        addEventHandlerBinding().to(SharedUseKpiHandler.class);
        addControlerListenerBinding().to(SharedUseKpiHandler.class);
        // The QSim clock at mobsim end, which the expired/open split is taken against (review
        // 2026-10-02 #8). SharedUseEndToEndTest proves this reaches the QSim (mobsim_end_s row).
        addMobsimListenerBinding().to(SharedUseKpiHandler.class);

        // M7 (Task, final-review C2): PASSENGER-only rebalancing demand. The stock
        // PreviousIterationDrtDemandEstimator (bound by DrtModeMinCostFlowRebalancingModule) counts
        // EVERY drt PersonDepartureEvent - including the parcel phantom departures at the depot - so
        // idle-vehicle rebalancing chases parcel demand and the χ=0 pax validation is confounded.
        // Rebind the modal ZonalDemandEstimator to a pax-only estimator. Because SharedUseModule is
        // added LAST via addOverridingModule (each call nests Modules.override(previous).with(this)),
        // this controller-scope binding OVERRIDES the stock one; both DrtModeMinCostFlowRebalancingModule
        // and ReturnToDepotRebalancingModule resolve the estimator via getModal(ZonalDemandEstimator.class)
        // (visible from their QSim child injector), so they pick up the pax-only demand. Bound ONLY when
        // the stock estimator would be bound (MinCostFlow + PreviousIterationDemand); otherwise there is
        // no binding to override and the eager-singleton provider would fail resolving the (unbound)
        // rebalancing zone system. The stock estimator singleton still exists but its output is shadowed.
        drtCfg.getRebalancingParams().ifPresent(rebalancing -> {
            if (rebalancing.getRebalancingStrategyParams() instanceof MinCostFlowRebalancingStrategyParams mcf
                    && mcf.getZonalDemandEstimatorType()
                        == MinCostFlowRebalancingStrategyParams.ZonalDemandEstimatorType.PreviousIterationDemand) {
                int period = mcf.getDemandEstimationPeriod();
                bindModal(PaxOnlyPreviousIterationDrtDemandEstimator.class).toProvider(modalProvider(getter -> {
                    // MATSim's rebalancing zones, or with rebalancingDepotZones (task B8b) the extended ones
                    ZoneSystem zones = hagrid.lausitz.drt.RebalancingDepotZones.rebalancingZones(getter);
                    return new PaxOnlyPreviousIterationDrtDemandEstimator(zones, getMode(), period);
                })).asEagerSingleton();
                bindModal(ZonalDemandEstimator.class).to(modalKey(PaxOnlyPreviousIterationDrtDemandEstimator.class));
                addEventHandlerBinding().to(modalKey(PaxOnlyPreviousIterationDrtDemandEstimator.class));
                addControlerListenerBinding().to(modalKey(PaxOnlyPreviousIterationDrtDemandEstimator.class));
            }
        });

        // Fail at startup, not at the first QSim: the χ-instrument fix below rebuilds the
        // EXTENSIVE insertion search; on any other search type it would silently swap the
        // algorithm. DrtConfigComposer.composeConfig always installs the extensive params.
        if (!(drtCfg.getDrtInsertionSearchParams() instanceof ExtensiveInsertionSearchParams)) {
            throw new IllegalStateException("SharedUseModule requires ExtensiveInsertionSearchParams on"
                    + " mode '" + getMode() + "' (got " + drtCfg.getDrtInsertionSearchParams() + ")."
                    + " It replaces the extensive search's provider to keep the chi pre-filter out of"
                    + " ChiGateStats.");
        }

        // ---- QSim half (Task 5) --------------------------------------------------------
        // The χ-acceptance gate and the parcel-only pending/retry queue are QSim-scope keys.
        // They MUST be bound inside a QSim module (binding them at controller scope would
        // collide with the native bindings -> BindingAlreadySet). installOverridingQSimModule
        // lets this override the native DrtModeOptimizerQSimModule bindings for the same keys.
        installOverridingQSimModule(new AbstractDvrpModeQSimModule(getMode()) {
            @Override
            protected void configureQSim() {
                // χ-gate wraps the native DefaultInsertionCostCalculator (constructed exactly as
                // DrtModeOptimizerQSimModule does) and rejects a parcel insertion whose DRIVE-only
                // time loss (each leg's time loss minus THAT leg's own stop duration, clamped per
                // leg — see ChiGateInsertionCostCalculator, METHODS-LOG 2.35) exceeds χ;
                // χ<0 = hard-closed (rejects all parcels). The modal DvrpLoadType (controller-scope,
                // visible from the QSim child injector) lets the gate read the request's parcel
                // count off its DvrpLoad. Pax and kept parcels keep the delegate's cost.
                bindModal(ChiGateInsertionCostCalculator.class).toProvider(modalProvider(getter ->
                        // Controller-scope singleton, visible from the QSim child injector (same
                        // resolution path as DvrpLoadType).
                        chiGate(getter, getter.get(ChiGateStats.class))));
                bindModal(InsertionCostCalculator.class).to(modalKey(ChiGateInsertionCostCalculator.class));

                // Audit SU-02: the extensive search calls the cost calculator twice per candidate —
                // in the admissible pre-filter (free-flow, optimistic detour estimates) and in the
                // exact stage (routed detours). The native provider (ExtensiveInsertionSearchQSimModule)
                // hands both the one modal calculator above, so ChiGateStats mixed lower-bound
                // estimates into the per-segment minimum and counted surviving candidates twice.
                // This replacement is the native provider with ONE change: the pre-filter gets its
                // own gate on ChiGateStats#prefilterRecorder(), which keeps only the "segment was
                // χ-blocked" fact (a pre-filter χ drop is a real χ block) and records no evaluations,
                // attempts or detour values. Same delegate, same χ, same floor -> same verdict and
                // same cost in both stages, so the simulation is unchanged; only the record is.
                bindModal(DrtInsertionSearch.class).toProvider(modalProvider(getter ->
                        SplitStageExtensiveInsertionSearch.create(drtCfg, getter,
                                () -> chiGate(getter, getter.get(ChiGateStats.class).prefilterRecorder())))).asEagerSingleton();

                // Record of the accepted parcel insertions (AcceptedInsertionLog). The native
                // scheduler, built exactly as DrtModeOptimizerQSimModule builds it (drt 2025.0; the
                // version is pinned by ChiGateStatsWiringTest), inside a wrapper that reads the
                // vehicle's schedule before and after a PARCEL insertion is written. The wrapped
                // scheduler decides and writes everything; the wrapper's gate sits on NO_OP and is
                // only asked for the value of the insertion taken.
                boolean scheduleWaitBeforeDrive = drtCfg.getPrebookingParams()
                        .map(p -> p.isScheduleWaitBeforeDrive()).orElse(false);
                bindModal(RequestInsertionScheduler.class).toProvider(modalProvider(getter -> {
                    MobsimTimer timer = getter.get(MobsimTimer.class);
                    return new RecordingRequestInsertionScheduler(
                            new DefaultRequestInsertionScheduler(getter.getModal(Fleet.class), timer,
                                    getter.getModal(TravelTime.class),
                                    getter.getModal(ScheduleTimingUpdater.class),
                                    getter.getModal(DrtTaskFactory.class),
                                    getter.getModal(StopTimeCalculator.class), scheduleWaitBeforeDrive),
                            chiGate(getter, ChiGateStats.NO_OP), getter.get(AcceptedInsertionLog.class),
                            timer::getTimeOfDay);
                })).asEagerSingleton();

                // Parcel-only pending queue: pax rejections stay native-immediate; parcels retry
                // until the global maxRequestAge OR their own per-request delivery window (M5).
                // Must be a singleton — it holds the shared pending-queue state.
                bindModal(DrtRequestInsertionRetryQueue.class).toProvider(modalProvider(getter -> {
                    Population population = getter.get(Population.class);
                    // STRICT (see ParcelAttributes): a parcel-person without a delivery window
                    // used to be treated as "never expires", silently disabling M5 for it.
                    Map<Id<Person>, Double> windowEndById = ParcelAttributes.windowEnds(population);
                    // NOT orElseGet(new DrtRequestInsertionRetryParams()): the MATSim default
                    // is maxRequestAge=0, i.e. NO RETRY. Substituting it would silently turn
                    // every chi-rejected parcel into a hard rejection, disable the M5 per-request
                    // delivery window this queue exists to enforce, and move the whole delta
                    // signal from segments_window_expired to segments_rejected_final — a wrong
                    // result with no crash. The params are installed by
                    // DrtConfigComposer.composeSharedUse (86400 s / 300 s); their absence means
                    // the Shared-Use config composition was skipped, which is a wiring bug.
                    DrtRequestInsertionRetryParams retryParams = drtCfg.getDrtRequestInsertionRetryParams()
                            .orElseThrow(() -> new IllegalStateException(
                                    "Shared-Use requires drtRequestInsertionRetryParams on mode '"
                                    + getMode() + "'. Call DrtConfigComposer.composeSharedUse(config)"
                                    + " before installing SharedUseModule."));
                    return new ParcelOnlyRetryQueue(retryParams, windowEndById);
                })).asEagerSingleton();
            }
        });
    }

    /**
     * The passenger/parcel stop durations (spec 2026-11-17 section 4.4). Parcels: depot load and
     * door dwell from the snapshots under both settings. Passengers: {@code legacy} = the configured
     * stop duration (60 s) to board and 0 s to alight, as before the key; {@code harmann} = 28 s /
     * 18 s.
     */
    SharedUseStopDurationProvider stopDurationProvider(Map<Id<Person>, Integer> parcelLoadById,
                                                       Map<Id<Person>, Double> parcelDwellById) {
        return switch (paxStopTimes) {
            case LEGACY -> new SharedUseStopDurationProvider(drtCfg.getStopDuration(),
                    parcelLoadById, parcelDwellById);
            case HARMANN -> new SharedUseStopDurationProvider(PaxStopTimes.BOARDING_S, PaxStopTimes.ALIGHTING_S,
                    parcelLoadById, parcelDwellById);
        };
    }

    /**
     * Pickups and dropoffs at one stop in parallel ({@code max(durations)}), under the parcel floor
     * {@link SharedUse#PARCEL_STOP_FLOOR_S}: {@code legacy} floors EVERY stop (the native adapter,
     * as before the key), {@code harmann} only stops that serve a parcel, so a passenger-only stop
     * keeps its 28 s / 18 s. The χ-gate ({@link #chiGate}) nets out the same floor.
     */
    StopTimeCalculator stopTimeCalculator(PassengerStopDurationProvider provider) {
        if (depotLoading == DepotLoading.ADDITIVE) {
            // SU-03: segments at one stop load one after the other (SharedUseStopTimeCalculator); the
            // floor rules per paxStopTimes are the same as below.
            SharedUseStopTimeCalculator additive = new SharedUseStopTimeCalculator(provider,
                    SharedUse.PARCEL_STOP_FLOOR_S, true);
            return switch (paxStopTimes) {
                case LEGACY -> new MinimumStopDurationAdapter(additive, SharedUse.PARCEL_STOP_FLOOR_S);
                case HARMANN -> additive;
            };
        }
        // depotLoading=parallel: the B4 chain, object for object (byte-identical off state).
        ParallelStopTimeCalculator parallel = new ParallelStopTimeCalculator(provider);
        return switch (paxStopTimes) {
            case LEGACY -> new MinimumStopDurationAdapter(parallel, SharedUse.PARCEL_STOP_FLOOR_S);
            case HARMANN -> new ParcelFloorStopTimeCalculator(parallel, SharedUse.PARCEL_STOP_FLOOR_S);
        };
    }

    /**
     * The χ-gate around the native {@link DefaultInsertionCostCalculator} (constructed exactly as
     * {@code DrtModeOptimizerQSimModule} does), recording into {@code stats}.
     */
    private ChiGateInsertionCostCalculator chiGate(ModalProviders.InstanceGetter<DvrpMode> getter,
                                                   ChiGateStats stats) {
        return chiGate(new DefaultInsertionCostCalculator(
                        getter.getModal(CostCalculationStrategy.class),
                        drtCfg.addOrGetDrtOptimizationConstraintsParams()
                                .addOrGetDefaultDrtOptimizationConstraintsSet()),
                getter.getModal(DvrpLoadType.class), stats,
                // marginal: the modal StopTimeCalculator bound above - the one MATSim's insertion search
                // prices the candidates with - so the netted dwell change is the schedule's own
                chiGateForm == ChiGateForm.MARGINAL ? getter.getModal(StopTimeCalculator.class) : null);
    }

    /** The χ-gate around {@code delegate} under {@code chiGateForm=legs} (no stop-time calculator needed). */
    ChiGateInsertionCostCalculator chiGate(InsertionCostCalculator delegate, DvrpLoadType loadType,
                                           ChiGateStats stats) {
        return chiGate(delegate, loadType, stats, null);
    }

    /**
     * The χ-gate around {@code delegate}; package-private so a test can check its floor per setting.
     * {@code stopTimes} is required under {@code chiGateForm=marginal}, ignored under {@code legs}.
     */
    ChiGateInsertionCostCalculator chiGate(InsertionCostCalculator delegate, DvrpLoadType loadType,
                                           ChiGateStats stats, StopTimeCalculator stopTimes) {
        // The SAME floor the stop-time calculator above applies to parcel stops, from the one
        // constant. NOT drtCfg.getStopDuration(): under paxStopTimes=harmann that is the 28 s
        // passenger boarding time, and the gate would silently net a dwell the schedule never
        // contained (spec 2026-11-17 section 4.4).
        return new ChiGateInsertionCostCalculator(delegate, chiThreshold, loadType,
                SharedUse.PARCEL_STOP_FLOOR_S, stats, chiGateForm, stopTimes);
    }
}
