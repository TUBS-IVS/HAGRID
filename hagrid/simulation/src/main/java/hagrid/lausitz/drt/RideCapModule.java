package hagrid.lausitz.drt;

import org.matsim.contrib.drt.optimizer.VehicleDataEntryFactoryImpl;
import org.matsim.contrib.drt.optimizer.constraints.DrtOptimizationConstraintsSet;
import org.matsim.contrib.drt.optimizer.insertion.CostCalculationStrategy;
import org.matsim.contrib.drt.run.DrtConfigGroup;
import org.matsim.contrib.dvrp.load.DvrpLoadType;
import org.matsim.contrib.dvrp.run.AbstractDvrpModeModule;
import org.matsim.contrib.dvrp.run.AbstractDvrpModeQSimModule;

/**
 * Runner key {@code drtEnforceRideCap} (task DC, user decision 2026-11-24 option B): an insertion is infeasible when
 * it pushes a passenger already in the schedule (picked up or not) past that passenger's own maxRideDuration.
 *
 * <p><b>Why.</b> drt 2025.0 checks maxRideDuration only for the request being inserted
 * ({@code CostCalculationStrategy.RejectSoftConstraintViolations}: {@code dropoff.arrivalTime -
 * pickup.departureTime > request.getMaxRideDuration()}). A request already in the schedule is protected only by the
 * slack of its latest arrival ({@code DefaultInsertionCostCalculator} via {@code VehicleDataEntryFactoryImpl
 * .computeSlackTimes}); {@code DefaultOfferAcceptor} sets that to {@code min(latestStart + maxRide,
 * travel-time bound)}, so a later insertion may stretch an accepted ride by up to {@code latestStart -
 * actualPickup} (at most maxWaitTime) above its cap.
 *
 * <p><b>Mechanism.</b> Two QSim overrides of keys every concept resolves:
 * <ul>
 *   <li>the modal {@link VehicleDataEntryFactoryImpl} becomes a {@link RideCapEntryFactory}: each
 *       {@code VehicleEntry} is a {@link RideCapVehicleEntry} that precomputes, once per entry, every capped request
 *       in the schedule (its pickup stop or actual pickup time, its dropoff stop, its remaining ride budget). Base and
 *       1c bind {@code VehicleEntry.EntryFactory} to this key natively; 1d's {@code ModularEntryFactory} wraps
 *       {@code getModal(VehicleDataEntryFactoryImpl.class)};</li>
 *   <li>the modal {@link CostCalculationStrategy} is wrapped by {@link RideCapCostCalculationStrategy}, which rejects
 *       an insertion that would exceed one of those budgets. Base and 1d reach it through the native
 *       {@code DefaultInsertionCostCalculator}; 1c's chi-gate builds its {@code DefaultInsertionCostCalculator}
 *       (exact stage and pre-filter) with {@code getModal(CostCalculationStrategy.class)} too.</li>
 * </ul>
 * The wrapped strategy is the native one, chosen exactly as {@code DrtModeOptimizerQSimModule} chooses it. No other
 * HAGRID module overrides either key, so the override is unique (an overriding QSim module claiming the same key
 * would resolve in unspecified order, see {@code ModularDispatchModule}). A strategy that receives an entry of any
 * other type fails loudly ({@link RideCapCostCalculationStrategy}), so a concept that bypassed the entry factory
 * cannot run silently uncapped.
 *
 * <p><b>Scope.</b> Passenger requests only: parcel persons ({@code parcel_}, 1c) keep their own constraints. 1d freight
 * modules are not DRT requests, and a vehicle with an unperformed freight task is no insertion candidate at all.
 */
public final class RideCapModule extends AbstractDvrpModeModule {

    private final DrtConfigGroup drtCfg;

    public RideCapModule(DrtConfigGroup drtCfg) {
        super(drtCfg.getMode());
        this.drtCfg = drtCfg;
    }

    @Override
    public void install() {
        installOverridingQSimModule(new AbstractDvrpModeQSimModule(getMode()) {
            @Override
            protected void configureQSim() {
                // the native strategy, chosen as DrtModeOptimizerQSimModule chooses it (drt 2025.0). Mirrored, not
                // decorated: MatsimUpgradeGuardTest pins that class, so an upgrade that changes the choice fails
                // there instead of diverging silently (final review N4)
                DrtOptimizationConstraintsSet defaultSet = drtCfg.addOrGetDrtOptimizationConstraintsParams()
                        .addOrGetDefaultDrtOptimizationConstraintsSet();
                boolean reject = defaultSet.rejectRequestIfMaxWaitOrTravelTimeViolated;
                bindModal(CostCalculationStrategy.class).toProvider(modalProvider(getter ->
                        new RideCapCostCalculationStrategy(reject
                                ? new CostCalculationStrategy.RejectSoftConstraintViolations()
                                : new CostCalculationStrategy.DiscourageSoftConstraintViolations())))
                        .asEagerSingleton();
                bindModal(VehicleDataEntryFactoryImpl.class).toProvider(modalProvider(getter ->
                        new RideCapEntryFactory(getter.getModal(DvrpLoadType.class))));
            }
        });
    }
}
