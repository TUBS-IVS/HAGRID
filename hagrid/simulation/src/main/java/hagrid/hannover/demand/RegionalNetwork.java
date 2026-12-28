package hagrid.hannover.demand;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import hagrid.core.HagridConfig;
import hagrid.core.util.GeoUtils;
import hagrid.hannover.HannoverPaths;
import hagrid.hannover.util.Region;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import org.apache.logging.log4j.LogManager;
import org.geotools.api.referencing.crs.CoordinateReferenceSystem;
import org.geotools.api.referencing.operation.TransformException;
import org.geotools.referencing.CRS;
import org.locationtech.jts.geom.Coordinate;
import org.locationtech.jts.geom.CoordinateSequence;
import org.locationtech.jts.geom.CoordinateSequenceFilter;
import org.locationtech.jts.geom.Geometry;
import org.locationtech.jts.geom.prep.PreparedGeometryFactory;
import org.matsim.api.core.v01.Coord;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.network.Link;
import org.matsim.api.core.v01.network.Network;
import org.matsim.api.core.v01.network.NetworkWriter;
import org.matsim.api.core.v01.network.Node;
import org.matsim.core.network.NetworkUtils;
import org.matsim.core.network.algorithms.NetworkCleaner;
import org.matsim.core.network.algorithms.TransportModeNetworkFilter;
import org.matsim.core.network.io.MatsimNetworkReader;
import org.matsim.core.utils.gis.GeoFileReader;

/** Optional preparation of a reusable, directed road network for the whole Hannover region. */
final class RegionalNetwork {
  private static final ObjectMapper JSON = new ObjectMapper()
      .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
      .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
  private static final String NETWORK = "roads.xml.gz";
  private static final String CHANGES = "changes.xml.gz";
  private static final String MANIFEST = "network-reduction.json";
  private static final String VERSION = "hannover-roads-v1";

  private RegionalNetwork() {}

  record Settings(boolean reductionEnabled, double roadBufferKm, double bikeBufferKm,
                  boolean preserveSupplyConnections, boolean reuseReducedNetwork) {}

  static Settings settings(Path file) throws IOException {
    var root = JSON.readTree(file.toFile());
    hagrid.hannover.pipeline.ScenarioFileLoader.routing(root.get("routing"));
    if (root.has("run")) {
      // The scenario loader validates all modal settings. Road reduction uses only these five.
      var document = hagrid.hannover.pipeline.ScenarioFileLoader.read(file).document();
      var n = document.network();
      return new Settings(n.reductionEnabled(), n.roadBufferKm(), n.bikeBufferKm(),
          n.preserveSupplyConnections(), n.reuseReducedNetwork());
    }
    var network = root.path("network");
    if (!root.path("schemaVersion").isInt() || root.path("schemaVersion").intValue() != 1
        || !network.isObject() || network.size() != 5) {
      throw new IllegalArgumentException("Expected schemaVersion 1 and five network settings in " + file);
    }
    for (String field : List.of("reductionEnabled", "preserveSupplyConnections", "reuseReducedNetwork")) {
      if (!network.path(field).isBoolean()) {
        throw new IllegalArgumentException("Expected boolean network." + field);
      }
    }
    for (String field : List.of("roadBufferKm", "bikeBufferKm")) {
      var value = network.path(field);
      if (!value.isNumber() || !Double.isFinite(value.doubleValue() * 1000) || value.doubleValue() < 0) {
        throw new IllegalArgumentException("Expected finite non-negative network." + field);
      }
    }
    return JSON.treeToValue(network, Settings.class);
  }

