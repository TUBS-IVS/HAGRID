package hagrid.lausitz.drt;

import org.matsim.api.core.v01.TransportMode;
import org.matsim.contrib.common.zones.systems.grid.square.SquareGridZoneSystemParams;
import org.matsim.contrib.drt.optimizer.DrtRequestInsertionRetryParams;
import org.matsim.contrib.drt.optimizer.constraints.DrtOptimizationConstraintsParams;
import org.matsim.contrib.drt.optimizer.constraints.DrtOptimizationConstraintsSetImpl;
import org.matsim.contrib.drt.optimizer.insertion.extensive.ExtensiveInsertionSearchParams;
import org.matsim.contrib.drt.optimizer.rebalancing.RebalancingParams;
import org.matsim.contrib.drt.optimizer.rebalancing.mincostflow.MinCostFlowRebalancingStrategyParams;
import org.matsim.contrib.drt.run.DrtConfigGroup;
import org.matsim.contrib.drt.run.DrtConfigs;
import org.matsim.contrib.drt.run.MultiModeDrtConfigGroup;
import org.matsim.contrib.drt.run.MultiModeDrtModule;
import org.matsim.contrib.dvrp.load.DvrpLoadParams;
import org.matsim.contrib.dvrp.run.DvrpConfigGroup;
import org.matsim.contrib.dvrp.run.DvrpModule;
import org.matsim.contrib.dvrp.run.DvrpQSimComponents;
import org.matsim.core.config.Config;
import org.matsim.core.config.ConfigUtils;
import org.matsim.core.config.groups.QSimConfigGroup;
import org.matsim.core.config.groups.ReplanningConfigGroup;
import org.matsim.core.config.groups.ScoringConfigGroup;
import org.matsim.core.controler.Controler;

import hagrid.lausitz.drt.fare.DrtFareSettings;
import hagrid.lausitz.shareduse.SharedUse;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Composes the native Lausitz DRT configuration into a HAGRID {@link Config},
 * with a deliberate divergence from the native setup: full DVRP simulation
 * (real dispatched fleet). Rail intermodality is added by
 * {@link LausitzDrtConfigurator} (when a rail schedule is configured), not here.
 * Parameter values mirror matsim-lausitz
 * {@code LausitzDrtScenario}/{@code DrtAndIntermodalityOptions}.
 */
public final class DrtConfigComposer {

    private static final org.apache.logging.log4j.Logger LOG =
            org.apache.logging.log4j.LogManager.getLogger(DrtConfigComposer.class);

    // Native Lausitz DRT parameters (verbatim).
    static final double STOP_DURATION_S = 60.0;
    private static final double MAX_WAIT_TIME_S = 1200.0;
    static final double MAX_TRAVEL_TIME_ALPHA = 1.5;
    static final double MAX_TRAVEL_TIME_BETA_S = 1200.0;

    // Depot-dispatching rebalancing (PoC defaults).
    private static final double ZONE_CELL_SIZE_M = 2000.0;
    public static final int REBALANCE_INTERVAL_S = 1800;
    public static final int DEMAND_ESTIMATION_PERIOD_S = 1800;

    // Homing (end-of-day return to depot) with the DRT operating window OFF: the values of
    // ServiceWindow.OFF, which the preprocessing (fleet t_0/t_1), the runner and run_metadata.json all
    // read. With the window on, ServiceWindow takes over (audit DRT-01: one source).
    /** Service end of the DRT fleet with the operating window off. */
    public static final double SERVICE_END_S = 86400.0;
    /**
     * The depot target switches on at serviceEnd - 5400 s (22:30). Only THAT rebalancing tick moves
     * vehicles: MATSim's minServiceTime (3600 s default) excludes every vehicle at 23:00 and 23:30
     * (see ReturnToDepotTargetCalculator).
     */
    public static final double HOMING_RETURN_WINDOW_S = 5400.0;
    /** Simulation time at which vehicles start homing (81000 s = 22:30). */
    public static final double HOMING_START_S = SERVICE_END_S - HOMING_RETURN_WINDOW_S;

    private DrtConfigComposer() {}

