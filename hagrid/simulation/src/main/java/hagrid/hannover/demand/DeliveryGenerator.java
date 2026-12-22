package hagrid.hannover.demand;

import com.google.inject.Inject;
import com.google.inject.Singleton;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.geotools.api.feature.simple.SimpleFeature;
import org.jline.utils.Log;
import org.locationtech.jts.geom.MultiPoint;
import org.locationtech.jts.geom.Point;
import org.matsim.api.core.v01.Coord;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.Scenario;

import hagrid.core.HagridConfig;
import hagrid.core.util.GeoUtils;
import hagrid.core.util.Delivery;
import hagrid.core.util.Hub;
import hagrid.core.util.WeightGenerator;
import hagrid.core.util.Delivery.DeliveryMode;
import hagrid.core.util.Delivery.ParcelType;
import hagrid.core.util.ParcelStatisticsLogger;

import java.util.*;

import java.util.stream.Collectors;

/**
 * The ParcelGenerator class is responsible for converting sorted carrier demand
 * into Parcel objects and validating the totals.
 */
// @Singleton
public class DeliveryGenerator implements Runnable {

        private static final Logger LOGGER = LogManager.getLogger(DeliveryGenerator.class);

        @Inject
        private Scenario scenario;

        @Inject
        private HagridConfig hagridConfig;

        private WeightGenerator parcelWeightGenerator = new WeightGenerator();

        @Override
                public void run() {
                        try {
                                // Set deterministic random seed based on runId for full reproducibility
                                String runId = hagridConfig.getRunId();
                                long seed = (runId != null) ? runId.hashCode() : 42L;
                                WeightGenerator.setGlobalRandomSeed(seed); // Also seed the weight generator

                                LOGGER.info("Generating parcels from sorted carrier demand...");
                                Map<String, List<SimpleFeature>> carrierDemand = Optional.ofNullable(
                                                (Map<String, List<SimpleFeature>>) scenario.getScenarioElement("carrierDemand"))
                                                .orElseThrow(() -> new IllegalStateException(
                                                                "Carrier demand data is missing in the scenario."));

                                Map<Id<Hub>, Hub> parcelLockerList = Optional
                                                .ofNullable((Map<Id<Hub>, Hub>) scenario.getScenarioElement("parcelLockerList"))
                                                .orElseThrow(() -> new IllegalStateException(
                                                                "Parcel locker list data is missing in the scenario."));

                                long totalParcels = calculateTotalParcels(carrierDemand);
                                LOGGER.info("Total Parcel Stops from carrier demand: {}", totalParcels);

                                Map<String, ArrayList<Delivery>> deliveries = processCarrierDemand(carrierDemand, totalParcels);

                                // Out-of-home parcels arrive as stops with stop_type locker/shop in the demand files;
                                // the fixed extra demand per Packstation is only for older demand files.
                                if (hagridConfig.isFixedParcelLockerDemand()) {
                                        addParcelLockerServices(deliveries, parcelLockerList);
                                } else {
                                        LOGGER.info("Parcel lockers and shops come from the demand files (stop_type).");
                                }

                                // Log parcel statistics
                                ParcelStatisticsLogger logger = new ParcelStatisticsLogger(scenario, false); // Set to true for
                                                                                                                                                                                         // detailed
                                // log
                                logger.logStatistics(deliveries);

                                // Store parcels in scenario
                                scenario.addScenarioElement("deliveries", deliveries);

                                LOGGER.info("Parcel generation completed.");

                        } catch (Exception e) {
                        throw new IllegalStateException("Cannot generate parcel deliveries", e);
                        }
                }

        /**
         * Calculates the total number of parcels from the carrier demand.
         *
         * @param carrierDemand Map of carrier demands with SimpleFeatures.
         * @return Total number of parcels.
         */
        private long calculateTotalParcels(Map<String, List<SimpleFeature>> carrierDemand) {
                return carrierDemand.values().stream()
                                .mapToLong(List::size)
                                .sum();
        }

