package hagrid.lausitz.simulation;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.TransportMode;
import org.matsim.api.core.v01.network.Link;
import org.matsim.api.core.v01.network.Network;
import org.matsim.core.config.ConfigUtils;
import org.matsim.core.config.groups.QSimConfigGroup;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * Switch {@code fixFreezeLinks} (Teilplan C task C10b, user decision D1 = A, 2026-11-21): lengthens, at network
 * load, every link on which the MATSim 2025.0 QSim inflow accumulator of the kinematic-waves dynamics freezes.
 *
 * <p><b>Mechanism</b> (MATSim 2025.0, {@code org.matsim.core.mobsim.qsim.qnetsimengine.QueueWithBuffer}; checked
 * against the jar on the classpath with javap): with {@code trafficDynamics=kinematicWaves} the link accepts a
 * vehicle from upstream only while {@code accumulatedInflowCap > 0} ({@code isAcceptingFromUpstream}); an
 * entering vehicle subtracts its flow consumption ({@code addFromUpstream}, PCE / flow efficiency); every
 * {@code doSimStep} of the link adds {@code maxInflowUsedInQsim} per step, capped at that value. With
 * {@code usingFastCapacityUpdate=true} the link is active (gets {@code doSimStep}) only while its queue or hole
 * list is non-empty ({@code isActive}; the buffer does not count without lanes). So one vehicle keeps the link
 * active for {@code K} steps (time step {@code dt}): the entry step, the steps until it moves to the buffer after
 * the floored free-speed travel time, and the steps until its hole arrives ({@code length * 3.6 / 15 km/h}, an
 * exit time compared with {@code <}):
 * <pre>  K = floor((L / v_ff) / dt) + floor((L / v_hole) / dt) + 2</pre>
 * Starting from the full accumulator {@code m}, one isolated vehicle leaves {@code min(m - c + K m, m)}. If
 * {@code K m < c} every isolated vehicle lowers the accumulator by {@code c - K m}; once it is {@code <= 0} the
 * link is inactive and never refills, and only the stuck rule ({@code stuckTime}, {@code QNodeImpl}) pushes the
 * next vehicle in - about one vehicle per stuck time, for the rest of the day.
 * {@code m = maxInflowUsedInQsim}: {@code (lanes / cellSize) / (1 / v_hole + 1 / v_ff)} for
 * {@code INFLOW_FROM_FDIAG} (the default; all lanes of the link, not per lane), {@code (1 / cellSize) / (...)} for
 * {@code MAX_CAP_FOR_ONE_LANE}; independent of the flow capacity, so change events do not move it. The cell size
 * is the network's {@code effectiveCellSize}; the hole speed is the MATSim constant
 * {@code QueueWithBuffer.HOLE_SPEED_KM_H = 15} (not a config parameter).
 *
 * <p>The freeze condition is therefore {@code K m < c} with the design vehicle a car ({@code c = 1}, PCE 1, flow
 * efficiency 1, driving at the link's free speed - the shortest {@code K}). This differs from the diagnosis
 * formula {@code m (3 + floor(L/v_ff) + floor(L/v_hole)) <= 1}: that is the condition for ONE vehicle starting
 * from a full accumulator, but the accumulator does not refill while the link is inactive, so the deficit
 * accumulates over vehicles. A 10.42 m/s one-lane link below 4.17 m freezes as well (after the second vehicle),
 * and a 6.25 m/s link of 4.2 m freezes after about 2,000 isolated vehicles (both shown in the QSim by
 * {@code FreezeLinksTest}).
 *
 * <p><b>Patch</b>: each such link gets the smallest length at which the condition fails, plus
 * {@value #MARGIN_M} m, rounded up to 0.01 m. Every other attribute of every link is untouched. Off (the
 * default) nothing here is called.
 */
public final class FreezeLinks {

    private static final Logger LOG = LogManager.getLogger(FreezeLinks.class);

    /** Version of the rule; enters the jsprit cache key, the DRT inputs fingerprint and run_metadata. */
    public static final String VERSION = "fl-1";
    /** The list of patched links, written next to the prepared DRT network and copied into the run output. */
    public static final String CSV_FILE = "freeze_links_patched.csv";
    static final String CSV_HEADER = "link;old_length_m;new_length_m;lanes;freespeed_m_s;max_inflow_veh_per_step;"
            + "active_steps_old;active_steps_new";
    /** Added to the smallest non-freezing length before rounding up to 0.01 m. */
    public static final double MARGIN_M = 0.05;
    /** Flow consumption of the design vehicle: a car (PCE 1, flow efficiency 1, as in the Lausitz vehicle types). */
    public static final double DESIGN_FLOW_CONSUMPTION = 1.0;
    /** Only links allowing this mode are patched (DRT vehicles, buses and cars drive on them). */
    public static final String DESIGN_MODE = TransportMode.car;
    /**
     * {@code QueueWithBuffer.HOLE_SPEED_KM_H} of MATSim 2025.0 (package-private there); {@code MatsimUpgradeGuardTest}
     * fails when MATSim's value differs (final review C10b M4).
     */
    static final double HOLE_SPEED_KM_H = 15.0;
    private static final double MAX_SEARCH_LENGTH_M = 10_000.0;

    private FreezeLinks() {
    }

    /**
     * The QSim settings the condition depends on. {@link #applies()} false = the run does not use the mechanism
     * (not kinematic waves with the fast capacity update and an fdiag inflow); the patch then changes nothing.
     */
    public record Rule(QSimConfigGroup.TrafficDynamics trafficDynamics,
                       QSimConfigGroup.InflowCapacitySetting inflowCapacitySetting,
                       boolean fastCapacityUpdate, double timeStepSize) {

        public static Rule of(QSimConfigGroup q) {
            return new Rule(q.getTrafficDynamics(), q.getInflowCapacitySetting(), q.isUsingFastCapacityUpdate(),
                    q.getTimeStepSize());
        }

        /** Whether the inflow accumulator of {@link FreezeLinks} exists under these settings. */
        public boolean applies() {
            return whyNot() == null;
        }

        /** Null when the rule applies, else why it does not. */
        public String whyNot() {
            if (trafficDynamics != QSimConfigGroup.TrafficDynamics.kinematicWaves) {
                return "trafficDynamics=" + trafficDynamics + " (no inflow accumulator)";
            }
            if (!fastCapacityUpdate) {
                return "usingFastCapacityUpdate=false (the outflow accumulator keeps the link active; not covered)";
            }
            if (inflowCapacitySetting != QSimConfigGroup.InflowCapacitySetting.INFLOW_FROM_FDIAG
                    && inflowCapacitySetting != QSimConfigGroup.InflowCapacitySetting.MAX_CAP_FOR_ONE_LANE) {
                return "inflowCapacitySetting=" + inflowCapacitySetting
                        + " (inflow = flow capacity, which change events move; not covered)";
            }
            return null;
        }

        /** Canonical text of the rule (cache key, fingerprint, run_metadata). */
        public String key() {
            return VERSION + ";trafficDynamics=" + trafficDynamics + ";inflowCapacitySetting=" + inflowCapacitySetting
                    + ";usingFastCapacityUpdate=" + fastCapacityUpdate + ";timeStepSize=" + timeStepSize
                    + ";holeSpeedKmH=" + HOLE_SPEED_KM_H + ";flowConsumption=" + DESIGN_FLOW_CONSUMPTION
                    + ";marginM=" + MARGIN_M + ";applies=" + applies();
        }
    }

    /** The rule of the qsim group of the config file {@code configPath} (the Lausitz base config). */
    public static Rule ruleOfConfig(String configPath) {
        return Rule.of(ConfigUtils.loadConfig(configPath).qsim());
    }

    /**
     * The DRT inputs fingerprint value of the switch: the rule key of {@code configPath}, or
     * {@code VERSION;baseConfig=absent} when the file does not exist (the fingerprint reports instead of failing).
     */
    public static String fingerprintValue(String configPath) {
        return Files.isRegularFile(Path.of(configPath)) ? ruleOfConfig(configPath).key()
                : VERSION + ";baseConfig=absent";
    }

    /** One lengthened link. */
    public record Patched(Id<Link> link, double oldLength, double newLength, double lanes, double freespeed,
                          double maxInflowPerStep, int activeStepsOld, int activeStepsNew) {
    }

    /** What {@link #patch} did. */
    public record Result(Rule rule, List<Patched> patched) {
        public int count() {
            return patched.size();
        }
    }

    // ------------------------------------------------------------------ condition (MATSim arithmetic)

    /** {@code maxInflowUsedInQsim} of {@code QueueWithBuffer.calculateFlowCapacity} (veh per step). */
    static double maxInflowPerStep(double lanes, double freespeed, double cellSize,
                                   QSimConfigGroup.InflowCapacitySetting setting) {
        double l = setting == QSimConfigGroup.InflowCapacitySetting.MAX_CAP_FOR_ONE_LANE ? 1.0 : lanes;
        return (l / cellSize) / (1. / (HOLE_SPEED_KM_H / 3.6) + 1 / freespeed);
    }

    /**
     * Number of {@code doSimStep} calls one vehicle entering an inactive link triggers: the entry step
     * ({@code QNetsimEngine} moves nodes, then links), the steps until it moves to the buffer at
     * {@code entry + dt * floor((L / v) / dt)} ({@code addFromUpstream}, {@code moveQueueToBuffer}), and the steps
     * until its hole ({@code removeVehicleFromQueue}: exit {@code + L * 3.6 / 15}) satisfies {@code exit < now}
     * ({@code processArrivalOfHoles}).
     */
    static int activeSteps(double length, double freespeed, double dt) {
        double linkTravelTime = dt * Math.floor((length / freespeed) / dt);
        int toBuffer = (int) Math.round(linkTravelTime / dt);
        double holeTravelTime = length * 3.6 / HOLE_SPEED_KM_H;
        int k = 1;
        while (!(holeTravelTime < k * dt)) {
            k++;
        }
        return 1 + toBuffer + k;
    }

    /**
     * Replays one isolated vehicle on the accumulator as {@code QueueWithBuffer} does, from the full value:
     * true when it ends below full, i.e. each isolated vehicle leaves a deficit and the link eventually freezes.
     */
    static boolean freezes(double length, double lanes, double freespeed, double cellSize, Rule rule) {
        if (!rule.applies()) {
            return false;
        }
        double m = maxInflowPerStep(lanes, freespeed, cellSize, rule.inflowCapacitySetting());
        double acc = m - DESIGN_FLOW_CONSUMPTION;
        int k = activeSteps(length, freespeed, rule.timeStepSize());
        for (int i = 0; i < k; i++) {
            acc = Math.min(acc + m, m);
        }
        return acc < m;
    }

    /** Whether {@code link} meets the freeze condition under {@code rule}. */
    public static boolean freezes(Link link, double cellSize, Rule rule) {
        return freezes(link.getLength(), link.getNumberOfLanes(), link.getFreespeed(), cellSize, rule);
    }

    /**
     * The smallest length at which the condition fails: the first breakpoint of {@code K} (a multiple of
     * {@code v_ff dt} or of {@code v_hole dt}) at or above {@code fromLength} at which {@code K m >= c}.
     */
    static double minimumLength(double fromLength, double lanes, double freespeed, double cellSize, Rule rule) {
        double m = maxInflowPerStep(lanes, freespeed, cellSize, rule.inflowCapacitySetting());
        double dt = rule.timeStepSize();
        double vh = HOLE_SPEED_KM_H / 3.6;
        int needed = (int) Math.ceil(DESIGN_FLOW_CONSUMPTION / m - 1e-12);
        long j = (long) Math.floor(fromLength / (freespeed * dt));   // travel-time steps at fromLength
        long i = (long) Math.floor(fromLength / (vh * dt));          // hole steps at fromLength
        while (true) {
            double nextTravel = (j + 1) * freespeed * dt;
            double nextHole = (i + 1) * vh * dt;
            double next = Math.min(nextTravel, nextHole);
            if (next > MAX_SEARCH_LENGTH_M) {
                throw new IllegalStateException("no non-freezing length below " + MAX_SEARCH_LENGTH_M + " m (lanes="
                        + lanes + ", freespeed=" + freespeed + ")");
            }
            if (nextTravel <= nextHole) {
                j++;
            }
            if (nextHole <= nextTravel) {
                i++;
            }
            if (j + i + 2 >= needed) {
                return next;
            }
        }
    }

    /** {@link #minimumLength} plus {@value #MARGIN_M} m, rounded up to 0.01 m; checked not to freeze. */
    static double patchedLength(double length, double lanes, double freespeed, double cellSize, Rule rule) {
        double min = minimumLength(length, lanes, freespeed, cellSize, rule);
        double patched = Math.ceil(Math.round((min + MARGIN_M) * 1e6) / 1e4) / 100.0;
        if (freezes(patched, lanes, freespeed, cellSize, rule) || !(patched > length)) {
            throw new IllegalStateException("patched length " + patched + " m still freezes (old " + length
                    + " m, lanes=" + lanes + ", freespeed=" + freespeed + ")");
        }
        return patched;
    }

    // ------------------------------------------------------------------ network

    /**
     * The links of {@code network} that allow the design vehicle's mode ({@value #DESIGN_MODE}) and meet the
     * condition under {@code rule}, by id. Links without car (the native {@code pt} links of the transit
     * vehicles) are never patched: their free speed is calibrated to the schedule (length / scheduled time), so a
     * longer link would delay the transit vehicles instead.
     */
    public static List<Link> frozenLinks(Network network, Rule rule) {
        List<Link> out = new ArrayList<>();
        if (!rule.applies()) {
            return out;
        }
        double cell = network.getEffectiveCellSize();
        for (Link l : network.getLinks().values()) {
            if (l.getAllowedModes().contains(DESIGN_MODE) && freezes(l, cell, rule)) {
                out.add(l);
            }
        }
        out.sort(Comparator.comparing(l -> l.getId().toString()));
        return out;
    }

    /**
     * Lengthens every link of {@code network} that meets the condition under {@code rule} (in place) and logs
     * each. Rule not applicable: INFO, nothing changed. Afterwards no link meets the condition (checked).
     */
    public static Result patch(Network network, Rule rule) {
        if (!rule.applies()) {
            LOG.info("fixFreezeLinks: the qsim config does not use the kinematic-waves inflow accumulator ({}) -"
                    + " no link patched", rule.whyNot());
            return new Result(rule, List.of());
        }
        double cell = network.getEffectiveCellSize();
        List<Patched> patched = new ArrayList<>();
        for (Link l : frozenLinks(network, rule)) {
            double old = l.getLength();
            double neu = patchedLength(old, l.getNumberOfLanes(), l.getFreespeed(), cell, rule);
            Patched p = new Patched(l.getId(), old, neu, l.getNumberOfLanes(), l.getFreespeed(),
                    maxInflowPerStep(l.getNumberOfLanes(), l.getFreespeed(), cell, rule.inflowCapacitySetting()),
                    activeSteps(old, l.getFreespeed(), rule.timeStepSize()),
                    activeSteps(neu, l.getFreespeed(), rule.timeStepSize()));
            l.setLength(neu);
            patched.add(p);
            LOG.info("fixFreezeLinks: link {} length {} -> {} m (lanes {}, freespeed {} m/s)", l.getId(), old, neu,
                    l.getNumberOfLanes(), l.getFreespeed());
        }
        List<Link> left = frozenLinks(network, rule);
        if (!left.isEmpty()) {
            throw new IllegalStateException("fixFreezeLinks: " + left.size() + " links still meet the freeze condition"
                    + " after the patch, e.g. " + left.get(0).getId());
        }
        LOG.info("fixFreezeLinks: {} links lengthened ({})", patched.size(), rule.key());
        return new Result(rule, List.copyOf(patched));
    }

    /** Writes the patched links as {@value #CSV_HEADER} (semicolon, one row per link, sorted by id). */
    public static void writeCsv(Result result, Path out) {
        try {
            if (out.toAbsolutePath().getParent() != null) {
                Files.createDirectories(out.toAbsolutePath().getParent());
            }
            try (Writer w = Files.newBufferedWriter(out, StandardCharsets.UTF_8)) {
                w.write("# " + result.rule().key() + "\n");
                w.write(CSV_HEADER + "\n");
                for (Patched p : result.patched()) {
                    w.write(String.format(Locale.ROOT, "%s;%s;%s;%s;%s;%.6f;%d;%d%n", p.link(), p.oldLength(),
                            p.newLength(), p.lanes(), p.freespeed(), p.maxInflowPerStep(), p.activeStepsOld(),
                            p.activeStepsNew()));
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException("cannot write " + out, e);
        }
    }

    /** Number of data rows of a CSV written by {@link #writeCsv}, or -1 when the file is missing. */
    public static int countRows(Path csv) {
        if (!Files.isRegularFile(csv)) {
            return -1;
        }
        try {
            return (int) Files.readAllLines(csv, StandardCharsets.UTF_8).stream()
                    .filter(s -> !s.isBlank() && !s.startsWith("#") && !s.equals(CSV_HEADER)).count();
        } catch (IOException e) {
            throw new UncheckedIOException("cannot read " + csv, e);
        }
    }
}
