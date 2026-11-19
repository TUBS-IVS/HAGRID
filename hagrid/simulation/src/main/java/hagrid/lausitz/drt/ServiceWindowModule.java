package hagrid.lausitz.drt;

import com.google.inject.Singleton;
import org.matsim.contrib.drt.optimizer.constraints.ConstraintSetChooser;
import org.matsim.contrib.drt.routing.DefaultDrtRouteConstraintsCalculator;
import org.matsim.contrib.drt.routing.DrtRouteConstraintsCalculator;
import org.matsim.contrib.drt.run.DrtConfigGroup;
import org.matsim.contrib.dvrp.load.DvrpLoadType;
import org.matsim.contrib.dvrp.passenger.DefaultPassengerRequestValidator;
import org.matsim.contrib.dvrp.passenger.PassengerRequestCreator;
import org.matsim.contrib.dvrp.passenger.PassengerRequestValidator;
import org.matsim.contrib.dvrp.run.AbstractDvrpModeModule;
import org.matsim.contrib.dvrp.run.AbstractDvrpModeQSimModule;
import org.matsim.core.api.experimental.events.EventsManager;
import org.matsim.core.replanning.strategies.DefaultPlanStrategiesModule.DefaultStrategy;
import org.matsim.core.replanning.strategies.ReRoute;
import org.matsim.core.replanning.strategies.SubtourModeChoice;
import org.matsim.core.replanning.strategies.TimeAllocationMutator;

/**
 * The DRT operating window of one DRT mode (spec 2026-11-17 section 7.2), window on only; added via
 * {@code controler.addOverridingModule} after {@code DrtConfigComposer.installModules} and the
 * passenger chooser. Homing is wired separately ({@link ReturnToDepotRebalancingModule}).
 * <ul>
 *   <li>mode choice: SubtourModeChoice, TimeAllocationMutator and ReRoute wrapped in
 *       {@link ServiceWindowPlanStrategy} - no innovated plan keeps a drt leg departing outside the
 *       window;</li>
 *   <li>routing: {@link LastPickupRouteConstraintsCalculator} over the native calculator with the modal
 *       {@code ConstraintSetChooser} (so B5's passenger set still applies; the window only caps the
 *       wait), and {@link ServiceWindowRoutingModule} around the drt routing module (no drt feeder
 *       outside the window), composed by {@link DrtRoutingChain};</li>
 *   <li>departure (QSim): {@link ServiceWindowRequestCreator} (latest pickup capped at the last
 *       pickup) and {@link ServiceWindowRequestValidator} (native rejection outside the window);</li>
 *   <li>{@link ServiceWindowStats}: one row per iteration.</li>
 * </ul>
 * The plan-strategy bindings are not modal: install this module for one DRT mode only (HAGRID has one).
 */
public final class ServiceWindowModule extends AbstractDvrpModeModule {

    private final DrtConfigGroup drtCfg;
    private final ServiceWindow window;

    public ServiceWindowModule(DrtConfigGroup drtCfg, ServiceWindow window) {
        super(drtCfg.getMode());
        if (!window.isOn()) {
            throw new IllegalArgumentException("ServiceWindowModule needs a window that is on: " + window);
        }
        this.drtCfg = drtCfg;
        this.window = window;
    }

    @Override
    public void install() {
        bindModal(DrtRouteConstraintsCalculator.class).toProvider(modalProvider(getter ->
                new LastPickupRouteConstraintsCalculator(
                        new DefaultDrtRouteConstraintsCalculator(drtCfg, getter.getModal(ConstraintSetChooser.class)),
                        window))).in(Singleton.class);
        // the window for DrtRoutingChain, which wraps ServiceWindowRoutingModule around whatever inner drt
        // routing module the run has (native, or B7's PersonTypeDrtRoutingModule) in either install order
        bindModal(ServiceWindow.class).toInstance(window);
        addRoutingModuleBinding(getMode()).toProvider(new DrtRoutingChain(getMode()));

        bind(ServiceWindowStats.class).toInstance(new ServiceWindowStats(window, getMode()));
        addEventHandlerBinding().to(ServiceWindowStats.class);
        addControlerListenerBinding().to(ServiceWindowStats.class);

        addPlanStrategyBinding(DefaultStrategy.SubtourModeChoice).toProvider(
                new ServiceWindowPlanStrategy.WindowedProvider(new SubtourModeChoice(), window, getMode()));
        addPlanStrategyBinding(DefaultStrategy.TimeAllocationMutator).toProvider(
                new ServiceWindowPlanStrategy.WindowedProvider(new TimeAllocationMutator(), window, getMode()));
        addPlanStrategyBinding(DefaultStrategy.ReRoute).toProvider(
                new ServiceWindowPlanStrategy.WindowedProvider(new ReRoute(), window, getMode()));

        installOverridingQSimModule(new AbstractDvrpModeQSimModule(getMode()) {
            @Override
            protected void configureQSim() {
                bindModal(PassengerRequestCreator.class).toProvider(modalProvider(getter ->
                        new ServiceWindowRequestCreator(getMode(), getter.get(EventsManager.class),
                                getter.getModal(DvrpLoadType.class), window))).asEagerSingleton();
                bindModal(PassengerRequestValidator.class).toInstance(
                        new ServiceWindowRequestValidator(new DefaultPassengerRequestValidator(), window));
            }
        });
    }
}
