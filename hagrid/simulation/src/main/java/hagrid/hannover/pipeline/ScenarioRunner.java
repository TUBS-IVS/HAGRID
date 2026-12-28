/* *********************************************************************** *
 * project: org.matsim.*
 * *********************************************************************** *
 *                                                                         *
 * copyright       : (C) 2026 by the members listed in the COPYING,        *
 *                   LICENSE and WARRANTY file.                            *
 * email           : info at matsim dot org                                *
 *                                                                         *
 * *********************************************************************** *
 *                                                                         *
 *   This program is free software; you can redistribute it and/or modify  *
 *   it under the terms of the GNU General Public License as published by  *
 *   the Free Software Foundation; either version 2 of the License, or     *
 *   (at your option) any later version.                                   *
 *   See also COPYING, LICENSE and WARRANTY file                           *
 *                                                                         *
 * *********************************************************************** */

package hagrid.hannover.pipeline;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Objects;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import com.google.inject.Guice;
import com.google.inject.Injector;

import hagrid.core.HagridConfig;
import hagrid.core.HagridPaths;
import hagrid.core.util.StudyArea;
import hagrid.hannover.HagridModule;
import hagrid.hannover.HannoverPaths;
import hagrid.hannover.util.Region;
import hagrid.hannover.pipeline.ScenarioConfig.DispatchWindow;
import hagrid.hannover.pipeline.ScenarioConfig.VehicleConfig;
import hagrid.hannover.pipeline.ScenarioConfig.VehicleSchedule;

/**
 * Orchestrates the execution of HAGRID demand pipeline scenarios.
 * <p>
 * This class handles all the complexity of running scenarios:
 * <ul>
 *   <li>Iterating over concepts and dates</li>
 *   <li>Setting up logging per run</li>
 *   <li>Configuring the cache</li>
 *   <li>Applying scenario configuration to HagridConfig</li>
 *   <li>Executing the pipeline steps</li>
 *   <li>Writing summaries</li>
 * </ul>
 * </p>
 * 
 * @author HAGRID Team
 */
public final class ScenarioRunner {
  /** Bind a run directory (including its routing cache) to the resolved inputs before writing logs. */
  static void reserveOutput(Path folder, ScenarioConfig scenario) {
    var json = new ObjectMapper();
    var run = json.createObjectNode();
    String concept = scenario.getConcepts().getFirst();
    LocalDate date = scenario.getDates().getFirst();
    var config = new HagridConfig();
    config.setConcept(concept);
    config.setSimulationDate(date);
    var planning = scenario.getPipelineSettings();
    run.put("schemaVersion",1);
    run.put("runId",scenario.createRunId(concept,date));
    run.put("date",date.toString());
    run.put("area",scenario.getFilterRegions());
    run.put("comparisonSeed",scenario.comparisonSeed());
    run.put("threads",scenario.routing().getThreads());
    run.put("jspritSeed",Objects.requireNonNullElse(scenario.routing().getJspritSeed(),4711L));
    run.put("jspritIterations",planning.getJspritIterations());
    run.put("routingCache",planning.isCachingEnabled());
    run.put("mergeServices",planning.isApplyServiceSimplifier());
    run.putPOJO("network",scenario.experiment().network());
    run.putPOJO("simulation",scenario.experiment().simulation());
    run.putPOJO("vanSizes",scenario.getVehicleConfig().getDefaultVehicleSizes());
    run.putPOJO("dispatchHours",scenario.getVehicleConfig().getCustomDispatchHours("default"));
    run.putPOJO("customerWindowHours",List.of(scenario.getDeliveryTimeWindowStartHour(),
        scenario.getDeliveryTimeWindowEndHour()));
    run.putPOJO("whiteLabel",scenario.getWhiteLabel(concept));
    run.putPOJO("cargoBike",scenario.cargoBike());
    if (scenario.experiment().transfer() != null) run.putPOJO("transfer", scenario.transfer());
    run.put("parcelLedger", true);
    if (scenario.overtime() != null) run.putPOJO("overtime", scenario.overtime());
    if (scenario.recovery() != null) run.putPOJO("recovery", scenario.recovery());
    var inputs = run.putObject("inputs");
    Path manifest = folder.resolve("scenario.json");
    try {
      var files = new ArrayList<>(List.of(Path.of(config.getHubDataPath()), Path.of(config.getVehicleTypePath()),
          Path.of(config.getNetworkXmlPath()), Path.of(config.getFreightDemandPath())));
      if (scenario.cargoBike().needsBikeNetwork()) files.add(config.cargoBikeNetwork());
      for (Path path : files) {
        String key = path.toAbsolutePath().normalize().toString();
        if (Files.isRegularFile(path)) {
          inputs.put(key,com.google.common.io.Files.asByteSource(path.toFile())
              .hash(com.google.common.hash.Hashing.sha256()).toString());
        } else {
          inputs.putNull(key);
        }
      }
      String resolved = json.writerWithDefaultPrettyPrinter().writeValueAsString(run);
      if (Files.exists(manifest)) {
        // Map iteration order can change across JVMs. Compare JSON values, preserving array order.
        var reader = json.reader()
            .with(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY)
            .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
        if (!reader.readTree(Files.readString(manifest)).equals(reader.readTree(resolved))) {
          throw new IllegalStateException("Different scenario already exists in " + folder);
        }
        return;
      }
      Files.createDirectories(folder);
      try (var entries=Files.list(folder)) {
        if (entries.findAny().isPresent()) {
          throw new IllegalStateException("Existing run without scenario metadata in " + folder);
        }
      }
      Files.writeString(manifest,resolved,StandardOpenOption.CREATE_NEW);
    } catch (IOException e) {
      throw new UncheckedIOException("Cannot reserve scenario output " + folder,e);
    }
  }


