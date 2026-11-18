package hagrid.lausitz.simulation;

import org.matsim.core.config.ConfigUtils;
import org.matsim.core.population.PersonUtils;
import org.matsim.core.population.io.StreamingPopulationReader;
import org.matsim.core.scenario.ScenarioUtils;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.OptionalDouble;
import java.util.stream.DoubleStream;

/**
 * The reference income of the native matsim-lausitz scoring (spec 2026-11-17 DRT-02).
 *
 * <p>{@code playground.vsp.scoring.IncomeDependentUtilityOfMoneyPersonScoringParameters} (vsp
 * contrib 2025.0, bound by {@code LausitzScenario.prepareControler}) computes its reference in the
 * constructor, from the {@code Population} it is injected with: the mean of
 * {@link PersonUtils#getIncome} over every person whose income attribute is set and positive.
 * There is no constructor argument or config key for it. In a native run that population is the
 * full, unclipped plans file; in HAGRID it would be the population clipped to the Hoyerswerda
 * service area, whose mean is a different number. The spec fixes the native reference, so this
 * class computes the SAME statistic over the unclipped file ({@code source.plansRaw}), streaming
 * it person by person instead of holding 1.2 million persons in memory.</p>
 *
 * <p>Deliberately not cached: it is recomputed on every call (about half a minute on the 100 %
 * file), so a re-staged plans file can never be answered from a stale value.</p>
 */
public final class NativeIncomeReference {

    private NativeIncomeReference() {
    }

    /**
     * Mean positive income over the unclipped native population, with the native class's filter
     * (attribute present, value &gt; 0) and its averaging ({@link DoubleStream#average()} in file
     * order).
     *
     * @param plansRaw unclipped native plans file
     * @return the reference income
     * @throws IllegalStateException if the file does not exist or no person carries a positive
     *                               income (the native class aborts in that case as well)
     */
    public static double compute(Path plansRaw) {
        if (!Files.isRegularFile(plansRaw)) {
            throw new IllegalStateException("incomeDependentMoney: native plans file not found: "
                    + plansRaw.toAbsolutePath());
        }
        DoubleStream.Builder incomes = DoubleStream.builder();
        StreamingPopulationReader reader =
                new StreamingPopulationReader(ScenarioUtils.createScenario(ConfigUtils.createConfig()));
        reader.addAlgorithm(person -> {
            Double income = PersonUtils.getIncome(person);
            if (income != null) {
                incomes.add(income);
            }
        });
        reader.readFile(plansRaw.toString());
        OptionalDouble mean = incomes.build().filter(d -> d > 0).average();
        if (mean.isEmpty()) {
            throw new IllegalStateException("incomeDependentMoney is on, but not a single person in "
                    + plansRaw.toAbsolutePath() + " carries a positive 'income'"
                    + " attribute. Without it every person would score money with factor 1,"
                    + " which is the switch-off state. Stage a population with incomes or switch"
                    + " incomeDependentMoney off.");
        }
        return mean.getAsDouble();
    }
}
