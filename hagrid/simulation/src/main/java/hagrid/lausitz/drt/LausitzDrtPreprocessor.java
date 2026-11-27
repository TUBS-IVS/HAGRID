package hagrid.lausitz.drt;

import hagrid.core.HagridConfig;
import hagrid.lausitz.DeliveryDistrictBuilder;
import hagrid.core.util.PopulationClipper;
import hagrid.lausitz.drt.stops.DrtStops;
import hagrid.lausitz.drt.stops.StopCoverageReport;
import hagrid.lausitz.drt.stops.VirtualStopGenerator;
import hagrid.lausitz.freight.LausitzFreightPreprocessor;
import hagrid.lausitz.freight.LmdDemandReader;
import hagrid.lausitz.shareduse.ParcelAgentGenerator;
import hagrid.lausitz.shareduse.ParcelDemandProvenance;
import hagrid.lausitz.simulation.FreezeLinks;
import hagrid.core.simulation.HAGRIDSimulationConfig;
import hagrid.core.util.GeoUtils;
import hagrid.core.util.Delivery;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.locationtech.jts.geom.Geometry;
import org.matsim.api.core.v01.Coord;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.TransportMode;
import org.matsim.api.core.v01.network.Link;
import org.matsim.api.core.v01.network.Network;
import org.matsim.api.core.v01.population.Person;
import org.matsim.api.core.v01.population.Population;
import org.matsim.core.network.NetworkUtils;
import org.matsim.core.network.algorithms.TransportModeNetworkFilter;
import org.matsim.core.network.io.NetworkWriter;
import org.matsim.core.config.ConfigUtils;
import org.matsim.core.population.PopulationUtils;
import org.matsim.core.scenario.ScenarioUtils;
import org.matsim.core.utils.gis.GeoFileReader;
import org.matsim.pt.transitSchedule.api.TransitSchedule;
import org.matsim.pt.transitSchedule.api.TransitScheduleReader;
import org.matsim.run.prepare.PrepareNetwork;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Produces the three run-scoped DRT input files for a passenger-only Lausitz DRT run:
 * <ol>
 *   <li>DRT-augmented network — full network with {@code drt} added to car links inside
 *       the service area, after {@code MultimodalNetworkCleaner(drt)};</li>
 *   <li>Clipped passenger population — persons whose home is inside the service area,
 *       {@code person} subpopulation only (freight agents dropped);</li>
 *   <li>DVRP fleet file — generated with the configured fleet size.</li>
 * </ol>
 *
 * <p>Uses {@link org.matsim.run.prepare.PrepareNetwork#prepareDrtNetwork} (matsim-lausitz
 * native helper) to add {@code drt} to the full network in place, so the full network
 * link count is preserved.</p>
 */
public final class LausitzDrtPreprocessor {

    private static final Logger LOG = LogManager.getLogger(LausitzDrtPreprocessor.class);

    private LausitzDrtPreprocessor() {}

    /**
     * The fleet's service times ({@code t_0}, {@code t_1}) and, with the DRT operating window on, the
     * bound and reserve {@code t_1} was computed from (null when off).
     */
    record FleetTimes(double serviceBegin, double serviceEnd, ServiceWindow.Bounds bounds) {
    }

    /** Resolves the fleet times once the DRT subnetwork and the depot links are known. */
    @FunctionalInterface
    interface FleetTimesSource {
        FleetTimes resolve(Network drtSubNet, Geometry area, Map<Id<Link>, Id<Link>> ownDepotByStartLink);
    }

    /**
     * The fleet times of the operating window (spec 2026-11-17 section 7.2): off ({@code lastPickup}
     * 86400) gives today's {@code (0, 86400)} without computing anything; on gives {@code t_0 =
     * requestOpen}, {@code t_1 = lastPickup + maxJourneyBound + returnReserve} with the bounds of
     * {@link ReturnReserveCalculator#bounds} over v2's conservative travel time (free flow).
     */
    static FleetTimesSource windowTimes(double requestOpen, double lastPickup) {
        return windowTimes(requestOpen, lastPickup, "");
    }