	private static final Logger LOGGER = LogManager.getLogger(ScenarioRunner.class);

	private static final DateTimeFormatter RUN_TS_FORMAT = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss");

	private final ScenarioConfig scenarioConfig;
	private final Path pipelineRoot;
	private final Path configXmlPath;

	/**
	 * Creates a new ScenarioRunner with the given configuration.
	 *
	 * @param scenarioConfig the scenario configuration
	 */
	public ScenarioRunner(ScenarioConfig scenarioConfig) {
		this(scenarioConfig, new HagridPaths().getPipelineRoot());
	}

	/**
	 * Creates a new ScenarioRunner with the given configuration and pipeline root.
	 *
	 * @param scenarioConfig the scenario configuration
	 * @param pipelineRoot   the root directory of the pipeline
	 */
	public ScenarioRunner(ScenarioConfig scenarioConfig, Path pipelineRoot) {
		this.scenarioConfig = scenarioConfig;
		this.pipelineRoot = pipelineRoot;
		this.configXmlPath = pipelineRoot.resolve("input").resolve(StudyArea.HANNOVER.folder())
				.resolve("config").resolve("config.xml");
	}

	/**
	 * Runs all configured scenarios (concepts x dates).
	 */
	public void runAll() {
		LOGGER.info("Starting HAGRID Demand Pipeline for {} concept(s) and {} date(s)...",
				scenarioConfig.getConcepts().size(), scenarioConfig.getDates().size());

		for (String concept : scenarioConfig.getConcepts()) {
			LOGGER.info("--- Concept batch start: {} ---", concept);
			for (LocalDate date : scenarioConfig.getDates()) {
				runSingleScenario(concept, date);
			}
			LOGGER.info("--- Concept batch finished: {} ---", concept);
		}

		LOGGER.info("All demand pipeline scenarios completed.");
	}

	/**
	 * Runs a single scenario for the given concept and date.
	 *
	 * @param concept the concept name
	 * @param date    the simulation date
	 */
	public void runSingleScenario(String concept, LocalDate date) {
		String runId = scenarioConfig.createRunId(concept, date);
		LocalDateTime startedAt = LocalDateTime.now();

		LOGGER.info("--------------------------------------------------");
		LOGGER.info("Processing scenario: {}", runId);
		LOGGER.info("--------------------------------------------------");

		// Setup per-run logging
		if (scenarioConfig.scenarioFile() != null) {
      var paths = new HagridPaths(pipelineRoot);
      paths.initializeRun(runId);
      reserveOutput(paths.runDir(), scenarioConfig);
    }
    PipelineLogger runLogger = setupLogging(runId, startedAt);

		try {
			// Setup cache configuration
			CacheConfig cacheConfig = setupCacheConfig(runId);

			// Create and configure Guice injector
			Injector injector = createConfiguredInjector(concept, date, cacheConfig);

			// Execute pipeline
			executePipeline(injector);

			// Write summary
			writeSummary(runId, concept, date, startedAt, cacheConfig, injector);

			// Cleanup
			cleanup(injector);

			LOGGER.info("Finished scenario: {}", runId);
		} finally {
			// Detach per-run logger
			if (runLogger != null) {
				runLogger.detach();
			}
			// Clear global cache config
			CacheConfig.clearGlobal();
		}
	}

	// -------------------------------------------------------------------------
	// Private Helper Methods
	// -------------------------------------------------------------------------

	private PipelineLogger setupLogging(String runId, LocalDateTime startedAt) {
		String ts = startedAt.format(RUN_TS_FORMAT);
		HagridPaths paths = new HagridPaths(pipelineRoot);
		paths.initializeRun(runId);
		Path runLogDir = paths.logDir();

		try {
			Files.createDirectories(runLogDir);
			return PipelineLogger.attach(runLogDir.resolve("runner_" + ts + ".log"));
		} catch (Exception e) {
			LOGGER.warn("Could not setup per-run logging for {}: {}", runId, e.getMessage());
			return null;
		}
	}

