package hagrid.lausitz.freight;

import com.graphhopper.jsprit.core.problem.Location;
import com.graphhopper.jsprit.core.problem.vehicle.VehicleImpl;
import com.graphhopper.jsprit.core.problem.vehicle.VehicleTypeImpl;
import hagrid.lausitz.drt.DrtE2eFixtures;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.locationtech.jts.geom.Coordinate;
import org.locationtech.jts.geom.Geometry;
import org.locationtech.jts.geom.GeometryFactory;
import org.matsim.api.core.v01.Coord;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.network.Link;
import org.matsim.api.core.v01.network.Network;
import org.matsim.api.core.v01.network.Node;
import org.matsim.core.network.NetworkUtils;
import org.matsim.core.router.util.TravelTime;
import org.matsim.freight.carriers.jsprit.NetworkBasedTransportCosts;
import org.matsim.vehicles.Vehicle;
import org.matsim.vehicles.VehicleType;
import org.matsim.vehicles.VehicleUtils;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HexFormat;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Task C5 (spec 4.10 "jsprit-Fahrzeiten", variant B): jsprit plans on fixed, congestion-adjusted link travel
 * times from the C2 table {@code jsprit_link_tt.csv}, independent of the time of day.
 */
@DisplayName("CongestedStaticTravelTime")
class CongestedStaticTravelTimeTest {

    private static final double FREESPEED = 13.9;
    private static final double LENGTH = 1000.0;
    private static final double FREE_FLOW = LENGTH / FREESPEED;   // 71.94 s
    private static final GeometryFactory GF = new GeometryFactory();

    @TempDir
    Path tmp;

    /**
     * Corridor A(0,0) -> B(1000,0) -> C(2000,0) -> D(3000,0) and back, plus a spur C -> E(5000,0) and back. The
     * area is the rectangle [-100, 2500] x [-100, 100]: links A..D-side inside except those touching D or E.
     */
    private static Network corridor() {
        Network net = NetworkUtils.createNetwork();
        Node a = node(net, "A", 0);
        Node b = node(net, "B", 1000);
        Node c = node(net, "C", 2000);
        Node d = node(net, "D", 3000);
        Node e = node(net, "E", 5000);
        for (Node[] p : new Node[][]{{a, b}, {b, c}, {c, d}, {c, e}}) {
            link(net, p[0], p[1]);
            link(net, p[1], p[0]);
        }
        return net;
    }

    private static Node node(Network net, String id, double x) {
        return NetworkUtils.createAndAddNode(net, Id.createNodeId(id), new Coord(x, 0));
    }

    private static void link(Network net, Node from, Node to) {
        NetworkUtils.createAndAddLink(net, Id.createLinkId(from.getId() + "_" + to.getId()), from, to,
                LENGTH, FREESPEED, 1800, 1);
    }

    private static Geometry area() {
        return GF.createPolygon(new Coordinate[]{new Coordinate(-100, -100), new Coordinate(2500, -100),
                new Coordinate(2500, 100), new Coordinate(-100, 100), new Coordinate(-100, -100)});
    }

    private static Vehicle van(double maxVelocity) {
        VehicleType t = VehicleUtils.createVehicleType(Id.create("van-" + maxVelocity, VehicleType.class));
        t.setMaximumVelocity(maxVelocity);
        return VehicleUtils.createVehicle(Id.createVehicleId("v"), t);
    }

    /** The default travel time of {@code NetworkBasedTransportCosts.Builder} (no {@code setTravelTime}). */
    private static TravelTime freightDefault(Network net) {
        return NetworkBasedTransportCosts.Builder.newInstance(net, List.of()).build().getTravelTime();
    }

    private Path table(String... rows) throws Exception {
        Path csv = tmp.resolve("jsprit_link_tt.csv");
        Files.writeString(csv, "# BG_VERSION=bg-1\nlink;mean_tt_s;n\n" + String.join("\n", rows) + "\n",
                StandardCharsets.UTF_8);
        return csv;
    }

    private static Link l(Network net, String id) {
        return net.getLinks().get(Id.createLinkId(id));
    }

