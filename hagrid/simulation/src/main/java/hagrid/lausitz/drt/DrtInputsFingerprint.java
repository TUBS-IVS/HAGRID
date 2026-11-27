package hagrid.lausitz.drt;

import hagrid.core.HagridConfig;
import hagrid.lausitz.freight.ShapefileFamily;
import hagrid.lausitz.shareduse.SharedUse;
import hagrid.core.simulation.HAGRIDSimulationConfig;
import hagrid.lausitz.simulation.NativeIncomeReference;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.TreeSet;

/**
 * Fingerprint of the run-scoped DRT inputs produced by {@link LausitzDrtPreprocessor},
 * written next to them and re-checked before the simulation starts.
 *
 * <p><b>Why.</b> The prepared inputs (drt network, clipped plans, DVRP fleet) are produced by a
 * SEPARATE CLI ({@link PrepareLausitzDrtInputs}) and keyed only by
 * {@code CONCEPT_ddMMyyyy[_tag]} — {@code fleetSize}, the vehicle seat count and
 * {@code noParcels} are NOT part of the path. {@code validateInputFiles()} used to check only
 * that the files EXIST, so a run silently reused inputs prepared for a different fleet size,
 * a different seat count, or with parcels switched off. That is not hypothetical: every fleet
 * file on disk carries {@code capacity="8"}, written before {@link SharedUse#BASE_SEATS} was
 * raised to 10 on 2026-07-20, so a DRT_BASELINE re-run would quietly simulate 8-seaters while
 * the log says otherwise.
 *
 * <p>This class closes that gap by recording, at prepare time, the parameters and the raw-input
 * file identities the artifacts were derived from, and by reporting every drift at validate time
 * so the run aborts with a concrete instruction instead of producing subtly wrong results.
 *
 * <p><b>Format.</b> {@link Properties} rather than JSON: this is a build-artifact fingerprint,
 * not a published schema, and Properties gives exact string round-tripping with zero
 * dependencies (the project has no declared JSON library; {@code RunMetadataWriter} hand-rolls
 * its writer and never needs to read back).
 */
public final class DrtInputsFingerprint {

    /** File name suffix, resolved under the run directory alongside the prepared inputs. */
    public static final String FILE_SUFFIX = "drt_inputs.properties";

    /** Version of the prepared-artifact format/logic; bump on any preprocessing change. */
    static final String ARTIFACT_VERSION = "v2-5";

    private static final String K_ARTIFACT_VERSION = "artifactVersion";
    private static final String K_RUN_ID = "runId";
    private static final String K_CONCEPT = "concept";
    private static final String K_FLEET_SIZE = "fleetSize";
    private static final String K_CAPACITY = "vehicleCapacity";
    private static final String K_NO_PARCELS = "noParcels";
    private static final String K_BASE_SEATS = "sharedUse.BASE_SEATS";
    private static final String K_SEATS = "sharedUse.SEATS";
    private static final String K_PARCEL_SLOTS = "sharedUse.PARCEL_SLOTS";
    private static final String K_OPEN_DEPOTS = "openDepots";
    private static final String K_PARCEL_SUBMIT_ORDER = "parcelSubmitOrder";
    private static final String K_INCOME_REFERENCE = "incomeReference";
    private static final String K_PT_BUS = "ptBus";
    private static final String K_REQUEST_OPEN = "drtRequestOpenS";
    private static final String K_LAST_PICKUP = "drtLastPickupS";
    private static final String K_WINDOW_FORMULA = "serviceWindow.formula";
    private static final String K_BG_VERSION = "backgroundTraffic.bgVersion";
    private static final String K_BG_DAILY_MAX = "backgroundTraffic.dailyMaxSha256";
    private static final String K_BG_JSPRIT_TT = "backgroundTraffic.jspritTtSha256";
    private static final String K_DRT_STOPS = "drtStops";
    private static final String K_DRT_OFF = "drtOff";
    private static final String K_FIX_FREEZE_LINKS = "fixFreezeLinks";
    private static final String K_STOP_GENERATOR = "virtualStops.generator";
    private static final String K_STOP_FILE_HASH = "virtualStops.fileSha256";
    private static final String SOURCE_PREFIX = "source.";
    /** Values computed by the preprocessing from the compared keys; stored, never compared. */
    static final String DERIVED_PREFIX = "derived.";
    private static final String K_DERIVED_JOURNEY_BOUND = DERIVED_PREFIX + "maxJourneyBoundS";
    private static final String K_DERIVED_RETURN_RESERVE = DERIVED_PREFIX + "returnReserveS";
    /**
     * {@code drtPaxMaxWalkM} the coverage report's shares were computed with. Derived, not compared: the radius
     * changes no prepared artifact (stop file, population, network, fleet are independent of it; the run reads
     * it from its own config), and the report's required radius does not depend on it - so one Prepare pass
     * serves every radius (B7 fix round 1, M5).
     */
    private static final String K_DERIVED_COVERAGE_RADIUS = DERIVED_PREFIX + "coverageReport.drtPaxMaxWalkM";

