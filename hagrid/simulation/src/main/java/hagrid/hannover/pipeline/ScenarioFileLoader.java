package hagrid.hannover.pipeline;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonMappingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.cfg.CoercionAction;
import com.fasterxml.jackson.databind.cfg.CoercionInputShape;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.type.LogicalType;
import hagrid.core.BikeProfile;
import hagrid.core.CargoBikeConfig;
import hagrid.core.HagridConfig;
import hagrid.core.MicroHub;
import hagrid.core.MicroHubRule;
import hagrid.core.Overtime;
import hagrid.core.WhiteLabelConfig;
import hagrid.hannover.BicycleSpeeds;
import hagrid.hannover.pipeline.ScenarioFile.Chain;
import hagrid.hannover.pipeline.ScenarioFile.Document;
import hagrid.hannover.pipeline.ScenarioFile.Routing;
import hagrid.hannover.pipeline.ScenarioFile.Site;
import hagrid.hannover.util.Region;
import hagrid.hannover.util.SimulationBatGenerator.SimulationSettings;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Collectors;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.network.Link;
import org.matsim.api.core.v01.network.Node;
import org.matsim.core.network.NetworkUtils;
import org.matsim.core.network.io.MatsimNetworkReader;
import org.matsim.freight.carriers.CarrierVehicleTypeReader;
import org.matsim.freight.carriers.CarrierVehicleTypes;
import org.matsim.vehicles.VehicleType;