    /**
     * Composes DRT config groups into {@code config} and also registers a
     * {@link ScoringConfigGroup.ModeParams} for the {@code drt} leg mode so that
     * CharyparNagel scoring does not crash on the first scored DRT leg.
     *
     * @param drtThreads {@code DrtConfigGroup.numberOfThreads} of the DRT group created here
     *                   (not applied to a pre-existing group, see the warning below)
     */
    public static void composeConfig(Config config, String serviceAreaShp, String fleetFile,
                                     int drtThreads) {
        DvrpConfigGroup dvrp = ConfigUtils.addOrGetModule(config, DvrpConfigGroup.class);
        dvrp.setNetworkModes(Set.of(TransportMode.drt));

        MultiModeDrtConfigGroup multi = ConfigUtils.addOrGetModule(config, MultiModeDrtConfigGroup.class);
        if (multi.getModalElements().isEmpty()) {
            DrtConfigGroup drt = new DrtConfigGroup();
            drt.setMode(TransportMode.drt);
            drt.setOperationalScheme(DrtConfigGroup.OperationalScheme.serviceAreaBased);
            drt.setStopDuration(STOP_DURATION_S);
            drt.setSimulationType(DrtConfigGroup.SimulationType.fullSimulation);
            drt.setDrtServiceAreaShapeFile(serviceAreaShp);
            drt.setVehiclesFile(fleetFile);
            drt.setNumberOfThreads(drtThreads);

            DrtOptimizationConstraintsParams constraints = drt.addOrGetDrtOptimizationConstraintsParams();
            DrtOptimizationConstraintsSetImpl set =
                    constraints.addOrGetDefaultDrtOptimizationConstraintsSet();
            set.maxWaitTime = MAX_WAIT_TIME_S;
            set.maxTravelTimeAlpha = MAX_TRAVEL_TIME_ALPHA;
            set.maxTravelTimeBeta = MAX_TRAVEL_TIME_BETA_S;

            drt.setDrtInsertionSearchParams(new ExtensiveInsertionSearchParams());

            // Demand-based MinCostFlow rebalancing (idle vehicles flow toward demand;
            // balanced zones keep their vehicles -> "stay put" emerges naturally).
            RebalancingParams rebalancing = new RebalancingParams();
            rebalancing.setInterval(REBALANCE_INTERVAL_S);
            // Rebalancing zones: square grid over the service area, targeting the most central
            // link. In matsim 2025.0 the zone system + target-link selection live on
            // RebalancingParams (were DrtZoneSystemParams on the DRT group in PR3552).
            rebalancing.setTargetLinkSelection(RebalancingParams.TargetLinkSelection.mostCentral);
            SquareGridZoneSystemParams gridParams = new SquareGridZoneSystemParams();
            gridParams.setCellSize(ZONE_CELL_SIZE_M);
            rebalancing.addParameterSet(gridParams);

            MinCostFlowRebalancingStrategyParams mcf = new MinCostFlowRebalancingStrategyParams();
            mcf.setRebalancingTargetCalculatorType(
                    MinCostFlowRebalancingStrategyParams.RebalancingTargetCalculatorType.EstimatedDemand);
            mcf.setZonalDemandEstimatorType(
                    MinCostFlowRebalancingStrategyParams.ZonalDemandEstimatorType.PreviousIterationDemand);
            mcf.setDemandEstimationPeriod(DEMAND_ESTIMATION_PERIOD_S);
            // alpha/beta ARE live (corrected 2026-11-18, checked against the MATSim 2025.0 JAR;
            // the comment here used to call them dead config). ReturnToDepotRebalancingModule
            // replaces the RebalancingTargetCalculator with a plain
            // DemandEstimatorAsTargetCalculator, but MinCostFlowRebalancingStrategy still applies
            // floor(alpha * target + beta) to whatever target that calculator returns - the daytime
            // demand targets and the evening depot targets alike. The defaults are NaN, so do NOT
            // remove these two lines. alpha=1, beta=0 keeps the targets as computed; tuning them
            // has to look at day and evening targets separately, both run through these values.
            mcf.setTargetAlpha(1.0);
            mcf.setTargetBeta(0.0);
            rebalancing.addParameterSet(mcf);
            drt.addParameterSet(rebalancing);

            multi.addParameterSet(drt);
        } else {
            // Not reached by any HAGRID run today (the native Lausitz config carries no DRT
            // group). If it ever is, the pre-existing group is used as is -- which silently
            // drops everything above, so say so.
            LOG.warn("MultiModeDrtConfigGroup already holds {} DRT mode(s) {} - HAGRID DRT composition"
                            + " SKIPPED (service area, fleet file, maxWaitTime, rebalancing are NOT set"
                            + " from HAGRID; the pre-existing group is used as is)",
                    multi.getModalElements().size(),
                    multi.getModalElements().stream().map(DrtConfigGroup::getMode).toList());
        }

        composeQsimAndDrtScoring(config);

        // Staging activity + drt scoring/routing params (core helper, not Lausitz-specific).
        DrtConfigs.adjustMultiModeDrtConfig(multi, config.scoring(), config.routing());

        // Offer drt in mode choice.
        List<String> modes = new ArrayList<>(List.of(config.subtourModeChoice().getModes()));
        if (!modes.contains(TransportMode.drt)) {
            modes.add(TransportMode.drt);
            config.subtourModeChoice().setModes(modes.toArray(new String[0]));
        }
    }

    /**
     * Runner key {@code drtOff} (spec 2026-11-17 section 4.11, Teilplan C task C9): the non-DRT half of
     * {@link #composeConfig}, so that the control arm differs from the DRT arm only in the DRT sections. Adds
     * no dvrp group, no DRT mode and does not offer drt in mode choice; keeps what {@link #composeConfig} sets
     * outside them - the qsim start-time interpretation, the drt leg-mode scoring params and the
     * {@code drt interaction} activity params (inert without a drt leg), in the same order - so qsim and
     * scoring stay identical to the DRT arm.
     */
    public static void composeConfigWithoutDrt(Config config) {
        if (config.getModules().containsKey(MultiModeDrtConfigGroup.GROUP_NAME)
                || config.getModules().containsKey(DvrpConfigGroup.GROUP_NAME)) {
            throw new IllegalStateException("drtOff: the config already carries a DRT/DVRP group - the control"
                    + " run without DRT cannot be composed on top of it");
        }
        composeQsimAndDrtScoring(config);
        // the staging-activity entry of DrtConfigs.adjustMultiModeDrtConfig, for the one mode the DRT arm has
        DrtConfigGroup stagingOnly = new DrtConfigGroup();
        stagingOnly.setMode(TransportMode.drt);
        DrtConfigs.adjustDrtConfig(stagingOnly, config.scoring(), config.routing());
    }

    /** The qsim and scoring part of {@link #composeConfig}, shared with {@link #composeConfigWithoutDrt}. */
    private static void composeQsimAndDrtScoring(Config config) {
        // DynAgents need only the start time.
        config.qsim().setSimStarttimeInterpretation(QSimConfigGroup.StarttimeInterpretation.onlyUseStarttime);

        // Register drt leg-mode scoring params so CharyparNagel scorer does not crash.
        // DrtConfigs.adjustMultiModeDrtConfig only adds the staging-activity entry, not the leg mode.
        // Guard: pt params may not exist in a DRT-only setup.
        ScoringConfigGroup scoring = config.scoring();
        if (!scoring.getModes().containsKey(TransportMode.drt)) {
            ScoringConfigGroup.ModeParams drtParams = new ScoringConfigGroup.ModeParams(TransportMode.drt);
            ScoringConfigGroup.ModeParams ptParams = scoring.getModes().get(TransportMode.pt);
            if (ptParams != null) {
                drtParams.setConstant(ptParams.getConstant()); // align drt ASC with pt when present
            }
            drtParams.setMarginalUtilityOfTraveling(-0.0);
            scoring.addModeParams(drtParams);
        }
    }

