package hagrid.lausitz.simulation;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.network.Link;
import org.matsim.core.config.Config;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.HexFormat;
import java.util.Map;

/**
 * Switch {@code backgroundTraffic} (spec 2026-11-17 section 4.10, Teilplan C task C3): the traffic our run
 * does not simulate, as hourly residual link capacity from the output directory of
 * {@code tools/lausitz/background/extract_background.py} (task C2, {@code BG_VERSION = bg-1}).
 *
 * <ul>
 *   <li><b>Run</b> ({@link #apply}): a time-variant network reading {@value #NCE_FILE} - one
 *       {@code flowCapacity} change event ({@code absolute}, veh/s) per link and change of the hourly series.
 *       The values are absolute at sample 100 % and capacity period 1 h, so they hold only with
 *       {@code flowCapacityFactor = 1} (checked). The series runs past 24:00 when the VSP events do (the run
 *       ends at qsim {@code endTime} 36:00, ruling C2-I1); nothing is cut.</li>
 *   <li><b>B6 bounds</b> ({@link #profileMaxLinkTimes}): per link the larger of {@value #DAILY_MAX_FILE}
 *       ({@code max_slot_tt_s}, the worst half-hour slot of the day) and {@value #JSPRIT_TT_FILE}
 *       ({@code mean_tt_s}); {@code ReturnReserveCalculator} takes the maximum with the QSim free flow
 *       (ruling C2-M3).</li>
 *   <li><b>jsprit</b> (task C5, {@code hagrid.lausitz.freight.CongestedStaticTravelTime}): the offline LMD
 *       tour planning on {@code max(mean_tt_s, free flow)} of {@value #JSPRIT_TT_FILE}, static in time,
 *       masked by the service area ({@link #jspritMeanTravelTimes}, {@link #jspritObservations}).</li>
 *   <li><b>Provenance</b> ({@link #provenance}): SHA-256 of the change-event file and {@code bg_version} of
 *       {@value #MANIFEST_FILE}, recorded in {@code run_metadata.json}.</li>
 * </ul>
 *
 * <p><b>Off</b> ({@code backgroundTraffic} absent): nothing here is called with effect; the config keeps a
 * time-invariant network, byte-identical to the state before the key.
 *
 * <p><b>Approximation</b> (spec 4.10): residual capacity, not a replica of the non-residents - their storage,
 * spill-back and queues carried across hour boundaries are missing. Every change event also resets the link's
 * flow accumulator in the QSim ({@code QueueWithBuffer.recalcTimeVariantAttributes}); C2 merges equal
 * consecutive hours into one event, which keeps those resets to the hours where the value changes.
 */
public final class BackgroundTraffic {

    private static final Logger LOG = LogManager.getLogger(BackgroundTraffic.class);

    public static final String NCE_FILE = "background_nce.xml.gz";
    public static final String DAILY_MAX_FILE = "daily_max_tt.csv";
    public static final String JSPRIT_TT_FILE = "jsprit_link_tt.csv";
    public static final String MANIFEST_FILE = "manifest.json";
    /** The C2 output version this reader understands (first line of every CSV, {@code bg_version} of the manifest). */
    public static final String BG_VERSION = "bg-1";

    static final String DAILY_MAX_HEADER = "link;max_slot_tt_s;slot_start_s;n_slot";
    static final String JSPRIT_TT_HEADER = "link;mean_tt_s;n";
    private static final String VERSION_LINE_PREFIX = "# BG_VERSION=";

    private BackgroundTraffic() {
    }

    /** Whether the key value switches background traffic on (absent, null or blank = off). */
    public static boolean isOn(String backgroundTraffic) {
        return backgroundTraffic != null && !backgroundTraffic.isBlank();
    }

    /**
     * Off: {@code config} untouched. On: checks the C2 output ({@link #checkOutput}) and
     * {@code flowCapacityFactor == 1}, then sets the time-variant network and the change-event file (as an
     * absolute {@code file:} URI, independent of the config context). Must run before the scenario is
     * created: the link factory and the change-event reading depend on it.
     *
     * @throws IllegalStateException when the factor is not 1 or the output is missing or not a {@code run}
     *                               output of {@value #BG_VERSION}; nothing is applied then
     */
    public static void apply(Config config, String backgroundTraffic) {
        if (!isOn(backgroundTraffic)) {
            return;
        }
        apply(config, Path.of(backgroundTraffic.trim()), "run");
    }

    /**
     * Task C4: as {@link #apply}, but for a {@code validation} output of C2 (built for the VSP output network
     * and the full native schedule), read by {@code hagrid.lausitz.background.ResidualCapacityValidation}.
     */
    public static void applyValidation(Config config, Path dir) {
        apply(config, dir, "validation");
    }

