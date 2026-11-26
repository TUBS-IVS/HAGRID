package hagrid.lausitz.drt;

import hagrid.core.simulation.HAGRIDSimulationConfig;
import hagrid.core.simulation.SimulationRunnerUtils;
import hagrid.lausitz.simulation.FreezeLinks;
import hagrid.lausitz.simulation.RunMetadataWriter;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.network.Link;
import org.matsim.api.core.v01.network.Network;
import org.matsim.core.config.groups.QSimConfigGroup;
import org.matsim.core.network.NetworkUtils;
import org.matsim.core.network.io.NetworkWriter;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.GZIPInputStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Switch {@code fixFreezeLinks} (Teilplan C task C10b): parser, run_metadata, DRT inputs fingerprint and the
 * preparation of the DRT network (the network file the QSim reads).
 */
@DisplayName("fixFreezeLinks: parser, metadata, fingerprint, prepared DRT network (task C10b)")
class FixFreezeLinksTest {

    private static final String BASE = "concept=drt_baseline,date=2025-05-13,maxIter=3,tag=fz";
    private static final FreezeLinks.Rule LAUSITZ = new FreezeLinks.Rule(QSimConfigGroup.TrafficDynamics.kinematicWaves,
            QSimConfigGroup.InflowCapacitySetting.INFLOW_FROM_FDIAG, true, 1.0);

    // ================================================================== parser

    @Test
    @DisplayName("default false; true on all three DRT concepts; with drtOff and backgroundTraffic")
    void parses() {
        assertThat(SimulationRunnerUtils.parseScenario(BASE).isFixFreezeLinks()).isFalse();
        assertThat(SimulationRunnerUtils.parseScenario(BASE + ",fixFreezeLinks=false").isFixFreezeLinks()).isFalse();
        for (String concept : List.of("drt_baseline", "drt_sharedUse", "drt_modular")) {
            HAGRIDSimulationConfig c = SimulationRunnerUtils.parseScenario("concept=" + concept
                    + ",date=2025-05-13,maxIter=3,tag=fz,fixFreezeLinks=true");
            assertThat(c.isFixFreezeLinks()).as(concept).isTrue();
        }
        HAGRIDSimulationConfig combo = SimulationRunnerUtils.parseScenario(BASE
                + ",drtOff=true,backgroundTraffic=C:/vspbg/bg-run,fixFreezeLinks=true");
        assertThat(combo.isFixFreezeLinks()).isTrue();
        assertThat(combo.isDrtOff()).isTrue();
        assertThat(combo.isBackgroundTrafficOn()).isTrue();
        assertThatThrownBy(() -> SimulationRunnerUtils.parseScenario(BASE + ",fixFreezeLinks=maybe"))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("fixFreezeLinks");
        // usageText naming the key: ParseScenarioKeysTest.usageTextNamesEveryKnownKey (over KNOWN_KEYS)
    }

