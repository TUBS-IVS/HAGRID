package hagrid.lausitz.background;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import hagrid.lausitz.simulation.BackgroundTraffic;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.matsim.api.core.v01.Coord;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.TransportMode;
import org.matsim.api.core.v01.events.LinkEnterEvent;
import org.matsim.api.core.v01.events.LinkLeaveEvent;
import org.matsim.api.core.v01.events.VehicleEntersTrafficEvent;
import org.matsim.api.core.v01.events.VehicleLeavesTrafficEvent;
import org.matsim.api.core.v01.network.Link;
import org.matsim.api.core.v01.network.Network;
import org.matsim.api.core.v01.network.NetworkFactory;
import org.matsim.api.core.v01.network.Node;
import org.matsim.api.core.v01.population.Activity;
import org.matsim.api.core.v01.population.Leg;
import org.matsim.api.core.v01.population.Person;
import org.matsim.api.core.v01.population.Plan;
import org.matsim.api.core.v01.population.Population;
import org.matsim.api.core.v01.population.PopulationFactory;
import org.matsim.core.api.experimental.events.EventsManager;
import org.matsim.core.config.Config;
import org.matsim.core.config.ConfigUtils;
import org.matsim.core.config.ConfigWriter;
import org.matsim.core.config.groups.QSimConfigGroup;
import org.matsim.core.events.EventsUtils;
import org.matsim.core.events.handler.BasicEventHandler;
import org.matsim.core.network.NetworkChangeEvent;
import org.matsim.core.network.NetworkUtils;
import org.matsim.core.network.io.NetworkChangeEventsWriter;
import org.matsim.core.network.io.NetworkWriter;
import org.matsim.core.population.PopulationUtils;
import org.matsim.core.population.routes.NetworkRoute;
import org.matsim.core.population.routes.RouteUtils;
import org.matsim.vehicles.MatsimVehicleWriter;
import org.matsim.vehicles.Vehicle;
import org.matsim.vehicles.VehicleType;
import org.matsim.vehicles.VehicleUtils;
import org.matsim.vehicles.Vehicles;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Task C4 (spec 4.10): the replay of frozen resident plans on the residual capacity of the C2 validation
 * output. Mini scenario: corridor in -> bn -> out, bn has free flow 101 s (1000 m at 10 m/s) and 3600 veh/h;
 * a change event at 07:00 sets bn to 1/60 veh/s.
 */
@DisplayName("ResidualCapacityValidation: frozen resident plans on the residual capacity (Task C4)")
class ResidualCapacityValidationTest {

    private static final double T0 = 8 * 3600.0;