	private CacheConfig setupCacheConfig(String runId) {
		HagridPaths paths = new HagridPaths(pipelineRoot);
		paths.initializeRun(runId);

		if (!scenarioConfig.getPipelineSettings().isCachingEnabled()) {
			return CacheConfig.builder()
					.enabled(false)
					.runId(runId)
					.cacheDirectory(paths.cacheDir())
					.build();
		}

		Path cacheBase = paths.cacheDir();
		CacheConfig cacheConfig = CacheConfig.builder()
				.enabled(true)
				.forRun(cacheBase, runId)
				.buildAndSetGlobal();

		cacheConfig.ensureDirectoryExists();
		LOGGER.info("Cache configured: {}", cacheConfig);

		return cacheConfig;
	}

	private Injector createConfiguredInjector(String concept, LocalDate date, CacheConfig cacheConfig) {
		// Create Guice injector
		Injector injector = Guice.createInjector(new HagridModule(configXmlPath.toString()));

		// Get and configure HagridConfig
		HagridConfig hagridConfig = injector.getInstance(HagridConfig.class);
		applyScenarioConfig(hagridConfig, concept, date, cacheConfig);

		// Create output directories for this run
		try {
			new HannoverPaths(hagridConfig.io()).createOutputDirectories();
		} catch (Exception e) {
			if (scenarioConfig.scenarioFile() != null) {
        throw new IllegalStateException("Cannot create scenario output", e);
      }
      LOGGER.warn("Could not create output directories: {}", e.getMessage());
		}

		return injector;
	}

	void applyScenarioConfig(HagridConfig hagridConfig, String concept,
			LocalDate date, CacheConfig cacheConfig) {
		
		// Basic scenario settings
		hagridConfig.setConcept(concept);
    hagridConfig.setCargoBike(scenarioConfig.cargoBike());
    hagridConfig.setRecovery(scenarioConfig.recovery());
    hagridConfig.setOvertime(scenarioConfig.overtime());
    hagridConfig.supply().setTransfer(scenarioConfig.transfer());
    hagridConfig.setComparisonSeed(scenarioConfig.comparisonSeed());
    hagridConfig.routing().setOptions(scenarioConfig.routing());
    hagridConfig.network().setScenarioFile(scenarioConfig.scenarioFile());
		hagridConfig.setWhiteLabel(scenarioConfig.getWhiteLabel(concept));
		hagridConfig.setTag(scenarioConfig.getTag());
		hagridConfig.setSimulationDate(date);
		hagridConfig.setFilterRegionsAsString(scenarioConfig.getFilterRegions());
		// Fail fast on an unknown region name, as before the names moved out of core.
		Region.fromNames(hagridConfig.getFilterRegions());

		// Vehicle configuration
		VehicleConfig vehicleConfig = scenarioConfig.getVehicleConfig();
		hagridConfig.clearProviderVehicleSizes();
		hagridConfig.setCepVehicleSizes(vehicleConfig.getDefaultVehicleSizes());

		// Log vehicle sizes per provider
		Map<String, List<String>> vehicleSizeLog = new LinkedHashMap<>();
		vehicleSizeLog.put("default", vehicleConfig.getDefaultVehicleSizes());

		for (String provider : vehicleConfig.getAllProviders()) {
			if (!"default".equals(provider)) {
				List<String> sizes = vehicleConfig.getVehicleSizesForProvider(provider);
				hagridConfig.setProviderVehicleSizes(provider, sizes);
				vehicleSizeLog.put(provider, sizes);
			}
		}
		LOGGER.info("Configured vehicle sizes per provider: {}", vehicleSizeLog);

		// Dispatch windows (when LMD vehicles can START tours)
		Map<String, DispatchWindow> windows = scenarioConfig.getDispatchWindows();
		for (Map.Entry<String, DispatchWindow> entry : windows.entrySet()) {
			String provider = entry.getKey();
			DispatchWindow window = entry.getValue();
			if ("default".equalsIgnoreCase(provider)) {
				hagridConfig.setDefaultDeliveryHours(window.getStartHour(), window.getEndHour());
			} else {
				hagridConfig.setDeliveryHours(provider, window.getStartHour(), window.getEndHour());
			}
		}
		LOGGER.info("Configured dispatch windows (vehicle start times): {}", windows);

		// Delivery time window (real TW for MATSim scoring penalties)
		int twStart = scenarioConfig.getDeliveryTimeWindowStartHour();
		int twEnd = scenarioConfig.getDeliveryTimeWindowEndHour();
		hagridConfig.routing().setDeliveryWindow(twStart, twEnd);
		LOGGER.info("Configured delivery time window (TW penalty): {}:00-{}:00", twStart, twEnd);

		// Dispatch hours based on vehicle schedules (considers custom hours and time shifts)
		hagridConfig.clearProviderDispatchHours();
		Set<String> allProviders = new LinkedHashSet<>();
		allProviders.add("default");
		allProviders.addAll(windows.keySet());
		allProviders.addAll(vehicleConfig.getAllProviders());

		Map<String, List<Integer>> dispatchHoursLog = new LinkedHashMap<>();
		for (String provider : allProviders) {
			DispatchWindow window = scenarioConfig.getDispatchWindow(provider);
			// Use VehicleConfig.computeDispatchHours which handles:
			// 1. Custom dispatch hours (if configured)
			// 2. Schedule preset + dispatch window
			// 3. Time shift adjustments
			List<Integer> dispatchHours = vehicleConfig.computeDispatchHours(provider, window);
			
			if (!dispatchHours.isEmpty()) {
				hagridConfig.setProviderDispatchHours(provider, dispatchHours);
				dispatchHoursLog.put(provider, dispatchHours);
			}
		}
		LOGGER.info("Computed dispatch hours per provider: {}", dispatchHoursLog);

		// Cache configuration (via HagridConfig if available)
		if (cacheConfig != null && cacheConfig.isEnabled()) {
			Path cacheDir = cacheConfig.getCacheDirectory();
			invokeSetter(hagridConfig, "setCarrierRoutingCacheEnabled", true);
			invokeSetter(hagridConfig, "setCarrierRoutingCacheDir", cacheDir.toString());
			LOGGER.info("Configured carrier routing cache: {}", cacheDir);
		} else {
			invokeSetter(hagridConfig, "setCarrierRoutingCacheEnabled", false);
			LOGGER.info("Carrier routing cache DISABLED by configuration");
		}
		
		// JSprit iterations configuration
		int jspritIterations = scenarioConfig.getPipelineSettings().getJspritIterations();
		hagridConfig.routing().setJspritIterations(jspritIterations);
		LOGGER.info("JSprit iterations: {}", jspritIterations);
	}

