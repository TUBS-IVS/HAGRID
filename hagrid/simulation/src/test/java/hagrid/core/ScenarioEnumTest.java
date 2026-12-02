package hagrid.core;

import hagrid.core.HagridConfig.Scenario;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ScenarioEnumTest {

    @Test
    void parseIsCaseInsensitiveAndStrict() {
        assertThat(Scenario.parse("white_Label")).isEqualTo(Scenario.WHITE_LABEL);
        assertThat(Scenario.parse("BASECASE")).isEqualTo(Scenario.BASECASE);
        assertThatThrownBy(() -> Scenario.parse("no_such_concept"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Scenario.parse(null)).isInstanceOf(NullPointerException.class);
    }

    @Test
    void tryParseIsEmptyForUnknownOrNull() {
        assertThat(Scenario.tryParse("ucc")).contains(Scenario.UCC);
        assertThat(Scenario.tryParse("no_such_concept")).isEmpty();
        assertThat(Scenario.tryParse(null)).isEmpty();
    }
}
