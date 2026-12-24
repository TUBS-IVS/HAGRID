package hagrid.core.simulation;

import hagrid.core.HagridConfig;
import hagrid.core.HagridPaths;
import hagrid.core.util.StudyArea;
import hagrid.core.analysis.CarrierXmlParser;
import hagrid.core.analysis.CarrierXmlParser.ParsedCarrier;
import hagrid.core.analysis.DashboardGenerator;
import hagrid.core.analysis.FreightEventHandler;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.geotools.api.feature.simple.SimpleFeature;
import org.matsim.api.core.v01.Scenario;
import org.matsim.api.core.v01.network.Network;
import org.matsim.core.api.experimental.events.EventsManager;
import org.matsim.core.controler.Controler;
import org.matsim.core.events.EventsUtils;
import org.matsim.core.events.MatsimEventsReader;
import org.matsim.core.network.NetworkUtils;
import org.matsim.core.network.io.MatsimNetworkReader;
import org.matsim.core.utils.gis.GeoFileReader;
import org.matsim.freight.carriers.controller.CarrierModule;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.*;

/**
 * Shared utility methods for running HAGRID simulations and generating
 * analysis dashboards afterwards.
 * <p>
 * Extracted from the old monolithic {@code HAGRIDSimulationRunner} so that
 * the runner class itself stays clean and declarative.
 */
public final class SimulationRunnerUtils {

    /**
     * Lazy holder: the Logger must NOT be created in this class's static initialiser. The runner calls
     * {@link #initLogging()} from its own static block, which class-initialises this class first; an eager
     * static Logger would configure Log4j2 before {@code hagrid.log.dir} is set, so the main log would
     * ignore {@code hagrid.log.dir} / HAGRID_OUTPUT_ROOT and land in the log4j2.xml default.
     */
    private static final class LogHolder {
        static final Logger LOG = LogManager.getLogger(SimulationRunnerUtils.class);
    }

    private static Logger log() { return LogHolder.LOG; }

    private static final DateTimeFormatter DATE_FMT = DateTimeFormatter.ISO_LOCAL_DATE;

    /** Where the Lausitz study lives since it left this repository (DRT_BASELINE, DRT_SHAREDUSE, DRT_MODULAR, LMD_BASELINE). */
    public static final String LAUSITZ_REPO_URL = "https://github.com/TUBS-IVS/LUPIN";

    private SimulationRunnerUtils() {} // utility class

    // ====================================================================
    // Bootstrap & logging
    // ====================================================================

    /**
     * Sets {@code hagrid.log.dir} to {@code hagrid-matsim-output/logs/} so that
     * Log4j2 bootstrap logs land inside the MATSim output tree instead of
     * creating a stale top-level {@code hagrid-output/} folder.
     * <p>
     * <b>Must be called before any Log4j2 Logger is obtained</b> (i.e. from a
     * {@code static} initializer in the main class).
     */
    public static void initLogging() {
        if (System.getProperty(LOG_DIR_PROPERTY) == null) {
            Path intendedLogDir = null;
            String intendedText = null;   // what the folder was meant to be, also when Path.of itself throws
            try {
                // Only the compile-time constants are read here (javac inlines them, so HagridPaths is
                // not class-initialised): HagridPaths has a static Logger, and no Log4j2 Logger may
                // exist before hagrid.log.dir is set. Same precedence/blank rule as
                // HagridPaths.resolveMatsimOutputBase: property beats env, blank = unset.
                String outRoot = System.getProperty(HagridPaths.OUTPUT_ROOT_PROPERTY);
                if (outRoot == null || outRoot.isBlank()) outRoot = System.getenv(HagridPaths.OUTPUT_ROOT_ENV);
                intendedText = (outRoot == null || outRoot.isBlank()) ? "hagrid-matsim-output/logs"
                        : outRoot.strip() + "/logs";
                intendedLogDir = (outRoot == null || outRoot.isBlank())
                        ? Path.of("hagrid-matsim-output", "logs")
                        : Path.of(outRoot.strip(), "logs");
                Files.createDirectories(intendedLogDir);
                setOwnLogDir(intendedLogDir);
            } catch (Exception e) {
                // No logger is usable yet (Log4j2 must not be initialised before hagrid.log.dir is set),
                // so report on stderr; log4j2.xml's default folder then applies.
                System.err.println("HAGRID: cannot create log folder "
                        + (intendedLogDir != null ? intendedLogDir : "'" + intendedText + "'")
                        + " (" + e + "); falling back to the log4j2.xml default");
            }
        }
    }

