package hagrid.lausitz.simulation;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.lang.reflect.Field;
import java.security.MessageDigest;
import java.util.HexFormat;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Final review C10b M4 + N4: two places mirror MATSim 2025.0 internals instead of reading them, so a MATSim upgrade
 * could change them silently. This test turns such an upgrade into a red test that names what to re-verify.
 * Test-only; it changes no behaviour.
 * <ul>
 *   <li>{@link FreezeLinks#HOLE_SPEED_KM_H} copies the package-private {@code QueueWithBuffer.HOLE_SPEED_KM_H}
 *       (the freeze rule, its rule key and the patched lengths rest on it).</li>
 *   <li>{@code hagrid.lausitz.drt.RideCapModule} rebuilds the native {@code CostCalculationStrategy} the way
 *       {@code DrtModeOptimizerQSimModule} chooses it ({@code rejectRequestIfMaxWaitOrTravelTimeViolated} ->
 *       {@code RejectSoftConstraintViolations}, else {@code DiscourageSoftConstraintViolations}) instead of
 *       decorating the resolved binding. The pin is the class file of {@code DrtModeOptimizerQSimModule}: any
 *       change to it (a new release or a patched build) fails here.</li>
 * </ul>
 * When this fails after an upgrade: re-read {@code QueueWithBuffer} and {@code DrtModeOptimizerQSimModule} of the new
 * release, adjust {@code FreezeLinks} / {@code RideCapModule} if needed (a new hole speed changes the freeze rule key,
 * hence the jsprit cache key and the DRT fingerprint), then update the pinned values below.
 */
@DisplayName("MATSim upgrade guard: hole speed and native insertion-cost strategy (final review C10b M4, N4)")
class MatsimUpgradeGuardTest {

    /** SHA-256 of {@code org/matsim/contrib/drt/optimizer/DrtModeOptimizerQSimModule.class} in drt 2025.0. */
    private static final String DRT_MODE_OPTIMIZER_QSIM_MODULE_SHA256 =
            "51dbb50fc2d677bddadce7a3868219870d00ce6682e388d4c6a8bbc5a5fe5603";

    @Test
    @DisplayName("FreezeLinks.HOLE_SPEED_KM_H equals MATSim's QueueWithBuffer.HOLE_SPEED_KM_H")
    void holeSpeedMatchesMatsim() throws Exception {
        Field f = Class.forName("org.matsim.core.mobsim.qsim.qnetsimengine.QueueWithBuffer")
                .getDeclaredField("HOLE_SPEED_KM_H");
        f.setAccessible(true);
        assertThat(f.getDouble(null))
                .as("QueueWithBuffer.HOLE_SPEED_KM_H changed: re-verify FreezeLinks (rule, key, patched lengths)")
                .isEqualTo(FreezeLinks.HOLE_SPEED_KM_H);
    }

    @Test
    @DisplayName("DrtModeOptimizerQSimModule is the drt 2025.0 class RideCapModule mirrors")
    void nativeStrategyChoiceIsTheMirroredOne() throws Exception {
        Class<?> module = Class.forName("org.matsim.contrib.drt.optimizer.DrtModeOptimizerQSimModule");
        byte[] bytes;
        try (InputStream in = module.getResourceAsStream("DrtModeOptimizerQSimModule.class")) {
            assertThat(in).isNotNull();
            bytes = in.readAllBytes();
        }
        String sha = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        assertThat(sha)
                .as("DrtModeOptimizerQSimModule changed (MATSim upgrade?): re-verify that RideCapModule still"
                        + " chooses the native CostCalculationStrategy the same way, then update the pin")
                .isEqualTo(DRT_MODE_OPTIMIZER_QSIM_MODULE_SHA256);
        // positive control that the pinned class is the one making that choice
        String text = new String(bytes, java.nio.charset.StandardCharsets.ISO_8859_1);
        assertThat(text).contains("RejectSoftConstraintViolations").contains("DiscourageSoftConstraintViolations")
                .contains("rejectRequestIfMaxWaitOrTravelTimeViolated");
    }

    /**
     * The sparse-reset detour path search (user decision 2026-11-27) mirrors these class files of matsim / dvrp /
     * drt 2025.0 statement by statement: {@code SparseResetLeastCostPathTree} the search tree,
     * {@code SparseResetOneToManyPathSearch} the one-to-many search and its calculator,
     * {@code SparseDetourPathCalculator} the detour path calculator, {@code SparseDetourPathSearchQSimModule} the
     * native provider (the anonymous class {@code ExtensiveInsertionSearchQSimModule$1}).
     */
    private static final String[][] SPARSE_PATH_SEARCH_PINS = {
            {"org.matsim.core.router.speedy.LeastCostPathTree",
                    "8d721e34da5b9ec0ac37fde5d6332567e5e1262f6fa03c20107ceca4a818a390"},
            {"org.matsim.contrib.dvrp.path.OneToManyPathSearch",
                    "d1b38345888fe77f4f6e3daf4b8509fe94e2f924e29d4c0f77ebd58835f7fe42"},
            {"org.matsim.contrib.dvrp.path.OneToManyPathCalculator",
                    "aa82817e8ffd1af2e1c926a03c9dc50ed9ce044006c5758c943ce0ec34a7168b"},
            {"org.matsim.contrib.drt.optimizer.insertion.extensive.MultiInsertionDetourPathCalculator",
                    "fc2841f707b0b203286d5ef99f268a9fe6fafdae89121cd39eadbb5cb9fa7bd0"},
            {"org.matsim.contrib.drt.optimizer.insertion.extensive.ExtensiveInsertionSearchQSimModule$1",
                    "fdbaca940993dc45f3c494939e28f9b14f75200ff33a93d8fa15c69782d36c4b"},
    };

    @Test
    @DisplayName("the classes the sparse-reset detour path search mirrors are the 2025.0 ones")
    void sparsePathSearchMirrorsThePinnedClasses() throws Exception {
        for (String[] pin : SPARSE_PATH_SEARCH_PINS) {
            Class<?> type = Class.forName(pin[0]);
            byte[] bytes;
            try (InputStream in = type.getResourceAsStream(pin[0].substring(pin[0].lastIndexOf('.') + 1) + ".class")) {
                assertThat(in).as(pin[0]).isNotNull();
                bytes = in.readAllBytes();
            }
            assertThat(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)))
                    .as(pin[0] + " changed (MATSim upgrade?): compare it with its HAGRID counterpart"
                            + " (SparseResetLeastCostPathTree, SparseResetOneToManyPathSearch,"
                            + " SparseDetourPathCalculator, SparseDetourPathSearchQSimModule), adjust the"
                            + " counterpart, re-run the equivalence tests, then update the pin")
                    .isEqualTo(pin[1]);
        }
        // positive control that the pinned provider is the one binding the detour path calculator
        byte[] provider;
        try (InputStream in = Class.forName(SPARSE_PATH_SEARCH_PINS[4][0])
                .getResourceAsStream("ExtensiveInsertionSearchQSimModule$1.class")) {
            provider = in.readAllBytes();
        }
        assertThat(new String(provider, java.nio.charset.StandardCharsets.ISO_8859_1))
                .contains("MultiInsertionDetourPathCalculator").contains("TravelDisutilityFactory");
    }
}
