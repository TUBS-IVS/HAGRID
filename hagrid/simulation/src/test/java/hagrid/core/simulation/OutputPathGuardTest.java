package hagrid.core.simulation;

import hagrid.core.util.LogCapture;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

class OutputPathGuardTest {

    private static final String RUN_ID = "BASECASE_13052025_x";
    private static final String DIR_SUFFIX = RUN_ID + "_iter250_jsprit100";

    /** Absolute-looking dir of exactly {@code length} characters that ends in {@code dirName}. */
    private static String dirOfLength(String dirName, int length) {
        int prefixLen = length - 1 - dirName.length();
        return "C:" + "p".repeat(prefixLen - 2) + "\\" + dirName;
    }

    @Test void longestProjectedLengthCoversIterFileAndDashboard() {
        String dir = dirOfLength(DIR_SUFFIX, 140);
        int iters = (dir + "\\ITERS\\it.250\\" + RUN_ID + ".250" + OutputPathGuard.LONGEST_ITERS_SUFFIX).length();
        int dashboard = (dir + "\\analysis\\HAGRID_Dashboard_" + DIR_SUFFIX + ".html").length();
        assertThat(OutputPathGuard.longestProjectedLength(dir, RUN_ID, 250)).isEqualTo(Math.max(iters, dashboard));
    }

    /** A long path is a WARN, never an abort: the guard has no native-limit check any more. */
    @Test void longProjectedPathOnlyWarns() {
        String dir = dirOfLength(DIR_SUFFIX, 250);
        try (LogCapture log = LogCapture.of(OutputPathGuard.class)) {
            assertThatCode(() -> OutputPathGuard.enforce(dir, RUN_ID, 250)).doesNotThrowAnyException();
            assertThat(log.warnings()).anyMatch(m -> m.contains("Longest projected output path")
                    && m.contains(Integer.toString(OutputPathGuard.WINDOWS_PATH_WARN)));
        }
    }

    @Test void shortPathIsQuiet() {
        String dir = dirOfLength(DIR_SUFFIX, 80);
        try (LogCapture log = LogCapture.of(OutputPathGuard.class)) {
            OutputPathGuard.enforce(dir, RUN_ID, 250);
            assertThat(log.warnings()).isEmpty();
        }
    }
}
