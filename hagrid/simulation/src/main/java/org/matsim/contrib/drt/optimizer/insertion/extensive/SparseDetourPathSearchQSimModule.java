package org.matsim.contrib.drt.optimizer.insertion.extensive;

import org.matsim.api.core.v01.network.Network;
import org.matsim.contrib.drt.run.DrtConfigGroup;
import org.matsim.contrib.dvrp.run.AbstractDvrpModeQSimModule;
import org.matsim.contrib.dvrp.run.DvrpModes;
import org.matsim.core.modal.ModalProviders;
import org.matsim.core.router.costcalculators.TravelDisutilityFactory;
import org.matsim.core.router.util.TravelDisutility;
import org.matsim.core.router.util.TravelTime;

/**
 * HAGRID bridge - NOT part of MATSim; in MATSim's package because {@link MultiInsertionDetourPathCalculator} is
 * package-private. Rebinds the modal detour path calculator of the extensive insertion search to
 * {@link SparseDetourPathCalculator#create}, with the dependencies the native provider in
 * {@link ExtensiveInsertionSearchQSimModule#configureQSim()} resolves (drt 2025.0): modal {@link TravelTime},
 * modal {@link Network}, modal {@link TravelDisutilityFactory}.
 *
 * <p>Install as an OVERRIDING QSim module. Only the key is rebound ({@code bindModal}, not
 * {@code addModalComponent}): the native module already registered the key as a QSim component, and that
 * registration resolves through the rebound key - so the calculator still gets
 * {@code notifyMobsimBeforeCleanup} exactly once (see {@code ModularDispatchModule}, binding rule).
 */
public final class SparseDetourPathSearchQSimModule extends AbstractDvrpModeQSimModule {

    private final DrtConfigGroup drtCfg;

    public SparseDetourPathSearchQSimModule(DrtConfigGroup drtCfg) {
        super(drtCfg.getMode());
        this.drtCfg = drtCfg;
    }

    @Override
    protected void configureQSim() {
        bindModal(MultiInsertionDetourPathCalculator.class).toProvider(
                new ModalProviders.AbstractProvider<>(getMode(), DvrpModes::mode) {
                    @Override
                    public MultiInsertionDetourPathCalculator get() {
                        var travelTime = getModalInstance(TravelTime.class);
                        Network network = getModalInstance(Network.class);
                        TravelDisutility travelDisutility = getModalInstance(
                                TravelDisutilityFactory.class).createTravelDisutility(travelTime);
                        return SparseDetourPathCalculator.create(network, travelTime, travelDisutility, drtCfg);
                    }
                }).asEagerSingleton();
    }

    /** For tests and the wiring guard: whether {@code calculator} is the sparse-reset one. */
    public static boolean isSparse(Object calculator) {
        return calculator instanceof SparseDetourPathCalculator;
    }
}
