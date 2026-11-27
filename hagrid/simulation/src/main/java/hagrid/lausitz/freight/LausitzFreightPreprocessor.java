package hagrid.lausitz.freight;

import com.graphhopper.jsprit.core.algorithm.VehicleRoutingAlgorithm;
import com.graphhopper.jsprit.core.problem.VehicleRoutingProblem;
import com.graphhopper.jsprit.core.problem.solution.VehicleRoutingProblemSolution;
import com.graphhopper.jsprit.core.util.Solutions;

import hagrid.lausitz.DeliveryDistrictBuilder;
import hagrid.lausitz.DepotNetwork;
import hagrid.lausitz.drt.DrtDepotReader;
import hagrid.lausitz.modular.Modular;
import hagrid.lausitz.modular.ModularVehicleTypes;
import hagrid.lausitz.simulation.FreezeLinks;
import hagrid.core.util.GeoUtils;
import hagrid.core.util.Delivery;
import hagrid.core.routing.HAGRIDRouterUtils;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.locationtech.jts.geom.Coordinate;
import org.locationtech.jts.geom.Geometry;
import org.locationtech.jts.geom.GeometryFactory;
import org.matsim.api.core.v01.Coord;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.Scenario;
import org.matsim.api.core.v01.TransportMode;
import org.matsim.api.core.v01.network.Link;
import org.matsim.api.core.v01.network.Network;
import org.matsim.core.config.Config;
import org.matsim.core.config.ConfigUtils;
import org.matsim.core.network.NetworkUtils;
import org.matsim.core.network.algorithms.NetworkCleaner;
import org.matsim.core.network.algorithms.TransportModeNetworkFilter;
import org.matsim.core.router.util.TravelTime;
import org.matsim.core.scenario.ScenarioUtils;
import org.matsim.core.utils.gis.GeoFileReader;
import org.matsim.freight.carriers.*;
import org.matsim.freight.carriers.jsprit.MatsimJspritFactory;
import org.matsim.freight.carriers.jsprit.NetworkBasedTransportCosts;
import org.matsim.freight.carriers.jsprit.NetworkRouter;
import org.matsim.vehicles.VehicleType;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

/**
 * Lausitz dedicated-LMD preprocessor: PANDA demand + per-LSP synthetic depots -> one carrier per LSP
 * -> offline jsprit routing -> routed carrier XML. Reuses the MATSim freight API + van vehicle-types
 * data + the HAGRID service-duration model; deliberately bypasses the Hannover Guice pipeline
 * (region filter / PLZ split / lockers / supply / white-label).
 */
public final class LausitzFreightPreprocessor {

    private static final Logger LOG = LogManager.getLogger(LausitzFreightPreprocessor.class);

    /** Reused for the service-area point-in-polygon clip (mirrors {@code DrtNetworkPreparer}). */
    private static final GeometryFactory GEOMETRY_FACTORY = new GeometryFactory();

    /** HAGRID defaults (minutes), reused for comparability with the Hannover LMD. */
    private static final int DURATION_PER_PARCEL_MIN = 2;
    private static final int MAX_DURATION_PER_STOP_MIN = 15;

    /** Base seed for the per-provider missed-delivery RNG (deterministic, reproducible across runs). */
    private static final long MISSED_DELIVERY_SEED = 4711L;

    /**
     * Base seed for the per-provider tour-retime RNG ({@link LmdTourRetimer}). Separate from
     * {@link #MISSED_DELIVERY_SEED} so the retime draws never shift the missed-delivery overlay.
     */
    private static final long TOUR_RETIME_SEED = 20260730L;

    /**
     * Dispatch waves: mirrors HAGRID CEP {@code VehicleSchedule.SIMPLE_STAGGERED}.
     * One vehicle per van type is created at each hour so jsprit can assign morning
     * and afternoon demand to the appropriate wave instead of all starting at 08:00.
     */
    private static final List<Integer> DISPATCH_HOURS = List.of(8, 14);

    private LausitzFreightPreprocessor() {}

    /**
     * Derives the routable car sub-network from a (possibly network-with-pt) full network:
     * keeps only links allowing {@link TransportMode#car}, then runs {@link NetworkCleaner}
     * so only the largest strongly-connected car component survives.
     *
     * <p>Without this, depots and delivery points snap (via {@code getNearestLinkExactly}) onto
     * {@code pt_*}/{@code pt_regio_*} PT-only links, and every jsprit routing to/from them runs a
     * full failing SpeedyALT search → thousands of {@code "no route found"} warnings and a multi-hour
     * grind at higher jsprit iteration counts. Mirrors what {@code LausitzDrtPreprocessor} does for
     * the {@code drt} mode.
     */
    public static Network carNetwork(Network full) {
        Network car = NetworkUtils.createNetwork();
        new TransportModeNetworkFilter(full).filter(car, java.util.Set.of(TransportMode.car));
        new NetworkCleaner().run(car);
        return car;
    }