    /**
     * As {@link #windowTimes(double, double)}, with the conservative travel time of {@code backgroundTraffic}
     * ({@link ReturnReserveCalculator#conservativeTravelTime}): off (empty) = free flow, on = per link the
     * maximum of the C2 daily-max slot, the C2 jsprit mean and free flow (Teilplan C task C3).
     */
    static FleetTimesSource windowTimes(double requestOpen, double lastPickup, String backgroundTraffic) {
        return (drtSubNet, area, ownDepots) -> {
            if (!ServiceWindow.isOn(lastPickup)) {
                return new FleetTimes(ServiceWindow.OFF.requestOpen(), ServiceWindow.OFF.vehicleServiceEnd(), null);
            }
            ServiceWindow.Bounds b = ReturnReserveCalculator.bounds(drtSubNet, area, ownDepots,
                    ReturnReserveCalculator.conservativeTravelTime(backgroundTraffic));
            ServiceWindow w = ServiceWindow.of(requestOpen, lastPickup, b.maxJourneyBoundS(), b.returnReserveS());
            LOG.info("DRT service window: requests {}-{} s, journey bound {} s, return reserve {} s ({}) -> fleet t_1 {} s",
                    w.requestOpen(), w.lastPickup(), b.maxJourneyBoundS(), b.returnReserveS(),
                    ReturnReserveCalculator.conservativeFor(backgroundTraffic).label(), w.vehicleServiceEnd());
            return new FleetTimes(w.requestOpen(), w.vehicleServiceEnd(), b);
        };
    }

    /**
     * Core entry point: produces drt-network, clipped plans and fleet from explicit paths.
     *
     * @param rawNetwork     path to the full (un-clipped) MATSim network XML
     * @param rawPlans       path to the full passenger plans XML
     * @param serviceAreaShp path to the DRT service-area shapefile
     * @param depotCsv       path to the LMD depot CSV ({@code provider;x;y} header, one depot per row)
     * @param drtNetworkOut  output path for the drt-augmented network
     * @param plansOut       output path for the clipped person plans
     * @param fleetOut       output path for the DVRP fleet file; null = no fleet file at all (runner key
     *                       {@code drtOff}, the control run without DRT; {@code fleetSize} is then ignored)
     * @param fleetSize      number of DRT vehicles
     * @param capacity       seating capacity per vehicle
     * @param serviceBegin   service-window start (seconds from midnight)
     * @param serviceEnd     service-window end   (seconds from midnight)
     */
    public static void run(String rawNetwork, String rawPlans, String serviceAreaShp, String depotCsv,
                           String drtNetworkOut, String plansOut, String fleetOut,
                           int fleetSize, int capacity, double serviceBegin, double serviceEnd) {
        run(rawNetwork, rawPlans, serviceAreaShp, depotCsv, drtNetworkOut, plansOut, fleetOut, fleetSize, capacity,
                (drtSubNet, area, ownDepots) -> new FleetTimes(serviceBegin, serviceEnd, null));
    }

    /** As the 11-arg core, with the fleet times resolved by {@code times} on the DRT subnetwork. */
    static FleetTimes run(String rawNetwork, String rawPlans, String serviceAreaShp, String depotCsv,
                          String drtNetworkOut, String plansOut, String fleetOut,
                          int fleetSize, int capacity, FleetTimesSource times) {
        return run(rawNetwork, rawPlans, serviceAreaShp, depotCsv, drtNetworkOut, plansOut, fleetOut, fleetSize,
                capacity, times, null, null);
    }

