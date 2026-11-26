package hagrid.lausitz.background;

import com.fasterxml.jackson.databind.ObjectMapper;
import hagrid.lausitz.simulation.BackgroundTraffic;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.Scenario;
import org.matsim.api.core.v01.events.ActivityStartEvent;
import org.matsim.api.core.v01.events.Event;
import org.matsim.api.core.v01.events.LinkEnterEvent;
import org.matsim.api.core.v01.events.LinkLeaveEvent;
import org.matsim.api.core.v01.events.PersonArrivalEvent;
import org.matsim.api.core.v01.events.PersonDepartureEvent;
import org.matsim.api.core.v01.events.PersonStuckEvent;
import org.matsim.api.core.v01.events.VehicleAbortsEvent;
import org.matsim.api.core.v01.events.VehicleEntersTrafficEvent;
import org.matsim.api.core.v01.events.VehicleLeavesTrafficEvent;
import org.matsim.api.core.v01.network.Link;
import org.matsim.api.core.v01.network.Network;
import org.matsim.api.core.v01.population.Activity;
import org.matsim.api.core.v01.population.Leg;
import org.matsim.api.core.v01.population.Person;
import org.matsim.api.core.v01.population.PlanElement;
import org.matsim.api.core.v01.population.Route;
import org.matsim.core.api.experimental.events.EventsManager;
import org.matsim.core.config.Config;
import org.matsim.core.config.ConfigUtils;
import org.matsim.core.config.groups.QSimConfigGroup;
import org.matsim.core.events.EventsUtils;
import org.matsim.core.events.algorithms.EventWriterXML;
import org.matsim.core.events.handler.BasicEventHandler;
import org.matsim.core.mobsim.qsim.QSimBuilder;
import org.matsim.core.population.PersonUtils;
import org.matsim.core.population.routes.NetworkRoute;
import org.matsim.core.scenario.ScenarioUtils;
import org.matsim.core.utils.io.IOUtils;
import org.matsim.core.utils.misc.OptionalTime;
import org.matsim.pt.routes.TransitPassengerRoute;
import org.matsim.pt.transitSchedule.api.TransitLine;
import org.matsim.pt.transitSchedule.api.TransitSchedule;
import org.matsim.vehicles.Vehicle;
import org.matsim.vehicles.VehicleUtils;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Teilplan C, task C4 (spec 2026-11-17 section 4.10): validation of the residual-capacity approximation.
 *
 * <p>One mobsim (one iteration, no replanning) on the <b>VSP output network</b> with the frozen selected VSP plans
 * of <b>our residents</b> (routes and departures from {@code output_plans}), the full native transit schedule and
 * the residual capacities of the C2 {@code validation} output as time-variant flow capacities. The traffic physics
 * come from the native VSP config: every parameter of its {@code qsim} module is copied (flow and storage factor,
 * {@code trafficDynamics}, {@code linkDynamics}, {@code vehiclesSource}, end time, ...). The run therefore differs
 * from the VSP run only in that the non-residents are residual capacity instead of vehicles.
 * {@code tools/lausitz/background/compare_validation.py} compares the output with the VSP events.
 *
 * <p>Usage: {@code ResidualCapacityValidation <vsp_network> <vsp_config> <vsp_vehicles> <background_dir>
 * <vsp_output_plans> <residents> <out> [--transitSchedule=<file>] [--transitVehicles=<file>]}. Without the two
 * options and with transit on in the VSP config, the schedule and transit vehicles are the siblings
 * {@code <runId>.output_transitSchedule.xml.gz} / {@code <runId>.output_transitVehicles.xml.gz} of the config.
 *
 * <p>Output in {@code <out>}:
 * <ul>
 *   <li>{@value #LINK_HOUR_FILE}: resident traversals per link and entry hour, the conventions of the C2 extractor
 *       (driver from {@code vehicle enters traffic}, dropped at {@code vehicle leaves traffic} / {@code vehicle
 *       aborts}; complete {@code entered link -> left link} pairs on the same link, binned at the entry hour; bikes
 *       left out). An entry still open at a {@code vehicle aborts} or at the end is a censored traversal
 *       ({@code n_open}, {@code sum_open_tt_s}).</li>
 *   <li>{@value #SUMMARY_FILE}: departures, arrivals, trips (resident {@code actstart} of a non-interaction
 *       activity), stuck agents, vehicle aborts, the copied qsim parameters, input hashes and the plan fingerprint
 *       before and after the mobsim (must be equal).</li>
 *   <li>{@value #EVENTS_FILE}, {@value #PLANS_FILE} (the residents' persons cut from the VSP plans, unedited).</li>
 * </ul>
 * Exit code 2 ({@link InvalidInputException}): a route not valid on the network (list in
 * {@value #INVALID_ROUTES_FILE}), or a resident missing from the VSP plans.
 */
public final class ResidualCapacityValidation {

    private static final Logger LOG = LogManager.getLogger(ResidualCapacityValidation.class);

    public static final String LINK_HOUR_FILE = "resident_link_hour.csv";
    public static final String SUMMARY_FILE = "summary.json";
    public static final String EVENTS_FILE = "output_events.xml.gz";
    public static final String PLANS_FILE = "resident_plans.xml.gz";
    public static final String INVALID_ROUTES_FILE = "invalid_routes.csv";
    /** Shared with {@code compare_validation.py} ({@code CV_VERSION}). */
    static final String CV_VERSION = "cv-1";
    static final String LINK_HOUR_HEADER = "link;hour;n;sum_tt_s;n_open;sum_open_tt_s";

    private static final Pattern PERSON_ID = Pattern.compile("<person id=\"([^\"]+)\"");

    private ResidualCapacityValidation() {
    }

    /** All inputs; {@code transitSchedule} / {@code transitVehicles} may be null (siblings of the config). */
    public record Inputs(Path network, Path vspConfig, Path vehicles, Path backgroundDir, Path plans,
                         Path residents, Path out, Path transitSchedule, Path transitVehicles) {
    }

    public record Result(int persons, String plansSha256Before, String plansSha256After,
                         Map<String, Object> counters) {
        public boolean plansUnchanged() {
            return plansSha256Before.equals(plansSha256After);
        }
    }

    /** Invalid routes or residents missing from the plans: nothing is simulated. */
    public static final class InvalidInputException extends RuntimeException {
        InvalidInputException(String msg) {
            super(msg);
        }
    }

    public static void main(String[] args) throws IOException {
        List<String> pos = new ArrayList<>();
        Path schedule = null;
        Path tveh = null;
        for (String a : args) {
            if (a.startsWith("--transitSchedule=")) {
                schedule = Path.of(a.substring("--transitSchedule=".length()));
            } else if (a.startsWith("--transitVehicles=")) {
                tveh = Path.of(a.substring("--transitVehicles=".length()));
            } else {
                pos.add(a);
            }
        }
        if (pos.size() != 7) {
            System.err.println("usage: ResidualCapacityValidation <vsp_network> <vsp_config> <vsp_vehicles> "
                    + "<background_dir> <vsp_output_plans> <residents> <out> [--transitSchedule=<file>] "
                    + "[--transitVehicles=<file>]");
            System.exit(2);
        }
        try {
            run(new Inputs(Path.of(pos.get(0)), Path.of(pos.get(1)), Path.of(pos.get(2)), Path.of(pos.get(3)),
                    Path.of(pos.get(4)), Path.of(pos.get(5)), Path.of(pos.get(6)), schedule, tveh));
        } catch (InvalidInputException e) {
            LOG.error("ResidualCapacityValidation: {}", e.getMessage());
            System.exit(2);
        }
    }

    public static Result run(Inputs in) throws IOException {
        long t0 = System.currentTimeMillis();
        Path out = in.out();
        Files.createDirectories(out);
        for (String f : new String[]{LINK_HOUR_FILE, SUMMARY_FILE, EVENTS_FILE, PLANS_FILE, INVALID_ROUTES_FILE}) {
            Files.deleteIfExists(out.resolve(f));
        }

        // 1. config: the native qsim module, our inputs, the residual capacities
        Config vsp = ConfigUtils.loadConfig(in.vspConfig().toString());
        Config config = ConfigUtils.createConfig();
        Map<String, String> qsim = copyQsim(vsp.qsim(), config.qsim());
        BackgroundTraffic.applyValidation(config, in.backgroundDir());   // flowCapacityFactor == 1, mode validation

        // 2. residents and their persons from the VSP plans
        Set<String> residents = readPersonIds(in.residents());
        Path plans = out.resolve(PLANS_FILE);
        Set<String> found = filterPlans(in.plans(), residents, plans);
        if (found.size() != residents.size()) {
            List<String> missing = residents.stream().filter(r -> !found.contains(r)).sorted().limit(20).toList();
            throw new InvalidInputException((residents.size() - found.size()) + " of " + residents.size()
                    + " residents are not in " + in.plans() + ", e.g. " + missing);
        }
        LOG.info("ResidualCapacityValidation: {} residents cut from {}", found.size(), in.plans());

        config.global().setCoordinateSystem(vsp.global().getCoordinateSystem());   // as the VSP files declare
        config.network().setInputFile(in.network().toAbsolutePath().toString());
        config.plans().setInputFile(plans.toAbsolutePath().toString());
        config.vehicles().setVehiclesFile(in.vehicles().toAbsolutePath().toString());
        Path schedule = null;
        Path transitVehicles = null;
        if (vsp.transit().isUseTransit()) {
            schedule = transitFile(in.transitSchedule(), in.vspConfig(), vsp, "output_transitSchedule.xml.gz");
            transitVehicles = transitFile(in.transitVehicles(), in.vspConfig(), vsp, "output_transitVehicles.xml.gz");
            config.transit().setUseTransit(true);
            config.transit().setUsingTransitInMobsim(vsp.transit().isUsingTransitInMobsim());
            config.transit().setTransitModes(vsp.transit().getTransitModes());
            config.transit().setTransitScheduleFile(schedule.toAbsolutePath().toString());
            config.transit().setVehiclesFile(transitVehicles.toAbsolutePath().toString());
        }
        config.controller().setFirstIteration(0);
        config.controller().setLastIteration(0);   // one iteration, no replanning: the QSim runs once, nothing else
        config.controller().setOutputDirectory(out.toAbsolutePath().toString());

        // 3. scenario; only the selected plans; every route must be valid on the network
        Scenario sc = ScenarioUtils.loadScenario(config);
        for (Person p : sc.getPopulation().getPersons().values()) {
            PersonUtils.removeUnselectedPlans(p);
        }
        List<String> invalid = validate(sc);
        if (!invalid.isEmpty()) {
            Files.write(out.resolve(INVALID_ROUTES_FILE), concat("person;element;mode;problem", invalid),
                    StandardCharsets.UTF_8);
            throw new InvalidInputException(invalid.size() + " invalid plan elements, see "
                    + out.resolve(INVALID_ROUTES_FILE) + "; first: " + invalid.get(0));
        }
        String shaBefore = plansFingerprint(sc);

        // 4. one mobsim
        Set<Id<Person>> residentIds = new HashSet<>();
        sc.getPopulation().getPersons().keySet().forEach(residentIds::add);
        Traversals trav = new Traversals(residentIds, id -> {
            Vehicle v = sc.getVehicles().getVehicles().get(id);
            return v == null ? null : v.getType().getNetworkMode();
        });
        EventsManager events = EventsUtils.createEventsManager();
        EventWriterXML writer = new EventWriterXML(out.resolve(EVENTS_FILE).toString());
        events.addHandler(writer);
        events.addHandler(trav);
        events.initProcessing();
        LOG.info("ResidualCapacityValidation: mobsim with {} residents", residentIds.size());
        new QSimBuilder(config).useDefaults().build(sc, events).run();
        events.finishProcessing();
        writer.closeFile();
        trav.finish();
        String shaAfter = plansFingerprint(sc);

        // 5. outputs
        trav.writeLinkHour(out.resolve(LINK_HOUR_FILE));
        Map<String, Object> s = new LinkedHashMap<>();
        s.put("cv_version", CV_VERSION);
        s.put("tool", "hagrid.lausitz.background.ResidualCapacityValidation");
        s.put("counters", trav.counters());
        s.put("vehicle_enters_traffic_by_mode", new TreeMap<>(trav.entersByMode));
        s.put("traversals_by_entry_hour_all_links", hourKeys(trav.byHour));
        s.put("vehicle_aborts_by_hour", hourKeys(trav.abortsByHour));
        s.put("n_persons", sc.getPopulation().getPersons().size());
        s.put("legs_by_mode", legsByMode(sc));
        s.put("last_iteration", config.controller().getLastIteration());
        s.put("plans_sha256_before", shaBefore);
        s.put("plans_sha256_after", shaAfter);
        s.put("qsim", new TreeMap<>(qsim));
        Map<String, Object> bg = new LinkedHashMap<>();
        bg.put("dir", in.backgroundDir().toAbsolutePath().toString());
        bg.put("nce_sha256", BackgroundTraffic.sha256(in.backgroundDir().resolve(BackgroundTraffic.NCE_FILE)));
        bg.put("manifest_sha256", BackgroundTraffic.sha256(in.backgroundDir().resolve(BackgroundTraffic.MANIFEST_FILE)));
        bg.put("n_change_events", org.matsim.core.network.NetworkUtils.getNetworkChangeEvents(sc.getNetwork()).size());
        s.put("background", bg);
        Map<String, Object> inputs = new LinkedHashMap<>();
        inputs.put("network", fileInfo(in.network()));
        inputs.put("vsp_config", fileInfo(in.vspConfig()));
        inputs.put("vehicles", fileInfo(in.vehicles()));
        inputs.put("plans", fileInfo(in.plans()));
        inputs.put("residents", fileInfo(in.residents()));
        inputs.put("transit_schedule", schedule == null ? null : fileInfo(schedule));
        inputs.put("transit_vehicles", transitVehicles == null ? null : fileInfo(transitVehicles));
        s.put("inputs", inputs);
        s.put("runtime_s", (System.currentTimeMillis() - t0) / 1000.0);
        new ObjectMapper().writerWithDefaultPrettyPrinter().writeValue(out.resolve(SUMMARY_FILE).toFile(), s);
        if (!shaBefore.equals(shaAfter)) {
            throw new IllegalStateException("the mobsim changed the frozen plans (fingerprint " + shaBefore + " -> "
                    + shaAfter + "), see " + out.resolve(SUMMARY_FILE));
        }
        LOG.info("ResidualCapacityValidation: done, {}", trav.counters());
        return new Result(sc.getPopulation().getPersons().size(), shaBefore, shaAfter, trav.counters());
    }

    // ------------------------------------------------------------------ config

    /** Every parameter of the native qsim module, copied and read back (a parameter that does not round-trip fails). */
    static Map<String, String> copyQsim(QSimConfigGroup from, QSimConfigGroup to) {
        Map<String, String> params = new TreeMap<>(from.getParams());
        params.forEach(to::addParam);
        Map<String, String> back = new TreeMap<>(to.getParams());
        if (!back.equals(params)) {
            throw new IllegalStateException("qsim parameters did not copy: native " + params + ", copied " + back);
        }
        return params;
    }

    private static Path transitFile(Path given, Path vspConfig, Config vsp, String suffix) {
        Path p = given != null ? given
                : vspConfig.toAbsolutePath().getParent().resolve(vsp.controller().getRunId() + "." + suffix);
        if (!Files.isRegularFile(p)) {
            throw new InvalidInputException("transit is on in the VSP config, but " + p + " does not exist");
        }
        return p;
    }

    // ------------------------------------------------------------------ residents and plans

    static Set<String> readPersonIds(Path file) throws IOException {
        Set<String> out = new HashSet<>();
        try (BufferedReader r = IOUtils.getBufferedReader(file.toString())) {
            String line;
            while ((line = r.readLine()) != null) {
                Matcher m = PERSON_ID.matcher(line);
                if (m.find()) {
                    out.add(m.group(1));
                }
            }
        }
        if (out.isEmpty()) {
            throw new InvalidInputException("no persons in " + file);
        }
        return out;
    }

    /**
     * Copies the header and the {@code <person>} blocks of the residents from the (2.5 GB) VSP plans, line by
     * line, without parsing the other persons. MATSim writes one tag per line; a person block that is not closed
     * before the next one fails.
     *
     * @return the resident ids found
     */
    static Set<String> filterPlans(Path in, Set<String> residents, Path out) throws IOException {
        Set<String> found = new HashSet<>();
        boolean seenPerson = false;
        boolean inPerson = false;
        boolean keep = false;
        try (BufferedReader r = IOUtils.getBufferedReader(in.toString());
             BufferedWriter w = IOUtils.getBufferedWriter(out.toString())) {
            String line;
            long n = 0;
            while ((line = r.readLine()) != null) {
                if (++n % 100_000_000L == 0) {
                    LOG.info("ResidualCapacityValidation: {} M plan lines read, {} residents found", n / 1_000_000,
                            found.size());
                }
                String t = line.trim();
                if (t.startsWith("<person ")) {
                    if (inPerson) {
                        throw new IllegalStateException(in + ": <person> at line " + n + " inside another person");
                    }
                    Matcher m = PERSON_ID.matcher(t);
                    if (!m.find()) {
                        throw new IllegalStateException(in + ": no person id at line " + n + ": " + t);
                    }
                    seenPerson = true;
                    keep = residents.contains(m.group(1));
                    if (keep && !found.add(m.group(1))) {
                        throw new IllegalStateException(in + ": person " + m.group(1) + " twice");
                    }
                    inPerson = !t.endsWith("/>");
                    if (keep) {
                        w.write(line);
                        w.newLine();
                    }
                    continue;
                }
                if (inPerson) {
                    if (keep) {
                        w.write(line);
                        w.newLine();
                    }
                    if (t.equals("</person>")) {
                        inPerson = false;
                    }
                    continue;
                }
                if (!seenPerson) {
                    w.write(line);
                    w.newLine();
                }
            }
            if (inPerson) {
                throw new IllegalStateException(in + ": file ends inside a person");
            }
            w.write("</population>");
            w.newLine();
        }
        return found;
    }

    /** Every activity on a network link, every leg with a route valid for its mode; the problems as CSV rows. */
    static List<String> validate(Scenario sc) {
        Network net = sc.getNetwork();
        Collection<String> mainModes = sc.getConfig().qsim().getMainModes();
        TransitSchedule schedule = sc.getConfig().transit().isUseTransit() ? sc.getTransitSchedule() : null;
        List<String> bad = new ArrayList<>();
        for (Person p : sc.getPopulation().getPersons().values()) {
            List<PlanElement> pes = p.getSelectedPlan().getPlanElements();
            for (int i = 0; i < pes.size(); i++) {
                String where = p.getId() + ";" + i + ";";
                if (pes.get(i) instanceof Activity a) {
                    if (a.getLinkId() == null || !net.getLinks().containsKey(a.getLinkId())) {
                        bad.add(where + a.getType() + ";activity link " + a.getLinkId() + " not in the network");
                    }
                    continue;
                }
                Leg leg = (Leg) pes.get(i);
                String mode = leg.getMode();
                String at = where + mode + ";";
                Route route = leg.getRoute();
                if (route == null) {
                    bad.add(at + "no route");
                } else if (route instanceof NetworkRoute nr) {
                    checkNetworkRoute(net, nr, mainModes.contains(mode) ? mode : null).forEach(x -> bad.add(at + x));
                    if (mainModes.contains(mode)) {
                        Id<Vehicle> v = nr.getVehicleId() != null ? nr.getVehicleId()
                                : VehicleUtils.getVehicleIds(p).get(mode);
                        if (v == null || !sc.getVehicles().getVehicles().containsKey(v)) {
                            bad.add(at + "vehicle " + v + " not in the vehicles file");
                        }
                    }
                } else if (route instanceof TransitPassengerRoute pr) {
                    if (schedule == null) {
                        bad.add(at + "transit route, but transit is off");
                        continue;
                    }
                    TransitLine line = schedule.getTransitLines().get(pr.getLineId());
                    if (line == null || !line.getRoutes().containsKey(pr.getRouteId())) {
                        bad.add(at + "transit line/route " + pr.getLineId() + "/" + pr.getRouteId()
                                + " not in the schedule");
                    }
                    if (!schedule.getFacilities().containsKey(pr.getAccessStopId())
                            || !schedule.getFacilities().containsKey(pr.getEgressStopId())) {
                        bad.add(at + "transit stop " + pr.getAccessStopId() + " or " + pr.getEgressStopId()
                                + " not in the schedule");
                    }
                } else if (route.getStartLinkId() == null || route.getEndLinkId() == null
                        || !net.getLinks().containsKey(route.getStartLinkId())
                        || !net.getLinks().containsKey(route.getEndLinkId())) {
                    bad.add(at + "start/end link " + route.getStartLinkId() + "/" + route.getEndLinkId()
                            + " not in the network");
                }
            }
        }
        return bad;
    }

    /** Problems of one network route: unknown links, gaps between consecutive links, mode not allowed. */
    static List<String> checkNetworkRoute(Network net, NetworkRoute nr, String mode) {
        List<Id<Link>> seq = new ArrayList<>();
        seq.add(nr.getStartLinkId());
        seq.addAll(nr.getLinkIds());
        if (!(nr.getLinkIds().isEmpty() && nr.getEndLinkId() != null && nr.getEndLinkId().equals(nr.getStartLinkId()))) {
            seq.add(nr.getEndLinkId());
        }
        List<String> bad = new ArrayList<>();
        Link prev = null;
        for (Id<Link> id : seq) {
            Link l = id == null ? null : net.getLinks().get(id);
            if (l == null) {
                bad.add("link " + id + " not in the network");
                prev = null;
                continue;
            }
            if (mode != null && !l.getAllowedModes().contains(mode)) {
                bad.add("link " + id + " does not allow " + mode);
            }
            if (prev != null && !prev.getToNode().getId().equals(l.getFromNode().getId())) {
                bad.add("links " + prev.getId() + " -> " + id + " not connected");
            }
            prev = l;
        }
        return bad;
    }

    /** SHA-256 over the selected plans (activities, legs, routes, vehicles), persons sorted by id. */
    static String plansFingerprint(Scenario sc) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            List<Id<Person>> ids = new ArrayList<>(sc.getPopulation().getPersons().keySet());
            ids.sort(null);
            for (Id<Person> id : ids) {
                Person p = sc.getPopulation().getPersons().get(id);
                StringBuilder b = new StringBuilder("P|").append(id).append('|').append(p.getPlans().size());
                for (PlanElement pe : p.getSelectedPlan().getPlanElements()) {
                    if (pe instanceof Activity a) {
                        b.append("|A|").append(a.getType()).append('|').append(a.getLinkId()).append('|')
                                .append(t(a.getStartTime())).append('|').append(t(a.getEndTime())).append('|')
                                .append(t(a.getMaximumDuration()));
                    } else {
                        Leg l = (Leg) pe;
                        b.append("|L|").append(l.getMode()).append('|').append(t(l.getDepartureTime())).append('|')
                                .append(t(l.getTravelTime()));
                        Route r = l.getRoute();
                        if (r != null) {
                            b.append('|').append(r.getRouteType()).append('|').append(r.getStartLinkId()).append('|')
                                    .append(r.getEndLinkId()).append('|').append(r.getRouteDescription());
                            if (r instanceof NetworkRoute nr) {
                                b.append('|').append(nr.getVehicleId());
                            }
                        }
                    }
                }
                md.update(b.append('\n').toString().getBytes(StandardCharsets.UTF_8));
            }
            return HexFormat.of().formatHex(md.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String t(OptionalTime o) {
        return o.isDefined() ? Double.toString(o.seconds()) : "u";
    }

    private static Map<String, Integer> legsByMode(Scenario sc) {
        Map<String, Integer> out = new TreeMap<>();
        for (Person p : sc.getPopulation().getPersons().values()) {
            for (PlanElement pe : p.getSelectedPlan().getPlanElements()) {
                if (pe instanceof Leg l) {
                    out.merge(l.getMode(), 1, Integer::sum);
                }
            }
        }
        return out;
    }

    private static Map<String, Object> fileInfo(Path p) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("path", p.toAbsolutePath().toString());
        m.put("sha256", BackgroundTraffic.sha256(p));
        return m;
    }

    private static Map<String, Long> hourKeys(Map<Integer, Long> m) {
        Map<String, Long> out = new TreeMap<>();
        m.forEach((h, v) -> out.put(String.format(Locale.ROOT, "%02d", h), v));
        return out;
    }

    private static List<String> concat(String head, List<String> rows) {
        List<String> out = new ArrayList<>(rows.size() + 1);
        out.add(head);
        out.addAll(rows);
        return out;
    }

    // ------------------------------------------------------------------ traversals

    /**
     * Resident traversals per link and entry hour, the same conventions as {@code compare_validation.py aggregate}
     * on the VSP events (and as the C2 extractor): the replay's link-hour table can be cross-checked against the
     * Python aggregate of {@value #EVENTS_FILE}.
     */
    static final class Traversals implements BasicEventHandler {
        private final Set<Id<Person>> residents;
        private final Map<Id<Vehicle>, String> driver = new HashMap<>();
        private final Map<Id<Vehicle>, Object[]> open = new HashMap<>();   // vehicle -> {link, t_enter}
        private final Map<Id<Link>, Map<Integer, double[]>> lh = new HashMap<>();
        final Map<Integer, Long> byHour = new TreeMap<>();
        final Map<Integer, Long> abortsByHour = new TreeMap<>();
        final Map<String, Long> entersByMode = new HashMap<>();
        private long departures;
        private long arrivals;
        private long trips;
        private long stuck;
        private long entersTraffic;
        private long leavesTraffic;
        private long aborts;
        private long censoredAtAbort;
        private long censoredAtEnd;
        private long complete;
        private double lastTime;
        /** Vehicle -> networkMode of its type (null if unknown): the extractor's bike predicate. */
        private final Function<Id<Vehicle>, String> typeMode;

        Traversals(Set<Id<Person>> residents, Function<Id<Vehicle>, String> typeMode) {
            this.residents = residents;
            this.typeMode = typeMode;
        }

        @Override
        public void handleEvent(Event e) {
            lastTime = Math.max(lastTime, e.getTime());
            if (e instanceof LinkEnterEvent le) {
                if (driver.containsKey(le.getVehicleId())) {
                    open.put(le.getVehicleId(), new Object[]{le.getLinkId(), le.getTime()});
                }
            } else if (e instanceof LinkLeaveEvent ll) {
                if (!driver.containsKey(ll.getVehicleId())) {
                    return;
                }
                Object[] o = open.remove(ll.getVehicleId());
                if (o != null && o[0].equals(ll.getLinkId())) {
                    complete++;
                    add(ll.getLinkId(), (double) o[1], ll.getTime() - (double) o[1], false);
                }
            } else if (e instanceof VehicleEntersTrafficEvent ve) {
                // bikes left out as in the extractor: event networkMode OR vehicle type networkMode == bike
                if (!residents.contains(ve.getPersonId()) || "bike".equals(ve.getNetworkMode())
                        || "bike".equals(typeMode.apply(ve.getVehicleId()))) {
                    driver.remove(ve.getVehicleId());
                    open.remove(ve.getVehicleId());
                    return;
                }
                entersTraffic++;
                entersByMode.merge(ve.getNetworkMode(), 1L, Long::sum);
                driver.put(ve.getVehicleId(), ve.getNetworkMode());
                open.remove(ve.getVehicleId());
            } else if (e instanceof VehicleLeavesTrafficEvent vl) {
                if (driver.remove(vl.getVehicleId()) == null) {
                    return;
                }
                leavesTraffic++;
                open.remove(vl.getVehicleId());   // the last link of a trip is entered, not traversed
            } else if (e instanceof VehicleAbortsEvent va) {
                if (driver.remove(va.getVehicleId()) == null) {
                    return;
                }
                aborts++;
                abortsByHour.merge((int) Math.floor(va.getTime() / 3600.0), 1L, Long::sum);
                Object[] o = open.remove(va.getVehicleId());
                if (o != null) {
                    censoredAtAbort++;
                    add((Id<Link>) o[0], (double) o[1], va.getTime() - (double) o[1], true);
                }
            } else if (e instanceof PersonDepartureEvent pd) {
                if (residents.contains(pd.getPersonId())) {
                    departures++;
                }
            } else if (e instanceof PersonArrivalEvent pa) {
                if (residents.contains(pa.getPersonId())) {
                    arrivals++;
                }
            } else if (e instanceof PersonStuckEvent ps) {
                if (residents.contains(ps.getPersonId())) {
                    stuck++;
                }
            } else if (e instanceof ActivityStartEvent as) {
                if (residents.contains(as.getPersonId()) && !as.getActType().endsWith(" interaction")) {
                    trips++;
                }
            }
        }

        @SuppressWarnings("unchecked")
        private void add(Id<Link> link, double tIn, double tt, boolean censored) {
            int h = (int) Math.floor(tIn / 3600.0);
            byHour.merge(h, 1L, Long::sum);
            double[] a = lh.computeIfAbsent(link, k -> new HashMap<>()).computeIfAbsent(h, k -> new double[4]);
            if (censored) {
                a[2]++;
                a[3] += tt;
            } else {
                a[0]++;
                a[1] += tt;
            }
        }

        /** Entries still open at the end are censored at the last event time. */
        void finish() {
            for (Object[] o : open.values()) {
                censoredAtEnd++;
                add((Id<Link>) o[0], (double) o[1], lastTime - (double) o[1], true);
            }
            open.clear();
        }

        Map<String, Object> counters() {
            Map<String, Object> c = new LinkedHashMap<>();
            c.put("departures", departures);
            c.put("arrivals", arrivals);
            c.put("trips", trips);
            c.put("stuck", stuck);
            c.put("vehicle_enters_traffic", entersTraffic);
            c.put("vehicle_leaves_traffic", leavesTraffic);
            c.put("vehicle_aborts", aborts);
            c.put("censored_at_abort", censoredAtAbort);
            c.put("censored_at_end", censoredAtEnd);
            c.put("traversals_complete", complete);
            c.put("last_event_time", lastTime);
            return c;
        }

        void writeLinkHour(Path file) {
            List<Id<Link>> links = new ArrayList<>(lh.keySet());
            links.sort((a, b) -> a.toString().compareTo(b.toString()));
            try (BufferedWriter w = Files.newBufferedWriter(file, StandardCharsets.US_ASCII)) {
                w.write("# CV_VERSION=" + CV_VERSION + "\n" + LINK_HOUR_HEADER + "\n");
                for (Id<Link> l : links) {
                    for (Map.Entry<Integer, double[]> e : new TreeMap<>(lh.get(l)).entrySet()) {
                        double[] a = e.getValue();
                        w.write(String.format(Locale.ROOT, "%s;%d;%d;%.3f;%d;%.3f\n", l, e.getKey(), (long) a[0],
                                a[1], (long) a[2], a[3]));
                    }
                }
            } catch (IOException ex) {
                throw new UncheckedIOException("Cannot write " + file, ex);
            }
        }
    }
}