    @Test
    @DisplayName("two residents, same departure, bn at 1/60 veh/s: first 101 s (free flow), second waits for the "
            + "flow capacity; the non-resident is not simulated; plans unchanged")
    void twoResidentsOnTheResidualCapacity(@TempDir Path tmp) throws Exception {
        Fixture fx = new Fixture(tmp);
        fx.write();
        ResidualCapacityValidation.Result res = ResidualCapacityValidation.run(fx.inputs());

        Map<String, long[]> lh = readLinkHour(fx.out.resolve(ResidualCapacityValidation.LINK_HOUR_FILE));
        String[] bnRow = rawRow(fx.out.resolve(ResidualCapacityValidation.LINK_HOUR_FILE), "bn;8;");
        List<Double> tts = new ArrayList<>(bnTravelTimes(fx.out));
        tts.sort(null);
        System.out.println("C4 mini ledger: bn travel times " + tts + ", link-hour row " + String.join(";", bnRow));
        // both traverse bn in hour 8: the first at free flow, the second waits for the flow capacity
        assertThat(bnRow).as("bn, hour 8").isNotNull();
        assertThat(Integer.parseInt(bnRow[2])).isEqualTo(2);
        assertThat(Double.parseDouble(bnRow[3])).isEqualTo(tts.get(0) + tts.get(1));
        assertThat(lh).containsOnlyKeys("bn;8");   // trip start link: no entry; trip end link: no left
        assertThat(tts.get(0)).as("first: free flow floor(1000/10)+1").isEqualTo(101.0);
        // second: entered bn 1 s after the first (in: 1 veh/s) and leaves about one flow interval (60 s at
        // 1/60 veh/s) after it; the exact second follows the QSim step order (measured 159 s = 101 + 59 - 1)
        assertThat(tts.get(1)).as("second: delayed by the residual capacity").isBetween(101.0 + 58.0, 101.0 + 60.0);

        JsonNode s = new ObjectMapper().readTree(fx.out.resolve(ResidualCapacityValidation.SUMMARY_FILE).toFile());
        assertThat(s.path("cv_version").asText()).isEqualTo("cv-1");
        JsonNode c = s.path("counters");
        assertThat(c.path("departures").asInt()).as("residents only: x1 is filtered").isEqualTo(2);
        assertThat(c.path("arrivals").asInt()).isEqualTo(2);
        assertThat(c.path("trips").asInt()).isEqualTo(2);
        assertThat(c.path("stuck").asInt()).isZero();
        assertThat(c.path("vehicle_aborts").asInt()).isZero();
        assertThat(s.path("n_persons").asInt()).isEqualTo(2);
        assertThat(s.path("last_iteration").asInt()).isZero();
        assertThat(s.path("plans_sha256_before").asText()).hasSize(64)
                .isEqualTo(s.path("plans_sha256_after").asText());
        assertThat(s.path("qsim").path("trafficDynamics").asText()).isEqualTo("kinematicWaves");
        assertThat(s.path("qsim").path("linkDynamics").asText()).isEqualTo("PassingQ");
        assertThat(s.path("background").path("nce_sha256").asText())
                .isEqualTo(BackgroundTraffic.sha256(fx.bg.resolve(BackgroundTraffic.NCE_FILE)));

        // the frozen plans: residents only, the selected plan only, routes as given
        Population kept = PopulationUtils.readPopulation(fx.out.resolve(ResidualCapacityValidation.PLANS_FILE).toString());
        assertThat(kept.getPersons().keySet()).extracting(Object::toString).containsExactlyInAnyOrder("r1", "r2");
        assertThat(kept.getPersons().get(Id.createPersonId("r2")).getPlans()).hasSize(2);   // filtered, not edited
        assertThat(res.plansUnchanged()).isTrue();
        assertThat(Files.isRegularFile(fx.out.resolve(ResidualCapacityValidation.EVENTS_FILE))).isTrue();
    }

    @Test
    @DisplayName("control: without the change event both residents run at free flow (101 s)")
    void withoutTheChangeEventBothAtFreeFlow(@TempDir Path tmp) throws Exception {
        Fixture fx = new Fixture(tmp);
        fx.nce = List.of(nce(3 * 3600, 3600.0 / 3600.0));   // an event that keeps the original capacity
        fx.write();
        ResidualCapacityValidation.run(fx.inputs());
        assertThat(bnTravelTimes(fx.out)).containsExactly(101.0, 101.0);
    }

    @Test
    @DisplayName("a route that is not valid on the network aborts with the list (unknown link, gap, mode)")
    void invalidRoutesAbortWithList(@TempDir Path tmp) throws Exception {
        Fixture fx = new Fixture(tmp);
        fx.routes.put("r1", List.of("in", "out"));             // gap: in ends at n1, out starts at n2
        fx.routes.put("r2", List.of("in", "nope", "out"));     // unknown link
        fx.write();
        assertThatThrownBy(() -> ResidualCapacityValidation.run(fx.inputs()))
                .isInstanceOf(ResidualCapacityValidation.InvalidInputException.class)
                .hasMessageContaining("2 invalid");
        String csv = Files.readString(fx.out.resolve(ResidualCapacityValidation.INVALID_ROUTES_FILE));
        assertThat(csv).contains("r1;").contains("not connected").contains("r2;").contains("nope");
        assertThat(fx.out.resolve(ResidualCapacityValidation.EVENTS_FILE)).doesNotExist();
    }

    @Test
    @DisplayName("a resident missing from the VSP plans aborts by name")
    void missingResidentAborts(@TempDir Path tmp) throws Exception {
        Fixture fx = new Fixture(tmp);
        fx.extraResidents = List.of("ghost");
        fx.write();
        assertThatThrownBy(() -> ResidualCapacityValidation.run(fx.inputs()))
                .isInstanceOf(ResidualCapacityValidation.InvalidInputException.class)
                .hasMessageContaining("ghost");
    }

