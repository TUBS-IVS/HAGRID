package hagrid.lausitz.drt;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.TransportMode;
import org.matsim.api.core.v01.population.Activity;
import org.matsim.api.core.v01.population.Leg;
import org.matsim.api.core.v01.population.Person;
import org.matsim.api.core.v01.population.Plan;
import org.matsim.api.core.v01.population.PopulationFactory;
import org.matsim.core.config.ConfigUtils;
import org.matsim.core.gbl.MatsimRandom;
import org.matsim.core.population.PopulationUtils;
import org.matsim.core.replanning.PlanStrategy;
import org.matsim.core.replanning.ReplanningContext;
import org.matsim.core.router.TripStructureUtils;
import org.matsim.core.utils.timing.TimeInterpretation;
import org.matsim.api.core.v01.population.HasPlansAndId;

import java.util.function.Consumer;

import static hagrid.lausitz.drt.ServiceWindowFixtures.id;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * The mode-choice half of the window: an innovated plan with a drt leg departing outside the window
 * is withdrawn after the strategy's modules ran (mode choice + reroute, time mutation, reroute), so
 * drt is never chosen outside the window and no such plan reaches the mobsim.
 */
@DisplayName("ServiceWindowPlanStrategy: innovations putting drt outside the window are withdrawn")
class ServiceWindowPlanStrategyTest {

    private static final ServiceWindow W = ServiceWindow.of(ServiceWindow.V2_REQUEST_OPEN_S,
            ServiceWindow.V2_LAST_PICKUP_S, 3000, 2500);
    private static final TimeInterpretation TI = TimeInterpretation.create(ConfigUtils.createConfig());

    @Test
    @DisplayName("mode choice puts drt on the 23:30 trip -> withdrawn, the previous plan stays selected, counted")
    void drtAfterLastPickupIsWithdrawn() {
        Person p = person(22 * 3600, 23.5 * 3600);
        Plan before = p.getSelectedPlan();
        ServiceWindowStats stats = new ServiceWindowStats(W, TransportMode.drt);
        run(p, plan -> setMode(plan, 1, TransportMode.drt), stats);
        assertThat(p.getSelectedPlan()).isSameAs(before);
        assertThat(p.getPlans()).hasSize(1).first().isSameAs(before);
        assertThat(stats.innovationsWithdrawn()).isEqualTo(1);
    }

    @Test
    @DisplayName("mode choice puts drt on the 22:00 trip -> kept")
    void drtInsideTheWindowIsKept() {
        Person p = person(22 * 3600, 23.5 * 3600);
        Plan before = p.getSelectedPlan();
        ServiceWindowStats stats = new ServiceWindowStats(W, TransportMode.drt);
        run(p, plan -> setMode(plan, 0, TransportMode.drt), stats);
        assertThat(p.getSelectedPlan()).isNotSameAs(before);
        assertThat(p.getPlans()).hasSize(2);
        assertThat(stats.innovationsWithdrawn()).isZero();
    }

    @Test
    @DisplayName("time mutation shifts a drt trip from 22:50 to 23:10 (no reroute) -> withdrawn")
    void timeMutationOutOfTheWindowIsWithdrawn() {
        Person p = person(22 * 3600 + 50 * 60, 23.5 * 3600);
        setMode(p.getSelectedPlan(), 0, TransportMode.drt);
        Plan before = p.getSelectedPlan();
        ServiceWindowStats stats = new ServiceWindowStats(W, TransportMode.drt);
        run(p, plan -> ((Activity) plan.getPlanElements().get(0)).setEndTime(23 * 3600 + 10 * 60), stats);
        assertThat(p.getSelectedPlan()).isSameAs(before);
        assertThat(stats.innovationsWithdrawn()).isEqualTo(1);
    }

    @Test
    @DisplayName("drt at 04:59 -> withdrawn; at 05:00 -> kept")
    void earlyMorning() {
        Person early = person(4 * 3600 + 59 * 60, 12 * 3600);
        Plan before = early.getSelectedPlan();
        ServiceWindowStats stats = new ServiceWindowStats(W, TransportMode.drt);
        run(early, plan -> setMode(plan, 0, TransportMode.drt), stats);
        assertThat(early.getSelectedPlan()).isSameAs(before);

        Person open = person(5 * 3600, 12 * 3600);
        run(open, plan -> setMode(plan, 0, TransportMode.drt), stats);
        assertThat(open.getPlans()).hasSize(2);
        assertThat(stats.innovationsWithdrawn()).isEqualTo(1);
    }

