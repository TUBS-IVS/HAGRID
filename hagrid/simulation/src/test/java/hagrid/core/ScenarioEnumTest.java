package hagrid.core;

import hagrid.core.HagridConfig.Scenario;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ScenarioEnumTest {
    @Test
    void lmdBaselineIsFreightButLausitzBound() {
        assertThat(Scenario.LMD_BASELINE.isDrt()).isFalse();
        assertThat(Scenario.LMD_BASELINE.isLausitz()).isTrue();
    }

    @Test
    void drtScenariosRequireLausitz() {
        assertThat(Scenario.DRT_BASELINE.isLausitz()).isTrue();
        assertThat(Scenario.DRT_SHAREDUSE.isLausitz()).isTrue();
        assertThat(Scenario.DRT_MODULAR.isLausitz()).isTrue();
    }

    @Test
    void hannoverConceptsDoNotRequireLausitz() {
        assertThat(Scenario.BASECASE.isLausitz()).isFalse();
        assertThat(Scenario.BASECASE.isDrt()).isFalse();
        assertThat(Scenario.WHITE_LABEL.isLausitz()).isFalse();
    }

    @Test
    void parseIsCaseInsensitiveAndStrict() {
        assertThat(Scenario.parse("drt_sharedUse")).isEqualTo(Scenario.DRT_SHAREDUSE);
        assertThat(Scenario.parse("LMD_BASELINE")).isEqualTo(Scenario.LMD_BASELINE);
        assertThatThrownBy(() -> Scenario.parse("no_such_concept"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Scenario.parse(null)).isInstanceOf(NullPointerException.class);
    }

    @Test
    void tryParseIsEmptyForUnknownOrNull() {
        assertThat(Scenario.tryParse("drt_modular")).contains(Scenario.DRT_MODULAR);
        assertThat(Scenario.tryParse("no_such_concept")).isEmpty();
        assertThat(Scenario.tryParse(null)).isEmpty();
    }
}
