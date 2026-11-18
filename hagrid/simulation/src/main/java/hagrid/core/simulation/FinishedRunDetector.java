package hagrid.core.simulation;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.stream.Stream;

/**
 * Decides whether a MATSim run output directory holds a FINISHED run that a new launch (or the
 * input preparation of such a launch) must not destroy. MATSim deletes an existing output
 * directory at startup, so every criterion here protects results.
 *
 * <p>{@code run_metadata.json} alone is not enough: runs finished before it existed (or whose
 * writer crashed) have none. A run counts as finished when ANY of these holds: the metadata file,
 * a {@code *output_plans.xml.gz}, the last iteration folder {@code ITERS/it.<maxIter>}, or the
 * {@code LEGACY_FINISHED.marker} written by {@code tools/mark_legacy_runs.py}. A crashed run that
 * only reached a lower iteration is deliberately free to be overwritten.</p>
 */
public final class FinishedRunDetector {

    /** Marker file placed by {@code tools/mark_legacy_runs.py} into old runs without metadata. */
    public static final String LEGACY_MARKER = "LEGACY_FINISHED.marker";

    /** Same name as {@code RunMetadataWriter.FILE_NAME}; literal because core must not depend on lausitz. */
    private static final String METADATA_FILE = "run_metadata.json";

    private FinishedRunDetector() {}

    /**
     * @param runOutputDir the MATSim output directory of the run
     * @param maxIter      the configured last iteration of the run
     * @return empty when the folder is free; otherwise the reason it is protected
     */
    public static Optional<String> reason(Path runOutputDir, int maxIter) {
        if (!Files.isDirectory(runOutputDir)) {
            return Optional.empty();
        }
        if (Files.exists(runOutputDir.resolve(METADATA_FILE))) {
            return Optional.of("run_metadata.json");
        }
        if (Files.exists(runOutputDir.resolve(LEGACY_MARKER))) {
            return Optional.of("legacy marker");
        }
        try (Stream<Path> files = Files.list(runOutputDir)) {
            if (files.anyMatch(p -> p.getFileName().toString().endsWith("output_plans.xml.gz"))) {
                return Optional.of("output_plans");
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        if (Files.isDirectory(runOutputDir.resolve("ITERS").resolve("it." + maxIter))) {
            return Optional.of("ITERS/it." + maxIter);
        }
        return Optional.empty();
    }

    /**
     * Throws when the folder holds a finished run and {@code overwrite} is not set.
     *
     * @throws IllegalStateException {@code "Run output exists (<reason>): <path>"}
     */
    public static void requireFree(Path runOutputDir, int maxIter, boolean overwrite) {
        if (overwrite) {
            return;
        }
        reason(runOutputDir, maxIter).ifPresent(r -> {
            throw new IllegalStateException("Run output exists (" + r + "): "
                    + runOutputDir.toAbsolutePath() + " - MATSim would delete it at startup."
                    + " Use a new tag, or add overwrite=true to the spec to replace it deliberately.");
        });
    }
}
