package hagrid.hannover;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The analysis runner reads run folders of Hannover runs, which always have maxIter >= 1. */
class HAGRIDAnalysisRunnerTest {

    @Test
    @DisplayName("maxIter=0 is refused before any run folder is looked up")
    void maxIterZeroIsRefused() {
        assertThatThrownBy(() -> HAGRIDAnalysisRunner.main(
                new String[]{"concept=basecase,date=2025-05-13,maxIter=0"}))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("maxIter must be >= 1");
    }
}
