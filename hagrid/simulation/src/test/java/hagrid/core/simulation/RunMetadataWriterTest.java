package hagrid.core.simulation;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The slim {@code run_metadata.json} of the core writer (decision E10, variant C): exactly the key set
 * that describes every run, values read from the right getters.
 */
class RunMetadataWriterTest {

    @TempDir
    Path tmp;

    /** The key set of the task brief (task 11, Interfaces), in file order. */
    private static final List<String> EXPECTED_KEYS = List.of(
            "run_id", "run_dir_name", "scenario", "study_area", "operation_mode", "tag", "sim_date",
            "matsim_iterations", "jsprit_iterations", "matsim_seed", "hagrid_output_dir", "input_root",
            "sim_end_s", "code_commit", "jar_sha256", "started_at", "finished_at", "created");

    private static final Pattern LINE = Pattern.compile("^  \"([^\"]+)\": (.*?),?$", Pattern.MULTILINE);

    /** Flat JSON as the writer emits it: one "key": value per line. Raw value text, in file order. */
    private static Map<String, String> read(Path file) throws Exception {
        Map<String, String> m = new LinkedHashMap<>();
        Matcher mt = LINE.matcher(Files.readString(file));
        while (mt.find()) {
            assertThat(m.put(mt.group(1), mt.group(2))).as("key " + mt.group(1) + " written twice").isNull();
        }
        return m;
    }

    @Test
    void hannoverRunWritesExactlyTheSlimKeySetWithTheConfigValues() throws Exception {
        HAGRIDSimulationConfig cfg = SimulationRunnerUtils.parseScenario(
                "concept=basecase,date=2025-05-13,tag=meta,maxIter=7,jspritIter=11,seed=42");
        Path file = RunMetadataWriter.write(cfg, tmp.resolve("BASECASE_13052025_meta_iter7_jsprit11"),
                LocalDateTime.of(2026, 12, 2, 10, 0, 0));

        Map<String, String> m = read(file);
        assertThat(new ArrayList<>(m.keySet())).containsExactlyElementsOf(EXPECTED_KEYS);
        assertThat(RunMetadataWriter.KEYS).containsExactlyElementsOf(EXPECTED_KEYS);

        assertThat(m.get("run_id")).isEqualTo("\"" + cfg.getRunId() + "\"").isEqualTo("\"BASECASE_13052025_meta\"");
        assertThat(m.get("scenario")).isEqualTo("\"BASECASE\"");
        assertThat(m.get("matsim_iterations")).isEqualTo(Integer.toString(cfg.getMaxIterations())).isEqualTo("7");
        assertThat(m.get("jsprit_iterations")).isEqualTo(Integer.toString(cfg.getJspritIterations())).isEqualTo("11");
        assertThat(m.get("matsim_seed")).isEqualTo("42");
        assertThat(m.get("run_dir_name")).isEqualTo("\"BASECASE_13052025_meta_iter7_jsprit11\"");
        assertThat(m.get("study_area")).isEqualTo("\"hannover\"");
        assertThat(m.get("tag")).isEqualTo("\"meta\"");
        assertThat(m.get("sim_end_s")).isEqualTo("null");
        assertThat(m.get("started_at")).isEqualTo("\"2026-12-02T10:00:00\"");
        // outside a JAR there is no fingerprint
        assertThat(m.get("jar_sha256")).isEqualTo("\"none\"");
        assertThat(m.get("created")).isEqualTo(m.get("finished_at"));
    }

    @Test
    void escapesQuotesAndBackslashes() throws Exception {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("tag", "we\"ird\\tag");
        Path file = RunMetadataWriter.writeMap(m, tmp);
        assertThat(Files.readString(file)).contains("\"tag\": \"we\\\"ird\\\\tag\"");
    }

    @Test
    void escapesControlCharsInStrings() throws Exception {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("tag", "line1\nline2\rtabbed\tend");
        Path file = RunMetadataWriter.writeMap(m, tmp);
        assertThat(Files.readString(file)).contains("\"tag\": \"line1\\nline2\\rtabbed\\tend\"");
    }
}