    private static final String LOG_DIR_PROPERTY = "hagrid.log.dir";

    /**
     * The last value THIS class wrote into {@code hagrid.log.dir}. Anything else found in the
     * property was set from outside (a {@code -D} flag) and is respected. Tracking our own
     * value, instead of a one-shot "was it set at startup" flag, keeps the second scenario of
     * a multi-scenario JVM from mistaking the first run's directory for an explicit choice.
     */
    private static volatile String ownLogDir;

    private static void setOwnLogDir(Path logDir) {
        ownLogDir = logDir.toAbsolutePath().toString();
        System.setProperty(LOG_DIR_PROPERTY, ownLogDir);
    }

    // ====================================================================
    // Console banners
    // ====================================================================

    /** Prints the startup banner to the log. */
    public static void printStartBanner() {
        log().info("═══════════════════════════════════════════════");
        log().info("  HAGRID Simulation Runner");
        log().info("═══════════════════════════════════════════════");
    }

    /** Prints the completion banner to the log. */
    public static void printEndBanner() {
        log().info("═══════════════════════════════════════════════");
        log().info("  All done.");
        log().info("═══════════════════════════════════════════════");
    }

    // ====================================================================
    // Argument parsing
    // ====================================================================

    /**
     * Keys whose VALUE may itself contain commas, so a bare token continues them. Both are keys of the
     * Lausitz study (district depots, dispatch windows) and no longer known here; the tokenizer still
     * re-joins them so that an old Lausitz launch line is refused as a moved concept, not as an
     * {@code Invalid token} in the middle of a list.
     */
    private static final java.util.Set<String> MULTI_VALUE_KEYS =
            java.util.Set.of("openDepots", "freightWindows");

    /**
     * Every key {@link #parseScenario} reads, plus {@code writeDashboard}, which
     * {@link #extractDashboardFlags} reads from the raw spec. Anything else is rejected (review
     * 2026-10-02 #11): a key outside this set used to be dropped silently, so a typo such as
     * {@code jspritIetr=100} ran the default with nothing but a log line to show for it. A key
     * added to parseScenario without being added here fails loudly on first use, never silently.
     * The keys of the Lausitz study left with it; one of them in a start string is an unknown key.
     */
    static final java.util.Set<String> KNOWN_KEYS = java.util.Set.of(
            "concept", "date", "tag", "maxIter", "jspritIter", "zoneCaching", "zoneThreshold",
            "uTurnPenalty", "studyArea", "seed", "overwrite", "writeDashboard");

    /**
     * The concepts of the Lausitz study, which moved to {@link #LAUSITZ_REPO_URL}. Plain strings: the
     * {@code HagridConfig.Scenario} constants went with the study.
     */
    private static final java.util.Set<String> MOVED_LAUSITZ_CONCEPTS =
            java.util.Set.of("DRT_BASELINE", "DRT_SHAREDUSE", "DRT_MODULAR", "LMD_BASELINE");

    /** Throws for a concept of the moved Lausitz study (any spelling case), naming where it lives now. */
    private static void refuseMovedConcept(String concept) {
        String upper = concept.trim().toUpperCase(Locale.ROOT);
        if (MOVED_LAUSITZ_CONCEPTS.contains(upper)) {
            throw new IllegalArgumentException("concept '" + upper + "' belongs to the Lausitz study, which"
                    + " continues in a separate private repository: " + LAUSITZ_REPO_URL + " - run it from"
                    + " there. The last HAGRID state that contains the Lausitz study is tag lausitz-split."
                    + " This repository runs the Hannover concepts only.");
        }
    }

