package hagrid.hannover.util;

import hagrid.core.HagridConfig;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * {@link Region} moved out of core (handover point 5); core keeps the filter as names. These pin
 * that the names round-trip to the same regions, in the same order, and that an unknown name
 * still fails at the Hannover entry point ({@code ScenarioRunner}) as {@code Region.valueOf} did.
 */
@DisplayName("Region (Hannover filter regions held as names in core)")
class RegionTest {

    @Test
    @DisplayName("core's 'no filter' sentinel is the name of Region.ALL")
    void allSentinelMatches() {
        assertThat(HagridConfig.ALL_REGIONS).isEqualTo(Region.ALL.name());
        assertThat(Region.fromNames(new HagridConfig().getFilterRegions())).containsExactly(Region.ALL);
    }

    @Test
    @DisplayName("setFilterRegionsAsString + fromNames yields the regions in the given order")
    void namesRoundTripInOrder() {
        HagridConfig cfg = new HagridConfig();
        cfg.setFilterRegionsAsString(" Langenhagen,hannover , GARBSEN");
        assertThat(Region.fromNames(cfg.getFilterRegions()))
                .containsExactly(Region.LANGENHAGEN, Region.HANNOVER, Region.GARBSEN);
    }

    @Test
    @DisplayName("an unknown region name is rejected with IllegalArgumentException")
    void unknownNameRejected() {
        assertThatThrownBy(() -> Region.fromNames(List.of("HANNOVER", "MH")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("MH");
    }
}
