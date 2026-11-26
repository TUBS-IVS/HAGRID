package hagrid.lausitz.drt;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.population.Person;
import org.matsim.contrib.drt.optimizer.constraints.DrtOptimizationConstraintsSet;
import org.matsim.contrib.drt.optimizer.constraints.DrtOptimizationConstraintsSetImpl;
import org.matsim.contrib.drt.optimizer.constraints.DrtRouteConstraints;
import org.matsim.contrib.drt.routing.DefaultDrtRouteConstraintsCalculator;
import org.matsim.contrib.drt.run.DrtConfigGroup;
import org.matsim.contrib.drt.run.MultiModeDrtConfigGroup;
import org.matsim.core.config.Config;
import org.matsim.core.config.ConfigUtils;
import org.matsim.core.controler.AbstractModule;
import org.matsim.core.population.PopulationUtils;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Runner keys {@code drtMaxDetourAlpha} / {@code drtMaxAbsoluteDetourS} (spec 2026-11-17 section
 * 4.12), unit level: the passenger set the config half builds, the chooser, and the ride-time bound
 * the native {@link DefaultDrtRouteConstraintsCalculator} (drt 2025.0) computes from them. The
 * mini-scenario runs are in {@link DetourConstraintTest}.
 */
@DisplayName("drtMaxDetour*: passenger constraint set and PersonTypeConstraintSetChooser")
class PersonTypeConstraintSetChooserTest {

    private static final double ALPHA = 2.0;
    private static final double ABS_S = 900.0;

    @Test
    @DisplayName("chooser: parcel_ persons get the default set, every other person (and none) the passenger set")
    void chooserPicksSetByPersonType() {
        DrtConfigGroup drt = drt(composed(ALPHA, ABS_S));
        PersonTypeConstraintSetChooser chooser = PersonTypeConstraintSetChooser.of(drt);
        DrtOptimizationConstraintsSet def = drt.addOrGetDrtOptimizationConstraintsParams()
                .addOrGetDefaultDrtOptimizationConstraintsSet();

        assertThat(chooser.chooseConstraintSet(0, null, null, person("parcel_1_B2C"), null)).containsSame(def);
        DrtOptimizationConstraintsSet pax = chooser.chooseConstraintSet(0, null, null, person("1234"), null).orElseThrow();
        assertThat(pax).isNotSameAs(def);
        assertThat(pax.name).isEqualTo("passenger");
        assertThat(chooser.chooseConstraintSet(0, null, null, null, null)).containsSame(pax);
    }

    @Test
    @DisplayName("chooser without the passenger set fails (the config half was not applied)")
    void chooserNeedsPassengerSet() {
        assertThatThrownBy(() -> PersonTypeConstraintSetChooser.of(drt(composed(0, 0))))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("passenger")
                .hasMessageContaining("applyPassengerDetourLimit");
    }

    @Test
    @DisplayName("off (0/0): no second set, the default set untouched, nothing installed")
    void offLeavesConfigUntouched() {
        Config before = composed(Double.NaN, Double.NaN);
        Config off = composed(0, 0);
        assertThat(sets(off)).hasSize(1);
        assertThat(defaultSet(off).getParams()).isEqualTo(defaultSet(before).getParams());

        List<AbstractModule> modules = new ArrayList<>();
        assertThat(DrtConfigComposer.installPassengerDetourLimit(off, modules::add, 0, 0)).isFalse();
        assertThat(modules).isEmpty();
    }

    @Test
    @DisplayName("on: 'passenger' = copy of the default set plus maxDetourAlpha 2, maxDetourBeta 0, maxAbsoluteDetour 900")
    void onCopiesDefaultSetPlusDetour() {
        Config before = composed(Double.NaN, Double.NaN);
        Config on = composed(ALPHA, ABS_S);
        assertThat(sets(on)).hasSize(2);
        assertThat(defaultSet(on).getParams()).as("default set untouched").isEqualTo(defaultSet(before).getParams());

        DrtOptimizationConstraintsSetImpl pax = passengerSet(on);
        assertThat(pax.maxDetourAlpha).isEqualTo(2.0);
        assertThat(pax.maxDetourBeta).isEqualTo(0.0);
        assertThat(pax.maxAbsoluteDetour).isEqualTo(900.0);
        Map<String, String> expected = new HashMap<>(defaultSet(on).getParams());
        expected.put("name", "passenger");
        expected.put("maxDetourAlpha", "2.0");
        expected.put("maxDetourBeta", "0.0");
        expected.put("maxAbsoluteDetour", "900.0");
        assertThat(pax.getParams()).as("every other parameter copied").isEqualTo(expected);
        // the native consistency checks (names distinct, maxWaitTime >= stopDuration, detour bounds) pass
        on.checkConsistency();

        List<AbstractModule> modules = new ArrayList<>();
        assertThat(DrtConfigComposer.installPassengerDetourLimit(on, modules::add, ALPHA, ABS_S)).isTrue();
        assertThat(modules).singleElement().isInstanceOf(PersonTypeConstraintSetChooser.Module.class);
    }

