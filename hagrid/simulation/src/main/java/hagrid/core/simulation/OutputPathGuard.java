package hagrid.core.simulation;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/**
 * Warns BEFORE the simulation when the longest projected output path of a run exceeds what Windows
 * tools without long-path support handle (MAX_PATH). Lengths are measured on the output directory
 * string as the run will use it.
 *
 * <p>Until the Lausitz study moved to its own repository this class also aborted a DRT run whose
 * zonal-wait-statistics GeoPackage would have exceeded the native SQLite path limit (METHODS-LOG
 * §2.51); that check went with the study.</p>
 */
final class OutputPathGuard {

    private static final Logger LOG = LogManager.getLogger(OutputPathGuard.class);

    static final int WINDOWS_PATH_WARN = 259;
    static final String LONGEST_ITERS_SUFFIX = ".occupancy_time_profiles_StackedArea_drt.png";

    private OutputPathGuard() {}

    /** Longest of the projected iteration file and dashboard paths of a run. */
    static int longestProjectedLength(String outputDir, String runId, int maxIterations) {
        String itersFile = outputDir + "\\ITERS\\it." + maxIterations + "\\" + runId + "." + maxIterations
                + LONGEST_ITERS_SUFFIX;
        int sep = Math.max(outputDir.lastIndexOf('\\'), outputDir.lastIndexOf('/'));
        String folderName = outputDir.substring(sep + 1);
        String dashboard = outputDir + "\\analysis\\HAGRID_Dashboard_" + folderName + ".html";
        return Math.max(itersFile.length(), dashboard.length());
    }

    static void enforce(HAGRIDSimulationConfig cfg) {
        enforce(cfg.getOutputDirectoryAsString(), cfg.getRunId(), cfg.getMaxIterations());
    }

    static void enforce(String outputDir, String runId, int maxIter) {
        int longest = longestProjectedLength(outputDir, runId, maxIter);
        if (longest > WINDOWS_PATH_WARN) {
            LOG.warn("Longest projected output path is {} characters (> {}): Windows tools without long-path "
                    + "support may fail on it. Consider a shorter HAGRID_OUTPUT_ROOT.",
                    longest, WINDOWS_PATH_WARN);
        }
    }
}
