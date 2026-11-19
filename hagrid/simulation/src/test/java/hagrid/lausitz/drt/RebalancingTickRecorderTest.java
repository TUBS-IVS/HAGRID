package hagrid.lausitz.drt;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.matsim.api.core.v01.Coord;
import org.matsim.api.core.v01.Id;
import org.matsim.contrib.common.zones.Zone;
import org.matsim.contrib.common.zones.ZoneImpl;
import org.matsim.contrib.drt.optimizer.rebalancing.mincostflow.MinCostFlowRebalancingStrategy;
import org.matsim.contrib.drt.optimizer.rebalancing.mincostflow.MinCostFlowRebalancingStrategyParams;
import org.matsim.contrib.drt.optimizer.rebalancing.mincostflow.MinCostFlowRebalancingStrategyParams.TargetCoefficientSource;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link RebalancingTickRecorder#scaledTarget}: the scaled target MinCostFlow computes, {@code floor(alpha * raw + beta)},
 * with alpha/beta from the configured source - the lever of the B8b fix, so the recorder must report it for
 * non-trivial alpha/beta and for per-zone coefficients, not only for alpha 1 / beta 0.
 */
@DisplayName("Rebalancing tick recorder: scaled target = floor(alpha * raw + beta) per coefficient source")
class RebalancingTickRecorderTest {

    private static Zone zone(String id) {
        return ZoneImpl.createDummyZone(Id.create(id, Zone.class), new Coord(0, 0));
    }

    private static MinCostFlowRebalancingStrategyParams params(TargetCoefficientSource source) {
        MinCostFlowRebalancingStrategyParams p = new MinCostFlowRebalancingStrategyParams();
        p.setTargetCoefficientSource(source);
        p.setTargetAlpha(0.5);
        p.setTargetBeta(1.0);
        return p;
    }

    @Test
    @DisplayName("Static alpha 0.5, beta 1: raw 3 -> floor(2.5) = 2, raw 0 -> 1, raw 5 -> floor(3.5) = 3")
    void staticAlphaBeta() {
        MinCostFlowRebalancingStrategyParams p = params(TargetCoefficientSource.Static);
        Zone z = zone("z");
        assertThat(RebalancingTickRecorder.scaledTarget(p, z, 3.0)).isEqualTo(2);
        assertThat(RebalancingTickRecorder.scaledTarget(p, z, 0.0)).isEqualTo(1);
        assertThat(RebalancingTickRecorder.scaledTarget(p, z, 5.0)).isEqualTo(3);
    }

    @Test
    @DisplayName("FromZoneAttributeOrStatic: zone alpha 2 (beta falls back to the static 1) vs a zone without attributes")
    void zoneAttributeOrStatic() {
        MinCostFlowRebalancingStrategyParams p = params(TargetCoefficientSource.FromZoneAttributeOrStatic);
        Zone withAlpha = zone("a");
        withAlpha.getAttributes().putAttribute(MinCostFlowRebalancingStrategy.REBALANCING_ZONAL_TARGET_ALPHA, 2.0);
        Zone plain = zone("b");
        assertThat(RebalancingTickRecorder.scaledTarget(p, withAlpha, 3.0)).as("floor(2 * 3 + 1)").isEqualTo(7);
        assertThat(RebalancingTickRecorder.scaledTarget(p, plain, 3.0)).as("static floor(0.5 * 3 + 1)").isEqualTo(2);
    }

    @Test
    @DisplayName("FromZoneAttribute: alpha and beta both from the zone")
    void zoneAttribute() {
        MinCostFlowRebalancingStrategyParams p = params(TargetCoefficientSource.FromZoneAttribute);
        Zone z = zone("c");
        z.getAttributes().putAttribute(MinCostFlowRebalancingStrategy.REBALANCING_ZONAL_TARGET_ALPHA, 0.25);
        z.getAttributes().putAttribute(MinCostFlowRebalancingStrategy.REBALANCING_ZONAL_TARGET_BETA, 3.0);
        assertThat(RebalancingTickRecorder.scaledTarget(p, z, 6.0)).as("floor(0.25 * 6 + 3) = floor(4.5)").isEqualTo(4);
    }
}