    /**
     * Step 1 of the preprocessing: the network file of {@code in}, with the QSim freeze links lengthened when
     * {@code freezeRule} is set (switch {@code fixFreezeLinks}, Task C10b - on the full network, whose
     * {@code effectiveCellSize} the QSim uses), reduced to the routable car sub-network ({@link #carNetwork}).
     * The rule must be the one whose key {@code in} carries, so the cache key describes what was routed on.
     */
    static Network routingNetwork(LmdPreprocessInputs in, FreezeLinks.Rule freezeRule) {
        String key = freezeRule == null ? null : freezeRule.key();
        if (!java.util.Objects.equals(key, in.networkPatch())) {
            throw new IllegalArgumentException("networkPatch " + in.networkPatch() + " of the cache key does not match"
                    + " the freeze-link rule " + key);
        }
        Config config = ConfigUtils.createConfig();
        config.network().setInputFile(in.network().toString());
        Scenario scenario = ScenarioUtils.loadScenario(config);
        if (freezeRule != null) {
            FreezeLinks.patch(scenario.getNetwork(), freezeRule);
        }
        return carNetwork(scenario.getNetwork());
    }

    /** Backwards-compatible entry point: no service-area clip (delivers every PANDA segment). */
    public static void run(String demandShp, String depotCsv, String networkFile,
                           String vehicleTypesFile, String carriersOut, int jspritIterations) {
        run(demandShp, depotCsv, networkFile, vehicleTypesFile, carriersOut, jspritIterations, null);
    }

    /**
     * Routes the LMD carriers, optionally clipping the parcel demand to a service-area shapefile.
     *
     * <p>When {@code serviceAreaShp} is non-blank, deliveries whose drop point lies OUTSIDE the area
     * are dropped before routing, so the LMD delivery footprint matches the DRT service area exactly
     * (single source of truth — same shapefile both concepts use). Without it LMD delivers to every
     * PANDA segment incl. outliers (e.g. Ruhland) that the clipped DRT network cannot reach, which
     * makes the two baselines cover different geography. Pass {@code null}/blank to keep the legacy
     * "deliver everywhere" behaviour (e.g. standalone freight runs / tests).
     */
    public static void run(String demandShp, String depotCsv, String networkFile,
                           String vehicleTypesFile, String carriersOut, int jspritIterations,
                           String serviceAreaShp) {
        run(demandShp, depotCsv, networkFile, vehicleTypesFile, carriersOut, jspritIterations,
                serviceAreaShp, null);
    }

    /**
     * Same as {@link #run(String, String, String, String, String, int, String)} with the jsprit
     * result cache ({@link JspritPlanCache}, spec 2026-10-01): steps 1-4 always run, steps 5-6
     * (jsprit routing and writing) are skipped when this machine already computed exactly this
     * result. {@code cacheDir == null} turns the cache off.
     *
     * @return what the cache did, for {@code run_metadata.json}
     */
    public static JspritCacheResult run(String demandShp, String depotCsv, String networkFile,
                                        String vehicleTypesFile, String carriersOut, int jspritIterations,
                                        String serviceAreaShp, Path cacheDir) {
        return run(demandShp, depotCsv, networkFile, vehicleTypesFile, carriersOut, jspritIterations,
                serviceAreaShp, cacheDir, null);
    }

    /**
     * Same as {@link #run(String, String, String, String, String, int, String, Path)} with the switch
     * {@code backgroundTraffic} (Task C5): when set (a C2 output directory), jsprit plans on the congested static
     * link travel times of its {@code jsprit_link_tt.csv} ({@link CongestedStaticTravelTime}, masked by the
     * service area); absent or blank, the freight default free flow - byte-identical to the state before.
     */
    public static JspritCacheResult run(String demandShp, String depotCsv, String networkFile,
                                        String vehicleTypesFile, String carriersOut, int jspritIterations,
                                        String serviceAreaShp, Path cacheDir, String backgroundTraffic) {
        return run(demandShp, depotCsv, networkFile, vehicleTypesFile, carriersOut, jspritIterations, serviceAreaShp,
                cacheDir, backgroundTraffic, null);
    }