  static String input(HagridConfig config) throws Exception {
    var paths = new HannoverPaths(config.io());
    Path file = config.network().getScenarioFile();
    String legacy = System.getProperty("hagrid.network.scenario");
    if (file == null && legacy != null) {
      file = Path.of(legacy);
    }
    var options = file == null ? null : settings(file);
    if (options == null || !options.reductionEnabled()) {
      Files.deleteIfExists(paths.networkReductionManifest());
      config.network().setReductionKey("");
      return config.getNetworkXmlPath();
    }

    var source = Path.of(config.getNetworkXmlPath());
    var events = config.io().networkInputDir().resolve("car_network_filtered_V2_change_events.xml.gz");
    if (!Files.isRegularFile(events)) {
      events = Path.of(paths.sharedNetworkChangeEvents());
    }
    var hubs = Path.of(config.getHubDataPath());
    var shape = paths.geodataDir().resolve("Region Hannover.shp");
    var anchors = new TreeSet<>(config.getSupplyLinkDirections().values());
    String key = key(options, anchors, List.of(source, events, hubs, shape,
        shape.resolveSibling("Region Hannover.dbf"), shape.resolveSibling("Region Hannover.shx"),
        shape.resolveSibling("Region Hannover.prj")));
    Path cache = config.io().sharedDir().resolve("regional-networks");
    Files.createDirectories(cache);
    Path result = cache.resolve(key);
    if (!options.reuseReducedNetwork() || !Files.exists(result)) {
      Path build = options.reuseReducedNetwork()
          ? Files.createTempDirectory(cache, "prepare-")
          : Files.createDirectories(config.io().networkOutputDir().resolve("prepared"));
      var roads = readRoads(source);
      var required = anchors.stream().map(Id::createLinkId).collect(Collectors.toSet());
      for (String row : Files.readAllLines(hubs).stream().skip(1).toList()) {
        if (row.isBlank()) {
          continue;
        }
        var values = row.split(";", 3);
        var coord = GeoUtils.transformIfNeeded(
            new Coord(Double.parseDouble(values[0]), Double.parseDouble(values[1])));
        required.add(NetworkUtils.getNearestLinkExactly(roads, coord).getId());
      }
      int originalLinks = roads.getLinks().size();
      clip(roads, area(shape, options.roadBufferKm()), required, options.preserveSupplyConnections());
      new NetworkWriter(roads).write(build.resolve(NETWORK).toString());
      var links = roads.getLinks().keySet().stream().map(Object::toString).collect(Collectors.toSet());
      long changes = NetworkChanges.filter(events, build.resolve(CHANGES), links);
      JSON.writerWithDefaultPrettyPrinter().writeValue(build.resolve(MANIFEST).toFile(), Map.of(
          "key", key, "settings", options, "originalLinks", originalLinks, "links", links.size(),
          "nodes", roads.getNodes().size(), "events", changes, "requiredLinks",
          required.stream().map(Object::toString).sorted().toList(), "digest", digest(build)));
      if (options.reuseReducedNetwork()) {
        Files.move(build, result, StandardCopyOption.ATOMIC_MOVE);
      } else {
        result = build;
      }
    } else {
      if (!valid(result, key)) {
        throw new IOException("Incomplete or corrupt network cache: " + result
            + ". Disable reuseReducedNetwork to rebuild this run.");
      }
      LogManager.getLogger(RegionalNetwork.class).info("Reusing regional network {}", key);
    }
    Files.copy(result.resolve(CHANGES), paths.reducedChangeEvents(), StandardCopyOption.REPLACE_EXISTING);
    Files.copy(result.resolve(MANIFEST), paths.networkReductionManifest(), StandardCopyOption.REPLACE_EXISTING);
    config.network().setReductionKey(key);
    return result.resolve(NETWORK).toString();
  }

  private static Network readRoads(Path source) {
    var original = NetworkUtils.createNetwork();
    new MatsimNetworkReader(original).readFile(source.toString());
    var crs = original.getAttributes().getAttribute("coordinateReferenceSystem");
    if (!"EPSG:25832".equals(crs)) {
      throw new IllegalArgumentException("Regional road network requires EPSG:25832, got " + crs);
    }
    var roads = NetworkUtils.createNetwork();
    new TransportModeNetworkFilter(original).filter(roads, Set.of("car"));
    roads.getAttributes().putAttribute("coordinateReferenceSystem", crs);
    return roads;
  }

  private static Geometry area(Path shape, double km) throws Exception {
    var parts = GeoFileReader.getAllFeatures(shape.toString());
    var names = parts.stream().map(feature -> feature.getAttribute("NAME_3").toString()
        .toUpperCase(java.util.Locale.ROOT)).collect(Collectors.toSet());
    for (Region region : Region.values()) {
      if (region != Region.ALL && !names.contains(region.name())) {
        throw new IllegalArgumentException("Missing municipality " + region + " in " + shape);
      }
    }
    var crs = parts.iterator().next().getFeatureType().getCoordinateReferenceSystem();
    return project(GeoUtils.getBoundaryGeometry(parts), crs).buffer(km * 1000);
  }

