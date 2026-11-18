package org.matsim.contrib.drt.optimizer.insertion.extensive;

import org.matsim.contrib.drt.optimizer.QSimScopeForkJoinPoolHolder;
import org.matsim.contrib.drt.optimizer.insertion.DetourTimeEstimator;
import org.matsim.contrib.drt.optimizer.insertion.DrtInsertionSearch;
import org.matsim.contrib.drt.optimizer.insertion.InsertionCostCalculator;
import org.matsim.contrib.drt.run.DrtConfigGroup;
import org.matsim.contrib.drt.stops.StopTimeCalculator;
import org.matsim.contrib.dvrp.run.DvrpMode;
import org.matsim.core.modal.ModalProviders;

import java.util.function.Supplier;

/**
 * HAGRID bridge (Lausitz v2, Audit SU-02) — NOT part of MATSim. It lives in MATSim's package only
 * because {@link ExtensiveInsertionSearch}, {@link ExtensiveInsertionProvider} and
 * {@link MultiInsertionDetourPathCalculator} are package-private in drt 2025.0.
 *
 * <p>Rebuilds the modal {@link DrtInsertionSearch} exactly as the provider lambda in
 * {@link ExtensiveInsertionSearchQSimModule#configureQSim()} does (drt 2025.0, checked against
 * {@code javap -c} of {@code lambda$configureQSim$1}): same dependencies, same resolution order,
 * same {@link ExtensiveInsertionSearchParams} (read inside {@link ExtensiveInsertionProvider#create}).
 * The ONLY difference: the native lambda passes the one modal {@link InsertionCostCalculator} to
 * both the admissible pre-filter ({@link ExtensiveInsertionProvider}) and the exact stage
 * ({@link ExtensiveInsertionSearch} → {@code BestInsertionFinder}); here the pre-filter gets its
 * own calculator from {@code prefilterCostCalculator}. The caller is responsible for that
 * calculator returning the same costs as the modal one — it may differ only in side effects such
 * as instrumentation.
 *
 * <p>Re-check this class against the native lambda whenever the MATSim version changes.
 */
public final class SplitStageExtensiveInsertionSearch {

    private SplitStageExtensiveInsertionSearch() {
    }

    public static DrtInsertionSearch create(DrtConfigGroup drtCfg,
                                            ModalProviders.InstanceGetter<DvrpMode> getter,
                                            Supplier<InsertionCostCalculator> prefilterCostCalculator) {
        // Native order: modal InsertionCostCalculator first ...
        var exactCostCalculator = getter.getModal(InsertionCostCalculator.class);
        var admissibleCostCalculator = prefilterCostCalculator.get();
        // ... then pool, StopTimeCalculator, DetourTimeEstimator into ExtensiveInsertionProvider.create ...
        var provider = ExtensiveInsertionProvider.create(drtCfg, admissibleCostCalculator,
                getter.getModal(QSimScopeForkJoinPoolHolder.class).getPool(),
                getter.getModal(StopTimeCalculator.class), getter.getModal(DetourTimeEstimator.class));
        // ... then the search with the detour path calculator, the exact-stage calculator and
        // StopTimeCalculator (resolved a second time, as natively).
        return new ExtensiveInsertionSearch(provider, getter.getModal(MultiInsertionDetourPathCalculator.class),
                exactCostCalculator, getter.getModal(StopTimeCalculator.class));
    }
}