    /**
     * As above, plus the switch {@code fixFreezeLinks} (Teilplan C task C10b): {@code freezeRule} non-null lengthens
     * the QSim freeze links of the raw network right after reading it ({@link FreezeLinks#patch}), before anything
     * else is derived from it (DRT network file, fleet depots, service-window bounds, virtual stops, parcel links),
     * and writes the list of lengthened links to {@code freezeCsv}. {@code null} = the network as read (the state
     * before the key).
     */
    static FleetTimes run(String rawNetwork, String rawPlans, String serviceAreaShp, String depotCsv,
                          String drtNetworkOut, String plansOut, String fleetOut,
                          int fleetSize, int capacity, FleetTimesSource times,
                          FreezeLinks.Rule freezeRule, Path freezeCsv) {

        // 1. Read the full network.
        var net = NetworkUtils.readNetwork(rawNetwork);
        if (freezeRule != null) {
            FreezeLinks.Result patched = FreezeLinks.patch(net, freezeRule);
            FreezeLinks.writeCsv(patched, freezeCsv);
            LOG.info("fixFreezeLinks: {} links lengthened -> {}", patched.count(), freezeCsv);
        }

        // 2. Add drt mode to car links inside the service area (FULL net preserved).
        //    PrepareNetwork.prepareDrtNetwork mutates `net` in place:
        //    - adds "drt" to car links whose endpoint nodes lie inside the shape,
        //    - then runs MultimodalNetworkCleaner(drt) on the same network.
        PrepareNetwork.prepareDrtNetwork(net, serviceAreaShp);
        new NetworkWriter(net).write(drtNetworkOut);

        // 3. Load the service-area geometry for population clipping.
        var area = GeoUtils.getBoundaryGeometry(GeoFileReader.getAllFeatures(serviceAreaShp));

        // 4. Read the full population.
        var pop = PopulationUtils.readPopulation(rawPlans);

        // 5. Clip to service area, then keep only "person" subpopulation.
        var clipped = PopulationClipper.clip(pop, area);
        List<Person> toRemove = new ArrayList<>();
        for (Person person : clipped.getPersons().values()) {
            String subpop = PopulationUtils.getSubpopulation(person);
            if (!"person".equals(subpop)) {
                toRemove.add(person);
            }
        }
        toRemove.forEach(p -> clipped.removePerson(p.getId()));
        PopulationUtils.writePopulation(clipped, plansOut);

        // 6. Build a drt-only subnetwork view so vehicles are anchored only on drt-mode links.
        //    The full network is already written to drtNetworkOut above (D3 — no clip).
        Network drtSubNet = NetworkUtils.createNetwork();
        new TransportModeNetworkFilter(net).filter(drtSubNet, Set.of(TransportMode.drt));
        List<Coord> depots = DrtDepotReader.readCoords(Path.of(depotCsv));
        // every vehicle starts on its depot's link, so that link is its own depot (homing target)
        Map<Id<Link>, Id<Link>> ownDepotByStartLink = new LinkedHashMap<>();
        for (Id<Link> depotLink : DrtFleetGenerator.depotLinks(drtSubNet, depots)) {
            ownDepotByStartLink.put(depotLink, depotLink);
        }
        FleetTimes fleetTimes = times.resolve(drtSubNet, area, ownDepotByStartLink);
        if (fleetOut == null) {
            // drtOff: network and plans exactly as with DRT (same scenario), but no fleet
            LOG.info("drtOff: no DRT fleet file written (control run without DRT)");
            return fleetTimes;
        }
        DrtFleetGenerator.writeFromDepots(drtSubNet, depots, fleetSize, capacity,
                fleetTimes.serviceBegin(), fleetTimes.serviceEnd(), Path.of(fleetOut));
        return fleetTimes;
    }