    @Test
    @DisplayName("the value does not depend on the time of day (06:00, 12:00, 17:30)")
    void sameValueAtEveryTimeOfDay() throws Exception {
        Network net = corridor();
        CongestedStaticTravelTime tt = CongestedStaticTravelTime.read(table("B_C;120.0;50"), net, area());
        Vehicle v = van(22.22);
        double at6 = tt.getLinkTravelTime(l(net, "B_C"), 6 * 3600, null, v);
        assertThat(at6).isEqualTo(120.0);
        assertThat(tt.getLinkTravelTime(l(net, "B_C"), 12 * 3600, null, v)).isEqualTo(at6);
        assertThat(tt.getLinkTravelTime(l(net, "B_C"), 17.5 * 3600, null, v)).isEqualTo(at6);
    }

    @Test
    @DisplayName("never faster than free flow or than the vehicle's maximum velocity")
    void neverFasterThanFreeFlowOrTheVehicle() throws Exception {
        Network net = corridor();
        CongestedStaticTravelTime tt = CongestedStaticTravelTime.read(
                table("A_B;30.0;50", "B_C;120.0;50"), net, area());
        assertThat(tt.getLinkTravelTime(l(net, "A_B"), 36000, null, van(22.22)))
                .as("a mean below free flow is lifted to free flow").isEqualTo(FREE_FLOW);
        assertThat(tt.getLinkTravelTime(l(net, "B_C"), 36000, null, van(5.0)))
                .as("a slow vehicle (5 m/s -> 200 s) is slower than the congested mean (120 s)")
                .isEqualTo(LENGTH / 5.0);
        assertThat(tt.getLinkTravelTime(l(net, "B_C"), 36000, null, van(22.22)))
                .as("the congested mean where it is the slowest").isEqualTo(120.0);
    }

    @Test
    @DisplayName("a link without an entry (C2 left it out: < min_obs traversals in 07:30-21:00) takes exactly the freight default")
    void linkWithoutEntryIsExactlyTheDefault() throws Exception {
        Network net = corridor();
        CongestedStaticTravelTime tt = CongestedStaticTravelTime.read(table("B_C;120.0;50"), net, area());
        TravelTime def = freightDefault(net);
        for (double vmax : new double[]{22.22, 5.0}) {
            for (String id : new String[]{"A_B", "B_A", "C_B"}) {
                assertThat(tt.getLinkTravelTime(l(net, id), 10 * 3600, null, van(vmax)))
                        .as(id + " at vmax " + vmax)
                        .isEqualTo(def.getLinkTravelTime(l(net, id), 10 * 3600, null, van(vmax)));
            }
        }
    }

    @Test
    @DisplayName("an entry for a link outside the area (one or both end nodes outside) is ignored: freight default")
    void linkOutsideTheAreaIsExactlyTheDefault() throws Exception {
        Network net = corridor();
        // C_D / D_C: D lies outside (one node out); C_E / E_C: E outside. All four carry a congested entry.
        CongestedStaticTravelTime tt = CongestedStaticTravelTime.read(
                table("B_C;120.0;50", "C_D;300.0;50", "D_C;300.0;50", "C_E;300.0;50", "E_C;300.0;50"), net, area());
        TravelTime def = freightDefault(net);
        for (String id : new String[]{"C_D", "D_C", "C_E", "E_C"}) {
            assertThat(tt.getLinkTravelTime(l(net, id), 10 * 3600, null, van(22.22)))
                    .as(id + " is outside the area")
                    .isEqualTo(def.getLinkTravelTime(l(net, id), 10 * 3600, null, van(22.22)));
        }
        assertThat(tt.profiledLinks()).as("only B_C is inside the area").isEqualTo(1);
        assertThat(tt.ignoredOutsideArea()).isEqualTo(4);
    }

    @Test
    @DisplayName("an entry for a link missing from the (car) network is counted, not applied")
    void linkMissingFromTheNetworkIsCounted() throws Exception {
        Network net = corridor();
        CongestedStaticTravelTime tt = CongestedStaticTravelTime.read(
                table("B_C;120.0;50", "pt_7;300.0;50"), net, area());
        assertThat(tt.profiledLinks()).isEqualTo(1);
        assertThat(tt.ignoredNotInNetwork()).isEqualTo(1);
    }