    /**
     * Splits a spec into its {@code key=value} pairs (both trimmed), in order, without looking at what
     * the keys mean. A token without {@code =} continues the value of the preceding pair only when that
     * pair's key is in {@link #MULTI_VALUE_KEYS}; otherwise it is an {@code Invalid token}.
     */
    private static List<String[]> tokenize(String spec) {
        List<String[]> pairs = new ArrayList<>();
        for (String token : spec.split(",")) {
            if (!token.contains("=")) {
                // Only openDepots and freightWindows are multi-value keys - narrowed here
                // (not "any bare token continues the previous key") so a typo after an unrelated
                // key still fails loudly instead of being silently absorbed (review Important 1).
                String[] last = pairs.isEmpty() ? null : pairs.get(pairs.size() - 1);
                if (last == null || !MULTI_VALUE_KEYS.contains(last[0]) || token.isBlank()) {
                    throw new IllegalArgumentException("Invalid token: " + token);
                }
                last[1] = last[1] + "," + token.trim();
                continue;
            }
            String[] kv = token.split("=", 2);
            if (kv.length != 2 || kv[0].isBlank() || kv[1].isBlank()) {
                throw new IllegalArgumentException("Invalid token: " + token);
            }
            pairs.add(new String[] {kv[0].trim(), kv[1].trim()});
        }
        return pairs;
    }

    private static String unknownKeyMessage(String key) {
        for (String known : KNOWN_KEYS) {
            if (known.equalsIgnoreCase(key)) {
                return "Unknown key '" + key + "' - did you mean '" + known + "'? Keys are"
                        + " case-sensitive, and an unknown one used to be ignored silently.";
            }
        }
        return "Unknown key '" + key + "' - it would have been ignored silently and the run would"
                + " have used the default. Known keys: " + new java.util.TreeSet<>(KNOWN_KEYS);
    }