    /**
     * Same as {@link #run(String, String, String, String, String, int, String, Path, String)} with the switch
     * {@code fixFreezeLinks} (Task C10b): {@code freezeRule} non-null lengthens the QSim freeze links of the network
     * before routing ({@link FreezeLinks#patch}, the same rule PrepareLausitzDrtInputs applies to the DRT network the
     * QSim reads) and enters the cache key; {@code null} = the network as read, byte-identical to the state before.
     */
    public static JspritCacheResult run(String demandShp, String depotCsv, String networkFile,
                                        String vehicleTypesFile, String carriersOut, int jspritIterations,
                                        String serviceAreaShp, Path cacheDir, String backgroundTraffic,
                                        FreezeLinks.Rule freezeRule) {
        JspritPlanCache cache = JspritPlanCache.fromSystem(cacheDir);   // a typo in -Dhagrid.jsprit.cache fails here
        LmdPreprocessInputs in = LmdPreprocessInputs.baseline(demandShp, depotCsv, networkFile,
                vehicleTypesFile, jspritIterations, serviceAreaShp)
                .withBackgroundProfile(CongestedStaticTravelTime.profile(backgroundTraffic, serviceAreaShp))
                .withNetworkPatch(freezeRule == null ? null : freezeRule.key());
        // hashed BEFORE step 1 reads anything; produce() hashes again and refuses the cache on a change
        JspritCacheKey keyBeforeReading = cache.keyBeforeReading(in);

        // 1. network — route only on the connected car sub-network. The raw Lausitz network is a
        //    network-with-pt; leaving pt_*/pt_regio_* links in traps depot/service snapping and makes
        //    jsprit grind for hours on failing routes (see carNetwork()).
        Network network = routingNetwork(in, freezeRule);

        // 2. van vehicle types
        CarrierVehicleTypes vehicleTypes = new CarrierVehicleTypes();
        new CarrierVehicleTypeReader(vehicleTypes).readFile(in.vehicleTypes().toString());
        VehicleType[] vans = vehicleTypes.getVehicleTypes().values().toArray(new VehicleType[0]);
        if (vans.length == 0) {
            throw new IllegalStateException("No van vehicle types loaded from " + in.vehicleTypes());
        }

        // 3. demand -> per-LSP deliveries ; depots -> per-LSP link
        Map<String, List<Delivery>> byProvider = LmdDemandReader.readAndGroup(in.demandShp().toString());
        if (in.serviceAreaShp() != null) {
            byProvider = clipToServiceArea(byProvider, in.serviceAreaShp().toString());
        }
        Map<String, Id<Link>> depots = LmdDepotLoader.load(in.depotCsv().toString(), network);

        // 4. one carrier per demanded LSP, anchored at its depot
        Carriers carriers = new Carriers();
        for (Map.Entry<String, List<Delivery>> e : byProvider.entrySet()) {
            String provider = e.getKey();
            Id<Link> depot = depots.get(provider);
            if (depot == null) {
                throw new IllegalStateException("No depot for provider with demand: " + provider);
            }
            // Per-provider deterministic RNG so the missed-delivery overlay is reproducible
            // independent of the (unordered) byProvider iteration order.
            Random missedRng = new Random(MISSED_DELIVERY_SEED + provider.hashCode());
            Carrier carrier = LmdCarrierBuilder.build(provider, e.getValue(), depot, network, vans,
                    DURATION_PER_PARCEL_MIN, MAX_DURATION_PER_STOP_MIN, DISPATCH_HOURS, missedRng);
            CarriersUtils.setJspritIterations(carrier, Math.max(1, in.jspritIterations()));
            carriers.addCarrier(carrier);
        }

        // 5.+6. route each carrier offline with HAGRID's custom jsprit algorithm (see routeWithDurationCap),
        //    stagger the INFINITE-fleet clone tours onto individual per-tour departures (LmdTourRetimer;
        //    root cause 2026-07-30: all clones of a template share one jittered second) and write the
        //    routed carriers - or, on a cache hit, read the cached file at this very point and copy it.
        try {
            return cache.produce(in, keyBeforeReading, Path.of(carriersOut),
                    cached -> {
                        Carriers replayed = new Carriers();
                        new CarrierPlanXmlReader(replayed, vehicleTypes).readFile(cached.toString());
                        warnUnassignedOnCacheHit(replayed);
                    },
                    target -> {
                        routeWithDurationCap(carriers, network, vehicleTypes, in.jspritIterations(),
                                HAGRIDRouterUtils.MAXROUTEDURATION,
                                c -> new Random(TOUR_RETIME_SEED + c.getId().toString().hashCode()),
                                jspritTravelTime(in, network));
                        writeRouted(carriers, target, "LMD carriers");
                    });
        } catch (IOException e) {
            throw new UncheckedIOException("LMD preprocessing failed for " + carriersOut, e);
        }
    }

    /**
     * Backwards-compatible entry point: all depots stay open and districts are capped at the
     * default 300 jobs (INTEGRATED (1c/1d) default, spec 2026-08-17). See
     * {@link #runModular(String, String, String, String, String, int, String, int, List, int)}.
     */
    public static void runModular(String demandShp, String depotCsv, String networkFile,
                                  String vanTypesFile, String carriersOut, int jspritIterations,
                                  String serviceAreaShp, int maxTourDurationSeconds) {
        runModular(demandShp, depotCsv, networkFile, vanTypesFile, carriersOut, jspritIterations,
                serviceAreaShp, maxTourDurationSeconds, null, 300);
    }

    /**
     * DRT_MODULAR preprocessing (1d): identical demand/clip pipeline as the LMD baseline, but the
     * demand is pooled into delivery DISTRICTS (one district per open depot's catchment, split at
     * {@code maxJobsPerDistrict} — see {@link DeliveryDistrictBuilder}) instead of one carrier per
     * LSP, so parcels are picked up at the depot nearest their delivery segment rather than at
     * their own provider's depot (spec 2026-08-17, D2/D7). Every carrier still gets ONE vehicle
     * type - the 216-parcel U-Shift cargo capsule -, the jsprit route-duration cap is the Modular
     * tour cap (design D5: 12600s default, 25200s control arm) instead of the 7h driver shift, and
     * there are NO dispatch waves (plan C4 revised): one un-jittered vehicle template per carrier
     * with the full delivery-day window 07:30-21:00, service-start TWs aligned to the same
     * interval.
     *
     * @param openDepots        site names (see {@link DrtDepotReader#readBySite}) that stay open;
     *                          {@code null}/empty opens every depot in {@code depotCsv}
     * @param maxJobsPerDistrict job ceiling per district before a catchment is split
     */
    public static void runModular(String demandShp, String depotCsv, String networkFile,
                                  String vanTypesFile, String carriersOut, int jspritIterations,
                                  String serviceAreaShp, int maxTourDurationSeconds,
                                  List<String> openDepots, int maxJobsPerDistrict) {
        runModular(demandShp, depotCsv, networkFile, vanTypesFile, carriersOut, jspritIterations,
                serviceAreaShp, maxTourDurationSeconds, openDepots, maxJobsPerDistrict, null);
    }