  static Geometry project(Geometry boundary, CoordinateReferenceSystem crs) throws Exception {
    var transform = CRS.findMathTransform(crs, CRS.decode("EPSG:25832", true), true);
    // GeoTools 31's polygon transformer requires a newer Polygon API than this project's JTS.
    // Transform the coordinate sequences directly, retaining ring order and holes.
    if (transform.getSourceDimensions() != 2) {
      throw new IllegalArgumentException("Expected 2D coordinates for the region boundary");
    }
    Geometry projected = boundary.copy();
    projected.apply(new CoordinateSequenceFilter() {
      @Override
      public void filter(CoordinateSequence sequence, int index) {
        double[] xy = {sequence.getX(index), sequence.getY(index)};
        try {
          transform.transform(xy, 0, xy, 0, 1);
        } catch (TransformException e) {
          throw new IllegalArgumentException("Cannot transform region to EPSG:25832", e);
        }
        sequence.setOrdinate(index, 0, xy[0]);
        sequence.setOrdinate(index, 1, xy[1]);
      }

      @Override
      public boolean isDone() {
        return false;
      }

      @Override
      public boolean isGeometryChanged() {
        return true;
      }
    });
    return projected;
  }

  static void clip(Network roads, Geometry area, Set<Id<Link>> required, boolean preserve) {
    var boundary = PreparedGeometryFactory.prepare(area);
    var inside = new HashSet<Node>();
    for (Node node : roads.getNodes().values()) {
      Coord c = node.getCoord();
      if (boundary.covers(area.getFactory().createPoint(new Coordinate(c.getX(), c.getY())))) {
        inside.add(node);
      }
    }
    if (inside.isEmpty()) {
      throw new IllegalArgumentException("No road nodes in region");
    }
    var keep = new HashSet<>(inside);
    for (Id<Link> id : required) {
      Link link = roads.getLinks().get(id);
      if (link == null) {
        throw new IllegalArgumentException("Missing road connection " + id);
      }
      if (preserve) {
        connect(link.getFromNode(), inside, keep, true, id);
        connect(link.getToNode(), inside, keep, false, id);
      }
    }
    var remove = roads.getNodes().values().stream().filter(n -> !keep.contains(n))
        .map(Node::getId).toList();
    remove.forEach(roads::removeNode);
    new NetworkCleaner().run(roads);
    for (Id<Link> id : required) {
      if (!roads.getLinks().containsKey(id)) {
        throw new IllegalArgumentException("No round trip for " + id + " in reduced network");
      }
    }
  }

  private static void connect(Node start, Set<Node> inside, Set<Node> keep, boolean reverse,
      Id<Link> anchor) {
    if (inside.contains(start)) {
      return;
    }
    var queue = new ArrayDeque<Node>();
    var parent = new HashMap<Node, Node>();
    queue.add(start);
    parent.put(start, null);
    while (!queue.isEmpty()) {
      var node = queue.removeFirst();
      if (inside.contains(node)) {
        for (Node n = node; n != null; n = parent.get(n)) {
          keep.add(n);
        }
        return;
      }
      var links = reverse ? node.getInLinks() : node.getOutLinks();
      for (Link link : links.values()) {
        Node next = reverse ? link.getFromNode() : link.getToNode();
        if (!parent.containsKey(next)) {
          parent.put(next, node);
          queue.addLast(next);
        }
      }
    }
    throw new IllegalArgumentException("No connection to region for " + anchor);
  }

  private static boolean valid(Path dir, String key) throws IOException {
    if (!Files.isRegularFile(dir.resolve(MANIFEST)) || !Files.isRegularFile(dir.resolve(NETWORK))
        || !Files.isRegularFile(dir.resolve(CHANGES))) {
      return false;
    }
    var manifest = JSON.readTree(dir.resolve(MANIFEST).toFile());
    return key.equals(manifest.path("key").asText()) && digest(dir).equals(manifest.path("digest").asText());
  }

  private static String digest(Path dir) throws IOException {
    return hash("outputs", List.of(dir.resolve(NETWORK), dir.resolve(CHANGES)));
  }

  static String key(Settings options, Set<String> anchors, List<Path> files) throws IOException {
    return hash(VERSION + options + new TreeSet<>(anchors), files);
  }

  private static String hash(String header, List<Path> files) throws IOException {
    try {
      var digest = MessageDigest.getInstance("SHA-256");
      digest.update(header.getBytes(StandardCharsets.UTF_8));
      for (Path file : files) {
        digest.update((":" + Files.size(file) + ":").getBytes(StandardCharsets.UTF_8));
        try (var in = new DigestInputStream(Files.newInputStream(file), digest)) {
          in.transferTo(OutputStream.nullOutputStream());
        }
      }
      return HexFormat.of().formatHex(digest.digest());
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }
}
