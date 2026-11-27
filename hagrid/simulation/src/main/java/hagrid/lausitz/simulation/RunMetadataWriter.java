package hagrid.lausitz.simulation;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.concurrent.TimeUnit;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;

import hagrid.core.simulation.HAGRIDSimulationConfig;
import hagrid.core.HagridPaths;
import hagrid.lausitz.drt.DrtConfigComposer;
import hagrid.lausitz.drt.ServiceWindow;
import hagrid.lausitz.freight.JarFingerprint;
import hagrid.lausitz.freight.JspritCacheResult;
import hagrid.lausitz.modular.Modular;

/**
 * Writes a machine-readable {@code run_metadata.json} into the MATSim output
 * directory so downstream analysis (analysis/lausitz/kpi) can bind
 * run_id / study_area / scenario / operation_mode without parsing directory names.
 *
 * <p><b>Scope rule for this file: everything that defines the run but is NOT in the runId.</b>
 * The runId carries concept, date, tag, iteration and jsprit counts; every other knob a sweep
 * moves - {@code chiThreshold}, the seed, {@code openDepots}, and (plan 2026-09-04, Task 6) the
 * whole DRT_MODULAR dispatch block {@code idleThreshold} / {@code maxTourDuration} /
 * {@code maxConcurrentFreight} / {@code freightWindows} / the three budget keys - is otherwise
 * recoverable only by grepping a console log, which is how a comparison in this campaign came to
 * rest on a {@code .bat} that set {@code fleetSize} twice. A run directory must describe itself.
 *
 * <p><b>Field names and types are a published contract</b> read by {@code analysis/lausitz/kpi/run_meta.py}
 * (and through it {@code build_kpis.py}). That reader takes optional fields with {@code .get()},
 * so ADDING keys is safe and old metadata files keep loading; renaming or retyping one is not.
 */
public final class RunMetadataWriter {

    public static final String FILE_NAME = "run_metadata.json";

    private RunMetadataWriter() {
    }

    /** Collects metadata from the run config and writes it into {@code targetDir} (no jsprit preprocessing). */
    public static Path write(HAGRIDSimulationConfig cfg, Path targetDir) throws IOException {
        return write(cfg, targetDir, null);
    }

    /**
     * Collects metadata from the run config and writes it into {@code targetDir}.
     *
     * @param jspritCache what the jsprit result cache did in THIS run, handed over in memory by the
     *                    runner; {@code null} when the run did not call the LMD preprocessing
     *                    (1c, DRT_BASELINE with freight=false, Hannover). Never read from the sidecar
     *                    file, which may be left over from an earlier run with the same run id.
     */
    public static Path write(HAGRIDSimulationConfig cfg, Path targetDir, JspritCacheResult jspritCache)
            throws IOException {
        return write(cfg, targetDir, jspritCache, null, null);
    }

