package hagrid.lausitz.drt.stops;

import com.google.inject.Injector;
import com.google.inject.Key;
import com.google.inject.TypeLiteral;
import com.google.inject.name.Names;
import hagrid.lausitz.drt.DrtRoutingChain;
import hagrid.lausitz.drt.ServiceWindowRoutingModule;
import hagrid.lausitz.shareduse.SharedUse;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.TransportMode;
import org.matsim.api.core.v01.network.Link;
import org.matsim.api.core.v01.network.Network;
import org.matsim.api.core.v01.population.Person;
import org.matsim.api.core.v01.population.PlanElement;
import org.matsim.contrib.drt.routing.DrtStopFacility;
import org.matsim.contrib.drt.routing.DrtStopFacilityImpl;
import org.matsim.contrib.drt.run.DrtConfigGroup;
import org.matsim.contrib.dvrp.router.ClosestAccessEgressFacilityFinder;
import org.matsim.contrib.dvrp.router.DvrpRoutingModule;
import org.matsim.contrib.dvrp.router.DvrpRoutingModuleProvider;
import org.matsim.contrib.dvrp.run.AbstractDvrpModeModule;
import org.matsim.contrib.dvrp.run.DvrpModes;
import org.matsim.core.config.ConfigGroup;
import org.matsim.core.router.DefaultRoutingRequest;
import org.matsim.core.router.RoutingModule;
import org.matsim.core.router.RoutingRequest;
import org.matsim.core.utils.collections.QuadTrees;
import org.matsim.core.utils.timing.TimeInterpretation;

import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * The drt routing module under {@code drtStops=virtual} (spec 2026-11-17 sections 4.3, 4.7): one
 * routing module for both person types, because DRT 2025.0 has one modal routing module per mode and
 * its {@code AccessEgressFacilityFinder} never sees the person ({@code findFacilities(from, to,
 * tripAttributes)}).
 * <ul>
 *   <li><b>passengers</b> (every person that is not a {@code parcel_} agent, and a request without a
 *       person): the native {@link DvrpRoutingModule} with the virtual-stop finder (the modal
 *       {@code ClosestAccessEgressFacilityFinder} over {@code drt-stops.xml}, radius {@code drtPaxMaxWalkM})
 *       and walk access and egress - unchanged native logic;</li>
 *   <li><b>parcel agents</b>: ONE drt leg from the depot activity's link to the door activity's link,
 *       created by the native main-leg router ({@code DefaultMainLegRouter} with {@code DrtRouteCreator}, so
 *       the route, its constraints and the B5 {@code ConstraintSetChooser} are the native ones), with no
 *       access or egress stage at all: the activity coordinates (yard, address) are never looked at, the
 *       links {@code ParcelAgentGenerator} chose are used as they are. {@code from == to} is impossible
 *       after the generator's yard-gate shift and fails loudly here instead of becoming a walk.</li>
 * </ul>
 * A passenger request without a route on a main-mode call is reported to {@link StopAccessFallbacks}.
 *
 * <p>Bound by {@link Module} through {@link DrtRoutingChain}, which also puts the operating-window
 * wrapper ({@link ServiceWindowRoutingModule}, B6a) around it when that is installed - in either order.
 */
public final class PersonTypeDrtRoutingModule implements RoutingModule {

    private final RoutingModule passengerRouter;
    private final RoutingModule parcelLegRouter;
    private final DvrpRoutingModule.AccessEgressFacilityFinder stopFinder;
    private final StopAccessFallbacks fallbacks;

    /**
     * @param passengerRouter the native {@link DvrpRoutingModule} over the virtual stops
     * @param parcelLegRouter the native main-leg router of the mode (the one inside {@code passengerRouter})
     * @param stopFinder      the finder inside {@code passengerRouter}, asked again to tell the two
     *                        no-route cases apart
     * @param fallbacks       the run's counter of passenger walk fallbacks
     */
    public PersonTypeDrtRoutingModule(RoutingModule passengerRouter, RoutingModule parcelLegRouter,
                                      DvrpRoutingModule.AccessEgressFacilityFinder stopFinder,
                                      StopAccessFallbacks fallbacks) {
        this.passengerRouter = Objects.requireNonNull(passengerRouter, "passengerRouter");
        this.parcelLegRouter = Objects.requireNonNull(parcelLegRouter, "parcelLegRouter");
        this.stopFinder = Objects.requireNonNull(stopFinder, "stopFinder");
        this.fallbacks = Objects.requireNonNull(fallbacks, "fallbacks");
    }

    @Override
    public List<? extends PlanElement> calcRoute(RoutingRequest request) {
        Person person = request.getPerson();
        if (person != null && SharedUse.isParcelPerson(person.getId().toString())) {
            return parcelLeg(request);
        }
        List<? extends PlanElement> trip = passengerRouter.calcRoute(request);
        if (trip == null && !ServiceWindowRoutingModule.isFeederCall(request)) {
            fallbacks.record(request, fallbackReason(request));
        }
        return trip;
    }

    /**
     * The native module returns null in exactly two places ({@code DvrpRoutingModule.calcRoute}): the
     * finder finds nothing (beyond the radius), or access and egress stop share a link. The finder is
     * deterministic, so asking it again gives the case of the call just made.
     */
    private StopAccessFallbacks.Reason fallbackReason(RoutingRequest request) {
        return stopFinder.findFacilities(request.getFromFacility(), request.getToFacility(), request.getAttributes())
                .isEmpty() ? StopAccessFallbacks.Reason.BEYOND_RADIUS : StopAccessFallbacks.Reason.SAME_STOP;
    }

