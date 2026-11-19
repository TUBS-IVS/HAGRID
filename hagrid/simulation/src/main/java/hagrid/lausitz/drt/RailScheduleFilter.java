package hagrid.lausitz.drt;

import hagrid.core.util.GeoUtils;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.locationtech.jts.geom.Coordinate;
import org.locationtech.jts.geom.Geometry;
import org.locationtech.jts.geom.GeometryFactory;
import org.locationtech.jts.geom.prep.PreparedGeometry;
import org.locationtech.jts.geom.prep.PreparedGeometryFactory;
import org.matsim.api.core.v01.Coord;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.Scenario;
import org.matsim.core.config.Config;
import org.matsim.core.config.ConfigUtils;
import org.matsim.core.scenario.ScenarioUtils;
import org.matsim.core.utils.gis.GeoFileReader;
import org.matsim.pt.transitSchedule.api.*;
import org.matsim.vehicles.MatsimVehicleWriter;
import org.matsim.vehicles.Vehicle;
import org.matsim.vehicles.Vehicles;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Filters a MATSim transit schedule down to {@code rail} TransitRoutes only (drops bus + tram),
 * and removes transit vehicles no longer referenced by any surviving departure.
 *
 * <p>Rationale (rail-PT design, 2026-06-23): rail is kept so DRT can act as a feeder; bus is
 * dropped so DRT is a clean substitute; tram is dropped (Cottbus is out of the DRT service area).
 * Mode is read per {@link TransitRoute#getTransportMode()} (gtfs2matsim tags it per route).</p>
 *
 * <p>With the {@code ptBus} switch (Lausitz v2, spec 2026-11-17 section 4.1) bus routes with at
 * least one stop inside the DRT service area survive as well; tram stays dropped.
 * {@link #untagNonRailStops} then keeps DRT access/egress restricted to rail stops.</p>
 *
 * <p>Stop facilities are deliberately left as a superset — SwissRailRaptor only routes over stops
 * referenced by surviving routes, and pruning them risks dangling references for no benefit.</p>
 */
public final class RailScheduleFilter {

    public static final String RAIL_MODE = "rail";
    public static final String BUS_MODE = "bus";

    private static final Logger LOG = LogManager.getLogger(RailScheduleFilter.class);

    private RailScheduleFilter() {}

    /** In-place filter: keep only rail routes + the transit vehicles they use. */
    public static void filter(TransitSchedule schedule, Vehicles transitVehicles) {
        filter(schedule, transitVehicles, null);
    }

    /**
     * In-place filter: keep rail routes and, when {@code busAreaOrNull} is non-null, bus routes
     * with at least one stop inside it; drop everything else (tram always) and the transit
     * vehicles no surviving departure references.
     */
    public static void filter(TransitSchedule schedule, Vehicles transitVehicles,
                              Geometry busAreaOrNull) {
        Set<Id<Vehicle>> usedVehicles = new HashSet<>();
        List<TransitLine> linesToRemove = new ArrayList<>();
        PreparedGeometry busArea = busAreaOrNull == null ? null
                : new PreparedGeometryFactory().create(busAreaOrNull);
        int railRoutes = 0;
        int busRoutes = 0;
        int busDepartures = 0;
        Set<TransitLine> busLines = new HashSet<>();

        for (TransitLine line : schedule.getTransitLines().values()) {
            List<TransitRoute> routesToRemove = new ArrayList<>();
            for (TransitRoute route : line.getRoutes().values()) {
                boolean rail = RAIL_MODE.equals(route.getTransportMode());
                boolean bus = !rail && busArea != null
                        && BUS_MODE.equals(route.getTransportMode())
                        && hasStopInside(route, busArea);
                if (!rail && !bus) {
                    routesToRemove.add(route);
                } else {
                    route.getDepartures().values()
                            .forEach(d -> usedVehicles.add(d.getVehicleId()));
                    if (rail) {
                        railRoutes++;
                    } else {
                        busRoutes++;
                        busDepartures += route.getDepartures().size();
                        busLines.add(line);
                    }
                }
            }
            routesToRemove.forEach(line::removeRoute);
            if (line.getRoutes().isEmpty()) {
                linesToRemove.add(line);
            }
        }
        linesToRemove.forEach(schedule::removeTransitLine);

        // Drop transit vehicles no longer referenced by any surviving departure.
        List<Id<Vehicle>> vehiclesToRemove = new ArrayList<>();
        for (Id<Vehicle> id : transitVehicles.getVehicles().keySet()) {
            if (!usedVehicles.contains(id)) {
                vehiclesToRemove.add(id);
            }
        }
        vehiclesToRemove.forEach(transitVehicles::removeVehicle);

        if (busArea != null) {
            LOG.info("ptBus: schedule filter kept {} rail routes and {} bus routes ({} departures, "
                            + "{} lines) with a stop inside the service area",
                    railRoutes, busRoutes, busDepartures, busLines.size());
        }
    }

    private static boolean hasStopInside(TransitRoute route, PreparedGeometry area) {
        GeometryFactory gf = new GeometryFactory();
        for (TransitRouteStop stop : route.getStops()) {
            Coord c = stop.getStopFacility().getCoord();
            if (area.contains(gf.createPoint(new Coordinate(c.getX(), c.getY())))) {
                return true;
            }
        }
        return false;
    }

    /**
     * Removes the DRT access/egress tag from every stop no rail route serves, so DRT keeps
     * feeding rail stops only once bus routes are live in the schedule
     * ({@code PrepareTransitSchedule.tagIntermodalStops} tags by coordinate alone).
     *
     * @return number of stops that keep the tag
     */
    public static int untagNonRailStops(TransitSchedule schedule, String tagAttribute) {
        Set<Id<TransitStopFacility>> railStops = new HashSet<>();
        for (TransitLine line : schedule.getTransitLines().values()) {
            for (TransitRoute route : line.getRoutes().values()) {
                if (RAIL_MODE.equals(route.getTransportMode())) {
                    route.getStops().forEach(s -> railStops.add(s.getStopFacility().getId()));
                }
            }
        }
        int kept = 0;
        int removed = 0;
        for (TransitStopFacility stop : schedule.getFacilities().values()) {
            if (stop.getAttributes().getAttribute(tagAttribute) == null) {
                continue;
            }
            if (railStops.contains(stop.getId())) {
                kept++;
            } else {
                stop.getAttributes().removeAttribute(tagAttribute);
                removed++;
            }
        }
        LOG.info("ptBus: DRT access/egress tag kept on {} rail stops, removed from {} non-rail stops",
                kept, removed);
        return kept;
    }

    /** File-to-file: read schedule + transit vehicles, filter, write both. */
    public static void run(String scheduleIn, String vehiclesIn, String scheduleOut, String vehiclesOut) {
        run(scheduleIn, vehiclesIn, scheduleOut, vehiclesOut, null);
    }

    /**
     * File-to-file with optional bus: {@code busAreaShp} non-null keeps bus routes touching the
     * area (boundary geometry over all features, EPSG:25832), {@code null} is the rail-only filter.
     */
    public static void run(String scheduleIn, String vehiclesIn, String scheduleOut, String vehiclesOut,
                           String busAreaShp) {
        Config config = ConfigUtils.createConfig();
        config.global().setCoordinateSystem("EPSG:25832");
        config.transit().setTransitScheduleFile(scheduleIn);
        config.transit().setVehiclesFile(vehiclesIn);
        config.transit().setUseTransit(true);
        Scenario scenario = ScenarioUtils.loadScenario(config);

        Geometry busArea = busAreaShp == null ? null
                : GeoUtils.getBoundaryGeometry(GeoFileReader.getAllFeatures(busAreaShp));
        filter(scenario.getTransitSchedule(), scenario.getTransitVehicles(), busArea);

        new TransitScheduleWriter(scenario.getTransitSchedule()).writeFile(scheduleOut);
        new MatsimVehicleWriter(scenario.getTransitVehicles()).writeFile(vehiclesOut);
    }
}