    @Test
    @DisplayName("every value is finite and positive")
    void finiteAndPositive() throws Exception {
        Network net = corridor();
        CongestedStaticTravelTime tt = CongestedStaticTravelTime.read(
                table("A_B;0.0;50", "B_C;120.0;50", "C_D;300.0;50"), net, area());
        for (Link link : net.getLinks().values()) {
            for (double t : new double[]{0, 6 * 3600, 12 * 3600, 17.5 * 3600, 30 * 3600}) {
                double v = tt.getLinkTravelTime(link, t, null, van(22.22));
                assertThat(Double.isFinite(v) && v > 0).as(link.getId() + " at " + t + ": " + v).isTrue();
            }
        }
    }

    @Test
    @DisplayName("NetworkBasedTransportCosts: a congested link makes the transport time longer, equal at 10:00 and 17:00")
    void transportCostsUseTheCongestedTimes() throws Exception {
        Network net = corridor();
        CongestedStaticTravelTime tt = CongestedStaticTravelTime.read(table("B_C;300.0;50"), net, area());
        VehicleType type = VehicleUtils.createVehicleType(Id.create("ct_cep_size_m", VehicleType.class));
        type.setMaximumVelocity(22.22);
        type.getCostInformation().setCostsPerMeter(0.0004).setCostsPerSecond(0.0).setFixedCost(170.0);
        NetworkBasedTransportCosts freeFlow = NetworkBasedTransportCosts.Builder
                .newInstance(net, List.of(type)).setTimeSliceWidth(1800).build();
        NetworkBasedTransportCosts congested = NetworkBasedTransportCosts.Builder
                .newInstance(net, List.of(type)).setTimeSliceWidth(1800).setTravelTime(tt).build();
        com.graphhopper.jsprit.core.problem.vehicle.Vehicle v = VehicleImpl.Builder.newInstance("v1")
                .setStartLocation(Location.newInstance("A_B"))
                .setType(VehicleTypeImpl.Builder.newInstance("ct_cep_size_m").setMaxVelocity(22.22).build())
                .build();
        Location from = Location.newInstance("A_B");
        Location to = Location.newInstance("C_D");   // path B -> C over B_C, plus the to-link C_D

        double off = freeFlow.getTransportTime(from, to, 10 * 3600, null, v);
        double at10 = congested.getTransportTime(from, to, 10 * 3600, null, v);
        double at17 = congested.getTransportTime(from, to, 17 * 3600, null, v);
        assertThat(off).isCloseTo(2 * FREE_FLOW, org.assertj.core.data.Offset.offset(1e-9));
        assertThat(at10).as("B_C at 300 s instead of 71.9 s").isCloseTo(300.0 + FREE_FLOW,
                org.assertj.core.data.Offset.offset(1e-9));
        assertThat(at10).isGreaterThan(off);
        assertThat(at17).as("static: the same at 17:00 as at 10:00").isEqualTo(at10);
        assertThat(congested.getBackwardTransportTime(to, from, 17 * 3600, null, v))
                .as("backward query over the uncongested return (D->C is outside, C_B/B_A without entry)")
                .isEqualTo(freeFlow.getBackwardTransportTime(to, from, 17 * 3600, null, v));
    }

    // ----------------------------------------------------------------- profile (contract + settings)

    /** A C2 run output with a manifest that names {@code areaShp} as its area input. */
    private Path c2Output(Path dir, Path areaShp, String areaShaOverride, String jspritRows) throws Exception {
        Files.createDirectories(dir);
        String areaSha = areaShaOverride != null ? areaShaOverride : sha256(areaShp);
        Files.writeString(dir.resolve("manifest.json"), "{\"bg_version\": \"bg-1\", \"mode\": \"run\", \"status\": \"ok\","
                + " \"parameters\": {\"min_obs\": 10, \"delivery_window_s\": [27000.0, 75600.0]},"
                + " \"inputs\": {\"area\": {\"path\": \"x\", \"sha256\": \"" + areaSha + "\"}}}");
        Files.writeString(dir.resolve("background_nce.xml.gz"), "");
        Files.writeString(dir.resolve("daily_max_tt.csv"), "# BG_VERSION=bg-1\nlink;max_slot_tt_s;slot_start_s;n_slot\n");
        Files.writeString(dir.resolve("jsprit_link_tt.csv"), "# BG_VERSION=bg-1\nlink;mean_tt_s;n\n" + jspritRows);
        return dir;
    }