    /**
     * Parses a single scenario specification of the form
     * {@code concept=...,date=...,maxIter=...,jspritIter=...,writeDashboard=true}.
     *
     * <p>Three passes: the spec is split into its {@code key=value} pairs ({@link #tokenize}); a
     * concept of the Lausitz study, which moved to {@link #LAUSITZ_REPO_URL}, is refused next, before
     * any key is looked at; only then is every key checked against {@link #KNOWN_KEYS} and every value
     * parsed. Without the second pass an old Lausitz start string would fail on its first Lausitz key
     * (or, without one, run with a warning about an unknown concept).</p>
     *
     * <p>Comma is the delimiter between tokens and has no escape. A token with no {@code =} is
     * accepted ONLY right after one of the {@link #MULTI_VALUE_KEYS}, as a continuation of its value;
     * after every other key it is rejected with {@code "Invalid token: ..."}, so a stray token after
     * e.g. {@code tag=...} is not silently absorbed into the run-directory name.</p>
     *
     * @param spec comma-separated key=value string
     * @return parsed configuration
     */
    public static HAGRIDSimulationConfig parseScenario(String spec) {
        if (spec == null || spec.isBlank()) {
            throw new IllegalArgumentException("Empty scenario specification");
        }

        // 1. syntactically valid key=value pairs, in order (multi-value continuations re-joined)
        List<String[]> pairs = tokenize(spec);
        // 2. a concept that moved to another repository is refused before any key is checked, so an
        //    old Lausitz launch line says "moved" and not "unknown key fleetSize"
        for (String[] kv : pairs) {
            if (kv[0].equals("concept")) {
                refuseMovedConcept(kv[1]);
            }
        }
        // 3. keys and values
        Map<String, String> map = new LinkedHashMap<>();
        for (String[] kv : pairs) {
            String key = kv[0];
            if (!KNOWN_KEYS.contains(key)) {
                throw new IllegalArgumentException(unknownKeyMessage(key));
            }
            if (map.containsKey(key)) {
                // Review 2026-10-02 #11: the later value used to win silently. One comparison
                // rested on a .bat whose BASE variable already carried fleetSize.
                throw new IllegalArgumentException("Key '" + key + "' is set twice ('"
                        + map.get(key) + "' and '" + kv[1] + "') - the later value"
                        + " used to win silently. Set it once.");
            }
            map.put(key, kv[1]);
        }

        String concept = require(map, "concept");
        // Empty for a concept that names no Scenario constant (warned about below, kept accepted).
        Optional<HagridConfig.Scenario> parsedConcept = HagridConfig.Scenario.tryParse(concept);
        LocalDate date;
        try {
            date = LocalDate.parse(require(map, "date"), DATE_FMT);
        } catch (DateTimeParseException ex) {
            throw new IllegalArgumentException("Invalid date (use yyyy-MM-dd): " + map.get("date"), ex);
        }

        int maxIter      = nonNegInt(map.getOrDefault("maxIter", "150"), "maxIter");
        int jspritIter   = positiveInt(map.getOrDefault("jspritIter", "100"), "jspritIter");
        boolean zoneCaching = bool(map.getOrDefault("zoneCaching", "false"), "zoneCaching");
        double zoneThreshold = map.containsKey("zoneThreshold")
                ? nonNegDouble(map.get("zoneThreshold"), "zoneThreshold")
                : (zoneCaching ? 1500.0 : 0.0);
        double uTurnPenaltyCost = nonNegDouble(map.getOrDefault("uTurnPenalty", "1.0"), "uTurnPenalty");
        String tag = map.getOrDefault("tag", "").trim();

        StudyArea studyArea = StudyArea.valueOf(
                map.getOrDefault("studyArea", "HANNOVER").trim().toUpperCase());
        // MATSim global random seed (review F3): vary for error-band replicate runs. Default
        // 1337 keeps identical specs identical. NOTE: the jsprit seed is a separate
        // system-property override and is NOT affected by this key.
        long seed = anyLong(map.getOrDefault("seed", "1337"), "seed");
        // Launch decision, not a scenario parameter: may this launch replace a COMPLETED run in
        // its output directory? See HAGRIDSimulationConfig#validateInputFiles (review 2026-10-02 #2).
        boolean overwrite = bool(map.getOrDefault("overwrite", "false"), "overwrite");

        if (parsedConcept.isEmpty()) {
            // Every legitimate concept is a Scenario constant, so this branch means a typo.
            // Behaviour kept (accepted), but not silently.
            log().warn("Unknown concept '{}' (not a HagridConfig.Scenario) - check the spelling", concept);
        }

        // maxIter=0 (routing only) was a shortcut of the Lausitz LMD baseline, which moved with the study.
        if (maxIter == 0) {
            throw new IllegalArgumentException("maxIter=0 is not allowed: concept '" + concept
                    + "' requires maxIter > 0");
        }

        log().info("Scenario: concept={} date={} tag={} maxIter={} jspritIter={} zoneCaching={} zoneThreshold={}m uTurnPenalty={} studyArea={} seed={} overwrite={}",
                concept, date, tag.isEmpty() ? "(none)" : tag, maxIter, jspritIter, zoneCaching, zoneThreshold,
                uTurnPenaltyCost, studyArea, seed, overwrite);

        HAGRIDSimulationConfig cfg = new HAGRIDSimulationConfig(concept, date, maxIter, jspritIter,
                zoneCaching, zoneThreshold, uTurnPenaltyCost, tag, studyArea, seed);
        cfg.setOverwriteCompletedRun(overwrite);
        return cfg;
    }

    /**
     * Parses an array of scenario specification strings.
     */
    public static List<HAGRIDSimulationConfig> parseScenarios(String[] args) {
        List<HAGRIDSimulationConfig> list = new ArrayList<>();
        for (String arg : args) {
            list.add(parseScenario(arg.trim()));
        }
        log().info("Parsed {} scenario(s)", list.size());
        return list;
    }

    // ====================================================================
    // Validation
    // ====================================================================

    /**
     * Validates required input files for all scenarios. Throws on first batch
     * of errors to prevent running with incomplete inputs.
     */
    public static void validateAll(List<HAGRIDSimulationConfig> configs) {
        // Review 2026-10-02 #2: two specs of ONE launch with the same output directory run one
        // after the other, and the second deletes the first at its own startup. The completed-run
        // guard in validateInputFiles cannot see this - at validation time neither has run yet.
        Map<Path, Integer> firstSpec = new LinkedHashMap<>();
        List<String> collisions = new ArrayList<>();
        for (int i = 0; i < configs.size(); i++) {
            Path out = configs.get(i).getOutputDirectory().toAbsolutePath().normalize();
            Integer first = firstSpec.putIfAbsent(out, i);
            if (first != null) {
                collisions.add("scenario " + (first + 1) + " and " + (i + 1) + " -> " + out);
            }
        }
        if (!collisions.isEmpty()) {
            throw new IllegalStateException("Scenarios of this launch write to the same output"
                    + " directory, so the later one would delete the earlier one's results."
                    + " Give each its own tag: " + String.join("; ", collisions));
        }

        log().info("Validating input files for {} scenario(s)...", configs.size());
        List<String> errors = new ArrayList<>();
        for (HAGRIDSimulationConfig cfg : configs) {
            try {
                cfg.validateInputFiles();
            } catch (IllegalStateException e) {
                errors.add("[" + cfg.getRunId() + "] " + e.getMessage());
            }
        }
        if (!errors.isEmpty()) {
            errors.forEach(log()::error);
            throw new IllegalStateException("Aborting — missing input files (see above).");
        }
        log().info("All input files OK.");
    }