    /**
     * Runner key {@code drtAscOffset} (spec 2026-11-17 section 4.2, default 0): sets the drt ASC to
     * the pt ASC plus {@code offset} (utils, i.e. EUR per trip at marginal utility of money 1); the
     * pt ASC itself is not touched. Call AFTER {@link #composeConfig}, before the Controler reads the
     * config. {@code offset == 0} leaves the config untouched, so the composed drt ASC stays the
     * pt ASC bit for bit (the state before the key).
     *
     * @throws IllegalStateException when {@code offset != 0} and the config has no pt or no drt
     *                               scoring params to offset from / into
     */
    public static void applyDrtAscOffset(Config config, double offset) {
        if (offset == 0.0) {
            return;
        }
        ScoringConfigGroup.ModeParams ptParams = config.scoring().getModes().get(TransportMode.pt);
        ScoringConfigGroup.ModeParams drtParams = config.scoring().getModes().get(TransportMode.drt);
        if (ptParams == null || drtParams == null) {
            throw new IllegalStateException("drtAscOffset=" + offset + " is set but the config has no "
                    + (ptParams == null ? "pt" : "drt") + " scoring params (pt ASC + offset is undefined)");
        }
        drtParams.setConstant(ptParams.getConstant() + offset);
        LOG.info("drtAscOffset={}: drt ASC {} = pt ASC {} + offset", offset, drtParams.getConstant(),
                ptParams.getConstant());
    }

    /**
     * Runner key {@code paxStopTimes} (spec 2026-11-17 section 4.4), config half. Call AFTER
     * {@link #composeConfig}, before the Controler reads the config. {@code legacy} leaves the config
     * untouched (stop duration 60 s, the state before the key). {@code harmann} sets the configured
     * stop duration to the boarding time {@link PaxStopTimes#BOARDING_S}: that is what the native
     * readers of {@code DrtConfigGroup.getStopDuration()} that stay live get (the
     * {@code maxWaitTime >= stopDuration} consistency check); the stop-time bindings themselves are
     * replaced ({@link #installPaxStopTimes}, or {@code SharedUseModule} in 1c), and nothing of ours
     * reads the configured value as a parcel floor any more ({@code SharedUse.PARCEL_STOP_FLOOR_S}).
     */
    public static void applyPaxStopTimes(Config config, PaxStopTimes paxStopTimes) {
        if (paxStopTimes == PaxStopTimes.LEGACY) {
            return;
        }
        for (DrtConfigGroup drt : MultiModeDrtConfigGroup.get(config).getModalElements()) {
            drt.setStopDuration(PaxStopTimes.BOARDING_S);
        }
        LOG.info("paxStopTimes={}: boarding {} s, alighting {} s in parallel; configured DRT stopDuration = {} s",
                paxStopTimes.key(), PaxStopTimes.BOARDING_S, PaxStopTimes.ALIGHTING_S, PaxStopTimes.BOARDING_S);
    }

    /**
     * Runner key {@code paxStopTimes}, binding half for the Baseline and 1d: under {@code harmann} adds
     * a {@link PaxStopTimesModule} (28 s / 18 s in parallel) after {@link #installModules}; under
     * {@code legacy} adds nothing, so the native bindings stay. 1c does not call this:
     * {@code SharedUseModule} takes the setting itself.
     *
     * @return whether a module was added
     */
    public static boolean installPaxStopTimes(Controler controler, PaxStopTimes paxStopTimes) {
        return installPaxStopTimes(controler::addOverridingModule, paxStopTimes);
    }

    /** {@link #installPaxStopTimes(Controler, PaxStopTimes)} with the Controler's addOverridingModule split out. */
    public static boolean installPaxStopTimes(
            java.util.function.Consumer<org.matsim.core.controler.AbstractModule> addOverridingModule,
            PaxStopTimes paxStopTimes) {
        if (paxStopTimes == PaxStopTimes.LEGACY) {
            return false;
        }
        addOverridingModule.accept(new PaxStopTimesModule(TransportMode.drt));
        return true;
    }

    /**
     * Value check of the runner keys {@code drtMaxDetourAlpha} (0 = off, else finite and &gt;= 1, the
     * native {@code @DecimalMin("1.0")}) and {@code drtMaxAbsoluteDetourS} (0 = off, else finite and
     * &gt; 0; the native default "off" is +Infinity, which the key spells 0).
     */
    public static void checkPassengerDetourLimit(double maxDetourAlpha, double maxAbsoluteDetourS) {
        if (!Double.isFinite(maxDetourAlpha) || (maxDetourAlpha != 0.0 && maxDetourAlpha < 1.0)) {
            throw new IllegalArgumentException("drtMaxDetourAlpha must be 0 (off) or finite and >= 1: "
                    + maxDetourAlpha);
        }
        if (!Double.isFinite(maxAbsoluteDetourS) || maxAbsoluteDetourS < 0.0) {
            throw new IllegalArgumentException("drtMaxAbsoluteDetourS must be finite and >= 0 (0 = off): "
                    + maxAbsoluteDetourS);
        }
    }

    /** Whether either detour key is on. */
    static boolean passengerDetourLimitOn(double maxDetourAlpha, double maxAbsoluteDetourS) {
        return maxDetourAlpha != 0.0 || maxAbsoluteDetourS != 0.0;
    }

