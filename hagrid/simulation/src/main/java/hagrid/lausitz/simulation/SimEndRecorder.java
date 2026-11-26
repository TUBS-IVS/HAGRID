package hagrid.lausitz.simulation;

import org.matsim.core.controler.AbstractModule;
import org.matsim.core.controler.Controler;
import org.matsim.core.mobsim.framework.events.MobsimBeforeCleanupEvent;
import org.matsim.core.mobsim.framework.listeners.MobsimBeforeCleanupListener;
import org.matsim.core.mobsim.qsim.interfaces.Netsim;

/**
 * Records the QSim clock at the end of the mobsim. The mobsim runs once per iteration, so the value
 * left after {@code controler.run()} is the one of the LAST iteration; {@link RunMetadataWriter}
 * publishes it as {@code sim_end_s}.
 */
public final class SimEndRecorder implements MobsimBeforeCleanupListener {

    private volatile double simEndS = Double.NaN;

    /** Registers a fresh recorder as a mobsim listener on the controler and returns it. */
    public static SimEndRecorder install(Controler controler) {
        SimEndRecorder recorder = new SimEndRecorder();
        controler.addOverridingModule(new AbstractModule() {
            @Override
            public void install() {
                addMobsimListenerBinding().toInstance(recorder);
            }
        });
        return recorder;
    }

    @Override
    public void notifyMobsimBeforeCleanup(MobsimBeforeCleanupEvent event) {
        if (event.getQueueSimulation() instanceof Netsim netsim) {
            record(netsim.getSimTimer().getTimeOfDay());
        }
    }

    /** Package-visible so the unit test can drive it without a real QSim. */
    void record(double time) {
        simEndS = time;
    }

    /** The recorded sim end in seconds, or {@code null} when no mobsim ended (yet). */
    public Double simEndS() {
        double v = simEndS;
        return Double.isNaN(v) ? null : v;
    }
}