    /**
     * Same as {@link #runModular(String, String, String, String, String, int, String, int, List, int)}
     * with the jsprit result cache ({@link JspritPlanCache}); {@code cacheDir == null} turns it off.
     *
     * @return what the cache did, for {@code run_metadata.json}
     */
    public static JspritCacheResult runModular(String demandShp, String depotCsv, String networkFile,
                                               String vanTypesFile, String carriersOut, int jspritIterations,
                                               String serviceAreaShp, int maxTourDurationSeconds,
                                               List<String> openDepots, int maxJobsPerDistrict, Path cacheDir) {
        return runModular(demandShp, depotCsv, networkFile, vanTypesFile, carriersOut, jspritIterations,
                serviceAreaShp, maxTourDurationSeconds, openDepots, maxJobsPerDistrict, cacheDir, null);
    }

    /**
     * Same as {@link #runModular(String, String, String, String, String, int, String, int, List, int, Path)}
     * with the switch {@code backgroundTraffic} (Task C5), as in
     * {@link #run(String, String, String, String, String, int, String, Path, String)}.
     */
    public static JspritCacheResult runModular(String demandShp, String depotCsv, String networkFile,
                                               String vanTypesFile, String carriersOut, int jspritIterations,
                                               String serviceAreaShp, int maxTourDurationSeconds,
                                               List<String> openDepots, int maxJobsPerDistrict, Path cacheDir,
                                               String backgroundTraffic) {
        return runModular(demandShp, depotCsv, networkFile, vanTypesFile, carriersOut, jspritIterations,
                serviceAreaShp, maxTourDurationSeconds, openDepots, maxJobsPerDistrict, cacheDir, backgroundTraffic,
                null);
    }

    /**
     * Same as {@link #runModular(String, String, String, String, String, int, String, int, List, int, Path, String)}
     * with the switch {@code fixFreezeLinks} (Task C10b), as in
     * {@link #run(String, String, String, String, String, int, String, Path, String, FreezeLinks.Rule)}.
     */
    public static JspritCacheResult runModular(String demandShp, String depotCsv, String networkFile,
                                               String vanTypesFile, String carriersOut, int jspritIterations,
                                               String serviceAreaShp, int maxTourDurationSeconds,
                                               List<String> openDepots, int maxJobsPerDistrict, Path cacheDir,
                                               String backgroundTraffic, FreezeLinks.Rule freezeRule) {
        return runModular(demandShp, depotCsv, networkFile, vanTypesFile, carriersOut, jspritIterations,
                serviceAreaShp, maxTourDurationSeconds, openDepots, maxJobsPerDistrict, cacheDir, backgroundTraffic,
                freezeRule, 0, 0);
    }

    /**
     * Same as {@link #runModular(String, String, String, String, String, int, String, int, List, int, Path, String, FreezeLinks.Rule)}
     * with tour folding (runner keys {@code tourFoldCeilingS} / {@code tourFoldBudgetS}, {@link TourFolding}):
     * {@code maxTourDurationSeconds} becomes the target, {@code tourFoldCeilingSeconds} the hard cap of a folded
     * plan and {@code tourFoldBudgetSeconds} the excess one saved tour is worth. A ceiling of 0 = no folding.
     */
    public static JspritCacheResult runModular(String demandShp, String depotCsv, String networkFile,
                                               String vanTypesFile, String carriersOut, int jspritIterations,
                                               String serviceAreaShp, int maxTourDurationSeconds,
                                               List<String> openDepots, int maxJobsPerDistrict, Path cacheDir,
                                               String backgroundTraffic, FreezeLinks.Rule freezeRule,
                                               int tourFoldCeilingSeconds, int tourFoldBudgetSeconds) {
        return runModular(modularInputs(demandShp, depotCsv, networkFile, vanTypesFile, jspritIterations,
                serviceAreaShp, maxTourDurationSeconds, openDepots, maxJobsPerDistrict, backgroundTraffic,
                freezeRule, tourFoldCeilingSeconds, tourFoldBudgetSeconds), freezeRule, carriersOut, cacheDir);
    }

    /**
     * Everything the planning of the 1d capsule tours depends on, as one value: what
     * {@link #runModular(LmdPreprocessInputs, FreezeLinks.Rule, String, Path)} plans from and what the jsprit
     * cache keys on. Own method so that the path from the run configuration to these inputs can be tested
     * without planning anything (review 2026-11-27, I1).
     */
    public static LmdPreprocessInputs modularInputs(String demandShp, String depotCsv, String networkFile,
                                                    String vanTypesFile, int jspritIterations,
                                                    String serviceAreaShp, int maxTourDurationSeconds,
                                                    List<String> openDepots, int maxJobsPerDistrict,
                                                    String backgroundTraffic, FreezeLinks.Rule freezeRule,
                                                    int tourFoldCeilingSeconds, int tourFoldBudgetSeconds) {
        return LmdPreprocessInputs.modular(demandShp, depotCsv, networkFile, vanTypesFile,
                jspritIterations, serviceAreaShp, maxTourDurationSeconds, openDepots, maxJobsPerDistrict)
                .withBackgroundProfile(CongestedStaticTravelTime.profile(backgroundTraffic, serviceAreaShp))
                .withNetworkPatch(freezeRule == null ? null : freezeRule.key())
                .withTourFolding(tourFoldCeilingSeconds, tourFoldBudgetSeconds);
    }

