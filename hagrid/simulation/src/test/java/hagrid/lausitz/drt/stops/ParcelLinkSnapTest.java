package hagrid.lausitz.drt.stops;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.locationtech.jts.geom.Coordinate;
import org.locationtech.jts.geom.Geometry;
import org.locationtech.jts.geom.GeometryFactory;
import org.matsim.api.core.v01.Coord;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.network.Link;
import org.matsim.api.core.v01.network.Network;
import org.matsim.api.core.v01.network.Node;
import org.matsim.core.network.NetworkUtils;

import static org.assertj.core.api.Assertions.assertThat;

/** Final review of Teilplan B: the tie branches of {@link ParcelLinkSnap} (B7). */
@DisplayName("ParcelLinkSnap: ties -> smallest node id, then shortest in-link")
class ParcelLinkSnapTest {

    private static Geometry square(double half) {
        GeometryFactory gf = new GeometryFactory();
        return gf.createPolygon(new Coordinate[]{
                new Coordinate(-half, -half), new Coordinate(half, -half), new Coordinate(half, half),
                new Coordinate(-half, half), new Coordinate(-half, -half)});
    }

    /** Points at exactly 100 m from the origin (integer coordinates: the distances tie exactly). */
    private static final double[][] RING = {
            {100, 0}, {0, 100}, {-100, 0}, {0, -100}, {60, 80}, {-80, 60}, {-60, -80}, {80, -60}};

    /**
     * To-nodes on {@link #RING} (the first {@code nodeIds.length} points), each with one in-link from its
     * own feeder node three times further out. Node ids are assigned in the order given, so permuting
     * them moves the smallest id around the ring.
     */
    private static Network ring(String[] nodeIds) {
        Network net = NetworkUtils.createNetwork();
        for (int i = 0; i < nodeIds.length; i++) {
            double x = RING[i][0];
            double y = RING[i][1];
            Node to = NetworkUtils.createAndAddNode(net, Id.createNodeId(nodeIds[i]), new Coord(x, y));
            Node from = NetworkUtils.createAndAddNode(net, Id.createNodeId("f" + nodeIds[i]), new Coord(3 * x, 3 * y));
            NetworkUtils.createAndAddLink(net, Id.createLinkId("l" + nodeIds[i]), from, to, 200, 10, 600, 1);
        }
        return net;
    }

    @Test
    @DisplayName("equidistant to-nodes: the smallest node id wins, wherever it sits in the tree")
    void nodeTieTakesSmallestNodeId() {
        String[] ids = {"n1", "n2", "n3", "n4", "n5", "n6", "n7", "n8"};
        for (int shift = 0; shift < ids.length; shift++) {
            String[] rotated = new String[ids.length];
            for (int i = 0; i < ids.length; i++) {
                rotated[(i + shift) % ids.length] = ids[i];
            }
            Link picked = new ParcelLinkSnap(ring(rotated), square(1000)).snap(new Coord(0, 0));
            assertThat(picked.getToNode().getId().toString()).as("shift %d", shift).isEqualTo("n1");
            assertThat(picked.getId().toString()).as("shift %d", shift).isEqualTo("ln1");
        }
    }

    @Test
    @DisplayName("a strictly nearer node beats a smaller id; a node outside the area is never picked")
    void nearerNodeAndAreaBeatTheTie() {
        Network net = ring(new String[]{"n1", "n2", "n3", "n4"});
        // n9 is 10 m nearer than the ring
        Node n9 = NetworkUtils.createAndAddNode(net, Id.createNodeId("n9"), new Coord(0, 90));
        Node f9 = NetworkUtils.createAndAddNode(net, Id.createNodeId("f9"), new Coord(0, 400));
        NetworkUtils.createAndAddLink(net, Id.createLinkId("l9"), f9, n9, 310, 10, 600, 1);
        assertThat(new ParcelLinkSnap(net, square(1000)).snap(new Coord(0, 0)).getToNode().getId())
                .isEqualTo(Id.createNodeId("n9"));
        // an area that excludes n9 (y < 80) leaves the tie of the ring
        GeometryFactory gf = new GeometryFactory();
        Geometry south = gf.createPolygon(new Coordinate[]{
                new Coordinate(-1000, -1000), new Coordinate(1000, -1000), new Coordinate(1000, 80),
                new Coordinate(-1000, 80), new Coordinate(-1000, -1000)});
        Link picked = new ParcelLinkSnap(net, south).snap(new Coord(0, 0));
        // n2 (0, 100) is outside too; n1 (100, 0), n3 (-100, 0), n4 (0, -100) tie -> n1
        assertThat(picked.getToNode().getId()).isEqualTo(Id.createNodeId("n1"));
    }
}