    /**
     * Extended entry point: produces drt-network, clipped plans and fleet (via the 11-arg
     * overload), and additionally writes the rail-only filtered transit schedule + transit
     * vehicles when a raw schedule path is supplied.
     *
     * <p>Callers that do not need the rail artifacts can pass {@code null} (or a blank string)
     * for {@code rawSchedule}; in that case the schedule-filtering step is skipped and the
     * existing 11-arg {@code run(...)} behaviour is preserved.</p>
     *
     * @param rawNetwork        path to the full (un-clipped) MATSim network XML
     * @param rawPlans          path to the full passenger plans XML
     * @param serviceAreaShp    path to the DRT service-area shapefile
     * @param depotCsv          path to the LMD depot CSV ({@code provider;x;y} header)
     * @param drtNetworkOut     output path for the drt-augmented network
     * @param plansOut          output path for the clipped person plans
     * @param fleetOut          output path for the DVRP fleet file
     * @param rawSchedule       path to the raw (unfiltered) MATSim transit schedule XML,
     *                          or {@code null} / blank to skip rail filtering
     * @param rawTransitVehicles path to the raw transit vehicles XML
     * @param railScheduleOut   output path for the rail-only filtered transit schedule
     * @param railVehiclesOut   output path for the rail-only filtered transit vehicles
     * @param fleetSize         number of DRT vehicles
     * @param capacity          seating capacity per vehicle
     * @param serviceBegin      service-window start (seconds from midnight)
     * @param serviceEnd        service-window end   (seconds from midnight)
     */
    public static void run(String rawNetwork, String rawPlans, String serviceAreaShp, String depotCsv,
                           String drtNetworkOut, String plansOut, String fleetOut,
                           String rawSchedule, String rawTransitVehicles,
                           String railScheduleOut, String railVehiclesOut,
                           int fleetSize, int capacity, double serviceBegin, double serviceEnd) {
        run(rawNetwork, rawPlans, serviceAreaShp, depotCsv, drtNetworkOut, plansOut, fleetOut,
                rawSchedule, rawTransitVehicles, railScheduleOut, railVehiclesOut,
                fleetSize, capacity, serviceBegin, serviceEnd, false);
    }

    /**
     * As the 15-arg overload; {@code ptBus} additionally keeps bus routes with a stop inside the
     * service area in the filtered schedule (switch {@code ptBus}, spec 2026-11-17 section 4.1).
     */
    public static void run(String rawNetwork, String rawPlans, String serviceAreaShp, String depotCsv,
                           String drtNetworkOut, String plansOut, String fleetOut,
                           String rawSchedule, String rawTransitVehicles,
                           String railScheduleOut, String railVehiclesOut,
                           int fleetSize, int capacity, double serviceBegin, double serviceEnd,
                           boolean ptBus) {
        run(rawNetwork, rawPlans, serviceAreaShp, depotCsv, drtNetworkOut, plansOut, fleetOut,
                rawSchedule, rawTransitVehicles, railScheduleOut, railVehiclesOut, fleetSize, capacity,
                (drtSubNet, area, ownDepots) -> new FleetTimes(serviceBegin, serviceEnd, null), ptBus);
    }

    /** As the 16-arg overload, with the fleet times resolved by {@code times}. */
    static FleetTimes run(String rawNetwork, String rawPlans, String serviceAreaShp, String depotCsv,
                          String drtNetworkOut, String plansOut, String fleetOut,
                          String rawSchedule, String rawTransitVehicles,
                          String railScheduleOut, String railVehiclesOut,
                          int fleetSize, int capacity, FleetTimesSource times, boolean ptBus) {
        return run(rawNetwork, rawPlans, serviceAreaShp, depotCsv, drtNetworkOut, plansOut, fleetOut, rawSchedule,
                rawTransitVehicles, railScheduleOut, railVehiclesOut, fleetSize, capacity, times, ptBus, null, null);
    }

