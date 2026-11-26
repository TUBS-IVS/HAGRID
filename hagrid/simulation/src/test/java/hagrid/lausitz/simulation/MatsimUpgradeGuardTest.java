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
}