    /**
     * Plans the capsule tours of {@code in} (or replays them from the jsprit cache) and writes them to
     * {@code carriersOut}. {@code freezeRule} must be the rule {@code in} was built with
     * ({@link #modularInputs}); it patches the routing network.
     */
    public static JspritCacheResult runModular(LmdPreprocessInputs in, FreezeLinks.Rule freezeRule,
                                               String carriersOut, Path cacheDir) {
        JspritPlanCache cache = JspritPlanCache.fromSystem(cacheDir);
        TourFolding folding = TourFolding.of(in);   // refuses a ceiling at or below the target, before any work
        JspritCacheKey keyBeforeReading = cache.keyBeforeReading(in);   // before step 1, see run()

        // 1. network — same car sub-network derivation as run() (see carNetwork()).
        Network network = routingNetwork(in, freezeRule);

        // 2. capsule vehicle type — the ONLY delta of substance vs. run()'s van types.
        CarrierVehicleTypes capsuleTypes = ModularVehicleTypes.createCapsuleTypes(in.vehicleTypes().toString());
        VehicleType[] capsuleArr = capsuleTypes.getVehicleTypes().values().toArray(new VehicleType[0]);

        // 3. demand -> pooled stops in districts anchored at the nearest OPEN depot
        Map<String, List<Delivery>> byProvider = LmdDemandReader.readAndGroup(in.demandShp().toString());
        if (in.serviceAreaShp() != null) {
            byProvider = clipToServiceArea(byProvider, in.serviceAreaShp().toString());
        }
        List<Delivery> all = byProvider.values().stream().flatMap(List::stream).toList();
        Map<String, Coord> depotCoords = DrtDepotReader.readBySite(in.depotCsv());
        List<DepotNetwork.Depot> open =
                DeliveryDistrictBuilder.selectOpenDepots(depotCoords, in.openDepots());
        List<DeliveryDistrictBuilder.District> districts =
                DeliveryDistrictBuilder.build(all, open, in.maxJobsPerDistrict());

        // 4. one carrier per DISTRICT (not per LSP), anchored at the district's depot
        Carriers carriers = new Carriers();
        for (DeliveryDistrictBuilder.District district : districts) {
            Link depotLink = NetworkUtils.getNearestLinkExactly(network, district.depot().coord());
            Random missedRng = new Random(MISSED_DELIVERY_SEED + district.id().hashCode());
            Carrier carrier = LmdCarrierBuilder.buildDistrict(district.id(), district.stops(),
                    depotLink.getId(), network, capsuleArr,
                    DURATION_PER_PARCEL_MIN, MAX_DURATION_PER_STOP_MIN, missedRng,
                    Modular.DELIVERY_DAY_START_S, Modular.DELIVERY_DAY_END_S,
                    Modular.DELIVERY_DAY_START_S, Modular.DELIVERY_DAY_END_S);
            CarriersUtils.setJspritIterations(carrier, Math.max(1, in.jspritIterations()));
            carriers.addCarrier(carrier);
        }

        // 5.+6. route each carrier offline, capped at the Modular tour duration (not the 7h shift),
        //    and write - or, on a cache hit, read the cached file at this point and copy it.
        try {
            return cache.produce(in, keyBeforeReading, Path.of(carriersOut),
                    cached -> {
                        Carriers replayed = new Carriers();
                        new CarrierPlanXmlReader(replayed, capsuleTypes).readFile(cached.toString());
                        warnUnassignedOnCacheHit(replayed);
                    },
                    target -> {
                        routeWithDurationCap(carriers, network, capsuleTypes, in.jspritIterations(),
                                in.maxTourDurationSeconds(), null, jspritTravelTime(in, network), folding);
                        writeRouted(carriers, target, "modular carriers");
                    });
        } catch (IOException e) {
            throw new UncheckedIOException("Modular LMD preprocessing failed for " + carriersOut, e);
        }
    }

    /**
     * Keeps only deliveries whose drop point lies inside the service-area geometry, mirroring
     * {@code PopulationClipper} / {@code DrtNetworkPreparer} so the LMD delivery footprint matches the
     * DRT service area exactly. Providers left with no in-area demand are dropped so no empty carrier
     * is built downstream.
     */
    static Map<String, List<Delivery>> clipToServiceArea(Map<String, List<Delivery>> byProvider,
                                                         String serviceAreaShp) {
        Geometry area = GeoUtils.getBoundaryGeometry(GeoFileReader.getAllFeatures(serviceAreaShp));
        return clipToArea(byProvider, area);
    }