    @Test
    @DisplayName("a violation the previous plan already had does not block an in-window innovation (kept)")
    void inheritedViolationDoesNotPoisonInnovations() {
        Person p = person(22 * 3600, 23.5 * 3600);
        setMode(p.getSelectedPlan(), 1, TransportMode.drt);   // pre-existing: drt at 23:30
        ServiceWindowStats stats = new ServiceWindowStats(W, TransportMode.drt);
        run(p, plan -> setMode(plan, 0, TransportMode.drt), stats);   // adds an in-window drt trip only
        assertThat(p.getPlans()).hasSize(2);
        assertThat(stats.innovationsWithdrawn()).isZero();
    }

    @Test
    @DisplayName("an innovation adding a second out-of-window drt leg to a plan that already had one is withdrawn")
    void additionalViolationIsWithdrawn() {
        Person p = person(4 * 3600 + 30 * 60, 23.5 * 3600);
        setMode(p.getSelectedPlan(), 1, TransportMode.drt);   // pre-existing: drt at 23:30
        Plan before = p.getSelectedPlan();
        ServiceWindowStats stats = new ServiceWindowStats(W, TransportMode.drt);
        run(p, plan -> setMode(plan, 0, TransportMode.drt), stats);   // adds drt at 04:30
        assertThat(p.getSelectedPlan()).isSameAs(before);
        assertThat(p.getPlans()).hasSize(1);
        assertThat(stats.innovationsWithdrawn()).isEqualTo(1);
    }

    @Test
    @DisplayName("a withdrawal re-selects the previous plan without a MatsimRandom draw")
    void withdrawalDrawsNoRandomNumber() {
        Person p = person(22 * 3600, 23.5 * 3600);
        p.addPlan(PopulationUtils.createPlan(p));   // a second plan the random re-selection could pick
        Plan before = p.getSelectedPlan();
        ServiceWindowStats stats = new ServiceWindowStats(W, TransportMode.drt);
        MatsimRandom.reset(4711L);
        run(p, plan -> setMode(plan, 1, TransportMode.drt), stats);
        double afterWithdrawal = MatsimRandom.getRandom().nextDouble();
        MatsimRandom.reset(4711L);
        double untouched = MatsimRandom.getRandom().nextDouble();
        assertThat(stats.innovationsWithdrawn()).isEqualTo(1);
        assertThat(p.getSelectedPlan()).isSameAs(before);
        assertThat(afterWithdrawal).as("RNG state unchanged by the withdrawal").isEqualTo(untouched);
    }

    // ---- fixtures ---------------------------------------------------------------------------

    /** Applies {@code change} the way PlanStrategyImpl does: copy the selected plan, make it selected, modify. */
    private static void run(Person p, Consumer<Plan> change, ServiceWindowStats stats) {
        PlanStrategy delegate = new PlanStrategy() {
            Plan pending;

            @Override
            public void run(HasPlansAndId<Plan, Person> person) {
                pending = person.createCopyOfSelectedPlanAndMakeSelected();
            }

            @Override
            public void init(ReplanningContext ctx) {
            }

            @Override
            public void finish() {
                change.accept(pending);   // modules run at finish (multithreaded modules)
            }
        };
        ServiceWindowPlanStrategy s = new ServiceWindowPlanStrategy(delegate, W, TransportMode.drt, TI, stats);
        s.init(null);
        s.run(p);
        s.finish();
    }

    /** home (ends {@code dep1}) - walk - work (ends {@code dep2}) - walk - home. */
    private static Person person(double dep1, double dep2) {
        PopulationFactory pf = PopulationUtils.getFactory();
        Person p = pf.createPerson(Id.createPersonId("p"));
        Plan plan = pf.createPlan();
        Activity home = pf.createActivityFromLinkId("home", id("dep"));
        home.setEndTime(dep1);
        plan.addActivity(home);
        plan.addLeg(leg(TransportMode.walk));
        Activity work = pf.createActivityFromLinkId("work", id("go"));
        work.setEndTime(dep2);
        plan.addActivity(work);
        plan.addLeg(leg(TransportMode.walk));
        plan.addActivity(pf.createActivityFromLinkId("home", id("dep")));
        p.addPlan(plan);
        p.setSelectedPlan(plan);
        return p;
    }

    private static Leg leg(String mode) {
        Leg l = PopulationUtils.createLeg(mode);
        l.setTravelTime(600);
        TripStructureUtils.setRoutingMode(l, mode);
        return l;
    }

    private static void setMode(Plan plan, int trip, String mode) {
        Leg l = TripStructureUtils.getLegs(plan).get(trip);
        l.setMode(mode);
        TripStructureUtils.setRoutingMode(l, mode);
    }
}
