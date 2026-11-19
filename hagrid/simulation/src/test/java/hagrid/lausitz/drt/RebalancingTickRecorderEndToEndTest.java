package hagrid.lausitz.drt;

import hagrid.lausitz.drt.fare.DrtFareSettings;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.matsim.api.core.v01.Coord;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.Scenario;
import org.matsim.api.core.v01.TransportMode;
import org.matsim.api.core.v01.network.Link;
import org.matsim.api.core.v01.network.Network;
import org.matsim.api.core.v01.network.NetworkFactory;
import org.matsim.api.core.v01.network.Node;
import org.matsim.api.core.v01.population.Activity;
import org.matsim.api.core.v01.population.Leg;
import org.matsim.api.core.v01.population.Person;
import org.matsim.api.core.v01.population.Plan;
import org.matsim.api.core.v01.population.PopulationFactory;
import org.matsim.contrib.drt.routing.DrtRoute;
import org.matsim.contrib.drt.routing.DrtRouteFactory;
import org.matsim.contrib.drt.run.DrtConfigGroup;
import org.matsim.contrib.drt.run.MultiModeDrtConfigGroup;
import org.matsim.core.config.Config;
import org.matsim.core.config.ConfigUtils;
import org.matsim.core.config.groups.ReplanningConfigGroup;
import org.matsim.core.config.groups.ScoringConfigGroup;
import org.matsim.core.controler.Controler;
import org.matsim.core.controler.OutputDirectoryHierarchy;
import org.matsim.core.network.NetworkUtils;
import org.matsim.core.network.io.NetworkWriter;
import org.matsim.core.router.TripStructureUtils;
import org.matsim.core.scenario.ScenarioUtils;
import org.matsim.testcases.MatsimTestUtils;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.zip.GZIPInputStream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link RebalancingTickRecorder} in a real QSim (task B8): it changes no decision and it reports the
 * decisions that were taken.
 *
 * <p>Mini network on one row of three 2 km rebalancing cells (zone ids {@code 0}, {@code 1}, {@code 2}):
 * depot link {@code dep} (S -> A, cell 0), {@code ab}/{@code ba} 2.5 km to B (cell 1), {@code bc}/{@code cb}
 * to C and the stub {@code cd}/{@code dc} (cell 2). Two vehicles start at the depot. Three passengers
 * depart from {@code cd} at 08:20, 08:23 and 08:26 to {@code ab}, so the vehicles end the day in cell 1.
 * <ul>
 *   <li>iteration 0: no previous demand, every daytime target 0, no daytime relocation; the 22:30
 *       return tick (window off) pulls both vehicles to the depot cell (target = depot capacity 2);</li>
 *   <li>iteration 1: the 08:00 tick sees iteration 0's three departures in cell 2 in the bin
 *       08:00-08:30 (PreviousIterationDemand) and MinCostFlow sends both idle vehicles there.</li>
 * </ul>
 * With the window on, {@link DepotHomingStrategy} sends the vehicles to their depot link from 23:00.
 *
 * <p>Identity: the run with the recorder and the run without it (the binding exactly as before task B8:
 * window off, no strategy rebinding at all - the native MinCostFlow) write byte-identical events in every
 * iteration and the same output files apart from the new {@value RebalancingTickRecorder#FILE_NAME}.
 */
@DisplayName("Rebalancing tick recorder: decisions unchanged, targets and relocations recorded")
class RebalancingTickRecorderEndToEndTest {

    @RegisterExtension
    public MatsimTestUtils utils = new MatsimTestUtils();

    private static final double TICK_0800 = 8 * 3600.0;
    private static final double TICK_2230 = 81000.0;

    @Test
    @DisplayName("window off, real MinCostFlow: events byte-identical with and without recorder; ticks file is the only new output")
    void windowOffIdentity() throws Exception {
        Path base = Path.of(utils.getOutputDirectory());
        Path with = run(base.resolve("with"), false, true);
        Path without = run(base.resolve("without"), false, false);
        assertIdentical(with, without);

        List<Relocate> it1 = relocations(with, 1);
        assertThat(it1).as("positive control: the daytime MinCostFlow tick relocates in iteration 1")
                .anyMatch(r -> r.start >= TICK_0800 && r.start < TICK_0800 + 1800);
        assertThat(relocations(with, 0)).as("positive control: the 22:30 return tick relocates in iteration 0")
                .anyMatch(r -> r.start >= TICK_2230 && r.start < TICK_2230 + 1800);
    }

    @Test
    @DisplayName("window on, DepotHomingStrategy: events byte-identical with and without recorder; homing in the ticks file")
    void windowOnIdentity() throws Exception {
        Path base = Path.of(utils.getOutputDirectory());
        Path with = run(base.resolve("with"), true, true);
        Path without = run(base.resolve("without"), true, false);
        assertIdentical(with, without);
        assertThat(relocations(with, 1)).as("positive control: homing relocations after 23:00")
                .anyMatch(r -> r.start >= ServiceWindow.V2_LAST_PICKUP_S && r.to.equals("dep"));
    }

    @Test
    @DisplayName("ticks file: raw and scaled target, eligible supply and relocations of the 08:00 tick in iteration 1")
    void ticksFileContent() throws Exception {
        Path out = run(Path.of(utils.getOutputDirectory()), false, true);
        List<String> lines = Files.readAllLines(ticksFile(out, 1));
        assertThat(lines.get(0)).isEqualTo(RebalancingTickRecorder.HEADER);
        assertThat(RebalancingTickRecorder.HEADER).isEqualTo(
                "row;time;zone;raw_target;scaled_target;idle;rebalancable;soon_idle;surplus;"
                        + "vehicle;from_link;from_zone;to_link;to_zone");
        // one TICK row per rebalancing tick: every 1800 s from 0 to 24:00 (the QSim ends with the fleet's
        // service end 86400 once every passenger has arrived)
        assertThat(lines.stream().filter(l -> l.startsWith("TICK;")).count()).isEqualTo(24 * 2 + 1);
        // 23:00 on (window off): minServiceTime 3600 s excludes every vehicle, MinCostFlow does not ask
        assertThat(lines).contains("TICK;82800;;;;2;;;;;;;;");
        // 08:00: both vehicles idle at the depot (cell 0), target 3 in cell 2 (iteration 0's departures)
        assertThat(lines).contains("TICK;28800;;;;2;2;0;;;;;;");
        assertThat(lines).contains("ZONE;28800;0;0;0;2;2;0;2;;;;;");
        assertThat(lines).contains("ZONE;28800;2;3;3;0;0;0;-3;;;;;");
        List<String> reloc0800 = lines.stream().filter(l -> l.startsWith("RELOCATION;28800;")).toList();
        assertThat(reloc0800).hasSize(2).allMatch(l -> l.contains(";dep;0;") && l.endsWith(";2"));
        // the RELOCATION rows are the RELOCATE tasks of the events (vehicle, from, to, tick)
        assertRowsMatchEvents(lines, relocations(out, 1));
        // 22:30 (window off): the depot cell asks for its capacity, 2 -> raw 2, scaled 2
        assertThat(lines).anyMatch(l -> l.startsWith("ZONE;81000;0;2;2;"));
    }

    @Test
    @DisplayName("ticks file with the window on: homing ticks carry no target (empty), the relocations go to the depot link")
    void ticksFileHoming() throws Exception {
        Path out = run(Path.of(utils.getOutputDirectory()), true, true);
        List<String> lines = Files.readAllLines(ticksFile(out, 1));
        assertRowsMatchEvents(lines, relocations(out, 1));
        List<String> homing = lines.stream().filter(l -> l.startsWith("RELOCATION;"))
                .filter(l -> Double.parseDouble(l.split(";", -1)[1]) >= ServiceWindow.V2_LAST_PICKUP_S).toList();
        assertThat(homing).as("homing relocations recorded").isNotEmpty()
                .allMatch(l -> l.split(";", -1)[12].equals("dep"));
        String tick = lines.stream().filter(l -> l.startsWith("TICK;82800;")).findFirst().orElseThrow();
        assertThat(tick.split(";", -1)[6]).as("23:00: MinCostFlow not asked, rebalancable empty").isEmpty();
        assertThat(lines).noneMatch(l -> l.startsWith("ZONE;82800;") && !l.split(";", -1)[3].isEmpty());
    }

    // ------------------------------------------------------------------ assertions

    private static void assertIdentical(Path with, Path without) throws IOException {
        for (int it = 0; it <= 1; it++) {
            assertThat(relocations(with, it)).as("iteration %d relocations (vehicle, start, from, to)", it)
                    .isEqualTo(relocations(without, it));
            assertThat(gunzip(events(with, it))).as("iteration %d events byte-identical", it)
                    .isEqualTo(gunzip(events(without, it)));
        }
        Set<String> filesWith = outputFiles(with);
        Set<String> filesWithout = outputFiles(without);
        Set<String> added = new TreeSet<>(filesWith);
        added.removeAll(filesWithout);
        assertThat(filesWith).as("nothing removed").containsAll(filesWithout);
        assertThat(added).as("the only new output").containsExactlyInAnyOrder(
                "ITERS/it.0/0." + RebalancingTickRecorder.FILE_NAME,
                "ITERS/it.1/1." + RebalancingTickRecorder.FILE_NAME);
        assertThat(ticksFile(without, 0)).doesNotExist();
    }

    private static void assertRowsMatchEvents(List<String> lines, List<Relocate> events) {
        List<String> fromRows = new ArrayList<>();
        for (String l : lines) {
            String[] f = l.split(";", -1);
            if (f[0].equals("RELOCATION") && !f[10].equals(f[12])) {
                fromRows.add(f[9] + "|" + f[10] + "|" + f[12] + "|" + (long) Double.parseDouble(f[1]));
            }
        }
        List<String> fromEvents = events.stream()
                .map(r -> r.vehicle + "|" + r.from + "|" + r.to + "|" + (long) (Math.floor(r.start / 1800) * 1800))
                .toList();
        assertThat(fromRows).as("RELOCATION rows = RELOCATE tasks of the events").isNotEmpty()
                .containsExactlyInAnyOrderElementsOf(fromEvents);
    }

    // ------------------------------------------------------------------ output readers

    record Relocate(String vehicle, double start, String from, String to) {
    }

    private static final Pattern TIME = Pattern.compile("time=\"([^\"]+)\"");
    private static final Pattern TYPE = Pattern.compile("type=\"([^\"]+)\"");
    private static final Pattern VEH = Pattern.compile("dvrpVehicle=\"([^\"]+)\"");
    private static final Pattern TASK = Pattern.compile("taskType=\"([^\"]+)\"");
    private static final Pattern IDX = Pattern.compile("taskIndex=\"([^\"]+)\"");
    private static final Pattern LINK = Pattern.compile(" link=\"([^\"]+)\"");

    /** RELOCATE tasks of one iteration: vehicle, start, start link (from), end link (to). */
    static List<Relocate> relocations(Path out, int iteration) throws IOException {
        Map<String, String[]> open = new HashMap<>();
        List<Relocate> result = new ArrayList<>();
        for (String line : gunzip(events(out, iteration)).split("\n")) {
            String type = group(TYPE, line);
            if (!"RELOCATE".equals(group(TASK, line))) {
                continue;
            }
            String key = group(VEH, line) + "#" + group(IDX, line);
            if ("dvrpTaskStarted".equals(type)) {
                open.put(key, new String[]{group(TIME, line), group(LINK, line)});
            } else if ("dvrpTaskEnded".equals(type)) {
                String[] s = open.remove(key);
                result.add(new Relocate(group(VEH, line), Double.parseDouble(s[0]), s[1], group(LINK, line)));
            }
        }
        return result;
    }

    private static String group(Pattern p, String line) {
        Matcher m = p.matcher(line);
        return m.find() ? m.group(1) : null;
    }

    private static Path events(Path out, int it) {
        return out.resolve("matsim").resolve("ITERS").resolve("it." + it).resolve(it + ".events.xml.gz");
    }

    static Path ticksFile(Path out, int it) {
        return out.resolve("matsim").resolve("ITERS").resolve("it." + it).resolve(it + "." + RebalancingTickRecorder.FILE_NAME);
    }

    private static String gunzip(Path file) throws IOException {
        try (InputStream in = new GZIPInputStream(Files.newInputStream(file))) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static Set<String> outputFiles(Path out) throws IOException {
        Path root = out.resolve("matsim");
        try (var files = Files.walk(root)) {
            return files.filter(Files::isRegularFile)
                    .map(p -> root.relativize(p).toString().replace('\\', '/'))
                    .collect(Collectors.toCollection(TreeSet::new));
        }
    }

    // ------------------------------------------------------------------ scenario

    /**
     * @param record false: the binding as before task B8 (seam {@code recordRebalancingTicks=false})
     * @return the scenario directory (MATSim output under {@code matsim/})
     */
    static Path run(Path dir, boolean windowOn, boolean record) throws Exception {
        Files.createDirectories(dir);
        Network net = row();
        Path netFile = dir.resolve("drt_network.xml.gz");
        new NetworkWriter(net).write(netFile.toString());

        List<Coord> depots = List.of(net.getLinks().get(Id.createLinkId("dep")).getCoord());
        List<Id<Link>> depotLinks = DrtFleetGenerator.depotLinks(net, depots);
        Map<Id<Link>, Id<Link>> own = new java.util.LinkedHashMap<>();
        depotLinks.forEach(l -> own.put(l, l));
        ServiceWindow window = ServiceWindow.OFF;
        if (windowOn) {
            ServiceWindow.Bounds bounds = ReturnReserveCalculator.bounds(net, null, own, ReturnReserveCalculator.freeFlow());
            window = ServiceWindow.of(ServiceWindow.V2_REQUEST_OPEN_S, ServiceWindow.V2_LAST_PICKUP_S,
                    bounds.maxJourneyBoundS(), bounds.returnReserveS());
        }
        Path fleet = dir.resolve("fleet.xml.gz");
        DrtFleetGenerator.writeFromDepots(net, depots, 2, 8, window.requestOpen(), window.vehicleServiceEnd(), fleet);

        Config config = ConfigUtils.createConfig();
        config.global().setCoordinateSystem("EPSG:25832");
        config.global().setRandomSeed(1337);
        config.network().setInputFile(netFile.toString());
        config.controller().setOutputDirectory(dir.resolve("matsim").toString());
        config.controller().setLastIteration(1);
        config.controller().setWriteEventsInterval(1);
        config.controller().setOverwriteFileSetting(OutputDirectoryHierarchy.OverwriteFileSetting.deleteDirectoryIfExists);
        config.qsim().setEndTime(30 * 3600.0);
        for (String act : List.of("home", "work")) {
            ScoringConfigGroup.ActivityParams p = new ScoringConfigGroup.ActivityParams(act);
            p.setTypicalDuration(8 * 3600);
            config.scoring().addActivityParams(p);
        }
        ReplanningConfigGroup.StrategySettings keep = new ReplanningConfigGroup.StrategySettings();
        keep.setStrategyName("ChangeExpBeta");
        keep.setWeight(1.0);
        config.replanning().addStrategySettings(keep);
        DrtConfigComposer.composeConfig(config, "UNUSED_for_door2door.shp", fleet.toString(), 1);
        DrtConfigGroup drtCfg = MultiModeDrtConfigGroup.get(config).getModalElements().iterator().next();
        drtCfg.setOperationalScheme(DrtConfigGroup.OperationalScheme.door2door);
        drtCfg.setDrtServiceAreaShapeFile(null);

        Scenario scenario = ScenarioUtils.createScenario(config);
        scenario.getPopulation().getFactory().getRouteFactories().setRouteFactory(DrtRoute.class, new DrtRouteFactory());
        ScenarioUtils.loadScenario(scenario);
        for (int i = 0; i < 3; i++) {
            addPassenger(scenario, "p" + i, 8 * 3600 + 20 * 60 + i * 180.0);
        }

        Controler controler = new Controler(scenario);
        DrtConfigComposer.installModules(controler, depots, window.homingStart(), 2.0,
                DrtConfigComposer.DEMAND_ESTIMATION_PERIOD_S, DrtFareSettings.NATIVE, window, record);
        DrtConfigComposer.installServiceWindow(config, controler::addOverridingModule, window);
        controler.run();
        return dir;
    }

    private static void addPassenger(Scenario scenario, String id, double departure) {
        PopulationFactory pf = scenario.getPopulation().getFactory();
        Person p = pf.createPerson(Id.createPersonId(id));
        Plan plan = pf.createPlan();
        Activity home = pf.createActivityFromLinkId("home", Id.createLinkId("cd"));
        home.setEndTime(departure);
        plan.addActivity(home);
        Leg leg = pf.createLeg(TransportMode.drt);
        TripStructureUtils.setRoutingMode(leg, TransportMode.drt);
        plan.addLeg(leg);
        plan.addActivity(pf.createActivityFromLinkId("work", Id.createLinkId("ab")));
        p.addPlan(plan);
        p.setSelectedPlan(plan);
        scenario.getPopulation().addPerson(p);
    }

    /** S(-100) - A(0) - B(2500) - C(5000) - D(5100) on y=0: bounds -100..5100 -> three 2 km cells. */
    private static Network row() {
        Network n = NetworkUtils.createNetwork();
        NetworkFactory f = n.getFactory();
        Node s = node(n, f, "S", -100);
        Node a = node(n, f, "A", 0);
        Node b = node(n, f, "B", 2500);
        Node c = node(n, f, "C", 5000);
        Node d = node(n, f, "D", 5100);
        link(n, f, "dep", s, a, 100);
        link(n, f, "dep_r", a, s, 100);
        link(n, f, "ab", a, b, 2500);
        link(n, f, "ba", b, a, 2500);
        link(n, f, "bc", b, c, 2500);
        link(n, f, "cb", c, b, 2500);
        link(n, f, "cd", c, d, 100);
        link(n, f, "dc", d, c, 100);
        return n;
    }

    private static Node node(Network n, NetworkFactory f, String id, double x) {
        Node node = f.createNode(Id.createNodeId(id), new Coord(x, 0));
        n.addNode(node);
        return node;
    }

    private static void link(Network n, NetworkFactory f, String id, Node from, Node to, double length) {
        Link l = f.createLink(Id.createLinkId(id), from, to);
        l.setLength(length);
        l.setFreespeed(13.9);
        l.setCapacity(1800);
        l.setNumberOfLanes(1);
        l.setAllowedModes(Set.of(TransportMode.car, TransportMode.drt));
        n.addLink(l);
    }
}