    private DrtInputsFingerprint() {}

    /**
     * The seat count the DVRP fleet is written with. Single source of truth shared by the
     * preprocessor and the validator — deriving it twice would let the guard itself drift
     * away from what it guards.
     */
    public static int expectedCapacity(HAGRIDSimulationConfig cfg) {
        HagridConfig.Scenario scenario = HagridConfig.Scenario.parse(cfg.getConcept());
        return scenario == HagridConfig.Scenario.DRT_SHAREDUSE
                ? SharedUse.SEATS : SharedUse.BASE_SEATS;
    }

    /**
     * Writes the fingerprint for {@code cfg} to {@code out} (parent directories must exist); the DRT
     * operating window must be off ({@link #write(HAGRIDSimulationConfig, Path, ServiceWindow.Bounds)}).
     */
    public static void write(HAGRIDSimulationConfig cfg, Path out) {
        write(cfg, out, null);
    }

    /**
     * Writes the fingerprint plus, with the DRT operating window on, the bound and reserve the fleet's
     * {@code t_1} was computed from ({@value #DERIVED_PREFIX}keys): {@code ServiceWindow.forRun} rebuilds
     * the run's window from them, so the fleet file and the run read one source. Derived values are not
     * compared by {@link #mismatches} - what they are derived from is (version, window keys, formula
     * constants, network/area/depot sources).
     *
     * @param bounds required when the window is on, must be null when it is off
     */
    public static void write(HAGRIDSimulationConfig cfg, Path out, ServiceWindow.Bounds bounds) {
        if (cfg.isServiceWindowOn() != (bounds != null)) {
            throw new IllegalArgumentException("drtLastPickup=" + cfg.getDrtLastPickupS() + " (window "
                    + (cfg.isServiceWindowOn() ? "on" : "off") + ") but service-window bounds "
                    + (bounds == null ? "missing" : "given") + " for the DRT inputs fingerprint");
        }
        Properties p = new Properties();
        expected(cfg).forEach(p::setProperty);
        if (bounds != null) {
            p.setProperty(K_DERIVED_JOURNEY_BOUND, Double.toString(bounds.maxJourneyBoundS()));
            p.setProperty(K_DERIVED_RETURN_RESERVE, Double.toString(bounds.returnReserveS()));
        }
        if (cfg.isVirtualStops()) {
            p.setProperty(K_DERIVED_COVERAGE_RADIUS, Double.toString(cfg.getDrtPaxMaxWalkM()));
        }
        try (Writer w = Files.newBufferedWriter(out, StandardCharsets.UTF_8)) {
            p.store(w, "HAGRID DRT prepared-input fingerprint - regenerate via PrepareLausitzDrtInputs");
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot write DRT inputs fingerprint: " + out, e);
        }
    }

    /** The service-window bound and reserve stored at {@code file}; empty when absent (window off or no file). */
    public static java.util.Optional<ServiceWindow.Bounds> storedBounds(Path file) {
        if (!Files.exists(file)) {
            return java.util.Optional.empty();
        }
        Properties stored = new Properties();
        try (Reader r = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            stored.load(r);
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot read DRT inputs fingerprint: " + file, e);
        }
        String bound = stored.getProperty(K_DERIVED_JOURNEY_BOUND);
        String reserve = stored.getProperty(K_DERIVED_RETURN_RESERVE);
        if (bound == null || reserve == null) {
            return java.util.Optional.empty();
        }
        return java.util.Optional.of(new ServiceWindow.Bounds(Double.parseDouble(bound), Double.parseDouble(reserve)));
    }

