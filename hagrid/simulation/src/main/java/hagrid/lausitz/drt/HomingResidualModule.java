package hagrid.lausitz.drt;

import org.matsim.api.core.v01.network.Network;
import org.matsim.contrib.dvrp.fleet.DvrpVehicle;
import org.matsim.contrib.dvrp.fleet.Fleet;
import org.matsim.contrib.dvrp.run.AbstractDvrpModeModule;
import org.matsim.contrib.dvrp.run.AbstractDvrpModeQSimModule;
import org.matsim.core.controler.events.ShutdownEvent;
import org.matsim.core.controler.listener.ShutdownListener;
import org.matsim.core.mobsim.framework.events.MobsimBeforeCleanupEvent;
import org.matsim.core.mobsim.framework.listeners.MobsimBeforeCleanupListener;
import org.matsim.core.mobsim.qsim.interfaces.Netsim;
import org.matsim.vehicles.VehicleType;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Writes {@value HomingResidual#FILE_NAME} for one DRT mode, window on AND off (the residual is meaningful
 * in both states; this file is the only output the module adds). A QSim-side
 * {@link MobsimBeforeCleanupListener} on the QSim-bound {@link Fleet} computes every vehicle's
 * {@link HomingResidual} at the end of each mobsim (so iteration 0 already fails loudly on an unknown
 * vehicle state); at a regular shutdown the LAST mobsim's rows go to the run output directory, unprefixed
 * ({@code <outputDir>/drt_homing_residual.csv}, next to {@code run_metadata.json}).
 * Installed by {@code DrtConfigComposer.installModules} in every arm.
 */
public final class HomingResidualModule extends AbstractDvrpModeModule {

    public HomingResidualModule(String mode) {
        super(mode);
    }

    @Override
    public void install() {
        Output output = new Output();
        addControlerListenerBinding().toInstance(output);
        installQSimModule(new AbstractDvrpModeQSimModule(getMode()) {
            @Override
            protected void configureQSim() {
                addModalComponent(Recorder.class, modalProvider(getter -> new Recorder(getter.getModal(Fleet.class),
                        new HomingResidual(getter.getModal(Network.class),
                                getter.getModal(VehicleType.class).getMaximumVelocity()),
                        output)));
            }
        });
    }

    /** Controller scope: holds the last mobsim's rows and writes them at a regular shutdown. */
    static final class Output implements ShutdownListener {
        private volatile List<HomingResidual.Row> rows;

        void set(List<HomingResidual.Row> rows) {
            this.rows = rows;
        }

        List<HomingResidual.Row> rows() {
            return rows;
        }

        @Override
        public void notifyShutdown(ShutdownEvent event) {
            if (event.isUnexpected() || rows == null) {
                return;
            }
            HomingResidual.write(rows,
                    Path.of(event.getServices().getControlerIO().getOutputPath(), HomingResidual.FILE_NAME));
        }
    }

    /** QSim scope: every vehicle's actual end position and way home at the end of the mobsim. */
    static final class Recorder implements MobsimBeforeCleanupListener {
        private final Fleet fleet;
        private final HomingResidual residual;
        private final Output output;

        Recorder(Fleet fleet, HomingResidual residual, Output output) {
            this.fleet = fleet;
            this.residual = residual;
            this.output = output;
        }

        @Override
        public void notifyMobsimBeforeCleanup(@SuppressWarnings("rawtypes") MobsimBeforeCleanupEvent event) {
            double now = ((Netsim) event.getQueueSimulation()).getSimTimer().getTimeOfDay();
            List<HomingResidual.Row> rows = new ArrayList<>(fleet.getVehicles().size());
            for (DvrpVehicle v : fleet.getVehicles().values()) {
                rows.add(residual.of(v, now));
            }
            output.set(rows);
        }
    }
}
