package hagrid.hannover.demand;

import org.apache.logging.log4j.Logger;
import org.apache.logging.log4j.LogManager;
import org.matsim.api.core.v01.network.Network;
import org.matsim.freight.carriers.Carrier;
import org.matsim.freight.carriers.CarrierPlan;
import org.matsim.freight.carriers.Carriers;
import org.matsim.freight.carriers.CarriersUtils;
import org.matsim.freight.carriers.jsprit.VRPTransportCosts;

import com.graphhopper.jsprit.core.algorithm.VehicleRoutingAlgorithm;
import com.graphhopper.jsprit.core.algorithm.listener.IterationEndsListener;
import com.graphhopper.jsprit.core.problem.VehicleRoutingProblem;
import com.graphhopper.jsprit.core.problem.solution.VehicleRoutingProblemSolution;
import com.graphhopper.jsprit.core.util.Solutions;

import hagrid.core.routing.HAGRIDRouterUtils;
import org.matsim.api.core.v01.Id;
import hagrid.core.routing.ModeNetworks;
import hagrid.core.routing.ModeRoutingContext;
import hagrid.core.routing.RoutingSolutions;
import hagrid.core.routing.CarrierRoutingMetrics;
import hagrid.core.routing.ThreadingType;
import hagrid.core.routing.CarrierRoutingStatusLogger;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.Optional;
import java.util.Objects;
import org.matsim.freight.carriers.CarrierService;
import java.util.Locale;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import org.matsim.vehicles.VehicleUtils;
import java.nio.file.Path;
import java.nio.file.Paths;
import hagrid.core.HagridConfig;
import hagrid.core.WhiteLabelStage;
import org.matsim.freight.carriers.CarrierPlanWriter;
import org.matsim.freight.carriers.CarrierPlanXmlReader;
import org.matsim.freight.carriers.CarrierVehicleTypes;

public class Router {

    private static final Logger LOGGER = LogManager.getLogger(Router.class);

    // Classification threshold for "big" carriers by number of services
    private static final int BIG_THRESHOLD = 350;

    private final ThreadingType threadingType;
    private final int routingThreads;
    private final CarrierRoutingStatusLogger statusLogger;
    private final HagridConfig hagridConfigRef; // keep reference for lazy cache init
    private final CarrierVehicleTypes sharedVehicleTypes; // may be null if not provided

    // ===== Carrier routing cache (configurable) =====
    private boolean carrierCacheEnabled; // no longer final -> can be lazily enabled
    private Path carrierCacheDir;        // no longer final
    private static final String CACHE_FILE_PREFIX = "carrier_";
    private static final String CACHE_FILE_SUFFIX = ".xml"; // plain xml (no gzip)
    // version removed from file name pattern per requirement; keep constant if needed for future invalidation
    private static final String CACHE_VERSION = "v3";
    // =================================================

    private static final boolean CACHE_IO_AVAILABLE = initCacheIoFlag();
    private static boolean initCacheIoFlag() {
        try {
            Class.forName("org.matsim.freight.carriers.CarrierPlanWriter");
            Class.forName("org.matsim.freight.carriers.CarrierPlanXmlReader");
            return true;
        } catch (ClassNotFoundException e) {
            return false;
        }
    }

    public Router(ThreadingType threadingType) {
        this(threadingType, null, null, null);
    }

    public Router(ThreadingType threadingType, CarrierRoutingStatusLogger statusLogger) {
        this(threadingType, statusLogger, null, null);
    }

    /**
     * Extended constructor enabling optional per-carrier routing cache controlled by HagridConfig.
     * Expected config methods (adjust if names differ):
     *  - boolean isCarrierRoutingCacheEnabled()
     *  - String getCarrierRoutingCacheDir()
     * If methods differ, adapt in code (TODO markers left).
     */
    public Router(ThreadingType threadingType, CarrierRoutingStatusLogger statusLogger, HagridConfig hagridConfig) {
        this(threadingType, statusLogger, hagridConfig, null);
    }

    public Router(ThreadingType threadingType, CarrierRoutingStatusLogger statusLogger, HagridConfig hagridConfig, CarrierVehicleTypes vehicleTypes) {
        this.threadingType = threadingType == ThreadingType.SINGLE_THREAD
                ? ThreadingType.SINGLE_THREAD : ThreadingType.FIXED_THREAD_POOL;
        this.routingThreads = this.threadingType == ThreadingType.SINGLE_THREAD
                ? 1 : hagridConfig == null ? HAGRIDRouterUtils.routingThreads() : hagridConfig.routing().getThreads();
        this.statusLogger = statusLogger;
        this.hagridConfigRef = hagridConfig;
        this.sharedVehicleTypes = vehicleTypes;
        initializeCacheFromConfig();
    }