    /**
     * Runner keys {@code drtMaxDetourAlpha} / {@code drtMaxAbsoluteDetourS} (spec 2026-11-17 section
     * 4.12), config half. Both 0 (default) leaves the config untouched: one default constraint set
     * for everybody, the state before the keys. Otherwise adds, per DRT mode, the named set
     * {@link PersonTypeConstraintSetChooser#PASSENGER_SET}: a copy of every parameter of the default
     * set, plus {@code maxDetourAlpha = alpha, maxDetourBeta = 0} (alpha on) and
     * {@code maxAbsoluteDetour = absolute} (absolute on). drt 2025.0
     * ({@code DefaultDrtRouteConstraintsCalculator}) bounds the in-vehicle time by
     * {@code direct + min(maxAbsoluteDetour, max(minimumAllowedDetour, direct * (maxDetourAlpha - 1)
     * + maxDetourBeta))} (the code and bytecode use {@code maxDetourAlpha - 1}; the native Javadoc
     * above that method misprints it as {@code 1 - maxDetourAlpha}), so 2 / 900 gives
     * {@code min(2 * direct, direct + 900)}. The travel-time
     * bound (1.5 x direct + 1200 s from the booking) stays in both sets. The default set stays as it
     * is: parcels keep it ({@link PersonTypeConstraintSetChooser}).
     *
     * <p>Call AFTER every change to the default set (the copy is a snapshot; LausitzDrtConfigurator
     * sets maxWalkDistance inside the scenario build, before this), before the Controler reads the
     * config. The binding half is {@link #installPassengerDetourLimit}.
     *
     * @return whether a set was added
     * @throws IllegalStateException when a set of that name already exists
     */
    public static boolean applyPassengerDetourLimit(Config config, double maxDetourAlpha, double maxAbsoluteDetourS) {
        return applyPassengerDetourLimit(config, maxDetourAlpha, maxAbsoluteDetourS, PICKUP_DELAY_OFF);
    }

    /** {@code drtMaxPickupDelayS} off: the native {@code maxAllowedPickupDelay} default. */
    public static final double PICKUP_DELAY_OFF = Double.POSITIVE_INFINITY;

    /**
     * Value check of the runner key {@code drtMaxPickupDelayS}: {@link #PICKUP_DELAY_OFF} (+Infinity,
     * the default) or finite and &gt;= 0; a finite value needs a passenger set, i.e.
     * {@code drtMaxDetourAlpha} or {@code drtMaxAbsoluteDetourS} on ({@link #passengerDetourLimitOn}),
     * because it only acts through that set.
     */
    public static void checkPassengerPickupDelay(double maxDetourAlpha, double maxAbsoluteDetourS,
                                                 double maxPickupDelayS) {
        if (maxPickupDelayS == PICKUP_DELAY_OFF) {
            return;
        }
        if (!Double.isFinite(maxPickupDelayS) || maxPickupDelayS < 0.0) {
            throw new IllegalArgumentException("drtMaxPickupDelayS must be finite and >= 0 (absent = off): "
                    + maxPickupDelayS);
        }
        if (!passengerDetourLimitOn(maxDetourAlpha, maxAbsoluteDetourS)) {
            throw new IllegalArgumentException("drtMaxPickupDelayS=" + maxPickupDelayS + " requires"
                    + " drtMaxDetourAlpha > 0 or drtMaxAbsoluteDetourS > 0: it bounds the passenger"
                    + " constraint set those keys create");
        }
    }

    /**
     * As {@link #applyPassengerDetourLimit(Config, double, double)}, plus runner key
     * {@code drtMaxPickupDelayS} (spec 2026-11-17 section 4.12, fix round B5): a finite value goes
     * into the passenger set only, as {@code maxAllowedPickupDelay}; parcels (default set) keep +Inf,
     * also on retries. {@link #PICKUP_DELAY_OFF} = the native default, the state before the key.
     *
     * <p>Why it exists: drt 2025.0 enforces the ride bound exactly only for the request being
     * inserted. At acceptance {@code DefaultOfferAcceptor} fixes the passenger's dropoff deadline at
     * {@code min(latestStart, offeredPickup + maxPickupDelay) + maxRide}; with +Inf that is
     * {@code latestStart + maxRide}, so later insertions may stretch an accepted passenger's ride by
     * up to {@code latestStart - actualPickup} (at most maxWaitTime = 1200 s) above
     * {@code min(2 x direct, direct + 900)}. With delta = this key the overshoot is at most delta.
     *
     * <p>Trade-off: it also freezes every booked pickup within delta of the time offered at
     * booking (a later insertion may not delay it more), which changes pooling, detours chosen and
     * rejections, not only the ride bound. Off by default; enabling it is a user decision.
     */
    public static boolean applyPassengerDetourLimit(Config config, double maxDetourAlpha, double maxAbsoluteDetourS,
                                                    double maxPickupDelayS) {
        checkPassengerDetourLimit(maxDetourAlpha, maxAbsoluteDetourS);
        checkPassengerPickupDelay(maxDetourAlpha, maxAbsoluteDetourS, maxPickupDelayS);
        if (!passengerDetourLimitOn(maxDetourAlpha, maxAbsoluteDetourS)) {
            return false;
        }
        for (DrtConfigGroup drt : MultiModeDrtConfigGroup.get(config).getModalElements()) {
            DrtOptimizationConstraintsParams params = drt.addOrGetDrtOptimizationConstraintsParams();
            if (params.getDrtOptimizationConstraintsSets().stream()
                    .anyMatch(s -> PersonTypeConstraintSetChooser.PASSENGER_SET.equals(s.name))) {
                throw new IllegalStateException("DRT mode '" + drt.getMode() + "' already has a constraint set '"
                        + PersonTypeConstraintSetChooser.PASSENGER_SET + "'");
            }
            DrtOptimizationConstraintsSetImpl passenger = new DrtOptimizationConstraintsSetImpl();
            // every parameter of the default set, by name, so a parameter added to the set later is copied too
            params.addOrGetDefaultDrtOptimizationConstraintsSet().getParams().forEach(passenger::addParam);
            passenger.name = PersonTypeConstraintSetChooser.PASSENGER_SET;
            if (maxDetourAlpha != 0.0) {
                passenger.maxDetourAlpha = maxDetourAlpha;
                passenger.maxDetourBeta = 0.0;
            }
            if (maxAbsoluteDetourS != 0.0) {
                passenger.maxAbsoluteDetour = maxAbsoluteDetourS;
            }
            if (maxPickupDelayS != PICKUP_DELAY_OFF) {
                passenger.maxAllowedPickupDelay = maxPickupDelayS;
            }
            params.addParameterSet(passenger);
            LOG.info("drtMaxDetourAlpha={} drtMaxAbsoluteDetourS={} drtMaxPickupDelayS={}: mode '{}' constraint set"
                            + " '{}' (passengers) = default set + maxDetourAlpha={} maxDetourBeta={} maxAbsoluteDetour={}"
                            + " maxAllowedPickupDelay={}; parcels keep 'default'",
                    maxDetourAlpha, maxAbsoluteDetourS, maxPickupDelayS, drt.getMode(), passenger.name,
                    passenger.maxDetourAlpha, passenger.maxDetourBeta, passenger.maxAbsoluteDetour,
                    passenger.maxAllowedPickupDelay);
        }
        return true;
    }