    @Test
    @DisplayName("background dir: a run-mode output is rejected, a validation output accepted (flowCapacityFactor 1)")
    void backgroundModeContract(@TempDir Path tmp) throws Exception {
        Fixture fx = new Fixture(tmp);
        fx.write();
        Config ok = ConfigUtils.createConfig();
        BackgroundTraffic.applyValidation(ok, fx.bg);
        assertThat(ok.network().isTimeVariantNetwork()).isTrue();
        Files.writeString(fx.bg.resolve(BackgroundTraffic.MANIFEST_FILE),
                "{\"bg_version\": \"bg-1\", \"mode\": \"run\", \"status\": \"ok\"}");
        assertThatThrownBy(() -> BackgroundTraffic.applyValidation(ConfigUtils.createConfig(), fx.bg))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("'run'");
        assertThatThrownBy(() -> ResidualCapacityValidation.run(fx.inputs()))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("'run'");
        Config scaled = ConfigUtils.createConfig();
        scaled.qsim().setFlowCapFactor(0.5);
        Files.writeString(fx.bg.resolve(BackgroundTraffic.MANIFEST_FILE),
                "{\"bg_version\": \"bg-1\", \"mode\": \"validation\", \"status\": \"ok\"}");
        assertThatThrownBy(() -> BackgroundTraffic.applyValidation(scaled, fx.bg))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("flowCapacityFactor");
    }

    @Test
    @DisplayName("bike predicate as in the extractor: a vehicle of a bike type is left out even on a car leg")
    void bikeByVehicleTypeIsLeftOut(@TempDir Path tmp) throws Exception {
        Id<Person> r = Id.createPersonId("r1");
        Id<Vehicle> bikeTyped = Id.create("r1_bk", Vehicle.class);
        Id<Vehicle> car = Id.create("r1_car", Vehicle.class);
        ResidualCapacityValidation.Traversals t = new ResidualCapacityValidation.Traversals(Set.of(r),
                id -> id.equals(bikeTyped) ? "bike" : "car");
        Id<Link> in = Id.createLinkId("in");
        Id<Link> bn = Id.createLinkId("bn");
        for (Id<Vehicle> v : List.of(bikeTyped, car)) {
            double t0 = v.equals(car) ? 100.0 : 0.0;
            t.handleEvent(new VehicleEntersTrafficEvent(t0, r, in, v, TransportMode.car, 1.0));
            t.handleEvent(new LinkLeaveEvent(t0 + 1, v, in));
            t.handleEvent(new LinkEnterEvent(t0 + 1, v, bn));
            t.handleEvent(new LinkLeaveEvent(t0 + 31, v, bn));
            t.handleEvent(new VehicleLeavesTrafficEvent(t0 + 40, r, bn, v, TransportMode.car, 1.0));
        }
        t.finish();
        assertThat(t.counters().get("traversals_complete")).isEqualTo(1L);
        assertThat(t.counters().get("vehicle_enters_traffic")).isEqualTo(1L);
        Path csv = tmp.resolve("lh.csv");
        t.writeLinkHour(csv);
        assertThat(Files.readAllLines(csv)).containsExactly("# CV_VERSION=cv-1",
                "link;hour;n;sum_tt_s;n_open;sum_open_tt_s", "bn;0;1;30.000;0;0.000");
    }

    // ================================================================== fixture

    private static final class Fixture {
        final Path dir;
        final Path out;
        final Path bg;
        List<NetworkChangeEvent> nce = List.of(nce(7 * 3600, 1.0 / 60.0), nce(10 * 3600, 1.0));
        final Map<String, List<String>> routes = new HashMap<>();
        List<String> extraResidents = List.of();

        Fixture(Path dir) {
            this.dir = dir;
            this.out = dir.resolve("out");
            this.bg = dir.resolve("bg");
            routes.put("r1", List.of("in", "bn", "out"));
            routes.put("r2", List.of("in", "bn", "out"));
            routes.put("x1", List.of("in", "bn", "out"));
        }

        ResidualCapacityValidation.Inputs inputs() {
            return new ResidualCapacityValidation.Inputs(dir.resolve("net.xml.gz"), dir.resolve("vsp.config.xml"),
                    dir.resolve("vehicles.xml.gz"), bg, dir.resolve("plans.xml.gz"), dir.resolve("residents.xml.gz"),
                    out, null, null);
        }

