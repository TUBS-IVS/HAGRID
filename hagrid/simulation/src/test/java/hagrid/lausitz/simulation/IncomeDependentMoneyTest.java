package hagrid.lausitz.simulation;

import hagrid.core.simulation.HAGRIDSimulationConfig;
import hagrid.core.simulation.SimulationRunnerUtils;
import hagrid.lausitz.drt.DrtInputsFingerprint;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.api.io.TempDir;
import org.matsim.api.core.v01.Coord;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.Scenario;
import org.matsim.api.core.v01.network.Link;
import org.matsim.api.core.v01.network.Network;
import org.matsim.api.core.v01.network.Node;
import org.matsim.api.core.v01.population.Activity;
import org.matsim.api.core.v01.population.Person;
import org.matsim.api.core.v01.population.Plan;
import org.matsim.api.core.v01.population.Population;
import org.matsim.api.core.v01.population.PopulationFactory;
import org.matsim.core.config.Config;
import org.matsim.core.config.ConfigUtils;
import org.matsim.core.config.groups.ReplanningConfigGroup;
import org.matsim.core.config.groups.ScenarioConfigGroup;
import org.matsim.core.config.groups.ScoringConfigGroup;
import org.matsim.core.controler.Controler;
import org.matsim.core.controler.OutputDirectoryHierarchy;
import org.matsim.core.population.PersonUtils;
import org.matsim.core.population.PopulationUtils;
import org.matsim.core.population.io.PopulationWriter;
import org.matsim.core.scenario.ScenarioUtils;
import org.matsim.core.scoring.functions.CharyparNagelMoneyScoring;
import org.matsim.core.scoring.functions.ScoringParameters;
import org.matsim.core.scoring.functions.ScoringParametersForPerson;
import org.matsim.core.scoring.functions.SubpopulationScoringParameters;
import org.matsim.pt.config.TransitConfigGroup;
import org.matsim.testcases.MatsimTestUtils;

import java.lang.reflect.Constructor;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.OptionalDouble;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

/**
 * DRT-02 ({@code incomeDependentMoney}): income-dependent marginal utility of money with the
 * native reference income (spec 2026-11-17, plan Task A19).
 */
@DisplayName("incomeDependentMoney (DRT-02)")
class IncomeDependentMoneyTest {

    private static final String BASE = "concept=drt_baseline,date=2025-05-13,maxIter=3";
    private static final double CONFIG_MONEY = 0.8;

    /** MATSim output (log files stay open until shutdown, which a JUnit TempDir cannot delete). */
    @RegisterExtension
    MatsimTestUtils utils = new MatsimTestUtils();

    @AfterEach
    void clearRoot() {
        System.clearProperty("hagrid.pipeline.root");
    }

    // ---------------------------------------------------------------- native reference

    @Test
    @DisplayName("reference = mean of the POSITIVE incomes in the unclipped file (native filter)")
    void referenceIsMeanOfPositiveIncomes(@TempDir Path dir) {
        Path plans = dir.resolve("raw.plans.xml.gz");
        writePlans(plans, new Object[][]{
                {"a", "person", 1000.0}, {"b", "person", 3000.0}, {"zero", "person", 0.0},
                {"neg", "person", -5.0}, {"van", "goodsTraffic", null}});
        assertThat(NativeIncomeReference.compute(plans)).isEqualTo(2000.0);
    }

    @Test
    @DisplayName("no positive income in the native file -> aborts with a message")
    void referenceWithoutIncomesAborts(@TempDir Path dir) {
        Path plans = dir.resolve("raw.plans.xml.gz");
        writePlans(plans, new Object[][]{{"a", "person", null}, {"b", "person", 0.0}});
        assertThatThrownBy(() -> NativeIncomeReference.compute(plans))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("incomeDependentMoney")
                .hasMessageContaining("income");
    }

    // ---------------------------------------------------------------- mechanism