    /**
     * Runner keys {@code drtMaxDetourAlpha} / {@code drtMaxAbsoluteDetourS}, binding half, for every
     * arm (1c included): when on, adds one {@link PersonTypeConstraintSetChooser.Module} per DRT mode
     * after {@link #installModules}; when off adds nothing, so the native chooser (default set for
     * every request) stays bound. Needs {@link #applyPassengerDetourLimit} on the config first (the
     * module fails at install otherwise).
     *
     * @return whether a module was added
     */
    public static boolean installPassengerDetourLimit(Controler controler, double maxDetourAlpha,
                                                      double maxAbsoluteDetourS) {
        return installPassengerDetourLimit(controler.getConfig(), controler::addOverridingModule,
                maxDetourAlpha, maxAbsoluteDetourS);
    }

    /** {@link #installPassengerDetourLimit(Controler, double, double)} with the Controler split out. */
    public static boolean installPassengerDetourLimit(Config config,
            java.util.function.Consumer<org.matsim.core.controler.AbstractModule> addOverridingModule,
            double maxDetourAlpha, double maxAbsoluteDetourS) {
        checkPassengerDetourLimit(maxDetourAlpha, maxAbsoluteDetourS);
        if (!passengerDetourLimitOn(maxDetourAlpha, maxAbsoluteDetourS)) {
            return false;
        }
        for (DrtConfigGroup drt : MultiModeDrtConfigGroup.get(config).getModalElements()) {
            addOverridingModule.accept(new PersonTypeConstraintSetChooser.Module(drt));
        }
        return true;
    }

    /**
     * SHAREDUSE (cargo-hitching) additions on top of the composed baseline DRT config
     * (call AFTER {@link #composeConfig}). Applies:
     * <ul>
     *   <li>a native 2D {@code IntegersLoadType} via {@code DvrpLoadParams}: the fleet
     *       XML capacity scalar maps to {@code "passengers"} (seats), plus a separate
     *       {@code "parcels"} dimension (the per-vehicle 20-slot capacity is injected in
     *       {@code SharedUseModule} via a {@code DvrpLoadFromFleet} override);</li>
     *   <li>an all-day request-retry window so rejected (parcel) requests stay pending
     *       until day end — Task 5's {@code ParcelOnlyRetryQueue} narrows this to the
     *       per-request M5 delivery window on top of this global ceiling;</li>
     *   <li>a selector-only ({@code ChangeExpBeta}) replanning strategy for the parcel
     *       subpopulation: parcel-persons are static, so no plan innovation;</li>
     *   <li>non-scoring parcel activity types (depot + delivery segment).</li>
     * </ul>
     */
    public static void composeSharedUse(Config config) {
        DrtConfigGroup drt = MultiModeDrtConfigGroup.get(config).getModalElements().iterator().next();

        // 2D load: two dimensions built into an IntegersLoadType by DvrpLoadModule.
        DvrpLoadParams load = drt.addOrGetLoadParams();          // param set "load"
        load.setDimensions(List.of("passengers", "parcels"));
        load.setMapFleetCapacity("passengers");                  // fleet XML scalar -> seats
        load.setDefaultRequestDimension("passengers");           // pax legs carry no load attributes

        // All-day pending window (global ceiling); per-request window is Task 5's queue concern.
        DrtRequestInsertionRetryParams retry = new DrtRequestInsertionRetryParams();
        retry.setRetryInterval(300);
        retry.setMaxRequestAge(86400.0);
        drt.addParameterSet(retry);

        // Parcel subpopulation: pure selector, no innovation.
        ReplanningConfigGroup.StrategySettings parcelSelector = new ReplanningConfigGroup.StrategySettings();
        parcelSelector.setStrategyName("ChangeExpBeta");
        parcelSelector.setSubpopulation(SharedUse.PARCEL_SUBPOPULATION);
        parcelSelector.setWeight(1.0);
        config.replanning().addStrategySettings(parcelSelector);

        // Non-scoring parcel activity types.
        for (String actType : List.of(SharedUse.ACT_DEPOT, SharedUse.ACT_DELIVERY)) {
            ScoringConfigGroup.ActivityParams params = new ScoringConfigGroup.ActivityParams(actType);
            params.setScoringThisActivityAtAll(false);
            config.scoring().addActivityParams(params);
        }
    }

    /** As {@link #installModules(Controler, DrtFareSettings)} with the native fares. */
    public static void installModules(Controler controler) {
        installModules(controler, DrtFareSettings.NATIVE);
    }

    /**
     * Installs DVRP + DRT and the fares.
     *
     * @param fares runner keys {@code drtFare}, {@code drtFareBSurchargeEur}, {@code parcelFareExempt};
     *              {@link DrtFareSettings#NATIVE} leaves the native fare binding untouched
     */
    public static void installModules(Controler controler, DrtFareSettings fares) {
        Config config = controler.getConfig();
        controler.addOverridingModule(new DvrpModule());
        controler.addOverridingModule(new MultiModeDrtModule());
        controler.configureQSimComponents(
                DvrpQSimComponents.activateAllModes(MultiModeDrtConfigGroup.get(config)));
        installFares(controler, fares);
    }

    /**
     * The fare half of {@link #installModules(Controler, DrtFareSettings)}.
     *
     * @return whether a fare-handler override was added on top of the native PtAndDrtFareModule
     *         (never for {@link DrtFareSettings#isNative()})
     * @throws IllegalStateException when {@code fares} is not native but the PtAndDrtFareModule is
     *                               not installed (there is no handler to replace)
     */
    static boolean installFares(Controler controler, DrtFareSettings fares) {
        return installFares(controler.getConfig(), controler::addOverridingModule, fares);
    }

