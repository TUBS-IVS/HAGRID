package hagrid.core.simulation;

import hagrid.core.HagridPaths;
import hagrid.core.util.JarFingerprint;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * Writes a machine-readable {@code run_metadata.json} into the MATSim output directory of a completed run,
 * so a run directory describes itself (which run, which seed, which code) without parsing its name.
 *
 * <p>Slim copy of the Lausitz study's writer of the same name, made when the Lausitz study moved to
 * its own repository (decision E10, variant C). Kept are the keys that describe every run; the DRT, service
 * window, 1c/1d and jsprit-cache keys went with the study. Names and value types are those of the Lausitz
 * writer, so readers of older files ({@code tools/compare_run_metadata.py}) keep working.
 * {@link #KEYS} is the complete key set, in file order.
 */
public final class RunMetadataWriter {

    public static final String FILE_NAME = "run_metadata.json";
    static final String TIMING_FILE = "microhub-timing.json";

    static void writeTiming(
            Path output, int iteration, java.util.List<MicroHubTiming.Result> groups, String reason) {
        var report = new LinkedHashMap<String, Object>();
        report.put("iteration", iteration);
        report.put("status", reason == null ? "verified" : "invalid");
        report.put("reason", reason);
        report.put("groups", groups);
        try {
            new ObjectMapper().writerWithDefaultPrettyPrinter()
                    .writeValue(output.resolve(TIMING_FILE).toFile(), report);
        } catch (IOException e) {
            throw new java.io.UncheckedIOException("Cannot record microhub timing", e);
        }
    }

    /** Every key the file has, in file order. */
    public static final java.util.List<String> KEYS = java.util.List.of(
            "run_id", "run_dir_name", "scenario", "study_area", "operation_mode", "tag", "sim_date",
            "matsim_iterations", "jsprit_iterations", "matsim_seed", "hagrid_output_dir", "input_root",
            "sim_end_s", "code_commit", "jar_sha256", "started_at", "finished_at", "created");

    private RunMetadataWriter() {
    }

    /**
     * Collects the metadata of {@code cfg} and writes it into {@code targetDir}.
     *
     * @param startedAt when the run began (remembered by the runner before any work, written here at the
     *                  end); {@code null} = unknown, serialized as JSON null
     */
    public static Path write(HAGRIDSimulationConfig cfg, Path targetDir, LocalDateTime startedAt) throws IOException {
        Map<String, Object> m = new LinkedHashMap<>();
        Path timing = targetDir.resolve(TIMING_FILE);
        if (Files.exists(timing)) {
            var report = new ObjectMapper().readTree(timing.toFile());
            if (!"verified".equals(report.path("status").asText())
                    || report.path("iteration").asInt(-1) != cfg.getMaxIterations()) {
                throw new IllegalStateException("Missing final microhub verification in " + timing);
            }
            m.put("microhub_timing", TIMING_FILE);
            m.put("status", "completed");
        }
        m.put("run_id", cfg.getRunId());
        m.put("run_dir_name", targetDir.getFileName().toString());
        m.put("scenario", cfg.getConcept().toUpperCase());
        m.put("study_area", cfg.getStudyArea().name().toLowerCase());
        m.put("operation_mode", "conventional");
        m.put("tag", cfg.getTag() == null ? "" : cfg.getTag());
        m.put("sim_date", cfg.getFormattedDate());
        m.put("matsim_iterations", cfg.getMaxIterations());
        m.put("jsprit_iterations", cfg.getJspritIterations());
        // F3: the MATSim seed is a runner key (error-band replicates differ ONLY in it and the tag)
        m.put("matsim_seed", cfg.getSeed());
        // Where this run's preprocessing artefacts and inputs live (spec 2026-11-03 section 3.2):
        // HAGRID_OUTPUT_ROOT moves only the MATSim tree. Absolute and normalized.
        m.put("hagrid_output_dir", cfg.getPreprocessingRunDir().toAbsolutePath().normalize().toString());
        m.put("input_root", cfg.getInputRoot().toAbsolutePath().normalize().toString());
        // QSim clock at the end of the last mobsim; only the Lausitz runs installed a recorder, so it
        // has always been null for a Hannover run. Kept so the key set of older files stays the same.
        m.put("sim_end_s", null);
        m.put("code_commit", gitHead(new HagridPaths().getPipelineRoot()));
        m.put("jar_sha256", JarFingerprint.ofRunningCode().orElse("none"));
        String finishedAt = LocalDateTime.now().format(DateTimeFormatter.ISO_LOCAL_DATE_TIME);
        m.put("started_at", startedAt == null ? null : startedAt.format(DateTimeFormatter.ISO_LOCAL_DATE_TIME));
        m.put("finished_at", finishedAt);
        m.put("created", finishedAt); // alias of finished_at: old readers keep working
        return writeMap(m, targetDir);
    }

    /**
     * {@code git rev-parse HEAD} in {@code root}, or {@code "unknown"} on ANY failure (no git, not a
     * repository, non-zero exit, timeout, odd output). Never throws: provenance must not abort a run.
     */
    static String gitHead(Path root) {
        Process p = null;
        try {
            p = new ProcessBuilder("git", "rev-parse", "HEAD")
                    .directory(root.toFile())
                    .redirectErrorStream(true)
                    .start();
            p.getOutputStream().close();
            // wait first, read after: the output is one line (far below the pipe buffer), and a
            // blocking read before the wait would defeat the timeout on a hung git
            if (!p.waitFor(10, TimeUnit.SECONDS)) {
                return "unknown";
            }
            byte[] out = p.getInputStream().readNBytes(256);
            String sha = new String(out, StandardCharsets.UTF_8).trim();
            return p.exitValue() == 0 && sha.matches("[0-9a-f]{40}") ? sha : "unknown";
        } catch (Exception e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            return "unknown";
        } finally {
            if (p != null) {
                p.destroyForcibly();
            }
        }
    }

    /** Serialization layer, unit-tested without a full config object. */
    static Path writeMap(Map<String, Object> m, Path targetDir) throws IOException {
        Files.createDirectories(targetDir);
        Path file = targetDir.resolve(FILE_NAME);
        Files.writeString(file, toJson(m), StandardCharsets.UTF_8);
        return file;
    }

    private static String toJson(Map<String, Object> m) {
        StringBuilder sb = new StringBuilder("{\n");
        int i = 0;
        for (Map.Entry<String, Object> e : m.entrySet()) {
            sb.append("  \"").append(e.getKey()).append("\": ").append(jsonValue(e.getValue()));
            if (++i < m.size()) {
                sb.append(',');
            }
            sb.append('\n');
        }
        return sb.append("}\n").toString();
    }

    private static String jsonValue(Object v) {
        if (v == null) {
            return "null";
        }
        if (v instanceof Number || v instanceof Boolean) {
            return v.toString();
        }
        return '"' + v.toString()
                .replace("\\", "\\\\")
                .replace("\"", "\\\"")
                .replace("\n", "\\n")
                .replace("\r", "\\r")
                .replace("\t", "\\t")
                + '"';
    }
}