    /** As above, plus the switch {@code fixFreezeLinks} (task C10b; {@code null} rule = off). */
    static FleetTimes run(String rawNetwork, String rawPlans, String serviceAreaShp, String depotCsv,
                          String drtNetworkOut, String plansOut, String fleetOut,
                          String rawSchedule, String rawTransitVehicles,
                          String railScheduleOut, String railVehiclesOut,
                          int fleetSize, int capacity, FleetTimesSource times, boolean ptBus,
                          FreezeLinks.Rule freezeRule, Path freezeCsv) {

        // network + population + fleet exactly as before
        FleetTimes fleetTimes = run(rawNetwork, rawPlans, serviceAreaShp, depotCsv, drtNetworkOut, plansOut,
                fleetOut, fleetSize, capacity, times, freezeRule, freezeCsv);

        // rail-only transit artifacts (skip if no schedule supplied — DRT-only path)
        if (rawSchedule != null && !rawSchedule.isBlank()) {
            RailScheduleFilter.run(rawSchedule, rawTransitVehicles, railScheduleOut, railVehiclesOut,
                    ptBus ? serviceAreaShp : null);
        }
        return fleetTimes;
    }

    /**
     * Convenience overload: binds all paths and parameters from a {@link HAGRIDSimulationConfig}.
     * Creates the run output directory before writing.
     *
     * @param cfg scenario configuration
     * @throws IOException if the run directory cannot be created
     */
    public static void run(HAGRIDSimulationConfig cfg) throws IOException {
        // The three DRT inputs are written under the run directory
        // (hagrid-output/{RUN_ID}/), which is the PARENT of getDrtNetworkClipped() —
        // NOT cfg.getOutputDirectory() (that is the deeper hagrid-matsim-output/
        // {RUN_ID}_iter.._jsprit.. dir, created later by the Controler). Create the
        // directory that actually holds the output files, or NetworkWriter fails with
        // FileNotFoundException ("path not found").
        Path runDir = Path.of(cfg.getDrtNetworkClipped()).getParent();
        if (runDir != null) {
            Files.createDirectories(runDir);
        }

        // Shared-Use (cargo hitching) repurposes 2 of the base vehicle's seats for parcel
        // volume; every other concept keeps the full base-vehicle seat count (rev. 2026-07-20 —
        // Baseline base vehicle is now 10 seats, see SharedUse.BASE_SEATS javadoc). The rule
        // lives in DrtInputsFingerprint so the staleness guard derives it from the same place.
        HagridConfig.Scenario scenario = HagridConfig.Scenario.parse(cfg.getConcept());
        boolean sharedUse = scenario == HagridConfig.Scenario.DRT_SHAREDUSE;
        int capacity = DrtInputsFingerprint.expectedCapacity(cfg);

        // Service times of the fleet: one source for the fleet file and the run (ServiceWindow.forRun
        // reads the bounds written to the fingerprint below). Off: (0, 86400) as before the keys.
        // drtOff (spec 4.11, task C9): no fleet file. A fleet file left by an earlier DRT preparation of the same
        // run id is removed, so the run directory cannot suggest a fleet the run does not have.
        if (cfg.isDrtOff() && Files.deleteIfExists(Path.of(cfg.getDrtFleetFile()))) {
            LOG.info("drtOff: removed the stale DRT fleet file {} of an earlier preparation", cfg.getDrtFleetFile());
        }
        // fixFreezeLinks (task C10b): the rule of the base config's qsim group (the run checks its composed qsim
        // config against the prepared network). Off: a list left by an earlier preparation of the same run id is
        // removed, so the run directory cannot suggest a patch the network does not have.
        FreezeLinks.Rule freezeRule = cfg.isFixFreezeLinks() ? FreezeLinks.ruleOfConfig(cfg.getLausitzBaseConfig()) : null;
        if (!cfg.isFixFreezeLinks() && Files.deleteIfExists(Path.of(cfg.getFreezeLinksCsv()))) {
            LOG.info("fixFreezeLinks off: removed the stale list {} of an earlier preparation", cfg.getFreezeLinksCsv());
        }
        FleetTimes fleetTimes = run(
                cfg.getLausitzNetworkRaw(),
                cfg.getPassengerPlansRaw(),
                cfg.getDrtServiceAreaShapefile(),
                cfg.getLmdDepotCsv(),
                cfg.getDrtNetworkClipped(),
                cfg.getPassengerPlansClipped(),
                cfg.isDrtOff() ? null : cfg.getDrtFleetFile(),
                cfg.getLausitzTransitScheduleRaw(),
                cfg.getLausitzTransitVehiclesRaw(),
                cfg.getRailScheduleFiltered(),
                cfg.getRailTransitVehiclesFiltered(),
                cfg.getFleetSize(),
                capacity,
                windowTimes(cfg.getDrtRequestOpenS(), cfg.getDrtLastPickupS(), cfg.getBackgroundTraffic()),
                cfg.isPtBus(),
                freezeRule,
                Path.of(cfg.getFreezeLinksCsv())
        );

        // Shared-Use only: inject the parcel subpopulation into the just-written, person-only
        // clipped plans. Post-step (re-read + re-write) rather than threading through the 15-arg
        // overload, since the person-filter (removing every non-"person" subpopulation) lives
        // inside the 11-arg run(...) above and would otherwise strip the parcel-persons right
        // back out.
        if (sharedUse && cfg.isNoParcels()) {
            LOG.info("SHAREDUSE noParcels=true: skipping parcel injection (8-seat DRT leakage "
                    + "control for the χ→0 validation) - {} stays person-only.",
                    cfg.getPassengerPlansClipped());
        } else if (sharedUse) {
            Population pop = PopulationUtils.readPopulation(cfg.getPassengerPlansClipped());
            // cfg.getDrtNetworkClipped() is the FULL augmented network (drt added only to
            // eligible in-area links, and MultimodalNetworkCleaner(drt) may have stripped some
            // of those again for connectivity) - snapping parcels against it directly with the
            // mode-agnostic getNearestLinkExactly risks landing a parcel activity on a link DVRP
            // can't service. Filter down to the drt-only subnetwork first, mirroring the
            // existing fleet-anchoring pattern above (TransportModeNetworkFilter -> drtSubNet).
            Network fullNet = NetworkUtils.readNetwork(cfg.getDrtNetworkClipped());
            Network drtNet = NetworkUtils.createNetwork();
            new TransportModeNetworkFilter(fullNet).filter(drtNet, Set.of(TransportMode.drt));
            Geometry area = GeoUtils.getBoundaryGeometry(
                    GeoFileReader.getAllFeatures(cfg.getDrtServiceAreaShapefile()));
            Map<String, Coord> depotCoords =
                    DrtDepotReader.readBySite(Path.of(cfg.getLmdDepotCsv()));
            // Clip BEFORE districting so 1c and 1d district the identical delivery set (D9).
            List<Delivery> clipped = LausitzFreightPreprocessor.clipToArea(
                    LmdDemandReader.readAndGroup(cfg.getLmdDemandShapefile()), area)
                    .values().stream().flatMap(List::stream).toList();
            List<DeliveryDistrictBuilder.District> districts = DeliveryDistrictBuilder.build(
                    clipped,
                    DeliveryDistrictBuilder.selectOpenDepots(depotCoords, cfg.getOpenDepots()),
                    Integer.MAX_VALUE);   // 1c never splits (spec D8) - maxJobsPerDistrict is a 1d-only concept
            // drtStops=virtual: door access - the router uses exactly these links, so yard-gate stops are
            // shifted to a neighbour link instead of dropped (spec 4.7); door: as before the key
            ParcelAgentGenerator.Result r = ParcelAgentGenerator.generate(
                    districts, area, drtNet, pop, 4711L, cfg.isVirtualStops(),
                    ParcelAgentGenerator.SubmitOrder.fromKey(cfg.getParcelSubmitOrder()));
            LOG.info("SHAREDUSE: injected {} parcel-persons ({} parcels) into {}",
                    r.personsAdded(), r.parcels(), cfg.getPassengerPlansClipped());
            PopulationUtils.writePopulation(pop, cfg.getPassengerPlansClipped());
            // The preprocessing losses have to be written down here or they are gone: a stop
            // dropped at its own yard gate never becomes an agent, so no plan and no event
            // mentions its parcels and the KPI layer cannot reconstruct them. Without this the
            // 1c delivery rate can only be stated on the INJECTED base, where it reads 100 % and
            // is indistinguishable from the Baseline's 100 % on the full demand base
            // (spec 2026-08-25 section 3).
            Path provenance = ParcelDemandProvenance.pathFor(
                    Path.of(cfg.getPassengerPlansClipped()), cfg.getRunId());
            ParcelDemandProvenance.write(provenance, r);
            LOG.info("SHAREDUSE: {} parcels offered, {} injected, {} dropped at their own depot "
                    + "link, {} clipped outside the area -> {}",
                    r.parcelsOffered(), r.parcels(), r.skippedSameLinkParcels(),
                    r.clippedOutsideParcels(), provenance);
        }

        // drtStops=virtual (spec 4.3): the passengers' virtual stops and their coverage report, after the
        // parcel step so the report reads the final population (it skips the parcel agents). Not with door:
        // no stop file, no report (the state before the key).
        if (cfg.isVirtualStops()) {
            writeVirtualStops(cfg);
        }

        // Record WHAT these artifacts were built from. The run id encodes only
        // CONCEPT_date[_tag], so without this a later run with a different fleetSize /
        // seat count / noParcels setting would silently reuse them; validateInputFiles()
        // compares this fingerprint and aborts on drift.
        Path fingerprint = Path.of(cfg.getDrtInputsFingerprint());
        DrtInputsFingerprint.write(cfg, fingerprint, fleetTimes.bounds());
        LOG.info("DRT inputs fingerprint (fleetSize={}, capacity={}, noParcels={}) -> {}",
                cfg.getFleetSize(), capacity, cfg.isNoParcels(), fingerprint);
    }