    /**
     * Controlled: one fixed money amount, everything else equal. Income = reference scores the
     * config marginal utility; half the income scores twice of it (native formula
     * {@code mum * reference / income}); no income keeps the config value.
     */
    @Test
    @DisplayName("fixed money amount: income = ref -> config value, half income -> twice, no income -> config value")
    void fixedMoneyAmountMechanism() {
        Config config = scoringConfig(false);
        double ref = 2000.0;
        IncomeDependentMoney params = new IncomeDependentMoney(config, ref);
        Person atRef = person("atRef", "person", ref);
        Person half = person("half", "person", ref / 2);
        Person none = person("none", "goodsTraffic", null);

        assertThat(moneyScore(params.getScoringParameters(atRef), -10.0)).isCloseTo(-10.0 * CONFIG_MONEY, within(1e-12));
        assertThat(moneyScore(params.getScoringParameters(half), -10.0)).isCloseTo(-20.0 * CONFIG_MONEY, within(1e-12));
        assertThat(moneyScore(params.getScoringParameters(none), -10.0)).isCloseTo(-10.0 * CONFIG_MONEY, within(1e-12));

        // every other score part is identical: only the money term moves
        ScoringParameters a = params.getScoringParameters(atRef);
        ScoringParameters h = params.getScoringParameters(half);
        assertThat(h.marginalUtilityOfPerforming_s).isEqualTo(a.marginalUtilityOfPerforming_s);
        assertThat(h.marginalUtilityOfWaiting_s).isEqualTo(a.marginalUtilityOfWaiting_s);
        assertThat(h.modeParams.keySet()).isEqualTo(a.modeParams.keySet());
        assertThat(h.utilParams.keySet()).isEqualTo(a.utilParams.keySet());
    }

    /**
     * Same formula as the native class: built over population P, the native class and this class
     * with reference = mean(P) give every person the same marginal utility of money and the same
     * activity parameters (incl. the pt interaction activity with transit on).
     */
    @Test
    @DisplayName("equals the native vsp class when given the same reference")
    void equalsNativeClassAtSameReference() throws Exception {
        Config config = scoringConfig(true);
        Population pop = PopulationUtils.createPopulation(ConfigUtils.createConfig());
        pop.addPerson(person("p1", "person", 900.0));
        pop.addPerson(person("p2", "person", 1500.0));
        pop.addPerson(person("p3", "person", 2400.0));
        pop.addPerson(person("van", "goodsTraffic", null));
        ScoringParametersForPerson nat = nativeParams(pop, config);
        IncomeDependentMoney own = new IncomeDependentMoney(config, (900.0 + 1500.0 + 2400.0) / 3);
        for (Person p : pop.getPersons().values()) {
            ScoringParameters n = nat.getScoringParameters(p);
            ScoringParameters o = own.getScoringParameters(p);
            assertThat(o.marginalUtilityOfMoney).as(p.getId().toString())
                    .isCloseTo(n.marginalUtilityOfMoney, within(1e-12));
            assertThat(o.utilParams.keySet()).isEqualTo(n.utilParams.keySet());
            assertThat(o.marginalUtilityOfPerforming_s).isEqualTo(n.marginalUtilityOfPerforming_s);
        }
    }

    // ---------------------------------------------------------------- start-up guard (focus 5)

    @Test
    @DisplayName("population without any income -> start aborts with a message, not factor 1")
    void guardAbortsWithoutIncome() {
        Population pop = PopulationUtils.createPopulation(ConfigUtils.createConfig());
        pop.addPerson(person("a", "person", null));
        pop.addPerson(person("b", "person", null));
        assertThatThrownBy(() -> IncomeDependentMoney.requireIncomes(pop))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("incomeDependentMoney")
                .hasMessageContaining("factor 1");
    }

