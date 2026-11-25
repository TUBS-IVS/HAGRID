package hagrid.hannover.util;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Municipalities of the Region Hannover that the legacy pipeline can filter demand, parcel lockers
 * and shipping points to; {@link #ALL} means "no filter". Moved from {@code hagrid.core.util} in
 * the 2026-11 code-hygiene wave (handover point 5): core keeps the filter as plain names
 * ({@code HagridConfig#getFilterRegions()}), Hannover code turns them into regions here.
 */
public enum Region {
    BARSINGHAUSEN, BURGDORF, BURGWEDEL, GARBSEN, GEHRDEN, HANNOVER, HEMMINGEN,
    ISERNHAGEN, LAATZEN, LANGENHAGEN, LEHRTE, NEUSTADT, PATTENSEN, RONNENBERG,
    SEELZE, SEHNDE, SPRINGE, UETZE, WEDEMARK, WENNIGSEN, WUNSTORF, ALL;

    /**
     * Resolves region names (exact enum names, as {@code HagridConfig} stores them) in their
     * iteration order.
     *
     * @throws IllegalArgumentException for a name that is no region (from {@link #valueOf})
     */
    public static Set<Region> fromNames(Collection<String> names) {
        return names.stream()
                .map(Region::valueOf)
                .collect(Collectors.toCollection(LinkedHashSet::new));
    }
}