        void write() throws Exception {
            Network net = corridor();
            new NetworkWriter(net).write(dir.resolve("net.xml.gz").toString());

            Config vsp = ConfigUtils.createConfig();
            QSimConfigGroup q = vsp.qsim();
            q.setEndTime(36 * 3600);
            q.setFlowCapFactor(1.0);
            q.setStorageCapFactor(1.0);
            q.setTrafficDynamics(QSimConfigGroup.TrafficDynamics.kinematicWaves);
            q.setLinkDynamics(QSimConfigGroup.LinkDynamics.PassingQ);
            q.setInsertingWaitingVehiclesBeforeDrivingVehicles(true);
            q.setMainModes(Set.of(TransportMode.car));
            q.setVehiclesSource(QSimConfigGroup.VehiclesSource.modeVehicleTypesFromVehiclesData);
            q.setStuckTime(30.0);
            q.setUsingFastCapacityUpdate(true);
            new ConfigWriter(vsp).write(dir.resolve("vsp.config.xml").toString());

            Vehicles vehicles = VehicleUtils.createVehiclesContainer();
            VehicleType car = VehicleUtils.createVehicleType(Id.create("car", VehicleType.class));
            car.setPcuEquivalents(1.0);
            car.setMaximumVelocity(50.0);
            vehicles.addVehicleType(car);
            for (String p : List.of("r1", "r2", "x1")) {
                vehicles.addVehicle(VehicleUtils.createVehicle(Id.create(p + "_car", Vehicle.class), car));
            }
            new MatsimVehicleWriter(vehicles).writeFile(dir.resolve("vehicles.xml.gz").toString());

            Population pop = PopulationUtils.createPopulation(ConfigUtils.createConfig());
            PopulationFactory pf = pop.getFactory();
            for (String p : List.of("r1", "r2", "x1")) {
                Person person = pf.createPerson(Id.createPersonId(p));
                Plan plan = plan(pf, p, routes.get(p));
                person.addPlan(plan);
                if (p.equals("r2")) {   // an unselected plan with an invalid route: must be dropped, not checked
                    person.addPlan(plan(pf, p, List.of("in", "nope", "out")));
                }
                person.setSelectedPlan(plan);
                VehicleUtils.insertVehicleIdsIntoPersonAttributes(person,
                        Map.of(TransportMode.car, Id.create(p + "_car", Vehicle.class)));
                pop.addPerson(person);
            }
            PopulationUtils.writePopulation(pop, dir.resolve("plans.xml.gz").toString());

            StringBuilder res = new StringBuilder("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n<population>\n");
            List<String> ids = new ArrayList<>(List.of("r1", "r2"));
            ids.addAll(extraResidents);
            for (String id : ids) {
                res.append("\t<person id=\"").append(id).append("\">\n\t</person>\n");
            }
            res.append("</population>\n");
            try (var w = new java.util.zip.GZIPOutputStream(Files.newOutputStream(dir.resolve("residents.xml.gz")))) {
                w.write(res.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }

            Files.createDirectories(bg);
            new NetworkChangeEventsWriter().write(bg.resolve(BackgroundTraffic.NCE_FILE).toString(), nce);
            Files.writeString(bg.resolve(BackgroundTraffic.MANIFEST_FILE),
                    "{\"bg_version\": \"bg-1\", \"mode\": \"validation\", \"status\": \"ok\"}");
            Files.writeString(bg.resolve(BackgroundTraffic.DAILY_MAX_FILE),
                    "# BG_VERSION=bg-1\nlink;max_slot_tt_s;slot_start_s;n_slot\n");
            Files.writeString(bg.resolve(BackgroundTraffic.JSPRIT_TT_FILE), "# BG_VERSION=bg-1\nlink;mean_tt_s;n\n");
        }

        private static Plan plan(PopulationFactory pf, String p, List<String> links) {
            Plan plan = pf.createPlan();
            Activity h = pf.createActivityFromLinkId("home", Id.createLinkId(links.get(0)));
            h.setEndTime(T0);
            plan.addActivity(h);
            Leg leg = pf.createLeg(TransportMode.car);
            List<Id<Link>> mid = new ArrayList<>();
            for (String l : links.subList(1, links.size() - 1)) {
                mid.add(Id.createLinkId(l));
            }
            NetworkRoute r = RouteUtils.createLinkNetworkRouteImpl(Id.createLinkId(links.get(0)), mid,
                    Id.createLinkId(links.get(links.size() - 1)));
            r.setVehicleId(Id.create(p + "_car", Vehicle.class));
            r.setDistance(1000.0);   // as in the VSP plans (the reader would look up unknown links without it)
            r.setTravelTime(200.0);
            leg.setRoute(r);
            leg.setDepartureTime(T0);
            plan.addLeg(leg);
            plan.addActivity(pf.createActivityFromLinkId("work", Id.createLinkId(links.get(links.size() - 1))));
            return plan;
        }
    }

