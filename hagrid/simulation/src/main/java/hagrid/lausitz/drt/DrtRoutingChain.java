package hagrid.lausitz.drt;

import com.google.inject.Binding;
import com.google.inject.Injector;
import com.google.inject.Key;
import hagrid.lausitz.drt.stops.PersonTypeDrtRoutingModule;
import jakarta.inject.Inject;
import jakarta.inject.Provider;
import org.matsim.contrib.dvrp.router.DvrpRoutingModuleProvider;
import org.matsim.contrib.dvrp.run.DvrpModes;
import org.matsim.core.router.RoutingModule;

/**
 * The drt routing module of a run with any of the two routing switches on, composed in ONE place so
 * the install order of their modules does not matter (both bind {@code addRoutingModuleBinding(mode)}
 * to this provider; the later binding wins, and both build the same chain):
 * <ol>
 *   <li>inner: {@link PersonTypeDrtRoutingModule} when {@code drtStops=virtual} is installed
 *       ({@link PersonTypeDrtRoutingModule.Module}), else the native module of
 *       {@link DvrpRoutingModuleProvider} - exactly what the native binding gives;</li>
 *   <li>outer: {@link ServiceWindowRoutingModule} when the DRT operating window is installed
 *       ({@link ServiceWindowModule} binds the modal {@link ServiceWindow}).</li>
 * </ol>
 * The window wrapper outside: it only acts on rail-feeder calls and never touches a parcel agent's
 * main-mode trip; the person-type split inside it sees every call the window lets through.
 */
public final class DrtRoutingChain implements Provider<RoutingModule> {

    private final String mode;
    @Inject
    private Injector injector;

    public DrtRoutingChain(String mode) {
        this.mode = mode;
    }

    @Override
    public RoutingModule get() {
        RoutingModule router;
        if (PersonTypeDrtRoutingModule.isInstalled(injector, mode)) {
            router = PersonTypeDrtRoutingModule.create(injector, mode);
        } else {
            DvrpRoutingModuleProvider nativeProvider = new DvrpRoutingModuleProvider(mode);
            injector.injectMembers(nativeProvider);
            router = nativeProvider.get();
        }
        Binding<ServiceWindow> window = injector.getExistingBinding(Key.get(ServiceWindow.class, DvrpModes.mode(mode)));
        return window == null ? router : new ServiceWindowRoutingModule(router, window.getProvider().get(), mode);
    }
}