    /**
     * Compares the fingerprint stored at {@code file} against what {@code cfg} would produce now.
     *
     * @return human-readable mismatch descriptions; empty when the prepared inputs match the run
     *         configuration. A missing file yields a single entry telling the user to re-prepare.
     */
    public static List<String> mismatches(HAGRIDSimulationConfig cfg, Path file) {
        if (!Files.exists(file)) {
            return List.of("DRT inputs fingerprint missing: " + file.toAbsolutePath()
                    + " — the prepared inputs predate this check. Re-run PrepareLausitzDrtInputs"
                    + " for '" + cfg.getRunId() + "'.");
        }
        Properties stored = new Properties();
        try (Reader r = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            stored.load(r);
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot read DRT inputs fingerprint: " + file, e);
        }

        Map<String, String> now = expected(cfg);
        List<String> out = new ArrayList<>();
        // Union of both key sets: a key that disappeared (raw input no longer consumed) or
        // appeared (new raw input) is drift too, not something to silently skip.
        for (String key : new TreeSet<>(union(now.keySet(), stored.stringPropertyNames()))) {
            if (key.startsWith(DERIVED_PREFIX)) {
                continue;   // computed from what is compared here, read back by ServiceWindow.forRun
            }
            String want = now.get(key);
            String have = stored.getProperty(key);
            if (want == null || !want.equals(have)) {
                out.add("  " + key + ": prepared=" + have + " but run wants=" + want);
            }
        }
        if (!out.isEmpty()) {
            out.add(0, "DRT inputs were prepared with a different configuration ("
                    + file.toAbsolutePath() + "). Re-run PrepareLausitzDrtInputs for '"
                    + cfg.getRunId() + "'. Drift:");
        }
        return out;
    }