    @Test
    @DisplayName("one passenger without income -> aborts; parcel/commercial agents without income are fine")
    void guardChecksPassengersOnly() {
        Population ok = PopulationUtils.createPopulation(ConfigUtils.createConfig());
        ok.addPerson(person("a", "person", 1000.0));
        ok.addPerson(person("parcel", "parcel", null));
        IncomeDependentMoney.requireIncomes(ok);

        Population bad = PopulationUtils.createPopulation(ConfigUtils.createConfig());
        bad.addPerson(person("a", "person", 1000.0));
        bad.addPerson(person("b", "person", null));
        assertThatThrownBy(() -> IncomeDependentMoney.requireIncomes(bad))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("1 person(s)")
                .hasMessageContaining("[b]");
    }

    // ---------------------------------------------------------------- wiring through the controler

    @Test
    @DisplayName("switch off: install is a no-op, the controler keeps the MATSim default binding")
    void offKeepsDefaultBinding(@TempDir Path dir) {
        System.setProperty("hagrid.pipeline.root", dir.toString());
        HAGRIDSimulationConfig cfg = SimulationRunnerUtils.parseScenario(BASE);
        Controler controler = controler(Path.of(utils.getOutputDirectory()), List.of(person("a", "person", 1000.0)));
        assertThat(IncomeDependentMoney.install(controler, cfg)).isEqualTo(OptionalDouble.empty());
        controler.run();
        assertThat(controler.getInjector().getInstance(ScoringParametersForPerson.class))
                .isInstanceOf(SubpopulationScoringParameters.class);
        assertThat(cfg.getIncomeReference()).isNull();
    }

    @Test
    @DisplayName("switch on: the controler scores with the native reference from the unclipped file")
    void onBindsNativeReference(@TempDir Path dir) {
        System.setProperty("hagrid.pipeline.root", dir.toString());
        HAGRIDSimulationConfig cfg = SimulationRunnerUtils.parseScenario(BASE + ",incomeDependentMoney=true");
        // unclipped native file: mean 2000; the loaded (clipped) population alone would give 1000
        writePlans(Path.of(cfg.getPassengerPlansRaw()), new Object[][]{
                {"a", "person", 1000.0}, {"far", "person", 3000.0}});
        Person a = person("a", "person", 1000.0);
        Controler controler = controler(Path.of(utils.getOutputDirectory()), List.of(a));
        assertThat(IncomeDependentMoney.install(controler, cfg)).isEqualTo(OptionalDouble.of(2000.0));
        controler.run();
        ScoringParametersForPerson bound = controler.getInjector().getInstance(ScoringParametersForPerson.class);
        assertThat(bound).isInstanceOf(IncomeDependentMoney.class);
        assertThat(bound.getScoringParameters(a).marginalUtilityOfMoney)
                .isCloseTo(2.0 * CONFIG_MONEY, within(1e-12));
        assertThat(cfg.getIncomeReference()).isEqualTo(2000.0);
    }

    @Test
    @DisplayName("computed once: the fingerprint check records the reference, install reuses it without re-reading")
    void installReusesValidatedReference(@TempDir Path dir) throws Exception {
        System.setProperty("hagrid.pipeline.root", dir.toString());
        HAGRIDSimulationConfig cfg = SimulationRunnerUtils.parseScenario(BASE + ",incomeDependentMoney=true");
        Path plansRaw = Path.of(cfg.getPassengerPlansRaw());
        writePlans(plansRaw, new Object[][]{{"a", "person", 1000.0}, {"b", "person", 2000.0}});
        Path fp = Path.of(cfg.getDrtInputsFingerprint());
        Files.createDirectories(fp.getParent());
        Files.writeString(fp, "");
        assertThat(cfg.getIncomeReference()).isNull();
        DrtInputsFingerprint.mismatches(cfg, fp);
        assertThat(cfg.getIncomeReference()).as("recorded by validation").isEqualTo(1500.0);

        // The file is gone: a recompute in install would throw "native plans file not found".
        Files.delete(plansRaw);
        Controler controler = controler(Path.of(utils.getOutputDirectory()), List.of(person("a", "person", 1000.0)));
        assertThat(IncomeDependentMoney.install(controler, cfg)).isEqualTo(OptionalDouble.of(1500.0));
        assertThat(cfg.getIncomeReference()).isEqualTo(1500.0);
    }

