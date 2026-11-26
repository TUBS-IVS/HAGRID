package hagrid.lausitz.drt;

import hagrid.lausitz.shareduse.SharedUse;
import org.matsim.api.core.v01.network.Link;
import org.matsim.api.core.v01.population.Person;
import org.matsim.contrib.drt.optimizer.constraints.ConstraintSetChooser;
import org.matsim.contrib.drt.optimizer.constraints.DrtOptimizationConstraintsSet;
import org.matsim.contrib.drt.run.DrtConfigGroup;
import org.matsim.contrib.dvrp.run.AbstractDvrpModeModule;
import org.matsim.utils.objectattributes.attributable.Attributes;

import java.util.Objects;
import java.util.Optional;

/**
 * Runner keys {@code drtMaxDetourAlpha} / {@code drtMaxAbsoluteDetourS} (spec 2026-11-17 section
 * 4.12), binding half: picks the constraint set per DRT request. Parcel persons ({@code parcel_}
 * ids, 1c) get the DEFAULT set, i.e. the constraints they had before the keys; every other person
 * gets the named set {@link #PASSENGER_SET}, the default set plus the detour limit
 * ({@link DrtConfigComposer#applyPassengerDetourLimit}).
 *
 * <p>The choice happens where DRT 2025.0 makes it: {@code DefaultDrtRouteConstraintsCalculator}
 * asks the modal {@link ConstraintSetChooser} when a DRT route is created, the route carries the
 * resulting {@code DrtRouteConstraints}, and {@code DrtRequestCreator} copies them into the request
 * ({@code maxRideDuration}). A retried request ({@code DrtRequestInsertionRetryQueue}, 1c
 * {@code ParcelOnlyRetryQueue}) is a builder copy of the first one with only the latest start and
 * arrival shifted, so a parcel keeps its default set on every attempt.
 */
public final class PersonTypeConstraintSetChooser implements ConstraintSetChooser {

    /** Name of the passenger constraint set (default set plus detour limit). */
    public static final String PASSENGER_SET = "passenger";

    private final DrtOptimizationConstraintsSet parcelSet;
    private final DrtOptimizationConstraintsSet passengerSet;

    PersonTypeConstraintSetChooser(DrtOptimizationConstraintsSet parcelSet,
                                   DrtOptimizationConstraintsSet passengerSet) {
        this.parcelSet = Objects.requireNonNull(parcelSet, "parcelSet");
        this.passengerSet = Objects.requireNonNull(passengerSet, "passengerSet");
    }

    /**
     * The chooser over {@code drtCfg}'s default set and its {@link #PASSENGER_SET}.
     *
     * @throws IllegalStateException when the passenger set is missing: the config half of the keys
     *                               was not applied, and binding the chooser anyway would route
     *                               passengers without the limit while the run records it as on
     */
    public static PersonTypeConstraintSetChooser of(DrtConfigGroup drtCfg) {
        var params = drtCfg.addOrGetDrtOptimizationConstraintsParams();
        DrtOptimizationConstraintsSet passenger = params.getDrtOptimizationConstraintsSets().stream()
                .filter(s -> PASSENGER_SET.equals(s.name))
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("DRT mode '" + drtCfg.getMode()
                        + "' has no constraint set '" + PASSENGER_SET + "': call"
                        + " DrtConfigComposer.applyPassengerDetourLimit before installing the chooser"));
        return new PersonTypeConstraintSetChooser(params.addOrGetDefaultDrtOptimizationConstraintsSet(), passenger);
    }

    /**
     * {@code parcel_} persons: the default set; everyone else, and a call without a person (an
     * estimate for a traveller, never a parcel): {@link #PASSENGER_SET}.
     */
    @Override
    public Optional<DrtOptimizationConstraintsSet> chooseConstraintSet(double departureTime, Link accessActLink,
                                                                       Link egressActLink, Person person,
                                                                       Attributes tripAttributes) {
        boolean parcel = person != null && SharedUse.isParcelPerson(person.getId().toString());
        return Optional.of(parcel ? parcelSet : passengerSet);
    }

    /**
     * Binds the chooser for one DRT mode. Added via {@code controler.addOverridingModule} after
     * {@code DrtConfigComposer.installModules}, so it replaces the native binding of
     * {@code DrtModeRoutingModule} (always the default set); in every arm, 1c included
     * ({@code SharedUseModule} does not bind this key).
     */
    public static final class Module extends AbstractDvrpModeModule {
        private final DrtConfigGroup drtCfg;

        Module(DrtConfigGroup drtCfg) {
            super(drtCfg.getMode());
            this.drtCfg = drtCfg;
        }

        @Override
        public void install() {
            // Fail at install, not at the first routed leg.
            PersonTypeConstraintSetChooser chooser = of(drtCfg);
            bindModal(ConstraintSetChooser.class).toInstance(chooser);
        }
    }
}