    /** The fingerprint {@code cfg} implies right now — parameters plus raw-input identities. */
    private static Map<String, String> expected(HAGRIDSimulationConfig cfg) {
        Map<String, String> m = new LinkedHashMap<>();
        // Bumped by every change to the preprocessing itself; a pre-v2 fingerprint lacks the key
        // and is rejected through the normal drift path ("Re-run PrepareLausitzDrtInputs").
        m.put(K_ARTIFACT_VERSION, ARTIFACT_VERSION);
        m.put(K_RUN_ID, cfg.getRunId());
        m.put(K_CONCEPT, cfg.getConcept().toUpperCase());
        m.put(K_FLEET_SIZE, Integer.toString(cfg.getFleetSize()));
        // C9 (spec 4.11): drtOff prepares no fleet file (fleetSize 0). Only with the switch on, so a DRT fingerprint
        // carries no new key and stays valid; no ARTIFACT_VERSION bump, the artifacts with DRT are unchanged.
        if (cfg.isDrtOff()) {
            m.put(K_DRT_OFF, "true");
        }
        // C10b (fixFreezeLinks): the network, and everything derived from it (fleet depots, window bounds, virtual
        // stops, parcel links), is built from the lengthened links. The rule key (version, qsim settings of the
        // base config, margin) only with the switch on, as drtOff: switch-off fingerprints carry no new key and
        // stay valid, no ARTIFACT_VERSION bump (the artifacts with the switch off are unchanged); an on/off
        // mismatch is drift either way (the key appears or disappears).
        if (cfg.isFixFreezeLinks()) {
            m.put(K_FIX_FREEZE_LINKS,
                    hagrid.lausitz.simulation.FreezeLinks.fingerprintValue(cfg.getLausitzBaseConfig()));
        }
        m.put(K_CAPACITY, Integer.toString(expectedCapacity(cfg)));
        m.put(K_NO_PARCELS, Boolean.toString(cfg.isNoParcels()));
        // PT-01 (ptBus): the transit schedule is filtered with or without bus routes.
        m.put(K_PT_BUS, Boolean.toString(cfg.isPtBus()));
        // B6 (spec 7.2): the operating window is baked into the fleet file (t_0, t_1). With it on, t_1
        // also rests on the formula's constants; a change to any of them needs new bounds.
        m.put(K_REQUEST_OPEN, Double.toString(cfg.getDrtRequestOpenS()));
        m.put(K_LAST_PICKUP, Double.toString(cfg.getDrtLastPickupS()));
        if (cfg.isServiceWindowOn()) {
            m.put(K_WINDOW_FORMULA, "alpha=" + DrtConfigComposer.MAX_TRAVEL_TIME_ALPHA
                    + ";beta=" + DrtConfigComposer.MAX_TRAVEL_TIME_BETA_S
                    + ";tick=" + DrtConfigComposer.REBALANCE_INTERVAL_S
                    + ";stop=" + ReturnReserveCalculator.MAX_RESIDUAL_STOP_S
                    + ";margin=" + ReturnReserveCalculator.MARGIN_S
                    + ";travelTime=" + ReturnReserveCalculator.conservativeFor(cfg.getBackgroundTraffic()).label());
            // C3 (spec 4.10, ruling C2-M3): with backgroundTraffic the bound and reserve rest on the two C2
            // travel-time tables; their content and version are what t_1 was computed from. Window off: no
            // reserve is computed, background traffic changes no prepared artifact, so no key.
            if (hagrid.lausitz.simulation.BackgroundTraffic.isOn(cfg.getBackgroundTraffic())) {
                Path bg = Path.of(cfg.getBackgroundTraffic().trim());
                m.put(K_BG_VERSION, hagrid.lausitz.simulation.BackgroundTraffic.bgVersionOrAbsent(bg));
                m.put(K_BG_DAILY_MAX, sha256(bg.resolve(hagrid.lausitz.simulation.BackgroundTraffic.DAILY_MAX_FILE)));
                m.put(K_BG_JSPRIT_TT, sha256(bg.resolve(hagrid.lausitz.simulation.BackgroundTraffic.JSPRIT_TT_FILE)));
            }
        }
        // B7 (spec 4.3/4.7): drtStops=virtual writes drt-stops.xml + the coverage report, snaps the parcel
        // links by their drop-off node and shifts yard-gate parcel doors. Only with the switch on, so a door
        // fingerprint carries no new key: the stop file's content hash and the generator's parameters (the
        // parcel snap rule included). drtPaxMaxWalkM is a derived entry (write), not compared.
        if (cfg.isVirtualStops()) {
            m.put(K_DRT_STOPS, cfg.getDrtStops());
            m.put(K_STOP_GENERATOR, hagrid.lausitz.drt.stops.VirtualStopGenerator.parameters());
            m.put(K_STOP_FILE_HASH, sha256(Path.of(cfg.getDrtStopsFile())));
        }
        // Seat/slot constants are baked into the artifacts, so a code-side revision (e.g.
        // BASE_SEATS 8 -> 10) must invalidate previously prepared inputs.
        m.put(K_BASE_SEATS, Integer.toString(SharedUse.BASE_SEATS));
        m.put(K_SEATS, Integer.toString(SharedUse.SEATS));
        m.put(K_PARCEL_SLOTS, Integer.toString(SharedUse.PARCEL_SLOTS));

        putSource(m, "networkRaw", cfg.getLausitzNetworkRaw());
        putSource(m, "plansRaw", cfg.getPassengerPlansRaw());
        putSource(m, "serviceAreaShp", cfg.getDrtServiceAreaShapefile());
        putSource(m, "depotCsv", cfg.getLmdDepotCsv());
        putSource(m, "transitScheduleRaw", cfg.getLausitzTransitScheduleRaw());
        putSource(m, "transitVehiclesRaw", cfg.getLausitzTransitVehiclesRaw());
        // DRT-02 (incomeDependentMoney): the native reference income over the unclipped plans.
        // Only with the switch on, so a switch-off fingerprint stays byte-identical to the one
        // before the key existed. Computed fresh here (never from a cache across processes), and
        // recorded on cfg so IncomeDependentMoney.install reuses this value instead of streaming
        // the 100 % file a second time (about half a minute) - validation and install then use
        // the very same number (A19 review carry-over).
        if (cfg.isIncomeDependentMoney()) {
            Path plansRaw = Path.of(cfg.getPassengerPlansRaw());
            if (Files.exists(plansRaw)) {
                double reference = NativeIncomeReference.compute(plansRaw);
                cfg.setIncomeReference(reference);
                m.put(K_INCOME_REFERENCE, Double.toString(reference));
            } else {
                m.put(K_INCOME_REFERENCE, "absent");
            }
        }
        HagridConfig.Scenario scenario = HagridConfig.Scenario.parse(cfg.getConcept());
        // Parcel demand feeds the artifacts on a parcel-injecting Shared-Use run only.
        if (scenario == HagridConfig.Scenario.DRT_SHAREDUSE && !cfg.isNoParcels()) {
            // The parcel agents are built from the districts of the OPEN depots, so the depot
            // choice is baked into the prepared plans as much as the demand is; it was missing
            // here (review 2026-10-02 #3). Sorted, because DeliveryDistrictBuilder.selectOpenDepots
            // filters in depot-CSV order - the order given cannot change the districts.
            TreeSet<String> depots = new TreeSet<>();
            cfg.getOpenDepots().forEach(d -> depots.add(d.trim().toLowerCase(Locale.ROOT)));
            m.put(K_OPEN_DEPOTS, depots.isEmpty() ? "all" : String.join(",", depots));
            // parcelSubmitOrder (user decision 2026-11-27) sets the submit times in the prepared plans. Only
            // sweep is recorded: with random the prepared plans are the ones before the key, so their
            // fingerprints carry no new key and stay valid (no ARTIFACT_VERSION bump); a sweep/random mix of
            // artifacts and run is a mismatch in either direction.
            if (!cfg.getParcelSubmitOrder().equals(
                    hagrid.lausitz.shareduse.ParcelAgentGenerator.SubmitOrder.RANDOM.key())) {
                m.put(K_PARCEL_SUBMIT_ORDER, cfg.getParcelSubmitOrder());
            }
        }
        // The LMD demand is hashed wherever the preprocessing actually consumes it (audit RUN-03):
        // 1c when parcels are injected, 1d always (its offline jsprit preprocessing runs
        // regardless of noParcels), the baseline only with freight.
        boolean consumesDemand = switch (scenario) {
            case DRT_SHAREDUSE -> !cfg.isNoParcels();
            case DRT_MODULAR -> true;
            default -> cfg.isDrtWithFreight();
        };
        if (consumesDemand) {
            putShapefile(m, "lmdDemandShp", cfg.getLmdDemandShapefile());
        }
        return m;
    }

