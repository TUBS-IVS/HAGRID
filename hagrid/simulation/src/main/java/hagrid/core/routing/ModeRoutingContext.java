package hagrid.core.routing;

import com.google.common.hash.Hashing;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.Map;
import java.util.function.Supplier;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.network.Link;
import org.matsim.api.core.v01.network.Network;
import org.matsim.core.population.routes.NetworkRoute;
import org.matsim.freight.carriers.Carrier;
import org.matsim.freight.carriers.Tour;
import org.matsim.freight.carriers.jsprit.VRPTransportCosts;

/** Shared routing inputs for a single mode. The fleet is loaded after network preparation. */
public final class ModeRoutingContext {
  private final String mode;
  private final Network network;
  private final Map<Id<Link>, Link> serviceLinks;
  private final Supplier<VRPTransportCosts> factory;
  private VRPTransportCosts costs;
  private String networkId;

  public ModeRoutingContext(
      String mode,
      Network network,
      Map<Id<Link>, ? extends Link> serviceLinks,
      Supplier<VRPTransportCosts> factory) {
    this.mode = mode;
    this.network = network;
    this.serviceLinks = Collections.unmodifiableMap(serviceLinks);
    this.factory = factory;
  }

  public String mode() {
    return mode;
  }

  public Network network() {
    return network;
  }

  public Map<Id<Link>, Link> serviceLinks() {
    return serviceLinks;
  }

  /** Release the provisional cost table before the remaining fleets are registered. */
  public synchronized void fleetWillChange() {
    costs = null;
  }

  public synchronized VRPTransportCosts costs() {
    if (costs == null) {
      var created = factory.get();
      if (created.getNetwork() != network) {
        throw new IllegalStateException("Mismatched routing costs for " + mode);
      }
      costs = created;
    }
    return costs;
  }

  /**
   * Fingerprint the actual filtered Step A graph once, including direction and stop eligibility.
   */
  public synchronized String networkId() {
    if (networkId == null) {
      var hash = Hashing.sha256().newHasher();
      for (Link link : network.getLinks().values()) {
        for (var id :
            new Id<?>[] {link.getId(), link.getFromNode().getId(), link.getToNode().getId()}) {
          String value = id.toString();
          hash.putInt(value.length()).putString(value, StandardCharsets.UTF_8);
        }
        hash.putDouble(link.getLength()).putDouble(link.getFreespeed());
        hash.putBoolean(link.getAllowedModes().contains(mode));
        hash.putBoolean(serviceLinks.containsKey(link.getId()));
      }
      networkId = mode + "-" + hash.hash();
    }
    return networkId;
  }

  /** Check endpoints and any already routed legs, including plans read back from XML. */
  public void validate(Carrier carrier) {
    if (!mode.equals(ModeNetworks.modeOf(carrier))) {
      throw new IllegalArgumentException("Wrong network for carrier " + carrier.getId());
    }
    for (var vehicle : carrier.getCarrierCapabilities().getCarrierVehicles().values()) {
      checkLink(carrier, vehicle.getLinkId());
    }
    for (var service : carrier.getServices().values()) {
      checkLink(carrier, service.getLocationLinkId());
    }
    for (var shipment : carrier.getShipments().values()) {
      checkLink(carrier, shipment.getPickupLinkId());
      checkLink(carrier, shipment.getDeliveryLinkId());
    }
    var plan = carrier.getSelectedPlan();
    if (plan == null) return;
    for (var scheduled : plan.getScheduledTours()) {
      for (var element : scheduled.getTour().getTourElements()) {
        if (element instanceof Tour.Leg leg && leg.getRoute() instanceof NetworkRoute route) {
          checkLink(carrier, route.getStartLinkId());
          for (var id : route.getLinkIds()) checkLink(carrier, id);
          checkLink(carrier, route.getEndLinkId());
        }
      }
    }
  }

  private void checkLink(Carrier carrier, Id<Link> id) {
    var link = network.getLinks().get(id);
    if (link == null || !link.getAllowedModes().contains(mode)) {
      throw new IllegalArgumentException(
          "Carrier " + carrier.getId() + " cannot use " + mode + " link " + id);
    }
  }
}