        /**
         * Converts carrier demand from SimpleFeature to Parcel objects and validates
         * the totals.
         *
         * @param carrierDemand Map of carrier demands with SimpleFeatures.
         * @param totalStops    Expected total number of parcels.
         * @return Map of carrier demands with Parcel objects.
         */
        private Map<String, ArrayList<Delivery>> processCarrierDemand(Map<String, List<SimpleFeature>> carrierDemand,
                        long totalStops) {

                // Check the total parcels before conversion
                long totalParcelStopsBefore = getTotalParcelStopsFromFeatures(carrierDemand);
                if (totalStops != totalParcelStopsBefore) {
                        throw new IllegalStateException(
                                        "Total parcels before conversion do not match expected total parcel stops.");
                }

                // Convert the demand from SimpleFeature to Parcel objects
                Map<String, ArrayList<Delivery>> carrierDemandWithDeliveries = convertDemandFromShapeToParcels(
                                carrierDemand);

                // Check the total parcels after conversion
                long totalParcelsAfter = getTotalParcelsFromParcelObjects(carrierDemandWithDeliveries);
                long expectedTotalParcels = calculateExpectedParcelsFromFeatures(carrierDemand);
                LOGGER.info("Total Parcel Stops after conversion: {} | Expected: {} | Difference: {}",
                                totalParcelsAfter, expectedTotalParcels, (expectedTotalParcels - totalParcelsAfter));

                if (expectedTotalParcels != totalParcelsAfter) {
                        long diff = totalParcelsAfter - expectedTotalParcels;
                        // Log-Level ERROR oder WARN, je nach Schwere
                        LOGGER.error("Parcel count mismatch, expected: {}, actual: {}, difference: {}",
                                        expectedTotalParcels, totalParcelsAfter, diff);

                        throw new IllegalStateException(String.format(
                                        "Total parcels after conversion do not match expected total parcels: expected=%d, actual=%d, diff=%d",
                                        expectedTotalParcels, totalParcelsAfter, diff));
                }

                return carrierDemandWithDeliveries;
        }

        /**
         * Helper method to get total parcels stops from the original SimpleFeature map.
         *
         * @param demand Map of carrier demands with SimpleFeatures.
         * @return Total number of parcels.
         */
        private long getTotalParcelStopsFromFeatures(Map<String, List<SimpleFeature>> demand) {
                return demand.values().stream()
                                .mapToLong(List::size)
                                .sum();
        }

        /**
         * Helper method to calculate the total number of parcels
         * by summing the amount field from all Delivery objects.
         *
         * @param demandWithParcels Map of carrier demands with Delivery objects.
         * @return Total number of parcels across all deliveries.
         */
        private long getTotalParcelsFromParcelObjects(Map<String, ArrayList<Delivery>> demandWithParcels) {
                return demandWithParcels.values().stream()
                                .flatMap(List::stream) // flatten all delivery lists
                                .mapToLong(Delivery::getAmount) // sum up amount per delivery
                                .sum();
        }

        // Helper to build provider-specific attribute names with DBF truncation to 10
        // chars
        private long calculateExpectedParcelsFromFeatures(Map<String, List<SimpleFeature>> demand) {
                long expected = 0;
                for (var entry : demand.entrySet()) {
                        String operator = entry.getKey().split("_")[0];
                        for (var feature : entry.getValue()) {
                                expected += ParcelCounts.read(feature, operator, hagridConfig.whiteLabel()).total();
                        }
                }
                return expected;
        }

        Map<String, ArrayList<Delivery>> convertDemandFromShapeToParcels(
                        Map<String, List<SimpleFeature>> carrierDemand) {
                Map<String, ArrayList<Delivery>> result = new HashMap<>();
                for (var entry : carrierDemand.entrySet()) {
                        String provider = entry.getKey().split("_")[0];
                        var deliveries = new ArrayList<Delivery>();
                        for (var feature : entry.getValue()) {
                                var counts = ParcelCounts.read(feature, provider, hagridConfig.whiteLabel());
                                DeliveryMode mode = deliveryModeOf(feature.getAttribute("stop_type"));
                                if (counts.b2b() > 0) {
                                        deliveries.add(createDelivery(feature, provider, mode, ParcelType.B2B, counts.b2b()));
                                }
                                if (counts.b2c() > 0) {
                                        deliveries.add(createDelivery(feature, provider, mode, ParcelType.B2C, counts.b2c()));
                                }
                        }
                        result.put(entry.getKey(), deliveries);
                }
                return result;
        }

