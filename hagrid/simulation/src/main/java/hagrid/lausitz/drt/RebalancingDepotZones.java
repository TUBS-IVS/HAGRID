package hagrid.lausitz.drt;

import com.google.inject.Provider;
import com.google.inject.TypeLiteral;
import org.locationtech.jts.geom.prep.PreparedGeometry;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.network.Link;
import org.matsim.api.core.v01.network.Network;
import org.matsim.contrib.common.zones.Zone;
import org.matsim.contrib.common.zones.ZoneSystem;
import org.matsim.contrib.common.zones.systems.grid.square.SquareGridZoneSystem;
import org.matsim.contrib.common.zones.systems.grid.square.SquareGridZoneSystemParams;
import org.matsim.contrib.drt.optimizer.rebalancing.RebalancingModule;
import org.matsim.contrib.drt.optimizer.rebalancing.RebalancingParams;
import org.matsim.contrib.drt.run.DrtConfigGroup;
import org.matsim.contrib.dvrp.fleet.DvrpVehicleSpecification;
import org.matsim.contrib.dvrp.fleet.FleetSpecification;
import org.matsim.core.config.ConfigGroup;
import org.matsim.core.modal.ModalProviders;
import org.matsim.utils.gis.shp2matsim.ShpGeometryUtils;

import java.lang.annotation.Annotation;
import java.net.URL;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Predicate;

/**
 * Runner key {@code rebalancingDepotZones} (task B8b, user decision 2026-11-24 option A): the rebalancing zone
 * system of a {@code serviceAreaBased} DRT mode gets, besides the square-grid cells that intersect the service area
 * (MATSim's {@code RebalancingModule} filter), the cells that hold a depot link, i.e. the to-node of a fleet start
 * link.
 *
 * <p>Why: MATSim 2025.0 builds the rebalancing zones as {@code SquareGridZoneSystem(network, cellSize, filter)}
 * with {@code filter = cell intersects the service area}. A depot link whose to-node lies in a cell outside that
 * area belongs to no zone; {@code MinCostFlowRebalancingStrategy} puts its idle vehicles into a dummy zone it never
 * considers, so they are never relocated, only dispatched by insertion (Lausitz v2: depot Spreetal, link
 * {@code -180240646}, to-node 625 m outside the area in 2 km cell 87).
 *
 * <p>What changes with the key on: only the zone system the rebalancing reads - the strategy, the target
 * calculator, the demand estimator (native and the 1c pax-only one), the target-link selector and the tick
 * recorder. The service area for requests, the stop placement, the served activities, the depot location and the
 * homing to the own depot link ({@link DepotHomingStrategy}) are untouched. A depot-only zone has no departures
 * of its own (it lies outside the service area), so the existing estimator gives it demand 0: its idle vehicles are
 * surplus that MinCostFlow may relocate; no demand is invented for it. The grid itself (bounding box of the DRT
 * network, cell size, index, geometry) is MATSim's, so every service-area zone keeps its id and links.
 *
 * <p>Mechanism: MATSim registers the rebalancing zone system as an entry of a modal
 * {@code MapBinder<String, ZoneSystem>} ({@link RebalancingModule#REBALANCING_ZONE_SYSTEM}), and Guice cannot
 * override a single MapBinder entry from an overriding module. So the key adds a second entry
 * {@value #ZONE_SYSTEM} with the extended zones, and every consumer resolves the zones through
 * {@link #rebalancingZones}: the entry {@value #ZONE_SYSTEM} when it is bound, else MATSim's own. The native
 * controller-scope consumers (target-link selector, {@code PreviousIterationDrtDemandEstimator}) are rebound by
 * {@link ReturnToDepotRebalancingModule}; with the key off nothing is bound and every consumer gets MATSim's zone
 * system, the state before the key.
 */
public final class RebalancingDepotZones {

    private static final org.apache.logging.log4j.Logger LOG =
            org.apache.logging.log4j.LogManager.getLogger(RebalancingDepotZones.class);

    /** Key of the extended zone system in the modal {@code MapBinder<String, ZoneSystem>}. */
    public static final String ZONE_SYSTEM = "rebalancingDepotZones";

    private RebalancingDepotZones() {}

    /**
     * The rebalancing zone system every consumer must use: the entry {@value #ZONE_SYSTEM} when the key is on
     * (bound by {@link ReturnToDepotRebalancingModule}), else MATSim's {@link RebalancingModule#REBALANCING_ZONE_SYSTEM}.
     * Works from the controller and from the QSim injector (the map is bound at controller scope).
     */
    public static <M extends Annotation> ZoneSystem rebalancingZones(ModalProviders.InstanceGetter<M> getter) {
        Map<String, Provider<ZoneSystem>> zoneSystems =
                getter.getModal(new TypeLiteral<Map<String, Provider<ZoneSystem>>>() {});
        Provider<ZoneSystem> depot = zoneSystems.get(ZONE_SYSTEM);
        return (depot != null ? depot : zoneSystems.get(RebalancingModule.REBALANCING_ZONE_SYSTEM)).get();
    }

    /** The start links of the fleet (= the depot links, {@link DrtFleetGenerator#writeFromDepots}), in fleet order. */
    public static Set<Id<Link>> depotLinks(FleetSpecification fleet) {
        Set<Id<Link>> links = new LinkedHashSet<>();
        for (DvrpVehicleSpecification v : fleet.getVehicleSpecifications().values()) {
            links.add(v.getStartLinkId());
        }
        return links;
    }