    @Test
    @DisplayName("switch on, loaded population without income -> install aborts before the run")
    void onWithoutIncomeAbortsAtStart(@TempDir Path dir) {
        System.setProperty("hagrid.pipeline.root", dir.toString());
        HAGRIDSimulationConfig cfg = SimulationRunnerUtils.parseScenario(BASE + ",incomeDependentMoney=true");
        writePlans(Path.of(cfg.getPassengerPlansRaw()), new Object[][]{{"a", "person", 1000.0}});
        Controler controler = controler(Path.of(utils.getOutputDirectory()), List.of(person("a", "person", null)));
        assertThatThrownBy(() -> IncomeDependentMoney.install(controler, cfg))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("incomeDependentMoney");
    }

    // ---------------------------------------------------------------- key, metadata, fingerprint

    @Test
    @DisplayName("parser: default false, true/false carried, garbage rejected")
    void parserKey() {
        assertThat(SimulationRunnerUtils.parseScenario(BASE).isIncomeDependentMoney()).isFalse();
        assertThat(SimulationRunnerUtils.parseScenario(BASE + ",incomeDependentMoney=true")
                .isIncomeDependentMoney()).isTrue();
        assertThat(SimulationRunnerUtils.parseScenario(BASE + ",incomeDependentMoney=false")
                .isIncomeDependentMoney()).isFalse();
        assertThatThrownBy(() -> SimulationRunnerUtils.parseScenario(BASE + ",incomeDependentMoney=maybe"))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("incomeDependentMoney");
    }

    @Test
    @DisplayName("run_metadata.json carries income_dependent_money and income_reference")
    void metadata(@TempDir Path dir) throws Exception {
        HAGRIDSimulationConfig off = SimulationRunnerUtils.parseScenario(BASE);
        String offJson = Files.readString(RunMetadataWriter.write(off, Files.createDirectories(dir.resolve("off")), null));
        assertThat(offJson).containsPattern("\"income_dependent_money\"\\s*:\\s*false")
                .containsPattern("\"income_reference\"\\s*:\\s*null");

        HAGRIDSimulationConfig on = SimulationRunnerUtils.parseScenario(BASE + ",incomeDependentMoney=true");
        on.setIncomeReference(1327.5);
        String onJson = Files.readString(RunMetadataWriter.write(on, Files.createDirectories(dir.resolve("on")), null));
        assertThat(onJson).containsPattern("\"income_dependent_money\"\\s*:\\s*true")
                .containsPattern("\"income_reference\"\\s*:\\s*1327\\.5");
    }

    @Test
    @DisplayName("fingerprint: switch off has no incomeReference; on carries it; prepared-off run-on is drift")
    void detectsIncomeReferenceDrift(@TempDir Path dir) throws Exception {
        System.setProperty("hagrid.pipeline.root", dir.toString());
        HAGRIDSimulationConfig off = SimulationRunnerUtils.parseScenario(BASE);
        HAGRIDSimulationConfig on = SimulationRunnerUtils.parseScenario(BASE + ",incomeDependentMoney=true");
        writePlans(Path.of(on.getPassengerPlansRaw()), new Object[][]{{"a", "person", 1000.0}, {"b", "person", 2000.0}});
        Files.createDirectories(Path.of(off.getDrtInputsFingerprint()).getParent());

        Path fpOff = Path.of(off.getDrtInputsFingerprint());
        DrtInputsFingerprint.write(off, fpOff);
        assertThat(Files.readString(fpOff)).doesNotContain("incomeReference");
        List<String> drift = DrtInputsFingerprint.mismatches(on, fpOff);
        assertThat(String.join("\n", drift)).contains("incomeReference").contains("prepared=null")
                .contains("run wants=1500.0");

        DrtInputsFingerprint.write(on, fpOff);
        assertThat(Files.readString(fpOff)).contains("incomeReference=1500.0");
        assertThat(DrtInputsFingerprint.mismatches(on, fpOff)).isEmpty();
    }

    // ---------------------------------------------------------------- helpers