    @ParameterizedTest
    @ValueSource(strings = {"lmd_baseline", "basecase"})
    @DisplayName("true is rejected on non-DRT concepts (false stays accepted)")
    void rejectedOutsideDrt(String concept) {
        String spec = "concept=" + concept + ",date=2025-05-13,maxIter=3";
        assertThatThrownBy(() -> SimulationRunnerUtils.parseScenario(spec + ",fixFreezeLinks=true"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("fixFreezeLinks").hasMessageContaining("drt_baseline");
        assertThat(SimulationRunnerUtils.parseScenario(spec + ",fixFreezeLinks=false").isFixFreezeLinks()).isFalse();
    }

    // ================================================================== run_metadata

    @Test
    @DisplayName("run_metadata.json: fix_freeze_links true/false on DRT, null elsewhere; rule and count when on")
    void metadata(@TempDir Path dir) throws Exception {
        String off = Files.readString(RunMetadataWriter.write(SimulationRunnerUtils.parseScenario(BASE),
                Files.createDirectories(dir.resolve("off")), null));
        assertThat(off).containsPattern("\"fix_freeze_links\"\\s*:\\s*false");
        assertThat(off).containsPattern("\"freeze_links_rule\"\\s*:\\s*null");
        assertThat(off).containsPattern("\"freeze_links_patched\"\\s*:\\s*null");

        HAGRIDSimulationConfig on = SimulationRunnerUtils.parseScenario(BASE + ",fixFreezeLinks=true");
        on.setFreezeLinksProvenance(LAUSITZ.key(), 279);
        String onJson = Files.readString(RunMetadataWriter.write(on, Files.createDirectories(dir.resolve("on")), null));
        assertThat(onJson).containsPattern("\"fix_freeze_links\"\\s*:\\s*true");
        assertThat(onJson).contains("\"freeze_links_rule\": \"" + LAUSITZ.key() + "\"");
        assertThat(onJson).containsPattern("\"freeze_links_patched\"\\s*:\\s*279");

        String lmd = Files.readString(RunMetadataWriter.write(SimulationRunnerUtils.parseScenario(
                "concept=lmd_baseline,date=2025-05-13,maxIter=3"), Files.createDirectories(dir.resolve("lmd")), null));
        assertThat(lmd).containsPattern("\"fix_freeze_links\"\\s*:\\s*null");
    }

    // ================================================================== fingerprint

    @Test
    @DisplayName("fingerprint: fixFreezeLinks recorded only when on (off fingerprint unchanged); drift either way aborts")
    void detectsFixFreezeLinksDrift(@TempDir Path tempDir) throws Exception {
        System.setProperty("hagrid.pipeline.root", tempDir.toAbsolutePath().toString());
        try {
            HAGRIDSimulationConfig off = SimulationRunnerUtils.parseScenario(BASE + ",fleetSize=120");
            HAGRIDSimulationConfig on = SimulationRunnerUtils.parseScenario(BASE + ",fleetSize=120,fixFreezeLinks=true");
            Path fp = Path.of(off.getDrtInputsFingerprint());
            Files.createDirectories(fp.getParent());

            DrtInputsFingerprint.write(off, fp);
            assertThat(Files.readString(fp)).doesNotContain("fixFreezeLinks");
            assertThat(DrtInputsFingerprint.mismatches(off, fp)).isEmpty();
            assertThat(DrtInputsFingerprint.mismatches(on, fp))
                    .anyMatch(m -> m.contains("fixFreezeLinks") && m.contains("prepared=null"));

            DrtInputsFingerprint.write(on, fp);
            // the base config is not staged under the temp root: the value says so instead of failing
            assertThat(Files.readString(fp)).contains("fixFreezeLinks=" + FreezeLinks.VERSION);
            assertThat(DrtInputsFingerprint.mismatches(on, fp)).isEmpty();
            assertThat(DrtInputsFingerprint.mismatches(off, fp))
                    .anyMatch(m -> m.contains("fixFreezeLinks") && m.contains("run wants=null"));
        } finally {
            System.clearProperty("hagrid.pipeline.root");
        }
    }

    @Test
    @DisplayName("fingerprint value: the rule key of the base config's qsim group")
    void fingerprintValueIsTheRuleKey() {
        Path base = Path.of("input/lausitz/config/lausitz-v2024.2-100pct.config.xml");
        org.junit.jupiter.api.Assumptions.assumeTrue(Files.isRegularFile(base), "Lausitz base config not staged");
        assertThat(FreezeLinks.fingerprintValue(base.toString())).isEqualTo(LAUSITZ.key());
    }

    // ================================================================== prepared DRT network

    @Test
    @DisplayName("prepare: on, the DRT network differs from off only in the length of the freeze link; list written;"
            + " plans unchanged")
    void preparedNetwork(@TempDir Path dir) throws Exception {
        RailScenarioFixture.stage(dir.resolve("fx"));
        Network raw = NetworkUtils.readNetwork(dir.resolve("fx").resolve("raw_network.xml.gz").toString());
        Link shortLink = raw.getLinks().get(Id.createLinkId("l1"));
        shortLink.setLength(3.94);          // the diagnosis link: 1 lane, 6.2475 m/s
        shortLink.setFreespeed(6.2475);
        Path rawNet = dir.resolve("raw_short.xml.gz");
        new NetworkWriter(raw).write(rawNet.toString());
        String plans = dir.resolve("fx").resolve("raw_plans.xml.gz").toString();
        String shp = dir.resolve("fx").resolve("service-area.shp").toString();
        String depots = dir.resolve("fx").resolve("depots.csv").toString();
        LausitzDrtPreprocessor.FleetTimesSource times =
                (sub, area, own) -> new LausitzDrtPreprocessor.FleetTimes(0.0, 86400.0, null);

        LausitzDrtPreprocessor.run(rawNet.toString(), plans, shp, depots, dir.resolve("off_net.xml.gz").toString(),
                dir.resolve("off_plans.xml.gz").toString(), dir.resolve("off_fleet.xml.gz").toString(), 4, 8, times,
                null, null);
        Path csv = dir.resolve("on").resolve(FreezeLinks.CSV_FILE);
        LausitzDrtPreprocessor.run(rawNet.toString(), plans, shp, depots, dir.resolve("on_net.xml.gz").toString(),
                dir.resolve("on_plans.xml.gz").toString(), dir.resolve("on_fleet.xml.gz").toString(), 4, 8, times,
                LAUSITZ, csv);

        // off: the freeze link stays as read
        assertThat(NetworkUtils.readNetwork(dir.resolve("off_net.xml.gz").toString()).getLinks()
                .get(Id.createLinkId("l1")).getLength()).isEqualTo(3.94);
        Network onNet = NetworkUtils.readNetwork(dir.resolve("on_net.xml.gz").toString());
        assertThat(onNet.getLinks().get(Id.createLinkId("l1")).getLength()).isEqualTo(6.30);
        assertThat(FreezeLinks.frozenLinks(onNet, LAUSITZ)).isEmpty();
        // byte level: the two network files differ in exactly one line, the link l1, and only in its length
        List<String> offLines = gunzipLines(dir.resolve("off_net.xml.gz"));
        List<String> onLines = gunzipLines(dir.resolve("on_net.xml.gz"));
        assertThat(onLines).hasSameSizeAs(offLines);
        List<Integer> diff = new ArrayList<>();
        for (int i = 0; i < offLines.size(); i++) {
            if (!offLines.get(i).equals(onLines.get(i))) {
                diff.add(i);
            }
        }
        assertThat(diff).hasSize(1);
        String offLine = offLines.get(diff.get(0));
        assertThat(offLine).contains("id=\"l1\"").contains("length=\"3.94\"");
        assertThat(onLines.get(diff.get(0))).isEqualTo(offLine.replace("length=\"3.94\"", "length=\"6.3\""));
        assertThat(dir.resolve("on_plans.xml.gz")).hasSameBinaryContentAs(dir.resolve("off_plans.xml.gz"));
        assertThat(FreezeLinks.countRows(csv)).isEqualTo(1);
        assertThat(Files.readAllLines(csv).get(2)).startsWith("l1;3.94;6.3;");
        try (var files = Files.list(dir)) {
            assertThat(files.map(p -> p.getFileName().toString())).noneMatch(n -> n.equals(FreezeLinks.CSV_FILE));
        }
    }

    private static List<String> gunzipLines(Path gz) throws Exception {
        try (BufferedReader r = new BufferedReader(new InputStreamReader(new GZIPInputStream(Files.newInputStream(gz)),
                StandardCharsets.UTF_8))) {
            return r.lines().toList();
        }
    }
}