    private static void apply(Config config, Path dir, String mode) {
        double factor = config.qsim().getFlowCapFactor();
        if (factor != 1.0) {
            throw new IllegalStateException("backgroundTraffic needs qsim flowCapacityFactor = 1.0, but it is "
                    + factor + ": the change events in " + dir.resolve(NCE_FILE) + " are absolute residual"
                    + " capacities at sample 100 % (veh/s), and the QSim would scale them by the factor once more.");
        }
        checkOutput(dir, mode);
        Path nce = dir.resolve(NCE_FILE).toAbsolutePath().normalize();
        config.network().setTimeVariantNetwork(true);
        config.network().setChangeEventsInputFile(nce.toUri().toString());
        LOG.info("backgroundTraffic: time-variant network with residual flow capacities from {}", nce);
    }

    /**
     * Fails unless {@code dir} holds the four C2 files and its manifest says {@code bg_version}
     * {@value #BG_VERSION}, {@code mode} {@code run} (a {@code validation} output is built for the native VSP
     * network and schedule, not for our run) and {@code status} {@code ok}.
     *
     * @return the manifest's {@code bg_version}
     */
    public static String checkOutput(Path dir) {
        return checkOutput(dir, "run");
    }

    /** As {@link #checkOutput(Path)}, for an output of the given C2 {@code mode} ({@code run} or {@code validation}). */
    public static String checkOutput(Path dir, String expectedMode) {
        for (String f : new String[]{NCE_FILE, DAILY_MAX_FILE, JSPRIT_TT_FILE, MANIFEST_FILE}) {
            if (!Files.isRegularFile(dir.resolve(f))) {
                throw new IllegalStateException("backgroundTraffic: " + f + " missing in " + dir.toAbsolutePath()
                        + " - point the key at the output directory of tools/lausitz/background/extract_background.py");
            }
        }
        JsonNode manifest = manifest(dir);
        String version = manifest.path("bg_version").asText("");
        String mode = manifest.path("mode").asText("");
        String status = manifest.path("status").asText("");
        if (!BG_VERSION.equals(version)) {
            throw new IllegalStateException("backgroundTraffic: " + dir.resolve(MANIFEST_FILE) + " has bg_version '"
                    + version + "', this code reads " + BG_VERSION);
        }
        if (!expectedMode.equals(mode)) {
            throw new IllegalStateException("backgroundTraffic: " + dir.toAbsolutePath() + " is a '" + mode
                    + "' output; " + ("run".equals(expectedMode)
                    ? "the run needs one extracted with --mode run (our network and filtered schedule)"
                    : "the validation needs one extracted with --mode validation (VSP network, full schedule)"));
        }
        if (!"ok".equals(status)) {
            throw new IllegalStateException("backgroundTraffic: " + dir.resolve(MANIFEST_FILE) + " has status '"
                    + status + "' - the extraction did not finish");
        }
        return version;
    }

    /** SHA-256 of the change-event file and the manifest's {@code bg_version} (checked as in {@link #apply}). */
    public record Provenance(String nceSha256, String bgVersion) {
    }

    public static Provenance provenance(Path dir) {
        String version = checkOutput(dir);
        return new Provenance(sha256(dir.resolve(NCE_FILE)), version);
    }

    /**
     * The manifest's {@code bg_version}, or {@code absent} when there is no manifest file or it has no
     * {@code bg_version} (for the inputs fingerprint, which reports a missing output instead of failing). A
     * manifest file that exists but cannot be read or parsed is not reported as {@code absent}: that throws
     * ({@link UncheckedIOException} from {@link #manifest}).
     */
    public static String bgVersionOrAbsent(Path dir) {
        if (!Files.isRegularFile(dir.resolve(MANIFEST_FILE))) {
            return "absent";
        }
        return manifest(dir).path("bg_version").asText("absent");
    }

    /**
     * Per link the larger of the daily-max slot ({@value #DAILY_MAX_FILE}) and the jsprit mean
     * ({@value #JSPRIT_TT_FILE}); a link in neither table is absent (the caller takes free flow). Both
     * tables cover the service-area links only.
     *
     * @throws IllegalStateException on a version line other than {@value #BG_VERSION}, a wrong header, a
     *                               duplicate link or a value that is not finite and >= 0
     */
    public static Map<Id<Link>, Double> profileMaxLinkTimes(Path dir) {
        Map<Id<Link>, Double> out = new HashMap<>(readTable(dir.resolve(DAILY_MAX_FILE), DAILY_MAX_HEADER));
        readTable(dir.resolve(JSPRIT_TT_FILE), JSPRIT_TT_HEADER).forEach((link, tt) -> out.merge(link, tt, Math::max));
        return out;
    }