    /**
     * {@link #installFares(Controler, DrtFareSettings)} with the Controler split into its config and
     * its {@code addOverridingModule}, so a test can build an injector from exactly the modules
     * this path adds, in order.
     */
    static boolean installFares(Config config,
                                java.util.function.Consumer<org.matsim.core.controler.AbstractModule> addOverridingModule,
                                DrtFareSettings fares) {
        // PT/DRT fares: the native PtAndDrtFareModule prices DRT exactly like PT (VVO zone /
        // Deutschlandtarif from the ptFare config, composed in LausitzDrtConfigurator) and caps
        // chained DRT+PT rides via the fare upper bound — without it pt AND drt ride monetarily
        // free while car pays per km, making drt structurally over-attractive in mode choice.
        // Guarded: the module touches the pt scoring ModeParams at install time, so only add it
        // when fares are composed AND pt params exist (both true on the Lausitz paths).
        // NOTE: check module PRESENCE without addOrGetModule — materialising an EMPTY
        // PtFareConfigGroup fails MATSim's consistency check ("No parameter sets found").
        org.matsim.core.config.ConfigGroup ptFare = config.getModules()
                .get(org.matsim.contrib.vsp.pt.fare.PtFareConfigGroup.MODULE_NAME);
        boolean faresComposed = ptFare != null && !ptFare.getParameterSets(
                org.matsim.contrib.vsp.pt.fare.FareZoneBasedPtFareParams.SET_TYPE).isEmpty();
        boolean ptScoringPresent = config.scoring().getModes().containsKey(TransportMode.pt);
        if (faresComposed && ptScoringPresent) {
            addOverridingModule.accept(new org.matsim.drt.PtAndDrtFareModule());
            LOG.info("PtAndDrtFareModule installed - drt is fared like pt (VVO zone / Deutschlandtarif).");
            java.util.Optional<org.matsim.core.controler.AbstractModule> override = fareOverride(fares);
            if (override.isEmpty()) {
                return false;
            }
            // added after PtAndDrtFareModule: the later overriding module wins the PtFareHandler key
            addOverridingModule.accept(override.get());
            LOG.info("drtFare={} parcelFareExempt={} drtFareBSurchargeEur={}: fare handler {} replaces the"
                            + " native ChainedPtAndDrtFareHandler",
                    fares.tariff().key(), fares.parcelFareExempt(), fares.surchargeBEur(),
                    fares.handlerClass().getSimpleName());
            return true;
        } else if (!fares.isNative()) {
            throw new IllegalStateException("drtFare=" + fares.tariff().key() + " parcelFareExempt="
                    + fares.parcelFareExempt() + " is set but the PtAndDrtFareModule is not installed"
                    + " (faresComposed=" + faresComposed + ", ptScoringParams=" + ptScoringPresent
                    + "), so there is no fare handler to replace");
        } else {
            // Skipping is a MODE-CHOICE-CHANGING outcome, not a detail: drt and pt then ride
            // monetarily free while car keeps paying per km, which is exactly the asymmetry this
            // module exists to remove. Say which precondition failed - silently taking this
            // branch is how a run ends up with structurally over-attractive drt.
            LOG.warn("PtAndDrtFareModule NOT installed (faresComposed={}, ptScoringParams={}):"
                    + " drt and pt ride MONETARILY FREE while car pays per km, so mode choice is"
                    + " biased toward drt. Expected on the Lausitz paths is both true - check"
                    + " LausitzDrtConfigurator.composePtFareConfig and the base config's pt scoring.",
                    faresComposed, ptScoringPresent);
            return false;
        }
    }

    /**
     * Runner key {@code drtOff} (spec 2026-11-17 section 4.11, Teilplan C task C9): the fare half of
     * {@link #installModules(Controler, DrtFareSettings)} without DVRP, DRT and the rebalancing/homing modules
     * - the very same {@link #installFares} the DRT arm runs, so pt pays (and is refunded by the daily cap)
     * exactly as there. The PtAndDrtFareModule and its handler read only the pt fare and pt scoring config,
     * no DRT group.
     *
     * @return as {@link #installFares(Controler, DrtFareSettings)}
     * @throws IllegalStateException when the config carries a DRT mode or a dvrp group (the control run must
     *                               be composed with {@link #composeConfigWithoutDrt})
     */
    public static boolean installFaresWithoutDrt(Controler controler, DrtFareSettings fares) {
        return installFaresWithoutDrt(controler.getConfig(), controler::addOverridingModule, fares);
    }

    /** {@link #installFaresWithoutDrt(Controler, DrtFareSettings)} with the Controler split out (test seam). */
    static boolean installFaresWithoutDrt(Config config,
            java.util.function.Consumer<org.matsim.core.controler.AbstractModule> addOverridingModule,
            DrtFareSettings fares) {
        if (config.getModules().containsKey(MultiModeDrtConfigGroup.GROUP_NAME)
                || config.getModules().containsKey(DvrpConfigGroup.GROUP_NAME)) {
            throw new IllegalStateException("drtOff: fares-only installation on a config with a DRT/DVRP group ("
                    + config.getModules().keySet() + ") - a run with DRT installs its fares via installModules");
        }
        return installFares(config, addOverridingModule, fares);
    }

    /**
     * The overriding module that rebinds {@code PtFareHandler} to the handler {@code fares} asks
     * for and binds {@code fares} for it; empty for {@link DrtFareSettings#isNative()}, so the
     * native binding of the PtAndDrtFareModule stays untouched. The module's event-handler binding
     * points at the {@code PtFareHandler} key, so it follows the rebinding.
     */
    static java.util.Optional<org.matsim.core.controler.AbstractModule> fareOverride(DrtFareSettings fares) {
        if (fares.isNative()) {
            return java.util.Optional.empty();
        }
        return java.util.Optional.of(new org.matsim.core.controler.AbstractModule() {
            @Override
            public void install() {
                bind(DrtFareSettings.class).toInstance(fares);
                bind(org.matsim.contrib.vsp.pt.fare.PtFareHandler.class).to(fares.handlerClass());
            }
        });
    }