    private void initializeCacheFromConfig() {
        // System property override (highest priority)
        String sysDir = System.getProperty("hagrid.router.cache.dir");
        String sysEnabled = System.getProperty("hagrid.router.cache.enabled");
        if (sysDir != null && !sysDir.isBlank() && ("true".equalsIgnoreCase(sysEnabled) || sysEnabled == null)) {
            try {
                Path dir = Paths.get(sysDir);
                Files.createDirectories(dir);
                this.carrierCacheEnabled = true;
                this.carrierCacheDir = dir;
                LOGGER.info("Carrier routing cache ENABLED via system properties at {}", dir.toAbsolutePath());
                return; // skip config based resolution
            } catch (Exception e) {
                LOGGER.warn("Failed to init cache via system property dir {}: {}", sysDir, e.toString());
            }
        }
        boolean enabled = false;
        String dirStr = null;
        if (hagridConfigRef != null) {
            try {
                enabled = invokeBoolean(hagridConfigRef, "isCarrierRoutingCacheEnabled", false,
                        invokeBoolean(hagridConfigRef, "isLoadCarrierCache", false,
                                invokeBoolean(hagridConfigRef, "isLoadCache", false, false)));
                dirStr = invokeString(hagridConfigRef, "getCarrierRoutingCacheDir", null,
                        invokeString(hagridConfigRef, "getCarrierCacheDir", null,
                                invokeString(hagridConfigRef, "getCacheDir", null, null)));
            } catch (Exception ignored) { }
        }
        if (enabled && dirStr != null && !dirStr.isBlank()) {
            Path dir = Paths.get(dirStr);
            try { Files.createDirectories(dir); } catch (Exception e) { LOGGER.warn("Cannot create carrier cache directory {}: {}", dir, e.toString()); return; }
            this.carrierCacheEnabled = true;
            this.carrierCacheDir = dir;
            LOGGER.info("Carrier routing cache ENABLED (lazy init) at {}", dir.toAbsolutePath());
        } else {
            this.carrierCacheEnabled = false;
            this.carrierCacheDir = null;
        }
    }

    private boolean cacheInitialized = false;

    private void ensureCacheInitialized() {
        if (!cacheInitialized) {
            initializeCacheFromConfig();
            cacheInitialized = true;
        }
    }

    /**
     * Gets JSprit iterations from HagridConfig or returns default (1).
     */
    private int getJspritIterations() {
        if (hagridConfigRef != null) {
            try {
                return hagridConfigRef.routing().getJspritIterations();
            } catch (Exception e) {
                LOGGER.debug("Could not get jspritIterations from config, using default: {}", e.getMessage());
            }
        }
        return 1; // default: 1 iteration for initial model
    }

    /**
     * Gets U-turn penalty from HagridConfig or returns default (1.0).
     * This is a SCORE penalty (cost units), not real seconds or euros.
     */
    private double getUTurnPenaltyCost() {
        if (hagridConfigRef != null) {
            try {
                return hagridConfigRef.routing().getUTurnPenaltyCost();
            } catch (Exception e) {
                LOGGER.debug("Could not get uTurnPenaltyCost from config, using default: {}", e.getMessage());
            }
        }
        return 1.0; // default: score penalty per U-turn
    }

    // Thread-safe store for per-carrier metrics
    private final ConcurrentLinkedQueue<CarrierRoutingMetrics> metrics = new ConcurrentLinkedQueue<>();

    // Track currently active carrier routings for global status summary
    private static final class ActiveCarrier {
        final String carrierId;
        final String provider;
        final String carrierType;
        final int services;
        final int deliveries; // total capacity demand (sum of service capacity)
        final String sizeClass;
        final long startMs;
        long nextHeartbeatMs;
        final String threadName;

        ActiveCarrier(String carrierId, String provider, String carrierType, int services,
                int deliveries, String sizeClass, long startMs, String threadName) {
            this.carrierId = carrierId;
            this.provider = provider;
            this.carrierType = carrierType;
            this.services = services;
            this.deliveries = deliveries;
            this.sizeClass = sizeClass;
            this.startMs = startMs;
            this.nextHeartbeatMs = startMs + TimeUnit.MINUTES.toMillis(2);
            this.threadName = threadName;
        }
    }

    private final java.util.concurrent.ConcurrentHashMap<String, ActiveCarrier> activeCarriers = new java.util.concurrent.ConcurrentHashMap<>();
    private final AtomicBoolean statusSchedulerRunning = new AtomicBoolean(false);
    private ScheduledExecutorService statusScheduler;

    public Collection<CarrierRoutingMetrics> getMetrics() {
        return metrics;
    }