	private void executePipeline(Injector injector) {
		PipelineExecutor executor = new PipelineExecutor(injector);
		
		boolean applyServiceSimplifier = scenarioConfig.getPipelineSettings().isApplyServiceSimplifier();
		boolean runRouting = scenarioConfig.getPipelineSettings().isRunRouting();
		
		executor.executeAll(applyServiceSimplifier, runRouting);
	}

	private void writeSummary(String runId, String concept, LocalDate date, 
			LocalDateTime startedAt, CacheConfig cacheConfig, Injector injector) {
		
		HagridPaths paths = new HagridPaths(pipelineRoot);
		paths.initializeRun(runId);
		Path outputDir = paths.summaryDir();

		// Collect pipeline statistics from the Scenario
		PipelineStatistics pipelineStats = null;
		try {
			org.matsim.api.core.v01.Scenario scenario = injector.getInstance(org.matsim.api.core.v01.Scenario.class);
			pipelineStats = PipelineStatistics.collectFrom(scenario);
		} catch (Exception e) {
			LOGGER.warn("Could not collect pipeline statistics: {}", e.getMessage());
		}

		ScenarioSummaryWriter.RunContext context = ScenarioSummaryWriter.RunContext.builder()
				.runId(runId)
				.concept(concept)
				.simulationDate(date)
				.startedAt(startedAt)
				.outputDirectory(outputDir)
				.scenarioConfig(scenarioConfig)
				.cacheConfig(cacheConfig)
				.pipelineStatistics(pipelineStats)
				.build();
		
		ScenarioSummaryWriter.write(context);
	}

	private void cleanup(Injector injector) {
		// Allow GC to collect resources
		System.gc();
		
		try {
			Thread.sleep(2000); // Give GC some time
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
	}

	/**
	 * Reflection helper for optional config setters.
	 * Allows setting properties that may not exist in all versions.
	 */
	private static void invokeSetter(Object target, String methodName, Object value) {
		try {
			Class<?> clazz = target.getClass();
			for (var method : clazz.getMethods()) {
				if (method.getName().equals(methodName) && method.getParameterCount() == 1) {
					Class<?> paramType = method.getParameterTypes()[0];
					if (value instanceof Boolean b && (paramType == boolean.class || paramType == Boolean.class)) {
						method.invoke(target, b);
						return;
					}
					if (value instanceof String s && paramType == String.class) {
						method.invoke(target, s);
						return;
					}
				}
			}
		} catch (Exception ignored) {
			// Method may not exist - that's OK
		}
	}
}
