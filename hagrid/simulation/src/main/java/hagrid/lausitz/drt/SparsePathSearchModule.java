package hagrid.lausitz.drt;

import org.matsim.contrib.drt.optimizer.insertion.extensive.SparseDetourPathSearchQSimModule;
import org.matsim.contrib.drt.run.DrtConfigGroup;
import org.matsim.contrib.dvrp.run.AbstractDvrpModeModule;

/**
 * Every DRT arm (user decision 2026-11-27): the detour path search of the extensive insertion search without
 * the two per-search costs that grow with the whole scenario network
 * ({@link org.matsim.contrib.drt.optimizer.insertion.extensive.SparseDetourPathSearchQSimModule}). Same paths,
 * same travel times, same insertions: a run with and without this module is identical in its results, so it is
 * no runner key. {@link DrtConfigComposer#installSparsePathSearch} adds it unless the system property
 * {@value DrtConfigComposer#NATIVE_PATH_SEARCH_PROPERTY} asks for the native search (comparison runs).
 *
 * <p>Overrides one QSim key that no other HAGRID module rebinds, so its position among the overriding modules
 * does not matter.
 */
public final class SparsePathSearchModule extends AbstractDvrpModeModule {

    private final DrtConfigGroup drtCfg;

    public SparsePathSearchModule(DrtConfigGroup drtCfg) {
        super(drtCfg.getMode());
        this.drtCfg = drtCfg;
    }

    @Override
    public void install() {
        installOverridingQSimModule(new SparseDetourPathSearchQSimModule(drtCfg));
    }
}