    // ====================================================================
    // Simulation execution
    // ====================================================================

    /**
     * Points {@code hagrid.log.dir} at this run's {@code logs/} directory -- unless it was set
     * explicitly with {@code -Dhagrid.log.dir}. Before 2026-09-28 the explicit value was
     * overwritten unconditionally; on Windows the MATSim controler then clears the run
     * directory while hagrid.log is open inside it, and the run dies before iteration 0
     * (the reason logging/log4j2_runlocal.xml exists). With the explicit value kept, a
     * {@code -Dhagrid.log.dir} outside the run directory is enough. Logging destination only.
     */
    static void pointLogDirAt(Path logDir) {
        String current = System.getProperty(LOG_DIR_PROPERTY);
        if (current != null && !current.equals(ownLogDir)) {
            log().info("hagrid.log.dir set explicitly ({}) - kept, not repointed into the run directory",
                    current);
            return;
        }
        try {
            Files.createDirectories(logDir);
        } catch (IOException e) {
            log().warn("Could not create run log directory {}: {}", logDir, e.toString());
        }
        setOwnLogDir(logDir);
    }

    /**
     * Runs a single HAGRID MATSim simulation (the freight / Hannover path; the DRT and LMD branches of
     * the Lausitz study moved with it to {@link #LAUSITZ_REPO_URL}).
     */
    public static void runSimulation(HAGRIDSimulationConfig cfg) throws Exception {
        // Warns on output paths too long for Windows tools without long-path support, before any work.
        OutputPathGuard.enforce(cfg);

        Instant t0 = Instant.now();

        pointLogDirAt(cfg.getOutputDirectory().resolve("logs"));

        log().info("─── Simulation '{}' ───", cfg.getRunId());

        // Load freight zones
        Collection<SimpleFeature> zones =
                GeoFileReader.getAllFeatures(cfg.getFreightZonePath().toString());
        log().info("Freight zones: {} features", zones.size());

        // Build scenario
        Scenario scenario = HAGRIDScenarioBuilder.build(cfg, zones);

        // Setup MATSim
        Controler controler = new Controler(scenario);
        controler.addOverridingModule(new CarrierModule());
        controler.addOverridingModule(new HAGRIDSimulationModule(
                scenario, true,
                cfg.getMaxIterations(), cfg.getJspritIterations(),
                cfg.isZoneBasedCachingEnabled(),
                cfg.getZoneBasedCachingThresholdMeters(),
                cfg.getUTurnPenaltyCost()));

        // Run
        log().info("Output: {}", cfg.getOutputDirectoryAsString());
        controler.run();

        logDuration("Simulation '" + cfg.getRunId() + "'", t0);
        writeRunMetadataSafely(cfg, t0);

        // GC hint between scenarios
        System.gc();
        try { Thread.sleep(5000); } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * Writes {@code run_metadata.json} for a completed run, never throwing: a bug in the
     * metadata writer must not kill a multi-hour MATSim run. Catches {@code Exception} (not just
     * {@code IOException}) so that any future unchecked failure inside {@code RunMetadataWriter}
     * is swallowed the same way.
     */
    private static void writeRunMetadataSafely(HAGRIDSimulationConfig cfg, Instant startedAt) {
        try {
            RunMetadataWriter.write(cfg, cfg.getOutputDirectory(),
                    LocalDateTime.ofInstant(startedAt, java.time.ZoneId.systemDefault()));
            log().info("run_metadata.json written to {}", cfg.getOutputDirectory());
        } catch (Exception e) {
            log().warn("Could not write run_metadata.json (analysis falls back to dir-name parsing)", e);
        }
    }

    // ====================================================================
    // Dashboard generation (reuses HAGRIDAnalysisRunner logic)
    // ====================================================================

    /**
     * Generates the analysis dashboard for a completed simulation run.
     * Reads events, carriers, network from MATSim output → produces HTML.
     */
    public static void generateDashboard(HAGRIDSimulationConfig cfg) throws Exception {
        Instant t0 = Instant.now();
        HagridPaths paths = new HagridPaths();
        paths.initializeRun(cfg.getRunId());

        Path matsimDir = paths.matsimRunDir(cfg.getMaxIterations(), cfg.getJspritIterations());
        log().info("─── Dashboard for '{}' ───", cfg.getRunId());

        String prefix = cfg.getRunId();
        Path eventsFile  = matsimDir.resolve(prefix + ".output_events.xml.gz");
        Path carriersFile = matsimDir.resolve(prefix + ".output_carriers.xml.gz");
        Path networkFile  = matsimDir.resolve(prefix + ".output_network.xml.gz");

        List<String> missing = new ArrayList<>();
        if (!Files.exists(eventsFile))   missing.add("events: " + eventsFile);
        if (!Files.exists(carriersFile)) missing.add("carriers: " + carriersFile);
        if (!Files.exists(networkFile))  missing.add("network: " + networkFile);
        if (!missing.isEmpty()) {
            throw new IllegalStateException("Missing output files:\n  " + String.join("\n  ", missing));
        }

        // Network
        Network network = NetworkUtils.createNetwork();
        new MatsimNetworkReader(network).readFile(networkFile.toAbsolutePath().toString());
        log().info("Network: {} nodes, {} links", network.getNodes().size(), network.getLinks().size());

        // Events
        FreightEventHandler handler = new FreightEventHandler();
        EventsManager em = EventsUtils.createEventsManager();
        em.addHandler(handler);
        new MatsimEventsReader(em).readFile(eventsFile.toAbsolutePath().toString());
        log().info("Events: {} processed, {} vehicles", handler.getTotalEventsProcessed(),
                handler.getVehicleTours().size());

        // Carriers
        List<ParsedCarrier> carriers = CarrierXmlParser.parse(carriersFile);
        log().info("Carriers: {} total", carriers.size());

        // Vehicle types
        Path vtFile = matsimDir.resolve(prefix + ".output_carriersVehicleTypes.xml.gz");
        Map<String, Double> caps  = Files.exists(vtFile) ? CarrierXmlParser.parseVehicleTypes(vtFile) : Map.of();
        Map<String, Double> fixes = Files.exists(vtFile) ? CarrierXmlParser.parseVehicleTypeFixedCosts(vtFile) : Map.of();
        Map<String, Double> cpkm  = Files.exists(vtFile) ? CarrierXmlParser.parseVehicleTypeCostsPerKm(vtFile) : Map.of();

        // Generate
        String dashRunId = prefix + "_iter" + cfg.getMaxIterations() + "_jsprit" + cfg.getJspritIterations();
        Path outDir = matsimDir.resolve("analysis");
        DashboardGenerator gen = new DashboardGenerator(dashRunId, network, handler, carriers, caps, fixes, cpkm, outDir)
                .setLowUtilThreshold(0.05);
        Path html = gen.generate();

        logDuration("Dashboard '" + html.getFileName() + "'", t0);
    }

    // ====================================================================
    // Help / usage
    // ====================================================================

    public static boolean isHelpRequested(String[] args) {
        if (args.length == 0) return true;
        for (String a : args) {
            String s = a.trim().toLowerCase(Locale.ROOT);
            if (s.equals("help") || s.equals("--help") || s.equals("-h")) return true;
        }
        return false;
    }

    public static void printUsage() {
        log().info(usageText());
    }

    /**
     * The help text. Lists every key in {@link #KNOWN_KEYS} with the default
     * {@link #parseScenario} applies; a key added there must be added here as well.
     */
    static String usageText() {
        return """
            Usage:
              java hagrid.core.simulation.HAGRIDSimulationRunner <scenario> [<scenario> ...]

            Each <scenario> is comma-separated key=value:
              concept        (required) scenario concept name
              date           (required) yyyy-MM-dd
              tag            version tag appended to run ID (optional, e.g. V1)
              maxIter        MATSim iterations (default 150; must be positive)
              jspritIter     jsprit iterations (default 100)
              zoneCaching    legacy flag, routing always uses exact link pairs
              zoneThreshold  legacy distance in metres, ignored for exact routing
              uTurnPenalty   score penalty per U-turn (default 1.0)
              studyArea      HANNOVER (default HANNOVER)
              seed           MATSim global random seed (default 1337; vary for error-band replicates)
              writeDashboard true/false (default false) — generate dashboard after sim
              overwrite      true/false (default false) — allow replacing a COMPLETED run
                             (one with run_metadata.json) in the output directory; a crashed
                             run restarts without it

            Keys are case-sensitive; an unknown key or a key set twice aborts the launch.

            The Lausitz concepts (drt_baseline, drt_shareduse, drt_modular, lmd_baseline) and their
              keys moved to their own repository, %s
              (private repository; last state here: tag lausitz-split); a start string
              with one of them is refused.

            Example (freight):
              concept=basecase,date=2025-05-13,tag=V1,maxIter=150,jspritIter=10000,writeDashboard=true
            """.formatted(LAUSITZ_REPO_URL);
    }

    // ====================================================================
    // Internal helpers
    // ====================================================================

    private static String require(Map<String, String> map, String key) {
        String v = map.get(key);
        if (v == null || v.isBlank()) throw new IllegalArgumentException("Missing required key: " + key);
        return v;
    }

    private static int positiveInt(String s, String name) {
        try {
            int v = Integer.parseInt(s.trim());
            if (v <= 0) throw new IllegalArgumentException(name + " must be positive: " + v);
            return v;
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException("Invalid integer for " + name + ": " + s, ex);
        }
    }

    private static int nonNegInt(String s, String name) {
        try {
            int v = Integer.parseInt(s.trim());
            if (v < 0) throw new IllegalArgumentException(name + " must be >= 0: " + v);
            return v;
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException("Invalid integer for " + name + ": " + s, ex);
        }
    }

    private static boolean bool(String s, String name) {
        return switch (s.trim().toLowerCase(Locale.ROOT)) {
            case "true", "1", "yes" -> true;
            case "false", "0", "no" -> false;
            default -> throw new IllegalArgumentException("Invalid boolean for " + name + ": " + s);
        };
    }

    public static boolean parseBool(String s) {
        if (s == null) return false;
        return switch (s.trim().toLowerCase(Locale.ROOT)) {
            case "true", "1", "yes" -> true;
            default -> false;
        };
    }

    /**
     * Extracts the {@code writeDashboard} flag from each raw scenario spec.
     *
     * @param args raw CLI arguments (one spec per element)
     * @return boolean array aligned with {@code args}
     */
    public static boolean[] extractDashboardFlags(String[] args) {
        boolean[] flags = new boolean[args.length];
        for (int i = 0; i < args.length; i++) {
            for (String token : args[i].split(",")) {
                String[] kv = token.split("=", 2);
                if (kv.length == 2 && kv[0].trim().equalsIgnoreCase("writeDashboard")) {
                    flags[i] = parseBool(kv[1]);
                    break;
                }
            }
        }
        return flags;
    }

    private static double nonNegDouble(String s, String name) {
        try {
            double v = Double.parseDouble(s.trim());
            if (v < 0) throw new IllegalArgumentException(name + " must be >= 0: " + v);
            return v;
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException("Invalid number for " + name + ": " + s, ex);
        }
    }

    /** Plain long parse (any value allowed — a seed is just a seed). */
    private static long anyLong(String s, String name) {
        try {
            return Long.parseLong(s.trim());
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException("Invalid long for " + name + ": " + s, ex);
        }
    }

    private static void logDuration(String label, Instant start) {
        logDuration(label, Duration.between(start, Instant.now()));
    }

    static void logDuration(String label, Duration d) {
        // log4j only knows {} - the former {:02d} placeholders were printed literally
        log().info("{} completed in {}", label, String.format("%02d:%02d:%02d",
                d.toHours(), d.toMinutesPart(), d.toSecondsPart()));
    }
}