    private static NetworkChangeEvent nce(double t, double vehPerS) {
        NetworkChangeEvent e = new NetworkChangeEvent(t);
        Network n = NetworkUtils.createNetwork();
        Node a = n.getFactory().createNode(Id.createNodeId("x"), new Coord(0, 0));
        Node b = n.getFactory().createNode(Id.createNodeId("y"), new Coord(1, 0));
        e.addLink(n.getFactory().createLink(Id.createLinkId("bn"), a, b));
        e.setFlowCapacityChange(new NetworkChangeEvent.ChangeValue(
                NetworkChangeEvent.ChangeType.ABSOLUTE_IN_SI_UNITS, vehPerS));
        return e;
    }

    /** in (n0 -> n1) -> bn (n1 -> n2, 1000 m at 10 m/s: free flow 101 s) -> out (n2 -> n3); back closes the loop. */
    private static Network corridor() {
        Network n = NetworkUtils.createNetwork();
        NetworkFactory f = n.getFactory();
        Node n0 = node(n, f, "n0", 0);
        Node n1 = node(n, f, "n1", 1000);
        Node n2 = node(n, f, "n2", 2000);
        Node n3 = node(n, f, "n3", 3000);
        link(n, f, "in", n0, n1, 20.0);
        link(n, f, "bn", n1, n2, 10.0);
        link(n, f, "out", n2, n3, 20.0);
        link(n, f, "back", n3, n0, 20.0);
        return n;
    }

    private static Node node(Network n, NetworkFactory f, String id, double x) {
        Node node = f.createNode(Id.createNodeId(id), new Coord(x, 0));
        n.addNode(node);
        return node;
    }

    private static void link(Network n, NetworkFactory f, String id, Node from, Node to, double v) {
        Link l = f.createLink(Id.createLinkId(id), from, to);
        l.setLength(1000.0);
        l.setFreespeed(v);
        l.setCapacity(3600.0);
        l.setNumberOfLanes(1);
        l.setAllowedModes(Set.of(TransportMode.car));
        n.addLink(l);
    }

    private static Map<String, long[]> readLinkHour(Path csv) throws Exception {
        Map<String, long[]> out = new HashMap<>();
        List<String> lines = Files.readAllLines(csv);
        assertThat(lines.get(0)).isEqualTo("# CV_VERSION=cv-1");
        assertThat(lines.get(1)).isEqualTo("link;hour;n;sum_tt_s;n_open;sum_open_tt_s");
        for (String line : lines.subList(2, lines.size())) {
            String[] p = line.split(";");
            out.put(p[0] + ";" + p[1], new long[]{Long.parseLong(p[2]), Long.parseLong(p[4])});
        }
        return out;
    }

    /** Per-traversal travel times on bn, read back from the written events file. */
    private static List<Double> bnTravelTimes(Path out) {
        Map<String, Double> enter = new HashMap<>();
        List<Double> tts = new ArrayList<>();
        EventsManager em = EventsUtils.createEventsManager();
        em.addHandler((BasicEventHandler) e -> {
            if (e instanceof LinkEnterEvent le && le.getLinkId().toString().equals("bn")) {
                enter.put(le.getVehicleId().toString(), le.getTime());
            } else if (e instanceof LinkLeaveEvent ll && ll.getLinkId().toString().equals("bn")) {
                tts.add(ll.getTime() - enter.remove(ll.getVehicleId().toString()));
            }
        });
        EventsUtils.readEvents(em, out.resolve(ResidualCapacityValidation.EVENTS_FILE).toString());
        return tts;
    }

    private static String[] rawRow(Path csv, String prefix) throws Exception {
        for (String line : Files.readAllLines(csv)) {
            if (line.startsWith(prefix)) {
                return line.split(";");
            }
        }
        return null;
    }
}
