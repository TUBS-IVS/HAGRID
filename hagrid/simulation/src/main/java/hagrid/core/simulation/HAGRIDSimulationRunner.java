package hagrid.core.simulation;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.util.List;

/**
 * HAGRID Simulation Runner — configure scenarios and go.
 * <p>
 * Pass one or more scenario specs as command-line arguments.  Each spec is a
 * comma-separated list of {@code key=value} pairs:
 * <pre>
 *   concept=basecase,date=2025-05-13,tag=V1,maxIter=150,jspritIter=10000,writeDashboard=true
 * </pre>
 *
 *
 * <p>{@code concept} and {@code date} (yyyy-MM-dd) are required. The full list of keys with
 * their defaults is kept in ONE place, the help text of
 * {@link SimulationRunnerUtils#printUsage()} (run without arguments or with {@code --help});
 * {@link SimulationRunnerUtils#parseScenario(String)} is where they are read. Keys are
 * case-sensitive; an unknown key or a key set twice aborts the launch.
 */
public class HAGRIDSimulationRunner {

    // Must run before any Logger is created → routes bootstrap logs to hagrid-matsim-output/
    static { SimulationRunnerUtils.initLogging(); }

    private static final Logger LOG = LogManager.getLogger(HAGRIDSimulationRunner.class);

    public static void main(String[] args) throws Exception {
        if (SimulationRunnerUtils.isHelpRequested(args)) {
            SimulationRunnerUtils.printUsage();
            return;
        }

        SimulationRunnerUtils.printStartBanner();

        List<HAGRIDSimulationConfig> scenarios = SimulationRunnerUtils.parseScenarios(args);
        SimulationRunnerUtils.validateAll(scenarios);

        boolean[] dashFlags = SimulationRunnerUtils.extractDashboardFlags(args);

        for (int i = 0; i < scenarios.size(); i++) {
            HAGRIDSimulationConfig cfg = scenarios.get(i);
            SimulationRunnerUtils.runSimulation(cfg);

            if (dashFlags[i]) {
                LOG.info("writeDashboard=true → generating dashboard...");
                SimulationRunnerUtils.generateDashboard(cfg);
            }
        }

        SimulationRunnerUtils.printEndBanner();
    }
}