    private List<? extends PlanElement> parcelLeg(RoutingRequest request) {
        Id<Link> from = request.getFromFacility().getLinkId();
        Id<Link> to = request.getToFacility().getLinkId();
        if (from == null || to == null || from.equals(to)) {
            throw new IllegalStateException("parcel agent " + request.getPerson().getId() + ": depot link " + from
                    + ", door link " + to + " - a door-to-door drt leg needs two different links (the yard-gate"
                    + " shift in ParcelAgentGenerator should have separated them)");
        }
        // only the two links count: the main-leg router reads facility link ids, nothing else
        return parcelLegRouter.calcRoute(DefaultRoutingRequest.of(request.getFromFacility(), request.getToFacility(),
                request.getDepartureTime(), request.getPerson(), request.getAttributes()));
    }

    /**
     * Builds the module for {@code mode} from the injector: the stage routers the native
     * {@code DvrpRoutingModuleProvider} uses (main = native {@code DefaultMainLegRouter}; access and
     * egress = walk unless bound), the modal finder ({@link Module}: virtual stops), one shared main-leg
     * router instance for both branches (one SpeedyALT per routing module, as natively).
     */
    public static PersonTypeDrtRoutingModule create(Injector injector, String mode) {
        Map<DvrpRoutingModuleProvider.Stage, RoutingModule> stages = injector.getInstance(Key.get(
                new TypeLiteral<Map<DvrpRoutingModuleProvider.Stage, RoutingModule>>() {
                }, DvrpModes.mode(mode)));
        RoutingModule walk = injector.getInstance(Key.get(RoutingModule.class, Names.named(TransportMode.walk)));
        RoutingModule main = Objects.requireNonNull(stages.get(DvrpRoutingModuleProvider.Stage.MAIN),
                "Main mode router must be explicitly bound");
        DvrpRoutingModule.AccessEgressFacilityFinder finder = injector.getInstance(
                Key.get(DvrpRoutingModule.AccessEgressFacilityFinder.class, DvrpModes.mode(mode)));
        DvrpRoutingModule passenger = new DvrpRoutingModule(main,
                stages.getOrDefault(DvrpRoutingModuleProvider.Stage.ACCESS, walk),
                stages.getOrDefault(DvrpRoutingModuleProvider.Stage.EGRESS, walk),
                finder, mode, injector.getInstance(TimeInterpretation.class));
        return new PersonTypeDrtRoutingModule(passenger, main, finder,
                injector.getInstance(Key.get(StopAccessFallbacks.class, DvrpModes.mode(mode))));
    }

    /** Whether {@link Module} is installed for {@code mode} in this injector. */
    public static boolean isInstalled(Injector injector, String mode) {
        return injector.getExistingBinding(Key.get(StopAccessFallbacks.class, DvrpModes.mode(mode))) != null;
    }

    /**
     * Binding half of {@code drtStops=virtual} for one DRT mode; added via
     * {@code controler.addOverridingModule} after {@code DrtConfigComposer.installModules}. Needs the
     * config half ({@code DrtConfigComposer.applyDrtStops}: {@code transitStopFile} = the stop file,
     * default set {@code maxWalkDistance} = {@code drtPaxMaxWalkM}). The operational scheme stays
     * {@code serviceAreaBased}, so the rebalancing and analysis zone filters of the native modules
     * (which switch on the scheme) are those of today.
     * <ul>
     *   <li>the modal {@code AccessEgressFacilityFinder}: the native {@code ClosestAccessEgressFacilityFinder}
     *       over the stop file, built like the native {@code stopbased} one;</li>
     *   <li>{@link StopAccessFallbacks} (also as controler listener);</li>
     *   <li>the drt routing module: {@link DrtRoutingChain}.</li>
     * </ul>
     */
    public static final class Module extends AbstractDvrpModeModule {
        private final DrtConfigGroup drtCfg;

        public Module(DrtConfigGroup drtCfg) {
            super(drtCfg.getMode());
            this.drtCfg = drtCfg;
        }

        @Override
        public void install() {
            String stopFile = drtCfg.getTransitStopFile();
            if (stopFile == null || stopFile.isBlank()) {
                throw new IllegalStateException("drtStops=virtual: DRT mode '" + getMode() + "' has no transitStopFile;"
                        + " call DrtConfigComposer.applyDrtStops before installing the module");
            }
            double radius = drtCfg.addOrGetDrtOptimizationConstraintsParams()
                    .addOrGetDefaultDrtOptimizationConstraintsSet().maxWalkDistance;
            // read as the native stopbased scheme reads its transitStopFile (DrtModeRoutingModule)
            List<DrtStopFacility> stops = VirtualStopGenerator.read(
                    ConfigGroup.getInputFileURL(getConfig().getContext(), stopFile))
                    .stream().map(DrtStopFacilityImpl::createFromFacility).toList();
            if (stops.isEmpty()) {
                throw new IllegalStateException("drtStops=virtual: the stop file " + stopFile + " holds no stop");
            }
            bindModal(DvrpRoutingModule.AccessEgressFacilityFinder.class).toProvider(modalProvider(getter ->
                    new ClosestAccessEgressFacilityFinder(radius, getter.get(Network.class),
                            QuadTrees.createQuadTree(stops)))).asEagerSingleton();
            bindModal(StopAccessFallbacks.class).toInstance(new StopAccessFallbacks());
            addControlerListenerBinding().to(modalKey(StopAccessFallbacks.class));
            addRoutingModuleBinding(getMode()).toProvider(new DrtRoutingChain(getMode()));
        }
    }
}
