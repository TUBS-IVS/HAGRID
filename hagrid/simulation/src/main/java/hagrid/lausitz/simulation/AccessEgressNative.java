package hagrid.lausitz.simulation;

import hagrid.core.simulation.HAGRIDSimulationConfig;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.matsim.core.config.Config;
import org.matsim.core.config.groups.RoutingConfigGroup.AccessEgressType;

/**
 * Network modes routed with walk access/egress legs to and from the link (spec 2026-11-17 DRT-04,
 * runner key {@code accessEgressNative}).
 *
 * <p>Reproduces the one access/egress line of the native {@code LausitzScenario.prepareConfig}
 * (matsim-lausitz 2.0, {@code javap -c -p}, bytecode offsets 200-207):</p>
 * <pre>
 *   config.routing().setAccessEgressType(RoutingConfigGroup.AccessEgressType.accessEgressModeToLink);
 * </pre>
 * <p>Nothing else in {@code prepareConfig} belongs to it: the walk intermodality to pt
 * ({@code setExplicitIntermodalityParamsForWalkToPt}, SwissRailRaptor) is a separate block that
 * the DRT configurator already reuses. Without the switch MATSim's default {@code none} holds:
 * a car or ride trip is a single network leg from link to link, without the walk to and from the
 * activity location. DRT keeps its own access/egress walk either way (DRT is not a
 * {@code routing().networkModes} mode).</p>
 */
public final class AccessEgressNative {

    private static final Logger LOG = LogManager.getLogger(AccessEgressNative.class);

    private AccessEgressNative() {
    }

    /**
     * Applies the switch to a composed config before the Controler reads it: no-op when off (the
     * config keeps its access/egress type), otherwise sets {@code accessEgressModeToLink}.
     *
     * @return whether the access/egress type was set
     */
    public static boolean apply(Config config, HAGRIDSimulationConfig cfg) {
        if (!cfg.isAccessEgressNative()) {
            return false;
        }
        config.routing().setAccessEgressType(AccessEgressType.accessEgressModeToLink);
        LOG.info("accessEgressNative: network modes routed with walk access/egress legs"
                + " (accessEgressModeToLink), as the native LausitzScenario");
        return true;
    }
}