    @Test
    @DisplayName("maxRideTime (native calculator): passenger min(2 x direct, direct + 900), parcel unbounded; travel time unchanged")
    void maxRideTimeFormula() {
        DrtConfigGroup drt = drt(composed(ALPHA, ABS_S));
        var calc = new DefaultDrtRouteConstraintsCalculator(drt, PersonTypeConstraintSetChooser.of(drt));
        for (double direct : new double[]{60, 300, 899, 900, 901, 1200, 3000}) {
            DrtRouteConstraints pax = calc.calculateRouteConstraints(0, null, null, person("7"), null, direct, 0);
            assertThat(pax.maxRideTime()).as("pax, direct %s", direct).isEqualTo(Math.min(2 * direct, direct + 900));
            assertThat(pax.maxTravelTime()).as("pax travel time, direct %s", direct).isEqualTo(1.5 * direct + 1200);
            DrtRouteConstraints parcel = calc.calculateRouteConstraints(0, null, null, person("parcel_7"), null, direct, 0);
            assertThat(parcel.maxRideTime()).as("parcel, direct %s", direct).isEqualTo(Double.POSITIVE_INFINITY);
            assertThat(parcel.maxTravelTime()).isEqualTo(pax.maxTravelTime());
            assertThat(parcel.maxWaitTime()).isEqualTo(pax.maxWaitTime()).isEqualTo(1200.0);
        }
    }

    @Test
    @DisplayName("one key alone: alpha only = 2 x direct, absolute only = direct + 900")
    void oneKeyAlone() {
        DrtConfigGroup alphaOnly = drt(composed(ALPHA, 0));
        var a = new DefaultDrtRouteConstraintsCalculator(alphaOnly, PersonTypeConstraintSetChooser.of(alphaOnly));
        assertThat(a.calculateRouteConstraints(0, null, null, person("7"), null, 1200, 0).maxRideTime())
                .isEqualTo(2400.0);
        DrtConfigGroup absOnly = drt(composed(0, ABS_S));
        var b = new DefaultDrtRouteConstraintsCalculator(absOnly, PersonTypeConstraintSetChooser.of(absOnly));
        assertThat(b.calculateRouteConstraints(0, null, null, person("7"), null, 300, 0).maxRideTime())
                .isEqualTo(1200.0);
    }

    @Test
    @DisplayName("values: alpha 0 or >= 1 and finite, absolute >= 0 and finite")
    void validation() {
        assertThatThrownBy(() -> DrtConfigComposer.checkPassengerDetourLimit(0.5, 900))
                .hasMessageContaining("drtMaxDetourAlpha");
        assertThatThrownBy(() -> DrtConfigComposer.checkPassengerDetourLimit(Double.POSITIVE_INFINITY, 900))
                .hasMessageContaining("drtMaxDetourAlpha");
        assertThatThrownBy(() -> DrtConfigComposer.checkPassengerDetourLimit(2, -1))
                .hasMessageContaining("drtMaxAbsoluteDetourS");
        assertThatThrownBy(() -> DrtConfigComposer.checkPassengerDetourLimit(2, Double.NaN))
                .hasMessageContaining("drtMaxAbsoluteDetourS");
        DrtConfigComposer.checkPassengerDetourLimit(0, 0);
        DrtConfigComposer.checkPassengerDetourLimit(1, 0);
        assertThatThrownBy(() -> DrtConfigComposer.applyPassengerDetourLimit(composed(Double.NaN, Double.NaN), 0.5, 0))
                .hasMessageContaining("drtMaxDetourAlpha");
    }

    @Test
    @DisplayName("drtMaxPickupDelayS: passenger set only (maxAllowedPickupDelay), parcels keep +Inf; off = native +Inf")
    void pickupDelayPassengerSetOnly() {
        Config on = withDelay(0.0);
        assertThat(passengerSet(on).maxAllowedPickupDelay).isEqualTo(0.0);
        assertThat(defaultSet(on).maxAllowedPickupDelay).isEqualTo(Double.POSITIVE_INFINITY);
        DrtConfigGroup drt = drt(on);
        var calc = new DefaultDrtRouteConstraintsCalculator(drt, PersonTypeConstraintSetChooser.of(drt));
        assertThat(calc.calculateRouteConstraints(0, null, null, person("7"), null, 600, 0).maxPickupDelay())
                .isEqualTo(0.0);
        assertThat(calc.calculateRouteConstraints(0, null, null, person("parcel_7"), null, 600, 0).maxPickupDelay())
                .isEqualTo(Double.POSITIVE_INFINITY);

        Config off = composed(ALPHA, ABS_S);   // 3-arg form = key absent
        assertThat(passengerSet(off).maxAllowedPickupDelay).isEqualTo(Double.POSITIVE_INFINITY);
        assertThat(passengerSet(off).getParams())
                .isEqualTo(passengerSet(withDelay(DrtConfigComposer.PICKUP_DELAY_OFF)).getParams());
    }

