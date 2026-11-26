package hagrid.lausitz.drt.stops;

import hagrid.lausitz.drt.DrtConfigComposer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.matsim.contrib.drt.run.DrtConfigGroup;
import org.matsim.contrib.drt.run.MultiModeDrtConfigGroup;
import org.matsim.core.config.Config;
import org.matsim.core.config.ConfigUtils;
import org.matsim.core.config.ConfigWriter;
import org.matsim.core.controler.AbstractModule;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Task B7: the two halves of the {@code drtStops} / {@code drtPaxMaxWalkM} switch and its key rules. */
@DisplayName("drtStops switch: keys, config half, binding half (B7)")
class DrtStopsSwitchTest {

    private static Config composed() {
        Config config = ConfigUtils.createConfig();
        DrtConfigComposer.composeConfig(config, "area.shp", "fleet.xml", 12);
        // what LausitzDrtConfigurator.configureRailIntermodality does: maxWalkDistance = transit search radius
        drt(config).addOrGetDrtOptimizationConstraintsParams().addOrGetDefaultDrtOptimizationConstraintsSet()
                .maxWalkDistance = 1000.0;
        return config;
    }

    private static DrtConfigGroup drt(Config config) {
        return MultiModeDrtConfigGroup.get(config).getModalElements().iterator().next();
    }

    private static String xml(Config config, Path file) throws Exception {
        new ConfigWriter(config).write(file.toString());
        return Files.readString(file);
    }

    @Test
    @DisplayName("door (default): the config is byte-identical to the one before the key; no module is added")
    void doorLeavesEverythingAsBefore(@TempDir Path dir) throws Exception {
        Config before = composed();
        Config door = composed();
        DrtConfigComposer.applyDrtStops(door, DrtStops.DOOR, null, DrtStops.PAX_MAX_WALK_UNSET);
        assertThat(xml(door, dir.resolve("door.xml"))).isEqualTo(xml(before, dir.resolve("before.xml")));

        List<AbstractModule> added = new ArrayList<>();
        assertThat(DrtConfigComposer.installDrtStops(door, added::add, DrtStops.DOOR)).isFalse();
        assertThat(added).isEmpty();
    }

    @Test
    @DisplayName("virtual: stop file + passenger radius in the config, scheme stays serviceAreaBased; one module")
    void virtualSetsStopFileAndRadius() {
        Config config = composed();
        DrtConfigComposer.applyDrtStops(config, DrtStops.VIRTUAL, "prep/drt-stops.xml", 450.0);
        DrtConfigGroup drt = drt(config);
        assertThat(drt.getTransitStopFile()).isEqualTo(Path.of("prep/drt-stops.xml").toAbsolutePath().normalize().toString());
        assertThat(drt.addOrGetDrtOptimizationConstraintsParams().addOrGetDefaultDrtOptimizationConstraintsSet().maxWalkDistance)
                .as("no longer the transit search radius").isEqualTo(450.0);
        assertThat(drt.getOperationalScheme()).isEqualTo(DrtConfigGroup.OperationalScheme.serviceAreaBased);

        List<AbstractModule> added = new ArrayList<>();
        assertThat(DrtConfigComposer.installDrtStops(config, added::add, DrtStops.VIRTUAL)).isTrue();
        assertThat(added).singleElement().isInstanceOf(PersonTypeDrtRoutingModule.Module.class);
    }

    @Test
    @DisplayName("keys: canonical parse; virtual needs a finite radius > 0; door takes none")
    void keyRules() {
        assertThat(DrtStops.fromKey("VIRTUAL")).isEqualTo(DrtStops.VIRTUAL);
        assertThat(DrtStops.fromKey(" door ")).isEqualTo(DrtStops.DOOR);
        assertThatThrownBy(() -> DrtStops.fromKey("stops")).hasMessageContaining("drtStops");
        assertThatThrownBy(() -> DrtStops.checkKeys("virtual", Double.NaN)).hasMessageContaining("drtPaxMaxWalkM");
        assertThatThrownBy(() -> DrtStops.checkKeys("virtual", 0.0)).hasMessageContaining("drtPaxMaxWalkM");
        assertThatThrownBy(() -> DrtStops.checkKeys("virtual", Double.POSITIVE_INFINITY))
                .hasMessageContaining("drtPaxMaxWalkM");
        assertThatThrownBy(() -> DrtStops.checkKeys("door", 500.0)).hasMessageContaining("drtStops=door");
        DrtStops.checkKeys("door", Double.NaN);
        DrtStops.checkKeys("virtual", 500.0);
        assertThatThrownBy(() -> DrtConfigComposer.applyDrtStops(composed(), DrtStops.VIRTUAL, " ", 500.0))
                .hasMessageContaining("stop file");
    }

    @Test
    @DisplayName("binding half without the config half fails at install, not at the first routed passenger")
    void moduleNeedsTheStopFile() {
        Config config = composed();
        PersonTypeDrtRoutingModule.Module module = new PersonTypeDrtRoutingModule.Module(drt(config));
        assertThatThrownBy(() -> org.matsim.core.controler.Injector.createInjector(config, module))
                .hasStackTraceContaining("transitStopFile");
    }
}
