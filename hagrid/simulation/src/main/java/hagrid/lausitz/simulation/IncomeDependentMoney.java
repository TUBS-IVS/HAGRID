package hagrid.lausitz.simulation;

import hagrid.core.simulation.HAGRIDSimulationConfig;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.population.Person;
import org.matsim.api.core.v01.population.Population;
import org.matsim.core.config.Config;
import org.matsim.core.config.groups.ScenarioConfigGroup;
import org.matsim.core.config.groups.ScoringConfigGroup;
import org.matsim.core.controler.AbstractModule;
import org.matsim.core.controler.Controler;
import org.matsim.core.population.PersonUtils;
import org.matsim.core.population.PopulationUtils;
import org.matsim.core.scoring.functions.ActivityUtilityParameters;
import org.matsim.core.scoring.functions.ScoringParameters;
import org.matsim.core.scoring.functions.ScoringParametersForPerson;
import org.matsim.pt.PtConstants;
import org.matsim.pt.config.TransitConfigGroup;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.OptionalDouble;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Income-dependent marginal utility of money with the NATIVE reference income (spec 2026-11-17
 * DRT-02, runner key {@code incomeDependentMoney}).
 *
 * <p>Same parameters and the same formula as
 * {@code playground.vsp.scoring.IncomeDependentUtilityOfMoneyPersonScoringParameters} (vsp contrib
 * 2025.0, bound by {@code LausitzScenario.prepareControler}):</p>
 * <pre>
 *   marginalUtilityOfMoney(person) = subpopulationMarginalUtilityOfMoney * reference / income(person)
 * </pre>
 * <p>for a person whose {@code income} attribute is set and positive; every other person keeps
 * the subpopulation value. The one difference: the native class computes {@code reference} in its
 * constructor as the mean over the INJECTED population, which in HAGRID is the population clipped
 * to the service area. Its constructor is package-private and the field final, so the reference
 * cannot be set from outside; this class takes it as a constructor argument instead, computed by
 * {@link NativeIncomeReference} over the unclipped native file.</p>
 */
public final class IncomeDependentMoney implements ScoringParametersForPerson {

    private static final Logger LOG = LogManager.getLogger(IncomeDependentMoney.class);

    /** Subpopulation of the passenger agents (the one {@code LausitzDrtPreprocessor} keeps). */
    static final String PERSON_SUBPOPULATION = "person";

    private final ScoringConfigGroup config;
    private final ScenarioConfigGroup scConfig;
    private final TransitConfigGroup transitConfigGroup;
    private final double referenceIncome;
    private final Map<Id<Person>, ScoringParameters> params = new ConcurrentHashMap<>();
    private final Map<String, Map<String, ActivityUtilityParameters>> activityParamsPerSubpopulation =
            new ConcurrentHashMap<>();

    /**
     * @param config          the run config (scoring, scenario and transit groups are read)
     * @param referenceIncome the native reference income; must be positive and finite
     */
    public IncomeDependentMoney(Config config, double referenceIncome) {
        if (!(referenceIncome > 0) || Double.isInfinite(referenceIncome)) {
            throw new IllegalArgumentException("reference income must be positive and finite: "
                    + referenceIncome);
        }
        this.config = config.scoring();
        this.scConfig = config.scenario();
        this.transitConfigGroup = config.transit();
        this.referenceIncome = referenceIncome;
    }

    /** @return the reference income this instance scales with */
    public double referenceIncome() {
        return referenceIncome;
    }