    /**
     * Installs DRT modules AND a {@link ReturnToDepotRebalancingModule} that
     * overrides the rebalancing target calculator with a time-switched one:
     * demand-based before {@code returnStart}, depot-targeting thereafter.
     *
     * @param depotCoords          depot coordinates in the network CRS
     * @param returnStart          simulation time (seconds) at which vehicles start homing
     * @param perDepotCapacity     parking capacity per depot: each depot zone pulls at most
     *                             this many vehicles, so MinCostFlow fills the nearest depot
     *                             and overflows to the next once full
     * @param demandEstimationPeriod  length of the demand-estimation window (seconds)
     */
    public static void installModules(Controler controler,
                                      java.util.List<org.matsim.api.core.v01.Coord> depotCoords,
                                      double returnStart,
                                      double perDepotCapacity,
                                      double demandEstimationPeriod) {
        installModules(controler, depotCoords, returnStart, perDepotCapacity, demandEstimationPeriod,
                DrtFareSettings.NATIVE);
    }

    /** As above, with the fares of {@link #installModules(Controler, DrtFareSettings)}; operating window off. */
    public static void installModules(Controler controler,
                                      java.util.List<org.matsim.api.core.v01.Coord> depotCoords,
                                      double returnStart,
                                      double perDepotCapacity,
                                      double demandEstimationPeriod,
                                      DrtFareSettings fares) {
        installModules(controler, depotCoords, returnStart, perDepotCapacity, demandEstimationPeriod, fares,
                ServiceWindow.OFF);
    }

    /**
     * As above, with the DRT operating window: on, the rebalancing module also rebinds the strategy to
     * {@link DepotHomingStrategy} from {@code window.homingStart()} (which {@code returnStart} must be);
     * the request and mode-choice side is {@link #installServiceWindow}.
     */
    public static void installModules(Controler controler,
                                      java.util.List<org.matsim.api.core.v01.Coord> depotCoords,
                                      double returnStart,
                                      double perDepotCapacity,
                                      double demandEstimationPeriod,
                                      DrtFareSettings fares,
                                      ServiceWindow window) {
        installModulesWithDepotZones(controler, depotCoords, returnStart, perDepotCapacity, demandEstimationPeriod,
                fares, window, false);
    }

    /**
     * As above, plus runner key {@code rebalancingDepotZones} (task B8b): true adds the cells holding a depot
     * (fleet start) link to the rebalancing zones ({@link RebalancingDepotZones}), in every arm (1c and 1d resolve
     * the zones and the strategy bound by {@link ReturnToDepotRebalancingModule}); false (default) = the state
     * before the key.
     *
     * <p>Own name, not an {@code installModules} overload (final review, B8b Minor 3): before B8b an 8-arg call
     * ending in {@code (window, boolean)} meant "record ticks"; with both boolean-tailed methods named
     * {@code installModules}, a stale call would have compiled with the other meaning.
     */
    public static void installModulesWithDepotZones(Controler controler,
                                                    java.util.List<org.matsim.api.core.v01.Coord> depotCoords,
                                                    double returnStart,
                                                    double perDepotCapacity,
                                                    double demandEstimationPeriod,
                                                    DrtFareSettings fares,
                                                    ServiceWindow window,
                                                    boolean rebalancingDepotZones) {
        installModulesRecordingTicks(controler, depotCoords, returnStart, perDepotCapacity, demandEstimationPeriod,
                fares, window, true, rebalancingDepotZones);
    }

    /**
     * Test seam (task B8): {@code recordRebalancingTicks=false} is the binding as before the tick recorder;
     * {@code rebalancingDepotZones} as in {@link #installModulesWithDepotZones}.
     */
    static void installModulesRecordingTicks(Controler controler,
                               java.util.List<org.matsim.api.core.v01.Coord> depotCoords,
                               double returnStart,
                               double perDepotCapacity,
                               double demandEstimationPeriod,
                               DrtFareSettings fares,
                               ServiceWindow window,
                               boolean recordRebalancingTicks,
                               boolean rebalancingDepotZones) {
        installModules(controler, fares);
        controler.addOverridingModule(new ReturnToDepotRebalancingModule(
                org.matsim.api.core.v01.TransportMode.drt,
                depotCoords, returnStart, perDepotCapacity, demandEstimationPeriod, window, recordRebalancingTicks,
                rebalancingDepotZones));
        // window on AND off (task B6b): the only output it adds is drt_homing_residual.csv
        controler.addOverridingModule(new HomingResidualModule(org.matsim.api.core.v01.TransportMode.drt));
    }