    /**
     * MATSim's zone filter of {@code RebalancingModule} (drt 2025.0) for {@code drt}: {@code serviceAreaBased} =
     * the cell intersects one of the service-area geometries; any other scheme = every cell.
     */
    public static Predicate<Zone> serviceAreaFilter(DrtConfigGroup drt, URL context) {
        if (drt.getOperationalScheme() != DrtConfigGroup.OperationalScheme.serviceAreaBased) {
            return zone -> true;
        }
        List<PreparedGeometry> areas = ShpGeometryUtils.loadPreparedGeometries(
                ConfigGroup.getInputFileURL(context, drt.getDrtServiceAreaShapeFile()));
        return zone -> areas.stream().anyMatch(a -> a.intersects(zone.getPreparedGeometry().getGeometry()));
    }

    /** Cell size of the rebalancing grid of {@code rebalancing}; the key needs MATSim's square grid. */
    public static double cellSize(RebalancingParams rebalancing) {
        if (!(rebalancing.getZoneSystemParams() instanceof SquareGridZoneSystemParams grid)) {
            throw new IllegalStateException("rebalancingDepotZones needs the square-grid rebalancing zones, got "
                    + rebalancing.getZoneSystemParams().getName());
        }
        return grid.getCellSize();
    }

    /**
     * MATSim's square grid over {@code network} with the zones that pass {@code areaFilter} plus the cells holding
     * the to-node of a link in {@code depotLinks}.
     *
     * @throws IllegalArgumentException when a depot link is not in {@code network}
     */
    public static ZoneSystem build(Network network, double cellSize, Predicate<Zone> areaFilter,
                                   Collection<Id<Link>> depotLinks) {
        Set<Id<Zone>> depotCells = depotCells(network, cellSize, depotLinks);
        return new SquareGridZoneSystem(network, cellSize, zone -> areaFilter.test(zone) || depotCells.contains(zone.getId()));
    }

    /** Ids of the grid cells holding the to-node of a link in {@code depotLinks} (MATSim's index, unfiltered grid). */
    static Set<Id<Zone>> depotCells(Network network, double cellSize, Collection<Id<Link>> depotLinks) {
        SquareGridZoneSystem all = new SquareGridZoneSystem(network, cellSize, zone -> true);
        Set<Id<Zone>> cells = new TreeSet<>();
        for (Id<Link> link : depotLinks) {
            if (!network.getLinks().containsKey(link)) {
                throw new IllegalArgumentException("rebalancingDepotZones: depot link " + link
                        + " is not in the DRT network");
            }
            cells.add(all.getZoneForLinkId(link).orElseThrow().getId());
        }
        return cells;
    }

    /**
     * Final review (B8b Minor 2): the 1d yard links ({@code ModularFreightTour.depotLink()}) that lie in no zone of
     * {@code zones} (the rebalancing zone system in effect, {@link #rebalancingZones}), logged as one WARN. The key
     * adds only the cells of the fleet start links; a 1d yard in another cell outside the service area would keep
     * the old problem (its idle capsules are never relocated). Diagnostic only: it builds no zone system, binds
     * nothing and changes nothing. A yard that is a link of {@code network} (the zone system's network) lies in a
     * cell the grid already visited at construction, so the lookup creates no new zone id.
     *
     * @return the yard links outside every zone (empty when all are covered), in input order
     */
    public static Set<Id<Link>> yardsOutsideZones(ZoneSystem zones, Network network,
                                                  Collection<Id<Link>> yardLinks) {
        Set<Id<Link>> outside = new LinkedHashSet<>();
        for (Id<Link> yard : yardLinks) {
            if (!network.getLinks().containsKey(yard) || zones.getZoneForLinkId(yard).isEmpty()) {
                outside.add(yard);
            }
        }
        if (!outside.isEmpty()) {
            LOG.warn("rebalancingDepotZones: {} of {} 1d yard links lie in no rebalancing zone (the key adds only the"
                            + " cells of the fleet start links): {} - idle capsules there are never relocated",
                    outside.size(), new LinkedHashSet<>(yardLinks).size(), outside);
        }
        return outside;
    }

    /** Logs which cells the key adds (cells holding a depot link that MATSim's filter rejects). */
    static void logAddedCells(Network network, double cellSize, Predicate<Zone> areaFilter,
                              Collection<Id<Link>> depotLinks, ZoneSystem extended) {
        SquareGridZoneSystem nativeZones = new SquareGridZoneSystem(network, cellSize, areaFilter);
        Set<Id<Zone>> added = new TreeSet<>(extended.getZones().keySet());
        added.removeAll(nativeZones.getZones().keySet());
        Set<Id<Link>> outside = new LinkedHashSet<>();
        for (Id<Link> link : depotLinks) {
            if (nativeZones.getZoneForLinkId(link).isEmpty()) {
                outside.add(link);
            }
        }
        LOG.info("rebalancingDepotZones: {} depot links, {} of them in no service-area zone {}; zones {} -> {},"
                        + " added depot-only cells {}", depotLinks.size(), outside.size(), outside,
                nativeZones.getZones().size(), extended.getZones().size(), added);
    }
}