    @Test
    @DisplayName("drtMaxPickupDelayS values: +Inf (off) or finite >= 0, finite needs a passenger set (alpha or absolute on)")
    void pickupDelayValidation() {
        DrtConfigComposer.checkPassengerPickupDelay(0, 0, DrtConfigComposer.PICKUP_DELAY_OFF);
        DrtConfigComposer.checkPassengerPickupDelay(2, 0, 0);
        DrtConfigComposer.checkPassengerPickupDelay(2, 0, 240);
        assertThatThrownBy(() -> DrtConfigComposer.checkPassengerPickupDelay(2, 0, -1))
                .hasMessageContaining("drtMaxPickupDelayS");
        assertThatThrownBy(() -> DrtConfigComposer.checkPassengerPickupDelay(2, 0, Double.NaN))
                .hasMessageContaining("drtMaxPickupDelayS");
        assertThatThrownBy(() -> DrtConfigComposer.checkPassengerPickupDelay(0, 0, 60))
                .hasMessageContaining("drtMaxDetourAlpha").hasMessageContaining("drtMaxAbsoluteDetourS");
        // final review M3: the passenger set also exists with drtMaxAbsoluteDetourS alone
        DrtConfigComposer.checkPassengerPickupDelay(0, ABS_S, 60);
        Config c = ConfigUtils.createConfig();
        DrtConfigComposer.composeConfig(c, "a.shp", "f.xml", 1);
        assertThat(DrtConfigComposer.applyPassengerDetourLimit(c, 0, ABS_S, 60)).isTrue();
        assertThat(passengerSet(c).maxAllowedPickupDelay).isEqualTo(60.0);
        assertThat(passengerSet(c).maxAbsoluteDetour).isEqualTo(ABS_S);
        Config none = ConfigUtils.createConfig();
        DrtConfigComposer.composeConfig(none, "a.shp", "f.xml", 1);
        assertThatThrownBy(() -> DrtConfigComposer.applyPassengerDetourLimit(none, 0, 0, 60))
                .hasMessageContaining("drtMaxPickupDelayS");
    }

    private static Config withDelay(double delay) {
        Config config = ConfigUtils.createConfig();
        DrtConfigComposer.composeConfig(config, "a.shp", "f.xml", 1);
        DrtConfigComposer.applyPassengerDetourLimit(config, ALPHA, ABS_S, delay);
        return config;
    }

    @Test
    @DisplayName("applying twice fails instead of adding a second 'passenger' set")
    void applyTwiceFails() {
        Config on = composed(ALPHA, ABS_S);
        assertThatThrownBy(() -> DrtConfigComposer.applyPassengerDetourLimit(on, ALPHA, ABS_S))
                .hasMessageContaining("passenger");
    }

    // ---- helpers ---------------------------------------------------------------------------

    /** Composed DRT config; NaN/NaN = the key half not called at all. */
    private static Config composed(double alpha, double absS) {
        Config config = ConfigUtils.createConfig();
        DrtConfigComposer.composeConfig(config, "a.shp", "f.xml", 1);
        if (!Double.isNaN(alpha)) {
            DrtConfigComposer.applyPassengerDetourLimit(config, alpha, absS);
        }
        return config;
    }

    private static DrtConfigGroup drt(Config config) {
        return MultiModeDrtConfigGroup.get(config).getModalElements().iterator().next();
    }

    private static List<DrtOptimizationConstraintsSet> sets(Config config) {
        return drt(config).addOrGetDrtOptimizationConstraintsParams().getDrtOptimizationConstraintsSets();
    }

    private static DrtOptimizationConstraintsSetImpl defaultSet(Config config) {
        return drt(config).addOrGetDrtOptimizationConstraintsParams().addOrGetDefaultDrtOptimizationConstraintsSet();
    }

    private static DrtOptimizationConstraintsSetImpl passengerSet(Config config) {
        return (DrtOptimizationConstraintsSetImpl) sets(config).stream()
                .filter(s -> "passenger".equals(s.name)).findFirst().orElseThrow();
    }

    private static Person person(String id) {
        return PopulationUtils.getFactory().createPerson(Id.createPersonId(id));
    }
}