    /**
     * {@code drtStops=virtual}: {@link VirtualStopGenerator} over the DRT subnetwork, the service area and the
     * filtered transit schedule just written (its bus stops; absent on the DRT-only path), written to
     * {@code cfg.getDrtStopsFile()}; then the {@link StopCoverageReport} of the written population with the
     * run's {@code drtPaxMaxWalkM}. The transit schedule itself is not touched (B1).
     */
    static VirtualStopGenerator.Result writeVirtualStops(HAGRIDSimulationConfig cfg) {
        Network fullNet = NetworkUtils.readNetwork(cfg.getDrtNetworkClipped());
        Network drtNet = NetworkUtils.createNetwork();
        new TransportModeNetworkFilter(fullNet).filter(drtNet, Set.of(TransportMode.drt));
        Geometry area = GeoUtils.getBoundaryGeometry(GeoFileReader.getAllFeatures(cfg.getDrtServiceAreaShapefile()));
        TransitSchedule schedule = null;
        if (Files.exists(Path.of(cfg.getRailScheduleFiltered()))) {
            var scenario = ScenarioUtils.createScenario(ConfigUtils.createConfig());
            new TransitScheduleReader(scenario).readFile(cfg.getRailScheduleFiltered());
            schedule = scenario.getTransitSchedule();
        }
        VirtualStopGenerator.Result stops = VirtualStopGenerator.run(drtNet, area, schedule, DrtStops.MAX_SPACING_M);
        VirtualStopGenerator.write(stops.stops(), Path.of(cfg.getDrtStopsFile()));
        LOG.info("drtStops=virtual: {} virtual stops -> {}", stops.stops().size(), cfg.getDrtStopsFile());
        Population pop = PopulationUtils.readPopulation(cfg.getPassengerPlansClipped());
        StopCoverageReport.write(pop, stops, area, cfg.getDrtPaxMaxWalkM(), Path.of(cfg.getDrtStopCoverageReport()));
        return stops;
    }
}
