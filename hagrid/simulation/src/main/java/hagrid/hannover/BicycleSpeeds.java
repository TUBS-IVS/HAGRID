package hagrid.hannover;

import com.google.inject.Guice;
import hagrid.core.routing.ModeNetworks;
import hagrid.hannover.pipeline.ScenarioFile;
import org.apache.logging.log4j.LogManager;
import org.matsim.api.core.v01.network.Link;
import org.matsim.api.core.v01.network.Network;
import org.matsim.contrib.bicycle.BicycleConfigGroup;
import org.matsim.contrib.bicycle.BicycleLinkSpeedCalculator;
import org.matsim.contrib.bicycle.BicycleLinkSpeedCalculatorDefaultImpl;
import org.matsim.contrib.bicycle.BicycleTravelTime;
import org.matsim.contrib.bicycle.BicycleUtils;
import org.matsim.core.config.Config;
import org.matsim.core.config.ConfigUtils;
import org.matsim.core.config.groups.QSimConfigGroup;

/** Materialize a common free-flow speed for allocation, Freight and QSim on the SUMO graph. */
public final class BicycleSpeeds {
  private static final String APPLIED = "hagridBicycleReferenceSpeedKmh";

  private BicycleSpeeds() {}

  /** Check the full source without calculating or modifying speeds before network clipping. */
  public static void validate(Network network, ScenarioFile.Bicycle options) {
    checkSource(network);
    for (var link : network.getLinks().values()) {
      if (link.getAllowedModes().contains(ModeNetworks.CARGO_BIKE)) {
        checkLink(link, options);
      }
    }
  }

  private static void checkSource(Network network) {
    if (network.getAttributes().getAttribute(APPLIED) != null) {
      throw new IllegalArgumentException("Bicycle speeds already applied. Use the source bike network.");
    }
  }

  public static void apply(Network network, ScenarioFile.Bicycle options) {
    checkSource(network);
    var calculator = calculator(options.referenceSpeedKmh());
    int links = 0;
    int elevated = 0;
    int reduced = 0;
    for (var link : network.getLinks().values()) {
      if (!link.getAllowedModes().contains(ModeNetworks.CARGO_BIKE)) continue;
      String[] codes = checkLink(link, options);
      double seconds = travelSeconds(calculator, link, codes);
      if (!positive(seconds)) {
        throw new IllegalArgumentException("Invalid bicycle time on " + link.getId());
      }
      double speed = Math.min(link.getFreespeed(), link.getLength() / seconds);
      if (!positive(speed)) {
        throw new IllegalArgumentException("Invalid bicycle speed on " + link.getId());
      }
      double neutral = Math.min(link.getFreespeed(), options.referenceSpeedKmh() / 3.6);
      if (speed < neutral - 1e-9) reduced++;
      link.setFreespeed(speed);
      if (link.getFromNode().getCoord().hasZ()) elevated++;
      links++;
    }
    network.getAttributes().putAttribute(APPLIED, options.referenceSpeedKmh());
    LogManager.getLogger(BicycleSpeeds.class).info(
        "MATSim Bicycle at {} km/h: {} links, {} with elevation, {} below the neutral speed",
        options.referenceSpeedKmh(), links, elevated, reduced);
  }

  private static boolean positive(double value) {
    return Double.isFinite(value) && value > 0;
  }

  private static BicycleTravelTime calculator(double referenceKmh) {
    var config = ConfigUtils.createConfig();
    var bicycle = ConfigUtils.addOrGetModule(config, BicycleConfigGroup.class);
    bicycle.setBicycleMode(ModeNetworks.CARGO_BIKE);
    bicycle.setMaxBicycleSpeedForRouting(referenceKmh / 3.6);
    // Bind only the upstream calculator. BicycleModule would also install passenger scoring
    // and apply the same speed factors a second time during simulation.
    return Guice.createInjector(
            binder -> {
              binder.bind(Config.class).toInstance(config);
              binder.bind(QSimConfigGroup.class).toInstance(config.qsim());
              binder.bind(BicycleConfigGroup.class).toInstance(bicycle);
              binder.bind(BicycleLinkSpeedCalculator.class)
                  .to(BicycleLinkSpeedCalculatorDefaultImpl.class);
            })
        .getInstance(BicycleTravelTime.class);
  }

  /** Return the compact SUMO classification, or null for native MATSim attributes. */
  private static String[] checkLink(Link link, ScenarioFile.Bicycle options) {
    var from = link.getFromNode().getCoord();
    var to = link.getToNode().getCoord();
    if (from.hasZ() != to.hasZ()
        || (options.requireElevation() && !from.hasZ())
        || (from.hasZ() && (!Double.isFinite(from.getZ()) || !Double.isFinite(to.getZ())))) {
      throw new IllegalArgumentException("Missing or invalid elevation on bike link " + link.getId());
    }
    if (!positive(link.getLength()) || !positive(link.getFreespeed())) {
      throw new IllegalArgumentException("Invalid length or freespeed on bike link " + link.getId());
    }
    var attrs = link.getAttributes();
    var factor = attrs.getAttribute(BicycleUtils.BICYCLE_INFRASTRUCTURE_SPEED_FACTOR);
    if (factor != null) {
      try {
        if (!positive(Double.parseDouble(factor.toString()))) {
          throw new NumberFormatException(factor.toString());
        }
      } catch (NumberFormatException e) {
        throw new IllegalArgumentException("Invalid bicycle infrastructure factor on " + link.getId(), e);
      }
    }
    if (attrs.getAttribute("bikeClass") == null) {
      if (!(attrs.getAttribute(BicycleUtils.WAY_TYPE) instanceof String type) || type.isBlank()) {
        throw new IllegalArgumentException("Missing bikeClass or type on " + link.getId()
            + ". Run classify_links.py first.");
      }
      if (attrs.getAttribute(BicycleUtils.SURFACE) != null
          && !(attrs.getAttribute(BicycleUtils.SURFACE) instanceof String)) {
        throw new IllegalArgumentException("Invalid surface on " + link.getId());
      }
      return null;
    }
    if (attrs.getAttribute(BicycleUtils.WAY_TYPE) != null
        || attrs.getAttribute(BicycleUtils.SURFACE) != null) {
      throw new IllegalArgumentException("Ambiguous bicycle attributes on " + link.getId());
    }
    return ScenarioFile.Network.bikeClasses(link);
  }

  private static double travelSeconds(BicycleTravelTime calculator, Link link, String[] codes) {
    // A null vehicle selects the common reference speed. The actual vehicle limit still
    // applies in the allocator, Freight and QSim.
    if (codes == null) return calculator.getLinkTravelTime(link, 0, null, null);
    var attrs = link.getAttributes();
    // The Contrib treats a missing surface as neutral, but an unrecognized string as poor.
    attrs.putAttribute(BicycleUtils.WAY_TYPE, codes[0]);
    if (!"unknown".equals(codes[1])) attrs.putAttribute(BicycleUtils.SURFACE, codes[1]);
    try {
      return calculator.getLinkTravelTime(link, 0, null, null);
    } finally {
      attrs.removeAttribute(BicycleUtils.WAY_TYPE);
      attrs.removeAttribute(BicycleUtils.SURFACE);
    }
  }
}
