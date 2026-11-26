package hagrid.lausitz.drt;

import org.matsim.contrib.drt.stops.ParallelStopTimeCalculator;
import org.matsim.contrib.drt.stops.PassengerStopDurationProvider;
import org.matsim.contrib.drt.stops.StaticPassengerStopDurationProvider;
import org.matsim.contrib.drt.stops.StopTimeCalculator;
import org.matsim.contrib.dvrp.run.AbstractDvrpModeModule;

/**
 * {@code paxStopTimes=harmann} for the Baseline and 1d (spec 2026-11-17 section 4.4): replaces the
 * native {@code DefaultStopTimeCalculator} (one stop duration for every stop) with boarding
 * {@link PaxStopTimes#BOARDING_S} and alighting {@link PaxStopTimes#ALIGHTING_S}, run in parallel
 * ({@link ParallelStopTimeCalculator}: a stop with both lasts the longer of the two).
 *
 * <p>Added via {@code controler.addOverridingModule} after {@code DrtConfigComposer.installModules}
 * ({@code DrtConfigComposer.installPaxStopTimes}); not under {@code legacy}, which keeps the native
 * bindings untouched. 1c does not use it: {@code SharedUseModule} binds its own pair of these keys.
 */
public final class PaxStopTimesModule extends AbstractDvrpModeModule {

    public PaxStopTimesModule(String mode) {
        super(mode);
    }

    @Override
    public void install() {
        bindModal(PassengerStopDurationProvider.class).toInstance(stopDurations());
        bindModal(StopTimeCalculator.class).toProvider(modalProvider(getter ->
                new ParallelStopTimeCalculator(getter.getModal(PassengerStopDurationProvider.class))))
                .asEagerSingleton();
    }

    static PassengerStopDurationProvider stopDurations() {
        return StaticPassengerStopDurationProvider.of(PaxStopTimes.BOARDING_S, PaxStopTimes.ALIGHTING_S);
    }

    /** The calculator {@link #install()} binds, for tests. */
    static StopTimeCalculator stopTimeCalculator() {
        return new ParallelStopTimeCalculator(stopDurations());
    }
}
