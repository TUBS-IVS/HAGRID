package hagrid.lausitz.modular;

import org.matsim.api.core.v01.Coord;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.network.Link;
import org.matsim.api.core.v01.network.Network;
import org.matsim.api.core.v01.network.NetworkFactory;
import org.matsim.api.core.v01.network.Node;
import org.matsim.contrib.drt.schedule.DrtStayTask;
import org.matsim.contrib.dvrp.fleet.DvrpVehicle;
import org.matsim.contrib.dvrp.fleet.DvrpVehicleImpl;
import org.matsim.contrib.dvrp.fleet.ImmutableDvrpVehicleSpecification;
import org.matsim.contrib.dvrp.path.VrpPathWithTravelData;
import org.matsim.contrib.dvrp.path.VrpPaths;
import org.matsim.core.network.NetworkUtils;

/**
 * Shared single-link fixtures for the 1d modular tests (code-hygiene wave 2026-11-25). Before,
 * {@code ModularTest}, {@code ModularEntryFactoryTest}, {@code ModularOptimizerTest} and
 * {@code ModularStayTaskEndTimeCalculatorTest} each carried a copy of the same network, named
 * {@code fixtureLink()} in some and {@code link()} in others.
 */
final class ModularTestFixtures {

    /**
     * Id of the one link of {@link #singleLinkNetwork()}. A method, not a static constant: the
     * suite resets MATSim's Id caches between tests (AutoResetIdCaches), after which a cached Id
     * no longer matches the network's own.
     */
    static Id<Link> linkId() {
        return Id.createLinkId("l0");
    }

    private ModularTestFixtures() {
    }

    /** Two nodes a(0,0) -> b(1000,0), one link {@code l0}: 1000 m, 13.9 m/s, 1800 veh/h, 1 lane. */
    static Network singleLinkNetwork() {
        Network net = NetworkUtils.createNetwork();
        NetworkFactory f = net.getFactory();
        Node a = f.createNode(Id.createNodeId("a"), new Coord(0, 0));
        Node b = f.createNode(Id.createNodeId("b"), new Coord(1000, 0));
        net.addNode(a);
        net.addNode(b);
        Link link = f.createLink(linkId(), a, b);
        link.setLength(1000);
        link.setFreespeed(13.9);
        link.setCapacity(1800);
        link.setNumberOfLanes(1);
        net.addLink(link);
        return net;
    }

    /** The link {@code l0} of a fresh {@link #singleLinkNetwork()}. */
    static Link fixtureLink() {
        return singleLinkNetwork().getLinks().get(linkId());
    }

    /**
     * Vehicle {@code drt_1} with an initial 0..86400 STAY on {@code link}, capacity 10 (passenger
     * seats). The schedule is NOT started; call {@code getSchedule().nextTask()} for a started one.
     */
    static DvrpVehicle fixtureVehicle(Link link) {
        ImmutableDvrpVehicleSpecification spec = ImmutableDvrpVehicleSpecification.newBuilder()
                .id(Id.create("drt_1", DvrpVehicle.class))
                .startLinkId(link.getId())
                .capacity(10)
                .serviceBeginTime(0.0)
                .serviceEndTime(86400.0)
                .build();
        DvrpVehicle vehicle = new DvrpVehicleImpl(spec, link);
        vehicle.getSchedule().addTask(new DrtStayTask(0.0, 86400.0, link));
        return vehicle;
    }

    /**
     * VERIFY-SOURCE: a same-link "path" is cheapest via {@link VrpPaths#createZeroLengthPath}
     * (departure == arrival, travelTime 0 when not diverting) - no router/TravelTime needed at
     * all, since {@code calcAndCreatePath}'s router call is only reached when fromLink != toLink.
     */
    static VrpPathWithTravelData fixturePath(Link link, double departureTime) {
        return VrpPaths.createZeroLengthPath(link, departureTime, false);
    }
}
