package hagrid.lausitz.drt;

import jakarta.inject.Inject;
import com.google.inject.Injector;
import jakarta.inject.Provider;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.matsim.api.core.v01.population.HasPlansAndId;
import org.matsim.api.core.v01.population.Leg;
import org.matsim.api.core.v01.population.Person;
import org.matsim.api.core.v01.population.Plan;
import org.matsim.api.core.v01.population.PlanElement;
import org.matsim.core.replanning.PlanStrategy;
import org.matsim.core.replanning.ReplanningContext;
import org.matsim.core.utils.misc.OptionalTime;
import org.matsim.core.utils.timing.TimeInterpretation;
import org.matsim.core.utils.timing.TimeTracker;

import java.util.ArrayList;
import java.util.List;

/**
 * Mode-choice half of the window (spec 2026-11-17 section 7.2: outside the window drt is not
 * selectable): wraps an innovative plan strategy (SubtourModeChoice, TimeAllocationMutator, ReRoute).
 * After the strategy's modules have run, an innovated plan with a drt leg whose planned departure -
 * walked along the plan with the run's {@link TimeInterpretation}, so a time mutation without a reroute
 * is seen too - lies outside the window is withdrawn: removed again, and the person keeps the plan it
 * executed last iteration. The withdrawal is counted ({@link ServiceWindowStats}) and logged. Only
 * violations the innovation ADDED count: the innovated plan is withdrawn when it has more out-of-window
 * drt legs than the previously executed plan (compared with that plan, not with the selector's copy
 * source, which the strategy interface does not expose).
 *
 * <p>Why not a smaller choice set: MATSim 2025.0 asks {@code PermissibleModesCalculator} per plan, not
 * per subtour or trip, and 15 % of the Hoyerswerda persons have at least one departure outside 05-23 h
 * (6,201 of 41,937 in the v1 clipped plans; 6 % of trips) - a plan-level filter would bar them from drt
 * all day. Withdrawing the draw keeps drt open for their in-window trips. Cost: a draw that would have
 * put drt on an out-of-window trip is spent without innovation for that person in that iteration.
 */
public final class ServiceWindowPlanStrategy implements PlanStrategy {

    private static final Logger LOG = LogManager.getLogger(ServiceWindowPlanStrategy.class);

    private final PlanStrategy delegate;
    private final ServiceWindow window;
    private final String mode;
    private final TimeInterpretation timeInterpretation;
    private final ServiceWindowStats stats;
    private final List<Handled> handled = new ArrayList<>();

    private record Handled(HasPlansAndId<Plan, Person> person, Plan before, Plan created) {
    }

    public ServiceWindowPlanStrategy(PlanStrategy delegate, ServiceWindow window, String mode,
                                     TimeInterpretation timeInterpretation, ServiceWindowStats stats) {
        this.delegate = delegate;
        this.window = window;
        this.mode = mode;
        this.timeInterpretation = timeInterpretation;
        this.stats = stats;
    }

    @Override
    public void init(ReplanningContext replanningContext) {
        handled.clear();
        delegate.init(replanningContext);
    }

    @Override
    public void run(HasPlansAndId<Plan, Person> person) {
        Plan before = person.getSelectedPlan();
        delegate.run(person);
        Plan created = person.getSelectedPlan();
        if (created != before) {
            handled.add(new Handled(person, before, created));
        }
    }

    @Override
    public void finish() {
        delegate.finish();   // multithreaded modules apply their changes here
        int withdrawn = 0;
        for (Handled h : handled) {
            // only what the innovation ADDED counts: a violation the previous plan already carried (e.g.
            // a late leg from before the window was set) must not block every later innovation
            if (violations(h.created()) <= (h.before() == null ? 0 : violations(h.before()))) {
                continue;
            }
            // re-select first: removing the SELECTED plan makes MATSim pick a random one (a MatsimRandom draw)
            if (h.before() != null && h.person().getPlans().contains(h.before())) {
                h.person().setSelectedPlan(h.before());
            }
            h.person().removePlan(h.created());
            withdrawn++;
        }
        handled.clear();
        if (withdrawn > 0) {
            LOG.info("DRT service window: {} innovated plan(s) withdrawn by {} (a {} leg departing outside [{}, {}])",
                    withdrawn, delegate, mode, window.requestOpen(), window.lastPickup());
        }
        stats.addInnovationsWithdrawn(withdrawn);
    }

    /** Number of {@code mode} legs of {@code plan} that depart, as planned, outside the window. */
    int violations(Plan plan) {
        TimeTracker tracker = new TimeTracker(timeInterpretation);
        int n = 0;
        for (PlanElement pe : plan.getPlanElements()) {
            if (pe instanceof Leg leg && mode.equals(leg.getMode())) {
                OptionalTime dep = tracker.getTime();
                if (dep.isDefined() && !window.admits(dep.seconds())) {
                    n++;
                }
            }
            if (tracker.getTime().isUndefined()) {
                return n;   // an activity without end time or duration: later departures are unknown
            }
            tracker.addElement(pe);
        }
        return n;
    }

    @Override
    public String toString() {
        return "ServiceWindow(" + delegate + ")";
    }

    /**
     * Builds the native strategy of {@code nativeProvider} (e.g. {@code new strategies.SubtourModeChoice()},
     * field-injected here: MATSim's injector has just-in-time bindings disabled, so the native provider
     * class cannot be looked up) and wraps it.
     */
    static final class WindowedProvider implements Provider<PlanStrategy> {
        private final Provider<PlanStrategy> nativeProvider;
        private final ServiceWindow window;
        private final String mode;
        @Inject
        private Injector injector;
        @Inject
        private TimeInterpretation timeInterpretation;
        @Inject
        private ServiceWindowStats stats;

        WindowedProvider(Provider<PlanStrategy> nativeProvider, ServiceWindow window, String mode) {
            this.nativeProvider = nativeProvider;
            this.window = window;
            this.mode = mode;
        }

        @Override
        public PlanStrategy get() {
            injector.injectMembers(nativeProvider);
            return new ServiceWindowPlanStrategy(nativeProvider.get(), window, mode, timeInterpretation, stats);
        }
    }
}