    /**
     * Records the CONTENT of a whole shapefile family ({@link ShapefileFamily}): the parcel counts
     * are in the {@code .dbf}, which {@code size:lastModified} of the {@code .shp} never saw
     * (review 2026-10-02 #4). Hashing is affordable here, unlike for the multi-hundred-MB raw
     * inputs {@link #putSource} handles: the demand shapefile is a few MB.
     */
    private static void putShapefile(Map<String, String> m, String label, String path) {
        Path p = Path.of(path);
        String value;
        try {
            value = Files.exists(p) ? ShapefileFamily.hash(p) : "absent";
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot hash DRT raw shapefile " + p, e);
        }
        m.put(SOURCE_PREFIX + label, value);
    }

    /**
     * Records {@code size:lastModified} for a raw input. Content hashing would be stronger but
     * these are multi-hundred-MB gzipped files read on every validate; size+mtime catches the
     * realistic case (an input was re-staged) without adding minutes to startup.
     */
    private static void putSource(Map<String, String> m, String label, String path) {
        Path p = Path.of(path);
        String value;
        try {
            value = Files.exists(p)
                    ? Files.size(p) + ":" + Files.getLastModifiedTime(p).toMillis()
                    : "absent";
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot stat DRT raw input " + p, e);
        }
        m.put(SOURCE_PREFIX + label, value);
    }

    /** SHA-256 of a prepared artifact's content, or {@code absent}. */
    private static String sha256(Path p) {
        if (!Files.exists(p)) {
            return "absent";
        }
        try {
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-256");
            return java.util.HexFormat.of().formatHex(md.digest(Files.readAllBytes(p)));
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot hash DRT prepared artifact " + p, e);
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static TreeSet<String> union(Iterable<String> a, Iterable<String> b) {
        TreeSet<String> all = new TreeSet<>();
        a.forEach(all::add);
        b.forEach(all::add);
        return all;
    }
}