    /**
     * Geometry-level clip (no file I/O) — see {@link #clipToServiceArea(Map, String)}. Public so
     * both INTEGRATED arms (1c {@code ParcelAgentGenerator}/{@code LausitzDrtPreprocessor} and 1d
     * {@code runModular}) clip identically before districting (spec 2026-08-17 D9).
     */
    public static Map<String, List<Delivery>> clipToArea(Map<String, List<Delivery>> byProvider, Geometry area) {
        Map<String, List<Delivery>> clipped = new LinkedHashMap<>();
        int before = 0;
        int after = 0;
        for (Map.Entry<String, List<Delivery>> e : byProvider.entrySet()) {
            List<Delivery> kept = new ArrayList<>();
            for (Delivery d : e.getValue()) {
                before++;
                Coord c = d.getCoordinate();
                if (area.contains(GEOMETRY_FACTORY.createPoint(new Coordinate(c.getX(), c.getY())))) {
                    kept.add(d);
                    after++;
                }
            }
            if (!kept.isEmpty()) {
                clipped.put(e.getKey(), kept);
            }
        }
        LOG.info("LMD demand clipped to service area: {} -> {} deliveries ({} dropped outside area).",
                before, after, before - after);
        return clipped;
    }

    /**
     * The carriers {@link #routeWithDurationCap} actually routes: all of them by default, or the one
     * selected by {@link HAGRIDRouterUtils#JSPRIT_ONLY_CARRIER_PROPERTY} (exact id or
     * {@code largest}) when that diagnostic switch is set. See the property's javadoc for why a
     * single-carrier run is a valid probe and why its output must not feed a comparison.
     *
     * @throws IllegalArgumentException if the switch is set but matches no carrier — routing nothing
     *                                  would silently produce an empty carrier file
     */
    static Collection<Carrier> selectCarriersToRoute(Carriers carriers) {
        String raw = System.getProperty(HAGRIDRouterUtils.JSPRIT_ONLY_CARRIER_PROPERTY);
        if (raw == null || raw.isBlank()) {
            return carriers.getCarriers().values();
        }
        String wanted = raw.trim();
        // Materialise before mutating the container below - getCarriers().values() is a live view.
        List<Carrier> all = List.copyOf(carriers.getCarriers().values());

        Carrier picked;
        if (HAGRIDRouterUtils.ONLY_CARRIER_LARGEST.equalsIgnoreCase(wanted)) {
            // Tie-break on the id so "largest" is deterministic even with equal service counts.
            picked = all.stream()
                    .max(Comparator.comparingInt((Carrier c) -> c.getServices().size())
                            .thenComparing(c -> c.getId().toString()))
                    .orElseThrow(() -> new IllegalArgumentException(
                            HAGRIDRouterUtils.JSPRIT_ONLY_CARRIER_PROPERTY + "=" + wanted
                                    + " but there are no carriers to choose from"));
        } else {
            picked = all.stream()
                    .filter(c -> c.getId().toString().equals(wanted))
                    .findFirst()
                    .orElseThrow(() -> new IllegalArgumentException(
                            HAGRIDRouterUtils.JSPRIT_ONLY_CARRIER_PROPERTY + "=" + wanted
                                    + " matches no carrier. Available: "
                                    + all.stream().map(c -> c.getId().toString()).sorted().toList()));
        }

        // Drop the others from the container as well. writeCarriers() persists whatever is in it, so
        // leaving 6 plan-less carriers next to 1 routed one would (a) read downstream as a complete
        // run and (b) hand the CarrierModule carriers without a selected plan. One carrier instead of
        // seven makes the incompleteness structurally obvious.
        for (Carrier c : all) {
            if (!c.getId().equals(picked.getId())) {
                carriers.getCarriers().remove(c.getId());
            }
        }
        LOG.warn("DIAGNOSTIC {}={}: routing ONLY carrier '{}' ({} services) and DROPPING {} other "
                        + "carrier(s) from the run. The resulting carrier file is INCOMPLETE - it must "
                        + "not feed a scenario comparison or any reported KPI.",
                HAGRIDRouterUtils.JSPRIT_ONLY_CARRIER_PROPERTY, wanted, picked.getId(),
                picked.getServices().size(), all.size() - 1);
        return List.of(picked);
    }

    /**
     * Routes every carrier offline with HAGRID's custom jsprit algorithm
     * ({@link HAGRIDRouterUtils#configureAlgorithm}), mirroring {@code hagrid.hannover.demand.Router#routeCarrier}.
     *
     * <p>This is the decisive difference from the stock {@code CarriersUtils.runJsprit}: the custom
     * algorithm installs the {@link hagrid.core.routing.MaxRouteDurationConstraint} (7h hard cap on route
     * duration, {@code Priority.CRITICAL}) plus the driver-time time-window constraint. Without it the
     * only limit on a tour is the vehicle's operating window. When the cap was introduced that window
     * was the whole 08:00-20:00 day, so jsprit packed delivery tours to ~12.5h — the unrealistic
     * "12h shift" then seen in the dashboard. Today the window is wave start + 8h, capped at 21:00
     * ({@link LmdCarrierBuilder#build}): 8h for the 08:00 wave, where the 7h cap is the tighter limit
     * by one hour, and about 7h for the 14:00 wave, where the 21:00 end and the cap roughly coincide.
     * jsprit adds vehicles (INFINITE fleet) instead of longer tours.
     */
    static void routeWithDurationCap(Carriers carriers, Network network,
                                     CarrierVehicleTypes vehicleTypes, int jspritIterations) {
        routeWithDurationCap(carriers, network, vehicleTypes, jspritIterations,
                HAGRIDRouterUtils.MAXROUTEDURATION);
    }