        /**
         * Delivery mode of a demand feature from its {@code stop_type} attribute: parcel lockers, shared boxes,
         * pickup counters and pickup shops are out-of-home points, everything else (including demand files without
         * the attribute) is a home delivery.
         *
         * @param stopType value of the {@code stop_type} attribute or {@code null}.
         * @return the delivery mode.
         */
        static DeliveryMode deliveryModeOf(Object stopType) {
                String type = stopType == null ? "home" : stopType.toString().trim().toLowerCase(java.util.Locale.ROOT);
                return switch (type) {
                        case "locker", "shared_locker", "counter", "shop" -> DeliveryMode.PARCEL_LOCKER_EXISTING;
                        default -> DeliveryMode.HOME;
                };
        }

        /**
         * Creates a Delivery object from a SimpleFeature.
         *
         * @param feature         SimpleFeature object.
         * @param provider        Provider name.
         * @param deliveryMode    Delivery mode (HOME, PARCEL_LOCKER, etc.).
         * @param parcelType      Parcel type (B2B, B2C, etc.).
         * @param numberOfParcels Number of parcels to be delivered at this stop.
         * @return Delivery object.
         */
        private Delivery createDelivery(SimpleFeature feature, String provider, Delivery.DeliveryMode mode,
                        ParcelType parcelType, long numberOfParcels) {
                Point point = ((Point) feature.getAttribute(0)).getCentroid();
                Coord coord = new Coord(point.getX(), point.getY());

                String deliveryPointId = String.valueOf(feature.getAttribute("id"));
                String postalCode = (String) feature.getAttribute("postal_cod");

                int amount = Math.toIntExact(numberOfParcels);

                boolean isB2B = Delivery.ParcelType.B2B.equals(parcelType);

                ArrayList<Double> individualWeights = new ArrayList<>();
                for (int i = 0; i < amount; i++) {
                        double weight = parcelWeightGenerator.generateWeight(isB2B);
                        individualWeights.add(weight);
                }

                return Delivery.builder()
                                .id(deliveryPointId + "_" + provider + "_" + parcelType)
                                .coordinate(coord)
                                .provider(provider)
                                .amount(amount)
                                .parcelType(parcelType)
                                .postalCode(postalCode)
                                .individualWeights(individualWeights)
                                .deliveryMode(mode)
                                .build();
        }

        /**
         * Adds parcel locker services to the delivery map. It finds the closest
         * delivery
         * to each parcel locker and assigns it as the supplier for that locker.
         *
         * @param deliveries       Map of carrier demands with Delivery objects.
         * @param parcelLockerList Map of parcel locker Hubs.
         */
        private void addParcelLockerServices(Map<String, ArrayList<Delivery>> deliveries,
                        Map<Id<Hub>, Hub> parcelLockerList) {
                parcelLockerList.values().stream()
                                .filter(hub -> hub.getType().contains("PACKSTATION"))
                                .forEach(hub -> {
                                        Integer plz = (Integer) hub.getAttributes().getAttribute("plz");
                                        List<String> possibleDeliveryKeys = findPossibleDeliveryKeys(deliveries, plz,
                                                        hagridConfig.whiteLabel().providers().contains("dhl"));

                                        String closestDeliveryKey = getDeliveryKey(deliveries, hub,
                                                        possibleDeliveryKeys);

                                        // Create a new delivery object for the parcel locker
                                        Delivery parcelLockerDelivery = createParcelLockerDelivery(hub);

                                        // Add the parcel locker delivery to the corresponding delivery list
                                        deliveries.get(closestDeliveryKey).add(parcelLockerDelivery);
                                });
        }

        /**
         * Creates a Delivery object for a parcel locker with newly calculated weights.
         *
         * @param hub The Hub object representing the parcel locker.
         * @return A Delivery object representing the parcel locker delivery.
         */
        private Delivery createParcelLockerDelivery(Hub hub) {
                // Retrieve the parcel locker demand from the configuration
                int parcelLockerDemand = hagridConfig.getParcelLockerDemand();

                // Generate new individual weights for the parcels
                ArrayList<Double> individualWeights = new ArrayList<>();
                for (int i = 0; i < parcelLockerDemand; i++) {
                        double weight = parcelWeightGenerator.generateWeight(false); // Assuming parcel locker
                                                                                     // deliveries are
                                                                                     // not B2B
                        individualWeights.add(weight);
                }

                return Delivery.builder() // Start building a new Delivery object using the Builder pattern
                                .id(hub.getId().toString() + "_locker") // Set the ID of the delivery point as a string
                                // representation of hub's ID
                                .coordinate(hub.getCoord()) // Set the coordinates of the delivery point using the hub's
                                                            // coordinates
                                .provider(hagridConfig.whiteLabel().operator("dhl"))
                                .amount(parcelLockerDemand) // Set the number of parcels as per the configuration
                                .parcelType(Delivery.ParcelType.B2C) // Assume parcel locker deliveries are
                                                                     // Business-to-Consumer (B2C)
                                .postalCode(hub.getAttributes().getAttribute("plz").toString()) // Set the postal code
                                                                                                // from hub's attributes
                                .individualWeights(individualWeights) // Set the generated individual weights for each
                                                                      // parcel
                                .deliveryMode(Delivery.DeliveryMode.PARCEL_LOCKER_EXISTING) // Set the delivery mode to
                                                                                            // existing parcel locker
                                .build(); // Build the Delivery object

        }