    // Start a periodic global status log every 10 minutes summarizing running
    // carriers
    private void startStatusSchedulerIfNeeded() {
        if (statusSchedulerRunning.compareAndSet(false, true)) {
            statusScheduler = Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "Router-Status");
                t.setDaemon(true);
                return t;
            });
            statusScheduler.scheduleAtFixedRate(this::logHeartbeats, 1, 1, TimeUnit.SECONDS);
            statusScheduler.scheduleAtFixedRate(this::logGlobalStatus, 10, 10, TimeUnit.MINUTES);
        }
    }

    private void stopStatusScheduler() {
        if (statusScheduler != null) {
            statusScheduler.close();
            statusScheduler = null;
        }
        statusSchedulerRunning.set(false);
    }

    // The status clock and removal share a lock. A terminal event always follows the last heartbeat.
    private synchronized void logHeartbeats() {
        long now = System.currentTimeMillis();
        for (ActiveCarrier ac : activeCarriers.values()) {
            if (now < ac.nextHeartbeatMs) continue;
            ac.nextHeartbeatMs = now + TimeUnit.MINUTES.toMillis(2);
            double seconds = (now - ac.startMs) / 1000.0;
            LOGGER.info("[HEARTBEAT] Still routing carrier {} (services={} deliveries={} class={}) elapsed={}s on {}",
                    ac.carrierId, ac.services, ac.deliveries, ac.sizeClass, seconds, ac.threadName);
            if (statusLogger != null) {
                statusLogger.appendHeartbeat(ac.carrierType, ac.carrierId, ac.provider, ac.services,
                        ac.sizeClass, threadingType.toString(), seconds, ac.threadName);
            }
        }
    }

    private synchronized void logGlobalStatus() {
        try {
            int n = activeCarriers.size();
            if (n == 0) {
                LOGGER.info("[STATUS] No active carriers — scheduler tick.");
                return;
            }
            long now = System.currentTimeMillis();
            List<String> normals = new ArrayList<>();
            List<String> criticals = new ArrayList<>();
            for (ActiveCarrier ac : activeCarriers.values()) {
                double min = (now - ac.startMs) / 60000.0;
                String entry = String.format(java.util.Locale.ROOT,
                        "- %-22s %-7s services=%4d deliveries=%5d type=%-8s t=%5.1fm thr=%s",
                        ac.carrierId + "[" + ac.provider + "]",
                        "(" + ac.sizeClass + ")",
                        ac.services,
                        ac.deliveries,
                        ac.carrierType,
                        min,
                        ac.threadName);
                if (min >= 10.0) {
                    criticals.add(entry);
                    if (statusLogger != null) {
                        statusLogger.appendCriticalHeartbeat(ac.carrierType, ac.carrierId, ac.provider, ac.services,
                                ac.sizeClass, threadingType.toString(), min * 60.0, ac.threadName, ">10m running");
                    }
                } else {
                    normals.add(entry);
                }
            }
            LOGGER.info("[STATUS] Active carriers: {} (critical={}) threading={}", n, criticals.size(), threadingType);
            if (!normals.isEmpty()) LOGGER.info("[STATUS] Normal:\n{}", String.join(System.lineSeparator(), normals));
            if (!criticals.isEmpty()) LOGGER.warn("[CRITICAL] Over 10 minutes:\n{}", String.join(System.lineSeparator(), criticals));
        } catch (Throwable t) {
            LOGGER.error("Global status scheduler encountered an error: {}", t.toString());
        }
    }

    /** MATSim keeps a path calculator per thread. Reuse those threads across both groups. */
    void routeDeliveryAndSupply(Carriers delivery, Carriers supply, VRPTransportCosts costs, Network network) {
        int largestGroup = Math.max(delivery.getCarriers().size(), supply.getCarriers().size());
        try (var workers = workerPool(largestGroup)) {
            routeCarriers(delivery, costs, network, "delivery", workers);
            routeCarriers(supply, costs, network, "supply", workers);
        }
    }

    /** Keep one pool, but never mix modes in a cost table. */
    void routeDeliveryAndSupply(Carriers delivery, Carriers supply, ModeNetworks networks) {
        try (var workers = workerPool(Math.max(delivery.getCarriers().size(), supply.getCarriers().size()))) {
            routeByMode(delivery, networks, "delivery", workers);
            routeByMode(supply, networks, "supply", workers);
        }
    }

    private void routeByMode(Carriers carriers, ModeNetworks networks, String stage, ExecutorService workers) {
        var groups = new java.util.LinkedHashMap<String, Carriers>();
        for (var carrier : carriers.getCarriers().values()) {
            groups.computeIfAbsent(ModeNetworks.modeOf(carrier), ignored -> new Carriers()).addCarrier(carrier);
        }
        groups.forEach((mode, group) -> {
            var context = networks.forMode(mode);
            group.getCarriers().values().forEach(c -> validateInputs(context, c));
            routeCarriers(group, context.costs(), context.network(), stage, workers);
            group.getCarriers().values().forEach(context::validate);
        });
    }

    private void validateInputs(ModeRoutingContext context, Carrier carrier) {
        context.validate(carrier);
        if (carrierCacheEnabled) {
            carrier.getAttributes().putAttribute("routingNetworkId", context.networkId());
        }
    }

    /** Solve independent waves before committing their feeder demand. */
    java.util.Set<Id<Carrier>> planBikeWaves(Carriers waves, ModeRoutingContext context) {
        var rejected = new java.util.HashSet<Id<Carrier>>();
        waves.getCarriers().values().forEach(c -> validateInputs(context, c));
        try (var workers = workerPool(waves.getCarriers().size())) {
            routeGroup(waves, context.costs(), context.network(), "delivery", workers, rejected);
        }
        waves.getCarriers().values().forEach(context::validate);
        return rejected;
    }

    private ExecutorService workerPool(int jobs) {
        int threads = Math.min(routingThreads, Math.max(1, jobs));
        return Executors.newFixedThreadPool(threads);
    }

    /**
     * Routes a single group with the same worker limit as a full delivery and supply run.
     *
     * @param carriers      The carriers to be routed.
     * @param netBasedCosts The network-based transport costs.
     * @param network       The network.
     */
    public void routeCarriers(Carriers carriers, VRPTransportCosts netBasedCosts, Network network,
            String carrierType) {
        try (var workers = workerPool(carriers.getCarriers().size())) {
            routeCarriers(carriers, netBasedCosts, network, carrierType, workers);
        }
    }

    private void routeCarriers(Carriers carriers, VRPTransportCosts netBasedCosts, Network network,
            String carrierType, ExecutorService workers) {
        if (!"supply".equals(carrierType) || carriers.getCarriers().values().stream()
                .noneMatch(c -> WhiteLabelStage.of(c) == WhiteLabelStage.TRANSFER)) {
            routeGroup(carriers, netBasedCosts, network, carrierType, workers);
            return;
        }
        // Keep transfer path selection and its cache separate from normal cost-based routing.
        var regular = new Carriers();
        var transfers = new Carriers();
        for (var carrier : carriers.getCarriers().values()) {
            var group = WhiteLabelStage.of(carrier) == WhiteLabelStage.TRANSFER ? transfers : regular;
            group.addCarrier(carrier);
        }
        if (!regular.getCarriers().isEmpty()) {
            routeGroup(regular, netBasedCosts, network, carrierType, workers);
        }
        var transferCosts = CarrierRouter.createTransferCosts(network, CarrierVehicleTypes.getVehicleTypes(transfers));
        routeGroup(transfers, transferCosts, network, carrierType, workers);
    }

    private void routeGroup(Carriers carriers, VRPTransportCosts netBasedCosts, Network network,
            String carrierType, ExecutorService workers) {
        routeGroup(carriers, netBasedCosts, network, carrierType, workers, null);
    }

    private void routeGroup(Carriers carriers, VRPTransportCosts netBasedCosts, Network network,
            String carrierType, ExecutorService workers, java.util.Set<Id<Carrier>> rejected) {
        ensureCacheInitialized();
        LOGGER.info("Starting routing of carriers using {}...", threadingType);

        for (Carrier carrier : carriers.getCarriers().values()) {
            var selected = carrier.getSelectedPlan();
            if (selected != null && !RoutingSolutions.rerouteIfComplete(carrier, selected, netBasedCosts)) {
                LOGGER.warn("Discarding stale plans for carrier {}", carrier.getId());
                carrier.clearPlans();
                carrier.getAttributes().removeAttribute("totalDeliveries");
            }
        }
        int cachedBefore = preloadCarrierPlansFromCache(carriers, netBasedCosts);
        long withPlan = carriers.getCarriers().values().stream().filter(c -> c.getSelectedPlan() != null).count();

        List<Carrier> carriersNeedingRouting = carriers.getCarriers().values().stream()
                .filter(c -> c.getSelectedPlan() == null)
                .collect(Collectors.toList());

        // Enhanced professional cache summary log
        int totalCarriersCount = carriers.getCarriers().size();
        double pctCached = totalCarriersCount == 0 ? 0d : (withPlan * 100.0 / totalCarriersCount);
        double pctToRoute = totalCarriersCount == 0 ? 0d : (carriersNeedingRouting.size() * 100.0 / totalCarriersCount);
        LOGGER.info(String.format(Locale.ROOT,
                "\n==================== CARRIER CACHE SUMMARY ====================\n" +
                " Total carriers         : %d\n" +
                " Cached (have plan)     : %d (%.1f%%)\n" +
                " To route now           : %d (%.1f%%)\n" +
                " Cache enabled          : %s\n" +
                " Cache version          : %s\n" +
                " Cache directory        : %s\n" +
                "==============================================================",
                totalCarriersCount, withPlan, pctCached,
                carriersNeedingRouting.size(), pctToRoute,
                carrierCacheEnabled, CACHE_VERSION,
                carrierCacheDir));

        if (carriersNeedingRouting.isEmpty()) {
            LOGGER.info("All {} carriers already have plans (from cache). Nothing to route.", carriers.getCarriers().size());
            stopStatusScheduler();
            return;
        }

        // Sort remaining carriers by the number of services+shipments ascending
        List<Carrier> sortedCarriers = carriersNeedingRouting.stream()
                .sorted(Comparator.comparingInt(c -> c.getServices().size() + c.getShipments().size()))
                .collect(Collectors.toList());

        final int threads = routingThreads;
        final int smallBatchSize = Math.max(threads - 1, 1);

        List<Carrier> largeCarriers = sortedCarriers.stream()
                .filter(c -> c.getServices().size() >= BIG_THRESHOLD)
                .sorted(Comparator.comparingInt((Carrier c) -> c.getServices().size()).reversed())
                .collect(Collectors.toList());

        List<Carrier> smallCarriers = sortedCarriers.stream()
                .filter(c -> c.getServices().size() < BIG_THRESHOLD)
                .collect(Collectors.toList());

        List<Carrier> interleavedSchedule = new ArrayList<>(sortedCarriers.size());
        int iBig = 0, iSmall = 0;
        while (iBig < largeCarriers.size() || iSmall < smallCarriers.size()) {
            // take one big if available
            if (iBig < largeCarriers.size()) {
                interleavedSchedule.add(largeCarriers.get(iBig++));
            }
            // then up to (threads-1) small ones
            int taken = 0;
            while (taken < smallBatchSize && iSmall < smallCarriers.size()) {
                interleavedSchedule.add(smallCarriers.get(iSmall++));
                taken++;
            }
        }

        // Log schedule summary
        LOGGER.info("Routing schedule prepared: toRoute={} (cachedAlready={}), large={}, small={}, threads={}, smallBatchSize={}",
                sortedCarriers.size(), cachedBefore, largeCarriers.size(), smallCarriers.size(), threads, smallBatchSize);
        if (!largeCarriers.isEmpty()) {
            String bigPreview = largeCarriers.stream()
                    .map(c -> c.getId() + "(" + c.getServices().size() + ")")
                    .collect(Collectors.joining(", "));
            LOGGER.info("Largest remaining carriers: {}", bigPreview);
        }

        // Start global status scheduler
        startStatusSchedulerIfNeeded();

        AtomicInteger progress = new AtomicInteger();
        long startTime = System.currentTimeMillis();

        int total = interleavedSchedule.size();
        var finished = new AtomicInteger();
        var smallRemaining = new AtomicInteger(smallCarriers.size());
        var largeRemaining = new AtomicInteger(largeCarriers.size());
        var futures = new ArrayList<Future<?>>(total);
        try {
            for (Carrier carrier : interleavedSchedule) {
                futures.add(workers.submit(() -> {
                    long started = System.nanoTime();
                    routeCarrier(carrier, netBasedCosts, network, progress, total, carrierType);
                    boolean large = carrier.getServices().size() >= BIG_THRESHOLD;
                    (large ? largeRemaining : smallRemaining).decrementAndGet();
                    LOGGER.info("[UPDATE] Finished carrier {} class={} ({} / {}) in {}s -> remaining small={} large={}",
                            carrier.getId(), large ? "LARGE" : "SMALL", finished.incrementAndGet(), total,
                            String.format(Locale.ROOT, "%.3f", (System.nanoTime() - started) / 1e9),
                            smallRemaining.get(), largeRemaining.get());
                }));
            }
            for (int i = 0; i < futures.size(); i++) {
                try {
                    futures.get(i).get();
                } catch (ExecutionException e) {
                    if (rejected == null || !(e.getCause() instanceof RoutingSolutions.IncompletePlanException)) {
                        throw e;
                    }
                    var carrier = interleavedSchedule.get(i);
                    rejected.add(carrier.getId());
                    LOGGER.warn("Returning wave {} to vans: {}", carrier.getId(), e.getCause().getMessage());
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted during " + carrierType + " routing", e);
        } catch (ExecutionException e) {
            throw new IllegalStateException("Failed " + carrierType + " routing: " + e.getCause(), e.getCause());
        } finally {
            stopStatusScheduler();
        }
        long endTime = System.currentTimeMillis();
        LOGGER.info("Finished routing ({} newly routed + {} cached) using {} in {} seconds.",
                carriersNeedingRouting.size(), cachedBefore, threadingType, (endTime - startTime) / 1000);
    }

    /**
     * Routes a single carrier.
     *
     * @param carrier       The carrier to be routed.
     * @param netBasedCosts The network-based transport costs.
     * @param network       The network.
     * @param progress      The current progress counter.
     * @param totalCarriers The total number of carriers.
     */
    private void routeCarrier(Carrier carrier, VRPTransportCosts netBasedCosts, Network network,
            AtomicInteger progress, int totalCarriers, String overrideCarrierType) {
        int services = carrier.getServices().size();
        int deliveriesTotal = getOrComputeTotalDeliveries(carrier);
        String clazz = services >= BIG_THRESHOLD ? "LARGE" : "SMALL";
        int idx = progress.incrementAndGet();
        LOGGER.info("[START] {} carrier {} ({}/{}) services={} deliveries={} class={}",
                clazz, carrier.getId(), idx, totalCarriers, services, deliveriesTotal, clazz);
        String provider = Optional.ofNullable(carrier.getAttributes().getAttribute("provider"))
                .map(Object::toString).orElse("unknown");
        String attrCarrierType = carrier.getAttributes().getAttribute("carrierType") == null ? "delivery"
                : carrier.getAttributes().getAttribute("carrierType").toString();
        String effectiveCarrierType = (overrideCarrierType != null && !overrideCarrierType.isBlank()) ? overrideCarrierType : attrCarrierType;
        double start = System.currentTimeMillis();
        String workerThread = Thread.currentThread().getName();
        if (statusLogger != null) {
            statusLogger.appendStart(effectiveCarrierType, carrier.getId().toString(), provider,
                    services, clazz, threadingType.toString(), workerThread);
        }
        activeCarriers.put(carrier.getId().toString(), new ActiveCarrier(
                carrier.getId().toString(), provider, effectiveCarrierType, services, deliveriesTotal, clazz, (long) start, workerThread));
        Throwable failure = null;
        int serviceCount = services;
        int jspritIterations = getJspritIterations();
        try {
            VehicleRoutingProblem vrp = HAGRIDRouterUtils.createRoutingProblem(carrier, network, netBasedCosts);
            VehicleRoutingAlgorithm algorithm = HAGRIDRouterUtils.configureAlgorithm(
                    vrp, serviceCount, jspritIterations, network, getUTurnPenaltyCost(), searchSeed(), carrier);
            AtomicInteger iterationCounter = new AtomicInteger(0);
            algorithm.addListener(
                    (IterationEndsListener) (iteration, problem, solutions) -> iterationCounter.incrementAndGet());
            algorithm.addListener(new IterationEndsListener() {
                @Override
                public void informIterationEnds(int iteration,
                        VehicleRoutingProblem problem,
                        Collection<VehicleRoutingProblemSolution> solutions) {
                    if (solutions.isEmpty()) {
                        LOGGER.warn("Carrier {}: Iteration {} no solution yet.", carrier.getId(), iteration);
                        return;
                    }
                    VehicleRoutingProblemSolution best = Solutions.bestOf(solutions);
                    LOGGER.info("Carrier {}: Iteration {} BestCost={} Routes={} Unassigned={} VehiclesUsed={} TransportTime={}s",
                            carrier.getId(),
                            iteration,
                            String.format("%.2f", best.getCost()),
                            best.getRoutes().size(),
                            best.getUnassignedJobs().size(),
                            best.getRoutes().stream().map(route -> route.getVehicle().getId()).distinct().count(),
                            getTotalTransportTime(best));
                }
            });
            long jspritStart = System.currentTimeMillis();
            var candidates = algorithm.searchSolutions();
            long jspritEnd = System.currentTimeMillis();
            LOGGER.info("JSPRIT search for carrier {} finished. Search took {}s (class={} deliveries={})",
                    carrier.getId(), (System.currentTimeMillis() - start) / 1000, clazz, deliveriesTotal);
            // Step B warns if its own uTurnPenalty differs from the value routing used here.
            HAGRIDRouterUtils.recordUTurnPenalty(carrier, getUTurnPenaltyCost());
            CarriersUtils.setJspritIterations(carrier, iterationCounter.get());
            long routeStart = System.currentTimeMillis();
            CarrierPlan newPlan = RoutingSolutions.completePlan(carrier, candidates, netBasedCosts);
            long routeEnd = System.currentTimeMillis();
            carrier.addPlan(newPlan);
            carrier.setSelectedPlan(newPlan);
            double timeForPlanningAndRouting = (System.currentTimeMillis() - start) / 1000;
            CarriersUtils.setJspritComputationTime(carrier, timeForPlanningAndRouting);
            LOGGER.info("[END] {} carrier {} took {}s; services={} deliveries={}",
                    clazz, carrier.getId(), (System.currentTimeMillis() - start) / 1000, serviceCount, deliveriesTotal);
            int shipments = carrier.getShipments().size();
            int totalCapacityDemand = carrier.getServices().values().stream()
                    .mapToInt(CarrierService::getCapacityDemand).sum();
            int b2b = carrier.getServices().values().stream()
                    .map(s -> s.getAttributes().getAttribute("b2b"))
                    .mapToInt(o -> (o instanceof Integer) ? (Integer) o : 0)
                    .sum();
            int b2c = carrier.getServices().values().stream()
                    .map(s -> s.getAttributes().getAttribute("b2c"))
                    .mapToInt(o -> (o instanceof Integer) ? (Integer) o : 0)
                    .sum();
            double jspritSeconds = (jspritEnd - jspritStart) / 1000.0;
            double routeSeconds = (routeEnd - routeStart) / 1000.0;
            double totalSeconds = (System.currentTimeMillis() - start) / 1000.0;
            metrics.add(new CarrierRoutingMetrics(
                    carrier.getId().toString(), provider, services, shipments, totalCapacityDemand,
                    b2b, b2c, clazz, threadingType.toString(), effectiveCarrierType,
                    jspritSeconds, routeSeconds, totalSeconds));
            // ---- Persist to cache AFTER successful routing ----
            if (carrierCacheEnabled) {
                try { persistCarrierToCache(carrier); } catch (Exception e) { LOGGER.warn("Cache persist failed {}: {}", carrier.getId(), e.toString()); }
            }
        } catch (RuntimeException ex) {
            failure = ex;
            if (ex instanceof RoutingSolutions.IncompletePlanException) throw ex;
            throw new IllegalStateException("Routing failed for carrier " + carrier.getId() + ": " + ex.getMessage(), ex);
        } catch (Error error) {
            failure = error;
            throw error;
        } finally {
            synchronized (this) {
                activeCarriers.remove(carrier.getId().toString());
            }
            if (statusLogger != null) {
                double elapsed = (System.currentTimeMillis() - start) / 1000.0;
                if (failure == null) {
                    statusLogger.appendDone(effectiveCarrierType, carrier.getId().toString(), provider,
                            services, clazz, threadingType.toString(), elapsed, workerThread);
                } else {
                    statusLogger.appendError(effectiveCarrierType, carrier.getId().toString(), provider,
                            services, clazz, threadingType.toString(), elapsed, workerThread, failure.toString());
                }
            }
        }
    }

    private double getTotalTransportTime(VehicleRoutingProblemSolution solution) {
        return solution.getRoutes().stream()
                .mapToDouble(route -> route.getEnd().getArrTime() - route.getStart().getEndTime())
                .sum();
    }

    // ===== Cache helper methods =====
    private boolean tryRestoreCarrierPlanFromCache(Carrier targetCarrier, int services, String clazz,
            VRPTransportCosts costs) {
        if (!carrierCacheEnabled || !CACHE_IO_AVAILABLE) return false;
        Path file = buildCacheFilePath(targetCarrier.getId().toString());
        if (file == null || !Files.exists(file)) return false;
        long t0 = System.currentTimeMillis();
        Carriers tmp = new Carriers();
        CarrierVehicleTypes vehicleTypesForRead = this.sharedVehicleTypes != null ? this.sharedVehicleTypes : new CarrierVehicleTypes();
        try {
            // Read single-carrier plan file
            new CarrierPlanXmlReader(tmp, vehicleTypesForRead).readFile(file.toString());
            Carrier cached = tmp.getCarriers().get(targetCarrier.getId());
            if (cached == null) return false;
            Object v = cached.getAttributes().getAttribute("cacheVersion");
            if (v == null || !CACHE_VERSION.equals(v.toString())) return false;
            if (cached.getSelectedPlan() == null
                    || !routingSettings(targetCarrier).equals(cached.getAttributes().getAttribute("routingSettings"))
                    || !RoutingSolutions.rerouteIfComplete(targetCarrier, cached.getSelectedPlan(), costs)) {
                LOGGER.warn("Ignoring cached tours with mismatched demand for carrier {}", targetCarrier.getId());
                return false;
            }

            // Only transfer the validated plan. Demand, fleet and attributes belong to this run.
            CarrierPlan restored = cached.getSelectedPlan();
            targetCarrier.addPlan(restored);
            targetCarrier.setSelectedPlan(restored);
            HAGRIDRouterUtils.recordUTurnPenalty(targetCarrier, getUTurnPenaltyCost());
            HAGRIDRouterUtils.recordUnassignedJobs(targetCarrier, List.of());
            copyAttrIfExists(cached, targetCarrier, "cacheVersion");
            copyAttrIfExists(cached, targetCarrier, "routingSettings");
            copyAttrIfExists(cached, targetCarrier, "jspritIterations");
            copyAttrIfExists(cached, targetCarrier, "jspritComputationTime");
            // compute and store deliveries
            int deliveriesTotal = getOrComputeTotalDeliveries(targetCarrier);
            double dt = (System.currentTimeMillis() - t0) / 1000.0;
            LOGGER.info("[CACHE-RESTORED] carrier={} services={} deliveries={} class={} time={}s", targetCarrier.getId(), services, deliveriesTotal, clazz, String.format(java.util.Locale.ROOT, "%.3f", dt));
            return true;
        } catch (Exception e) {
            LOGGER.warn("Cache read failed (CarrierPlanXmlReader) for {}: {}", targetCarrier.getId(), e.toString());
            return false;
        }
    }

    private Long searchSeed() {
        return hagridConfigRef == null ? null : hagridConfigRef.routing().getJspritSeed();
    }

    // The XML reader resolves vehicle types from the current run. Store the original parameters
    // separately so changes to a type with the same ID cannot masquerade as a cache hit.
    private String routingSettings(Carrier carrier) {
        var settings = new java.util.StringJoiner("\0");
        if (hagridConfigRef != null && !hagridConfigRef.network().getReductionKey().isEmpty()) {
            settings.add(hagridConfigRef.network().getReductionKey());
        }
        if (WhiteLabelStage.of(carrier) == WhiteLabelStage.TRANSFER) {
            settings.add("transfer-fastest-v1");
        }
        for (String name : List.of("routingNetworkId", "sourceId", "destinationHub", "waveId", "operator",
                "maxTourM", "releaseAt", "unloadBy", "returnBy", "handlingSeconds", "supplyStage",
                hagrid.core.Overtime.ATTRIBUTE, "payloadKg", "serviceSecondsPerStop", "serviceSecondsPerParcel")) {
            Object value = carrier.getAttributes().getAttribute(name);
            if (value != null) settings.add(name).add(value.toString());
        }
        var fleet = carrier.getCarrierCapabilities();
        settings.add(CarriersUtils.getCarrierMode(carrier)).add(fleet.getFleetSize().name())
                .add(Integer.toString(getJspritIterations())).add(Double.toString(getUTurnPenaltyCost()))
                .add(Objects.toString(searchSeed(), System.getProperty(HAGRIDRouterUtils.JSPRIT_SEED_PROPERTY, "")));
        fleet.getCarrierVehicles().values().stream().sorted(Comparator.comparing(v -> v.getId().toString()))
                .forEach(vehicle -> {
                    var type = vehicle.getType();
                    var cost = type.getCostInformation();
                    settings.add(vehicle.getId().toString()).add(vehicle.getLinkId().toString())
                            .add(Double.toString(vehicle.getEarliestStartTime()))
                            .add(Double.toString(vehicle.getLatestEndTime()))
                            .add(type.getId().toString()).add(type.getNetworkMode())
                            .add(String.valueOf(type.getCapacity().getOther()))
                            .add(Double.toString(type.getMaximumVelocity()))
                            .add(String.valueOf(cost.getFixedCosts())).add(String.valueOf(cost.getCostsPerMeter()))
                            .add(String.valueOf(cost.getCostsPerSecond()))
                            .add(String.valueOf(VehicleUtils.getCostsPerSecondInService(cost)))
                            .add(String.valueOf(VehicleUtils.getCostsPerSecondWaiting(cost)))
                            .add(new java.util.TreeSet<>(RoutingSolutions.normalizedSkills(
                                    CarriersUtils.getSkills(type))).toString());
                });
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(settings.toString().getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private void persistCarrierToCache(Carrier carrier) {
        if (!carrierCacheEnabled || !CACHE_IO_AVAILABLE) return;
        if (carrier.getSelectedPlan() == null) return;
        try {
            carrier.getAttributes().putAttribute("cacheVersion", CACHE_VERSION);
            carrier.getAttributes().putAttribute("routingSettings", routingSettings(carrier));
            getOrComputeTotalDeliveries(carrier);
            Carriers wrapper = new Carriers();
            wrapper.addCarrier(carrier);
            Path file = buildCacheFilePath(carrier.getId().toString());
            if (file == null) return;
            Path tmp = file.resolveSibling(file.getFileName().toString() + ".tmp");
            long t0 = System.currentTimeMillis();
            // The normal HH:mm:ss export truncates fractional durations and departures.
            new CarrierPlanWriter(wrapper).writeWithTimeInSeconds(tmp.toString());
            try {
                Files.move(tmp, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE);
            } catch (Exception e) {
                try { Files.move(tmp, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING); } catch (Exception ignored) {}
            }
            double dt = (System.currentTimeMillis() - t0) / 1000.0;
            LOGGER.info("[CACHE-WRITE] carrier={} file={} time={}s deliveries={} services={}", carrier.getId(), file.getFileName(), String.format(java.util.Locale.ROOT, "%.3f", dt), getOrComputeTotalDeliveries(carrier), carrier.getServices().size());
        } catch (Exception ex) {
            LOGGER.warn("Cache write failed (CarrierPlanWriter) for {}: {}", carrier.getId(), ex.toString());
        }
    }

    private Path buildCacheFilePath(String carrierId) {
        if (carrierCacheDir == null) return null;
        String runId = getRunIdSafe();
        return carrierCacheDir.resolve(CACHE_FILE_PREFIX + runId + "_" + carrierId + CACHE_FILE_SUFFIX);
    }
    private void copyAttrIfExists(Carrier src, Carrier dst, String key) { Object val = src.getAttributes().getAttribute(key); if (val != null) dst.getAttributes().putAttribute(key, val); }

    // Reflection helpers to avoid compile issues if config API differs
    private boolean invokeBoolean(Object target, String method, boolean def, boolean fallback) {
        try {
            return (boolean) target.getClass().getMethod(method).invoke(target);
        } catch (Exception e) {
            return fallback;
        }
    }

    private String invokeString(Object target, String method, String def, String fallback) {
        try {
            return (String) target.getClass().getMethod(method).invoke(target);
        } catch (Exception e) {
            return fallback;
        }
    }

    /**
     * Preload cached plans for carriers that have individual cache files.
     * @return number of carriers restored from cache
     */
    private int preloadCarrierPlansFromCache(Carriers carriers, VRPTransportCosts costs) {
        if (!carrierCacheEnabled || !CACHE_IO_AVAILABLE) return 0;
        int hits = 0;
        for (Carrier c : carriers.getCarriers().values()) {
            if (c.getSelectedPlan() != null) continue; // already has plan
            int services = c.getServices().size();
            String clazz = services >= BIG_THRESHOLD ? "LARGE" : "SMALL";
            if (tryRestoreCarrierPlanFromCache(c, services, clazz, costs) && c.getSelectedPlan() != null) {
                // Only count restored plan; do NOT generate metrics here (metrics reflect runtime routing only)
                hits++;
            }
        }
        return hits;
    }

    private int getOrComputeTotalDeliveries(Carrier carrier) {
        Object v = carrier.getAttributes().getAttribute("totalDeliveries");
        if (v instanceof Integer) return (Integer) v;
        int sum = carrier.getServices().values().stream().mapToInt(CarrierService::getCapacityDemand).sum();
        carrier.getAttributes().putAttribute("totalDeliveries", sum);
        return sum;
    }

    // Helper to obtain runId from config (fallback to 'run')
    private String getRunIdSafe() {
        String sys = System.getProperty("hagrid.runId");
        if (sys != null && !sys.isBlank()) return sys;
        if (hagridConfigRef != null) {
            try {
                Object v = hagridConfigRef.getClass().getMethod("getRunId").invoke(hagridConfigRef);
                if (v != null) return v.toString();
            } catch (Exception ignored) {}
        }
        return "run";
    }
}