    private static Config scoringConfig(boolean transit) {
        Config config = ConfigUtils.createConfig();
        config.scoring().setMarginalUtilityOfMoney(CONFIG_MONEY);
        ScoringConfigGroup.ActivityParams home = new ScoringConfigGroup.ActivityParams("home");
        home.setTypicalDuration(12 * 3600.0);
        config.scoring().addActivityParams(home);
        config.transit().setUseTransit(transit);
        return config;
    }

    private static double moneyScore(ScoringParameters params, double amount) {
        CharyparNagelMoneyScoring scoring = new CharyparNagelMoneyScoring(params);
        scoring.addMoney(amount);
        scoring.finish();
        return scoring.getScore();
    }

    private static Person person(String id, String subpopulation, Double income) {
        Person p = PopulationUtils.getFactory().createPerson(Id.createPersonId(id));
        PopulationUtils.putSubpopulation(p, subpopulation);
        if (income != null) {
            PersonUtils.setIncome(p, income);
        }
        return p;
    }

    /** rows: {id, subpopulation, income-or-null}; one home activity each. */
    private static void writePlans(Path file, Object[][] rows) {
        try {
            Files.createDirectories(file.getParent());
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
        Population pop = PopulationUtils.createPopulation(ConfigUtils.createConfig());
        PopulationFactory f = pop.getFactory();
        for (Object[] r : rows) {
            Person p = person((String) r[0], (String) r[1], (Double) r[2]);
            Plan plan = f.createPlan();
            plan.addActivity(f.createActivityFromCoord("home", new Coord(0, 0)));
            p.addPlan(plan);
            pop.addPerson(p);
        }
        new PopulationWriter(pop).write(file.toString());
    }

    /** One-link scenario, one stay-at-home plan per person, iteration 0 only. */
    private static Controler controler(Path out, List<Person> persons) {
        Config config = scoringConfig(false);
        config.controller().setOutputDirectory(out.toString());
        config.controller().setLastIteration(0);
        config.controller().setOverwriteFileSetting(
                OutputDirectoryHierarchy.OverwriteFileSetting.deleteDirectoryIfExists);
        config.controller().setCreateGraphsInterval(0);
        config.controller().setDumpDataAtEnd(false);
        ReplanningConfigGroup.StrategySettings keep = new ReplanningConfigGroup.StrategySettings();
        keep.setStrategyName("ChangeExpBeta");
        keep.setWeight(1.0);
        config.replanning().addStrategySettings(keep);
        Scenario scenario = ScenarioUtils.createScenario(config);
        Network net = scenario.getNetwork();
        Node n1 = net.getFactory().createNode(Id.createNodeId("1"), new Coord(0, 0));
        Node n2 = net.getFactory().createNode(Id.createNodeId("2"), new Coord(100, 0));
        net.addNode(n1);
        net.addNode(n2);
        Link l = net.getFactory().createLink(Id.createLinkId("l"), n1, n2);
        net.addLink(l);
        net.addLink(net.getFactory().createLink(Id.createLinkId("back"), n2, n1));
        PopulationFactory f = scenario.getPopulation().getFactory();
        for (Person p : persons) {
            Plan plan = f.createPlan();
            Activity home = f.createActivityFromLinkId("home", l.getId());
            plan.addActivity(home);
            p.addPlan(plan);
            scenario.getPopulation().addPerson(p);
        }
        return new Controler(scenario);
    }

    /** The native class; its constructor is package-private (Guice-injected). */
    private static ScoringParametersForPerson nativeParams(Population pop, Config config) throws Exception {
        Class<?> c = Class.forName("playground.vsp.scoring.IncomeDependentUtilityOfMoneyPersonScoringParameters");
        Constructor<?> ctor = c.getDeclaredConstructor(Population.class, ScoringConfigGroup.class,
                ScenarioConfigGroup.class, TransitConfigGroup.class);
        ctor.setAccessible(true);
        return (ScoringParametersForPerson) ctor.newInstance(pop, config.scoring(), config.scenario(), config.transit());
    }
}