    private static String sha256(Path f) throws Exception {
        return HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(f)));
    }

    private Path areaShp() throws Exception {
        Path shp = tmp.resolve("area").resolve("drt-service-area.shp");
        Files.createDirectories(shp.getParent());
        DrtE2eFixtures.writeRectangleShapefile(shp, -100, -100, 2500, 100);
        return shp;
    }

    @Test
    @DisplayName("profile(): off (absent/blank) is null - nothing changes")
    void profileOffIsNull() throws Exception {
        assertThat(CongestedStaticTravelTime.profile(null, areaShp().toString())).isNull();
        assertThat(CongestedStaticTravelTime.profile("  ", areaShp().toString())).isNull();
    }

    @Test
    @DisplayName("profile(): on - the jsprit table and settings with kind, version, window, min_obs, mask and area hash")
    void profileOnNamesTheTableAndTheSettings() throws Exception {
        Path shp = areaShp();
        Path dir = c2Output(tmp.resolve("bg"), shp, null, "B_C;120.0;50\n");
        CongestedStaticTravelTime.Profile p = CongestedStaticTravelTime.profile(dir.toString(), shp.toString());
        assertThat(p.table()).isEqualTo(dir.resolve("jsprit_link_tt.csv"));
        assertThat(p.settings())
                .contains("kind=" + CongestedStaticTravelTime.KIND)
                .contains("bg_version=bg-1")
                .contains("delivery_window_s=27000-75600")
                .contains("min_obs=10")
                .contains("mask=" + CongestedStaticTravelTime.MASK_RULE)
                .contains("area=" + ShapefileFamily.hash(shp));
    }

    @Test
    @DisplayName("final review C3: resolving backgroundTraffic at parse leaves the jsprit cache key of an absolute path unchanged")
    void parseResolutionKeepsTheJspritKey() throws Exception {
        Path shp = areaShp();
        Path dir = c2Output(tmp.resolve("bg"), shp, null, "B_C;120.0;50\n");
        LmdPreprocessInputs base = JspritCacheKeyTest.stage(tmp.resolve("in")).baseline();
        String raw = dir.toAbsolutePath().toString();                         // what every committed run string passes
        String unnormalised = raw + java.io.File.separator + "." + java.io.File.separator;
        for (String before : List.of(raw, unnormalised)) {
            String after = hagrid.core.simulation.HAGRIDSimulationConfig.absoluteBackgroundTraffic(before);
            JspritCacheKey kBefore = JspritCacheKeyTest.key(
                    base.withBackgroundProfile(CongestedStaticTravelTime.profile(before, shp.toString())));
            JspritCacheKey kAfter = JspritCacheKeyTest.key(
                    base.withBackgroundProfile(CongestedStaticTravelTime.profile(after, shp.toString())));
            assertThat(kAfter.fullHash()).as(before).isEqualTo(kBefore.fullHash());
            assertThat(kAfter.canonicalText()).isEqualTo(kBefore.canonicalText()).doesNotContain(raw);
        }
        assertThat(hagrid.core.simulation.HAGRIDSimulationConfig.absoluteBackgroundTraffic(raw)).isEqualTo(raw);
    }

    @Test
    @DisplayName("profile(): fails without a service area (no mask), on another area and on a row under min_obs")
    void profileGuards() throws Exception {
        Path shp = areaShp();
        Path ok = c2Output(tmp.resolve("ok"), shp, null, "B_C;120.0;50\n");
        assertThatThrownBy(() -> CongestedStaticTravelTime.profile(ok.toString(), null))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("service area");
        Path other = c2Output(tmp.resolve("other"), shp, "0".repeat(64), "B_C;120.0;50\n");
        assertThatThrownBy(() -> CongestedStaticTravelTime.profile(other.toString(), shp.toString()))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("area");
        Path few = c2Output(tmp.resolve("few"), shp, null, "B_C;120.0;9\n");
        assertThatThrownBy(() -> CongestedStaticTravelTime.profile(few.toString(), shp.toString()))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("min_obs");
    }
}