    /**
     * Same as {@link #routeWithDurationCap(Carriers, Network, CarrierVehicleTypes, int)} but with an
     * explicit route-duration cap (seconds), e.g. the 1d DRT_MODULAR path's shorter 12600s (3.5h)
     * capsule-swap tour cap instead of the 25200s (7h) driver-shift default. No tour retiming
     * (modular + legacy callers keep their departures exactly as jsprit scheduled them).
     */
    static void routeWithDurationCap(Carriers carriers, Network network, CarrierVehicleTypes vehicleTypes,
                                     int jspritIterations, int maxRouteDurationSeconds) {
        routeWithDurationCap(carriers, network, vehicleTypes, jspritIterations, maxRouteDurationSeconds,
                null);
    }

    /**
     * Same as {@link #routeWithDurationCap(Carriers, Network, CarrierVehicleTypes, int, int)} plus an
     * optional per-carrier RNG factory for {@link LmdTourRetimer}: when non-null, every routed plan's
     * wave-template clone tours are staggered onto individual per-tour departures and the plan is
     * re-routed so leg times stay consistent with the shifted departures; the re-routed tours are then
     * checked against the duration cap, 21:00 and the service windows and repaired by a later (cap) or
     * earlier (21:00, windows) departure, or the preprocessing aborts
     * ({@link LmdTourRetimer#validateAndRepair}, Task C6).
     * LMD_BASELINE {@code run()} passes the factory; the modular path deliberately does not (no waves
     * there by design C4).
     */
    static void routeWithDurationCap(Carriers carriers, Network network, CarrierVehicleTypes vehicleTypes,
                                     int jspritIterations, int maxRouteDurationSeconds,
                                     java.util.function.Function<Carrier, Random> tourRetimeRng) {
        routeWithDurationCap(carriers, network, vehicleTypes, jspritIterations, maxRouteDurationSeconds,
                tourRetimeRng, null);
    }

    /**
     * Same as {@link #routeWithDurationCap(Carriers, Network, CarrierVehicleTypes, int, int, java.util.function.Function)}
     * with the link travel time jsprit, the router and the retimer's re-route plan on: {@code null} keeps the
     * freight default free flow (the builder is not touched - byte-identical), a {@link CongestedStaticTravelTime}
     * the congested static times (Task C5).
     */
    static void routeWithDurationCap(Carriers carriers, Network network, CarrierVehicleTypes vehicleTypes,
                                     int jspritIterations, int maxRouteDurationSeconds,
                                     java.util.function.Function<Carrier, Random> tourRetimeRng,
                                     TravelTime travelTime) {
        routeWithDurationCap(carriers, network, vehicleTypes, jspritIterations, maxRouteDurationSeconds,
                tourRetimeRng, travelTime, null);
    }

    /**
     * Same as {@link #routeWithDurationCap(Carriers, Network, CarrierVehicleTypes, int, int, java.util.function.Function, TravelTime)}
     * with tour folding: {@code null} keeps the cap hard (nothing below differs from before), a
     * {@link TourFolding} takes the cap as a target and gives up tours up to its ceiling (1d, runner key
     * {@code tourFoldCeilingS}).
     */
    static void routeWithDurationCap(Carriers carriers, Network network, CarrierVehicleTypes vehicleTypes,
                                     int jspritIterations, int maxRouteDurationSeconds,
                                     java.util.function.Function<Carrier, Random> tourRetimeRng,
                                     TravelTime travelTime, TourFolding folding) {
        NetworkBasedTransportCosts.Builder costsBuilder = NetworkBasedTransportCosts.Builder
                .newInstance(network, vehicleTypes.getVehicleTypes().values())
                .setTimeSliceWidth(1800);
        if (travelTime != null) {
            costsBuilder.setTravelTime(travelTime);
        }
        NetworkBasedTransportCosts netBasedCosts = costsBuilder.build();
        int iters = Math.max(1, jspritIterations);
        int retimerRepairs = 0;
        for (Carrier carrier : selectCarriersToRoute(carriers)) {
            int serviceCount = carrier.getServices().size();
            VehicleRoutingProblem vrp = HAGRIDRouterUtils.createRoutingProblem(carrier, network, netBasedCosts);
            VehicleRoutingAlgorithm algorithm = HAGRIDRouterUtils.configureAlgorithm(
                    vrp, serviceCount, iters, null, 0.0, maxRouteDurationSeconds);
            VehicleRoutingProblemSolution solution = Solutions.bestOf(algorithm.searchSolutions());
            if (folding != null) {
                solution = folding.fold(carrier, network, netBasedCosts, iters, solution);
            }
            recordUnassignedJobs(carrier, solution);
            CarrierPlan plan = MatsimJspritFactory.createPlan(solution);
            if (folding != null) {
                // a folded plan drives copies of the carrier's vehicle; the plan file is only
                // readable if the carrier owns them
                for (org.matsim.freight.carriers.ScheduledTour tour : plan.getScheduledTours()) {
                    if (!carrier.getCarrierCapabilities().getCarrierVehicles().containsKey(tour.getVehicle().getId())) {
                        org.matsim.freight.carriers.CarriersUtils.addCarrierVehicle(carrier, tour.getVehicle());
                    }
                }
            }
            NetworkRouter.routePlan(plan, netBasedCosts);
            if (tourRetimeRng != null) {
                LmdTourRetimer.retime(carrier, plan, tourRetimeRng.apply(carrier), maxRouteDurationSeconds);
                NetworkRouter.routePlan(plan, netBasedCosts);
                // Task C6: the shift can change window waiting and so the tour duration - check the re-routed
                // tours against cap, 21:00 and service windows; repair by a new departure or abort
                retimerRepairs += LmdTourRetimer.validateAndRepair(carrier, plan, netBasedCosts,
                        maxRouteDurationSeconds);
            }
            carrier.addPlan(plan);
            carrier.setSelectedPlan(plan);
        }
        if (tourRetimeRng != null) {
            LOG.info("LMD tour retimer: {} shifted tour(s) repaired after the re-route check (carrier attribute {}"
                    + " where > 0)", retimerRepairs, LmdTourRetimer.REPAIRS_ATTRIBUTE);
        }
    }

