package hagrid.lausitz.simulation;

import hagrid.core.simulation.HAGRIDSimulationConfig;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.matsim.api.core.v01.TransportMode;
import org.matsim.core.controler.AbstractModule;
import org.matsim.core.controler.Controler;

/**
 * {@code ride} routed on the congested car travel time AND with the car travel disutility (spec
 * 2026-11-17 DRT-03, runner key {@code rideCongested}).
 *
 * <p>Reproduces the two bindings of the native {@code LausitzScenario$1.install()} (matsim-lausitz
 * 2.0, {@code javap -c -p}, bytecode offsets 29-60):</p>
 * <pre>
 *   addTravelTimeBinding("ride").to(networkTravelTime());
 *   addTravelDisutilityFactoryBinding("ride").to(carTravelDisutilityFactoryKey());
 * </pre>
 * <p>Both are linked keys ({@code TravelTime @Named("car")} and
 * {@code TravelDisutilityFactory @Named("car")}), so ride follows whatever car is bound to at
 * injection time, independent of the order of the overriding modules. They are switched together:
 * the travel time alone would still weigh it with ride's own scoring (its distance rate and
 * travel utility derived from car's with a factor), the disutility alone would weigh the free-flow
 * time. Without the switch MATSim routes {@code ride}, a network mode that is not analysed by the
 * travel time calculator, on free-flow time with its own disutility.</p>
 */
public final class RideCongested {

    private static final Logger LOG = LogManager.getLogger(RideCongested.class);

    private RideCongested() {
    }

    /**
     * Wires the switch into a run: no-op when off, otherwise adds {@link #module()} as an
     * overriding module.
     *
     * @return whether the bindings were installed
     */
    public static boolean install(Controler controler, HAGRIDSimulationConfig cfg) {
        if (!cfg.isRideCongested()) {
            return false;
        }
        controler.addOverridingModule(module());
        LOG.info("rideCongested: ride routed on the car travel time (networkTravelTime) with the car"
                + " travel disutility (carTravelDisutilityFactoryKey), as the native LausitzScenario");
        return true;
    }

    /** The two native bindings in one overriding module. */
    static AbstractModule module() {
        return new AbstractModule() {
            @Override
            public void install() {
                addTravelTimeBinding(TransportMode.ride).to(networkTravelTime());
                addTravelDisutilityFactoryBinding(TransportMode.ride).to(carTravelDisutilityFactoryKey());
            }
        };
    }
}