    /**
     * As above, plus the run's own clock.
     *
     * @param startedAt when the run began (remembered by the runner before any work, written here at
     *                  the end); {@code null} = unknown, serialized as JSON null
     * @param simEndS   QSim clock at the end of the last iteration's mobsim ({@link SimEndRecorder});
     *                  {@code null} when no recorder was installed (LMD baseline, Hannover)
     */
    public static Path write(HAGRIDSimulationConfig cfg, Path targetDir, JspritCacheResult jspritCache,
                             LocalDateTime startedAt, Double simEndS) throws IOException {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("run_id", cfg.getRunId());
        m.put("run_dir_name", targetDir.getFileName().toString());
        m.put("scenario", cfg.getConcept().toUpperCase());
        m.put("study_area", cfg.getStudyArea().name().toLowerCase());
        m.put("operation_mode", "conventional"); // 1c/1d thread the autonomy switch through here
        m.put("tag", cfg.getTag() == null ? "" : cfg.getTag());
        m.put("sim_date", cfg.getFormattedDate());
        m.put("matsim_iterations", cfg.getMaxIterations());
        m.put("jsprit_iterations", cfg.getJspritIterations());
        m.put("fleet_size", cfg.isDrtScenario() ? cfg.getFleetSize() : null);
        // drtOff (spec 2026-11-17 section 4.11, Teilplan C task C9): the control run without DRT. Every key that
        // describes the DRT fleet, its optimiser or its fares is null there (`drt` below), so a value never
        // suggests an effect it did not have; fleet_size stays (0 is what the run had).
        m.put("drt_off", cfg.isDrtScenario() ? cfg.isDrtOff() : null);
        boolean drt = cfg.isDrtScenario() && !cfg.isDrtOff();
        m.put("drt_threads", drt ? cfg.getDrtThreads() : null);
        // Model-fidelity switches DRT-02/DRT-03/DRT-04 act on the passenger population of the DRT
        // concepts only (parseScenario rejects them elsewhere); null on any other concept, so a
        // programmatic config can never record "true" for a switch that had no effect. Plus the
        // native reference income the run actually used (null when off or not computed).
        m.put("income_dependent_money", cfg.isDrtScenario() ? cfg.isIncomeDependentMoney() : null);
        m.put("income_reference", cfg.getIncomeReference());
        m.put("ride_congested", cfg.isDrtScenario() ? cfg.isRideCongested() : null);
        m.put("access_egress_native", cfg.isDrtScenario() ? cfg.isAccessEgressNative() : null);
        m.put("pt_bus", cfg.isDrtScenario() ? cfg.isPtBus() : null);
        // Lausitz v2 fares (spec 2026-11-17 section 4.2, KPI-04); the surcharge only where tariff B
        // charged it, so a value never suggests an effect it did not have.
        m.put("drt_fare", drt ? cfg.getDrtFare() : null);
        m.put("drt_fare_b_surcharge_eur",
                drt && cfg.getDrtFare().equals("B") ? cfg.getDrtFareBSurchargeEur() : null);
        m.put("drt_asc_offset", drt ? cfg.getDrtAscOffset() : null);
        m.put("parcel_fare_exempt", drt ? cfg.isParcelFareExempt() : null);
        // passenger stop times (spec 2026-11-17 section 4.4): legacy = 60 s, harmann = 28/18 s
        m.put("pax_stop_times", drt ? cfg.getPaxStopTimes() : null);
        // passenger detour limit (spec 2026-11-17 section 4.12): 0 = off; parcels keep the default set
        m.put("drt_max_detour_alpha", drt ? cfg.getDrtMaxDetourAlpha() : null);
        m.put("drt_max_absolute_detour_s", drt ? cfg.getDrtMaxAbsoluteDetourS() : null);
        // passenger pickup-delay bound: null when off (+Infinity, not valid JSON) or non-DRT
        m.put("drt_max_pickup_delay_s", drt && Double.isFinite(cfg.getDrtMaxPickupDelayS())
                ? cfg.getDrtMaxPickupDelayS() : null);
        // stops (spec 2026-11-17 sections 4.3, 4.7): door (default) / virtual; the passenger router radius
        // only with virtual (with door it is the native maxWalkDistance of today, null here)
        m.put("drt_stops", drt ? cfg.getDrtStops() : null);
        m.put("drt_pax_max_walk_m", drt && Double.isFinite(cfg.getDrtPaxMaxWalkM())
                ? cfg.getDrtPaxMaxWalkM() : null);
        // background traffic (spec 2026-11-17 section 4.10, Teilplan C task C3): the C2 output directory and
        // what the run loaded from it (SHA-256 of the change-event file, bg_version); null when off or non-DRT
        boolean bg = cfg.isDrtScenario() && cfg.isBackgroundTrafficOn();
        m.put("background_traffic", bg
                ? java.nio.file.Path.of(cfg.getBackgroundTraffic()).toAbsolutePath().normalize().toString() : null);
        m.put("background_traffic_nce_sha256", bg ? cfg.getBackgroundTrafficNceSha256() : null);
        m.put("background_traffic_bg_version", bg ? cfg.getBackgroundTrafficBgVersion() : null);
        // QSim freeze links (Teilplan C task C10b): true/false on DRT, null elsewhere; with the switch on the rule the
        // run checked its network against and the number of links the preparation lengthened (null when off)
        m.put("fix_freeze_links", cfg.isDrtScenario() ? cfg.isFixFreezeLinks() : null);
        boolean freeze = cfg.isDrtScenario() && cfg.isFixFreezeLinks();
        m.put("freeze_links_rule", freeze ? cfg.getFreezeLinksRule() : null);
        m.put("freeze_links_patched", freeze ? cfg.getFreezeLinksPatched() : null);
        // Rebalancing zones for depots outside the service area (task B8b): true/false on a DRT run with a fleet,
        // null elsewhere (LMD baseline, Hannover, drtOff)
        m.put("rebalancing_depot_zones", drt ? cfg.isRebalancingDepotZones() : null);
        // Ride-time cap for passengers already in the schedule (task DC): true/false on a DRT run with a fleet, null
        // elsewhere (LMD baseline, Hannover, drtOff)
        m.put("drt_enforce_ride_cap", drt ? cfg.isDrtEnforceRideCap() : null);
        // Detour path search of the DRT insertion search: sparse (default) or native (system property
        // hagrid.drt.nativePathSearch=true); same results, recorded for run-time comparisons. null without a
        // DRT fleet and when written before the run installed its modules
        m.put("drt_path_search", cfg.getDrtPathSearch());
        m.put("drt_with_freight", cfg.isDrtWithFreight());
        // I2/M5: chiThreshold/noParcels define the DRT_SHAREDUSE sweep point but are NOT part
        // of the runId — persisting them here is the only machine-readable binding between a
        // finished run directory and its sweep coordinates (harmless defaults otherwise).
        m.put("chi_threshold", cfg.getChiThreshold());
        m.put("no_parcels", cfg.isNoParcels());
        // 1c chi-gate form and depot loading (spec 2026-11-17 section 4.13 SU-01, SU-03): legs/parallel =
        // the state before the keys; written for every scenario like chi_threshold (defaults elsewhere)
        m.put("chi_gate_form", cfg.getChiGateForm());
        m.put("depot_loading", cfg.getDepotLoading());
        // Submit order of the 1c parcel sub-loads (key parcelSubmitOrder): random = the state before the key;
        // written for every scenario like chi_threshold (default elsewhere)
        m.put("parcel_submit_order", cfg.getParcelSubmitOrder());
        // F3: the MATSim seed is a runner key (error-band replicates differ ONLY in it and
        // the tag) — persisting it lets sweep/error-band assembly bind replicates to seeds.
        m.put("matsim_seed", cfg.getSeed());
        // District-based depot assignment (spec 2026-08-17): openDepots/maxJobsPerDistrict define
        // the INTEGRATED-arm (1c/1d) sweep point but, like chiThreshold above, are NOT part of the
        // runId — persisting them here lets the KPI layer label sweep stages.
        m.put("open_depots", cfg.getOpenDepots().isEmpty() ? "all" : String.join(",", cfg.getOpenDepots()));
        m.put("max_jobs_per_district", cfg.getMaxJobsPerDistrict());
        // DRT_MODULAR dispatch coordinates (plan 2026-09-04, Task 6). Like chiThreshold and
        // openDepots above, NONE of these is part of the runId, so without this block a finished
        // run directory cannot say which sweep point produced it. That gap has already cost time
        // twice in this campaign: the only way to recover an existing run's theta was to grep the
        // console log, and one whole comparison rested on a .bat whose BASE variable set fleetSize
        // twice. Written for every scenario (harmless defaults elsewhere), same as chi_threshold.
        m.put("idle_threshold", cfg.getIdleThreshold());
        m.put("max_tour_duration_s", cfg.getMaxTourDurationSeconds());
        // Tour folding (keys tourFoldCeilingS / tourFoldBudgetS): 0 = the cap above is hard; otherwise the cap
        // above is the target and this the hard ceiling. The budget is read only when folding, so null without.
        m.put("tour_fold_ceiling_s", cfg.getTourFoldCeilingSeconds());
        m.put("tour_fold_budget_s", cfg.getTourFoldCeilingSeconds() > 0 ? cfg.getTourFoldBudgetSeconds() : null);
        m.put("max_concurrent_freight", cfg.getMaxConcurrentFreight());
        // "always_open" rather than "" for an empty window list, mirroring open_depots' "all":
        // an empty string reads as "the writer had nothing", a named default reads as the
        // configuration it actually is.
        m.put("freight_windows", formatWindows(cfg.getFreightWindows()));
        m.put("budget_mode", cfg.getBudgetMode().name().toLowerCase(Locale.ROOT));
        m.put("budget_smoothing", cfg.getBudgetSmoothing());
        m.put("budget_headroom", cfg.getBudgetHeadroom());
        m.put("budget_urgency_lead_s", cfg.getBudgetUrgencyLeadS());
        // 1d candidate and expiry rule (spec 2026-11-17 section 4.8/10, audit MOD-01, Teilplan B task
        // B10): legacy = the state before the key; under v2 chain_ratio_* is core / core bound.
        m.put("modular_dispatch", cfg.getModularDispatch());
        // Where this run's preprocessing artefacts and inputs live (spec 2026-11-03 section 3.2):
        // HAGRID_OUTPUT_ROOT moves only the MATSim tree, so the KPI layer's old sibling lookup
        // (<run_dir>/../../hagrid-output, <run_dir>/../../input) misses under an override root.
        // Absolute and normalized; analysis/lausitz/kpi/run_paths.py reads them first.
        m.put("hagrid_output_dir", cfg.getPreprocessingRunDir().toAbsolutePath().normalize().toString());
        m.put("input_root", cfg.getInputRoot().toAbsolutePath().normalize().toString());
        // jsprit result cache (spec 2026-10-01 section 7): status of THIS run's preprocessing
        m.put("jsprit_cache", jspritCache == null ? "not_applicable" : jspritCache.status().wireName());
        m.put("jsprit_cache_key", jspritCache == null ? null : jspritCache.key());
        m.put("jsprit_cache_source_run", jspritCache == null ? null : jspritCache.sourceRun());
        // Homing timing (spec 2026-11-17 section 4.9, audit DRT-10): the same constants the
        // simulation setup uses (DrtConfigComposer), so the metadata cannot drift from the run.
        // Only DRT runs install the return-to-depot rebalancing; null elsewhere.
        // With the DRT operating window (spec 7.2) the run's window: off = ServiceWindow.OFF (the values
        // above), on = rebuilt from the bounds the runner resolved (null if it never did).
        ServiceWindow.Bounds bounds = drt && cfg.isServiceWindowOn() ? cfg.getServiceWindowBounds() : null;
        ServiceWindow window = !drt ? null
                : !cfg.isServiceWindowOn() ? ServiceWindow.OFF
                : bounds == null ? null
                : ServiceWindow.of(cfg, bounds.maxJourneyBoundS(), bounds.returnReserveS());
        m.put("drt_request_open_s", drt ? cfg.getDrtRequestOpenS() : null);
        m.put("drt_last_pickup_s", drt ? cfg.getDrtLastPickupS() : null);
        m.put("drt_max_journey_bound_s", bounds == null ? null : bounds.maxJourneyBoundS());
        m.put("drt_return_reserve_s", bounds == null ? null : bounds.returnReserveS());
        m.put("homing_start_s", window == null ? null : window.homingStart());
        m.put("service_end_s", window == null ? null : window.vehicleServiceEnd());
        m.put("rebalancing_interval_s", drt ? DrtConfigComposer.REBALANCE_INTERVAL_S : null);
        m.put("sim_end_s", simEndS);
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

    /**
     * Renders dispatch windows as {@code "HH:MM:SS-HH:MM:SS[,...]"}, or {@code "always_open"} for
     * an empty list. Seconds are kept even when they are zero: the windows are parsed from
     * {@code HH:MM} but bounded by the expiry envelope in seconds, and a rendering that silently
     * dropped a non-zero seconds field would misreport the very boundary
     * {@code Modular.parseWindows}' javadoc warns about.
     */
    static String formatWindows(List<Modular.DispatchWindow> windows) {
        if (windows.isEmpty()) {
            return "always_open";
        }
        return windows.stream()
                .map(w -> hhmmss(w.startS()) + "-" + hhmmss(w.endS()))
                .collect(Collectors.joining(","));
    }

    private static String hhmmss(double seconds) {
        long s = Math.round(seconds);
        return String.format(Locale.ROOT, "%02d:%02d:%02d", s / 3600, (s % 3600) / 60, s % 60);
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