    /**
     * Runner keys {@code drtStops} / {@code drtPaxMaxWalkM} (spec 2026-11-17 sections 4.3, 4.7), config
     * half. Call AFTER {@link #composeConfig} and the rail intermodality of {@code LausitzDrtConfigurator}
     * (which couples {@code maxWalkDistance} to the transit search radius), BEFORE
     * {@link #applyPassengerDetourLimit} (its passenger set copies the default set) and before the
     * Controler reads the config.
     * <ul>
     *   <li>{@code door} (default): leaves the config untouched - {@code serviceAreaBased}, every link end in
     *       the area a stop, {@code maxWalkDistance} as today;</li>
     *   <li>{@code virtual}: per DRT mode {@code transitStopFile} = {@code stopFile} (the preprocessed
     *       {@code drt-stops.xml}) and the default set's {@code maxWalkDistance} = {@code paxMaxWalkM}, no
     *       longer the transit search radius. The operational scheme STAYS {@code serviceAreaBased}: the
     *       native rebalancing and analysis zone systems filter their zones by the service area only under
     *       that scheme ({@code RebalancingModule}, {@code DrtModeAnalysisModule}), and the stops reach the
     *       routing through {@link hagrid.lausitz.drt.stops.PersonTypeDrtRoutingModule.Module} instead
     *       (B7 Step 1). Parcels never use {@code maxWalkDistance} (door to door).</li>
     * </ul>
     */
    public static void applyDrtStops(Config config, hagrid.lausitz.drt.stops.DrtStops drtStops, String stopFile,
                                     double paxMaxWalkM) {
        hagrid.lausitz.drt.stops.DrtStops.checkKeys(drtStops.key(), paxMaxWalkM);
        if (drtStops == hagrid.lausitz.drt.stops.DrtStops.DOOR) {
            return;
        }
        if (stopFile == null || stopFile.isBlank()) {
            throw new IllegalArgumentException("drtStops=virtual needs the stop file (drt-stops.xml)");
        }
        String absolute = java.nio.file.Path.of(stopFile).toAbsolutePath().normalize().toString();
        for (DrtConfigGroup drt : MultiModeDrtConfigGroup.get(config).getModalElements()) {
            drt.setTransitStopFile(absolute);
            var set = drt.addOrGetDrtOptimizationConstraintsParams().addOrGetDefaultDrtOptimizationConstraintsSet();
            LOG.info("drtStops=virtual: mode '{}' passengers use the virtual stops of {} within drtPaxMaxWalkM={} m"
                            + " (maxWalkDistance was {} m); parcels ride door to door; scheme stays {}",
                    drt.getMode(), absolute, paxMaxWalkM, set.maxWalkDistance, drt.getOperationalScheme());
            set.maxWalkDistance = paxMaxWalkM;
        }
    }

    /**
     * Runner key {@code drtStops}, binding half, every arm: {@code virtual} adds one
     * {@link hagrid.lausitz.drt.stops.PersonTypeDrtRoutingModule.Module} per DRT mode (after
     * {@link #installModules}; the operating window may come before or after it, see
     * {@link DrtRoutingChain}); {@code door} adds nothing, so the native routing stays bound.
     *
     * @return whether a module was added
     */
    public static boolean installDrtStops(Config config,
            java.util.function.Consumer<org.matsim.core.controler.AbstractModule> addOverridingModule,
            hagrid.lausitz.drt.stops.DrtStops drtStops) {
        if (drtStops == hagrid.lausitz.drt.stops.DrtStops.DOOR) {
            return false;
        }
        for (DrtConfigGroup drt : MultiModeDrtConfigGroup.get(config).getModalElements()) {
            addOverridingModule.accept(new hagrid.lausitz.drt.stops.PersonTypeDrtRoutingModule.Module(drt));
        }
        return true;
    }

    /**
     * Runner keys {@code drtRequestOpen} / {@code drtLastPickup} (spec 2026-11-17 section 7.2), request
     * and mode-choice half, every arm: window on adds one {@link ServiceWindowModule} per DRT mode
     * (after {@link #installModules} and the passenger chooser); off adds nothing.
     *
     * @return whether a module was added
     */
    public static boolean installServiceWindow(Config config,
            java.util.function.Consumer<org.matsim.core.controler.AbstractModule> addOverridingModule,
            ServiceWindow window) {
        if (!window.isOn()) {
            return false;
        }
        for (DrtConfigGroup drt : MultiModeDrtConfigGroup.get(config).getModalElements()) {
            addOverridingModule.accept(new ServiceWindowModule(drt, window));
        }
        LOG.info("DRT service window: requests {}-{} s, vehicle service end {} s, homing to the own depot from {} s",
                window.requestOpen(), window.lastPickup(), window.vehicleServiceEnd(), window.homingStart());
        return true;
    }

    /**
     * Runner key {@code drtEnforceRideCap} (task DC), every arm: on adds one {@link RideCapModule} per DRT mode, so
     * no insertion may push a passenger already in the schedule past that passenger's own maxRideDuration; off
     * (default) adds nothing, the state before the key. The module overrides QSim keys only, so its position among
     * the overriding modules does not matter.
     *
     * @return whether a module was added
     */
    public static boolean installRideCap(Config config,
            java.util.function.Consumer<org.matsim.core.controler.AbstractModule> addOverridingModule,
            boolean enforceRideCap) {
        if (!enforceRideCap) {
            return false;
        }
        for (DrtConfigGroup drt : MultiModeDrtConfigGroup.get(config).getModalElements()) {
            addOverridingModule.accept(new RideCapModule(drt));
        }
        LOG.info("drtEnforceRideCap=true: no insertion may push a scheduled passenger past its own maxRideDuration"
                + " (parcels not capped)");
        return true;
    }

    /**
     * System property: {@code true} keeps MATSim's native detour path search (comparison runs). Not a runner
     * key, because the sparse search changes no result ({@link SparsePathSearchModule}).
     */
    public static final String NATIVE_PATH_SEARCH_PROPERTY = "hagrid.drt.nativePathSearch";

    /**
     * Every arm: adds one {@link SparsePathSearchModule} per DRT mode with the extensive insertion search, unless
     * {@value #NATIVE_PATH_SEARCH_PROPERTY}{@code =true}. The module overrides one QSim key only, so its position
     * among the overriding modules does not matter.
     *
     * @return the number of modules added
     */
    public static int installSparsePathSearch(Config config,
            java.util.function.Consumer<org.matsim.core.controler.AbstractModule> addOverridingModule) {
        if (Boolean.parseBoolean(System.getProperty(NATIVE_PATH_SEARCH_PROPERTY, "false").trim())) {
            LOG.warn("-D{}=true: native detour path search (slower, same results)", NATIVE_PATH_SEARCH_PROPERTY);
            return 0;
        }
        int added = 0;
        for (DrtConfigGroup drt : MultiModeDrtConfigGroup.get(config).getModalElements()) {
            if (drt.getDrtInsertionSearchParams()
                    instanceof org.matsim.contrib.drt.optimizer.insertion.extensive.ExtensiveInsertionSearchParams) {
                addOverridingModule.accept(new SparsePathSearchModule(drt));
                added++;
            }
        }
        LOG.info("sparse-reset detour path search on {} DRT mode(s)", added);
        return added;
    }
}
