package hagrid.lausitz.modular;

import org.matsim.core.controler.events.IterationStartsEvent;
import org.matsim.core.controler.listener.IterationStartsListener;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Observed {@code routedDurationS / minimumChainDurationS} per dispatched tour, published as the
 * {@code chain_ratio_*} rows of {@code modular_tour_stats.csv} (plan 2026-09-05 §3).
 *
 * <p><b>Two definitions, one per {@code modularDispatch} rule (Teilplan B task B10).</b> Under
 * {@code legacy} the numerator is the whole routed excursion INCLUDING the approach, against a
 * bound without it - so a short tour with a long approach shows ratios above 2. Under {@code v2}
 * it is the routed chain CORE (no approach) against the same core bound: like with like, which is
 * what {@link Modular#CHAIN_BOOTSTRAP_FACTOR} scales. {@code run_metadata.json}'s
 * {@code modular_dispatch} says which one a CSV holds; the two are not comparable.
 *
 * <p>These are the numbers that retire {@link Modular#CHAIN_BOOTSTRAP_FACTOR}: it is the one
 * guessed constant in the honest-envelope fix, and it can only be replaced by measurement if the
 * measurement is published. A plain list is enough - one entry per dispatched tour, i.e. tens
 * per iteration.
 *
 * <p><b>Why its own object, bound in every arm (audit 2026-11-17 MOD-07).</b> Until 2026-11-18
 * the ratios lived in {@link ModularBudgetStats}, which exists only under
 * {@code budgetMode=selfref}; every budget-off arm recorded them into the dispatcher's private
 * stand-in and threw them away. The ratio is not a budget feature - the learned chain envelope
 * ({@link FreightChainProfile}) is bound unconditionally for the same reason - so this object is
 * bound unconditionally too, by {@link ModularDispatchModule}, the same way: one controller-scoped
 * eager singleton, referenced by the controler-listener binding (per-iteration reset), by the
 * QSim-scoped {@link ModularTourDispatcher} (records) and by {@link ModularKpiHandler}
 * (publishes). Recording never feeds back into a dispatch decision.
 *
 * <p><b>Reset per iteration, at iteration START</b> - the same basis as every other row in the
 * CSV (see {@link ModularBudgetStats} for the reasoning). Not thread-safe and does not need to
 * be: DVRP's optimizer loop is single-threaded and the reset runs on the controler thread
 * between mobsims.
 */
public final class ModularChainRatioStats implements IterationStartsListener {

    private final List<Double> chainRatios = new ArrayList<>();

    /**
     * Package-private ON PURPOSE, like {@link ModularBudgetStats}'s: without a public no-arg
     * constructor Guice cannot JIT-create a second, never-recorded instance if the explicit
     * binding were ever lost - a missing binding fails at injector creation instead.
     */
    ModularChainRatioStats() {
    }

    /**
     * Records one dispatch's {@code routedDurationS / minimumChainDurationS}. Rejects
     * non-positive and non-finite values rather than letting them poison the published p90 - the
     * ratio's denominator is a proven positive lower bound, so anything else means the caller is
     * passing something other than what this method is documented to take.
     */
    void recordChainRatio(double ratio) {
        if (!(ratio > 0.0) || Double.isInfinite(ratio)) {
            throw new IllegalArgumentException(
                    "chain ratio must be positive and finite, got " + ratio);
        }
        chainRatios.add(ratio);
    }

    /** Dispatches whose chain ratio was recorded in the current iteration. */
    public int chainRatioSamples() {
        return chainRatios.size();
    }

    /**
     * Nearest-rank p90 of the observed {@code routedDurationS / minimumChainDurationS}, or
     * {@link Double#NaN} when nothing was dispatched.
     *
     * <p>Nearest-rank rather than an interpolating percentile: with tens of samples the
     * interpolation would invent a value between two measurements, and the point of this number
     * is to report what was actually observed. Sorting a COPY - the insertion order of
     * {@link #chainRatios} is not otherwise meaningful, but mutating it here would make the
     * accessor order-dependent if it were ever called twice with a dispatch in between.
     */
    public double chainRatioP90() {
        return chainRatioQuantile(0.90);
    }

    /** Largest observed chain ratio, or {@link Double#NaN} when nothing was dispatched. */
    public double chainRatioMax() {
        return chainRatioQuantile(1.0);
    }

    private double chainRatioQuantile(double q) {
        if (chainRatios.isEmpty()) {
            return Double.NaN;
        }
        List<Double> sorted = new ArrayList<>(chainRatios);
        Collections.sort(sorted);
        int rank = (int) Math.ceil(q * sorted.size());
        return sorted.get(Math.min(sorted.size(), Math.max(1, rank)) - 1);
    }

    /** Clears the ratios so they describe ONE iteration, like every other row in the CSV. */
    @Override
    public void notifyIterationStarts(IterationStartsEvent event) {
        chainRatios.clear();
    }
}