        /**
         * Finds the closest delivery key for a given hub.
         *
         * @param deliveries           Map of carrier demands with Delivery objects.
         * @param hub                  The parcel locker hub.
         * @param possibleDeliveryKeys List of possible delivery keys for the given
         *                             postal code.
         * @return The closest delivery key for the given hub.
         */
        private String getDeliveryKey(Map<String, ArrayList<Delivery>> deliveries, Hub hub,
                        List<String> possibleDeliveryKeys) {
                List<Delivery> possibleDeliveries = possibleDeliveryKeys.stream()
                                .map(deliveries::get)              // may be null
                                .filter(Objects::nonNull)          // avoid NPE
                                .flatMap(List::stream)             // flatten lists
                                .collect(Collectors.toList());

                if (possibleDeliveries.isEmpty()) {
                        throw new IllegalStateException(
                                        "No deliveries found for PLZ: " + hub.getAttributes().getAttribute("plz"));
                }

                // Find the closest delivery to the current parcel locker hub
                Delivery closestDelivery = GeoUtils.findClosestDeliveryToCoord(possibleDeliveries, hub.getCoord());

                // Find the corresponding delivery key for the closest delivery
                return possibleDeliveryKeys.stream()
                                .filter(key -> deliveries.get(key).contains(closestDelivery))
                                .findFirst()
                                .orElseThrow(() -> new IllegalStateException(
                                                "No matching key found for closest delivery."));
        }

        /**
         * Returns delivery keys for the given postal code (PLZ).
         *
         * Strategy:
         * 1. Try PLZ-specific keys: <providerPrefix><plz> (e.g. dhl_30159).
         * 2. If none exist: fallback to ALL keys of that provider (e.g. all dhl_*).
         * 3. If provider has no deliveries at all: return empty list (caller will fail
         * later).
         *
         * The nearest delivery among the returned keys is selected later in
         * getDeliveryKey().
         *
         * @param deliveries   Map: key = provider_plz, value = list of deliveries
         * @param plz          Postal code to match
         * @param isWhiteLabel Whether white-label mode is active
         * @return List of candidate keys (may be empty if provider has no deliveries)
         */
        private static List<String> findPossibleDeliveryKeys(Map<String, ArrayList<Delivery>> deliveries,
                        Integer plz,
                        boolean isWhiteLabel) {
                final String providerPrefix = isWhiteLabel ? "wl_" : "dhl_";
                final String plzPrefix = providerPrefix + plz;

                // 1. Collect PLZ-specific keys
                List<String> plzKeys = deliveries.keySet().stream()
                                .filter(k -> k.startsWith(plzPrefix))
                                .collect(Collectors.toList());
                if (!plzKeys.isEmpty()) {
                        return plzKeys;
                }

                // 2. Fallback: all keys of this provider
                List<String> providerKeys = deliveries.keySet().stream()
                                .filter(k -> k.startsWith(providerPrefix))
                                .collect(Collectors.toList());

                if (providerKeys.isEmpty()) {
                        LOGGER.warn("No deliveries found for provider prefix '{}' (PLZ {}).",
                                        providerPrefix, plz);
                        LOGGER.info("Key does not exist in deliveries map: {}",  deliveries.keySet().toString());

                        // Throw instead of returning empty list
                        throw new IllegalStateException(
                                        "No deliveries found for provider prefix '" + providerPrefix + "' (PLZ " + plz + ").");
                }

                LOGGER.warn("No PLZ-specific keys for {}. Fallback using {} provider keys.",
                                plzPrefix, providerKeys.size());

                return providerKeys;
        }

}