    /** Line for line the native {@code getScoringParameters}, with the fixed reference. */
    @Override
    public ScoringParameters getScoringParameters(Person person) {
        ScoringParameters cached = params.get(person.getId());
        if (cached != null) {
            return cached;
        }
        final String subpopulation = PopulationUtils.getSubpopulation(person) == null
                ? "default" : PopulationUtils.getSubpopulation(person);
        ScoringConfigGroup.ScoringParameterSet subpopulationScoringParams =
                this.config.getScoringParameters(subpopulation);
        Map<String, ActivityUtilityParameters> activityParams =
                activityParamsPerSubpopulation.computeIfAbsent(subpopulation, k -> {
                    Map<String, ActivityUtilityParameters> m = new TreeMap<>();
                    for (ScoringConfigGroup.ActivityParams ap : subpopulationScoringParams.getActivityParams()) {
                        m.put(ap.getActivityType(), new ActivityUtilityParameters.Builder(ap).build());
                    }
                    return m;
                });
        ScoringParameters.Builder builder = new ScoringParameters.Builder(
                this.config, subpopulationScoringParams, activityParams, scConfig);
        if (transitConfigGroup.isUseTransit()) {
            ScoringConfigGroup.ActivityParams transitActivityParams =
                    new ScoringConfigGroup.ActivityParams(PtConstants.TRANSIT_ACTIVITY_TYPE);
            transitActivityParams.setTypicalDuration(120.0);
            transitActivityParams.setOpeningTime(0.);
            transitActivityParams.setClosingTime(0.);
            ActivityUtilityParameters.Builder modeParamsBuilder =
                    new ActivityUtilityParameters.Builder(transitActivityParams);
            modeParamsBuilder.setScoreAtAll(false);
            builder.setActivityParameters(PtConstants.TRANSIT_ACTIVITY_TYPE, modeParamsBuilder.build());
        }
        Double income = PersonUtils.getIncome(person);
        if (income != null && income > 0) {
            builder.setMarginalUtilityOfMoney(
                    subpopulationScoringParams.getMarginalUtilityOfMoney() * referenceIncome / income);
        }
        ScoringParameters built = builder.build();
        params.put(person.getId(), built);
        return built;
    }

    /**
     * Start-up guard (plan review focus 5): with the switch on, a population whose passengers
     * carry no income would run with factor 1 for everyone, i.e. silently as the switch-off state.
     * Aborts if no person carries a positive income, or if any person of the passenger
     * subpopulation {@value #PERSON_SUBPOPULATION} lacks one. Other subpopulations (parcel agents,
     * commercial traffic) keep the subpopulation value, as in the native class.
     *
     * @throws IllegalStateException naming the count and the first offending persons
     */
    public static void requireIncomes(Population population) {
        int withIncome = 0;
        int passengersWithout = 0;
        List<String> examples = new ArrayList<>();
        for (Person person : population.getPersons().values()) {
            Double income = PersonUtils.getIncome(person);
            boolean positive = income != null && income > 0;
            if (positive) {
                withIncome++;
            } else if (PERSON_SUBPOPULATION.equals(PopulationUtils.getSubpopulation(person))) {
                passengersWithout++;
                if (examples.size() < 5) {
                    examples.add(person.getId().toString());
                }
            }
        }
        if (withIncome == 0 || passengersWithout > 0) {
            throw new IllegalStateException("incomeDependentMoney is on, but " + (withIncome == 0
                    ? "no person of the loaded population carries a positive 'income' attribute"
                    : passengersWithout + " person(s) of subpopulation '" + PERSON_SUBPOPULATION
                    + "' carry no positive 'income' attribute (e.g. " + examples + ")")
                    + ". They would score money with factor 1, i.e. as if the switch were off."
                    + " Re-prepare the inputs from a population with incomes, or switch"
                    + " incomeDependentMoney off.");
        }
    }

    /**
     * Wires the switch into a DRT run: no-op when off (the MATSim default binding stays). When on:
     * checks the loaded population ({@link #requireIncomes}), takes the native reference the
     * validation recorded on {@code cfg} (computes it over the unclipped plans file only if none
     * is recorded), binds {@link ScoringParametersForPerson} to this class the way
     * {@code LausitzScenario.prepareControler} binds the native one, and records the reference on
     * {@code cfg} for {@code run_metadata.json}.
     *
     * @return the reference income, empty when the switch is off
     */
    public static OptionalDouble install(Controler controler, HAGRIDSimulationConfig cfg) {
        if (!cfg.isIncomeDependentMoney()) {
            return OptionalDouble.empty();
        }
        requireIncomes(controler.getScenario().getPopulation());
        // Computed once: the fingerprint check during validation already streamed the unclipped
        // file and recorded the reference on cfg; only a caller that skipped validation computes.
        Double validated = cfg.getIncomeReference();
        double reference = validated != null ? validated
                : NativeIncomeReference.compute(Path.of(cfg.getPassengerPlansRaw()));
        IncomeDependentMoney bound = new IncomeDependentMoney(controler.getConfig(), reference);
        controler.addOverridingModule(new AbstractModule() {
            @Override
            public void install() {
                bind(ScoringParametersForPerson.class).toInstance(bound);
            }
        });
        cfg.setIncomeReference(reference);
        LOG.info("incomeDependentMoney: ScoringParametersForPerson -> {} with the native reference"
                + " income {} (mean positive income over {})", IncomeDependentMoney.class.getSimpleName(),
                reference, cfg.getPassengerPlansRaw());
        return OptionalDouble.of(reference);
    }
}
