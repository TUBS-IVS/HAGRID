package hagrid.hannover.demand;

import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.databind.ObjectMapper;
import hagrid.core.HagridConfig;
import hagrid.core.routing.ModeNetworks;
import hagrid.core.util.Delivery;
import hagrid.hannover.demand.AllocationPlan.Group;
import hagrid.hannover.demand.AllocationPlan.Reserve;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.util.HashMap;
import java.util.Map;
import java.util.TreeMap;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.network.Link;

/** Write each last-mile decision once without building a second copy of regional demand. */
final class MicroHubReport {
  private MicroHubReport() {}

  static void write(
      HagridConfig config,
      ModeNetworks networks,
      AllocationPlan plan,
      Map<String, Id<Link>> roads,
      Map<String, Id<Link>> bikes,
      boolean routed) {
    var target = config.io().summaryDir().resolve("microhub-allocation.json");
    var modes = new HashMap<String, String>();
    config.cargoBike().rules().forEach(rule -> modes.put(rule.chainId(), rule.deliveryMode()));
    int vanViaHub = plan.bikeGroups().entrySet().stream()
        .filter(group -> "car".equals(modes.get(group.getKey().chainId())))
        .flatMap(group -> group.getValue().stream())
        .mapToInt(stop -> stop.delivery().getAmount()).sum();
    var reserves = new HashMap<String, Reserve>();
    var reasons = new TreeMap<String, Map<String, Integer>>();
    for (var entry : plan.reserve()) {
      reasons
          .computeIfAbsent(entry.group().hubId(), id -> new TreeMap<>())
          .merge(entry.reason().name(), entry.delivery().getAmount(), Integer::sum);
      for (var parcel : entry.delivery().getParcels()) reserves.put(parcel.id(), entry);
    }
    try {
      Files.createDirectories(target.getParent());
      var mapper = new ObjectMapper();
      try (var output = Files.newOutputStream(target);
          var json = mapper.getFactory().createGenerator(output)) {
        json.writeStartObject();
        json.writeBooleanField("routingEnabled", routed);
        json.writeBooleanField("bikeRoutingEnabled", routed && config.cargoBike().needsBikeNetwork());
        json.writeNumberField("windowStart", config.getDeliveryTimeWindowStart());
        json.writeNumberField("windowEnd", config.getDeliveryTimeWindowEnd());
        json.writeStringField("date", config.getSimulationDate().toString());
        json.writeObjectField("comparisonSeed", config.comparisonSeed());
        json.writeObjectField("rules", config.cargoBike().rules());
        json.writeStringField("roadNetwork", networks.forMode("car").networkId());
        if (config.cargoBike().needsBikeNetwork()) {
          json.writeStringField("bikeNetwork", networks.forMode(ModeNetworks.CARGO_BIKE).networkId());
        }
        json.writeObjectField("roadAccess", ids(roads));
        json.writeObjectField("bikeAccess", ids(bikes));
        json.writeNumberField("regularVanParcels", plan.regularVanCount());
        json.writeNumberField("reserveParcels", plan.reserveCount());
        json.writeNumberField("bikeParcels", plan.bikeCount() - vanViaHub);
        json.writeNumberField("hubVanParcels", vanViaHub);
        json.writeObjectField("hubParcelsBySource", plan.bikeParcelsBySource());
        var bikeSources = new TreeMap<String, Integer>();
        plan.bikeGroups().forEach((group, stops) -> {
          if (ModeNetworks.CARGO_BIKE.equals(modes.get(group.chainId()))) {
            for (var stop : stops) bikeSources.merge(group.sourceId(), stop.delivery().getAmount(), Integer::sum);
          }
        });
        json.writeObjectField("bikeParcelsBySource", bikeSources);
        json.writeObjectField("reserveByHub", reasons);
        json.writeArrayFieldStart("parcels");
        for (var entry : plan.bikeGroups().entrySet()) {
          for (var stop : entry.getValue()) {
            for (var parcel : stop.delivery().getParcels()) {
              decision(json, parcel, stop.delivery(), entry.getKey(), null,
                  modes.get(entry.getKey().chainId()), stop.customerLink().toString());
            }
          }
        }
        for (var stops : plan.vanDeliveries().values()) {
          for (var stop : stops) {
            for (var parcel : stop.getParcels()) {
              var reserve = reserves.get(parcel.id());
              decision(json, parcel, stop, reserve == null ? null : reserve.group(), reserve, "car",
                  stop.getCustomerLinkId());
            }
          }
        }
        json.writeEndArray();
        json.writeEndObject();
      }
    } catch (IOException e) {
      throw new UncheckedIOException("Cannot write " + target, e);
    }
  }

  private static Map<String, String> ids(Map<String, Id<Link>> links) {
    var values = new TreeMap<String, String>();
    links.forEach((site, id) -> values.put(site, id.toString()));
    return values;
  }

  private static void decision(
      JsonGenerator json, Delivery.Parcel parcel, Delivery stop, Group group, Reserve reserve, String mode,
      String customerLink)
      throws IOException {
    json.writeStartObject();
    json.writeStringField("id", parcel.id());
    json.writeStringField("provider", parcel.provider());
    json.writeStringField("operator", stop.getProvider());
    json.writeStringField("segment", stop.getParcelType().name());
    json.writeNumberField("weightKg", parcel.weightKg());
    json.writeStringField("mode", mode);
    json.writeStringField("customerLink", customerLink);
    // Delivery IDs include the operator, which can change under White Label.
    json.writeStringField("originalStop", stop.getOriginalStopId() == null
        ? stop.getId() : stop.getOriginalStopId());
    json.writeStringField("stopType", stop.getStopType());
    json.writeBooleanField("home", stop.getDeliveryMode() == Delivery.DeliveryMode.HOME);
    json.writeNumberField("x", stop.getCoordinate().getX());
    json.writeNumberField("y", stop.getCoordinate().getY());
    if (group != null) {
      json.writeStringField("hub", group.hubId());
      json.writeStringField("source", group.sourceId());
      json.writeStringField("chain", group.chainId());
    }
    if (reserve != null) json.writeStringField("reserveReason", reserve.reason().name());
    json.writeEndObject();
  }
}
