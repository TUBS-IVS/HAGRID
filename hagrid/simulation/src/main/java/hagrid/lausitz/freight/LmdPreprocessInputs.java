package hagrid.lausitz.freight;

import java.nio.file.Path;
import java.util.List;

/**
 * Everything one LMD preprocessing computation depends on besides code and JVM.
 *
 * <p>{@link LausitzFreightPreprocessor} reads its inputs ONLY from this record, and
 * {@link JspritCacheKey} derives the cache key from ALL of its components by reflection. A new
 * preprocessing input therefore has to become a component and enters the key automatically. The
 * output path is deliberately not a component: where a result is written never changes what it is.
 *
 * <p>Component types are limited to what {@link JspritCacheKey} can encode: {@link Path} (hashed by
 * content, a {@code .shp} as its whole sidecar family), {@link Variant}, {@code int}/{@link Integer},
 * {@code List<String>} and {@link String} (as a JSON string literal). {@code null} means "not applicable
 * to this variant" or "switched off".
 *
 * <p>Task C5: {@code backgroundProfile} is the C2 table {@code jsprit_link_tt.csv} (congested static link
 * travel times for jsprit, {@link CongestedStaticTravelTime}), {@code profileSettings} what else decides how
 * it is applied (kind, C2 version, delivery window, {@code min_obs}, area mask rule and area hash, see
 * {@link CongestedStaticTravelTime#profile}). Both are {@code null} (free flow, the state before) or both set.
 *
 * <p>Task C10b: {@code networkPatch} is the rule key of {@code hagrid.lausitz.simulation.FreezeLinks} when the
 * switch {@code fixFreezeLinks} lengthens the QSim freeze links of the network before routing; {@code null} = off
 * (the network as read, the state before).
 */
public record LmdPreprocessInputs(
        Variant variant,
        Path demandShp,
        Path depotCsv,
        Path network,
        Path vehicleTypes,
        Path serviceAreaShp,
        int jspritIterations,
        Integer maxTourDurationSeconds,
        List<String> openDepots,
        Integer maxJobsPerDistrict,
        Path backgroundProfile,
        String profileSettings,
        String networkPatch) {

    /** Which preprocessing produced the carriers: LMD baseline (vans) or 1d modular (capsules). */
    public enum Variant { BASELINE, MODULAR }

    public LmdPreprocessInputs {
        openDepots = openDepots == null ? null : List.copyOf(openDepots);
        if ((backgroundProfile == null) != (profileSettings == null)) {
            throw new IllegalArgumentException("backgroundProfile and profileSettings are set together or not at all,"
                    + " got " + backgroundProfile + " / " + profileSettings);
        }
    }

    /** This computation with jsprit on the congested static link times of {@code profile} (Task C5). */
    public LmdPreprocessInputs withBackgroundProfile(Path profile, String settings) {
        return new LmdPreprocessInputs(variant, demandShp, depotCsv, network, vehicleTypes, serviceAreaShp,
                jspritIterations, maxTourDurationSeconds, openDepots, maxJobsPerDistrict, profile, settings,
                networkPatch);
    }

    /** This computation on the network lengthened by the freeze-link rule {@code ruleKey} (Task C10b); null = off. */
    public LmdPreprocessInputs withNetworkPatch(String ruleKey) {
        return new LmdPreprocessInputs(variant, demandShp, depotCsv, network, vehicleTypes, serviceAreaShp,
                jspritIterations, maxTourDurationSeconds, openDepots, maxJobsPerDistrict, backgroundProfile,
                profileSettings, ruleKey);
    }

    /** {@link #withBackgroundProfile(Path, String)} from {@link CongestedStaticTravelTime#profile}; {@code null} = off. */
    public LmdPreprocessInputs withBackgroundProfile(CongestedStaticTravelTime.Profile profile) {
        return profile == null ? this : withBackgroundProfile(profile.table(), profile.settings());
    }

    public static LmdPreprocessInputs baseline(String demandShp, String depotCsv, String networkFile,
                                               String vehicleTypesFile, int jspritIterations,
                                               String serviceAreaShp) {
        return new LmdPreprocessInputs(Variant.BASELINE, Path.of(demandShp), Path.of(depotCsv),
                Path.of(networkFile), Path.of(vehicleTypesFile), optionalPath(serviceAreaShp),
                jspritIterations, null, null, null, null, null, null);
    }

    /**
     * {@code openDepots} {@code null} and empty both mean "all depots" in
     * {@code DeliveryDistrictBuilder.selectOpenDepots}, so both normalise to an empty list - the
     * same behaviour must give the same key.
     */
    public static LmdPreprocessInputs modular(String demandShp, String depotCsv, String networkFile,
                                              String vanTypesFile, int jspritIterations,
                                              String serviceAreaShp, int maxTourDurationSeconds,
                                              List<String> openDepots, int maxJobsPerDistrict) {
        return new LmdPreprocessInputs(Variant.MODULAR, Path.of(demandShp), Path.of(depotCsv),
                Path.of(networkFile), Path.of(vanTypesFile), optionalPath(serviceAreaShp),
                jspritIterations, maxTourDurationSeconds,
                openDepots == null ? List.of() : openDepots, maxJobsPerDistrict, null, null, null);
    }

    private static Path optionalPath(String path) {
        return path == null || path.isBlank() ? null : Path.of(path);
    }
}
