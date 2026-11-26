package hagrid.lausitz.drt;

import hagrid.core.simulation.HAGRIDSimulationConfig;
import hagrid.core.simulation.SimulationRunnerUtils;
import hagrid.core.util.GeoUtils;
import hagrid.lausitz.drt.stops.ParcelLinkSnap;
import hagrid.lausitz.freight.LausitzFreightPreprocessor;
import hagrid.lausitz.simulation.RunMetadataWriter;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.locationtech.jts.geom.Geometry;
import org.matsim.api.core.v01.Coord;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.TransportMode;
import org.matsim.api.core.v01.network.Link;
import org.matsim.api.core.v01.network.Network;
import org.matsim.api.core.v01.network.NetworkFactory;
import org.matsim.api.core.v01.network.Node;
import org.matsim.contrib.common.zones.Zone;
import org.matsim.contrib.common.zones.ZoneSystem;
import org.matsim.contrib.common.zones.ZoneSystemUtils;
import org.matsim.contrib.common.zones.systems.grid.square.SquareGridZoneSystemParams;
import org.matsim.contrib.drt.run.DrtConfigGroup;
import org.matsim.core.network.NetworkUtils;
import org.matsim.core.network.algorithms.TransportModeNetworkFilter;
import org.matsim.core.utils.gis.GeoFileReader;
import org.matsim.run.prepare.PrepareNetwork;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Predicate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Runner key {@code rebalancingDepotZones} (task B8b): the zone system, the Lausitz v2 depots, parser and
 * metadata. The QSim side (target 0, surplus, relocation out of the depot cell) is
 * {@code RebalancingTickRecorderEndToEndTest#depotZonesMakeTheOutsideDepotRebalancable}; the 1c wiring is
 * {@code SharedUseRebalTest#depotZonesReachEveryZoneConsumer}.
 */
@DisplayName("rebalancingDepotZones: depot cells join the rebalancing zones (task B8b)")
class RebalancingDepotZonesTest {

    private static final String BASE = "concept=drt_baseline,date=2025-05-13,maxIter=3,tag=dz";
    private static final double CELL = 2000.0;

    // ================================================================== zone system (synthetic)

    /**
     * One row of four 2 km cells (x 0..8000, ids 0..3). The area filter accepts cell 0 and 1 only. A depot link
     * ends in cell 2; cell 3 holds links but no depot.
     */
    @Test
    @DisplayName("the depot cell joins, a non-depot cell outside the area stays out, area zones keep id and links")
    void depotCellJoins() {
        Network net = row();
        Predicate<Zone> area = z -> Integer.parseInt(z.getId().toString()) <= 1;
        ZoneSystem nativeZones = new org.matsim.contrib.common.zones.systems.grid.square.SquareGridZoneSystem(net, CELL, area);
        ZoneSystem zones = RebalancingDepotZones.build(net, CELL, area, List.of(Id.createLinkId("l12")));

        assertThat(nativeZones.getZoneForLinkId(Id.createLinkId("l12"))).as("positive control: depot in no zone").isEmpty();
        assertThat(zones.getZoneForLinkId(Id.createLinkId("l12"))).map(z -> z.getId().toString()).hasValue("2");
        assertThat(zones.getZones().keySet()).extracting(Object::toString).containsExactlyInAnyOrder("0", "1", "2");
        assertThat(zones.getZoneForLinkId(Id.createLinkId("l23"))).as("cell 3: no depot, outside the area").isEmpty();
        for (String l : List.of("l01", "l10", "l11")) {
            assertThat(zones.getZoneForLinkId(Id.createLinkId(l)).map(z -> z.getId().toString()))
                    .as(l).isEqualTo(nativeZones.getZoneForLinkId(Id.createLinkId(l)).map(z -> z.getId().toString()));
        }
        assertThat(zones.getLinksForZoneId(Id.create("2", Zone.class))).extracting(Link::getId)
                .extracting(Object::toString).containsExactlyInAnyOrder("l12", "l32");
    }

    @Test
    @DisplayName("no depot link outside the area: the zone set is MATSim's")
    void noOutsideDepotNoChange() {
        Network net = row();
        Predicate<Zone> area = z -> Integer.parseInt(z.getId().toString()) <= 1;
        ZoneSystem zones = RebalancingDepotZones.build(net, CELL, area, List.of(Id.createLinkId("l01")));
        assertThat(zones.getZones().keySet()).extracting(Object::toString).containsExactlyInAnyOrder("0", "1");
    }

    @Test
    @DisplayName("final review B8b: a 1d yard in no zone is reported, a yard in an area or depot cell is not")
    void yardsOutsideZonesAreReported() {
        Network net = row();
        Predicate<Zone> area = z -> Integer.parseInt(z.getId().toString()) <= 1;
        ZoneSystem zones = RebalancingDepotZones.build(net, CELL, area, List.of(Id.createLinkId("l12")));
        // l01 ends in area cell 1, l12 in the depot cell 2, l23 in cell 3 (outside, no depot), "nope" not in the net
        assertThat(RebalancingDepotZones.yardsOutsideZones(zones, net, List.of(Id.createLinkId("l01"),
                Id.createLinkId("l12"), Id.createLinkId("l23"), Id.createLinkId("nope"))))
                .extracting(Object::toString).containsExactly("l23", "nope");
        assertThat(RebalancingDepotZones.yardsOutsideZones(zones, net, List.of(Id.createLinkId("l12")))).isEmpty();
    }

    @Test
    @DisplayName("a depot link missing from the DRT network fails loudly")
    void missingDepotLinkFails() {
        assertThatThrownBy(() -> RebalancingDepotZones.build(row(), CELL, z -> true, List.of(Id.createLinkId("nope"))))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("nope");
    }

    // ================================================================== Lausitz v2 depots (real inputs)

    /**
     * The Lausitz v2 inputs: raw network, service area, LMD depots. Every DRT vehicle anchor of the three concepts:
     * fleet start links (Baseline, 1c, 1d: {@link DrtFleetGenerator#depotLinks}, one per depot, fleet size only
     * changes the count per link), the 1d swap yards (ModularTourConverter: nearest car link of the depot ->
     * its to-node -> nearest DRT link) and the 1c parcel depot links (door: nearest DRT link; virtual stops:
     * {@link ParcelLinkSnap}). Off = MATSim's zone system (the exact {@code RebalancingModule} call): only Spreetal's
     * link {@code -180240646} (fleet depot, 1d yard, 1c door pickup) is in no zone (the defect). On: every anchor is in
     * a zone, and the only added cell is Spreetal's.
     */
    @Test
    @DisplayName("Lausitz v2: off, Spreetal (fleet depot and 1d yard) is in no zone; on, every anchor of all concepts is")
    void lausitzV2Depots() throws Exception {
        Path rawNet = Path.of("input/lausitz/network/lausitz-network.xml.gz");
        Path shp = Path.of("input/lausitz/drt/drt-service-area.shp");
        Path depotsCsv = Path.of("input/lausitz/hubs/lmd-depots.csv");
        org.junit.jupiter.api.Assumptions.assumeTrue(Files.isRegularFile(rawNet) && Files.isRegularFile(shp)
                && Files.isRegularFile(depotsCsv), "Lausitz v2 inputs not staged");

        Network raw = NetworkUtils.readNetwork(rawNet.toString());
        Network carNet = LausitzFreightPreprocessor.carNetwork(raw);
        PrepareNetwork.prepareDrtNetwork(raw, shp.toString());
        Network drtNet = NetworkUtils.createNetwork();
        new TransportModeNetworkFilter(raw).filter(drtNet, Set.of(TransportMode.drt));
        Geometry area = GeoUtils.getBoundaryGeometry(GeoFileReader.getAllFeatures(shp.toString()));
        ParcelLinkSnap snap = new ParcelLinkSnap(drtNet, area);

        Map<String, Coord> depots = DrtDepotReader.readBySite(depotsCsv);
        assertThat(depots).hasSize(7);
        // the fleet file's start links (LausitzDrtPreprocessor: depots in CSV order)
        List<Id<Link>> fleetLinks = DrtFleetGenerator.depotLinks(drtNet,
                DrtDepotReader.readCoords(depotsCsv));
        assertThat(fleetLinks).hasSize(7);
        Map<String, Id<Link>> anchors = new LinkedHashMap<>();
        for (Map.Entry<String, Coord> d : depots.entrySet()) {
            Coord c = d.getValue();
            anchors.put(d.getKey() + " fleet", DrtFleetGenerator.depotLinks(drtNet, List.of(c)).get(0));
            Link car = NetworkUtils.getNearestLinkExactly(carNet, c);
            anchors.put(d.getKey() + " 1d yard",
                    NetworkUtils.getNearestLinkExactly(drtNet, car.getToNode().getCoord()).getId());
            anchors.put(d.getKey() + " 1c depot door", NetworkUtils.getNearestLinkExactly(drtNet, c).getId());
            anchors.put(d.getKey() + " 1c depot virtual", snap.snap(c).getId());
        }

        DrtConfigGroup drt = new DrtConfigGroup();
        drt.setOperationalScheme(DrtConfigGroup.OperationalScheme.serviceAreaBased);
        drt.setDrtServiceAreaShapeFile(shp.toAbsolutePath().toString());
        Predicate<Zone> filter = RebalancingDepotZones.serviceAreaFilter(drt,
                org.matsim.core.config.ConfigUtils.createConfig().getContext());
        SquareGridZoneSystemParams grid = new SquareGridZoneSystemParams();
        grid.setCellSize(CELL);
        ZoneSystem off = ZoneSystemUtils.createZoneSystem(null, drtNet, grid, null, filter);
        ZoneSystem on = RebalancingDepotZones.build(drtNet, CELL, filter, Set.copyOf(fleetLinks));

        Map<String, String> outsideOff = new TreeMap<>();
        Map<String, String> outsideOn = new TreeMap<>();
        anchors.forEach((name, link) -> {
            if (off.getZoneForLinkId(link).isEmpty()) outsideOff.put(name, link.toString());
            if (on.getZoneForLinkId(link).isEmpty()) outsideOn.put(name, link.toString());
        });
        // 1c with drtStops=door picks up parcels on the fleet depot link; with virtual stops (v2) the snap lies inside
        assertThat(outsideOff).as("off: the defect (positive control)").isEqualTo(Map.of(
                "spreetal fleet", "-180240646", "spreetal 1d yard", "-180240646",
                "spreetal 1c depot door", "-180240646"));
        assertThat(outsideOn).as("on: every anchor of every concept in a zone").isEmpty();

        Set<String> added = new TreeSet<>();
        on.getZones().keySet().forEach(z -> added.add(z.toString()));
        Set<String> nativeIds = new TreeSet<>();
        off.getZones().keySet().forEach(z -> nativeIds.add(z.toString()));
        assertThat(added).as("every service-area zone kept").containsAll(nativeIds);
        added.removeAll(nativeIds);
        assertThat(added).as("the one depot-only cell").containsExactly("87");
        assertThat(nativeIds).hasSize(47);
        for (Id<Link> l : drtNet.getLinks().keySet()) {
            off.getZoneForLinkId(l).ifPresent(z -> assertThat(on.getZoneForLinkId(l)).map(Zone::getId)
                    .as("link %s keeps its zone", l).hasValue(z.getId()));
        }
    }

    // ================================================================== parser, metadata, fingerprint

    @Test
    @DisplayName("parser: default false; true on all three DRT concepts; bad value fails")
    void parses() {
        assertThat(SimulationRunnerUtils.parseScenario(BASE).isRebalancingDepotZones()).isFalse();
        assertThat(SimulationRunnerUtils.parseScenario(BASE + ",rebalancingDepotZones=false").isRebalancingDepotZones())
                .isFalse();
        for (String concept : List.of("drt_baseline", "drt_sharedUse", "drt_modular")) {
            HAGRIDSimulationConfig c = SimulationRunnerUtils.parseScenario("concept=" + concept
                    + ",date=2025-05-13,maxIter=3,tag=dz,rebalancingDepotZones=true");
            assertThat(c.isRebalancingDepotZones()).as(concept).isTrue();
        }
        assertThatThrownBy(() -> SimulationRunnerUtils.parseScenario(BASE + ",rebalancingDepotZones=maybe"))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("rebalancingDepotZones");
        // usageText naming the key: ParseScenarioKeysTest.usageTextNamesEveryKnownKey (over KNOWN_KEYS)
    }

    @ParameterizedTest
    @ValueSource(strings = {"lmd_baseline", "basecase"})
    @DisplayName("parser: true is rejected on non-DRT concepts (false stays accepted)")
    void rejectedOutsideDrt(String concept) {
        String spec = "concept=" + concept + ",date=2025-05-13,maxIter=3";
        assertThatThrownBy(() -> SimulationRunnerUtils.parseScenario(spec + ",rebalancingDepotZones=true"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("rebalancingDepotZones").hasMessageContaining("drt_baseline");
        assertThat(SimulationRunnerUtils.parseScenario(spec + ",rebalancingDepotZones=false").isRebalancingDepotZones())
                .isFalse();
    }

    @Test
    @DisplayName("parser: rejected with drtOff (a DRT-only key)")
    void rejectedWithDrtOff() {
        assertThatThrownBy(() -> SimulationRunnerUtils.parseScenario(BASE + ",drtOff=true,rebalancingDepotZones=true"))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("rebalancingDepotZones")
                .hasMessageContaining("drtOff");
    }

    @Test
    @DisplayName("run_metadata.json: rebalancing_depot_zones true/false on a DRT run, null on LMD and drtOff")
    void metadata(@TempDir Path dir) throws Exception {
        String off = Files.readString(RunMetadataWriter.write(SimulationRunnerUtils.parseScenario(BASE),
                Files.createDirectories(dir.resolve("off")), null));
        assertThat(off).containsPattern("\"rebalancing_depot_zones\"\\s*:\\s*false");
        String on = Files.readString(RunMetadataWriter.write(SimulationRunnerUtils.parseScenario(
                BASE + ",rebalancingDepotZones=true"), Files.createDirectories(dir.resolve("on")), null));
        assertThat(on).containsPattern("\"rebalancing_depot_zones\"\\s*:\\s*true");
        String lmd = Files.readString(RunMetadataWriter.write(SimulationRunnerUtils.parseScenario(
                "concept=lmd_baseline,date=2025-05-13,maxIter=3"), Files.createDirectories(dir.resolve("lmd")), null));
        assertThat(lmd).containsPattern("\"rebalancing_depot_zones\"\\s*:\\s*null");
        String drtOff = Files.readString(RunMetadataWriter.write(SimulationRunnerUtils.parseScenario(
                BASE + ",drtOff=true"), Files.createDirectories(dir.resolve("drtoff")), null));
        assertThat(drtOff).containsPattern("\"rebalancing_depot_zones\"\\s*:\\s*null");
    }

    @Test
    @DisplayName("DRT inputs fingerprint: the run-time key changes no prepared artifact, so on and off share one fingerprint")
    void fingerprintUnchanged(@TempDir Path tempDir) throws Exception {
        System.setProperty("hagrid.pipeline.root", tempDir.toAbsolutePath().toString());
        try {
            HAGRIDSimulationConfig off = SimulationRunnerUtils.parseScenario(BASE + ",fleetSize=120");
            HAGRIDSimulationConfig on = SimulationRunnerUtils.parseScenario(
                    BASE + ",fleetSize=120,rebalancingDepotZones=true");
            Path fp = Path.of(off.getDrtInputsFingerprint());
            Files.createDirectories(fp.getParent());
            DrtInputsFingerprint.write(off, fp);
            String written = Files.readString(fp);
            assertThat(written).doesNotContainIgnoringCase("rebalancing");
            assertThat(DrtInputsFingerprint.mismatches(on, fp)).isEmpty();
            DrtInputsFingerprint.write(on, fp);
            assertThat(Files.readString(fp)).isEqualTo(written);
        } finally {
            System.clearProperty("hagrid.pipeline.root");
        }
    }

    // ================================================================== fixture

    /** Nodes at x = 500, 2500, 4500, 6500, 7999 (y 0..1000); cells 0..3 of 2 km. */
    private static Network row() {
        Network n = NetworkUtils.createNetwork();
        NetworkFactory f = n.getFactory();
        Node a = node(n, f, "a", 0, 0);
        Node b = node(n, f, "b", 500, 1000);
        Node c = node(n, f, "c", 2500, 500);
        Node d = node(n, f, "d", 4500, 500);
        Node e = node(n, f, "e", 6500, 500);
        Node g = node(n, f, "g", 8000, 500);
        link(n, f, "l00", a, b);
        link(n, f, "l01", b, c);
        link(n, f, "l10", c, b);
        link(n, f, "l11", d, c);
        link(n, f, "l12", c, d);
        link(n, f, "l32", e, d);
        link(n, f, "l23", d, e);
        link(n, f, "l33", e, g);
        return n;
    }

    private static Node node(Network n, NetworkFactory f, String id, double x, double y) {
        Node node = f.createNode(Id.createNodeId(id), new Coord(x, y));
        n.addNode(node);
        return node;
    }

    private static void link(Network n, NetworkFactory f, String id, Node from, Node to) {
        Link l = f.createLink(Id.createLinkId(id), from, to);
        l.setLength(1000);
        l.setFreespeed(13.9);
        l.setCapacity(1800);
        l.setNumberOfLanes(1);
        l.setAllowedModes(Set.of(TransportMode.car, TransportMode.drt));
        n.addLink(l);
    }
}