/** Strict schema-v1 parser and translation into one independent configuration per variant. */
public final class ScenarioFileLoader {
  private static final ObjectMapper JSON =
      JsonMapper.builder()
          .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
          .enable(
              DeserializationFeature.FAIL_ON_TRAILING_TOKENS,
              DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES,
              DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
          .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
          .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
          .withCoercionConfig(
              LogicalType.Textual,
              c -> {
                for (var shape :
                    List.of(
                        CoercionInputShape.Integer,
                        CoercionInputShape.Float,
                        CoercionInputShape.Boolean)) {
                  c.setCoercion(shape, CoercionAction.Fail);
                }
              })
          .build();

  private ScenarioFileLoader() {}

  public record ResolvedExperiment(List<ScenarioConfig> scenarios, SimulationSettings simulation) {
    public ResolvedExperiment {
      scenarios = List.copyOf(scenarios);
    }
  }

  public static ScenarioFile read(Path file) throws IOException {
    try {
      JsonNode root = JSON.readTree(file.toFile());
      rejectNulls(root, "");
      var document = JSON.treeToValue(root, Document.class);
      ScenarioFile result = new ScenarioFile(file.toAbsolutePath().normalize(), document);
      resolve(result);
      return result;
    } catch (JsonMappingException e) {
      StringBuilder path = new StringBuilder();
      for (var part : e.getPath()) {
        if (part.getFieldName() == null) {
          path.append("[").append(part.getIndex()).append("]");
        } else {
          if (!path.isEmpty()) path.append(".");
          path.append(part.getFieldName());
        }
      }
      throw new IllegalArgumentException(file + " " + path + " " + e.getOriginalMessage(), e);
    } catch (IOException e) {
      throw new IOException(file + " " + e.getMessage(), e);
    } catch (IllegalArgumentException e) {
      throw new IllegalArgumentException(file + " " + e.getMessage(), e);
    }
  }

  private static void rejectNulls(JsonNode node, String path) {
    check(node != null && !node.isNull() && !node.isMissingNode(), path, "null or missing");
    if (node.isArray()) {
      for (int i = 0; i < node.size(); i++) rejectNulls(node.get(i), path + "[" + i + "]");
    } else if (node.isObject()) {
      node.fields().forEachRemaining(e -> rejectNulls(e.getValue(), path + "." + e.getKey()));
    }
  }

  /** Also used by the legacy network-only reader. */
  public static Routing routing(JsonNode node) {
    if (node == null) return new Routing(null, null);
    rejectNulls(node, "routing");
    try {
      var routing = JSON.treeToValue(node, Routing.class);
      validateRouting(routing);
      return routing;
    } catch (IOException e) {
      throw new IllegalArgumentException("routing " + e.getMessage(), e);
    }
  }

  private static void validateRouting(Routing routing) {
    if (routing.threads() != null) positive(routing.threads(), "routing.threads");
    if (routing.jsprit() != null && routing.jsprit().iterations() != null)
      positive(routing.jsprit().iterations(), "routing.jsprit.iterations");
  }

  public static ResolvedExperiment resolve(ScenarioFile file) {
    var doc = file.document();
    check(doc.schemaVersion() == 1 || doc.schemaVersion() == 2, "schemaVersion", doc.schemaVersion());
    var network = require(doc.network(), "network");
    nonnegative(network.roadBufferKm() * 1000, "network.roadBufferKm");
    nonnegative(network.bikeBufferKm() * 1000, "network.bikeBufferKm");
    var routing = Objects.requireNonNullElse(doc.routing(), new Routing(null, null));
    validateRouting(routing);
    var search = Objects.requireNonNullElse(routing.jsprit(), new ScenarioFile.Jsprit(null, null));
    var run = require(doc.run(), "run");
    var planning =
        Objects.requireNonNullElse(run.planning(), new ScenarioFile.Planning(null, null, null, null));
    var sim =
        Objects.requireNonNullElse(
            run.simulation(), new ScenarioFile.Simulation(null, null, null, null));
    int iterations =
        iterations(
            planning.jspritIterations(), search.iterations(), 1, "run.planning.jspritIterations");
    var simulation =
        new SimulationSettings(
            positive(
                Objects.requireNonNullElse(sim.maxIterations(), 150),
                "run.simulation.maxIterations"),
            iterations(
                sim.jspritIterations(),
                search.iterations(),
                1000,
                "run.simulation.jspritIterations"),
            Boolean.TRUE.equals(sim.zoneCaching()),
            1500,
            1.0,
            !Boolean.FALSE.equals(sim.writeDashboard()));
    Set<Region> regions =
        switch (require(run.area(), "run.area")) {
          case "hannover_region", "region_hannover" -> EnumSet.complementOf(EnumSet.of(Region.ALL));
          case "hannover_city", "stadt_hannover" -> EnumSet.of(Region.HANNOVER);
          default -> throw new IllegalArgumentException("run.area " + run.area());
        };
    LocalDate date;
    try {
      date = LocalDate.parse(require(run.date(), "run.date"));
    } catch (DateTimeParseException e) {
      throw new IllegalArgumentException("run.date " + run.date(), e);
    }
    var van = require(doc.vanDelivery(), "vanDelivery");
    vehicle(van.vehicleSize(), "vanDelivery.vehicleSize");
    List<Integer> hours = require(van.dispatchHours(), "vanDelivery.dispatchHours");
    check(!hours.isEmpty(), "vanDelivery.dispatchHours", hours);
    int last = -1;
    for (int hour : hours) {
      check(hour > last && hour < 24, "vanDelivery.dispatchHours", hours);
      last = hour;
    }
    int[] window = window(van.customerWindow(), "vanDelivery.customerWindow");
    check(
        window[0] % 3600 == 0 && window[1] % 3600 == 0,
        "vanDelivery.customerWindow",
        "expected whole hours");
    var selected = unique(run.activeVariants(), "run.activeVariants", false);
    Map<String, MicroHub> hubs = new TreeMap<>();
    Map<String, BikeProfile> bikes = Objects.requireNonNullElse(doc.bikeProfiles(), Map.of());
    bikes.keySet().forEach(key -> id(key, "bikeProfiles"));
    Map<String, BikeProfile> vans = Objects.requireNonNullElse(doc.vehicleProfiles(), Map.of());
    vans.keySet().forEach(key -> id(key, "vehicleProfiles"));
    Map<String, ScenarioFile.HubProfile> profiles =
        Objects.requireNonNullElse(doc.hubProfiles(), Map.of());
    profiles.forEach((key, profile) -> {
      id(key, "hubProfiles");
      validateProfile(profile, "hubProfiles." + key);
    });
    if (doc.sites() != null) {
      doc.sites().forEach((id, site) -> hubs.put(id, hub(id, site, profiles)));
    }
    Map<String, Chain> chains = Objects.requireNonNullElse(doc.chains(), Map.of());
    chains.forEach((id, chain) -> validateChain(id, chain, hubs, bikes, vans));
    boolean version2 = doc.schemaVersion() == 2;
    check(version2 ? doc.whiteLabel() == null : doc.cooperations() == null,
        "schemaVersion", "use whiteLabel in v1 and cooperations in v2");
    Map<String, WhiteLabelConfig> groups = new TreeMap<>();
    if (doc.cooperations() != null) {
      doc.cooperations().forEach((key, value) -> {
        id(key, "cooperations");
        groups.put(key, pool(value, "cooperations." + key));
      });
    }
    Map<String, hagrid.core.DeliveryRecovery> policies =
        Objects.requireNonNullElse(doc.destinationRules(), Map.of());
    policies.keySet().forEach(key -> id(key, "destinationRules"));
    Map<String, Overtime> overtime = new TreeMap<>();
    if (doc.overtimeProfiles() != null) {
      check(version2, "schemaVersion", "overtimeProfiles require v2");
      doc.overtimeProfiles().forEach((key, profile) -> {
        id(key, "overtimeProfiles");
        overtime.put(key, resolveOvertime(require(profile, "overtimeProfiles." + key)));
      });
    }
    var defaultOvertime = doc.defaultOvertimeProfile() == null ? Overtime.STANDARD
        : require(overtime.get(doc.defaultOvertimeProfile()), "defaultOvertimeProfile");
    if (!version2) {
      check(doc.vehicleProfiles() == null, "schemaVersion", "vehicleProfiles require v2");
      check(doc.destinationRules() == null, "schemaVersion", "destinationRules require v2");
      chains.forEach((key, value) ->
          check("cargobike".equals(value.stages().getLast().mode()), "chains." + key, "schemaVersion"));
    }
    var variants = require(doc.variants(), "variants");
    var names = new HashSet<String>();
    for (var entry : variants.entrySet()) {
      String id = entry.getKey();
      id(id, "variants");
      var v = entry.getValue();
      String path = "variants." + id;
      if (v.overtimeProfile() != null) {
        check(overtime.containsKey(v.overtimeProfile()), path + ".overtimeProfile", v.overtimeProfile());
      }
      if (version2) {
        check(v.whiteLabel() == null, path, "use activeCooperations");
        if (v.activeDestinationRules() != null) {
          var active = unique(v.activeDestinationRules(), path + ".activeDestinationRules", true);
          check(active.size() <= 1, path, "overlapping home delivery rules");
          for (String key : active) {
            check(policies.containsKey(key), path + ".activeDestinationRules", key);
            require(run.comparisonSeed(), "run.comparisonSeed for " + key);
          }
        }
        var chosen = unique(v.activeCooperations(), path + ".activeCooperations", true);
        check(chosen.size() <= 1, path, "at most one shared operator wl per variant");
        chosen.forEach(key -> check(groups.containsKey(key), path + ".activeCooperations", key));
      } else {
        check(v.whiteLabel() != null && v.activeCooperations() == null && v.activeDestinationRules() == null, path + ".whiteLabel", id);
      }
      check(names.add(id.toLowerCase(Locale.ROOT)), "variants", id);
      for (String chain :
          unique(entry.getValue().activeChains(), "variants." + id + ".activeChains", true)) {
        check(chains.containsKey(chain), "variants." + id + ".activeChains", chain);
      }
    }
    var pooling = doc.whiteLabel() == null ? WhiteLabelConfig.OFF : pool(doc.whiteLabel(), "whiteLabel");
    var scenarios = new ArrayList<ScenarioConfig>();
    for (String name : selected) {
      var variant = require(variants.get(name), "run.activeVariants " + name);
      var wl = version2
          ? (variant.activeCooperations().isEmpty() ? WhiteLabelConfig.OFF
              : groups.get(variant.activeCooperations().getFirst()))
          : (variant.whiteLabel() ? pooling : WhiteLabelConfig.OFF);
      check(!Boolean.TRUE.equals(variant.whiteLabel()) || wl.enabled(), "whiteLabel.providers", name);
      var active = variant.activeDestinationRules();
      var recovery = active == null || active.isEmpty() ? null : policies.get(active.getFirst());
      var builder =
          ScenarioConfig.builder()
              .experiment(new ScenarioConfig.Experiment(file.path(), network, simulation, recovery,
                  planning.transfer(), variant.overtimeProfile() == null ? defaultOvertime : overtime.get(variant.overtimeProfile())))
              .tag(name)
              .dates(date)
              .filterRegions(regions.stream().map(Region::name).collect(Collectors.joining(",")))
              .whiteLabel(wl.enabled(), wl.providers().toArray(String[]::new))
              .transshipmentCostPerParcel(wl.costPerParcel())
              .vehicleSizes(van.vehicleSize())
              .dispatchWindow(hours.getFirst(), hours.getLast())
              .providerDispatchHours("default", hours)
              .deliveryTimeWindow(window[0] / 3600, window[1] / 3600)
              .applyServiceSimplifier(!Boolean.FALSE.equals(planning.mergeServices()))
              .enableCaching(Boolean.TRUE.equals(planning.routingCache()))
              .runRouting(true)
              .jspritIterations(iterations)
              .routing(routing.threads(), search.seed())
              .cargoBike(resolveRules(variant.activeChains(), chains, hubs, wl, regions, bikes, vans));
      if (run.comparisonSeed() != null) builder.comparisonSeed(run.comparisonSeed());
      if (!wl.transshipmentHub().isEmpty()) builder.transshipmentHub(wl.transshipmentHub());
      scenarios.add(builder.build());
    }
    return new ResolvedExperiment(scenarios, simulation);
  }

  private static WhiteLabelConfig pool(ScenarioFile.WhiteLabel group, String path) {
    return new WhiteLabelConfig(
        List.copyOf(unique(group.providers(), path + ".providers", false)),
        Objects.requireNonNullElse(group.transshipmentHubId(), ""),
        Objects.requireNonNullElse(group.costPerParcelEur(), 0.0));
  }

  private static Overtime resolveOvertime(ScenarioFile.OvertimeProfile profile) {
    var base = require(profile.defaultRule(), "overtimeProfiles.defaultRule");
    Map<String, Map<String, ScenarioFile.OvertimeOverride>> providers =
        Objects.requireNonNullElse(profile.byProvider(), Map.of());
    var rules = new TreeMap<String, Map<String, Overtime.Rule>>();
    var defaults = new TreeMap<String, Overtime.Rule>();
    defaults.put("*", base);
    var vehicles = providers.getOrDefault("*", Map.of());
    check(!vehicles.containsKey("*"), "overtimeProfiles", "use defaultRule for all vehicles");
    vehicles.forEach((type, override) -> defaults.put(type, override.apply(base)));
    rules.put("*", defaults);
    providers.forEach((provider, overrides) -> {
      check(!overrides.isEmpty(), "overtimeProfiles.byProvider", provider);
      overrides.keySet().forEach(type -> check(!type.isBlank(), "overtimeProfiles.byProvider", type));
      if (provider.equals("*")) return;
      id(provider, "overtimeProfiles.byProvider");
      var types = new TreeMap<>(defaults);
      var common = overrides.get("*");
      if (common != null) types.replaceAll((key, rule) -> common.apply(rule));
      overrides.forEach((type, override) -> {
        if (!type.equals("*")) types.put(type, override.apply(types.getOrDefault(type, types.get("*"))));
      });
      rules.put(provider, types);
    });
    return new Overtime(rules, !Boolean.FALSE.equals(profile.flexible()));
  }

  /** Validate only the external resources needed by the selected variants. */
  public static void validateInputs(ResolvedExperiment experiment) throws IOException {
    var config = new HagridConfig();
    var hubs = new TreeMap<String, MicroHub>();
    var bikeHubs = new TreeMap<String, MicroHub>();
    var sizes = new TreeSet<String>();
    var sources = new TreeSet<String>();
    for (var scenario : experiment.scenarios()) {
      var pooling = scenario.getWhiteLabel(scenario.getConcepts().getFirst());
      if (!pooling.transshipmentHub().isEmpty()) sources.add(pooling.transshipmentHub());
      sizes.addAll(scenario.getVehicleConfig().getDefaultVehicleSizes());
      for (var rule : scenario.cargoBike().rules()) {
        sources.add(rule.sourceId());
        sizes.add(rule.feederVehicleSize());
        if (rule.usesBike()) bikeHubs.put(rule.hub().id(), rule.hub());
        if (rule.bikeProfile() == null) sizes.add(rule.deliveryVehicleSize());
        hubs.put(rule.hub().id(), rule.hub());
      }
      System.out.printf(
          "%s providers=%s networks=%s threads=%d jspritSeed=%s planning=%d simulation=%d%n",
          scenario.getTag(),
          pooling,
          scenario.cargoBike().needsBikeNetwork() ? "car,cargobike" : "car",
          scenario.routing().getThreads(),
          Objects.requireNonNullElse(scenario.routing().getJspritSeed(), 4711L),
          scenario.getPipelineSettings().getJspritIterations(),
          experiment.simulation().jspritIter());
      scenario.cargoBike().rules().forEach(System.out::println);
      if (scenario.recovery() != null) {
        var rule = scenario.recovery();
        System.out.println("Recovery " + rule.action() + ", shops=" + rule.shops().size()
            + ", providers=" + (rule.providerRules() == null ? "all" : rule.providerRules().keySet()));
      }
    }
    if (!sources.isEmpty()) validateSources(Path.of(config.getHubDataPath()), sources, experiment);
    var types = new CarrierVehicleTypes();
    new CarrierVehicleTypeReader(types).readFile(config.getVehicleTypePath());
    for (var size : sizes) {
      String alias = size.contains("_") ? size.substring(size.indexOf('_') + 1) : size;
      if (alias.matches("[0-9]+")) alias = Integer.parseInt(alias) <= 165 ? "m" : "l";
      String type = alias.equals("bike") ? "ct_cep_bike" : "ct_cep_size_" + alias;
      var vehicle = types.getVehicleTypes().get(Id.create(type, VehicleType.class));
      check(
          vehicle != null && vehicle.getCapacity().getOther() > 0,
          config.getVehicleTypePath(),
          type);
    }
    Path car = Path.of(config.getNetworkXmlPath());
    check(Files.isRegularFile(car), "network.car", car);
    boolean hasShops = experiment.scenarios().stream()
        .anyMatch(scenario -> scenario.recovery() != null && !scenario.recovery().shops().isEmpty());
    if (!hubs.isEmpty() || hasShops) {
      var network = experiment.scenarios().getFirst().experiment().network();
      if (!bikeHubs.isEmpty()) {
        Path bike = config.cargoBikeNetwork();
        check(Files.isRegularFile(bike), "network.cargobike", bike);
        validateAccess(bike, "cargobike", bikeHubs.values(), network, experiment);
      }
      validateAccess(car, "car", hubs.values(), network, experiment);
    }
  }

  private static void validateSources(Path file, Set<String> sources, ResolvedExperiment experiment)
      throws IOException {
    Map<String, String> owners = new TreeMap<>();
    try (var rows = Files.lines(file)) {
      rows.skip(1)
          .filter(row -> !row.isBlank())
          .forEach(
              row -> {
                String[] parts = row.split(";", -1);
                check(parts.length >= 8, file.toString(), "invalid depot row");
                String owner = parts[2].trim().toLowerCase(Locale.ROOT);
                String id =
                    (owner + "_" + parts[7])
                        .toLowerCase(Locale.ROOT)
                        .replace("ß", "ss")
                        .replace("'", "")
                        .replace(" ", "_")
                        .replace("&", "")
                        .replace("\"", "")
                        .replace("__", "_")
                        .replace("ü", "ue")
                        .replace("ö", "oe")
                        .replace("ä", "ae");
                owners.put(id, owner.equals("dp/dhl") ? "dhl" : owner);
              });
    }
    for (String source : sources) check(owners.containsKey(source), file.toString(), source);
    for (var scenario : experiment.scenarios()) {
      var pooling = scenario.getWhiteLabel(scenario.getConcepts().getFirst());
      for (var rule : scenario.cargoBike().rules()) {
        String owner = owners.get(rule.sourceId());
        check(
            rule.operator().equals(pooling.operator(owner))
                || ("wl".equals(rule.operator())
                    && rule.sourceId().equals(pooling.transshipmentHub())),
            "chains." + rule.chainId() + ".byOperator." + rule.operator() + ".sourceId",
            rule.sourceId());
      }
    }
  }

  private static void validateAccess(
      Path file, String mode, Collection<MicroHub> hubs, ScenarioFile.Network options,
      ResolvedExperiment experiment) {
    var network = NetworkUtils.createNetwork();
    new MatsimNetworkReader(network).readFile(file.toString());
    if (mode.equals("cargobike") && options.bicycle() != null) {
      BicycleSpeeds.validate(network, options.bicycle());
    } else if (mode.equals("cargobike") && options.bikeSpeedKmh() != null
        && !options.bikeSpeedKmh().isEmpty()) {
      for (var link : network.getLinks().values()) {
        if (link.getAllowedModes().contains(mode)) ScenarioFile.Network.bikeClasses(link);
      }
    }
    for (var scenario : experiment.scenarios()) {
      if (scenario.recovery() == null) continue;
      for (var entry : scenario.recovery().shops().entrySet()) {
        String id = entry.getValue().links().get(mode);
        if (id == null) continue;
        var link = network.getLinks().get(Id.createLinkId(id));
        check(link != null && link.getAllowedModes().contains(mode) && hasReturnPath(link, mode),
            "shops." + entry.getKey() + ".links." + mode, id);
      }
    }
    for (var hub : hubs) {
      var access = mode.equals("car") ? hub.car() : hub.cargobike();
      String path = "sites." + hub.id() + ".access." + mode;
      var id = hagrid.hannover.demand.MicroHubPlanning.resolve(
          network.getLinks(), mode, hub, access);
      var link = network.getLinks().get(id);
      check(hasReturnPath(link, mode), path, "no return path for " + link.getId());
      System.out.println(path + " link=" + link.getId());
    }
  }

  private static boolean hasReturnPath(Link start, String mode) {
    var pending = new ArrayDeque<Node>();
    var visited = new HashSet<Node>();
    pending.add(start.getToNode());
    while (!pending.isEmpty()) {
      var node = pending.remove();
      if (node == start.getFromNode()) return true;
      if (!visited.add(node)) continue;
      for (var link : node.getOutLinks().values()) {
        if (link.getAllowedModes().contains(mode)) pending.add(link.getToNode());
      }
    }
    return false;
  }

  private static void validateProfile(ScenarioFile.HubProfile p, String path) {
    window(p.openingHours(), path + ".openingHours");
    positive(p.maxParcelsPerDay(), path + ".maxParcelsPerDay");
    nonnegative(p.handlingSeconds(), path + ".handlingSeconds");
    nonnegative(p.handlingCostPerParcelEur(), path + ".handlingCostPerParcelEur");
    if (p.unloadSecondsPerParcel() != null) {
      nonnegative(p.unloadSecondsPerParcel(), path + ".unloadSecondsPerParcel");
    }
    if (p.fixedEurPerDay() != null) nonnegative(p.fixedEurPerDay(), path + ".fixedEurPerDay");
    if (p.reloadSeconds() != null) nonnegative(p.reloadSeconds(), path + ".reloadSeconds");
  }

  private static <T> T override(T local, T fallback) {
    return local == null ? fallback : local;
  }

  private static MicroHub hub(String id, Site site, Map<String, ScenarioFile.HubProfile> profiles) {
    id(id, "sites");
    String path = "sites." + id;
    check("microHub".equals(site.type()), path + ".type", site.type());
    var location = require(site.location(), path + ".location");
    check("EPSG:25832".equals(location.crs()), path + ".location.crs", location.crs());
    check(
        Double.isFinite(location.x()) && Double.isFinite(location.y()),
        path + ".location",
        location);
    var access = require(site.access(), path + ".access");
    var base = site.profile() == null ? null :
        require(profiles.get(site.profile()), path + ".profile " + site.profile());
    var p = new ScenarioFile.HubProfile(
        override(site.openingHours(), base == null ? null : base.openingHours()),
        require(override(site.maxParcelsPerDay(), base == null ? null : base.maxParcelsPerDay()),
            path + ".maxParcelsPerDay"),
        require(override(site.handlingSeconds(), base == null ? null : base.handlingSeconds()),
            path + ".handlingSeconds"),
        require(override(site.handlingCostPerParcelEur(),
            base == null ? null : base.handlingCostPerParcelEur()), path + ".handlingCostPerParcelEur"),
        override(site.unloadSecondsPerParcel(), base == null ? null : base.unloadSecondsPerParcel()),
        override(site.fixedEurPerDay(), base == null ? null : base.fixedEurPerDay()),
        override(site.reloadSeconds(), base == null ? null : base.reloadSeconds()));
    validateProfile(p, path);
    int[] opening = window(p.openingHours(), path + ".openingHours");
    return new MicroHub(
        id,
        location.x(),
        location.y(),
        require(access.car(), path + ".access.car"),
        access.cargobike(),
        opening[0],
        opening[1],
        p.maxParcelsPerDay(), p.handlingSeconds(), p.handlingCostPerParcelEur(),
        p.unloadSecondsPerParcel(), override(p.fixedEurPerDay(), 0.0), p.reloadSeconds());
  }

  private static void validateChain(
      String id, Chain chain, Map<String, MicroHub> hubs, Map<String, BikeProfile> bikes,
      Map<String, BikeProfile> vans) {
    id(id, "chains");
    String p = "chains." + id;
    nonnegative(chain.priority(), p + ".priority");
    check("vanDelivery".equals(chain.fallback()), p + ".fallback", chain.fallback());
    var e = require(chain.eligibility(), p + ".eligibility");
    validateList(e.providers(), p + ".eligibility.providers", WhiteLabelConfig.PROVIDERS);
    validateList(e.segments(), p + ".eligibility.segments", List.of("B2B", "B2C"));
    validateList(e.stopTypes(), p + ".eligibility.stopTypes", List.of("home", "shop", "locker"));
    for (String municipality :
        unique(e.municipalities(), p + ".eligibility.municipalities", false)) {
      check(
          java.util.Arrays.stream(Region.values())
              .anyMatch(r -> r != Region.ALL && r.name().equalsIgnoreCase(municipality)),
          p + ".eligibility.municipalities",
          municipality);
    }
    distance(e.maxParcelKg(), p + ".eligibility.maxParcelKg");
    if (e.maxCustomerSnapM() != null) {
      distance(e.maxCustomerSnapM(), p + ".eligibility.maxCustomerSnapM");
    }
    var stages = require(chain.stages(), p + ".stages");
    check(stages.size() == 2, p + ".stages", "expected feeder and delivery");
    var feeder = stages.getFirst();
    var bike = stages.getLast();
    String f = p + ".stages[0]";
    String b = p + ".stages[1]";
    id(feeder.id(), f + ".id");
    id(bike.id(), b + ".id");
    check(!feeder.id().equals(bike.id()), b + ".id", bike.id());
    check("feeder".equals(feeder.type()), f + ".type", feeder.type());
    check("car".equals(feeder.mode()), f + ".mode", feeder.mode());
    vehicle(feeder.vehicleSize(), f + ".vehicleSize");
    check(feeder.vehicleProfile() == null, f + ".vehicleProfile", feeder.vehicleProfile());
    check(feeder.bikeProfile() == null, f + ".bikeProfile", feeder.bikeProfile());
    check(
        feeder.releaseAt() == null && feeder.maxOneWayM() == null && feeder.maxTourM() == null,
        f,
        "unexpected delivery fields");
    var hub =
        require(
            hubs.get(require(feeder.toSite(), f + ".toSite")), f + ".toSite " + feeder.toSite());
    check("delivery".equals(bike.type()), b + ".type", bike.type());
    if ("car".equals(bike.mode())) {
      if (bike.vehicleProfile() == null) {
        vehicle(bike.vehicleSize(), b + ".vehicleSize");
      } else {
        check("van".equals(bike.vehicleSize()) || "electricVan".equals(bike.vehicleSize()),
            b + ".vehicleSize", bike.vehicleSize());
        check(vans.containsKey(bike.vehicleProfile()), b + ".vehicleProfile", bike.vehicleProfile());
      }
      check(bike.bikeProfile() == null, b + ".bikeProfile", bike.bikeProfile());
    } else {
      check("cargobike".equals(bike.mode()), b + ".mode", bike.mode());
      check(bike.vehicleProfile() == null, b + ".vehicleProfile", bike.vehicleProfile());
      require(hub.cargobike(), "sites." + hub.id() + ".access.cargobike");
      check("bike".equals(bike.vehicleSize()), b + ".vehicleSize", bike.vehicleSize());
    }
    if (bike.bikeProfile() != null) {
      check(bikes.containsKey(bike.bikeProfile()), b + ".bikeProfile", bike.bikeProfile());
    }
    check(
        bike.toSite() == null && bike.departAt() == null && bike.unloadBy() == null,
        b,
        "unexpected feeder fields");
    distance(bike.maxOneWayM(), b + ".maxOneWayM");
    distance(bike.maxTourM(), b + ".maxTourM");
    int start = seconds(feeder.departAt(), f + ".departAt");
    int unload = seconds(feeder.unloadBy(), f + ".unloadBy");
    int release = seconds(bike.releaseAt(), b + ".releaseAt");
    int end = seconds(bike.returnBy(), b + ".returnBy");
    check(
        start < unload
            && unload >= hub.openSeconds()
            && unload < seconds(feeder.returnBy(), f + ".returnBy"),
        f + ".unloadBy",
        feeder.unloadBy());
    check(
        (long) unload + hub.handlingSeconds() <= release
            && release < end
            && end <= hub.closeSeconds(),
        b + ".releaseAt/returnBy",
        bike.releaseAt());
    var operators = require(chain.byOperator(), p + ".byOperator");
    check(!operators.isEmpty(), p + ".byOperator", "empty");
    operators.forEach(
        (op, spec) -> {
          String path = p + ".byOperator." + op;
          check("wl".equals(op) || e.providers().contains(op), path, op);
          id(spec.sourceId(), path + ".sourceId");
          var counts = require(spec.vehicleCounts(), path + ".vehicleCounts");
          check(
              counts.keySet().equals(Set.of(feeder.id(), bike.id())),
              path + ".vehicleCounts",
              counts);
          counts.forEach((stage, count) -> positive(count, path + ".vehicleCounts." + stage));
        });
  }

  private static CargoBikeConfig resolveRules(
      List<String> active,
      Map<String, Chain> chains,
      Map<String, MicroHub> hubs,
      WhiteLabelConfig pooling,
      Set<Region> regions,
      Map<String, BikeProfile> bikes, Map<String, BikeProfile> vans) {
    var rules = new ArrayList<MicroHubRule>();
    for (String id : active) {
      var chain = chains.get(id);
      var e = chain.eligibility();
      String path = "chains." + id;
      var feeder = chain.stages().getFirst();
      var bike = chain.stages().getLast();
      var hub = hubs.get(feeder.toSite());
      Map<String, Set<String>> origins = new TreeMap<>();
      for (String provider : e.providers())
        origins.computeIfAbsent(pooling.operator(provider), k -> new TreeSet<>()).add(provider);
      check(
          e.municipalities().stream()
              .allMatch(city -> regions.contains(Region.valueOf(city.toUpperCase(Locale.ROOT)))),
          path + ".eligibility.municipalities",
          e.municipalities());
      origins.forEach(
          (operator, providers) -> {
            var fleet = require(chain.byOperator().get(operator), path + ".byOperator." + operator);
            int depart = seconds(feeder.departAt(), path);
            int release = seconds(bike.releaseAt(), path);
            if ("wl".equals(operator) && !pooling.transshipmentHub().isEmpty()) {
              check(
                  release >= 27900
                      && (pooling.transshipmentHub().equals(fleet.sourceId()) || depart >= 27900),
                  path + ".stages",
                  "White Label requires availability at 07:45");
            }
            rules.add(
                new MicroHubRule(
                    id,
                    chain.priority(),
                    hub,
                    operator,
                    fleet.sourceId(),
                    providers,
                    Set.copyOf(e.municipalities()),
                    Set.copyOf(e.segments()),
                    Set.copyOf(e.stopTypes()),
                    e.maxParcelKg(),
                    e.maxCustomerSnapM() == null ? 50.0 : e.maxCustomerSnapM(),
                    feeder.vehicleSize(),
                    fleet.vehicleCounts().get(feeder.id()),
                    fleet.vehicleCounts().get(bike.id()),
                    depart,
                    seconds(feeder.unloadBy(), path),
                    seconds(feeder.returnBy(), path),
                    release,
                    seconds(bike.returnBy(), path),
                    bike.maxOneWayM(),
                    bike.maxTourM(),
                    bike.vehicleProfile() != null ? vans.get(bike.vehicleProfile())
                        : bike.bikeProfile() == null ? null : bikes.get(bike.bikeProfile()),
                    bike.vehicleSize()));
          });
    }
    return new CargoBikeConfig(rules);
  }

  private static void vehicle(String size, String field) {
    check(size != null && size.matches("[ml]|[1-9][0-9]*(?:_[ml])?"), field, size);
    new HagridConfig.VehicleConfig().getCapacity(size);
  }

  private static int[] window(List<String> times, String path) {
    check(times != null && times.size() == 2, path, times);
    int start = seconds(times.getFirst(), path + "[0]");
    int end = seconds(times.getLast(), path + "[1]");
    check(start < end, path, times);
    return new int[] {start, end};
  }

  private static int seconds(String time, String path) {
    check(time != null && time.matches("([01][0-9]|2[0-3]):[0-5][0-9]"), path, time);
    return LocalTime.parse(time).toSecondOfDay();
  }

  private static void validateList(List<String> values, String path, List<String> allowed) {
    for (String value : unique(values, path, false)) check(allowed.contains(value), path, value);
  }

  private static List<String> unique(List<String> values, String path, boolean allowEmpty) {
    check(
        values != null
            && (allowEmpty || !values.isEmpty())
            && new HashSet<>(values).size() == values.size(),
        path,
        values);
    return values;
  }

  private static void id(String id, String field) {
    check(id != null && id.matches("[a-zA-Z0-9][a-zA-Z0-9_-]*"), field, id);
  }

  private static int iterations(Integer stage, Integer shared, int fallback, String field) {
    return positive(stage != null ? stage : Objects.requireNonNullElse(shared, fallback), field);
  }

  private static int positive(int n, String path) {
    check(n > 0, path, n);
    return n;
  }

  private static void distance(Double n, String path) {
    check(n != null && n > 0 && Double.isFinite(n), path, n);
  }

  private static void nonnegative(double n, String path) {
    check(n >= 0 && Double.isFinite(n), path, n);
  }

  private static <T> T require(T value, String path) {
    check(value != null, path, "missing");
    return value;
  }

  private static void check(boolean valid, String path, Object value) {
    if (!valid) throw new IllegalArgumentException(path + " invalid: " + value);
  }
}