    /**
     * The checks of {@link #profileMaxLinkTimes} on both tables, without creating a MATSim {@link Id}: for
     * callers that run before the network is loaded (input validation). {@code Id.createLinkId} there would
     * hand the table's links the first id indices; MATSim's id index order then differs from that of a run
     * without the check, and the run with it from iteration 1 on at the same seed (METHODS-LOG 2.111).
     *
     * @throws IllegalStateException as {@link #profileMaxLinkTimes}
     */
    public static void checkProfileTables(Path dir) {
        readRows(dir.resolve(DAILY_MAX_FILE), DAILY_MAX_HEADER, 1);
        readRows(dir.resolve(JSPRIT_TT_FILE), JSPRIT_TT_HEADER, 1);
    }

    /**
     * Task C5: {@value #JSPRIT_TT_FILE} as {@code link -> mean_tt_s} (the static jsprit travel time), with the
     * checks of {@link #profileMaxLinkTimes}.
     */
    public static Map<Id<Link>, Double> jspritMeanTravelTimes(Path jspritTable) {
        return readTable(jspritTable, JSPRIT_TT_HEADER, 1);
    }

    /** Task C5: {@value #JSPRIT_TT_FILE} as {@code link -> n} (traversals behind the mean). */
    public static Map<Id<Link>, Double> jspritObservations(Path jspritTable) {
        return readTable(jspritTable, JSPRIT_TT_HEADER, 2);
    }

    /** {@code link -> second column} of a C2 table, after its {@code # BG_VERSION} line and header. */
    static Map<Id<Link>, Double> readTable(Path file, String header) {
        return readTable(file, header, 1);
    }

    /** {@code link -> column} of a C2 table, after its {@code # BG_VERSION} line and header. */
    private static Map<Id<Link>, Double> readTable(Path file, String header, int column) {
        Map<Id<Link>, Double> out = new HashMap<>();
        // ids in file order, as when the rows were turned into ids while reading
        readRows(file, header, column).forEach((link, value) -> out.put(Id.createLinkId(link), value));
        return out;
    }

    /**
     * {@code link id text -> column} of a C2 table in file order, with all checks of the table, and without
     * creating a MATSim id (see {@link #checkProfileTables}).
     */
    private static Map<String, Double> readRows(Path file, String header, int column) {
        Map<String, Double> out = new LinkedHashMap<>();
        try (BufferedReader r = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            String version = null;
            boolean headerSeen = false;
            String line;
            int lineNo = 0;
            while ((line = r.readLine()) != null) {
                lineNo++;
                if (line.startsWith("#")) {
                    if (line.startsWith(VERSION_LINE_PREFIX)) {
                        version = line.substring(VERSION_LINE_PREFIX.length()).trim();
                    }
                    continue;
                }
                if (line.isBlank()) {
                    continue;
                }
                if (!headerSeen) {
                    if (!BG_VERSION.equals(version)) {
                        throw new IllegalStateException(file + ": BG_VERSION '" + version + "' before the header,"
                                + " this code reads " + BG_VERSION);
                    }
                    if (!line.equals(header)) {
                        throw new IllegalStateException(file + ": header '" + line + "', expected '" + header + "'");
                    }
                    headerSeen = true;
                    continue;
                }
                String[] f = line.split(";", -1);
                double tt;
                try {
                    tt = Double.parseDouble(f[column]);
                } catch (RuntimeException e) {
                    throw new IllegalStateException(file + ":" + lineNo + ": no value in column " + column + " of '"
                            + line + "'", e);
                }
                if (!Double.isFinite(tt) || tt < 0.0) {
                    throw new IllegalStateException(file + ":" + lineNo + ": value " + tt + " in column " + column
                            + " is not finite and >= 0");
                }
                if (out.put(f[0], tt) != null) {
                    throw new IllegalStateException(file + ":" + lineNo + ": link " + f[0] + " listed twice");
                }
            }
            if (!headerSeen) {
                throw new IllegalStateException(file + ": no header '" + header + "' (BG_VERSION '" + version + "')");
            }
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot read background travel-time table " + file, e);
        }
        return out;
    }

    /** Hex SHA-256 of {@code file}'s bytes, streamed (the change-event file is tens of MB). */
    public static String sha256(Path file) {
        try (InputStream in = Files.newInputStream(file)) {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[1 << 16];
            int n;
            while ((n = in.read(buf)) > 0) {
                md.update(buf, 0, n);
            }
            return HexFormat.of().formatHex(md.digest());
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot hash " + file, e);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** The parsed {@value #MANIFEST_FILE} of a C2 output (no checks; call {@link #checkOutput} first). */
    public static JsonNode manifest(Path dir) {
        try {
            return new ObjectMapper().readTree(dir.resolve(MANIFEST_FILE).toFile());
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot read " + dir.resolve(MANIFEST_FILE), e);
        }
    }
}