    /**
     * The jsprit link travel time of {@code in} (Task C5): {@code null} (freight default free flow) without a
     * background profile, else the congested static times of {@link LmdPreprocessInputs#backgroundProfile()},
     * masked by the service area.
     */
    static TravelTime jspritTravelTime(LmdPreprocessInputs in, Network network) {
        if (in.backgroundProfile() == null) {
            return null;
        }
        if (in.serviceAreaShp() == null) {
            throw new IllegalStateException("backgroundProfile without a service area: the area mask is missing");
        }
        LOG.info("jsprit plans on congested static link travel times ({})", in.profileSettings());
        return CongestedStaticTravelTime.read(in.backgroundProfile(), network, in.serviceAreaShp());
    }

    /** Step 6: write the routed carriers, creating the run's carriers/ directory first. */
    private static void writeRouted(Carriers carriers, Path target, String what) {
        try {
            Files.createDirectories(target.toAbsolutePath().getParent());
        } catch (IOException e) {
            throw new IllegalStateException("Cannot create output directory for " + what + ": " + target, e);
        }
        CarriersUtils.writeCarriers(carriers, target.toString());
    }

    /**
     * Persists the jobs the best jsprit solution could NOT insert (e.g. infeasible under the
     * route-duration cap of {@code MaxRouteDurationConstraint}, the vehicle's latest end - Baseline:
     * wave start + 8h, capped at 21:00; 1d: 21:00 - or a stop demand exceeding every vehicle
     * capacity) as carrier attributes, so they surface as a dashboard KPI instead of silently
     * disappearing from the tours while {@code numberOfParcels} still counts them as attempted.
     * Mirrors the legacy {@code Router} which logs {@code getUnassignedJobs()} per iteration.
     */
    private static void recordUnassignedJobs(Carrier carrier, VehicleRoutingProblemSolution solution) {
        HAGRIDRouterUtils.recordUnassignedJobs(carrier,
                solution.getUnassignedJobs().stream()
                        .map(com.graphhopper.jsprit.core.problem.job.Job::getId)
                        .toList());
    }

    /**
     * Cache-hit counterpart of the WARN in {@link HAGRIDRouterUtils#recordUnassignedJobs}: on a hit
     * jsprit does not run, so that warning would be missing from the console although the cached
     * plan carries the same unassigned stops. Reads the {@code unassignedJobs} /
     * {@code unassignedParcels} / {@code unassignedJobsAsString} attributes of the carriers the
     * replay just read and logs them; it changes nothing. Logs the {@link LmdTourRetimer#REPAIRS_ATTRIBUTE}
     * count (Task C6) the same way.
     */
    static void warnUnassignedOnCacheHit(Carriers replayed) {
        for (Carrier carrier : replayed.getCarriers().values()) {
            if (carrier.getAttributes().getAttribute("unassignedJobs") instanceof Number jobs
                    && jobs.intValue() > 0) {
                LOG.warn("Carrier {} (plan served from the jsprit cache): jsprit left {} of {} stops"
                                + " UNASSIGNED ({} parcels) - not driven by any tour: {}",
                        carrier.getId(), jobs.intValue(), carrier.getServices().size(),
                        carrier.getAttributes().getAttribute("unassignedParcels"),
                        carrier.getAttributes().getAttribute("unassignedJobsAsString"));
            }
            if (carrier.getAttributes().getAttribute(LmdTourRetimer.REPAIRS_ATTRIBUTE) instanceof Number repairs
                    && repairs.intValue() > 0) {
                LOG.warn("Carrier {} (plan served from the jsprit cache): the tour retimer had repaired {} shifted"
                        + " tour(s) by a new departure", carrier.getId(), repairs.intValue());
            }
        }
    }

    public static void main(String[] args) {
        if (args.length < 6) {
            throw new IllegalArgumentException(
                    "Usage: demandShp depotCsv networkFile vehicleTypesFile carriersOut jspritIterations");
        }
        run(args[0], args[1], args[2], args[3], args[4], Integer.parseInt(args[5]));
    }
}
